package com.reward.wordgame.service

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class NativePronunciationResult(
    val score: Int,
    val isSuccess: Boolean,
    val feedback: String,
    val feedbackEmoji: String,
    val matchedSpoken: String = ""
)

/**
 * 12세 아동을 위한 발음 유사도 평가 엔진
 * - STT 다중 후보(n-best) 전체 검사
 * - 숫자 표기("8" -> "eight", "10" -> "ten") 정규화
 * - 영어 동음이의어(sea/see, one/won, eight/ate, eye/I 등) 정답 인정
 */
object PronunciationEvaluator {

    private val NUMBER_TOKEN_MAP: Map<String, String> = mapOf(
        "0" to "zero",
        "1" to "one",
        "2" to "two",
        "3" to "three",
        "4" to "four",
        "5" to "five",
        "6" to "six",
        "7" to "seven",
        "8" to "eight",
        "9" to "nine",
        "10" to "ten",
        "11" to "eleven",
        "12" to "twelve",
        "13" to "thirteen",
        "14" to "fourteen",
        "15" to "fifteen",
        "16" to "sixteen",
        "17" to "seventeen",
        "18" to "eighteen",
        "19" to "nineteen",
        "20" to "twenty",
        "30" to "thirty",
        "40" to "forty",
        "50" to "fifty",
        "60" to "sixty",
        "70" to "seventy",
        "80" to "eighty",
        "90" to "ninety",
        "100" to "hundred",
        "1000" to "thousand",
        "1st" to "first",
        "2nd" to "second",
        "3rd" to "third",
        "4th" to "fourth"
    )

    // 발음이 동일하거나 STT가 매우 자주 혼동하는 동음이의어 그룹
    private val HOMOPHONE_GROUPS: List<Set<String>> = listOf(
        setOf("one", "won"),
        setOf("two", "to", "too"),
        setOf("four", "for", "fore"),
        setOf("eight", "ate"),
        setOf("sea", "see", "c"),
        setOf("sun", "son"),
        setOf("eye", "i"),
        setOf("hear", "here"),
        setOf("wear", "where"),
        setOf("know", "no"),
        setOf("write", "right"),
        setOf("knight", "night"),
        setOf("buy", "by", "bye"),
        setOf("hour", "our"),
        setOf("flower", "flour"),
        setOf("meat", "meet"),
        setOf("week", "weak"),
        setOf("peace", "piece"),
        setOf("tail", "tale"),
        setOf("sail", "sale"),
        setOf("mail", "male"),
        setOf("pair", "pear"),
        setOf("bear", "bare"),
        setOf("deer", "dear"),
        setOf("hi", "high"),
        setOf("ant", "aunt"),
        setOf("red", "read"),
        setOf("read", "reed"),
        setOf("blue", "blew"),
        setOf("new", "knew"),
        setOf("wait", "weight"),
        setOf("road", "rode"),
        setOf("wood", "would"),
        setOf("hole", "whole"),
        setOf("through", "threw"),
        setOf("plane", "plain"),
        setOf("brake", "break"),
        setOf("weather", "whether"),
        setOf("witch", "which"),
        setOf("not", "knot"),
        setOf("bee", "be", "b"),
        setOf("in", "inn"),
        setOf("hair", "hare"),
        setOf("toe", "tow"),
        setOf("some", "sum"),
        setOf("wrap", "rap"),
        setOf("ring", "wring"),
        setOf("close", "clothes"),
        setOf("ok", "okay"),
        setOf("tv", "teevee"),
        setOf("tshirt", "teeshirt"),
        setOf("mic", "mike"),
        setOf("wifi", "whyfi"),
        setOf("flu", "flew"),
        setOf("cent", "sent", "scent"),
        setOf("steal", "steel"),
        setOf("great", "grate"),
        setOf("heal", "heel"),
        setOf("peace", "piece"),
        setOf("rain", "reign"),
        setOf("root", "route"),
        setOf("stairs", "stares"),
        setOf("waist", "waste"),
        setOf("weak", "week"),
        setOf("whose", "whos")
    )

    private val HOMOPHONE_LOOKUP: Map<String, Set<String>> = buildMap {
        for (group in HOMOPHONE_GROUPS) {
            for (word in group) {
                val existing = get(word) ?: emptySet()
                put(word, existing + group)
            }
        }
    }

    /**
     * STT가 반환한 모든 인식 후보(n-best) 중 목표 단어와 가장 잘 일치하는 결과 선택
     */
    fun evaluateCandidates(target: String, candidates: List<String>): NativePronunciationResult {
        val nonBlank = candidates.map { it.trim() }.filter { it.isNotEmpty() }
        if (nonBlank.isEmpty()) {
            return NativePronunciationResult(
                score = 0,
                isSuccess = false,
                feedback = "소리가 잘 들리지 않았어요! 마이크에 조금 더 가까이 대고 말해볼까요?",
                feedbackEmoji = "👂",
                matchedSpoken = ""
            )
        }

        var bestResult: NativePronunciationResult? = null
        for (candidate in nonBlank) {
            val result = evaluate(target, candidate)
            if (bestResult == null || result.score > bestResult.score) {
                bestResult = result
            }
            if (result.score == 100) break
        }
        return bestResult!!
    }

    fun evaluate(target: String, spoken: String): NativePronunciationResult {
        val cleanTarget = normalizeForComparison(target)
        val cleanSpoken = normalizeForComparison(spoken)

        if (cleanSpoken.isEmpty()) {
            return NativePronunciationResult(
                score = 0,
                isSuccess = false,
                feedback = "소리가 잘 들리지 않았어요! 마이크에 조금 더 가까이 대고 말해볼까요?",
                feedbackEmoji = "👂",
                matchedSpoken = spoken
            )
        }

        // 1. 정확 일치 또는 동음이의어 일치 -> 100점
        if (cleanTarget == cleanSpoken || isHomophoneMatch(cleanTarget, cleanSpoken)) {
            return NativePronunciationResult(
                score = 100,
                isSuccess = true,
                feedback = "완벽해요! 원어민처럼 발음했어요! 🌟",
                feedbackEmoji = "👑",
                matchedSpoken = spoken
            )
        }

        // 2. 문장/구 속에서 목표 단어가 그대로 포함된 경우 (예: "the apple", "a dog")
        val spokenTokens = normalizeTokens(spoken)
        if (!target.trim().contains(" ") &&
            spokenTokens.any { it == cleanTarget || isHomophoneMatch(cleanTarget, it) }
        ) {
            return NativePronunciationResult(
                score = 95,
                isSuccess = true,
                feedback = "아주 정확하게 발음했어요! 🌟",
                feedbackEmoji = "👑",
                matchedSpoken = spoken
            )
        }

        // 3. 문자열 편집거리 + 동음이의어 후보 중 최고 유사도 계산
        val equivalents = HOMOPHONE_LOOKUP[cleanTarget] ?: setOf(cleanTarget)
        var bestSimilarity = 0.0
        for (eq in equivalents) {
            val sim = similarity(eq, cleanSpoken)
            if (sim > bestSimilarity) bestSimilarity = sim
            // 부분 토큰 비교 (예: 긴 발화 중 목표 단어)
            for (tok in spokenTokens) {
                val tokSim = similarity(eq, tok)
                if (tokSim > bestSimilarity) bestSimilarity = tokSim
            }
        }

        val score = (bestSimilarity * 100).toInt().coerceIn(0, 100)

        return when {
            score >= 70 -> NativePronunciationResult(
                score = score,
                isSuccess = true,
                feedback = "참 잘했어요! 자신감 있게 아주 잘 말했어요! 👍",
                feedbackEmoji = "🎉",
                matchedSpoken = spoken
            )
            score >= 55 -> NativePronunciationResult(
                score = score,
                isSuccess = true,
                feedback = "거의 맞았어요! 아주 좋은 시도예요! 한 번 더 따라 읽으면 완벽해져요 ✨",
                feedbackEmoji = "✨",
                matchedSpoken = spoken
            )
            else -> NativePronunciationResult(
                score = score,
                isSuccess = false,
                feedback = "괜찮아요! 발음 듣기(🔊)를 다시 듣고 천천히 한 번 더 말해봐요!",
                feedbackEmoji = "💪",
                matchedSpoken = spoken
            )
        }
    }

    internal fun normalizeTokens(raw: String): List<String> {
        val tokens = raw.trim()
            .lowercase(Locale.US)
            .replace("-", " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

        return tokens.mapNotNull { token ->
            val alnum = token.filter { it in 'a'..'z' || it in '0'..'9' }
            if (alnum.isEmpty()) return@mapNotNull null
            val mapped = NUMBER_TOKEN_MAP[alnum] ?: alnum.filter { it in 'a'..'z' }
            mapped.ifEmpty { null }
        }
    }

    internal fun normalizeForComparison(raw: String): String {
        val tokens = normalizeTokens(raw)
        return tokens.joinToString("")
    }

    private fun isHomophoneMatch(a: String, b: String): Boolean {
        val group = HOMOPHONE_LOOKUP[a] ?: return false
        return b in group
    }

    private fun similarity(s1: String, s2: String): Double {
        if (s1.isEmpty() || s2.isEmpty()) return 0.0
        val distance = levenshtein(s1, s2)
        val maxLen = max(s1.length, s2.length)
        return max(0.0, 1.0 - distance.toDouble() / maxLen)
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
