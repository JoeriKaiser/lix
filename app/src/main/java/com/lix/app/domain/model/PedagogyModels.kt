package com.lix.app.domain.model

enum class MasteryStage(val displayLabel: String) {
    NEW("New"),
    LEARNING("Learning"),
    CONSOLIDATING("Building"),
    GRADUATED("Mastered"),
}

enum class ScriptTier {
    AUDIO_FIRST,
    DELAYED_PHONETIC,
    RUBY,
    TARGET_ONLY,
}

enum class PartOfSpeech {
    FRAME,
    NOUN,
    MODIFIER,
    POLITENESS,
}

enum class FsrsGrade(val rating: Int) {
    AGAIN(1),
    HARD(2),
    GOOD(3),
    EASY(4),
}

/**
 * L1-to-L2 tapering stages bound strictly to verified GRADUATED cold-recall count (not calendar days).
 */
enum class TaperingStage(
    val stageIndex: Int,
    val label: String,
    val minGraduated: Int,
    val targetL2PercentRange: String,
    val vadSilenceDurationMs: Int,
    val guidance: String,
) {
    STAGE_0_ZERO_BASE(
        stageIndex = 0,
        label = "Stage 0",
        minGraduated = 0,
        targetL2PercentRange = "35-45%",
        vadSilenceDurationMs = 1_400,
        guidance = "Use the bridge language for brief scene setup (1 sentence), exact gloss of each new chunk, and concise phonetic cues. Never accept a bridge-language substitute for a phrase already taught.",
    ),
    STAGE_1_SURVIVAL(
        stageIndex = 1,
        label = "Stage 1",
        minGraduated = 31,
        targetL2PercentRange = "55-70%",
        vadSilenceDurationMs = 1_100,
        guidance = "Keep conversational turns mostly in the target language. Use bridge language only for a 1-second gloss of a brand-new word or after 2 failed retries.",
    ),
    STAGE_2_SCENE_BUILDER(
        stageIndex = 2,
        label = "Stage 2",
        minGraduated = 121,
        targetL2PercentRange = "75-85%",
        vadSilenceDurationMs = 900,
        guidance = "Use sandwich glossing (target -> 1-word bridge gloss -> target) only for unknown words. Prompt in the target language when the learner slips into the bridge language.",
    ),
    STAGE_3_CONVERSATIONAL(
        stageIndex = 3,
        label = "Stage 3",
        minGraduated = 351,
        targetL2PercentRange = "90-95%",
        vadSilenceDurationMs = 700,
        guidance = "Stay 90-95% in the target language (ACTFL benchmark). Paraphrase unknown words in simpler target words before ever giving a bridge-language gloss.",
    ),
    STAGE_4_IMMERSION(
        stageIndex = 4,
        label = "Stage 4",
        minGraduated = 900,
        targetL2PercentRange = "98-100%",
        vadSilenceDurationMs = 700,
        guidance = "Stay 98-100% in the target language. Negotiate meaning purely in-character.",
    );

    companion object {
        fun forGraduatedCount(graduatedCount: Int): TaperingStage =
            entries.lastOrNull { graduatedCount >= it.minGraduated } ?: STAGE_0_ZERO_BASE
    }
}

data class SkillItem(
    val id: String,
    val languageCode: String,
    val targetScript: String,
    val phonetic: String,
    val sandhiPhonetic: String,
    val glossEn: String,
    val glossFr: String,
    val partOfSpeech: PartOfSpeech,
    val themeId: String,
    val spokenDurationMs: Int,
    val orthographyNote: String = "",
    val masteryStage: MasteryStage = MasteryStage.NEW,
    val scriptTier: ScriptTier = ScriptTier.AUDIO_FIRST,
    val stabilityDays: Double = 0.0,
    val difficulty: Double = 5.5,
    val lastReviewMs: Long = 0L,
    val dueAtMs: Long = 0L,
    val coldRecallStreak: Int = 0,
    val l1SlipCount: Int = 0,
    val medianOnsetMs: Int = 0,
) {
    fun glossFor(bridge: BridgeLanguage): String = when (bridge) {
        BridgeLanguage.ENGLISH -> glossEn
        BridgeLanguage.FRENCH -> glossFr
    }
}

/**
 * Version 1 preserves historical counts as recorded. It has no evidence breakdown.
 * A null floor share or breakdown count is unknown, not a measured zero.
 */
data class SessionScorecard(
    val sessionId: Long = 0L,
    val newItemsCount: Int = 0,
    val maxNewItemsBudget: Int = 4,
    val retrievalTurns: Int = 0,
    val introTurns: Int = 0,
    val userFloorShare: Float? = null,
    val auditorCatches: Int = 0,
    val coldRecallsPassed: Int = 0,
    val avgOnsetMs: Int = 0,
    val scoringVersion: Int = 2,
    val plannedTargetCount: Int? = null,
    val independentTargetCount: Int? = null,
    val assistedTurns: Int? = null,
    val outsidePlanReuseCount: Int? = null,
    val crossSessionWins: Int? = null,
) {
    val retrievalToIntroRatio: Float?
        get() = if (introTurns > 0) retrievalTurns.toFloat() / introTurns else null
}

enum class InCallItemStage {
    PENDING,
    T0_MOTOR_ECHO,
    R1_DELAYED,
    R2_RECOMBINED,
    R3_COLD_EXIT,
    CLEARED,
}

data class DirectorHudSnapshot(
    val episodeId: String? = null,
    val themeTitle: String = "",
    val isFluencySession: Boolean = false,
    val isPlacementSession: Boolean = false,
    val taperingStage: TaperingStage = TaperingStage.STAGE_0_ZERO_BASE,
    val introducedNewCount: Int = 0,
    val newItemBudget: Int = 4,
    val dueReviewCount: Int = 0,
    val activeTargetPhrase: String = "",
    val activeTargetPhonetic: String = "",
    val activeTargetGloss: String = "",
    val activeTargetStage: InCallItemStage = InCallItemStage.PENDING,
    val retrievalTurns: Int = 0,
    val introTurns: Int = 0,
    val auditorCatches: Int = 0,
    val coldRecallsPassed: Int = 0,
    val activeProp: LivePropState? = null,
)
