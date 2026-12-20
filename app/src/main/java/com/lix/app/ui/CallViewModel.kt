package com.lix.app.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.lix.app.di.AppContainer
import com.lix.app.domain.model.AudioMetrics
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.CallDebriefSummary
import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.DirectorHudSnapshot
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.EpisodeProgressRecord
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.PlacementResult
import com.lix.app.domain.model.PracticeDayRecord
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.QuickAction
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.model.WhisperHint
import com.lix.app.domain.port.AppPreferencesPort
import com.lix.app.domain.port.ClipPlaybackPort
import com.lix.app.domain.port.EpisodeCatalogPort
import com.lix.app.domain.port.ReferenceTtsPort
import com.lix.app.domain.port.SessionRepository
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.session.ReplayFixCoordinator
import com.lix.app.session.VoiceSessionController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter

enum class ScriptDisplayMode(val label: String) {
    PINYIN_FIRST("Pinyin"),
    RUBY("Ruby"),
    HANZI_ONLY("Hanzi"),
}

data class CallUiState(
    val callState: CallState = CallState.Idle,
    val selectedLanguage: TargetLanguage = TargetLanguage.MANDARIN,
    val selectedBridgeLanguage: BridgeLanguage = BridgeLanguage.ENGLISH,
    val selectedLevel: ProficiencyLevel = ProficiencyLevel.ZERO,
    val scriptDisplayMode: ScriptDisplayMode = ScriptDisplayMode.PINYIN_FIRST,
    val transcript: List<TranscriptEntry> = emptyList(),
    val isMuted: Boolean = false,
    val isSpeakerphone: Boolean = true,
    val isSilenceGateEnabled: Boolean = true,
    val metrics: AudioMetrics = AudioMetrics(),
    val directorHud: DirectorHudSnapshot = DirectorHudSnapshot(),
    val whisperHint: WhisperHint? = null,
    val debriefSummary: CallDebriefSummary? = null,
    val placementResult: PlacementResult? = null,
    val latestScorecard: SessionScorecard? = null,
    val episodes: List<EpisodeDefinition> = emptyList(),
    val episodeProgress: Map<String, EpisodeProgressRecord> = emptyMap(),
    val nextUpEpisode: EpisodeDefinition? = null,
    val completedEpisodeCount: Int = 0,
    val practiceDays: List<PracticeDayRecord> = emptyList(),
    val skillItems: List<SkillItem> = emptyList(),
    val graduatedSkillCount: Int = 0,
    val activeSkillCount: Int = 0,
    val dueReviewCount: Int = 0,
    val hasApiKey: Boolean = false,
    val apiKey: String = "",
    val modelId: String = "",
    val voiceName: String = "Aoede",
    val recentSessions: List<SessionRecord> = emptyList(),
    val learnerMemory: LearnerMemory? = null,
    val loadingPhraseId: String? = null,
    val phrasePlaybackError: String? = null,
)

class CallViewModel(
    private val controller: VoiceSessionController,
    private val replayFixCoordinator: ReplayFixCoordinator,
    private val preferences: AppPreferencesPort,
    private val repository: SessionRepository,
    private val episodeCatalog: EpisodeCatalogPort,
    val mandarinPhonetics: MandarinPhoneticsEngine,
    private val referenceTts: ReferenceTtsPort? = null,
    private val clipPlayer: ClipPlaybackPort? = null,
) : ViewModel() {

    private val selectedLanguage = MutableStateFlow(TargetLanguage.fromCode(preferences.getLanguageCode()))
    private val selectedBridgeLanguage = MutableStateFlow(BridgeLanguage.fromCode(preferences.getBridgeLanguageCode()))
    private val selectedLevel = MutableStateFlow(ProficiencyLevel.fromId(preferences.getLevelId()))
    private val scriptDisplayMode = MutableStateFlow(ScriptDisplayMode.PINYIN_FIRST)
    private val apiKey = MutableStateFlow(preferences.getApiKey())
    private val modelId = MutableStateFlow(preferences.getModelId())
    private val voiceName = MutableStateFlow(preferences.getVoiceName())
    private val loadingPhraseId = MutableStateFlow<String?>(null)
    private val phrasePlaybackError = MutableStateFlow<String?>(null)
    private val history = MutableStateFlow<HistorySnapshot?>(null)
    private var historyRefresh: Job? = null
    private var phrasePlaybackJob: Job? = null

    private val settingsFlow = combine(
        selectedLanguage,
        selectedBridgeLanguage,
        selectedLevel,
        apiKey,
        combine(modelId, voiceName) { m, v -> m to v },
    ) { lang, bridge, level, key, modelAndVoice ->
        SettingsSnapshot(lang, bridge, level, key, modelAndVoice.first, modelAndVoice.second)
    }

    private val uiMetricsFlow = controller.metrics
        .map { AudioMetrics(inputLevel = it.inputLevel, aecActive = it.aecActive) }
        .distinctUntilChanged()

    private val sessionFlow = combine(
        controller.callState,
        controller.transcript,
        controller.isMuted,
        controller.isSpeakerphone,
        uiMetricsFlow,
    ) { state, entries, muted, speaker, metrics ->
        SessionSnapshot(state, entries, muted, speaker, metrics)
    }

    private val directorAndUiFlow = combine(
        controller.directorHud,
        scriptDisplayMode,
        controller.whisperHint,
        combine(loadingPhraseId, phrasePlaybackError) { loading, error -> loading to error },
        combine(
            controller.debriefSummary,
            replayFixCoordinator.state,
            controller.placementResult,
        ) { d, replayState, p ->
            val hydratedDebrief = d?.copy(
                replayFixItems = if (replayState.sessionId == d.sessionId) {
                    replayState.items
                } else {
                    d.replayFixItems
                },
            )
            hydratedDebrief to p
        },
    ) { hud, mode, hint, phraseState, debriefAndPlacement ->
        DirectorUiSnapshot(
            hud = hud,
            displayMode = mode,
            whisperHint = hint,
            debrief = debriefAndPlacement.first,
            placement = debriefAndPlacement.second,
            loadingPhraseId = phraseState.first,
            phrasePlaybackError = phraseState.second,
        )
    }

    val uiState: StateFlow<CallUiState> = combine(
        sessionFlow,
        settingsFlow,
        history,
        controller.isSilenceGateEnabled,
        directorAndUiFlow,
    ) { session, cfg, loadedHistory, gateEnabled, dirUi ->
        val data = loadedHistory?.takeIf { it.language == cfg.language }
        val skills = data?.skills.orEmpty()
        val episodes = data?.episodes.orEmpty()
        val progress = data?.progress.orEmpty()
        CallUiState(
            callState = session.state,
            selectedLanguage = cfg.language,
            selectedBridgeLanguage = cfg.bridge,
            selectedLevel = cfg.level,
            scriptDisplayMode = dirUi.displayMode,
            transcript = session.entries,
            isMuted = session.muted,
            isSpeakerphone = session.speaker,
            isSilenceGateEnabled = gateEnabled,
            metrics = session.metrics,
            directorHud = dirUi.hud,
            whisperHint = dirUi.whisperHint,
            debriefSummary = dirUi.debrief?.takeIf { it.language == cfg.language },
            placementResult = dirUi.placement?.takeIf { it.language == cfg.language },
            latestScorecard = data?.scorecard,
            episodes = episodes,
            episodeProgress = progress,
            nextUpEpisode = data?.nextUpEpisode,
            completedEpisodeCount = data?.completedEpisodeCount ?: 0,
            practiceDays = data?.practiceDays.orEmpty(),
            skillItems = skills,
            graduatedSkillCount = data?.graduatedSkillCount ?: 0,
            activeSkillCount = data?.activeSkillCount ?: 0,
            dueReviewCount = data?.dueReviewCount ?: 0,
            hasApiKey = cfg.apiKey.isNotBlank(),
            apiKey = cfg.apiKey,
            modelId = cfg.modelId,
            voiceName = cfg.voiceName,
            recentSessions = data?.sessions.orEmpty(),
            learnerMemory = data?.memory,
            loadingPhraseId = dirUi.loadingPhraseId,
            phrasePlaybackError = dirUi.phrasePlaybackError,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = CallUiState(
            selectedLanguage = selectedLanguage.value,
            selectedBridgeLanguage = selectedBridgeLanguage.value,
            selectedLevel = selectedLevel.value,
            isSilenceGateEnabled = controller.isSilenceGateEnabled.value,
            hasApiKey = apiKey.value.isNotBlank(),
            apiKey = apiKey.value,
            modelId = modelId.value,
            voiceName = voiceName.value,
        ),
    )

    init {
        viewModelScope.launch {
            repository.dataVersion.collect {
                refreshHistoryAndMemory()
            }
        }
        viewModelScope.launch {
            controller.placementResult.collect { result ->
                if (result != null && result.language == selectedLanguage.value) {
                    selectedLevel.value = result.recommendedLevel
                }
            }
        }
        viewModelScope.launch {
            combine(controller.debriefSummary, selectedLanguage) { debrief, language ->
                debrief?.takeIf { it.language == language }
            }.collect { debrief ->
                replayFixCoordinator.prepareForDebrief(debrief, preferences.getApiKey())
            }
        }
    }

    fun selectLanguage(language: TargetLanguage) {
        if (language == selectedLanguage.value) return
        stopMemoryPhrasePlayback()
        dismissDebrief()
        dismissPlacementResult()
        selectedLanguage.value = language
        preferences.setLanguageCode(language.code)
        selectedLevel.value = ProficiencyLevel.fromId(preferences.getLevelId())
        voiceName.value = preferences.getVoiceName()
        refreshHistoryAndMemory()
    }

    fun selectLevel(level: ProficiencyLevel) {
        selectedLevel.value = level
        preferences.setLevelId(level.id)
    }

    fun cycleScriptDisplayMode() {
        val all = ScriptDisplayMode.entries
        val next = all[(scriptDisplayMode.value.ordinal + 1) % all.size]
        scriptDisplayMode.value = next
    }

    fun saveSettings(
        newApiKey: String,
        newModelId: String,
        newVoiceName: String,
        newBridgeLanguage: BridgeLanguage,
        silenceGateEnabled: Boolean,
    ) {
        val cleanedKey = newApiKey.trim()
        val cleanedModel = newModelId.trim()
        val cleanedVoice = newVoiceName.trim()
        preferences.setApiKey(cleanedKey)
        if (cleanedModel.isNotEmpty()) {
            preferences.setModelId(cleanedModel)
        }
        preferences.setVoiceName(cleanedVoice)
        preferences.setBridgeLanguageCode(newBridgeLanguage.code)
        controller.setSilenceGateEnabled(silenceGateEnabled)

        apiKey.value = preferences.getApiKey()
        modelId.value = preferences.getModelId()
        voiceName.value = preferences.getVoiceName()
        selectedBridgeLanguage.value = newBridgeLanguage
        phrasePlaybackError.value = null
        if (cleanedKey.isNotEmpty() && controller.callState.value is CallState.Error) {
            controller.dismissError()
        }
    }

    fun startEpisode(episode: EpisodeDefinition) {
        val language = selectedLanguage.value
        if (episode.languageCode != language.code) return
        stopMemoryPhrasePlayback()
        replayFixCoordinator.stopAndClear()
        controller.startSession(
            language = language,
            level = selectedLevel.value,
            episode = episode,
        )
    }

    fun startCall() {
        val language = selectedLanguage.value
        viewModelScope.launch {
            combine(selectedLanguage, history) { selected, snapshot ->
                selected != language || snapshot?.language == language
            }.first { it }
            if (selectedLanguage.value != language) return@launch
            val current = history.value?.takeIf { it.language == language } ?: return@launch
            val nextUp = selectNextUpEpisode(current.episodes, current.progress)
            if (nextUp != null) startEpisode(nextUp) else startFreePractice()
        }
    }

    fun startFreePractice() {
        stopMemoryPhrasePlayback()
        replayFixCoordinator.stopAndClear()
        controller.startSession(
            language = selectedLanguage.value,
            level = selectedLevel.value,
            episode = null,
        )
    }

    fun startPlacementCall() {
        stopMemoryPhrasePlayback()
        replayFixCoordinator.stopAndClear()
        controller.startPlacementSession(selectedLanguage.value)
    }

    fun playMemoryPhrase(skill: SkillItem) {
        val tts = referenceTts ?: return
        val player = clipPlayer ?: return
        val callState = controller.callState.value
        if (callState is CallState.Active || callState is CallState.Connecting) return
        val key = preferences.getApiKey().trim()
        if (key.isEmpty()) return

        phrasePlaybackJob?.cancel()
        player.stop()
        phrasePlaybackError.value = null
        loadingPhraseId.value = skill.id
        val language = TargetLanguage.fromCode(skill.languageCode)
        val sessionCount = history.value?.takeIf { it.language == language }?.sessions?.size ?: 0
        phrasePlaybackJob = viewModelScope.launch {
            try {
                val clip = loadLogged("fetch phrase audio") {
                    tts.getReferenceClip(
                        apiKey = key,
                        language = language,
                        itemId = skill.id,
                        phraseText = skill.targetScript,
                        completedSessionCount = sessionCount,
                    )
                }
                val canStillPlay = isActive &&
                    controller.callState.value !is CallState.Active &&
                    controller.callState.value !is CallState.Connecting
                if (canStillPlay) {
                    if (clip != null && clip.wavBytes.isNotEmpty()) {
                        player.playWav(clip.wavBytes, speed = 1.0f)
                    } else {
                        phrasePlaybackError.value =
                            "Couldn't load audio for ${skill.targetScript}. Check your connection or API key."
                    }
                }
            } finally {
                if (loadingPhraseId.value == skill.id) {
                    loadingPhraseId.value = null
                }
            }
        }
    }

    fun stopMemoryPhrasePlayback() {
        phrasePlaybackJob?.cancel()
        phrasePlaybackJob = null
        loadingPhraseId.value = null
        phrasePlaybackError.value = null
        clipPlayer?.stop()
    }

    fun endCall() = controller.endSession()
    fun toggleMute() = controller.toggleMute()
    fun toggleSpeakerphone() = controller.toggleSpeakerphone()
    fun sendQuickAction(action: QuickAction) = controller.sendQuickAction(action)
    fun onTranscriptPeeked() = controller.onTranscriptPeeked()
    fun requestWhisperHint() = controller.requestWhisperHint()
    fun playReplayUserClip(itemId: String) = replayFixCoordinator.playUserClip(itemId)
    fun playReplayNativeClip(itemId: String, slow: Boolean) = replayFixCoordinator.playNativeClip(itemId, slow)
    fun toggleReplayRetry(itemId: String) {
        if (controller.callState.value is CallState.Active || controller.callState.value is CallState.Connecting) return
        replayFixCoordinator.toggleRetryRecording(itemId)
    }
    fun dismissDebrief() {
        replayFixCoordinator.stopAndClear()
        controller.dismissDebrief()
    }
    fun dismissPlacementResult() = controller.dismissPlacementResult()
    fun dismissError() = controller.dismissError()
    fun onAudioPermissionDenied() {
        controller.reportError("Microphone permission is needed for voice calls. Enable it in Android Settings.")
    }

    override fun onCleared() {
        stopMemoryPhrasePlayback()
        replayFixCoordinator.stopAndClear()
        super.onCleared()
    }

    fun refreshHistoryAndMemory() {
        val lang = selectedLanguage.value
        historyRefresh?.cancel()
        historyRefresh = viewModelScope.launch {
            val sinceIso = LocalDate.now().minusDays(27).format(DateTimeFormatter.ISO_LOCAL_DATE)
            val episodes = episodeCatalog.getEpisodes(lang)
            val skills = loadLogged("skill items") { repository.getSkillItems(lang) }.orEmpty()
            val progress = loadLogged("episode progress") { repository.getEpisodeProgress(lang) }.orEmpty()
            val now = System.currentTimeMillis()
            history.value = HistorySnapshot(
                language = lang,
                episodes = episodes,
                sessions = loadLogged("recent sessions") { repository.getRecentSessions(lang, limit = 15) }.orEmpty(),
                memory = loadLogged("learner memory") { repository.getLearnerMemory(lang) },
                scorecard = loadLogged("latest scorecard") { repository.getLatestScorecard(lang) },
                skills = skills,
                progress = progress,
                practiceDays = loadLogged("practice days") { repository.getPracticeDays(lang, sinceDateIso = sinceIso) }.orEmpty(),
                nextUpEpisode = selectNextUpEpisode(episodes, progress),
                completedEpisodeCount = episodes.count { (progress[it.id]?.completedCount ?: 0) > 0 },
                graduatedSkillCount = skills.count { it.masteryStage == MasteryStage.GRADUATED },
                activeSkillCount = skills.count { it.masteryStage != MasteryStage.NEW },
                dueReviewCount = skills.count { it.masteryStage != MasteryStage.NEW && it.dueAtMs in 1L..now },
            )
        }
    }

    private inline fun <T> loadLogged(label: String, block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load $label: ${e.message}", e)
            null
        }

    private data class SettingsSnapshot(
        val language: TargetLanguage,
        val bridge: BridgeLanguage,
        val level: ProficiencyLevel,
        val apiKey: String,
        val modelId: String,
        val voiceName: String,
    )

    private data class HistorySnapshot(
        val language: TargetLanguage,
        val episodes: List<EpisodeDefinition>,
        val sessions: List<SessionRecord>,
        val memory: LearnerMemory?,
        val scorecard: SessionScorecard?,
        val skills: List<SkillItem>,
        val progress: Map<String, EpisodeProgressRecord>,
        val practiceDays: List<PracticeDayRecord>,
        val nextUpEpisode: EpisodeDefinition?,
        val completedEpisodeCount: Int,
        val graduatedSkillCount: Int,
        val activeSkillCount: Int,
        val dueReviewCount: Int,
    )

    private data class SessionSnapshot(
        val state: CallState,
        val entries: List<TranscriptEntry>,
        val muted: Boolean,
        val speaker: Boolean,
        val metrics: AudioMetrics,
    )

    private data class DirectorUiSnapshot(
        val hud: DirectorHudSnapshot,
        val displayMode: ScriptDisplayMode,
        val whisperHint: WhisperHint?,
        val debrief: CallDebriefSummary?,
        val placement: PlacementResult?,
        val loadingPhraseId: String? = null,
        val phrasePlaybackError: String? = null,
    )

    companion object {
        private const val TAG = "CallViewModel"

        internal fun selectNextUpEpisode(
            episodes: List<EpisodeDefinition>,
            progress: Map<String, EpisodeProgressRecord>,
        ): EpisodeDefinition? =
            episodes.firstOrNull { (progress[it.id]?.completedCount ?: 0) == 0 } ?: episodes.firstOrNull()

        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                // ViewModelProvider.Factory contract guarantees T matches CallViewModel at the call site.
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    CallViewModel(
                        controller = container.sessionController,
                        replayFixCoordinator = container.replayFixCoordinator,
                        preferences = container.preferences,
                        repository = container.sessionRepository,
                        episodeCatalog = container.episodeCatalog,
                        mandarinPhonetics = container.mandarinPhonetics,
                        referenceTts = container.referenceTts,
                        clipPlayer = container.clipPlayer,
                    ) as T
            }
    }
}
