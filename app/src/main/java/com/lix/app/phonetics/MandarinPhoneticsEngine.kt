package com.lix.app.phonetics

import java.io.BufferedReader
import java.text.Normalizer

data class MandarinSyllable(
    val hanzi: String,
    val basePinyin: String,
    val surfacePinyin: String,
    val baseTone: Int,
    val surfaceTone: Int,
    val isHalfThird: Boolean,
    val orthographyWarning: String? = null,
)

data class MandarinWord(
    val syllables: List<MandarinSyllable>,
    val trailingPunctuation: String = "",
) {
    val hanzi: String get() = syllables.joinToString("") { it.hanzi }
    val surfacePinyin: String get() = syllables.joinToString(" ") { it.surfacePinyin }
}

sealed interface AnnotatedSegment {
    data class PlainText(val text: String) : AnnotatedSegment
    data class MandarinRun(
        val words: List<MandarinWord>,
    ) : AnnotatedSegment {
        val syllables: List<MandarinSyllable> get() = words.flatMap { it.syllables }
        val hanzi: String get() = syllables.joinToString("") { it.hanzi }
        val surfacePinyin: String get() = syllables.joinToString(" ") { it.surfacePinyin }
        val citationPinyin: String get() = syllables.joinToString(" ") { it.basePinyin }
        val warnings: List<String> get() = syllables.mapNotNull { it.orthographyWarning }.distinct()
    }
}

/**
 * Pure Kotlin word-level Mandarin Hanzi-to-Pinyin segmenter with deterministic connected-speech
 * tone-sandhi rules (3+3, half-third, 不, 一), word boundary preservation for clean UI wrapping,
 * attached trailing punctuation, and Bassetti (2007) omitted-vowel warnings.
 */
class MandarinPhoneticsEngine(
    private val lexicon: Map<String, String>,
) {
    private val maxWordLen: Int = lexicon.keys.maxOfOrNull { it.length }?.coerceAtMost(4) ?: 1

    fun containsHanzi(text: String): Boolean = text.any { it.isCjkIdeograph() }

    /**
     * Segments mixed-language text into plain text runs and word-grouped Mandarin runs,
     * attaching immediately following punctuation onto the last Mandarin word so punctuation
     * never wraps onto an orphan line.
     */
    fun annotate(text: String): List<AnnotatedSegment> {
        if (text.isEmpty()) return emptyList()
        val segments = mutableListOf<AnnotatedSegment>()
        val plainBuf = StringBuilder()
        var i = 0

        while (i < text.length) {
            if (!text[i].isCjkIdeograph()) {
                plainBuf.append(text[i])
                i += 1
                continue
            }

            if (plainBuf.isNotEmpty()) {
                segments.add(AnnotatedSegment.PlainText(plainBuf.toString()))
                plainBuf.clear()
            }

            val runStart = i
            while (i < text.length && text[i].isCjkIdeograph()) {
                i += 1
            }
            val hanziRun = text.substring(runStart, i)

            // Attach immediately following sentence/clause punctuation to the final Mandarin word.
            val punctStart = i
            while (i < text.length && text[i].isAttachablePunctuation()) {
                i += 1
            }
            val trailingPunct = text.substring(punctStart, i)

            val rawWords = segmentHanziIntoWords(hanziRun)
            val flatRaw = rawWords.flatMap { it }
            val sandhiSyllables = applyToneSandhi(flatRaw)

            val words = mutableListOf<MandarinWord>()
            var cursor = 0
            rawWords.forEachIndexed { wordIdx, group ->
                val slice = sandhiSyllables.subList(cursor, cursor + group.size)
                cursor += group.size
                val punct = if (wordIdx == rawWords.lastIndex) trailingPunct else ""
                words.add(MandarinWord(syllables = slice, trailingPunctuation = punct))
            }
            segments.add(AnnotatedSegment.MandarinRun(words))
        }

        if (plainBuf.isNotEmpty()) {
            segments.add(AnnotatedSegment.PlainText(plainBuf.toString()))
        }
        return segments
    }

    /** Strips punctuation and whitespace, returning only contiguous CJK ideographs for deterministic diffing. */
    fun extractHanziOnly(text: String): String =
        buildString {
            for (ch in text) {
                if (ch.isCjkIdeograph()) append(ch)
            }
        }

    /** Converts Mandarin text to lowercase space-separated toneless Pinyin for fallback phonetic comparison. */
    fun toTonelessPinyin(text: String): String {
        val runs = annotate(text).filterIsInstance<AnnotatedSegment.MandarinRun>()
        return runs.flatMap { it.syllables }
            .joinToString(" ") { stripToneMarks(it.basePinyin).lowercase() }
    }

    /**
     * Keep Hanzi literal and split Pinyin only when the entire written word can be syllabified.
     * Empty units separate clauses. Non-Pinyin words remain as one opaque unit.
     */
    internal fun matchingUnits(text: String): List<String> {
        val normalized = stripToneMarks(Normalizer.normalize(text.lowercase(), Normalizer.Form.NFC))
            .replace("u:", "ü").replace('v', 'ü')
        return buildList {
            var boundary = false
            for (match in MATCH_UNIT.findAll(normalized)) {
                val word = match.value
                if (word[0].isWhitespace()) continue
                if (!word[0].isLetterOrDigit()) {
                    if (word.length == 1 && word[0] in "'’-" &&
                        normalized.getOrNull(match.range.first - 1)?.let { it in 'a'..'z' || it in "ü012345" } == true &&
                        normalized.getOrNull(match.range.last + 1)?.let { it in 'a'..'z' || it == 'ü' } == true
                    ) continue
                    boundary = isNotEmpty()
                    continue
                }
                if (boundary) add("")
                boundary = false
                if (word[0].isCjkIdeograph() || !appendPinyinSyllables(word, this)) add(word)
            }
        }
    }

    internal fun isPinyinSyllable(unit: String): Boolean = unit in PINYIN_SYLLABLES

    /** Returns true when [text] syllabifies completely into valid Mandarin Pinyin syllables. */
    fun isPinyinText(text: String): Boolean {
        val units = matchingUnits(text)
        return units.isNotEmpty() && units.all { it.isNotEmpty() && isPinyinSyllable(it) }
    }

    /** Align the authored pronunciation with the Hanzi, using the lexicon to resolve ambiguity. */
    internal fun matchingReading(hanzi: String, phonetic: String): List<String> {
        val written = matchingUnits(phonetic)
        if (written.isEmpty()) return emptyList()
        if (written.size == hanzi.length && written.all(::isPinyinSyllable)) return written
        val known = segmentHanziIntoWords(hanzi).flatMap { word ->
            word.map { it.rawBase.replace('v', 'ü') }
        }
        return known.takeIf {
            it.all(::isPinyinSyllable) && it.joinToString("") == written.joinToString("")
        }.orEmpty()
    }

    private fun appendPinyinSyllables(word: String, destination: MutableList<String>): Boolean {
        if (isPinyinSyllable(word)) {
            destination.add(word)
            return true
        }
        if (word.length < 2 || word.any { it !in 'a'..'z' && it !in "ü012345" }) return false

        // Keep the longest legal syllable that leaves a complete suffix. An apostrophe or
        // a preceding tone digit is required before a vowel-initial syllable inside a word.
        val syllableEnds = IntArray(word.length)
        for (start in word.indices.reversed()) {
            if (start > 0 && word[start] in "aoe" && !word[start - 1].isDigit()) continue
            for (end in minOf(start + 6, word.length) downTo start + 1) {
                val next = if (word.getOrNull(end)?.isDigit() == true) end + 1 else end
                if ((next == word.length || syllableEnds[next] != 0) &&
                    isPinyinSyllable(word.substring(start, end))
                ) {
                    syllableEnds[start] = end
                    break
                }
            }
        }
        if (syllableEnds[0] == 0) return false
        var start = 0
        while (start < word.length) {
            val end = syllableEnds[start]
            destination.add(word.substring(start, end))
            start = if (word.getOrNull(end)?.isDigit() == true) end + 1 else end
        }
        return true
    }

    private fun segmentHanziIntoWords(run: String): List<List<RawSyllable>> {
        val words = mutableListOf<List<RawSyllable>>()
        var idx = 0
        while (idx < run.length) {
            var matchedLen = 0
            var matchedReading: String? = null
            val maxTry = minOf(maxWordLen, run.length - idx)
            for (len in maxTry downTo 1) {
                val candidate = run.substring(idx, idx + len)
                val reading = lexicon[candidate]
                if (reading != null) {
                    matchedLen = len
                    matchedReading = reading
                    break
                }
            }

            if (matchedReading != null && matchedLen > 0) {
                val tokens = matchedReading.split(' ').filter { it.isNotBlank() }
                val wordSyllables = mutableListOf<RawSyllable>()
                if (tokens.size == matchedLen) {
                    for (k in 0 until matchedLen) {
                        wordSyllables.add(parseNumberedSyllable(run[idx + k].toString(), tokens[k]))
                    }
                } else {
                    for (k in 0 until matchedLen) {
                        val chStr = run[idx + k].toString()
                        val single = lexicon[chStr] ?: tokens.getOrElse(k) { chStr }
                        wordSyllables.add(parseNumberedSyllable(chStr, single))
                    }
                }
                words.add(wordSyllables)
                idx += matchedLen
            } else {
                val chStr = run[idx].toString()
                words.add(listOf(RawSyllable(hanzi = chStr, rawBase = chStr, tone = 5)))
                idx += 1
            }
        }
        return words
    }

    private fun applyToneSandhi(raw: List<RawSyllable>): List<MandarinSyllable> {
        if (raw.isEmpty()) return emptyList()
        val surfaceTones = IntArray(raw.size) { raw[it].tone }

        // 1. 不 (bù -> bú before Tone 4) and 一 (yī -> yí before Tone 4 / neutral 个, yì before Tone 1/2/3)
        for (i in 0 until raw.size - 1) {
            val nextTone = surfaceTones[i + 1]
            when (raw[i].hanzi) {
                "不" -> if (nextTone == 4) surfaceTones[i] = 2
                "一" -> {
                    val prev = raw.getOrNull(i - 1)?.hanzi
                    val next = raw[i + 1].hanzi
                    val isLiteralOne = prev in YI_LITERAL_PREFIXES || next in YI_LITERAL_NEXT_DIGITS
                    if (!isLiteralOne) {
                        when {
                            nextTone == 4 || (nextTone == 5 && next == "个") -> surfaceTones[i] = 2
                            nextTone in 1..3 -> surfaceTones[i] = 4
                        }
                    }
                }
            }
        }

        // 2. Third-tone sandhi (T3 + T3 -> T2 + T3)
        for (i in 0 until raw.size - 1) {
            if (surfaceTones[i] == 3 && surfaceTones[i + 1] == 3) {
                surfaceTones[i] = 2
            }
        }

        return raw.mapIndexed { idx, s ->
            val baseTone = s.tone
            val surfTone = surfaceTones[idx]
            val isHalfThird = surfTone == 3 && idx < raw.lastIndex
            val baseMarked = applyToneMark(s.rawBase, baseTone)
            val surfMarked = applyToneMark(s.rawBase, surfTone)
            val warning = detectBassettiWarning(s.rawBase, surfMarked)
            MandarinSyllable(
                hanzi = s.hanzi,
                basePinyin = baseMarked,
                surfacePinyin = surfMarked,
                baseTone = baseTone,
                surfaceTone = surfTone,
                isHalfThird = isHalfThird,
                orthographyWarning = warning,
            )
        }
    }

    private data class RawSyllable(
        val hanzi: String,
        val rawBase: String,
        val tone: Int,
    )

    private fun parseNumberedSyllable(hanzi: String, numbered: String): RawSyllable {
        val cleaned = numbered.trim().lowercase().replace("u:", "v")
        val last = cleaned.lastOrNull()
        val tone = if (last != null && last in '1'..'5') last - '0' else 5
        val base = if (last != null && last in '1'..'5') cleaned.dropLast(1) else cleaned
        return RawSyllable(hanzi = hanzi, rawBase = base, tone = tone)
    }

    companion object {
        private val MATCH_UNIT = Regex("""[\u4e00-\u9fff]|[\p{IsLatin}\p{M}\p{N}]+|[^\s]""")
        private val PINYIN_SYLLABLES = """
            a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu
            pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu
            ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu
            fa fan fang fei fen feng fo fou fu
            da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo
            ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
            na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nü nüe
            la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lü lüe
            ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo
            ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo
            ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo
            ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun
            qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun
            xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun
            zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo
            cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo
            sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo
            ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo
            za zai zan zang zao ze zei zen zeng zi zong zou zu zuan zui zun zuo
            ca cai can cang cao ce cen ceng ci cong cou cu cuan cui cun cuo
            sa sai san sang sao se sen seng si song sou su suan sui sun suo
            ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun
            wa wai wan wang wei wen weng wo wu e ei en eng er o ou
        """.trim().split(Regex("\\s+")).toHashSet()

        fun fromReader(reader: BufferedReader): MandarinPhoneticsEngine {
            val map = HashMap<String, String>(30_000)
            reader.forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab > 0 && tab < line.length - 1) {
                    map[line.substring(0, tab)] = line.substring(tab + 1)
                }
            }
            return MandarinPhoneticsEngine(map)
        }

        fun applyToneMark(syllableBase: String, tone: Int): String {
            val normalized = syllableBase.replace("v", "ü")
            if (tone !in 1..4) return normalized

            val vowels = "aeiouvü"
            val markIdx = when {
                normalized.contains('a') -> normalized.indexOf('a')
                normalized.contains('e') -> normalized.indexOf('e')
                normalized.contains("ou") -> normalized.indexOf('o')
                else -> normalized.indexOfLast { it in vowels }
            }
            if (markIdx < 0) return normalized

            val targetChar = normalized[markIdx]
            val markedChar = toneMarkFor(targetChar, tone)
            return buildString(normalized.length) {
                append(normalized, 0, markIdx)
                append(markedChar)
                append(normalized, markIdx + 1, normalized.length)
            }
        }

        fun stripToneMarks(pinyin: String): String = buildString(pinyin.length) {
            for (ch in pinyin) {
                append(
                    when (ch) {
                        'ā', 'á', 'ǎ', 'à' -> 'a'
                        'ē', 'é', 'ě', 'è' -> 'e'
                        'ī', 'í', 'ǐ', 'ì' -> 'i'
                        'ō', 'ó', 'ǒ', 'ò' -> 'o'
                        'ū', 'ú', 'ǔ', 'ù' -> 'u'
                        'ǖ', 'ǘ', 'ǚ', 'ǜ' -> 'ü'
                        else -> ch
                    },
                )
            }
        }

        private val YI_LITERAL_PREFIXES = setOf(
            "第", "十", "二", "三", "四", "五", "六", "七", "八", "九", "零", "期", "初", "一",
        )
        private val YI_LITERAL_NEXT_DIGITS = setOf(
            "零", "〇", "一", "二", "三", "四", "五", "六", "七", "八", "九",
        )

        private fun detectBassettiWarning(rawBase: String, surfacePinyin: String): String? = when {
            rawBase.endsWith("ui") && rawBase.length > 2 ->
                "$surfacePinyin: pronounce the hidden 'e' glide (u-e-i)"
            rawBase.endsWith("iu") && rawBase.length > 2 ->
                "$surfacePinyin: pronounce the hidden 'o' glide (i-o-u)"
            rawBase.endsWith("un") && rawBase.length > 2 && !rawBase.startsWith("j") &&
                !rawBase.startsWith("q") && !rawBase.startsWith("x") && !rawBase.startsWith("y") ->
                "$surfacePinyin: pronounce the hidden 'e' glide (u-e-n)"
            else -> null
        }

        private fun toneMarkFor(vowel: Char, tone: Int): Char = when (vowel) {
            'a' -> charArrayOf('ā', 'á', 'ǎ', 'à')[tone - 1]
            'e' -> charArrayOf('ē', 'é', 'ě', 'è')[tone - 1]
            'i' -> charArrayOf('ī', 'í', 'ǐ', 'ì')[tone - 1]
            'o' -> charArrayOf('ō', 'ó', 'ǒ', 'ò')[tone - 1]
            'u' -> charArrayOf('ū', 'ú', 'ǔ', 'ù')[tone - 1]
            'ü', 'v' -> charArrayOf('ǖ', 'ǘ', 'ǚ', 'ǜ')[tone - 1]
            else -> vowel
        }

        private fun Char.isCjkIdeograph(): Boolean = this in '\u4E00'..'\u9FFF'

        private fun Char.isAttachablePunctuation(): Boolean =
            this in "。，？！、；：.,?!;:"
    }
}
