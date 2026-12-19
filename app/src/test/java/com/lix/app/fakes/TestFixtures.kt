package com.lix.app.fakes

import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.PartOfSpeech
import com.lix.app.domain.model.SceneProp
import com.lix.app.domain.model.ScenePropType
import com.lix.app.domain.model.ScriptTier
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry

/**
 * Explicit domain fixture builders. Keep domain-critical grading fields (masteryStage, dueAtMs,
 * lastReviewMs, coldRecallStreak) explicit at call sites so test intent remains transparent.
 */
fun testSkillItem(
    id: String,
    targetScript: String,
    phonetic: String,
    glossEn: String,
    language: TargetLanguage = TargetLanguage.MANDARIN,
    sandhiPhonetic: String = phonetic,
    glossFr: String = glossEn,
    partOfSpeech: PartOfSpeech = PartOfSpeech.POLITENESS,
    themeId: String = "zh_cafe",
    spokenDurationMs: Int = 800,
    orthographyNote: String = "",
    masteryStage: MasteryStage = MasteryStage.NEW,
    scriptTier: ScriptTier = ScriptTier.AUDIO_FIRST,
    stabilityDays: Double = 0.0,
    difficulty: Double = 5.5,
    lastReviewMs: Long = 0L,
    dueAtMs: Long = 0L,
    coldRecallStreak: Int = 0,
    medianOnsetMs: Int = 0,
): SkillItem = SkillItem(
    id = id,
    languageCode = language.code,
    targetScript = targetScript,
    phonetic = phonetic,
    sandhiPhonetic = sandhiPhonetic,
    glossEn = glossEn,
    glossFr = glossFr,
    partOfSpeech = partOfSpeech,
    themeId = themeId,
    spokenDurationMs = spokenDurationMs,
    orthographyNote = orthographyNote,
    masteryStage = masteryStage,
    scriptTier = scriptTier,
    stabilityDays = stabilityDays,
    difficulty = difficulty,
    lastReviewMs = lastReviewMs,
    dueAtMs = dueAtMs,
    coldRecallStreak = coldRecallStreak,
    medianOnsetMs = medianOnsetMs,
)

fun testEpisode(
    id: String,
    orderIndex: Int,
    language: TargetLanguage = TargetLanguage.MANDARIN,
    title: String = "Episode $orderIndex",
    targetItemIds: List<String> = listOf("zh-CN:xiexie"),
): EpisodeDefinition = EpisodeDefinition(
    id = id,
    languageCode = language.code,
    orderIndex = orderIndex,
    title = title,
    npcName = "Lin",
    settingSummary = "Neighborhood cafe",
    targetItemIds = targetItemIds,
    prop = SceneProp(ScenePropType.MENU_CARD, "Menu"),
)

fun testSessionRecord(
    id: Long = 0L,
    language: TargetLanguage = TargetLanguage.MANDARIN,
    startedAtMs: Long = 1_000L,
    endedAtMs: Long = 61_000L,
    summary: String = "Cafe practice",
    annotatedSummary: String = "",
    entries: List<TranscriptEntry> = emptyList(),
): SessionRecord = SessionRecord(
    id = id,
    languageCode = language.code,
    levelId = "zero",
    startedAtMs = startedAtMs,
    endedAtMs = endedAtMs,
    summary = summary,
    annotatedSummary = annotatedSummary,
    entries = entries,
)
