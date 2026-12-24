package com.reward.wordgame.service

import com.reward.wordgame.model.WordItem
import java.util.Locale

/**
 * 적응형 퀴즈 및 문장 퍼즐 생성 도우미
 * 1. 문장 어순 퍼즐에서 '대문자/마침표 치트키' 제거 (순수 영어 어순·의미 이해 유도)
 * 2. 문장 빈칸 채우기(Cloze) 퍼즐 생성
 * 3. 복습 단계(Stage)별 적응형 퀴즈 유형 결정 (듣기/보기 4지선다 -> 빈칸 파닉스 철자 -> 전체 철자)
 * 4. 공백('ice cream') 및 하이픈('T-shirt') 포함 단어의 깔끔한 철자 슬롯 처리
 */
object SentencePuzzleHelper {

    enum class AdaptiveQuizType {
        LISTENING_CHOICE,   // 🎧 원어민 발음 듣고 뜻 4지선다 (Stage 0)
        READING_CHOICE,     // 👀 영단어 보고 뜻 4지선다 (Stage 0)
        PHONICS_CLOZE,      // 🔤 핵심 글자 2~3개 빈칸 채우기 (Stage 1)
        FULL_SPELLING       // 🧩 전체 알파벳 배열 퍼즐 (Stage 2+)
    }

    data class SentencePuzzleData(
        val expectedTokens: List<String>,  // 조각 표시용 (문두 대문자/문말 구두점 제거)
        val finalSentence: String          // 완성 시 보여줄 원래 문장 (대문자·구두점 복원)
    )

    data class SentenceBlankQuiz(
        val maskedSentence: String,
        val correctWord: String,
        val options: List<String>
    )

    data class SpellingSlot(
        val displayChar: Char,
        val isInteractive: Boolean,        // 알파벳만 상호작용, 공백/하이픈은 고정 표시
        val isPreFilled: Boolean = false   // PHONICS_CLOZE에서 미리 공개된 글자
    )

    data class SpellingClozeData(
        val slots: List<SpellingSlot>,
        val missingLetters: List<Char>,    // 순서대로 채워야 할 정답 글자들
        val scrambledChoices: List<Char>   // 정답 글자 + 방해 글자 2개 셔플
    )

    // 문장 첫머리가 아니어도 항상 대문자를 유지해야 하는 고유명사/대명사
    private val ALWAYS_CAPITALIZED_WORDS = setOf(
        "i", "i'm", "i'll", "i've", "i'd",
        "english", "korean", "korea", "tv", "ok", "wi-fi", "t-shirt",
        "sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday",
        "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december",
        "mars", "earth", "t-rex", "chuseok", "mom", "dad", "grandma", "grandpa", "uncle's"
    )

    private val VOWELS = setOf('a', 'e', 'i', 'o', 'u')
    private val DISTRACTOR_LETTERS = listOf('a', 'e', 'i', 'o', 'u', 'r', 's', 't', 'n', 'l', 'm', 'p', 'c', 'd')

    /**
     * 복습 단계(reviewStage)와 단어 길이에 따라 아이에게 가장 효과적인 퀴즈 유형을 자동 선택
     */
    fun chooseQuizType(reviewStage: Int, word: WordItem, questionIndex: Int): AdaptiveQuizType {
        val letterCount = word.word.count { it in 'a'..'z' || it in 'A'..'Z' }
        return when {
            reviewStage <= 0 -> {
                // 첫 도전: 듣기 4지선다와 읽기 4지선다를 번갈아 출제해 수용 어휘 & 자신감 형성
                if (questionIndex % 2 == 0) AdaptiveQuizType.LISTENING_CHOICE
                else AdaptiveQuizType.READING_CHOICE
            }
            reviewStage == 1 -> {
                // 2회독: 핵심 글자 빈칸 채우기(파닉스) — 3글자 이하 짧은 단어는 전체 철자로 바로 도전
                if (letterCount <= 3) AdaptiveQuizType.FULL_SPELLING
                else AdaptiveQuizType.PHONICS_CLOZE
            }
            else -> {
                // 3회독 이상: 완전 철자 퍼즐 (10글자 초과의 긴 구/복합어는 빈칸 철자로 부담 경감)
                if (letterCount > 10) AdaptiveQuizType.PHONICS_CLOZE
                else AdaptiveQuizType.FULL_SPELLING
            }
        }
    }

    /**
     * 문장을 자연스러운 의미 덩어리로 분할하되,
     * 문두 대문자와 문말 구두점(.!?)을 제거해 '시각 치트키' 없이 영어 어순을 고민하게 만듭니다.
     */
    fun createSentencePuzzle(sentence: String): SentencePuzzleData {
        val trimmed = sentence.trim()
        val rawWords = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (rawWords.isEmpty()) return SentencePuzzleData(emptyList(), trimmed)

        // 1. 각 단어에서 문말 구두점 제거 및 문두 대문자 소문자화 (고유명사/I는 유지)
        val cleanedWords = rawWords.mapIndexed { idx, raw ->
            val noTrailingPunct = raw.trimEnd('.', '!', '?')
            if (idx == 0) {
                normalizeInitialCapital(noTrailingPunct)
            } else {
                noTrailingPunct
            }
        }.filter { it.isNotBlank() }

        // 2. 4~5개 청크가 되도록 관사+명사만 자연스럽게 묶기 (최소 3개 이상 유지)
        val chunks = if (cleanedWords.size <= 5) {
            cleanedWords
        } else {
            val articles = setOf("the", "a", "an", "my", "your", "our", "this", "that")
            val merged = mutableListOf<String>()
            var i = 0
            while (i < cleanedWords.size) {
                val w = cleanedWords[i]
                if (w.lowercase(Locale.US) in articles && i + 1 < cleanedWords.size && merged.size + (cleanedWords.size - i - 1) >= 4) {
                    merged.add("$w ${cleanedWords[i + 1]}")
                    i += 2
                } else {
                    merged.add(w)
                    i++
                }
            }
            if (merged.size in 4..6) merged else cleanedWords
        }

        return SentencePuzzleData(
            expectedTokens = chunks,
            finalSentence = trimmed
        )
    }

    private fun normalizeInitialCapital(word: String): String {
        val lower = word.lowercase(Locale.US)
        val baseWithoutPunct = lower.trimEnd(',', ';', ':')
        if (baseWithoutPunct in ALWAYS_CAPITALIZED_WORDS) {
            return word
        }
        // 약어(모두 대문자, 예: TV, OK) 유지
        if (word.length >= 2 && word.all { !it.isLetter() || it.isUpperCase() }) {
            return word
        }
        return word.replaceFirstChar { it.lowercase(Locale.US) }
    }

    /**
     * 문장 빈칸 채우기(Cloze) 퀴즈 생성: 예문 속 목표 단어를 [ ____ ]로 가리고 4지선다 제시
     */
    fun createSentenceBlankQuiz(target: WordItem, pool: List<WordItem>): SentenceBlankQuiz? {
        val targetWord = target.word.trim()
        val escaped = Regex.escape(targetWord)
        // 단어나 굴절형(복수/과거/-ing) 매칭
        val regex = Regex("\\b$escaped(?:s|es|ed|ing)?\\b", RegexOption.IGNORE_CASE)
        val match = regex.find(target.exampleEn)
        val masked = if (match != null) {
            target.exampleEn.replaceRange(match.range, "[ ____ ]")
        } else {
            return null
        }

        val correctForm = match.value
        // 같은 카테고리 우선으로 오답 3개 선별
        val sameCat = pool.filter { it.id != target.id && it.category == target.category && !it.word.equals(targetWord, true) }
        val otherCat = pool.filter { it.id != target.id && it.category != target.category && !it.word.equals(targetWord, true) }
        val distractors = (sameCat.shuffled().take(2) + otherCat.shuffled())
            .distinctBy { it.word.lowercase(Locale.US) }
            .filter { !it.word.equals(correctForm, true) }
            .take(3)
            .map { it.word }

        val options = (listOf(correctForm) + distractors).shuffled()
        return SentenceBlankQuiz(
            maskedSentence = masked,
            correctWord = correctForm,
            options = options
        )
    }

    /**
     * 전체 철자 퍼즐 슬롯 구성 (공백/하이픈은 고정 구분자로 표시하고 알파벳만 퍼즐 조각으로 추출)
     */
    fun buildFullSpellingSlots(word: String): Pair<List<SpellingSlot>, List<Char>> {
        val slots = mutableListOf<SpellingSlot>()
        val interactiveLetters = mutableListOf<Char>()

        for (ch in word.trim()) {
            if (ch.isLetter()) {
                val lower = ch.lowercaseChar()
                slots.add(SpellingSlot(displayChar = lower, isInteractive = true, isPreFilled = false))
                interactiveLetters.add(lower)
            } else if (ch == ' ' || ch == '-') {
                slots.add(SpellingSlot(displayChar = ch, isInteractive = false, isPreFilled = true))
            }
        }
        return Pair(slots, interactiveLetters)
    }

    /**
     * 2회독용 빈칸 파닉스 철자 채우기(Cloze Spelling) 생성
     * - 단어 길이의 약 40%(최소 2개, 최대 4개)만 빈칸 처리 (모음/핵심 음소 우선)
     * - 정답 글자 + 방해 글자 2개를 섞어 제공
     */
    fun buildPhonicsCloze(word: String): SpellingClozeData {
        val trimmed = word.trim()
        val letterIndices = trimmed.indices.filter { trimmed[it].isLetter() }
        val blankTargetCount = when {
            letterIndices.size <= 4 -> 2
            letterIndices.size <= 7 -> 3
            else -> 4
        }.coerceAtMost(letterIndices.size)

        // 첫 글자 다음부터 모음을 우선 선택하되 부족하면 중간/끝 자음으로 채움
        val vowelPositions = letterIndices.filter { it > 0 && trimmed[it].lowercaseChar() in VOWELS }
        val consonantPositions = letterIndices.filter { it > 0 && trimmed[it].lowercaseChar() !in VOWELS }
        val selectedBlanks = mutableSetOf<Int>()

        for (pos in vowelPositions) {
            if (selectedBlanks.size < blankTargetCount) selectedBlanks.add(pos)
        }
        for (pos in consonantPositions.shuffled()) {
            if (selectedBlanks.size < blankTargetCount) selectedBlanks.add(pos)
        }
        if (selectedBlanks.size < blankTargetCount && letterIndices.isNotEmpty()) {
            selectedBlanks.add(letterIndices.first())
        }

        val slots = mutableListOf<SpellingSlot>()
        val missingLetters = mutableListOf<Char>()
        for (idx in trimmed.indices) {
            val ch = trimmed[idx]
            if (ch.isLetter()) {
                val lower = ch.lowercaseChar()
                if (idx in selectedBlanks) {
                    slots.add(SpellingSlot(displayChar = lower, isInteractive = true, isPreFilled = false))
                    missingLetters.add(lower)
                } else {
                    slots.add(SpellingSlot(displayChar = lower, isInteractive = false, isPreFilled = true))
                }
            } else if (ch == ' ' || ch == '-') {
                slots.add(SpellingSlot(displayChar = ch, isInteractive = false, isPreFilled = true))
            }
        }

        val distractorCandidates = DISTRACTOR_LETTERS.filter { it !in missingLetters }.shuffled().take(2)
        val scrambled = (missingLetters + distractorCandidates).shuffled()

        return SpellingClozeData(
            slots = slots,
            missingLetters = missingLetters,
            scrambledChoices = scrambled
        )
    }

    /**
     * 4지선다 뜻 고르기 보기 생성 (같은 카테고리 오답 2개 + 다른 카테고리 오답 1개로 적절한 변별력 확보)
     */
    fun buildMeaningOptions(target: WordItem, pool: List<WordItem>): List<WordItem> {
        val sameCat = pool.filter {
            it.id != target.id && it.category == target.category && it.meaning != target.meaning
        }.shuffled().take(2)
        val otherCat = pool.filter {
            it.id != target.id && it.category != target.category && it.meaning != target.meaning
        }.shuffled().take(3 - sameCat.size)

        return (listOf(target) + sameCat + otherCat).shuffled()
    }
}
