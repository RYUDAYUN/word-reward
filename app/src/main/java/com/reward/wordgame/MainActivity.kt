package com.reward.wordgame

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.reward.wordgame.data.WordDatabaseHelper
import com.reward.wordgame.data.WordRepository
import com.reward.wordgame.databinding.ActivityMainBinding
import com.reward.wordgame.model.LogLevel
import com.reward.wordgame.model.PotionType
import com.reward.wordgame.model.RewardConfig
import com.reward.wordgame.model.UserRewardState
import com.reward.wordgame.model.WordItem
import com.reward.wordgame.service.AndroidTTSService
import com.reward.wordgame.service.AppLogger
import com.reward.wordgame.service.ParentPinManager
import com.reward.wordgame.service.PhonicsHelper
import com.reward.wordgame.service.PronunciationEvaluator
import com.reward.wordgame.service.RewardPreferencesManager
import com.reward.wordgame.service.SecurityGuardManager
import com.reward.wordgame.service.SentencePuzzleHelper
import com.reward.wordgame.service.SentencePuzzleHelper.AdaptiveQuizType
import com.reward.wordgame.service.TapPaceGuard
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var rewardManager: RewardPreferencesManager
    private lateinit var wordDbHelper: WordDatabaseHelper
    private lateinit var ttsService: AndroidTTSService
    private var speechRecognizer: SpeechRecognizer? = null

    private lateinit var rewardState: UserRewardState

    // 5단어 마이크로 사이클 학습 세션 관리
    private var sessionWords: List<WordItem> = emptyList()
    private var currentThemeFilter: String? = null
    private var studyIndex = 0
    private var quizQueue: MutableList<WordItem> = mutableListOf()
    private var quizCompletedCount = 0
    private var quizQuestionSequence = 0
    private val quizFailedWordIds: MutableSet<Int> = mutableSetOf()
    private val quizDeferredWordIds: MutableSet<Int> = mutableSetOf()
    private var quizScore = 0
    private var quizCombo = 0

    // 단어 카드 1단계 참여 확인 (0.37초 스킵 차단 & 최소 노출 시간 보장)
    private var currentWordPracticed = false
    private var wordCardShownTime = 0L
    private var wordCardCountdownRunnable: Runnable? = null

    // 적응형 퀴즈 상태
    private var currentQuizType: AdaptiveQuizType = AdaptiveQuizType.LISTENING_CHOICE
    private var currentExpectedLetters: List<Char> = emptyList()
    private var interactiveSlotIndices: List<Int> = emptyList()
    private var currentFilledLetterCount = 0
    private var quizMistakeCount = 0
    private var quizWordRecordedFailure = false
    private var quizUsedHint = false

    // 📖 단어별 2단계 예문 퍼즐 관리 (대문자/마침표 치트키 제거 + 연타 차단)
    private var studySentenceData: SentencePuzzleHelper.SentencePuzzleData? = null
    private var studySentenceSelectedTokens: MutableList<String> = mutableListOf()
    private var sentenceQuestionStartTime = 0L
    private var sentenceWrongTapsCount = 0
    private val studySentenceGuard = TapPaceGuard()
    private var studySentenceUnlockRunnable: Runnable? = null

    // 👑 최종 보너스 문장 챌린지 관리 (문장 빈칸 채우기 / 어순 퍼즐 + 연타 차단)
    private var sentenceBonusWord: WordItem? = null
    private var bonusSentenceData: SentencePuzzleHelper.SentencePuzzleData? = null
    private var sentenceSelectedTokens: MutableList<String> = mutableListOf()
    private var bonusSentenceStartTime = 0L
    private var bonusSentenceWrongTaps = 0
    private val bonusSentenceGuard = TapPaceGuard()
    private var bonusSentenceUnlockRunnable: Runnable? = null

    // ⏱️ 퀴즈 풀이 시간 및 무지성 연타(찍기) 방지 가드
    private var quizQuestionStartTime = 0L
    private var quizWrongTapsCount = 0
    private val quizTapGuard = TapPaceGuard()
    private var quizUnlockRunnable: Runnable? = null

    // 🔊 자동 재생용 러너블
    private var pendingAutoPlayRunnable: Runnable? = null

    companion object {
        private const val PERMISSION_RECORD_AUDIO = 1001
        private const val PERMISSION_POST_NOTIFICATIONS = 1002
        private const val SESSION_WORD_COUNT = 5 // 작업기억 최적화 5단어 마이크로 세트
        private const val FADING_STUDY_THRESHOLD = 2 // 2회독부터 한글 발음 점진적 숨김
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        rewardManager = RewardPreferencesManager(this)
        rewardState = rewardManager.loadState()
        wordDbHelper = WordDatabaseHelper(this)
        ttsService = AndroidTTSService(this)

        requestNotificationPermissionIfNeeded()
        com.reward.wordgame.service.AppBlockerService.start(this)

        setupSpeechRecognizer()
        setupListeners()
        showHomeView()
        updateHeaderUI()
    }

    override fun onResume() {
        super.onResume()
        rewardState = rewardManager.loadState()
        updateHeaderUI()
        updateSecurityButtonState()
        updatePermissionBanner()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    PERMISSION_POST_NOTIFICATIONS
                )
            }
        }
    }

    private fun updatePermissionBanner() {
        val usageOk = SecurityGuardManager.isUsageStatsGranted(this)
        val overlayOk = SecurityGuardManager.isOverlayGranted(this)
        if (!usageOk || !overlayOk) {
            val missing = mutableListOf<String>()
            if (!usageOk) missing.add("사용 정보 접근")
            if (!overlayOk) missing.add("다른 앱 위에 표시")
            binding.tvPermissionBanner.text =
                "⚠️ 게임 시간 차단을 위해 [${missing.joinToString(", ")}] 권한이 필요합니다. 아래 [보호자 설정]에서 켜주세요."
            binding.tvPermissionBanner.visibility = View.VISIBLE
        } else {
            binding.tvPermissionBanner.visibility = View.GONE
        }
    }

    private fun updateSecurityButtonState() {
        val bypassActive = SecurityGuardManager.isParentBypassActive(this)
        val adminActive = SecurityGuardManager.isDeviceAdminActive(this)
        val accessibilityActive = SecurityGuardManager.isAccessibilityGuardEnabled(this)

        when {
            bypassActive -> {
                val remSec = SecurityGuardManager.getParentBypassRemainingSeconds(this)
                binding.btnSecuritySettings.text = "🔓 보호자 설정 모드 (${remSec}초 남음 · 터치하여 관리)"
                binding.btnSecuritySettings.setTextColor(Color.parseColor("#92400E"))
                binding.btnSecuritySettings.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
            }
            adminActive && accessibilityActive -> {
                binding.btnSecuritySettings.text = "🛡️ 앱 삭제·시간조작 방지 작동 중 (보호자 설정)"
                binding.btnSecuritySettings.setTextColor(Color.parseColor("#065F46"))
                binding.btnSecuritySettings.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#ECFDF5"))
            }
            else -> {
                binding.btnSecuritySettings.text = "⚠️ 앱 삭제 방지 미완료 — 설정하기 (보호자 PIN)"
                binding.btnSecuritySettings.setTextColor(Color.parseColor("#991B1B"))
                binding.btnSecuritySettings.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF2F2"))
            }
        }
    }

    private fun setupListeners() {
        // [홈 화면] 단어 5개 집중 세트 시작
        binding.btnStartStudySession.setOnClickListener {
            AppLogger.logUx("BTN_START_STUDY_CLICK", "홈 화면에서 '단어 5개 집중 배우기 시작' 클릭")
            startStudySession(preferredCategory = currentThemeFilter)
        }

        // [홈 화면] 나의 단어 도감 & 테마 선택
        binding.btnOpenWordDex.setOnClickListener {
            AppLogger.logUx("BTN_OPEN_WORD_DEX_CLICK", "홈 화면에서 '나의 단어 도감 & 테마 선택' 클릭")
            showWordDexDialog()
        }
        binding.cardHomeMastery.setOnClickListener {
            showWordDexDialog()
        }

        // [홈 화면] 코인 교환소 & 쿠폰함
        binding.btnOpenRewardShop.setOnClickListener {
            AppLogger.logUx("BTN_OPEN_REWARD_SHOP_CLICK", "홈 화면에서 '코인 교환소 & 쿠폰함' 클릭")
            showRewardShopDialog()
        }

        // [홈 화면] 학습 성실도 및 진단 보고서
        binding.btnOpenReport.setOnClickListener {
            AppLogger.logUx("BTN_OPEN_REPORT_CLICK", "홈 화면에서 '학습 성실도 & 앱 진단 보고서' 클릭")
            showStudyReportDialog()
        }

        // [홈 화면] 앱 삭제 방지 & 보호자 보안 설정 (PIN 인증 필수)
        binding.btnSecuritySettings.setOnClickListener {
            AppLogger.logUx("BTN_SECURITY_SETTINGS_CLICK", "홈 화면에서 '앱 삭제 방지 설정' 클릭")
            if (SecurityGuardManager.isParentBypassActive(this)) {
                showSecurityGuardDialog()
            } else {
                promptParentPinForSecuritySettings()
            }
        }

        // [단어 학습 1단계] 발음 듣기 & 설명
        binding.btnTtsEn.setOnClickListener {
            val word = getCurrentStudyWord()
            AppLogger.logStudy("TTS_WORD_PLAY", "단어 영어 원어민 발음 청취: ${word.word}", mapOf("word" to word.word))
            ttsService.speakEnglish(word.word)
        }

        binding.btnTtsKo.setOnClickListener {
            val word = getCurrentStudyWord()
            AppLogger.logStudy("TTS_MEANING_PLAY", "단어 한글 뜻 청취: ${word.meaning}", mapOf("word" to word.word, "meaning" to word.meaning))
            ttsService.speakKorean("${word.pronunciation}, 뜻은 ${word.meaning}")
        }

        // [단어 학습 1단계] STT 마이크 발음하기
        binding.btnRecordMic.setOnClickListener {
            AppLogger.logStudy("MIC_BUTTON_CLICK", "STT 마이크 발음하기 버튼 클릭", mapOf("targetWord" to getCurrentStudyWord().word))
            checkPermissionAndStartListening()
        }

        // [단어 학습 1단계] 조용한 환경/오프라인용 따라 읽기 확인 버튼
        binding.btnConfirmReadAloud.setOnClickListener {
            val word = getCurrentStudyWord()
            markCurrentWordPracticed(
                feedback = "🗣️ 잘 읽었어요! 이제 2단계 예문 퍼즐로 넘어가 볼까요?",
                isSuccessColor = true
            )
            AppLogger.logStudy("WORD_READ_ALOUD_CONFIRMED", "자가 따라 읽기 확인: ${word.word}", mapOf("word" to word.word))
            ttsService.speakEnglish(word.word)
        }

        // [단어 학습 1단계 -> 2단계 전환] 예문 퍼즐 풀러 가기 버튼
        binding.btnGoToSentenceStep.setOnClickListener {
            if (!currentWordPracticed) {
                Toast.makeText(this, "먼저 원어민 발음을 듣고 마이크(🎤) 또는 '따라 읽었어요!'를 눌러주세요", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val dwellSec = if (wordCardShownTime > 0L) {
                String.format(Locale.US, "%.1f", (SystemClock.elapsedRealtime() - wordCardShownTime) / 1000.0).toDouble()
            } else {
                0.0
            }
            AppLogger.logUx(
                "NAVIGATE_TO_SENTENCE_STEP",
                "단어 카드에서 예문 퍼즐 단계로 이동 (${dwellSec}초 학습)",
                mapOf("word" to getCurrentStudyWord().word, "dwellSec" to dwellSec)
            )
            showStudySentenceStep()
        }

        // [단어 학습 2단계] 예문 소리 듣기
        binding.btnStudySentenceListen.setOnClickListener {
            val word = getCurrentStudyWord()
            AppLogger.logStudy("TTS_SENTENCE_PLAY", "예문 전체 원어민 발음 청취", mapOf("exampleEn" to word.exampleEn))
            ttsService.speakEnglish(word.exampleEn)
        }

        // [단어 학습 2단계] 예문 다시 풀기
        binding.btnResetStudySentence.setOnClickListener {
            AppLogger.logUx("RESET_SENTENCE_PUZZLE", "예문 퍼즐 초기화(다시 풀기)", mapOf("word" to getCurrentStudyWord().word))
            setupStudySentencePuzzle(getCurrentStudyWord(), preserveStats = true)
        }

        // [단어 학습 2단계 -> 다음 단어 or 퀴즈 시작]
        binding.btnNextWordAfterSentence.setOnClickListener {
            if (studyIndex < sessionWords.size - 1) {
                studyIndex++
                showStudyWordStep()
                updateStudyUI()
            } else {
                promptStartQuiz()
            }
        }

        // [단어 학습 화면] 이전 단어로 가기
        binding.btnPrev.setOnClickListener {
            if (studyIndex > 0) {
                studyIndex--
                showStudyWordStep()
                updateStudyUI()
            }
        }

        // [퀴즈 화면] 발음 듣기
        binding.btnQuizListen.setOnClickListener {
            val word = getCurrentQuizWord()
            ttsService.speakEnglish(word.word)
        }

        // [퀴즈 화면] 퍼즐 다시 풀기
        binding.btnResetQuizPuzzle.setOnClickListener {
            setupCurrentQuizUI(getCurrentQuizWord(), keepMistakeCount = true)
        }

        // [보너스 문장 화면] 발음 듣기 & 다시 풀기
        binding.btnSentenceListen.setOnClickListener {
            sentenceBonusWord?.let { ttsService.speakEnglish(it.exampleEn) }
        }
        binding.btnResetSentencePuzzle.setOnClickListener {
            sentenceBonusWord?.let { setupBonusSentenceOrderPuzzle(it, preserveStats = true) }
        }

        // 상단 코인 배지 클릭: 코인 상점 & 포션·쿠폰함
        binding.tvCoins.setOnClickListener {
            AppLogger.logUx("HEADER_COINS_CLICK", "상단 코인 배지 클릭 -> 코인 상점 열기")
            showRewardShopDialog()
        }

        // 상단 활성 포션 배너 클릭: 코인 상점 & 포션 보관함
        binding.tvActivePotionBanner.setOnClickListener {
            AppLogger.logUx("HEADER_POTION_BANNER_CLICK", "상단 2배 포션 배너 클릭 -> 코인 상점 열기")
            showRewardShopDialog()
        }

        // 상단 헤더 클릭: 보상 룰 다이얼로그
        binding.headerCard.setOnClickListener {
            showRewardInfoDialog()
        }
    }

    // =========================================================
    // 1. 홈 / 로비 화면
    // =========================================================

    private fun showHomeView() {
        cancelPendingStudyCallbacks()
        binding.viewHome.visibility = View.VISIBLE
        binding.viewStudy.visibility = View.GONE
        binding.viewQuiz.visibility = View.GONE
        binding.viewSentenceQuiz.visibility = View.GONE

        rewardState = rewardManager.loadState()
        updateHeaderUI()
        updatePermissionBanner()

        // 추천 5단어 세트 & 도감 요약 갱신
        val plan = wordDbHelper.getRecommendedSessionWords(
            allWords = WordRepository.words,
            sessionSize = SESSION_WORD_COUNT,
            preferredCategory = currentThemeFilter
        )
        val levelText = when (plan.level) {
            1 -> "Lv.1 기초"
            2 -> "Lv.2 필수"
            else -> "Lv.3 탄탄"
        }
        binding.tvHomeThemeBadge.text = if (currentThemeFilter != null) {
            "🎯 선택한 테마: ${plan.themeName} · $levelText"
        } else {
            "🎯 오늘의 추천 테마: ${plan.themeName} · $levelText"
        }
        binding.tvQueueStatus.text = "⏰ 복습 대상 ${plan.dueCount}개 • 🌱 새로운 단어 ${plan.newCount}개"

        val overall = wordDbHelper.getOverallMasteryStats(WordRepository.words)
        binding.tvHomeMasterySummary.text =
            "🏆 나의 단어 도감: 배운 단어 ${overall.learnedWords} / ${overall.totalWords} (👑 마스터 ${overall.masteredWords})"
        binding.homeMasteryProgressBar.max = overall.totalWords.coerceAtLeast(1)
        binding.homeMasteryProgressBar.progress = overall.learnedWords
    }

    private fun startStudySession(
        preferredCategory: String? = null,
        customWords: List<WordItem>? = null
    ) {
        currentThemeFilter = preferredCategory
        val wordsToStudy = customWords ?: wordDbHelper.getRecommendedSessionWords(
            allWords = WordRepository.words,
            sessionSize = SESSION_WORD_COUNT,
            preferredCategory = preferredCategory
        ).words

        if (wordsToStudy.isEmpty()) {
            Toast.makeText(this, "학습할 단어가 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }

        sessionWords = wordsToStudy
        studyIndex = 0
        quizCombo = 0

        AppLogger.logStudy(
            "SESSION_START",
            "단어 ${sessionWords.size}개 집중 학습 세션 시작 (${preferredCategory ?: "자동 테마"})",
            mapOf("wordCount" to sessionWords.size, "words" to sessionWords.map { it.word })
        )

        binding.viewHome.visibility = View.GONE
        binding.viewStudy.visibility = View.VISIBLE
        binding.viewQuiz.visibility = View.GONE
        binding.viewSentenceQuiz.visibility = View.GONE

        showStudyWordStep()
        updateStudyUI()
    }

    private fun startQuizSession() {
        quizQueue = sessionWords.toMutableList()
        quizCompletedCount = 0
        quizQuestionSequence = 0
        quizFailedWordIds.clear()
        quizDeferredWordIds.clear()
        quizScore = 0
        quizCombo = 0

        AppLogger.logStudy(
            "QUIZ_SESSION_START",
            "${sessionWords.size}단어 적응형 퀴즈 단계 시작",
            mapOf("wordCount" to sessionWords.size)
        )

        binding.viewHome.visibility = View.GONE
        binding.viewStudy.visibility = View.GONE
        binding.viewQuiz.visibility = View.VISIBLE
        binding.viewSentenceQuiz.visibility = View.GONE

        rewardState = rewardManager.loadState()
        updateHeaderUI()
        updateQuizUI()
    }

    private fun promptStartQuiz() {
        rewardState = rewardManager.loadState()
        val potionNote = when {
            rewardState.doubleTimeRemainingWords > 0 &&
                rewardState.todayEarnedMinutes < rewardState.todayCapMinutes ->
                "\n\n🧪 2배 시간 포션 발동 중! (남은 ${rewardState.doubleTimeRemainingWords}단어 · 단어당 +${RewardConfig.getMinutesPerWord() * RewardConfig.DOUBLE_TIME_MULTIPLIER}분)"
            rewardState.totalOwnedPotions() > 0 &&
                rewardState.todayEarnedMinutes < rewardState.todayCapMinutes ->
                "\n\n💡 보관함에 2배 포션 ${rewardState.totalOwnedPotions()}개가 있어요! 상단 코인을 눌러 마시고 시작할 수도 있어요."
            else -> ""
        }
        AlertDialog.Builder(this)
            .setTitle("🎉 ${sessionWords.size}개 단어 & 예문 학습 완료!")
            .setMessage("이제 방금 배운 ${sessionWords.size}단어를 맞춤 퀴즈로 확인해볼까요?\n힌트 없이 한 번에 맞추면 보너스 코인(+${RewardConfig.COMBO_BONUS_COINS}🪙)도 추가로 받아요! 🌟$potionNote")
            .setPositiveButton("🧩 퀴즈 풀러 가기!") { _, _ ->
                startQuizSession()
            }
            .setNegativeButton("한 번 더 복습하기") { _, _ ->
                studyIndex = 0
                showStudyWordStep()
                updateStudyUI()
            }
            .setCancelable(false)
            .show()
    }

    // =========================================================
    // 2. 단어 학습 UI 로직 (음절·파닉스 + 2회독 Fading + 치트키 없는 예문 퍼즐)
    // =========================================================

    private fun getCurrentStudyWord(): WordItem =
        sessionWords.getOrElse(studyIndex) { WordRepository.words.first() }

    private fun cancelPendingStudyCallbacks() {
        pendingAutoPlayRunnable?.let { binding.root.removeCallbacks(it) }
        pendingAutoPlayRunnable = null
        wordCardCountdownRunnable?.let { binding.root.removeCallbacks(it) }
        wordCardCountdownRunnable = null
        studySentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        studySentenceUnlockRunnable = null
        quizUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        quizUnlockRunnable = null
        bonusSentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        bonusSentenceUnlockRunnable = null
    }

    private fun showStudyWordStep() {
        studySentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        binding.cardStudyWord.visibility = View.VISIBLE
        binding.cardStudySentence.visibility = View.GONE
        binding.viewStudy.post { binding.viewStudy.scrollTo(0, 0) }
    }

    private fun showStudySentenceStep() {
        cancelPendingStudyCallbacks()
        binding.cardStudyWord.visibility = View.GONE
        binding.cardStudySentence.visibility = View.VISIBLE
        setupStudySentencePuzzle(getCurrentStudyWord())
    }

    private fun markCurrentWordPracticed(feedback: String, isSuccessColor: Boolean) {
        wordCardCountdownRunnable?.let { binding.root.removeCallbacks(it) }
        wordCardCountdownRunnable = null
        currentWordPracticed = true
        binding.btnConfirmReadAloud.isEnabled = true
        binding.btnConfirmReadAloud.alpha = 1.0f
        binding.btnConfirmReadAloud.text = "🗣️ 큰 소리로 따라 읽었어요! (완료)"
        binding.btnGoToSentenceStep.isEnabled = true
        binding.btnGoToSentenceStep.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2563EB"))
        binding.btnGoToSentenceStep.text = "🧩 2단계: 예문 퍼즐 맞추기 ▶"
        binding.tvFeedback.text = feedback
        binding.tvFeedback.setTextColor(
            ContextCompat.getColor(
                this,
                if (isSuccessColor) android.R.color.holo_green_dark else android.R.color.darker_gray
            )
        )
    }

    private fun updateStudyUI() {
        val word = getCurrentStudyWord()
        cancelPendingStudyCallbacks()

        binding.tvStudyProgress.text = "단어 학습 ${studyIndex + 1} / ${sessionWords.size}"
        binding.btnPrev.visibility = View.VISIBLE
        binding.btnPrev.isEnabled = studyIndex > 0

        // 복습 배지 상태
        val progress = wordDbHelper.getWordProgress(word.id)
        val studyCount = progress?.studyCount ?: 0
        val now = System.currentTimeMillis()

        when {
            progress == null || studyCount == 0 -> {
                binding.tvReviewBadge.text = "🌱 첫 도전 단어"
                binding.tvReviewBadge.setBackgroundColor(Color.parseColor("#D1FAE5"))
                binding.tvReviewBadge.setTextColor(Color.parseColor("#065F46"))
            }
            progress.nextReviewTime <= now -> {
                binding.tvReviewBadge.text = "⏰ 복습할 시간! (${studyCount}회독)"
                binding.tvReviewBadge.setBackgroundColor(Color.parseColor("#FEE2E2"))
                binding.tvReviewBadge.setTextColor(Color.parseColor("#991B1B"))
            }
            studyCount >= FADING_STUDY_THRESHOLD -> {
                binding.tvReviewBadge.text = "👑 ${studyCount}회독 (스스로 읽기!)"
                binding.tvReviewBadge.setBackgroundColor(Color.parseColor("#E0E7FF"))
                binding.tvReviewBadge.setTextColor(Color.parseColor("#3730A3"))
            }
            else -> {
                binding.tvReviewBadge.text = "✨ ${studyCount}회 완료 (기억 정착 중)"
                binding.tvReviewBadge.setBackgroundColor(Color.parseColor("#FEF3C7"))
                binding.tvReviewBadge.setTextColor(Color.parseColor("#92400E"))
            }
        }

        val levelLabel = when (word.level) {
            1 -> "Lv.1 기초"
            2 -> "Lv.2 필수"
            else -> "Lv.3 탄탄"
        }
        binding.tvCategory.text = "${word.category} · $levelLabel"
        binding.tvEmoji.text = word.emoji
        binding.tvEnglishWord.text = word.word
        binding.tvMeaning.text = word.meaning

        // 🔤 음절 분절 및 묵음/파닉스 가이드 표시
        val phonics = PhonicsHelper.getGuide(word.word)
        val phonicsText = buildString {
            if (phonics.syllableDisplay != word.word) {
                append("🔤 ${phonics.syllableDisplay}")
            }
            if (!phonics.silentLettersHint.isNullOrBlank()) {
                if (isNotEmpty()) append("  ·  ")
                append("💡 ${phonics.silentLettersHint}")
            }
        }
        if (phonicsText.isNotEmpty()) {
            binding.tvPhonicsSyllables.text = phonicsText
            binding.tvPhonicsSyllables.visibility = View.VISIBLE
        } else {
            binding.tvPhonicsSyllables.visibility = View.GONE
        }

        // 학습 열람 로깅 (WORD_STUDIED로 일관 기록)
        AppLogger.logStudy(
            "WORD_STUDIED",
            "단어 카드 열람 [${studyIndex + 1}/${sessionWords.size}]: ${word.word} (${word.meaning})",
            mapOf("wordId" to word.id, "word" to word.word, "studyCount" to studyCount, "level" to word.level)
        )

        // ⭐ [Fading] 2회독 이상 단어는 한글 발음 기본 블라인드 (원어민 발음 & 음절 중심 학습 유도)
        if (studyCount >= FADING_STUDY_THRESHOLD) {
            binding.tvPronunciation.text = "소리 힌트: [ 🙈 원어민 소리로 읽어보기 · 터치 시 힌트 ]"
            binding.tvPronunciation.setBackgroundColor(Color.parseColor("#EEF2FF"))
            binding.tvPronunciation.setTextColor(Color.parseColor("#4F46E5"))
            binding.tvPronunciation.isClickable = true
            binding.tvPronunciation.setOnClickListener {
                binding.tvPronunciation.text = "따라 읽는 소리: [${word.pronunciation}] 💡"
                binding.tvPronunciation.setBackgroundColor(Color.parseColor("#FEF3C7"))
                binding.tvPronunciation.setTextColor(Color.parseColor("#92400E"))
                ttsService.speakEnglish(word.word)
            }
        } else {
            binding.tvPronunciation.text = "따라 읽는 소리: [${word.pronunciation}]"
            binding.tvPronunciation.setBackgroundColor(Color.parseColor("#FEF3C7"))
            binding.tvPronunciation.setTextColor(Color.parseColor("#92400E"))
            binding.tvPronunciation.isClickable = false
            binding.tvPronunciation.setOnClickListener(null)
        }

        // 스킵 방지: 마이크 발음 성공 시 즉시 해금, 자가 확인 버튼은 최소 2.5초 카운트다운 후 해금
        wordCardShownTime = SystemClock.elapsedRealtime()
        currentWordPracticed = false
        binding.btnGoToSentenceStep.isEnabled = false
        binding.btnGoToSentenceStep.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#CBD5E1"))
        binding.btnGoToSentenceStep.text = "🎤 발음 따라 읽고 2단계 열기"
        binding.btnConfirmReadAloud.isEnabled = false
        binding.btnConfirmReadAloud.alpha = 0.55f
        binding.btnConfirmReadAloud.text = "🔊 발음을 듣고 눈으로 익혀요 (3초)"

        binding.tvFeedback.text = "원어민 발음을 듣고 마이크(🎤)로 말하면 바로 다음 단계가 열려요!"
        binding.tvFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.darker_gray))

        // 🔊 단어 카드 진입 시 원어민 발음 자동 재생
        pendingAutoPlayRunnable = Runnable {
            if (!isDestroyed && !isFinishing && binding.cardStudyWord.visibility == View.VISIBLE) {
                ttsService.speakEnglish(word.word)
            }
        }
        binding.root.postDelayed(pendingAutoPlayRunnable!!, 250)

        startWordCardReadAloudCountdown()
    }

    private fun startWordCardReadAloudCountdown() {
        wordCardCountdownRunnable?.let { binding.root.removeCallbacks(it) }
        val unlockAt = wordCardShownTime + TapPaceGuard.WORD_CARD_MIN_STUDY_MS
        val tick = object : Runnable {
            override fun run() {
                if (isDestroyed || isFinishing || binding.cardStudyWord.visibility != View.VISIBLE || currentWordPracticed) {
                    return
                }
                val remainingMs = unlockAt - SystemClock.elapsedRealtime()
                if (remainingMs <= 0L) {
                    binding.btnConfirmReadAloud.isEnabled = true
                    binding.btnConfirmReadAloud.alpha = 1.0f
                    binding.btnConfirmReadAloud.text = "🗣️ 큰 소리로 따라 읽었어요!"
                } else {
                    val secLeft = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
                    binding.btnConfirmReadAloud.text = "🔊 발음을 듣고 눈으로 익혀요 (${secLeft}초)"
                    binding.root.postDelayed(this, 250L)
                }
            }
        }
        wordCardCountdownRunnable = tick
        binding.root.postDelayed(tick, 250L)
    }

    private fun setupStudySentencePuzzle(
        word: WordItem,
        preserveStats: Boolean = false,
        isSpamReset: Boolean = false
    ) {
        studySentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        studySentenceUnlockRunnable = null
        pendingAutoPlayRunnable?.let { binding.root.removeCallbacks(it) }
        pendingAutoPlayRunnable = null

        binding.tvStudySentenceKo.text = word.exampleKo
        binding.btnNextWordAfterSentence.visibility = View.GONE

        val now = SystemClock.elapsedRealtime()
        val initialWaitMs = if (isSpamReset) {
            studySentenceGuard.resetAfterSpamReset(now, TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS)
            binding.tvStudySentenceFeedback.text =
                "🔄 너무 빠르게 막 눌러서 퍼즐이 처음부터 다시 섞였어요! 소리를 듣고 천천히 맞춰봐요 🔊"
            binding.tvStudySentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
            TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS
        } else if (preserveStats) {
            studySentenceGuard.reset(now, TapPaceGuard.INITIAL_SENTENCE_GUARD_MS, preserveStats = true)
            binding.tvStudySentenceFeedback.text = "🔊 문장 소리를 듣고 알맞은 순서대로 골라보세요!"
            binding.tvStudySentenceFeedback.setTextColor(Color.parseColor("#4F46E5"))
            TapPaceGuard.INITIAL_SENTENCE_GUARD_MS
        } else {
            sentenceQuestionStartTime = now
            sentenceWrongTapsCount = 0
            studySentenceGuard.reset(now, TapPaceGuard.INITIAL_SENTENCE_GUARD_MS, preserveStats = false)
            binding.tvStudySentenceFeedback.text = "🔊 문장 소리를 듣고 알맞은 순서대로 골라보세요!"
            binding.tvStudySentenceFeedback.setTextColor(Color.parseColor("#4F46E5"))
            TapPaceGuard.INITIAL_SENTENCE_GUARD_MS
        }

        studySentenceSelectedTokens.clear()
        binding.chipGroupStudySentenceSlots.removeAllViews()
        binding.chipGroupStudySentencePieces.removeAllViews()

        val puzzle = SentencePuzzleHelper.createSentencePuzzle(word.exampleEn)
        studySentenceData = puzzle
        val tokens = puzzle.expectedTokens

        // 1. 빈 슬롯 생성
        for (i in tokens.indices) {
            val slotChip = Chip(this).apply {
                text = " [ ? ] "
                textSize = 15f
                isClickable = false
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
                setTextColor(Color.parseColor("#64748B"))
            }
            binding.chipGroupStudySentenceSlots.addView(slotChip)
        }

        // 2. 치트키(대문자·마침표)가 제거된 조각 셔플
        val shuffledIndices = tokens.indices.shuffled()
        for ((pos, idx) in shuffledIndices.withIndex()) {
            val token = tokens[idx]
            val targetId = "study_piece_${pos}_${idx}"
            val pieceChip = Chip(this).apply {
                text = token
                textSize = 15f
                isClickable = true
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#EEF2FF"))
                setTextColor(Color.parseColor("#4F46E5"))
                setOnClickListener {
                    handleStudySentencePieceClick(this, targetId, token, word)
                }
            }
            binding.chipGroupStudySentencePieces.addView(pieceChip)
        }

        // 예문 진입 시 원어민 발음 자동 재생 + 초기 준비 보호 시각화
        pendingAutoPlayRunnable = Runnable {
            if (!isDestroyed && !isFinishing && binding.cardStudySentence.visibility == View.VISIBLE) {
                ttsService.speakEnglish(word.exampleEn)
            }
        }
        binding.root.postDelayed(pendingAutoPlayRunnable!!, if (isSpamReset) 0L else 200L)

        scheduleStudySentenceCooldownVisual(initialWaitMs, clearRedHighlights = true)
    }

    private fun scheduleStudySentenceCooldownVisual(
        durationMs: Long,
        clearRedHighlights: Boolean
    ) {
        studySentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        setChipGroupDimmed(binding.chipGroupStudySentencePieces, dimmed = true)
        val runnable = Runnable {
            if (isDestroyed || isFinishing) return@Runnable
            setChipGroupDimmed(binding.chipGroupStudySentencePieces, dimmed = false)
            if (clearRedHighlights) {
                restoreWrongChipColors(binding.chipGroupStudySentencePieces, "#EEF2FF", "#4F46E5")
            }
        }
        studySentenceUnlockRunnable = runnable
        binding.root.postDelayed(runnable, durationMs.coerceAtLeast(100L))
    }

    private fun handleStudySentencePieceClick(
        clickedChip: Chip,
        targetId: String,
        token: String,
        word: WordItem
    ) {
        val puzzle = studySentenceData ?: return
        val expectedTokens = puzzle.expectedTokens
        val nextPos = studySentenceSelectedTokens.size
        if (nextPos >= expectedTokens.size) return

        val now = SystemClock.elapsedRealtime()
        when (val check = studySentenceGuard.checkTap(targetId, now)) {
            is TapPaceGuard.TapCheckResult.IgnoredBounce -> return
            is TapPaceGuard.TapCheckResult.BlockedInitialGuard -> {
                binding.tvStudySentenceFeedback.text = "🔊 먼저 문장 소리를 듣고 알맞은 조각을 골라보세요!"
                binding.tvStudySentenceFeedback.setTextColor(Color.parseColor("#4F46E5"))
                return
            }
            is TapPaceGuard.TapCheckResult.BlockedCooldown -> {
                if (check.escalatedToSpam) {
                    AppLogger.logStudy(
                        "SENTENCE_SPAM_TAP_DETECTED",
                        "예문 퍼즐 쿨다운 중 연타 감지 (연타누적: ${check.totalSpamCount}회)",
                        mapOf("word" to word.word, "rapidSpamTaps" to check.totalSpamCount)
                    )
                    ttsService.speakEnglish(word.exampleEn)
                    if (check.shouldResetPuzzle) {
                        setupStudySentencePuzzle(word, preserveStats = true, isSpamReset = true)
                        return
                    }
                    binding.tvStudySentenceFeedback.text =
                        "✋ 잠깐! 막 누르지 말고 문장 소리를 듣고 천천히 골라보세요! (2초 대기)"
                    binding.tvStudySentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                    scheduleStudySentenceCooldownVisual(check.remainingMs, clearRedHighlights = true)
                } else {
                    binding.tvStudySentenceFeedback.text = "⏳ 잠깐만요! 소리를 듣고 천천히 골라보세요..."
                    binding.tvStudySentenceFeedback.setTextColor(Color.parseColor("#B45309"))
                }
                return
            }
            is TapPaceGuard.TapCheckResult.Allowed -> Unit
        }

        val expectedToken = expectedTokens[nextPos]
        if (token == expectedToken) {
            studySentenceGuard.recordCorrectTap()
            studySentenceSelectedTokens.add(token)
            val slotChip = binding.chipGroupStudySentenceSlots.getChildAt(nextPos) as? Chip
            slotChip?.text = token
            slotChip?.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
            slotChip?.setTextColor(Color.parseColor("#166534"))

            clickedChip.isEnabled = false
            clickedChip.alpha = 1.0f
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
            clickedChip.setTextColor(Color.parseColor("#94A3B8"))
            clickedChip.chipStrokeWidth = 0f

            // 이전 오답 힌트 표시 초기화
            resetSentencePieceHints(binding.chipGroupStudySentencePieces)
            ttsService.speakEnglish(token)

            if (studySentenceSelectedTokens.size == expectedTokens.size) {
                studySentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
                val durationSec = String.format(Locale.US, "%.1f", (now - sentenceQuestionStartTime) / 1000.0).toDouble()
                val spamCount = studySentenceGuard.rapidSpamCount
                AppLogger.logStudy(
                    "SENTENCE_COMPLETED",
                    "단어 예문 퍼즐 완성: ${puzzle.finalSentence} (${durationSec}초 소요, 오답 ${sentenceWrongTapsCount}회, 연타 ${spamCount}회)",
                    mapOf(
                        "word" to word.word,
                        "sentence" to puzzle.finalSentence,
                        "durationSec" to durationSec,
                        "wrongTaps" to sentenceWrongTapsCount,
                        "rapidSpamTaps" to spamCount
                    )
                )
                binding.tvStudySentenceFeedback.text = "🎉 완성! \"${puzzle.finalSentence}\""
                binding.tvStudySentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))
                ttsService.speakEnglish(puzzle.finalSentence)

                val isLastWord = studyIndex == sessionWords.size - 1
                binding.btnNextWordAfterSentence.text =
                    if (isLastWord) "🧩 ${sessionWords.size}단어 퀴즈 도전하기 ▶" else "다음 단어로 넘어가기 ▶"
                binding.btnNextWordAfterSentence.visibility = View.VISIBLE
            }
        } else {
            sentenceWrongTapsCount++
            val outcome = studySentenceGuard.recordWrongTap(now)

            AppLogger.logStudy(
                "SENTENCE_TOKEN_MISTAKE",
                "예문 퍼즐 오답 클릭: '$token' (간격 ${outcome.intervalSinceLastMistakeMs}ms, 연타의심: ${outcome.totalSpamCount})",
                mapOf(
                    "word" to word.word,
                    "selectedToken" to token,
                    "expectedToken" to expectedToken,
                    "intervalMs" to outcome.intervalSinceLastMistakeMs,
                    "rapidSpamTaps" to outcome.totalSpamCount
                )
            )

            if (outcome.isSpam) {
                AppLogger.logStudy(
                    "SENTENCE_SPAM_TAP_DETECTED",
                    "예문 퍼즐 빠른 연타 감지 (${outcome.intervalSinceLastMistakeMs}ms, 연타누적: ${outcome.totalSpamCount}회)",
                    mapOf("word" to word.word, "intervalMs" to outcome.intervalSinceLastMistakeMs, "rapidSpamTaps" to outcome.totalSpamCount)
                )
                ttsService.speakEnglish(word.exampleEn)
                if (outcome.shouldResetPuzzle) {
                    setupStudySentencePuzzle(word, preserveStats = true, isSpamReset = true)
                    return
                }
                clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FECACA"))
                binding.tvStudySentenceFeedback.text =
                    "✋ 막 누르면 힌트가 나오지 않아요! 문장 소리를 듣고 천천히 찾아보세요. (2초 대기)"
                binding.tvStudySentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                scheduleStudySentenceCooldownVisual(outcome.cooldownMs, clearRedHighlights = true)
                return
            }

            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FECACA"))
            ttsService.speakEnglish(word.exampleEn)

            // 연타로 답을 떠먹는 치트 차단: 차분히 고민한 오답에만 단계적 힌트 제공
            val isCleanAttempt = studySentenceGuard.rapidSpamCount == 0
            when {
                outcome.consecutiveMistakes >= 3 && isCleanAttempt -> {
                    highlightNextExpectedChip(binding.chipGroupStudySentencePieces, expectedToken)
                    binding.tvStudySentenceFeedback.text = "💡 힌트: 노랗게 빛나는 조각을 소리와 함께 확인해 보세요!"
                }
                outcome.consecutiveMistakes >= 2 && isCleanAttempt -> {
                    binding.tvStudySentenceFeedback.text =
                        "💡 힌트: '${expectedToken.first()}...' 으로 시작하는 조각을 찾아보세요!"
                }
                else -> {
                    binding.tvStudySentenceFeedback.text =
                        "앗! 이번 순서에 들어갈 말이 아니에요. 문장 소리(🔊)를 듣고 다시 골라볼까요?"
                }
            }
            binding.tvStudySentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
            scheduleStudySentenceCooldownVisual(outcome.cooldownMs, clearRedHighlights = true)
        }
    }

    private fun setChipGroupDimmed(group: com.google.android.material.chip.ChipGroup, dimmed: Boolean) {
        val targetAlpha = if (dimmed) 0.55f else 1.0f
        for (i in 0 until group.childCount) {
            val chip = group.getChildAt(i) as? Chip ?: continue
            if (chip.isEnabled) {
                chip.alpha = targetAlpha
            }
        }
    }

    private fun restoreWrongChipColors(
        group: com.google.android.material.chip.ChipGroup,
        defaultBgHex: String,
        defaultTextHex: String
    ) {
        val defaultBg = ColorStateList.valueOf(Color.parseColor(defaultBgHex))
        val defaultText = Color.parseColor(defaultTextHex)
        for (i in 0 until group.childCount) {
            val chip = group.getChildAt(i) as? Chip ?: continue
            if (chip.isEnabled && chip.chipStrokeWidth == 0f) {
                chip.chipBackgroundColor = defaultBg
                chip.setTextColor(defaultText)
            }
        }
    }

    private fun setChoiceButtonsDimmed(buttons: List<Button>, dimmed: Boolean) {
        val targetAlpha = if (dimmed) 0.55f else 1.0f
        for (btn in buttons) {
            if (btn.visibility == View.VISIBLE && btn.isEnabled) {
                btn.alpha = targetAlpha
            }
        }
    }

    private fun highlightNextExpectedChip(group: com.google.android.material.chip.ChipGroup, expected: String) {
        for (i in 0 until group.childCount) {
            val chip = group.getChildAt(i) as? Chip ?: continue
            if (chip.isEnabled && chip.text.toString().equals(expected, ignoreCase = true)) {
                chip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FEF08A"))
                chip.chipStrokeColor = ColorStateList.valueOf(Color.parseColor("#CA8A04"))
                chip.chipStrokeWidth = 4f
                break
            }
        }
    }

    private fun resetSentencePieceHints(
        group: com.google.android.material.chip.ChipGroup,
        defaultBgHex: String = "#EEF2FF",
        defaultTextHex: String = "#4F46E5"
    ) {
        val bg = ColorStateList.valueOf(Color.parseColor(defaultBgHex))
        val textColor = Color.parseColor(defaultTextHex)
        for (i in 0 until group.childCount) {
            val chip = group.getChildAt(i) as? Chip ?: continue
            if (chip.isEnabled) {
                chip.chipBackgroundColor = bg
                chip.setTextColor(textColor)
                chip.chipStrokeWidth = 0f
                chip.alpha = 1.0f
            }
        }
    }

    // =========================================================
    // 3. 적응형 4종 퀴즈 로직 (듣기 4지선다 / 읽기 4지선다 / 빈칸 파닉스 / 전체 철자)
    // =========================================================

    private fun getCurrentQuizWord(): WordItem =
        quizQueue.firstOrNull() ?: sessionWords.firstOrNull() ?: WordRepository.words.first()

    private fun updateQuizUI() {
        val word = getCurrentQuizWord()
        val progress = wordDbHelper.getWordProgress(word.id)
        val stage = progress?.reviewStage ?: 0

        currentQuizType = SentencePuzzleHelper.chooseQuizType(stage, word, quizQuestionSequence++)
        quizMistakeCount = 0
        quizWordRecordedFailure = word.id in quizFailedWordIds
        quizUsedHint = false

        val isDeferredRetry = word.id in quizDeferredWordIds
        binding.tvQuizProgress.text = if (isDeferredRetry) {
            "🧩 퀴즈 ${quizCompletedCount + 1} / ${sessionWords.size} (다시 도전!)"
        } else {
            "🧩 퀴즈 ${quizCompletedCount + 1} / ${sessionWords.size}"
        }
        binding.tvQuizScore.text = "⭐ 획득 점수: ${quizScore}점"
        updateComboBadge()

        binding.tvQuizFeedback.text = ""
        binding.tvQuizEmoji.text = word.emoji
        binding.tvQuizEmoji.visibility = View.GONE
        binding.btnQuizEmojiHint.visibility = View.VISIBLE
        binding.btnQuizEmojiHint.setOnClickListener {
            quizUsedHint = true
            binding.tvQuizEmoji.visibility = View.VISIBLE
            binding.btnQuizEmojiHint.visibility = View.GONE
            AppLogger.logStudy(
                "QUIZ_EMOJI_HINT_USED",
                "퀴즈 그림 힌트 열람: '${word.word}' (${word.emoji})",
                mapOf("wordId" to word.id, "word" to word.word)
            )
        }

        setupCurrentQuizUI(word, keepMistakeCount = false)
    }

    private fun updateComboBadge() {
        if (quizCombo >= 2) {
            binding.tvQuizCombo.text = "🔥 $quizCombo COMBO!"
            binding.tvQuizCombo.visibility = View.VISIBLE
        } else {
            binding.tvQuizCombo.visibility = View.GONE
        }
    }

    private fun setupCurrentQuizUI(
        word: WordItem,
        keepMistakeCount: Boolean,
        isSpamReset: Boolean = false
    ) {
        quizUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        quizUnlockRunnable = null

        val now = SystemClock.elapsedRealtime()
        val initialGuardMs = when (currentQuizType) {
            AdaptiveQuizType.LISTENING_CHOICE -> TapPaceGuard.INITIAL_LISTENING_GUARD_MS
            else -> TapPaceGuard.INITIAL_READING_GUARD_MS
        }

        val waitMs = when {
            isSpamReset -> {
                quizTapGuard.resetAfterSpamReset(now, TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS)
                TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS
            }
            keepMistakeCount -> {
                quizTapGuard.reset(now, initialGuardMs, preserveStats = true)
                initialGuardMs
            }
            else -> {
                quizMistakeCount = 0
                quizQuestionStartTime = now
                quizWrongTapsCount = 0
                quizTapGuard.reset(now, initialGuardMs, preserveStats = false)
                initialGuardMs
            }
        }

        when (currentQuizType) {
            AdaptiveQuizType.LISTENING_CHOICE -> setupListeningChoiceQuiz(word, waitMs)
            AdaptiveQuizType.READING_CHOICE -> setupReadingChoiceQuiz(word, waitMs)
            AdaptiveQuizType.PHONICS_CLOZE -> setupPhonicsClozeQuiz(word, waitMs)
            AdaptiveQuizType.FULL_SPELLING -> setupFullSpellingQuiz(word, waitMs)
        }
    }

    private fun getQuizChoiceButtons(): List<Button> = listOf(
        binding.btnQuizChoice1,
        binding.btnQuizChoice2,
        binding.btnQuizChoice3,
        binding.btnQuizChoice4
    )

    private fun scheduleQuizChoiceCooldownVisual(durationMs: Long) {
        quizUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        val buttons = getQuizChoiceButtons()
        setChoiceButtonsDimmed(buttons, dimmed = true)
        val runnable = Runnable {
            if (isDestroyed || isFinishing) return@Runnable
            setChoiceButtonsDimmed(buttons, dimmed = false)
        }
        quizUnlockRunnable = runnable
        binding.root.postDelayed(runnable, durationMs.coerceAtLeast(100L))
    }

    private fun scheduleQuizSpellingCooldownVisual(durationMs: Long) {
        quizUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        setChipGroupDimmed(binding.chipGroupScrambledPieces, dimmed = true)
        val runnable = Runnable {
            if (isDestroyed || isFinishing) return@Runnable
            setChipGroupDimmed(binding.chipGroupScrambledPieces, dimmed = false)
            restoreWrongChipColors(binding.chipGroupScrambledPieces, "#FEE2E2", "#991B1B")
        }
        quizUnlockRunnable = runnable
        binding.root.postDelayed(runnable, durationMs.coerceAtLeast(100L))
    }

    private fun setupListeningChoiceQuiz(word: WordItem, waitMs: Long) {
        binding.tvQuizModeBadge.text = "🎧 1단계 퀴즈: 소리 듣고 뜻 고르기"
        binding.tvQuizEnglishPrompt.visibility = View.GONE
        binding.tvQuizMeaning.text = "🔊 원어민 발음을 듣고 알맞은 뜻을 골라보세요!"
        binding.tvQuizMeaning.textSize = 17f
        binding.tvQuizPronHint.visibility = View.GONE
        binding.layoutQuizMultipleChoice.visibility = View.VISIBLE
        binding.layoutQuizSpellingArea.visibility = View.GONE

        bindMultipleChoiceOptions(word, showEmojiOnOption = true)
        scheduleQuizChoiceCooldownVisual(waitMs)
        pendingAutoPlayRunnable?.let { binding.root.removeCallbacks(it) }
        pendingAutoPlayRunnable = Runnable {
            if (!isDestroyed && !isFinishing && binding.viewQuiz.visibility == View.VISIBLE) {
                ttsService.speakEnglish(word.word)
            }
        }
        binding.root.postDelayed(pendingAutoPlayRunnable!!, 200)
    }

    private fun setupReadingChoiceQuiz(word: WordItem, waitMs: Long) {
        binding.tvQuizModeBadge.text = "👀 1단계 퀴즈: 영단어 보고 뜻 고르기"
        binding.tvQuizEnglishPrompt.text = word.word
        binding.tvQuizEnglishPrompt.visibility = View.VISIBLE
        binding.tvQuizMeaning.text = "이 영어 단어의 알맞은 뜻은 무엇일까요?"
        binding.tvQuizMeaning.textSize = 16f
        binding.tvQuizPronHint.visibility = View.GONE
        binding.layoutQuizMultipleChoice.visibility = View.VISIBLE
        binding.layoutQuizSpellingArea.visibility = View.GONE

        bindMultipleChoiceOptions(word, showEmojiOnOption = false)
        scheduleQuizChoiceCooldownVisual(waitMs)
    }

    private fun bindMultipleChoiceOptions(word: WordItem, showEmojiOnOption: Boolean) {
        val options = SentencePuzzleHelper.buildMeaningOptions(word, WordRepository.words)
        val buttons = getQuizChoiceButtons()
        for (i in buttons.indices) {
            val btn = buttons[i]
            val opt = options.getOrNull(i)
            if (opt == null) {
                btn.visibility = View.GONE
                continue
            }
            btn.visibility = View.VISIBLE
            btn.isEnabled = true
            btn.alpha = 1.0f
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
            btn.setTextColor(Color.parseColor("#1E293B"))
            btn.text = if (showEmojiOnOption) "${opt.emoji}  ${opt.meaning}" else opt.meaning
            val targetId = "quiz_choice_$i"
            btn.setOnClickListener {
                handleMultipleChoiceClick(btn, targetId, opt, word)
            }
        }
    }

    private fun handleMultipleChoiceClick(
        clickedBtn: Button,
        targetId: String,
        chosen: WordItem,
        target: WordItem
    ) {
        val now = SystemClock.elapsedRealtime()
        when (val check = quizTapGuard.checkTap(targetId, now)) {
            is TapPaceGuard.TapCheckResult.IgnoredBounce -> return
            is TapPaceGuard.TapCheckResult.BlockedInitialGuard -> {
                binding.tvQuizFeedback.text = if (currentQuizType == AdaptiveQuizType.LISTENING_CHOICE) {
                    "🔊 먼저 원어민 발음을 끝까지 듣고 골라보세요!"
                } else {
                    "👀 단어와 보기를 잠깐 확인한 뒤 골라보세요!"
                }
                binding.tvQuizFeedback.setTextColor(Color.parseColor("#4F46E5"))
                return
            }
            is TapPaceGuard.TapCheckResult.BlockedCooldown -> {
                if (check.escalatedToSpam) {
                    AppLogger.logStudy(
                        "QUIZ_SPAM_TAP_DETECTED",
                        "4지선다 퀴즈 쿨다운 중 연타 감지 (연타누적: ${check.totalSpamCount}회)",
                        mapOf("word" to target.word, "rapidSpamTaps" to check.totalSpamCount)
                    )
                    ttsService.speakEnglish(target.word)
                    binding.tvQuizFeedback.text =
                        "✋ 잠깐! 막 누르지 말고 발음을 듣고 천천히 골라보세요! (2초 대기)"
                    binding.tvQuizFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                    scheduleQuizChoiceCooldownVisual(check.remainingMs)
                } else {
                    binding.tvQuizFeedback.text = "⏳ 잠깐만요! 발음을 듣고 천천히 골라보세요..."
                    binding.tvQuizFeedback.setTextColor(Color.parseColor("#B45309"))
                }
                return
            }
            is TapPaceGuard.TapCheckResult.Allowed -> Unit
        }

        if (chosen.id == target.id) {
            quizTapGuard.recordCorrectTap()
            clickedBtn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
            clickedBtn.setTextColor(Color.parseColor("#166534"))
            onQuizWordCompleted(target)
        } else {
            quizMistakeCount++
            quizWrongTapsCount++
            quizCombo = 0
            updateComboBadge()
            clickedBtn.isEnabled = false
            clickedBtn.alpha = 0.65f
            clickedBtn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FECACA"))
            clickedBtn.setTextColor(Color.parseColor("#991B1B"))

            val outcome = quizTapGuard.recordWrongTap(now)
            if (outcome.isSpam) {
                AppLogger.logStudy(
                    "QUIZ_SPAM_TAP_DETECTED",
                    "4지선다 퀴즈 빠른 연타 감지 (${outcome.intervalSinceLastMistakeMs}ms)",
                    mapOf("word" to target.word, "intervalMs" to outcome.intervalSinceLastMistakeMs, "rapidSpamTaps" to outcome.totalSpamCount)
                )
            }
            AppLogger.logStudy(
                "QUIZ_MISTAKE",
                "4지선다 퀴즈 오답: '${target.word}' -> 선택 '${chosen.meaning}' (오답누적: ${quizMistakeCount}회)",
                mapOf(
                    "word" to target.word,
                    "chosen" to chosen.meaning,
                    "mistakeCount" to quizMistakeCount,
                    "intervalMs" to outcome.intervalSinceLastMistakeMs
                )
            )

            if (quizMistakeCount >= 2) {
                handleQuizTwoMistakesScaffolding(target)
            } else {
                binding.tvQuizFeedback.text = if (outcome.isSpam) {
                    "✋ 막 누르지 말고 발음을 잘 듣고 다시 골라보세요! (2초 대기)"
                } else {
                    "💡 아쉬워요! 발음 듣기(🔊)나 그림 힌트를 눌러 다시 골라보세요!"
                }
                binding.tvQuizFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                ttsService.speakEnglish(target.word)
                scheduleQuizChoiceCooldownVisual(outcome.cooldownMs)
            }
        }
    }

    private fun setupPhonicsClozeQuiz(word: WordItem, waitMs: Long) {
        binding.tvQuizModeBadge.text = "🔤 2단계 퀴즈: 빈칸 파닉스 철자 채우기"
        binding.tvQuizEnglishPrompt.visibility = View.GONE
        binding.tvQuizMeaning.text = word.meaning
        binding.tvQuizMeaning.textSize = 26f
        setupQuizPronHint(word)

        binding.layoutQuizMultipleChoice.visibility = View.GONE
        binding.layoutQuizSpellingArea.visibility = View.VISIBLE
        binding.tvQuizGuide.text = "빈칸(_)에 들어갈 알파벳을 순서대로 터치하세요! (함정 글자 2개 조심!)"

        val cloze = SentencePuzzleHelper.buildPhonicsCloze(word.word)
        renderSpellingPuzzle(cloze.slots, cloze.missingLetters, cloze.scrambledChoices, word)
        scheduleQuizSpellingCooldownVisual(waitMs)
    }

    private fun setupFullSpellingQuiz(word: WordItem, waitMs: Long) {
        binding.tvQuizModeBadge.text = "🧩 3단계 마스터 퀴즈: 전체 철자 맞추기"
        binding.tvQuizEnglishPrompt.visibility = View.GONE
        binding.tvQuizMeaning.text = word.meaning
        binding.tvQuizMeaning.textSize = 26f
        setupQuizPronHint(word)

        binding.layoutQuizMultipleChoice.visibility = View.GONE
        binding.layoutQuizSpellingArea.visibility = View.VISIBLE
        binding.tvQuizGuide.text = "아래 알파벳 조각을 올바른 순서대로 터치하세요!"

        val (slots, interactiveLetters) = SentencePuzzleHelper.buildFullSpellingSlots(word.word)
        renderSpellingPuzzle(slots, interactiveLetters, interactiveLetters.shuffled(), word)
        scheduleQuizSpellingCooldownVisual(waitMs)
    }

    private fun setupQuizPronHint(word: WordItem) {
        binding.tvQuizPronHint.visibility = View.VISIBLE
        val progress = wordDbHelper.getWordProgress(word.id)
        val studyCount = progress?.studyCount ?: 0

        if (studyCount >= FADING_STUDY_THRESHOLD) {
            binding.tvQuizPronHint.text = "소리 힌트: [ 🙈 터치해서 열기 ]"
            binding.tvQuizPronHint.isClickable = true
            binding.tvQuizPronHint.setOnClickListener {
                quizUsedHint = true
                binding.tvQuizPronHint.text = "소리 힌트: [${word.pronunciation}] 💡"
                ttsService.speakEnglish(word.word)
            }
        } else {
            binding.tvQuizPronHint.text = "소리 힌트: [${word.pronunciation}]"
            binding.tvQuizPronHint.isClickable = false
            binding.tvQuizPronHint.setOnClickListener(null)
        }
    }

    private fun renderSpellingPuzzle(
        slots: List<SentencePuzzleHelper.SpellingSlot>,
        expectedLetters: List<Char>,
        scrambledChoices: List<Char>,
        word: WordItem
    ) {
        currentExpectedLetters = expectedLetters
        currentFilledLetterCount = 0

        binding.chipGroupAnswerSlots.removeAllViews()
        binding.chipGroupScrambledPieces.removeAllViews()

        val interactiveIdxList = mutableListOf<Int>()
        slots.forEachIndexed { idx, slot ->
            val slotChip = Chip(this).apply {
                textSize = 19f
                isClickable = false
                isCheckable = false
                when {
                    !slot.isInteractive && slot.displayChar == ' ' -> {
                        text = "␣"
                        chipBackgroundColor = ColorStateList.valueOf(Color.TRANSPARENT)
                        setTextColor(Color.parseColor("#94A3B8"))
                    }
                    !slot.isInteractive && slot.displayChar == '-' -> {
                        text = "-"
                        chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
                        setTextColor(Color.parseColor("#475569"))
                    }
                    slot.isPreFilled -> {
                        text = slot.displayChar.uppercase()
                        chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#E0E7FF"))
                        setTextColor(Color.parseColor("#3730A3"))
                    }
                    else -> {
                        text = "_"
                        chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
                        setTextColor(Color.parseColor("#334155"))
                        interactiveIdxList.add(idx)
                    }
                }
            }
            binding.chipGroupAnswerSlots.addView(slotChip)
        }
        interactiveSlotIndices = interactiveIdxList

        scrambledChoices.forEachIndexed { idx, char ->
            val targetId = "spell_piece_${idx}_$char"
            val pieceChip = Chip(this).apply {
                text = char.uppercase()
                textSize = 20f
                isClickable = true
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                setTextColor(Color.parseColor("#991B1B"))
                setOnClickListener {
                    handleSpellingPieceClick(this, targetId, char, word)
                }
            }
            binding.chipGroupScrambledPieces.addView(pieceChip)
        }
    }

    private fun handleSpellingPieceClick(
        clickedChip: Chip,
        targetId: String,
        char: Char,
        word: WordItem
    ) {
        if (currentFilledLetterCount >= currentExpectedLetters.size) return

        val now = SystemClock.elapsedRealtime()
        when (val check = quizTapGuard.checkTap(targetId, now)) {
            is TapPaceGuard.TapCheckResult.IgnoredBounce -> return
            is TapPaceGuard.TapCheckResult.BlockedInitialGuard -> {
                binding.tvQuizFeedback.text = "👀 단어 뜻과 소리를 잠깐 확인한 뒤 눌러보세요!"
                binding.tvQuizFeedback.setTextColor(Color.parseColor("#4F46E5"))
                return
            }
            is TapPaceGuard.TapCheckResult.BlockedCooldown -> {
                if (check.escalatedToSpam) {
                    AppLogger.logStudy(
                        "QUIZ_SPAM_TAP_DETECTED",
                        "퀴즈 쿨다운 중 연타 감지 (연타누적: ${check.totalSpamCount}회)",
                        mapOf("word" to word.word, "rapidSpamTaps" to check.totalSpamCount)
                    )
                    ttsService.speakEnglish(word.word)
                    if (check.shouldResetPuzzle) {
                        setupCurrentQuizUI(word, keepMistakeCount = true, isSpamReset = true)
                        binding.tvQuizFeedback.text =
                            "🔄 너무 빠르게 막 눌러서 글자가 다시 섞였어요! 소리를 듣고 천천히 맞춰봐요 🔊"
                        binding.tvQuizFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                        return
                    }
                    binding.tvQuizFeedback.text =
                        "✋ 잠깐! 막 누르지 말고 발음을 듣고 천천히 생각해 보세요! (2초 대기)"
                    binding.tvQuizFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                    scheduleQuizSpellingCooldownVisual(check.remainingMs)
                } else {
                    binding.tvQuizFeedback.text = "⏳ 잠깐만요! 소리를 듣고 천천히 골라보세요..."
                    binding.tvQuizFeedback.setTextColor(Color.parseColor("#B45309"))
                }
                return
            }
            is TapPaceGuard.TapCheckResult.Allowed -> Unit
        }

        val expectedChar = currentExpectedLetters[currentFilledLetterCount]
        if (char.lowercaseChar() == expectedChar) {
            quizTapGuard.recordCorrectTap()
            val slotViewIdx = interactiveSlotIndices[currentFilledLetterCount]
            val slotChip = binding.chipGroupAnswerSlots.getChildAt(slotViewIdx) as? Chip
            slotChip?.text = char.uppercase()
            slotChip?.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
            slotChip?.setTextColor(Color.parseColor("#166534"))

            clickedChip.isEnabled = false
            clickedChip.alpha = 1.0f
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
            clickedChip.setTextColor(Color.parseColor("#94A3B8"))
            clickedChip.chipStrokeWidth = 0f

            restoreWrongChipColors(binding.chipGroupScrambledPieces, "#FEE2E2", "#991B1B")

            currentFilledLetterCount++
            if (currentFilledLetterCount == currentExpectedLetters.size) {
                onQuizWordCompleted(word)
            }
        } else {
            quizMistakeCount++
            quizWrongTapsCount++
            quizCombo = 0
            updateComboBadge()

            val outcome = quizTapGuard.recordWrongTap(now)
            if (outcome.isSpam) {
                AppLogger.logStudy(
                    "QUIZ_SPAM_TAP_DETECTED",
                    "퀴즈 마구잡이 연타 감지 (${outcome.intervalSinceLastMistakeMs}ms 간격 무작위 탭, 연타누적: ${outcome.totalSpamCount}회)",
                    mapOf("word" to word.word, "intervalMs" to outcome.intervalSinceLastMistakeMs, "rapidSpamTaps" to outcome.totalSpamCount)
                )
            }

            AppLogger.logStudy(
                "QUIZ_MISTAKE",
                "퀴즈 철자 오답: 단어 '${word.word}', 입력 '$char' (간격 ${outcome.intervalSinceLastMistakeMs}ms, 오답누적: ${quizMistakeCount}회)",
                mapOf("word" to word.word, "wrongChar" to char.toString(), "mistakeCount" to quizMistakeCount, "intervalMs" to outcome.intervalSinceLastMistakeMs)
            )

            if (quizMistakeCount >= 2) {
                handleQuizTwoMistakesScaffolding(word)
            } else if (outcome.shouldResetPuzzle) {
                ttsService.speakEnglish(word.word)
                setupCurrentQuizUI(word, keepMistakeCount = true, isSpamReset = true)
                binding.tvQuizFeedback.text =
                    "🔄 너무 빠르게 막 눌러서 글자가 다시 섞였어요! 소리를 듣고 천천히 맞춰봐요 🔊"
                binding.tvQuizFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
            } else {
                // 1회 오답: 정답 글자 바로 공개(찍기 치트) 차단! 대신 짧은 쿨다운 + 원어민 발음으로 스스로 찾기 유도
                clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FCA5A5"))
                binding.tvQuizFeedback.text = if (outcome.isSpam) {
                    "✋ 막 누르지 말고 원어민 발음(🔊)을 듣고 알파벳을 찾아보세요! (2초 대기)"
                } else {
                    "💡 아쉬워요! 원어민 발음(🔊)과 소리 힌트를 보고 다시 찾아보세요!"
                }
                binding.tvQuizFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                ttsService.speakEnglish(word.word)
                scheduleQuizSpellingCooldownVisual(outcome.cooldownMs)
            }
        }
    }

    /**
     * 2회 오답 시 재확인 스캐폴딩 + 컨닝 루프 차단 (세션 큐 맨 뒤로 지연 재도전)
     * - 2.5초 최소 열람 카운트다운으로 팝업 0.1초 광클 닫기 차단
     * - 남은 다른 단어가 있으면 즉시 같은 문제를 다시 내지 않고 큐 맨 뒤로 이동시켜 실제 기억 인출 유도
     * - DB에 isCorrect = false 기록으로 10분 뒤 SRS 빠른 복습 자동 편성
     */
    private fun handleQuizTwoMistakesScaffolding(word: WordItem) {
        quizUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        quizUnlockRunnable = null

        if (word.id !in quizFailedWordIds) {
            quizFailedWordIds.add(word.id)
            quizWordRecordedFailure = true
            wordDbHelper.recordWordStudy(word.id, isCorrect = false)
        }

        val moveToBack = quizQueue.size > 1
        AppLogger.logStudy(
            "QUIZ_TWO_MISTAKES_PENALTY",
            "퀴즈 2회 오답으로 취약 단어 등록 및 ${if (moveToBack) "지연 재도전" else "즉시 재도전"}: '${word.word}'",
            mapOf("word" to word.word, "meaning" to word.meaning, "deferredToBack" to moveToBack)
        )
        ttsService.speakEnglish(word.word)

        val phonics = PhonicsHelper.getGuide(word.word)
        val detail = buildString {
            appendLine("${word.emoji}  ${word.word}")
            if (phonics.syllableDisplay != word.word) {
                appendLine("음절: ${phonics.syllableDisplay}")
            }
            appendLine("발음: [${word.pronunciation}]")
            appendLine("뜻: ${word.meaning}")
            appendLine()
            if (moveToBack) {
                append("눈과 귀로 꼭 기억해 두세요! 💪\n📌 다른 단어를 먼저 푼 뒤 마지막에 다시 도전해요!\n(10분 뒤 복습에도 자동 추가돼요)")
            } else {
                append("눈과 귀로 한 번 더 꼭 기억하고 다시 도전해요! 💪\n(이 단어는 10분 뒤에 한 번 더 복습해 드릴게요!)")
            }
        }

        val readyButtonText = if (moveToBack) "💪 기억했어요! 다음 단어로" else "💪 기억했어요! 다시 풀기"
        val dialog = AlertDialog.Builder(this)
            .setTitle("👀 잠깐! 단어 한 번만 다시 보고 갈게요")
            .setMessage(detail)
            .setNeutralButton("🔊 발음 한 번 더 듣기", null)
            .setPositiveButton(readyButtonText) { _, _ ->
                if (moveToBack && quizQueue.isNotEmpty()) {
                    val missed = quizQueue.removeAt(0)
                    quizQueue.add(missed)
                    quizDeferredWordIds.add(missed.id)
                    updateQuizUI()
                } else {
                    setupCurrentQuizUI(word, keepMistakeCount = false)
                }
            }
            .setCancelable(false)
            .create()

        var countdownRunnable: Runnable? = null
        dialog.setOnShowListener {
            val btnNeutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            btnNeutral?.setOnClickListener {
                ttsService.speakEnglish(word.word)
            }

            val btnPositive = dialog.getButton(AlertDialog.BUTTON_POSITIVE) ?: return@setOnShowListener
            btnPositive.isEnabled = false
            val unlockAt = SystemClock.elapsedRealtime() + TapPaceGuard.SCAFFOLDING_MIN_VIEW_MS
            val tick = object : Runnable {
                override fun run() {
                    if (isDestroyed || isFinishing || !dialog.isShowing) return
                    val rem = unlockAt - SystemClock.elapsedRealtime()
                    if (rem <= 0L) {
                        btnPositive.isEnabled = true
                        btnPositive.text = readyButtonText
                    } else {
                        val sec = ((rem + 999L) / 1000L).coerceAtLeast(1L)
                        btnPositive.text = "👀 잘 보고 기억해요 (${sec}초)"
                        binding.root.postDelayed(this, 250L)
                    }
                }
            }
            countdownRunnable = tick
            btnPositive.text = "👀 잘 보고 기억해요 (3초)"
            binding.root.postDelayed(tick, 250L)
        }
        dialog.setOnDismissListener {
            countdownRunnable?.let { binding.root.removeCallbacks(it) }
        }
        dialog.show()
    }

    private fun onQuizWordCompleted(word: WordItem) {
        quizUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        quizUnlockRunnable = null

        val spamCount = quizTapGuard.rapidSpamCount
        val isCleanFirstTry = (quizMistakeCount == 0 && word.id !in quizFailedWordIds && spamCount == 0)
        val earnedBonusCoins = if (isCleanFirstTry && !quizUsedHint) RewardConfig.COMBO_BONUS_COINS else 0

        if (isCleanFirstTry) {
            quizCombo++
        } else {
            quizCombo = 0
        }
        updateComboBadge()

        quizScore += 10
        binding.tvQuizScore.text = "⭐ 획득 점수: ${quizScore}점"
        binding.tvQuizFeedback.text = "🎉 정답! '${word.word}' (+10점)"
        binding.tvQuizFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))
        ttsService.speakEnglish(word.word)

        val durationSec = String.format(
            Locale.US,
            "%.1f",
            (SystemClock.elapsedRealtime() - quizQuestionStartTime) / 1000.0
        ).toDouble()

        AppLogger.logStudy(
            "QUIZ_CORRECT",
            "퀴즈 단어 맞춤: ${word.word} (+10점, ${durationSec}초 소요, 오답 ${quizWrongTapsCount}회, 연타 ${spamCount}회)",
            mapOf(
                "word" to word.word,
                "quizType" to currentQuizType.name,
                "currentScore" to quizScore,
                "durationSec" to durationSec,
                "wrongTaps" to quizWrongTapsCount,
                "rapidSpamTaps" to spamCount,
                "isThoughtful" to (spamCount == 0 && quizWrongTapsCount <= 1)
            )
        )

        // 이번 세션에서 2회 오답(isCorrect=false)으로 이미 강등되지 않았을 때만 정답 단계 상승
        if (word.id !in quizFailedWordIds) {
            wordDbHelper.recordWordStudy(word.id, isCorrect = true)
        }

        // 항상 최신 SharedPreferences 상태를 불러온 뒤 보상 적립 (자정/차단 서비스 경합 방지)
        rewardState = rewardManager.loadState()
        val rewardResult = rewardManager.addWordReward(
            state = rewardState,
            wordId = word.id,
            bonusAccuracyCoins = earnedBonusCoins
        )
        updateHeaderUI()

        AppLogger.logStudy(
            "REWARD_EARNED",
            "단어 보상 지급: ${rewardResult.message}",
            mapOf(
                "earnedMinutes" to if (rewardResult.type == com.reward.wordgame.service.RewardType.MINUTES) rewardResult.amount else 0,
                "totalMinutes" to rewardState.todayEarnedMinutes,
                "word" to word.word,
                "potionApplied" to rewardResult.potionApplied,
                "remainingPotionWords" to rewardResult.remainingPotionWords
            )
        )

        if (quizQueue.isNotEmpty()) {
            quizQueue.removeAt(0)
        }
        quizCompletedCount++

        val comboTitle = when {
            rewardResult.potionApplied && quizCombo >= 2 -> "🧪 2배 포션 정답! (🔥 ${quizCombo}연속 콤보!)"
            rewardResult.potionApplied -> "🧪 2배 포션 정답! (+${rewardResult.amount}분)"
            quizCombo >= 2 -> "⭐ 퀴즈 정답! (🔥 ${quizCombo}연속 콤보!)"
            else -> "⭐ 퀴즈 정답! (+10점)"
        }
        AlertDialog.Builder(this)
            .setTitle(comboTitle)
            .setMessage("${rewardResult.message}\n\n정답: ${word.word} (${word.meaning})")
            .setPositiveButton("다음으로 ▶") { _, _ ->
                if (quizQueue.isNotEmpty()) {
                    updateQuizUI()
                } else {
                    promptStartSentenceBonusQuiz()
                }
            }
            .setCancelable(false)
            .show()
    }

    // =========================================================
    // 4. 최종 보너스 문장 챌린지 (문장 빈칸 채우기 OR 치트키 없는 어순 퍼즐)
    // =========================================================

    private fun promptStartSentenceBonusQuiz() {
        AlertDialog.Builder(this)
            .setTitle("🏆 ${sessionWords.size}개 단어 퀴즈 올클리어!")
            .setMessage("이제 마지막 관문!\n방금 배운 단어로 '보너스 문장 챌린지'에 도전해볼까요?\n성공하면 +30점 보너스와 게임 시간이 추가돼요! 🌟")
            .setPositiveButton("👑 보너스 도전하기!") { _, _ ->
                startSentenceQuizSession()
            }
            .setNegativeButton("홈으로 완료하기") { _, _ ->
                onQuizSessionFinished()
            }
            .setCancelable(false)
            .show()
    }

    private fun startSentenceQuizSession() {
        binding.viewHome.visibility = View.GONE
        binding.viewStudy.visibility = View.GONE
        binding.viewQuiz.visibility = View.GONE
        binding.viewSentenceQuiz.visibility = View.VISIBLE

        val bonusWord = sessionWords.randomOrNull() ?: WordRepository.words.first()
        sentenceBonusWord = bonusWord
        bonusSentenceStartTime = SystemClock.elapsedRealtime()
        bonusSentenceWrongTaps = 0

        binding.tvSentenceEmoji.text = bonusWord.emoji
        binding.tvSentenceEmoji.visibility = View.GONE
        binding.btnSentenceEmojiHint.visibility = View.VISIBLE
        binding.btnSentenceEmojiHint.setOnClickListener {
            binding.tvSentenceEmoji.visibility = View.VISIBLE
            binding.btnSentenceEmojiHint.visibility = View.GONE
        }
        binding.tvSentenceKorean.text = bonusWord.exampleKo
        binding.tvSentenceFeedback.text = ""
        binding.tvSentenceQuizScore.text = "⭐ +30점 보너스"

        // 문장 빈칸 채우기 생성 가능하면 50% 확률(또는 우선)로 실전 독해형 문장 빈칸 채우기 출제!
        val blankQuiz = SentencePuzzleHelper.createSentenceBlankQuiz(bonusWord, WordRepository.words)
        if (blankQuiz != null && (System.currentTimeMillis() % 2L == 0L)) {
            setupBonusSentenceBlankQuiz(bonusWord, blankQuiz)
        } else {
            setupBonusSentenceOrderPuzzle(bonusWord)
        }
    }

    private fun getBonusBlankButtons(): List<Button> = listOf(
        binding.btnBlankChoice1,
        binding.btnBlankChoice2,
        binding.btnBlankChoice3,
        binding.btnBlankChoice4
    )

    private fun scheduleBonusBlankCooldownVisual(durationMs: Long) {
        bonusSentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        val buttons = getBonusBlankButtons()
        setChoiceButtonsDimmed(buttons, dimmed = true)
        val runnable = Runnable {
            if (isDestroyed || isFinishing) return@Runnable
            setChoiceButtonsDimmed(buttons, dimmed = false)
        }
        bonusSentenceUnlockRunnable = runnable
        binding.root.postDelayed(runnable, durationMs.coerceAtLeast(100L))
    }

    private fun scheduleBonusOrderCooldownVisual(durationMs: Long) {
        bonusSentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        setChipGroupDimmed(binding.chipGroupSentencePieces, dimmed = true)
        val runnable = Runnable {
            if (isDestroyed || isFinishing) return@Runnable
            setChipGroupDimmed(binding.chipGroupSentencePieces, dimmed = false)
            restoreWrongChipColors(binding.chipGroupSentencePieces, "#DDD6FE", "#5B21B6")
        }
        bonusSentenceUnlockRunnable = runnable
        binding.root.postDelayed(runnable, durationMs.coerceAtLeast(100L))
    }

    private fun setupBonusSentenceBlankQuiz(
        word: WordItem,
        blankQuiz: SentencePuzzleHelper.SentenceBlankQuiz,
        isSpamReset: Boolean = false
    ) {
        bonusSentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        binding.tvBonusModeTitle.text = "💬 보너스: 문장 빈칸 채우기!"
        binding.layoutSentenceBlankArea.visibility = View.VISIBLE
        binding.layoutSentenceOrderArea.visibility = View.GONE
        binding.tvSentenceBlankPrompt.text = blankQuiz.maskedSentence

        val now = SystemClock.elapsedRealtime()
        val waitMs = if (isSpamReset) {
            bonusSentenceGuard.resetAfterSpamReset(now, TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS)
            binding.tvSentenceFeedback.text =
                "🔄 막 누르지 말고 문장 뜻을 읽은 뒤 다시 골라보세요! (2초 대기)"
            binding.tvSentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
            TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS
        } else {
            bonusSentenceGuard.reset(now, TapPaceGuard.INITIAL_READING_GUARD_MS, preserveStats = false)
            binding.tvSentenceFeedback.text = "👀 문장 뜻과 빈칸을 읽고 알맞은 단어를 골라보세요!"
            binding.tvSentenceFeedback.setTextColor(Color.parseColor("#4F46E5"))
            TapPaceGuard.INITIAL_READING_GUARD_MS
        }

        val options = blankQuiz.options.shuffled()
        val buttons = getBonusBlankButtons()
        for (i in buttons.indices) {
            val btn = buttons[i]
            val opt = options.getOrNull(i)
            if (opt == null) {
                btn.visibility = View.GONE
                continue
            }
            btn.visibility = View.VISIBLE
            btn.isEnabled = true
            btn.alpha = 1.0f
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EDE9FE"))
            btn.setTextColor(Color.parseColor("#4C1D95"))
            btn.text = opt
            val targetId = "bonus_blank_$i"
            btn.setOnClickListener {
                val tapNow = SystemClock.elapsedRealtime()
                when (val check = bonusSentenceGuard.checkTap(targetId, tapNow)) {
                    is TapPaceGuard.TapCheckResult.IgnoredBounce -> return@setOnClickListener
                    is TapPaceGuard.TapCheckResult.BlockedInitialGuard -> {
                        binding.tvSentenceFeedback.text = "👀 먼저 문장 뜻을 읽고 골라보세요!"
                        binding.tvSentenceFeedback.setTextColor(Color.parseColor("#4F46E5"))
                        return@setOnClickListener
                    }
                    is TapPaceGuard.TapCheckResult.BlockedCooldown -> {
                        if (check.escalatedToSpam) {
                            AppLogger.logStudy(
                                "BONUS_SENTENCE_SPAM_TAP_DETECTED",
                                "보너스 문장 빈칸 쿨다운 중 연타 감지 (연타누적: ${check.totalSpamCount}회)",
                                mapOf("word" to word.word, "rapidSpamTaps" to check.totalSpamCount)
                            )
                            ttsService.speakEnglish(word.exampleEn)
                            if (check.shouldResetPuzzle) {
                                setupBonusSentenceBlankQuiz(word, blankQuiz, isSpamReset = true)
                                return@setOnClickListener
                            }
                            binding.tvSentenceFeedback.text =
                                "✋ 잠깐! 막 누르지 말고 문장을 읽고 천천히 골라보세요! (2초 대기)"
                            binding.tvSentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                            scheduleBonusBlankCooldownVisual(check.remainingMs)
                        }
                        return@setOnClickListener
                    }
                    is TapPaceGuard.TapCheckResult.Allowed -> Unit
                }

                if (opt.equals(blankQuiz.correctWord, ignoreCase = true)) {
                    bonusSentenceGuard.recordCorrectTap()
                    btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
                    btn.setTextColor(Color.parseColor("#166534"))
                    binding.tvSentenceBlankPrompt.text = word.exampleEn
                    onSentencePuzzleCompleted()
                } else {
                    bonusSentenceWrongTaps++
                    btn.isEnabled = false
                    btn.alpha = 0.65f
                    btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FECACA"))
                    btn.setTextColor(Color.parseColor("#991B1B"))
                    val outcome = bonusSentenceGuard.recordWrongTap(tapNow)
                    if (outcome.isSpam) {
                        AppLogger.logStudy(
                            "BONUS_SENTENCE_SPAM_TAP_DETECTED",
                            "보너스 문장 빈칸 빠른 연타 감지 (${outcome.intervalSinceLastMistakeMs}ms)",
                            mapOf("word" to word.word, "intervalMs" to outcome.intervalSinceLastMistakeMs, "rapidSpamTaps" to outcome.totalSpamCount)
                        )
                    }
                    AppLogger.logStudy(
                        "BONUS_SENTENCE_MISTAKE",
                        "보너스 문장 빈칸 오답: '$opt' (정답: '${blankQuiz.correctWord}')",
                        mapOf("selected" to opt, "expected" to blankQuiz.correctWord, "intervalMs" to outcome.intervalSinceLastMistakeMs)
                    )
                    ttsService.speakEnglish(word.exampleEn)
                    if (outcome.shouldResetPuzzle) {
                        setupBonusSentenceBlankQuiz(word, blankQuiz, isSpamReset = true)
                    } else {
                        binding.tvSentenceFeedback.text = if (outcome.isSpam) {
                            "✋ 막 누르지 말고 문장 뜻을 생각하며 골라보세요! (2초 대기)"
                        } else {
                            "앗! 문장 뜻과 어울리는 단어를 다시 골라보세요! 💡"
                        }
                        binding.tvSentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                        scheduleBonusBlankCooldownVisual(outcome.cooldownMs)
                    }
                }
            }
        }
        scheduleBonusBlankCooldownVisual(waitMs)
    }

    private fun setupBonusSentenceOrderPuzzle(
        word: WordItem,
        preserveStats: Boolean = false,
        isSpamReset: Boolean = false
    ) {
        bonusSentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        binding.tvBonusModeTitle.text = "👑 보너스: 문장 어순 퍼즐!"
        binding.layoutSentenceBlankArea.visibility = View.GONE
        binding.layoutSentenceOrderArea.visibility = View.VISIBLE

        val now = SystemClock.elapsedRealtime()
        val waitMs = when {
            isSpamReset -> {
                bonusSentenceGuard.resetAfterSpamReset(now, TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS)
                binding.tvSentenceFeedback.text =
                    "🔄 너무 빠르게 막 눌러서 보너스 퍼즐이 다시 섞였어요! 소리를 듣고 천천히 맞춰봐요 🔊"
                binding.tvSentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                TapPaceGuard.SPAM_CALMDOWN_COOLDOWN_MS
            }
            preserveStats -> {
                bonusSentenceGuard.reset(now, TapPaceGuard.INITIAL_SENTENCE_GUARD_MS, preserveStats = true)
                binding.tvSentenceFeedback.text = "🔊 문장 소리를 듣고 알맞은 순서대로 골라보세요!"
                binding.tvSentenceFeedback.setTextColor(Color.parseColor("#5B21B6"))
                TapPaceGuard.INITIAL_SENTENCE_GUARD_MS
            }
            else -> {
                bonusSentenceGuard.reset(now, TapPaceGuard.INITIAL_SENTENCE_GUARD_MS, preserveStats = false)
                binding.tvSentenceFeedback.text = "🔊 문장 소리를 듣고 알맞은 순서대로 골라보세요!"
                binding.tvSentenceFeedback.setTextColor(Color.parseColor("#5B21B6"))
                TapPaceGuard.INITIAL_SENTENCE_GUARD_MS
            }
        }

        sentenceSelectedTokens.clear()
        binding.chipGroupSentenceSlots.removeAllViews()
        binding.chipGroupSentencePieces.removeAllViews()

        val puzzle = SentencePuzzleHelper.createSentencePuzzle(word.exampleEn)
        bonusSentenceData = puzzle
        val tokens = puzzle.expectedTokens

        for (i in tokens.indices) {
            val slotChip = Chip(this).apply {
                text = " [  ?  ] "
                textSize = 16f
                isClickable = false
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#EDE9FE"))
                setTextColor(Color.parseColor("#7C3AED"))
            }
            binding.chipGroupSentenceSlots.addView(slotChip)
        }

        val shuffledTokens = tokens.indices.shuffled()
        for ((pos, idx) in shuffledTokens.withIndex()) {
            val pieceText = tokens[idx]
            val targetId = "bonus_piece_${pos}_${idx}"
            val pieceChip = Chip(this).apply {
                text = pieceText
                textSize = 16f
                isClickable = true
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#DDD6FE"))
                setTextColor(Color.parseColor("#5B21B6"))
                setOnClickListener {
                    handleBonusSentencePieceClick(this, targetId, pieceText)
                }
            }
            binding.chipGroupSentencePieces.addView(pieceChip)
        }

        ttsService.speakEnglish(word.exampleEn)
        scheduleBonusOrderCooldownVisual(waitMs)
    }

    private fun handleBonusSentencePieceClick(clickedChip: Chip, targetId: String, token: String) {
        val puzzle = bonusSentenceData ?: return
        val expectedTokens = puzzle.expectedTokens
        val nextPos = sentenceSelectedTokens.size
        if (nextPos >= expectedTokens.size) return

        val bonusWord = sentenceBonusWord
        val now = SystemClock.elapsedRealtime()
        when (val check = bonusSentenceGuard.checkTap(targetId, now)) {
            is TapPaceGuard.TapCheckResult.IgnoredBounce -> return
            is TapPaceGuard.TapCheckResult.BlockedInitialGuard -> {
                binding.tvSentenceFeedback.text = "🔊 먼저 문장 소리를 듣고 골라보세요!"
                binding.tvSentenceFeedback.setTextColor(Color.parseColor("#5B21B6"))
                return
            }
            is TapPaceGuard.TapCheckResult.BlockedCooldown -> {
                if (check.escalatedToSpam) {
                    AppLogger.logStudy(
                        "BONUS_SENTENCE_SPAM_TAP_DETECTED",
                        "보너스 문장 퍼즐 쿨다운 중 연타 감지 (연타누적: ${check.totalSpamCount}회)",
                        mapOf("word" to (bonusWord?.word ?: ""), "rapidSpamTaps" to check.totalSpamCount)
                    )
                    bonusWord?.let { ttsService.speakEnglish(it.exampleEn) }
                    if (check.shouldResetPuzzle && bonusWord != null) {
                        setupBonusSentenceOrderPuzzle(bonusWord, preserveStats = true, isSpamReset = true)
                        return
                    }
                    binding.tvSentenceFeedback.text =
                        "✋ 잠깐! 막 누르지 말고 문장 소리를 듣고 천천히 골라보세요! (2초 대기)"
                    binding.tvSentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                    scheduleBonusOrderCooldownVisual(check.remainingMs)
                } else {
                    binding.tvSentenceFeedback.text = "⏳ 잠깐만요! 소리를 듣고 천천히 골라보세요..."
                    binding.tvSentenceFeedback.setTextColor(Color.parseColor("#B45309"))
                }
                return
            }
            is TapPaceGuard.TapCheckResult.Allowed -> Unit
        }

        val expectedToken = expectedTokens[nextPos]
        if (token == expectedToken) {
            bonusSentenceGuard.recordCorrectTap()
            sentenceSelectedTokens.add(token)
            val slotChip = binding.chipGroupSentenceSlots.getChildAt(nextPos) as? Chip
            slotChip?.text = token
            slotChip?.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
            slotChip?.setTextColor(Color.parseColor("#166534"))

            clickedChip.isEnabled = false
            clickedChip.alpha = 1.0f
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
            clickedChip.setTextColor(Color.parseColor("#94A3B8"))

            resetSentencePieceHints(binding.chipGroupSentencePieces, "#DDD6FE", "#5B21B6")
            ttsService.speakEnglish(token)

            if (sentenceSelectedTokens.size == expectedTokens.size) {
                onSentencePuzzleCompleted()
            }
        } else {
            bonusSentenceWrongTaps++
            val outcome = bonusSentenceGuard.recordWrongTap(now)
            if (outcome.isSpam) {
                AppLogger.logStudy(
                    "BONUS_SENTENCE_SPAM_TAP_DETECTED",
                    "보너스 문장 퍼즐 빠른 연타 감지 (${outcome.intervalSinceLastMistakeMs}ms, 연타누적: ${outcome.totalSpamCount}회)",
                    mapOf("word" to (bonusWord?.word ?: ""), "intervalMs" to outcome.intervalSinceLastMistakeMs, "rapidSpamTaps" to outcome.totalSpamCount)
                )
            }
            AppLogger.logStudy(
                "BONUS_SENTENCE_MISTAKE",
                "보너스 문장 퍼즐 오답 클릭: '$token' (예상: '$expectedToken', 간격 ${outcome.intervalSinceLastMistakeMs}ms)",
                mapOf("selectedToken" to token, "expectedToken" to expectedToken, "intervalMs" to outcome.intervalSinceLastMistakeMs)
            )
            bonusWord?.let { ttsService.speakEnglish(it.exampleEn) }
            if (outcome.shouldResetPuzzle && bonusWord != null) {
                setupBonusSentenceOrderPuzzle(bonusWord, preserveStats = true, isSpamReset = true)
                return
            }
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FECACA"))
            binding.tvSentenceFeedback.text = if (outcome.isSpam) {
                "✋ 막 누르지 말고 문장 소리를 듣고 천천히 골라보세요! (2초 대기)"
            } else {
                "앗! 이번 순서에 들어갈 말이 아니에요. 문장 소리(🔊)를 듣고 다시 생각해보세요! 💡"
            }
            binding.tvSentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
            scheduleBonusOrderCooldownVisual(outcome.cooldownMs)
        }
    }

    private fun onSentencePuzzleCompleted() {
        bonusSentenceUnlockRunnable?.let { binding.root.removeCallbacks(it) }
        bonusSentenceUnlockRunnable = null

        val bonus = 30
        quizScore += bonus
        binding.tvSentenceFeedback.text = "🎉 대단해요! 완벽한 문장을 완성했어요! (+${bonus}점)"
        binding.tvSentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))

        sentenceBonusWord?.let { ttsService.speakEnglish(it.exampleEn) }

        val durationSec = if (bonusSentenceStartTime > 0L) {
            String.format(Locale.US, "%.1f", (SystemClock.elapsedRealtime() - bonusSentenceStartTime) / 1000.0).toDouble()
        } else {
            0.0
        }
        val spamCount = bonusSentenceGuard.rapidSpamCount

        AppLogger.logStudy(
            "BONUS_SENTENCE_COMPLETED",
            "보너스 문장 챌린지 완성 (+${bonus}점, ${durationSec}초 소요, 오답 ${bonusSentenceWrongTaps}회, 연타 ${spamCount}회)",
            mapOf(
                "word" to (sentenceBonusWord?.word ?: ""),
                "sentence" to (sentenceBonusWord?.exampleEn ?: ""),
                "durationSec" to durationSec,
                "wrongTaps" to bonusSentenceWrongTaps,
                "rapidSpamTaps" to spamCount
            )
        )

        rewardState = rewardManager.loadState()
        val rewardResult = rewardManager.addSentenceBonusReward(rewardState)
        updateHeaderUI()

        AppLogger.logStudy(
            "REWARD_EARNED",
            "보너스 문장 보상 지급: ${rewardResult.message}",
            mapOf(
                "earnedMinutes" to if (rewardResult.type == com.reward.wordgame.service.RewardType.MINUTES) rewardResult.amount else 0,
                "totalMinutes" to rewardState.todayEarnedMinutes
            )
        )

        AlertDialog.Builder(this)
            .setTitle("👑 문장 마스터 보너스 성공!")
            .setMessage("${rewardResult.message}\n\n완성 문장:\n\"${sentenceBonusWord?.exampleEn}\"\n(${sentenceBonusWord?.exampleKo})")
            .setPositiveButton("최종 결과 보기") { _, _ ->
                onQuizSessionFinished()
            }
            .setCancelable(false)
            .show()
    }

    private fun onQuizSessionFinished() {
        rewardState = rewardManager.loadState()
        AppLogger.logStudy(
            "SESSION_COMPLETE",
            "오늘의 ${sessionWords.size}단어 세션 전 과정 완료 (총점: ${quizScore}점)",
            mapOf(
                "finalScore" to quizScore,
                "earnedMinutes" to rewardState.todayEarnedMinutes,
                "streak" to rewardState.consecutiveDays
            )
        )

        AlertDialog.Builder(this)
            .setTitle("🏆 ${sessionWords.size}단어 챌린지 완전 정복!")
            .setMessage("총 획득 점수: ${quizScore}점!\n오늘 게임 시간도 넉넉하게 충전되었어요!\n참 잘했어요 👍")
            .setPositiveButton("🚀 다음 5단어 이어서 도전!") { _, _ ->
                startStudySession(preferredCategory = currentThemeFilter)
            }
            .setNegativeButton("홈으로 돌아가기") { _, _ ->
                showHomeView()
            }
            .setCancelable(false)
            .show()
    }

    // =========================================================
    // 5. 상단 상태바 & STT 음성 인식 (오류 시 가짜 100점 버그 완전 제거!)
    // =========================================================

    private fun updateHeaderUI() {
        val earned = rewardState.todayEarnedMinutes
        val cap = rewardState.todayCapMinutes
        binding.tvGameTime.text = if (earned > cap) {
            "${earned}분 (보너스 포함 · 상한 ${cap}분)"
        } else {
            "${earned}분 / ${cap}분"
        }
        binding.tvStreak.text = "🔥 ${rewardState.consecutiveDays}일 연속"
        binding.tvCoins.text = "🪙 ${rewardState.totalCoins}"

        binding.capProgressBar.max = cap.coerceAtLeast(1)
        binding.capProgressBar.progress = earned.coerceAtMost(cap)

        val remPotion = rewardState.doubleTimeRemainingWords
        val doubledPerWord = RewardConfig.getMinutesPerWord() * RewardConfig.DOUBLE_TIME_MULTIPLIER
        if (remPotion > 0) {
            binding.tvActivePotionBanner.visibility = View.VISIBLE
            if (earned >= cap) {
                binding.tvActivePotionBanner.text =
                    "⏸️ 2배 포션 대기 중 (남은 ${remPotion}단어 · 내일 자동 이어짐)"
                binding.tvActivePotionBanner.setBackgroundColor(Color.parseColor("#475569"))
                binding.tvActivePotionBanner.setTextColor(Color.parseColor("#F1F5F9"))
                binding.tvQuizPotionBadge.visibility = View.GONE
            } else {
                binding.tvActivePotionBanner.text =
                    "🧪 2배 시간 포션 발동 중! (남은 ${remPotion}단어 · 단어당 +${doubledPerWord}분)"
                binding.tvActivePotionBanner.setBackgroundColor(Color.parseColor("#7C3AED"))
                binding.tvActivePotionBanner.setTextColor(Color.WHITE)
                binding.tvQuizPotionBadge.text =
                    "🧪 2배 포션 발동 중! 남은 ${remPotion}단어 (정답 시 +${doubledPerWord}분)"
                binding.tvQuizPotionBadge.visibility = View.VISIBLE
            }
        } else {
            binding.tvActivePotionBanner.visibility = View.GONE
            binding.tvQuizPotionBadge.visibility = View.GONE
        }

        val unusedCoupons = rewardState.activeCoupons.count { !it.isUsed }
        val ownedPotions = rewardState.totalOwnedPotions()
        binding.btnOpenRewardShop.text = when {
            remPotion > 0 && earned < cap ->
                "🛍️ 코인 상점 · 포션 (🧪 2배 ${remPotion}단어)"
            ownedPotions > 0 || unusedCoupons > 0 -> {
                val badges = mutableListOf<String>()
                if (ownedPotions > 0) badges.add("🧪 ${ownedPotions}개")
                if (unusedCoupons > 0) badges.add("🎟️ ${unusedCoupons}장")
                "🛍️ 코인 상점 · 포션 (${badges.joinToString(" · ")})"
            }
            else ->
                "🛍️ 코인 상점 · 포션 & 쿠폰함 (${rewardState.totalCoins}코인)"
        }
    }

    private fun setupSpeechRecognizer() {
        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        binding.tvFeedback.text = "듣고 있어요... 자신 있게 말씀하세요! 🎙️"
                        binding.btnRecordMic.text = "🛑 듣는 중..."
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        binding.btnRecordMic.text = "🎤 마이크 누르고 따라 말하기"
                    }
                    override fun onError(error: Int) {
                        binding.btnRecordMic.text = "🎤 마이크 누르고 따라 말하기"
                        val word = getCurrentStudyWord().word
                        val errorGuide = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                                "👂 목소리가 잘 안 들렸어요! 다시 말하거나 아래 '따라 읽었어요!'를 눌러보세요."
                            SpeechRecognizer.ERROR_NETWORK,
                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                "🌐 음성 인식 연결이 불안정해요. 원어민 발음을 듣고 '따라 읽었어요!'로 진행해 보세요."
                            SpeechRecognizer.ERROR_AUDIO ->
                                "🎤 마이크 소리를 가져오지 못했어요. 다시 시도하거나 '따라 읽었어요!'를 눌러주세요."
                            else ->
                                "🎤 음성 인식이 잠시 안 되었어요. 다시 도전하거나 '따라 읽었어요!'를 눌러주세요."
                        }
                        AppLogger.logSystem(
                            LogLevel.WARN,
                            "STT_ERROR",
                            "STT 음성 인식 실패 (에러 코드: $error)",
                            mapOf("word" to word, "errorCode" to error)
                        )
                        // ⭐ 절대 정답 단어로 100점 가짜 평가하지 않음!
                        binding.tvFeedback.text = errorGuide
                        binding.tvFeedback.setTextColor(Color.parseColor("#B45309"))
                        unlockConfirmReadAloudImmediately()
                    }
                    override fun onResults(results: Bundle?) {
                        binding.btnRecordMic.text = "🎤 마이크 누르고 따라 말하기"
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: emptyList()
                        evaluateSpokenCandidates(matches)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        }
    }

    private fun checkPermissionAndStartListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                PERMISSION_RECORD_AUDIO
            )
        } else {
            startListening()
        }
    }

    private fun unlockConfirmReadAloudImmediately() {
        wordCardCountdownRunnable?.let { binding.root.removeCallbacks(it) }
        wordCardCountdownRunnable = null
        binding.btnConfirmReadAloud.isEnabled = true
        binding.btnConfirmReadAloud.alpha = 1.0f
        binding.btnConfirmReadAloud.text = "🗣️ 큰 소리로 따라 읽었어요!"
    }

    private fun startListening() {
        if (speechRecognizer == null) {
            binding.tvFeedback.text = "이 기기에서는 음성 인식을 사용할 수 없어요. 원어민 발음을 듣고 '따라 읽었어요!'를 눌러주세요."
            unlockConfirmReadAloudImmediately()
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toString())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "단어를 읽어주세요")
        }
        speechRecognizer?.startListening(intent)
    }

    private fun evaluateSpokenCandidates(candidates: List<String>) {
        val target = getCurrentStudyWord().word
        val eval = PronunciationEvaluator.evaluateCandidates(target, candidates)
        val spokenDisplay = eval.matchedSpoken.ifBlank { candidates.firstOrNull().orEmpty() }

        AppLogger.logStudy(
            "PRONUNCIATION_EVAL",
            "발음 평가: [${eval.score}점] '$spokenDisplay' (목표: '$target') - ${if (eval.isSuccess) "성공" else "재도전"}",
            mapOf(
                "word" to target,
                "spoken" to spokenDisplay,
                "score" to eval.score,
                "isSuccess" to eval.isSuccess,
                "feedback" to eval.feedback
            )
        )

        if (eval.isSuccess) {
            markCurrentWordPracticed("${eval.feedbackEmoji} [${eval.score}점] ${eval.feedback}", isSuccessColor = true)
            ttsService.speakKorean("아주 훌륭해요!")
        } else {
            binding.tvFeedback.text = "${eval.feedbackEmoji} [${eval.score}점] ${eval.feedback}"
            binding.tvFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
        }
    }

    // =========================================================
    // 6. 📚 나의 단어 도감 & 테마 선택 다이얼로그
    // =========================================================

    private fun showWordDexDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_word_dex, null)
        val tvDexOverallTitle = dialogView.findViewById<TextView>(R.id.tvDexOverallTitle)
        val dexOverallProgress = dialogView.findViewById<ProgressBar>(R.id.dexOverallProgress)
        val btnReviewWeakWords = dialogView.findViewById<Button>(R.id.btnReviewWeakWords)
        val dexCategoryContainer = dialogView.findViewById<LinearLayout>(R.id.dexCategoryContainer)

        val overall = wordDbHelper.getOverallMasteryStats(WordRepository.words)
        val categoryStats = wordDbHelper.getCategoryMasteryStats(WordRepository.words)

        tvDexOverallTitle.text =
            "👑 마스터 ${overall.masteredWords}개 · 🌱 배운 단어 ${overall.learnedWords} / ${overall.totalWords}단어"
        dexOverallProgress.max = overall.totalWords.coerceAtLeast(1)
        dexOverallProgress.progress = overall.learnedWords

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setNeutralButton("🔄 자동 추천 모드로") { _, _ ->
                currentThemeFilter = null
                showHomeView()
            }
            .setPositiveButton("닫기", null)
            .create()

        val weakWords = wordDbHelper.getWeakWords(WordRepository.words, limit = SESSION_WORD_COUNT)
        btnReviewWeakWords.text = "🩹 틀렸던 취약 단어 집중 복습하기 (${overall.weakWords}개)"
        btnReviewWeakWords.isEnabled = weakWords.isNotEmpty()
        btnReviewWeakWords.backgroundTintList = ColorStateList.valueOf(
            Color.parseColor(if (weakWords.isNotEmpty()) "#E11D48" else "#CBD5E1")
        )
        btnReviewWeakWords.setOnClickListener {
            dialog.dismiss()
            startStudySession(preferredCategory = null, customWords = weakWords)
        }

        val density = resources.displayMetrics.density
        dexCategoryContainer.removeAllViews()
        for (stat in categoryStats) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.WHITE)
                val padH = (12 * density).toInt()
                val padV = (10 * density).toInt()
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvTitle = TextView(this).apply {
                text = "${stat.emoji} ${stat.category}  ${stat.badgeLabel}"
                setTextColor(Color.parseColor("#1E293B"))
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }

            val tvSub = TextView(this).apply {
                text = "배움 ${stat.learnedCount}/${stat.totalCount} · 마스터 ${stat.masteredCount}" +
                    if (stat.weakCount > 0) " · 취약 ${stat.weakCount}" else ""
                setTextColor(Color.parseColor("#64748B"))
                textSize = 11f
            }

            infoCol.addView(tvTitle)
            infoCol.addView(tvSub)

            val btnPlayTheme = Button(this).apply {
                text = "도전 ▶"
                textSize = 12f
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#4F46E5"))
                setOnClickListener {
                    dialog.dismiss()
                    startStudySession(preferredCategory = stat.category)
                }
            }

            row.addView(infoCol)
            row.addView(btnPlayTheme)
            dexCategoryContainer.addView(row)
        }

        dialog.show()
    }

    // =========================================================
    // 7. 보상 안내 / 코인 교환소 / 진단 보고서 / 보호자 보안 설정
    // =========================================================

    private fun showRewardInfoDialog() {
        rewardState = rewardManager.loadState()
        val canExchange = RewardConfig.canExchangeMoreToday(rewardState.todayCoinExchangeCount)
        val exchangeStatus = if (canExchange) {
            "다음 교환: ${RewardConfig.getNextCoinExchangeCost(rewardState.todayCoinExchangeCount)}코인"
        } else {
            "오늘 ${RewardConfig.MAX_DAILY_COIN_EXCHANGES}회 교환 완료"
        }
        AlertDialog.Builder(this)
            .setTitle("🛡️ 보상 방어 기제 및 룰")
            .setMessage(
                "• 자정 소멸 룰: 오늘 공부해서 번 시간은 밤 12시가 지나면 사라집니다.\n\n" +
                "• 적립 기준: 평일 단어 1개당 +${RewardConfig.WEEKDAY_MINUTES_PER_WORD}분, 주말 단어 1개당 +${RewardConfig.WEEKEND_MINUTES_PER_WORD}분!\n\n" +
                "• 힌트 없이 한 번에 정답: 정확도 보너스 코인 +${RewardConfig.COMBO_BONUS_COINS}개!\n\n" +
                "• 1일 최대 상한(Cap): 평일 최대 90분, 주말 180분 (현재 ${rewardState.todayEarnedMinutes}분 / ${rewardState.todayCapMinutes}분)\n\n" +
                "• 상한 초과분: 시간 대신 코인(+${RewardConfig.COINS_PER_EXCESS_WORD}개)으로 전환됩니다.\n\n" +
                "• 🧪 2배 시간 적립 포션: 미니(${PotionType.MINI_DOUBLE_TIME.charges}단어 · ${PotionType.MINI_DOUBLE_TIME.costCoins}코인) / 슈퍼(${PotionType.SUPER_DOUBLE_TIME.charges}단어 · ${PotionType.SUPER_DOUBLE_TIME.costCoins}코인)를 코인으로 사서 보관함에 두고 마시면 단어당 게임 시간이 2배 적립! (일일 상한 유지 · 남은 횟수는 다음 날 유지)\n\n" +
                "• 코인 교환(2배 누진 · 하루 3회): +${RewardConfig.COIN_EXCHANGE_BONUS_MINUTES}분 교환 시 1회 100코인 → 2회 200코인 → 3회 400코인 (최대 +30분, $exchangeStatus, 자정 초기화)\n\n" +
                "• 연속 학습(Streak): 3일 연속 10분 쿠폰, 7일·14일·21일… 매 7일마다 20분 쿠폰 지급!"
            )
            .setNeutralButton("🛍️ 코인 상점 열기") { _, _ -> showRewardShopDialog() }
            .setPositiveButton("확인", null)
            .show()
    }

    private fun showRewardShopDialog() {
        rewardState = rewardManager.loadState()
        updateHeaderUI()

        val dialogView = layoutInflater.inflate(R.layout.dialog_reward_shop, null)
        val tvShopCoins = dialogView.findViewById<TextView>(R.id.tvShopCoins)
        val tvShopGameTime = dialogView.findViewById<TextView>(R.id.tvShopGameTime)
        val tvShopActivePotionBanner = dialogView.findViewById<TextView>(R.id.tvShopActivePotionBanner)
        val tvPotionSectionTitle = dialogView.findViewById<TextView>(R.id.tvPotionSectionTitle)
        val potionListContainer = dialogView.findViewById<LinearLayout>(R.id.potionListContainer)
        val tvPotionHint = dialogView.findViewById<TextView>(R.id.tvPotionHint)
        val tvExchangeStepInfo = dialogView.findViewById<TextView>(R.id.tvExchangeStepInfo)
        val btnExchangeBonusTime = dialogView.findViewById<Button>(R.id.btnExchangeBonusTime)
        val tvExchangeHint = dialogView.findViewById<TextView>(R.id.tvExchangeHint)
        val tvCouponSectionTitle = dialogView.findViewById<TextView>(R.id.tvCouponSectionTitle)
        val couponListContainer = dialogView.findViewById<LinearLayout>(R.id.couponListContainer)
        val tvEmptyCoupons = dialogView.findViewById<TextView>(R.id.tvEmptyCoupons)

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("닫기", null)
            .create()

        fun refreshShopUI() {
            rewardState = rewardManager.loadState()
            updateHeaderUI()

            tvShopCoins.text = "🪙 ${rewardState.totalCoins}코인"
            tvShopGameTime.text = "🎮 ${rewardState.todayEarnedMinutes}분 / ${rewardState.todayCapMinutes}분"

            val isCapReached = rewardState.todayEarnedMinutes >= rewardState.todayCapMinutes
            val perWordMin = RewardConfig.getMinutesPerWord()
            val doubledPerWord = perWordMin * RewardConfig.DOUBLE_TIME_MULTIPLIER
            val activeRem = rewardState.doubleTimeRemainingWords

            if (activeRem > 0) {
                tvShopActivePotionBanner.visibility = View.VISIBLE
                if (isCapReached) {
                    tvShopActivePotionBanner.text =
                        "⏸️ 2배 포션 대기 중 (남은 ${activeRem}단어 · 내일 공부 시 자동 이어짐)"
                    tvShopActivePotionBanner.setBackgroundColor(Color.parseColor("#475569"))
                } else {
                    tvShopActivePotionBanner.text =
                        "🧪 2배 시간 포션 발동 중! (남은 ${activeRem}단어 · 단어당 +${doubledPerWord}분)"
                    tvShopActivePotionBanner.setBackgroundColor(Color.parseColor("#6D28D9"))
                }
            } else {
                tvShopActivePotionBanner.visibility = View.GONE
            }

            // 1. 2배 시간 적립 포션 상점 & 보관함 렌더링
            val totalOwned = rewardState.totalOwnedPotions()
            tvPotionSectionTitle.text = "🧪 2배 시간 적립 포션 (보유 ${totalOwned}개)"
            potionListContainer.removeAllViews()

            val density = resources.displayMetrics.density
            for (potion in PotionType.entries) {
                val owned = rewardState.getPotionCount(potion)
                val canAfford = rewardState.totalCoins >= potion.costCoins
                val canUseNow = owned > 0 && !isCapReached

                val itemCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.parseColor(if (owned > 0) "#F5F3FF" else "#F8FAFC"))
                    val pad = (12 * density).toInt()
                    setPadding(pad, pad, pad, pad)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (10 * density).toInt()
                    }
                }

                val topRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }

                val tvName = TextView(this).apply {
                    text = "${potion.emoji} ${potion.displayName}"
                    setTextColor(Color.parseColor("#1E1B4B"))
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val tvOwnedBadge = TextView(this).apply {
                    text = "보유 ${owned}개"
                    textSize = 12f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor(if (owned > 0) "#6D28D9" else "#64748B"))
                    setBackgroundColor(Color.parseColor(if (owned > 0) "#EDE9FE" else "#E2E8F0"))
                    val ph = (8 * density).toInt()
                    val pv = (3 * density).toInt()
                    setPadding(ph, pv, ph, pv)
                }

                topRow.addView(tvName)
                topRow.addView(tvOwnedBadge)

                val tvDesc = TextView(this).apply {
                    text = "${potion.badgeText} · 단어당 +${perWordMin}분 → +${doubledPerWord}분"
                    setTextColor(Color.parseColor("#475569"))
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = (4 * density).toInt()
                    }
                }

                val btnRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = (8 * density).toInt()
                    }
                }

                val btnBuy = Button(this).apply {
                    text = "🪙 ${potion.costCoins} 구매"
                    textSize = 13f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor(if (canAfford) "#FFFFFF" else "#64748B"))
                    isEnabled = canAfford
                    backgroundTintList = ColorStateList.valueOf(
                        Color.parseColor(if (canAfford) "#7C3AED" else "#E2E8F0")
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = (6 * density).toInt()
                    }
                    setOnClickListener {
                        rewardState = rewardManager.loadState()
                        if (rewardState.totalCoins < potion.costCoins) {
                            Toast.makeText(
                                this@MainActivity,
                                "코인이 부족해요! (${potion.costCoins}코인 필요)",
                                Toast.LENGTH_SHORT
                            ).show()
                            refreshShopUI()
                            return@setOnClickListener
                        }
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("${potion.emoji} ${potion.displayName} 구매")
                            .setMessage(
                                "${potion.costCoins}코인으로 ${potion.displayName}(${potion.charges}단어 2배)을 구매할까요?\n\n" +
                                "• 구매 후 남은 코인: ${rewardState.totalCoins - potion.costCoins}코인\n" +
                                "• 보관함에 안전하게 저장되며, 원할 때 마실 수 있어요!"
                            )
                            .setPositiveButton("구매하기") { _, _ ->
                                rewardState = rewardManager.loadState()
                                val res = rewardManager.buyPotion(rewardState, potion)
                                if (res.success) {
                                    AppLogger.logStudy(
                                        "POTION_PURCHASED",
                                        res.message,
                                        mapOf(
                                            "potionId" to potion.id,
                                            "costCoins" to res.spentCoins,
                                            "ownedCount" to res.ownedCount,
                                            "remainingCoins" to rewardState.totalCoins
                                        )
                                    )
                                }
                                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_SHORT).show()
                                refreshShopUI()
                            }
                            .setNegativeButton("취소", null)
                            .show()
                    }
                }

                val btnUse = Button(this).apply {
                    text = when {
                        owned <= 0 -> "보유 없음"
                        isCapReached -> "🌙 상한 도달"
                        else -> "🧪 마시기 (${owned})"
                    }
                    textSize = 13f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor(if (canUseNow) "#FFFFFF" else "#64748B"))
                    isEnabled = owned > 0
                    backgroundTintList = ColorStateList.valueOf(
                        Color.parseColor(if (canUseNow) "#059669" else "#E2E8F0")
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        rewardState = rewardManager.loadState()
                        val latestOwned = rewardState.getPotionCount(potion)
                        if (latestOwned <= 0) {
                            refreshShopUI()
                            return@setOnClickListener
                        }
                        if (rewardState.todayEarnedMinutes >= rewardState.todayCapMinutes) {
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("🌙 오늘 게임 시간 상한 도달!")
                                .setMessage(
                                    "오늘 게임 시간 상한(${rewardState.todayCapMinutes}분)을 이미 모두 채웠어요!\n\n" +
                                    "지금 마시면 오늘 2배 시간 효과를 쓸 수 없으니, 내일 공부를 시작할 때 마셔보세요! 🧪"
                                )
                                .setPositiveButton("알겠어요", null)
                                .show()
                            refreshShopUI()
                            return@setOnClickListener
                        }

                        val curActive = rewardState.doubleTimeRemainingWords
                        val nextActive = curActive + potion.charges
                        val remainingCapMin = (rewardState.todayCapMinutes - rewardState.todayEarnedMinutes).coerceAtLeast(0)
                        val potentialMin = potion.charges * doubledPerWord

                        val msg = buildString {
                            appendLine("${potion.emoji} ${potion.displayName}을 지금 마실까요?")
                            appendLine()
                            appendLine("• 단어 퀴즈 정답 시 게임 시간 +${perWordMin}분 → +${doubledPerWord}분 (2배!)")
                            if (curActive > 0) {
                                appendLine("• 현재 남은 ${curActive}단어에 +${potion.charges}단어가 더해져 총 ${nextActive}단어 적용!")
                            } else {
                                appendLine("• 다음 ${potion.charges}단어 동안 2배로 적립돼요!")
                            }
                            if (remainingCapMin < potentialMin) {
                                appendLine("• 오늘 남은 상한(${remainingCapMin}분)을 다 채우고 남은 횟수는 내일 이어서 쓸 수 있어요!")
                            }
                        }

                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("${potion.emoji} 포션 마시기")
                            .setMessage(msg.trim())
                            .setPositiveButton("마시기 🧪") { _, _ ->
                                rewardState = rewardManager.loadState()
                                val res = rewardManager.usePotion(rewardState, potion)
                                if (res.success) {
                                    AppLogger.logStudy(
                                        "POTION_USED",
                                        res.message,
                                        mapOf(
                                            "potionId" to potion.id,
                                            "addedCharges" to potion.charges,
                                            "totalRemainingWords" to res.activeRemainingWords
                                        )
                                    )
                                    ttsService.speakKorean(
                                        "2배 시간 포션 발동! 다음 ${res.activeRemainingWords}단어 동안 게임 시간이 2배로 적립돼요!"
                                    )
                                }
                                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                                refreshShopUI()
                            }
                            .setNegativeButton("취소", null)
                            .show()
                    }
                }

                btnRow.addView(btnBuy)
                btnRow.addView(btnUse)

                itemCard.addView(topRow)
                itemCard.addView(tvDesc)
                itemCard.addView(btnRow)
                potionListContainer.addView(itemCard)
            }

            if (isCapReached && totalOwned > 0) {
                tvPotionHint.text =
                    "🌙 오늘 상한(${rewardState.todayCapMinutes}분)을 이미 채워 포션 사용이 잠시 잠겨 있어요. 내일 공부할 때 마시면 2배로 적립돼요!"
                tvPotionHint.setTextColor(Color.parseColor("#B45309"))
                tvPotionHint.visibility = View.VISIBLE
            } else if (totalOwned == 0 && rewardState.totalCoins < PotionType.MINI_DOUBLE_TIME.costCoins) {
                val shortage = PotionType.MINI_DOUBLE_TIME.costCoins - rewardState.totalCoins
                tvPotionHint.text =
                    "💡 미니 포션까지 ${shortage}코인 남았어요! 힌트 없이 정답(+${RewardConfig.COMBO_BONUS_COINS}🪙)으로 모아보세요!"
                tvPotionHint.setTextColor(Color.parseColor("#64748B"))
                tvPotionHint.visibility = View.VISIBLE
            } else {
                tvPotionHint.visibility = View.GONE
            }

            // 2. 추가 게임 시간 누진 교환 카드 갱신

            val canMore = RewardConfig.canExchangeMoreToday(rewardState.todayCoinExchangeCount)
            val bonusMin = RewardConfig.COIN_EXCHANGE_BONUS_MINUTES

            if (!canMore) {
                tvExchangeStepInfo.text = "오늘 교환 완료 (${rewardState.todayCoinExchangeCount} / ${RewardConfig.MAX_DAILY_COIN_EXCHANGES}회)"
                btnExchangeBonusTime.text = "✅ 오늘 최대 교환(3회 · +30분) 완료"
                btnExchangeBonusTime.isEnabled = false
                btnExchangeBonusTime.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#CBD5E1"))
                tvExchangeHint.text = "내일 자정(00:00)이 지나면 100코인부터 다시 교환할 수 있어요!"
                tvExchangeHint.visibility = View.VISIBLE
            } else {
                val nextOrder = rewardState.todayCoinExchangeCount + 1
                val currentCost = RewardConfig.getNextCoinExchangeCost(rewardState.todayCoinExchangeCount)
                tvExchangeStepInfo.text = "오늘 ${nextOrder}/${RewardConfig.MAX_DAILY_COIN_EXCHANGES}번째 교환: ${currentCost}코인 → 게임 시간 +${bonusMin}분"
                btnExchangeBonusTime.text = "🪙 ${currentCost}코인 → +${bonusMin}분 교환"

                val canAfford = rewardState.totalCoins >= currentCost
                btnExchangeBonusTime.isEnabled = canAfford
                btnExchangeBonusTime.backgroundTintList = ColorStateList.valueOf(
                    Color.parseColor(if (canAfford) "#D97706" else "#CBD5E1")
                )

                if (canAfford) {
                    tvExchangeHint.visibility = View.GONE
                } else {
                    val shortage = currentCost - rewardState.totalCoins
                    tvExchangeHint.text = "코인이 ${shortage}개 더 필요해요! (정확도 콤보 또는 상한 달성 후 적립)"
                    tvExchangeHint.visibility = View.VISIBLE
                }
            }

            val unusedCoupons = rewardState.activeCoupons.filter { !it.isUsed }
            tvCouponSectionTitle.text = "🎟️ 보유 쿠폰함 (${unusedCoupons.size}장)"
            couponListContainer.removeAllViews()

            if (unusedCoupons.isEmpty()) {
                tvEmptyCoupons.visibility = View.VISIBLE
                couponListContainer.visibility = View.GONE
            } else {
                tvEmptyCoupons.visibility = View.GONE
                couponListContainer.visibility = View.VISIBLE

                for (coupon in unusedCoupons) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setBackgroundColor(Color.parseColor("#ECFDF5"))
                        val padH = (12 * density).toInt()
                        val padV = (10 * density).toInt()
                        setPadding(padH, padV, padH, padV)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = (8 * density).toInt()
                        }
                    }

                    val infoCol = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }

                    val tvName = TextView(this).apply {
                        text = coupon.name
                        setTextColor(Color.parseColor("#065F46"))
                        textSize = 13f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    }

                    val tvDate = TextView(this).apply {
                        text = "발급일: ${coupon.obtainedDate} · 게임 시간 +${coupon.minutes}분"
                        setTextColor(Color.parseColor("#047857"))
                        textSize = 11f
                    }

                    infoCol.addView(tvName)
                    infoCol.addView(tvDate)

                    val btnUse = Button(this).apply {
                        text = "사용하기"
                        textSize = 12f
                        setTextColor(Color.WHITE)
                        backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
                        setOnClickListener {
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("🎟️ 보너스 쿠폰 사용")
                                .setMessage("${coupon.name}\n\n지금 바로 사용해 게임 시간 +${coupon.minutes}분을 충전할까요?")
                                .setPositiveButton("사용하기") { _, _ ->
                                    rewardState = rewardManager.loadState()
                                    if (rewardManager.useCoupon(rewardState, coupon.id)) {
                                        AppLogger.logStudy(
                                            "COUPON_USED",
                                            "보너스 쿠폰 사용: ${coupon.name} (+${coupon.minutes}분)",
                                            mapOf("couponId" to coupon.id, "minutes" to coupon.minutes)
                                        )
                                        ttsService.speakKorean("보너스 쿠폰으로 게임 시간 ${coupon.minutes}분이 충전되었어요!")
                                        Toast.makeText(
                                            this@MainActivity,
                                            "🎟️ 쿠폰 사용 완료! 게임 시간 +${coupon.minutes}분 충전!",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        refreshShopUI()
                                    }
                                }
                                .setNegativeButton("취소", null)
                                .show()
                        }
                    }

                    row.addView(infoCol)
                    row.addView(btnUse)
                    couponListContainer.addView(row)
                }
            }
        }

        btnExchangeBonusTime.setOnClickListener {
            rewardState = rewardManager.loadState()
            if (!RewardConfig.canExchangeMoreToday(rewardState.todayCoinExchangeCount)) {
                Toast.makeText(this, "오늘 최대 교환 횟수(${RewardConfig.MAX_DAILY_COIN_EXCHANGES}회)를 모두 사용했어요!", Toast.LENGTH_SHORT).show()
                refreshShopUI()
                return@setOnClickListener
            }
            val currentCost = RewardConfig.getNextCoinExchangeCost(rewardState.todayCoinExchangeCount)
            val willHitLimit = !RewardConfig.canExchangeMoreToday(rewardState.todayCoinExchangeCount + 1)
            val nextInfo = if (willHitLimit) {
                "• 이번 교환이 오늘 마지막(${RewardConfig.MAX_DAILY_COIN_EXCHANGES}/${RewardConfig.MAX_DAILY_COIN_EXCHANGES}회) 교환입니다."
            } else {
                "• 다음 교환 비용: ${RewardConfig.getNextCoinExchangeCost(rewardState.todayCoinExchangeCount + 1)}코인 (2배 누진)"
            }
            val bonusMin = RewardConfig.COIN_EXCHANGE_BONUS_MINUTES

            if (rewardState.totalCoins < currentCost) {
                Toast.makeText(this, "코인이 부족해요! (${currentCost}코인 필요)", Toast.LENGTH_SHORT).show()
                refreshShopUI()
                return@setOnClickListener
            }

            AlertDialog.Builder(this)
                .setTitle("🪙 추가 게임 시간 교환")
                .setMessage(
                    "${currentCost}코인을 사용해 게임 시간 +${bonusMin}분을 충전할까요?\n\n" +
                    "• 교환 후 남은 코인: ${rewardState.totalCoins - currentCost}코인\n" +
                    nextInfo
                )
                .setPositiveButton("교환하기") { _, _ ->
                    rewardState = rewardManager.loadState()
                    val result = rewardManager.exchangeCoinsForBonusTime(rewardState)
                    if (result.success) {
                        AppLogger.logStudy(
                            "COIN_EXCHANGE",
                            result.message,
                            mapOf(
                                "spentCoins" to result.spentCoins,
                                "addedMinutes" to result.addedMinutes,
                                "exchangeCountToday" to result.exchangeCountToday,
                                "nextCost" to result.nextCost
                            )
                        )
                        ttsService.speakKorean("게임 시간 ${result.addedMinutes}분이 충전되었어요!")
                        Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                    }
                    refreshShopUI()
                }
                .setNegativeButton("취소", null)
                .show()
        }

        refreshShopUI()
        dialog.show()
    }

    private fun showStudyReportDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_study_report, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("닫기", null)
            .create()

        var selectedDays = AppLogger.getRetentionDays()

        val btnToggle3 = dialogView.findViewById<Button>(R.id.btnToggle3Days)
        val btnToggle7 = dialogView.findViewById<Button>(R.id.btnToggle7Days)
        val tvSummarySessions = dialogView.findViewById<TextView>(R.id.tvSummarySessions)
        val tvSummaryWords = dialogView.findViewById<TextView>(R.id.tvSummaryWords)
        val tvSummaryQuiz = dialogView.findViewById<TextView>(R.id.tvSummaryQuiz)
        val tvSummaryPron = dialogView.findViewById<TextView>(R.id.tvSummaryPron)
        val tvSummaryRewards = dialogView.findViewById<TextView>(R.id.tvSummaryRewards)
        val tvSummarySolveTime = dialogView.findViewById<TextView>(R.id.tvSummarySolveTime)
        val tvSummaryAttitude = dialogView.findViewById<TextView>(R.id.tvSummaryAttitude)
        val tvSummaryDaily = dialogView.findViewById<TextView>(R.id.tvSummaryDaily)

        val tvDiagDifficultWords = dialogView.findViewById<TextView>(R.id.tvDiagDifficultWords)
        val tvDiagHardPronWords = dialogView.findViewById<TextView>(R.id.tvDiagHardPronWords)
        val tvDiagAbandonments = dialogView.findViewById<TextView>(R.id.tvDiagAbandonments)
        val tvDiagErrors = dialogView.findViewById<TextView>(R.id.tvDiagErrors)
        val btnCopyReport = dialogView.findViewById<Button>(R.id.btnCopyReport)
        val tvRetentionInfo = dialogView.findViewById<TextView>(R.id.tvRetentionInfo)

        fun updateReportUI(days: Int) {
            selectedDays = days
            if (days == 3) {
                btnToggle3.setBackgroundColor(Color.parseColor("#4F46E5"))
                btnToggle3.setTextColor(Color.WHITE)
                btnToggle7.setBackgroundColor(Color.TRANSPARENT)
                btnToggle7.setTextColor(Color.parseColor("#4F46E5"))
            } else {
                btnToggle7.setBackgroundColor(Color.parseColor("#4F46E5"))
                btnToggle7.setTextColor(Color.WHITE)
                btnToggle3.setBackgroundColor(Color.TRANSPARENT)
                btnToggle3.setTextColor(Color.parseColor("#4F46E5"))
            }

            val summary = AppLogger.getStudySummary(days)
            val diag = AppLogger.getImprovementDiagnosis(days)

            tvSummarySessions.text = "• 학습 세션: 시작 ${summary.totalSessionsStarted}회 / 완료 ${summary.totalSessionsCompleted}회"
            tvSummaryWords.text = "• 학습 단어: 총 ${summary.totalWordsStudied}단어"
            tvSummaryQuiz.text = "• 퀴즈 정답률: ${summary.quizAccuracyPercent}% (정답 ${summary.quizCorrectCount}회 / 오답 ${summary.quizMistakeCount}회)"
            tvSummaryPron.text = "• 발음 평가 평균 점수: ${summary.avgPronunciationScore}점 (총 ${summary.pronunciationAttempts}회 발화)"
            tvSummaryRewards.text =
                "• 획득한 보상 시간: 총 +${summary.totalRewardMinutesEarned}분 (예문 ${summary.sentencePuzzlesCompleted}회 / 보너스 ${summary.bonusSentencesCompleted}회)"
            tvSummarySolveTime.text = "• ⏱️ 평균 풀이 시간: 퀴즈 ${summary.avgQuizSolveTimeSec}초 / 예문 ${summary.avgSentenceSolveTimeSec}초"
            tvSummaryAttitude.text = "• 👆 학습 태도: ${summary.attitudeDiagnosis} (연타 감지 ${summary.rapidSpamTapCount}회)"
            tvSummaryAttitude.setTextColor(
                Color.parseColor(
                    when {
                        summary.attitudeDiagnosis.startsWith("⚠️") -> "#DC2626"
                        summary.attitudeDiagnosis.startsWith("🙂") -> "#B45309"
                        summary.attitudeDiagnosis.startsWith("🌟") -> "#059669"
                        else -> "#334155"
                    }
                )
            )

            if (summary.dailyStudyCounts.isEmpty()) {
                tvSummaryDaily.text = "• 최근 일자별 학습 기록: 없음"
            } else {
                val dailyStr = summary.dailyStudyCounts.entries
                    .sortedByDescending { it.key }
                    .joinToString("\n") { (date, started) ->
                        val completed = summary.dailyCompletedCounts[date] ?: 0
                        "   - $date: 시작 ${started}회 / 완료 ${completed}회"
                    }
                tvSummaryDaily.text = "• 일자별 공부 기록:\n$dailyStr"
            }

            tvDiagDifficultWords.text = if (diag.difficultWords.isEmpty()) {
                "   (오답 기록 없음 - 훌륭함! 👍)"
            } else {
                diag.difficultWords.mapIndexed { idx, pair ->
                    "   ${idx + 1}. ${pair.first} (${pair.second}회 오답)"
                }.joinToString("\n")
            }

            tvDiagHardPronWords.text = if (diag.hardPronunciationWords.isEmpty()) {
                "   (발음 실패 기록 없음)"
            } else {
                diag.hardPronunciationWords.mapIndexed { idx, pair ->
                    "   ${idx + 1}. ${pair.first} (${pair.second}회 실패)"
                }.joinToString("\n")
            }

            tvDiagAbandonments.text = if (diag.abandonmentPoints.isEmpty()) {
                "   (중도 이탈 없음 - 끝까지 잘 완료함 ✨)"
            } else {
                diag.abandonmentPoints.entries.joinToString("\n") { (step, count) ->
                    "   - $step : ${count}회 이탈"
                }
            }

            tvDiagErrors.text = "• 음성인식(STT) 오류: ${diag.sttErrorCount}건 | 시스템 오류: ${diag.systemErrorCount}건"
            tvRetentionInfo.text = "💡 메모리 및 용량 보호를 위해 오래된 로그는 ${days}일 후 자동 삭제됩니다."
        }

        btnToggle3.setOnClickListener {
            AppLogger.setRetentionDays(3)
            updateReportUI(3)
        }
        btnToggle7.setOnClickListener {
            AppLogger.setRetentionDays(7)
            updateReportUI(7)
        }
        btnCopyReport.setOnClickListener {
            val reportText = AppLogger.exportReportAsText(selectedDays)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("WordRewardReport", reportText))
            Toast.makeText(this, "📋 리포트 내용이 클립보드에 복사되었습니다!", Toast.LENGTH_SHORT).show()
        }

        updateReportUI(selectedDays)
        dialog.show()
    }

    private fun promptParentPinForSecuritySettings() {
        val pinManager = ParentPinManager(this)
        val lockoutSec = pinManager.getLockoutRemainingSeconds()
        if (lockoutSec > 0) {
            Toast.makeText(this, "⏳ 비밀번호 5회 오류로 ${lockoutSec}초 후 다시 시도할 수 있어요.", Toast.LENGTH_LONG).show()
            return
        }

        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "보호자 6자리 PIN 입력"
            textAlignment = EditText.TEXT_ALIGNMENT_CENTER
        }

        AlertDialog.Builder(this)
            .setTitle("🔑 보호자 보안 설정 인증")
            .setMessage("앱 삭제 방지 및 보안 설정을 열려면 보호자 6자리 PIN을 입력하세요.")
            .setView(input)
            .setPositiveButton("확인") { _, _ ->
                if (pinManager.verifyPin(input.text.toString())) {
                    showSecurityGuardDialog()
                } else {
                    AppLogger.logBlocker("SECURITY_SETTINGS_PIN_FAIL", "보안 설정 진입 PIN 불일치")
                    val remLock = pinManager.getLockoutRemainingSeconds()
                    val msg = if (remLock > 0) "🔒 5회 오류로 ${remLock}초간 잠깁니다." else "❌ 비밀번호가 올바르지 않습니다."
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showChangeParentPinDialog() {
        val pinManager = ParentPinManager(this)
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "새 6자리 숫자 PIN 입력"
            textAlignment = EditText.TEXT_ALIGNMENT_CENTER
        }

        AlertDialog.Builder(this)
            .setTitle("🔐 보호자 PIN 번호 변경")
            .setMessage("새로 사용할 6자리 숫자 비밀번호를 입력하세요.")
            .setView(input)
            .setPositiveButton("변경하기") { _, _ ->
                val newPin = input.text.toString().trim()
                if (pinManager.updatePin(newPin)) {
                    AppLogger.logBlocker("PARENT_PIN_UPDATED", "보호자 PIN 번호 변경 완료")
                    Toast.makeText(this, "✅ 보호자 PIN이 변경되었습니다.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "❌ 정확히 6자리 숫자로 입력해 주세요.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showSecurityGuardDialog() {
        val adminActive = SecurityGuardManager.isDeviceAdminActive(this)
        val accessibilityActive = SecurityGuardManager.isAccessibilityGuardEnabled(this)
        val usageActive = SecurityGuardManager.isUsageStatsGranted(this)
        val overlayActive = SecurityGuardManager.isOverlayGranted(this)
        val deviceOwnerActive = SecurityGuardManager.isDeviceOwner(this)
        val bypassActive = SecurityGuardManager.isParentBypassActive(this)
        val bypassRemSec = SecurityGuardManager.getParentBypassRemainingSeconds(this)

        val statusSummary = buildString {
            appendLine("현재 앱 삭제 방지 보호 상태:")
            appendLine("• 1단계 기기 관리자 (삭제 버튼 차단): ${if (adminActive) "✅ 활성" else "❌ 미설정"}")
            appendLine("• 2단계 접근성 감시 (설정/시간조작/해제 차단): ${if (accessibilityActive) "✅ 활성" else "❌ 미설정"}")
            appendLine("• 사용 정보 접근 권한: ${if (usageActive) "✅ 허용" else "❌ 미허용"}")
            appendLine("• 다른 앱 위에 표시 권한: ${if (overlayActive) "✅ 허용" else "❌ 미허용"}")
            appendLine("• 3단계 OS 최강 잠금 (Device Owner): ${if (deviceOwnerActive) "✅ 적용됨" else "⚪ 미적용 (선택)"}")
            if (bypassActive) {
                appendLine()
                appendLine("🔓 보호자 설정 모드 활성 중 (남은 시간: ${bypassRemSec}초)")
            }
        }

        val actions = mutableListOf<Pair<String, () -> Unit>>()

        if (!adminActive) {
            actions.add("1️⃣ 기기 관리자 활성화 (앱 삭제 버튼 차단)" to {
                SecurityGuardManager.enableParentBypass(this)
                safeStartActivity(SecurityGuardManager.createActivateDeviceAdminIntent(this))
            })
        } else {
            actions.add("🔓 기기 관리자 해제 (보호자용 앱 삭제 준비)" to {
                SecurityGuardManager.enableParentBypass(this)
                SecurityGuardManager.deactivateDeviceAdmin(this)
                updateSecurityButtonState()
                Toast.makeText(this, "기기 관리자가 해제되었습니다. 이제 앱 삭제가 가능합니다.", Toast.LENGTH_LONG).show()
            })
        }

        actions.add(
            (if (accessibilityActive) "2️⃣ 접근성 감시 설정 열기 (현재 활성 ✅)" else "2️⃣ 접근성 삭제·시간조작 차단 켜기 (강력 추천)") to {
                SecurityGuardManager.enableParentBypass(this)
                Toast.makeText(
                    this,
                    "설치된 앱 > '단어먹고 게임타임 삭제 방지 보호 서비스'를 켜주세요!",
                    Toast.LENGTH_LONG
                ).show()
                safeStartActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        )

        if (!usageActive) {
            actions.add("⚙️ 사용 정보 접근 권한 허용하기" to {
                SecurityGuardManager.enableParentBypass(this)
                safeStartActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            })
        }

        if (!overlayActive) {
            actions.add("⚙️ 다른 앱 위에 표시 권한 허용하기" to {
                SecurityGuardManager.enableParentBypass(this)
                safeStartActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            })
        }

        actions.add("🔐 보호자 6자리 PIN 번호 변경하기" to {
            showChangeParentPinDialog()
        })

        if (bypassActive) {
            actions.add("🔒 보호자 설정 모드 즉시 종료 (차단 재개)" to {
                SecurityGuardManager.disableParentBypass(this)
                updateSecurityButtonState()
                Toast.makeText(this, "🔒 삭제/설정 변조 차단이 즉시 재개되었습니다.", Toast.LENGTH_SHORT).show()
            })
        } else {
            actions.add("🔓 보호자 설정 모드 켜기 (3분간 차단 일시 해제)" to {
                SecurityGuardManager.enableParentBypass(this)
                updateSecurityButtonState()
                Toast.makeText(this, "🔓 3분간 보호자 설정 모드가 활성화되었습니다.", Toast.LENGTH_LONG).show()
            })
        }

        actions.add("📋 최강 잠금(Device Owner) ADB 명령어 복사" to {
            val cmd = SecurityGuardManager.getDeviceOwnerAdbCommand(packageName)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("DeviceOwnerADB", cmd))
            Toast.makeText(this, "📋 ADB 명령어가 복사되었습니다:\n$cmd", Toast.LENGTH_LONG).show()
        })

        val itemLabels = actions.map { it.first }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("🛡️ 앱 삭제 방지 보안 설정")
            .setItems(itemLabels) { _, which ->
                actions[which].second.invoke()
            }
            .setNeutralButton("상태 요약 보기") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("🛡️ 보안 보호 상태")
                    .setMessage(statusSummary)
                    .setPositiveButton("확인", null)
                    .show()
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun safeStartActivity(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "해당 설정 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onBackPressed() {
        if (binding.viewStudy.visibility == View.VISIBLE) {
            val step = if (binding.cardStudySentence.visibility == View.VISIBLE) "예문 퍼즐 단계" else "단어 카드 학습 단계"
            AppLogger.logUx(
                "SESSION_ABANDONED",
                "단어 학습 중 뒤로가기로 홈 복귀 (단계: $step)",
                mapOf("step" to step, "wordIndex" to studyIndex, "word" to getCurrentStudyWord().word)
            )
            showHomeView()
        } else if (binding.viewQuiz.visibility == View.VISIBLE) {
            AppLogger.logUx(
                "SESSION_ABANDONED",
                "퀴즈 도중 뒤로가기로 홈 복귀 (단계: 퀴즈 풀이 단계)",
                mapOf("step" to "퀴즈 풀이 단계", "quizCompletedCount" to quizCompletedCount, "word" to getCurrentQuizWord().word)
            )
            showHomeView()
        } else if (binding.viewSentenceQuiz.visibility == View.VISIBLE) {
            AppLogger.logUx(
                "SESSION_ABANDONED",
                "보너스 문장 도중 뒤로가기로 홈 복귀 (단계: 보너스 문장 단계)",
                mapOf("step" to "보너스 문장 단계")
            )
            showHomeView()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelPendingStudyCallbacks()
        ttsService.shutdown()
        speechRecognizer?.destroy()
    }
}
