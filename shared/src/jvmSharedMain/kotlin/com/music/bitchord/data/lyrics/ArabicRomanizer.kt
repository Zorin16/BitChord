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
 * Urdu/Arabic-script romanization with natural Roman Urdu spelling.
 * Urdu script does not write short vowels, so a letter-by-letter map
 * (what ICU does) yields consonant skeletons: محبت -> "mhbt", دل -> "dl".
 * This uses a common lyrics-vocabulary dictionary first, then
 * vowel-insertion rules for unseen words, so محبت -> "mohabbat",
 * دل دھڑکتا ہے -> "dil dharkta hai", تم ہی ہو -> "tum hi ho".
 */
internal object ArabicRomanizer {
    fun romanizeWord(rawWord: String): String {
        val word = normalize(rawWord)
        if (word.isEmpty()) return rawWord
        DICTIONARY[word]?.let { return it }
        // Arabic definite article: العين -> al-ain, الحب -> al-hubb
        if (word.startsWith("ال") && word.length > 3) {
            val rest = word.substring(2)
            val restRoman = DICTIONARY[rest] ?: romanizeByRules(rest)
            return "al-$restRoman"
        }
        // Common Urdu suffixes on a known stem: محبتوں، دلوں، باتیں...
        for ((suffix, romanSuffix) in SUFFIXES) {
            if (word.length > suffix.length + 1 && word.endsWith(suffix)) {
                val stem = word.dropLast(suffix.length)
                val stemRoman = DICTIONARY[stem] ?: continue
                return stemRoman + romanSuffix
            }
        }
        return romanizeByRules(word)
    }

    private fun normalize(word: String): String =
        word
            .replace("ـ", "") // tatweel
            .replace('ك', 'ک')
            .replace('ي', 'ی')
            .replace('ى', 'ی')
            .replace('ة', 'ہ')
            .replace('ؤ', 'و')
            .replace('ئ', 'ی')
            .trim()

    private val SUFFIXES: List<Pair<String, String>> =
        listOf(
            "وں" to "on",
            "یں" to "ein",
            "اں" to "an",
            "ے" to "e",
            "ی" to "i",
        )

    // ------------------------------------------------------------------
    // Rule-based fallback for words outside the dictionary
    // ------------------------------------------------------------------
    private data class Phoneme(
        val text: String,
        val isVowel: Boolean,
    )

    private fun romanizeByRules(word: String): String {
        val phonemes = mutableListOf<Phoneme>()
        var i = 0
        while (i < word.length) {
            val char = word[i]
            val next = word.getOrNull(i + 1)
            // Aspiration digraphs: بھ پھ تھ ٹھ جھ چھ دھ ڈھ ڑھ کھ گھ لھ مھ نھ
            if (next == 'ھ' && char in ASPIRABLE) {
                phonemes += Phoneme(ASPIRABLE.getValue(char), isVowel = false)
                i += 2
                continue
            }
            when (char) {
                'ا', 'آ' -> {
                    val monosyllabic = word.count { it !in VOWEL_LETTERS } <= 2
                    phonemes +=
                        Phoneme(
                            when {
                                i == 0 -> if (char == 'آ') "aa" else "a"
                                i == word.lastIndex -> "a"
                                monosyllabic -> "aa"
                                else -> "a"
                            },
                            isVowel = true,
                        )
                }
                'ع' -> {
                    if (i == 0) phonemes += Phoneme("a", isVowel = true)
                    // medial/final ayn is silent in Roman Urdu (معلوم maloom)
                }
                'و' -> {
                    val prevIsVowel = phonemes.lastOrNull()?.isVowel == true
                    phonemes +=
                        when {
                            prevIsVowel -> Phoneme("w", isVowel = false)
                            i == 0 -> Phoneme("w", isVowel = false)
                            // CوC monosyllable: نور noor, دور door, خون khoon
                            next != null && next !in VOWEL_LETTERS &&
                                word.count { it !in VOWEL_LETTERS } <= 2 ->
                                Phoneme("oo", isVowel = true)
                            else -> Phoneme("o", isVowel = true)
                        }
                }
                'ی' -> {
                    val prevIsVowel = phonemes.lastOrNull()?.isVowel == true
                    phonemes +=
                        when {
                            i == 0 -> Phoneme("y", isVowel = false)
                            prevIsVowel -> Phoneme("y", isVowel = false)
                            next != null && next in VOWEL_LETTERS -> Phoneme("y", isVowel = false)
                            else -> Phoneme("i", isVowel = true)
                        }
                }
                'ے' -> phonemes += Phoneme("e", isVowel = true)
                'ہ' -> {
                    if (i == word.lastIndex && phonemes.isNotEmpty()) {
                        // final ہ is usually -a/-ah: چاہ chah handled by dict;
                        // keep "h" only after a vowel (وہ woh via dict).
                        if (phonemes.last().isVowel) phonemes += Phoneme("h", isVowel = false)
                    } else {
                        phonemes += Phoneme("h", isVowel = false)
                    }
                }
                'ھ' -> phonemes += Phoneme("h", isVowel = false)
                'ں' -> phonemes += Phoneme("n", isVowel = false)
                'ء' -> Unit
                'ّ' -> {
                    // shadda: geminate previous consonant
                    phonemes.lastOrNull()?.takeIf { !it.isVowel }?.let {
                        phonemes += Phoneme(it.text.take(1), isVowel = false)
                    }
                }
                in DIACRITICS -> {
                    val vowel =
                        when (char) {
                            'َ' -> "a"
                            'ِ' -> "i"
                            'ُ' -> "u"
                            'ٰ' -> "a"
                            else -> ""
                        }
                    if (vowel.isNotEmpty()) phonemes += Phoneme(vowel, isVowel = true)
                }
                else -> {
                    CONSONANTS[char]?.let { phonemes += Phoneme(it, isVowel = false) }
                }
            }
            i++
        }
        return insertShortVowels(phonemes)
    }

    /**
     * Urdu omits short vowels; re-insert "a" inside consonant clusters so
     * unseen words stay readable: دھڑکن dh-r-k-n -> "dharkan",
     * محبت m-h-b-t -> "mahabat" (dictionary gives "mohabbat").
     * Clusters of two (nd, st, rk...) are kept when a vowel already
     * precedes them: زندگی z-i-nd-g-i -> "zindagi".
     */
    private fun insertShortVowels(phonemes: List<Phoneme>): String {
        if (phonemes.isEmpty()) return ""
        val out = StringBuilder()
        var consonantsSinceVowel = 0
        phonemes.forEachIndexed { index, phoneme ->
            if (phoneme.isVowel) {
                out.append(phoneme.text)
                consonantsSinceVowel = 0
            } else {
                val nextIsConsonant = phonemes.getOrNull(index + 1)?.isVowel == false
                val atEnd = index == phonemes.lastIndex
                if (consonantsSinceVowel >= 1 && (nextIsConsonant || atEnd) &&
                    !out.endsWith("a")
                ) {
                    // Insert before this consonant when the cluster is
                    // getting long, alternating so CCCC -> CaCCaC.
                    if (consonantsSinceVowel >= 2 || (atEnd && consonantsSinceVowel >= 1 && index >= 2)) {
                        out.append("a")
                        consonantsSinceVowel = 0
                    }
                }
                out.append(phoneme.text)
                consonantsSinceVowel++
                // Word-initial CC with no vowel yet: insert after first
                // consonant when a third consonant follows (mhbt -> mah...).
                if (consonantsSinceVowel == 1 && index == 0 && nextIsConsonant &&
                    phonemes.getOrNull(index + 2)?.isVowel == false &&
                    phonemes.none { it.isVowel }
                ) {
                    out.append("a")
                    consonantsSinceVowel = 0
                }
            }
        }
        var result = out.toString()
        // Final -a from insertion after a single closing consonant reads
        // wrong (dil, not dila) — dictionary covers common cases; trim a
        // trailing inserted vowel pattern CaC at the very end is kept.
        if (result.length > 2 && result.endsWith("aa")) result = result.dropLast(1)
        return result
    }

    private val VOWEL_LETTERS = setOf('ا', 'آ', 'و', 'ی', 'ے', 'ع')
    private val DIACRITICS = setOf('َ', 'ِ', 'ُ', 'ْ', 'ً', 'ٍ', 'ٌ', 'ٰ', 'ٓ', 'ٔ')
    private val ASPIRABLE: Map<Char, String> =
        mapOf(
            'ب' to "bh", 'پ' to "ph", 'ت' to "th", 'ٹ' to "th", 'ج' to "jh",
            'چ' to "chh", 'د' to "dh", 'ڈ' to "dh", 'ڑ' to "rh", 'ک' to "kh",
            'گ' to "gh", 'ل' to "lh", 'م' to "mh", 'ن' to "nh", 'ر' to "rh",
            'س' to "sh", 'و' to "wh", 'ی' to "yh",
        )
    private val CONSONANTS: Map<Char, String> =
        mapOf(
            'ب' to "b", 'پ' to "p", 'ت' to "t", 'ٹ' to "t", 'ث' to "s",
            'ج' to "j", 'چ' to "ch", 'ح' to "h", 'خ' to "kh", 'د' to "d",
            'ڈ' to "d", 'ذ' to "z", 'ر' to "r", 'ڑ' to "r", 'ز' to "z",
            'ژ' to "zh", 'س' to "s", 'ش' to "sh", 'ص' to "s", 'ض' to "z",
            'ط' to "t", 'ظ' to "z", 'غ' to "gh", 'ف' to "f", 'ق' to "q",
            'ک' to "k", 'گ' to "g", 'ل' to "l", 'م' to "m", 'ن' to "n",
        )

    // ------------------------------------------------------------------
    // Common lyrics vocabulary (Urdu first, then Arabic song words).
    // Natural Roman Urdu spelling as people actually write it.
    // ------------------------------------------------------------------
    private val DICTIONARY: Map<String, String> =
        """
        میں=main تم=tum ہم=hum آپ=aap وہ=woh یہ=yeh تو=tu توں=tun مجھے=mujhe تجھے=tujhe
        اسے=use اس=us اسی=usi اسیے=isay ہمیں=hamein تمہیں=tumhein انہیں=unhein مجھ=mujh تجھ=tujh
        میرا=mera میری=meri میرے=mere تیرا=tera تیری=teri تیرے=tere ہمارا=hamara ہماری=hamari
        تمہارا=tumhara تمہاری=tumhari اسکا=uska اسکی=uski اسکے=uske اپنا=apna اپنی=apni اپنے=apne
        ہے=hai ہیں=hain ہو=ho ہوں=hun تھا=tha تھی=thi تھے=the ہوگا=hoga ہوگی=hogi ہونا=hona
        ہوتا=hota ہوتی=hoti ہوتے=hote ہوا=hawa ہوئی=hui ہوئے=hue کر=kar کرے=kare کرو=karo
        کرنا=karna کرتا=karta کرتی=karti کرتے=karte کیا=kya کیوں=kyun کیسے=kaise کیسا=kaisa کیسی=kaisi
        کہاں=kahan یہاں=yahan وہاں=wahan کبھی=kabhi ابھی=abhi کب=kab جب=jab تب=tab اب=ab
        نہیں=nahin نہ=na نا=na بھی=bhi ہی=hi تو=to جو=jo سو=so یا=ya اور=aur
        مگر=magar لیکن=lekin پھر=phir اگر=agar توبھی=tobhi چاہے=chahe شاید=shayad
        کا=ka کی=ki کے=ke کو=ko سے=se نے=ne پر=par میں=mein تک=tak ساتھ=saath
        لیے=liye بغیر=bagair بعد=baad پہلے=pehle اندر=andar باہر=bahar اوپر=oopar نیچے=neeche
        دل=dil جان=jaan محبت=mohabbat پیار=pyaar عشق=ishq چاہت=chahat چاہتا=chahta چاہتی=chahti
        چاہا=chaha چاہوں=chahun چاہیے=chahiye دھڑکن=dharkan دھڑکتا=dharkta دھڑکتی=dharkti
        زندگی=zindagi موت=maut دنیا=duniya جہاں=jahan زمانہ=zamana وقت=waqt لمحہ=lamha
        رات=raat دن=din صبح=subah شام=shaam آج=aaj کل=kal پرسوں=parson ہمیشہ=hamesha
        آنکھ=aankh آنکھیں=aankhein نظر=nazar نگاہ=nigah چہرہ=chehra صورت=soorat
        بال=baal زلف=zulf ہونٹ=hont مسکان=muskaan مسکراہٹ=muskurahat ہنسی=hansi
        آنسو=aansu رونا=rona روتا=rota روتی=roti درد=dard غم=gham خوشی=khushi
        سکون=sukoon چین=chain قرار=qaraar بےقرار=beqaraar بےچین=bechain اداس=udaas
        تنہا=tanha تنہائی=tanhai جدائی=judai وصال=visaal فراق=firaq انتظار=intezaar
        یاد=yaad یادیں=yaadein بھول=bhool بھولنا=bhoolna یادآنا=yaad aana
        خواب=khwab خوابوں=khwabon نیند=neend جاگ=jaag جاگنا=jaagna سویا=soya
        چاند=chaand ستارے=sitare ستارہ=sitara آسمان=asmaan زمین=zameen سورج=sooraj
        روشنی=roshni اندھیرا=andhera نور=noor سایہ=saaya ہوا=hawa بارش=baarish
        بادل=baadal موسم=mausam بہار=bahaar خزاں=khizaan پھول=phool گل=gul
        خوشبو=khushboo رنگ=rang رنگین=rangeen حسین=haseen خوبصورت=khoobsurat
        پیارا=pyaara پیاری=pyaari پیارے=pyaare سندر=sundar مہربان=meharbaan
        دیوانہ=deewana دیوانی=deewani پاگل=paagal عاشق=aashiq معشوق=mashooq
        صنم=sanam جانم=janam جاناں=jaanan دلبر=dilbar دلربا=dilruba محبوب=mehboob
        حبیب=habib ساجن=saajan سجن=sajan پردیسی=pardesi مسافر=musafir راہی=raahi
        راستہ=rasta راہ=raah منزل=manzil سفر=safar چلنا=chalna چل=chal چلے=chale
        آیا=aaya آئی=aayi آئے=aaye آؤ=aao آجا=aaja آجانا=aa jana گیا=gaya
        گئی=gayi گئے=gaye جاؤ=jao جانا=jaana جاتا=jaata جاتی=jaati رہا=raha
        رہی=rahi رہے=rahe رہنا=rehna رہتا=rehta رہتی=rehti ملا=mila ملی=mili
        ملنا=milna ملے=mile ملاقات=mulaqaat دیکھا=dekha دیکھی=dekhi دیکھ=dekh
        دیکھنا=dekhna دیکھتا=dekhta دیکھتی=dekhti سنا=suna سنی=suni سننا=sunna
        بولا=bola بولی=boli بولنا=bolna کہنا=kehna کہا=kaha کہی=kahi کہتا=kehta
        کہتی=kehti سوچا=socha سوچ=soch سوچنا=sochna سمجھا=samjha سمجھ=samajh
        سمجھنا=samajhna جانا=jaana جانتا=jaanta جانتی=jaanti معلوم=maloom خبر=khabar
        بات=baat باتیں=baatein قصہ=qissa کہانی=kahani افسانہ=afsana گیت=geet
        گانا=gaana نغمہ=naghma آواز=aawaaz سر=sur ساز=saaz دھن=dhun تال=taal
        رقص=raqs جھوم=jhoom جھومنا=jhoomna ناچ=naach گائے=gaaye گاتا=gaata
        دلچسپ=dilchasp دلنشین=dilnasheen دلکش=dilkash دلدار=dildaar دلگیر=dilgeer
        قریب=qareeb دور=door پاس=paas نزدیک=nazdeek آہستہ=aahista تیز=tez
        آسان=aasaan مشکل=mushkil ممکن=mumkin ناممکن=namumkin سچ=sach جھوٹ=jhooth
        سچا=sacha جھوٹا=jhootha وفا=wafa بےوفا=bewafa وفادار=wafadaar وعدہ=wada
        قسم=qasam عہد=ahad بھروسا=bharosa اعتبار=aitbaar یقین=yaqeen شک=shak
        گناہ=gunah خطا=khata قصور=qasoor معافی=maafi معاف=maaf سزا=saza
        خدا=khuda اللہ=Allah رب=rab دعا=dua عبادت=ibadat سجدہ=sajda
        قسمت=qismat نصیب=naseeb تقدیر=taqdeer مقدر=muqaddar کرم=karam رحمت=rehmat
        شکر=shukar شکریہ=shukriya مہربانی=meharbani عنایت=inayat کرم=karam
        آگ=aag پانی=paani مٹی=mitti خون=khoon جسم=jism روح=rooh سانس=saans
        دھڑکنیں=dharkanein سینہ=seena گلے=gale بانہوں=baanhon آغوش=aaghosh
        لمس=lams چھونا=chhoona چھوا=chhua تھامنا=thaamna پکڑنا=pakarna
        چھوڑنا=chhorna چھوڑا=chhora روکنا=rokna رکا=ruka ٹھہرنا=theherna
        بڑھنا=barhna گھٹنا=ghatna جلنا=jalna جلتا=jalta جلی=jali بجھنا=bujhna
        چمکنا=chamakna چمکا=chamka دمکنا=damakna مہکنا=mehakna کھلنا=khilna
        کھلا=khila مرجھانا=murjhana بکھرنا=bikharna سمٹنا=simatna ٹوٹنا=tootna
        ٹوٹا=toota جڑنا=jurhna بننا=banna بنا=bana بنی=bani بنایا=banaya
        بگڑنا=bigarna سنورنا=sanwarna بدلنا=badalna بدلا=badla بدلی=badli
        گزرنا=guzarna گزرا=guzra گزری=guzri بیتنا=beetna بیتی=beeti
        ایک=ek ایسا=aisa کیسا=kaisa جیسا=jaisa ویسا=waisa سہانا=suhana سوہنا=sohna ہر=har کوئی=koi کچھ=kuch سب=sab سارا=saara ساری=saari سارے=saare
        ایک=ek دو=do تین=teen چار=chaar پانچ=paanch سو=sau ہزار=hazaar
        پہلا=pehla دوسرا=doosra آخری=aakhri نیا=naya نئی=nayi پرانا=purana
        بڑا=bara بڑی=bari چھوٹا=chhota چھوٹی=chhoti لمبا=lamba اونچا=ooncha
        گہرا=gehra سچا=sacha اچھا=acha اچھی=achi برا=bura بری=buri
        خوب=khoob بہت=bohat زیادہ=zyada کم=kam تھوڑا=thora پورا=poora
        ادھورا=adhoora خالی=khaali بھرا=bhara تنہا=tanha اکیلا=akela
        ساتھیا=saathiya ہمدم=hamdam ہمسفر=hamsafar ہمقدم=hamqadam
        یار=yaar دوست=dost دشمن=dushman رقیب=raqeeb غیر=ghair اپنا=apna
        ماں=maan باپ=baap بھائی=bhai بہن=behan بیٹا=beta بیٹی=beti
        بچہ=bacha بچپن=bachpan جوانی=jawani بڑھاپا=burhapa عمر=umar
        شہر=shehar گاؤں=gaon گھر=ghar دروازہ=darwaza کھڑکی=khirki دیوار=deewaar
        گلی=gali کوچہ=koocha بازار=bazaar محفل=mehfil مجلس=majlis بزم=bazm
        ساقی=saqi جام=jaam شراب=sharaab نشہ=nasha مست=mast مدہوش=madhosh
        ہوش=hosh بےہوش=behosh خمار=khumaar سرور=suroor کیف=kaif
        قیامت=qayamat حشر=hashar جنت=jannat جہنم=jahannum فرشتہ=farishta
        شیطان=shaitaan انسان=insaan آدمی=aadmi عورت=aurat مرد=mard لڑکا=ladka
        لڑکی=ladki حسینہ=haseena مہجبیں=mehjabeen ماہ=maah مہتاب=mehtaab
        آفتاب=aaftaab شمع=shama پروانہ=parwana تتلی=titli پرندہ=parinda
        کوئل=koyal بلبل=bulbul مور=mor ہرن=haran شیر=sher
        دریا=darya سمندر=samandar ساحل=sahil کنارہ=kinara لہر=lehar موج=mauj
        کشتی=kashti پتوار=patwaar ناخدا=naakhuda بھنور=bhanwar طوفان=toofaan
        صحرا=sehra ریگستان=registaan جنگل=jangal پہاڑ=pahaar وادی=waadi
        باغ=baagh چمن=chaman گلشن=gulshan گلزار=gulzaar کلی=kali غنچہ=ghuncha
        خار=khaar کانٹا=kaanta شبنم=shabnam اوس=os قطرہ=qatra بوند=boond
        تڑپنا=tarapna تڑپ=tarap سسکنا=sisakna آہ=aah فریاد=faryaad پکار=pukaar
        صدا=sada گونج=goonj خاموشی=khaamoshi خاموش=khaamosh شور=shor
        زخم=zakham زخمی=zakhi مرہم=marham دوا=dawa شفا=shifa بیمار=beemaar
        تھکا=thaka تھکن=thakan نیند=neend خوابیدہ=khwabeeda بیدار=bedaar
        جاگا=jaaga سویا=soya اٹھا=utha بیٹھا=baitha کھڑا=khara گرا=gira
        سنبھلنا=sambhalna لڑکھڑانا=ladkhadana بہکنا=behekna بھٹکنا=bhatakna
        ڈھونڈنا=dhoondna تلاش=talaash جستجو=justuju آرزو=aarzoo تمنا=tamanna
        خواہش=khwahish طلب=talab چاہ=chah مراد=muraad مقصد=maqsad
        حسرت=hasrat افسوس=afsos پچھتاوا=pachhtawa ندامت=nadamat شرمندگی=sharmindagi
        انا=ana غرور=ghuroor تکبر=takabbur عاجزی=aajzi انکسار=inkisaar
        حبیبی=habibi حبيبي=habibi نور=noor العین=al-ain عين=ain عین=ain
        أنا=ana انا=ana بحبك=bahebak أحبك=uhibbuk حب=hubb قلب=qalb
        روحی=roohi عمري=umri عمری=umri حياتي=hayati حیاتی=hayati
        يا=ya یا=ya ليل=layl لیل=layl نهار=nahar شمس=shams قمر=qamar
        نجم=najm سماء=sama أرض=ard بحر=bahr نهر=nahr ورد=ward
        زهرة=zahra جميل=jameel جميلة=jameela حلو=helw حلوة=helwa
        عيون=uyoon عیون=uyoon وجه=wajh شعر=shaar ضحكة=dahka ابتسامة=ibtisama
        دمعة=dama حزن=huzn فرح=farah سعادة=saada ألم=alam وجع=waja
        شوق=shauq حنين=haneen ذكرى=zikra نسيان=nisyan وداع=wadaa لقاء=liqa
        سلام=salaam أهلا=ahlan مرحبا=marhaba صباح=sabah مساء=masa
        الليلة=al-layla اليوم=al-yawm غدا=ghadan أمس=ams دائما=daiman أبدا=abadan
        معي=maai معاك=maak بدون=bidun عند=ind بين=bayn فوق=fawq تحت=taht
        قريب=qareeb بعيد=baeed هنا=huna هناك=hunak أين=ayn متى=mata كيف=kayf
        لماذا=limaza ماذا=maza من=man ما=ma لا=la لن=lan لم=lam
        """.trimIndent().split(Regex("\\s+")).mapNotNull { entry ->
            val parts = entry.split("=", limit = 2)
            if (parts.size == 2) normalize(parts[0]) to parts[1] else null
        }.toMap()
}
