package com.reward.wordgame.service

import android.content.Context
import android.content.SharedPreferences
import com.reward.wordgame.model.Coupon
import com.reward.wordgame.model.RewardConfig
import com.reward.wordgame.model.UserRewardState
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android 네이티브 SharedPreferences 기반 보상 관리자
 * 1. 일일 최대 상한(Cap) 관리 (평일 90분, 주말 180분)
 * 2. 상한 초과분 '별점 코인' 자동 전환
 * 3. 자정 12시 리셋 (당일 획득 시간 소멸)
 * 4. 3일/7일 연속 달성(Streak) 보너스 쿠폰 발급
 */
class RewardPreferencesManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("word_reward_app_prefs", Context.MODE_PRIVATE)

    fun loadState(): UserRewardState {
        val todayStr = RewardConfig.getTodayString()
        val savedDate = prefs.getString("currentDate", todayStr) ?: todayStr
        val earnedMinutes = prefs.getInt("todayEarnedMinutes", 0)
        val capMinutes = prefs.getInt("todayCapMinutes", RewardConfig.getDefaultCap())
        val todayCoins = prefs.getInt("todayCoins", 0)
        val totalCoins = prefs.getInt("totalCoins", 50) // 가입 축하 50코인
        val streak = prefs.getInt("consecutiveDays", 1)
        val lastDate = prefs.getString("lastStudiedDate", todayStr) ?: todayStr
        val totalCount = prefs.getInt("allTimeLearnedCount", 0)
        val todayExchangeCount = prefs.getInt("todayCoinExchangeCount", 0)

        // Parse coupons
        val couponJson = prefs.getString("activeCoupons", "[]") ?: "[]"
        val coupons = parseCoupons(couponJson)

        // Parse studied words
        val studiedJson = prefs.getString("studiedWordIds", "[]") ?: "[]"
        val studiedIds = parseStudiedIds(studiedJson)

        val state = UserRewardState(
            currentDate = savedDate,
            todayEarnedMinutes = earnedMinutes,
            todayCapMinutes = capMinutes,
            todayCoins = todayCoins,
            totalCoins = totalCoins,
            consecutiveDays = streak,
            lastStudiedDate = lastDate,
            activeCoupons = coupons,
            studiedWordIds = studiedIds,
            allTimeLearnedCount = totalCount,
            todayCoinExchangeCount = todayExchangeCount
        )

        // Check Midnight Reset! (날짜가 바뀌었을 때 당일 소멸 룰 적용)
        if (state.currentDate != todayStr) {
            return handleMidnightReset(state, todayStr)
        }

        // 기본 상한이 코드 상에서 변경되었을 경우 즉시 반영
        val defaultCap = RewardConfig.getDefaultCap()
        if (state.todayCapMinutes < defaultCap) {
            state.todayCapMinutes = defaultCap
        }

        return state
    }

    fun saveState(state: UserRewardState) {
        val editor = prefs.edit()
        editor.putString("currentDate", state.currentDate)
        editor.putInt("todayEarnedMinutes", state.todayEarnedMinutes)
        editor.putInt("todayCapMinutes", state.todayCapMinutes)
        editor.putInt("todayCoins", state.todayCoins)
        editor.putInt("totalCoins", state.totalCoins)
        editor.putInt("consecutiveDays", state.consecutiveDays)
        editor.putString("lastStudiedDate", state.lastStudiedDate)
        editor.putInt("allTimeLearnedCount", state.allTimeLearnedCount)
        editor.putInt("todayCoinExchangeCount", state.todayCoinExchangeCount)
        editor.putString("activeCoupons", serializeCoupons(state.activeCoupons))
        editor.putString("studiedWordIds", serializeStudiedIds(state.studiedWordIds))
        editor.apply()
    }

    private fun handleMidnightReset(prevState: UserRewardState, todayStr: String): UserRewardState {
        // 날짜 차이 계산 및 스트릭 유지 여부 판정
        var newStreak = prevState.consecutiveDays
        if (prevState.studiedWordIds.isNotEmpty()) {
            newStreak += 1
        } else {
            newStreak = 1
        }

        val nextState = UserRewardState(
            currentDate = todayStr,
            todayEarnedMinutes = 0, // ⭐ 당일 적립 게임 시간 자정 자동 소멸!
            todayCapMinutes = RewardConfig.getDefaultCap(),
            todayCoins = 0,
            totalCoins = prevState.totalCoins,
            consecutiveDays = newStreak,
            lastStudiedDate = todayStr,
            activeCoupons = prevState.activeCoupons,
            studiedWordIds = mutableListOf(),
            allTimeLearnedCount = prevState.allTimeLearnedCount,
            todayCoinExchangeCount = 0 // 매일 자정 누진 교환 비용 초기화 (100코인부터 재시작)
        )

        // Streak 쿠폰 발급
        if (newStreak == 3) {
            nextState.activeCoupons.add(
                Coupon("streak-3-${System.currentTimeMillis()}", "🔥 3일 연속 달성 보너스 (10분)", 10, todayStr)
            )
        } else if (newStreak == 7) {
            nextState.activeCoupons.add(
                Coupon("streak-7-${System.currentTimeMillis()}", "👑 7일 연속 마스터 보너스 (20분)", 20, todayStr)
            )
        }

        saveState(nextState)
        return nextState
    }

    /**
     * 단어 학습 성공 시 보상 적립 및 상한 초과 코인 전환
     */
    fun addWordReward(state: UserRewardState, wordId: Int): RewardResult {
        val isNewWord = !state.studiedWordIds.contains(wordId)
        if (isNewWord) {
            state.studiedWordIds.add(wordId)
            state.allTimeLearnedCount += 1
        }

        val curMinutes = state.todayEarnedMinutes
        val cap = state.todayCapMinutes

        val result: RewardResult
        if (curMinutes < cap) {
            val toAdd = RewardConfig.getMinutesPerWord()
            val newTotal = (curMinutes + toAdd).coerceAtMost(cap)
            val added = newTotal - curMinutes
            state.todayEarnedMinutes = newTotal

            if (newTotal >= cap) {
                result = RewardResult(
                    isCapReached = true,
                    type = RewardType.MINUTES,
                    amount = added,
                    message = "🎉 축하해요! 오늘 게임 시간 상한(${cap}분)을 모두 채웠어요!\n이제부터는 별점 코인이 차곡차곡 쌓여요!"
                )
            } else {
                result = RewardResult(
                    isCapReached = false,
                    type = RewardType.MINUTES,
                    amount = added,
                    message = "🎮 게임 시간 +${added}분 적립 완료! (오늘 총 ${newTotal}분 / 상한 ${cap}분)"
                )
            }
        } else {
            // 상한선 도달 후 코인 전환
            val coinAdd = RewardConfig.COINS_PER_EXCESS_WORD
            state.todayCoins += coinAdd
            state.totalCoins += coinAdd
            result = RewardResult(
                isCapReached = true,
                type = RewardType.COINS,
                amount = coinAdd,
                message = "⭐ 오늘 상한 완료! 선물 교환용 코인 +${coinAdd}개 획득! (총 ${state.totalCoins}개)"
            )
        }

        saveState(state)
        return result
    }

    /**
     * 문장 퍼즐 보너스 성공 시 보상 (+3분 또는 +15코인)
     */
    fun addSentenceBonusReward(state: UserRewardState): RewardResult {
        val curMinutes = state.todayEarnedMinutes
        val cap = state.todayCapMinutes
        val bonusMinutes = 3

        val result: RewardResult
        if (curMinutes < cap) {
            val newTotal = (curMinutes + bonusMinutes).coerceAtMost(cap)
            val added = newTotal - curMinutes
            state.todayEarnedMinutes = newTotal

            result = RewardResult(
                isCapReached = newTotal >= cap,
                type = RewardType.MINUTES,
                amount = added,
                message = "👑 문장 완성 보너스! 게임 시간 +${added}분 적립! (오늘 총 ${newTotal}분 / 상한 ${cap}분)"
            )
        } else {
            val bonusCoins = 15
            state.todayCoins += bonusCoins
            state.totalCoins += bonusCoins
            result = RewardResult(
                isCapReached = true,
                type = RewardType.COINS,
                amount = bonusCoins,
                message = "👑 문장 완성 보너스! 상한 도달 보너스 코인 +${bonusCoins}개 획득! (총 ${state.totalCoins}개)"
            )
        }

        saveState(state)
        return result
    }

    fun useCoupon(state: UserRewardState, couponId: String): Boolean {
        val coupon = state.activeCoupons.find { it.id == couponId && !it.isUsed } ?: return false
        coupon.isUsed = true
        state.todayEarnedMinutes += coupon.minutes
        saveState(state)
        return true
    }

    fun exchangeCoins(state: UserRewardState, cost: Int): Boolean {
        if (state.totalCoins < cost) return false
        state.totalCoins -= cost
        saveState(state)
        return true
    }

    /**
     * 코인을 추가 게임 시간(+10분)으로 누진 교환 (100 -> 200 -> 300코인..., 매일 자정 초기화)
     */
    fun exchangeCoinsForBonusTime(state: UserRewardState): CoinExchangeResult {
        val cost = RewardConfig.getNextCoinExchangeCost(state.todayCoinExchangeCount)
        if (state.totalCoins < cost) {
            return CoinExchangeResult(
                success = false,
                spentCoins = 0,
                addedMinutes = 0,
                nextCost = cost,
                exchangeCountToday = state.todayCoinExchangeCount,
                message = "코인이 부족해요! (${cost}코인 필요, 현재 ${state.totalCoins}코인)"
            )
        }

        state.totalCoins -= cost
        state.todayEarnedMinutes += RewardConfig.COIN_EXCHANGE_BONUS_MINUTES
        state.todayCoinExchangeCount += 1
        saveState(state)

        val nextCost = RewardConfig.getNextCoinExchangeCost(state.todayCoinExchangeCount)
        return CoinExchangeResult(
            success = true,
            spentCoins = cost,
            addedMinutes = RewardConfig.COIN_EXCHANGE_BONUS_MINUTES,
            nextCost = nextCost,
            exchangeCountToday = state.todayCoinExchangeCount,
            message = "🎉 ${cost}코인으로 게임 시간 +${RewardConfig.COIN_EXCHANGE_BONUS_MINUTES}분 충전 완료! (다음 교환: ${nextCost}코인)"
        )
    }

    fun updateCap(state: UserRewardState, newCap: Int) {
        state.todayCapMinutes = newCap
        saveState(state)
    }

    private fun parseCoupons(json: String): MutableList<Coupon> {
        val list = mutableListOf<Coupon>()
        val array = JSONArray(json)
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            list.add(
                Coupon(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    minutes = obj.getInt("minutes"),
                    obtainedDate = obj.getString("obtainedDate"),
                    isUsed = obj.getBoolean("isUsed")
                )
            )
        }
        return list
    }

    private fun serializeCoupons(coupons: List<Coupon>): String {
        val array = JSONArray()
        coupons.forEach { c ->
            val obj = JSONObject()
            obj.put("id", c.id)
            obj.put("name", c.name)
            obj.put("minutes", c.minutes)
            obj.put("obtainedDate", c.obtainedDate)
            obj.put("isUsed", c.isUsed)
            array.put(obj)
        }
        return array.toString()
    }

    private fun parseStudiedIds(json: String): MutableList<Int> {
        val list = mutableListOf<Int>()
        val array = JSONArray(json)
        for (i in 0 until array.length()) {
            list.add(array.getInt(i))
        }
        return list
    }

    private fun serializeStudiedIds(ids: List<Int>): String {
        val array = JSONArray()
        ids.forEach { array.put(it) }
        return array.toString()
    }
}

enum class RewardType { MINUTES, COINS }

data class RewardResult(
    val isCapReached: Boolean,
    val type: RewardType,
    val amount: Int,
    val message: String
)

data class CoinExchangeResult(
    val success: Boolean,
    val spentCoins: Int,
    val addedMinutes: Int,
    val nextCost: Int,
    val exchangeCountToday: Int,
    val message: String
)
