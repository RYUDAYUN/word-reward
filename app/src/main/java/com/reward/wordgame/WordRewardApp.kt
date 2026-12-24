package com.reward.wordgame

import android.app.Application
import com.reward.wordgame.model.LogLevel
import com.reward.wordgame.service.AppLogger

class WordRewardApp : Application() {

    override fun onCreate() {
        super.onCreate()

        // 1. 앱 전체 로거 초기화 (오래된 로그 자동 정리 포함)
        AppLogger.init(this)
        AppLogger.logSystem(
            LogLevel.INFO,
            "APP_STARTUP",
            "WordReward 앱 프로세스 시작됨 (보관 정책: ${AppLogger.getRetentionDays()}일)"
        )

        // 2. 비정상 크래시 감지 및 로그 DB 영속화 핸들러
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                AppLogger.logSystem(
                    LogLevel.ERROR,
                    "UNCAUGHT_CRASH",
                    "처리되지 않은 치명적 예외 발생: ${throwable.message}",
                    mapOf("thread" to thread.name),
                    throwable
                )
                // 잠시 비동기 큐가 파일에 쓸 수 있도록 대기
                Thread.sleep(300)
            } catch (e: Exception) {
                e.printStackTrace()
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}
