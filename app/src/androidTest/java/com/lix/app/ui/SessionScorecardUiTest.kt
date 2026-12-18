package com.lix.app.ui

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.CallDebriefSummary
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.EpisodeProgressRecord
import com.lix.app.domain.model.SceneProp
import com.lix.app.domain.model.ScenePropType
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.ui.theme.LixTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionScorecardUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun reviewDebriefShowsPracticeAndSeparateCountsWithoutAnIntroductionRatio() {
        val debrief = mutableStateOf(
            CallDebriefSummary(
                sessionId = 29L,
                episodeId = "subway",
                episodeTitle = "Outside the Subway",
                durationSeconds = 127,
                scorecard = SessionScorecard(
                    scoringVersion = 2,
                    retrievalTurns = 1,
                    plannedTargetCount = 4,
                    independentTargetCount = 1,
                    assistedTurns = 2,
                    outsidePlanReuseCount = 2,
                ),
                skillUpdates = emptyList(),
                crossSessionColdWins = 0,
                episodeCompleted = false,
            ),
        )
        compose.setContent {
            LixTheme {
                DebriefScreen(
                    debrief = debrief.value,
                    onDone = {},
                    onPracticeAgain = {},
                    onPlayReplayUser = {},
                    onPlayReplayNative = { _, _ -> },
                    onToggleReplayRetry = {},
                )
            }
        }

        compose.onNodeWithText("Practice saved. Episode not completed in this call.").assertIsDisplayed()
        compose.onNodeWithText("Episode completed").assertDoesNotExist()
        compose.onNodeWithText("Call duration: 127 seconds").assertIsDisplayed()
        compose.onNodeWithText("Planned phrases used on your own: 1 of 4").assertExists()
        compose.onNodeWithText("Independent recall turns: 1").assertExists()
        compose.onNodeWithText("Turns with help: 2").assertExists()
        compose.onNodeWithText("Phrases reused on your own outside the plan: 2").assertExists()
        compose.onNodeWithText("Verified recalls across calls: Unavailable").assertExists()
        compose.onNodeWithText("Your share of speaking time: Unavailable").assertExists()
        compose.onNodeWithText("No confirmed introductions").assertExists()
        compose.onNodeWithText("per introduction", substring = true).assertDoesNotExist()

        compose.runOnIdle { debrief.value = debrief.value.copy(episodeCompleted = true) }
        compose.onNodeWithText("Episode completed").assertIsDisplayed()
        compose.onNodeWithText("Practice saved. Episode not completed in this call.").assertDoesNotExist()

        compose.runOnIdle { debrief.value = debrief.value.copy(episodeCompleted = null) }
        compose.onNodeWithText("Episode completed").assertDoesNotExist()
        compose.onNodeWithText("Practice saved. Episode not completed in this call.").assertDoesNotExist()
    }

    @Test
    fun historyPreservesLegacyCountsWithoutCallingThemVerified() {
        val scorecard = mutableStateOf(
            SessionScorecard(
                scoringVersion = 1,
                retrievalTurns = 4,
                coldRecallsPassed = 3,
            ),
        )
        compose.setContent {
            LixTheme {
                HistoryBottomSheet(
                    language = TargetLanguage.MANDARIN,
                    bridgeLanguage = BridgeLanguage.ENGLISH,
                    skillItems = emptyList(),
                    memory = null,
                    latestScorecard = scorecard.value,
                    sessions = emptyList(),
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText("Recorded recall turns: 4").assertIsDisplayed()
        compose.onNodeWithText("Recorded cold recalls (unverified): 3").assertIsDisplayed()
        compose.onNodeWithText("Recorded introductions: 0").assertExists()
        compose.onNodeWithText("Verified cold recalls", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Planned phrases", substring = true).assertDoesNotExist()
        compose.onNodeWithText("per introduction", substring = true).assertDoesNotExist()

        compose.runOnIdle {
            scorecard.value = SessionScorecard(
                scoringVersion = 2,
                retrievalTurns = 3,
                introTurns = 1,
                plannedTargetCount = 2,
                assistedTurns = 0,
            )
        }
        compose.onNodeWithText("Planned phrases: 2").assertExists()
        compose.onNodeWithText("Planned phrases used on your own: Unavailable").assertExists()
        compose.onNodeWithText("Turns with help: 0").assertExists()
        compose.onNodeWithText("New phrases introduced: 1").assertExists()
        compose.onNodeWithText("Recall turns per introduction", substring = true).assertExists()
        compose.onNodeWithText("Recorded cold recalls", substring = true).assertDoesNotExist()
    }

    @Test
    fun unfinishedEpisodeStaysNextUntilCompletionAndEveryEpisodeRemainsSelectable() {
        val first = episode("cafe", 1, "Coffee counter")
        val second = episode("subway", 2, "Outside the Subway")
        val third = episode("hotel", 3, "Hotel lobby")
        val episodes = listOf(first, second, third)
        val progress = mutableStateOf(mapOf(first.id to completed(first)))
        val screen = mutableStateOf(0)
        var selected: EpisodeDefinition? = null
        compose.setContent {
            LixTheme {
                key(screen.value) {
                    val saved = progress.value
                    HomeScreen(
                        state = CallUiState(
                            hasApiKey = true,
                            episodes = episodes,
                            episodeProgress = saved,
                            nextUpEpisode = CallViewModel.selectNextUpEpisode(episodes, saved),
                            completedEpisodeCount = saved.values.count { it.completedCount > 0 },
                        ),
                        onStartEpisode = { selected = it },
                        onStartFreePractice = {},
                        onStartPlacement = {},
                        onOpenHistory = {},
                        onOpenSettings = {},
                    )
                }
            }
        }

        // A saved partial call has not added a completion for the second episode.
        compose.onNodeWithText("Start episode").performClick()
        compose.runOnIdle { assertEquals(second, selected) }
        val incomplete = hasText("1 of 3 completed")
        compose.onNode(hasScrollAction()).performScrollToNode(incomplete)
        compose.onNode(incomplete).assertIsDisplayed()
        for (episode in episodes) {
            val row = hasText(episode.title) and hasClickAction()
            compose.onNode(hasScrollAction()).performScrollToNode(row)
            compose.onNode(row).performClick()
            compose.runOnIdle { assertEquals(episode, selected) }
        }

        compose.runOnIdle { progress.value += second.id to completed(second) }
        compose.onNode(hasScrollAction()).performScrollToIndex(0)
        compose.onNodeWithText("Start episode").performClick()
        compose.runOnIdle { assertEquals(third, selected) }

        // Recreate the screen from the same saved completion records.
        compose.runOnIdle { screen.value++ }
        compose.onNodeWithText("Start episode").performClick()
        compose.runOnIdle { assertEquals(third, selected) }
        val complete = hasText("2 of 3 completed")
        compose.onNode(hasScrollAction()).performScrollToNode(complete)
        compose.onNode(complete).assertIsDisplayed()
    }

    private fun episode(id: String, order: Int, title: String): EpisodeDefinition = EpisodeDefinition(
        id = id,
        languageCode = TargetLanguage.MANDARIN.code,
        orderIndex = order,
        title = title,
        npcName = "Wei",
        settingSummary = "Practice with Wei.",
        targetItemIds = listOf("phrase"),
        prop = SceneProp(ScenePropType.MAP_CARD, "Map"),
    )

    private fun completed(episode: EpisodeDefinition): EpisodeProgressRecord = EpisodeProgressRecord(
        episodeId = episode.id,
        languageCode = episode.languageCode,
        status = "COMPLETED",
        completedCount = 1,
    )
}
