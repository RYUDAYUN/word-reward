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
    fun progressiveExchangeCostIncreasesBy100EachTime() {
        assertEquals(100, RewardConfig.getNextCoinExchangeCost(0))
        assertEquals(200, RewardConfig.getNextCoinExchangeCost(1))
        assertEquals(300, RewardConfig.getNextCoinExchangeCost(2))
        assertEquals(400, RewardConfig.getNextCoinExchangeCost(3))
    }

    @Test
    fun exchangeCoinsForBonusTimeEscalatesAndPersists() {
        val state = rewardManager.loadState()
        state.totalCoins = 350
        state.todayEarnedMinutes = 90
        rewardManager.saveState(state)

        // 1st exchange: 100 coins -> +10 min (remaining: 250 coins, 100 min, next cost: 200)
        val first = rewardManager.exchangeCoinsForBonusTime(state)
        assertTrue(first.success)
        assertEquals(100, first.spentCoins)
        assertEquals(10, first.addedMinutes)
        assertEquals(200, first.nextCost)
        assertEquals(1, first.exchangeCountToday)
        assertEquals(250, state.totalCoins)
        assertEquals(100, state.todayEarnedMinutes)

        // 2nd exchange: 200 coins -> +10 min (remaining: 50 coins, 110 min, next cost: 300)
        val second = rewardManager.exchangeCoinsForBonusTime(state)
        assertTrue(second.success)
        assertEquals(200, second.spentCoins)
        assertEquals(10, second.addedMinutes)
        assertEquals(300, second.nextCost)
        assertEquals(2, second.exchangeCountToday)
        assertEquals(50, state.totalCoins)
        assertEquals(110, state.todayEarnedMinutes)

        // 3rd exchange: needs 300 coins, only 50 available -> fails cleanly
        val third = rewardManager.exchangeCoinsForBonusTime(state)
        assertFalse(third.success)
        assertEquals(0, third.spentCoins)
        assertEquals(0, third.addedMinutes)
        assertEquals(300, third.nextCost)
        assertEquals(50, state.totalCoins)
        assertEquals(110, state.todayEarnedMinutes)

        // Reload from SharedPreferences and verify persistence
        val reloaded = rewardManager.loadState()
        assertEquals(50, reloaded.totalCoins)
        assertEquals(110, reloaded.todayEarnedMinutes)
        assertEquals(2, reloaded.todayCoinExchangeCount)
    }

    @Test
    fun midnightResetRestoresExchangeCostTo100() {
        val state = rewardManager.loadState()
        state.currentDate = "2020-01-01" // 과거 날짜로 설정해 자정 리셋 유도
        state.totalCoins = 250
        state.todayEarnedMinutes = 100
        state.todayCoinExchangeCount = 3
        state.studiedWordIds.add(1)
        rewardManager.saveState(state)

        val resetState = rewardManager.loadState()
        assertEquals(0, resetState.todayCoinExchangeCount)
        assertEquals(100, RewardConfig.getNextCoinExchangeCost(resetState.todayCoinExchangeCount))
        assertEquals(250, resetState.totalCoins)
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

        // 중복 사용 불가
        assertFalse(rewardManager.useCoupon(state, "c1"))
        assertEquals(30, state.todayEarnedMinutes)
    }
}
