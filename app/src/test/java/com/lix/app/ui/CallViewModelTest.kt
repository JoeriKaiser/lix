package com.lix.app.ui

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.EpisodeProgressRecord
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.fakes.FakeAudioCapture
import com.lix.app.fakes.FakeAudioPlayback
import com.lix.app.fakes.FakeAudioRouting
import com.lix.app.fakes.FakeCallService
import com.lix.app.fakes.FakeClipPlayer
import com.lix.app.fakes.FakeEpisodeCatalog
import com.lix.app.fakes.FakePitchExtractor
import com.lix.app.fakes.FakePostSessionAnalyzer
import com.lix.app.fakes.FakeReferenceTts
import com.lix.app.fakes.FakeTransport
import com.lix.app.fakes.FakeTurnAuditor
import com.lix.app.fakes.InMemorySessionRepository
import com.lix.app.fakes.ScopedFakePreferences
import com.lix.app.fakes.testEpisode
import com.lix.app.fakes.testSkillItem
import com.lix.app.pedagogy.PedagogicalDirector
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.session.ReplayFixCoordinator
import com.lix.app.session.VoiceSessionController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun savingBlankModelIdRestoresDefaultModel() = runTest(testDispatcher) {
        val prefs = ScopedFakePreferences(apiKey = "test-key")
        val (vm, _, _) = createViewModel(prefs)
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.saveSettings(
            newApiKey = "test-key",
            newModelId = "gemini-custom-preview",
            newVoiceName = "",
            newBridgeLanguage = BridgeLanguage.ENGLISH,
            silenceGateEnabled = true,
        )
        advanceUntilIdle()
        assertEquals("gemini-custom-preview", vm.uiState.value.modelId)

        vm.saveSettings(
            newApiKey = "test-key",
            newModelId = "   ",
            newVoiceName = "",
            newBridgeLanguage = BridgeLanguage.ENGLISH,
            silenceGateEnabled = true,
        )
        advanceUntilIdle()
        assertEquals("gemini-4-live", vm.uiState.value.modelId)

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

        val skill = testSkillItem(
            id = "zh-CN:xiexie",
            targetScript = "谢谢",
            phonetic = "xiè xie",
            glossEn = "thank you",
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
    fun playMemoryPhraseSurfacesErrorWhenAudioUnavailableAndClearsOnStopOrRetry() = runTest(testDispatcher) {
        val prefs = ScopedFakePreferences(apiKey = "test-key")
        val (vm, tts, clipPlayer) = createViewModel(prefs)
        val collector = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        val skill = testSkillItem(
            id = "zh-CN:xiexie",
            targetScript = "谢谢",
            phonetic = "xiè xie",
            glossEn = "thank you",
            masteryStage = MasteryStage.LEARNING,
        )

        tts.returnNull = true
        vm.playMemoryPhrase(skill)
        advanceUntilIdle()
        assertNull(vm.uiState.value.loadingPhraseId)
        assertTrue(vm.uiState.value.phrasePlaybackError?.contains(skill.targetScript) == true)

        vm.stopMemoryPhrasePlayback()
        advanceUntilIdle()
        assertNull(vm.uiState.value.phrasePlaybackError)

        vm.playMemoryPhrase(skill)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.phrasePlaybackError?.contains(skill.targetScript) == true)

        tts.returnNull = false
        vm.playMemoryPhrase(skill)
        advanceUntilIdle()
        assertNull(vm.uiState.value.phrasePlaybackError)
        assertEquals(1, clipPlayer.playedWavs.size)

        collector.cancel()
    }

    @Test
    fun selectNextUpEpisodePicksFirstUncompletedAndWrapsWhenAllDone() {
        val ep1 = testEpisode("zh_ep01", orderIndex = 1)
        val ep2 = testEpisode("zh_ep02", orderIndex = 2)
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

    private fun TestScope.createViewModel(
        prefs: ScopedFakePreferences,
    ): Triple<CallViewModel, FakeReferenceTts, FakeClipPlayer> {
        val phonetics = MandarinPhoneticsEngine(emptyMap())
        val tts = FakeReferenceTts()
        val clipPlayer = FakeClipPlayer()
        val audioCapture = FakeAudioCapture()
        val repo = InMemorySessionRepository(seedStarterCurriculum = false)
        val controller = VoiceSessionController(
            audioRouting = FakeAudioRouting(),
            audioCapture = audioCapture,
            audioPlayback = FakeAudioPlayback(),
            transport = FakeTransport(),
            repository = repo,
            preferences = prefs,
            callService = FakeCallService(),
            director = PedagogicalDirector(phonetics),
            turnAuditor = FakeTurnAuditor(),
            postSessionAnalyzer = FakePostSessionAnalyzer(),
            dispatcher = testDispatcher,
            audioLifecycleDispatcher = testDispatcher,
        )
        val replayFix = ReplayFixCoordinator(
            referenceTts = tts,
            pitchExtractor = FakePitchExtractor(),
            clipPlayback = clipPlayer,
            audioCapture = audioCapture,
            dispatcher = testDispatcher,
            audioLifecycleDispatcher = testDispatcher,
        )
        val vm = CallViewModel(
            controller = controller,
            replayFixCoordinator = replayFix,
            preferences = prefs,
            repository = repo,
            episodeCatalog = FakeEpisodeCatalog(),
            mandarinPhonetics = phonetics,
            referenceTts = tts,
            clipPlayer = clipPlayer,
        )
        return Triple(vm, tts, clipPlayer)
    }
}
