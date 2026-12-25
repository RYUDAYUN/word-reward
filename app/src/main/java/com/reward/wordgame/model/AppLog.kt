package com.reward.wordgame.model

/**
 * 앱 로그 데이터 모델
 */
data class AppLog(
    val id: Long = 0,
    val timestamp: Long,
    val dateStr: String,
    val timeStr: String,
    val category: String,  // STUDY, UX, BLOCKER, SYSTEM
    val level: String,     // INFO, WARN, ERROR
    val eventName: String, // 세부 이벤트명 (예: SESSION_START, PRONUNCIATION_EVAL)
    val message: String,   // 사람이 읽을 수 있는 요약
    val details: String = "" // 세부 데이터 (JSON 또는 Key-Value)
)

enum class LogCategory(val displayName: String) {
    STUDY("학습"),
    UX("행동/화면"),
    BLOCKER("앱차단"),
    SYSTEM("시스템")
}

enum class LogLevel {
    INFO,
    WARN,
    ERROR
}

/**
 * 아이 학습 성실도 요약 데이터
 */
data class StudyFaithfulnessSummary(
    val periodDays: Int,
    val totalSessionsStarted: Int,
    val totalSessionsCompleted: Int,
    val totalWordsStudied: Int,
    val quizCorrectCount: Int,
    val quizMistakeCount: Int,
    val quizAccuracyPercent: Int,
    val avgPronunciationScore: Int,
    val pronunciationAttempts: Int,
    val sentencePuzzlesCompleted: Int,
    val totalRewardMinutesEarned: Int,
    val dailyStudyCounts: Map<String, Int>, // 날짜별 학습 세션 시작 수
    // ⏱️ 풀이 시간 및 터치 행동 지표
    val avgQuizSolveTimeSec: Double = 0.0,       // 퀴즈 1문제당 평균 풀이 시간(초)
    val avgSentenceSolveTimeSec: Double = 0.0,   // 예문 퍼즐 1문제당 평균 풀이 시간(초)
    val rapidSpamTapCount: Int = 0,              // 무지성 마구잡이 연타(찍기) 발생 횟수
    val attitudeDiagnosis: String = "정상",        // 학습 태도 진단 요약
    val bonusSentencesCompleted: Int = 0,        // 최종 보너스 문장 퀴즈 완료 횟수
    val dailyCompletedCounts: Map<String, Int> = emptyMap(), // 날짜별 세션 완료 수
    val rushSolveCount: Int = 0                  // 오답·연타를 동반한 초고속 찍기 의심 횟수
)

/**
 * 앱 개선점 및 취약 영역 진단 데이터
 */
data class AppImprovementDiagnosis(
    val periodDays: Int,
    val difficultWords: List<Pair<String, Int>>, // 단어와 오답 횟수 TOP 5
    val hardPronunciationWords: List<Pair<String, Int>>, // 발음 실패 잦은 단어 TOP 5
    val abandonmentPoints: Map<String, Int>, // 중도 이탈이 발생한 화면/단계별 횟수
    val sttErrorCount: Int,
    val systemErrorCount: Int,
    val recentErrors: List<String>,
    // 👆 터치 분석
    val rapidSpamTappingOccurrences: Int = 0,   // 마구잡이 연타 의심 횟수
    val rushSolveCount: Int = 0                 // 1초 미만 초고속 찍기 의심 횟수
)
