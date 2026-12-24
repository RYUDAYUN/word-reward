package com.reward.wordgame.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.reward.wordgame.model.LogLevel

/**
 * 스마트폰 재부팅 완료(잠금 해제 후) 또는 앱 업데이트 직후 감시 서비스와 삭제 방지 정책을 자동 재가동합니다.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            try {
                SecurityGuardManager.enforceDeviceOwnerUninstallBlock(context)
                AppBlockerService.start(context)
                AppLogger.logBlocker(
                    "BOOT_SERVICE_RESTARTED",
                    "기기 재부팅/업데이트 감지로 보호 서비스 자동 재기동 ($action)"
                )
            } catch (e: Exception) {
                AppLogger.logSystem(
                    LogLevel.ERROR,
                    "BOOT_SERVICE_RESTART_FAIL",
                    "재부팅 후 보호 서비스 자동 재기동 실패: ${e.message}",
                    throwable = e
                )
            }
        }
    }
}
