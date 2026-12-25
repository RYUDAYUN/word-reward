package com.reward.wordgame.service

import android.content.Context
import android.content.SharedPreferences
import com.reward.wordgame.model.Coupon
import com.reward.wordgame.model.PotionType
import com.reward.wordgame.model.RewardConfig
import com.reward.wordgame.model.UserRewardState
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Android 네이티브 SharedPreferences 기반 보상 관리자
 * 1. 일일 최대 상한(Cap) 관리 (평일 90분, 주말 180분)
 * 2. 상한 초과분 '별점 코인' 자동 전환
 * 3. 자정 12시 리셋 (당일 획득 시간 소멸, 누적 초 초기화)
 * 4. 실제 날짜 간격(1일 연속 여부) 기반 Streak 계산 및 3일/7일/매 7일 보너스 쿠폰 발급
 * 5. 초 단위 누적 차감(usedSecondsInCurrentMinute) 영속화로 59초 앱 전환 우회 원천 차단
 */
class RewardPreferencesManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("word_reward_app_prefs", Context.MODE_PRIVATE)

    fun loadState(todayStrOverride: String? = null): UserRewardState {
        val todayStr = todayStrOverride ?: RewardConfig.getTodayString()
        val savedDate = prefs.getString("currentDate", todayStr) ?: todayStr
        val earnedMinutes = prefs.getInt("todayEarnedMinutes", 0)
        val capMinutes = prefs.getInt("todayCapMinutes", RewardConfig.getDefaultCap())
        val todayCoins = prefs.getInt("todayCoins", 0)
        val totalCoins = prefs.getInt("totalCoins", 50) // 가입 축하 50코인
        val streak = prefs.getInt("consecutiveDays", 0)
        val lastDate = prefs.getString("lastStudiedDate", "") ?: ""
        val totalCount = prefs.getInt("allTimeLearnedCount", 0)
        val todayExchangeCount = prefs.getInt("todayCoinExchangeCount", 0)
        val usedSeconds = prefs.getInt("usedSecondsInCurrentMinute", 0).coerceIn(0, 59)
        val doubleTimeRemaining = prefs.getInt("doubleTimeRemainingWords", 0).coerceAtLeast(0)

        val couponJson = prefs.getString("activeCoupons", "[]") ?: "[]"
        val coupons = parseCoupons(couponJson)

        val studiedJson = prefs.getString("studiedWordIds", "[]") ?: "[]"
        val studiedIds = parseStudiedIds(studiedJson)

        val potionJson = prefs.getString("potionInventory", "{}") ?: "{}"
        val potionInventory = parsePotionInventory(potionJson)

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
            todayCoinExchangeCount = todayExchangeCount,
            usedSecondsInCurrentMinute = usedSeconds,
            potionInventory = potionInventory,
            doubleTimeRemainingWords = doubleTimeRemaining
        )

        // 자정 리셋 판정 (날짜가 바뀌었을 때 당일 소멸 룰 적용)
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
        editor.putInt("usedSecondsInCurrentMinute", state.usedSecondsInCurrentMinute.coerceIn(0, 59))
        editor.putInt("doubleTimeRemainingWords", state.doubleTimeRemainingWords.coerceAtLeast(0))
        editor.putString("activeCoupons", serializeCoupons(state.activeCoupons))
        editor.putString("studiedWordIds", serializeStudiedIds(state.studiedWordIds))
        editor.putString("potionInventory", serializePotionInventory(state.potionInventory))
        editor.apply()
    }

    /**
     * 날짜 변경(자정) 처리
     * - 실제 날짜 차이를 계산해 어제(1일 전) 공부했을 때만 기존 스트릭을 유지하고,
     *   하루 이상 건너뛰었거나(2일+ 공백) 전날 공부를 안 했으면 스트릭을 0으로 초기화합니다.
     * - 오늘 첫 단어를 완료할 때 비로소 consecutiveDays가 +1 증가합니다.
     */
    private fun handleMidnightReset(prevState: UserRewardState, todayStr: String): UserRewardState {
        // 기존 구버전 데이터 호환: studiedWordIds가 있는데 lastStudiedDate가 비어있으면 prevState.currentDate로 보정
        val effectiveLastStudied = when {
            prevState.studiedWordIds.isNotEmpty() -> prevState.currentDate
            prevState.lastStudiedDate.isNotBlank() -> prevState.lastStudiedDate
            else -> ""
        }

        val daysSinceLastStudy = calculateDaysBetween(effectiveLastStudied, todayStr)
        val preservedStreak = when {
            daysSinceLastStudy == 1L && prevState.consecutiveDays > 0 -> prevState.consecutiveDays
            daysSinceLastStudy == 1L && prevState.studiedWordIds.isNotEmpty() -> 1
            else -> 0
        }

        val nextState = UserRewardState(
            currentDate = todayStr,
            todayEarnedMinutes = 0, // 당일 적립 게임 시간 자정 자동 소멸
            todayCapMinutes = RewardConfig.getDefaultCap(),
            todayCoins = 0,
            totalCoins = prevState.totalCoins,
            consecutiveDays = preservedStreak,
            lastStudiedDate = effectiveLastStudied,
            activeCoupons = prevState.activeCoupons,
            studiedWordIds = mutableListOf(),
            allTimeLearnedCount = prevState.allTimeLearnedCount,
            todayCoinExchangeCount = 0, // 매일 자정 누진 교환 비용 초기화 (100코인부터 재시작)
            usedSecondsInCurrentMinute = 0,
            potionInventory = prevState.potionInventory.toMutableMap(), // 구매한 포션 보관함 영구 유지
            doubleTimeRemainingWords = prevState.doubleTimeRemainingWords.coerceAtLeast(0) // 횟수 기반 포션 잔여량 다음 날에도 유지
        )

        saveState(nextState)
        return nextState
    }

    private fun calculateDaysBetween(fromDateStr: String, toDateStr: String): Long {
        if (fromDateStr.isBlank() || toDateStr.isBlank()) return -1L
        return try {
            val from = LocalDate.parse(fromDateStr)
            val to = LocalDate.parse(toDateStr)
            ChronoUnit.DAYS.between(from, to)
        } catch (_: Exception) {
            -1L
        }
    }

    /**
     * 오늘 첫 학습 완료 시 연속 학습일(Streak) 갱신 및 쿠폰 자동 발급
     */
    private fun updateStreakOnStudy(state: UserRewardState): Coupon? {
        val todayStr = state.currentDate
        if (state.lastStudiedDate == todayStr) {
            // 오늘 이미 출석 반영 완료
            return null
        }

        val gap = calculateDaysBetween(state.lastStudiedDate, todayStr)
        state.consecutiveDays = if (gap == 1L && state.consecutiveDays > 0) {
            state.consecutiveDays + 1
        } else {
            1
        }
        state.lastStudiedDate = todayStr

        val newStreak = state.consecutiveDays
        val issuedCoupon = when {
            newStreak == 3 -> Coupon(
                id = "streak-3-$todayStr",
                name = "🔥 3일 연속 달성 보너스 (${RewardConfig.STREAK_3_BONUS_MINUTES}분)",
                minutes = RewardConfig.STREAK_3_BONUS_MINUTES,
                obtainedDate = todayStr
            )
            newStreak >= 7 && newStreak % 7 == 0 -> Coupon(
                id = "streak-$newStreak-$todayStr",
                name = "👑 ${newStreak}일 연속 마스터 보너스 (${RewardConfig.STREAK_7_BONUS_MINUTES}분)",
                minutes = RewardConfig.STREAK_7_BONUS_MINUTES,
                obtainedDate = todayStr
            )
            else -> null
        }

        if (issuedCoupon != null && state.activeCoupons.none { it.id == issuedCoupon.id }) {
            state.activeCoupons.add(issuedCoupon)
            return issuedCoupon
        }
        return null
    }

    /**
     * 단어 학습 성공 시 보상 적립, 연속 출석 갱신, 2배 포션 적용, 상한 초과 코인 전환
     */
    fun addWordReward(
        state: UserRewardState,
        wordId: Int,
        bonusAccuracyCoins: Int = 0,
        minutesPerWordOverride: Int? = null
    ): RewardResult {
        val isNewWord = !state.studiedWordIds.contains(wordId)
        if (isNewWord) {
            state.studiedWordIds.add(wordId)
            state.allTimeLearnedCount += 1
        }

        val streakCoupon = updateStreakOnStudy(state)

        if (bonusAccuracyCoins > 0) {
            state.todayCoins += bonusAccuracyCoins
            state.totalCoins += bonusAccuracyCoins
        }

        val curMinutes = state.todayEarnedMinutes
        val cap = state.todayCapMinutes

        val bonusNote = if (bonusAccuracyCoins > 0) {
            "\n✨ 힌트 없이 한 번에 정답! 보너스 코인 +${bonusAccuracyCoins}개!"
        } else {
            ""
        }
        val couponNote = if (streakCoupon != null) {
            "\n🎟️ ${streakCoupon.name} 쿠폰이 쿠폰함에 도착했어요!"
        } else {
            ""
        }

        val result: RewardResult
        if (curMinutes < cap) {
            val basePerWord = minutesPerWordOverride ?: RewardConfig.getMinutesPerWord()
            val potionApplied = state.doubleTimeRemainingWords > 0
            val toAdd = if (potionApplied) {
                basePerWord * RewardConfig.DOUBLE_TIME_MULTIPLIER
            } else {
                basePerWord
            }
            val newTotal = (curMinutes + toAdd).coerceAtMost(cap)
            val added = newTotal - curMinutes
            state.todayEarnedMinutes = newTotal

            if (potionApplied) {
                state.doubleTimeRemainingWords = (state.doubleTimeRemainingWords - 1).coerceAtLeast(0)
            }
            val remainingPotion = state.doubleTimeRemainingWords

            if (newTotal >= cap) {
                val potionCapMsg = if (potionApplied) {
                    val pausedNote = if (remainingPotion > 0) {
                        "\n⏸️ 남은 2배 포션 ${remainingPotion}단어는 내일 이어서 적용돼요!"
                    } else {
                        ""
                    }
                    "🎉 축하해요! 🧪 2배 포션 효과로 오늘 게임 시간 상한(${cap}분)을 모두 채웠어요! (+${added}분)$pausedNote\n이제부터는 별점 코인이 차곡차곡 쌓여요!$bonusNote$couponNote"
                } else {
                    "🎉 축하해요! 오늘 게임 시간 상한(${cap}분)을 모두 채웠어요!\n이제부터는 별점 코인이 차곡차곡 쌓여요!$bonusNote$couponNote"
                }
                result = RewardResult(
                    isCapReached = true,
                    type = RewardType.MINUTES,
                    amount = added,
                    message = potionCapMsg,
                    issuedCoupon = streakCoupon,
                    potionApplied = potionApplied,
                    remainingPotionWords = remainingPotion
                )
            } else {
                val msg = if (potionApplied) {
                    val potionStatus = if (remainingPotion > 0) {
                        "남은 2배 포션: ${remainingPotion}단어"
                    } else {
                        "이번 2배 포션 사용 완료!"
                    }
                    "🧪 2배 포션 발동! 게임 시간 +${added}분 적립! ($potionStatus · 오늘 ${newTotal}분 / 상한 ${cap}분)$bonusNote$couponNote"
                } else {
                    "🎮 게임 시간 +${added}분 적립 완료! (오늘 총 ${newTotal}분 / 상한 ${cap}분)$bonusNote$couponNote"
                }
                result = RewardResult(
                    isCapReached = false,
                    type = RewardType.MINUTES,
                    amount = added,
                    message = msg,
                    issuedCoupon = streakCoupon,
                    potionApplied = potionApplied,
                    remainingPotionWords = remainingPotion
                )
            }
        } else {
            // 이미 일일 상한에 도달한 상태에서는 코인 전환 (2배 시간 포션 횟수는 차감하지 않고 보존)
            val coinAdd = RewardConfig.COINS_PER_EXCESS_WORD
            state.todayCoins += coinAdd
            state.totalCoins += coinAdd
            val preservedPotionNote = if (state.doubleTimeRemainingWords > 0) {
                "\n⏸️ 남은 2배 포션(${state.doubleTimeRemainingWords}단어)은 내일 자동으로 이어져요!"
            } else {
                ""
            }
            result = RewardResult(
                isCapReached = true,
                type = RewardType.COINS,
                amount = coinAdd,
                message = "⭐ 오늘 상한 완료! 선물 교환용 코인 +${coinAdd}개 획득! (총 ${state.totalCoins}개)$preservedPotionNote$bonusNote$couponNote",
                issuedCoupon = streakCoupon,
                potionApplied = false,
                remainingPotionWords = state.doubleTimeRemainingWords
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

    /**
     * 비-화이트리스트 앱 1초 사용 누적 및 60초 도달 시 1분 차감
     * - 앱을 홈/카톡으로 잠깐 전환해도 누적 초(usedSecondsInCurrentMinute)가 유지되어 59초 꼼수를 차단합니다.
     * @return 이번 틱에서 1분이 실제 차감되었으면 true
     */
    fun tickUsageSecond(state: UserRewardState): Boolean {
        if (state.todayEarnedMinutes <= 0) {
            state.usedSecondsInCurrentMinute = 0
            return false
        }

        state.usedSecondsInCurrentMinute += 1
        return if (state.usedSecondsInCurrentMinute >= 60) {
            state.usedSecondsInCurrentMinute = 0
            state.todayEarnedMinutes = (state.todayEarnedMinutes - 1).coerceAtLeast(0)
            saveState(state)
            true
        } else {
            // SharedPreferences 메모리 캐시에 즉시 반영(비동기 디스크 커밋)하여 1초 단위 loadState() 일관성 보장
            prefs.edit().putInt("usedSecondsInCurrentMinute", state.usedSecondsInCurrentMinute).apply()
            false
        }
    }

    fun persistPartialSeconds(state: UserRewardState) {
        prefs.edit().putInt("usedSecondsInCurrentMinute", state.usedSecondsInCurrentMinute.coerceIn(0, 59)).apply()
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
     * 코인으로 2배 시간 적립 포션 구매 후 보관함에 저장
     */
    fun buyPotion(state: UserRewardState, potionType: PotionType): PotionActionResult {
        if (state.totalCoins < potionType.costCoins) {
            return PotionActionResult(
                success = false,
                potionType = potionType,
                spentCoins = 0,
                ownedCount = state.getPotionCount(potionType),
                activeRemainingWords = state.doubleTimeRemainingWords,
                message = "코인이 부족해요! (${potionType.costCoins}코인 필요, 현재 ${state.totalCoins}코인)"
            )
        }

        state.totalCoins -= potionType.costCoins
        val newOwned = state.getPotionCount(potionType) + 1
        state.potionInventory[potionType.id] = newOwned
        saveState(state)

        return PotionActionResult(
            success = true,
            potionType = potionType,
            spentCoins = potionType.costCoins,
            ownedCount = newOwned,
            activeRemainingWords = state.doubleTimeRemainingWords,
            message = "${potionType.emoji} ${potionType.displayName} 구매 완료! 보관함에 담겼어요 (보유 ${newOwned}개)"
        )
    }

    /**
     * 보관함의 2배 시간 적립 포션을 사용(마시기)하여 횟수 충전
     * - 일일 상한에 이미 도달한 경우에는 낭비를 막기 위해 사용을 차단하고 안내 메시지를 반환합니다.
     */
    fun usePotion(state: UserRewardState, potionType: PotionType): PotionActionResult {
        val owned = state.getPotionCount(potionType)
        if (owned <= 0) {
            return PotionActionResult(
                success = false,
                potionType = potionType,
                spentCoins = 0,
                ownedCount = 0,
                activeRemainingWords = state.doubleTimeRemainingWords,
                message = "보유한 ${potionType.displayName}이 없어요! 먼저 코인으로 구매해 보세요."
            )
        }

        if (state.todayEarnedMinutes >= state.todayCapMinutes) {
            return PotionActionResult(
                success = false,
                potionType = potionType,
                spentCoins = 0,
                ownedCount = owned,
                activeRemainingWords = state.doubleTimeRemainingWords,
                message = "오늘 게임 시간 상한(${state.todayCapMinutes}분)을 이미 채웠어요!\n내일 공부할 때 마시면 2배로 적립돼요! 🌙",
                isCapAlreadyReached = true
            )
        }

        val remainingOwned = owned - 1
        if (remainingOwned <= 0) {
            state.potionInventory.remove(potionType.id)
        } else {
            state.potionInventory[potionType.id] = remainingOwned
        }
        state.doubleTimeRemainingWords = state.doubleTimeRemainingWords.coerceAtLeast(0) + potionType.charges
        saveState(state)

        return PotionActionResult(
            success = true,
            potionType = potionType,
            spentCoins = 0,
            ownedCount = remainingOwned,
            activeRemainingWords = state.doubleTimeRemainingWords,
            message = "${potionType.emoji} ${potionType.displayName} 발동! 다음 ${state.doubleTimeRemainingWords}단어 동안 게임 시간이 2배로 적립돼요!"
        )
    }

    /**
     * 코인을 추가 게임 시간(+10분)으로 2배 누진 교환 (100 -> 200 -> 400코인, 하루 최대 3회, 자정 초기화)
     */
    fun exchangeCoinsForBonusTime(state: UserRewardState): CoinExchangeResult {
        if (!RewardConfig.canExchangeMoreToday(state.todayCoinExchangeCount)) {
            return CoinExchangeResult(
                success = false,
                spentCoins = 0,
                addedMinutes = 0,
                nextCost = 0,
                exchangeCountToday = state.todayCoinExchangeCount,
                message = "오늘 최대 교환 횟수(${RewardConfig.MAX_DAILY_COIN_EXCHANGES}회)를 모두 사용했어요! 내일 자정에 초기화돼요.",
                isDailyLimitReached = true
            )
        }

        val cost = RewardConfig.getNextCoinExchangeCost(state.todayCoinExchangeCount)
        if (state.totalCoins < cost) {
            return CoinExchangeResult(
                success = false,
                spentCoins = 0,
                addedMinutes = 0,
                nextCost = cost,
                exchangeCountToday = state.todayCoinExchangeCount,
                message = "코인이 부족해요! (${cost}코인 필요, 현재 ${state.totalCoins}코인)",
                isDailyLimitReached = false
            )
        }

        state.totalCoins -= cost
        state.todayEarnedMinutes += RewardConfig.COIN_EXCHANGE_BONUS_MINUTES
        state.todayCoinExchangeCount += 1
        saveState(state)

        val limitReached = !RewardConfig.canExchangeMoreToday(state.todayCoinExchangeCount)
        val nextCost = if (limitReached) 0 else RewardConfig.getNextCoinExchangeCost(state.todayCoinExchangeCount)
        val msg = if (limitReached) {
            "🎉 ${cost}코인으로 게임 시간 +${RewardConfig.COIN_EXCHANGE_BONUS_MINUTES}분 충전 완료! (오늘 최대 ${RewardConfig.MAX_DAILY_COIN_EXCHANGES}회 모두 완료)"
        } else {
            "🎉 ${cost}코인으로 게임 시간 +${RewardConfig.COIN_EXCHANGE_BONUS_MINUTES}분 충전 완료! (다음 교환: ${nextCost}코인)"
        }
        return CoinExchangeResult(
            success = true,
            spentCoins = cost,
            addedMinutes = RewardConfig.COIN_EXCHANGE_BONUS_MINUTES,
            nextCost = nextCost,
            exchangeCountToday = state.todayCoinExchangeCount,
            message = msg,
            isDailyLimitReached = limitReached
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

    private fun parsePotionInventory(json: String): MutableMap<String, Int> {
        val map = mutableMapOf<String, Int>()
        return try {
            val obj = JSONObject(json)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val count = obj.optInt(key, 0)
                if (count > 0 && PotionType.fromId(key) != null) {
                    map[key] = count
                }
            }
            map
        } catch (_: Exception) {
            map
        }
    }

    private fun serializePotionInventory(inventory: Map<String, Int>): String {
        val obj = JSONObject()
        inventory.forEach { (key, count) ->
            if (count > 0 && PotionType.fromId(key) != null) {
                obj.put(key, count)
            }
        }
        return obj.toString()
    }
}

enum class RewardType { MINUTES, COINS }

data class RewardResult(
    val isCapReached: Boolean,
    val type: RewardType,
    val amount: Int,
    val message: String,
    val issuedCoupon: Coupon? = null,
    val potionApplied: Boolean = false,
    val remainingPotionWords: Int = 0
)

data class CoinExchangeResult(
    val success: Boolean,
    val spentCoins: Int,
    val addedMinutes: Int,
    val nextCost: Int,
    val exchangeCountToday: Int,
    val message: String,
    val isDailyLimitReached: Boolean = false
)

data class PotionActionResult(
    val success: Boolean,
    val potionType: PotionType,
    val spentCoins: Int,
    val ownedCount: Int,
    val activeRemainingWords: Int,
    val message: String,
    val isCapAlreadyReached: Boolean = false
)
