package com.reward.wordgame.service

import java.util.Locale

/**
 * 초등·12세 아동의 파닉스(음소-철자 대응) 학습을 돕는 음절 분절 및 묵음 안내 도우미
 * - 한글 발음에 과도하게 의존하지 않고 영어 철자 자체를 소리 덩어리로 읽는 습관 형성
 */
object PhonicsHelper {

    data class PhonicsGuide(
        val syllableDisplay: String,
        val silentLettersHint: String? = null
    )

    // 초등 필수 묵음·불규칙 분절 사전
    private val SPECIAL_GUIDES: Map<String, PhonicsGuide> = mapOf(
        "knife" to PhonicsGuide("(k)nife", "묵음: k (나이프)"),
        "knee" to PhonicsGuide("(k)nee", "묵음: k (니)"),
        "know" to PhonicsGuide("(k)now", "묵음: k (노우)"),
        "knight" to PhonicsGuide("(k)night", "묵음: k, gh (나이트)"),
        "knock" to PhonicsGuide("(k)nock", "묵음: k (낙)"),
        "write" to PhonicsGuide("(w)rite", "묵음: w (라이트)"),
        "wrong" to PhonicsGuide("(w)rong", "묵음: w (롱)"),
        "wrap" to PhonicsGuide("(w)rap", "묵음: w (랩)"),
        "wrist" to PhonicsGuide("(w)rist", "묵음: w (리스트)"),
        "hour" to PhonicsGuide("(h)our", "묵음: h (아워)"),
        "honest" to PhonicsGuide("(h)on · est", "묵음: h (어니스트)"),
        "ghost" to PhonicsGuide("g(h)ost", "묵음: h (고스트)"),
        "climb" to PhonicsGuide("clim(b)", "묵음: b (클라임)"),
        "thumb" to PhonicsGuide("thum(b)", "묵음: b (썸)"),
        "lamb" to PhonicsGuide("lam(b)", "묵음: b (램)"),
        "comb" to PhonicsGuide("com(b)", "묵음: b (코움)"),
        "island" to PhonicsGuide("i(s) · land", "묵음: s (아일랜드)"),
        "listen" to PhonicsGuide("lis · (t)en", "묵음: t (리슨)"),
        "castle" to PhonicsGuide("cas · (t)le", "묵음: t (캐슬)"),
        "whistle" to PhonicsGuide("whis · (t)le", "묵음: t (휘슬)"),
        "often" to PhonicsGuide("of · (t)en", "묵음: t (오픈)"),
        "sword" to PhonicsGuide("s(w)ord", "묵음: w (소드)"),
        "answer" to PhonicsGuide("an · s(w)er", "묵음: w (앤서)"),
        "two" to PhonicsGuide("t(w)o", "묵음: w (투)"),
        "wednesday" to PhonicsGuide("Wed · (nes) · day", "묵음: d (웬즈데이)"),
        "autumn" to PhonicsGuide("au · tum(n)", "묵음: n (오텀)"),
        "walk" to PhonicsGuide("wa(l)k", "묵음: l (워크)"),
        "talk" to PhonicsGuide("ta(l)k", "묵음: l (토크)"),
        "chalk" to PhonicsGuide("cha(l)k", "묵음: l (초크)"),
        "calm" to PhonicsGuide("ca(l)m", "묵음: l (캄)"),
        "half" to PhonicsGuide("ha(l)f", "묵음: l (해프)"),
        "light" to PhonicsGuide("li(gh)t", "묵음: gh (라이트)"),
        "night" to PhonicsGuide("ni(gh)t", "묵음: gh (나이트)"),
        "right" to PhonicsGuide("ri(gh)t", "묵음: gh (라이트)"),
        "bright" to PhonicsGuide("bri(gh)t", "묵음: gh (브라이트)"),
        "eight" to PhonicsGuide("ei(gh)t", "묵음: gh (에이트)"),
        "high" to PhonicsGuide("hi(gh)", "묵음: gh (하이)"),
        "through" to PhonicsGuide("throu(gh)", "묵음: gh (스루)"),
        "straight" to PhonicsGuide("strai(gh)t", "묵음: gh (스트레이트)"),
        "daughter" to PhonicsGuide("dau(gh) · ter", "묵음: gh (도터)"),
        "neighbor" to PhonicsGuide("nei(gh) · bor", "묵음: gh (네이버)"),
        "sign" to PhonicsGuide("si(g)n", "묵음: g (사인)"),
        "scissors" to PhonicsGuide("s(c)is · sors", "묵음: c (시저스)"),
        "science" to PhonicsGuide("s(c)i · ence", "묵음: c (사이언스)"),
        "muscle" to PhonicsGuide("mus · (c)le", "묵음: c (머슬)"),
        "guess" to PhonicsGuide("g(u)ess", "묵음: u (게스)"),
        "guitar" to PhonicsGuide("g(u)i · tar", "묵음: u (기타)"),
        "build" to PhonicsGuide("b(u)ild", "묵음: u (빌드)"),
        "tongue" to PhonicsGuide("ton(gue)", "끝소리: 텅"),
        "elephant" to PhonicsGuide("el · e · phant", "ph → [f] 소리"),
        "dolphin" to PhonicsGuide("dol · phin", "ph → [f] 소리"),
        "phone" to PhonicsGuide("phone", "ph → [f] 소리"),
        "photo" to PhonicsGuide("pho · to", "ph → [f] 소리"),
        "alphabet" to PhonicsGuide("al · pha · bet", "ph → [f] 소리"),
        "laugh" to PhonicsGuide("laugh", "gh → [f] 소리 (래프)"),
        "enough" to PhonicsGuide("e · nough", "gh → [f] 소리 (이너프)"),
        "rough" to PhonicsGuide("rough", "gh → [f] 소리 (러프)"),
        "school" to PhonicsGuide("s · chool", "ch → [k] 소리"),
        "stomach" to PhonicsGuide("stom · ach", "ch → [k] 소리 (스터먹)"),
        "butterfly" to PhonicsGuide("but · ter · fly"),
        "strawberry" to PhonicsGuide("straw · ber · ry"),
        "watermelon" to PhonicsGuide("wa · ter · mel · on"),
        "hamburger" to PhonicsGuide("ham · bur · ger"),
        "chocolate" to PhonicsGuide("choc · o · late"),
        "vegetable" to PhonicsGuide("veg · e · ta · ble"),
        "dinosaur" to PhonicsGuide("di · no · saur"),
        "kangaroo" to PhonicsGuide("kan · ga · roo"),
        "octopus" to PhonicsGuide("oc · to · pus"),
        "umbrella" to PhonicsGuide("um · brel · la"),
        "hospital" to PhonicsGuide("hos · pi · tal"),
        "library" to PhonicsGuide("li · brar · y"),
        "computer" to PhonicsGuide("com · pu · ter"),
        "tomorrow" to PhonicsGuide("to · mor · row"),
        "yesterday" to PhonicsGuide("yes · ter · day"),
        "afternoon" to PhonicsGuide("af · ter · noon"),
        "beautiful" to PhonicsGuide("beau · ti · ful"),
        "different" to PhonicsGuide("dif · fer · ent"),
        "important" to PhonicsGuide("im · por · tant"),
        "celebrate" to PhonicsGuide("cel · e · brate"),
        "exercise" to PhonicsGuide("ex · er · cise"),
        "medicine" to PhonicsGuide("med · i · cine"),
        "adventure" to PhonicsGuide("ad · ven · ture"),
        "remember" to PhonicsGuide("re · mem · ber"),
        "understand" to PhonicsGuide("un · der · stand"),
        "firefighter" to PhonicsGuide("fire · fight · er"),
        "skateboard" to PhonicsGuide("skate · board"),
        "playground" to PhonicsGuide("play · ground"),
        "toothbrush" to PhonicsGuide("tooth · brush"),
        "toothpaste" to PhonicsGuide("tooth · paste"),
        "sunglasses" to PhonicsGuide("sun · glass · es"),
        "supermarket" to PhonicsGuide("su · per · mar · ket"),
        "basketball" to PhonicsGuide("bas · ket · ball"),
        "motorcycle" to PhonicsGuide("mo · tor · cy · cle"),
        "helicopter" to PhonicsGuide("hel · i · cop · ter"),
        "submarine" to PhonicsGuide("sub · ma · rine"),
        "ambulance" to PhonicsGuide("am · bu · lance"),
        "restaurant" to PhonicsGuide("res · tau · rant"),
        "apartment" to PhonicsGuide("a · part · ment"),
        "community" to PhonicsGuide("com · mu · ni · ty"),
        "volunteer" to PhonicsGuide("vol · un · teer"),
        "tradition" to PhonicsGuide("tra · di · tion", "-tion → [션]"),
        "pollution" to PhonicsGuide("pol · lu · tion", "-tion → [션]"),
        "vacation" to PhonicsGuide("va · ca · tion", "-tion → [션]"),
        "station" to PhonicsGuide("sta · tion", "-tion → [션]"),
        "question" to PhonicsGuide("ques · tion", "-tion → [천]"),
        "mission" to PhonicsGuide("mis · sion", "-sion → [션]"),
        "treasure" to PhonicsGuide("trea · sure", "-sure → [저]"),
        "picture" to PhonicsGuide("pic · ture", "-ture → [처]"),
        "nature" to PhonicsGuide("na · ture", "-ture → [처]"),
        "future" to PhonicsGuide("fu · ture", "-ture → [처]"),
        "culture" to PhonicsGuide("cul · ture", "-ture → [처]")
    )

    private val VOWELS = setOf('a', 'e', 'i', 'o', 'u', 'y')
    private val BLENDS = setOf(
        "bl", "br", "ch", "cl", "cr", "dr", "fl", "fr", "gl", "gr",
        "ph", "pl", "pr", "sc", "sh", "sk", "sl", "sm", "sn", "sp",
        "st", "sw", "th", "tr", "tw", "wh", "wr", "ck", "ng", "qu"
    )

    fun getGuide(word: String): PhonicsGuide {
        val trimmed = word.trim()
        val key = trimmed.lowercase(Locale.US)
        SPECIAL_GUIDES[key]?.let { return it }

        // 복합어/구(공백·하이픈 포함)는 각 단어별로 분절
        if (trimmed.contains(" ") || trimmed.contains("-")) {
            val sep = if (trimmed.contains("-")) "-" else " "
            val parts = trimmed.split(sep).filter { it.isNotBlank() }
            val splitParts = parts.map { part ->
                SPECIAL_GUIDES[part.lowercase(Locale.US)]?.syllableDisplay ?: syllabifySingleWord(part)
            }
            return PhonicsGuide(splitParts.joinToString("  $sep  "))
        }

        val hint = detectPatternHint(key)
        return PhonicsGuide(syllabifySingleWord(trimmed), hint)
    }

    private fun detectPatternHint(lower: String): String? {
        return when {
            lower.endsWith("tion") -> "-tion → [션]"
            lower.endsWith("sion") -> "-sion → [션/전]"
            lower.endsWith("ture") && lower.length > 4 -> "-ture → [처]"
            lower.startsWith("kn") && lower.length > 3 -> "묵음: k"
            lower.startsWith("wr") && lower.length > 3 -> "묵음: w"
            lower.contains("ph") -> "ph → [f] 소리"
            lower.contains("sh") -> "sh → [쉬] 소리"
            lower.contains("ch") -> "ch → [취] 소리"
            lower.contains("th") -> "th → 혀끝 살짝 물고 발음"
            else -> null
        }
    }

    /**
     * 단순 규칙 기반 영어 음절 분절 (초등 단어용)
     */
    internal fun syllabifySingleWord(word: String): String {
        val lower = word.lowercase(Locale.US)
        if (word.length <= 4) return word

        // 모음 그룹(연속 모음 덩어리) 인덱스 찾기
        val vowelGroups = mutableListOf<IntRange>()
        var i = 0
        while (i < lower.length) {
            if (lower[i] in VOWELS) {
                val start = i
                while (i + 1 < lower.length && lower[i + 1] in VOWELS) {
                    i++
                }
                vowelGroups.add(start..i)
            }
            i++
        }

        // 끝의 묵음 e 제거 (예: make, cake, smile -> 1음절, table/apple의 -le는 유지)
        if (vowelGroups.size > 1) {
            val last = vowelGroups.last()
            if (last.first == lower.lastIndex && lower.last() == 'e' && !lower.endsWith("le")) {
                vowelGroups.removeAt(vowelGroups.lastIndex)
            }
        }

        if (vowelGroups.size <= 1) return word

        val cutPoints = mutableListOf<Int>()
        for (g in 0 until vowelGroups.size - 1) {
            val leftEnd = vowelGroups[g].last
            val rightStart = vowelGroups[g + 1].first
            val consonantsBetween = rightStart - leftEnd - 1

            val cut = when {
                consonantsBetween <= 0 -> rightStart
                consonantsBetween == 1 -> leftEnd + 1 // V · CV
                consonantsBetween == 2 -> {
                    val pair = lower.substring(leftEnd + 1, rightStart)
                    if (pair in BLENDS) leftEnd + 1 else leftEnd + 2 // VC · CV
                }
                else -> {
                    val tailPair = lower.substring(rightStart - 2, rightStart)
                    if (tailPair in BLENDS) rightStart - 2 else leftEnd + 2
                }
            }
            if (cut in 1 until word.length) {
                cutPoints.add(cut)
            }
        }

        if (cutPoints.isEmpty()) return word

        val parts = mutableListOf<String>()
        var prev = 0
        for (cut in cutPoints) {
            if (cut > prev) {
                parts.add(word.substring(prev, cut))
                prev = cut
            }
        }
        if (prev < word.length) {
            parts.add(word.substring(prev))
        }
        return parts.joinToString(" · ")
    }
}
