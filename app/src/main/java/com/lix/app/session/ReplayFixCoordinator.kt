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
import com.lix.app.domain.port.ReferenceAudioClip
import com.lix.app.domain.port.ReferenceTtsPort
import com.lix.app.phonetics.PitchContourAnalyzer
import com.lix.app.phonetics.PitchContourAnalyzer.Calibration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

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
    private val _state = MutableStateFlow(ReplayFixState())
    val state: StateFlow<ReplayFixState> = _state.asStateFlow()

    // All mutable review state is guarded by stateLock. Only capture start/stop runs on the
    // shared audio dispatcher. A cancelled analysis must never cancel a queued microphone stop.
    private var review: Review? = null
    private var recording: Recording? = null
    private val creditedRepairs = mutableSetOf<Pair<Long, String>>()

    private class Review(debrief: CallDebriefSummary, val work: CoroutineScope) {
        val id = debrief.sessionId
        val language = debrief.language
        val tracks = debrief.replayFixItems.associate { it.itemId to Track() }
    }

    private class Track {
        val reference = CompletableDeferred<Reference>()
        var attempt = 0
        var scoreJob: Job? = null
        var comparison: ToneComparisonResult? = null
        var hadMismatch = false
    }

    private class Recording(val owner: Review, val itemId: String) {
        val buffer = TurnAudioBuffer(maxBytes = MAX_RETRY_BYTES)
        var timer: Job? = null
        var discarded = false
        var started = false // Audio lifecycle dispatcher only.
    }

    private class Native(val clip: ReferenceAudioClip?, val frames: List<PitchFrame>)

    private class Reference(
        val native: NormalizedContour,
        val voice: String,
        val available: Boolean,
        val userBounds: Pair<Float, Float>?,
        val userClips: Int,
        val nativeClips: Int,
    )

    fun prepareForDebrief(debrief: CallDebriefSummary?, apiKey: String) {
        if (debrief == null) {
            stopAndClear()
            return
        }
        val owner = synchronized(stateLock) {
            if (review?.id == debrief.sessionId) return
            clearLocked()
            _state.value = ReplayFixState(debrief.sessionId, debrief.replayFixItems.map {
                it.copy(isAnalyzingPitch = it.contourComparable)
            })
            if (debrief.replayFixItems.isEmpty()) return
            val work = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
            Review(debrief, work).also { review = it }
        }
        owner.work.launch {
            try {
                hydrate(owner, debrief, apiKey)
            } finally {
                // A cancelled reference producer must also release any waiting retry consumer.
                var unfinished = false
                for (track in owner.tracks.values) {
                    if (!track.reference.isCompleted) {
                        unfinished = true
                        track.reference.cancel()
                    }
                }
                if (unfinished) synchronized(stateLock) {
                    if (review === owner) {
                        val state = _state.value
                        _state.value = state.copy(items = state.items.map {
                            if (it.isLoadingNative) {
                                it.copy(
                                    isLoadingNative = false,
                                    nativeError = "Native audio unavailable right now.",
                                    isAnalyzingPitch = false,
                                )
                            } else if (owner.tracks.getValue(it.itemId).attempt == 0 && it.isAnalyzingPitch) {
                                it.copy(isAnalyzingPitch = false)
                            } else it
                        })
                    }
                }
            }
        }
    }

    private suspend fun hydrate(owner: Review, debrief: CallDebriefSummary, apiKey: String) {
        val learner = mutableMapOf<String, List<PitchFrame>>()
        val fetched = coroutineScope {
            debrief.replayFixItems.map { item ->
                async {
                    currentCoroutineContext().ensureActive()
                    val clip = runLogged("fetch reference TTS") {
                        referenceTts.getReferenceClip(
                            apiKey = apiKey,
                            language = owner.language,
                            itemId = item.itemId,
                            phraseText = item.targetScript,
                            completedSessionCount = debrief.completedSessionCount,
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    val pcm = clip?.let { WavDecoder.toPcm16kMono(it.wavBytes) }
                    val playable = clip?.takeIf { pcm != null && pcm.isNotEmpty() }
                    // Playback does not depend on pitch extraction or waiting for the other references.
                    synchronized(stateLock) {
                        if (owner !== review) return@async item.itemId to Native(null, emptyList())
                        updateItemLocked(item.itemId) {
                            it.copy(
                                nativeWavBytes = playable?.wavBytes,
                                nativeVoiceName = playable?.voiceName.orEmpty(),
                                isLoadingNative = false,
                                nativeError = if (playable == null) "Native audio unavailable right now." else "",
                            )
                        }
                    }
                    val frames = if (pcm != null && pcm.isNotEmpty()) {
                        runLogged("extract native pitch") { pitchExtractor.extractPitch(pcm) }.orEmpty()
                    } else {
                        emptyList()
                    }
                    item.itemId to Native(playable, frames)
                }
            }.awaitAll()
        }
        val references = linkedMapOf<String, Native>()
        for ((itemId, native) in fetched) {
            references[itemId] = native
        }
        for (item in debrief.replayFixItems) {
            currentCoroutineContext().ensureActive()
            if (item.contourComparable) learner[item.itemId] = learnerFrames(item.userPcm16k)
        }
        val userCalibration = PitchContourAnalyzer.calibrate(learner.values)

        // Keep the calibration set fixed across retries. A retry isn't another independent
        // reference, and unrelated or unnamed native speakers must never share a range.
        val byVoice = mutableMapOf<String, MutableList<List<PitchFrame>>>()
        for (native in references.values) {
            val voice = native.clip?.voiceName.orEmpty()
            if (voice.isNotBlank()) byVoice.getOrPut(voice) { mutableListOf() }.add(native.frames)
        }
        val voices = byVoice.mapValues { PitchContourAnalyzer.calibrate(it.value) }
        for (item in debrief.replayFixItems) {
            currentCoroutineContext().ensureActive()
            val native = references.getValue(item.itemId)
            val voice = native.clip?.voiceName.orEmpty()
            val calibration = voices[voice] ?: PitchContourAnalyzer.calibrate(listOf(native.frames))
            val reference = buildReference(native, userCalibration, calibration)
            val track = owner.tracks.getValue(item.itemId)
            // Measure the original clip as the baseline even when a retry beat the reference.
            // publish() never replaces a newer recording with this initial curve.
            publish(owner, item.itemId, 0, reference, learner[item.itemId].orEmpty(), item.contourComparable, item.userPcm16k.size)
            track.reference.complete(reference)
        }
    }

    private fun buildReference(native: Native, learner: Calibration, speaker: Calibration): Reference {
        val shared = learner.boundsHz != null && speaker.boundsHz != null
        val bounds = if (shared) speaker.boundsHz else null
        return Reference(
            native = PitchContourAnalyzer.normalize(native.frames, bounds?.first, bounds?.second),
            voice = native.clip?.voiceName.orEmpty(),
            available = native.clip != null,
            userBounds = if (shared) learner.boundsHz else null,
            userClips = learner.usableClipCount,
            nativeClips = speaker.usableClipCount,
        )
    }

    private suspend fun learnerFrames(pcm: ByteArray): List<PitchFrame> {
        if (pcm.size < TurnAudioBuffer.MIN_AUDITABLE_BYTES) return emptyList()
        return runLogged("extract user pitch") { pitchExtractor.extractPitch(pcm) }.orEmpty()
    }

    fun playUserClip(itemId: String) {
        synchronized(stateLock) {
            discardRecordingLocked()
            val pcm = _state.value.items.firstOrNull { it.itemId == itemId }?.userPcm16k ?: return
            if (pcm.isNotEmpty()) clipPlayback.playPcm16k(pcm)
        }
    }

    fun playNativeClip(itemId: String, slow: Boolean) {
        synchronized(stateLock) {
            discardRecordingLocked()
            val wav = _state.value.items.firstOrNull { it.itemId == itemId }?.nativeWavBytes ?: return
            clipPlayback.playWav(wav, speed = if (slow) SLOW_PLAYBACK_SPEED else 1.0f)
        }
    }

    fun toggleRetryRecording(itemId: String) {
        synchronized(stateLock) {
            val owner = review ?: return
            if (itemId !in owner.tracks) return
            val active = recording
            if (active?.itemId == itemId) {
                finishLocked(active)
                return
            }
            discardRecordingLocked()
            clipPlayback.stop()
            val retry = Recording(owner, itemId)
            recording = retry
            updateItemLocked(itemId) { it.copy(isRecordingRetry = true, comparison = null) }
            scope.launch(audioLifecycleDispatcher) { startCapture(retry) }
        }
    }

    private fun startCapture(retry: Recording) {
        if (synchronized(stateLock) { retry.discarded || review !== retry.owner }) return
        try {
            audioCapture.start(retry.buffer::append)
            retry.started = true
        } catch (e: Exception) {
            try {
                runLogged("release failed retry capture") { audioCapture.stop() }
            } finally {
                synchronized(stateLock) {
                    if (recording === retry) {
                        recording = null
                        restorePlaybackLocked(retry)
                    }
                }
            }
            if (e is CancellationException) throw e
            onNonFatalError("start retry capture", e)
            return
        }
        synchronized(stateLock) {
            if (recording !== retry) return
            retry.timer = retry.owner.work.launch {
                delay(MAX_RETRY_DURATION_MS)
                synchronized(stateLock) {
                    if (recording === retry) finishLocked(retry)
                }
            }
        }
    }

    private fun finishLocked(retry: Recording) {
        recording = null
        retry.timer?.cancel()
        val owner = retry.owner
        val itemId = retry.itemId
        val track = owner.tracks.getValue(itemId)
        val attempt = ++track.attempt
        track.scoreJob?.cancel()
        track.comparison = null
        // Clear userPcm16k immediately on retry finish so a short or aborted retry never retains a stale prior contour (ReplayFixCoordinatorTest).
        updateItemLocked(itemId) {
            it.copy(
                userPcm16k = EMPTY_PCM,
                comparison = null,
                isRecordingRetry = false,
                isAnalyzingPitch = true,
                hasRetried = true,
                contourComparable = true,
                reasonLabel = "Retry recorded",
            )
        }

        scope.launch(audioLifecycleDispatcher) {
            val pcm = try {
                if (retry.started && runLogged("stop retry capture") { audioCapture.stop() } != null) {
                    retry.buffer.snapshotAndClear()
                } else {
                    EMPTY_PCM
                }
            } catch (e: CancellationException) {
                clearPitchPending(owner, itemId, attempt)
                throw e
            }
            synchronized(stateLock) {
                if (review !== owner || track.attempt != attempt) return@launch
                updateItemLocked(itemId) {
                    it.copy(userPcm16k = pcm, isAnalyzingPitch = pcm.size >= TurnAudioBuffer.MIN_AUDITABLE_BYTES)
                }
                track.scoreJob = owner.work.launch {
                    try {
                        val reference = track.reference.await()
                        val frames = learnerFrames(pcm)
                        currentCoroutineContext().ensureActive()
                        publish(owner, itemId, attempt, reference, frames, comparable = true, byteCount = pcm.size)
                    } finally {
                        clearPitchPending(owner, itemId, attempt)
                    }
                }
            }
        }
    }

    private fun clearPitchPending(owner: Review, itemId: String, attempt: Int) {
        synchronized(stateLock) {
            if (review !== owner || owner.tracks.getValue(itemId).attempt != attempt) return
            if (_state.value.items.any { it.itemId == itemId && it.isAnalyzingPitch }) {
                updateItemLocked(itemId) { it.copy(isAnalyzingPitch = false) }
            }
        }
    }

    private fun discardRecordingLocked(restorePlayback: Boolean = true) {
        val retry = recording ?: return
        recording = null
        retry.discarded = true
        retry.timer?.cancel()
        if (restorePlayback) restorePlaybackLocked(retry)
        scope.launch(audioLifecycleDispatcher) {
            if (retry.started) runLogged("cancel retry capture") { audioCapture.stop() }
        }
    }

    private fun restorePlaybackLocked(retry: Recording) {
        val track = retry.owner.tracks.getValue(retry.itemId)
        updateItemLocked(retry.itemId) { it.copy(isRecordingRetry = false, comparison = track.comparison) }
    }

    fun stopAndClear() {
        synchronized(stateLock) {
            clearLocked()
            _state.value = ReplayFixState()
        }
    }

    private fun clearLocked() {
        discardRecordingLocked(restorePlayback = false)
        review?.work?.cancel()
        review = null
        clipPlayback.stop()
    }

    private fun updateItemLocked(itemId: String, transform: (ReplayFixItem) -> ReplayFixItem) {
        val state = _state.value
        _state.value = state.copy(items = state.items.map { if (it.itemId == itemId) transform(it) else it })
    }

    private fun publish(
        owner: Review,
        itemId: String,
        attempt: Int,
        reference: Reference,
        frames: List<PitchFrame>,
        comparable: Boolean,
        byteCount: Int,
    ) {
        val bounds = reference.userBounds
        val user = PitchContourAnalyzer.normalize(frames, bounds?.first, bounds?.second)
        val native = reference.native
        val reason = when {
            !comparable -> "omission"
            byteCount < TurnAudioBuffer.MIN_AUDITABLE_BYTES -> if (attempt == 0) "short_clip" else "short_retry"
            !reference.available -> "missing_reference"
            !user.isReliable -> "user_${user.abstentionReason ?: "voicing"}"
            !native.isReliable -> "native_${native.abstentionReason ?: "voicing"}"
            else -> null
        }
        val result = if (reason == null) PitchContourAnalyzer.compare(user, native) else null
        val track = owner.tracks.getValue(itemId)
        val initial = attempt == 0
        val credit = synchronized(stateLock) {
            if (review !== owner || (!initial && track.attempt != attempt)) return
            if (result?.isGoodMatch == false) track.hadMismatch = true
            val repaired = !initial && track.hadMismatch && result?.isGoodMatch == true
            if (track.attempt == attempt) {
                track.comparison = result
                updateItemLocked(itemId) {
                    it.copy(
                        comparison = if (it.isRecordingRetry) null else result,
                        isAnalyzingPitch = false,
                        reasonLabel = if (repaired) "Repaired" else it.reasonLabel,
                    )
                }
            }
            logContourTelemetry(owner.id, itemId, attempt, reference, user, result, reason)
            repaired && creditedRepairs.add(owner.id to itemId)
        }
        if (credit && onRepairSucceeded != null) {
            // Once published, a repair must survive navigation away from the debrief.
            scope.launch { runLogged("record replay repair") { onRepairSucceeded.invoke(owner.language) } }
        }
    }

    private fun logContourTelemetry(
        sessionId: Long,
        itemId: String,
        attempt: Int,
        reference: Reference,
        user: NormalizedContour,
        comparison: ToneComparisonResult?,
        reason: String?,
    ) {
        val phase = if (attempt == 0) "initial" else "retry"
        val native = reference.native
        val cal = if (user.hasSpeakerBounds && native.hasSpeakerBounds) "speaker" else "utterance"
        val shape = comparison?.let { String.format(Locale.US, "%.2f", it.shapeError) } ?: "na"
        val shift = comparison?.registerShift?.let { String.format(Locale.US, "%+.2f", it) } ?: "na"
        val heightReason = when {
            comparison == null -> "insufficient"
            comparison.registerShift != null -> "none"
            reference.userBounds == null -> "no_shared_bounds"
            else -> "span_floor"
        }
        onTelemetry(
            "[$phase] session=$sessionId item=$itemId voice=${reference.voice.ifBlank { "none" }} cal=$cal " +
                "userClips=${reference.userClips} nativeClips=${reference.nativeClips} " +
                "match=${comparison?.isGoodMatch ?: "unreliable"} outcome=${comparison?.outcome ?: "INSUFFICIENT"} " +
                "shapeErr=$shape regShift=$shift userVoiced=${user.voicedFrameCount} nativeVoiced=${native.voicedFrameCount} " +
                "spanFloor=${user.usedSpanFloor}/${native.usedSpanFloor} reason=${reason ?: "none"} " +
                "heightReason=$heightReason attempt=$attempt",
        )
    }

    private inline fun <T> runLogged(operation: String, block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onNonFatalError(operation, e)
            null
        }

    companion object {
        private val EMPTY_PCM = ByteArray(0)
        private const val MAX_RETRY_DURATION_MS = 3_500L
        private const val MAX_RETRY_BYTES = 16_000 * 2 * 4 // 4 seconds max
        private const val SLOW_PLAYBACK_SPEED = 0.75f
    }
}
