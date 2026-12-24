package com.reward.wordgame

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reward.wordgame.data.WordDatabaseHelper
import com.reward.wordgame.model.WordItem
import com.reward.wordgame.service.PhonicsHelper
import com.reward.wordgame.service.PronunciationEvaluator
import com.reward.wordgame.service.SentencePuzzleHelper
import com.reward.wordgame.service.SentencePuzzleHelper.AdaptiveQuizType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LearningEngineTest {

    private lateinit var context: Context
    private lateinit var wordDb: WordDatabaseHelper

    private val sampleWords = listOf(
        WordItem(1, "dog", "개, 강아지", "독", "🐶", "동물 & 곤충", 1, "I like my friendly dog.", "나는 다정한 강아지를 좋아해요."),
        WordItem(2, "cat", "고양이", "캣", "🐱", "동물 & 곤충", 1, "The little cat sleeps well.", "작은 고양이가 잘 자요."),
        WordItem(3, "elephant", "코끼리", "엘리펀트", "🐘", "동물 & 곤충", 2, "An elephant has big ears.", "코끼리는 큰 귀를 가지고 있어요."),
        WordItem(4, "firefighter", "소방관", "파이어파이터", "🧑‍🚒", "가족 & 사람", 3, "The brave firefighter helps people.", "용감한 소방관이 사람들을 도와요."),
        WordItem(5, "apple", "사과", "애플", "🍎", "맛있는 음식 & 과일", 1, "I eat a sweet apple.", "나는 달콤한 사과를 먹어요."),
        WordItem(6, "T-shirt", "티셔츠", "티셔츠", "👕", "의류 & 패션", 1, "He wears a cool T-shirt.", "그는 멋진 티셔츠를 입어요."),
        WordItem(7, "ice cream", "아이스크림", "아이스크림", "🍦", "맛있는 음식 & 과일", 2, "We love cold ice cream.", "우리는 시원한 아이스크림을 좋아해요.")
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("word_study_history.db")
        wordDb = WordDatabaseHelper(context)
    }

    @After
    fun tearDown() {
        wordDb.close()
    }

    @Test
    fun pronunciationEvaluatorHandlesNumbersHomophonesAndCandidates() {
        // 숫자 정규화: "8" -> "eight", "10" -> "ten", "1st" -> "first"
        assertEquals(100, PronunciationEvaluator.evaluate("eight", "8").score)
        assertEquals(100, PronunciationEvaluator.evaluate("ten", "10").score)
        assertEquals(100, PronunciationEvaluator.evaluate("first", "1st").score)

        // 동음이의어 정답 인정
        assertEquals(100, PronunciationEvaluator.evaluate("sea", "see").score)
        assertEquals(100, PronunciationEvaluator.evaluate("one", "won").score)
        assertEquals(100, PronunciationEvaluator.evaluate("eight", "ate").score)
        assertEquals(100, PronunciationEvaluator.evaluate("eye", "I").score)
        assertEquals(100, PronunciationEvaluator.evaluate("knight", "night").score)

        // N-best 다중 후보 탐색
        val multi = PronunciationEvaluator.evaluateCandidates("sea", listOf("she", "see", "tea"))
        assertTrue(multi.isSuccess)
        assertEquals(100, multi.score)

        // 무음/빈 후보는 절대 100점 통과가 아닌 0점 실패 반환
        val empty = PronunciationEvaluator.evaluateCandidates("dog", emptyList())
        assertFalse(empty.isSuccess)
        assertEquals(0, empty.score)

        // 하이픈/복합어 정규화
        assertEquals(100, PronunciationEvaluator.evaluate("T-shirt", "t shirt").score)
        assertEquals(100, PronunciationEvaluator.evaluate("ice cream", "icecream").score)
    }

    @Test
    fun phonicsHelperSplitsSyllablesAndMarksSilentLetters() {
        val knife = PhonicsHelper.getGuide("knife")
        assertTrue(knife.syllableDisplay.contains("(k)"))
        assertNotNull(knife.silentLettersHint)

        val elephant = PhonicsHelper.getGuide("elephant")
        assertEquals("el · e · phant", elephant.syllableDisplay)

        val island = PhonicsHelper.getGuide("island")
        assertTrue(island.syllableDisplay.contains("(s)"))
    }

    @Test
    fun sentencePuzzleRemovesCapitalAndPeriodSpoilers() {
        val puzzle = SentencePuzzleHelper.createSentencePuzzle("The little cat sleeps well.")
        assertTrue(puzzle.expectedTokens.first().first().isLowerCase())
        assertFalse(puzzle.expectedTokens.last().endsWith("."))
        assertEquals("The little cat sleeps well.", puzzle.finalSentence)

        // 고유명사/I는 대문자 유지
        val iPuzzle = SentencePuzzleHelper.createSentencePuzzle("I like English on Sunday.")
        assertEquals("I", iPuzzle.expectedTokens.first())
        assertEquals("Sunday", iPuzzle.expectedTokens.last())
    }

    @Test
    fun spellingSlotsKeepHyphenAndSpaceAsNonInteractiveSeparators() {
        val (tshirtSlots, tshirtLetters) = SentencePuzzleHelper.buildFullSpellingSlots("T-shirt")
        assertEquals(listOf('t', 's', 'h', 'i', 'r', 't'), tshirtLetters)
        assertFalse(tshirtSlots[1].isInteractive)
        assertEquals('-', tshirtSlots[1].displayChar)

        val (iceCreamSlots, iceCreamLetters) = SentencePuzzleHelper.buildFullSpellingSlots("ice cream")
        assertEquals("icecream".toList(), iceCreamLetters)
        assertFalse(iceCreamSlots[3].isInteractive)
        assertEquals(' ', iceCreamSlots[3].displayChar)
    }

    @Test
    fun adaptiveQuizProgressesByReviewStage() {
        val elephant = sampleWords[2]
        val dog = sampleWords[0]
        val firefighter = sampleWords[3]

        assertEquals(AdaptiveQuizType.LISTENING_CHOICE, SentencePuzzleHelper.chooseQuizType(0, elephant, 0))
        assertEquals(AdaptiveQuizType.READING_CHOICE, SentencePuzzleHelper.chooseQuizType(0, elephant, 1))
        assertEquals(AdaptiveQuizType.PHONICS_CLOZE, SentencePuzzleHelper.chooseQuizType(1, elephant, 0))
        assertEquals(AdaptiveQuizType.FULL_SPELLING, SentencePuzzleHelper.chooseQuizType(1, dog, 0))
        assertEquals(AdaptiveQuizType.FULL_SPELLING, SentencePuzzleHelper.chooseQuizType(2, elephant, 0))
        assertEquals(AdaptiveQuizType.PHONICS_CLOZE, SentencePuzzleHelper.chooseQuizType(2, firefighter, 0))
    }

    @Test
    fun phonicsClozeProvidesBlanksAndDistractors() {
        val cloze = SentencePuzzleHelper.buildPhonicsCloze("elephant")
        assertTrue(cloze.missingLetters.size in 2..4)
        assertEquals(cloze.missingLetters.size + 2, cloze.scrambledChoices.size)
        assertTrue(cloze.slots.any { it.isPreFilled })
        assertTrue(cloze.slots.any { it.isInteractive })
    }

    @Test
    fun sentenceBlankQuizMasksTargetWord() {
        val blank = SentencePuzzleHelper.createSentenceBlankQuiz(sampleWords[0], sampleWords)
        assertNotNull(blank)
        assertEquals("I like my friendly [ ____ ].", blank!!.maskedSentence)
        assertEquals("dog", blank.correctWord)
        assertEquals(4, blank.options.size)
        assertTrue(blank.options.contains("dog"))
    }

    @Test
    fun wordDatabaseDemotesOnFailureAndOrdersByLevelAndCategory() {
        val baseTime = 1_700_000_000_000L

        // 정답 2회로 stage 2까지 상승 후 오답 발생 -> stage 1로 강등 & incorrectCount 증가
        wordDb.recordWordStudy(1, isCorrect = true, nowMs = baseTime)
        wordDb.recordWordStudy(1, isCorrect = true, nowMs = baseTime + 1000)
        assertEquals(2, wordDb.getWordProgress(1)?.reviewStage)

        wordDb.recordWordStudy(1, isCorrect = false, nowMs = baseTime + 2000)
        val afterFail = wordDb.getWordProgress(1)!!
        assertEquals(1, afterFail.reviewStage)
        assertEquals(1, afterFail.incorrectCount)

        // 신규 큐는 Level 1이 Level 2/3보다 먼저 배치됨
        val queue = wordDb.getStudyQueue(sampleWords, nowMs = baseTime + 3000)
        val unstudiedInQueue = queue.filter { it.id != 1 }
        val firstLevel2Idx = unstudiedInQueue.indexOfFirst { it.level == 2 }
        val lastLevel1Idx = unstudiedInQueue.indexOfLast { it.level == 1 }
        assertTrue("Level 1 words must appear before Level 2", lastLevel1Idx < firstLevel2Idx)

        // 취약 단어 목록 및 도감 통계 검증
        val weak = wordDb.getWeakWords(sampleWords)
        assertEquals(listOf(1), weak.map { it.id })
        val overall = wordDb.getOverallMasteryStats(sampleWords)
        assertEquals(1, overall.learnedWords)
        assertEquals(1, overall.weakWords)
    }
}
