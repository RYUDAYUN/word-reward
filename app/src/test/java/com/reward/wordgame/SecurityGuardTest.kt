package com.reward.wordgame

import androidx.test.core.app.ApplicationProvider
import com.reward.wordgame.service.SecurityGuardManager
import com.reward.wordgame.service.UninstallGuardAccessibilityService
import com.reward.wordgame.service.UninstallGuardAccessibilityService.BlockReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SecurityGuardTest {

    @Test
    fun blocksPackageInstallerUninstallDialogForOurApp() {
        val reason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.google.android.packageinstaller",
            visibleTexts = listOf("단어먹고 게임타임", "이 앱을 제거하시겠습니까?", "취소", "확인")
        )
        assertEquals(BlockReason.UNINSTALL_DIALOG, reason)
    }

    @Test
    fun allowsPackageInstallerForOtherApps() {
        val reason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.google.android.packageinstaller",
            visibleTexts = listOf("계산기", "이 앱을 제거하시겠습니까?", "취소", "확인")
        )
        assertNull(reason)
    }

    @Test
    fun blocksSettingsAppInfoForOurApp() {
        val reason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.android.settings",
            visibleTexts = listOf("애플리케이션 정보", "단어먹고 게임타임", "강제 중지", "삭제", "저장공간")
        )
        assertEquals(BlockReason.APP_SETTINGS_TAMPER, reason)
    }

    @Test
    fun blocksSamsungSettingsDeviceAdminScreen() {
        val reason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.samsung.android.settings",
            visibleTexts = listOf("기기 관리자 앱", "내 디바이스 찾기")
        )
        assertEquals(BlockReason.DEVICE_ADMIN_SCREEN, reason)
    }

    @Test
    fun blocksAccessibilitySettingsForOurGuardService() {
        val reason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.android.settings",
            visibleTexts = listOf("설치된 앱", "단어먹고 게임타임 삭제 방지 보호 서비스", "사용 중")
        )
        assertEquals(BlockReason.APP_SETTINGS_TAMPER, reason)
    }

    @Test
    fun blocksPlayStoreUninstallForOurApp() {
        val reason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.android.vending",
            visibleTexts = listOf("단어먹고 게임타임", "제거", "열기")
        )
        assertEquals(BlockReason.STORE_UNINSTALL, reason)
    }

    @Test
    fun doesNotBlockNormalSettingsScreens() {
        val wifiReason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.android.settings",
            visibleTexts = listOf("연결", "Wi-Fi", "블루투스", "모바일 네트워크")
        )
        assertNull(wifiReason)

        val displayReason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.samsung.android.settings",
            visibleTexts = listOf("디스플레이", "밝기", "다크 모드", "화면 자동 꺼짐 시간")
        )
        assertNull(displayReason)
    }

    @Test
    fun doesNotBlockNonMonitoredAppsMentioningOurAppName() {
        val reason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.kakao.talk",
            visibleTexts = listOf("삼촌", "단어먹고 게임타임 삭제하지 마!")
        )
        assertNull(reason)
    }

    @Test
    fun parentBypassModeActivatesAndExpiresCorrectly() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val baseTime = 1_700_000_000_000L

        SecurityGuardManager.disableParentBypass(context)
        assertFalse(SecurityGuardManager.isParentBypassActive(context, baseTime))
        assertEquals(0L, SecurityGuardManager.getParentBypassRemainingSeconds(context, baseTime))

        SecurityGuardManager.enableParentBypass(context, durationMinutes = 3, nowMs = baseTime)
        assertTrue(SecurityGuardManager.isParentBypassActive(context, baseTime + 60_000L))
        assertEquals(120L, SecurityGuardManager.getParentBypassRemainingSeconds(context, baseTime + 60_000L))

        // 3분 경과 후 자동 만료
        assertFalse(SecurityGuardManager.isParentBypassActive(context, baseTime + 180_001L))
        assertEquals(0L, SecurityGuardManager.getParentBypassRemainingSeconds(context, baseTime + 180_001L))

        // 수동 즉시 해제
        SecurityGuardManager.enableParentBypass(context, durationMinutes = 3, nowMs = baseTime)
        SecurityGuardManager.disableParentBypass(context)
        assertFalse(SecurityGuardManager.isParentBypassActive(context, baseTime + 1_000L))
    }

    @Test
    fun blocksDateTimeSettingsToPreventClockTampering() {
        val koReason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.samsung.android.settings",
            visibleTexts = listOf("일반", "날짜 및 시간", "날짜 및 시간 자동 설정")
        )
        assertEquals(BlockReason.DATE_TIME_TAMPER, koReason)

        val enReason = UninstallGuardAccessibilityService.shouldBlockScreen(
            packageName = "com.android.settings",
            visibleTexts = listOf("System", "Date & time", "Set time automatically")
        )
        assertEquals(BlockReason.DATE_TIME_TAMPER, enReason)
    }

    @Test
    fun parentPinSupportsCustomUpdateAndBruteForceLockout() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pinManager = com.reward.wordgame.service.ParentPinManager(context)
        val baseTime = 1_700_000_000_000L

        assertTrue(pinManager.updatePin("246810"))
        assertFalse(pinManager.updatePin("123")) // 6자리 미만 거부
        assertTrue(pinManager.verifyPin("246810", baseTime))

        // 5회 연속 오입력 -> 30초 잠금
        repeat(5) {
            assertFalse(pinManager.verifyPin("000000", baseTime + it * 100L))
        }
        assertTrue(pinManager.isLockedOut(baseTime + 1_000L))
        assertFalse(pinManager.verifyPin("246810", baseTime + 5_000L))

        // 30초 경과 후 정상 인증 가능
        assertFalse(pinManager.isLockedOut(baseTime + 35_000L))
        assertTrue(pinManager.verifyPin("246810", baseTime + 35_000L))
    }
}
