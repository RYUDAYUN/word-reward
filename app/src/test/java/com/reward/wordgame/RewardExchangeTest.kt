package com.reward.wordgame

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reward.wordgame.model.Coupon
import com.reward.wordgame.model.PotionType
import com.reward.wordgame.model.RewardConfig
import com.reward.wordgame.service.RewardPreferencesManager
import com.reward.wordgame.service.RewardType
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

    @Test
    fun buyPotionStoresInInventoryAndPersistsAcrossReload() {
        val state = rewardManager.loadState(todayStrOverride = "2026-12-12")
        state.totalCoins = 180
        rewardManager.saveState(state)

        // 미니 포션(60코인) 구매
        val buyMini = rewardManager.buyPotion(state, PotionType.MINI_DOUBLE_TIME)
        assertTrue(buyMini.success)
        assertEquals(60, buyMini.spentCoins)
        assertEquals(1, buyMini.ownedCount)
        assertEquals(120, state.totalCoins)

        // 슈퍼 포션(100코인) 구매
        val buySuper = rewardManager.buyPotion(state, PotionType.SUPER_DOUBLE_TIME)
        assertTrue(buySuper.success)
        assertEquals(100, buySuper.spentCoins)
        assertEquals(1, buySuper.ownedCount)
        assertEquals(20, state.totalCoins)

        // 잔액 부족(20코인 < 60코인) 시 구매 실패 및 상태 보존
        val failBuy = rewardManager.buyPotion(state, PotionType.MINI_DOUBLE_TIME)
        assertFalse(failBuy.success)
        assertEquals(0, failBuy.spentCoins)
        assertEquals(20, state.totalCoins)
        assertEquals(1, state.getPotionCount(PotionType.MINI_DOUBLE_TIME))

        // 리로드 후 보관함 영속성 확인
        val reloaded = rewardManager.loadState(todayStrOverride = "2026-12-12")
        assertEquals(20, reloaded.totalCoins)
        assertEquals(1, reloaded.getPotionCount(PotionType.MINI_DOUBLE_TIME))
        assertEquals(1, reloaded.getPotionCount(PotionType.SUPER_DOUBLE_TIME))
        assertEquals(2, reloaded.totalOwnedPotions())
    }

    @Test
    fun usePotionDoublesWeekdayAndWeekendWordRewardsForExactCharges() {
        val state = rewardManager.loadState(todayStrOverride = "2026-12-14")
        state.totalCoins = 200
        state.todayEarnedMinutes = 0
        state.todayCapMinutes = 180
        rewardManager.saveState(state)

        // 미니 포션 구매 후 사용 -> 5단어 동안 2배 적립
        assertTrue(rewardManager.buyPotion(state, PotionType.MINI_DOUBLE_TIME).success)
        val useMini = rewardManager.usePotion(state, PotionType.MINI_DOUBLE_TIME)
        assertTrue(useMini.success)
        assertEquals(0, useMini.ownedCount)
        assertEquals(5, useMini.activeRemainingWords)

        // 평일(기본 2분 -> 2배 4분) 5단어 연속 적용
        for (i in 1..5) {
            val res = rewardManager.addWordReward(state, wordId = i, minutesPerWordOverride = 2)
            assertTrue(res.potionApplied)
            assertEquals(RewardType.MINUTES, res.type)
            assertEquals(4, res.amount)
            assertEquals(5 - i, res.remainingPotionWords)
        }
        assertEquals(20, state.todayEarnedMinutes)
        assertEquals(0, state.doubleTimeRemainingWords)

        // 6번째 단어는 포션 종료되어 기본 2분 적립
        val afterExpired = rewardManager.addWordReward(state, wordId = 6, minutesPerWordOverride = 2)
        assertFalse(afterExpired.potionApplied)
        assertEquals(2, afterExpired.amount)
        assertEquals(22, state.todayEarnedMinutes)

        // 주말(기본 5분 -> 2배 10분) 슈퍼 포션(10단어) 적용
        assertTrue(rewardManager.buyPotion(state, PotionType.SUPER_DOUBLE_TIME).success)
        val useSuper = rewardManager.usePotion(state, PotionType.SUPER_DOUBLE_TIME)
        assertTrue(useSuper.success)
        assertEquals(10, useSuper.activeRemainingWords)

        val weekendRes = rewardManager.addWordReward(state, wordId = 7, minutesPerWordOverride = 5)
        assertTrue(weekendRes.potionApplied)
        assertEquals(10, weekendRes.amount)
        assertEquals(9, weekendRes.remainingPotionWords)
        assertEquals(32, state.todayEarnedMinutes)
    }

    @Test
    fun usePotionIsBlockedWhenDailyCapAlreadyReached() {
        val state = rewardManager.loadState(todayStrOverride = "2026-12-15")
        state.totalCoins = 100
        state.todayCapMinutes = 90
        state.todayEarnedMinutes = 90
        rewardManager.saveState(state)

        assertTrue(rewardManager.buyPotion(state, PotionType.MINI_DOUBLE_TIME).success)
        val useResult = rewardManager.usePotion(state, PotionType.MINI_DOUBLE_TIME)
        assertFalse(useResult.success)
        assertTrue(useResult.isCapAlreadyReached)
        assertEquals(1, state.getPotionCount(PotionType.MINI_DOUBLE_TIME))
        assertEquals(0, state.doubleTimeRemainingWords)
    }

    @Test
    fun potionRespectsDailyCapAndPreservesRemainingChargesWhenExcessCoinsEarned() {
        val state = rewardManager.loadState(todayStrOverride = "2026-12-16")
        state.totalCoins = 100
        state.todayCapMinutes = 90
        state.todayEarnedMinutes = 87
        rewardManager.saveState(state)

        assertTrue(rewardManager.buyPotion(state, PotionType.MINI_DOUBLE_TIME).success)
        assertTrue(rewardManager.usePotion(state, PotionType.MINI_DOUBLE_TIME).success)
        assertEquals(5, state.doubleTimeRemainingWords)

        // 87분 상태에서 2배(+4분) 적용 시 상한 90분으로 클램핑(+3분), 포션 1회 소모 -> 4회 남음
        val capHit = rewardManager.addWordReward(state, wordId = 10, minutesPerWordOverride = 2)
        assertTrue(capHit.potionApplied)
        assertTrue(capHit.isCapReached)
        assertEquals(RewardType.MINUTES, capHit.type)
        assertEquals(3, capHit.amount)
        assertEquals(90, state.todayEarnedMinutes)
        assertEquals(4, state.doubleTimeRemainingWords)

        // 상한 도달 후 추가 학습은 코인으로 전환되며 남은 포션 횟수(4회)는 차감되지 않고 보존됨
        val coinsBefore = state.totalCoins
        val excessRes = rewardManager.addWordReward(state, wordId = 11, minutesPerWordOverride = 2)
        assertFalse(excessRes.potionApplied)
        assertTrue(excessRes.isCapReached)
        assertEquals(RewardType.COINS, excessRes.type)
        assertEquals(RewardConfig.COINS_PER_EXCESS_WORD, excessRes.amount)
        assertEquals(coinsBefore + RewardConfig.COINS_PER_EXCESS_WORD, state.totalCoins)
        assertEquals(4, state.doubleTimeRemainingWords)
    }

    @Test
    fun potionStackingAndMidnightResetAndTickUsagePreservePotionData() {
        val day1 = rewardManager.loadState(todayStrOverride = "2026-12-17")
        day1.totalCoins = 500
        day1.todayCapMinutes = 90
        day1.todayEarnedMinutes = 10
        rewardManager.saveState(day1)

        // 미니 2개, 슈퍼 1개 구매 후 미니 1개 + 슈퍼 1개 중첩 사용 (5 + 10 = 15단어)
        assertTrue(rewardManager.buyPotion(day1, PotionType.MINI_DOUBLE_TIME).success)
        assertTrue(rewardManager.buyPotion(day1, PotionType.MINI_DOUBLE_TIME).success)
        assertTrue(rewardManager.buyPotion(day1, PotionType.SUPER_DOUBLE_TIME).success)
        assertTrue(rewardManager.usePotion(day1, PotionType.MINI_DOUBLE_TIME).success)
        val stacked = rewardManager.usePotion(day1, PotionType.SUPER_DOUBLE_TIME)
        assertTrue(stacked.success)
        assertEquals(15, stacked.activeRemainingWords)
        assertEquals(1, day1.getPotionCount(PotionType.MINI_DOUBLE_TIME))
        assertEquals(0, day1.getPotionCount(PotionType.SUPER_DOUBLE_TIME))

        // AppBlockerService의 60초 차감 저장 후에도 포션 보관함·잔여 횟수 유지
        day1.usedSecondsInCurrentMinute = 59
        rewardManager.saveState(day1)
        assertTrue(rewardManager.tickUsageSecond(day1))
        val afterTick = rewardManager.loadState(todayStrOverride = "2026-12-17")
        assertEquals(9, afterTick.todayEarnedMinutes)
        assertEquals(1, afterTick.getPotionCount(PotionType.MINI_DOUBLE_TIME))
        assertEquals(15, afterTick.doubleTimeRemainingWords)

        // 자정 리셋 후에도 보관함 포션과 남은 2배 포션 횟수 유지 (당일 시간만 0으로 초기화)
        val day2 = rewardManager.loadState(todayStrOverride = "2026-12-18")
        assertEquals(0, day2.todayEarnedMinutes)
        assertEquals(1, day2.getPotionCount(PotionType.MINI_DOUBLE_TIME))
        assertEquals(15, day2.doubleTimeRemainingWords)
    }
}
