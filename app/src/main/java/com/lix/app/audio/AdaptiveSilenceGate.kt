package com.lix.app.audio

import com.lix.app.domain.model.AudioConfig
import java.util.function.LongSupplier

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
    private val nanoTime: LongSupplier = LongSupplier(System::nanoTime),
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

    @Volatile
    private var voicedSamples = 0L

    @Volatile
    private var speechStartNanos = NO_ONSET

    /** Session total of speech-positive samples only. Neither pre-roll nor hangover adds time. */
    val voicedMs: Long
        get() = voicedSamples * 1_000L / AudioConfig.INPUT_SAMPLE_RATE_HZ

    /** Monotonic start estimate for the frame that opened the gate, retained through silence. */
    val lastSpeechStartNanos: Long?
        get() = speechStartNanos.takeUnless { it == NO_ONSET }

    /**
     * Adjusts hangover duration in milliseconds to match the learner's tapering stage
     * (e.g. 1,400 ms at Stage 0 down to 700 ms at Stage 3+).
     */
    fun setHangoverDurationMs(durationMs: Int) {
        val frames = (durationMs / FRAME_DURATION_MS).coerceIn(MIN_HANGOVER_FRAMES, MAX_HANGOVER_FRAMES)
        configuredHangoverFrames = frames
    }

    fun currentHangoverFrames(): Int = configuredHangoverFrames

    /** Clear pre-roll and onset on a stream interruption without losing session speech time. */
    fun reset() = synchronized(lock) {
        resetStreamLocked()
    }

    fun resetForSession() = synchronized(lock) {
        resetStreamLocked()
        voicedSamples = 0L
    }

    private fun resetStreamLocked() {
        ringHead = 0
        ringCount = 0
        noiseFloor = INITIAL_NOISE_FLOOR
        remainingHangover = 0
        gatedFrameCount = 0L
        speechStartNanos = NO_ONSET
    }

    /**
     * Evaluates one PCM frame of at most [AudioConfig.INPUT_FRAME_BYTES] bytes.
     * Invokes [emit] for every frame that should be transmitted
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
                val samples = length / (AudioConfig.BYTES_PER_SAMPLE * AudioConfig.CHANNEL_COUNT)
                if (remainingHangover == 0) {
                    // Blocking AudioRecord reads return at the end of the frame.
                    speechStartNanos = nanoTime.asLong - samples * 1_000_000_000L / AudioConfig.INPUT_SAMPLE_RATE_HZ
                }
                voicedSamples += samples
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
        System.arraycopy(frame, 0, ringBuffers[writeIdx], 0, length)
        ringLengths[writeIdx] = length
    }

    companion object {
        private const val NO_ONSET = Long.MIN_VALUE
        private const val FRAME_DURATION_MS = AudioConfig.INPUT_FRAME_DURATION_MS
        private const val DEFAULT_PRE_ROLL_FRAMES = 15   // 300 ms
        private const val DEFAULT_HANGOVER_FRAMES = 35   // 700 ms default
        private const val MIN_HANGOVER_FRAMES = 35       // 700 ms (Stage 3+)
        private const val MAX_HANGOVER_FRAMES = 75       // 1,500 ms (Stage 0 grace)
        private const val DEFAULT_MIN_SPEECH_RMS = 0.035f
        private const val DEFAULT_NOISE_MULTIPLIER = 2.4f
        private const val INITIAL_NOISE_FLOOR = 0.015f
    }
}
