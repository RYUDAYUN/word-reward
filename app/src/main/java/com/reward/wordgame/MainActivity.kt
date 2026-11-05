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
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.reward.wordgame.data.WordDatabaseHelper
import com.reward.wordgame.data.WordRepository
import com.reward.wordgame.databinding.ActivityMainBinding
import com.reward.wordgame.model.UserRewardState
import com.reward.wordgame.model.WordItem
import com.reward.wordgame.service.AndroidTTSService
import com.reward.wordgame.service.PronunciationEvaluator
import com.reward.wordgame.service.RewardPreferencesManager
import com.reward.wordgame.service.RewardType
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

    // 👑 보너스 문장 퍼즐 관리
    private var sentenceBonusWord: WordItem? = null
    private var sentenceTokens: List<String> = emptyList()
    private var sentenceSelectedTokens: MutableList<String> = mutableListOf()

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
        // 앱으로 다시 돌아왔을 때 사용되어 차감된 시간 최신화
        rewardState = rewardManager.loadState()
        updateHeaderUI()
    }

    private fun setupListeners() {
        // [홈 화면] 단어 10개 세트 시작
        binding.btnStartStudySession.setOnClickListener {
            startStudySession()
        }

        // [단어 학습 1단계] 발음 듣기 & 설명
        binding.btnTtsEn.setOnClickListener {
            val word = getCurrentStudyWord()
            ttsService.speakEnglish(word.word)
        }

        binding.btnTtsKo.setOnClickListener {
            val word = getCurrentStudyWord()
            ttsService.speakKorean("${word.pronunciation}, 뜻은 ${word.meaning}")
        }

        // [단어 학습 1단계] STT 마이크 발음하기
        binding.btnRecordMic.setOnClickListener {
            checkPermissionAndStartListening()
        }

        // [단어 학습 1단계 -> 2단계 전환] 예문 퍼즐 풀러 가기 버튼
        binding.btnGoToSentenceStep.setOnClickListener {
            showStudySentenceStep()
        }

        // [단어 학습 2단계] 예문 소리 듣기
        binding.btnStudySentenceListen.setOnClickListener {
            val word = getCurrentStudyWord()
            ttsService.speakEnglish(word.exampleEn)
        }

        // [단어 학습 2단계] 예문 다시 풀기
        binding.btnResetStudySentence.setOnClickListener {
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
            clickedChip.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FECACA"))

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

        // DB에 간격 복습 주기 정답 기록
        wordDbHelper.recordWordStudy(word.id, isCorrect = true)

        // 단어 성공 시 보상(게임 시간) 적립
        val rewardResult = rewardManager.addWordReward(rewardState, word.id)
        updateHeaderUI()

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

        // 보너스 시간/코인 추가 적립
        val rewardResult = rewardManager.addSentenceBonusReward(rewardState)
        updateHeaderUI()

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
                        evaluateSpoken(getCurrentStudyWord().word)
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

        if (eval.isSuccess) {
            binding.tvFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))
            ttsService.speakKorean("아주 훌륭해요!")
        } else {
            binding.tvFeedback.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
        }
    }

    private fun showRewardInfoDialog() {
        AlertDialog.Builder(this)
            .setTitle("🛡️ 보상 방어 기제 및 룰")
            .setMessage(
                "• 자정 소멸 룰: 오늘 공부해서 번 시간은 밤 12시가 지나면 사라집니다.\n\n" +
                "• 적립 기준: 평일 단어 1개당 +2분, 주말 단어 1개당 +5분 적립!\n\n" +
                "• 1일 최대 상한(Cap): 평일 최대 90분, 주말 180분 (현재 ${rewardState.todayEarnedMinutes}분 / ${rewardState.todayCapMinutes}분)\n\n" +
                "• 상한 초과분: 시간 대신 코인(+10개)으로 전환됩니다.\n\n" +
                "• 연속 학습(Streak): 3일 연속 달성 시 10분 쿠폰, 7일 연속 달성 시 20분 쿠폰 지급!"
            )
            .setPositiveButton("확인", null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        pendingAutoPlayRunnable?.let { binding.root.removeCallbacks(it) }
        ttsService.shutdown()
        speechRecognizer?.destroy()
    }
}
