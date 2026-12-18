package com.lix.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class ScenePropType {
    MENU_CARD,
    RECEIPT_CARD,
    MAP_CARD,
    CHECKIN_CARD,
}

@Serializable
data class ScenePropItem(
    val id: String,
    val script: String,
    val phonetic: String = "",
    val glossEn: String,
    val glossFr: String = "",
    val detail: String = "",
    val badge: String = "",
    val available: Boolean = true,
) {
    fun glossFor(bridge: BridgeLanguage): String = when (bridge) {
        BridgeLanguage.ENGLISH -> glossEn
        BridgeLanguage.FRENCH -> glossFr.ifBlank { glossEn }
    }
}

@Serializable
data class SceneProp(
    val type: ScenePropType,
    val title: String,
    val subtitle: String = "",
    val items: List<ScenePropItem> = emptyList(),
)

@Serializable
data class PropMutation(
    val itemId: String,
    val badge: String = "",
    val available: Boolean = true,
    val detailOverride: String? = null,
)

@Serializable
data class FrictionEvent(
    val triggerAfterR1Count: Int = 2,
    val bannerText: String,
    val propMutation: PropMutation? = null,
    val verbalCue: String,
)

@Serializable
data class EpisodeDefinition(
    val id: String,
    val languageCode: String,
    val orderIndex: Int,
    val title: String,
    val npcName: String,
    val settingSummary: String,
    val targetItemIds: List<String>,
    val prop: SceneProp,
    val frictionEvent: FrictionEvent? = null,
)

data class LivePropState(
    val prop: SceneProp,
    val frictionTriggered: Boolean = false,
    val frictionBanner: String = "",
    val mutatedItemId: String? = null,
)

data class EpisodeProgressRecord(
    val episodeId: String,
    val languageCode: String,
    val status: String,
    val completedCount: Int = 0,
    val lastPlayedMs: Long = 0L,
)

data class PracticeDayRecord(
    val dateIso: String,
    val languageCode: String,
    val coldRecalls: Int = 0,
    val repairedErrors: Int = 0,
    val spokenSeconds: Int = 0,
)

data class WhisperHint(
    val itemId: String,
    val step: Int, // 1 = first syllable cue, 2 = full Pinyin + gloss
    val cuePhonetic: String,
    val cueHanzi: String,
    val gloss: String,
    val orthographyNote: String = "",
)

data class SkillUpdateSummary(
    val targetScript: String,
    val sandhiPhonetic: String,
    val gloss: String,
    val previousStage: MasteryStage,
    val newStage: MasteryStage,
    val stabilityDays: Double,
    val wasCrossSessionColdWin: Boolean,
)

data class CallDebriefSummary(
    val sessionId: Long,
    val language: TargetLanguage = TargetLanguage.MANDARIN,
    val episodeId: String?,
    val episodeTitle: String,
    val durationSeconds: Int,
    val scorecard: SessionScorecard,
    val skillUpdates: List<SkillUpdateSummary>,
    val crossSessionColdWins: Int,
    val completedSessionCount: Int = 0,
    val replayFixItems: List<ReplayFixItem> = emptyList(),
    val annotatedNotes: String = "",
    val notesPending: Boolean = false,
    val episodeCompleted: Boolean? = null,
)

data class PlacementResult(
    val language: TargetLanguage,
    val recommendedLevel: ProficiencyLevel,
    val promotedSkillCount: Int,
    val summary: String,
)
