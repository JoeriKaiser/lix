package com.lix.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.PartOfSpeech
import com.lix.app.domain.model.SceneProp
import com.lix.app.domain.model.ScenePropType
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.ui.theme.LixTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeScreenUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun nextEpisodeHeroStaysVisibleWhenHistoryLoadsAfterInitialComposition() {
        val episodes = (1..10).map { index ->
            EpisodeDefinition(
                id = "zh_ep$index",
                languageCode = TargetLanguage.MANDARIN.code,
                orderIndex = index,
                title = if (index == 6) "Finding the Subway Gate" else "Episode $index",
                npcName = "Xiao Yu",
                settingSummary = "A busy intersection near Chaoyangmen.",
                targetItemIds = listOf("zh-CN:ditiezhan"),
                prop = SceneProp(ScenePropType.MAP_CARD, "Street map"),
            )
        }
        val uiState = mutableStateOf(
            CallUiState(
                hasApiKey = true,
                nextUpEpisode = null,
                episodes = emptyList(),
            ),
        )

        compose.setContent {
            LixTheme {
                HomeScreen(
                    state = uiState.value,
                    onStartEpisode = {},
                    onStartFreePractice = {},
                    onStartPlacement = {},
                    onOpenHistory = {},
                    onOpenSettings = {},
                )
            }
        }

        compose.onNodeWithContentDescription("0 of 0 phrases active", substring = true).assertIsDisplayed()

        compose.runOnIdle {
            uiState.value = uiState.value.copy(
                nextUpEpisode = episodes[5],
                episodes = episodes,
            )
        }

        compose.onNodeWithText("Up next · Episode 06").assertIsDisplayed()
        compose.onNodeWithText("Start episode").assertIsDisplayed()
    }

    @Test
    fun historySheetExpandsAndCollapsesPastCallTranscript() {
        val session = SessionRecord(
            id = 34L,
            languageCode = TargetLanguage.MANDARIN.code,
            levelId = "zero",
            startedAtMs = 1_700_000_000_000L,
            endedAtMs = 1_700_000_061_000L,
            summary = "Cafe practice",
            annotatedSummary = "Practiced ordering hot coffee.",
            entries = listOf(
                TranscriptEntry(1L, Speaker.TUTOR, "Morning! What can I get for you?", 1_000L, isFinal = true),
                TranscriptEntry(2L, Speaker.SYSTEM, "Interrupted", 2_000L, isFinal = true),
                TranscriptEntry(3L, Speaker.USER, "我要热的咖啡。", 3_000L, isFinal = true),
            ),
        )

        compose.setContent {
            LixTheme(reducedMotionOverride = true) {
                HistoryBottomSheet(
                    language = TargetLanguage.MANDARIN,
                    bridgeLanguage = BridgeLanguage.ENGLISH,
                    skillItems = emptyList(),
                    memory = null,
                    latestScorecard = null,
                    sessions = listOf(session),
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText("1m 01s", substring = true).assertIsDisplayed()
        compose.onNodeWithText("2 turns").assertIsDisplayed()
        compose.onNodeWithText("Morning! What can I get for you?").assertDoesNotExist()

        compose.onNodeWithText("Practiced ordering hot coffee.").performClick()
        compose.onNodeWithText("Morning! What can I get for you?").assertIsDisplayed()
        compose.onNodeWithText("我要热的咖啡。").assertIsDisplayed()

        compose.onNodeWithText("Practiced ordering hot coffee.").performClick()
        compose.onNodeWithText("Morning! What can I get for you?").assertDoesNotExist()
    }

    @Test
    fun historySheetShowsDueBadgeOrthographyTipAndPlaysPhraseAudio() {
        var playedSkillId: String? = null
        val skill = SkillItem(
            id = "zh-CN:duibuqi",
            languageCode = TargetLanguage.MANDARIN.code,
            targetScript = "对不起",
            phonetic = "duì bu qǐ",
            sandhiPhonetic = "duì bu qǐ",
            glossEn = "sorry",
            glossFr = "désolé",
            partOfSpeech = PartOfSpeech.POLITENESS,
            themeId = "core",
            spokenDurationMs = 900,
            orthographyNote = "duì: pronounce the hidden 'e' glide (dway)",
            masteryStage = MasteryStage.LEARNING,
            dueAtMs = 1_000L,
        )

        compose.setContent {
            LixTheme(reducedMotionOverride = true) {
                HistoryBottomSheet(
                    language = TargetLanguage.MANDARIN,
                    bridgeLanguage = BridgeLanguage.ENGLISH,
                    skillItems = listOf(skill),
                    memory = null,
                    latestScorecard = null,
                    sessions = emptyList(),
                    onDismiss = {},
                    canPlayAudio = true,
                    onPlayPhrase = { playedSkillId = it.id },
                )
            }
        }

        compose.onNodeWithText("Due").assertIsDisplayed()
        compose.onNodeWithText("duì: pronounce the hidden 'e' glide (dway)").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hear native pronunciation for 对不起").performClick()

        compose.runOnIdle {
            assertEquals("zh-CN:duibuqi", playedSkillId)
        }
    }
}
