package com.lix.app.audio

import com.lix.app.domain.model.AudioConfig

/**
 * Thread-safe, allocation-free adaptive energy VAD / silence gate for 20 ms PCM frames.
 *
 * Maintains a pre-allocated 300 ms pre-roll ring buffer (15 frames) so initial consonants are
 * preserved when speech begins without per-frame heap allocations on the capture thread, and a
 * stage-adaptive hangover tail followed by an explicit [onStreamEnded] callback so the server-side
 * VAD flushes immediately via `realtimeInput.audioStreamEnd = true`.
 */
class AdaptiveSilenceGate(
    private val preRollFrames: Int = DEFAULT_PRE_ROLL_FRAMES,
    hangoverFrames: Int = DEFAULT_HANGOVER_FRAMES,
    private val minSpeechRms: Float = DEFAULT_MIN_SPEECH_RMS,
    private val noiseMultiplier: Float = DEFAULT_NOISE_MULTIPLIER,
) {
    private val lock = Any()
    private val ringCapacity = preRollFrames.coerceAtLeast(1)
    private val ringBuffers = Array(ringCapacity) { ByteArray(AudioConfig.INPUT_FRAME_BYTES) }
    private val ringLengths = IntArray(ringCapacity)
    private var ringHead = 0
    private var ringCount = 0

    private var noiseFloor = INITIAL_NOISE_FLOOR
    @Volatile
    private var configuredHangoverFrames: Int = hangoverFrames.coerceAtLeast(1)
    private var remainingHangover = 0

    @Volatile
    var gatedFrameCount: Long = 0L
        private set

    /**
     * Adjusts hangover duration in milliseconds to match the learner's tapering stage
     * (e.g. 1,400 ms at Stage 0 down to 700 ms at Stage 3+).
     */
    fun setHangoverDurationMs(durationMs: Int) {
        val frames = (durationMs / FRAME_DURATION_MS).coerceIn(MIN_HANGOVER_FRAMES, MAX_HANGOVER_FRAMES)
        configuredHangoverFrames = frames
    }

    fun currentHangoverFrames(): Int = configuredHangoverFrames

    fun reset() {
        synchronized(lock) {
            ringHead = 0
            ringCount = 0
            noiseFloor = INITIAL_NOISE_FLOOR
            remainingHangover = 0
            gatedFrameCount = 0L
        }
    }

    /**
     * Evaluates one 20 ms PCM frame. Invokes [emit] for every frame that should be transmitted
     * (including pre-roll frames when transitioning from silence into speech), and invokes
     * [onStreamEnded] exactly once when the hangover window closes back into silence.
     */
    fun processFrame(
        frame: ByteArray,
        length: Int,
        rms: Float,
        emit: (ByteArray, Int) -> Unit,
        onStreamEnded: () -> Unit = {},
    ) {
        if (length <= 0) return

        var streamEnded = false
        synchronized(lock) {
            val threshold = maxOf(minSpeechRms, noiseFloor * noiseMultiplier)
            val isSpeech = rms >= threshold

            if (isSpeech) {
                if (remainingHangover == 0 && ringCount > 0) {
                    var idx = ringHead
                    for (i in 0 until ringCount) {
                        val slotLen = ringLengths[idx]
                        if (slotLen > 0) {
                            emit(ringBuffers[idx], slotLen)
                        }
                        idx = (idx + 1) % ringCapacity
                    }
                    ringHead = 0
                    ringCount = 0
                }
                remainingHangover = configuredHangoverFrames
                emit(frame, length)
                return
            }

            // Adapt noise floor slowly only during non-speech frames.
            noiseFloor = (noiseFloor * 0.96f) + (rms * 0.04f)

            if (remainingHangover > 0) {
                remainingHangover -= 1
                emit(frame, length)
                if (remainingHangover == 0) {
                    streamEnded = true
                }
            } else {
                storePreRollLocked(frame, length)
                gatedFrameCount += 1L
            }
        }

        if (streamEnded) {
            onStreamEnded()
        }
    }

    private fun storePreRollLocked(frame: ByteArray, length: Int) {
        val writeIdx = if (ringCount < ringCapacity) {
            val idx = (ringHead + ringCount) % ringCapacity
            ringCount += 1
            idx
        } else {
            val idx = ringHead
            ringHead = (ringHead + 1) % ringCapacity
            idx
        }
        var target = ringBuffers[writeIdx]
        if (target.size < length) {
            target = ByteArray(length)
            ringBuffers[writeIdx] = target
        }
        System.arraycopy(frame, 0, target, 0, length)
        ringLengths[writeIdx] = length
    }

    companion object {
        private const val FRAME_DURATION_MS = 20
        private const val DEFAULT_PRE_ROLL_FRAMES = 15   // 300 ms
        private const val DEFAULT_HANGOVER_FRAMES = 35   // 700 ms default
        private const val MIN_HANGOVER_FRAMES = 35       // 700 ms (Stage 3+)
        private const val MAX_HANGOVER_FRAMES = 75       // 1,500 ms (Stage 0 grace)
        private const val DEFAULT_MIN_SPEECH_RMS = 0.035f
        private const val DEFAULT_NOISE_MULTIPLIER = 2.4f
        private const val INITIAL_NOISE_FLOOR = 0.015f
    }
}
