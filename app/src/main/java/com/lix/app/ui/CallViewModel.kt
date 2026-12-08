package com.lix.app.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.lix.app.di.AppContainer
import kotlinx.coroutines.CancellationException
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
import com.lix.app.domain.port.EpisodeCatalogPort
import com.lix.app.domain.port.SessionRepository
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.session.ReplayFixCoordinator
import com.lix.app.session.VoiceSessionController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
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
)

class CallViewModel(
    private val controller: VoiceSessionController,
    private val replayFixCoordinator: ReplayFixCoordinator,
    private val preferences: AppPreferencesPort,
    private val repository: SessionRepository,
    private val episodeCatalog: EpisodeCatalogPort,
    val mandarinPhonetics: MandarinPhoneticsEngine,
) : ViewModel() {

    private val selectedLanguage = MutableStateFlow(TargetLanguage.fromCode(preferences.getLanguageCode()))
    private val selectedBridgeLanguage = MutableStateFlow(BridgeLanguage.fromCode(preferences.getBridgeLanguageCode()))
    private val selectedLevel = MutableStateFlow(ProficiencyLevel.fromId(preferences.getLevelId()))
    private val scriptDisplayMode = MutableStateFlow(ScriptDisplayMode.PINYIN_FIRST)
    private val apiKey = MutableStateFlow(preferences.getApiKey())
    private val modelId = MutableStateFlow(preferences.getModelId())
    private val voiceName = MutableStateFlow(preferences.getVoiceName())
    private val recentSessions = MutableStateFlow<List<SessionRecord>>(emptyList())
    private val learnerMemory = MutableStateFlow<LearnerMemory?>(null)
    private val latestScorecard = MutableStateFlow<SessionScorecard?>(null)
    private val skillItems = MutableStateFlow<List<SkillItem>>(emptyList())
    private val episodes = MutableStateFlow<List<EpisodeDefinition>>(emptyList())
    private val episodeProgress = MutableStateFlow<Map<String, EpisodeProgressRecord>>(emptyMap())
    private val practiceDays = MutableStateFlow<List<PracticeDayRecord>>(emptyList())

    private val settingsFlow = combine(
        selectedLanguage,
        selectedBridgeLanguage,
        selectedLevel,
        apiKey,
        combine(modelId, voiceName) { m, v -> m to v },
    ) { lang, bridge, level, key, modelAndVoice ->
        SettingsSnapshot(lang, bridge, level, key, modelAndVoice.first, modelAndVoice.second)
    }

    private val dataFlow = combine(
        recentSessions,
        learnerMemory,
        latestScorecard,
        skillItems,
        controller.isSilenceGateEnabled,
    ) { sessions, memory, scorecard, skills, gateEnabled ->
        DataSnapshot(sessions, memory, scorecard, skills, gateEnabled)
    }

    private val episodeAndHabitFlow = combine(
        episodes,
        episodeProgress,
        practiceDays,
    ) { eps, prog, days ->
        EpisodeHabitSnapshot(eps, prog, days)
    }

    private val sessionFlow = combine(
        controller.callState,
        controller.transcript,
        controller.isMuted,
        controller.isSpeakerphone,
        controller.metrics,
    ) { state, entries, muted, speaker, metrics ->
        SessionSnapshot(state, entries, muted, speaker, metrics)
    }

    private val directorAndUiFlow = combine(
        controller.directorHud,
        scriptDisplayMode,
        controller.lastScorecard,
        controller.whisperHint,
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
    ) { hud, mode, liveCard, hint, debriefAndPlacement ->
        DirectorUiSnapshot(
            hud = hud,
            displayMode = mode,
            liveScorecard = liveCard,
            whisperHint = hint,
            debrief = debriefAndPlacement.first,
            placement = debriefAndPlacement.second,
        )
    }

    val uiState: StateFlow<CallUiState> = combine(
        sessionFlow,
        settingsFlow,
        dataFlow,
        episodeAndHabitFlow,
        directorAndUiFlow,
    ) { session, cfg, data, epHabit, dirUi ->
        val now = System.currentTimeMillis()
        val graduated = data.skills.count { it.masteryStage == MasteryStage.GRADUATED }
        val active = data.skills.count { it.masteryStage != MasteryStage.NEW }
        val due = data.skills.count { it.masteryStage != MasteryStage.NEW && it.dueAtMs in 1L..now }
        val nextUp = selectNextUpEpisode(epHabit.episodes, epHabit.progress)
        val completedEpisodes = epHabit.episodes.count { (epHabit.progress[it.id]?.completedCount ?: 0) > 0 }
        CallUiState(
            callState = session.state,
            selectedLanguage = cfg.language,
            selectedBridgeLanguage = cfg.bridge,
            selectedLevel = cfg.level,
            scriptDisplayMode = dirUi.displayMode,
            transcript = session.entries,
            isMuted = session.muted,
            isSpeakerphone = session.speaker,
            isSilenceGateEnabled = data.silenceGateEnabled,
            metrics = session.metrics,
            directorHud = dirUi.hud,
            whisperHint = dirUi.whisperHint,
            debriefSummary = dirUi.debrief,
            placementResult = dirUi.placement,
            latestScorecard = dirUi.liveScorecard ?: data.scorecard,
            episodes = epHabit.episodes,
            episodeProgress = epHabit.progress,
            nextUpEpisode = nextUp,
            completedEpisodeCount = completedEpisodes,
            practiceDays = epHabit.practiceDays,
            skillItems = data.skills,
            graduatedSkillCount = graduated,
            activeSkillCount = active,
            dueReviewCount = due,
            hasApiKey = cfg.apiKey.isNotBlank(),
            apiKey = cfg.apiKey,
            modelId = cfg.modelId,
            voiceName = cfg.voiceName,
            recentSessions = data.sessions,
            learnerMemory = data.memory,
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
        refreshHistoryAndMemory()
        viewModelScope.launch {
            repository.dataVersion.collect {
                refreshHistoryAndMemory()
            }
        }
        viewModelScope.launch {
            controller.placementResult.collect { result ->
                if (result != null) {
                    selectedLevel.value = result.recommendedLevel
                }
            }
        }
        viewModelScope.launch {
            controller.debriefSummary.collect { debrief ->
                replayFixCoordinator.prepareForDebrief(debrief, preferences.getApiKey())
            }
        }
    }

    fun selectLanguage(language: TargetLanguage) {
        selectedLanguage.value = language
        preferences.setLanguageCode(language.code)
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
        if (cleanedVoice.isNotEmpty()) {
            preferences.setVoiceName(cleanedVoice)
        }
        preferences.setBridgeLanguageCode(newBridgeLanguage.code)
        controller.setSilenceGateEnabled(silenceGateEnabled)

        apiKey.value = preferences.getApiKey()
        modelId.value = preferences.getModelId()
        voiceName.value = preferences.getVoiceName()
        selectedBridgeLanguage.value = newBridgeLanguage
    }

    fun startEpisode(episode: EpisodeDefinition) {
        replayFixCoordinator.stopAndClear()
        controller.startSession(
            language = selectedLanguage.value,
            level = selectedLevel.value,
            episode = episode,
        )
    }

    fun startCall() {
        replayFixCoordinator.stopAndClear()
        val nextUp = selectNextUpEpisode(episodes.value, episodeProgress.value)
        controller.startSession(
            language = selectedLanguage.value,
            level = selectedLevel.value,
            episode = nextUp,
        )
    }

    fun startFreePractice() {
        replayFixCoordinator.stopAndClear()
        controller.startSession(
            language = selectedLanguage.value,
            level = selectedLevel.value,
            episode = null,
        )
    }

    fun startPlacementCall() {
        replayFixCoordinator.stopAndClear()
        controller.startPlacementSession(selectedLanguage.value)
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

    override fun onCleared() {
        replayFixCoordinator.stopAndClear()
        super.onCleared()
    }

    fun refreshHistoryAndMemory() {
        val lang = selectedLanguage.value
        episodes.value = episodeCatalog.getEpisodes(lang)
        val sinceIso = LocalDate.now().minusDays(27).format(DateTimeFormatter.ISO_LOCAL_DATE)
        viewModelScope.launch {
            recentSessions.value = loadLogged("recent sessions") {
                repository.getRecentSessions(lang, limit = 15)
            }.orEmpty()
            learnerMemory.value = loadLogged("learner memory") {
                repository.getLearnerMemory(lang)
            }
            latestScorecard.value = loadLogged("latest scorecard") {
                repository.getLatestScorecard(lang)
            }
            skillItems.value = loadLogged("skill items") {
                repository.getSkillItems(lang)
            }.orEmpty()
            episodeProgress.value = loadLogged("episode progress") {
                repository.getEpisodeProgress(lang)
            }.orEmpty()
            practiceDays.value = loadLogged("practice days") {
                repository.getPracticeDays(lang, sinceDateIso = sinceIso)
            }.orEmpty()
        }
    }

    private inline fun <T> loadLogged(label: String, block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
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

    private data class DataSnapshot(
        val sessions: List<SessionRecord>,
        val memory: LearnerMemory?,
        val scorecard: SessionScorecard?,
        val skills: List<SkillItem>,
        val silenceGateEnabled: Boolean,
    )

    private data class EpisodeHabitSnapshot(
        val episodes: List<EpisodeDefinition>,
        val progress: Map<String, EpisodeProgressRecord>,
        val practiceDays: List<PracticeDayRecord>,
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
        val liveScorecard: SessionScorecard?,
        val whisperHint: WhisperHint?,
        val debrief: CallDebriefSummary?,
        val placement: PlacementResult?,
    )

    companion object {
        private const val TAG = "CallViewModel"

        private fun selectNextUpEpisode(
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
                    ) as T
            }
    }
}
