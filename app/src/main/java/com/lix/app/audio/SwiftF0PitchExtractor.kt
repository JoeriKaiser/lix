package com.lix.app.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.port.PitchExtractorPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import kotlin.math.abs

/**
 * On-device fundamental frequency (F0) detector backed by SwiftF0 (95,842 params, MIT license)
 * running on ONNX Runtime Android CPUExecutionProvider.
 *
 * Operates on 16 kHz mono 16-bit PCM with a 256-sample (16 ms) hop and replicates SwiftF0's
 * digital-silence peak guard (SILENCE_PEAK = 1e-3) so silent frames never emit phantom voicing.
 */
class SwiftF0PitchExtractor(
    context: Context,
) : PitchExtractorPort, AutoCloseable {
    private val appContext = context.applicationContext
    private val initLock = Any()

    @Volatile
    private var env: OrtEnvironment? = null

    @Volatile
    private var session: OrtSession? = null

    override suspend fun extractPitch(pcm16kMono: ByteArray): List<PitchFrame> {
        val sampleCount = pcm16kMono.size / 2
        if (sampleCount < HOP_SAMPLES) return emptyList()

        val ortPair = getOrCreateSession() ?: return emptyList()
        val (ortEnv, ortSession) = ortPair

        return withContext(Dispatchers.Default) {
            val audio = pcm16LeToFloat(pcm16kMono, sampleCount)
            try {
                val audioShape = longArrayOf(1L, audio.size.toLong())
                OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(audio), audioShape).use { audioTensor ->
                    OnnxTensor.createTensor(ortEnv, SPEECH_FMIN_HZ).use { fminTensor ->
                        OnnxTensor.createTensor(ortEnv, SPEECH_FMAX_HZ).use { fmaxTensor ->
                            val inputs = mapOf(
                                "audio" to audioTensor,
                                "fmin" to fminTensor,
                                "fmax" to fmaxTensor,
                            )
                            ortSession.run(inputs, REQUESTED_OUTPUTS).use { results ->
                                val pitchArr = extractRowFloats(results.get("pitch").orElse(null)?.value)
                                val confArr = extractRowFloats(results.get("confidence").orElse(null)?.value)
                                val frameCount = minOf(pitchArr.size, confArr.size)
                                if (frameCount == 0) return@withContext emptyList()

                                val frames = ArrayList<PitchFrame>(frameCount)
                                for (i in 0 until frameCount) {
                                    val hopStart = i * HOP_SAMPLES
                                    val hopEnd = minOf(audio.size, hopStart + HOP_SAMPLES)
                                    var peak = 0f
                                    for (k in hopStart until hopEnd) {
                                        val a = abs(audio[k])
                                        if (a > peak) peak = a
                                    }
                                    val conf = if (peak < SILENCE_PEAK) 0f else confArr[i]
                                    frames.add(
                                        PitchFrame(
                                            timeMs = i * FRAME_PERIOD_MS,
                                            pitchHz = pitchArr[i],
                                            confidence = conf,
                                        ),
                                    )
                                }
                                frames
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "SwiftF0 inference failed: ${e.message}", e)
                emptyList()
            }
        }
    }

    override fun close() {
        synchronized(initLock) {
            runCatching { session?.close() }
            session = null
            env = null
        }
    }

    private suspend fun getOrCreateSession(): Pair<OrtEnvironment, OrtSession>? {
        val existingEnv = env
        val existingSession = session
        if (existingEnv != null && existingSession != null) {
            return existingEnv to existingSession
        }
        val modelBytes = withContext(Dispatchers.IO) {
            try {
                appContext.assets.open(MODEL_ASSET_PATH).use { it.readBytes() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to read $MODEL_ASSET_PATH: ${e.message}", e)
                null
            }
        } ?: return null

        return withContext(Dispatchers.Default) {
            synchronized(initLock) {
                val e2 = env
                val s2 = session
                if (e2 != null && s2 != null) return@synchronized e2 to s2
                try {
                    val createdEnv = OrtEnvironment.getEnvironment()
                    val options = OrtSession.SessionOptions().apply {
                        setIntraOpNumThreads(2)
                        // Let ONNX Runtime threads sleep between debrief calls instead of busy-spinning.
                        addConfigEntry("session.intra_op.allow_spinning", "0")
                    }
                    val createdSession = options.use { createdEnv.createSession(modelBytes, it) }
                    env = createdEnv
                    session = createdSession
                    Log.i(TAG, "Loaded SwiftF0 ONNX model (${modelBytes.size} bytes)")
                    createdEnv to createdSession
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to initialize SwiftF0 ONNX session: ${e.message}", e)
                    null
                }
            }
        }
    }

    private fun pcm16LeToFloat(pcmBytes: ByteArray, sampleCount: Int): FloatArray {
        val out = FloatArray(sampleCount)
        var byteIdx = 0
        for (i in 0 until sampleCount) {
            val lo = pcmBytes[byteIdx].toInt() and 0xFF
            val hi = pcmBytes[byteIdx + 1].toInt()
            val sample = (hi shl 8) or lo
            out[i] = sample / 32768f
            byteIdx += 2
        }
        return out
    }

    private fun extractRowFloats(value: Any?): FloatArray = when (value) {
        is Array<*> -> when (val first = value.firstOrNull()) {
            is FloatArray -> first
            is DoubleArray -> FloatArray(first.size) { first[it].toFloat() }
            else -> FloatArray(0)
        }
        is FloatArray -> value
        is DoubleArray -> FloatArray(value.size) { value[it].toFloat() }
        else -> FloatArray(0)
    }

    companion object {
        private const val TAG = "SwiftF0PitchExtractor"
        private const val MODEL_ASSET_PATH = "models/swift_f0.onnx"
        private const val HOP_SAMPLES = 256
        private const val FRAME_PERIOD_MS = 16
        private const val SPEECH_FMIN_HZ = 65f
        private const val SPEECH_FMAX_HZ = 600f
        private const val SILENCE_PEAK = 1e-3f
        private val REQUESTED_OUTPUTS = setOf("pitch", "confidence")
    }
}
