package com.reward.wordgame

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reward.wordgame.model.Coupon
import com.reward.wordgame.model.RewardConfig
import com.reward.wordgame.service.RewardPreferencesManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RewardExchangeTest {

    private lateinit var context: Context
    private lateinit var rewardManager: RewardPreferencesManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("word_reward_app_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        rewardManager = RewardPreferencesManager(context)
    }

    @Test
    fun progressiveExchangeCostDoublesEachTime() {
        assertEquals(100, RewardConfig.getNextCoinExchangeCost(0))
        assertEquals(200, RewardConfig.getNextCoinExchangeCost(1))
        assertEquals(400, RewardConfig.getNextCoinExchangeCost(2))
        assertEquals(800, RewardConfig.getNextCoinExchangeCost(3))
    }

    @Test
    fun exchangeCoinsDoublesAndEnforcesDailyLimitOfThree() {
        val state = rewardManager.loadState()
        state.totalCoins = 2000
        state.todayEarnedMinutes = 90
        rewardManager.saveState(state)

        // 1st exchange: 100 coins -> +10 min (next: 200)
        val first = rewardManager.exchangeCoinsForBonusTime(state)
        assertTrue(first.success)
        assertFalse(first.isDailyLimitReached)
        assertEquals(100, first.spentCoins)
        assertEquals(10, first.addedMinutes)
        assertEquals(200, first.nextCost)
        assertEquals(1900, state.totalCoins)
        assertEquals(100, state.todayEarnedMinutes)

        // 2nd exchange: 200 coins -> +10 min (next: 400)
        val second = rewardManager.exchangeCoinsForBonusTime(state)
        assertTrue(second.success)
        assertFalse(second.isDailyLimitReached)
        assertEquals(200, second.spentCoins)
        assertEquals(10, second.addedMinutes)
        assertEquals(400, second.nextCost)
        assertEquals(1700, state.totalCoins)
        assertEquals(110, state.todayEarnedMinutes)

        // 3rd exchange: 400 coins -> +10 min (daily limit reached!)
        val third = rewardManager.exchangeCoinsForBonusTime(state)
        assertTrue(third.success)
        assertTrue(third.isDailyLimitReached)
        assertEquals(400, third.spentCoins)
        assertEquals(10, third.addedMinutes)
        assertEquals(0, third.nextCost)
        assertEquals(1300, state.totalCoins)
        assertEquals(120, state.todayEarnedMinutes)

        // 4th exchange: blocked by daily limit even though 1300 coins remain
        val fourth = rewardManager.exchangeCoinsForBonusTime(state)
        assertFalse(fourth.success)
        assertTrue(fourth.isDailyLimitReached)
        assertEquals(0, fourth.spentCoins)
        assertEquals(1300, state.totalCoins)
        assertEquals(120, state.todayEarnedMinutes)

        // Reload and verify persistence
        val reloaded = rewardManager.loadState()
        assertEquals(1300, reloaded.totalCoins)
        assertEquals(120, reloaded.todayEarnedMinutes)
        assertEquals(3, reloaded.todayCoinExchangeCount)
        assertFalse(RewardConfig.canExchangeMoreToday(reloaded.todayCoinExchangeCount))
    }

    @Test
    fun exchangeFailsWhenCoinsAreInsufficient() {
        val state = rewardManager.loadState()
        state.totalCoins = 250
        state.todayEarnedMinutes = 90
        rewardManager.saveState(state)

        // 1st succeeds (100 coins, 150 left)
        assertTrue(rewardManager.exchangeCoinsForBonusTime(state).success)
        assertEquals(150, state.totalCoins)

        // 2nd needs 200 coins -> fails cleanly
        val second = rewardManager.exchangeCoinsForBonusTime(state)
        assertFalse(second.success)
        assertFalse(second.isDailyLimitReached)
        assertEquals(200, second.nextCost)
        assertEquals(150, state.totalCoins)
    }

    @Test
    fun midnightResetRestoresExchangeCostTo100AndLimit() {
        val state = rewardManager.loadState()
        state.currentDate = "2020-01-01"
        state.totalCoins = 500
        state.todayEarnedMinutes = 120
        state.todayCoinExchangeCount = 3
        state.studiedWordIds.add(1)
        rewardManager.saveState(state)

        val resetState = rewardManager.loadState()
        assertEquals(0, resetState.todayCoinExchangeCount)
        assertTrue(RewardConfig.canExchangeMoreToday(resetState.todayCoinExchangeCount))
        assertEquals(100, RewardConfig.getNextCoinExchangeCost(resetState.todayCoinExchangeCount))
        assertEquals(500, resetState.totalCoins)
        assertEquals(0, resetState.todayEarnedMinutes)
    }

    @Test
    fun couponUsageAddsBonusMinutesAndCannotBeReused() {
        val state = rewardManager.loadState()
        state.todayEarnedMinutes = 20
        val coupon = Coupon("c1", "🔥 3일 연속 달성 보너스 (10분)", 10, state.currentDate, isUsed = false)
        state.activeCoupons.add(coupon)
        rewardManager.saveState(state)

        assertTrue(rewardManager.useCoupon(state, "c1"))
        assertEquals(30, state.todayEarnedMinutes)
        assertTrue(state.activeCoupons.first().isUsed)

        assertFalse(rewardManager.useCoupon(state, "c1"))
        assertEquals(30, state.todayEarnedMinutes)
    }

    @Test
    fun streakIncrementsOnlyOnConsecutiveDaysAndResetsAfterGap() {
        val day1 = rewardManager.loadState(todayStrOverride = "2026-12-01")
        rewardManager.addWordReward(day1, wordId = 1)
        assertEquals(1, day1.consecutiveDays)

        val day2 = rewardManager.loadState(todayStrOverride = "2026-12-02")
        assertEquals(1, day2.consecutiveDays)
        rewardManager.addWordReward(day2, wordId = 2)
        assertEquals(2, day2.consecutiveDays)

        val day3 = rewardManager.loadState(todayStrOverride = "2026-12-03")
        val day3Res = rewardManager.addWordReward(day3, wordId = 3)
        assertEquals(3, day3.consecutiveDays)
        assertTrue(day3Res.issuedCoupon != null)
        assertEquals(10, day3Res.issuedCoupon!!.minutes)

        // 5일 건너뛰고 Day 8 접속 -> 스트릭이 이어지지 않고 0으로 초기화됨
        val day8 = rewardManager.loadState(todayStrOverride = "2026-12-08")
        assertEquals(0, day8.consecutiveDays)
        rewardManager.addWordReward(day8, wordId = 4)
        assertEquals(1, day8.consecutiveDays)
    }

    @Test
    fun tickUsageSecondPrevents59SecondAppSwitchBypass() {
        val state = rewardManager.loadState(todayStrOverride = "2026-12-10")
        state.todayEarnedMinutes = 10
        state.usedSecondsInCurrentMinute = 0
        rewardManager.saveState(state)

        repeat(50) {
            val s = rewardManager.loadState(todayStrOverride = "2026-12-10")
            assertFalse(rewardManager.tickUsageSecond(s))
        }

        val reloaded = rewardManager.loadState(todayStrOverride = "2026-12-10")
        assertEquals(50, reloaded.usedSecondsInCurrentMinute)
        assertEquals(10, reloaded.todayEarnedMinutes)

        repeat(9) {
            val s = rewardManager.loadState(todayStrOverride = "2026-12-10")
            assertFalse(rewardManager.tickUsageSecond(s))
        }
        val finalTickState = rewardManager.loadState(todayStrOverride = "2026-12-10")
        assertTrue(rewardManager.tickUsageSecond(finalTickState))
        assertEquals(9, finalTickState.todayEarnedMinutes)
        assertEquals(0, finalTickState.usedSecondsInCurrentMinute)
    }

    @Test
    fun accuracyBonusCoinsAreAddedAlongsideWordReward() {
        val state = rewardManager.loadState(todayStrOverride = "2026-12-11")
        val initialCoins = state.totalCoins
        rewardManager.addWordReward(state, wordId = 1, bonusAccuracyCoins = 2)
        assertEquals(initialCoins + 2, state.totalCoins)
    }
}
