package com.reward.wordgame

import android.app.AlertDialog
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog as AppCompatAlertDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.reward.wordgame.data.WordRepository
import com.reward.wordgame.service.AppLogger
import com.reward.wordgame.service.SentencePuzzleHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * 5단계 학습 전 과정(단어 카드 -> 예문 퍼즐 -> 적응형 퀴즈 -> 보너스 문장 -> 진단 리포트)
 * 연타·찍기 차단 및 지연 재도전 통합 E2E 테스트
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AntiSpamE2ETest {

    private lateinit var activity: MainActivity

    @Before
    fun setUp() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        activity = controller.get()
        AppLogger.clearAllLogs()
        AppLogger.flushPendingTasks()
    }

    private fun advanceTime(ms: Long) {
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    }

    private fun latestDialog(): AppCompatAlertDialog {
        val dlg = ShadowAlertDialog.getLatestDialog()
        assertNotNull("Expected an AlertDialog to be showing", dlg)
        return dlg as AppCompatAlertDialog
    }

    @Test
    fun fullSessionAntiSpamAndDeferredRetryE2E() {
        // 0. 홈 -> 5단어 집중 학습 시작
        activity.findViewById<Button>(R.id.btnStartStudySession).performClick()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.viewStudy).visibility)

        val sessionWords = mutableListOf<com.reward.wordgame.model.WordItem>()

        // 1~2. 5단어 카드(2.5초 카운트다운 스킵 차단) + 예문 퍼즐(연타 차단 및 2회 누적 리셋)
        for (idx in 0 until 5) {
            val wordText = activity.findViewById<TextView>(R.id.tvEnglishWord).text.toString().trim()
            val word = WordRepository.words.first { it.word.equals(wordText, ignoreCase = true) }
            sessionWords.add(word)

            val btnConfirm = activity.findViewById<Button>(R.id.btnConfirmReadAloud)
            val btnGoSentence = activity.findViewById<Button>(R.id.btnGoToSentenceStep)

            if (idx == 0) {
                // 0.5초 시점: 아직 잠겨 있고 카운트다운 문구 표시
                advanceTime(500)
                assertFalse("0.5초 시점에는 자가 확인 버튼이 잠겨 있어야 함", btnConfirm.isEnabled)
                assertFalse("학습 확인 전에는 2단계 이동 불가", btnGoSentence.isEnabled)
                assertTrue(btnConfirm.text.toString().contains("초)"))
            }

            // 2.6초 경과 후 해금 확인
            advanceTime(2600)
            assertTrue("2.5초 경과 후 자가 확인 버튼 해금", btnConfirm.isEnabled)
            btnConfirm.performClick()
            assertTrue("확인 후 2단계 예문 퍼즐 버튼 해금", btnGoSentence.isEnabled)
            btnGoSentence.performClick()

            val pieceGroup = activity.findViewById<ChipGroup>(R.id.chipGroupStudySentencePieces)
            val slotGroup = activity.findViewById<ChipGroup>(R.id.chipGroupStudySentenceSlots)
            val tvFeedback = activity.findViewById<TextView>(R.id.tvStudySentenceFeedback)
            val expectedTokens = SentencePuzzleHelper.createSentencePuzzle(word.exampleEn).expectedTokens

            // 초기 0.8초 보호 구간 검증 (Word #1)
            if (idx == 0) {
                advanceTime(200)
                (pieceGroup.getChildAt(0) as Chip).performClick()
                assertTrue(tvFeedback.text.toString().contains("먼저 문장 소리를"))
            }

            advanceTime(900) // 초기 0.8초 보호 해제

            if (idx == 0) {
                // 연타 #1: 오답 클릭 후 100ms 만에 다른 조각 훑기 -> 쿨다운 차단 + 2초 진정 안내
                val wrongChips = (0 until pieceGroup.childCount)
                    .map { pieceGroup.getChildAt(it) as Chip }
                    .filter { it.text.toString() != expectedTokens[0] }
                wrongChips[0].performClick()
                advanceTime(100)
                wrongChips[1].performClick()
                assertTrue(
                    "연타 #1 시 진정 경고 문구 표시",
                    tvFeedback.text.toString().contains("막 누르지 말고")
                )

                // 2초 진정 쿨다운 경과 -> 1번 조각 맞힌 뒤 다시 연타 #2 -> 퍼즐 리셋 & 슬롯 초기화!
                advanceTime(2100)
                val firstCorrect = (0 until pieceGroup.childCount)
                    .map { pieceGroup.getChildAt(it) as Chip }
                    .first { it.isEnabled && it.text.toString() == expectedTokens[0] }
                firstCorrect.performClick()
                assertEquals(expectedTokens[0], (slotGroup.getChildAt(0) as Chip).text.toString())

                val wrong2 = (0 until pieceGroup.childCount)
                    .map { pieceGroup.getChildAt(it) as Chip }
                    .filter { it.isEnabled && it.text.toString() != expectedTokens[1] }
                wrong2[0].performClick()
                advanceTime(100)
                wrong2[minOf(1, wrong2.lastIndex)].performClick()

                assertTrue(
                    "연타 #2 누적 시 퍼즐 초기화 및 재셔플 안내",
                    tvFeedback.text.toString().contains("다시 섞였어요")
                )
                assertTrue(
                    "리셋 후 첫 슬롯이 [ ? ]로 초기화되어야 함",
                    (slotGroup.getChildAt(0) as Chip).text.toString().contains("?")
                )
                advanceTime(2100)
            }

            // 예문 정상 완성
            for (tok in expectedTokens) {
                val chip = (0 until pieceGroup.childCount)
                    .map { pieceGroup.getChildAt(it) as Chip }
                    .first { it.isEnabled && it.text.toString() == tok }
                chip.performClick()
                advanceTime(250)
            }
            val btnNext = activity.findViewById<Button>(R.id.btnNextWordAfterSentence)
            assertEquals(View.VISIBLE, btnNext.visibility)
            btnNext.performClick()
            advanceTime(200)
        }

        // 퀴즈 진입 다이얼로그 클릭
        latestDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        advanceTime(1200)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.viewQuiz).visibility)

        // 3. 적응형 퀴즈: 연타 차단 + 2회 오답 2.5초 카운트다운 + 발음 버튼 유지 + 큐 맨 뒤 지연 재도전
        val choiceButtons = listOf(
            activity.findViewById<Button>(R.id.btnQuizChoice1),
            activity.findViewById<Button>(R.id.btnQuizChoice2),
            activity.findViewById<Button>(R.id.btnQuizChoice3),
            activity.findViewById<Button>(R.id.btnQuizChoice4)
        )
        val firstQuizWord = sessionWords[0]
        val wrongChoices = choiceButtons.filter { it.visibility == View.VISIBLE && !it.text.toString().contains(firstQuizWord.meaning) }

        // 오답 #1 -> 100ms 뒤 오답 #2 광클 -> 쿨다운 중 연타 차단
        wrongChoices[0].performClick()
        advanceTime(100)
        wrongChoices[1].performClick()
        val tvQuizFb = activity.findViewById<TextView>(R.id.tvQuizFeedback)
        assertTrue(tvQuizFb.text.toString().contains("막 누르지 말고"))

        // 2초 쿨다운 후 진짜 오답 #2 -> 2회 오답 스캐폴딩 다이얼로그 발동!
        advanceTime(2100)
        wrongChoices[1].performClick()
        advanceTime(100)

        val scaffoldDlg = latestDialog()
        val posBtn = scaffoldDlg.getButton(AlertDialog.BUTTON_POSITIVE)
        val neuBtn = scaffoldDlg.getButton(AlertDialog.BUTTON_NEUTRAL)
        assertFalse("2회 오답 팝업 확인 버튼은 처음 2.5초 동안 잠겨 있어야 함", posBtn.isEnabled)
        assertTrue(posBtn.text.toString().contains("잘 보고 기억해요"))

        // 중립 버튼(발음 한 번 더 듣기) 클릭해도 팝업이 닫히지 않아야 함!
        neuBtn.performClick()
        assertTrue("발음 다시 듣기 클릭 시 팝업 유지", scaffoldDlg.isShowing)

        // 2.6초 후 해금 및 클릭 -> 첫 단어가 큐 맨 뒤로 이동!
        advanceTime(2600)
        assertTrue("2.5초 경과 후 확인 버튼 해금", posBtn.isEnabled)
        assertTrue(posBtn.text.toString().contains("다음 단어로"))
        posBtn.performClick()
        advanceTime(1200)

        // 다음 출제 단어가 방금 틀린 첫 단어가 아닌지 확인
        val nextPrompt = activity.findViewById<TextView>(R.id.tvQuizEnglishPrompt).text.toString()
        assertNotEquals("틀린 단어가 즉시 재출제되지 않고 뒤로 밀려야 함", firstQuizWord.word, nextPrompt)

        // 나머지 5문제 (뒤로 밀린 첫 단어 포함) 모두 정상 풀이
        val expectedQuizOrder = listOf(
            sessionWords[1],
            sessionWords[2],
            sessionWords[3],
            sessionWords[4],
            sessionWords[0]
        )
        var sawDeferredRetryBadge = false
        for (turn in 0 until 5) {
            val progressText = activity.findViewById<TextView>(R.id.tvQuizProgress).text.toString()
            if (progressText.contains("다시 도전")) {
                sawDeferredRetryBadge = true
            }
            val layoutChoice = activity.findViewById<View>(R.id.layoutQuizMultipleChoice)
            advanceTime(1100)
            if (layoutChoice.visibility == View.VISIBLE) {
                val target = expectedQuizOrder[turn]
                val correctBtn = choiceButtons.first { it.visibility == View.VISIBLE && it.text.toString().contains(target.meaning) }
                correctBtn.performClick()
            } else {
                val meaningText = activity.findViewById<TextView>(R.id.tvQuizMeaning).text.toString().trim()
                val target = sessionWords.first { it.meaning == meaningText }
                val slotsGroup = activity.findViewById<ChipGroup>(R.id.chipGroupAnswerSlots)
                val piecesGroup = activity.findViewById<ChipGroup>(R.id.chipGroupScrambledPieces)
                val letters = target.word.filter { it.isLetter() }.map { it.lowercaseChar() }
                val interactiveSlots = (0 until slotsGroup.childCount)
                    .map { (slotsGroup.getChildAt(it) as Chip).text.toString() }
                    .filter { it != "␣" && it != "-" }
                val needed = interactiveSlots.mapIndexedNotNull { i, s -> if (s == "_") letters[i] else null }
                for (ch in needed) {
                    val chip = (0 until piecesGroup.childCount)
                        .map { piecesGroup.getChildAt(it) as Chip }
                        .first { it.isEnabled && it.text.toString().equals(ch.toString(), ignoreCase = true) }
                    chip.performClick()
                    advanceTime(200)
                }
            }
            advanceTime(200)
            latestDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            advanceTime(200)
        }
        assertTrue("뒤로 밀렸던 첫 단어가 '(다시 도전!)' 배지와 함께 마지막에 재출제되어야 함", sawDeferredRetryBadge)

        // 4. 보너스 문장 챌린지 진입 + 연타 차단 + 완료
        latestDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        advanceTime(1000)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.viewSentenceQuiz).visibility)

        val bonusKo = activity.findViewById<TextView>(R.id.tvSentenceKorean).text.toString().trim()
        val bonusWord = sessionWords.first { it.exampleKo == bonusKo }
        val blankArea = activity.findViewById<View>(R.id.layoutSentenceBlankArea)
        val tvBonusFb = activity.findViewById<TextView>(R.id.tvSentenceFeedback)

        if (blankArea.visibility == View.VISIBLE) {
            val blankBtns = listOf(
                activity.findViewById<Button>(R.id.btnBlankChoice1),
                activity.findViewById<Button>(R.id.btnBlankChoice2),
                activity.findViewById<Button>(R.id.btnBlankChoice3),
                activity.findViewById<Button>(R.id.btnBlankChoice4)
            )
            val wrongBlanks = blankBtns.filter {
                it.visibility == View.VISIBLE && !Regex("\\b${Regex.escape(it.text.toString())}\\b", RegexOption.IGNORE_CASE).containsMatchIn(bonusWord.exampleEn)
            }
            wrongBlanks[0].performClick()
            advanceTime(100)
            wrongBlanks[1].performClick()
            assertTrue(tvBonusFb.text.toString().contains("막 누르지 말고"))
            advanceTime(2100)
            val correctBlank = blankBtns.first {
                it.visibility == View.VISIBLE && it.isEnabled && Regex("\\b${Regex.escape(it.text.toString())}\\b", RegexOption.IGNORE_CASE).containsMatchIn(bonusWord.exampleEn)
            }
            correctBlank.performClick()
        } else {
            val bonusPieces = activity.findViewById<ChipGroup>(R.id.chipGroupSentencePieces)
            val bonusTokens = SentencePuzzleHelper.createSentencePuzzle(bonusWord.exampleEn).expectedTokens
            val wrongPieces = (0 until bonusPieces.childCount)
                .map { bonusPieces.getChildAt(it) as Chip }
                .filter { it.text.toString() != bonusTokens[0] }
            wrongPieces[0].performClick()
            advanceTime(100)
            wrongPieces[1].performClick()
            assertTrue(tvBonusFb.text.toString().contains("막 누르지 말고"))
            advanceTime(2100)
            for (tok in bonusTokens) {
                val chip = (0 until bonusPieces.childCount)
                    .map { bonusPieces.getChildAt(it) as Chip }
                    .first { it.isEnabled && it.text.toString() == tok }
                chip.performClick()
                advanceTime(200)
            }
        }

        // 보너스 완료 -> 최종 결과 -> 홈 복귀
        latestDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        advanceTime(100)
        latestDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        advanceTime(200)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.viewHome).visibility)

        // 5. 진단 보고서 열람 + 로그 DB 정합성 최종 확인
        AppLogger.flushPendingTasks()
        activity.findViewById<Button>(R.id.btnOpenReport).performClick()
        val reportDlg = latestDialog()
        assertTrue(reportDlg.isShowing)

        val logs = AppLogger.getRecentLogs(limit = 500)
        val events = logs.map { it.eventName }
        assertTrue(events.contains("SESSION_START"))
        assertTrue(events.contains("SESSION_COMPLETE"))
        assertTrue(events.contains("SENTENCE_SPAM_TAP_DETECTED"))
        assertTrue(events.contains("QUIZ_SPAM_TAP_DETECTED"))
        assertTrue(events.contains("QUIZ_TWO_MISTAKES_PENALTY"))
        assertTrue(events.contains("BONUS_SENTENCE_SPAM_TAP_DETECTED"))
        assertTrue(events.contains("BONUS_SENTENCE_COMPLETED"))

        val navLog = logs.first { it.eventName == "NAVIGATE_TO_SENTENCE_STEP" }
        assertTrue(navLog.details.contains("dwellSec"))
        val penaltyLog = logs.first { it.eventName == "QUIZ_TWO_MISTAKES_PENALTY" }
        assertTrue(penaltyLog.details.contains("\"deferredToBack\":true"))
        val bonusLog = logs.first { it.eventName == "BONUS_SENTENCE_COMPLETED" }
        assertTrue(bonusLog.details.contains("durationSec") && bonusLog.details.contains("rapidSpamTaps"))

        val summary = AppLogger.getStudySummary(3)
        assertEquals(1, summary.totalSessionsCompleted)
        assertEquals(5, summary.quizCorrectCount)
        assertEquals(5, summary.sentencePuzzlesCompleted)
        assertEquals(1, summary.bonusSentencesCompleted)
        assertTrue("예문+퀴즈+보너스 연타가 정확히 합산되어야 함", summary.rapidSpamTapCount >= 4)
    }
}
