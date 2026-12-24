package com.reward.wordgame.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.reward.wordgame.model.AppImprovementDiagnosis
import com.reward.wordgame.model.AppLog
import com.reward.wordgame.model.StudyFaithfulnessSummary
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 앱 로그 저장 및 분석용 SQLite 헬퍼
 * - 파일 기반 저장으로 메모리 사용량 최소화
 * - 3일 / 7일 보관 주기 자동 정리
 * - 최대 10,000건 안전 상한선 적용
 */
class AppLogDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "app_logs.db"
        private const val DATABASE_VERSION = 1

        const val TABLE_LOGS = "app_logs"
        const val COL_ID = "id"
        const val COL_TIMESTAMP = "timestamp"
        const val COL_DATE = "date_str"
        const val COL_TIME = "time_str"
        const val COL_CATEGORY = "category"
        const val COL_LEVEL = "level"
        const val COL_EVENT = "event_name"
        const val COL_MESSAGE = "message"
        const val COL_DETAILS = "details"

        const val MAX_LOG_ROWS = 10000
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createSql = """
            CREATE TABLE $TABLE_LOGS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_TIMESTAMP INTEGER NOT NULL,
                $COL_DATE TEXT NOT NULL,
                $COL_TIME TEXT NOT NULL,
                $COL_CATEGORY TEXT NOT NULL,
                $COL_LEVEL TEXT NOT NULL,
                $COL_EVENT TEXT NOT NULL,
                $COL_MESSAGE TEXT NOT NULL,
                $COL_DETAILS TEXT NOT NULL DEFAULT ''
            )
        """.trimIndent()
        db.execSQL(createSql)

        // 시간순 조회 및 만료 정리 인덱스
        db.execSQL("CREATE INDEX idx_logs_timestamp ON $TABLE_LOGS ($COL_TIMESTAMP)")
        db.execSQL("CREATE INDEX idx_logs_category ON $TABLE_LOGS ($COL_CATEGORY)")
        db.execSQL("CREATE INDEX idx_logs_event ON $TABLE_LOGS ($COL_EVENT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_LOGS")
        onCreate(db)
    }

    /**
     * 로그 단건 삽입
     */
    fun insert(log: AppLog): Long {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put(COL_TIMESTAMP, log.timestamp)
            put(COL_DATE, log.dateStr)
            put(COL_TIME, log.timeStr)
            put(COL_CATEGORY, log.category)
            put(COL_LEVEL, log.level)
            put(COL_EVENT, log.eventName)
            put(COL_MESSAGE, log.message)
            put(COL_DETAILS, log.details)
        }
        return db.insert(TABLE_LOGS, null, cv)
    }

    /**
     * 지정 기간(밀리초 기준) 이전의 오래된 로그 자동 삭제
     * 최대 레코드 수(10,000건) 초과 시에도 오래된 레코드 가지치기
     */
    fun cleanupOldLogs(cutoffTimestamp: Long): Int {
        val db = writableDatabase
        var deletedCount = 0
        try {
            // 1. 기간 만료 로그 삭제
            deletedCount = db.delete(
                TABLE_LOGS,
                "$COL_TIMESTAMP < ?",
                arrayOf(cutoffTimestamp.toString())
            )

            // 2. 최대 레코드 수 상한 안전장치
            val cursor = db.rawQuery("SELECT COUNT(*) FROM $TABLE_LOGS", null)
            var currentCount = 0
            if (cursor.moveToFirst()) {
                currentCount = cursor.getInt(0)
            }
            cursor.close()

            if (currentCount > MAX_LOG_ROWS) {
                val excess = currentCount - MAX_LOG_ROWS
                db.execSQL(
                    "DELETE FROM $TABLE_LOGS WHERE $COL_ID IN (SELECT $COL_ID FROM $TABLE_LOGS ORDER BY $COL_TIMESTAMP ASC LIMIT $excess)"
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return deletedCount
    }

    /**
     * 전체 로그 수 반환
     */
    fun getLogCount(): Int {
        val db = readableDatabase
        val cursor = db.rawQuery("SELECT COUNT(*) FROM $TABLE_LOGS", null)
        val count = if (cursor.moveToFirst()) cursor.getInt(0) else 0
        cursor.close()
        return count
    }

    /**
     * 최근 로그 목록 조회 (최대 limit 건)
     */
    fun getRecentLogs(limit: Int = 200, categoryFilter: String? = null): List<AppLog> {
        val list = mutableListOf<AppLog>()
        val db = readableDatabase
        val selection = if (categoryFilter != null) "$COL_CATEGORY = ?" else null
        val selectionArgs = if (categoryFilter != null) arrayOf(categoryFilter) else null

        val cursor = db.query(
            TABLE_LOGS,
            null,
            selection,
            selectionArgs,
            null,
            null,
            "$COL_TIMESTAMP DESC",
            limit.toString()
        )

        while (cursor.moveToNext()) {
            list.add(
                AppLog(
                    id = cursor.getLong(cursor.getColumnIndexOrThrow(COL_ID)),
                    timestamp = cursor.getLong(cursor.getColumnIndexOrThrow(COL_TIMESTAMP)),
                    dateStr = cursor.getString(cursor.getColumnIndexOrThrow(COL_DATE)),
                    timeStr = cursor.getString(cursor.getColumnIndexOrThrow(COL_TIME)),
                    category = cursor.getString(cursor.getColumnIndexOrThrow(COL_CATEGORY)),
                    level = cursor.getString(cursor.getColumnIndexOrThrow(COL_LEVEL)),
                    eventName = cursor.getString(cursor.getColumnIndexOrThrow(COL_EVENT)),
                    message = cursor.getString(cursor.getColumnIndexOrThrow(COL_MESSAGE)),
                    details = cursor.getString(cursor.getColumnIndexOrThrow(COL_DETAILS))
                )
            )
        }
        cursor.close()
        return list
    }

    /**
     * 아이 학습 성실도 분석 집계 (최근 N일)
     */
    fun getStudySummary(days: Int): StudyFaithfulnessSummary {
        val db = readableDatabase
        val cutoff = System.currentTimeMillis() - (days * 24L * 60 * 60 * 1000)

        var sessionsStarted = 0
        var sessionsCompleted = 0
        var wordsStudied = 0
        var quizCorrect = 0
        var quizMistakes = 0
        var pronTotalScore = 0
        var pronAttempts = 0
        var sentenceCompleted = 0
        var totalRewardMinutes = 0
        val dailyMap = mutableMapOf<String, Int>()

        // ⏱️ 풀이 시간 및 터치 행동 집계 변수
        var totalQuizDurationSec = 0.0
        var quizSolveCount = 0
        var totalSentenceDurationSec = 0.0
        var totalSpamTaps = 0
        var rushCount = 0

        val cursor = db.query(
            TABLE_LOGS,
            arrayOf(COL_DATE, COL_EVENT, COL_DETAILS),
            "$COL_TIMESTAMP >= ? AND $COL_CATEGORY = 'STUDY'",
            arrayOf(cutoff.toString()),
            null, null, null
        )

        while (cursor.moveToNext()) {
            val date = cursor.getString(0)
            val event = cursor.getString(1)
            val details = cursor.getString(2)

            when (event) {
                "SESSION_START" -> {
                    sessionsStarted++
                    dailyMap[date] = (dailyMap[date] ?: 0) + 1
                }
                "SESSION_COMPLETE" -> sessionsCompleted++
                "WORD_STUDIED" -> wordsStudied++
                "QUIZ_CORRECT" -> {
                    quizCorrect++
                    try {
                        val json = JSONObject(details)
                        val duration = json.optDouble("durationSec", 0.0)
                        if (duration > 0.0) {
                            totalQuizDurationSec += duration
                            quizSolveCount++
                            if (duration < 1.2) {
                                rushCount++
                            }
                        }
                        val spam = json.optInt("rapidSpamTaps", 0)
                        totalSpamTaps += spam
                    } catch (_: Exception) {}
                }
                "QUIZ_MISTAKE" -> quizMistakes++
                "QUIZ_SPAM_TAP_DETECTED" -> totalSpamTaps++
                "SENTENCE_COMPLETED" -> {
                    sentenceCompleted++
                    try {
                        val json = JSONObject(details)
                        val duration = json.optDouble("durationSec", 0.0)
                        if (duration > 0.0) {
                            totalSentenceDurationSec += duration
                        }
                        val spam = json.optInt("rapidSpamTaps", 0)
                        totalSpamTaps += spam
                    } catch (_: Exception) {}
                }
                "PRONUNCIATION_EVAL" -> {
                    pronAttempts++
                    try {
                        val json = JSONObject(details)
                        val score = json.optInt("score", -1)
                        if (score >= 0) {
                            pronTotalScore += score
                        }
                    } catch (_: Exception) {}
                }
                "REWARD_EARNED" -> {
                    try {
                        val json = JSONObject(details)
                        val earnedMinutes = json.optInt("earnedMinutes", 0)
                        totalRewardMinutes += earnedMinutes
                    } catch (_: Exception) {}
                }
            }
        }
        cursor.close()

        val totalQuizAttempts = quizCorrect + quizMistakes
        val quizAccuracy = if (totalQuizAttempts > 0) (quizCorrect * 100) / totalQuizAttempts else 0
        val avgPronScore = if (pronAttempts > 0) pronTotalScore / pronAttempts else 0

        val avgQuizSec = if (quizSolveCount > 0) {
            String.format(Locale.US, "%.1f", totalQuizDurationSec / quizSolveCount).toDouble()
        } else {
            0.0
        }
        val avgSentenceSec = if (sentenceCompleted > 0) {
            String.format(Locale.US, "%.1f", totalSentenceDurationSec / sentenceCompleted).toDouble()
        } else {
            0.0
        }

        // 학습 태도 진단 판정
        val attitude = when {
            quizSolveCount == 0 -> "학습 데이터 수집 중 🌱"
            totalSpamTaps >= 5 || (quizSolveCount >= 3 && rushCount.toDouble() / quizSolveCount > 0.4) ->
                "⚠️ 마구잡이 연타/찍기 경향 감지 (소리를 듣고 읽도록 지도가 필요해요!)"
            avgQuizSec in 2.0..10.0 && totalSpamTaps <= 2 ->
                "🌟 차분히 읽고 생각하며 맞추는 훌륭한 학습 태도!"
            avgQuizSec > 10.0 ->
                "💡 신중하게 고민하며 푸는 단계 (단어가 조금 어려울 수 있어요)"
            else -> "👍 비교적 성실하게 참여하고 있어요"
        }

        return StudyFaithfulnessSummary(
            periodDays = days,
            totalSessionsStarted = sessionsStarted,
            totalSessionsCompleted = sessionsCompleted,
            totalWordsStudied = wordsStudied,
            quizCorrectCount = quizCorrect,
            quizMistakeCount = quizMistakes,
            quizAccuracyPercent = quizAccuracy,
            avgPronunciationScore = avgPronScore,
            pronunciationAttempts = pronAttempts,
            sentencePuzzlesCompleted = sentenceCompleted,
            totalRewardMinutesEarned = totalRewardMinutes,
            dailyStudyCounts = dailyMap,
            avgQuizSolveTimeSec = avgQuizSec,
            avgSentenceSolveTimeSec = avgSentenceSec,
            rapidSpamTapCount = totalSpamTaps,
            attitudeDiagnosis = attitude
        )
    }

    /**
     * 앱 개선점 및 아동의 취약점 분석 (최근 N일)
     */
    fun getImprovementDiagnosis(days: Int): AppImprovementDiagnosis {
        val db = readableDatabase
        val cutoff = System.currentTimeMillis() - (days * 24L * 60 * 60 * 1000)

        val mistakeWordCounts = mutableMapOf<String, Int>()
        val hardPronWords = mutableMapOf<String, Int>()
        val abandonmentPoints = mutableMapOf<String, Int>()
        var sttErrors = 0
        var sysErrors = 0
        val recentErrors = mutableListOf<String>()

        // 1. 오답 단어 및 발음 실패 추출
        val studyCursor = db.query(
            TABLE_LOGS,
            arrayOf(COL_EVENT, COL_DETAILS),
            "$COL_TIMESTAMP >= ? AND $COL_CATEGORY = 'STUDY'",
            arrayOf(cutoff.toString()),
            null, null, null
        )

        while (studyCursor.moveToNext()) {
            val event = studyCursor.getString(0)
            val details = studyCursor.getString(1)
            try {
                val json = JSONObject(details)
                when (event) {
                    "QUIZ_MISTAKE", "QUIZ_TWO_MISTAKES_PENALTY" -> {
                        val word = json.optString("word", "")
                        if (word.isNotBlank()) {
                            mistakeWordCounts[word] = (mistakeWordCounts[word] ?: 0) + 1
                        }
                    }
                    "PRONUNCIATION_EVAL" -> {
                        val isSuccess = json.optBoolean("isSuccess", true)
                        val word = json.optString("word", "")
                        if (!isSuccess && word.isNotBlank()) {
                            hardPronWords[word] = (hardPronWords[word] ?: 0) + 1
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        studyCursor.close()

        // 2. 사용자 이탈/포기 지점 및 에러 추출
        val uxCursor = db.query(
            TABLE_LOGS,
            arrayOf(COL_CATEGORY, COL_LEVEL, COL_EVENT, COL_MESSAGE, COL_DETAILS),
            "$COL_TIMESTAMP >= ? AND ($COL_CATEGORY = 'UX' OR $COL_CATEGORY = 'SYSTEM' OR $COL_LEVEL = 'ERROR')",
            arrayOf(cutoff.toString()),
            null, null, "$COL_TIMESTAMP DESC"
        )

        while (uxCursor.moveToNext()) {
            val category = uxCursor.getString(0)
            val level = uxCursor.getString(1)
            val event = uxCursor.getString(2)
            val message = uxCursor.getString(3)

            if (event == "SESSION_ABANDONED") {
                var step = ""
                try {
                    val details = uxCursor.getString(4)
                    if (details.isNotBlank()) {
                        step = JSONObject(details).optString("step", "")
                    }
                } catch (_: Exception) {}
                if (step.isBlank()) {
                    step = message.substringAfter("단계: ", "기타").substringBefore(")")
                }
                abandonmentPoints[step] = (abandonmentPoints[step] ?: 0) + 1
            }
            if (event == "STT_ERROR") {
                sttErrors++
            }
            if (level == "ERROR" || category == "SYSTEM") {
                sysErrors++
                if (recentErrors.size < 5) {
                    recentErrors.add("[$event] $message")
                }
            }
        }
        uxCursor.close()

        val topMistakeWords = mistakeWordCounts.toList()
            .sortedByDescending { it.second }
            .take(5)

        val topHardPron = hardPronWords.toList()
            .sortedByDescending { it.second }
            .take(5)

        // 스터디 요약에서 연타 및 초고속 풀이 정보 연계
        val summary = getStudySummary(days)

        return AppImprovementDiagnosis(
            periodDays = days,
            difficultWords = topMistakeWords,
            hardPronunciationWords = topHardPron,
            abandonmentPoints = abandonmentPoints,
            sttErrorCount = sttErrors,
            systemErrorCount = sysErrors,
            recentErrors = recentErrors,
            rapidSpamTappingOccurrences = summary.rapidSpamTapCount
        )
    }

    /**
     * 모든 로그 삭제 (테스트 또는 초기화용)
     */
    fun clearAllLogs() {
        writableDatabase.delete(TABLE_LOGS, null, null)
    }
}
