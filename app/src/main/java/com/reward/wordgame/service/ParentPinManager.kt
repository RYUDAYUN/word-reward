package com.reward.wordgame.service

import android.content.Context

/**
 * 부모님/보호자 전용 PIN 관리자
 * - 초기 기본값은 유추 불가능한 6자리 PIN("971396")
 * - 보호자 대시보드에서 6자리 PIN 변경 지원
 * - 5회 연속 오입력 시 30초 입력 제한(무차별 대입 방어)
 */
class ParentPinManager(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        const val MASTER_PIN = "971396"
        private const val PREFS_NAME = "word_reward_pin_prefs"
        private const val KEY_CUSTOM_PIN = "custom_parent_pin"
        private const val KEY_FAILED_COUNT = "pin_failed_count"
        private const val KEY_LOCKOUT_UNTIL_MS = "pin_lockout_until_ms"
        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_DURATION_MS = 30_000L
    }

    fun getPin(): String {
        val saved = prefs.getString(KEY_CUSTOM_PIN, null)
        return if (saved != null && saved.length == 6 && saved.all { it.isDigit() }) {
            saved
        } else {
            MASTER_PIN
        }
    }

    fun isLockedOut(nowMs: Long = System.currentTimeMillis()): Boolean {
        return getLockoutRemainingSeconds(nowMs) > 0
    }

    fun getLockoutRemainingSeconds(nowMs: Long = System.currentTimeMillis()): Long {
        val until = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        val diff = until - nowMs
        return if (diff > 0L) (diff + 999L) / 1000L else 0L
    }

    fun verifyPin(inputPin: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (isLockedOut(nowMs)) return false
        val matched = getPin() == inputPin.trim()
        if (matched) {
            prefs.edit()
                .putInt(KEY_FAILED_COUNT, 0)
                .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
                .apply()
        } else {
            val fails = prefs.getInt(KEY_FAILED_COUNT, 0) + 1
            val editor = prefs.edit()
            if (fails >= MAX_FAILED_ATTEMPTS) {
                editor.putInt(KEY_FAILED_COUNT, 0)
                editor.putLong(KEY_LOCKOUT_UNTIL_MS, nowMs + LOCKOUT_DURATION_MS)
            } else {
                editor.putInt(KEY_FAILED_COUNT, fails)
            }
            editor.apply()
        }
        return matched
    }

    fun updatePin(newPin: String): Boolean {
        val cleaned = newPin.trim()
        if (cleaned.length != 6 || !cleaned.all { it.isDigit() }) return false
        prefs.edit().putString(KEY_CUSTOM_PIN, cleaned).apply()
        return true
    }
}
