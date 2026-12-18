package com.lix.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.SceneProp
import com.lix.app.domain.model.ScenePropType
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.ui.theme.LixTheme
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
}
