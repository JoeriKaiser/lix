package com.lix.app.pedagogy

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.phonetics.MandarinPhoneticsEngine
import java.text.Normalizer

sealed interface Tier1Match {
    data object Exact : Tier1Match
    data class PartialOmission(val missingPart: String) : Tier1Match
    data object Ambiguous : Tier1Match
}

/**
 * Deterministic Tier 1 spoken-turn matcher, meta/help turn classifier, and known-item L1-slip
 * detector used by [PedagogicalDirector] at zero latency and zero API cost.
 */
class TargetTurnMatcher(
    private val phonetics: MandarinPhoneticsEngine,
) {
    private data class Match(val item: SkillItem, val start: Int, val end: Int, val length: Int)

    /** Resolve all occurrences before deduplicating so a repeated phrase cannot credit its parts. */
    fun matchedItems(
        transcript: String,
        items: List<SkillItem>,
        activeItemId: String?,
        language: TargetLanguage,
    ): List<SkillItem> {
        if (items.isEmpty()) return emptyList()
        val turn = Turn(transcript, language)
        if (turn.units.isEmpty()) return emptyList()
        val matches = mutableListOf<Match>()
        for (item in items) {
            turn.forEachMatch(item) { start, end, length -> matches.add(Match(item, start, end, length)) }
        }
        if (matches.isEmpty()) return emptyList()
        matches.sortWith(
            compareByDescending<Match> { it.length }
                .thenByDescending { it.item.id == activeItemId }
                .thenBy { it.start },
        )
        val occupied = BooleanArray(turn.units.size)
        val selected = linkedMapOf<String, SkillItem>()
        for (match in matches) {
            if ((match.start until match.end).any { occupied[it] }) continue
            occupied.fill(true, match.start, match.end)
            selected.putIfAbsent(match.item.id, match.item)
        }
        return selected.values.toList()
    }

    fun evaluateTargetMatch(
        transcript: String,
        target: SkillItem,
        language: TargetLanguage,
    ): Tier1Match {
        val turn = Turn(transcript, language)
        if (turn.matches(target)) return Tier1Match.Exact
        val missing = turn.omission(target) ?: return Tier1Match.Ambiguous
        return Tier1Match.PartialOmission(missing)
    }

    fun matchesTarget(
        transcript: String,
        target: SkillItem,
        language: TargetLanguage,
    ): Boolean = Turn(transcript, language).matches(target)

    /** An omitted syllable can be replayed, but the shorter clip is not a contour comparison. */
    fun isIsolatedPhraseMatch(
        transcript: String,
        target: SkillItem,
        language: TargetLanguage,
        allowDroppedSyllable: Boolean = false,
    ): Boolean {
        val turn = Turn(transcript, language)
        return turn.matches(target, isolated = true) ||
            (allowDroppedSyllable && turn.omission(target, isolated = true) != null)
    }

    private inner class Turn(transcript: String, private val language: TargetLanguage) {
        val units = if (language == TargetLanguage.MANDARIN) {
            phonetics.matchingUnits(transcript)
        } else {
            words(transcript)
        }
        private val hasPinyin = language == TargetLanguage.MANDARIN && units.any(phonetics::isPinyinSyllable)

        fun matches(target: SkillItem, isolated: Boolean = false): Boolean {
            forEachMatch(target) { start, end, _ ->
                if (!isolated || (start == 0 && end == units.size)) return true
            }
            return false
        }

        inline fun forEachMatch(target: SkillItem, accept: (Int, Int, Int) -> Unit) {
            if (target.languageCode != language.code) return
            if (language == TargetLanguage.MANDARIN) {
                val script = phonetics.extractHanziOnly(target.targetScript)
                if (script.isEmpty()) return
                val reading = readingFor(script, target)
                for (start in 0..units.size - script.length) {
                    if (script.indices.all { matchesSyllable(units[start + it], script, reading, it) }) {
                        accept(start, start + script.length, script.length)
                    }
                }
                return
            }

            val script = words(target.targetScript)
            forEachSequence(script, accept)
            if (language == TargetLanguage.JAPANESE) {
                for (variant in JAPANESE_SCRIPT_VARIANTS[target.targetScript].orEmpty()) {
                    forEachSequence(words(variant), accept)
                }
            }
            if (target.phonetic.length >= 3 && !target.targetScript.equals(target.phonetic, ignoreCase = true)) {
                val reading = words(target.phonetic)
                if (language == TargetLanguage.JAPANESE && reading.all { LATIN_WORD.matches(it) }) {
                    val joined = reading.joinToString("")
                    forEachRomajiMatch(joined, accept)
                    for (variant in romajiVariants(target.phonetic)) {
                        if (variant != joined) {
                            forEachRomajiMatch(variant, accept)
                        }
                    }
                } else {
                    forEachSequence(reading, accept)
                }
            }
        }

        private fun words(text: String): List<String> {
            val normalized = if (language == TargetLanguage.SPANISH) {
                Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(COMBINING_MARK, "")
            } else {
                Normalizer.normalize(text.lowercase(), Normalizer.Form.NFC)
            }
            return WORD.findAll(normalized).map { it.value }.toList()
        }

        private fun romajiVariants(raw: String): Set<String> {
            val lower = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFC)
            val ascii = Normalizer.normalize(lower, Normalizer.Form.NFD)
                .replace(COMBINING_MARK, "")
                .replace(Regex("\\s+"), "")
            val doubled = lower
                .replace("ō", "ou")
                .replace("ū", "uu")
                .replace("ā", "aa")
                .replace("ī", "ii")
                .replace("ē", "ee")
                .replace(Regex("\\s+"), "")
            val oo = lower
                .replace("ō", "oo")
                .replace("ū", "uu")
                .replace("ā", "aa")
                .replace("ī", "ii")
                .replace("ē", "ee")
                .replace(Regex("\\s+"), "")
            return setOf(ascii, doubled, oo).filter { it.length >= 3 }.toSet()
        }

        private inline fun forEachSequence(expected: List<String>, accept: (Int, Int, Int) -> Unit) {
            if (expected.isEmpty()) return
            for (start in 0..units.size - expected.size) {
                if (expected.indices.all { units[start + it] == expected[it] }) {
                    accept(start, start + expected.size, expected.size)
                }
            }
        }

        // Romaji may be written with or without spaces. Do not match part of an unrelated word.
        private inline fun forEachRomajiMatch(expected: String, accept: (Int, Int, Int) -> Unit) {
            if (expected.length < 3) return
            for (start in units.indices) {
                var length = 0
                for (end in start until units.size) {
                    val unit = units[end]
                    if (!expected.startsWith(unit, length)) break
                    length += unit.length
                    if (length == expected.length) {
                        accept(start, end + 1, length)
                        break
                    }
                }
            }
        }

        private fun readingFor(script: String, target: SkillItem): List<String> =
            if (hasPinyin) phonetics.matchingReading(script, target.phonetic) else emptyList()

        // Written Hanzi only match themselves, never a homophone such as 要 and 药.
        private fun matchesSyllable(unit: String, script: String, reading: List<String>, index: Int): Boolean =
            unit.singleOrNull() == script[index] || unit == reading.getOrNull(index)

        /** Require one ordered deletion from a complete run, not a substitution or a clipped substring. */
        fun omission(target: SkillItem, isolated: Boolean = false): String? {
            if (language != TargetLanguage.MANDARIN || target.languageCode != language.code) return null
            val script = phonetics.extractHanziOnly(target.targetScript)
            if (script.length < 3) return null
            val reading = readingFor(script, target)
            fun isSyllable(unit: String): Boolean = phonetics.containsHanzi(unit) || phonetics.isPinyinSyllable(unit)

            var start = 0
            while (start < units.size) {
                if (!isSyllable(units[start])) {
                    start++
                    continue
                }
                var end = start + 1
                while (end < units.size && isSyllable(units[end])) end++
                if (end - start == script.length - 1 && (!isolated || (start == 0 && end == units.size))) {
                    var gap = 0
                    while (start + gap < end && matchesSyllable(units[start + gap], script, reading, gap)) gap++
                    if ((gap until script.lastIndex).all { matchesSyllable(units[start + it], script, reading, it + 1) }) {
                        return script[gap].toString()
                    }
                }
                start = end
            }
            return null
        }
    }

    fun isMetaOrHelpTurn(
        transcript: String,
        language: TargetLanguage,
    ): Boolean {
        val lower = transcript.lowercase().replace('’', '\'').trim()
        if (lower.isEmpty()) return false
        if (META_HELP.containsMatchIn(lower)) return true
        if ('?' !in lower && '？' !in lower) return false
        if (language == TargetLanguage.MANDARIN && phonetics.containsHanzi(lower)) return false
        return BRIDGE_QUESTION.containsMatchIn(lower)
    }

    /**
     * Detects when the learner slips into [bridge] for an already-practiced item, including
     * code-switched turns (e.g. "我要 coffee" or "我要咖啡, thanks") where another target phrase
     * is present in the same utterance.
     */
    fun detectKnownL1Slip(
        transcript: String,
        practicedItems: List<SkillItem>,
        language: TargetLanguage,
        bridge: BridgeLanguage,
    ): SkillItem? {
        if (practicedItems.isEmpty()) return null
        val lower = bridgeWords(transcript, bridge)
        val turn = Turn(transcript, language)
        for (item in practicedItems) {
            if (item.languageCode != language.code) continue
            val glossAlternatives = item.glossFor(bridge)
                .split("/")
                .map { bridgeWords(it.trim(), bridge) }
                .filter { it.isNotEmpty() }
            val slipped = glossAlternatives.any { gloss ->
                lower.hasKeyword(gloss) ||
                    (gloss == "thank you" && lower.hasKeyword("thanks")) ||
                    (gloss == "sorry" && lower.hasKeyword("excuse me"))
            }
            if (slipped && !turn.matches(item)) return item
        }
        return null
    }

    private fun bridgeWords(text: String, bridge: BridgeLanguage): String {
        val lower = text.lowercase().replace('’', '\'')
        return if (bridge == BridgeLanguage.FRENCH) {
            Normalizer.normalize(lower, Normalizer.Form.NFD).replace(COMBINING_MARK, "")
        } else {
            lower
        }
    }

    private fun String.hasKeyword(keyword: String): Boolean {
        if (keyword.length < 3) return false
        var start = indexOf(keyword)
        while (start >= 0) {
            if (!getOrNull(start - 1).continuesBridgeWord() && !getOrNull(start + keyword.length).continuesBridgeWord()) {
                return true
            }
            start = indexOf(keyword, start + 1)
        }
        return false
    }

    private fun Char?.continuesBridgeWord(): Boolean =
        this != null && (isDigit() || Character.UnicodeScript.of(code) == Character.UnicodeScript.LATIN)

    companion object {
        private val JAPANESE_SCRIPT_VARIANTS = mapOf(
            "あつい" to listOf("熱い", "暑い"),
            "つめたい" to listOf("冷たい"),
            "ふくろ" to listOf("袋"),
            "ください" to listOf("下さい"),
            "いくらですか" to listOf("幾らですか"),
            "コーヒー" to listOf("珈琲"),
            "ありがとう" to listOf("有難う"),
        )
        private val LATIN_WORD = Regex("""[\p{IsLatin}\p{M}]+""")
        private val WORD = Regex("""[\p{IsLatin}\p{M}]+|[\p{L}\p{N}]""")
        private val COMBINING_MARK = Regex("""\p{M}+""")
        private val BRIDGE_QUESTION = Regex("""\b(what|where|why|which|how|can|could|would|did|do|is|are|comment|quoi|quel|quelle|pourquoi)\b""")
        private val META_HELP = listOf(
            "how do i say",
            "how do you say",
            "how to say",
            "how do i pronounce",
            "how do you pronounce",
            "what does",
            "means what",
            "what is that",
            "comment dit-on",
            "comment on dit",
            "que veut dire",
            "veut dire quoi",
            "ça veut dire",
            "qu'est-ce que ça veut dire",
            "que signifie",
            "comment dire",
            "comment ça se dit",
            "comment ça se prononce",
            "c'est quoi",
            "aide-moi",
            "tu peux traduire",
            "je n'ai pas compris",
            "j'ai pas compris",
            "je comprends pas",
            "can you translate",
            "what's the meaning",
            "what is the meaning",
            "what does that mean",
            "mean in english",
            "help",
            "no idea",
            "no clue",
            "didn't understand",
            "did not understand",
            "don't understand",
            "do not understand",
            "what did you say",
            "don't remember",
            "do not remember",
            "forgot",
            "forget",
            "don't know",
            "do not know",
            "what do you mean",
            "what words",
            "what phrases",
            "can you repeat",
            "say that again",
            "slower",
            "remind me",
            "doesn't make sense",
            "does not make sense",
            "makes no sense",
            "i just asked",
            "i already",
            "i did",
            "you already",
            "je ne sais pas",
            "je ne comprends pas",
            "je ne me souviens",
            "ce n'est pas logique",
            "je viens de",
            "j'ai déjà",
            "répète",
            "répéter",
        ).joinToString("|", prefix = "(?<![a-zà-ÿ])(?:", postfix = ")(?![a-zà-ÿ])").toRegex()
    }
}
