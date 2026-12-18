package com.lix.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.CallDebriefSummary
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.EpisodeProgressRecord
import com.lix.app.domain.model.LivePropState
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.NormalizedContour
import com.lix.app.domain.model.PracticeDayRecord
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.ReplayFixItem
import com.lix.app.domain.model.SceneProp
import com.lix.app.domain.model.ScenePropItem
import com.lix.app.domain.model.ScenePropType
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillUpdateSummary
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.ToneComparisonResult
import com.lix.app.domain.model.ToneOutcome
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.ui.theme.LixColors
import com.lix.app.ui.theme.LixTheme

@Preview(name = "Phone Dark", showBackground = true, backgroundColor = 0xFF0E1116, widthDp = 412, heightDp = 892)
@Preview(name = "Large Font 1.5x", showBackground = true, backgroundColor = 0xFF0E1116, widthDp = 412, heightDp = 892, fontScale = 1.5f)
annotation class LixDevicePreviews

@LixDevicePreviews
@Composable
fun HomeScreenPreview() {
    val ep1 = EpisodeDefinition(
        id = "zh_ep01",
        languageCode = TargetLanguage.MANDARIN.code,
        orderIndex = 1,
        title = "Lin's Coffee Counter",
        npcName = "Lin",
        settingSummary = "A neighborhood coffee counter in Beijing.",
        targetItemIds = listOf("zh-CN:wo_yao", "zh-CN:kafei", "zh-CN:re_de"),
        prop = SceneProp(ScenePropType.MENU_CARD, "Menu card"),
    )
    val ep2 = EpisodeDefinition(
        id = "zh_ep02",
        languageCode = TargetLanguage.MANDARIN.code,
        orderIndex = 2,
        title = "Bumped Table Apology",
        npcName = "Mei",
        settingSummary = "A crowded cafe table at noon.",
        targetItemIds = listOf("zh-CN:duibuqi", "zh-CN:meiguanxi", "zh-CN:xiexie"),
        prop = SceneProp(ScenePropType.MENU_CARD, "Table card"),
    )
    LixTheme {
        HomeScreen(
            state = CallUiState(
                selectedLanguage = TargetLanguage.MANDARIN,
                selectedLevel = ProficiencyLevel.BEGINNER,
                hasApiKey = true,
                episodes = listOf(ep1, ep2),
                episodeProgress = mapOf(
                    "zh_ep01" to EpisodeProgressRecord("zh_ep01", TargetLanguage.MANDARIN.code, "COMPLETED", 1, 1_700_000_000_000L),
                ),
                nextUpEpisode = ep2,
                completedEpisodeCount = 1,
                activeSkillCount = 14,
                graduatedSkillCount = 4,
                dueReviewCount = 3,
                practiceDays = listOf(
                    PracticeDayRecord("2026-12-18", TargetLanguage.MANDARIN.code, coldRecalls = 5, repairedErrors = 1, spokenSeconds = 95),
                ),
            ),
            onStartEpisode = {},
            onStartFreePractice = {},
            onStartPlacement = {},
            onOpenHistory = {},
            onOpenSettings = {},
        )
    }
}

@LixDevicePreviews
@Composable
fun ScenePropTwistPreview() {
    val propState = LivePropState(
        prop = SceneProp(
            type = ScenePropType.MENU_CARD,
            title = "Lin's Coffee Counter",
            subtitle = "Morning menu",
            items = listOf(
                ScenePropItem("hot_coffee", "热咖啡", "rè kāfēi", "Hot coffee", detail = "¥28", badge = "Available"),
                ScenePropItem("iced_coffee", "冰咖啡", "bīng kāfēi", "Iced coffee", detail = "¥30", badge = "SOLD OUT", available = false),
            ),
        ),
        frictionTriggered = true,
        frictionBanner = "Ice machine is down - hot coffee only",
        mutatedItemId = "iced_coffee",
    )
    LixTheme {
        Box(
            modifier = Modifier
                .background(LixColors.Background)
                .padding(16.dp),
        ) {
            ScenePropCard(
                propState = propState,
                bridgeLanguage = BridgeLanguage.ENGLISH,
            )
        }
    }
}

@LixDevicePreviews
@Composable
fun DebriefScreenPreview() {
    val replayItem = ReplayFixItem(
        itemId = "zh-CN:duibuqi",
        targetScript = "对不起",
        sandhiPhonetic = "duì bu qǐ",
        gloss = "sorry",
        orthographyNote = "duì: pronounce the hidden 'e' glide (u-e-i)",
        reasonLabel = "Slip or retry caught",
        userPcm16k = byteArrayOf(1, 2, 3, 4),
        nativeWavBytes = byteArrayOf(1, 2, 3, 4),
        comparison = sampleComparison(ToneOutcome.SHAPE_MISMATCH, "Ending fell instead of dipping low on qǐ."),
    )
    val debrief = CallDebriefSummary(
        sessionId = 34L,
        language = TargetLanguage.MANDARIN,
        episodeId = "zh_ep02",
        episodeTitle = "Bumped Table Apology",
        durationSeconds = 186,
        scorecard = SessionScorecard(
            sessionId = 34L,
            newItemsCount = 3,
            maxNewItemsBudget = 4,
            retrievalTurns = 9,
            introTurns = 3,
            userFloorShare = 0.44f,
            coldRecallsPassed = 3,
            avgOnsetMs = 1_450,
            scoringVersion = 2,
            plannedTargetCount = 3,
            independentTargetCount = 3,
            assistedTurns = 2,
            crossSessionWins = 1,
        ),
        skillUpdates = listOf(
            SkillUpdateSummary(
                targetScript = "对不起",
                sandhiPhonetic = "duì bu qǐ",
                gloss = "sorry",
                previousStage = MasteryStage.LEARNING,
                newStage = MasteryStage.CONSOLIDATING,
                stabilityDays = 2.4,
                wasCrossSessionColdWin = true,
            ),
        ),
        crossSessionColdWins = 1,
        replayFixItems = listOf(replayItem),
        annotatedNotes = "Practiced apologizing naturally and offering coffee after bumping the table.",
        episodeCompleted = true,
    )
    LixTheme {
        Surface(color = LixColors.Background) {
            DebriefScreen(
                debrief = debrief,
                onDone = {},
                onPracticeAgain = {},
                onPlayReplayUser = {},
                onPlayReplayNative = { _, _ -> },
                onToggleReplayRetry = {},
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

private class ReplayFixItemPreviewProvider : PreviewParameterProvider<ReplayFixItem> {
    override val values: Sequence<ReplayFixItem> = sequenceOf(
        ReplayFixItem(
            itemId = "match",
            targetScript = "咖啡",
            sandhiPhonetic = "kā fēi",
            gloss = "coffee",
            orthographyNote = "",
            reasonLabel = "Tone contour check",
            userPcm16k = byteArrayOf(1, 2, 3, 4),
            nativeWavBytes = byteArrayOf(1, 2, 3, 4),
            comparison = sampleComparison(ToneOutcome.AGREEMENT, "Shape matches native high-level tones."),
        ),
        ReplayFixItem(
            itemId = "mismatch",
            targetScript = "不客气",
            sandhiPhonetic = "bú kè qi",
            gloss = "you're welcome",
            orthographyNote = "",
            reasonLabel = "Slip or retry caught",
            userPcm16k = byteArrayOf(1, 2, 3, 4),
            nativeWavBytes = byteArrayOf(1, 2, 3, 4),
            comparison = sampleComparison(ToneOutcome.SHAPE_MISMATCH, "Start rose too flat on bú."),
        ),
        ReplayFixItem(
            itemId = "omission",
            targetScript = "多少钱",
            sandhiPhonetic = "duō shao qián",
            gloss = "how much",
            orthographyNote = "",
            reasonLabel = "Missing syllable",
            userPcm16k = byteArrayOf(1, 2, 3, 4),
            nativeWavBytes = byteArrayOf(1, 2, 3, 4),
            contourComparable = false,
        ),
    )
}

@Preview(name = "ReplayFix States", showBackground = true, backgroundColor = 0xFF0E1116, widthDp = 412)
@Composable
fun ReplayFixCardStatesPreview(
    @PreviewParameter(ReplayFixItemPreviewProvider::class) item: ReplayFixItem,
) {
    LixTheme {
        Box(
            modifier = Modifier
                .background(LixColors.Background)
                .padding(16.dp),
        ) {
            ReplayFixCard(
                item = item,
                onPlayUser = {},
                onPlayNative = {},
                onToggleRetry = {},
            )
        }
    }
}

@Preview(name = "Mandarin Transcript", showBackground = true, backgroundColor = 0xFF0E1116, widthDp = 412)
@Composable
fun MandarinTranscriptPreview() {
    val phonetics = MandarinPhoneticsEngine(
        mapOf("对不起" to "dui4 bu5 qi3", "咖啡" to "ka1 fei1", "我要" to "wo3 yao4"),
    )
    LixTheme {
        Column(
            modifier = Modifier
                .background(LixColors.Background)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(color = LixColors.SurfaceElevated) {
                ProgressiveTranscriptContent(
                    entry = TranscriptEntry(1L, Speaker.TUTOR, "Say 对不起 (sorry) then 我要咖啡.", 1_000L, isFinal = true),
                    language = TargetLanguage.MANDARIN,
                    displayMode = ScriptDisplayMode.PINYIN_FIRST,
                    maskTutorText = true,
                    phonetics = phonetics,
                    onPeek = {},
                )
            }
            Surface(color = LixColors.SurfaceElevated) {
                ProgressiveTranscriptContent(
                    entry = TranscriptEntry(2L, Speaker.TUTOR, "Say 对不起 (sorry) then 我要咖啡.", 2_000L, isFinal = true),
                    language = TargetLanguage.MANDARIN,
                    displayMode = ScriptDisplayMode.PINYIN_FIRST,
                    maskTutorText = false,
                    phonetics = phonetics,
                    onPeek = {},
                )
            }
        }
    }
}

private fun sampleComparison(outcome: ToneOutcome, diagnosis: String): ToneComparisonResult {
    val native = NormalizedContour(
        points = listOf(4.6f, 4.7f, 4.6f, 4.5f, 4.6f, 4.7f, 4.6f, 4.6f),
        minHz = 180f,
        maxHz = 310f,
        voicedFrameCount = 24,
        hasSpeakerBounds = true,
    )
    val user = NormalizedContour(
        points = if (outcome == ToneOutcome.SHAPE_MISMATCH) {
            listOf(3.0f, 2.8f, 2.4f, 2.0f, 1.8f, 1.7f, 1.6f, 1.5f)
        } else {
            listOf(4.4f, 4.5f, 4.5f, 4.4f, 4.5f, 4.6f, 4.5f, 4.5f)
        },
        minHz = 110f,
        maxHz = 210f,
        voicedFrameCount = 22,
        hasSpeakerBounds = true,
    )
    return ToneComparisonResult(
        userContour = user,
        nativeContour = native,
        shapeError = if (outcome == ToneOutcome.SHAPE_MISMATCH) 1.45f else 0.25f,
        registerShift = -0.15f,
        diagnosis = diagnosis,
        outcome = outcome,
    )
}
