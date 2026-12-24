package com.reward.wordgame

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.reward.wordgame.data.WordDatabaseHelper
import com.reward.wordgame.data.WordRepository
import com.reward.wordgame.databinding.ActivityMainBinding
import com.reward.wordgame.model.LogLevel
import com.reward.wordgame.model.RewardConfig
import com.reward.wordgame.model.UserRewardState
import com.reward.wordgame.model.WordItem
import com.reward.wordgame.service.AndroidTTSService
import com.reward.wordgame.service.AppLogger
import com.reward.wordgame.service.ParentPinManager
import com.reward.wordgame.service.PronunciationEvaluator
import com.reward.wordgame.service.RewardPreferencesManager
import com.reward.wordgame.service.RewardType
import com.reward.wordgame.service.SecurityGuardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.*

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var rewardManager: RewardPreferencesManager
    private lateinit var wordDbHelper: WordDatabaseHelper
    private lateinit var ttsService: AndroidTTSService
    private var speechRecognizer: SpeechRecognizer? = null

    private lateinit var rewardState: UserRewardState

    // 10단어 세트 관리
    private var sessionWords: List<WordItem> = emptyList()
    private var studyIndex = 0
    private var quizIndex = 0
    private var quizScore = 0
    private var quizCurrentSpelled = StringBuilder()
    private var quizMistakeCount = 0 // 2번 이상 틀리면 단어 다시 복습
    private var isReviewModeFromQuiz = false // 퀴즈 오답으로 인한 단어/예문 1회성 복습 모드 여부

    // 📖 단어별 2단계 예문 퍼즐 관리
    private var studySentenceTokens: List<String> = emptyList()
    private var studySentenceSelectedTokens: MutableList<String> = mutableListOf()
    private var sentenceQuestionStartTime = 0L
    private var sentenceLastTapTime = 0L
    private var sentenceRapidSpamTaps = 0
    private var sentenceWrongTapsCount = 0

    // 👑 보너스 문장 퍼즐 관리
    private var sentenceBonusWord: WordItem? = null
    private var sentenceTokens: List<String> = emptyList()
    private var sentenceSelectedTokens: MutableList<String> = mutableListOf()

    // ⏱️ 퀴즈 풀이 시간 및 무지성 연타(찍기) 추적 변수
    private var quizQuestionStartTime = 0L
    private var quizLastTapTime = 0L
    private var quizRapidSpamTaps = 0
    private var quizWrongTapsCount = 0

    // 🔊 단어 카드 진입 시 음성 자동 재생용 러너블
    private var pendingAutoPlayRunnable: Runnable? = null

    companion object {
        private const val PERMISSION_RECORD_AUDIO = 1001
        private const val SESSION_WORD_COUNT = 10
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        rewardManager = RewardPreferencesManager(this)
        rewardState = rewardManager.loadState()
        wordDbHelper = WordDatabaseHelper(this)

        ttsService = AndroidTTSService(this)

        // 백그라운드 앱 차단 및 시간 카운트다운 서비스 가동!
        com.reward.wordgame.service.AppBlockerService.start(this)

        setupSpeechRecognizer()
        setupListeners()
        showHomeView()
        updateHeaderUI()
    }

    override fun onResume() {
        super.onResume()
        // 앱으로 다시 돌아왔을 때 사용되어 차감된 시간 및 보안 보호 상태 최신화
        rewardState = rewardManager.loadState()
        updateHeaderUI()
        updateSecurityButtonState()
    }

    private fun updateSecurityButtonState() {
        val bypassActive = SecurityGuardManager.isParentBypassActive(this)
        val adminActive = SecurityGuardManager.isDeviceAdminActive(this)
        val accessibilityActive = SecurityGuardManager.isAccessibilityGuardEnabled(this)

        when {
            bypassActive -> {
                val remSec = SecurityGuardManager.getParentBypassRemainingSeconds(this)
                binding.btnSecuritySettings.text = "🔓 보호자 설정 모드 (${remSec}초 남음 · 터치하여 잠금)"
                binding.btnSecuritySettings.setTextColor(Color.parseColor("#92400E"))
                binding.btnSecuritySettings.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
            }
            adminActive && accessibilityActive -> {
                binding.btnSecuritySettings.text = "🛡️ 앱 삭제 방지 작동 중 (보호자 설정)"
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
        // [홈 화면] 단어 10개 세트 시작
        binding.btnStartStudySession.setOnClickListener {
            AppLogger.logUx("BTN_START_STUDY_CLICK", "홈 화면에서 '단어 10개 배우기 시작' 클릭")
            startStudySession()
        }

        // [홈 화면] 학습 성실도 및 진단 보고서 열기
        binding.btnOpenRewardShop.setOnClickListener {
            AppLogger.logUx("BTN_OPEN_REWARD_SHOP_CLICK", "홈 화면에서 '코인 교환소 & 쿠폰함' 클릭")
            showRewardShopDialog()
        }

        binding.btnOpenReport.setOnClickListener {
            AppLogger.logUx("BTN_OPEN_REPORT_CLICK", "홈 화면에서 '학습 성실도 & 앱 진단 보고서' 클릭")
            showStudyReportDialog()
        }

        // [홈 화면] 앱 삭제 방지 & 보호자 보안 설정 열기 (PIN 인증 필수)
        binding.btnSecuritySettings.setOnClickListener {
            AppLogger.logUx("BTN_SECURITY_SETTINGS_CLICK", "홈 화면에서 '앱 삭제 방지 설정' 클릭")
            if (SecurityGuardManager.isParentBypassActive(this)) {
                // 이미 보호자 설정 모드 활성 중이면 바로 보안 대시보드 열기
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

        // [단어 학습 1단계 -> 2단계 전환] 예문 퍼즐 풀러 가기 버튼
        binding.btnGoToSentenceStep.setOnClickListener {
            AppLogger.logUx("NAVIGATE_TO_SENTENCE_STEP", "단어 카드에서 예문 퍼즐 단계로 이동", mapOf("word" to getCurrentStudyWord().word))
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
            setupStudySentencePuzzle(getCurrentStudyWord())
        }

        // [단어 학습 2단계 -> 다음 단어 or 퀴즈 복귀 or 퀴즈 시작]
        binding.btnNextWordAfterSentence.setOnClickListener {
            if (isReviewModeFromQuiz) {
                // ⭐ 퀴즈 오답 복습 완료 -> 바로 퀴즈 문제로 즉시 복귀!
                isReviewModeFromQuiz = false
                returnToQuizAfterReview()
            } else if (studyIndex < sessionWords.size - 1) {
                studyIndex++
                showStudyWordStep()
                updateStudyUI()
            } else {
                // 10개 단어 및 예문 학습 완료! -> 퀴즈 단계로 전환 안내
                promptStartQuiz()
            }
        }

        // [단어 학습 화면] 이전 단어로 가기 버튼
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
            setupQuizPuzzle(getCurrentQuizWord())
        }

        // [문장 퍼즐 화면] 발음 듣기
        binding.btnSentenceListen.setOnClickListener {
            sentenceBonusWord?.let {
                ttsService.speakEnglish(it.exampleEn)
            }
        }

        // [문장 퍼즐 화면] 다시 풀기
        binding.btnResetSentencePuzzle.setOnClickListener {
            sentenceBonusWord?.let {
                setupSentencePuzzle(it)
            }
        }

        // 상단 코인 배지 클릭: 코인 교환소 & 쿠폰함
        binding.tvCoins.setOnClickListener {
            AppLogger.logUx("HEADER_COINS_CLICK", "상단 코인 배지 클릭 -> 코인 교환소 열기")
            showRewardShopDialog()
        }

        // 상단 헤더 클릭: 보상 룰 다이얼로그
        binding.headerCard.setOnClickListener {
            showRewardInfoDialog()
        }
    }

    // =========================================================
    // 화면 전환 (1. 홈 -> 2. 단어 학습 -> 3. 퀴즈 -> 4. 문장 퍼즐)
    // =========================================================

    private fun showHomeView() {
        binding.viewHome.visibility = View.VISIBLE
        binding.viewStudy.visibility = View.GONE
        binding.viewQuiz.visibility = View.GONE
        binding.viewSentenceQuiz.visibility = View.GONE

        // 큐 상태 미리보기 업데이트
        val fullQueue = wordDbHelper.getStudyQueue(WordRepository.words)
        val now = System.currentTimeMillis()
        var dueCount = 0
        var newCount = 0
        for (w in fullQueue.take(SESSION_WORD_COUNT)) {
            val prog = wordDbHelper.getWordProgress(w.id)
            if (prog != null && prog.studyCount > 0 && prog.nextReviewTime <= now) {
                dueCount++
            } else {
                newCount++
            }
        }
        binding.tvQueueStatus.text = "⏰ 복습 대상 단어 ${dueCount}개 • 🌱 새로운 단어 ${newCount}개"
    }

    private fun startStudySession() {
        // Spaced Repetition 알고리즘 큐에서 상위 10단어 추출
        val fullQueue = wordDbHelper.getStudyQueue(WordRepository.words)
        sessionWords = fullQueue.take(SESSION_WORD_COUNT)
        studyIndex = 0

        val wordNames = sessionWords.map { it.word }
        AppLogger.logStudy(
            "SESSION_START",
            "단어 10개 학습 세션 시작 (${sessionWords.size}단어)",
            mapOf("wordCount" to sessionWords.size, "words" to wordNames)
        )

        binding.viewHome.visibility = View.GONE
        binding.viewStudy.visibility = View.VISIBLE
        binding.viewQuiz.visibility = View.GONE
        binding.viewSentenceQuiz.visibility = View.GONE

        showStudyWordStep()
        updateStudyUI()
    }

    private fun startQuizSession() {
        quizIndex = 0
        quizScore = 0

        AppLogger.logStudy(
            "QUIZ_SESSION_START",
            "10단어 퍼즐 퀴즈 단계 시작",
            mapOf("wordCount" to sessionWords.size)
        )

        binding.viewHome.visibility = View.GONE
        binding.viewStudy.visibility = View.GONE
        binding.viewQuiz.visibility = View.VISIBLE
        binding.viewSentenceQuiz.visibility = View.GONE

        updateQuizUI()
    }

    private fun promptStartQuiz() {
        AlertDialog.Builder(this)
            .setTitle("🎉 10개 단어 & 예문 학습 완료!")
            .setMessage("이제 배운 단어들을 퍼즐 퀴즈로 맞춰볼까요?\n2번 이상 틀리면 다시 학습하러 돌아가야 하니 신중하게 맞춰보세요! 💡")
            .setPositiveButton("🧩 퀴즈 풀러 가기!") { _, _ ->
                startQuizSession()
            }
            .setNegativeButton("다시 복습하기") { _, _ ->
                studyIndex = 0
                showStudyWordStep()
                updateStudyUI()
            }
            .setCancelable(false)
            .show()
    }

    // =========================================================
    // 2. 단어 학습 UI 로직 (1단계 단어 익히기 -> 2단계 예문 퍼즐 맞추기)
    // =========================================================

    private fun getCurrentStudyWord(): WordItem =
        sessionWords.getOrElse(studyIndex) { WordRepository.words.first() }

    private fun showStudyWordStep() {
        binding.cardStudyWord.visibility = View.VISIBLE
        binding.cardStudySentence.visibility = View.GONE
    }

    private fun showStudySentenceStep() {
        binding.cardStudyWord.visibility = View.GONE
        binding.cardStudySentence.visibility = View.VISIBLE

        setupStudySentencePuzzle(getCurrentStudyWord())
    }

    private fun updateStudyUI() {
        val word = getCurrentStudyWord()

        if (isReviewModeFromQuiz) {
            binding.tvStudyProgress.text = "🚨 퀴즈 오답 특별 복습 [${quizIndex + 1}번 단어]"
            binding.btnPrev.visibility = View.GONE
        } else {
            binding.tvStudyProgress.text = "단어 학습 ${studyIndex + 1} / ${sessionWords.size}"
            binding.btnPrev.visibility = View.VISIBLE
            binding.btnPrev.isEnabled = studyIndex > 0
        }

        // 복습 배지 상태
        val progress = wordDbHelper.getWordProgress(word.id)
        val studyCount = progress?.studyCount ?: 0

        if (progress == null || studyCount == 0) {
            binding.tvReviewBadge.text = "🌱 첫 도전 단어"
            binding.tvReviewBadge.setBackgroundColor(Color.parseColor("#D1FAE5"))
            binding.tvReviewBadge.setTextColor(Color.parseColor("#065F46"))
        } else if (studyCount >= 5) {
            // ⭐ 5회독 이상: 스스로 읽기 도전 단계 배지
            val now = System.currentTimeMillis()
            if (progress.nextReviewTime <= now) {
                binding.tvReviewBadge.text = "⏰ 복습 시간! (${studyCount}회독)"
                binding.tvReviewBadge.setBackgroundColor(Color.parseColor("#FEE2E2"))
                binding.tvReviewBadge.setTextColor(Color.parseColor("#991B1B"))
            } else {
                binding.tvReviewBadge.text = "👑 ${studyCount}회독 완료 (스스로 읽기 도전!)"
                binding.tvReviewBadge.setBackgroundColor(Color.parseColor("#E0E7FF"))
                binding.tvReviewBadge.setTextColor(Color.parseColor("#3730A3"))
            }
        } else {
            val now = System.currentTimeMillis()
            if (progress.nextReviewTime <= now) {
                binding.tvReviewBadge.text = "⏰ 복습할 시간! (${progress.reviewStage}단계)"
                binding.tvReviewBadge.setBackgroundColor(Color.parseColor("#FEE2E2"))
                binding.tvReviewBadge.setTextColor(Color.parseColor("#991B1B"))
            } else {
                binding.tvReviewBadge.text = "✨ ${studyCount}회 완료 (기억 정착 중)"
                binding.tvReviewBadge.setBackgroundColor(Color.parseColor("#FEF3C7"))
                binding.tvReviewBadge.setTextColor(Color.parseColor("#92400E"))
            }
        }

        binding.tvCategory.text = word.category
        binding.tvEmoji.text = word.emoji
        binding.tvEnglishWord.text = word.word
        binding.tvMeaning.text = word.meaning

        AppLogger.logStudy(
            "WORD_STUDY_VIEW",
            "단어 카드 열람 [${studyIndex + 1}/${sessionWords.size}]: ${word.word} (${word.meaning})",
            mapOf("wordId" to word.id, "word" to word.word, "studyCount" to studyCount, "isReviewMode" to isReviewModeFromQuiz)
        )

        // ⭐ [Fading] 5회독 이상 단어는 한글 발음 블라인드 처리 (터치하면 안전하게 힌트 열림)
        if (studyCount >= 5) {
            binding.tvPronunciation.text = "소리 힌트: [ 🙈 터치해서 확인하기 ]"
            binding.tvPronunciation.setBackgroundColor(Color.parseColor("#EEF2FF"))
            binding.tvPronunciation.setTextColor(Color.parseColor("#4F46E5"))
            binding.tvPronunciation.isClickable = true
            binding.tvPronunciation.setOnClickListener {
                binding.tvPronunciation.text = "따라 읽는 소리: [${word.pronunciation}] 💡"
                binding.tvPronunciation.setBackgroundColor(Color.parseColor("#FEF3C7"))
                binding.tvPronunciation.setTextColor(Color.parseColor("#92400E"))
                ttsService.speakKorean(word.pronunciation)
                binding.tvFeedback.text = "마이크를 누르고 큰 소리로 [${word.pronunciation}] 읽어보세요!"
            }

            binding.tvFeedback.text = "소리를 기억해서 읽어보세요! 어려우면 [소리 힌트]를 터치! 💡"
            binding.tvFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.darker_gray))
        } else {
            binding.tvPronunciation.text = "따라 읽는 소리: [${word.pronunciation}]"
            binding.tvPronunciation.setBackgroundColor(Color.parseColor("#FEF3C7"))
            binding.tvPronunciation.setTextColor(Color.parseColor("#92400E"))
            binding.tvPronunciation.isClickable = false
            binding.tvPronunciation.setOnClickListener(null)

            binding.tvFeedback.text = "마이크를 누르고 큰 소리로 [${word.pronunciation}] 읽어보세요!"
            binding.tvFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.darker_gray))
        }

        // 🔊 [자동 재생] 단어 카드 진입 시 원어민 발음 자동 재생 (시각 단서와 청각 자극 일치)
        pendingAutoPlayRunnable?.let { binding.root.removeCallbacks(it) }
        pendingAutoPlayRunnable = Runnable {
            if (!isDestroyed && !isFinishing && binding.cardStudyWord.visibility == View.VISIBLE) {
                ttsService.speakEnglish(word.word)
            }
        }
        binding.root.postDelayed(pendingAutoPlayRunnable!!, 250)
    }

    private fun setupStudySentencePuzzle(word: WordItem) {
        binding.tvStudySentenceKo.text = word.exampleKo
        binding.tvStudySentenceFeedback.text = ""
        binding.btnNextWordAfterSentence.visibility = View.GONE

        // ⏱️ 예문 퍼즐 풀이 시간 및 터치 추적 초기화
        sentenceQuestionStartTime = System.currentTimeMillis()
        sentenceLastTapTime = 0L
        sentenceRapidSpamTaps = 0
        sentenceWrongTapsCount = 0

        studySentenceSelectedTokens.clear()
        binding.chipGroupStudySentenceSlots.removeAllViews()
        binding.chipGroupStudySentencePieces.removeAllViews()

        studySentenceTokens = chunkSentence(word.exampleEn)

        // 1. 빈 슬롯 생성
        for (i in studySentenceTokens.indices) {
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

        // 2. 조각 셔플 생성
        val shuffledIndices = studySentenceTokens.indices.shuffled()
        for (idx in shuffledIndices) {
            val token = studySentenceTokens[idx]
            val pieceChip = Chip(this).apply {
                text = token
                textSize = 15f
                isClickable = true
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#EEF2FF"))
                setTextColor(Color.parseColor("#4F46E5"))
                setOnClickListener {
                    handleStudySentencePieceClick(this, token, word)
                }
            }
            binding.chipGroupStudySentencePieces.addView(pieceChip)
        }
    }

    private fun handleStudySentencePieceClick(clickedChip: Chip, token: String, word: WordItem) {
        val nextPos = studySentenceSelectedTokens.size
        if (nextPos >= studySentenceTokens.size) return

        val now = System.currentTimeMillis()
        val interval = if (sentenceLastTapTime > 0) now - sentenceLastTapTime else 9999L
        sentenceLastTapTime = now

        val expectedToken = studySentenceTokens[nextPos]
        if (token == expectedToken) {
            studySentenceSelectedTokens.add(token)
            val slotChip = binding.chipGroupStudySentenceSlots.getChildAt(nextPos) as? Chip
            slotChip?.text = token
            slotChip?.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
            slotChip?.setTextColor(Color.parseColor("#166534"))

            clickedChip.isEnabled = false
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
            clickedChip.setTextColor(Color.parseColor("#94A3B8"))

            ttsService.speakEnglish(token)

            if (studySentenceSelectedTokens.size == studySentenceTokens.size) {
                // 예문 완성!
                val durationSec = String.format(Locale.US, "%.1f", (now - sentenceQuestionStartTime) / 1000.0).toDouble()
                AppLogger.logStudy(
                    "SENTENCE_COMPLETED",
                    "단어 예문 퍼즐 완성: ${word.exampleEn} (${durationSec}초 소요, 오답 ${sentenceWrongTapsCount}회, 연타 ${sentenceRapidSpamTaps}회)",
                    mapOf(
                        "word" to word.word,
                        "sentence" to word.exampleEn,
                        "durationSec" to durationSec,
                        "wrongTaps" to sentenceWrongTapsCount,
                        "rapidSpamTaps" to sentenceRapidSpamTaps
                    )
                )
                binding.tvStudySentenceFeedback.text = "🎉 참 잘했어요! 문장이 완성되었어요!"
                binding.tvStudySentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))
                ttsService.speakEnglish(word.exampleEn)

                if (isReviewModeFromQuiz) {
                    binding.btnNextWordAfterSentence.text = "🎯 다시 퀴즈 맞추러 가기! ▶"
                } else {
                    val isLastWord = studyIndex == sessionWords.size - 1
                    binding.btnNextWordAfterSentence.text = if (isLastWord) "🧩 10단어 퀴즈 도전하기 ▶" else "다음 단어로 넘어가기 ▶"
                }
                binding.btnNextWordAfterSentence.visibility = View.VISIBLE
            }
        } else {
            sentenceWrongTapsCount++
            if (interval < 450) {
                sentenceRapidSpamTaps++
            }

            AppLogger.logStudy(
                "SENTENCE_TOKEN_MISTAKE",
                "예문 퍼즐 오답 클릭: '$token' (간격 ${interval}ms, 연타의심: $sentenceRapidSpamTaps)",
                mapOf(
                    "word" to word.word,
                    "selectedToken" to token,
                    "expectedToken" to expectedToken,
                    "intervalMs" to interval,
                    "rapidSpamTaps" to sentenceRapidSpamTaps
                )
            )
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FECACA"))
            binding.tvStudySentenceFeedback.text = "앗! 이번 순서에 들어갈 단어가 아니에요. 다시 확인해보세요! 💡"
            binding.tvStudySentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
            ttsService.speakKorean("틀려도 괜찮아요. 순서를 다시 생각해보세요.")
        }
    }

    private fun returnToQuizAfterReview() {
        binding.viewStudy.visibility = View.GONE
        binding.viewQuiz.visibility = View.VISIBLE
        updateQuizUI()
        ttsService.speakKorean("복습 완료! 이번엔 꼭 맞춰봐요!")
    }

    // =========================================================
    // 3. 퀴즈 퍼즐 UI 로직 (순서 맞추기 & 2회 오답 시 단어 재학습)
    // =========================================================

    private fun getCurrentQuizWord(): WordItem =
        sessionWords.getOrElse(quizIndex) { WordRepository.words.first() }

    private fun updateQuizUI() {
        val word = getCurrentQuizWord()
        quizMistakeCount = 0 // 각 문제마다 오답 카운트 리셋

        binding.tvQuizProgress.text = "🧩 퀴즈 ${quizIndex + 1} / ${sessionWords.size}"
        binding.tvQuizScore.text = "⭐ 획득 점수: ${quizScore}점"

        binding.tvQuizEmoji.text = word.emoji
        binding.tvQuizEmoji.visibility = View.GONE
        binding.btnQuizEmojiHint.visibility = View.VISIBLE
        binding.btnQuizEmojiHint.setOnClickListener {
            binding.tvQuizEmoji.visibility = View.VISIBLE
            binding.btnQuizEmojiHint.visibility = View.GONE
            AppLogger.logStudy(
                "QUIZ_EMOJI_HINT_USED",
                "퀴즈 그림 힌트 열람: '${word.word}' (${word.emoji})",
                mapOf("wordId" to word.id, "word" to word.word)
            )
        }
        binding.tvQuizMeaning.text = word.meaning

        val progress = wordDbHelper.getWordProgress(word.id)
        val studyCount = progress?.studyCount ?: 0
        if (studyCount >= 5) {
            binding.tvQuizPronHint.text = "소리 힌트: [ 🙈 터치해서 열기 ]"
            binding.tvQuizPronHint.isClickable = true
            binding.tvQuizPronHint.setOnClickListener {
                binding.tvQuizPronHint.text = "소리 힌트: [${word.pronunciation}] 💡"
                ttsService.speakKorean(word.pronunciation)
            }
        } else {
            binding.tvQuizPronHint.text = "소리 힌트: [${word.pronunciation}]"
            binding.tvQuizPronHint.isClickable = false
            binding.tvQuizPronHint.setOnClickListener(null)
        }

        binding.tvQuizFeedback.text = ""

        setupQuizPuzzle(word)
    }

    private fun setupQuizPuzzle(word: WordItem) {
        val targetLetters = word.word.lowercase().replace(" ", "").toList()
        quizCurrentSpelled = StringBuilder()

        // ⏱️ 퀴즈 문제 풀이 시간 및 터치 행동 추적 초기화
        quizQuestionStartTime = System.currentTimeMillis()
        quizLastTapTime = 0L
        quizRapidSpamTaps = 0
        quizWrongTapsCount = 0

        binding.chipGroupAnswerSlots.removeAllViews()
        binding.chipGroupScrambledPieces.removeAllViews()

        // 1. 빈 슬롯들 표시 (정답 글자 수만큼)
        for (i in targetLetters.indices) {
            val slotChip = Chip(this).apply {
                text = "_"
                textSize = 20f
                isClickable = false
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
                setTextColor(Color.parseColor("#334155"))
            }
            binding.chipGroupAnswerSlots.addView(slotChip)
        }

        // 2. 글자 조각 셔플
        val scrambled = targetLetters.shuffled()
        for (char in scrambled) {
            val pieceChip = Chip(this).apply {
                text = char.uppercase()
                textSize = 20f
                isClickable = true
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                setTextColor(Color.parseColor("#991B1B"))
                setOnClickListener {
                    handleQuizPieceClick(this, char, word)
                }
            }
            binding.chipGroupScrambledPieces.addView(pieceChip)
        }
    }

    private fun handleQuizPieceClick(clickedChip: Chip, char: Char, word: WordItem) {
        val cleanTarget = word.word.lowercase().replace(" ", "")
        val nextPos = quizCurrentSpelled.length
        if (nextPos >= cleanTarget.length) return

        val now = System.currentTimeMillis()
        val interval = if (quizLastTapTime > 0) now - quizLastTapTime else 9999L
        quizLastTapTime = now

        val expectedChar = cleanTarget[nextPos]
        if (char.lowercaseChar() == expectedChar) {
            // 정답 글자 매칭!
            quizCurrentSpelled.append(char.lowercaseChar())
            val slotChip = binding.chipGroupAnswerSlots.getChildAt(nextPos) as? Chip
            slotChip?.text = char.uppercase()
            slotChip?.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
            slotChip?.setTextColor(Color.parseColor("#166534"))

            // 사용된 조각 비활성화
            clickedChip.isEnabled = false
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
            clickedChip.setTextColor(Color.parseColor("#94A3B8"))

            // 단어 완성 여부 확인!
            if (quizCurrentSpelled.toString() == cleanTarget) {
                onQuizWordCompleted(word)
            }
        } else {
            // 오답 피드백
            quizMistakeCount++
            quizWrongTapsCount++
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FECACA"))

            // ⚠️ 450ms 이내 빠른 연타(화면을 마구잡이로 누르는 행위) 감지
            if (interval < 450) {
                quizRapidSpamTaps++
                AppLogger.logStudy(
                    "QUIZ_SPAM_TAP_DETECTED",
                    "퀴즈 마구잡이 연타 감지 (${interval}ms 간격 무작위 탭, 연타누적: ${quizRapidSpamTaps}회)",
                    mapOf("word" to word.word, "intervalMs" to interval, "rapidSpamTaps" to quizRapidSpamTaps)
                )
            }

            AppLogger.logStudy(
                "QUIZ_MISTAKE",
                "퀴즈 철자 오답: 단어 '${word.word}', 입력 '$char' (간격 ${interval}ms, 오답누적: ${quizMistakeCount}회)",
                mapOf("word" to word.word, "wrongChar" to char.toString(), "mistakeCount" to quizMistakeCount, "intervalMs" to interval)
            )

            if (quizMistakeCount >= 2) {
                // ⭐ 2번 이상 틀리면 단어 학습으로 강제 복귀!
                handleQuizTwoMistakesPenalty(word)
            } else {
                binding.tvQuizFeedback.text = "⚠️ 오답 (1/2회)! 다른 글자를 먼저 놓아보세요!"
                binding.tvQuizFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                ttsService.speakKorean("틀려도 괜찮아요. 한 번 더 도전해봐요.")
            }
        }
    }

    private fun handleQuizTwoMistakesPenalty(word: WordItem) {
        AppLogger.logStudy(
            "QUIZ_TWO_MISTAKES_PENALTY",
            "퀴즈 2회 오답으로 단어 재학습 패널티 발동: '${word.word}'",
            mapOf("word" to word.word, "meaning" to word.meaning)
        )
        ttsService.speakKorean("두 번 틀렸어요. 단어와 예문을 다시 공부하고 올게요!")

        AlertDialog.Builder(this)
            .setTitle("📚 단어 복습이 필요해요!")
            .setMessage("2번 틀렸어요! 😢\n'${word.word.uppercase()} (${word.meaning})' 단어와 예문을 다시 복습하고 나서,\n이어서 퀴즈 문제를 다시 풀어볼까요?")
            .setPositiveButton("복습하고 이어 풀기") { _, _ ->
                // 해당 단어 학습 인덱스로 이동 및 퀴즈 복습 모드 활성화
                isReviewModeFromQuiz = true
                studyIndex = quizIndex
                binding.viewQuiz.visibility = View.GONE
                binding.viewStudy.visibility = View.VISIBLE
                showStudyWordStep()
                updateStudyUI()
            }
            .setCancelable(false)
            .show()
    }


    private fun onQuizWordCompleted(word: WordItem) {
        // 단어당 10점 획득
        quizScore += 10
        binding.tvQuizScore.text = "⭐ 획득 점수: ${quizScore}점"
        binding.tvQuizFeedback.text = "🎉 정답! '${word.word.uppercase()}' (+10점)"
        binding.tvQuizFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))
        ttsService.speakEnglish(word.word)

        val durationSec = String.format(Locale.US, "%.1f", (System.currentTimeMillis() - quizQuestionStartTime) / 1000.0).toDouble()

        AppLogger.logStudy(
            "QUIZ_CORRECT",
            "퀴즈 단어 맞춤: ${word.word.uppercase()} (+10점, ${durationSec}초 소요, 오답 ${quizWrongTapsCount}회, 연타 ${quizRapidSpamTaps}회)",
            mapOf(
                "word" to word.word,
                "currentScore" to quizScore,
                "durationSec" to durationSec,
                "wrongTaps" to quizWrongTapsCount,
                "rapidSpamTaps" to quizRapidSpamTaps,
                "isThoughtful" to (quizRapidSpamTaps == 0 && quizWrongTapsCount <= 1)
            )
        )

        // DB에 간격 복습 주기 정답 기록
        wordDbHelper.recordWordStudy(word.id, isCorrect = true)

        // 단어 성공 시 보상(게임 시간) 적립
        val rewardResult = rewardManager.addWordReward(rewardState, word.id)
        updateHeaderUI()

        AppLogger.logStudy(
            "REWARD_EARNED",
            "단어 보상 지급: ${rewardResult.message}",
            mapOf("earnedMinutes" to rewardResult.amount, "totalMinutes" to rewardState.todayEarnedMinutes, "word" to word.word)
        )

        AlertDialog.Builder(this)
            .setTitle("⭐ 퀴즈 정답! (+10점)")
            .setMessage("${rewardResult.message}\n\n정답: ${word.word.uppercase()} (${word.meaning})")
            .setPositiveButton("다음 퀴즈로!") { _, _ ->
                if (quizIndex < sessionWords.size - 1) {
                    quizIndex++
                    updateQuizUI()
                } else {
                    promptStartSentenceBonusQuiz()
                }
            }
            .setCancelable(false)
            .show()
    }

    // =========================================================
    // 4. 보너스 문장 퍼즐 로직 (배운 단어 예문 통으로 어순 맞추기)
    // =========================================================

    private fun promptStartSentenceBonusQuiz() {
        AlertDialog.Builder(this)
            .setTitle("🏆 10개 단어 퀴즈 올클리어!")
            .setMessage("이제 마지막 관문!\n오늘 배운 단어로 만든 '보너스 문장 퍼즐'에 도전해볼까요?\n성공하면 +30점 보너스와 게임 시간이 추가돼요! 🌟")
            .setPositiveButton("👑 보너스 문장 맞추기!") { _, _ ->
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

        // 오늘 배운 10단어 중 랜덤으로 1단어의 예문 선택
        val bonusWord = sessionWords.randomOrNull() ?: WordRepository.words.first()
        sentenceBonusWord = bonusWord

        setupSentencePuzzle(bonusWord)
    }

    private fun setupSentencePuzzle(word: WordItem) {
        binding.tvSentenceEmoji.text = word.emoji
        binding.tvSentenceEmoji.visibility = View.GONE
        binding.btnSentenceEmojiHint.visibility = View.VISIBLE
        binding.btnSentenceEmojiHint.setOnClickListener {
            binding.tvSentenceEmoji.visibility = View.VISIBLE
            binding.btnSentenceEmojiHint.visibility = View.GONE
            AppLogger.logStudy(
                "SENTENCE_EMOJI_HINT_USED",
                "보너스 문장 퀴즈 그림 힌트 열람: '${word.word}' (${word.emoji})",
                mapOf("wordId" to word.id, "word" to word.word)
            )
        }
        binding.tvSentenceKorean.text = word.exampleKo
        binding.tvSentenceFeedback.text = ""
        binding.tvSentenceQuizScore.text = "⭐ +30점 보너스"

        sentenceSelectedTokens.clear()
        binding.chipGroupSentenceSlots.removeAllViews()
        binding.chipGroupSentencePieces.removeAllViews()

        // 문장을 자연스러운 덩어리(청크)로 분할
        // 예: "The hero is very brave." -> ["The hero", "is", "very", "brave."]
        sentenceTokens = chunkSentence(word.exampleEn)

        // 1. 빈 슬롯들 생성
        for (i in sentenceTokens.indices) {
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

        // 2. 조각 셔플 생성 (유저가 누를 수 있는 카드들)
        val shuffledTokens = sentenceTokens.indices.shuffled()
        for (idx in shuffledTokens) {
            val pieceText = sentenceTokens[idx]
            val pieceChip = Chip(this).apply {
                text = pieceText
                textSize = 16f
                isClickable = true
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#DDD6FE"))
                setTextColor(Color.parseColor("#5B21B6"))
                setOnClickListener {
                    handleSentencePieceClick(this, pieceText)
                }
            }
            binding.chipGroupSentencePieces.addView(pieceChip)
        }
    }

    /**
     * 문장을 3~5개의 직관적인 의미 덩어리/단어로 분할
     * 관사(The, A, An, My, This 등)와 뒤따르는 명사는 자연스럽게 한 덩어리로 결합하여 아동 인지에 최적화
     */
    private fun chunkSentence(sentence: String): List<String> {
        val rawWords = sentence.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (rawWords.size <= 4) return rawWords

        val chunks = mutableListOf<String>()
        val articles = setOf("the", "a", "an", "my", "your", "this", "that", "these", "those")
        var i = 0
        while (i < rawWords.size) {
            val w = rawWords[i]
            if (i == 0 && articles.contains(w.lowercase()) && i + 1 < rawWords.size) {
                // "The hero" 또는 "A tiger" 처럼 앞부분 관사+명사 결합
                chunks.add("${rawWords[i]} ${rawWords[i + 1]}")
                i += 2
            } else if (i < rawWords.size - 2 && articles.contains(w.lowercase())) {
                chunks.add("${rawWords[i]} ${rawWords[i + 1]}")
                i += 2
            } else {
                chunks.add(w)
                i++
            }
        }
        return if (chunks.size in 3..6) chunks else rawWords
    }

    private fun handleSentencePieceClick(clickedChip: Chip, token: String) {
        val nextPos = sentenceSelectedTokens.size
        if (nextPos >= sentenceTokens.size) return

        val expectedToken = sentenceTokens[nextPos]
        if (token == expectedToken) {
            // 정답 조각 매칭!
            sentenceSelectedTokens.add(token)
            val slotChip = binding.chipGroupSentenceSlots.getChildAt(nextPos) as? Chip
            slotChip?.text = token
            slotChip?.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
            slotChip?.setTextColor(Color.parseColor("#166534"))

            // 사용된 조각 비활성화
            clickedChip.isEnabled = false
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
            clickedChip.setTextColor(Color.parseColor("#94A3B8"))

            // 소리로 해당 부분 읽어주기
            ttsService.speakEnglish(token)

            // 문장 전체 완성 확인!
            if (sentenceSelectedTokens.size == sentenceTokens.size) {
                onSentencePuzzleCompleted()
            }
        } else {
            // 오답 피드백
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FECACA"))
            AppLogger.logStudy(
                "BONUS_SENTENCE_MISTAKE",
                "보너스 문장 퍼즐 오답 클릭: '$token' (예상: '$expectedToken')",
                mapOf("selectedToken" to token, "expectedToken" to expectedToken)
            )
            binding.tvSentenceFeedback.text = "앗! 이번 순서에 들어갈 단어가 아니에요. 다시 생각해보세요! 💡"
            binding.tvSentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
            ttsService.speakKorean("틀려도 괜찮아요. 앞뒤 순서를 다시 맞춰보세요.")
        }
    }

    private fun onSentencePuzzleCompleted() {
        val bonus = 30
        quizScore += bonus
        binding.tvSentenceFeedback.text = "🎉 대단해요! 완벽한 문장을 만들었어요! (+${bonus}점)"
        binding.tvSentenceFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))

        sentenceBonusWord?.let {
            ttsService.speakEnglish(it.exampleEn)
        }

        AppLogger.logStudy(
            "BONUS_SENTENCE_COMPLETED",
            "보너스 문장 퍼즐 완성 (+${bonus}점)",
            mapOf("word" to (sentenceBonusWord?.word ?: ""), "sentence" to (sentenceBonusWord?.exampleEn ?: ""))
        )

        // 보너스 시간/코인 추가 적립
        val rewardResult = rewardManager.addSentenceBonusReward(rewardState)
        updateHeaderUI()

        AppLogger.logStudy(
            "REWARD_EARNED",
            "보너스 문장 보상 지급: ${rewardResult.message}",
            mapOf("earnedMinutes" to rewardResult.amount, "totalMinutes" to rewardState.todayEarnedMinutes)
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
        AppLogger.logStudy(
            "SESSION_COMPLETE",
            "오늘의 10단어 세션 전 과정 완료 (총점: ${quizScore}점)",
            mapOf("finalScore" to quizScore, "earnedMinutes" to rewardState.todayEarnedMinutes, "streak" to rewardState.consecutiveDays)
        )

        AlertDialog.Builder(this)
            .setTitle("🏆 10단어 챌린지 완전 정복!")
            .setMessage("총 획득 점수: ${quizScore}점!\n오늘 게임 시간도 넉넉하게 충전되었어요!\n참 잘했어요 👍")
            .setPositiveButton("홈으로 돌아가기") { _, _ ->
                showHomeView()
            }
            .setCancelable(false)
            .show()
    }

    // =========================================================
    // 상단 상태바 & 공통 유틸
    // =========================================================

    private fun updateHeaderUI() {
        binding.tvGameTime.text = "${rewardState.todayEarnedMinutes}분 / ${rewardState.todayCapMinutes}분"
        binding.tvStreak.text = "🔥 ${rewardState.consecutiveDays}일 연속"
        binding.tvCoins.text = "🪙 ${rewardState.totalCoins}"

        binding.capProgressBar.max = rewardState.todayCapMinutes
        binding.capProgressBar.progress = rewardState.todayEarnedMinutes

        val unusedCoupons = rewardState.activeCoupons.count { !it.isUsed }
        binding.btnOpenRewardShop.text = if (unusedCoupons > 0) {
            "🪙 코인 교환소 & 쿠폰함 (🎟️ ${unusedCoupons}장)"
        } else {
            "🪙 코인 교환소 & 쿠폰함 (${rewardState.totalCoins}코인)"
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
                        AppLogger.logSystem(
                            LogLevel.WARN,
                            "STT_ERROR",
                            "STT 음성 인식 에러 (에러 코드: $error)",
                            mapOf("word" to word, "errorCode" to error)
                        )
                        evaluateSpoken(word)
                    }
                    override fun onResults(results: Bundle?) {
                        binding.btnRecordMic.text = "🎤 마이크 누르고 따라 말하기"
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val spoken = matches?.firstOrNull() ?: getCurrentStudyWord().word
                        evaluateSpoken(spoken)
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

    private fun startListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toString())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "단어를 읽어주세요")
        }
        speechRecognizer?.startListening(intent)
    }

    private fun evaluateSpoken(spoken: String) {
        val target = getCurrentStudyWord().word
        val eval = PronunciationEvaluator.evaluate(target, spoken)

        binding.tvFeedback.text = "${eval.feedbackEmoji} [${eval.score}점] ${eval.feedback}"

        AppLogger.logStudy(
            "PRONUNCIATION_EVAL",
            "발음 평가: [${eval.score}점] '$spoken' (목표: '$target') - ${if (eval.isSuccess) "성공" else "재도전"}",
            mapOf(
                "word" to target,
                "spoken" to spoken,
                "score" to eval.score,
                "isSuccess" to eval.isSuccess,
                "feedback" to eval.feedback
            )
        )

        if (eval.isSuccess) {
            binding.tvFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))
            ttsService.speakKorean("아주 훌륭해요!")
        } else {
            binding.tvFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
        }
    }

    private fun showRewardInfoDialog() {
        val maxDaily = RewardConfig.MAX_DAILY_COIN_EXCHANGES
        val exchangeStatus = if (RewardConfig.canExchangeMoreToday(rewardState.todayCoinExchangeCount)) {
            val nextCost = RewardConfig.getNextCoinExchangeCost(rewardState.todayCoinExchangeCount)
            "현재 다음 교환: ${nextCost}코인 (${rewardState.todayCoinExchangeCount}/${maxDaily}회 사용)"
        } else {
            "오늘 교환 한도(${maxDaily}/${maxDaily}회) 도달"
        }
        AlertDialog.Builder(this)
            .setTitle("🛡️ 보상 방어 기제 및 룰")
            .setMessage(
                "• 자정 소멸 룰: 오늘 공부해서 번 시간은 밤 12시가 지나면 사라집니다.\n\n" +
                "• 적립 기준: 평일 단어 1개당 +2분, 주말 단어 1개당 +5분 적립!\n\n" +
                "• 1일 최대 상한(Cap): 평일 최대 90분, 주말 180분 (현재 ${rewardState.todayEarnedMinutes}분 / ${rewardState.todayCapMinutes}분)\n\n" +
                "• 상한 초과분: 시간 대신 코인(+10개)으로 전환됩니다.\n\n" +
                "• 코인 교환(2배 누진 · 하루 최대 ${maxDaily}회): 추가 게임 시간 +${RewardConfig.COIN_EXCHANGE_BONUS_MINUTES}분 교환 시 1회 100코인 → 2회 200코인 → 3회 400코인 (${exchangeStatus}, 매일 자정 초기화)\n\n" +
                "• 연속 학습(Streak): 3일 연속 달성 시 10분 쿠폰, 7일 연속 달성 시 20분 쿠폰 지급!"
            )
            .setNeutralButton("🪙 코인 교환소 열기") { _, _ ->
                showRewardShopDialog()
            }
            .setPositiveButton("확인", null)
            .show()
    }

    /**
     * 🪙 코인 교환소 & 보유 쿠폰함 다이얼로그
     * - 누진제 코인 교환: 1회 100코인 -> 2회 200코인 -> 3회 300코인... (+10분, 매일 자정 초기화)
     * - 연속 학습 보너스 쿠폰 사용
     */
    private fun showRewardShopDialog() {
        rewardState = rewardManager.loadState()
        updateHeaderUI()

        val dialogView = layoutInflater.inflate(R.layout.dialog_reward_shop, null)
        val tvShopCoins = dialogView.findViewById<TextView>(R.id.tvShopCoins)
        val tvShopGameTime = dialogView.findViewById<TextView>(R.id.tvShopGameTime)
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

            val maxDaily = RewardConfig.MAX_DAILY_COIN_EXCHANGES
            val bonusMin = RewardConfig.COIN_EXCHANGE_BONUS_MINUTES

            if (!RewardConfig.canExchangeMoreToday(rewardState.todayCoinExchangeCount)) {
                tvExchangeStepInfo.text = "오늘 교환 완료 (${maxDaily} / ${maxDaily}회 · 총 +${maxDaily * bonusMin}분)"
                btnExchangeBonusTime.text = "✅ 오늘 교환 한도 도달 (${maxDaily}/${maxDaily}회)"
                btnExchangeBonusTime.isEnabled = false
                btnExchangeBonusTime.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#CBD5E1"))
                tvExchangeHint.setTextColor(Color.parseColor("#64748B"))
                tvExchangeHint.text = "내일 자정이 지나면 다시 100코인부터 교환할 수 있어요!"
                tvExchangeHint.visibility = View.VISIBLE
            } else {
                val nextOrder = rewardState.todayCoinExchangeCount + 1
                val currentCost = RewardConfig.getNextCoinExchangeCost(rewardState.todayCoinExchangeCount)

                tvExchangeStepInfo.text = "오늘 ${nextOrder}/${maxDaily}번째 교환: ${currentCost}코인 → 게임 시간 +${bonusMin}분"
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
                    tvExchangeHint.setTextColor(Color.parseColor("#DC2626"))
                    tvExchangeHint.text = "코인이 ${shortage}개 더 필요해요! (하루 상한 달성 후 단어 공부로 적립)"
                    tvExchangeHint.visibility = View.VISIBLE
                }
            }

            // 쿠폰 목록 갱신
            val unusedCoupons = rewardState.activeCoupons.filter { !it.isUsed }
            tvCouponSectionTitle.text = "🎟️ 보유 쿠폰함 (${unusedCoupons.size}장)"
            couponListContainer.removeAllViews()

            if (unusedCoupons.isEmpty()) {
                tvEmptyCoupons.visibility = View.VISIBLE
                couponListContainer.visibility = View.GONE
            } else {
                tvEmptyCoupons.visibility = View.GONE
                couponListContainer.visibility = View.VISIBLE

                val density = resources.displayMetrics.density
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
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            1f
                        )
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
            val maxDaily = RewardConfig.MAX_DAILY_COIN_EXCHANGES
            if (!RewardConfig.canExchangeMoreToday(rewardState.todayCoinExchangeCount)) {
                Toast.makeText(this, "오늘 교환 한도(${maxDaily}/${maxDaily}회)를 모두 사용했어요!", Toast.LENGTH_SHORT).show()
                refreshShopUI()
                return@setOnClickListener
            }

            val currentCost = RewardConfig.getNextCoinExchangeCost(rewardState.todayCoinExchangeCount)
            val bonusMin = RewardConfig.COIN_EXCHANGE_BONUS_MINUTES

            if (rewardState.totalCoins < currentCost) {
                Toast.makeText(this, "코인이 부족해요! (${currentCost}코인 필요)", Toast.LENGTH_SHORT).show()
                refreshShopUI()
                return@setOnClickListener
            }

            val isLastToday = (rewardState.todayCoinExchangeCount + 1) >= maxDaily
            val nextInfoLine = if (isLastToday) {
                "• 오늘 마지막(${maxDaily}/${maxDaily}회) 교환이에요!"
            } else {
                val followingCost = RewardConfig.getNextCoinExchangeCost(rewardState.todayCoinExchangeCount + 1)
                "• 다음 교환 비용: ${followingCost}코인 (${rewardState.todayCoinExchangeCount + 2}/${maxDaily}회)"
            }

            AlertDialog.Builder(this)
                .setTitle("🪙 추가 게임 시간 교환")
                .setMessage(
                    "${currentCost}코인을 사용해 게임 시간 +${bonusMin}분을 충전할까요?\n\n" +
                    "• 교환 후 남은 코인: ${rewardState.totalCoins - currentCost}코인\n" +
                    nextInfoLine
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

    /**
     * 📊 학습 성실도 추적 및 앱 진단 보고서 다이얼로그
     * - 최근 3일 / 7일 토글 지원
     * - 부모님이 아이의 학습 추이와 취약점(오답 단어 등)을 즉시 파악
     * - 전체 리포트 텍스트 복사(카톡/메모) 지원
     */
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
            tvSummaryRewards.text = "• 획득한 보상 시간: 총 +${summary.totalRewardMinutesEarned}분 (문장 보너스 ${summary.sentencePuzzlesCompleted}회 포함)"
            tvSummarySolveTime.text = "• ⏱️ 평균 풀이 시간: 퀴즈 ${summary.avgQuizSolveTimeSec}초 / 예문 ${summary.avgSentenceSolveTimeSec}초"
            tvSummaryAttitude.text = "• 👆 학습 태도: ${summary.attitudeDiagnosis} (연타 감지 ${summary.rapidSpamTapCount}회)"

            if (summary.dailyStudyCounts.isEmpty()) {
                tvSummaryDaily.text = "• 최근 일자별 학습 기록: 없음"
            } else {
                val dailyStr = summary.dailyStudyCounts.entries
                    .sortedByDescending { it.key }
                    .joinToString("\n") { "   - ${it.key}: ${it.value}회 완료" }
                tvSummaryDaily.text = "• 일자별 공부 횟수:\n$dailyStr"
            }

            if (diag.difficultWords.isEmpty()) {
                tvDiagDifficultWords.text = "   (오답 기록 없음 - 훌륭함! 👍)"
            } else {
                tvDiagDifficultWords.text = diag.difficultWords.mapIndexed { idx, pair ->
                    "   ${idx + 1}. ${pair.first} (${pair.second}회 오답)"
                }.joinToString("\n")
            }

            if (diag.hardPronunciationWords.isEmpty()) {
                tvDiagHardPronWords.text = "   (발음 실패 기록 없음)"
            } else {
                tvDiagHardPronWords.text = diag.hardPronunciationWords.mapIndexed { idx, pair ->
                    "   ${idx + 1}. ${pair.first} (${pair.second}회 실패)"
                }.joinToString("\n")
            }

            if (diag.abandonmentPoints.isEmpty()) {
                tvDiagAbandonments.text = "   (중도 이탈 없음 - 끝까지 잘 완료함 ✨)"
            } else {
                tvDiagAbandonments.text = diag.abandonmentPoints.entries.joinToString("\n") { (step, count) ->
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
            val clip = ClipData.newPlainText("WordRewardReport", reportText)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, "📋 리포트 내용이 클립보드에 복사되었습니다!", Toast.LENGTH_SHORT).show()
        }

        updateReportUI(selectedDays)
        dialog.show()
    }

    /**
     * 🛡️ 보호자 PIN 인증 후 삭제 방지 보안 대시보드 진입
     */
    private fun promptParentPinForSecuritySettings() {
        val pinManager = ParentPinManager(this)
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
                    Toast.makeText(this, "❌ 비밀번호가 올바르지 않습니다.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    /**
     * 🛡️ 앱 삭제 방지 & 설정 변조 방어 대시보드 (보호자 전용)
     */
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
            appendLine("• 2단계 접근성 감시 (설정/해제 차단): ${if (accessibilityActive) "✅ 활성" else "❌ 미설정"}")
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
            (if (accessibilityActive) "2️⃣ 접근성 감시 설정 열기 (현재 활성 ✅)" else "2️⃣ 접근성 삭제/설정 차단 켜기 (강력 추천)") to {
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
                mapOf("step" to "퀴즈 풀이 단계", "quizIndex" to quizIndex, "word" to getCurrentQuizWord().word)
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
        pendingAutoPlayRunnable?.let { binding.root.removeCallbacks(it) }
        ttsService.shutdown()
        speechRecognizer?.destroy()
    }
}
