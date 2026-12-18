package com.lix.app.session

import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TransportEvent
import com.lix.app.domain.port.PlaybackTiming
import com.lix.app.fakes.FakeAudioCapture
import com.lix.app.fakes.FakeAudioPlayback
import com.lix.app.fakes.FakeAudioRouting
import com.lix.app.fakes.FakeCallService
import com.lix.app.fakes.FakePostSessionAnalyzer
import com.lix.app.fakes.FakeTransport
import com.lix.app.fakes.FakeTurnAuditor
import com.lix.app.fakes.InMemorySessionRepository
import com.lix.app.fakes.ScopedFakePreferences
import com.lix.app.pedagogy.PedagogicalDirector
import com.lix.app.phonetics.MandarinPhoneticsEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Seeded deterministic event-order simulator exercising legal race interleavings across
 * VoiceActivity(true/false), tutor output, TurnComplete, barge-in Interrupted, mute, and reconnects.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DirectorEventOrderSimulationTest {

    @Test
    fun `director and session controller preserve invariants across 30 seeded event interleavings`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val phonetics = MandarinPhoneticsEngine(
            mapOf(
                "我" to "wo3",
                "要" to "yao4",
                "咖" to "ka1",
                "啡" to "fei1",
                "热" to "re4",
                "的" to "de5",
                "谢" to "xie4",
            ),
        )
        val tutorLines = listOf(
            "Say 我要 (wǒ yào) for I want.",
            "Nice! Now try 咖啡 (kā fēi) for coffee.",
            "Good! What about 热的 (rè de) for hot?",
            "Try ordering hot coffee now.",
        )
        val userLines = listOf("我要", "咖啡", "热的", "我要热的咖啡", "谢谢")

        for (seed in 1..30) {
            val rng = Random(seed)
            var nowMs = 1_700_000_000_000L + seed * 100_000L
            var nanos = 1_000_000_000L
            val transport = FakeTransport()
            val repo = InMemorySessionRepository(seedStarterCurriculum = true)
            val prefs = ScopedFakePreferences(apiKey = "test-key", silenceGate = true)
            val director = PedagogicalDirector(phonetics)

            val trace = mutableListOf<String>()
            suspend fun emit(event: TransportEvent) {
                trace += "${nowMs}:${event.javaClass.simpleName}"
                transport.emit(event)
                runCurrent()
            }

            var userSpeaking = false
            var directiveWhileUserSpeaking = false
            val guardedTransport = object : com.lix.app.domain.port.VoiceSessionTransport by transport {
                override fun sendSilentDirectorDirective(directive: String) {
                    if (userSpeaking) directiveWhileUserSpeaking = true
                    transport.sendSilentDirectorDirective(directive)
                }
            }

            val controller = VoiceSessionController(
                audioRouting = FakeAudioRouting(),
                audioCapture = FakeAudioCapture(),
                audioPlayback = FakeAudioPlayback(PlaybackTiming(renderedMs = 8_000L, reliable = true)),
                transport = guardedTransport,
                repository = repo,
                preferences = prefs,
                callService = FakeCallService(),
                director = director,
                turnAuditor = FakeTurnAuditor(),
                postSessionAnalyzer = FakePostSessionAnalyzer(),
                clockMs = { nowMs },
                reconnectDelayMs = { 0L },
                dispatcher = dispatcher,
                audioLifecycleDispatcher = dispatcher,
                monotonicNanos = { nanos },
            )

            controller.startSession(TargetLanguage.MANDARIN, ProficiencyLevel.ZERO)
            advanceUntilIdle()
            emit(TransportEvent.SetupComplete)
            advanceUntilIdle()

            // Opening tutor turn.
            nowMs += 2_000L
            nanos += 2_000_000_000L
            emit(TransportEvent.OutputTranscriptDelta(tutorLines[0]))
            emit(TransportEvent.TurnComplete)
            advanceUntilIdle()

            var learnerSpoke = false
            val rounds = 4 + rng.nextInt(4)
            for (round in 0 until rounds) {
                nowMs += 15_000L + rng.nextInt(35_000)
                nanos += 15_000_000_000L

                val learnerText = userLines[rng.nextInt(userLines.size)]
                val tutorText = tutorLines[rng.nextInt(tutorLines.size)]

                // Randomly interleave VoiceActivity(false) before or after tutor output begins.
                userSpeaking = true
                emit(TransportEvent.VoiceActivity(true))
                emit(TransportEvent.InputTranscriptDelta(learnerText))
                learnerSpoke = true

                val vadEndsAfterTutorStarts = rng.nextBoolean()
                if (!vadEndsAfterTutorStarts) {
                    userSpeaking = false
                    emit(TransportEvent.VoiceActivity(false))
                }

                if (rng.nextInt(5) == 0) {
                    controller.toggleMute()
                    controller.toggleMute()
                }

                emit(TransportEvent.OutputTranscriptDelta(tutorText))
                if (vadEndsAfterTutorStarts) {
                    userSpeaking = false
                    emit(TransportEvent.VoiceActivity(false))
                }

                // Randomly simulate barge-in interruption vs normal TurnComplete.
                if (rng.nextInt(4) == 0) {
                    emit(TransportEvent.Interrupted)
                } else {
                    emit(TransportEvent.TurnComplete)
                }

                // Occasionally simulate a mid-call resumable disconnect + reconnect.
                if (round == 2 && rng.nextInt(4) == 0) {
                    emit(TransportEvent.SessionResumptionUpdated("resume-$seed", resumable = true))
                    emit(TransportEvent.Closed(1006, "transient"))
                    advanceUntilIdle()
                    emit(TransportEvent.SetupComplete)
                }
                advanceUntilIdle()
            }

            controller.endSession()
            advanceUntilIdle()

            assertEquals("Seed $seed $trace: must return to Idle after endSession", CallState.Idle, controller.callState.value)
            assertTrue("Seed $seed $trace: must never emit [DIRECTOR] directive during learner speech", !directiveWhileUserSpeaking)
            if (learnerSpoke) {
                assertEquals("Seed $seed $trace: must save exactly one session", 1, repo.getSessionCount(TargetLanguage.MANDARIN))
                val card = repo.getLatestScorecard(TargetLanguage.MANDARIN)
                assertNotNull("Seed $seed $trace: must persist a scorecard", card)
                assertEquals("Seed $seed $trace: scoringVersion must be 2", 2, card!!.scoringVersion)
                assertTrue(
                    "Seed $seed $trace: introduced (${card.newItemsCount}) must not exceed budget (${card.maxNewItemsBudget})",
                    card.newItemsCount <= card.maxNewItemsBudget,
                )
                assertTrue("Seed $seed $trace: retrievalTurns must be non-negative", card.retrievalTurns >= 0)
            }
        }
    }
}
