package com.reward.wordgame.service

import android.content.Context
import android.speech.tts.TextToSpeech
import com.reward.wordgame.model.LogLevel
import java.util.*

/**
 * 12세 인지 맞춤형 네이티브 Android TextToSpeech 엔진
 * - 조카가 또박또박 따라 들을 수 있도록 0.85f의 느린 템포 적용
 * - 영어 원어민 발음 및 한글 설명 오디오 지원
 */
class AndroidTTSService(context: Context, onReady: (() -> Unit)? = null) {

    private var tts: TextToSpeech? = null
    private var isReady = false

    private var pendingSpeech: Pair<String, Boolean>? = null // (text, isEnglish)

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val langResult = tts?.setLanguage(Locale.US)
                if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    AppLogger.logSystem(LogLevel.WARN, "TTS_LANG_UNSUPPORTED", "영어 US TTS 언어 팩 미설치 또는 지원 불가")
                }
                tts?.setSpeechRate(0.85f) // 12살 학습 성취도 고려한 천천히 또박또박 발음
                tts?.setPitch(1.05f)
                isReady = true
                pendingSpeech?.let { (pendingText, isEnglish) ->
                    if (isEnglish) speakEnglish(pendingText) else speakKorean(pendingText)
                    pendingSpeech = null
                }
                onReady?.invoke()
            } else {
                AppLogger.logSystem(LogLevel.ERROR, "TTS_INIT_FAILED", "TTS 초기화 실패 (status code: $status)")
            }
        }
    }

    fun speakEnglish(text: String) {
        if (!isReady) {
            pendingSpeech = Pair(text, true)
            return
        }
        tts?.language = Locale.US
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "tts_en")
    }

    fun speakKorean(text: String) {
        if (!isReady) {
            pendingSpeech = Pair(text, false)
            return
        }
        tts?.language = Locale.KOREA
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "tts_ko")
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        pendingSpeech = null
    }
}
