package com.lix.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.util.Log
import com.lix.app.domain.model.AudioConfig
import com.lix.app.domain.port.ClipPlaybackPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Off-main-thread AudioTrack player for short post-call Replay & Fix clips
 * (16 kHz raw learner PCM and cached native reference WAV clips with optional 0.75x pitch-preserved speed).
 *
 * All [AudioTrack] lifecycle calls (create, write, pause, flush, stop, release) are strictly
 * serialized on a single IO thread so UI-thread [stop] calls never race with JNI writes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidClipPlayer : ClipPlaybackPort {
    private val playbackDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + playbackDispatcher)
    private val generation = AtomicLong(0L)
    private var playbackJob: Job? = null

    override fun playPcm16k(pcm16kBytes: ByteArray) {
        if (pcm16kBytes.isEmpty()) return
        startPlayback(
            pcmBytes = pcm16kBytes,
            sampleRateHz = AudioConfig.INPUT_SAMPLE_RATE_HZ,
            channels = 1,
            speed = 1.0f,
        )
    }

    override fun playWav(wavBytes: ByteArray, speed: Float) {
        val decoded = WavDecoder.parseWav(wavBytes) ?: run {
            Log.w(TAG, "Ignoring malformed reference WAV clip (${wavBytes.size} bytes)")
            return
        }
        if (decoded.pcmBytes.isEmpty()) return
        startPlayback(
            pcmBytes = decoded.pcmBytes,
            sampleRateHz = decoded.sampleRateHz,
            channels = decoded.channels,
            speed = speed.coerceIn(0.5f, 1.5f),
        )
    }

    override fun stop() {
        generation.incrementAndGet()
        playbackJob?.cancel()
        playbackJob = null
    }

    private fun startPlayback(
        pcmBytes: ByteArray,
        sampleRateHz: Int,
        channels: Int,
        speed: Float,
    ) {
        val myGen = generation.incrementAndGet()
        playbackJob?.cancel()
        playbackJob = scope.launch {
            if (myGen != generation.get()) return@launch
            val channelMask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val minBuf = AudioTrack.getMinBufferSize(sampleRateHz, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) {
                Log.w(TAG, "Unsupported clip AudioTrack config (rate=$sampleRateHz, ch=$channels)")
                return@launch
            }
            val bufferSizeBytes = maxOf(minBuf * 2, WRITE_SLICE_BYTES * 2)

            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRateHz)
                            .setChannelMask(channelMask)
                            .build(),
                    )
                    .setBufferSizeInBytes(bufferSizeBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to create clip AudioTrack: ${e.message}")
                return@launch
            }

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                return@launch
            }

            var completedNormally = false
            try {
                if (speed != 1.0f) {
                    track.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1.0f)
                }
                track.play()
                var offset = 0
                while (offset < pcmBytes.size && isActive && myGen == generation.get()) {
                    val toWrite = minOf(WRITE_SLICE_BYTES, pcmBytes.size - offset)
                    val written = track.write(pcmBytes, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                }
                if (isActive && myGen == generation.get()) {
                    // Cancellable drain wait sized to the actual AudioTrack buffer and playback speed.
                    val bytesPerSecond = sampleRateHz.toDouble() * channels * 2.0
                    val tailMs = ((bufferSizeBytes.toDouble() / bytesPerSecond) * 1000.0 / speed)
                        .toLong().coerceIn(80L, 600L)
                    delay(tailMs)
                    completedNormally = isActive && myGen == generation.get()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Clip playback interrupted: ${e.message}")
            } finally {
                safeRelease(track, flushImmediately = !completedNormally)
            }
        }
    }

    private fun safeRelease(track: AudioTrack, flushImmediately: Boolean) {
        try {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                if (flushImmediately) {
                    track.pause()
                    track.flush()
                }
                track.stop()
            }
        } catch (_: IllegalStateException) {
            // Track may already be stopped.
        } finally {
            track.release()
        }
    }

    companion object {
        private const val TAG = "AndroidClipPlayer"

        /** ~42 ms at 24 kHz or ~64 ms at 16 kHz so cancellation stops promptly without blocking. */
        private const val WRITE_SLICE_BYTES = 2048
    }
}
