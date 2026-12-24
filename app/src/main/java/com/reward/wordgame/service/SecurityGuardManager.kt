package com.reward.wordgame.service

import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.text.TextUtils

/**
 * 앱 삭제 방지 및 설정 변조 방어 통합 관리자
 *
 * 1단계: Device Administrator (기기 관리자) - 홈/설정/스토어에서 삭제 버튼 비활성화
 * 2단계: AccessibilityService (접근성 감시) - 설정 내 강제 중지/기기 관리자 해제/권한 해제 시도 즉시 차단
 * 3단계: Device Owner (ADB 설정 시) - OS 레벨 원천 삭제 불가 (setUninstallBlocked)
 * 4단계: 보호자 설정 모드 (PIN 인증 후 3분간 일시 해제) - 부모님이 정상적으로 설정/업데이트/삭제 가능
 */
object SecurityGuardManager {

    private const val PREFS_NAME = "word_reward_security_prefs"
    private const val KEY_BYPASS_UNTIL_MS = "parent_bypass_until_ms"
    const val DEFAULT_BYPASS_MINUTES = 3

    fun getAdminComponent(context: Context): ComponentName {
        return ComponentName(context.applicationContext, WordRewardDeviceAdminReceiver::class.java)
    }

    fun isDeviceAdminActive(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        return dpm.isAdminActive(getAdminComponent(context))
    }

    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        return dpm.isDeviceOwnerApp(context.packageName)
    }

    /**
     * Device Owner 권한이 부여된 기기라면 OS 레벨 삭제 차단(setUninstallBlocked)을 즉시 적용합니다.
     */
    fun enforceDeviceOwnerUninstallBlock(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false

        return try {
            val admin = getAdminComponent(context)
            dpm.setUninstallBlocked(admin, context.packageName, true)
            true
        } catch (e: Exception) {
            AppLogger.logSystem(
                com.reward.wordgame.model.LogLevel.ERROR,
                "DEVICE_OWNER_LOCK_FAIL",
                "Device Owner 삭제 차단 적용 실패: ${e.message}"
            )
            false
        }
    }

    /**
     * 보호자 승인 하에 Device Owner 삭제 차단을 해제합니다.
     */
    fun releaseDeviceOwnerUninstallBlock(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false

        return try {
            val admin = getAdminComponent(context)
            dpm.setUninstallBlocked(admin, context.packageName, false)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun createActivateDeviceAdminIntent(context: Context): Intent {
        return Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, getAdminComponent(context))
            putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "조카가 임의로 '단어먹고 게임타임' 앱을 삭제하지 못하도록 보호합니다."
            )
        }
    }

    fun deactivateDeviceAdmin(context: Context) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return
        val admin = getAdminComponent(context)
        if (dpm.isDeviceOwnerApp(context.packageName)) {
            releaseDeviceOwnerUninstallBlock(context)
        }
        if (dpm.isAdminActive(admin)) {
            dpm.removeActiveAdmin(admin)
            AppLogger.logBlocker(
                "DEVICE_ADMIN_DEACTIVATED_BY_PARENT",
                "보호자 PIN 인증을 통해 기기 관리자 권한 해제됨"
            )
        }
    }

    fun isAccessibilityGuardEnabled(context: Context): Boolean {
        val expectedComponent = ComponentName(context, UninstallGuardAccessibilityService::class.java)
            .flattenToString()
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val service = splitter.next()
            if (service.equals(expectedComponent, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    fun isUsageStatsGranted(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun isOverlayGranted(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    /**
     * 보호자 설정 모드 활성화 (기본 3분간 접근성 삭제/설정 차단 일시 해제)
     */
    fun enableParentBypass(
        context: Context,
        durationMinutes: Int = DEFAULT_BYPASS_MINUTES,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val bypassUntil = nowMs + durationMinutes * 60_000L
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_BYPASS_UNTIL_MS, bypassUntil)
            .apply()

        AppLogger.logBlocker(
            "PARENT_BYPASS_ENABLED",
            "보호자 설정 모드 활성화 (${durationMinutes}분간 설정/삭제 차단 일시 해제)",
            mapOf("durationMinutes" to durationMinutes)
        )
    }

    fun disableParentBypass(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_BYPASS_UNTIL_MS, 0L)
            .apply()

        AppLogger.logBlocker(
            "PARENT_BYPASS_DISABLED",
            "보호자 설정 모드 종료 (삭제/설정 차단 즉시 재개)"
        )
    }

    fun isParentBypassActive(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_BYPASS_UNTIL_MS, 0L)
        return nowMs < until
    }

    fun getParentBypassRemainingSeconds(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val until = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_BYPASS_UNTIL_MS, 0L)
        val diff = until - nowMs
        return if (diff > 0) diff / 1000L else 0L
    }

    fun getDeviceOwnerAdbCommand(packageName: String = "com.reward.wordgame"): String {
        return "adb shell dpm set-device-owner $packageName/.service.WordRewardDeviceAdminReceiver"
    }
}
