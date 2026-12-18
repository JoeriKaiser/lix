package com.lix.app.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.util.Log
import com.lix.app.domain.model.AudioConfig
import com.lix.app.domain.port.AudioCapturePort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Low-latency 16 kHz mono 16-bit PCM capture using Android's VOICE_COMMUNICATION pipeline
 * and hardware AcousticEchoCanceler.
 */
class AndroidAudioCapture : AudioCapturePort {
    private val _inputLevel = MutableStateFlow(0f)
    override val inputLevel: StateFlow<Float> = _inputLevel.asStateFlow()

    private val _isAecActive = MutableStateFlow(false)
    override val isAecActive: StateFlow<Boolean> = _isAecActive.asStateFlow()

    private val running = AtomicBoolean(false)
    private var captureThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    // RECORD_AUDIO runtime permission is verified in MainActivity before starting any voice session.
    @SuppressLint("MissingPermission")
    override fun start(onFrame: (buffer: ByteArray, length: Int) -> Unit) {
        if (!running.compareAndSet(false, true)) return

        var record: AudioRecord? = null
        try {
            val minBufferSize = AudioRecord.getMinBufferSize(
                AudioConfig.INPUT_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            require(minBufferSize > 0) { "Unsupported AudioRecord configuration (minBuffer=$minBufferSize)" }

            val bufferSize = maxOf(minBufferSize * 2, AudioConfig.INPUT_FRAME_BYTES * 8)
            record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                AudioConfig.INPUT_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                error("AudioRecord failed to initialize")
            }

            audioRecord = record
            attachHardwareEffects(record.audioSessionId)
            record.startRecording()

            val activeRecord = record
            val thread = Thread(
                {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    // Reused fixed 20 ms frame buffer avoids GC churn on the audio capture thread.
                    val frameBuffer = ByteArray(AudioConfig.INPUT_FRAME_BYTES)
                    var smoothedLevel = 0f
                    var lastEmittedLevel = 0f
                    var framesSinceLevelEmit = 0
                    var consecutiveErrors = 0

                    while (running.get()) {
                        val bytesRead = activeRecord.read(
                            frameBuffer,
                            0,
                            frameBuffer.size,
                            AudioRecord.READ_BLOCKING,
                        )
                        if (bytesRead > 0) {
                            consecutiveErrors = 0
                            val rms = PcmSignalProcessor.computeNormalizedRms(frameBuffer, bytesRead)
                            smoothedLevel = (smoothedLevel * 0.65f) + (rms * 0.35f)
                            framesSinceLevelEmit += 1
                            if (framesSinceLevelEmit >= METER_EMIT_STRIDE_FRAMES) {
                                framesSinceLevelEmit = 0
                                val nextLevel = if (smoothedLevel < METER_ZERO_FLOOR) 0f else smoothedLevel
                                if (abs(nextLevel - lastEmittedLevel) >= METER_MIN_DELTA ||
                                    (nextLevel == 0f && lastEmittedLevel != 0f)
                                ) {
                                    lastEmittedLevel = nextLevel
                                    _inputLevel.value = nextLevel
                                }
                            }
                            onFrame(frameBuffer, bytesRead)
                        } else if (bytesRead < 0) {
                            consecutiveErrors += 1
                            if (consecutiveErrors == 1 || consecutiveErrors % ERROR_LOG_STRIDE == 0) {
                                Log.w(TAG, "AudioRecord.read returned error code $bytesRead (count=$consecutiveErrors)")
                            }
                            if (bytesRead == AudioRecord.ERROR_DEAD_OBJECT || consecutiveErrors >= MAX_CONSECUTIVE_READ_ERRORS) {
                                Log.e(TAG, "Stopping audio capture loop after persistent read error $bytesRead")
                                break
                            }
                            try {
                                Thread.sleep(ERROR_BACKOFF_MS)
                            } catch (_: InterruptedException) {
                                Thread.currentThread().interrupt()
                                break
                            }
                        }
                    }
                    _inputLevel.value = 0f
                },
                "lix-audio-capture",
            )
            captureThread = thread
            thread.start()
        } catch (t: Throwable) {
            releaseEffects()
            runCatching { record?.stop() }
            runCatching { record?.release() }
            audioRecord = null
            captureThread = null
            _inputLevel.value = 0f
            running.set(false)
            throw t
        }
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return

        try {
            audioRecord?.stop()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "AudioRecord stop ignored: ${e.message}")
        }

        try {
            captureThread?.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        captureThread = null

        releaseEffects()

        audioRecord?.release()
        audioRecord = null
        _inputLevel.value = 0f
    }

    private fun releaseEffects() {
        aec?.release()
        aec = null
        noiseSuppressor?.release()
        noiseSuppressor = null
        _isAecActive.value = false
    }

    private fun attachHardwareEffects(sessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) {
            val effect = AcousticEchoCanceler.create(sessionId)
            if (effect != null) {
                effect.enabled = true
                aec = effect
                _isAecActive.value = effect.enabled
                Log.i(TAG, "Hardware AEC enabled=${effect.enabled}")
            }
        } else {
            _isAecActive.value = false
            Log.w(TAG, "Hardware AEC not available on this device")
        }

        if (NoiseSuppressor.isAvailable()) {
            val ns = NoiseSuppressor.create(sessionId)
            if (ns != null) {
                ns.enabled = true
                noiseSuppressor = ns
            }
        }
    }

    companion object {
        private const val TAG = "AndroidAudioCapture"
        private const val ERROR_BACKOFF_MS = 20L
        private const val ERROR_LOG_STRIDE = 25
        private const val MAX_CONSECUTIVE_READ_ERRORS = 50
        private const val METER_EMIT_STRIDE_FRAMES = 3
        private const val METER_MIN_DELTA = 0.005f
        private const val METER_ZERO_FLOOR = 0.003f
    }
}
