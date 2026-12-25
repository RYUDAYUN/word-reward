package com.reward.wordgame

import com.reward.wordgame.service.TapPaceGuard
import com.reward.wordgame.service.TapPaceGuard.TapCheckResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapPaceGuardTest {

    @Test
    fun blocksInitialGuardWindowAndAllowsAfter() {
        val guard = TapPaceGuard()
        guard.reset(nowMs = 1000L, initialGuardMs = TapPaceGuard.INITIAL_LISTENING_GUARD_MS)

        val blocked = guard.checkTap("choice_0", 1300L)
        assertTrue(blocked is TapCheckResult.BlockedInitialGuard)
        assertEquals(700L, (blocked as TapCheckResult.BlockedInitialGuard).remainingMs)
        assertEquals(0, guard.rapidSpamCount)

        val allowed = guard.checkTap("choice_0", 2000L)
        assertEquals(TapCheckResult.Allowed, allowed)
    }

    @Test
    fun ignoresSameTargetBounceButCatchesDifferentTargetSweepSpam() {
        val guard = TapPaceGuard()
        guard.reset(nowMs = 0L, initialGuardMs = 0L)

        // 첫 오답 클릭 (t=1000) -> 800ms 일반 쿨다운
        assertEquals(TapCheckResult.Allowed, guard.checkTap("piece_0", 1000L))
        val firstWrong = guard.recordWrongTap(1000L)
        assertFalse(firstWrong.isSpam)
        assertEquals(TapPaceGuard.NORMAL_MISTAKE_COOLDOWN_MS, firstWrong.cooldownMs)

        // 80ms 뒤 정확히 같은 조각 미세 바운스 -> 연타 오탐 없이 조용히 무시
        assertEquals(TapCheckResult.IgnoredBounce, guard.checkTap("piece_0", 1080L))
        assertEquals(0, guard.rapidSpamCount)

        // 106ms 뒤 서로 다른 조각 훑기(실제 단말 연타 패턴) -> 즉시 차단 + 연타 1회 감지 + 2초 진정 쿨다운
        val sweep = guard.checkTap("piece_1", 1106L)
        assertTrue(sweep is TapCheckResult.BlockedCooldown)
        val sweepBlocked = sweep as TapCheckResult.BlockedCooldown
        assertTrue(sweepBlocked.escalatedToSpam)
        assertFalse(sweepBlocked.shouldResetPuzzle)
        assertEquals(TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS, sweepBlocked.remainingMs)
        assertEquals(1, guard.rapidSpamCount)

        // 같은 2초 진정 쿨다운 중 추가 클릭은 차단하되 카운트 중복 증가 없음
        val extraDuringCalm = guard.checkTap("piece_2", 1250L)
        assertTrue(extraDuringCalm is TapCheckResult.BlockedCooldown)
        assertFalse((extraDuringCalm as TapCheckResult.BlockedCooldown).escalatedToSpam)
        assertEquals(1, guard.rapidSpamCount)
    }

    @Test
    fun secondSpamTapTriggersPuzzleResetAndPreservesTotalSpamCount() {
        val guard = TapPaceGuard()
        guard.reset(nowMs = 0L, initialGuardMs = 0L)

        // 1회차 오답 + 쿨다운 중 다른 조각 연타 -> rapidSpamCount = 1
        assertEquals(TapCheckResult.Allowed, guard.checkTap("piece_0", 1000L))
        guard.recordWrongTap(1000L)
        val spam1 = guard.checkTap("piece_1", 1200L) as TapCheckResult.BlockedCooldown
        assertTrue(spam1.escalatedToSpam)
        assertFalse(spam1.shouldResetPuzzle)
        assertEquals(1, guard.rapidSpamCount)

        // 2초 진정 쿨다운(t=3200) 종료 후 다시 오답(t=3500) -> 쿨다운 중 또 연타(t=3700) -> 퍼즐 리셋 트리거!
        assertEquals(TapCheckResult.Allowed, guard.checkTap("piece_2", 3500L))
        val wrongAfterCalm = guard.recordWrongTap(3500L)
        assertFalse(wrongAfterCalm.isSpam) // 직전 연타(1200)로부터 2300ms 경과

        val spam2 = guard.checkTap("piece_3", 3700L) as TapCheckResult.BlockedCooldown
        assertTrue(spam2.escalatedToSpam)
        assertTrue(spam2.shouldResetPuzzle)
        assertEquals(2, guard.rapidSpamCount)

        // 퍼즐 리셋 후에도 누적 연타 기록은 유지되고 즉시 2초 쿨다운 적용
        guard.resetAfterSpamReset(nowMs = 3700L)
        assertEquals(2, guard.rapidSpamCount)
        assertTrue(guard.isCoolingDown(4500L))
        assertFalse(guard.isCoolingDown(5700L))
    }

    @Test
    fun honestSingleMistakeRightAfterFastCorrectTapIsNotSpam() {
        val guard = TapPaceGuard()
        guard.reset(nowMs = 0L, initialGuardMs = 0L)

        // 빠르게 정답 A, P 입력 (300ms 간격)
        assertEquals(TapCheckResult.Allowed, guard.checkTap("spell_0", 1000L))
        guard.recordCorrectTap()
        assertEquals(TapCheckResult.Allowed, guard.checkTap("spell_1", 1300L))
        guard.recordCorrectTap()

        // 300ms 뒤 단발성 오답 E 입력 -> 직전 오답이 없으므로 연타 아님!
        assertEquals(TapCheckResult.Allowed, guard.checkTap("spell_2", 1600L))
        val mistake = guard.recordWrongTap(1600L)
        assertFalse(mistake.isSpam)
        assertEquals(0, guard.rapidSpamCount)
        assertEquals(TapPaceGuard.NORMAL_MISTAKE_COOLDOWN_MS, mistake.cooldownMs)
    }

    @Test
    fun rapidRepeatMistakeAfterCooldownTriggersSpam() {
        val guard = TapPaceGuard()
        guard.reset(nowMs = 0L, initialGuardMs = 0L)

        // t=1000 오답 #1 -> 800ms 쿨다운 (t=1800 해제)
        assertEquals(TapCheckResult.Allowed, guard.checkTap("piece_0", 1000L))
        assertFalse(guard.recordWrongTap(1000L).isSpam)

        // 쿨다운 풀리자마자(t=2000, 직전 오답 후 1000ms < 1600ms) 바로 또 오답 -> 성급한 찍기 감지!
        assertEquals(TapCheckResult.Allowed, guard.checkTap("piece_1", 2000L))
        val rapidRepeat = guard.recordWrongTap(2000L)
        assertTrue(rapidRepeat.isSpam)
        assertEquals(1, guard.rapidSpamCount)
        assertEquals(TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS, rapidRepeat.cooldownMs)
    }
}
