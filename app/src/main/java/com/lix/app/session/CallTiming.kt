package com.lix.app.session

import com.lix.app.audio.AdaptiveSilenceGate
import com.lix.app.domain.port.AudioPlaybackPort
import com.lix.app.domain.port.PlaybackTiming

/** Call-local, read only at control events. Audio callbacks never enter the controller's writer lock. */
internal class CallTiming(
    val token: Long,
    private val startedAtMs: Long,
    private val monotonicNanos: () -> Long,
    private val gate: AdaptiveSilenceGate,
    private val playback: AudioPlaybackPort,
    gateEnabled: Boolean,
    private val telemetry: (String) -> Unit,
    private val recordDuration: (Boolean, Long) -> Unit,
) {
    private val startedAtNanos = monotonicNanos()
    private var gateAvailable = gateEnabled
    private var previousLocalVoicedMs = 0L
    private var capturedLocalUserMs = 0L
    private var missingLocalSpeech = false
    private var localCoverageLoss: String? = null
    private var userStart: Long? = null
    private var tutorStart: Long? = null
    private var completedAt: Long? = null
    private var completedAudioStart: Long? = null
    private var serverUserMs = 0L
    private var serverTutorMs = 0L
    private var hadTutorAudio = false
    private var hadUserText = false
    private var missingUserVad = false
    private var lastLocalStart: Long? = null
    private var disruption: String? = null
    private var overlaps = 0
    private var mutes = 0
    private var focusLosses = 0
    private var reconnects = 0
    private var interruptions = 0
    private var priorFramesSent = 0L
    private var priorFramesDropped = 0L

    // Keep interval arithmetic monotonic, with timestamps anchored to the call's wall-clock epoch.
    fun elapsedMs(): Long = (monotonicNanos() - startedAtNanos) / NANOS_PER_MS

    fun nowMs(): Long = startedAtMs + elapsedMs()

    fun startTutorAudio() {
        if (tutorStart == null) {
            tutorStart = monotonicNanos()
            hadTutorAudio = true
            if (userStart != null) overlaps++
        }
    }

    fun completeTutor() {
        val now = monotonicNanos()
        completedAudioStart = tutorStart
        stopTutor(now)
        completedAt = now
        disruption = null
    }

    private fun stopTutor(now: Long) {
        val start = tutorStart ?: return
        tutorStart = null
        val duration = (now - start) / NANOS_PER_MS
        if (duration > 0) {
            serverTutorMs += duration
            recordDuration(false, duration)
        }
    }

    fun stopUser() {
        val start = userStart ?: return
        userStart = null
        val duration = (monotonicNanos() - start) / NANOS_PER_MS
        if (duration > 0) {
            serverUserMs += duration
            recordDuration(true, duration)
        }
    }

    fun disrupt(reason: String) {
        when (reason) {
            "muted" -> mutes++
            "focus" -> focusLosses++
            "reconnect" -> {
                reconnects++
                localCoverageLoss = reason
            }
            "route_changed" -> localCoverageLoss = reason
            "interrupted" -> interruptions++
        }
        disruption = reason
        attempt?.reason = reason
        if (reason == "muted" || reason == "focus" || reason == "reconnect") stopUser()
        if (reason == "interrupted" || reason == "focus" || reason == "reconnect" || reason == "quick_action") {
            stopTutor(monotonicNanos())
            completedAt = null
            completedAudioStart = null
        }
        telemetry("disruption call=$token reason=$reason")
    }

    fun disableGate() {
        if (gateAvailable) telemetry("disruption call=$token reason=gate_disabled")
        gateAvailable = false
        attempt?.let { if (it.reason == null) it.reason = "gate_disabled" }
    }

    private data class Attempt(
        val atMs: Long,
        val serverMs: Long?,
        val localMs: Long?,
        val localReason: String,
        val speakerphone: Boolean,
        var hadVad: Boolean,
        var reason: String?,
    )

    private var attempt: Attempt? = null

    /** Snapshot the reference before new tutor audio can replace its playback drain. */
    fun beginAnswer(vad: Boolean, tutorInProgress: Boolean, gateEnabled: Boolean, paused: Boolean, speakerphone: Boolean) {
        val now = monotonicNanos()
        if (vad && !paused && userStart == null) userStart = now
        attempt?.let {
            if (vad && !paused) it.hadVad = true
            return
        }
        val completion = completedAt
        val audioStart = completedAudioStart
        val serverMs = if (vad && completion != null) (now - completion) / NANOS_PER_MS else null
        val snapshot = playback.timingSnapshot()
        val drain = snapshot.lastDrainNanos?.takeIf {
            snapshot.reliable && audioStart != null && it >= audioStart && it <= now
        }
        val localStart = gate.lastSpeechStartNanos?.takeIf {
            gateEnabled && it != lastLocalStart && it <= now && it >= (audioStart ?: completion ?: startedAtNanos)
        }
        if (localStart != null) lastLocalStart = localStart
        val localMs = if (localStart != null && drain != null) (localStart - drain) / NANOS_PER_MS else null
        val queued = playback.queuedChunks.value > 0
        val localOverlap = localStart != null && drain != null && localStart < drain
        if (tutorInProgress || queued || localOverlap) overlaps++
        val reason = when {
            disruption != null -> disruption
            paused -> "muted"
            queued -> "queued"
            tutorInProgress -> "overlap"
            !vad -> "missing_vad"
            completion == null -> "missing_context"
            !gateEnabled -> "gate_disabled"
            serverMs == null || serverMs <= 0 -> "nonpositive"
            else -> null
        }
        val localReason = when {
            !gateEnabled -> "gate_disabled"
            localStart == null -> "missing_capture"
            drain == null -> "missing_drain"
            localOverlap -> "overlap"
            else -> "ok"
        }
        attempt = Attempt(
            startedAtMs + (now - startedAtNanos) / NANOS_PER_MS,
            serverMs,
            localMs,
            localReason,
            speakerphone,
            hadVad = vad && !paused,
            reason = reason,
        )
    }

    data class Answer(val atMs: Long, val onsetMs: Int, val reliableContext: Boolean, val isolatedAudio: Boolean)

    fun finishAnswer(entryId: Long, hasContext: Boolean): Answer {
        val sample = checkNotNull(attempt)
        attempt = null
        if (!sample.hadVad) missingUserVad = true
        val localVoicedMs = gate.voicedMs
        if (localVoicedMs <= previousLocalVoicedMs) missingLocalSpeech = true
        previousLocalVoicedMs = localVoicedMs
        completedAt = null
        completedAudioStart = null
        val reason = sample.reason ?: if (!hasContext) "missing_context" else "ok"
        val interrupted = when (reason) {
            "overlap", "queued", "interrupted", "focus", "muted", "reconnect", "quick_action",
            "route_changed" -> true
            else -> false
        }
        // Local onset remains a diagnostic only until compared on speaker and Bluetooth.
        val onset = if (reason == "ok") checkNotNull(sample.serverMs).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 0
        telemetry(
            "timing call=$token entry=$entryId serverOnsetMs=${sample.serverMs ?: "na"} " +
                "localOnsetMs=${sample.localMs ?: "na"} gradedOnsetMs=${onset.takeIf { it > 0 } ?: "na"} " +
                "reason=$reason localReason=${sample.localReason} route=${route(sample.speakerphone)}",
        )
        return Answer(
            sample.atMs,
            onset,
            reliableContext = hasContext && !interrupted,
            isolatedAudio = !interrupted && sample.localReason != "overlap",
        )
    }

    fun noteUserTranscript() {
        hadUserText = true
    }

    fun discardAnswer() {
        attempt = null
    }

    fun beforeReconnect(sent: Long, dropped: Long) {
        priorFramesSent += sent
        priorFramesDropped += dropped
    }

    fun freezeLocalCapture() {
        capturedLocalUserMs = gate.voicedMs
    }

    data class SpeechTotals(val learnerMs: Long, val userFloorShare: Float?)

    fun finish(playbackTiming: PlaybackTiming): SpeechTotals {
        val localUser = capturedLocalUserMs.takeIf {
            gateAvailable && !missingLocalSpeech && (it > 0 || (!hadUserText && serverUserMs == 0L))
        }
        val localTutor = playbackTiming.renderedMs.takeIf { playbackTiming.reliable && (it > 0 || !hadTutorAudio) }
        val localCombined = if (localUser != null && localTutor != null) localUser + localTutor else null
        val reason = when {
            !gateAvailable -> "gate_disabled"
            localCoverageLoss != null -> localCoverageLoss
            localUser == null -> "missing_capture"
            localTutor == null -> "missing_playback"
            localCombined == 0L -> "empty"
            else -> "ok"
        }
        val useLocal = reason == "ok"
        telemetry(
            "totals call=$token serverUserMs=$serverUserMs serverTutorMs=$serverTutorMs " +
                "localUserMs=${localUser ?: "na"} localTutorMs=${localTutor ?: "na"} " +
                "serverCombinedMs=${serverUserMs + serverTutorMs} localCombinedMs=${localCombined ?: "na"} " +
                "gate=$gateAvailable overlaps=$overlaps muted=$mutes focus=$focusLosses reconnects=$reconnects " +
                "interrupted=$interruptions source=${if (useLocal) "local" else "server"} reason=$reason " +
                "missingVad=$missingUserVad",
        )
        val learnerMs = if (useLocal) checkNotNull(localUser) else serverUserMs
        val combinedMs = if (useLocal) checkNotNull(localCombined) else serverUserMs + serverTutorMs
        val share = if (combinedMs > 0 && (useLocal || !missingUserVad)) learnerMs.toFloat() / combinedMs else null
        return SpeechTotals(learnerMs, share)
    }

    fun closeIntervals(hasUnfinalizedText: Boolean) {
        if (hasUnfinalizedText && attempt?.hadVad == false) missingUserVad = true
        stopUser()
        stopTutor(monotonicNanos())
    }

    fun end(sent: Long, dropped: Long) {
        telemetry("end call=$token framesSent=${priorFramesSent + sent} framesDropped=${priorFramesDropped + dropped}")
    }

    companion object {
        const val NANOS_PER_MS = 1_000_000L

        fun route(speakerphone: Boolean): String = if (speakerphone) "speaker" else "other"
    }
}
