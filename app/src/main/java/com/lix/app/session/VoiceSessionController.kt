package com.lix.app.session

import com.lix.app.audio.AdaptiveSilenceGate
import com.lix.app.audio.PcmSignalProcessor
import com.lix.app.audio.TurnAudioBuffer
import com.lix.app.audio.TurnRecordingRingBuffer
import com.lix.app.domain.model.AudioMetrics
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.CallDebriefSummary
import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.DirectorHudSnapshot
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.PlacementResult
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.QuickAction
import com.lix.app.domain.model.RecordedTurnClip
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.model.TransportEvent
import com.lix.app.domain.model.TurnPhase
import com.lix.app.domain.model.VoiceSessionConfig
import com.lix.app.domain.model.WhisperHint
import com.lix.app.domain.port.AppPreferencesPort
import com.lix.app.domain.port.AudioCapturePort
import com.lix.app.domain.port.AudioPlaybackPort
import com.lix.app.domain.port.AudioRoutingPort
import com.lix.app.domain.port.CallServicePort
import com.lix.app.domain.port.PlacementEvaluatorPort
import com.lix.app.domain.port.PostSessionAnalyzerPort
import com.lix.app.domain.port.SessionRepository
import com.lix.app.domain.port.TurnAuditorPort
import com.lix.app.domain.port.VoiceSessionTransport
import com.lix.app.pedagogy.PedagogicalDirector
import com.lix.app.pedagogy.PlacementDirector
import com.lix.app.pedagogy.PlannedSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates the full-duplex voice immersion session across:
 * - Audio HAL pre-warm & serialized off-main-thread teardown
 * - Phone-call AudioFocus pause/resume and Bluetooth hot-swap
 * - Adaptive silence gate with in-order audioStreamEnd
 * - PedagogicalDirector FSM with silent backstage [DIRECTOR] steering
 * - Two-tier free-tier-safe TurnAuditor (local deterministic + gated Flash-Lite)
 * - Spoken FSRS-5 skill graph updates, automated SessionScorecard, and async memory enrichment
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceSessionController(
    private val audioRouting: AudioRoutingPort,
    private val audioCapture: AudioCapturePort,
    private val audioPlayback: AudioPlaybackPort,
    private val transport: VoiceSessionTransport,
    private val repository: SessionRepository,
    private val preferences: AppPreferencesPort,
    private val callService: CallServicePort,
    private val director: PedagogicalDirector,
    private val turnAuditor: TurnAuditorPort,
    private val postSessionAnalyzer: PostSessionAnalyzerPort,
    private val placementEvaluator: PlacementEvaluatorPort? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val reconnectDelayMs: (attempt: Int) -> Long = { attempt -> attempt * 500L },
    private val onNonFatalError: (operation: String, error: Throwable) -> Unit = { _, _ -> },
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val audioLifecycleDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val nextEntryId = AtomicLong(1L)
    private val sessionTokenGen = AtomicLong(0L)

    private val mutedFlag = AtomicBoolean(false)
    private val focusPausedFlag = AtomicBoolean(false)
    private val transportReady = AtomicBoolean(false)
    private val silenceGateEnabledFlag = AtomicBoolean(preferences.isSilenceGateEnabled())
    private val silenceGate = AdaptiveSilenceGate()
    private val userSpeakingFlag = AtomicBoolean(false)
    private val turnAudioBuffer = TurnAudioBuffer()
    private val turnRecordingRingBuffer = TurnRecordingRingBuffer()

    private val _callState = MutableStateFlow<CallState>(CallState.Idle)
    val callState: StateFlow<CallState> = _callState.asStateFlow()

    private val _transcript = MutableStateFlow<List<TranscriptEntry>>(emptyList())
    val transcript: StateFlow<List<TranscriptEntry>> = _transcript.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _isSpeakerphone = MutableStateFlow(preferences.isSpeakerphoneEnabled())
    val isSpeakerphone: StateFlow<Boolean> = _isSpeakerphone.asStateFlow()

    private val _isSilenceGateEnabled = MutableStateFlow(preferences.isSilenceGateEnabled())
    val isSilenceGateEnabled: StateFlow<Boolean> = _isSilenceGateEnabled.asStateFlow()

    private val _directorHud = MutableStateFlow(DirectorHudSnapshot())
    val directorHud: StateFlow<DirectorHudSnapshot> = _directorHud.asStateFlow()

    private val _lastScorecard = MutableStateFlow<SessionScorecard?>(null)
    val lastScorecard: StateFlow<SessionScorecard?> = _lastScorecard.asStateFlow()

    private val _whisperHint = MutableStateFlow<WhisperHint?>(null)
    val whisperHint: StateFlow<WhisperHint?> = _whisperHint.asStateFlow()

    private val _debriefSummary = MutableStateFlow<CallDebriefSummary?>(null)
    val debriefSummary: StateFlow<CallDebriefSummary?> = _debriefSummary.asStateFlow()

    private val _placementResult = MutableStateFlow<PlacementResult?>(null)
    val placementResult: StateFlow<PlacementResult?> = _placementResult.asStateFlow()

    private val _framesGated = MutableStateFlow(0L)

    private val _metrics = MutableStateFlow(AudioMetrics())
    val metrics: StateFlow<AudioMetrics> = _metrics.asStateFlow()

    private var eventJob: Job? = null
    private var reconnectJob: Job? = null
    private var activeConfig: VoiceSessionConfig? = null
    private var activePlan: PlannedSession? = null
    private var isPlacementMode: Boolean = false
    private var placementKickoff: String = ""
    private var activeLanguage: TargetLanguage = TargetLanguage.fromCode(preferences.getLanguageCode())
    private var activeBridge: BridgeLanguage = BridgeLanguage.fromCode(preferences.getBridgeLanguageCode())
    private var activeLevel: ProficiencyLevel = ProficiencyLevel.fromId(preferences.getLevelId())
    private var sessionStartedAtMs: Long = 0L
    private var resumptionHandle: String? = null
    private var isResuming = false
    private var reconnectAttempts = 0

    // Speech floor & onset latency telemetry
    private var lastTutorTurnCompleteAtMs: Long = 0L
    private var currentUserSpeechStartMs: Long = 0L
    private var currentTutorSpeechStartMs: Long = 0L
    private var pendingUserTurnOnsetMs: Int = 0
    private val currentUserTurnBuffer = StringBuilder()
    private val currentTutorTurnBuffer = StringBuilder()
    private var currentUserTranscriptEntryId: Long? = null
    private var lastCompletedTutorTranscript: String = ""

    init {
        scope.launch {
            val baseMetrics = combine(
                audioCapture.inputLevel,
                transport.framesSent,
                _framesGated,
                transport.framesDropped,
                audioPlayback.queuedChunks,
            ) { level, sent, gated, dropped, queued ->
                AudioMetrics(
                    inputLevel = if (mutedFlag.get() || focusPausedFlag.get()) 0f else level,
                    framesSent = sent,
                    framesGated = gated,
                    framesDropped = dropped,
                    playbackQueuedChunks = queued,
                )
            }
            combine(baseMetrics, audioCapture.isAecActive) { base, aec ->
                base.copy(aecActive = aec)
            }.collect { _metrics.value = it }
        }
    }

    fun startSession(
        language: TargetLanguage,
        level: ProficiencyLevel,
        episode: EpisodeDefinition? = null,
    ) {
        if (_callState.value is CallState.Connecting || _callState.value is CallState.Active) {
            return
        }

        val apiKey = preferences.getApiKey().trim()
        if (apiKey.isEmpty()) {
            _callState.value = CallState.Error("Add your Gemini API key in Settings first.")
            return
        }

        val mySessionToken = beginCommonSessionSetup(language, level, placement = false)

        eventJob = scope.launch {
            val allSkills = runLogged("load skill items") { repository.getSkillItems(language) }.orEmpty()
            val sessionCount = runLogged("load session count") { repository.getSessionCount(language) } ?: 0
            val structuredMemory = runLogged("load learner memory") { repository.getLearnerMemory(language) }
            val memoryBlock = structuredMemory?.takeIf { it.isNotEmpty() }?.formatForPrompt()
                ?: runLogged("load latest summary") { repository.getLatestSummary(language) }

            if (sessionTokenGen.get() != mySessionToken) return@launch

            val plan = director.planSession(
                language = language,
                bridgeLanguage = activeBridge,
                level = level,
                allItems = allSkills,
                completedSessionCount = sessionCount,
                fallbackMemoryBlock = memoryBlock,
                nowMs = sessionStartedAtMs,
                episode = episode,
            )
            activePlan = plan
            silenceGate.setHangoverDurationMs(plan.taperingStage.vadSilenceDurationMs)
            _directorHud.value = director.currentHud()

            val config = VoiceSessionConfig(
                apiKey = apiKey,
                modelId = preferences.getModelId(),
                language = language,
                bridgeLanguage = activeBridge,
                level = level,
                systemInstruction = plan.systemInstruction,
                voiceName = preferences.getVoiceName(),
                vadSilenceDurationMs = plan.taperingStage.vadSilenceDurationMs,
            )
            activeConfig = config

            launch {
                transport.events.collect { event ->
                    if (sessionTokenGen.get() == mySessionToken) {
                        handleTransportEvent(mySessionToken, event)
                    }
                }
            }

            transport.connect(config)
        }
    }

    fun startPlacementSession(language: TargetLanguage) {
        if (_callState.value is CallState.Connecting || _callState.value is CallState.Active) {
            return
        }

        val apiKey = preferences.getApiKey().trim()
        if (apiKey.isEmpty()) {
            _callState.value = CallState.Error("Add your Gemini API key in Settings first.")
            return
        }

        val mySessionToken = beginCommonSessionSetup(language, ProficiencyLevel.ZERO, placement = true)
        silenceGate.setHangoverDurationMs(1_200)
        placementKickoff = PlacementDirector.buildOpeningKickoff(language, activeBridge)
        _directorHud.value = DirectorHudSnapshot(
            themeTitle = "60s Voice Placement",
            isPlacementSession = true,
        )

        eventJob = scope.launch {
            if (sessionTokenGen.get() != mySessionToken) return@launch
            val config = VoiceSessionConfig(
                apiKey = apiKey,
                modelId = preferences.getModelId(),
                language = language,
                bridgeLanguage = activeBridge,
                level = ProficiencyLevel.ZERO,
                systemInstruction = PlacementDirector.buildPlacementSystemInstruction(language, activeBridge),
                voiceName = preferences.getVoiceName(),
                vadSilenceDurationMs = 1_200,
            )
            activeConfig = config

            launch {
                transport.events.collect { event ->
                    if (sessionTokenGen.get() == mySessionToken) {
                        handleTransportEvent(mySessionToken, event)
                    }
                }
            }

            transport.connect(config)
        }
    }

    private fun beginCommonSessionSetup(
        language: TargetLanguage,
        level: ProficiencyLevel,
        placement: Boolean,
    ): Long {
        val mySessionToken = sessionTokenGen.incrementAndGet()
        isPlacementMode = placement
        activePlan = null
        activeLanguage = language
        activeBridge = BridgeLanguage.fromCode(preferences.getBridgeLanguageCode())
        activeLevel = level
        sessionStartedAtMs = clockMs()
        resumptionHandle = null
        isResuming = false
        reconnectAttempts = 0
        lastTutorTurnCompleteAtMs = 0L
        currentUserSpeechStartMs = 0L
        currentTutorSpeechStartMs = 0L
        pendingUserTurnOnsetMs = 0
        currentUserTurnBuffer.clear()
        currentTutorTurnBuffer.clear()
        currentUserTranscriptEntryId = null
        lastCompletedTutorTranscript = ""
        mutedFlag.set(false)
        focusPausedFlag.set(false)
        transportReady.set(false)
        userSpeakingFlag.set(false)
        silenceGate.reset()
        turnAudioBuffer.clear()
        turnRecordingRingBuffer.clear()
        _framesGated.value = 0L
        _isMuted.value = false
        _whisperHint.value = null
        _debriefSummary.value = null
        _placementResult.value = null
        _transcript.value = emptyList()
        _callState.value = CallState.Connecting

        // Pre-warm audio HAL and foreground service concurrently with WebSocket handshake.
        scope.launch(audioLifecycleDispatcher) {
            if (sessionTokenGen.get() != mySessionToken) return@launch
            try {
                callService.start(language.displayName)
                audioRouting.acquire(
                    useSpeakerphone = _isSpeakerphone.value,
                    onFocusPaused = { handleAudioFocusPaused(mySessionToken) },
                    onFocusResumed = { handleAudioFocusResumed(mySessionToken) },
                )
                audioPlayback.start()
                audioCapture.start { buffer, length ->
                    onAudioFrameCaptured(buffer, length)
                }
            } catch (e: Exception) {
                if (sessionTokenGen.get() == mySessionToken) {
                    sessionTokenGen.incrementAndGet()
                    teardownHardwareSync()
                    _callState.value = CallState.Error("Audio startup failed: ${e.message ?: "unknown error"}")
                }
            }
        }

        eventJob?.cancel()
        reconnectJob?.cancel()
        return mySessionToken
    }

    fun endSession() {
        val hadActiveSession = _callState.value is CallState.Active || _callState.value is CallState.Connecting
        sessionTokenGen.incrementAndGet()
        transportReady.set(false)
        focusPausedFlag.set(false)
        userSpeakingFlag.set(false)
        turnAudioBuffer.clear()
        currentUserTranscriptEntryId = null
        resumptionHandle = null
        isResuming = false
        reconnectAttempts = 0

        val wasPlacement = isPlacementMode
        val finishedPlan = activePlan
        val capturedReplayItems = turnRecordingRingBuffer.selectReplayFixItems()
        turnRecordingRingBuffer.clear()
        isPlacementMode = false
        val entriesToPersist = finalizeAllEntries(_transcript.value)
        val startedAt = sessionStartedAtMs
        val endedAt = clockMs()
        val lang = activeLanguage
        val bridge = activeBridge
        val lvl = activeLevel
        val apiKey = preferences.getApiKey().trim()

        eventJob?.cancel()
        eventJob = null
        reconnectJob?.cancel()
        reconnectJob = null

        // Flip UI state immediately so End Call never blocks Compose frames.
        _whisperHint.value = null
        _transcript.value = entriesToPersist
        _callState.value = CallState.Idle

        scope.launch(audioLifecycleDispatcher) {
            teardownHardwareSync()
        }

        // Skip saving/analyzing accidental calls where the learner never spoke a single turn.
        if (hadActiveSession && entriesToPersist.any { it.speaker == Speaker.USER }) {
            if (wasPlacement) {
                scope.launch {
                    val eval = runLogged("evaluate placement") {
                        placementEvaluator?.evaluatePlacement(
                            apiKey = apiKey,
                            language = lang,
                            bridgeLanguage = bridge,
                            entries = entriesToPersist,
                        )
                    } ?: PlacementResult(
                        language = lang,
                        recommendedLevel = ProficiencyLevel.BEGINNER,
                        promotedSkillCount = 0,
                        summary = "Placed at Beginner based on your placement call.",
                    )
                    preferences.setLevelId(eval.recommendedLevel.id)
                    val allSkills = runLogged("load skills for placement") { repository.getSkillItems(lang) }.orEmpty()
                    val promoted = PlacementDirector.promoteSkillsForLevel(allSkills, eval.recommendedLevel, endedAt)
                    if (promoted.isNotEmpty()) {
                        runLogged("promote placement skills") { repository.upsertSkillItems(promoted) }
                    }
                    _placementResult.value = eval.copy(promotedSkillCount = promoted.size)
                }
                return
            }

            scope.launch {
                val summary = buildSessionMemorySummary(entriesToPersist)
                val savedSessionId = runLogged("save session") {
                    repository.saveSession(
                        SessionRecord(
                            id = 0L,
                            languageCode = lang.code,
                            levelId = lvl.id,
                            startedAtMs = startedAt,
                            endedAtMs = endedAt,
                            summary = summary,
                            entries = entriesToPersist,
                        ),
                    )
                } ?: return@launch

                // Persist FSRS-5 skill graph updates, episode completion, practice day, and call scorecard.
                val directorReport = director.finishSession(savedSessionId, endedAt)
                _lastScorecard.value = directorReport.scorecard
                runLogged("upsert skill items") { repository.upsertSkillItems(directorReport.updatedSkillItems) }
                runLogged("save session scorecard") { repository.saveSessionScorecard(directorReport.scorecard) }
                finishedPlan?.episodeId?.let { epId ->
                    runLogged("record episode completed") { repository.recordEpisodeCompleted(epId, lang, endedAt) }
                }
                val spokenSecs = ((endedAt - startedAt) / 1_000L).toInt().coerceAtLeast(1)
                val dateIso = Instant.ofEpochMilli(endedAt)
                    .atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ISO_LOCAL_DATE)
                runLogged("record practice day") {
                    repository.recordPracticeDay(
                        dateIso = dateIso,
                        language = lang,
                        coldRecalls = directorReport.coldRecallsPassed,
                        repairedErrors = directorReport.repairedErrors,
                        spokenSeconds = spokenSecs,
                    )
                }

                _debriefSummary.value = CallDebriefSummary(
                    sessionId = savedSessionId,
                    language = lang,
                    episodeId = finishedPlan?.episodeId,
                    episodeTitle = finishedPlan?.themeTitle ?: "${lang.displayName} Session",
                    durationSeconds = spokenSecs,
                    scorecard = directorReport.scorecard,
                    skillUpdates = directorReport.skillUpdates,
                    crossSessionColdWins = directorReport.crossSessionColdWins,
                    completedSessionCount = finishedPlan?.completedSessionCount ?: 0,
                    replayFixItems = capturedReplayItems,
                )

                // Run cheap async post-call analysis for annotated notes and memory enrichment.
                val previousMemory = runLogged("load previous memory") { repository.getLearnerMemory(lang) }
                val analysis = runLogged("post-session analysis") {
                    postSessionAnalyzer.analyze(
                        apiKey = apiKey,
                        language = lang,
                        bridgeLanguage = bridge,
                        previousMemory = previousMemory,
                        entries = entriesToPersist,
                    )
                }

                if (analysis != null) {
                    runLogged("save learner memory") { repository.saveLearnerMemory(analysis.updatedMemory) }
                    if (analysis.annotatedNotes.isNotBlank()) {
                        runLogged("update session annotated summary") {
                            repository.updateSessionAnnotatedSummary(savedSessionId, analysis.annotatedNotes)
                        }
                        val currentDebrief = _debriefSummary.value
                        if (currentDebrief != null && currentDebrief.sessionId == savedSessionId) {
                            _debriefSummary.value = currentDebrief.copy(annotatedNotes = analysis.annotatedNotes)
                        }
                    }
                }
            }
        }
    }

    fun toggleMute() {
        val next = !mutedFlag.get()
        mutedFlag.set(next)
        _isMuted.value = next
        if (next && transportReady.get()) {
            silenceGate.reset()
            turnAudioBuffer.clear()
            transport.sendAudioStreamEnd()
        }
        if (_callState.value is CallState.Active) {
            _callState.value = CallState.Active(if (next) TurnPhase.MUTED else TurnPhase.LISTENING)
        }
    }

    fun toggleSpeakerphone() {
        val next = !_isSpeakerphone.value
        _isSpeakerphone.value = next
        preferences.setSpeakerphoneEnabled(next)
        if (_callState.value is CallState.Active) {
            scope.launch(audioLifecycleDispatcher) {
                audioRouting.setSpeakerphone(next)
            }
        }
    }

    fun setSilenceGateEnabled(enabled: Boolean) {
        silenceGateEnabledFlag.set(enabled)
        _isSilenceGateEnabled.value = enabled
        preferences.setSilenceGateEnabled(enabled)
        if (!enabled) {
            silenceGate.reset()
        }
    }

    fun sendQuickAction(action: QuickAction) {
        if (_callState.value !is CallState.Active) return
        audioPlayback.flush()
        appendSystemNote(action.label)
        transport.sendUserText(action.promptText(activeBridge))
    }

    fun onTranscriptPeeked() {
        if (_callState.value is CallState.Active && !isPlacementMode) {
            director.markHintPeeked()
        }
    }

    /** Reveals a local 2-step Whisper Hint (1st tap = first syllable, 2nd tap = full Pinyin) without interrupting audio. */
    fun requestWhisperHint() {
        if (_callState.value !is CallState.Active || isPlacementMode) return
        val current = _whisperHint.value
        val activePhrase = _directorHud.value.activeTargetPhrase
        val nextStepInput = if (current != null && activePhrase.isNotEmpty() && current.cueHanzi.isNotEmpty() && activePhrase.startsWith(current.cueHanzi)) {
            if (current.step >= 2) {
                _whisperHint.value = null
                return
            } else {
                1
            }
        } else {
            0
        }
        _whisperHint.value = director.requestWhisperHint(nextStepInput)
    }

    fun dismissDebrief() {
        _debriefSummary.value = null
    }

    fun dismissPlacementResult() {
        _placementResult.value = null
    }

    fun dismissError() {
        if (_callState.value is CallState.Error) {
            _callState.value = CallState.Idle
        }
    }

    private fun handleAudioFocusPaused(sessionToken: Long) {
        if (sessionTokenGen.get() != sessionToken) return
        focusPausedFlag.set(true)
        audioPlayback.flush()
        if (transportReady.get()) {
            silenceGate.reset()
            turnAudioBuffer.clear()
            transport.sendAudioStreamEnd()
        }
        appendSystemNote("Paused (audio focus)")
        if (_callState.value is CallState.Active) {
            _callState.value = CallState.Active(TurnPhase.MUTED)
        }
    }

    private fun handleAudioFocusResumed(sessionToken: Long) {
        if (sessionTokenGen.get() != sessionToken) return
        focusPausedFlag.set(false)
        if (_callState.value is CallState.Active) {
            _callState.value = CallState.Active(if (mutedFlag.get()) TurnPhase.MUTED else TurnPhase.LISTENING)
        }
    }

    private fun onAudioFrameCaptured(buffer: ByteArray, length: Int) {
        if (!transportReady.get() || mutedFlag.get() || focusPausedFlag.get()) return
        if (silenceGateEnabledFlag.get()) {
            val rms = PcmSignalProcessor.computeNormalizedRms(buffer, length)
            silenceGate.processFrame(
                frame = buffer,
                length = length,
                rms = rms,
                emit = { frame, size ->
                    turnAudioBuffer.append(frame, size)
                    transport.sendAudio(frame, size)
                },
                onStreamEnded = { transport.sendAudioStreamEnd() },
            )
            _framesGated.value = silenceGate.gatedFrameCount
        } else {
            if (userSpeakingFlag.get()) {
                turnAudioBuffer.append(buffer, length)
            }
            transport.sendAudio(buffer, length)
        }
    }

    private fun handleTransportEvent(sessionToken: Long, event: TransportEvent) {
        val now = clockMs()
        when (event) {
            TransportEvent.Connected -> Unit

            TransportEvent.SetupComplete -> {
                transportReady.set(true)
                reconnectAttempts = 0
                val wasResuming = isResuming
                isResuming = false
                _callState.value = CallState.Active(
                    if (mutedFlag.get() || focusPausedFlag.get()) TurnPhase.MUTED else TurnPhase.LISTENING,
                )
                if (!wasResuming) {
                    val kickoff = if (isPlacementMode) {
                        placementKickoff
                    } else {
                        activePlan?.openingKickoff
                            ?: activeLevel.openingKickoff(activeLanguage, activeBridge, hasPreviousMemory = false)
                    }
                    transport.sendUserText(kickoff)
                } else {
                    appendSystemNote("Reconnected")
                }
            }

            is TransportEvent.SessionResumptionUpdated -> {
                if (event.resumable && event.handle.isNotBlank()) {
                    resumptionHandle = event.handle
                }
            }

            is TransportEvent.GoAway -> {
                attemptSessionResumption(sessionToken, "Rotating connection...")
            }

            is TransportEvent.VoiceActivity -> {
                userSpeakingFlag.set(event.speaking)
                if (event.speaking) {
                    currentUserSpeechStartMs = now
                    if (lastTutorTurnCompleteAtMs > 0L) {
                        pendingUserTurnOnsetMs = (now - lastTutorTurnCompleteAtMs).toInt().coerceIn(0, 30_000)
                    }
                    if (_callState.value is CallState.Active && !mutedFlag.get() && !focusPausedFlag.get()) {
                        _callState.value = CallState.Active(TurnPhase.USER_SPEAKING)
                    }
                } else {
                    if (currentUserSpeechStartMs > 0L) {
                        director.recordSpeechDuration(isUser = true, durationMs = now - currentUserSpeechStartMs)
                        currentUserSpeechStartMs = 0L
                    }
                    evaluatePendingUserTurn(sessionToken, now)
                    if (_callState.value is CallState.Active && (_callState.value as CallState.Active).phase == TurnPhase.USER_SPEAKING) {
                        _callState.value = CallState.Active(TurnPhase.LISTENING)
                    }
                }
            }

            is TransportEvent.AudioChunk -> {
                if (currentTutorSpeechStartMs == 0L) {
                    currentTutorSpeechStartMs = now
                }
                audioPlayback.enqueue(event.pcm24kBytes)
                if (_callState.value is CallState.Active) {
                    _callState.value = CallState.Active(
                        if (mutedFlag.get() || focusPausedFlag.get()) TurnPhase.MUTED else TurnPhase.RESPONDING,
                    )
                }
            }

            is TransportEvent.InputTranscriptDelta -> {
                appendTranscriptDelta(Speaker.USER, event.text)
                if (currentUserTurnBuffer.isNotEmpty()) {
                    val merged = mergeTranscriptText(currentUserTurnBuffer.toString(), event.text)
                    currentUserTurnBuffer.clear()
                    currentUserTurnBuffer.append(merged)
                } else {
                    currentUserTurnBuffer.append(event.text.trimStart())
                }
            }

            is TransportEvent.OutputTranscriptDelta -> {
                // If user transcript arrived without an explicit VoiceActivity(false), flush Director now.
                if (currentUserTurnBuffer.isNotEmpty()) {
                    evaluatePendingUserTurn(sessionToken, now)
                }
                if (currentTutorTurnBuffer.isNotEmpty()) {
                    val merged = mergeTranscriptText(currentTutorTurnBuffer.toString(), event.text)
                    currentTutorTurnBuffer.clear()
                    currentTutorTurnBuffer.append(merged)
                } else {
                    currentTutorTurnBuffer.append(event.text.trimStart())
                }
                appendTranscriptDelta(Speaker.TUTOR, event.text)
            }

            TransportEvent.Interrupted -> {
                if (currentTutorTurnBuffer.isNotEmpty()) {
                    lastCompletedTutorTranscript = currentTutorTurnBuffer.toString().trim()
                    currentTutorTurnBuffer.clear()
                }
                if (currentTutorSpeechStartMs > 0L) {
                    director.recordSpeechDuration(isUser = false, durationMs = now - currentTutorSpeechStartMs)
                    currentTutorSpeechStartMs = 0L
                }
                audioPlayback.flush()
                appendSystemNote("Interrupted")
                if (_callState.value is CallState.Active) {
                    _callState.value = CallState.Active(
                        if (mutedFlag.get() || focusPausedFlag.get()) TurnPhase.MUTED else TurnPhase.LISTENING,
                    )
                }
            }

            TransportEvent.TurnComplete -> {
                if (currentTutorTurnBuffer.isNotEmpty()) {
                    lastCompletedTutorTranscript = currentTutorTurnBuffer.toString().trim()
                    currentTutorTurnBuffer.clear()
                }
                if (!userSpeakingFlag.get() && currentUserTurnBuffer.isEmpty()) {
                    turnAudioBuffer.clear()
                }
                if (currentTutorSpeechStartMs > 0L) {
                    director.recordSpeechDuration(isUser = false, durationMs = now - currentTutorSpeechStartMs)
                    currentTutorSpeechStartMs = 0L
                }
                lastTutorTurnCompleteAtMs = now
                audioPlayback.markTurnComplete()
                _transcript.value = finalizeAllEntries(_transcript.value)
                if (!isPlacementMode && transportReady.get()) {
                    val prevPhrase = _directorHud.value.activeTargetPhrase
                    val steering = director.onTutorTurnComplete(
                        tutorTranscript = lastCompletedTutorTranscript,
                        nowMs = now,
                    )
                    _directorHud.value = steering.hud
                    if (steering.hud.activeTargetPhrase != prevPhrase) {
                        _whisperHint.value = null
                    }
                    steering.silentDirective?.let { directive ->
                        transport.sendSilentDirectorDirective(directive)
                    }
                }
                if (_callState.value is CallState.Active) {
                    _callState.value = CallState.Active(
                        if (mutedFlag.get() || focusPausedFlag.get()) TurnPhase.MUTED else TurnPhase.LISTENING,
                    )
                }
            }

            is TransportEvent.Closed -> {
                if (_callState.value is CallState.Active || _callState.value is CallState.Connecting) {
                    if (!attemptSessionResumption(sessionToken, "Reconnecting...")) {
                        failSession("Session closed (${event.reason.ifBlank { "code ${event.code}" }})")
                    }
                }
            }

            is TransportEvent.Failure -> {
                if (_callState.value is CallState.Active && attemptSessionResumption(sessionToken, "Reconnecting...")) {
                    return
                }
                failSession(event.message)
            }
        }
    }

    private fun evaluatePendingUserTurn(sessionToken: Long, nowMs: Long) {
        val text = currentUserTurnBuffer.toString().trim()
        if (text.isEmpty()) return
        currentUserTurnBuffer.clear()
        val turnPcm = turnAudioBuffer.snapshotAndClear()
        val entryId = currentUserTranscriptEntryId
        currentUserTranscriptEntryId = null
        if (isPlacementMode) return

        val onset = pendingUserTurnOnsetMs
        pendingUserTurnOnsetMs = 0

        val prevPhrase = _directorHud.value.activeTargetPhrase
        val hasTurnAudio = turnPcm.size >= TurnAudioBuffer.MIN_AUDITABLE_BYTES
        val outcome = director.observeUserTurn(
            userTranscript = text,
            lastTutorTranscript = lastCompletedTutorTranscript,
            onsetMs = onset,
            nowMs = nowMs,
            hasTurnAudio = hasTurnAudio,
            userTranscriptEntryId = entryId,
        )
        _directorHud.value = outcome.hud
        if (outcome.hud.activeTargetPhrase != prevPhrase) {
            _whisperHint.value = null
        }

        val evaluated = outcome.evaluatedItem
        if (hasTurnAudio && evaluated != null && outcome.isContourComparable) {
            turnRecordingRingBuffer.record(
                RecordedTurnClip(
                    itemId = evaluated.id,
                    targetScript = evaluated.targetScript,
                    sandhiPhonetic = evaluated.sandhiPhonetic,
                    gloss = evaluated.glossFor(activeBridge),
                    orthographyNote = evaluated.orthographyNote,
                    userTranscript = text,
                    onsetMs = onset,
                    hadErrorOrRetry = outcome.hadErrorOrRetry,
                    pcm16kBytes = turnPcm,
                    turnEntryId = entryId,
                ),
            )
        }

        val pendingAudit = outcome.needsAsyncAudit ?: return
        val apiKey = preferences.getApiKey().trim()
        val lang = activeLanguage
        val bridge = activeBridge

        scope.launch {
            val verdict = runLogged("tier-2 turn audit") {
                turnAuditor.auditAmbiguousTurn(
                    apiKey = apiKey,
                    language = lang,
                    bridgeLanguage = bridge,
                    expectedPhrase = pendingAudit.expectedPhrase,
                    expectedPhonetic = pendingAudit.expectedPhonetic,
                    learnerTranscript = pendingAudit.learnerTranscript,
                    turnAudioPcm16k = turnPcm.takeIf { hasTurnAudio },
                )
            } ?: return@launch

            if (sessionTokenGen.get() != sessionToken) return@launch
            val postOutcome = director.onAsyncAuditResult(pendingAudit, verdict, clockMs())
            _directorHud.value = postOutcome.hud
            if (postOutcome.hadErrorOrRetry) {
                turnRecordingRingBuffer.markTurnAsError(pendingAudit.transcriptEntryId, pendingAudit.itemId)
            }
            val healed = postOutcome.healedUserTranscript
            val targetEntryId = pendingAudit.transcriptEntryId
            if (!healed.isNullOrBlank() && targetEntryId != null) {
                replaceTranscriptEntryText(targetEntryId, healed)
            }
        }
    }

    private fun attemptSessionResumption(sessionToken: Long, note: String): Boolean {
        val handle = resumptionHandle ?: return false
        val baseConfig = activeConfig ?: return false
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) return false

        reconnectAttempts += 1
        isResuming = true
        transportReady.set(false)
        _callState.value = CallState.Active(TurnPhase.RECONNECTING)
        if (_transcript.value.lastOrNull()?.text != note) {
            appendSystemNote(note)
        }

        val attempt = reconnectAttempts
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val waitMs = reconnectDelayMs(attempt)
            if (waitMs > 0) delay(waitMs)
            if (sessionTokenGen.get() != sessionToken) return@launch
            transport.connect(baseConfig.copy(resumptionHandle = handle))
        }
        return true
    }

    private fun failSession(message: String) {
        sessionTokenGen.incrementAndGet()
        transportReady.set(false)
        eventJob?.cancel()
        eventJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        _callState.value = CallState.Error(message)
        scope.launch(audioLifecycleDispatcher) {
            teardownHardwareSync()
        }
    }

    private fun teardownHardwareSync() {
        audioCapture.stop()
        audioPlayback.stop()
        transport.disconnect()
        audioRouting.release()
        callService.stop()
    }

    private fun appendTranscriptDelta(speaker: Speaker, delta: String) {
        if (delta.isEmpty()) return
        val current = _transcript.value.toMutableList()
        val last = current.lastOrNull()

        if (last != null && last.speaker == speaker && !last.isFinal) {
            current[current.lastIndex] = last.copy(text = mergeTranscriptText(last.text, delta))
            if (speaker == Speaker.USER) currentUserTranscriptEntryId = last.id
        } else {
            if (last != null && !last.isFinal) {
                current[current.lastIndex] = last.copy(isFinal = true)
            }
            val newId = nextEntryId.getAndIncrement()
            if (speaker == Speaker.USER) currentUserTranscriptEntryId = newId
            current.add(
                TranscriptEntry(
                    id = newId,
                    speaker = speaker,
                    text = delta.trimStart(),
                    timestampMs = clockMs(),
                    isFinal = false,
                ),
            )
        }
        _transcript.value = current
    }

    private fun replaceTranscriptEntryText(entryId: Long, healedText: String) {
        val current = _transcript.value
        val idx = current.indexOfFirst { it.id == entryId }
        if (idx < 0) return
        val updated = current.toMutableList()
        updated[idx] = updated[idx].copy(text = healedText)
        _transcript.value = updated
    }

    private fun appendSystemNote(label: String) {
        val current = finalizeAllEntries(_transcript.value).toMutableList()
        current.add(
            TranscriptEntry(
                id = nextEntryId.getAndIncrement(),
                speaker = Speaker.SYSTEM,
                text = label,
                timestampMs = clockMs(),
                isFinal = true,
            ),
        )
        _transcript.value = current
    }

    private inline fun <T> runLogged(operation: String, block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onNonFatalError(operation, e)
            null
        }

    private fun finalizeAllEntries(entries: List<TranscriptEntry>): List<TranscriptEntry> =
        entries.map { if (it.isFinal) it else it.copy(isFinal = true) }

    companion object {
        private const val MAX_RECONNECT_ATTEMPTS = 3

        internal fun mergeTranscriptText(existing: String, delta: String): String {
            if (existing.isEmpty()) return delta
            if (delta.isEmpty()) return existing
            val lastChar = existing.last()
            val firstChar = delta.first()
            val needsSpace = lastChar.isLatinWordChar() && firstChar.isLatinWordChar()
            return if (needsSpace) "$existing $delta" else existing + delta
        }

        internal fun buildSessionMemorySummary(entries: List<TranscriptEntry>): String {
            val recentDialogue = entries
                .filter { it.speaker != Speaker.SYSTEM && it.text.isNotBlank() }
                .takeLast(6)
            if (recentDialogue.isEmpty()) return ""
            return recentDialogue.joinToString("\n") { entry ->
                val role = if (entry.speaker == Speaker.USER) "Learner" else "Tutor"
                "$role: ${entry.text.trim()}"
            }.take(600)
        }

        private fun Char.isLatinWordChar(): Boolean =
            this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
    }
}
