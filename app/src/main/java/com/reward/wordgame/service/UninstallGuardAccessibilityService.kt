package com.reward.wordgame.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.reward.wordgame.ui.LockOverlayActivity

/**
 * 2단계 삭제/우회 방지: 접근성 기반 실시간 설정 변조 차단 서비스
 *
 * 아래 화면 진입 시 즉시 홈으로 튕겨내고 잠금 화면을 띄웁니다:
 * - 설정 > 애플리케이션 > 단어먹고 게임타임 (삭제 / 강제 중지 / 데이터 삭제)
 * - 설정 > 보안 > 기기 관리자 앱 (기기 관리자 해제 시도)
 * - 설정 > 접근성 / 사용 정보 접근 / 다른 앱 위에 표시에서 우리 앱 권한 해제 시도
 * - 설정 > 일반 > 날짜 및 시간 (시스템 시계 조작을 통한 자정 리셋/스트릭 악용 차단)
 * - 패키지 설치 프로그램의 앱 제거 확인 팝업
 * - 플레이스토어 / 갤럭시스토어의 우리 앱 제거 화면
 */
class UninstallGuardAccessibilityService : AccessibilityService() {

    enum class BlockReason(val userMessage: String) {
        UNINSTALL_DIALOG("앱 삭제 시도가 감지되어 차단되었습니다.\n보호자 PIN 인증이 필요합니다."),
        APP_SETTINGS_TAMPER("앱 정보/권한 변경 시도가 감지되어 차단되었습니다.\n보호자 설정 모드에서만 변경할 수 있습니다."),
        DEVICE_ADMIN_SCREEN("기기 관리자 설정 변경 시도가 감지되어 차단되었습니다.\n보호자 PIN 인증이 필요합니다."),
        STORE_UNINSTALL("스토어에서의 앱 제거 시도가 감지되어 차단되었습니다.\n보호자 PIN 인증이 필요합니다."),
        DATE_TIME_TAMPER("날짜 및 시간 설정 변경 시도가 감지되어 차단되었습니다.\n시간 변경은 보호자 PIN 인증이 필요합니다.")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastBlockTimeMs = 0L
    private var lastInspectTimeMs = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        if (SecurityGuardManager.isParentBypassActive(this)) return

        val pkg = event.packageName?.toString() ?: return
        if (!isMonitoredPackage(pkg)) return

        val now = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            now - lastInspectTimeMs < 150L
        ) {
            return
        }
        lastInspectTimeMs = now

        val root = rootInActiveWindow ?: return
        val collectedTexts = mutableListOf<String>()
        collectVisibleTexts(root, collectedTexts, maxNodes = 120)

        val reason = shouldBlockScreen(pkg, collectedTexts) ?: return

        if (now - lastBlockTimeMs < 1000L) return
        lastBlockTimeMs = now

        AppLogger.logBlocker(
            "TAMPER_ATTEMPT_BLOCKED",
            "삭제/설정 변조 시도 차단: ${reason.name} (패키지: $pkg)",
            mapOf("reason" to reason.name, "package" to pkg)
        )

        performGlobalAction(GLOBAL_ACTION_HOME)

        mainHandler.postDelayed({
            try {
                val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(LockOverlayActivity.EXTRA_TAMPER_BLOCK, true)
                    putExtra(LockOverlayActivity.EXTRA_TAMPER_REASON, reason.userMessage)
                    putExtra("BLOCKED_PACKAGE", pkg)
                }
                startActivity(lockIntent)
            } catch (e: Exception) {
                android.util.Log.e("UninstallGuardService", "Failed to launch LockOverlayActivity", e)
            }
        }, 250L)
    }

    override fun onInterrupt() {
        // No-op
    }

    private fun collectVisibleTexts(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        maxNodes: Int
    ) {
        if (node == null || out.size >= maxNodes) return

        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= maxNodes) break
            val child = node.getChild(i)
            if (child != null) {
                collectVisibleTexts(child, out, maxNodes)
            }
        }
    }

    companion object {
        private val MONITORED_PACKAGES = setOf(
            "com.android.settings",
            "com.samsung.android.settings",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.samsung.android.packageinstaller",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.vending",
            "com.sec.android.app.samsungapps"
        )

        private val APP_IDENTIFIERS = listOf(
            "단어먹고 게임타임",
            "단어먹고게임타임",
            "com.reward.wordgame",
            "삭제 방지 보호 서비스"
        )

        private val DEVICE_ADMIN_KEYWORDS = listOf(
            "기기 관리자",
            "디바이스 관리자",
            "device admin"
        )

        private val DATE_TIME_KEYWORDS = listOf(
            "날짜 및 시간",
            "시간 자동 설정",
            "날짜 및 시간 자동 설정",
            "date & time",
            "date and time",
            "set time automatically"
        )

        private val UNINSTALL_ACTION_KEYWORDS = listOf(
            "제거",
            "삭제",
            "uninstall"
        )

        fun isMonitoredPackage(packageName: String): Boolean {
            return MONITORED_PACKAGES.contains(packageName)
        }

        fun shouldBlockScreen(packageName: String, visibleTexts: List<String>): BlockReason? {
            if (!isMonitoredPackage(packageName) || visibleTexts.isEmpty()) return null

            val combined = visibleTexts.joinToString("\n")
            val combinedLower = combined.lowercase()

            val mentionsOurApp = APP_IDENTIFIERS.any { id ->
                combinedLower.contains(id.lowercase())
            }

            // 1. 패키지 설치 프로그램(삭제 확인 팝업)에서 우리 앱이 언급된 경우
            if (packageName.contains("packageinstaller")) {
                if (mentionsOurApp) {
                    return BlockReason.UNINSTALL_DIALOG
                }
                return null
            }

            // 2. 플레이스토어 / 갤럭시스토어에서 우리 앱의 제거 버튼이 보이는 경우
            if (packageName == "com.android.vending" || packageName == "com.sec.android.app.samsungapps") {
                val hasUninstallAction = UNINSTALL_ACTION_KEYWORDS.any { kw ->
                    combinedLower.contains(kw)
                }
                if (mentionsOurApp && hasUninstallAction) {
                    return BlockReason.STORE_UNINSTALL
                }
                return null
            }

            // 3. 시스템 설정 / 권한 컨트롤러
            if (packageName.contains("settings") || packageName.contains("permissioncontroller")) {
                // 3-A. 우리 앱 정보 / 접근성 / 사용 정보 접근 / 다른 앱 위에 표시 화면
                if (mentionsOurApp) {
                    return BlockReason.APP_SETTINGS_TAMPER
                }
                // 3-B. 기기 관리자 목록/해제 화면
                val mentionsDeviceAdmin = DEVICE_ADMIN_KEYWORDS.any { kw ->
                    combinedLower.contains(kw)
                }
                if (mentionsDeviceAdmin) {
                    return BlockReason.DEVICE_ADMIN_SCREEN
                }
                // 3-C. 날짜 및 시간 설정 화면 (자정 리셋·스트릭 조작 차단)
                val mentionsDateTime = DATE_TIME_KEYWORDS.any { kw ->
                    combinedLower.contains(kw)
                }
                if (mentionsDateTime) {
                    return BlockReason.DATE_TIME_TAMPER
                }
            }

            return null
        }
    }
}
