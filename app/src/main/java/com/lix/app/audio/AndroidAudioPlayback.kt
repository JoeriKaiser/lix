package com.lix.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.lix.app.domain.model.AudioConfig
import com.lix.app.domain.port.AudioPlaybackPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Low-latency 24 kHz mono 16-bit PCM streaming playback engine with:
 * - Lazy start and drain-then-pause on [markTurnComplete] to eliminate AudioFlinger underrun restarts.
 * - Generation-tagged flushing with 40 ms write slices for immediate barge-in silence.
 */
class AndroidAudioPlayback : AudioPlaybackPort {
    private data class QueuedChunk(
        val generation: Long,
        val bytes: ByteArray,
    )

    private val _queuedChunks = MutableStateFlow(0)
    override val queuedChunks: StateFlow<Int> = _queuedChunks.asStateFlow()

    private val running = AtomicBoolean(false)
    private val turnComplete = AtomicBoolean(false)
    private val trackPlaying = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val queue = LinkedBlockingQueue<QueuedChunk>(MAX_QUEUED_CHUNKS)
    private val trackLock = Any()

    private var audioTrack: AudioTrack? = null
    private var playbackThread: Thread? = null
    private var idlePollsAfterTurnComplete = 0

    override fun start() {
        if (!running.compareAndSet(false, true)) return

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

        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            running.set(false)
            error("AudioTrack failed to initialize")
        }

        turnComplete.set(false)
        trackPlaying.set(false)
        idlePollsAfterTurnComplete = 0

        synchronized(trackLock) {
            audioTrack = track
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
                    if (!trackPlaying.get() && queue.isEmpty() && !turnComplete.get()) {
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
        if (!running.get() || pcm24kBytes.isEmpty()) return
        turnComplete.set(false)
        val item = QueuedChunk(generation.get(), pcm24kBytes)
        if (!queue.offer(item)) {
            queue.poll()
            queue.offer(item)
        }
        _queuedChunks.value = queue.size
    }

    override fun markTurnComplete() {
        turnComplete.set(true)
    }

    override fun flush() {
        generation.incrementAndGet()
        turnComplete.set(false)
        queue.clear()
        _queuedChunks.value = 0

        synchronized(trackLock) {
            val track = audioTrack ?: return
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                try {
                    if (trackPlaying.compareAndSet(true, false)) {
                        track.pause()
                    }
                    track.flush()
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "AudioTrack flush ignored: ${e.message}")
                }
            }
        }
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return

        generation.incrementAndGet()
        turnComplete.set(false)
        queue.clear()
        _queuedChunks.value = 0

        playbackThread?.interrupt()
        try {
            playbackThread?.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        playbackThread = null

        synchronized(trackLock) {
            val track = audioTrack
            audioTrack = null
            trackPlaying.set(false)
            if (track != null) {
                try {
                    track.pause()
                    track.flush()
                    track.stop()
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "AudioTrack stop ignored: ${e.message}")
                } finally {
                    track.release()
                }
            }
        }
    }

    private fun handleIdlePoll() {
        if (!trackPlaying.get() || !turnComplete.get() || queue.isNotEmpty()) return
        idlePollsAfterTurnComplete += 1
        // Allow ~200 ms for the hardware ring buffer to finish playing the final syllable before pausing.
        if (idlePollsAfterTurnComplete < IDLE_POLLS_BEFORE_PAUSE) return

        synchronized(trackLock) {
            val track = audioTrack ?: return
            if (queue.isNotEmpty() || !turnComplete.get()) return
            if (track.state == AudioTrack.STATE_INITIALIZED && trackPlaying.compareAndSet(true, false)) {
                try {
                    track.pause()
                    track.flush()
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "AudioTrack idle pause ignored: ${e.message}")
                }
            }
        }
        idlePollsAfterTurnComplete = 0
    }

    private fun writeChunk(item: QueuedChunk) {
        var offset = 0
        val data = item.bytes
        while (offset < data.size && running.get() && item.generation == generation.get()) {
            val slice = minOf(WRITE_SLICE_BYTES, data.size - offset)
            val written = synchronized(trackLock) {
                val track = audioTrack ?: return
                if (item.generation != generation.get()) return
                if (trackPlaying.compareAndSet(false, true)) {
                    track.play()
                }
                track.write(data, offset, slice, AudioTrack.WRITE_BLOCKING)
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
        private const val PREBUFFER_WAIT_MS = 80L

        /**
         * Write in small ~40 ms slices (1920 bytes at 24 kHz mono 16-bit) so a barge-in flush
         * does not block waiting for a huge multi-second audio chunk to finish writing.
         */
        private const val WRITE_SLICE_BYTES = 1920
    }
}
