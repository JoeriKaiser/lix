package com.lix.app.pedagogy

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.phonetics.MandarinPhoneticsEngine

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
    fun evaluateTargetMatch(
        transcript: String,
        target: SkillItem,
        language: TargetLanguage,
    ): Tier1Match {
        if (matchesTarget(transcript, target, language)) return Tier1Match.Exact

        if (language == TargetLanguage.MANDARIN) {
            val expectedHanzi = phonetics.extractHanziOnly(target.targetScript)
            val spokenHanzi = phonetics.extractHanziOnly(transcript)
            if (expectedHanzi.length >= 3 && spokenHanzi.length in (expectedHanzi.length - 1)..expectedHanzi.length) {
                val missingChars = expectedHanzi.filter { it !in spokenHanzi }
                val sharedChars = expectedHanzi.count { it in spokenHanzi }
                if (missingChars.isNotEmpty() && sharedChars >= expectedHanzi.length - 1) {
                    return Tier1Match.PartialOmission(missingChars)
                }
            }
        }
        return Tier1Match.Ambiguous
    }

    fun matchesTarget(
        transcript: String,
        target: SkillItem,
        language: TargetLanguage,
    ): Boolean {
        if (language == TargetLanguage.MANDARIN) {
            val expectedHanzi = phonetics.extractHanziOnly(target.targetScript)
            val spokenHanzi = phonetics.extractHanziOnly(transcript)
            if (expectedHanzi.isNotEmpty() && spokenHanzi.contains(expectedHanzi)) return true

            val expectedPinyin = MandarinPhoneticsEngine.stripToneMarks(target.phonetic)
                .lowercase().replace(Regex("[^a-z]"), "")
            val spokenPinyin = phonetics.toTonelessPinyin(transcript).replace(Regex("[^a-z]"), "")
                .ifEmpty { MandarinPhoneticsEngine.stripToneMarks(transcript).lowercase().replace(Regex("[^a-z]"), "") }
            if (expectedPinyin.length >= 3 && spokenPinyin.contains(expectedPinyin)) return true
            return false
        }

        val normTarget = target.targetScript.lowercase().replace(Regex("[\\p{Punct}\\s]+"), "")
        val normSpoken = transcript.lowercase().replace(Regex("[\\p{Punct}\\s]+"), "")
        val normPhonetic = target.phonetic.lowercase().replace(Regex("[\\p{Punct}\\s]+"), "")
        return (normTarget.isNotEmpty() && normSpoken.contains(normTarget)) ||
            (normPhonetic.length >= 3 && normSpoken.contains(normPhonetic))
    }

    /**
     * Returns true when [transcript] is an isolated utterance of [target] suitable for 1-to-1
     * pitch contour comparison (never a multi-word sentence or a phrase with an extra syllable
     * such as "不要辣" against 2-character "不要"). When [allowDroppedSyllable] is true (for
     * [Tier1Match.PartialOmission]), allows 1 missing Hanzi so dropped-syllable turns stay replayable.
     */
    fun isIsolatedPhraseMatch(
        transcript: String,
        target: SkillItem,
        language: TargetLanguage,
        allowDroppedSyllable: Boolean = false,
    ): Boolean {
        if (language == TargetLanguage.MANDARIN) {
            val spoken = phonetics.extractHanziOnly(transcript)
            val expected = phonetics.extractHanziOnly(target.targetScript)
            if (spoken.isEmpty() || expected.isEmpty()) return false
            val minLen = if (allowDroppedSyllable) (expected.length - 1).coerceAtLeast(1) else expected.length
            return spoken.length in minLen..expected.length
        }
        val spoken = transcript.lowercase().replace(Regex("[\\p{Punct}\\s]+"), "")
        val expected = target.targetScript.lowercase().replace(Regex("[\\p{Punct}\\s]+"), "")
        if (spoken.isEmpty() || expected.isEmpty()) return false
        val minLen = if (allowDroppedSyllable) (expected.length / 2).coerceAtLeast(1) else (expected.length - 2).coerceAtLeast(1)
        return spoken.length in minLen..(expected.length + 2)
    }

    fun isMetaOrHelpTurn(
        transcript: String,
        language: TargetLanguage,
    ): Boolean {
        val lower = transcript.lowercase().trim()
        if (lower.isEmpty()) return false

        val latinWordCount = LATIN_WORD_REGEX.findAll(lower).count()
        // Explicit bridge-language help/translation questions (e.g. "What does 欢迎光临 mean?"
        // or "How do I say 'no'? Thank you.") are meta even when quoting a target-script word
        // or followed by a polite closing sentence.
        if (latinWordCount >= 2 && META_HELP_PATTERNS.any { pattern -> lower.contains(pattern) }) {
            return true
        }
        if (language == TargetLanguage.MANDARIN && phonetics.containsHanzi(transcript)) {
            return false
        }
        if (lower.contains('?')) return true
        return META_HELP_PATTERNS.any { pattern -> lower.contains(pattern) }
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
        val lower = transcript.lowercase()
        for (item in practicedItems.distinctBy { it.id }) {
            if (matchesTarget(transcript, item, language)) continue
            val gloss = item.glossFor(bridge).lowercase().trim()
            val keywords = buildList {
                add(gloss)
                if (gloss == "thank you") add("thanks")
                if (gloss == "sorry") add("excuse me")
            }
            for (kw in keywords) {
                if (kw.length >= 4 && Regex("\\b${Regex.escape(kw)}\\b").containsMatchIn(lower)) {
                    return item
                }
            }
        }
        return null
    }

    companion object {
        private val LATIN_WORD_REGEX = Regex("[a-zA-Z\\u00C0-\\u024F']+")
        private val META_HELP_PATTERNS = listOf(
            "how do i say",
            "how do you say",
            "how to say",
            "what does",
            "what is that",
            "comment dit-on",
            "comment on dit",
            "que veut dire",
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
            "help me",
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
            "j'ai pas compris",
            "je ne me souviens",
            "ce n'est pas logique",
            "je viens de",
            "j'ai déjà",
            "répète",
        )
    }
}
