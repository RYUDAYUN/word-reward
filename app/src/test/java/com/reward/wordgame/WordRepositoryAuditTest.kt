package com.reward.wordgame

import com.reward.wordgame.data.WordRepository
import com.reward.wordgame.service.SentencePuzzleHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * 1,300개 영단어 데이터셋 영구 무결성 검증 테스트
 * - 중복 단어 0건, 26개 카테고리 각 50단어, 3단계 레벨 균형
 * - 모든 예문 완전문(4~8단어), 타깃 단어 포함, 중복 문장/연속 중복어 0건
 * - 문장 빈칸 채우기(Cloze) 및 치트키 제거 문장 퍼즐 정상 생성 검증
 */
class WordRepositoryAuditTest {

    @Test
    fun repositoryHas1300UniqueWordsAcross26CategoriesAnd3Levels() {
        val words = WordRepository.words
        assertEquals(1300, words.size)
        assertEquals((1..1300).toList(), words.map { it.id })

        // 26개 카테고리 각 50단어
        val categories = words.groupBy { it.category }
        assertEquals(26, categories.size)
        categories.forEach { (cat, list) ->
            assertEquals("Category '$cat' should have 50 words", 50, list.size)
        }

        // 대소문자 무시 100% 고유 단어 (중복 0건)
        val lowerWords = words.map { it.word.trim().lowercase(Locale.US) }
        assertEquals(1300, lowerWords.toSet().size)

        // Level 1, 2, 3 모두 의미 있게 분포
        val levelCounts = words.groupingBy { it.level }.eachCount()
        assertTrue((levelCounts[1] ?: 0) >= 300)
        assertTrue((levelCounts[2] ?: 0) >= 300)
        assertTrue((levelCounts[3] ?: 0) >= 200)
    }

    @Test
    fun allExamplesAreCompleteUniqueSentencesContainingTargetWord() {
        val words = WordRepository.words
        val seenSentences = mutableSetOf<String>()

        for (item in words) {
            val ex = item.exampleEn.trim()
            assertTrue("#${item.id} '${item.word}' example should start with uppercase: $ex", ex.first().isUpperCase())
            assertTrue("#${item.id} '${item.word}' example should end with punctuation: $ex", ex.last() in setOf('.', '!', '?'))

            val rawTokens = ex.split(Regex("\\s+"))
            assertTrue("#${item.id} '${item.word}' example should have 4..8 words: $ex", rawTokens.size in 4..8)

            // 연속 중복 단어 금지 (예: "Flat flat", "Four four")
            for (i in 0 until rawTokens.size - 1) {
                val a = rawTokens[i].lowercase(Locale.US).filter { it.isLetter() }
                val b = rawTokens[i + 1].lowercase(Locale.US).filter { it.isLetter() }
                if (a.isNotEmpty() && b.isNotEmpty()) {
                    assertFalse("#${item.id} duplicate consecutive word '$a' in: $ex", a == b)
                }
            }

            // 중복 예문 금지
            assertTrue("#${item.id} duplicate sentence: $ex", seenSentences.add(ex.lowercase(Locale.US)))

            // 문장 빈칸 채우기(Cloze)에서 타깃 단어 정상 매칭 확인
            val blank = SentencePuzzleHelper.createSentenceBlankQuiz(item, words)
            assertNotNull("#${item.id} '${item.word}' failed to match in example: $ex", blank)

            // 치트키 제거 문장 퍼즐 최소 3조각 이상 보장
            val puzzle = SentencePuzzleHelper.createSentencePuzzle(ex)
            assertTrue("#${item.id} puzzle should have >= 3 chunks: $ex", puzzle.expectedTokens.size >= 3)
            assertFalse("#${item.id} puzzle last token should strip punctuation: ${puzzle.expectedTokens.last()}",
                puzzle.expectedTokens.last().last() in setOf('.', '!', '?'))
        }
    }

    @Test
    fun previouslyBrokenEntriesAndKoreanTyposAreFixed() {
        val byId = WordRepository.words.associateBy { it.id }

        // #203 mother가 father 예문이 아닌지 확인
        val mother = byId[203]!!
        assertEquals("mother", mother.word)
        assertTrue(mother.exampleEn.lowercase(Locale.US).contains("mother"))
        assertFalse(mother.exampleEn.lowercase(Locale.US).contains("father"))

        // #1269 medicine, #1270, #1271, #1273 타깃 단어 포함 확인
        listOf(1269, 1270, 1271, 1273).forEach { id ->
            val w = byId[id]!!
            assertNotNull("ID $id (${w.word}) must appear in exampleEn", SentencePuzzleHelper.createSentenceBlankQuiz(w, WordRepository.words))
        }

        // 한글 오타 및 잘못된 발음 재발 방지
        for (item in WordRepository.words) {
            assertFalse("#${item.id} contains typo 돌맹이", item.meaning.contains("돌맹이") || item.exampleKo.contains("돌맹이"))
            assertFalse("#${item.id} contains typo 꾸러기에요", item.exampleKo.contains("꾸러기에요"))
            assertFalse("#${item.id} contains redundant 바지 바지", item.exampleKo.contains("바지 바지"))
            assertFalse("#${item.id} headphone should not say 귀마개", item.word.equals("headphone", true) && item.meaning.contains("귀마개"))
        }

        // 미국식 발음 수정 검증
        val byWord = WordRepository.words.associateBy { it.word.lowercase(Locale.US) }
        assertEquals("리코드", byWord["record"]?.pronunciation)
        assertEquals("오픈", byWord["often"]?.pronunciation)
        assertEquals("래프", byWord["laugh"]?.pronunciation)
        assertEquals("저래프", byWord["giraffe"]?.pronunciation)
        assertEquals("캐멀", byWord["camel"]?.pronunciation)
        assertEquals("스터먹", byWord["stomach"]?.pronunciation)
        assertEquals("그래스", byWord["grass"]?.pronunciation)
    }
}
