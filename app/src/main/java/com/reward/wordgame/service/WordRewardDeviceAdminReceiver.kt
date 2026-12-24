package com.reward.wordgame.service

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import com.reward.wordgame.ui.LockOverlayActivity

/**
 * 1단계 삭제 방지: 기기 관리자 (Device Administrator) 리시버
 * - 활성화 시 홈 화면/설정/플레이스토어에서의 일반 앱 삭제가 차단됨
 * - Device Owner로 등록된 경우 OS 레벨 setUninstallBlocked까지 자동 적용
 */
class WordRewardDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        SecurityGuardManager.enforceDeviceOwnerUninstallBlock(context)
        AppLogger.logBlocker(
            "DEVICE_ADMIN_ENABLED",
            "기기 관리자 삭제 방지 기능 활성화 완료"
        )
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        if (!SecurityGuardManager.isParentBypassActive(context)) {
            AppLogger.logBlocker(
                "DEVICE_ADMIN_DISABLE_ATTEMPT",
                "보호자 승인 없이 기기 관리자 해제 시도 감지됨!"
            )
            // 즉시 경고 잠금 화면 띄우기 시도
            try {
                val lockIntent = Intent(context, LockOverlayActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(LockOverlayActivity.EXTRA_TAMPER_BLOCK, true)
                    putExtra(
                        LockOverlayActivity.EXTRA_TAMPER_REASON,
                        "기기 관리자 해제는 보호자 PIN 인증 후 '보호자 설정 모드'에서만 가능합니다."
                    )
                }
                context.startActivity(lockIntent)
            } catch (_: Exception) {
                // 백그라운드 액티비티 제한 환경에서는 경고 메시지로 방어
            }
            return "⚠️ 경고: 보호자 승인 없이 앱 삭제 방지를 해제할 수 없습니다. 해제 시도가 기록됩니다."
        }
        return "보호자 설정 모드에서 기기 관리자를 해제합니다."
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        AppLogger.logBlocker(
            "DEVICE_ADMIN_DISABLED",
            "기기 관리자 삭제 방지 기능 해제됨 (보호자모드=${SecurityGuardManager.isParentBypassActive(context)})"
        )
    }
}
