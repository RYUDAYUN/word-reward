package com.reward.wordgame.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.reward.wordgame.model.WordItem

/**
 * 단어 학습 이력 및 간격 반복(Spaced Repetition) 데이터베이스
 *
 * 12세 아동 맞춤형 단계별 간격 반복 & 스캐폴딩(Scaffolding):
 * - reviewStage 0: 미학습 -> 레벨 1 -> 레벨 2 -> 레벨 3 순 + 주제(카테고리)별 묶음 출제
 * - reviewStage 1: 1회 학습 완료 -> 10분 후 복습 대상
 * - reviewStage 2: 2회 연속 정답 -> 1일(24시간) 후 복습 대상
 * - reviewStage 3: 3회 연속 정답 -> 3일 후 복습 대상
 * - reviewStage 4: 4회 연속 정답 -> 7일 후 복습 대상 (마스터!)
 * - 퀴즈 오답 시 isCorrect = false 기록 -> stage 1(10분 뒤)로 강등되어 취약 단어 집중 복습
 */
class WordDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "word_study_history.db"
        private const val DATABASE_VERSION = 1

        const val TABLE_WORD_PROGRESS = "word_progress"
        const val COL_WORD_ID = "word_id"
        const val COL_STUDY_COUNT = "study_count"
        const val COL_CORRECT_COUNT = "correct_count"
        const val COL_INCORRECT_COUNT = "incorrect_count"
        const val COL_REVIEW_STAGE = "review_stage"
        const val COL_LAST_STUDIED_TIME = "last_studied_time"
        const val COL_NEXT_REVIEW_TIME = "next_review_time"

        // 복습 간격 (밀리초)
        val REVIEW_INTERVALS_MS = longArrayOf(
            0L,                        // Stage 0: 신규 단어 (즉시 가능)
            10 * 60 * 1000L,           // Stage 1: 10분 후 재등장 (당일 단기 기억 강화)
            24 * 60 * 60 * 1000L,      // Stage 2: 1일 후 재등장 (익일 망각 방지)
            3 * 24 * 60 * 60 * 1000L,  // Stage 3: 3일 후
            7 * 24 * 60 * 60 * 1000L   // Stage 4: 7일 후 (장기 기억 정착)
        )
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createTableSql = """
            CREATE TABLE $TABLE_WORD_PROGRESS (
                $COL_WORD_ID INTEGER PRIMARY KEY,
                $COL_STUDY_COUNT INTEGER NOT NULL DEFAULT 0,
                $COL_CORRECT_COUNT INTEGER NOT NULL DEFAULT 0,
                $COL_INCORRECT_COUNT INTEGER NOT NULL DEFAULT 0,
                $COL_REVIEW_STAGE INTEGER NOT NULL DEFAULT 0,
                $COL_LAST_STUDIED_TIME INTEGER NOT NULL DEFAULT 0,
                $COL_NEXT_REVIEW_TIME INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent()
        db.execSQL(createTableSql)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_WORD_PROGRESS")
        onCreate(db)
    }

    /**
     * 단어 학습 결과 기록
     * - isCorrect = true  -> reviewStage 상승 (최대 4)
     * - isCorrect = false -> incorrectCount 증가 및 reviewStage 1(10분 뒤 빠른 복습)로 강등
     */
    fun recordWordStudy(wordId: Int, isCorrect: Boolean, nowMs: Long = System.currentTimeMillis()) {
        val db = writableDatabase

        val cursor = db.query(
            TABLE_WORD_PROGRESS,
            null,
            "$COL_WORD_ID = ?",
            arrayOf(wordId.toString()),
            null, null, null
        )

        var studyCount = 0
        var correctCount = 0
        var incorrectCount = 0
        var stage = 0

        val exists = cursor.moveToFirst()
        if (exists) {
            studyCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_STUDY_COUNT))
            correctCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_CORRECT_COUNT))
            incorrectCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_INCORRECT_COUNT))
            stage = cursor.getInt(cursor.getColumnIndexOrThrow(COL_REVIEW_STAGE))
        }
        cursor.close()

        studyCount++
        if (isCorrect) {
            correctCount++
            stage = (stage + 1).coerceAtMost(4)
        } else {
            incorrectCount++
            stage = 1 // 틀린 단어는 1단계(10분 뒤)로 강등하여 빠른 재복습 보장
        }

        val interval = REVIEW_INTERVALS_MS[stage]
        val nextReviewTime = nowMs + interval

        val values = ContentValues().apply {
            put(COL_WORD_ID, wordId)
            put(COL_STUDY_COUNT, studyCount)
            put(COL_CORRECT_COUNT, correctCount)
            put(COL_INCORRECT_COUNT, incorrectCount)
            put(COL_REVIEW_STAGE, stage)
            put(COL_LAST_STUDIED_TIME, nowMs)
            put(COL_NEXT_REVIEW_TIME, nextReviewTime)
        }

        if (exists) {
            db.update(TABLE_WORD_PROGRESS, values, "$COL_WORD_ID = ?", arrayOf(wordId.toString()))
        } else {
            db.insert(TABLE_WORD_PROGRESS, null, values)
        }
    }

    /**
     * 전체 단어 진도 맵 조회
     */
    fun getAllProgressMap(): Map<Int, WordProgressInfo> {
        val db = readableDatabase
        val wordStatsMap = mutableMapOf<Int, WordProgressInfo>()
        val cursor = db.query(TABLE_WORD_PROGRESS, null, null, null, null, null, null)
        while (cursor.moveToNext()) {
            val id = cursor.getInt(cursor.getColumnIndexOrThrow(COL_WORD_ID))
            val studyCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_STUDY_COUNT))
            val correctCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_CORRECT_COUNT))
            val incorrectCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_INCORRECT_COUNT))
            val stage = cursor.getInt(cursor.getColumnIndexOrThrow(COL_REVIEW_STAGE))
            val nextTime = cursor.getLong(cursor.getColumnIndexOrThrow(COL_NEXT_REVIEW_TIME))
            wordStatsMap[id] = WordProgressInfo(
                wordId = id,
                studyCount = studyCount,
                reviewStage = stage,
                nextReviewTime = nextTime,
                correctCount = correctCount,
                incorrectCount = incorrectCount
            )
        }
        cursor.close()
        return wordStatsMap
    }

    /**
     * 스캐폴딩(Scaffolding) 기반 학습 큐 생성
     * - preferredCategory 지정 시 해당 주제 단어만 대상으로 구성
     * - 우선순위:
     *   1. 복습 도래 단어 (틀렸던 취약 단어 최우선, 이후 복습 시간 경과 순)
     *   2. 신규 단어 (Level 1 -> Level 2 -> Level 3 순, 같은 주제끼리 묶어 스키마 연결 극대화)
     *   3. 아직 복습 시간이 도래하지 않은 단어 (복습 예정 시간이 가까운 순)
     */
    fun getStudyQueue(
        allWords: List<WordItem>,
        preferredCategory: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): List<WordItem> {
        val wordStatsMap = getAllProgressMap()
        val scopedWords = if (preferredCategory != null) {
            allWords.filter { it.category == preferredCategory }
        } else {
            allWords
        }
        if (scopedWords.isEmpty()) return emptyList()

        val dueForReview = mutableListOf<WordItem>()
        val unstudied = mutableListOf<WordItem>()
        val futureReview = mutableListOf<WordItem>()

        for (item in scopedWords) {
            val stat = wordStatsMap[item.id]
            if (stat == null || stat.studyCount == 0) {
                unstudied.add(item)
            } else if (stat.nextReviewTime <= nowMs) {
                dueForReview.add(item)
            } else {
                futureReview.add(item)
            }
        }

        // 1. 복습 도래 단어: 과거 오답이 있었던 취약 단어 우선, 다음은 가장 오래 기다린 단어 순
        dueForReview.sortWith(
            compareByDescending<WordItem> { wordStatsMap[it.id]?.incorrectCount ?: 0 }
                .thenBy { wordStatsMap[it.id]?.nextReviewTime ?: 0L }
        )

        // 2. 신규 단어: 낮은 레벨(1 -> 2 -> 3) 우선, 같은 레벨 내에서는 같은 주제(카테고리) 단어를 묶어 배치
        val orderedUnstudied = mutableListOf<WordItem>()
        val byLevel = unstudied.groupBy { it.level }.toSortedMap()
        for ((_, levelWords) in byLevel) {
            val byCategory = levelWords.groupBy { it.category }
            // 이미 일부 학습을 시작한 카테고리가 있으면 먼저 이어서 완성하도록 우선 배치
            val sortedCategories = byCategory.keys.sortedByDescending { cat ->
                scopedWords.count { it.category == cat && (wordStatsMap[it.id]?.studyCount ?: 0) > 0 }
            }
            for (cat in sortedCategories) {
                val catWords = byCategory[cat]?.toMutableList() ?: continue
                // 같은 카테고리 안에서는 짧은 기초 단어부터 자연스럽게 제시
                catWords.sortWith(compareBy<WordItem> { it.word.length }.thenBy { it.id })
                orderedUnstudied.addAll(catWords)
            }
        }

        // 3. 미래 복습 단어: 복습 예정 시각이 가장 이른 순
        futureReview.sortBy { wordStatsMap[it.id]?.nextReviewTime ?: 0L }

        val queue = ArrayList<WordItem>(scopedWords.size)
        queue.addAll(dueForReview)
        queue.addAll(orderedUnstudied)
        queue.addAll(futureReview)
        return queue
    }

    /**
     * 세션용 미니 세트(기본 5단어) 생성
     * - 복습 대상이 있으면 최대 3개까지 섞고 나머지는 같은 주제의 신규 단어로 채워 흥미와 복습 균형 유지
     */
    fun getRecommendedSessionWords(
        allWords: List<WordItem>,
        sessionSize: Int = 5,
        preferredCategory: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SessionPlan {
        val wordStatsMap = getAllProgressMap()
        val scoped = if (preferredCategory != null) {
            allWords.filter { it.category == preferredCategory }
        } else {
            allWords
        }

        val due = scoped.filter {
            val s = wordStatsMap[it.id]
            s != null && s.studyCount > 0 && s.nextReviewTime <= nowMs
        }.sortedWith(
            compareByDescending<WordItem> { wordStatsMap[it.id]?.incorrectCount ?: 0 }
                .thenBy { wordStatsMap[it.id]?.nextReviewTime ?: 0L }
        )

        val unstudied = getStudyQueue(scoped, preferredCategory, nowMs)
            .filter { (wordStatsMap[it.id]?.studyCount ?: 0) == 0 }

        val selected = mutableListOf<WordItem>()
        val maxDue = if (unstudied.isNotEmpty()) (sessionSize * 3) / 5 else sessionSize
        val chosenDue = due.take(maxDue.coerceAtLeast(1).coerceAtMost(sessionSize))
        selected.addAll(chosenDue)

        val remaining = sessionSize - selected.size
        if (remaining > 0) {
            selected.addAll(unstudied.take(remaining))
        }

        // 아직 자리가 남으면 남은 복습 도래 단어 -> 미래 복습 단어 순으로 채움
        if (selected.size < sessionSize) {
            val usedIds = selected.map { it.id }.toSet()
            val fallback = getStudyQueue(scoped, preferredCategory, nowMs).filter { it.id !in usedIds }
            selected.addAll(fallback.take(sessionSize - selected.size))
        }

        val mainTheme = preferredCategory
            ?: selected.filter { (wordStatsMap[it.id]?.studyCount ?: 0) == 0 }
                .groupingBy { it.category }
                .eachCount()
                .maxByOrNull { it.value }?.key
            ?: selected.firstOrNull()?.category
            ?: "전체 단어"

        val dueInSet = selected.count {
            val s = wordStatsMap[it.id]
            s != null && s.studyCount > 0 && s.nextReviewTime <= nowMs
        }
        val newInSet = selected.count { (wordStatsMap[it.id]?.studyCount ?: 0) == 0 }
        val targetLevel = selected.minOfOrNull { it.level } ?: 1

        return SessionPlan(
            words = selected,
            themeName = mainTheme,
            dueCount = dueInSet,
            newCount = newInSet,
            level = targetLevel
        )
    }

    /**
     * 과거 오답이 있었던 취약 단어 목록 조회 (집중 복습용)
     */
    fun getWeakWords(allWords: List<WordItem>, limit: Int = 5): List<WordItem> {
        val wordStatsMap = getAllProgressMap()
        return allWords
            .filter { (wordStatsMap[it.id]?.incorrectCount ?: 0) > 0 }
            .sortedWith(
                compareByDescending<WordItem> { wordStatsMap[it.id]?.incorrectCount ?: 0 }
                    .thenBy { wordStatsMap[it.id]?.reviewStage ?: 0 }
            )
            .take(limit)
    }

    /**
     * 카테고리별 단어 도감 & 배지 통계 조회
     */
    fun getCategoryMasteryStats(allWords: List<WordItem>): List<CategoryMasteryStat> {
        val progressMap = getAllProgressMap()
        val categories = allWords.map { it.category }.distinct()

        return categories.map { category ->
            val catWords = allWords.filter { it.category == category }
            var learned = 0
            var mastered = 0
            var weak = 0
            for (w in catWords) {
                val p = progressMap[w.id]
                if (p != null && p.studyCount > 0) {
                    learned++
                    if (p.reviewStage >= 3) mastered++
                    if (p.incorrectCount > 0 && p.reviewStage < 3) weak++
                }
            }
            val badge = when {
                mastered >= catWords.size && catWords.isNotEmpty() -> "👑 마스터"
                learned >= 35 -> "🥇 골드"
                learned >= 15 -> "🥈 실버"
                learned >= 5 -> "🥉 브론즈"
                else -> "🌱 도전 전"
            }
            CategoryMasteryStat(
                category = category,
                emoji = catWords.firstOrNull()?.emoji ?: "📚",
                totalCount = catWords.size,
                learnedCount = learned,
                masteredCount = mastered,
                weakCount = weak,
                badgeLabel = badge
            )
        }
    }

    /**
     * 전체 단어 도감 요약 통계
     */
    fun getOverallMasteryStats(allWords: List<WordItem>): OverallMasteryStat {
        val progressMap = getAllProgressMap()
        var learned = 0
        var mastered = 0
        var weak = 0
        for (w in allWords) {
            val p = progressMap[w.id]
            if (p != null && p.studyCount > 0) {
                learned++
                if (p.reviewStage >= 3) mastered++
                if (p.incorrectCount > 0 && p.reviewStage < 3) weak++
            }
        }
        return OverallMasteryStat(
            totalWords = allWords.size,
            learnedWords = learned,
            masteredWords = mastered,
            weakWords = weak
        )
    }

    /**
     * 특정 단어의 학습 정보 조회
     */
    fun getWordProgress(wordId: Int): WordProgressInfo? {
        val db = readableDatabase
        val cursor = db.query(
            TABLE_WORD_PROGRESS,
            null,
            "$COL_WORD_ID = ?",
            arrayOf(wordId.toString()),
            null, null, null
        )

        var info: WordProgressInfo? = null
        if (cursor.moveToFirst()) {
            val studyCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_STUDY_COUNT))
            val correctCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_CORRECT_COUNT))
            val incorrectCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_INCORRECT_COUNT))
            val stage = cursor.getInt(cursor.getColumnIndexOrThrow(COL_REVIEW_STAGE))
            val nextTime = cursor.getLong(cursor.getColumnIndexOrThrow(COL_NEXT_REVIEW_TIME))
            info = WordProgressInfo(
                wordId = wordId,
                studyCount = studyCount,
                reviewStage = stage,
                nextReviewTime = nextTime,
                correctCount = correctCount,
                incorrectCount = incorrectCount
            )
        }
        cursor.close()
        return info
    }
}

data class WordProgressInfo(
    val wordId: Int,
    val studyCount: Int,
    val reviewStage: Int,
    val nextReviewTime: Long,
    val correctCount: Int = 0,
    val incorrectCount: Int = 0
)

data class SessionPlan(
    val words: List<WordItem>,
    val themeName: String,
    val dueCount: Int,
    val newCount: Int,
    val level: Int
)

data class CategoryMasteryStat(
    val category: String,
    val emoji: String,
    val totalCount: Int,
    val learnedCount: Int,
    val masteredCount: Int,
    val weakCount: Int,
    val badgeLabel: String
)

data class OverallMasteryStat(
    val totalWords: Int,
    val learnedWords: Int,
    val masteredWords: Int,
    val weakWords: Int
)
