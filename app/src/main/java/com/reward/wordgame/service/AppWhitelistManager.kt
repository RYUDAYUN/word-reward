package com.reward.wordgame.service

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telecom.TelecomManager

/**
 * 앱 감지 및 화이트리스트 필터 관리자
 * 전화, 문자, 카카오톡, 시스템 런처, 우리 앱은 절대 차단하지 않음!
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
        "com.skt.prod.dialer",          // SKT T전화
        "com.kt.service.cs",            // KT
        "com.whowho.android",           // 후후 (전화 수신 화면)
        "com.android.emergency",        // 긴급 SOS / 긴급 전화
        "com.sec.android.app.callsetting", // 통화 설정

        // 메신저 (카카오톡, 문자)
        "com.kakao.talk",
        "com.samsung.android.messaging",
        "com.google.android.apps.messaging",
        "com.android.mms",

        // 시스템 런처 및 설정 (설정 차단 시 휴대폰 먹통 방지 — 삭제/보안 설정은 접근성 서비스가 정밀 차단)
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

        // 시스템 기본 다이얼러 동적 감지 (제조사 및 서드파티 기본 전화 앱 지원)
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
