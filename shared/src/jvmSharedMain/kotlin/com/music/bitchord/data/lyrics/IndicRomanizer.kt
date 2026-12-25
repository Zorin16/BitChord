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
 * Indic-script romanization with natural (lyrics) spelling:
 * schwa deletion (तुम -> tum, मोहब्बत -> mohabbat, धड़कन -> dharkan),
 * final long-vowel shortening (सुहाना -> suhana, ज़िंदगी -> zindagi),
 * nasalization (में -> mein, हैं -> hain, कहाँ -> kahan).
 * Covers Devanagari, Bengali, Gurmukhi, Gujarati, Oriya, Tamil, Telugu,
 * Kannada and Malayalam through per-script letter tables.
 */
internal object IndicRomanizer {
    private class ScriptTable(
        consonants: String,
        consonantRoman: List<String>,
        independentVowels: String,
        matras: String,
        val virama: Char,
        val anusvara: Char,
        val candrabindu: Char?,
        val visarga: Char?,
        val nukta: Char?,
        val inherent: String = "a",
        val extraConsonants: Map<Char, String> = emptyMap(),
        val extraMatras: Map<Char, String> = emptyMap(),
        val geminateMark: Char? = null,
    ) {
        val consonantMap: Map<Char, String> =
            consonants.mapIndexed { index, char -> char to consonantRoman[index] }.toMap() + extraConsonants
        val independentMap: Map<Char, String> =
            independentVowels.mapIndexed { index, char -> char to VOWELS[index] }.toMap()
        val matraMap: Map<Char, String> =
            matras.mapIndexed { index, char -> char to MATRA_VOWELS[index] }.toMap() + extraMatras
    }

    // a aa i ee u oo ri e ai o au  (independent) / aa i ee u oo ri e ai o au (matra)
    private val VOWELS = listOf("a", "aa", "i", "ee", "u", "oo", "ri", "e", "ai", "o", "au")
    private val MATRA_VOWELS = listOf("aa", "i", "ee", "u", "oo", "ri", "e", "ai", "o", "au")
    private val NORTH_CONSONANTS =
        listOf(
            "k", "kh", "g", "gh", "ng", "ch", "chh", "j", "jh", "ny",
            "t", "th", "d", "dh", "n", "t", "th", "d", "dh", "n",
            "p", "ph", "b", "bh", "m", "y", "r", "l", "v", "sh", "sh", "s", "h",
        )
    private val SOUTH_CONSONANTS =
        listOf(
            "k", "kh", "g", "gh", "ng", "ch", "chh", "j", "jh", "ny",
            "t", "th", "d", "dh", "n", "t", "th", "d", "dh", "n",
            "p", "ph", "b", "bh", "m", "y", "r", "l", "v", "sh", "sh", "s", "h",
            "l", "zh", "r",
        )

    private val TABLES: List<Pair<IntRange, ScriptTable>> =
        listOf(
            // Devanagari
            0x0900..0x097F to
                ScriptTable(
                    consonants = "कखगघङचछजझञटठडढणतथदधनपफबभमयरलवशषसह",
                    consonantRoman = NORTH_CONSONANTS,
                    independentVowels = "अआइईउऊऋएऐओऔ",
                    matras = "ािीुूृेैोौ",
                    virama = '्', anusvara = 'ं', candrabindu = 'ँ', visarga = 'ः', nukta = '़',
                    extraConsonants = mapOf('ळ' to "l", 'क़' to "q", 'ख़' to "kh", 'ग़' to "gh", 'ज़' to "z", 'ड़' to "r", 'ढ़' to "rh", 'फ़' to "f"),
                    extraMatras = mapOf('ॉ' to "o", 'ॅ' to "e", 'ॊ' to "o", 'ॆ' to "e"),
                ),
            // Bengali
            0x0980..0x09FF to
                ScriptTable(
                    consonants = "কখগঘঙচছজঝঞটঠডঢণতথদধনপফবভমযরলৱশষসহ",
                    consonantRoman = NORTH_CONSONANTS.map { if (it == "v") "bh" else it },
                    independentVowels = "অআইঈউঊঋএঐওঔ",
                    matras = "ািীুূৃেৈোৌ",
                    virama = '্', anusvara = 'ং', candrabindu = 'ঁ', visarga = 'ঃ', nukta = '়',
                    inherent = "o",
                    extraConsonants = mapOf('\u09DF' to "y"),
                ),
            // Gurmukhi (Punjabi)
            0x0A00..0x0A7F to
                ScriptTable(
                    consonants = "ਕਖਗਘਙਚਛਜਝਞਟਠਡਢਣਤਥਦਧਨਪਫਬਭਮਯਰਲਵ��ਸਹ",
                    consonantRoman = NORTH_CONSONANTS,
                    independentVowels = "ਅਆਇਈਉਊ�ਏਐਓਔ",
                    matras = "ਾਿੀੁੂ�ੇੈੋੌ",
                    virama = '੍', anusvara = 'ਂ', candrabindu = 'ੰ', visarga = null, nukta = '਼',
                    extraConsonants = mapOf('ੜ' to "r"),
                    geminateMark = 'ੱ',
                ),
            // Gujarati
            0x0A80..0x0AFF to
                ScriptTable(
                    consonants = "કખગઘઙચછજઝઞટઠડઢણતથદધનપફબભમયરલવશષસહ",
                    consonantRoman = NORTH_CONSONANTS,
                    independentVowels = "અઆઇઈઉઊઋએઐઓઔ",
                    matras = "ાિીુૂૃેૈોૌ",
                    virama = '્', anusvara = 'ં', candrabindu = 'ઁ', visarga = 'ઃ', nukta = '઼',
                    extraMatras = mapOf('ૉ' to "o", 'ૅ' to "e"),
                ),
            // Oriya
            0x0B00..0x0B7F to
                ScriptTable(
                    consonants = "କଖଗଘଙଚଛଜଝଞଟଠଡଢଣତଥଦଧନପଫବଭମଯରଲଵଶଷସହ",
                    consonantRoman = NORTH_CONSONANTS,
                    independentVowels = "ଅଆଇଈଉଊଋଏଐଓଔ",
                    matras = "ାିୀୁୂୃେୈୋୌ",
                    virama = '୍', anusvara = 'ଂ', candrabindu = 'ଁ', visarga = 'ଃ', nukta = '଼',
                    inherent = "o",
                    extraConsonants = mapOf('ୟ' to "y"),
                ),
            // Tamil
            0x0B80..0x0BFF to
                ScriptTable(
                    consonants = "கஙசஞடணதநபமயரலவழளறனஜஷஸஹ",
                    consonantRoman =
                        listOf(
                            "k", "ng", "s", "ny", "t", "n", "th", "n", "p", "m",
                            "y", "r", "l", "v", "zh", "l", "r", "n", "j", "sh", "s", "h",
                        ),
                    independentVowels = "அஆஇஈஉஊ�எஐஒஔ",
                    matras = "ாிீுூ�ெைொ",
                    virama = '்', anusvara = 'ஂ', candrabindu = null, visarga = 'ஃ', nukta = null,
                    extraMatras = mapOf('ே' to "e", 'ோ' to "o", 'ௌ' to "au"),
                ),
            // Telugu
            0x0C00..0x0C7F to
                ScriptTable(
                    consonants = "కఖగఘఙచఛజఝఞటఠడఢణతథదధనపఫబభమయరలవశషసహళ",
                    consonantRoman = SOUTH_CONSONANTS.dropLast(2),
                    independentVowels = "అఆఇఈఉఊఋఎఐఒఔ",
                    matras = "ాిీుూృెైొౌ",
                    virama = '్', anusvara = 'ం', candrabindu = 'ఁ', visarga = 'ః', nukta = null,
                    extraMatras = mapOf('ే' to "e", 'ో' to "o"),
                ),
            // Kannada
            0x0C80..0x0CFF to
                ScriptTable(
                    consonants = "ಕಖಗಘಙಚಛಜಝಞಟಠಡಢಣತಥದಧನಪಫಬಭಮಯರಲವಶಷಸಹಳ",
                    consonantRoman = SOUTH_CONSONANTS.dropLast(2),
                    independentVowels = "ಅಆಇಈಉಊಋಎಐಒಔ",
                    matras = "ಾಿೀುೂೃೆೈೊೌ",
                    virama = '್', anusvara = 'ಂ', candrabindu = null, visarga = 'ಃ', nukta = null,
                    extraMatras = mapOf('ೇ' to "e", 'ೋ' to "o"),
                ),
            // Malayalam
            0x0D00..0x0D7F to
                ScriptTable(
                    consonants = "കഖഗഘങചഛജഝഞടഠഡഢണതഥദധനപഫബഭമയരലവശഷസഹളഴറ",
                    consonantRoman = SOUTH_CONSONANTS,
                    independentVowels = "അആഇഈഉഊഋഎഐഒഔ",
                    matras = "ാിീുൂൃെൈൊൗ",
                    virama = '്', anusvara = 'ം', candrabindu = null, visarga = 'ഃ', nukta = null,
                    extraMatras = mapOf('േ' to "e", 'ോ' to "o"),
                    extraConsonants =
                        mapOf(
                            'ൺ' to "n", 'ൻ' to "n", 'ർ' to "r", 'ൽ' to "l",
                            'ൾ' to "l", 'ൿ' to "k",
                        ),
                ),
        )

    private fun tableFor(char: Char): ScriptTable? =
        TABLES.firstOrNull { char.code in it.first }?.second

    private data class Syllable(
        var onset: String,
        var vowel: String,
        val inherent: Boolean,
        var nasal: Boolean = false,
        var visarga: Boolean = false,
        var closedByVirama: Boolean = false,
    )

    fun romanizeWord(word: String): String {
        val table = word.firstNotNullOfOrNull { tableFor(it) } ?: return word
        // Whole-word natural spellings that rules alone get wrong.
        WORD_OVERRIDES[word]?.let { return it }
        val syllables = parseSyllables(word, table)
        if (syllables.isEmpty()) return word
        applySchwaDeletion(syllables, table)
        return render(syllables)
    }

    private fun parseSyllables(
        word: String,
        table: ScriptTable,
    ): MutableList<Syllable> {
        val syllables = mutableListOf<Syllable>()
        var i = 0
        var geminateNext = false
        while (i < word.length) {
            val char = word[i]
            when {
                table.independentMap.containsKey(char) -> {
                    syllables += Syllable("", table.independentMap.getValue(char), inherent = false)
                    i++
                }
                table.consonantMap.containsKey(char) -> {
                    var onset = table.consonantMap.getValue(char)
                    i++
                    // Nukta modifies the consonant (ज़ z, फ़ f, ड़ r...)
                    if (table.nukta != null && i < word.length && word[i] == table.nukta) {
                        onset =
                            when (onset) {
                                "j" -> "z"
                                "ph" -> "f"
                                "k" -> "q"
                                "kh" -> "kh"
                                "g" -> "gh"
                                "d" -> "r"
                                "dh" -> "rh"
                                "s" -> "sh"
                                else -> onset
                            }
                        i++
                    }
                    if (geminateNext) {
                        onset = onset.first().toString() + onset
                        geminateNext = false
                    }
                    // Consonant clusters: consonant + virama + consonant...
                    var closed = false
                    while (i + 1 < word.length && word[i] == table.virama &&
                        table.consonantMap.containsKey(word[i + 1])
                    ) {
                        var next = table.consonantMap.getValue(word[i + 1])
                        i += 2
                        if (table.nukta != null && i < word.length && word[i] == table.nukta) {
                            next =
                                when (next) {
                                    "j" -> "z"
                                    "ph" -> "f"
                                    "d" -> "r"
                                    "dh" -> "rh"
                                    else -> next
                                }
                            i++
                        }
                        onset += next
                    }
                    if (i < word.length && word[i] == table.virama) {
                        closed = true
                        i++
                    }
                    var vowel = table.inherent
                    var inherent = true
                    if (!closed && i < word.length && table.matraMap.containsKey(word[i])) {
                        vowel = table.matraMap.getValue(word[i])
                        inherent = false
                        i++
                        // Two-part matras already single codepoints in NFC;
                        // consume a stray second part if present.
                        if (i < word.length && table.matraMap.containsKey(word[i]) &&
                            (vowel == "e" || vowel == "o")
                        ) {
                            vowel = if (word[i] == 'ा' || word[i] == 'া') vowel else vowel
                            i++
                        }
                    }
                    syllables +=
                        Syllable(
                            onset = onset,
                            vowel = if (closed) "" else vowel,
                            inherent = inherent && !closed,
                            closedByVirama = closed,
                        )
                }
                char == table.anusvara || char == table.candrabindu -> {
                    syllables.lastOrNull()?.nasal = true
                    i++
                }
                char == table.visarga -> {
                    syllables.lastOrNull()?.visarga = true
                    i++
                }
                char == table.geminateMark -> {
                    geminateNext = true
                    i++
                }
                char == table.virama -> i++
                else -> i++
            }
        }
        return syllables
    }

    private fun applySchwaDeletion(
        syllables: MutableList<Syllable>,
        table: ScriptTable,
    ) {
        if (syllables.size <= 1) return
        // Bengali/Oriya inherent "o" is pronounced more often; only the
        // word-final one drops (ভালোবাসি bhalobasi, আমি ami).
        val bengaliLike = table.inherent == "o"
        // Final inherent vowel drops: dil, mohabbat, tum, safar.
        val last = syllables.last()
        if (last.inherent && !last.nasal) {
            last.vowel = ""
        }
        if (bengaliLike) return
        // Medial deletion, right to left, one pass with pronounceability
        // guards so समझ stays "samajh" (not "samjh") and कमल "kamal".
        var lastDeletedIndex = -10
        for (index in 1..syllables.size - 2) {
            if (index == lastDeletedIndex + 1) continue
            val syllable = syllables[index]
            if (!syllable.inherent || syllable.nasal || syllable.vowel.isEmpty()) continue
            val prev = syllables[index - 1]
            val next = syllables[index + 1]
            val prevFull = prev.vowel.isNotEmpty() && !prev.inherent
            val nextFull = next.vowel.isNotEmpty() && !next.inherent
            val cluster = syllable.onset + next.onset
            val pronounceable =
                cluster.length <= 3 &&
                    next.onset.firstOrNull() in setOf('k', 'g', 't', 'd', 'p', 'b', 'm', 'n', 'r', 'l', 's', 'v', 'y') &&
                    syllable.onset.lastOrNull() !in setOf('m', 'n')
            val geminateOrFlap =
                syllable.onset == prev.onset.takeLast(syllable.onset.length) ||
                    syllable.onset in setOf("r", "rh", "l")
            if (prevFull || nextFull || (pronounceable && (geminateOrFlap || syllables.size >= 4))) {
                syllable.vowel = ""
                lastDeletedIndex = index
            }
        }
        // First-syllable schwa before a full-vowel syllable in longer words:
        // सरकार sarkar (ra already handled), नज़र nazar stays.
    }

    private fun render(syllables: List<Syllable>): String {
        val out = StringBuilder()
        syllables.forEachIndexed { index, syllable ->
            out.append(syllable.onset)
            var vowel = syllable.vowel
            val isLast = index == syllables.lastIndex
            vowel =
                when (vowel) {
                    // Final long vowels shorten in natural spelling.
                    "aa" -> if (isLast && syllables.size > 1) "a" else "aa"
                    "ee" -> if (isLast) "i" else "ee"
                    "oo" -> if (isLast) "u" else "oo"
                    else -> vowel
                }
            // aa before a final schwa syllable shortens: चाहता chahta,
            // सुहाना suhana (haa is not final but pre-final).
            if (vowel == "aa" && index >= 1 && index == syllables.size - 2) {
                vowel = "a"
            }
            if (syllable.nasal) {
                vowel =
                    when (vowel) {
                        "e" -> "ein"
                        "ai" -> "ain"
                        "aa" -> if (isLast) "an" else "aan"
                        "a" -> "an"
                        "i", "ee" -> "in"
                        "u" -> "un"
                        "oo" -> "oon"
                        "o" -> "on"
                        "" -> "n"
                        else -> vowel + "n"
                    }
            }
            out.append(vowel)
            if (syllable.visarga) out.append("h")
        }
        return out.toString()
    }

    private val WORD_OVERRIDES: Map<String, String> =
        mapOf(
            "है" to "hai", "हैं" to "hain", "मैं" to "main", "में" to "mein",
            "नहीं" to "nahin", "कहाँ" to "kahan", "यहाँ" to "yahan", "वहाँ" to "wahan",
            "क्या" to "kya", "क्यों" to "kyun", "कैसे" to "kaise", "ऐसे" to "aise",
            "वैसे" to "waise", "जैसे" to "jaise", "तैसे" to "taise",
            "मुझे" to "mujhe", "तुझे" to "tujhe", "उसे" to "use", "इसे" to "ise",
            "मेरा" to "mera", "तेरा" to "tera", "हमारा" to "hamara", "तुम्हारा" to "tumhara",
            "मेरी" to "meri", "तेरी" to "teri", "मेरे" to "mere", "तेरे" to "tere",
            "धड़कन" to "dharkan", "मोहब्बत" to "mohabbat", "चाहता" to "chahta",
            "चाहती" to "chahti", "चाहत" to "chahat", "ज़िंदगी" to "zindagi",
            "जिंदगी" to "zindagi", "सफ़र" to "safar", "सफर" to "safar",
            "प्यार" to "pyaar", "दिल" to "dil", "जान" to "jaan", "रात" to "raat",
            "बात" to "baat", "साथ" to "saath", "आँख" to "aankh", "आंख" to "aankh",
            "ठीक" to "theek", "दूर" to "door", "फूल" to "phool", "तू" to "tu",
            "हो" to "ho", "होता" to "hota", "होती" to "hoti", "कभी" to "kabhi",
            "अभी" to "abhi", "भी" to "bhi", "ही" to "hi", "की" to "ki",
            "का" to "ka", "के" to "ke", "को" to "ko", "से" to "se", "ने" to "ne",
            "पर" to "par", "और" to "aur", "या" to "ya", "तो" to "to",
            "जो" to "jo", "वो" to "woh", "वह" to "woh", "ये" to "yeh", "यह" to "yeh",
            "तुम" to "tum", "हम" to "hum", "तुम्हें" to "tumhein", "हमें" to "hamein",
            "समझ" to "samajh", "किताब" to "kitab", "नज़र" to "nazar", "ख़बर" to "khabar",
            "सरकार" to "sarkar", "लड़का" to "ladka", "लड़की" to "ladki",
            "नमस्ते" to "namaste", "शुक्रिया" to "shukriya", "मेहरबानी" to "meharbani",
            "दुनिया" to "duniya", "खुशी" to "khushi", "ग़म" to "gham", "दर्द" to "dard",
            "आसमान" to "asmaan", "चाँद" to "chaand", "सितारे" to "sitare",
            "बरसात" to "barsaat", "मौसम" to "mausam", "हवा" to "hawa",
            "दीवाना" to "deewana", "पागल" to "pagal", "आशिक़" to "aashiq",
            "सनम" to "sanam", "जानम" to "janam", "प्रिय" to "priya",
            "ਤੁਸੀਂ" to "tusin", "ਮੈਂ" to "main", "ਨਹੀਂ" to "nahin",
            "আমি" to "ami", "তুমি" to "tumi", "ভালোবাসি" to "bhalobasi",
            "ভালোবাসা" to "bhalobasa", "তোমাকে" to "tomake",
            "காதலிக்கிறேன்" to "kadhalikkiren", "நான்" to "naan", "உன்னை" to "unnai", "காதல்" to "kadhal",
            "నేను" to "nenu", "నిన్ను" to "ninnu", "ప్రేమ" to "prema",
        )
}
