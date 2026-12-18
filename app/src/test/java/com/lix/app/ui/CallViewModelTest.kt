package com.lix.app.ui

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.EpisodeProgressRecord
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.PartOfSpeech
import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.model.PracticeDayRecord
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.SceneProp
import com.lix.app.domain.model.ScenePropType
import com.lix.app.domain.model.SessionAnalysisResult
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.model.TransportEvent
import com.lix.app.domain.model.VoiceSessionConfig
import com.lix.app.domain.port.AppPreferencesPort
import com.lix.app.domain.port.AudioCapturePort
import com.lix.app.domain.port.AudioPlaybackPort
import com.lix.app.domain.port.AudioRoutingPort
import com.lix.app.domain.port.CallServicePort
import com.lix.app.domain.port.ClipPlaybackPort
import com.lix.app.domain.port.EpisodeCatalogPort
import com.lix.app.domain.port.PitchExtractorPort
import com.lix.app.domain.port.PlaybackTiming
import com.lix.app.domain.port.PostSessionAnalyzerPort
import com.lix.app.domain.port.ReferenceAudioClip
import com.lix.app.domain.port.ReferenceTtsPort
import com.lix.app.domain.port.SessionRepository
import com.lix.app.domain.port.TurnAuditVerdict
import com.lix.app.domain.port.TurnAuditorPort
import com.lix.app.domain.port.VoiceSessionTransport
import com.lix.app.pedagogy.PedagogicalDirector
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.session.ReplayFixCoordinator
import com.lix.app.session.VoiceSessionController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CallViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun selectLanguageRefreshesPerLanguageLevelAndVoiceIndependently() = runTest(testDispatcher) {
        val prefs = ScopedFakePreferences(apiKey = "test-key")
        val (vm, _, _) = createViewModel(prefs)
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.selectLevel(ProficiencyLevel.ELEMENTARY)
        vm.saveSettings(
            newApiKey = "test-key",
            newModelId = "gemini-4-live",
            newVoiceName = "Kore",
            newBridgeLanguage = BridgeLanguage.ENGLISH,
            silenceGateEnabled = true,
        )
        advanceUntilIdle()
        assertEquals(ProficiencyLevel.ELEMENTARY, vm.uiState.value.selectedLevel)
        assertEquals("Kore", vm.uiState.value.voiceName)

        vm.selectLanguage(TargetLanguage.SPANISH)
        advanceUntilIdle()
        assertEquals(ProficiencyLevel.ZERO, vm.uiState.value.selectedLevel)
        assertEquals(TargetLanguage.SPANISH.defaultVoiceName, vm.uiState.value.voiceName)

        vm.selectLevel(ProficiencyLevel.CONVERSATIONAL)
        advanceUntilIdle()
        assertEquals(ProficiencyLevel.CONVERSATIONAL, vm.uiState.value.selectedLevel)

        vm.selectLanguage(TargetLanguage.MANDARIN)
        advanceUntilIdle()
        assertEquals(ProficiencyLevel.ELEMENTARY, vm.uiState.value.selectedLevel)
        assertEquals("Kore", vm.uiState.value.voiceName)

        collector.cancel()
    }

    @Test
    fun savingNonBlankApiKeyDismissesPriorErrorBanner() = runTest(testDispatcher) {
        val prefs = ScopedFakePreferences(apiKey = "")
        val (vm, _, _) = createViewModel(prefs)
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.startFreePractice()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.callState is CallState.Error)

        vm.saveSettings(
            newApiKey = "real-key-123",
            newModelId = "gemini-4-live",
            newVoiceName = "",
            newBridgeLanguage = BridgeLanguage.ENGLISH,
            silenceGateEnabled = true,
        )
        advanceUntilIdle()
        assertEquals(CallState.Idle, vm.uiState.value.callState)
        assertTrue(vm.uiState.value.hasApiKey)
        assertEquals(TargetLanguage.MANDARIN.defaultVoiceName, vm.uiState.value.voiceName)

        collector.cancel()
    }

    @Test
    fun audioPermissionDeniedSurfacesErrorOnlyWhenIdle() = runTest(testDispatcher) {
        val prefs = ScopedFakePreferences(apiKey = "test-key")
        val (vm, _, _) = createViewModel(prefs)
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onAudioPermissionDenied()
        advanceUntilIdle()
        val state = vm.uiState.value.callState
        assertTrue("Expected CallState.Error, got $state", state is CallState.Error)
        assertTrue((state as CallState.Error).message.contains("Microphone permission"))

        vm.dismissError()
        advanceUntilIdle()
        assertEquals(CallState.Idle, vm.uiState.value.callState)

        collector.cancel()
    }

    @Test
    fun playMemoryPhrasePlaysWhenIdleStopsOnLanguageSwitchAndSkipsDuringActiveCall() = runTest(testDispatcher) {
        val prefs = ScopedFakePreferences(apiKey = "test-key")
        val (vm, tts, clipPlayer) = createViewModel(prefs)
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        val skill = SkillItem(
            id = "zh-CN:xiexie",
            languageCode = TargetLanguage.MANDARIN.code,
            targetScript = "谢谢",
            phonetic = "xiè xie",
            sandhiPhonetic = "xiè xie",
            glossEn = "thank you",
            glossFr = "merci",
            partOfSpeech = PartOfSpeech.POLITENESS,
            themeId = "core",
            spokenDurationMs = 700,
            masteryStage = MasteryStage.LEARNING,
        )

        vm.playMemoryPhrase(skill)
        advanceUntilIdle()
        assertEquals(listOf("zh-CN:xiexie"), tts.requestedIds)
        assertEquals(1, clipPlayer.playedWavs.size)

        vm.selectLanguage(TargetLanguage.JAPANESE)
        advanceUntilIdle()
        assertTrue("Expected playback stop on language switch", clipPlayer.stopCalls >= 2)

        vm.startFreePractice()
        advanceUntilIdle()
        val beforeCalls = tts.requestedIds.size
        vm.playMemoryPhrase(skill)
        advanceUntilIdle()
        assertEquals("Must not fetch phrase audio during connecting/active call", beforeCalls, tts.requestedIds.size)

        vm.endCall()
        advanceUntilIdle()
        collector.cancel()
    }

    @Test
    fun selectNextUpEpisodePicksFirstUncompletedAndWrapsWhenAllDone() {
        val ep1 = sampleEpisode("zh_ep01", 1)
        val ep2 = sampleEpisode("zh_ep02", 2)
        val episodes = listOf(ep1, ep2)

        assertEquals(
            ep2,
            CallViewModel.selectNextUpEpisode(
                episodes,
                mapOf("zh_ep01" to EpisodeProgressRecord("zh_ep01", TargetLanguage.MANDARIN.code, "completed", 1, 100L)),
            ),
        )
        assertEquals(
            ep1,
            CallViewModel.selectNextUpEpisode(
                episodes,
                mapOf(
                    "zh_ep01" to EpisodeProgressRecord("zh_ep01", TargetLanguage.MANDARIN.code, "completed", 1, 100L),
                    "zh_ep02" to EpisodeProgressRecord("zh_ep02", TargetLanguage.MANDARIN.code, "completed", 2, 200L),
                ),
            ),
        )
    }

    private fun sampleEpisode(id: String, order: Int) = EpisodeDefinition(
        id = id,
        languageCode = TargetLanguage.MANDARIN.code,
        orderIndex = order,
        title = "Episode $order",
        npcName = "Lin",
        settingSummary = "Cafe",
        targetItemIds = listOf("zh-CN:xiexie"),
        prop = SceneProp(ScenePropType.MENU_CARD, "Menu"),
    )

    private fun TestScope.createViewModel(
        prefs: ScopedFakePreferences,
    ): Triple<CallViewModel, RecordingTts, RecordingClipPlayer> {
        val phonetics = MandarinPhoneticsEngine(emptyMap())
        val tts = RecordingTts()
        val clipPlayer = RecordingClipPlayer()
        val audioCapture = NoopAudioCapture()
        val controller = VoiceSessionController(
            audioRouting = NoopAudioRouting(),
            audioCapture = audioCapture,
            audioPlayback = NoopAudioPlayback(),
            transport = NoopTransport(),
            repository = EmptySessionRepository(),
            preferences = prefs,
            callService = NoopCallService(),
            director = PedagogicalDirector(phonetics),
            turnAuditor = NoopTurnAuditor(),
            postSessionAnalyzer = NoopAnalyzer(),
            dispatcher = testDispatcher,
            audioLifecycleDispatcher = testDispatcher,
        )
        val replayFix = ReplayFixCoordinator(
            referenceTts = tts,
            pitchExtractor = NoopPitchExtractor(),
            clipPlayback = clipPlayer,
            audioCapture = audioCapture,
            dispatcher = testDispatcher,
            audioLifecycleDispatcher = testDispatcher,
        )
        val vm = CallViewModel(
            controller = controller,
            replayFixCoordinator = replayFix,
            preferences = prefs,
            repository = EmptySessionRepository(),
            episodeCatalog = EmptyEpisodeCatalog(),
            mandarinPhonetics = phonetics,
            referenceTts = tts,
            clipPlayer = clipPlayer,
        )
        return Triple(vm, tts, clipPlayer)
    }

    private class ScopedFakePreferences(
        private var apiKey: String,
    ) : AppPreferencesPort {
        private var modelId = "gemini-4-live"
        private var languageCode = TargetLanguage.MANDARIN.code
        private var bridgeCode = BridgeLanguage.ENGLISH.code
        private val levelsByLanguage = mutableMapOf<String, String>()
        private val voicesByLanguage = mutableMapOf<String, String>()
        private var speaker = true
        private var silenceGate = true

        override fun getApiKey(): String = apiKey
        override fun setApiKey(key: String) { apiKey = key.trim() }
        override fun getModelId(): String = modelId
        override fun setModelId(modelId: String) { this.modelId = modelId }
        override fun getVoiceName(): String =
            voicesByLanguage[languageCode] ?: TargetLanguage.fromCode(languageCode).defaultVoiceName
        override fun setVoiceName(voiceName: String) {
            val cleaned = voiceName.trim()
            val defaultVoice = TargetLanguage.fromCode(languageCode).defaultVoiceName
            if (cleaned.isEmpty() || cleaned == defaultVoice) {
                voicesByLanguage.remove(languageCode)
            } else {
                voicesByLanguage[languageCode] = cleaned
            }
        }
        override fun getLanguageCode(): String = languageCode
        override fun setLanguageCode(code: String) { languageCode = code }
        override fun getBridgeLanguageCode(): String = bridgeCode
        override fun setBridgeLanguageCode(code: String) { bridgeCode = code }
        override fun getLevelId(): String = levelsByLanguage[languageCode] ?: ProficiencyLevel.ZERO.id
        override fun setLevelId(levelId: String) { levelsByLanguage[languageCode] = levelId }
        override fun isSpeakerphoneEnabled(): Boolean = speaker
        override fun setSpeakerphoneEnabled(enabled: Boolean) { speaker = enabled }
        override fun isSilenceGateEnabled(): Boolean = silenceGate
        override fun setSilenceGateEnabled(enabled: Boolean) { silenceGate = enabled }
    }

    private class RecordingTts : ReferenceTtsPort {
        val requestedIds = mutableListOf<String>()
        override suspend fun getReferenceClip(
            apiKey: String,
            language: TargetLanguage,
            itemId: String,
            phraseText: String,
            completedSessionCount: Int,
        ): ReferenceAudioClip {
            requestedIds.add(itemId)
            return ReferenceAudioClip(wavBytes = byteArrayOf(1, 2, 3, 4), voiceName = "Aoede", fromCache = true)
        }
    }

    private class RecordingClipPlayer : ClipPlaybackPort {
        val playedWavs = mutableListOf<ByteArray>()
        var stopCalls = 0
        override fun playPcm16k(pcm16kBytes: ByteArray) = Unit
        override fun playWav(wavBytes: ByteArray, speed: Float) {
            playedWavs.add(wavBytes)
        }
        override fun stop() {
            stopCalls += 1
        }
    }

    private class NoopAudioRouting : AudioRoutingPort {
        override fun acquire(useSpeakerphone: Boolean, onFocusPaused: () -> Unit, onFocusResumed: () -> Unit) = Unit
        override fun setSpeakerphone(enabled: Boolean) = Unit
        override fun release() = Unit
    }

    private class NoopAudioCapture : AudioCapturePort {
        override val inputLevel: StateFlow<Float> = MutableStateFlow(0f)
        override val isAecActive: StateFlow<Boolean> = MutableStateFlow(true)
        override fun start(onFrame: (buffer: ByteArray, length: Int) -> Unit) = Unit
        override fun stop() = Unit
    }

    private class NoopAudioPlayback : AudioPlaybackPort {
        override val queuedChunks: StateFlow<Int> = MutableStateFlow(0)
        override fun start() = Unit
        override fun enqueue(pcm24kBytes: ByteArray) = Unit
        override fun markTurnComplete() = Unit
        override fun flush() = Unit
        override fun stop() = Unit
        override fun timingSnapshot(): PlaybackTiming = PlaybackTiming()
    }

    private class NoopTransport : VoiceSessionTransport {
        override val events: SharedFlow<TransportEvent> = MutableSharedFlow()
        override val framesSent: StateFlow<Long> = MutableStateFlow(0L)
        override val framesDropped: StateFlow<Long> = MutableStateFlow(0L)
        override fun connect(config: VoiceSessionConfig) = Unit
        override fun sendAudio(pcm16kFrame: ByteArray, length: Int) = Unit
        override fun sendAudioStreamEnd() = Unit
        override fun sendUserText(text: String) = Unit
        override fun sendSilentDirectorDirective(directive: String) = Unit
        override fun disconnect() = Unit
    }

    private class NoopCallService : CallServicePort {
        override fun start(languageLabel: String) = Unit
        override fun stop() = Unit
    }

    private class NoopTurnAuditor : TurnAuditorPort {
        override suspend fun auditAmbiguousTurn(
            apiKey: String,
            language: TargetLanguage,
            bridgeLanguage: BridgeLanguage,
            expectedPhrase: String,
            expectedPhonetic: String,
            learnerTranscript: String,
            turnAudioPcm16k: ByteArray?,
        ): TurnAuditVerdict? = null
    }

    private class NoopAnalyzer : PostSessionAnalyzerPort {
        override suspend fun analyze(
            apiKey: String,
            language: TargetLanguage,
            bridgeLanguage: BridgeLanguage,
            previousMemory: LearnerMemory?,
            entries: List<TranscriptEntry>,
        ): SessionAnalysisResult? = null
    }

    private class NoopPitchExtractor : PitchExtractorPort {
        override suspend fun extractPitch(pcm16kMono: ByteArray): List<PitchFrame> = emptyList()
    }

    private class EmptyEpisodeCatalog : EpisodeCatalogPort {
        override fun getEpisodes(language: TargetLanguage): List<EpisodeDefinition> = emptyList()
        override fun getEpisodeById(episodeId: String): EpisodeDefinition? = null
    }

    private class EmptySessionRepository : SessionRepository {
        override val dataVersion: StateFlow<Long> = MutableStateFlow(0L)
        override suspend fun saveSession(record: SessionRecord): Long = 1L
        override suspend fun updateSessionAnnotatedSummary(sessionId: Long, annotatedSummary: String) = Unit
        override suspend fun saveSessionScorecard(scorecard: SessionScorecard) = Unit
        override suspend fun getLatestScorecard(language: TargetLanguage): SessionScorecard? = null
        override suspend fun getRecentSessions(language: TargetLanguage, limit: Int): List<SessionRecord> = emptyList()
        override suspend fun getSessionCount(language: TargetLanguage): Int = 0
        override suspend fun getLatestSummary(language: TargetLanguage): String? = null
        override suspend fun getLearnerMemory(language: TargetLanguage): LearnerMemory? = null
        override suspend fun saveLearnerMemory(memory: LearnerMemory) = Unit
        override suspend fun getSkillItems(language: TargetLanguage): List<SkillItem> = emptyList()
        override suspend fun upsertSkillItems(items: List<SkillItem>) = Unit
        override suspend fun recordPracticeDay(
            dateIso: String,
            language: TargetLanguage,
            coldRecalls: Int,
            repairedErrors: Int,
            spokenSeconds: Int,
        ) = Unit
        override suspend fun getPracticeDays(language: TargetLanguage, sinceDateIso: String): List<PracticeDayRecord> = emptyList()
        override suspend fun getEpisodeProgress(language: TargetLanguage): Map<String, EpisodeProgressRecord> = emptyMap()
        override suspend fun recordEpisodeCompleted(episodeId: String, language: TargetLanguage, nowMs: Long) = Unit
    }
}
