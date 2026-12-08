package com.lix.app.session

import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.EpisodeProgressRecord
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.PlacementResult
import com.lix.app.domain.model.PracticeDayRecord
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.QuickAction
import com.lix.app.domain.model.SessionAnalysisResult
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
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
import com.lix.app.domain.port.PostSessionAnalyzerPort
import com.lix.app.domain.port.SessionRepository
import com.lix.app.domain.port.TurnAuditVerdict
import com.lix.app.domain.port.TurnAuditorPort
import com.lix.app.domain.port.VoiceSessionTransport
import com.lix.app.pedagogy.PedagogicalDirector
import com.lix.app.phonetics.MandarinPhoneticsEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

        // User completes T0 motor echo on first target "我要":
        // VoiceActivity(false) must NOT emit a mid-generation [DIRECTOR] directive (prevents 1-turn phase lag).
        transport.emit(TransportEvent.VoiceActivity(speaking = true))
        transport.emit(TransportEvent.InputTranscriptDelta("我要"))
        transport.emit(TransportEvent.VoiceActivity(speaking = false))
        advanceUntilIdle()
        assertTrue(
            "Director must not inject mid-generation directives on VoiceActivity(false)",
            transport.sentDirectorDirectives.isEmpty(),
        )

        // Peeking a transcript bubble marks the active target as hint-assisted without crashing.
        controller.onTranscriptPeeked()

        // Incoming audio & TurnComplete calls markTurnComplete for drain-pause.
        transport.emit(TransportEvent.AudioChunk(byteArrayOf(1, 2, 3, 4)))
        transport.emit(TransportEvent.OutputTranscriptDelta("你好"))
        transport.emit(TransportEvent.TurnComplete)
        advanceUntilIdle()
        assertEquals(1, playback.turnCompleteCount)

        // User slips into French for an already-practiced phrase -> still silent on VoiceActivity(false),
        // then emitted cleanly in-phase on TurnComplete when the tutor did not address it.
        transport.emit(TransportEvent.VoiceActivity(speaking = true))
        transport.emit(TransportEvent.InputTranscriptDelta("Je veux"))
        transport.emit(TransportEvent.VoiceActivity(speaking = false))
        advanceUntilIdle()
        assertTrue(
            "L1 slip directive must wait for TurnComplete instead of injecting mid-generation",
            transport.sentDirectorDirectives.isEmpty(),
        )
        transport.emit(TransportEvent.OutputTranscriptDelta("D'accord"))
        transport.emit(TransportEvent.TurnComplete)
        advanceUntilIdle()
        assertTrue(
            "Expected in-phase [DIRECTOR] directive on TurnComplete after unaddressed L1 slip",
            transport.sentDirectorDirectives.isNotEmpty(),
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
        assertNotNull(repo.latestScorecard)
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

        // User speaks >= 300ms PCM while streaming ASR mistakenly writes "你好吗？".
        transport.emit(TransportEvent.VoiceActivity(speaking = true))
        advanceUntilIdle()
        repeat(20) { capture.pushFrame(ByteArray(640) { 0x20 }) }
        transport.emit(TransportEvent.InputTranscriptDelta("你好吗？"))
        transport.emit(TransportEvent.VoiceActivity(speaking = false))
        advanceUntilIdle()

        assertNotNull("Expected raw turn PCM forwarded to blind audio auditor", auditor.lastAudioPcm)
        assertTrue((auditor.lastAudioPcm?.size ?: 0) >= 9_600)
        val userEntry = controller.transcript.value.first { it.speaker == com.lix.app.domain.model.Speaker.USER }
        assertEquals("你还好吗", userEntry.text)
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
        private var callback: ((ByteArray, Int) -> Unit)? = null

        override fun start(onFrame: (buffer: ByteArray, length: Int) -> Unit) {
            started = true
            callback = onFrame
        }

        fun pushFrame(bytes: ByteArray) { callback?.invoke(bytes, bytes.size) }
        override fun stop() { started = false; callback = null }
    }

    private class FakeAudioPlayback : AudioPlaybackPort {
        override val queuedChunks: StateFlow<Int> = MutableStateFlow(0)
        var started = false
        var flushCount = 0
        var turnCompleteCount = 0
        val enqueuedChunks = mutableListOf<ByteArray>()

        override fun start() { started = true }
        override fun enqueue(pcm24kBytes: ByteArray) { enqueuedChunks.add(pcm24kBytes) }
        override fun markTurnComplete() { turnCompleteCount += 1 }
        override fun flush() { flushCount += 1 }
        override fun stop() { started = false }
    }

    private class FakeCallService : CallServicePort {
        var running = false
        override fun start(languageLabel: String) { running = true }
        override fun stop() { running = false }
    }

    private class FakeTurnAuditor(
        private val verdict: TurnAuditVerdict? = null,
    ) : TurnAuditorPort {
        var lastAudioPcm: ByteArray? = null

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
            return verdict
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
    ) : SessionRepository {
        override val dataVersion = MutableStateFlow(0L)
        val saved = mutableListOf<SessionRecord>()
        var learnerMemory: LearnerMemory? = null
        var latestScorecard: SessionScorecard? = null
        val upsertedSkills = mutableListOf<SkillItem>()
        var practiceDaysRecorded = 0

        override suspend fun saveSession(record: SessionRecord): Long {
            val id = (saved.size + 1).toLong()
            saved.add(record.copy(id = id))
            dataVersion.value += 1L
            return id
        }

        override suspend fun updateSessionAnnotatedSummary(sessionId: Long, annotatedSummary: String) {
            val idx = saved.indexOfFirst { it.id == sessionId }
            if (idx >= 0) saved[idx] = saved[idx].copy(annotatedSummary = annotatedSummary)
        }

        override suspend fun saveSessionScorecard(scorecard: SessionScorecard) { latestScorecard = scorecard }
        override suspend fun getLatestScorecard(language: TargetLanguage): SessionScorecard? = latestScorecard
        override suspend fun getRecentSessions(language: TargetLanguage, limit: Int): List<SessionRecord> =
            saved.filter { it.languageCode == language.code }.takeLast(limit).reversed()
        override suspend fun getSessionCount(language: TargetLanguage): Int =
            saved.count { it.languageCode == language.code }
        override suspend fun getLatestSummary(language: TargetLanguage): String? =
            saved.lastOrNull { it.languageCode == language.code }?.summary
        override suspend fun getLearnerMemory(language: TargetLanguage): LearnerMemory? =
            learnerMemory?.takeIf { it.languageCode == language.code }
        override suspend fun saveLearnerMemory(memory: LearnerMemory) { learnerMemory = memory }
        override suspend fun getSkillItems(language: TargetLanguage): List<SkillItem> =
            customSkills ?: StarterCurriculum.seedItems().filter { it.languageCode == language.code }
        override suspend fun upsertSkillItems(items: List<SkillItem>) { upsertedSkills.addAll(items) }
        override suspend fun recordPracticeDay(dateIso: String, language: TargetLanguage, coldRecalls: Int, repairedErrors: Int, spokenSeconds: Int) {
            practiceDaysRecorded += 1
        }
        override suspend fun getPracticeDays(language: TargetLanguage, sinceDateIso: String): List<PracticeDayRecord> = emptyList()
        override suspend fun getEpisodeProgress(language: TargetLanguage): Map<String, EpisodeProgressRecord> = emptyMap()
        override suspend fun recordEpisodeCompleted(episodeId: String, language: TargetLanguage, nowMs: Long) = Unit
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
