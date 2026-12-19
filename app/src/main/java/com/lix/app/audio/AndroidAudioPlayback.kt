package com.lix.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.lix.app.domain.model.AudioConfig
import com.lix.app.domain.port.AudioPlaybackPort
import com.lix.app.domain.port.PlaybackTiming
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Low-latency 24 kHz mono 16-bit PCM streaming playback engine with:
 * - Lazy start and drain-then-pause on [markTurnComplete] to eliminate AudioFlinger underrun restarts.
 * - Generation-tagged flushing with 40 ms write slices for immediate barge-in silence.
 */
class AndroidAudioPlayback : AudioPlaybackPort {
    private data class QueuedChunk(
        val generation: Long,
        val sequence: Long,
        val bytes: ByteArray,
    )

    private val _queuedChunks = MutableStateFlow(0)
    override val queuedChunks: StateFlow<Int> = _queuedChunks.asStateFlow()

    private val running = AtomicBoolean(false)
    private val trackPlaying = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val queue = LinkedBlockingQueue<QueuedChunk>(MAX_QUEUED_CHUNKS)
    private val queueLock = Any()
    // A flush waiting on a write slice must run before the next slice.
    private val trackLock = ReentrantLock(true)
    private val timing = PlaybackFrameTracker()

    internal fun underrunCount(): Int? = trackLock.withLock { audioTrack?.underrunCount }

    override fun timingSnapshot(): PlaybackTiming = timing.snapshot(System.nanoTime())

    private var audioTrack: AudioTrack? = null
    private var playbackThread: Thread? = null
    private var idlePollsAfterTurnComplete = 0

    override fun start() {
        if (!running.compareAndSet(false, true)) return

        var track: AudioTrack? = null
        try {
            val minBufferSize = AudioTrack.getMinBufferSize(
                AudioConfig.OUTPUT_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            require(minBufferSize > 0) { "Unsupported AudioTrack configuration (minBuffer=$minBufferSize)" }

            // Keep at least 200 ms of hardware buffer to absorb Wi-Fi/cellular jitter smoothly.
            val jitterFloorBytes = (AudioConfig.OUTPUT_SAMPLE_RATE_HZ * AudioConfig.BYTES_PER_SAMPLE) / 5
            val bufferSize = maxOf(minBufferSize * 2, jitterFloorBytes)

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(AudioConfig.OUTPUT_SAMPLE_RATE_HZ)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                error("AudioTrack failed to initialize")
            }

            trackPlaying.set(false)
            idlePollsAfterTurnComplete = 0

            trackLock.withLock {
                timing.start()
                audioTrack = track
            }
        } catch (t: Throwable) {
            trackLock.withLock {
                if (audioTrack === track) {
                    audioTrack = null
                }
            }
            runCatching { track?.release() }
            running.set(false)
            throw t
        }

        val thread = Thread(
            {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                while (running.get()) {
                    val item = try {
                        queue.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        break
                    }

                    if (item == null) {
                        handleIdlePoll()
                        continue
                    }

                    idlePollsAfterTurnComplete = 0
                    _queuedChunks.value = queue.size

                    // Discard chunks invalidated by a barge-in flush.
                    if (item.generation != generation.get()) continue

                    // Pre-buffer up to 80 ms on a fresh turn start so brief mid-turn network jitter
                    // gaps do not trigger AudioFlinger underrun restarts.
                    if (!trackPlaying.get() && queue.isEmpty() && !timing.isTurnComplete()) {
                        try {
                            Thread.sleep(PREBUFFER_WAIT_MS)
                        } catch (_: InterruptedException) {
                            break
                        }
                        if (item.generation != generation.get() || !running.get()) continue
                    }

                    writeChunk(item)
                }
            },
            "lix-audio-playback",
        )
        playbackThread = thread
        thread.start()
    }

    override fun enqueue(pcm24kBytes: ByteArray) {
        if (pcm24kBytes.isEmpty()) return
        synchronized(queueLock) {
            if (!running.get()) return
            val item = QueuedChunk(generation.get(), timing.queued(), pcm24kBytes)
            if (!queue.offer(item)) {
                if (queue.poll() != null) timing.dropped()
                queue.offer(item)
            }
        }
        _queuedChunks.value = queue.size
    }

    override fun markTurnComplete() {
        synchronized(queueLock) {
            if (running.get()) timing.complete()
        }
    }

    private fun discardQueuedAudio() {
        synchronized(queueLock) {
            generation.incrementAndGet()
            timing.interrupt()
            queue.clear()
        }
    }

    override fun flush() {
        trackLock.withLock {
            discardQueuedAudio()
            val track = audioTrack
            if (track != null) {
                try {
                    pauseAndFlush(track, interrupted = true)
                } catch (e: IllegalStateException) {
                    timing.unavailable()
                    Log.w(TAG, "AudioTrack flush ignored: ${e.message}")
                }
            }
        }
        _queuedChunks.value = queue.size
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return

        discardQueuedAudio()
        _queuedChunks.value = 0

        playbackThread?.interrupt()
        try {
            playbackThread?.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        playbackThread = null

        trackLock.withLock {
            val track = audioTrack
            audioTrack = null
            if (track != null) {
                try {
                    pauseAndFlush(track, interrupted = true)
                    track.stop()
                } catch (e: IllegalStateException) {
                    timing.unavailable()
                    Log.w(TAG, "AudioTrack stop ignored: ${e.message}")
                } finally {
                    track.release()
                }
            }
        }
    }

    private fun handleIdlePoll() {
        if (!trackPlaying.get()) return
        trackLock.withLock {
            val track = audioTrack ?: return
            if (!trackPlaying.get()) return
            val pending = timing.sample(track.playbackHeadPosition, System.nanoTime())
            if (queue.isNotEmpty() || !timing.isTurnComplete()) return
            idlePollsAfterTurnComplete += 1
            // Preserve the usual 200 ms grace, but give larger hardware buffers time to drain.
            if (idlePollsAfterTurnComplete < IDLE_POLLS_BEFORE_PAUSE) return
            if (pending && idlePollsAfterTurnComplete < MAX_DRAIN_POLLS) return
            try {
                pauseAndFlush(track, interrupted = false)
            } catch (e: IllegalStateException) {
                timing.unavailable()
                Log.w(TAG, "AudioTrack idle pause ignored: ${e.message}")
            }
        }
        idlePollsAfterTurnComplete = 0
    }

    private fun pauseAndFlush(track: AudioTrack, interrupted: Boolean) {
        if (trackPlaying.get()) {
            track.pause()
            trackPlaying.set(false)
            // Pause retains the head. Sample it before flush resets it to zero.
            timing.sample(track.playbackHeadPosition, System.nanoTime())
        }
        track.flush()
        timing.flushed(interrupted)
    }

    private fun writeChunk(item: QueuedChunk) {
        var offset = 0
        val data = item.bytes
        while (offset < data.size && running.get() && item.generation == generation.get()) {
            val slice = minOf(WRITE_SLICE_BYTES, data.size - offset)
            val written = trackLock.withLock {
                val track = audioTrack ?: return
                if (!running.get() || item.generation != generation.get()) return
                if (!trackPlaying.get()) {
                    track.play()
                    trackPlaying.set(true)
                }
                val count = track.write(data, offset, slice, AudioTrack.WRITE_BLOCKING)
                if (count > 0) {
                    val position = track.playbackHeadPosition
                    val now = System.nanoTime()
                    if (count % FRAME_BYTES != 0) timing.unavailable()
                    timing.written(count / FRAME_BYTES, item.sequence, offset + count == data.size, now)
                    timing.sample(position, now)
                } else {
                    timing.dropped()
                }
                count
            }
            if (written > 0) {
                offset += written
            } else {
                Log.w(TAG, "AudioTrack.write returned $written")
                break
            }
        }
    }

    companion object {
        private const val TAG = "AndroidAudioPlayback"
        private const val MAX_QUEUED_CHUNKS = 256
        private const val POLL_TIMEOUT_MS = 40L
        private const val IDLE_POLLS_BEFORE_PAUSE = 5
        private const val MAX_DRAIN_POLLS = 25
        private const val PREBUFFER_WAIT_MS = 80L
        private const val FRAME_BYTES = AudioConfig.BYTES_PER_SAMPLE * AudioConfig.CHANNEL_COUNT

        /**
         * Write in small ~40 ms slices (1920 bytes at 24 kHz mono 16-bit) so a barge-in flush
         * does not block waiting for a huge multi-second audio chunk to finish writing.
         */
        private const val WRITE_SLICE_BYTES = 1920
    }
}

/**
 * AudioTrack's unsigned 32-bit head wraps during playback, stays at the last rendered frame
 * while paused, and resets on flush. Sample before that reset. This monitor protects only counters.
 */
internal class PlaybackFrameTracker {
    private var renderedFrames = 0L
    private var pendingFrames = 0L
    private var head = 0
    private var latestChunk = 0L
    private var lastFinishedChunk = 0L
    private var interruptedThrough = 0L
    private var turnComplete = false
    private var progressNanos = 0L
    private var drainNanos = NO_DRAIN
    private var intact = true
    private var headValid = true
    private var totalValid = false

    @Synchronized
    fun start() {
        renderedFrames = 0L
        latestChunk = 0L
        lastFinishedChunk = 0L
        interrupt()
        flushed(interrupted = true)
        totalValid = true
    }

    @Synchronized
    fun queued(): Long {
        if (turnComplete) intact = true
        turnComplete = false
        drainNanos = NO_DRAIN
        return ++latestChunk
    }

    @Synchronized
    fun complete() {
        turnComplete = true
    }

    @Synchronized
    fun isTurnComplete(): Boolean = turnComplete

    @Synchronized
    fun interrupt() {
        interruptedThrough = latestChunk
        turnComplete = false
        intact = true
        drainNanos = NO_DRAIN
    }

    @Synchronized
    fun dropped() {
        intact = false
        drainNanos = NO_DRAIN
    }

    @Synchronized
    fun written(frames: Int, chunk: Long, finalSlice: Boolean, nowNanos: Long) {
        if (pendingFrames == 0L) progressNanos = nowNanos
        pendingFrames += frames
        if (finalSlice) lastFinishedChunk = chunk
    }

    /** Returns true while hardware still has unrendered frames. */
    @Synchronized
    fun sample(position: Int, nowNanos: Long): Boolean {
        val delta = (position.toLong() - head) and 0xffff_ffffL
        // A backwards or stale head is not a wrap unless we actually submitted that many frames.
        headValid = delta <= pendingFrames
        if (!headValid) {
            drainNanos = NO_DRAIN
        } else if (delta > 0L) {
            head = position
            renderedFrames += delta
            pendingFrames -= delta
            if (pendingFrames == 0L && lastFinishedChunk == latestChunk &&
                latestChunk > interruptedThrough && intact && fresh(nowNanos)
            ) {
                drainNanos = nowNanos
            }
            progressNanos = nowNanos
        }
        return pendingFrames > 0L
    }

    @Synchronized
    fun flushed(interrupted: Boolean) {
        if (!headValid || (!interrupted && pendingFrames > 0L)) totalValid = false
        if (interrupted || pendingFrames > 0L) drainNanos = NO_DRAIN
        head = 0
        pendingFrames = 0L
        headValid = true
    }

    @Synchronized
    fun unavailable() {
        totalValid = false
        drainNanos = NO_DRAIN
    }

    @Synchronized
    fun snapshot(nowNanos: Long): PlaybackTiming = PlaybackTiming(
        renderedMs = renderedFrames * 1_000L / AudioConfig.OUTPUT_SAMPLE_RATE_HZ,
        lastDrainNanos = drainNanos.takeIf { turnComplete && it != NO_DRAIN && totalValid && headValid },
        reliable = totalValid && headValid && (pendingFrames == 0L || fresh(nowNanos)),
    )

    // At 40 ms per write/poll, a gap of five observations cannot date a drain reliably.
    private fun fresh(nowNanos: Long) = nowNanos - progressNanos <= MAX_PROGRESS_GAP_NANOS

    private companion object {
        const val NO_DRAIN = Long.MIN_VALUE
        const val MAX_PROGRESS_GAP_NANOS = 200_000_000L
    }
}
