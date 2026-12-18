package com.lix.app.pedagogy

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.ScriptTier
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage

/**
 * Orchestrates the optional 60-second Voice Placement call (4 escalating spoken probes)
 * and promotes lower-tier starter skills so returning learners skip Day 1.
 */
object PlacementDirector {

    fun buildPlacementSystemInstruction(
        language: TargetLanguage,
        bridge: BridgeLanguage,
    ): String {
        val phoneticsCue = when (language) {
            TargetLanguage.MANDARIN ->
                "Speak natural Mainland Putonghua with crisp tones and zero ${bridge.displayName} accent bleed."
            TargetLanguage.JAPANESE ->
                "Speak natural Tokyo Japanese with polite desu/masu cadence."
            TargetLanguage.SPANISH ->
                "Speak natural everyday Spanish with clear rhythm."
        }
        return """
            You are Lix running a quick 60-second Voice Placement check in ${language.displayName}.
            Bridge language: ${bridge.displayName}.
            Run exactly 4 short escalating spoken probes, one per turn (never ask two probes at once):
            1. Probe 1 (Day 1 survival): Greet them briefly in ${bridge.displayName} and ask them to order a coffee or say "thank you" in ${language.displayName}.
            2. Probe 2 (A1 transactional): Ask a simple everyday follow-up in ${language.displayName} (e.g. hot or iced, or asking how much something costs).
            3. Probe 3 (A2 short narrative): Ask in ${language.displayName} what they did earlier today or why they are tired.
            4. Probe 4 (B1 opinion): Ask a short open-ended question in ${language.displayName} about a favorite place or trip.

            Rules:
            - Keep each turn to 1-2 short sentences max.
            - If the learner struggles or answers in ${bridge.displayName}, stay warm and encouraging without drilling.
            - After Probe 4, thank them warmly in ${bridge.displayName} and tell them to tap the red hang-up button to see their recommended starting level.
            - $phoneticsCue
        """.trimIndent()
    }

    fun buildOpeningKickoff(
        language: TargetLanguage,
        bridge: BridgeLanguage,
    ): String =
        "Start our 60-second ${language.displayName} placement check right now in ${bridge.displayName}. Explain in one short sentence that you'll ask 4 quick questions, then ask Probe 1."

    /**
     * Promotes foundational starter items to CONSOLIDATING when a returning learner places above Day 1,
     * preserving any items already practiced at a higher stage.
     */
    fun promoteSkillsForLevel(
        allItems: List<SkillItem>,
        level: ProficiencyLevel,
        nowMs: Long,
    ): List<SkillItem> {
        val countToPromote = when (level) {
            ProficiencyLevel.ZERO -> 0
            ProficiencyLevel.BEGINNER -> 8
            ProficiencyLevel.ELEMENTARY -> 18
            ProficiencyLevel.CONVERSATIONAL -> 32
        }
        if (countToPromote <= 0) return emptyList()

        val dueAt = nowMs + (3L * 24L * 3_600_000L)
        return allItems
            .take(countToPromote)
            .filter { it.masteryStage == MasteryStage.NEW }
            .map { item ->
                item.copy(
                    masteryStage = MasteryStage.CONSOLIDATING,
                    scriptTier = ScriptTier.DELAYED_PHONETIC,
                    stabilityDays = 3.0,
                    lastReviewMs = nowMs,
                    dueAtMs = dueAt,
                    coldRecallStreak = 1,
                )
            }
    }
}
