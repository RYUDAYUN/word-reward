package com.reward.wordgame.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.reward.wordgame.MainActivity
import com.reward.wordgame.ui.LockOverlayActivity

/**
 * 24시간 실시간 앱 감시 및 사용 시간 카운트다운 포그라운드 서비스
 * 1. 1초마다 현재 실행 중인 앱을 감시 (화면 꺼짐/잠금화면 상태에서는 차감·차단 중지)
 * 2. 게임/유튜브 등 비-화이트리스트 앱 사용 중이면 '적립된 게임 시간'을 초 단위로 영속 누적 차감
 *    (화이트리스트 앱으로 잠깐 전환해도 누적 초가 유지되어 59초 꼼수 원천 차단)
 * 3. 알림 갱신은 15초 간격 또는 분 변화·경고 시에만 수행해 배터리 소모 최소화
 * 4. 5분 전 및 1분 전 플로팅 토스트 + TTS 음성 사전 경고
 * 5. 잔여 시간이 0분이면 즉시 LockOverlayActivity를 띄워 차단
 */
class AppBlockerService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var rewardManager: RewardPreferencesManager

    private var ttsService: AndroidTTSService? = null
    private var warned5Min = false
    private var warned1Min = false
    private var lastLockTriggerMs = 0L
    private var lastNotifUpdateMs = 0L
    private var lastNotifText = ""
    private var wasUsingBlockedApp = false

    companion object {
        private const val CHANNEL_ID = "word_reward_blocker_channel"
        private const val NOTIF_ID = 2026
        private const val NOTIF_THROTTLE_MS = 15_000L

        fun start(context: Context) {
            try {
                val intent = Intent(context, AppBlockerService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                android.util.Log.e("AppBlockerService", "Failed to start foreground service", e)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        rewardManager = RewardPreferencesManager(this)
        ttsService = AndroidTTSService(this)
        SecurityGuardManager.enforceDeviceOwnerUninstallBlock(this)
        createNotificationChannel()
        val notif = createNotification("게임 시간 보호 서비스 실행 중")
        startForeground(NOTIF_ID, notif)

        startMonitoringLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        try {
            val restartServiceIntent = Intent(applicationContext, AppBlockerService::class.java)
            restartServiceIntent.setPackage(packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                applicationContext.startForegroundService(restartServiceIntent)
            } else {
                applicationContext.startService(restartServiceIntent)
            }
        } catch (e: Exception) {
            android.util.Log.e("AppBlockerService", "Failed to restart service onTaskRemoved", e)
        }
    }

    private fun startMonitoringLoop() {
        handler.post(object : Runnable {
            override fun run() {
                checkAndEnforceAppUsage()
                handler.postDelayed(this, 1000)
            }
        })
    }

    private fun isScreenActiveAndUnlocked(): Boolean {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isInteractive = powerManager?.isInteractive ?: true
        if (!isInteractive) return false

        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isLocked = keyguardManager?.isKeyguardLocked ?: false
        return !isLocked
    }

    private fun checkAndEnforceAppUsage() {
        // 화면이 꺼져 있거나 잠금 화면이면 게임 시간 차감 및 잠금 오버레이 호출 중지
        if (!isScreenActiveAndUnlocked()) {
            if (wasUsingBlockedApp) {
                wasUsingBlockedApp = false
                val state = rewardManager.loadState()
                updateNotification("남은 게임 시간: ${state.todayEarnedMinutes}분 (화면 꺼짐 대기)", force = true)
            }
            return
        }

        val currentFgApp = AppWhitelistManager.getForegroundApp(this)
        val isWhitelisted = AppWhitelistManager.isWhitelisted(currentFgApp, this)

        val state = rewardManager.loadState()
        val remainingMinutes = state.todayEarnedMinutes

        if (!isWhitelisted && currentFgApp.isNotEmpty()) {
            wasUsingBlockedApp = true
            if (remainingMinutes <= 0) {
                triggerLockScreen(currentFgApp)
            } else {
                checkTimeWarnings(remainingMinutes)

                // 누적 초(usedSecondsInCurrentMinute)를 유지해 59초 앱 전환 꼼수 차단
                val deductedMinute = rewardManager.tickUsageSecond(state)
                val secondsLeftInMinute = (60 - state.usedSecondsInCurrentMinute).coerceIn(1, 60)
                val displayMinutes = (state.todayEarnedMinutes - 1).coerceAtLeast(0)

                if (deductedMinute) {
                    updateNotification("남은 게임 시간: ${state.todayEarnedMinutes}분", force = true)
                    AppLogger.logBlocker(
                        "TIME_DEDUCTED",
                        "비허용 앱($currentFgApp) 사용으로 1분 차감됨 (잔여: ${state.todayEarnedMinutes}분)",
                        mapOf("package" to currentFgApp, "remainingMinutes" to state.todayEarnedMinutes)
                    )
                    checkTimeWarnings(state.todayEarnedMinutes)
                    if (state.todayEarnedMinutes <= 0) {
                        triggerLockScreen(currentFgApp)
                    }
                } else {
                    updateNotification(
                        "⏳ 남은 시간: ${displayMinutes}분 ${secondsLeftInMinute}초 (사용 중)",
                        force = false
                    )
                }
            }
        } else {
            // 화이트리스트 앱 사용 중에는 차감 중지 (단, 누적 초는 초기화하지 않고 보존!)
            if (remainingMinutes > 5) {
                warned5Min = false
                warned1Min = false
            } else if (remainingMinutes > 1) {
                warned1Min = false
            }

            if (wasUsingBlockedApp) {
                wasUsingBlockedApp = false
                rewardManager.persistPartialSeconds(state)
                updateNotification("남은 게임 시간: ${remainingMinutes}분 (대기 중)", force = true)
            }
        }
    }

    private fun checkTimeWarnings(remainingMinutes: Int) {
        if (remainingMinutes > 5) {
            warned5Min = false
            warned1Min = false
        } else if (remainingMinutes in 2..5) {
            warned1Min = false
            if (remainingMinutes == 5 && !warned5Min) {
                warned5Min = true
                sendWarningAlert(
                    ttsText = "게임 시간이 5분 남았어요! 진행 중인 게임을 저장하세요.",
                    toastText = "⏳ 5분 남았어요! 진행 중인 게임을 저장하세요."
                )
            }
        } else if (remainingMinutes == 1 && !warned1Min) {
            warned1Min = true
            sendWarningAlert(
                ttsText = "게임 시간이 1분 남았어요! 곧 화면이 잠깁니다.",
                toastText = "⚠️ 1분 남았어요! 곧 화면이 잠깁니다."
            )
        }
    }

    private fun sendWarningAlert(ttsText: String, toastText: String) {
        AppLogger.logBlocker(
            "TIME_WARNING_ALERT",
            "시간 부족 사전 알림 발송: $toastText"
        )
        ttsService?.speakKorean(ttsText)
        handler.post {
            Toast.makeText(applicationContext, toastText, Toast.LENGTH_LONG).show()
        }
        updateNotification(toastText, force = true)
    }

    private fun triggerLockScreen(blockedApp: String) {
        val now = System.currentTimeMillis()
        if (now - lastLockTriggerMs < 1500L) return
        lastLockTriggerMs = now

        AppLogger.logBlocker(
            "TRIGGER_LOCK_SCREEN",
            "잔여 시간 0분으로 앱($blockedApp) 차단 락 화면 호출",
            mapOf("blockedPackage" to blockedApp)
        )
        try {
            val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("BLOCKED_PACKAGE", blockedApp)
            }
            startActivity(lockIntent)
        } catch (e: Exception) {
            android.util.Log.e("AppBlockerService", "Failed to launch LockOverlayActivity", e)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "단어먹고 게임타임 보호 서비스",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun createNotification(contentText: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("🎮 스마트폰 시간 제어 중")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && text == lastNotifText) return
        if (!force && now - lastNotifUpdateMs < NOTIF_THROTTLE_MS) return
        lastNotifUpdateMs = now
        lastNotifText = text

        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIF_ID, createNotification(text))
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        ttsService?.shutdown()
        ttsService = null
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
