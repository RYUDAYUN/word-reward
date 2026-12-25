package com.reward.wordgame.model

import java.text.SimpleDateFormat
import java.util.*

/**
 * 보상 방어 기제 및 쿠폰 모델
 */
data class Coupon(
    val id: String,
    val name: String,
    val minutes: Int,
    val obtainedDate: String,
    var isUsed: Boolean = false
)

/**
 * 코인으로 구매해 보관함에 두고 사용할 수 있는 2배 시간 적립 포션 아이템
 */
enum class PotionType(
    val id: String,
    val displayName: String,
    val emoji: String,
    val charges: Int,
    val costCoins: Int,
    val badgeText: String
) {
    MINI_DOUBLE_TIME(
        id = "potion_2x_mini",
        displayName = "2배 미니 포션",
        emoji = "🧪",
        charges = 5,
        costCoins = 60,
        badgeText = "1세트(5단어)"
    ),
    SUPER_DOUBLE_TIME(
        id = "potion_2x_super",
        displayName = "2배 슈퍼 포션",
        emoji = "⚗️",
        charges = 10,
        costCoins = 100,
        badgeText = "2세트(10단어) · 20🪙 할인"
    );

    companion object {
        fun fromId(id: String): PotionType? = entries.find { it.id == id }
    }
}

data class UserRewardState(
    var currentDate: String,
    var todayEarnedMinutes: Int,
    var todayCapMinutes: Int,
    var todayCoins: Int,
    var totalCoins: Int,
    var consecutiveDays: Int,
    var lastStudiedDate: String,
    val activeCoupons: MutableList<Coupon> = mutableListOf(),
    val studiedWordIds: MutableList<Int> = mutableListOf(),
    var allTimeLearnedCount: Int = 0,
    var todayCoinExchangeCount: Int = 0,
    var usedSecondsInCurrentMinute: Int = 0,
    val potionInventory: MutableMap<String, Int> = mutableMapOf(),
    var doubleTimeRemainingWords: Int = 0
) {
    fun getPotionCount(type: PotionType): Int = (potionInventory[type.id] ?: 0).coerceAtLeast(0)

    fun totalOwnedPotions(): Int = PotionType.entries.sumOf { getPotionCount(it) }
}

object RewardConfig {
    const val WEEKDAY_MINUTES_PER_WORD = 2 // 평일 단어 1개당 2분 적립
    const val WEEKEND_MINUTES_PER_WORD = 5 // 주말 단어 1개당 5분 적립
    const val MINUTES_PER_WORD = 2        // 하위 호환용 기본값
    const val DOUBLE_TIME_MULTIPLIER = 2  // 2배 시간 적립 포션 배율
    const val COINS_PER_EXCESS_WORD = 10  // 상한 도달 후 단어 1개당 코인 10개 전환
    const val COMBO_BONUS_COINS = 2       // 힌트 없이 노미스 정답 시 보너스 코인
    const val WEEKDAY_CAP_MINUTES = 90    // 평일 일일 상한 90분 (1시간 30분)
    const val WEEKEND_CAP_MINUTES = 180   // 주말 일일 상한 180분 (3시간)
    const val STREAK_3_BONUS_MINUTES = 10 // 3일 연속 달성 시 10분 쿠폰
    const val STREAK_7_BONUS_MINUTES = 20 // 7일 연속 달성(및 매 7일) 시 20분 쿠폰
    const val COIN_EXCHANGE_BONUS_MINUTES = 10 // 코인 교환 시 추가 게임 시간 (+10분)
    const val COIN_EXCHANGE_BASE_COST = 100    // 오늘 첫 교환 비용 (100코인)
    const val MAX_DAILY_COIN_EXCHANGES = 3     // 하루 최대 3회 교환 (+30분)

    fun canExchangeMoreToday(todayExchangeCount: Int): Boolean {
        return todayExchangeCount < MAX_DAILY_COIN_EXCHANGES
    }

    fun getNextCoinExchangeCost(todayExchangeCount: Int): Int {
        val step = todayExchangeCount.coerceAtLeast(0).coerceAtMost(20)
        return COIN_EXCHANGE_BASE_COST * (1 shl step)
    }

    fun isWeekend(calendar: Calendar = Calendar.getInstance()): Boolean {
        val day = calendar.get(Calendar.DAY_OF_WEEK)
        return day == Calendar.SATURDAY || day == Calendar.SUNDAY
    }

    fun getMinutesPerWord(): Int {
        return if (isWeekend()) WEEKEND_MINUTES_PER_WORD else WEEKDAY_MINUTES_PER_WORD
    }

    fun getTodayString(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        return sdf.format(Date())
    }

    fun getDefaultCap(): Int {
        return if (isWeekend()) WEEKEND_CAP_MINUTES else WEEKDAY_CAP_MINUTES
    }
}
