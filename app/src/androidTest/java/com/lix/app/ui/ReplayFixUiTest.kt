package com.lix.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lix.app.domain.model.NormalizedContour
import com.lix.app.domain.model.ReplayFixItem
import com.lix.app.domain.model.ToneComparisonResult
import com.lix.app.domain.model.ToneOutcome
import com.lix.app.ui.theme.LixTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplayFixUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun omissionCanBePlayedButIsNotAnInsufficientPitchSample() {
        val omission = clip().copy(contourComparable = false)
        val item = mutableStateOf(omission)
        var userPlays = 0
        showCard(item, onPlayUser = { userPlays++ })

        textContaining("Part of the phrase is missing").assertExists()
        textContaining("Not enough clear speech").assertDoesNotExist()
        textContaining("Your pitch: solid").assertDoesNotExist()
        button("Play yours: 为什么").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, userPlays)
            item.value = omission.copy(
                contourComparable = true,
                hasRetried = true,
                userPcm16k = byteArrayOf(2, 0),
            )
        }

        textContaining("Part of the phrase is missing").assertDoesNotExist()
        textContaining("Not enough clear speech").assertExists()
        textContaining("Your pitch: solid").assertDoesNotExist()
    }

    @Test
    fun shapeAndHeightGiveDifferentPitchFeedback() {
        val clip = clip()
        val item = mutableStateOf(clip.copy(comparison = comparison(ToneOutcome.SHAPE_MISMATCH)))
        showCard(item)

        textContaining("The pitch shapes differ").assertExists()
        textContaining("Try lowering your pitch toward the end").assertExists()
        compose.runOnIdle {
            item.value = clip.copy(comparison = comparison(ToneOutcome.SHAPE_ONLY))
        }

        textContaining("The pitch shapes differ").assertDoesNotExist()
        textContaining("Pitch height is uncertain").assertExists()
        textContaining("The lines show shape only").assertExists()
        compose.runOnIdle {
            item.value = clip.copy(comparison = comparison(ToneOutcome.HEIGHT_DIFFERENCE, registerShift = -1.2f))
        }

        textContaining("The pitch shapes are close, but the heights differ").assertExists()
        textContaining("a little higher in your range").assertExists()
        textContaining("Try lowering your pitch toward the end").assertDoesNotExist()
        textContaining("Pitch height is uncertain").assertDoesNotExist()
        compose.runOnIdle {
            item.value = clip.copy(comparison = comparison(ToneOutcome.AGREEMENT, registerShift = 0.1f))
        }

        textContaining("Pitch shape and relative height are both close to the reference").assertExists()
        textContaining("the heights differ").assertDoesNotExist()
    }

    @Test
    fun accessiblePlaybackAndRetryDoNotKeepAnOldPitchResult() {
        val original = clip().copy(comparison = comparison(ToneOutcome.SHAPE_MISMATCH))
        val item = mutableStateOf(original)
        var userPlays = 0
        val nativeSpeeds = mutableListOf<Boolean>()
        showCard(
            item,
            onPlayUser = { userPlays++ },
            onPlayNative = { nativeSpeeds.add(it) },
            onToggleRetry = {
                item.value = if (item.value.isRecordingRetry) {
                    original.copy(
                        userPcm16k = byteArrayOf(),
                        comparison = null,
                        hasRetried = true,
                        isAnalyzingPitch = true,
                    )
                } else {
                    original.copy(isRecordingRetry = true)
                }
            },
        )

        textContaining("The pitch shapes differ").assertExists()
        textContaining("Your pitch: solid").assertExists()
        button("Play yours: 为什么").assertIsEnabled().performClick()
        button("Play native reference for 为什么").assertIsEnabled().performClick()
        button("Play at 0.75x: native reference for 为什么").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, userPlays)
            assertEquals(listOf(false, true), nativeSpeeds)
        }

        button("Record retry for 为什么").assertIsEnabled().performClick()
        button("Play yours: 为什么").assertIsNotEnabled()
        button("Play native reference for 为什么").assertIsNotEnabled()
        button("Play at 0.75x: native reference for 为什么").assertIsNotEnabled()
        button("Move on from 为什么").assertIsNotEnabled()
        textContaining("Say just this phrase").assertExists()
        textContaining("The pitch shapes differ").assertDoesNotExist()
        textContaining("Your pitch: solid").assertDoesNotExist()

        button("Stop recording 为什么").assertIsEnabled().performClick()
        textContaining("Latest retry").assertExists()
        textContaining("Comparing pitch").assertExists()
        textContaining("No recording to compare").assertDoesNotExist()
        textContaining("Not enough clear speech").assertDoesNotExist()
        textContaining("The pitch shapes differ").assertDoesNotExist()
        textContaining("Your pitch: solid").assertDoesNotExist()
        button("Play yours: 为什么").assertIsNotEnabled()
        button("Play native reference for 为什么").assertIsEnabled()
        compose.runOnIdle {
            item.value = item.value.copy(userPcm16k = byteArrayOf(2, 0), isAnalyzingPitch = false)
        }
        textContaining("Comparing pitch").assertDoesNotExist()
        textContaining("Not enough clear speech").assertExists()
        textContaining("The pitch shapes differ").assertDoesNotExist()
        textContaining("Your pitch: solid").assertDoesNotExist()
        button("Play yours: 为什么").assertIsEnabled()
        button("Move on from 为什么").assertIsEnabled().performClick()
        compose.onNodeWithContentDescription("Record retry for 为什么").assertDoesNotExist()
        textContaining("Not enough clear speech").assertDoesNotExist()
        button("Review again: 为什么").assertIsEnabled().performClick()
        button("Record retry for 为什么").assertIsEnabled()
        textContaining("Not enough clear speech").assertExists()
    }

    @Test
    fun missingReferenceLeavesLearnerAudioAvailableWithoutAPitchVerdict() {
        val pending = clip().copy(nativeWavBytes = null, isLoadingNative = true)
        val item = mutableStateOf(pending)
        showCard(item)

        textContaining("Loading native audio").assertExists()
        textContaining("Not enough clear speech").assertDoesNotExist()
        button("Play native reference for 为什么").assertIsNotEnabled()
        button("Play at 0.75x: native reference for 为什么").assertIsNotEnabled()
        button("Play yours: 为什么").assertIsEnabled()
        compose.runOnIdle { item.value = pending.copy(isLoadingNative = false) }

        textContaining("Native audio is unavailable").assertExists()
        textContaining("Not enough clear speech").assertDoesNotExist()
        textContaining("Your pitch: solid").assertDoesNotExist()
        button("Play native reference for 为什么").assertIsNotEnabled()
        button("Play yours: 为什么").assertIsEnabled()
        button("Move on from 为什么").assertIsEnabled()
    }

    private fun showCard(
        item: State<ReplayFixItem>,
        onPlayUser: () -> Unit = {},
        onPlayNative: (Boolean) -> Unit = {},
        onToggleRetry: () -> Unit = {},
    ) = compose.setContent {
        LixTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ReplayFixCard(item.value, onPlayUser, onPlayNative, onToggleRetry)
            }
        }
    }

    private fun button(label: String) = compose.onNodeWithContentDescription(label)
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

    private fun textContaining(text: String) = compose.onNodeWithText(text, substring = true)

    private fun clip() = ReplayFixItem(
        itemId = "why",
        targetScript = "为什么",
        sandhiPhonetic = "wèishénme",
        gloss = "Why?",
        reasonLabel = "Tone contour check",
        userPcm16k = byteArrayOf(1, 0),
        nativeWavBytes = byteArrayOf(1),
    )

    private fun comparison(outcome: ToneOutcome, registerShift: Float? = null): ToneComparisonResult {
        val native = NormalizedContour(
            points = listOf(4f, 4f, 3f, 3f, 2f, 2f),
            minHz = 100f,
            maxHz = 180f,
            voicedFrameCount = 12,
            hasSpeakerBounds = registerShift != null,
        )
        val mismatch = outcome == ToneOutcome.SHAPE_MISMATCH
        return ToneComparisonResult(
            userContour = if (mismatch) native.copy(points = List(6) { 3f }) else native,
            nativeContour = native,
            shapeError = if (mismatch) 0.8f else 0.2f,
            registerShift = registerShift,
            diagnosis = when (outcome) {
                ToneOutcome.SHAPE_MISMATCH -> "Try lowering your pitch toward the end."
                ToneOutcome.HEIGHT_DIFFERENCE -> "Try saying the phrase a little higher in your range."
                ToneOutcome.SHAPE_ONLY, ToneOutcome.AGREEMENT -> ""
            },
            outcome = outcome,
        )
    }
}
