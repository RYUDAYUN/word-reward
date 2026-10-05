package com.reward.wordgame.service

import kotlin.math.max
import kotlin.math.min

data class NativePronunciationResult(
    val score: Int,
    val isSuccess: Boolean,
    val feedback: String,
    val feedbackEmoji: String
)

/**
 * 12세 조카를 위한 친절한 발음 유사도 평가 엔진
 */
object PronunciationEvaluator {

    fun evaluate(target: String, spoken: String): NativePronunciationResult {
        val cleanTarget = target.trim().lowercase().filter { it in 'a'..'z' }
        val cleanSpoken = spoken.trim().lowercase().filter { it in 'a'..'z' }

        if (cleanSpoken.isEmpty()) {
            return NativePronunciationResult(
                score = 0,
                isSuccess = false,
                feedback = "소리가 잘 들리지 않았어요! 마이크에 조금 더 가까이 대고 말해볼까요?",
                feedbackEmoji = "👂"
            )
        }

        if (cleanTarget == cleanSpoken) {
            return NativePronunciationResult(
                score = 100,
                isSuccess = true,
                feedback = "완벽해요! 원어민처럼 발음했어요! 🌟",
                feedbackEmoji = "👑"
            )
        }

        val distance = levenshtein(cleanTarget, cleanSpoken)
        val maxLen = max(cleanTarget.length, cleanSpoken.length)
        val similarity = max(0.0, 1.0 - distance.toDouble() / maxLen)
        val score = (similarity * 100).toInt()

        return when {
            score >= 70 -> NativePronunciationResult(
                score = score,
                isSuccess = true,
                feedback = "참 잘했어요! 자신감 있게 아주 잘 말했어요! 👍",
                feedbackEmoji = "🎉"
            )
            score >= 50 -> NativePronunciationResult(
                score = score,
                isSuccess = true, // 50점 이상도 따뜻하게 통과
                feedback = "정말 아깝다! 거의 맞았어요! 한 번만 더 연습해볼까요?",
                feedbackEmoji = "✨"
            )
            else -> NativePronunciationResult(
                score = score,
                isSuccess = false,
                feedback = "괜찮아요! 발음 듣기(🔊)를 다시 듣고 한 번 더 외쳐봐요!",
                feedbackEmoji = "💪"
            )
        }
    }

    private fun levenshtein(s1: String, s2: String): Int {
        val m = s1.length
        val n = s2.length
        val dp = Array(m + 1) { IntArray(n + 1) }

        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j

        for (i in 1..m) {
            for (j in 1..n) {
                dp[i][j] = if (s1[i - 1] == s2[j - 1]) {
                    dp[i - 1][j - 1]
                } else {
                    1 + min(dp[i - 1][j], min(dp[i][j - 1], dp[i - 1][j - 1]))
                }
            }
        }
        return dp[m][n]
    }
}
