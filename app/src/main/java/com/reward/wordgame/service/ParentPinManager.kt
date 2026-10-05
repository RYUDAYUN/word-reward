package com.reward.wordgame.service

import android.content.Context

/**
 * 부모님/보호자 전용 PIN 관리자
 * - 12세 조카가 유추할 수 없도록 예측 불가능한 6자리 난수로 고정(하드코딩)
 */
class ParentPinManager(context: Context) {

    companion object {
        // 유추 불가능한 6자리 보안 난수 PIN
        const val MASTER_PIN = "971396"
    }

    fun getPin(): String {
        return MASTER_PIN
    }

    fun verifyPin(inputPin: String): Boolean {
        return MASTER_PIN == inputPin.trim()
    }
}
