package com.reward.wordgame.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.reward.wordgame.MainActivity
import com.reward.wordgame.ui.LockOverlayActivity

/**
 * 24시간 실시간 앱 감시 및 사용 시간 카운트다운 포그라운드 서비스
 * 1. 1초마다 현재 실행 중인 앱을 감시
 * 2. 게임/유튜브 등 비-화이트리스트 앱 사용 중이면 '적립된 게임 시간'을 초 단위로 차감
 * 3. 잔여 시간이 0분이면 즉시 LockOverlayActivity를 띄워 차단!
 */
class AppBlockerService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var rewardManager: RewardPreferencesManager
    private var secondCounter = 0

    companion object {
        private const val CHANNEL_ID = "word_reward_blocker_channel"
        private const val NOTIF_ID = 2026

        fun start(context: Context) {
            val intent = Intent(context, AppBlockerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        rewardManager = RewardPreferencesManager(this)
        createNotificationChannel()
        val notif = createNotification("게임 시간 보호 서비스 실행 중")
        startForeground(NOTIF_ID, notif)

        startMonitoringLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 앱이 메모리에서 강제 종료되거나 프로세스가 죽어도 안드로이드 시스템이 자동으로 다시 살려냄
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // 사용자가 최근 앱 목록(태스크 스위처)에서 스와이프하여 앱을 날렸을 때 서비스 재기동
        val restartServiceIntent = Intent(applicationContext, AppBlockerService::class.java)
        restartServiceIntent.setPackage(packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            applicationContext.startForegroundService(restartServiceIntent)
        } else {
            applicationContext.startService(restartServiceIntent)
        }
    }

    private fun startMonitoringLoop() {
        handler.post(object : Runnable {
            override fun run() {
                checkAndEnforceAppUsage()
                handler.postDelayed(this, 1000) // 1초마다 실시간 체크
            }
        })
    }

    private fun checkAndEnforceAppUsage() {
        val currentFgApp = AppWhitelistManager.getForegroundApp(this)
        val isWhitelisted = AppWhitelistManager.isWhitelisted(currentFgApp)

        val state = rewardManager.loadState()
        val remainingMinutes = state.todayEarnedMinutes

        if (currentFgApp.isNotEmpty()) {
            android.util.Log.d("AppBlockerService", "FG App: $currentFgApp | Whitelisted: $isWhitelisted | Rem: ${remainingMinutes}m")
        }

        if (!isWhitelisted && currentFgApp.isNotEmpty()) {
            // 게임이나 다른 오락 앱 실행 중인 경우!
            if (remainingMinutes <= 0) {
                // 잔여 시간 0분 ➔ 즉각 차단 화면 띄우기!
                triggerLockScreen(currentFgApp)
            } else {
                // 시간 차감 (60초 누적 시 1분 차감)
                secondCounter++
                val secondsLeftInMinute = 60 - secondCounter
                val displayMinutes = (remainingMinutes - 1).coerceAtLeast(0)
                updateNotification("⏳ 남은 시간: ${displayMinutes}분 ${secondsLeftInMinute}초 (사용 중)")

                if (secondCounter >= 60) {
                    secondCounter = 0
                    state.todayEarnedMinutes = (state.todayEarnedMinutes - 1).coerceAtLeast(0)
                    rewardManager.saveState(state)
                    updateNotification("남은 게임 시간: ${state.todayEarnedMinutes}분")
                    android.util.Log.i("AppBlockerService", "1 minute deducted! Remaining: ${state.todayEarnedMinutes}m")

                    if (state.todayEarnedMinutes <= 0) {
                        triggerLockScreen(currentFgApp)
                    }
                }
            }
        } else {
            // 화이트리스트 앱(카톡, 전화, 단어앱) 사용 중에는 시간 차감하지 않음
            if (secondCounter > 0) {
                secondCounter = 0
                updateNotification("남은 게임 시간: ${remainingMinutes}분 (대기 중)")
            }
        }
    }

    private fun triggerLockScreen(blockedApp: String) {
        val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("BLOCKED_PACKAGE", blockedApp)
        }
        startActivity(lockIntent)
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

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIF_ID, createNotification(text))
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
