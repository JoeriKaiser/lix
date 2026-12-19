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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
import java.util.function.LongSupplier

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
    private val monotonicNanos: () -> Long = System::nanoTime,
    private val onTelemetry: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val controlLock = Any()
    private var nextEntryId = 1L
    private val sessionTokenGen = AtomicLong(0L)

    private val mutedFlag = AtomicBoolean(false)
    private val focusPausedFlag = AtomicBoolean(false)
    private val transportReady = AtomicBoolean(false)
    private val silenceGateEnabledFlag = AtomicBoolean(preferences.isSilenceGateEnabled())
    private val silenceGate = AdaptiveSilenceGate(nanoTime = LongSupplier { monotonicNanos() })
    private val userSpeakingFlag = AtomicBoolean(false)
    private val turnAudioBuffer = TurnAudioBuffer()
    private val turnRecordingRingBuffer = TurnRecordingRingBuffer()
    private val emitCapturedFrame: (ByteArray, Int) -> Unit = { frame, length ->
        turnAudioBuffer.append(frame, length)
        transport.sendAudio(frame, length)
    }
    private val endCapturedStream: () -> Unit = transport::sendAudioStreamEnd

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
    private var teardownJob: Job? = null
    private var persistJob: Job? = null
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

    private var timing: CallTiming? = null
    private var connectedThisCall = false
    private var tutorInProgress = false
    private var tutorCompletionPending = false
    private var tutorInterrupted = false
    private var interruptedTutorTranscript = ""
    private var tutorOutputWasInaudible = false
    private var tutorTranscriptEntryId: Long? = null
    private var lastTutorDelta: String? = null
    private var nextTutorContext = TutorContext()
    private var learnerTurn: LearnerTurn? = null
    private val deferredHintItems = linkedSetOf<String>()

    private data class TutorContext(val text: String = "", val complete: Boolean = false)

    private class LearnerTurn(
        var context: TutorContext,
        var overlapsPriorTutor: Boolean,
    ) {
        var entryId: Long? = null
        var lastDelta: String? = null
        var vadEnded = false
    }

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
    ): Unit = synchronized(controlLock) {
        if (_callState.value is CallState.Connecting || _callState.value is CallState.Active) {
            return@synchronized
        }

        val apiKey = preferences.getApiKey().trim()
        if (apiKey.isEmpty()) {
            _callState.value = CallState.Error("Add your Gemini API key in Settings first.")
            return@synchronized
        }

        val mySessionToken = beginCommonSessionSetup(language, level, placement = false)
        val previousTeardown = teardownJob

        eventJob = scope.launch {
            val allSkills = runLogged("load skill items") { repository.getSkillItems(language) }.orEmpty()
            val sessionCount = runLogged("load session count") { repository.getSessionCount(language) } ?: 0
            val structuredMemory = runLogged("load learner memory") { repository.getLearnerMemory(language) }
            val memoryBlock = structuredMemory?.takeIf { it.isNotEmpty() }?.formatForPrompt()
                ?: runLogged("load latest summary") { repository.getLatestSummary(language) }

            // Join only hardware teardown here, not persistJob: Call #2 must start cleanly while Call #1's save is still suspended (VoiceSessionControllerTest).
            previousTeardown?.join()
            synchronized(controlLock) {
                if (sessionTokenGen.get() != mySessionToken) return@synchronized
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
                listenAndConnect(
                    mySessionToken,
                    VoiceSessionConfig(
                        apiKey = apiKey,
                        modelId = preferences.getModelId(),
                        language = language,
                        bridgeLanguage = activeBridge,
                        level = level,
                        systemInstruction = plan.systemInstruction,
                        voiceName = preferences.getVoiceName(),
                        vadSilenceDurationMs = plan.taperingStage.vadSilenceDurationMs,
                    ),
                )
            }
        }
    }

    fun startPlacementSession(language: TargetLanguage): Unit = synchronized(controlLock) {
        if (_callState.value is CallState.Connecting || _callState.value is CallState.Active) {
            return@synchronized
        }

        val apiKey = preferences.getApiKey().trim()
        if (apiKey.isEmpty()) {
            _callState.value = CallState.Error("Add your Gemini API key in Settings first.")
            return@synchronized
        }

        val mySessionToken = beginCommonSessionSetup(language, ProficiencyLevel.ZERO, placement = true)
        silenceGate.setHangoverDurationMs(1_200)
        placementKickoff = PlacementDirector.buildOpeningKickoff(language, activeBridge)
        _directorHud.value = DirectorHudSnapshot(
            themeTitle = "60s Voice Placement",
            isPlacementSession = true,
        )

        val previousTeardown = teardownJob
        eventJob = scope.launch {
            // Join only hardware teardown here, not persistJob: Call #2 must start cleanly while Call #1's save is still suspended (VoiceSessionControllerTest).
            previousTeardown?.join()
            synchronized(controlLock) {
                if (sessionTokenGen.get() != mySessionToken) return@synchronized
                listenAndConnect(
                    mySessionToken,
                    VoiceSessionConfig(
                        apiKey = apiKey,
                        modelId = preferences.getModelId(),
                        language = language,
                        bridgeLanguage = activeBridge,
                        level = ProficiencyLevel.ZERO,
                        systemInstruction = PlacementDirector.buildPlacementSystemInstruction(language, activeBridge),
                        voiceName = preferences.getVoiceName(),
                        vadSilenceDurationMs = 1_200,
                    ),
                )
            }
        }
    }

    private fun CoroutineScope.listenAndConnect(sessionToken: Long, config: VoiceSessionConfig) {
        activeConfig = config
        launch(start = CoroutineStart.UNDISPATCHED) {
            transport.events.collect { event ->
                synchronized(controlLock) {
                    if (sessionTokenGen.get() == sessionToken) handleTransportEvent(sessionToken, event)
                }
            }
        }
        connectedThisCall = true
        transport.connect(config)
    }

    private fun beginCommonSessionSetup(
        language: TargetLanguage,
        level: ProficiencyLevel,
        placement: Boolean,
    ): Long {
        val mySessionToken = sessionTokenGen.incrementAndGet()
        isPlacementMode = placement
        activePlan = null
        activeConfig = null
        activeLanguage = language
        activeBridge = BridgeLanguage.fromCode(preferences.getBridgeLanguageCode())
        activeLevel = level
        sessionStartedAtMs = clockMs()
        resumptionHandle = null
        isResuming = false
        reconnectAttempts = 0
        learnerTurn = null
        deferredHintItems.clear()
        tutorInProgress = false
        tutorCompletionPending = false
        tutorInterrupted = false
        interruptedTutorTranscript = ""
        tutorOutputWasInaudible = false
        tutorTranscriptEntryId = null
        lastTutorDelta = null
        nextTutorContext = TutorContext()
        connectedThisCall = false
        mutedFlag.set(false)
        focusPausedFlag.set(false)
        transportReady.set(false)
        userSpeakingFlag.set(false)
        silenceGate.resetForSession()
        turnAudioBuffer.clear()
        turnRecordingRingBuffer.clear()
        timing = CallTiming(
            token = mySessionToken,
            startedAtMs = sessionStartedAtMs,
            monotonicNanos = monotonicNanos,
            gate = silenceGate,
            playback = audioPlayback,
            gateEnabled = silenceGateEnabledFlag.get(),
            telemetry = onTelemetry,
            recordDuration = { user, duration ->
                if (activePlan != null) director.recordSpeechDuration(user, duration)
            },
        )
        onTelemetry("start call=$mySessionToken")
        _framesGated.value = 0L
        _isMuted.value = false
        _whisperHint.value = null
        _directorHud.value = DirectorHudSnapshot()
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
                    if (sessionTokenGen.get() == mySessionToken) onAudioFrameCaptured(buffer, length)
                }
            } catch (e: Exception) {
                synchronized(controlLock) {
                    if (sessionTokenGen.get() == mySessionToken) {
                        failSession("Audio startup failed: ${e.message ?: "unknown error"}")
                    }
                }
            }
        }

        eventJob?.cancel()
        reconnectJob?.cancel()
        return mySessionToken
    }

    fun endSession(): Unit = synchronized(controlLock) {
        val finishedTiming = timing
        if (finishedTiming == null) {
            if (_callState.value is CallState.Error) _callState.value = CallState.Idle
            return@synchronized
        }
        val endedGeneration = sessionTokenGen.incrementAndGet()
        transportReady.set(false)
        val finishedPlan = activePlan
        val wasPlacement = isPlacementMode
        if (learnerTurn?.entryId != null) {
            evaluatePendingUserTurn(finishedTiming, allowAudit = false)
        }
        finishedTiming.closeIntervals(hasUnfinalizedText = learnerTurn?.entryId != null)
        finishedTiming.freezeLocalCapture()
        val entriesToPersist = finalizeAllEntries(_transcript.value)
        val hasLearnerTurn = entriesToPersist.any { it.speaker == Speaker.USER && it.text.isNotBlank() }
        val startedAt = sessionStartedAtMs
        val endedAt = finishedTiming.nowMs()
        val durationSeconds = ((endedAt - startedAt) / 1_000L).toInt()
        val frozenReport = if (finishedPlan != null && hasLearnerTurn) director.finishSession(0L, endedAt) else null
        if (frozenReport != null) {
            _directorHud.value = director.currentHud()
        }
        finishCallTelemetry(finishedTiming)
        focusPausedFlag.set(false)
        userSpeakingFlag.set(false)
        turnAudioBuffer.clear()
        learnerTurn = null
        resumptionHandle = null
        isResuming = false
        reconnectAttempts = 0
        activePlan = null
        isPlacementMode = false

        val capturedReplayItems = turnRecordingRingBuffer.selectReplayFixItems()
        turnRecordingRingBuffer.clear()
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

        val finalPlayback = scope.async(audioLifecycleDispatcher) {
            teardownHardwareSync()
            audioPlayback.timingSnapshot()
        }
        teardownJob = finalPlayback

        // Skip saving and analyzing accidental calls where the learner never spoke.
        if (hasLearnerTurn && wasPlacement) {
            scope.launch {
                val eval = runLogged("evaluate placement") {
                    placementEvaluator?.evaluatePlacement(
                        apiKey = apiKey,
                        language = lang,
                        bridgeLanguage = bridge,
                        entries = entriesToPersist,
                    )
                }
                if (eval == null) {
                    synchronized(controlLock) {
                        if (sessionTokenGen.get() == endedGeneration &&
                            preferences.getLanguageCode() == lang.code &&
                            _callState.value is CallState.Idle
                        ) {
                            _callState.value = CallState.Error(
                                "Could not evaluate your placement check. Your level was not changed.",
                            )
                        }
                    }
                    return@launch
                }
                val allSkills = runLogged("load skills for placement") { repository.getSkillItems(lang) }.orEmpty()
                val promoted = PlacementDirector.promoteSkillsForLevel(allSkills, eval.recommendedLevel, endedAt)
                if (promoted.isNotEmpty()) {
                    runLogged("promote placement skills") { repository.upsertSkillItems(promoted) }
                }
                synchronized(controlLock) {
                    if (sessionTokenGen.get() == endedGeneration && preferences.getLanguageCode() == lang.code) {
                        preferences.setLevelId(eval.recommendedLevel.id)
                        _placementResult.value = eval.copy(promotedSkillCount = promoted.size)
                    }
                }
            }
        }

        if (frozenReport == null || finishedPlan == null) {
            scope.launch { finishedTiming.finish(finalPlayback.await()) }
            return@synchronized
        }

        val previousSave = persistJob
        persistJob = scope.launch {
            val speech = finishedTiming.finish(finalPlayback.await())
            previousSave?.join()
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

            onTelemetry("saved call=${finishedTiming.token} session=$savedSessionId")
            val scorecard = frozenReport.scorecard.copy(sessionId = savedSessionId, userFloorShare = speech.userFloorShare)
            runLogged("upsert skill items") { repository.upsertSkillItems(frozenReport.updatedSkillItems) }
            runLogged("save session scorecard") { repository.saveSessionScorecard(scorecard) }
            val episodeId = finishedPlan.episodeId
            if (episodeId != null && frozenReport.episodeCompleted) {
                runLogged("record episode completed") { repository.recordEpisodeCompleted(episodeId, lang, endedAt) }
            }
            val spokenSecs = (speech.learnerMs / 1_000L).toInt()
            val dateIso = Instant.ofEpochMilli(endedAt)
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ISO_LOCAL_DATE)
            runLogged("record practice day") {
                repository.recordPracticeDay(
                    dateIso = dateIso,
                    language = lang,
                    coldRecalls = frozenReport.coldRecallsPassed,
                    repairedErrors = frozenReport.repairedErrors,
                    spokenSeconds = spokenSecs,
                )
            }
            synchronized(controlLock) {
                if (sessionTokenGen.get() == endedGeneration) {
                    _lastScorecard.value = scorecard
                    _debriefSummary.value = CallDebriefSummary(
                        sessionId = savedSessionId,
                        language = lang,
                        episodeId = episodeId,
                        episodeTitle = finishedPlan.themeTitle,
                        durationSeconds = durationSeconds,
                        scorecard = scorecard,
                        skillUpdates = frozenReport.skillUpdates,
                        crossSessionColdWins = frozenReport.crossSessionColdWins,
                        completedSessionCount = finishedPlan.completedSessionCount,
                        replayFixItems = capturedReplayItems,
                        notesPending = apiKey.isNotBlank(),
                        episodeCompleted = episodeId?.let { frozenReport.episodeCompleted },
                    )
                }
            }

            // Network enrichment must not block planning the next call.
            scope.launch {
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

                val notes = analysis?.annotatedNotes?.trim().orEmpty()
                if (analysis != null) {
                    runLogged("save learner memory") { repository.saveLearnerMemory(analysis.updatedMemory) }
                    if (notes.isNotBlank()) {
                        runLogged("update session annotated summary") {
                            repository.updateSessionAnnotatedSummary(savedSessionId, notes)
                        }
                    }
                }
                synchronized(controlLock) {
                    val currentDebrief = _debriefSummary.value
                    if (currentDebrief?.sessionId == savedSessionId) {
                        _debriefSummary.value = currentDebrief.copy(
                            annotatedNotes = notes.ifBlank { currentDebrief.annotatedNotes },
                            notesPending = false,
                        )
                    }
                }
            }
        }
    }

    fun toggleMute(): Unit = synchronized(controlLock) {
        val next = !mutedFlag.get()
        mutedFlag.set(next)
        _isMuted.value = next
        if (next && transportReady.get()) {
            timing?.disrupt("muted")
            userSpeakingFlag.set(false)
            invalidateLearnerContext()
            silenceGate.reset()
            turnAudioBuffer.clear()
            transport.sendAudioStreamEnd()
        }
        if (_callState.value is CallState.Active) {
            _callState.value = CallState.Active(if (next) TurnPhase.MUTED else TurnPhase.LISTENING)
        }
    }

    fun toggleSpeakerphone(): Unit = synchronized(controlLock) {
        val next = !_isSpeakerphone.value
        _isSpeakerphone.value = next
        preferences.setSpeakerphoneEnabled(next)
        if (_callState.value is CallState.Active) {
            timing?.disrupt("route_changed")
            val token = sessionTokenGen.get()
            scope.launch(audioLifecycleDispatcher) {
                if (sessionTokenGen.get() == token) audioRouting.setSpeakerphone(next)
            }
        }
    }

    fun setSilenceGateEnabled(enabled: Boolean): Unit = synchronized(controlLock) {
        silenceGateEnabledFlag.set(enabled)
        _isSilenceGateEnabled.value = enabled
        preferences.setSilenceGateEnabled(enabled)
        if (!enabled) {
            timing?.disableGate()
            silenceGate.reset()
        }
    }

    fun sendQuickAction(action: QuickAction): Unit = synchronized(controlLock) {
        if (_callState.value !is CallState.Active || !transportReady.get()) return@synchronized
        timing?.disrupt("quick_action")
        invalidateLearnerContext(if (tutorInProgress) transcriptText(tutorTranscriptEntryId) else null)
        tutorInterrupted = tutorInProgress
        tutorInProgress = false
        tutorTranscriptEntryId = null
        lastTutorDelta = null
        audioPlayback.flush()
        tutorCompletionPending = true
        appendSystemNote(action.label)
        transport.sendUserText(action.promptText(activeBridge))
    }

    fun onTranscriptPeeked(): Unit = synchronized(controlLock) {
        if (_callState.value is CallState.Active && !isPlacementMode) {
            if (learnerTurn?.vadEnded == true) {
                director.previewWhisperHint(0)?.let { deferredHintItems.add(it.itemId) }
            } else {
                director.markHintPeeked()
            }
        }
    }

    /** Reveals a local 2-step Whisper Hint (1st tap = first syllable, 2nd tap = full Pinyin) without interrupting audio. */
    fun requestWhisperHint(): Unit = synchronized(controlLock) {
        if (_callState.value !is CallState.Active || isPlacementMode) return@synchronized
        val current = _whisperHint.value
        val activePhrase = _directorHud.value.activeTargetPhrase
        val nextStepInput = if (current != null && activePhrase.isNotEmpty() && current.cueHanzi.isNotEmpty() && activePhrase.startsWith(current.cueHanzi)) {
            if (current.step >= 2) {
                _whisperHint.value = null
                return@synchronized
            } else {
                1
            }
        } else {
            0
        }
        _whisperHint.value = if (learnerTurn?.vadEnded == true) {
            director.previewWhisperHint(nextStepInput)?.also { deferredHintItems.add(it.itemId) }
        } else {
            director.requestWhisperHint(nextStepInput)
        }
    }

    fun dismissDebrief(): Unit = synchronized(controlLock) {
        _debriefSummary.value = null
    }

    fun dismissPlacementResult(): Unit = synchronized(controlLock) {
        _placementResult.value = null
    }

    fun reportError(message: String): Unit = synchronized(controlLock) {
        if (_callState.value !is CallState.Connecting && _callState.value !is CallState.Active) {
            _callState.value = CallState.Error(message)
        }
    }

    fun dismissError(): Unit = synchronized(controlLock) {
        if (_callState.value is CallState.Error) {
            _callState.value = CallState.Idle
        }
    }

    private fun handleAudioFocusPaused(sessionToken: Long): Unit = synchronized(controlLock) {
        if (sessionTokenGen.get() != sessionToken || focusPausedFlag.getAndSet(true)) return@synchronized
        timing?.disrupt("focus")
        userSpeakingFlag.set(false)
        if (tutorCompletionPending) tutorOutputWasInaudible = true
        invalidateLearnerContext()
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

    private fun handleAudioFocusResumed(sessionToken: Long): Unit = synchronized(controlLock) {
        if (sessionTokenGen.get() != sessionToken) return@synchronized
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
                emit = emitCapturedFrame,
                onStreamEnded = endCapturedStream,
            )
            val gatedCount = silenceGate.gatedFrameCount
            if (gatedCount == 1L || gatedCount % 15L == 0L) {
                _framesGated.value = gatedCount
            }
        } else {
            if (userSpeakingFlag.get()) {
                turnAudioBuffer.append(buffer, length)
            }
            transport.sendAudio(buffer, length)
        }
    }

    private fun handleTransportEvent(sessionToken: Long, event: TransportEvent) {
        val call = timing ?: return
        when (event) {
            TransportEvent.Connected -> Unit

            TransportEvent.SetupComplete -> {
                if (transportReady.getAndSet(true)) return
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
                    tutorCompletionPending = true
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
                if (!transportReady.get()) return
                val wasSpeaking = userSpeakingFlag.getAndSet(event.speaking)
                if (event.speaking) {
                    if (wasSpeaking) return
                    val turn = beginLearnerTurn(call, vad = true)
                    turn.vadEnded = false
                    applyDeferredHints()
                    setActivePhase(TurnPhase.USER_SPEAKING)
                } else {
                    if (!wasSpeaking && learnerTurn?.vadEnded == true) return
                    call.stopUser()
                    // Final ASR suffixes can follow VAD end. Close timing, not the transcript.
                    learnerTurn?.vadEnded = true
                    if ((_callState.value as? CallState.Active)?.phase == TurnPhase.USER_SPEAKING) {
                        setActivePhase(TurnPhase.LISTENING)
                    }
                }
            }

            is TransportEvent.AudioChunk -> {
                if (!transportReady.get() || event.pcm24kBytes.isEmpty()) return
                beginTutorOutput()
                call.startTutorAudio()
                if (focusPausedFlag.get()) {
                    tutorOutputWasInaudible = true
                } else {
                    audioPlayback.enqueue(event.pcm24kBytes)
                }
                setActivePhase(if (userSpeakingFlag.get()) TurnPhase.USER_SPEAKING else TurnPhase.RESPONDING)
            }

            is TransportEvent.InputTranscriptDelta -> {
                if (!transportReady.get() || event.text.isEmpty()) return
                if (learnerTurn?.entryId == null && event.text.isBlank()) return
                call.noteUserTranscript()
                val turn = beginLearnerTurn(call, vad = false)
                if (event.text == turn.lastDelta) return
                turn.lastDelta = event.text
                turn.entryId = appendTranscriptDelta(Speaker.USER, event.text, turn.entryId, call.nowMs())
            }

            is TransportEvent.OutputTranscriptDelta -> {
                if (!transportReady.get() || event.text.isEmpty()) return
                if (tutorTranscriptEntryId == null && event.text.isBlank()) return
                if (learnerTurn?.overlapsPriorTutor == false) evaluatePendingUserTurn(call)
                beginTutorOutput()
                if (focusPausedFlag.get()) tutorOutputWasInaudible = true
                if (event.text == lastTutorDelta) return
                lastTutorDelta = event.text
                tutorTranscriptEntryId = appendTranscriptDelta(
                    Speaker.TUTOR, event.text, tutorTranscriptEntryId, call.nowMs(),
                )
            }

            TransportEvent.Interrupted -> {
                if (!transportReady.get() || tutorInterrupted) return
                val partialText = if (tutorInProgress) transcriptText(tutorTranscriptEntryId) else ""
                invalidateLearnerContext(partialText)
                learnerTurn?.overlapsPriorTutor = false
                tutorInterrupted = true
                interruptedTutorTranscript = partialText
                tutorInProgress = false
                tutorTranscriptEntryId = null
                lastTutorDelta = null
                call.disrupt("interrupted")
                audioPlayback.flush()
                appendSystemNote("Interrupted")
                setActivePhase(if (userSpeakingFlag.get()) TurnPhase.USER_SPEAKING else TurnPhase.LISTENING)
            }

            TransportEvent.TurnComplete -> {
                if (!transportReady.get()) return
                val hasUnfinalizedAnswer = learnerTurn?.entryId != null && !userSpeakingFlag.get()
                if (!tutorCompletionPending && !hasUnfinalizedAnswer) return
                val tutorTranscript = transcriptText(tutorTranscriptEntryId)
                val interrupted = tutorInterrupted
                val interruptedPartial = interruptedTutorTranscript
                val heardTutor = !interrupted && !tutorOutputWasInaudible
                if (!interrupted && hasUnfinalizedAnswer && learnerTurn?.overlapsPriorTutor == false) {
                    evaluatePendingUserTurn(call)
                }
                learnerTurn?.overlapsPriorTutor = false
                tutorCompletionPending = false
                tutorInProgress = false
                tutorInterrupted = false
                interruptedTutorTranscript = ""
                tutorOutputWasInaudible = false
                tutorTranscriptEntryId = null
                lastTutorDelta = null
                if (!interrupted) {
                    nextTutorContext = TutorContext(tutorTranscript, complete = heardTutor && tutorTranscript.isNotBlank())
                    call.completeTutor()
                    audioPlayback.markTurnComplete()
                }
                if (!userSpeakingFlag.get() && learnerTurn == null) turnAudioBuffer.clear()
                _transcript.value = finalizeAllEntries(_transcript.value)
                if (activePlan != null) {
                    val prevPhrase = _directorHud.value.activeTargetPhrase
                    val steering = director.onTutorTurnComplete(
                        tutorTranscript = if (heardTutor) tutorTranscript else "",
                        nowMs = call.nowMs(),
                        canSteer = heardTutor && !userSpeakingFlag.get() && learnerTurn == null &&
                            !mutedFlag.get() && !focusPausedFlag.get(),
                        interruptedTranscript = if (interrupted) interruptedPartial else "",
                    )
                    _directorHud.value = steering.hud
                    if (steering.hud.activeTargetPhrase != prevPhrase) _whisperHint.value = null
                    steering.silentDirective?.let(transport::sendSilentDirectorDirective)
                }
                setActivePhase(if (userSpeakingFlag.get()) TurnPhase.USER_SPEAKING else TurnPhase.LISTENING)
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

    private fun setActivePhase(phase: TurnPhase) {
        if (_callState.value is CallState.Active) {
            _callState.value = CallState.Active(
                if (mutedFlag.get() || focusPausedFlag.get()) TurnPhase.MUTED else phase,
            )
        }
    }

    private fun beginLearnerTurn(call: CallTiming, vad: Boolean): LearnerTurn {
        call.beginAnswer(
            vad = vad,
            tutorInProgress = tutorInProgress,
            gateEnabled = silenceGateEnabledFlag.get(),
            paused = mutedFlag.get() || focusPausedFlag.get(),
            speakerphone = _isSpeakerphone.value,
        )
        learnerTurn?.let { return it }
        val context = if (tutorInProgress) {
            TutorContext(transcriptText(tutorTranscriptEntryId))
        } else {
            nextTutorContext
        }
        nextTutorContext = TutorContext()
        return LearnerTurn(context, overlapsPriorTutor = tutorInProgress).also { learnerTurn = it }
    }

    private fun beginTutorOutput() {
        if (!tutorInProgress) {
            tutorInProgress = true
            tutorCompletionPending = true
            if (tutorInterrupted) tutorOutputWasInaudible = false
            tutorInterrupted = false
            interruptedTutorTranscript = ""
            nextTutorContext = TutorContext()
            if (learnerTurn?.entryId == null && !userSpeakingFlag.get()) discardLearnerTurn()
        }
    }

    private fun invalidateLearnerContext(partialText: String? = null) {
        nextTutorContext = TutorContext(partialText ?: nextTutorContext.text)
        learnerTurn?.let { it.context = TutorContext(partialText ?: it.context.text) }
    }

    private fun discardLearnerTurn() {
        learnerTurn = null
        timing?.discardAnswer()
        applyDeferredHints()
    }

    private fun applyDeferredHints() {
        for (itemId in deferredHintItems) director.markHintPeeked(itemId)
        deferredHintItems.clear()
    }

    private fun evaluatePendingUserTurn(call: CallTiming, allowAudit: Boolean = true) {
        val turn = learnerTurn ?: return
        val entryId = turn.entryId ?: return
        val text = transcriptText(entryId)
        if (text.isEmpty()) return
        learnerTurn = null
        finalizeTranscriptEntry(entryId)
        val answer = call.finishAnswer(entryId, turn.context.complete)
        if (activePlan == null) {
            turnAudioBuffer.clear()
            return
        }
        val turnPcm = turnAudioBuffer.snapshotAndClear()
        val hasTurnAudio = answer.isolatedAudio && turnPcm.size >= TurnAudioBuffer.MIN_AUDITABLE_BYTES
        val prevPhrase = _directorHud.value.activeTargetPhrase
        val outcome = director.observeUserTurn(
            userTranscript = text,
            lastTutorTranscript = turn.context.text,
            onsetMs = answer.onsetMs,
            nowMs = answer.atMs,
            hasTurnAudio = allowAudit && hasTurnAudio,
            userTranscriptEntryId = entryId,
            tutorContextReliable = answer.reliableContext,
        )
        applyDeferredHints()
        _directorHud.value = outcome.hud
        if (outcome.hud.activeTargetPhrase != prevPhrase) {
            _whisperHint.value = null
        }

        val evaluated = outcome.evaluatedItem
        if (evaluated != null && (
                (hasTurnAudio && outcome.isContourComparable) || (turnPcm.isNotEmpty() && outcome.isOmission)
            )
        ) {
            turnRecordingRingBuffer.record(
                RecordedTurnClip(
                    itemId = evaluated.id,
                    targetScript = evaluated.targetScript,
                    sandhiPhonetic = evaluated.sandhiPhonetic,
                    gloss = evaluated.glossFor(activeBridge),
                    orthographyNote = evaluated.orthographyNote,
                    userTranscript = text,
                    onsetMs = answer.onsetMs,
                    hadErrorOrRetry = outcome.hadErrorOrRetry,
                    pcm16kBytes = turnPcm,
                    turnEntryId = entryId,
                    contourComparable = !outcome.isOmission,
                ),
            )
        }

        val pendingAudit = outcome.needsAsyncAudit ?: return
        if (!allowAudit || !hasTurnAudio) return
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
                    turnAudioPcm16k = turnPcm,
                )
            } ?: return@launch

            synchronized(controlLock) {
                if (timing !== call) return@synchronized
                val postOutcome = director.onAsyncAuditResult(pendingAudit, verdict, call.nowMs())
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
    }

    private fun attemptSessionResumption(sessionToken: Long, note: String): Boolean {
        val handle = resumptionHandle ?: return false
        val baseConfig = activeConfig ?: return false
        if (isResuming && reconnectJob?.isActive == true) return true
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) return false

        timing?.disrupt("reconnect")
        discardLearnerTurn()
        userSpeakingFlag.set(false)
        tutorInProgress = false
        tutorCompletionPending = false
        tutorInterrupted = false
        interruptedTutorTranscript = ""
        tutorOutputWasInaudible = false
        tutorTranscriptEntryId = null
        lastTutorDelta = null
        nextTutorContext = TutorContext()
        audioPlayback.flush()
        silenceGate.reset()
        turnAudioBuffer.clear()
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
            synchronized(controlLock) {
                if (sessionTokenGen.get() != sessionToken) return@synchronized
                timing?.beforeReconnect(transport.framesSent.value, transport.framesDropped.value)
                transport.connect(baseConfig.copy(resumptionHandle = handle))
            }
        }
        return true
    }

    private fun finishCallTelemetry(call: CallTiming) {
        timing = null
        call.end(
            if (connectedThisCall) transport.framesSent.value else 0L,
            if (connectedThisCall) transport.framesDropped.value else 0L,
        )
    }

    private fun failSession(message: String) {
        sessionTokenGen.incrementAndGet()
        transportReady.set(false)
        val failedTiming = timing
        failedTiming?.closeIntervals(hasUnfinalizedText = learnerTurn?.entryId != null)
        failedTiming?.freezeLocalCapture()
        if (failedTiming != null) finishCallTelemetry(failedTiming)
        eventJob?.cancel()
        eventJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        _whisperHint.value = null
        turnAudioBuffer.clear()
        turnRecordingRingBuffer.clear()
        learnerTurn = null
        _callState.value = CallState.Error(message)
        teardownJob = scope.launch(audioLifecycleDispatcher) {
            teardownHardwareSync()
            failedTiming?.finish(audioPlayback.timingSnapshot())
        }
    }

    private fun teardownHardwareSync() {
        audioCapture.stop()
        audioPlayback.stop()
        transport.disconnect()
        audioRouting.release()
        callService.stop()
    }

    private fun transcriptText(id: Long?): String =
        if (id == null) "" else _transcript.value.lastOrNull { it.id == id }?.text?.trim().orEmpty()

    private fun appendTranscriptDelta(speaker: Speaker, delta: String, entryId: Long?, atMs: Long): Long {
        val current = _transcript.value.toMutableList()
        val index = if (entryId == null) -1 else current.indexOfLast { it.id == entryId }
        val id = if (index >= 0) {
            val entry = current[index]
            current[index] = entry.copy(text = mergeTranscriptText(entry.text, delta), isFinal = false)
            entry.id
        } else {
            val newId = nextEntryId++
            current.add(TranscriptEntry(newId, speaker, delta.trimStart(), atMs, isFinal = false))
            newId
        }
        _transcript.value = current
        return id
    }

    private fun finalizeTranscriptEntry(entryId: Long) {
        val current = _transcript.value
        val index = current.indexOfLast { it.id == entryId }
        if (index < 0 || current[index].isFinal) return
        val updated = current.toMutableList()
        updated[index] = updated[index].copy(isFinal = true)
        _transcript.value = updated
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
                id = nextEntryId++,
                speaker = Speaker.SYSTEM,
                text = label,
                timestampMs = timing?.nowMs() ?: clockMs(),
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
