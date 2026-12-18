package com.lix.app.pedagogy

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.phonetics.AnnotatedSegment
import com.lix.app.phonetics.MandarinPhoneticsEngine

/** Measures speech against the Director's vocabulary at the time of this turn, not the final skill graph. */
internal class MandarinTutorCoverage(private val phonetics: MandarinPhoneticsEngine) {
    /** Coverage counts Hanzi, while unknown counts segmented words, including repeated occurrences. */
    data class Result(
        val covered: Int,
        val total: Int,
        val unknown: Int,
        val gloss: Boolean,
        val needsRepair: Boolean,
    )

    fun evaluate(text: String, allowed: List<SkillItem>, bridge: BridgeLanguage): Result {
        var total = 0
        var covered = 0
        var unknown = 0
        var gloss = false
        var needsRepair = false
        for (run in HANZI.findAll(text)) {
            val start = run.range.first
            val end = run.range.last + 1
            total += end - start
            if (isBackchannel(text, start, end)) {
                covered += end - start
                continue
            }
            var unmatchedStart = start
            var cursor = start
            val before = unknown
            while (cursor < end) {
                val matched = longestAt(text, cursor, end, allowed)
                if (matched == 0) {
                    cursor++
                    continue
                }
                unknown += countWords(text, unmatchedStart, cursor)
                covered += matched
                cursor += matched
                unmatchedStart = cursor
            }
            unknown += countWords(text, unmatchedStart, end)
            if (unknown == before) continue
            if (hasExplanation(text, start, end, bridge)) {
                gloss = true
            } else {
                needsRepair = true
            }
        }
        return Result(covered, total, unknown, gloss, needsRepair)
    }

    private fun countWords(text: String, start: Int, end: Int): Int =
        if (start == end) 0
        else (phonetics.annotate(text.substring(start, end)).single() as AnnotatedSegment.MandarinRun).words.size

    // A space alone does not turn a Mandarin modifier or suffix into a standalone reaction.
    private fun isBackchannel(text: String, start: Int, end: Int): Boolean {
        if (BACKCHANNELS.none { it.length == end - start && text.startsWith(it, start) }) return false
        var before = start - 1
        var after = end
        while (before >= 0 && text[before] in " \t") before--
        while (after < text.length && text[after] in " \t") after++
        return (before < 0 || text[before] !in HANZI_RANGE) &&
            (after == text.length || text[after] !in HANZI_RANGE)
    }

    // Match practiced chunks before the lexicon can split one or consume its first syllable.
    private fun longestAt(text: String, cursor: Int, end: Int, allowed: List<SkillItem>): Int {
        var longest = 0
        for (item in allowed) {
            val phrase = item.targetScript
            if (item.languageCode == TargetLanguage.MANDARIN.code && phrase.length > longest &&
                phrase.length <= end - cursor && phrase !in BACKCHANNELS && text.startsWith(phrase, cursor)
            ) {
                longest = phrase.length
            }
        }
        return longest
    }

    // Require a translation link adjacent to this run. An explanation elsewhere in the turn
    // cannot rescue it, and even a clear link is only evidence of a gloss, not comprehension.
    private fun hasExplanation(text: String, start: Int, end: Int, bridge: BridgeLanguage): Boolean {
        val after = if (bridge == BridgeLanguage.ENGLISH) EN_AFTER else FR_AFTER
        if (after.matchesAt(text, end)) return true
        var clauseStart = start
        while (clauseStart > 0) {
            val previous = text[clauseStart - 1]
            if (previous in HANZI_RANGE || previous in ".!?;。！？；\n\r") break
            clauseStart--
        }
        if (clauseStart == start) return false
        val before = if (bridge == BridgeLanguage.ENGLISH) EN_BEFORE else FR_BEFORE
        return before.containsMatchIn(text.substring(clauseStart, start))
    }

    companion object {
        val BACKCHANNELS = setOf("嗯", "好", "好的", "对", "没问题")
        private val HANZI_RANGE = '\u4E00'..'\u9FFF'
        private val HANZI = Regex("[\u4E00-\u9FFF]+")
        private const val LINK = "[ \\t,，:：'\"‘’“”«»]*"
        private const val WORD = "[A-Za-zÀ-ÖØ-öø-ÿŒœ]+"
        private const val PHRASE = "$WORD(?:[ \\t'’\\-]+$WORD)*"
        private val EN_AFTER = Regex(
            "$LINK(?:(?:(?:(?:which|that|it) +)?means|meaning|in English)\\b|=)$LINK$WORD",
            RegexOption.IGNORE_CASE,
        )
        private val FR_AFTER = Regex(
            "$LINK(?:(?:(?:(?:ça|cela|ce qui) +)?(?:veut dire|signifie)|en français)\\b|=)$LINK$WORD",
            RegexOption.IGNORE_CASE,
        )
        private val EN_BEFORE = Regex(
            "\\b(?:to say\\b$LINK$PHRASE$LINK\\b(?:say|use|try)|$PHRASE$LINK\\b(?:in Mandarin is|means))$LINK$",
            RegexOption.IGNORE_CASE,
        )
        private val FR_BEFORE = Regex(
            "\\b(?:pour dire\\b$LINK$PHRASE$LINK\\b(?:on dit|dis|dites|utilise|utilisez|essaie|essayez)|$PHRASE$LINK\\b(?:se dit|veut dire|signifie))$LINK$",
            RegexOption.IGNORE_CASE,
        )
    }
}
