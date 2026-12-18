package com.lix.app.session

import com.lix.app.data.AssetEpisodeCatalog
import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.PlacementResult
import com.lix.app.domain.model.PracticeDayRecord
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.QuickAction
import com.lix.app.domain.model.ScriptTier
import com.lix.app.domain.model.SessionAnalysisResult
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.model.TransportEvent
import com.lix.app.domain.model.TurnPhase
import com.lix.app.domain.model.VoiceSessionConfig
import com.lix.app.domain.port.AppPreferencesPort
import com.lix.app.domain.port.AudioCapturePort
import com.lix.app.domain.port.AudioPlaybackPort
import com.lix.app.domain.port.AudioRoutingPort
import com.lix.app.domain.port.CallServicePort
import com.lix.app.domain.port.PlacementEvaluatorPort
import com.lix.app.domain.port.PlaybackTiming
import com.lix.app.domain.port.PostSessionAnalyzerPort
import com.lix.app.domain.port.SessionRepository
import com.lix.app.domain.port.TurnAuditVerdict
import com.lix.app.domain.port.TurnAuditorPort
import com.lix.app.domain.port.VoiceSessionTransport
import com.lix.app.fakes.InMemorySessionRepository
import com.lix.app.pedagogy.PedagogicalDirector
import com.lix.app.phonetics.MandarinPhoneticsEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceSessionControllerTest {

    private fun testDirector(): PedagogicalDirector =
        PedagogicalDirector(
            MandarinPhoneticsEngine(
                mapOf(
                    "我要" to "wo3 yao4",
                    "咖啡" to "ka1 fei1",
                    "你好" to "ni3 hao3",
                    "吗" to "ma5",
                ),
            ),
        )

    @Test
    fun `missing API key fails cleanly without acquiring audio hardware or foreground service`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val routing = FakeAudioRouting()
        val capture = FakeAudioCapture()
        val playback = FakeAudioPlayback()
        val transport = FakeTransport()
        val repo = FakeSessionRepository()
        val prefs = FakePreferences(apiKey = "")
        val callService = FakeCallService()

        val controller = VoiceSessionController(
            audioRouting = routing,
            audioCapture = capture,
            audioPlayback = playback,
            transport = transport,
            repository = repo,
            preferences = prefs,
            callService = callService,
            director = testDirector(),
            turnAuditor = FakeTurnAuditor(),
            postSessionAnalyzer = FakeAnalyzer(),
            reconnectDelayMs = { 0L },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )

        controller.startSession(TargetLanguage.MANDARIN, ProficiencyLevel.ZERO)
        advanceUntilIdle()

        assertTrue(controller.callState.value is CallState.Error)
        assertFalse(routing.acquired)
        assertFalse(capture.started)
        assertFalse(playback.started)
        assertFalse(callService.running)
    }

    @Test
    fun `full session covers Director steering, AudioFocus pause, resumption, FSRS skill persistence, and scorecard`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val routing = FakeAudioRouting()
        val capture = FakeAudioCapture()
        val playback = FakeAudioPlayback()
        val transport = FakeTransport()
        val repo = FakeSessionRepository()
        val prefs = FakePreferences(
            apiKey = "secret-key",
            bridgeCode = BridgeLanguage.FRENCH.code,
            silenceGate = false,
            voiceName = "Kore",
        )
        val callService = FakeCallService()
        val analyzer = FakeAnalyzer(
            SessionAnalysisResult(
                updatedMemory = LearnerMemory(
                    languageCode = TargetLanguage.MANDARIN.code,
                    knownPhrases = listOf("我要 (wǒ yào) - Je veux"),
                    strugglePoints = listOf("Keep 3rd tone dip clear"),
                    nextTopic = "Order iced coffee",
                    updatedAtMs = 500L,
                ),
                annotatedNotes = "我要 (wǒ yào) - Je veux",
            ),
        )

        val controller = VoiceSessionController(
            audioRouting = routing,
            audioCapture = capture,
            audioPlayback = playback,
            transport = transport,
            repository = repo,
            preferences = prefs,
            callService = callService,
            director = testDirector(),
            turnAuditor = FakeTurnAuditor(),
            postSessionAnalyzer = analyzer,
            reconnectDelayMs = { 0L },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )

        controller.startSession(TargetLanguage.MANDARIN, ProficiencyLevel.ZERO)
        advanceUntilIdle()

        assertTrue(routing.acquired)
        assertTrue(capture.started)
        assertTrue(playback.started)
        assertTrue(callService.running)
        capture.pushFrame(byteArrayOf(1, 2, 3, 4))
        assertEquals(0, transport.sentAudioCount)

        transport.emit(TransportEvent.SetupComplete)
        transport.emit(TransportEvent.SessionResumptionUpdated("resume-tok-1", resumable = true))
        advanceUntilIdle()

        assertEquals(CallState.Active(TurnPhase.LISTENING), controller.callState.value)
        assertEquals("Kore", transport.lastConfig?.voiceName)
        assertEquals(1_400, transport.lastConfig?.vadSilenceDurationMs)
        assertTrue(transport.sentTexts.first().contains("French"))
        assertEquals(0, controller.directorHud.value.introTurns)
        transport.emit(TransportEvent.OutputTranscriptDelta("我要 veut dire je veux."))
        transport.emit(TransportEvent.TurnComplete)
        advanceUntilIdle()
        assertEquals(1, controller.directorHud.value.introTurns)
        val directivesAfterOpening = transport.sentDirectorDirectives.size

        // User completes T0 motor echo on first target "我要":
        // VoiceActivity(false) must NOT emit a mid-generation [DIRECTOR] directive (prevents 1-turn phase lag).
        transport.emit(TransportEvent.VoiceActivity(speaking = true))
        transport.emit(TransportEvent.InputTranscriptDelta("我要"))
        transport.emit(TransportEvent.VoiceActivity(speaking = false))
        advanceUntilIdle()
        assertEquals(
            "Director must not inject mid-generation directives on VoiceActivity(false)",
            directivesAfterOpening,
            transport.sentDirectorDirectives.size,
        )

        // Peeking a transcript bubble marks the active target as hint-assisted without crashing.
        controller.onTranscriptPeeked()

        // Incoming audio & TurnComplete calls markTurnComplete for drain-pause.
        transport.emit(TransportEvent.AudioChunk(byteArrayOf(1, 2, 3, 4)))
        transport.emit(TransportEvent.OutputTranscriptDelta("你好"))
        transport.emit(TransportEvent.TurnComplete)
        advanceUntilIdle()
        assertEquals(2, playback.turnCompleteCount)
        val directivesBeforeSlip = transport.sentDirectorDirectives.size

        // User slips into French for an already-practiced phrase -> still silent on VoiceActivity(false),
        // then emitted cleanly in-phase on TurnComplete when the tutor did not address it.
        transport.emit(TransportEvent.VoiceActivity(speaking = true))
        transport.emit(TransportEvent.InputTranscriptDelta("Je veux"))
        transport.emit(TransportEvent.VoiceActivity(speaking = false))
        advanceUntilIdle()
        assertEquals(
            "L1 slip directive must wait for TurnComplete instead of injecting mid-generation",
            directivesBeforeSlip,
            transport.sentDirectorDirectives.size,
        )
        playback.queuedChunks.value = 1
        transport.emit(TransportEvent.OutputTranscriptDelta("D'accord"))
        transport.emit(TransportEvent.TurnComplete)
        advanceUntilIdle()
        assertEquals(
            "Expected one in-phase directive after an unaddressed L1 slip",
            directivesBeforeSlip + 1,
            transport.sentDirectorDirectives.size,
        )

        // Incoming phone call (AudioFocus lost) pauses capture & flushes playback cleanly.
        routing.simulateFocusLost()
        advanceUntilIdle()
        capture.pushFrame(byteArrayOf(1, 1, 1, 1))
        assertEquals(0, transport.sentAudioCount)
        assertTrue(transport.audioStreamEndCount >= 1)

        routing.simulateFocusGained()
        advanceUntilIdle()
        capture.pushFrame(byteArrayOf(5, 6, 7, 8))
        assertEquals(1, transport.sentAudioCount)

        // Quick action uses French bridge language.
        controller.sendQuickAction(QuickAction.EXPLAIN)
        assertTrue(transport.sentTexts.last().contains("French"))

        // Unexpected socket drop resumes transparently without re-sending kickoff.
        val connectCountBeforeDrop = transport.connectCount
        val sentTextsBeforeDrop = transport.sentTexts.size
        transport.emit(TransportEvent.Failure("Wi-Fi handoff"))
        advanceUntilIdle()
        assertEquals(connectCountBeforeDrop + 1, transport.connectCount)
        assertEquals("resume-tok-1", transport.lastConfig?.resumptionHandle)

        transport.emit(TransportEvent.SetupComplete)
        advanceUntilIdle()
        assertEquals(sentTextsBeforeDrop, transport.sentTexts.size)

        // Ending session immediately sets Idle, saves scorecard, FSRS items, and practice day.
        controller.endSession()
        assertEquals(CallState.Idle, controller.callState.value)
        advanceUntilIdle()

        assertFalse(routing.acquired)
        assertFalse(capture.started)
        assertFalse(playback.started)
        assertFalse(callService.running)
        assertEquals(1, repo.saved.size)
        assertEquals(1, repo.latestScorecard?.introTurns)
        assertEquals(0f, repo.latestScorecard?.retrievalToIntroRatio)
        assertNotNull(controller.debriefSummary.value)
        assertEquals("我要 (wǒ yào) - Je veux", controller.debriefSummary.value?.annotatedNotes)
        assertTrue(repo.upsertedSkills.isNotEmpty())
        assertEquals(1, repo.practiceDaysRecorded)
    }

    @Test
    fun `voice placement call updates level, promotes lower-tier skills, and emits PlacementResult`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTransport()
        val repo = FakeSessionRepository()
        val prefs = FakePreferences(apiKey = "secret-key")
        val evaluator = object : PlacementEvaluatorPort {
            override suspend fun evaluatePlacement(
                apiKey: String,
                language: TargetLanguage,
                bridgeLanguage: BridgeLanguage,
                entries: List<TranscriptEntry>,
            ): PlacementResult = PlacementResult(
                language = language,
                recommendedLevel = ProficiencyLevel.BEGINNER,
                promotedSkillCount = 0,
                summary = "Comfortable with basic greetings and orders.",
            )
        }
        val controller = VoiceSessionController(
            audioRouting = FakeAudioRouting(),
            audioCapture = FakeAudioCapture(),
            audioPlayback = FakeAudioPlayback(),
            transport = transport,
            repository = repo,
            preferences = prefs,
            callService = FakeCallService(),
            director = testDirector(),
            turnAuditor = FakeTurnAuditor(),
            postSessionAnalyzer = FakeAnalyzer(),
            placementEvaluator = evaluator,
            reconnectDelayMs = { 0L },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )

        controller.startPlacementSession(TargetLanguage.MANDARIN)
        advanceUntilIdle()
        assertTrue(controller.directorHud.value.isPlacementSession)
        transport.emit(TransportEvent.SetupComplete)
        transport.emit(TransportEvent.InputTranscriptDelta("我要咖啡，谢谢。"))
        advanceUntilIdle()

        controller.endSession()
        advanceUntilIdle()

        assertEquals(ProficiencyLevel.BEGINNER.id, prefs.getLevelId())
        assertEquals(8, controller.placementResult.value?.promotedSkillCount)
        assertEquals(8, repo.upsertedSkills.size)
        assertTrue(repo.upsertedSkills.all { it.scriptTier == ScriptTier.DELAYED_PHONETIC })
    }

    @Test
    fun `failed placement evaluation leaves level and skills unchanged and reports error`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTransport()
        val repo = FakeSessionRepository()
        val prefs = FakePreferences(apiKey = "secret-key").apply {
            setLevelId(ProficiencyLevel.ELEMENTARY.id)
        }
        val failingEvaluator = object : PlacementEvaluatorPort {
            override suspend fun evaluatePlacement(
                apiKey: String,
                language: TargetLanguage,
                bridgeLanguage: BridgeLanguage,
                entries: List<TranscriptEntry>,
            ): PlacementResult? = null
        }
        val controller = VoiceSessionController(
            audioRouting = FakeAudioRouting(),
            audioCapture = FakeAudioCapture(),
            audioPlayback = FakeAudioPlayback(),
            transport = transport,
            repository = repo,
            preferences = prefs,
            callService = FakeCallService(),
            director = testDirector(),
            turnAuditor = FakeTurnAuditor(),
            postSessionAnalyzer = FakeAnalyzer(),
            placementEvaluator = failingEvaluator,
            reconnectDelayMs = { 0L },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )

        controller.startPlacementSession(TargetLanguage.MANDARIN)
        advanceUntilIdle()
        transport.emit(TransportEvent.SetupComplete)
        transport.emit(TransportEvent.InputTranscriptDelta("你好"))
        advanceUntilIdle()

        controller.endSession()
        advanceUntilIdle()

        assertEquals(ProficiencyLevel.ELEMENTARY.id, prefs.getLevelId())
        assertNull(controller.placementResult.value)
        assertTrue(repo.upsertedSkills.isEmpty())
        assertTrue(controller.callState.value is CallState.Error)
    }

    @Test
    fun `blind audio audit receives captured turn PCM and heals misheard ASR user bubble`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val routing = FakeAudioRouting()
        val capture = FakeAudioCapture()
        val playback = FakeAudioPlayback()
        val transport = FakeTransport()
        val repo = FakeSessionRepository(
            customSkills = StarterCurriculum.seedItems().filter { it.themeId == "zh_checkin" },
        )
        val prefs = FakePreferences(apiKey = "secret-key", silenceGate = false)
        val callService = FakeCallService()
        val auditor = FakeTurnAuditor(
            verdict = TurnAuditVerdict(
                passed = false,
                heardTranscript = "你还好吗",
                fromAudio = true,
            ),
        )
        val director = PedagogicalDirector(
            MandarinPhoneticsEngine(
                mapOf("你" to "ni3", "还" to "hai2", "好" to "hao3", "吗" to "ma5"),
            ),
        )

        val controller = VoiceSessionController(
            audioRouting = routing,
            audioCapture = capture,
            audioPlayback = playback,
            transport = transport,
            repository = repo,
            preferences = prefs,
            callService = callService,
            director = director,
            turnAuditor = auditor,
            postSessionAnalyzer = FakeAnalyzer(),
            reconnectDelayMs = { 0L },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )

        controller.startSession(TargetLanguage.MANDARIN, ProficiencyLevel.ZERO)
        advanceUntilIdle()
        transport.emit(TransportEvent.SetupComplete)
        advanceUntilIdle()

        transport.emit(TransportEvent.OutputTranscriptDelta("Try 你还好吗."))
        transport.emit(TransportEvent.TurnComplete)
        advanceUntilIdle()

        // User speaks >= 300ms PCM while streaming ASR mistakenly writes "你好吗？".
        transport.emit(TransportEvent.VoiceActivity(speaking = true))
        advanceUntilIdle()
        repeat(20) { capture.pushFrame(ByteArray(640) { 0x20 }) }
        transport.emit(TransportEvent.InputTranscriptDelta("你好吗？"))
        transport.emit(TransportEvent.VoiceActivity(speaking = false))
        transport.emit(TransportEvent.OutputTranscriptDelta("I'm doing well."))
        transport.emit(TransportEvent.TurnComplete)
        advanceUntilIdle()

        assertNotNull("Expected raw turn PCM forwarded to blind audio auditor", auditor.lastAudioPcm)
        assertTrue((auditor.lastAudioPcm?.size ?: 0) >= 9_600)
        val userEntry = controller.transcript.value.single { it.speaker == Speaker.USER }
        assertEquals("你还好吗", userEntry.text)
        assertEquals(0, controller.directorHud.value.retrievalTurns)
        controller.endSession()
        advanceUntilIdle()
    }

    @Test
    fun `ending a call with zero user turns skips persistence and post-session analysis`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = FakeTransport()
        val repo = FakeSessionRepository()
        val controller = VoiceSessionController(
            audioRouting = FakeAudioRouting(),
            audioCapture = FakeAudioCapture(),
            audioPlayback = FakeAudioPlayback(),
            transport = transport,
            repository = repo,
            preferences = FakePreferences(apiKey = "secret-key"),
            callService = FakeCallService(),
            director = testDirector(),
            turnAuditor = FakeTurnAuditor(),
            postSessionAnalyzer = FakeAnalyzer(),
            reconnectDelayMs = { 0L },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )

        controller.startSession(TargetLanguage.MANDARIN, ProficiencyLevel.ZERO)
        advanceUntilIdle()
        transport.emit(TransportEvent.SetupComplete)
        transport.emit(TransportEvent.OutputTranscriptDelta("Welcome!"))
        advanceUntilIdle()

        controller.endSession()
        advanceUntilIdle()

        assertEquals(0, repo.saved.size)
        assertEquals(0, repo.practiceDaysRecorded)
    }

    @Test
    fun `mergeTranscriptText avoids spaces inside CJK and preserves spaces for Latin words`() {
        assertEquals("你好吗？", VoiceSessionController.mergeTranscriptText("你好", "吗？"))
        assertEquals("hello world", VoiceSessionController.mergeTranscriptText("hello", "world"))
        assertEquals("hello, world", VoiceSessionController.mergeTranscriptText("hello,", " world"))
    }

    @Test
    fun `Session 29 credits one episode retrieval and two outside skills without completing the episode`() = runTest {
        val call = ControllerCall(this, subwaySkills + listOf("我要", "一杯", "咖啡").map { skill(it).reviewed() })
        call.start(subway)
        assertEquals(4, call.controller.directorHud.value.dueReviewCount)
        assertEquals(0, call.controller.directorHud.value.retrievalTurns)

        // Replay the observed evidence, not the historical onsets or inferred cold wins.
        val dialogue = listOf(
            "好。Ask me if I am okay." to "你还好吗？",
            "好。Say 我很累." to "我很累。",
            "好。Ask 为什么." to "为什么？",
            "好。因为 means because." to "What does 因为 mean?",
            "好。It means because." to "Okay.",
            "好。Would you like 咖啡?" to "我要一杯咖啡。",
            "好。It looks like rain." to "What do you mean?",
            "好。Rain outside the subway exit." to "Okay.",
            "好。Shall we step inside?" to "好。",
            "好。Let's find somewhere dry." to "好。",
            "好。We can rest here." to "好。",
        )
        dialogue.forEachIndexed { index, (tutor, learner) ->
            call.tutor(2_000L + index * 10_000L, tutor)
            call.answer(5_256L + index * 10_000L, learner)
        }
        call.tutor(115_000, "See you next time.")
        assertFalse(requireNotNull(call.controller.directorHud.value.activeProp).frictionTriggered)
        call.end(127_200)

        val saved = call.repo.saved.single()
        val score = call.repo.scorecards.single()
        val debrief = requireNotNull(call.controller.debriefSummary.value)
        assertEquals(saved.id, score.sessionId)
        assertEquals(score, debrief.scorecard)
        assertEquals(2, score.scoringVersion)
        assertEquals(4, score.plannedTargetCount)
        assertEquals(1, score.retrievalTurns)
        assertEquals(1, score.independentTargetCount)
        assertEquals(2, score.outsidePlanReuseCount)
        assertEquals(0, score.introTurns)
        assertNull(score.retrievalToIntroRatio)
        assertEquals(0, score.coldRecallsPassed)
        assertEquals(0, call.repo.practiceDays.single().coldRecalls)
        assertEquals(11, call.repo.practiceDays.single().spokenSeconds)
        assertEquals(127, debrief.durationSeconds)
        assertEquals(false, debrief.episodeCompleted)
        assertTrue(call.repo.completedEpisodes.isEmpty())
    }

    @Test
    fun `rain cue and spoken twist save partial practice until the learner responds`() = runTest {
        for (stopAfter in listOf("cue", "spoken twist", "learner response")) {
            val call = ControllerCall(this, subwaySkills)
            call.start(subway)
            call.tutor(2_000, "Ask me if I am okay.")
            call.answer(3_000, "你还好吗")
            call.tutor(5_000, "How are you feeling?")
            call.answer(6_000, "我很累")
            call.tutor(8_000, "Let's sit.")
            assertTrue(requireNotNull(call.controller.directorHud.value.activeProp).frictionTriggered)
            if (stopAfter != "cue") {
                call.answer(9_000, "好")
                call.tutor(11_000, "It started raining outside. Let's step inside.")
            }
            val answeredTwist = stopAfter == "learner response"
            if (answeredTwist) call.answer(12_000, "好")
            call.end(14_000)

            assertEquals(1, call.repo.saved.size)
            assertEquals(1, call.repo.practiceDays.size)
            assertEquals(2, call.repo.scorecards.single().independentTargetCount)
            assertEquals(answeredTwist, call.controller.debriefSummary.value?.episodeCompleted)
            assertEquals(if (answeredTwist) listOf(subway.id) else emptyList<String>(), call.repo.completedEpisodes)
        }
    }

    @Test
    fun `both VAD orders and repeated transcript deltas count one attempt and one speech interval`() = runTest {
        for (vadFirst in listOf(false, true)) {
            val call = ControllerCall(this, listOf(skill("你还好吗").reviewed()))
            call.start()
            call.tutor(2_000, "Ask me if I am okay.", audioStart = 1_000)
            call.emit(2_500, TransportEvent.TurnComplete)
            call.emit(3_000, TransportEvent.VoiceActivity(true))
            call.emit(3_100, TransportEvent.VoiceActivity(true))
            call.emit(3_200, TransportEvent.InputTranscriptDelta("你"))
            call.emit(3_300, TransportEvent.InputTranscriptDelta("你"))
            if (vadFirst) call.emit(5_000, TransportEvent.VoiceActivity(false))
            call.emit(5_000, TransportEvent.AudioChunk(ByteArray(4)))
            call.emit(5_000, TransportEvent.InputTranscriptDelta("还好吗"))
            call.emit(5_000, TransportEvent.InputTranscriptDelta("还好吗"))
            call.emit(5_000, TransportEvent.OutputTranscriptDelta("I'm doing well."))
            if (!vadFirst) call.emit(5_000, TransportEvent.VoiceActivity(false))
            call.emit(5_200, TransportEvent.VoiceActivity(false))
            call.emit(6_000, TransportEvent.TurnComplete)
            call.emit(7_000, TransportEvent.TurnComplete)
            call.end(10_000)

            val score = call.repo.scorecards.single()
            val learner = call.repo.saved.single().entries.single { it.speaker == Speaker.USER }
            assertEquals("你还好吗", learner.text)
            assertEquals(1, score.retrievalTurns)
            assertEquals(1, score.coldRecallsPassed)
            assertEquals(1_000, score.avgOnsetMs)
            assertEquals(2, call.repo.practiceDays.single().spokenSeconds)
            assertEquals(0.5f, requireNotNull(score.userFloorShare), 0.0001f)
        }
    }

    @Test
    fun `missing and interrupted tutor context cannot certify recall or reuse a previous transcript`() = runTest {
        for (interrupted in listOf(false, true)) {
            val call = ControllerCall(this, listOf(skill("你还好吗").reviewed()))
            call.start()
            call.tutor(2_000, "Ask me if I am okay.")
            call.answer(3_000, "What should I say?")
            call.emit(5_000, TransportEvent.AudioChunk(ByteArray(4)))
            if (interrupted) {
                call.emit(5_200, TransportEvent.OutputTranscriptDelta("Ask me if"))
                call.emit(5_500, TransportEvent.Interrupted)
            } else {
                call.playback.timing = PlaybackTiming(renderedMs = 500, lastDrainNanos = call.nanos(5_500), reliable = true)
                call.emit(5_500, TransportEvent.TurnComplete)
            }
            call.answer(6_000, "你还好吗")
            call.tutor(8_000, "I'm doing well.")
            call.end(10_000)

            val score = call.repo.scorecards.single()
            assertEquals(0, score.coldRecallsPassed)
            assertEquals(0, score.crossSessionWins)
            assertEquals(0, score.auditorCatches)
            assertEquals(0.8f, requireNotNull(score.userFloorShare), 0.0001f)
            if (interrupted) assertEquals(1, call.playback.flushCount)
            val reason = if (interrupted) "interrupted" else "missing_context"
            assertTrue(call.telemetry.any { " entry=" in it && " reason=$reason " in it })
        }
    }

    @Test
    fun `Peek and Whisper Hint affect only their attempt and a slow independent answer cannot borrow a fast onset`() = runTest {
        for (peek in listOf(false, true)) {
            val call = ControllerCall(this, listOf(skill("我要")))
            call.start()
            assertEquals(0, call.controller.directorHud.value.introTurns)
            call.tutor(2_000, "我要 means I want.")
            assertEquals(1, call.controller.directorHud.value.introTurns)
            call.answer(3_000, "我要")
            call.tutor(25_000, "How do you say I want?")
            if (peek) {
                call.controller.onTranscriptPeeked()
            } else {
                call.controller.requestWhisperHint()
                runCurrent()
                assertEquals("我", call.controller.whisperHint.value?.cueHanzi)
            }
            call.answer(26_000, "我要")
            call.tutor(30_000, "How do you say I want?")
            call.answer(33_001, "我要")
            call.tutor(35_000, "Let's order.")
            call.end(40_000)

            val score = call.repo.scorecards.single()
            assertEquals(2, score.assistedTurns)
            assertEquals(1, score.retrievalTurns)
            assertEquals(1f, score.retrievalToIntroRatio)
            assertEquals(0, score.coldRecallsPassed)
        }
    }

    @Test
    fun `server onset boundaries and review interval are evaluated at the original attempt`() = runTest {
        data class Boundary(val onset: Long, val reviewAgeMs: Long, val cold: Int, val cross: Int)
        val minimumAgeMs = 16 * 60 * 60 * 1_000L
        val boundaries = listOf(
            Boundary(0, minimumAgeMs, cold = 0, cross = 0),
            Boundary(3_000, minimumAgeMs - 1, cold = 1, cross = 0),
            Boundary(3_000, minimumAgeMs, cold = 1, cross = 1),
            Boundary(3_001, minimumAgeMs, cold = 0, cross = 0),
        )
        for (case in boundaries) {
            val attemptAt = 2_000 + case.onset
            val previousReview = CLOCK_EPOCH_MS + attemptAt - case.reviewAgeMs
            val call = ControllerCall(this, listOf(skill("你还好吗").reviewed(previousReview)))
            call.start()
            call.tutor(2_000, "Ask me if I am okay.")
            call.answer(attemptAt, "你还好吗")
            call.tutor(7_000, "I'm doing well.")
            call.end(10_000)

            val score = call.repo.scorecards.single()
            assertEquals("$case", 1, score.retrievalTurns)
            assertEquals("$case", case.cold, score.coldRecallsPassed)
            assertEquals("$case", case.cross, score.crossSessionWins)
            assertEquals("$case", CLOCK_EPOCH_MS + attemptAt, call.repo.upsertedSkills.single().lastReviewMs)
        }
    }

    @Test
    fun `fast local shadow does not replace slow server onset and floor timing uses one paired source`() = runTest {
        for (playbackReliable in listOf(false, true)) {
            val call = ControllerCall(this, listOf(skill("你还好吗").reviewed()))
            call.start()
            call.tutor(2_000, "Ask me if I am okay.", audioStart = 1_000)
            call.playback.timing = PlaybackTiming(renderedMs = 3_000, lastDrainNanos = call.nanos(4_000), reliable = true)
            // AudioRecord.read() returns at the end of each 20 ms frame, so 4_520 ms corresponds to 4_500 ms onset.
            repeat(25) { frame -> call.voicedFrame(4_520 + frame * 20L) }
            call.emit(5_001, TransportEvent.VoiceActivity(true))
            repeat(25) { frame -> call.voicedFrame(5_001 + frame * 20L) }
            call.emit(7_001, TransportEvent.InputTranscriptDelta("你还好吗"))
            call.emit(7_001, TransportEvent.VoiceActivity(false))
            call.tutor(8_000, "I'm doing well.")
            call.playback.timing = call.playback.timing.copy(reliable = playbackReliable)
            call.end(10_000)

            val score = call.repo.scorecards.single()
            assertEquals(0, score.coldRecallsPassed)
            assertEquals(1, score.retrievalTurns)
            assertEquals(3_001, score.avgOnsetMs)
            assertTrue(call.telemetry.any {
                "serverOnsetMs=3001 " in it && "localOnsetMs=500 " in it && " reason=ok " in it
            })
            assertEquals(if (playbackReliable) 1 else 2, call.repo.practiceDays.single().spokenSeconds)
            assertEquals(if (playbackReliable) 0.25f else 2f / 3f, requireNotNull(score.userFloorShare), 0.0001f)
            assertTrue(call.telemetry.any { "source=${if (playbackReliable) "local" else "server"} reason=" in it })
        }
    }

    @Test
    fun `queued playback focus loss reconnection missing VAD and a disabled gate exclude cold onset`() = runTest {
        for (reason in listOf("queued", "focus", "reconnect", "missing_vad", "gate_disabled")) {
            val call = ControllerCall(this, listOf(skill("你还好吗").reviewed()), gateEnabled = reason != "gate_disabled")
            call.start()
            call.tutor(2_000, "Ask me if I am okay.")
            when (reason) {
                "queued" -> call.playback.queuedChunks.value = 1
                "focus" -> {
                    call.at(2_100)
                    call.routing.simulateFocusLost()
                    runCurrent()
                    call.at(2_200)
                    call.routing.simulateFocusGained()
                    runCurrent()
                    assertEquals(1, call.playback.flushCount)
                }
                "reconnect" -> {
                    call.emit(2_100, TransportEvent.SessionResumptionUpdated("test-resume", resumable = true))
                    call.emit(2_200, TransportEvent.Failure("handoff"))
                    call.emit(2_300, TransportEvent.SetupComplete)
                    assertEquals(2, call.transport.connectCount)
                    assertEquals(1, call.transport.sentTexts.size)
                }
            }
            if (reason == "missing_vad") {
                call.emit(3_000, TransportEvent.InputTranscriptDelta("你还好吗"))
            } else {
                call.answer(3_000, "你还好吗")
            }
            call.tutor(5_000, "I'm doing well.")
            call.end(10_000)

            val score = call.repo.scorecards.single()
            assertEquals(reason, 0, score.coldRecallsPassed)
            assertEquals(reason, 0, score.avgOnsetMs)
            val field = if (reason == "gate_disabled") "localReason" else "reason"
            assertTrue(reason, call.telemetry.any { " entry=" in it && " $field=$reason " in it })
            if (reason == "missing_vad") {
                assertNull(score.userFloorShare)
                assertEquals(0, call.repo.practiceDays.single().spokenSeconds)
            }
            if (reason == "gate_disabled") {
                assertEquals(1f, score.userFloorShare)
                assertTrue(call.telemetry.any { "source=server reason=gate_disabled" in it })
            }
        }
    }

    @Test
    fun `low learner speech share gets a turn-end nudge after three exchanges but not during help`() = runTest {
        val call = ControllerCall(this, emptyList())
        call.start()
        call.tutor(2_000, "Ready to talk?", audioStart = 0)
        for (exchange in 1..7) {
            val at = exchange * 4_000L
            val askingForHelp = exchange == 6
            val before = call.transport.sentDirectorDirectives.size
            call.answer(at - 1_000, if (askingForHelp) "What do you mean?" else "好", speechMs = 500)
            assertEquals(before, call.transport.sentDirectorDirectives.size)
            val reply = if (askingForHelp) "I meant to ask if you're ready." else "Shall we go?"
            call.tutor(at + 2_000, reply, audioStart = at)
            val expected = if (exchange == 3 || exchange == 7) before + 1 else before
            assertEquals(expected, call.transport.sentDirectorDirectives.size)
        }
        call.end(31_000)

        assertEquals(2, call.telemetry.count { it.startsWith("[steer] emit kind=floor") })
    }

    @Test
    fun `delayed audio healing uses the original attempt time rather than making it a sixteen-hour win`() = runTest {
        val verdict = CompletableDeferred<TurnAuditVerdict?>()
        val auditor = FakeTurnAuditor(pending = verdict)
        val attemptAt = CLOCK_EPOCH_MS + 3_000
        val lastReview = attemptAt - 16 * 60 * 60 * 1_000L + 1
        val call = ControllerCall(this, listOf(skill("你还好吗").reviewed(lastReview)), auditor = auditor)
        call.start()
        call.tutor(2_000, "Ask me: are you okay?")
        call.answer(3_000, "你好吗", frames = 20)
        call.tutor(5_000, "I'm doing well.")
        assertEquals(listOf("你好吗"), auditor.attempts)
        assertEquals(0, call.controller.directorHud.value.retrievalTurns)

        call.at(8_000)
        verdict.complete(TurnAuditVerdict(passed = true, heardTranscript = "你还好吗", fromAudio = true))
        runCurrent()
        call.end(10_000)

        val score = call.repo.scorecards.single()
        assertEquals(1, score.retrievalTurns)
        assertEquals(1, score.coldRecallsPassed)
        assertEquals(0, score.crossSessionWins)
        assertEquals(attemptAt, call.repo.upsertedSkills.single().lastReviewMs)
        assertEquals("你还好吗", call.repo.saved.single().entries.single { it.speaker == Speaker.USER }.text)
    }

    @Test
    fun `late omission verdict leaves a later success intact and cannot steer a stale correction`() = runTest {
        val verdict = CompletableDeferred<TurnAuditVerdict?>()
        val auditor = FakeTurnAuditor(pending = verdict)
        val call = ControllerCall(this, listOf(skill("你还好吗").reviewed()), auditor = auditor)
        call.start()
        call.tutor(2_000, "Ask me: are you okay?")
        call.answer(3_000, "你好吗", frames = 20)
        call.tutor(5_000, "Ask me: are you okay?")
        assertEquals(listOf("你好吗"), auditor.attempts)
        call.answer(6_000, "你还好吗")
        call.tutor(8_000, "I'm doing well.")
        assertEquals(1, call.controller.directorHud.value.retrievalTurns)
        val notesBeforeVerdict = call.transport.sentDirectorDirectives.size
        verdict.complete(TurnAuditVerdict(passed = false, heardTranscript = "你好吗", fromAudio = true))
        runCurrent()
        call.tutor(9_000, "Let's sit down.")
        assertEquals(notesBeforeVerdict, call.transport.sentDirectorDirectives.size)
        call.end(10_000)

        val score = call.repo.scorecards.single()
        assertEquals(1, score.retrievalTurns)
        assertEquals(0, score.crossSessionWins)
        assertEquals(CLOCK_EPOCH_MS + 6_000, call.repo.upsertedSkills.single().lastReviewMs)
        assertEquals("你还好吗", call.repo.saved.single().entries.last { it.speaker == Speaker.USER }.text)
    }

    @Test
    fun `hangup freezes the report despite a suspended save and an unresolved verdict from the first call`() = runTest {
        val verdict = CompletableDeferred<TurnAuditVerdict?>()
        val auditor = FakeTurnAuditor(pending = verdict)
        val call = ControllerCall(this, subwaySkills, auditor = auditor)
        call.start(subway)
        call.tutor(2_000, "Ask me: are you okay?")
        call.answer(3_000, "你好吗", frames = 20)
        call.tutor(5_000, "How are you feeling?")
        call.answer(6_000, "我很累")
        call.tutor(8_000, "I'm sorry to hear that.")
        assertEquals(listOf("你好吗"), auditor.attempts)

        val releaseSave = CompletableDeferred<Unit>()
        call.repo.nextSaveGate = releaseSave
        call.end(10_000)
        assertEquals(CallState.Idle, call.controller.callState.value)
        assertTrue(call.repo.saved.isEmpty())

        call.start(subway, offset = 20_000)
        assertEquals(0, call.controller.directorHud.value.retrievalTurns)
        call.tutor(22_000, "Ask me if I am okay.")
        call.answer(23_000, "好")
        call.tutor(25_000, "I'm doing well.")
        verdict.complete(TurnAuditVerdict(passed = true, heardTranscript = "你还好吗", fromAudio = true))
        releaseSave.complete(Unit)
        runCurrent()

        val firstScore = call.repo.scorecards.single()
        assertEquals(1L, firstScore.sessionId)
        assertEquals(1, firstScore.retrievalTurns)
        assertEquals(0, firstScore.auditorCatches)
        assertEquals("我很累", call.repo.upsertedSkills.single().targetScript)
        assertEquals("你好吗", call.repo.saved.single().entries.first { it.speaker == Speaker.USER }.text)
        assertEquals(listOf("好"), call.controller.transcript.value.filter { it.speaker == Speaker.USER }.map { it.text })
        call.end(30_000)

        assertEquals(listOf(1L, 2L), call.repo.scorecards.map { it.sessionId })
        assertEquals(listOf(1, 0), call.repo.scorecards.map { it.retrievalTurns })
        assertEquals(2L, call.controller.debriefSummary.value?.sessionId)
        assertTrue(call.repo.completedEpisodes.isEmpty())
        val calls = call.telemetry.filter { it.startsWith("start call=") }.map { it.substringAfter("call=") }
        assertEquals(2, calls.distinct().size)
        assertTrue(calls.withIndex().all { (index, token) ->
            call.telemetry.any { it.startsWith("end call=$token framesSent=") } &&
                "saved call=$token session=${index + 1}" in call.telemetry
        })
    }

    @Test
    fun controllerRepositorySummaryFallback() = runTest {
        com.lix.app.data.checkSummaryFallback(FakeSessionRepository())
    }

    @Test
    fun structuredMemoryTakesPrecedenceOverOriginalSummary() = runTest {
        val call = ControllerCall(this, listOf(skill("我很累").reviewed()))
        val language = TargetLanguage.MANDARIN
        call.repo.saveSession(com.lix.app.fakes.testSessionRecord(summary = "fallback-only"))
        call.repo.saveLearnerMemory(LearnerMemory(language.code, strugglePoints = listOf("我很累")))
        call.start()
        val prompt = checkNotNull(call.transport.lastConfig).systemInstruction
        assertTrue("Revisit these practiced phrases if they fit: 我很累" in prompt)
        assertFalse("fallback-only" in prompt)
        call.end(1_000)
    }

    @Test
    fun tutorCompletionDuringLearnerSpeechObservesWithoutSteering() = runTest {
        for (overlap in listOf(false, true)) {
            val call = ControllerCall(this, emptyList())
            call.start()
            call.emit(1_000, TransportEvent.OutputTranscriptDelta("地铁站见！ Super, alors ?"))
            if (overlap) call.emit(1_100, TransportEvent.VoiceActivity(true))
            call.emit(1_200, TransportEvent.TurnComplete)
            val trace = "overlap=$overlap output@1000 speech@1100 complete@1200"
            assertEquals(trace, if (overlap) 0 else 1, call.transport.sentDirectorDirectives.size)
            assertEquals(trace, 1, call.telemetry.count { it.startsWith("[coverage]") })
            if (overlap) {
                assertTrue(trace, "[steer] skip reason=busy" in call.telemetry)
                call.emit(1_400, TransportEvent.VoiceActivity(false))
                assertTrue(trace, call.transport.sentDirectorDirectives.isEmpty())
            }
            call.end(2_000)
        }
    }

    @Test
    fun startupFailureReleasesHardwareAndAllowsAnotherCall() = runTest {
        val call = ControllerCall(this, emptyList())
        call.capture.failOnce = true
        call.controller.startSession(TargetLanguage.MANDARIN, ProficiencyLevel.ZERO)
        advanceUntilIdle()
        assertTrue(call.controller.callState.value is CallState.Error)
        assertFalse(call.routing.acquired)
        assertFalse(call.playback.started)
        assertFalse(call.service.running)
        assertTrue(call.repo.saved.isEmpty())
        call.controller.dismissError()
        call.start()
        assertTrue(call.capture.started && call.playback.started && call.service.running)
        call.end(1_000)
        assertFalse(call.capture.started || call.playback.started || call.service.running || call.routing.acquired)
    }

    private class ControllerCall(
        private val scope: TestScope,
        skills: List<SkillItem>,
        gateEnabled: Boolean = true,
        auditor: FakeTurnAuditor = FakeTurnAuditor(),
    ) {
        val transport = FakeTransport()
        val playback = FakeAudioPlayback()
        val routing = FakeAudioRouting()
        val repo = FakeSessionRepository(skills)
        val telemetry = mutableListOf<String>()
        val capture = FakeAudioCapture()
        val service = FakeCallService()
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        private val voicedPcm = ByteArray(640) { 0x20 }
        private var offsetMs = 0L
        val controller = VoiceSessionController(
            audioRouting = routing,
            audioCapture = capture,
            audioPlayback = playback,
            transport = transport,
            repository = repo,
            preferences = FakePreferences(apiKey = "test-key", silenceGate = gateEnabled),
            callService = service,
            director = PedagogicalDirector(phonetics) { telemetry.add(it) },
            turnAuditor = auditor,
            postSessionAnalyzer = FakeAnalyzer(),
            clockMs = { CLOCK_EPOCH_MS + offsetMs },
            reconnectDelayMs = { 0L },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
            monotonicNanos = { nanos(offsetMs) },
            onTelemetry = { telemetry.add(it) },
        )

        fun nanos(offset: Long): Long = offset * 1_000_000L

        fun at(offset: Long) {
            require(offset >= offsetMs)
            offsetMs = offset
        }

        fun emit(offset: Long, event: TransportEvent) {
            at(offset)
            transport.emit(event)
            scope.runCurrent()
        }

        fun start(episode: EpisodeDefinition? = null, offset: Long = 0) {
            at(offset)
            controller.startSession(TargetLanguage.MANDARIN, ProficiencyLevel.ZERO, episode)
            scope.runCurrent()
            emit(offset, TransportEvent.SetupComplete)
        }

        fun tutor(offset: Long, text: String, audioStart: Long? = null) {
            if (audioStart != null) {
                emit(audioStart, TransportEvent.AudioChunk(ByteArray(4)))
                playback.timing = playback.timing.copy(renderedMs = offset - audioStart, lastDrainNanos = nanos(offset))
            }
            emit(offset, TransportEvent.OutputTranscriptDelta(text))
            emit(offset, TransportEvent.TurnComplete)
        }

        fun voicedFrame(offset: Long) {
            at(offset)
            capture.pushFrame(voicedPcm)
        }

        fun answer(offset: Long, text: String, speechMs: Long = 1_000, frames: Int = 0) {
            emit(offset, TransportEvent.VoiceActivity(true))
            repeat(frames) { voicedFrame(offset + it * 20L) }
            emit(offset + speechMs, TransportEvent.InputTranscriptDelta(text))
            emit(offset + speechMs, TransportEvent.VoiceActivity(false))
        }

        fun end(offset: Long) {
            at(offset)
            controller.endSession()
            scope.runCurrent()
        }
    }

    private companion object {
        const val CLOCK_EPOCH_MS = 100_000_000L
        val phonetics by lazy {
            File("src/main/assets/lexicon/mandarin_pinyin.tsv").bufferedReader().use(MandarinPhoneticsEngine::fromReader)
        }
        val subway by lazy {
            AssetEpisodeCatalog.parseEpisodesJson(File("src/main/assets/episodes/zh-CN.json").readText())
                .single { it.id == "zh_ep03_subway_checkin" }
        }
        val subwaySkills by lazy {
            val items = StarterCurriculum.seedItems().associateBy { it.id }
            subway.targetItemIds.map { id -> items.getValue(id).reviewed() }
        }

        fun skill(script: String): SkillItem = StarterCurriculum.seedItems().single {
            it.languageCode == TargetLanguage.MANDARIN.code && it.targetScript == script
        }

        fun SkillItem.reviewed(lastReview: Long = CLOCK_EPOCH_MS - 86_400_000L): SkillItem = copy(
            masteryStage = MasteryStage.LEARNING,
            lastReviewMs = lastReview,
            dueAtMs = CLOCK_EPOCH_MS - 1_000L,
        )
    }

    private class FakeAudioRouting : AudioRoutingPort {
        var acquired = false
        var speakerphoneEnabled = true
        private var onPaused: (() -> Unit)? = null
        private var onResumed: (() -> Unit)? = null

        override fun acquire(
            useSpeakerphone: Boolean,
            onFocusPaused: () -> Unit,
            onFocusResumed: () -> Unit,
        ) {
            acquired = true
            speakerphoneEnabled = useSpeakerphone
            onPaused = onFocusPaused
            onResumed = onFocusResumed
        }

        fun simulateFocusLost() { onPaused?.invoke() }
        fun simulateFocusGained() { onResumed?.invoke() }

        override fun setSpeakerphone(enabled: Boolean) { speakerphoneEnabled = enabled }
        override fun release() { acquired = false }
    }

    private class FakeAudioCapture : AudioCapturePort {
        override val inputLevel: StateFlow<Float> = MutableStateFlow(0f)
        override val isAecActive: StateFlow<Boolean> = MutableStateFlow(true)
        var started = false
        var failOnce = false
        private var callback: ((ByteArray, Int) -> Unit)? = null

        override fun start(onFrame: (buffer: ByteArray, length: Int) -> Unit) {
            started = true
            if (failOnce) {
                failOnce = false
                error("capture unavailable")
            }
            callback = onFrame
        }

        fun pushFrame(bytes: ByteArray) { callback?.invoke(bytes, bytes.size) }
        override fun stop() { started = false; callback = null }
    }

    private class FakeAudioPlayback : AudioPlaybackPort {
        override val queuedChunks = MutableStateFlow(0)
        var timing = PlaybackTiming()
        var started = false
        var flushCount = 0
        var turnCompleteCount = 0
        val enqueuedChunks = mutableListOf<ByteArray>()

        override fun start() {
            started = true
            timing = PlaybackTiming(reliable = true)
            queuedChunks.value = 0
        }
        override fun enqueue(pcm24kBytes: ByteArray) { enqueuedChunks.add(pcm24kBytes) }
        override fun markTurnComplete() { turnCompleteCount += 1 }
        override fun timingSnapshot(): PlaybackTiming = timing
        override fun flush() {
            flushCount += 1
            timing = timing.copy(lastDrainNanos = null)
            queuedChunks.value = 0
        }
        override fun stop() { started = false }
    }

    private class FakeCallService : CallServicePort {
        var running = false
        override fun start(languageLabel: String) { running = true }
        override fun stop() { running = false }
    }

    private class FakeTurnAuditor(
        private val verdict: TurnAuditVerdict? = null,
        private val pending: CompletableDeferred<TurnAuditVerdict?>? = null,
    ) : TurnAuditorPort {
        var lastAudioPcm: ByteArray? = null
        val attempts = mutableListOf<String>()

        override suspend fun auditAmbiguousTurn(
            apiKey: String,
            language: TargetLanguage,
            bridgeLanguage: BridgeLanguage,
            expectedPhrase: String,
            expectedPhonetic: String,
            learnerTranscript: String,
            turnAudioPcm16k: ByteArray?,
        ): TurnAuditVerdict? {
            lastAudioPcm = turnAudioPcm16k
            attempts.add(learnerTranscript)
            return if (pending == null) verdict else pending.await()
        }
    }

    private class FakeAnalyzer(private val result: SessionAnalysisResult? = null) : PostSessionAnalyzerPort {
        override suspend fun analyze(
            apiKey: String,
            language: TargetLanguage,
            bridgeLanguage: BridgeLanguage,
            previousMemory: LearnerMemory?,
            entries: List<TranscriptEntry>,
        ): SessionAnalysisResult? = result
    }

    private class FakeTransport : VoiceSessionTransport {
        private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
        override val events: Flow<TransportEvent> = _events
        override val framesSent: StateFlow<Long> = MutableStateFlow(0L)
        override val framesDropped: StateFlow<Long> = MutableStateFlow(0L)

        var lastConfig: VoiceSessionConfig? = null
        var connectCount = 0
        var sentAudioCount = 0
        var audioStreamEndCount = 0
        val sentTexts = mutableListOf<String>()
        val sentDirectorDirectives = mutableListOf<String>()

        override fun connect(config: VoiceSessionConfig) {
            connectCount += 1
            lastConfig = config
        }

        override fun sendAudio(pcm16kFrame: ByteArray, length: Int) { sentAudioCount += 1 }
        override fun sendAudioStreamEnd() { audioStreamEndCount += 1 }
        override fun sendUserText(text: String) { sentTexts.add(text) }
        override fun sendSilentDirectorDirective(directive: String) { sentDirectorDirectives.add(directive) }
        override fun disconnect() = Unit
        fun emit(event: TransportEvent) { _events.tryEmit(event) }
    }

    private class FakeSessionRepository(
        private val customSkills: List<SkillItem>? = null,
        private val store: InMemorySessionRepository = InMemorySessionRepository(),
    ) : SessionRepository by store {
        val saved = mutableListOf<SessionRecord>()
        val scorecards = mutableListOf<SessionScorecard>()
        val latestScorecard: SessionScorecard? get() = scorecards.lastOrNull()
        val upsertedSkills = mutableListOf<SkillItem>()
        val practiceDays = mutableListOf<PracticeDayRecord>()
        val practiceDaysRecorded: Int get() = practiceDays.size
        val completedEpisodes = mutableListOf<String>()
        var nextSaveGate: CompletableDeferred<Unit>? = null

        override suspend fun saveSession(record: SessionRecord): Long {
            val gate = nextSaveGate
            nextSaveGate = null
            gate?.await()
            val id = store.saveSession(record)
            saved.add(record.copy(id = id))
            return id
        }

        override suspend fun saveSessionScorecard(scorecard: SessionScorecard) {
            store.saveSessionScorecard(scorecard)
            scorecards.add(scorecard)
        }

        override suspend fun getSkillItems(language: TargetLanguage): List<SkillItem> =
            customSkills ?: store.getSkillItems(language)

        override suspend fun upsertSkillItems(items: List<SkillItem>) {
            store.upsertSkillItems(items)
            upsertedSkills.addAll(items)
        }

        override suspend fun recordPracticeDay(
            dateIso: String, language: TargetLanguage, coldRecalls: Int, repairedErrors: Int, spokenSeconds: Int,
        ) {
            store.recordPracticeDay(dateIso, language, coldRecalls, repairedErrors, spokenSeconds)
            practiceDays.add(PracticeDayRecord(dateIso, language.code, coldRecalls, repairedErrors, spokenSeconds))
        }

        override suspend fun recordEpisodeCompleted(episodeId: String, language: TargetLanguage, nowMs: Long) {
            store.recordEpisodeCompleted(episodeId, language, nowMs)
            completedEpisodes.add(episodeId)
        }
    }

    @Test
    fun `non-fatal repository errors are reported to onNonFatalError instead of silently swallowed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val loggedOperations = mutableListOf<String>()
        val failingRepo = object : SessionRepository by FakeSessionRepository() {
            override suspend fun getSkillItems(language: TargetLanguage): List<SkillItem> {
                throw IllegalStateException("disk full")
            }
        }

        val controller = VoiceSessionController(
            audioRouting = FakeAudioRouting(),
            audioCapture = FakeAudioCapture(),
            audioPlayback = FakeAudioPlayback(),
            transport = FakeTransport(),
            repository = failingRepo,
            preferences = FakePreferences(apiKey = "test-key"),
            callService = FakeCallService(),
            director = testDirector(),
            turnAuditor = FakeTurnAuditor(),
            postSessionAnalyzer = FakeAnalyzer(),
            onNonFatalError = { op, _ -> loggedOperations.add(op) },
            reconnectDelayMs = { 0L },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )

        controller.startSession(TargetLanguage.MANDARIN, ProficiencyLevel.ZERO)
        advanceUntilIdle()

        assertTrue("Expected load skill items failure to be logged", "load skill items" in loggedOperations)
        controller.endSession()
        advanceUntilIdle()
    }

    private class FakePreferences(
        private var apiKey: String,
        private var bridgeCode: String = BridgeLanguage.ENGLISH.code,
        private var silenceGate: Boolean = true,
        private var voiceName: String = "Aoede",
    ) : AppPreferencesPort {
        private var modelId = "gemini-4-live"
        private var languageCode = TargetLanguage.MANDARIN.code
        private var levelId = ProficiencyLevel.ZERO.id
        private var speaker = true

        override fun getApiKey(): String = apiKey
        override fun setApiKey(key: String) { apiKey = key }
        override fun getModelId(): String = modelId
        override fun setModelId(modelId: String) { this.modelId = modelId }
        override fun getVoiceName(): String = voiceName
        override fun setVoiceName(voiceName: String) { this.voiceName = voiceName }
        override fun getLanguageCode(): String = languageCode
        override fun setLanguageCode(code: String) { languageCode = code }
        override fun getBridgeLanguageCode(): String = bridgeCode
        override fun setBridgeLanguageCode(code: String) { bridgeCode = code }
        override fun getLevelId(): String = levelId
        override fun setLevelId(levelId: String) { this.levelId = levelId }
        override fun isSpeakerphoneEnabled(): Boolean = speaker
        override fun setSpeakerphoneEnabled(enabled: Boolean) { speaker = enabled }
        override fun isSilenceGateEnabled(): Boolean = silenceGate
        override fun setSilenceGateEnabled(enabled: Boolean) { silenceGate = enabled }
    }
}
