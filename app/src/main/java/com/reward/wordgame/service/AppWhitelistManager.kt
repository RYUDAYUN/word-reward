package com.reward.wordgame.service

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telecom.TelecomManager

/**
 * 앱 감지 및 화이트리스트 필터 관리자
 * - 전화, 문자, 카카오톡, 시스템 런처, 우리 앱은 절대 차단하지 않음
 * - 분할화면(멀티윈도우) 우회 방어: 최근 이벤트에서 PAUSED/STOPPED 되지 않고 활성 상태인 비-화이트리스트 앱도 감지
 */
object AppWhitelistManager {

    private val WHITELIST_PACKAGES = setOf(
        // 단어 앱 자체
        "com.reward.wordgame",

        // 전화 / 다이얼러 / 통화 중 UI (InCallUI)
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.google.android.dialer",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.incallui",
        "com.skt.prod.dialer",            // SKT T전화
        "com.kt.service.cs",              // KT
        "com.whowho.android",             // 후후 (전화 수신 화면)
        "com.android.emergency",          // 긴급 SOS / 긴급 전화
        "com.sec.android.app.callsetting", // 통화 설정

        // 메신저 (카카오톡, 문자)
        "com.kakao.talk",
        "com.samsung.android.messaging",
        "com.google.android.apps.messaging",
        "com.android.mms",

        // 시스템 런처 및 설정 (삭제/시간/보안 설정은 접근성 서비스가 정밀 차단)
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher",
        "com.android.launcher3",
        "com.android.settings",
        "com.samsung.android.settings",
        "com.android.systemui"
    )

    private var cachedDefaultDialer: String? = null
    private var lastDialerCheckTime = 0L

    fun isWhitelisted(packageName: String, context: Context? = null): Boolean {
        if (packageName.isEmpty()) return true
        if (WHITELIST_PACKAGES.contains(packageName)) return true

        if (context != null) {
            val now = System.currentTimeMillis()
            if (now - lastDialerCheckTime > 30000 || cachedDefaultDialer == null) {
                lastDialerCheckTime = now
                cachedDefaultDialer = getSystemDefaultDialer(context)
            }
            if (cachedDefaultDialer != null && cachedDefaultDialer == packageName) {
                return true
            }
        }

        return false
    }

    private fun getSystemDefaultDialer(context: Context): String? {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                val defaultDialer = telecomManager?.defaultDialerPackage
                if (!defaultDialer.isNullOrEmpty()) {
                    return defaultDialer
                }
            }
            val dialIntent = Intent(Intent.ACTION_DIAL)
            val resolveInfo = context.packageManager.resolveActivity(dialIntent, 0)
            return resolveInfo?.activityInfo?.packageName
        } catch (e: Exception) {
            android.util.Log.e("AppWhitelistManager", "Error getting default dialer", e)
        }
        return null
    }

    /**
     * 현재 실행 중인 최상단 앱 감지 (멀티윈도우/분할화면에서 비허용 앱 동시 실행도 탐지)
     */
    fun getForegroundApp(context: Context): String {
        try {
            val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val time = System.currentTimeMillis()

            // 1차 전략: 최근 60초 내 UsageEvents로 현재 활성(RESUMED 후 PAUSED/STOPPED 안 된) 앱 추적
            val usageEvents = usageStatsManager.queryEvents(time - 1000 * 60, time)
            val event = UsageEvents.Event()
            var lastForegroundApp = ""
            var lastEventTime = 0L
            val activePackages = LinkedHashMap<String, Long>() // pkg -> lastResumedMs

            while (usageEvents.hasNextEvent()) {
                usageEvents.getNextEvent(event)
                val pkg = event.packageName ?: continue
                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        activePackages[pkg] = event.timeStamp
                        if (event.timeStamp >= lastEventTime) {
                            lastForegroundApp = pkg
                            lastEventTime = event.timeStamp
                        }
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED,
                    UsageEvents.Event.ACTIVITY_STOPPED -> {
                        val resumedAt = activePackages[pkg]
                        if (resumedAt != null && event.timeStamp >= resumedAt) {
                            activePackages.remove(pkg)
                        }
                    }
                }
            }

            // 분할화면/팝업 보기 방어: 비허용 앱이 여전히 활성 상태(PAUSED/STOPPED 없음)라면 해당 앱 반환
            val activeBlocked = activePackages.entries
                .filter { !isWhitelisted(it.key, context) }
                .maxByOrNull { it.value }
            if (activeBlocked != null) {
                return activeBlocked.key
            }

            if (lastForegroundApp.isNotEmpty()) {
                return lastForegroundApp
            }

            // 2차 전략: queryUsageStats 에서 최근 30초 내 lastTimeUsed 최댓값 찾기
            val stats = usageStatsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                time - 1000 * 60,
                time
            )
            if (!stats.isNullOrEmpty()) {
                val recent = stats.maxByOrNull { it.lastTimeUsed }
                if (recent != null && recent.lastTimeUsed >= time - 30_000L) {
                    return recent.packageName
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("AppWhitelistManager", "Error detecting foreground app", e)
        }

        return ""
    }
}
