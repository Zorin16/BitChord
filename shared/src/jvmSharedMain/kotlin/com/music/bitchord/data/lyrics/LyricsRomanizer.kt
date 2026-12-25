/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 *
 * Ported into this BitChord fork (Zorin16/BitChord, by Zayn Stark) from
 * Loda's ArchiveTune fork for offline romanization; logic unchanged.
 */

package com.music.bitchord.data.lyrics

/**
 * Natural-spelling romanization for scripts where ICU "Any-Latin" produces
 * unreadable output for lyrics:
 *  - Urdu/Arabic script: ICU gives a consonant skeleton (محبت -> "mhbt").
 *    Here a common-lyrics dictionary plus vowel-insertion rules give
 *    natural Roman Urdu (محبت -> "mohabbat", دل -> "dil").
 *  - Indic scripts (Devanagari, Gurmukhi, Bengali, Gujarati, Oriya, Tamil,
 *    Telugu, Kannada, Malayalam): ICU keeps every inherent schwa
 *    (तुम -> "tuma", मोहब्बत -> "mohabbata"). Here schwa deletion gives
 *    natural spelling (तुम -> "tum", मोहब्बत -> "mohabbat").
 *  - Cyrillic, Greek, Hebrew, Thai, Armenian, Georgian: letter maps that
 *    keep sounds ICU drops (я -> "ya", not "a").
 *
 * Pure Kotlin (no Android APIs) so it is unit-testable on the JVM.
 * Japanese (Kuromoji), Korean (custom) and Chinese (ICU pinyin) stay in
 * [LyricsUtils]; this object handles everything else token by token so
 * mixed-script lines keep their Latin words untouched.
 */
object LyricsRomanizer {
    enum class Script {
        ARABIC,
        INDIC,
        CYRILLIC,
        GREEK,
        HEBREW,
        THAI,
        ARMENIAN,
        GEORGIAN,
        OTHER,
    }

    fun scriptOf(char: Char): Script? =
        when (char.code) {
            in 0x0600..0x06FF, in 0x0750..0x077F, in 0x08A0..0x08FF, in 0xFB50..0xFDFF, in 0xFE70..0xFEFF -> Script.ARABIC
            in 0x0900..0x097F, in 0x0980..0x09FF, in 0x0A00..0x0A7F, in 0x0A80..0x0AFF,
            in 0x0B00..0x0B7F, in 0x0B80..0x0BFF, in 0x0C00..0x0C7F, in 0x0C80..0x0CFF,
            in 0x0D00..0x0D7F,
            -> Script.INDIC
            in 0x0400..0x04FF, in 0x0500..0x052F -> Script.CYRILLIC
            in 0x0370..0x03FF, in 0x1F00..0x1FFF -> Script.GREEK
            in 0x0590..0x05FF -> Script.HEBREW
            in 0x0E00..0x0E7F -> Script.THAI
            in 0x0530..0x058F -> Script.ARMENIAN
            in 0x10A0..0x10FF, in 0x2D00..0x2D2F -> Script.GEORGIAN
            else -> null
        }

    fun hasScript(
        text: String,
        script: Script,
    ): Boolean = text.any { scriptOf(it) == script }

    /**
     * Romanizes one token (may contain punctuation / mixed scripts).
     * Returns null when nothing in the token belongs to a handled script.
     */
    fun romanizeToken(token: String): String? {
        if (token.none { scriptOf(it) != null }) return null
        val out = StringBuilder()
        var i = 0
        while (i < token.length) {
            val script = scriptOf(token[i])
            if (script == null) {
                out.append(token[i])
                i++
                continue
            }
            var j = i
            while (j < token.length && scriptOf(token[j]) == script) j++
            // Indic runs must not swallow a following virama-linked cluster
            // from another block; blocks are contiguous per script anyway.
            val run = token.substring(i, j)
            out.append(
                when (script) {
                    Script.ARABIC -> ArabicRomanizer.romanizeWord(run)
                    Script.INDIC -> IndicRomanizer.romanizeWord(run)
                    Script.CYRILLIC -> mapLetters(run, CYRILLIC)
                    Script.GREEK -> romanizeGreek(run)
                    Script.HEBREW -> romanizeHebrew(run)
                    Script.THAI -> romanizeThai(run)
                    Script.ARMENIAN -> mapLetters(run, ARMENIAN)
                    Script.GEORGIAN -> mapLetters(run, GEORGIAN)
                    Script.OTHER -> run
                },
            )
            i = j
        }
        return out.toString()
    }

    private fun mapLetters(
        text: String,
        map: Map<Char, String>,
    ): String {
        val out = StringBuilder()
        for (char in text) {
            val mapped = map[char] ?: map[char.lowercaseChar()]
            when {
                mapped == null -> out.append(char)
                char.isUpperCase() && mapped.isNotEmpty() ->
                    out.append(mapped.replaceFirstChar { it.uppercaseChar() })
                else -> out.append(mapped)
            }
        }
        return out.toString()
    }

    // ------------------------------------------------------------------
    // Cyrillic / Armenian / Georgian letter maps
    // ------------------------------------------------------------------
    private val CYRILLIC: Map<Char, String> =
        mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e",
            'ё' to "yo", 'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k",
            'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r",
            'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts",
            'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "",
            'э' to "e", 'ю' to "yu", 'я' to "ya",
            // Ukrainian / Belarusian / Serbian / Macedonian / Bulgarian extras
            'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g", 'ў' to "u",
            'ђ' to "dj", 'ѓ' to "gj", 'є' to "ye", 'ѕ' to "dz", 'ј' to "j",
            'љ' to "lj", 'њ' to "nj", 'ћ' to "c", 'ќ' to "kj", 'џ' to "dzh",
            'ъ' to "", 'ѣ' to "e", 'ѵ' to "i",
        )

    private val ARMENIAN: Map<Char, String> =
        mapOf(
            'ա' to "a", 'բ' to "b", 'գ' to "g", 'դ' to "d", 'ե' to "e", 'զ' to "z",
            'է' to "e", 'ը' to "y", 'թ' to "th", 'ժ' to "zh", 'ի' to "i", 'լ' to "l",
            'խ' to "kh", 'ծ' to "ts", 'կ' to "k", 'հ' to "h", 'ձ' to "dz", 'ղ' to "gh",
            'ճ' to "ch", 'մ' to "m", 'յ' to "y", 'ն' to "n", 'շ' to "sh", 'ո' to "o",
            'չ' to "ch", 'պ' to "p", 'ջ' to "j", 'ռ' to "r", 'ս' to "s", 'վ' to "v",
            'տ' to "t", 'ր' to "r", 'ց' to "ts", 'ւ' to "v", 'փ' to "ph", 'ք' to "q",
            'օ' to "o", 'ֆ' to "f", 'և' to "ev",
        )

    private val GEORGIAN: Map<Char, String> =
        mapOf(
            'ა' to "a", 'ბ' to "b", 'გ' to "g", 'დ' to "d", 'ე' to "e", 'ვ' to "v",
            'ზ' to "z", 'თ' to "t", 'ი' to "i", 'კ' to "k", 'ლ' to "l", 'მ' to "m",
            'ნ' to "n", 'ო' to "o", 'პ' to "p", 'ჟ' to "zh", 'რ' to "r", 'ს' to "s",
            'ტ' to "t", 'უ' to "u", 'ფ' to "p", 'ქ' to "k", 'ღ' to "gh", 'ყ' to "q",
            'შ' to "sh", 'ჩ' to "ch", 'ც' to "ts", 'ძ' to "dz", 'წ' to "ts", 'ჭ' to "ch",
            'ხ' to "kh", 'ჯ' to "j", 'ჰ' to "h",
        )

    // ------------------------------------------------------------------
    // Greek (with digraphs)
    // ------------------------------------------------------------------
    private fun romanizeGreek(text: String): String {
        val lower = text.lowercase()
        val out = StringBuilder()
        var i = 0
        while (i < lower.length) {
            val two = if (i + 1 < lower.length) lower.substring(i, i + 2) else ""
            val digraph =
                when (two) {
                    "ου" -> "ou"
                    "ει", "οι", "υι" -> "i"
                    "αι" -> "e"
                    "αυ" -> "av"
                    "ευ" -> "ev"
                    "ηυ" -> "iv"
                    "μπ" -> if (i == 0) "b" else "mb"
                    "ντ" -> if (i == 0) "d" else "nt"
                    "γκ" -> if (i == 0) "g" else "ng"
                    "τσ" -> "ts"
                    "τζ" -> "tz"
                    "γγ" -> "ng"
                    "γχ" -> "nkh"
                    else -> null
                }
            if (digraph != null) {
                out.append(digraph)
                i += 2
                continue
            }
            val mapped =
                when (lower[i]) {
                    'α', 'ά' -> "a"
                    'β' -> "v"
                    'γ' -> "g"
                    'δ' -> "d"
                    'ε', 'έ' -> "e"
                    'ζ' -> "z"
                    'η', 'ή' -> "i"
                    'θ' -> "th"
                    'ι', 'ί', 'ϊ', 'ΐ' -> "i"
                    'κ' -> "k"
                    'λ' -> "l"
                    'μ' -> "m"
                    'ν' -> "n"
                    'ξ' -> "x"
                    'ο', 'ό' -> "o"
                    'π' -> "p"
                    'ρ' -> "r"
                    'σ', 'ς' -> "s"
                    'τ' -> "t"
                    'υ', 'ύ', 'ϋ', 'ΰ' -> "y"
                    'φ' -> "f"
                    'χ' -> "kh"
                    'ψ' -> "ps"
                    'ω', 'ώ' -> "o"
                    else -> lower[i].toString()
                }
            out.append(mapped)
            i++
        }
        return out.toString()
    }

    // ------------------------------------------------------------------
    // Hebrew (dictionary for common words, letter map + niqqud otherwise)
    // ------------------------------------------------------------------
    private val HEBREW_WORDS: Map<String, String> =
        mapOf(
            "אני" to "ani", "אתה" to "ata", "את" to "at", "הוא" to "hu", "היא" to "hi",
            "אנחנו" to "anachnu", "אוהב" to "ohev", "אוהבת" to "ohevet", "אהבה" to "ahava",
            "אותך" to "otkha", "אותי" to "oti", "לב" to "lev", "לבי" to "libi",
            "שלום" to "shalom", "תודה" to "toda", "לילה" to "layla", "יום" to "yom",
            "שיר" to "shir", "נשמה" to "neshama", "חיים" to "chaim", "עולם" to "olam",
            "תמיד" to "tamid", "ביחד" to "beyachad", "חלום" to "chalom", "אור" to "or",
            "מים" to "mayim", "שמיים" to "shamayim", "אדמה" to "adama", "רוח" to "ruach",
            "אש" to "esh", "יפה" to "yafa", "יפהפה" to "yefefe", "מתוק" to "matok",
            "קרוב" to "karov", "רחוק" to "rachok", "בית" to "bayit", "דרך" to "derech",
            "זמן" to "zman", "רגע" to "rega", "נצח" to "netzach", "אמת" to "emet",
            "שקר" to "sheker", "כאב" to "keev", "דמעות" to "dmaot", "חיוך" to "chiyuch",
            "נשיקה" to "neshika", "חיבוק" to "chibuk", "געגוע" to "gaagua",
        )

    private fun romanizeHebrew(text: String): String {
        HEBREW_WORDS[text]?.let { return it }
        val out = StringBuilder()
        for (char in text) {
            out.append(
                when (char) {
                    'א' -> ""
                    'ב' -> "b"
                    'ג' -> "g"
                    'ד' -> "d"
                    'ה' -> "h"
                    'ו' -> "v"
                    'ז' -> "z"
                    'ח' -> "ch"
                    'ט' -> "t"
                    'י' -> "y"
                    'כ', 'ך' -> "kh"
                    'ל' -> "l"
                    'מ', 'ם' -> "m"
                    'נ', 'ן' -> "n"
                    'ס' -> "s"
                    'ע' -> ""
                    'פ', 'ף' -> "f"
                    'צ', 'ץ' -> "ts"
                    'ק' -> "k"
                    'ר' -> "r"
                    'ש' -> "sh"
                    'ת' -> "t"
                    // niqqud vowel points
                    'ַ', 'ָ' -> "a"
                    'ֶ', 'ֵ' -> "e"
                    'ִ' -> "i"
                    'ֹ' -> "o"
                    'ֻ' -> "u"
                    'ְ' -> ""
                    else -> char.toString()
                },
            )
        }
        return out.toString()
    }

    // ------------------------------------------------------------------
    // Thai (initial/final consonant + vowel sign syllable romanization)
    // ------------------------------------------------------------------
    private val THAI_WORDS: Map<String, String> =
        mapOf(
            "ฉัน" to "chan", "ผม" to "phom", "เธอ" to "thoe", "รัก" to "rak",
            "ตลอดไป" to "talot pai", "ตลอด" to "talot", "ไป" to "pai", "ใจ" to "chai",
            "หัวใจ" to "huachai", "คิดถึง" to "khit thueng", "ฝัน" to "fan",
            "ดาว" to "dao", "จันทร์" to "chan", "พระจันทร์" to "phra chan",
            "แสง" to "saeng", "คืน" to "khuen", "วัน" to "wan", "พรุ่งนี้" to "phrung ni",
            "วันนี้" to "wan ni", "เมื่อวาน" to "muea wan", "เสมอ" to "samoe",
            "ตลอดกาล" to "talot kan", "นิรันดร์" to "niran", "ชีวิต" to "chiwit",
            "โลก" to "lok", "ท้องฟ้า" to "thong fa", "ทะเล" to "thale",
            "ฝน" to "fon", "ลม" to "lom", "ไฟ" to "fai", "น้ำ" to "nam",
            "สวย" to "suai", "งาม" to "ngam", "หวาน" to "wan", "อบอุ่น" to "op un",
            "เหงา" to "ngao", "เศร้า" to "sao", "สุข" to "suk", "ทุกข์" to "thuk",
            "เพลง" to "phleng", "เสียง" to "siang", "คำ" to "kham", "สัญญา" to "sanya",
            "รอ" to "ro", "คอย" to "khoi", "กลับ" to "klap", "มา" to "ma",
            "อยู่" to "yu", "เป็น" to "pen", "ไม่" to "mai", "ใช่" to "chai",
            "และ" to "lae", "กับ" to "kap", "ของ" to "khong", "ใน" to "nai",
            "ที่" to "thi", "นี้" to "ni", "นั้น" to "nan", "อะไร" to "arai",
            "ทำไม" to "thammai", "เมื่อไหร่" to "muea rai", "ที่ไหน" to "thi nai",
            "ขอบคุณ" to "khop khun", "สวัสดี" to "sawatdi", "ลาก่อน" to "la kon",
        )

    private fun romanizeThai(text: String): String {
        THAI_WORDS[text]?.let { return it }
        // Greedy longest dictionary match, else per-syllable fallback.
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            var matched: Pair<Int, String>? = null
            for (len in minOf(10, text.length - i) downTo 2) {
                val candidate = text.substring(i, i + len)
                THAI_WORDS[candidate]?.let {
                    matched = len to it
                }
                if (matched != null) break
            }
            if (matched != null) {
                if (out.isNotEmpty() && !out.endsWith(" ")) out.append(" ")
                out.append(matched.second)
                i += matched.first
                continue
            }
            val syllable = thaiSyllableAt(text, i)
            if (syllable == null) {
                i++
            } else {
                out.append(syllable.first)
                i += syllable.second
            }
        }
        return out.toString().trim()
    }

    private val THAI_INITIAL: Map<Char, String> =
        mapOf(
            'ก' to "k", 'ข' to "kh", 'ฃ' to "kh", 'ค' to "kh", 'ฅ' to "kh", 'ฆ' to "kh",
            'ง' to "ng", 'จ' to "ch", 'ฉ' to "ch", 'ช' to "ch", 'ซ' to "s", 'ฌ' to "ch",
            'ญ' to "y", 'ฎ' to "d", 'ฏ' to "t", 'ฐ' to "th", 'ฑ' to "th", 'ฒ' to "th",
            'ณ' to "n", 'ด' to "d", 'ต' to "t", 'ถ' to "th", 'ท' to "th", 'ธ' to "th",
            'น' to "n", 'บ' to "b", 'ป' to "p", 'ผ' to "ph", 'ฝ' to "f", 'พ' to "ph",
            'ฟ' to "f", 'ภ' to "ph", 'ม' to "m", 'ย' to "y", 'ร' to "r", 'ล' to "l",
            'ว' to "w", 'ศ' to "s", 'ษ' to "s", 'ส' to "s", 'ห' to "h", 'ฬ' to "l",
            'อ' to "", 'ฮ' to "h",
        )
    private val THAI_FINAL: Map<Char, String> =
        mapOf(
            'ก' to "k", 'ข' to "k", 'ค' to "k", 'ฆ' to "k", 'ง' to "ng",
            'จ' to "t", 'ช' to "t", 'ซ' to "t", 'ฌ' to "t", 'ฎ' to "t", 'ฏ' to "t",
            'ฐ' to "t", 'ฑ' to "t", 'ฒ' to "t", 'ด' to "t", 'ต' to "t", 'ถ' to "t",
            'ท' to "t", 'ธ' to "t", 'ศ' to "t", 'ษ' to "t", 'ส' to "t",
            'ญ' to "n", 'ณ' to "n", 'น' to "n", 'ร' to "n", 'ล' to "n", 'ฬ' to "n",
            'บ' to "p", 'ป' to "p", 'พ' to "p", 'ฟ' to "p", 'ภ' to "p",
            'ม' to "m", 'ย' to "i", 'ว' to "o",
        )

    /** Returns romanized syllable + chars consumed, or null. */
    private fun thaiSyllableAt(
        text: String,
        start: Int,
    ): Pair<String, Int>? {
        var i = start
        var preVowel = ""
        if (text[i] in "เแโใไ") {
            preVowel =
                when (text[i]) {
                    'เ' -> "e"
                    'แ' -> "ae"
                    'โ' -> "o"
                    'ใ', 'ไ' -> "ai"
                    else -> ""
                }
            i++
            if (i >= text.length) return preVowel to 1
        }
        val initial = THAI_INITIAL[text[i]] ?: return null
        i++
        // Cluster second consonant (กร, ปร, ทร...)
        var cluster = ""
        if (i < text.length && text[i] in "รลว" && preVowel.isEmpty()) {
            cluster = THAI_INITIAL[text[i]] ?: ""
            i++
        }
        var vowel = preVowel
        var toneSkipped = false
        while (i < text.length) {
            when (text[i]) {
                'ะ' -> { vowel = "a"; i++ }
                'ั' -> { vowel = "a"; i++ }
                'า' -> { vowel = "a"; i++ }
                'ิ' -> { vowel = "i"; i++ }
                'ี' -> { vowel = "i"; i++ }
                'ึ' -> { vowel = "ue"; i++ }
                'ื' -> { vowel = "ue"; i++ }
                'ุ' -> { vowel = "u"; i++ }
                'ู' -> { vowel = "u"; i++ }
                '็' -> { i++ }
                '่', '้', '๊', '๋' -> { toneSkipped = true; i++ }
                '์' -> { i++; return (initial + cluster) to (i - start) }
                'ำ' -> { vowel = "am"; i++ }
                else -> break
            }
        }
        if (vowel.isEmpty()) vowel = "a"
        var final = ""
        if (i < text.length && THAI_FINAL.containsKey(text[i])) {
            // Final only if what follows cannot start a new syllable with it
            // as initial+vowel; simple heuristic: take it when next char is
            // end, tone/pre-vowel, or another consonant.
            val next = text.getOrNull(i + 1)
            if (next == null || next in "เแโใไ" || THAI_INITIAL.containsKey(next)) {
                final = THAI_FINAL[text[i]] ?: ""
                i++
                while (i < text.length && text[i] in "่้๊๋") i++
            }
        }
        @Suppress("UNUSED_EXPRESSION")
        toneSkipped
        return (initial + cluster + vowel + final) to (i - start)
    }
}
