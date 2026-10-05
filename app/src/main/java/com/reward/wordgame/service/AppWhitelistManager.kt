package com.reward.wordgame.service

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build

/**
 * 앱 감지 및 화이트리스트 필터 관리자
 * 전화, 문자, 카카오톡, 시스템 런처, 우리 앱은 절대 차단하지 않음!
 */
object AppWhitelistManager {

    private val WHITELIST_PACKAGES = setOf(
        // 단어 앱 자체
        "com.reward.wordgame",

        // 전화 / 다이얼러
        "com.samsung.android.dialer",
        "com.google.android.dialer",
        "com.android.phone",
        "com.android.server.telecom",

        // 메신저 (카카오톡, 문자)
        "com.kakao.talk",
        "com.samsung.android.messaging",
        "com.google.android.apps.messaging",
        "com.android.mms",

        // 시스템 런처 및 설정 (설정 차단 시 휴대폰 먹통 방지)
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher",
        "com.android.launcher3",
        "com.android.settings",
        "com.android.systemui"
    )

    fun isWhitelisted(packageName: String): Boolean {
        if (packageName.isEmpty()) return true
        return WHITELIST_PACKAGES.contains(packageName)
    }

    /**
     * 현재 사용자가 보고 있는 최상단(Foreground) 앱 패키지명 감지
     * - 최신 UsageEvents 역순 탐색
     * - 미검출 시 queryUsageStats 최종 사용 시각 기준 fallback
     */
    fun getForegroundApp(context: Context): String {
        try {
            val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val time = System.currentTimeMillis()

            // 1차 전략: 최근 30초 내 UsageEvents 에서 최신 ACTIVITY_RESUMED 탐색
            val usageEvents = usageStatsManager.queryEvents(time - 1000 * 30, time)
            val event = UsageEvents.Event()
            var lastForegroundApp = ""
            var lastEventTime = 0L

            while (usageEvents.hasNextEvent()) {
                usageEvents.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    if (event.timeStamp >= lastEventTime) {
                        lastForegroundApp = event.packageName
                        lastEventTime = event.timeStamp
                    }
                }
            }

            if (lastForegroundApp.isNotEmpty()) {
                return lastForegroundApp
            }

            // 2차 전략: queryUsageStats 에서 lastTimeUsed 최댓값 찾기
            val stats = usageStatsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                time - 1000 * 60,
                time
            )
            if (!stats.isNullOrEmpty()) {
                val recent = stats.maxByOrNull { it.lastTimeUsed }
                if (recent != null && recent.lastTimeUsed > 0) {
                    return recent.packageName
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("AppWhitelistManager", "Error detecting foreground app", e)
        }

        return ""
    }
}
