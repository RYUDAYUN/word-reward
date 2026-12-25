package com.reward.wordgame

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reward.wordgame.data.AppLogDatabaseHelper
import com.reward.wordgame.model.AppLog
import com.reward.wordgame.model.LogLevel
import com.reward.wordgame.service.AppLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppLoggerTest {

    private lateinit var context: Context
    private lateinit var dbHelper: AppLogDatabaseHelper

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppLogger.init(context)
        AppLogger.flushPendingTasks()
        dbHelper = AppLogDatabaseHelper(context)
        dbHelper.clearAllLogs()
    }

    @org.junit.After
    fun tearDown() {
        dbHelper.close()
    }

    @Test
    fun testDefaultRetentionIs3Days() {
        assertEquals(3, AppLogger.DEFAULT_RETENTION_DAYS)
        assertEquals(3, AppLogger.getRetentionDays())
    }

    @Test
    fun testLogInsertionAndRetrieval() {
        val now = System.currentTimeMillis()
        val log = AppLog(
            timestamp = now,
            dateStr = "2026-11-05",
            timeStr = "21:30:00",
            category = "STUDY",
            level = "INFO",
            eventName = "WORD_STUDIED",
            message = "단어 학습 열람: apple",
            details = "{\"word\":\"apple\"}"
        )
        val id = dbHelper.insert(log)
        assertTrue(id > 0)

        val recentLogs = dbHelper.getRecentLogs(limit = 10)
        assertEquals(1, recentLogs.size)
        assertEquals("WORD_STUDIED", recentLogs[0].eventName)
        assertEquals("apple", org.json.JSONObject(recentLogs[0].details).getString("word"))
    }

    @Test
    fun testCleanupOldLogsRetention() {
        val now = System.currentTimeMillis()
        val dayMs = 24L * 60 * 60 * 1000

        // 8일 전 로그 (만료 대상)
        dbHelper.insert(
            AppLog(
                timestamp = now - (8 * dayMs),
                dateStr = "2026-10-28",
                timeStr = "10:00:00",
                category = "STUDY",
                level = "INFO",
                eventName = "WORD_STUDIED",
                message = "8일 전 단어",
                details = ""
            )
        )

        // 4일 전 로그 (7일 정책 시 유지, 3일 정책 시 만료 대상)
        dbHelper.insert(
            AppLog(
                timestamp = now - (4 * dayMs),
                dateStr = "2026-11-01",
                timeStr = "10:00:00",
                category = "STUDY",
                level = "INFO",
                eventName = "WORD_STUDIED",
                message = "4일 전 단어",
                details = ""
            )
        )

        // 오늘 로그 (항상 유지)
        dbHelper.insert(
            AppLog(
                timestamp = now,
                dateStr = "2026-11-05",
                timeStr = "12:00:00",
                category = "STUDY",
                level = "INFO",
                eventName = "WORD_STUDIED",
                message = "오늘 단어",
                details = ""
            )
        )

        assertEquals(3, dbHelper.getLogCount())

        // 1. 7일 기준 정리 -> 8일 전 로그 1건 삭제, 2건 유지
        val cutoff7Days = now - (7 * dayMs)
        val deleted7 = dbHelper.cleanupOldLogs(cutoff7Days)
        assertEquals(1, deleted7)
        assertEquals(2, dbHelper.getLogCount())

        // 2. 3일 기준 정리 -> 4일 전 로그 추가 삭제, 1건 유지
        val cutoff3Days = now - (3 * dayMs)
        val deleted3 = dbHelper.cleanupOldLogs(cutoff3Days)
        assertEquals(1, deleted3)
        assertEquals(1, dbHelper.getLogCount())
    }

    @Test
    fun testStudyFaithfulnessSummary() {
        val now = System.currentTimeMillis()
        val todayStr = "2026-11-05"

        // 세션 시작 2회
        dbHelper.insert(AppLog(timestamp = now - 10000, dateStr = todayStr, timeStr = "10:00:00", category = "STUDY", level = "INFO", eventName = "SESSION_START", message = "세션 시작"))
        dbHelper.insert(AppLog(timestamp = now - 5000, dateStr = todayStr, timeStr = "11:00:00", category = "STUDY", level = "INFO", eventName = "SESSION_START", message = "세션 시작"))

        // 세션 완료 1회
        dbHelper.insert(AppLog(timestamp = now - 2000, dateStr = todayStr, timeStr = "11:15:00", category = "STUDY", level = "INFO", eventName = "SESSION_COMPLETE", message = "세션 완료"))

        // 발음 평가 2회 (80점, 100점 -> 평균 90점)
        dbHelper.insert(AppLog(timestamp = now - 9000, dateStr = todayStr, timeStr = "10:01:00", category = "STUDY", level = "INFO", eventName = "PRONUNCIATION_EVAL", message = "발음", details = "{\"score\":80}"))
        dbHelper.insert(AppLog(timestamp = now - 8000, dateStr = todayStr, timeStr = "10:02:00", category = "STUDY", level = "INFO", eventName = "PRONUNCIATION_EVAL", message = "발음", details = "{\"score\":100}"))

        // 퀴즈: 정답 4회 (풀이 시간 4.0초, 6.0초 -> 평균 5.0초, 연타 1회 포함), 오답 1회 -> 정답률 80%
        for (i in 1..4) {
            dbHelper.insert(
                AppLog(
                    timestamp = now - 4000 + i,
                    dateStr = todayStr,
                    timeStr = "11:05:0$i",
                    category = "STUDY",
                    level = "INFO",
                    eventName = "QUIZ_CORRECT",
                    message = "퀴즈 정답",
                    details = "{\"durationSec\":${4.0 + (i % 2) * 2.0},\"rapidSpamTaps\":${if (i == 1) 1 else 0}}"
                )
            )
        }
        dbHelper.insert(AppLog(timestamp = now - 3000, dateStr = todayStr, timeStr = "11:06:00", category = "STUDY", level = "INFO", eventName = "QUIZ_MISTAKE", message = "퀴즈 오답"))

        // 예문 퍼즐 1회 완성 (8.5초)
        dbHelper.insert(
            AppLog(
                timestamp = now - 2500,
                dateStr = todayStr,
                timeStr = "11:08:00",
                category = "STUDY",
                level = "INFO",
                eventName = "SENTENCE_COMPLETED",
                message = "예문 완성",
                details = "{\"durationSec\":8.5,\"rapidSpamTaps\":0}"
            )
        )

        // 보상 적립 20분
        dbHelper.insert(AppLog(timestamp = now - 1000, dateStr = todayStr, timeStr = "11:10:00", category = "STUDY", level = "INFO", eventName = "REWARD_EARNED", message = "보상 적립", details = "{\"earnedMinutes\":20}"))

        val summary = dbHelper.getStudySummary(3) // 기본 3일
        assertEquals(2, summary.totalSessionsStarted)
        assertEquals(1, summary.totalSessionsCompleted)
        assertEquals(90, summary.avgPronunciationScore)
        assertEquals(2, summary.pronunciationAttempts)
        assertEquals(4, summary.quizCorrectCount)
        assertEquals(1, summary.quizMistakeCount)
        assertEquals(80, summary.quizAccuracyPercent)
        assertEquals(20, summary.totalRewardMinutesEarned)
        assertEquals(2, summary.dailyStudyCounts[todayStr])
        assertEquals(5.0, summary.avgQuizSolveTimeSec, 0.1)
        assertEquals(8.5, summary.avgSentenceSolveTimeSec, 0.1)
        assertEquals(1, summary.rapidSpamTapCount)
        assertTrue(summary.attitudeDiagnosis.contains("차분히 읽고 생각하며"))
    }

    @Test
    fun testImprovementDiagnosis() {
        val now = System.currentTimeMillis()
        val todayStr = "2026-11-05"

        // 특정 단어 반복 오답 ('banana' 3회, 'giraffe' 2회)
        for (i in 1..3) {
            dbHelper.insert(AppLog(timestamp = now - 1000 - i, dateStr = todayStr, timeStr = "10:00:00", category = "STUDY", level = "INFO", eventName = "QUIZ_MISTAKE", message = "오답", details = "{\"word\":\"banana\"}"))
        }
        for (i in 1..2) {
            dbHelper.insert(AppLog(timestamp = now - 500 - i, dateStr = todayStr, timeStr = "10:05:00", category = "STUDY", level = "INFO", eventName = "QUIZ_MISTAKE", message = "오답", details = "{\"word\":\"giraffe\"}"))
        }

        // 발음 실패 단어 ('through' 2회)
        for (i in 1..2) {
            dbHelper.insert(AppLog(timestamp = now - 200 - i, dateStr = todayStr, timeStr = "10:10:00", category = "STUDY", level = "INFO", eventName = "PRONUNCIATION_EVAL", message = "발음 실패", details = "{\"word\":\"through\",\"isSuccess\":false}"))
        }

        // 이탈 지점 (퀴즈 단계 2회 이탈)
        for (i in 1..2) {
            dbHelper.insert(AppLog(timestamp = now - 100 - i, dateStr = todayStr, timeStr = "10:15:00", category = "UX", level = "INFO", eventName = "SESSION_ABANDONED", message = "단어 학습 중도 이탈 (단계: 퀴즈 단계)"))
        }

        // 시스템 에러
        dbHelper.insert(AppLog(timestamp = now - 50, dateStr = todayStr, timeStr = "10:20:00", category = "SYSTEM", level = "ERROR", eventName = "STT_ERROR", message = "STT 마이크 권한 거부"))

        val diag = dbHelper.getImprovementDiagnosis(7)
        assertEquals(2, diag.difficultWords.size)
        assertEquals("banana", diag.difficultWords[0].first)
        assertEquals(3, diag.difficultWords[0].second)
        assertEquals("giraffe", diag.difficultWords[1].first)
        assertEquals(2, diag.difficultWords[1].second)

        assertEquals(1, diag.hardPronunciationWords.size)
        assertEquals("through", diag.hardPronunciationWords[0].first)
        assertEquals(2, diag.hardPronunciationWords[0].second)

        assertEquals(2, diag.abandonmentPoints["퀴즈 단계"])
        assertEquals(1, diag.sttErrorCount)
        assertEquals(1, diag.systemErrorCount)
    }

    @Test
    fun testExportReportAsText() {
        val report = AppLogger.exportReportAsText(7)
        assertTrue(report.contains("학습 성실도 추적"))
        assertTrue(report.contains("앱 개선 및 취약점 진단"))
    }

    @Test
    fun testReportFixesNoDoubleSpamCountAndNoFalseSystemErrors() {
        val now = System.currentTimeMillis()
        val todayStr = "2026-12-24"

        // 정상 앱 실행(INFO)은 시스템 오류로 집계되면 안 됨
        dbHelper.insert(AppLog(timestamp = now - 500, dateStr = todayStr, timeStr = "10:00:00", category = "SYSTEM", level = "INFO", eventName = "APP_STARTUP", message = "앱 시작"))
        // WORD_STUDY_VIEW도 학습 단어로 정상 집계되어야 함
        dbHelper.insert(AppLog(timestamp = now - 400, dateStr = todayStr, timeStr = "10:01:00", category = "STUDY", level = "INFO", eventName = "WORD_STUDY_VIEW", message = "열람"))
        // 연타 감지 1회 + 퀴즈 완료 시 rapidSpamTaps: 1 -> 2가 아닌 1로 집계되어야 함!
        dbHelper.insert(AppLog(timestamp = now - 300, dateStr = todayStr, timeStr = "10:02:00", category = "STUDY", level = "INFO", eventName = "QUIZ_SPAM_TAP_DETECTED", message = "연타"))
        dbHelper.insert(AppLog(timestamp = now - 200, dateStr = todayStr, timeStr = "10:02:05", category = "STUDY", level = "INFO", eventName = "QUIZ_CORRECT", message = "정답", details = "{\"durationSec\":4.0,\"rapidSpamTaps\":1}"))
        dbHelper.insert(AppLog(timestamp = now - 100, dateStr = todayStr, timeStr = "10:03:00", category = "STUDY", level = "INFO", eventName = "BONUS_SENTENCE_COMPLETED", message = "보너스"))

        val summary = dbHelper.getStudySummary(3)
        val diag = dbHelper.getImprovementDiagnosis(3)

        assertEquals(1, summary.totalWordsStudied)
        assertEquals(1, summary.rapidSpamTapCount)
        assertEquals(1, summary.bonusSentencesCompleted)
        assertEquals(0, diag.systemErrorCount)
    }

    @Test
    fun testFastAccurateMultipleChoiceIsNotFalsePositiveRush() {
        val now = System.currentTimeMillis()
        val todayStr = "2026-12-25"

        // 4지선다 퀴즈 5문제를 아는 단어라 0.9초에 0오답·0연타로 정확히 맞힘
        for (i in 1..5) {
            dbHelper.insert(
                AppLog(
                    timestamp = now - 5000 + i * 100,
                    dateStr = todayStr,
                    timeStr = "10:00:0$i",
                    category = "STUDY",
                    level = "INFO",
                    eventName = "QUIZ_CORRECT",
                    message = "정답",
                    details = "{\"quizType\":\"READING_CHOICE\",\"durationSec\":0.9,\"wrongTaps\":0,\"rapidSpamTaps\":0}"
                )
            )
        }

        val summary = dbHelper.getStudySummary(3)
        val diag = dbHelper.getImprovementDiagnosis(3)
        assertEquals(100, summary.quizAccuracyPercent)
        assertEquals(0, summary.rushSolveCount)
        assertEquals(0, diag.rushSolveCount)
        assertTrue(summary.attitudeDiagnosis.contains("빠르고 정확하게"))
        assertTrue(!summary.attitudeDiagnosis.contains("마구잡이 연타"))
    }

    @Test
    fun testSmallAbsoluteSpamAcrossManyProblemsDoesNotTriggerSevereWarning() {
        val now = System.currentTimeMillis()
        val todayStr = "2026-12-25"

        // 7일간 50문제 중 단 5회(10% 비율)만 빠른 오답이 있었던 정상 학습자
        for (i in 1..25) {
            dbHelper.insert(
                AppLog(
                    timestamp = now - 50000 + i * 100,
                    dateStr = todayStr,
                    timeStr = "10:00:00",
                    category = "STUDY",
                    level = "INFO",
                    eventName = "QUIZ_CORRECT",
                    message = "정답",
                    details = "{\"quizType\":\"PHONICS_CLOZE\",\"durationSec\":4.5,\"wrongTaps\":0,\"rapidSpamTaps\":${if (i <= 3) 1 else 0}}"
                )
            )
            dbHelper.insert(
                AppLog(
                    timestamp = now - 25000 + i * 100,
                    dateStr = todayStr,
                    timeStr = "10:01:00",
                    category = "STUDY",
                    level = "INFO",
                    eventName = "SENTENCE_COMPLETED",
                    message = "예문 완성",
                    details = "{\"durationSec\":6.0,\"wrongTaps\":0,\"rapidSpamTaps\":${if (i <= 2) 1 else 0}}"
                )
            )
        }

        val summary = dbHelper.getStudySummary(7)
        assertEquals(5, summary.rapidSpamTapCount)
        assertTrue(!summary.attitudeDiagnosis.contains("마구잡이 연타"))
        assertTrue(summary.attitudeDiagnosis.contains("차분히 읽고 생각하며"))
    }

    @Test
    fun testRealFrequentSpamAndRushingWithErrorsStillDetected() {
        val now = System.currentTimeMillis()
        val todayStr = "2026-12-25"

        // 실제 단말 패턴: 5개 예문/퀴즈에서 6회 연타 + 다수 오답
        for (i in 1..5) {
            dbHelper.insert(
                AppLog(
                    timestamp = now - 10000 + i * 100,
                    dateStr = todayStr,
                    timeStr = "11:00:0$i",
                    category = "STUDY",
                    level = "INFO",
                    eventName = "SENTENCE_COMPLETED",
                    message = "예문 완성",
                    details = "{\"durationSec\":1.2,\"wrongTaps\":3,\"rapidSpamTaps\":2}"
                )
            )
        }
        dbHelper.insert(
            AppLog(
                timestamp = now - 500,
                dateStr = todayStr,
                timeStr = "11:01:00",
                category = "STUDY",
                level = "INFO",
                eventName = "QUIZ_CORRECT",
                message = "정답",
                details = "{\"quizType\":\"FULL_SPELLING\",\"durationSec\":1.1,\"wrongTaps\":2,\"rapidSpamTaps\":1}"
            )
        )
        dbHelper.insert(
            AppLog(
                timestamp = now - 400,
                dateStr = todayStr,
                timeStr = "11:01:05",
                category = "STUDY",
                level = "INFO",
                eventName = "BONUS_SENTENCE_COMPLETED",
                message = "보너스 완성",
                details = "{\"durationSec\":2.0,\"wrongTaps\":4,\"rapidSpamTaps\":2}"
            )
        )

        val summary = dbHelper.getStudySummary(3)
        assertEquals(13, summary.rapidSpamTapCount)
        assertEquals(1, summary.rushSolveCount)
        assertTrue(summary.attitudeDiagnosis.contains("마구잡이 연타/찍기 경향 감지"))
    }
}
