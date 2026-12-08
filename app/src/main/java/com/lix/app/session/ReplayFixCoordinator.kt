package com.lix.app.session

import com.lix.app.audio.TurnAudioBuffer
import com.lix.app.audio.WavDecoder
import com.lix.app.domain.model.CallDebriefSummary
import com.lix.app.domain.model.NormalizedContour
import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.model.ReplayFixItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.ToneComparisonResult
import com.lix.app.domain.port.AudioCapturePort
import com.lix.app.domain.port.ClipPlaybackPort
import com.lix.app.domain.port.PitchExtractorPort
import com.lix.app.domain.port.ReferenceTtsPort
import com.lix.app.phonetics.PitchContourAnalyzer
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class ReplayFixState(
    val sessionId: Long = -1L,
    val items: List<ReplayFixItem> = emptyList(),
)

/**
 * Coordinates the post-call 30-second Replay & Fix flow:
 * - Hydrates cached native reference WAV clips via [ReferenceTtsPort]
 * - Extracts speaker-normalized Chao 1-5 pitch contours via [PitchExtractorPort]
 * - Plays learner and native (1.0x / 0.75x) audio via [ClipPlaybackPort]
 * - Serializes isolated 3.5-second retry capture onto [audioLifecycleDispatcher] (shared with
 *   [VoiceSessionController]) so `AudioRecord` start/stop never blocks the UI thread or races with
 *   live-call teardown.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplayFixCoordinator(
    private val referenceTts: ReferenceTtsPort,
    private val pitchExtractor: PitchExtractorPort,
    private val clipPlayback: ClipPlaybackPort,
    private val audioCapture: AudioCapturePort,
    private val onNonFatalError: (operation: String, error: Throwable) -> Unit = { _, _ -> },
    private val onTelemetry: (message: String) -> Unit = {},
    private val onRepairSucceeded: (suspend (TargetLanguage) -> Unit)? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val audioLifecycleDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val stateLock = Any()
    private val sessionGeneration = AtomicLong(0L)

    private val _state = MutableStateFlow(ReplayFixState())
    val state: StateFlow<ReplayFixState> = _state.asStateFlow()

    private var activeSessionId: Long = -1L
    private var activeLanguage: TargetLanguage = TargetLanguage.MANDARIN
    private var hydrateJob: Job? = null
    private var retryAutoStopJob: Job? = null
    private var retryScoreJob: Job? = null
    private var recordingItemId: String? = null
    private val retryBuffer = TurnAudioBuffer(maxBytes = MAX_RETRY_BYTES)

    @Volatile
    private var speakerBoundsHz: Pair<Float, Float>? = null
    private val cachedNativeFrames = ConcurrentHashMap<String, List<PitchFrame>>()
    private val cachedNativeVoiceByItem = ConcurrentHashMap<String, String>()
    private val cachedNativeBoundsByVoice = ConcurrentHashMap<String, Pair<Float, Float>>()

    fun prepareForDebrief(debrief: CallDebriefSummary?, apiKey: String) {
        if (debrief == null) {
            stopAndClear()
            return
        }
        val myGen: Long
        synchronized(stateLock) {
            if (debrief.sessionId == activeSessionId) return
            activeLanguage = debrief.language
            myGen = resetInternalLocked(nextSessionId = debrief.sessionId, initialItems = debrief.replayFixItems)
        }
        clipPlayback.stop()

        val initial = debrief.replayFixItems
        if (initial.isEmpty()) return

        val job = scope.launch {
            // Estimate speaker pitch bounds across all buffered user clips first for accurate register height.
            val userFramesByItem = HashMap<String, List<PitchFrame>>()
            val allUserFrames = ArrayList<PitchFrame>()
            for (item in initial) {
                if (sessionGeneration.get() != myGen) return@launch
                val frames = runLogged("extract user pitch") { pitchExtractor.extractPitch(item.userPcm16k) }.orEmpty()
                userFramesByItem[item.itemId] = frames
                allUserFrames.addAll(frames)
            }
            if (sessionGeneration.get() != myGen) return@launch
            val bounds = PitchContourAnalyzer.estimateSpeakerBoundsHz(allUserFrames)
            speakerBoundsHz = bounds

            val nativeFramesByVoice = HashMap<String, MutableList<PitchFrame>>()
            val loadedClips = mutableListOf<Pair<String, Pair<ByteArray, String>>>()

            for (item in initial) {
                if (sessionGeneration.get() != myGen) return@launch
                val clip = runLogged("fetch reference TTS") {
                    referenceTts.getReferenceClip(
                        apiKey = apiKey,
                        language = debrief.language,
                        itemId = item.itemId,
                        phraseText = item.targetScript,
                        completedSessionCount = debrief.completedSessionCount,
                    )
                }
                if (sessionGeneration.get() != myGen) return@launch

                if (clip == null) {
                    updateItemIfCurrent(myGen, item.itemId) {
                        it.copy(
                            isLoadingNative = false,
                            nativeError = "Native audio unavailable right now.",
                        )
                    }
                    continue
                }

                val nativePcm16k = WavDecoder.toPcm16kMono(clip.wavBytes)
                val nativeFrames = if (nativePcm16k != null && nativePcm16k.isNotEmpty()) {
                    runLogged("extract native pitch") { pitchExtractor.extractPitch(nativePcm16k) }.orEmpty()
                } else {
                    emptyList()
                }
                if (sessionGeneration.get() != myGen) return@launch

                cachedNativeFrames[item.itemId] = nativeFrames
                cachedNativeVoiceByItem[item.itemId] = clip.voiceName
                nativeFramesByVoice.getOrPut(clip.voiceName) { mutableListOf() }.addAll(nativeFrames)
                loadedClips.add(item.itemId to (clip.wavBytes to clip.voiceName))
            }

            // Compute multi-clip native speaker bounds per voice when multiple clips share a voice.
            for ((voice, frames) in nativeFramesByVoice) {
                if (loadedClips.count { it.second.second == voice } >= 2) {
                    PitchContourAnalyzer.estimateSpeakerBoundsHz(frames)?.let { vBounds ->
                        cachedNativeBoundsByVoice[voice] = vBounds
                    }
                }
            }

            for ((itemId, wavAndVoice) in loadedClips) {
                if (sessionGeneration.get() != myGen) return@launch
                val (wavBytes, voiceName) = wavAndVoice
                val latestItem = _state.value.items.firstOrNull { it.itemId == itemId } ?: continue

                // If the user already completed a retry before hydration finished, score the retry PCM.
                val effectiveUserFrames = if (latestItem.hasRetried) {
                    runLogged("extract retried user pitch") { pitchExtractor.extractPitch(latestItem.userPcm16k) }.orEmpty()
                } else {
                    userFramesByItem[itemId].orEmpty()
                }
                if (sessionGeneration.get() != myGen) return@launch

                val nativeFrames = cachedNativeFrames[itemId].orEmpty()
                val nativeBounds = cachedNativeBoundsByVoice[voiceName]
                val useSharedSpeakerCalibration = bounds != null && nativeBounds != null
                val userContour = PitchContourAnalyzer.normalize(
                    frames = effectiveUserFrames,
                    speakerMinHz = if (useSharedSpeakerCalibration) bounds.first else null,
                    speakerMaxHz = if (useSharedSpeakerCalibration) bounds.second else null,
                )
                val nativeContour = PitchContourAnalyzer.normalize(
                    frames = nativeFrames,
                    speakerMinHz = if (useSharedSpeakerCalibration) nativeBounds.first else null,
                    speakerMaxHz = if (useSharedSpeakerCalibration) nativeBounds.second else null,
                )
                val comparison = PitchContourAnalyzer.compare(userContour, nativeContour)
                logContourTelemetry(
                    phase = "initial",
                    itemId = itemId,
                    voiceName = voiceName,
                    userContour = userContour,
                    nativeContour = nativeContour,
                    comparison = comparison,
                )

                updateItemIfCurrent(myGen, itemId) { current ->
                    current.copy(
                        nativeWavBytes = wavBytes,
                        nativeVoiceName = voiceName,
                        comparison = comparison,
                        isLoadingNative = false,
                        nativeError = "",
                        reasonLabel = if (current.hasRetried && comparison?.isGoodMatch == true) {
                            "Repaired"
                        } else {
                            current.reasonLabel
                        },
                    )
                }
            }
        }
        synchronized(stateLock) {
            if (sessionGeneration.get() == myGen) {
                hydrateJob = job
            } else {
                job.cancel()
            }
        }
    }

    fun playUserClip(itemId: String) {
        cancelRetryRecording()
        val item = _state.value.items.firstOrNull { it.itemId == itemId } ?: return
        clipPlayback.playPcm16k(item.userPcm16k)
    }

    fun playNativeClip(itemId: String, slow: Boolean) {
        cancelRetryRecording()
        val wav = _state.value.items.firstOrNull { it.itemId == itemId }?.nativeWavBytes ?: return
        clipPlayback.playWav(wav, speed = if (slow) SLOW_PLAYBACK_SPEED else 1.0f)
    }

    fun toggleRetryRecording(itemId: String) {
        val myGen: Long
        val shouldStopExisting: Boolean
        synchronized(stateLock) {
            if (recordingItemId == itemId) {
                shouldStopExisting = true
                myGen = sessionGeneration.get()
            } else {
                shouldStopExisting = false
                if (_state.value.items.none { it.itemId == itemId }) return
                cancelRetryLocked()
                myGen = sessionGeneration.get()
                recordingItemId = itemId
                retryBuffer.clear()
            }
        }

        if (shouldStopExisting) {
            finishRetryRecording(myGen, itemId)
            return
        }

        clipPlayback.stop()
        updateItemIfCurrent(myGen, itemId) { it.copy(isRecordingRetry = true) }

        scope.launch(audioLifecycleDispatcher) {
            val stillRecording = synchronized(stateLock) {
                sessionGeneration.get() == myGen && recordingItemId == itemId
            }
            if (!stillRecording) return@launch

            try {
                audioCapture.start { buffer, length ->
                    retryBuffer.append(buffer, length)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onNonFatalError("start retry capture", e)
                synchronized(stateLock) {
                    if (recordingItemId == itemId) recordingItemId = null
                }
                updateItemIfCurrent(myGen, itemId) { it.copy(isRecordingRetry = false) }
            }
        }

        val timerJob = scope.launch {
            delay(MAX_RETRY_DURATION_MS)
            finishRetryRecording(myGen, itemId)
        }
        synchronized(stateLock) {
            if (sessionGeneration.get() == myGen && recordingItemId == itemId) {
                retryAutoStopJob?.cancel()
                retryAutoStopJob = timerJob
            } else {
                timerJob.cancel()
            }
        }
    }

    fun stopAndClear() {
        synchronized(stateLock) {
            resetInternalLocked(nextSessionId = -1L, initialItems = emptyList())
        }
        clipPlayback.stop()
    }

    private fun finishRetryRecording(myGen: Long, itemId: String) {
        synchronized(stateLock) {
            if (sessionGeneration.get() != myGen || recordingItemId != itemId) return
            recordingItemId = null
            retryAutoStopJob?.cancel()
            retryAutoStopJob = null
        }

        updateItemIfCurrent(myGen, itemId) { it.copy(isRecordingRetry = false) }

        val scoreJob = scope.launch(audioLifecycleDispatcher) {
            runLogged("stop retry capture") { audioCapture.stop() }
            val newPcm = retryBuffer.snapshotAndClear()
            if (sessionGeneration.get() != myGen) return@launch
            if (newPcm.size < TurnAudioBuffer.MIN_AUDITABLE_BYTES) return@launch

            val newUserFrames = runLogged("extract retry pitch") { pitchExtractor.extractPitch(newPcm) }.orEmpty()
            if (sessionGeneration.get() != myGen) return@launch

            val nativeFrames = cachedNativeFrames[itemId].orEmpty()
            val voiceName = cachedNativeVoiceByItem[itemId]
            val nativeBounds = voiceName?.let { cachedNativeBoundsByVoice[it] }
            val bounds = speakerBoundsHz
            val useSharedSpeakerCalibration = bounds != null && nativeBounds != null

            val userContour = PitchContourAnalyzer.normalize(
                frames = newUserFrames,
                speakerMinHz = if (useSharedSpeakerCalibration) bounds.first else null,
                speakerMaxHz = if (useSharedSpeakerCalibration) bounds.second else null,
            )
            val nativeContour = PitchContourAnalyzer.normalize(
                frames = nativeFrames,
                speakerMinHz = if (useSharedSpeakerCalibration) nativeBounds.first else null,
                speakerMaxHz = if (useSharedSpeakerCalibration) nativeBounds.second else null,
            )
            val updatedComparison = PitchContourAnalyzer.compare(userContour, nativeContour)
            logContourTelemetry(
                phase = "retry",
                itemId = itemId,
                voiceName = voiceName.orEmpty(),
                userContour = userContour,
                nativeContour = nativeContour,
                comparison = updatedComparison,
            )

            val lang = synchronized(stateLock) { activeLanguage }
            val wasAlreadyRepaired = _state.value.items.firstOrNull { it.itemId == itemId }?.let {
                it.hasRetried && it.comparison?.isGoodMatch == true
            } == true

            updateItemIfCurrent(myGen, itemId) { current ->
                current.copy(
                    userPcm16k = newPcm,
                    comparison = updatedComparison ?: current.comparison,
                    hasRetried = true,
                    reasonLabel = if (updatedComparison?.isGoodMatch == true) "Repaired" else "Retry recorded",
                )
            }

            if (updatedComparison?.isGoodMatch == true && !wasAlreadyRepaired) {
                runLogged("record replay repair") { onRepairSucceeded?.invoke(lang) }
            }
        }

        synchronized(stateLock) {
            if (sessionGeneration.get() == myGen) {
                retryScoreJob?.cancel()
                retryScoreJob = scoreJob
            } else {
                scoreJob.cancel()
            }
        }
    }

    private fun cancelRetryRecording() {
        val activeId: String?
        val myGen: Long
        synchronized(stateLock) {
            myGen = sessionGeneration.get()
            activeId = cancelRetryLocked()
        }
        if (activeId != null) {
            updateItemIfCurrent(myGen, activeId) { it.copy(isRecordingRetry = false) }
        }
    }

    private fun cancelRetryLocked(): String? {
        retryAutoStopJob?.cancel()
        retryAutoStopJob = null
        val activeId = recordingItemId ?: return null
        recordingItemId = null
        retryBuffer.clear()
        scope.launch(audioLifecycleDispatcher) {
            runLogged("cancel retry capture") { audioCapture.stop() }
        }
        return activeId
    }

    private fun resetInternalLocked(
        nextSessionId: Long,
        initialItems: List<ReplayFixItem>,
    ): Long {
        val nextGen = sessionGeneration.incrementAndGet()
        activeSessionId = nextSessionId
        hydrateJob?.cancel()
        hydrateJob = null
        retryScoreJob?.cancel()
        retryScoreJob = null
        cancelRetryLocked()
        speakerBoundsHz = null
        cachedNativeFrames.clear()
        cachedNativeVoiceByItem.clear()
        cachedNativeBoundsByVoice.clear()
        _state.value = ReplayFixState(sessionId = nextSessionId, items = initialItems)
        return nextGen
    }

    private fun updateItemIfCurrent(
        expectedGen: Long,
        itemId: String,
        transform: (ReplayFixItem) -> ReplayFixItem,
    ) {
        if (sessionGeneration.get() != expectedGen) return
        _state.update { current ->
            if (sessionGeneration.get() != expectedGen) {
                current
            } else {
                current.copy(
                    items = current.items.map { item ->
                        if (item.itemId == itemId) transform(item) else item
                    },
                )
            }
        }
    }

    private fun logContourTelemetry(
        phase: String,
        itemId: String,
        voiceName: String,
        userContour: NormalizedContour,
        nativeContour: NormalizedContour,
        comparison: ToneComparisonResult?,
    ) {
        val voiceTag = voiceName.ifBlank { "none" }
        val userRange = "${userContour.voicedFrameCount}(${userContour.minHz.toInt()}-${userContour.maxHz.toInt()}Hz)"
        val nativeRange = "${nativeContour.voicedFrameCount}(${nativeContour.minHz.toInt()}-${nativeContour.maxHz.toInt()}Hz)"
        val message = if (comparison != null) {
            val shapeStr = String.format(Locale.US, "%.2f", comparison.shapeError)
            val regStr = String.format(Locale.US, "%+.2f", comparison.registerShift)
            val calTag = if (userContour.hasSpeakerBounds && nativeContour.hasSpeakerBounds) "speaker" else "utterance"
            "[$phase] item=$itemId voice=$voiceTag cal=$calTag match=${comparison.isGoodMatch} shapeErr=$shapeStr regShift=$regStr userVoiced=$userRange nativeVoiced=$nativeRange spanFloor=${userContour.usedSpanFloor}/${nativeContour.usedSpanFloor} diag=\"${comparison.diagnosis}\""
        } else {
            "[$phase] item=$itemId voice=$voiceTag match=unreliable userVoiced=$userRange nativeVoiced=$nativeRange"
        }
        onTelemetry(message)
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

    companion object {
        private const val MAX_RETRY_DURATION_MS = 3_500L
        private const val MAX_RETRY_BYTES = 16_000 * 2 * 4 // 4 seconds max
        private const val SLOW_PLAYBACK_SPEED = 0.75f
    }
}
