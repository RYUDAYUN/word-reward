package com.reward.wordgame.model

/**
 * 12세 인지 발달 및 학업성취도 미달 아동 맞춤형 단어 모델
 * - IPA 발음기호 대신 읽기 쉬운 [한글 발음(pronunciation)] 직관 제공
 * - 시각적 개념 형성을 돕는 [이모지(emoji)]
 * - 일상적인 짧은 초등 수준 예문
 */
data class WordItem(
    val id: Int,
    val word: String,
    val meaning: String,
    val pronunciation: String, // 한글 발음 (예: "엘리펀트")
    val emoji: String,         // 시각 단서 (예: "🐘")
    val category: String,      // 주제 카테고리
    val level: Int,            // 1: 기초, 2: 필수, 3: 탄탄
    val exampleEn: String,
    val exampleKo: String
)
