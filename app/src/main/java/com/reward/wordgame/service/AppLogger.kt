package com.reward.wordgame.service

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.reward.wordgame.data.AppLogDatabaseHelper
import com.reward.wordgame.model.AppImprovementDiagnosis
import com.reward.wordgame.model.AppLog
import com.reward.wordgame.model.LogCategory
import com.reward.wordgame.model.LogLevel
import com.reward.wordgame.model.StudyFaithfulnessSummary
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 앱 전체 통합 로거
 * - 3일 / 7일 롤링 보관 정책 적용
 * - 단일 백그라운드 스레드로 비동기 SQLite 저장 (UI 프레임 드랍 0%, 메모리 누수 방지)
 * - 학습 성실도 추적 및 앱 품질/UX 개선 진단 지원
 */
object AppLogger {

    private const val TAG = "WordRewardLogger"
    private const val PREFS_NAME = "word_reward_logger_prefs"
    private const val KEY_RETENTION_DAYS = "log_retention_days"
    const val DEFAULT_RETENTION_DAYS = 3 // 기본 보관 기간 3일 (메모리 및 용량 최소화)

    private var dbHelper: AppLogDatabaseHelper? = null
    private var prefs: SharedPreferences? = null
    private val executor = Executors.newSingleThreadExecutor()

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun init(context: Context) {
        val appContext = context.applicationContext
        dbHelper = AppLogDatabaseHelper(appContext)
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // 앱 기동 시 오래된 로그 자동 비동기 정리
        executor.execute {
            cleanupOldLogs()
        }
    }

    /**
     * 보관 기간 설정 (일 단위: 3일 또는 7일)
     */
    fun setRetentionDays(days: Int) {
        prefs?.edit()?.putInt(KEY_RETENTION_DAYS, days)?.apply()
        executor.execute {
            cleanupOldLogs()
        }
    }

    fun getRetentionDays(): Int {
        return prefs?.getInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS) ?: DEFAULT_RETENTION_DAYS
    }

    /**
     * 만료된 로그 정리 (보관 기간 초과분 삭제)
     */
    fun cleanupOldLogs() {
        val days = getRetentionDays()
        val cutoff = System.currentTimeMillis() - (days * 24L * 60 * 60 * 1000L)
        val deleted = dbHelper?.cleanupOldLogs(cutoff) ?: 0
        Log.i(TAG, "오래된 로그 정리 완료: ${days}일 이전 로그 $deleted 건 삭제됨")
    }

    // =========================================================================
    // 로깅 API
    // =========================================================================

    /**
     * 1. 학습 활동 로깅 (공부 성실도 추적용)
     */
    fun logStudy(event: String, message: String, details: Map<String, Any?> = emptyMap()) {
        logInternal(LogCategory.STUDY, LogLevel.INFO, event, message, details)
    }

    /**
     * 2. UX 및 화면 전환 로깅 (이탈률 및 UX 개선용)
     */
    fun logUx(event: String, message: String, details: Map<String, Any?> = emptyMap()) {
        logInternal(LogCategory.UX, LogLevel.INFO, event, message, details)
    }

    /**
     * 3. 앱 감시 및 잠금 로깅 (규칙 준수 및 과몰입 방지 모니터링)
     */
    fun logBlocker(event: String, message: String, details: Map<String, Any?> = emptyMap()) {
        logInternal(LogCategory.BLOCKER, LogLevel.INFO, event, message, details)
    }

    /**
     * 4. 시스템 및 에러 로깅 (앱 안정성 및 버그 분석용)
     */
    fun logSystem(
        level: LogLevel,
        event: String,
        message: String,
        details: Map<String, Any?> = emptyMap(),
        throwable: Throwable? = null
    ) {
        val finalDetails = details.toMutableMap()
        if (throwable != null) {
            finalDetails["exception"] = throwable.javaClass.simpleName
            finalDetails["stackTrace"] = Log.getStackTraceString(throwable).take(1000)
        }
        logInternal(LogCategory.SYSTEM, level, event, message, finalDetails)
    }

    private fun logInternal(
        category: LogCategory,
        level: LogLevel,
        event: String,
        message: String,
        details: Map<String, Any?>
    ) {
        val now = System.currentTimeMillis()
        val dateStr = dateFormat.format(Date(now))
        val timeStr = timeFormat.format(Date(now))

        val detailsJson = if (details.isNotEmpty()) {
            try {
                JSONObject(details).toString()
            } catch (e: Exception) {
                details.toString()
            }
        } else {
            ""
        }

        // 1. Android LogCat 출력
        val logCatMsg = "[$event] $message ${if (detailsJson.isNotEmpty()) "| $detailsJson" else ""}"
        when (level) {
            LogLevel.INFO -> Log.i("${TAG}_${category.name}", logCatMsg)
            LogLevel.WARN -> Log.w("${TAG}_${category.name}", logCatMsg)
            LogLevel.ERROR -> Log.e("${TAG}_${category.name}", logCatMsg)
        }

        // 2. 비동기 SQLite DB 영속화
        val appLog = AppLog(
            timestamp = now,
            dateStr = dateStr,
            timeStr = timeStr,
            category = category.name,
            level = level.name,
            eventName = event,
            message = message,
            details = detailsJson
        )

        executor.execute {
            try {
                dbHelper?.insert(appLog)
            } catch (e: Exception) {
                Log.e(TAG, "DB 로그 저장 실패: ${e.message}")
            }
        }
    }

    // =========================================================================
    // 데이터 조회 및 분석 리포트 API
    // =========================================================================

    fun getRecentLogs(limit: Int = 100, category: String? = null): List<AppLog> {
        return dbHelper?.getRecentLogs(limit, category) ?: emptyList()
    }

    fun getStudySummary(days: Int = getRetentionDays()): StudyFaithfulnessSummary {
        return dbHelper?.getStudySummary(days) ?: StudyFaithfulnessSummary(
            periodDays = days,
            totalSessionsStarted = 0,
            totalSessionsCompleted = 0,
            totalWordsStudied = 0,
            quizCorrectCount = 0,
            quizMistakeCount = 0,
            quizAccuracyPercent = 0,
            avgPronunciationScore = 0,
            pronunciationAttempts = 0,
            sentencePuzzlesCompleted = 0,
            totalRewardMinutesEarned = 0,
            dailyStudyCounts = emptyMap()
        )
    }

    fun getImprovementDiagnosis(days: Int = getRetentionDays()): AppImprovementDiagnosis {
        return dbHelper?.getImprovementDiagnosis(days) ?: AppImprovementDiagnosis(
            periodDays = days,
            difficultWords = emptyList(),
            hardPronunciationWords = emptyList(),
            abandonmentPoints = emptyMap(),
            sttErrorCount = 0,
            systemErrorCount = 0,
            recentErrors = emptyList()
        )
    }

    fun getLogCount(): Int {
        return dbHelper?.getLogCount() ?: 0
    }

    fun clearAllLogs() {
        executor.execute {
            dbHelper?.clearAllLogs()
        }
    }

    /**
     * 비동기 로그 큐가 모두 처리될 때까지 대기 (단위 테스트 안정성 확보용)
     */
    fun flushPendingTasks() {
        try {
            executor.submit {}.get()
        } catch (_: Exception) {}
    }

    /**
     * 공유 및 내보내기용 텍스트 리포트 생성
     */
    fun exportReportAsText(days: Int = getRetentionDays()): String {
        val summary = getStudySummary(days)
        val diag = getImprovementDiagnosis(days)

        val sb = StringBuilder()
        sb.append("📋 [단어먹고 게임타임] 최근 ${days}일 학습 및 앱 진단 리포트\n")
        sb.append("생성 일시: ${dateFormat.format(Date())} ${timeFormat.format(Date())}\n\n")

        sb.append("========================================\n")
        sb.append("1. 👦 아이 학습 성실도 추적\n")
        sb.append("========================================\n")
        sb.append("• 학습 세션: 시작 ${summary.totalSessionsStarted}회 / 완료 ${summary.totalSessionsCompleted}회\n")
        sb.append("• 학습한 단어 수: ${summary.totalWordsStudied}개\n")
        sb.append("• 퀴즈 정답률: ${summary.quizAccuracyPercent}% (정답 ${summary.quizCorrectCount}회 / 오답 ${summary.quizMistakeCount}회)\n")
        sb.append("• 발음 평가 평균 점수: ${summary.avgPronunciationScore}점 (총 ${summary.pronunciationAttempts}회 발화)\n")
        sb.append("• 예문 퍼즐 완성: ${summary.sentencePuzzlesCompleted}회 / 보너스 문장 완성: ${summary.bonusSentencesCompleted}회\n")
        sb.append("• ⏱️ 문제별 평균 풀이 시간:\n")
        sb.append("   - 퀴즈 단어 맞추기: 평균 ${summary.avgQuizSolveTimeSec}초\n")
        sb.append("   - 예문 퍼즐 맞추기: 평균 ${summary.avgSentenceSolveTimeSec}초\n")
        sb.append("• 👆 학습 태도 진단: ${summary.attitudeDiagnosis}\n")
        sb.append("   - 마구잡이 연타(찍기) 감지: 총 ${summary.rapidSpamTapCount}회\n")
        sb.append("• 획득한 게임 시간: 총 ${summary.totalRewardMinutesEarned}분\n")
        sb.append("• 일자별 공부 기록:\n")
        if (summary.dailyStudyCounts.isEmpty()) {
            sb.append("   (최근 학습 기록 없음)\n")
        } else {
            summary.dailyStudyCounts.entries.sortedByDescending { it.key }.forEach { (date, started) ->
                val completed = summary.dailyCompletedCounts[date] ?: 0
                sb.append("   - $date : 시작 ${started}회 / 완료 ${completed}회\n")
            }
        }
        sb.append("\n")

        sb.append("========================================\n")
        sb.append("2. 🛠️ 앱 개선 및 취약점 진단\n")
        sb.append("========================================\n")
        sb.append("• 자주 틀린 단어 (복습 추천):\n")
        if (diag.difficultWords.isEmpty()) {
            sb.append("   (틀린 단어 없음 - 훌륭함!)\n")
        } else {
            diag.difficultWords.forEachIndexed { idx, pair ->
                sb.append("   ${idx + 1}. ${pair.first} (${pair.second}회 오답)\n")
            }
        }
        sb.append("\n• 발음 인식이 어려웠던 단어:\n")
        if (diag.hardPronunciationWords.isEmpty()) {
            sb.append("   (발음 실패 단어 없음)\n")
        } else {
            diag.hardPronunciationWords.forEachIndexed { idx, pair ->
                sb.append("   ${idx + 1}. ${pair.first} (${pair.second}회 실패)\n")
            }
        }
        sb.append("\n• 학습 중도 이탈 지점:\n")
        if (diag.abandonmentPoints.isEmpty()) {
            sb.append("   (중도 이탈 없음 - 끝까지 잘 마침)\n")
        } else {
            diag.abandonmentPoints.forEach { (step, count) ->
                sb.append("   - $step : ${count}회 이탈\n")
            }
        }
        sb.append("\n• 시스템 에러 및 STT 오류:\n")
        sb.append("   - STT 음성인식 실패: ${diag.sttErrorCount}건\n")
        sb.append("   - 시스템 에러/크래시: ${diag.systemErrorCount}건\n")
        if (diag.recentErrors.isNotEmpty()) {
            sb.append("   - 최근 에러 내역:\n")
            diag.recentErrors.forEach { err ->
                sb.append("     * $err\n")
            }
        }

        return sb.toString()
    }
}
