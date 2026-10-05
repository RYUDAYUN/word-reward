package com.reward.wordgame.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.reward.wordgame.model.WordItem

/**
 * 단어 학습 이력 및 간격 반복(Spaced Repetition) 데이터베이스
 * 
 * 12세 경계선 지능 아동을 위한 맞춤형 간격 반복:
 * - reviewStage 0: 미학습 -> 셔플 대상
 * - reviewStage 1: 1회 학습 완료 -> 10분 후 복습 대상
 * - reviewStage 2: 2회 연속 정답 -> 1일(24시간) 후 복습 대상
 * - reviewStage 3: 3회 연속 정답 -> 3일 후 복습 대상
 * - reviewStage 4: 4회 연속 정답 -> 7일 후 복습 대상
 * - 발음/학습 실패 또는 재학습 필요 시 stage가 1로 재조정되어 빠른 주기 복습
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
            0L,                  // Stage 0: 신규 단어 (즉시 가능)
            10 * 60 * 1000L,     // Stage 1: 10분 후 재등장 (당일 단기 기억 강화)
            24 * 60 * 60 * 1000L,// Stage 2: 1일 후 재등장 (익일 망각 방지)
            3 * 24 * 60 * 60 * 1000L, // Stage 3: 3일 후
            7 * 24 * 60 * 60 * 1000L  // Stage 4: 7일 후 (장기 기억 정착)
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
     * 단어 학습 완료 기록 (발음 성공 시)
     */
    fun recordWordStudy(wordId: Int, isCorrect: Boolean) {
        val db = writableDatabase
        val now = System.currentTimeMillis()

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
            stage = 1 // 틀리면 1단계(10분 뒤)로 강등하여 재복습
        }

        val interval = REVIEW_INTERVALS_MS[stage]
        val nextReviewTime = now + interval

        val values = ContentValues().apply {
            put(COL_WORD_ID, wordId)
            put(COL_STUDY_COUNT, studyCount)
            put(COL_CORRECT_COUNT, correctCount)
            put(COL_INCORRECT_COUNT, incorrectCount)
            put(COL_REVIEW_STAGE, stage)
            put(COL_LAST_STUDIED_TIME, now)
            put(COL_NEXT_REVIEW_TIME, nextReviewTime)
        }

        if (exists) {
            db.update(TABLE_WORD_PROGRESS, values, "$COL_WORD_ID = ?", arrayOf(wordId.toString()))
        } else {
            db.insert(TABLE_WORD_PROGRESS, null, values)
        }
    }

    /**
     * 학습 대상 단어 큐 생성
     * 우선순위:
     * 1. 지금 복습해야 할 단어 (next_review_time <= now && study_count > 0) -> 랜덤 셔플
     * 2. 한 번도 공부하지 않은 신규 단어 (study_count == 0) -> 랜덤 셔플
     * 3. 아직 복습 시간이 도래하지 않은 단어 (next_review_time이 가장 이른 순)
     */
    fun getStudyQueue(allWords: List<WordItem>): List<WordItem> {
        val db = readableDatabase
        val now = System.currentTimeMillis()

        val wordStatsMap = mutableMapOf<Int, WordProgressInfo>()
        val cursor = db.query(TABLE_WORD_PROGRESS, null, null, null, null, null, null)
        while (cursor.moveToNext()) {
            val id = cursor.getInt(cursor.getColumnIndexOrThrow(COL_WORD_ID))
            val studyCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_STUDY_COUNT))
            val stage = cursor.getInt(cursor.getColumnIndexOrThrow(COL_REVIEW_STAGE))
            val nextTime = cursor.getLong(cursor.getColumnIndexOrThrow(COL_NEXT_REVIEW_TIME))
            wordStatsMap[id] = WordProgressInfo(id, studyCount, stage, nextTime)
        }
        cursor.close()

        val dueForReview = mutableListOf<WordItem>()
        val unstudied = mutableListOf<WordItem>()
        val futureReview = mutableListOf<WordItem>()

        for (item in allWords) {
            val stat = wordStatsMap[item.id]
            if (stat == null || stat.studyCount == 0) {
                unstudied.add(item)
            } else if (stat.nextReviewTime <= now) {
                dueForReview.add(item)
            } else {
                futureReview.add(item)
            }
        }

        // 1. 복습 도래 단어 셔플
        dueForReview.shuffle()
        // 2. 신규 단어 셔플
        unstudied.shuffle()
        // 3. 미래 복습 단어는 복습 예정 시간이 가까운 순으로 정렬 후 적절히 배치
        futureReview.sortBy { wordStatsMap[it.id]?.nextReviewTime ?: 0L }

        // 최종 학습 큐 조합:
        // 복습할 단어들을 먼저 골고루 배치하고 신규 단어를 섞어서 흥미 유지
        val queue = ArrayList<WordItem>()
        queue.addAll(dueForReview)
        queue.addAll(unstudied)
        if (queue.isEmpty()) {
            queue.addAll(futureReview)
        } else {
            // 미래 복습 단어도 뒤에 덧붙여 항상 넘겨볼 수 있도록 지원
            queue.addAll(futureReview)
        }

        return queue
    }

    /**
     * 특정 단어의 학습 정보 조회 (UI 배지용: 예 "1회 복습 완료", "오늘 첫 학습" 등)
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
            val stage = cursor.getInt(cursor.getColumnIndexOrThrow(COL_REVIEW_STAGE))
            val nextTime = cursor.getLong(cursor.getColumnIndexOrThrow(COL_NEXT_REVIEW_TIME))
            info = WordProgressInfo(wordId, studyCount, stage, nextTime)
        }
        cursor.close()
        return info
    }
}

data class WordProgressInfo(
    val wordId: Int,
    val studyCount: Int,
    val reviewStage: Int,
    val nextReviewTime: Long
)
