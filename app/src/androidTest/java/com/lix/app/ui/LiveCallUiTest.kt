package com.lix.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.DirectorHudSnapshot
import com.lix.app.domain.model.InCallItemStage
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.model.TurnPhase
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.ui.theme.LixTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LiveCallUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun largeTextHintDoesNotRevealMaskedTutorLineUntilPeek() {
        var hints = 0
        var peeks = 0
        val state = CallUiState(
            callState = CallState.Active(TurnPhase.RESPONDING),
            directorHud = DirectorHudSnapshot(
                activeTargetPhrase = "咖啡",
                activeTargetStage = InCallItemStage.R1_DELAYED,
            ),
        )
        val phonetics = MandarinPhoneticsEngine(mapOf("咖啡" to "ka1 fei1"))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                LixTheme(reducedMotionOverride = true) {
                    Column {
                        ProgressiveTranscriptContent(
                            TranscriptEntry(1L, Speaker.TUTOR, "咖啡", 1L, isFinal = false),
                            TargetLanguage.MANDARIN, ScriptDisplayMode.PINYIN_FIRST, true, phonetics,
                        ) { peeks++ }
                        BottomCallDock(state, {}, {}, {}, {}, {}, { hints++ })
                    }
                }
            }
        }
        compose.onNodeWithText("Hint").assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription("咖啡", substring = true).assertDoesNotExist()
        compose.onNodeWithText("咖啡", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Peek transcript").assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription("kā", substring = true).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, hints)
            assertEquals(1, peeks)
        }
    }
}
