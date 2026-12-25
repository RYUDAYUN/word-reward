package com.reward.wordgame.service

/**
 * 아동의 무지성 연타(찍기)를 원천 차단하고, 소리를 듣고 차분히 풀도록 유도하는 터치 페이스 가드.
 *
 * 실제 단말 사용 패턴 분석 기반 설계:
 * - 예문/보너스 퍼즐에서 70~150ms 간격으로 서로 다른 조각을 연속 훑는 브루트포스 연타 차단
 * - 동일 조각의 미세 터치 바운스(<150ms)만 중복 터치로 조용히 무시 (서로 다른 조각 연타는 즉시 차단)
 * - 정답 탭 직후의 단발성 실수는 연타로 오탐하지 않음
 * - 일반 오답 시 짧은 생각 쿨다운(800ms), 연타/성급한 재오답 시 진정 쿨다운(2000ms) 적용
 * - 한 문제에서 연타가 반복(2회 누적)되면 퍼즐을 초기화하고 조각을 재셔플하도록 신호 반환
 */
class TapPaceGuard {

    companion object {
        const val SAME_TARGET_DEBOUNCE_MS = 150L         // 동일 버튼 미세 중복 터치(바운스) 무시
        const val INITIAL_LISTENING_GUARD_MS = 1000L     // 듣기 4지선다: 원어민 발음 청취 보호
        const val INITIAL_SENTENCE_GUARD_MS = 800L       // 예문/보너스 어순 퍼즐: 발음·문장 읽기 보호
        const val INITIAL_READING_GUARD_MS = 600L        // 읽기/빈칸 4지선다·철자: 화면 읽기 보호
        const val NORMAL_MISTAKE_COOLDOWN_MS = 800L      // 일반 오답 후 짧은 생각 대기
        const val RAPID_REPEAT_MISTAKE_WINDOW_MS = 1600L // 직전 오답 후 1.6초 내 재오답 = 성급한 찍기
        const val SPAM_CALMDOWN_COOLDOWN_MS = 2000L      // 연타/찍기 감지 시 진정 쿨다운
        const val SPAM_RESET_THRESHOLD = 2               // 연타 2회 누적 시 퍼즐 리셋 & 재셔플
        const val WORD_CARD_MIN_STUDY_MS = 2500L         // 단어 카드 최소 학습 노출 시간
        const val SCAFFOLDING_MIN_VIEW_MS = 2500L        // 2회 오답 재확인 팝업 최소 열람 시간
    }

    sealed class TapCheckResult {
        object Allowed : TapCheckResult()
        object IgnoredBounce : TapCheckResult()
        data class BlockedInitialGuard(val remainingMs: Long) : TapCheckResult()
        data class BlockedCooldown(
            val remainingMs: Long,
            val escalatedToSpam: Boolean,
            val shouldResetPuzzle: Boolean,
            val totalSpamCount: Int
        ) : TapCheckResult()
    }

    data class WrongTapOutcome(
        val isSpam: Boolean,
        val cooldownMs: Long,
        val consecutiveMistakes: Int,
        val totalSpamCount: Int,
        val shouldResetPuzzle: Boolean,
        val intervalSinceLastMistakeMs: Long
    )

    private var initialGuardUntilMs: Long = 0L
    private var cooldownUntilMs: Long = 0L
    private var lastTapTimeMs: Long = 0L
    private var lastTapTargetId: String = ""
    private var lastMistakeTimeMs: Long = 0L
    private var cooldownSpamRecorded: Boolean = false
    private var spamSinceLastReset: Int = 0

    var consecutiveMistakes: Int = 0
        private set

    var rapidSpamCount: Int = 0
        private set

    fun reset(nowMs: Long, initialGuardMs: Long = 0L, preserveStats: Boolean = false) {
        initialGuardUntilMs = if (initialGuardMs > 0L) nowMs + initialGuardMs else 0L
        cooldownUntilMs = 0L
        lastTapTimeMs = 0L
        lastTapTargetId = ""
        lastMistakeTimeMs = 0L
        cooldownSpamRecorded = false
        consecutiveMistakes = 0
        if (!preserveStats) {
            rapidSpamCount = 0
            spamSinceLastReset = 0
        }
    }

    /**
     * 연타 누적으로 퍼즐을 초기화·재셔플한 직후 호출:
     * 누적 연타 기록은 유지하면서 진정 쿨다운을 즉시 적용해 재셔플 직후 광클을 방지합니다.
     */
    fun resetAfterSpamReset(nowMs: Long, cooldownMs: Long = SPAM_CALMDOWN_COOLDOWN_MS) {
        initialGuardUntilMs = 0L
        cooldownUntilMs = nowMs + cooldownMs
        lastTapTimeMs = nowMs
        lastTapTargetId = ""
        lastMistakeTimeMs = nowMs
        cooldownSpamRecorded = true
        consecutiveMistakes = 0
        spamSinceLastReset = 0
    }

    fun checkTap(targetId: String, nowMs: Long): TapCheckResult {
        // 1. 정확히 같은 버튼/조각의 150ms 미만 미세 바운스만 조용히 무시
        //    (서로 다른 조각을 70~150ms 간격으로 훑는 연타는 차단 대상!)
        if (targetId.isNotEmpty() &&
            targetId == lastTapTargetId &&
            lastTapTimeMs > 0L &&
            (nowMs - lastTapTimeMs) < SAME_TARGET_DEBOUNCE_MS
        ) {
            return TapCheckResult.IgnoredBounce
        }

        // 2. 문제 진입 직후 발음 청취/문장 읽기 보호 구간
        if (nowMs < initialGuardUntilMs) {
            return TapCheckResult.BlockedInitialGuard(initialGuardUntilMs - nowMs)
        }

        // 3. 오답 후 생각 대기 또는 연타 진정 쿨다운 구간
        if (nowMs < cooldownUntilMs) {
            lastTapTimeMs = nowMs
            lastTapTargetId = targetId

            if (!cooldownSpamRecorded) {
                cooldownSpamRecorded = true
                rapidSpamCount++
                spamSinceLastReset++
                lastMistakeTimeMs = nowMs
                cooldownUntilMs = nowMs + SPAM_CALMDOWN_COOLDOWN_MS
                val shouldReset = spamSinceLastReset >= SPAM_RESET_THRESHOLD
                if (shouldReset) {
                    spamSinceLastReset = 0
                }
                return TapCheckResult.BlockedCooldown(
                    remainingMs = SPAM_CALMDOWN_COOLDOWN_MS,
                    escalatedToSpam = true,
                    shouldResetPuzzle = shouldReset,
                    totalSpamCount = rapidSpamCount
                )
            }

            return TapCheckResult.BlockedCooldown(
                remainingMs = cooldownUntilMs - nowMs,
                escalatedToSpam = false,
                shouldResetPuzzle = false,
                totalSpamCount = rapidSpamCount
            )
        }

        lastTapTimeMs = nowMs
        lastTapTargetId = targetId
        return TapCheckResult.Allowed
    }

    /**
     * 정답 탭 시 호출: 연속 오답 및 직전 오답 시각을 초기화해
     * 정답 직후의 단발성 실수가 연타로 오탐되지 않게 합니다.
     */
    fun recordCorrectTap() {
        consecutiveMistakes = 0
        lastMistakeTimeMs = 0L
        cooldownUntilMs = 0L
        cooldownSpamRecorded = false
    }

    fun recordWrongTap(nowMs: Long): WrongTapOutcome {
        consecutiveMistakes++
        val interval = if (lastMistakeTimeMs > 0L) nowMs - lastMistakeTimeMs else 9999L
        val isSpam = lastMistakeTimeMs > 0L && interval < RAPID_REPEAT_MISTAKE_WINDOW_MS
        lastMistakeTimeMs = nowMs
        cooldownSpamRecorded = false

        var shouldReset = false
        val cooldownMs = if (isSpam) {
            rapidSpamCount++
            spamSinceLastReset++
            if (spamSinceLastReset >= SPAM_RESET_THRESHOLD) {
                shouldReset = true
                spamSinceLastReset = 0
            }
            SPAM_CALMDOWN_COOLDOWN_MS
        } else {
            NORMAL_MISTAKE_COOLDOWN_MS
        }
        cooldownUntilMs = nowMs + cooldownMs

        return WrongTapOutcome(
            isSpam = isSpam,
            cooldownMs = cooldownMs,
            consecutiveMistakes = consecutiveMistakes,
            totalSpamCount = rapidSpamCount,
            shouldResetPuzzle = shouldReset,
            intervalSinceLastMistakeMs = interval
        )
    }

    fun isCoolingDown(nowMs: Long): Boolean = nowMs < cooldownUntilMs || nowMs < initialGuardUntilMs
}
