package com.lix.app.audio

import com.lix.app.domain.model.AudioConfig
import java.io.ByteArrayOutputStream

/**
 * Minimal RIFF/WAVE header encoder for raw 16-bit mono PCM buffers.
 */
object WavEncoder {
    private const val HEADER_SIZE = 44
    private const val BITS_PER_SAMPLE = 16
    private const val CHANNELS = 1

    fun encodePcm16kMono(
        pcmBytes: ByteArray,
        sampleRateHz: Int = AudioConfig.INPUT_SAMPLE_RATE_HZ,
    ): ByteArray {
        val dataSize = pcmBytes.size
        val byteRate = sampleRateHz * CHANNELS * (BITS_PER_SAMPLE / 8)
        val blockAlign = CHANNELS * (BITS_PER_SAMPLE / 8)
        val riffChunkSize = 36 + dataSize
        val out = ByteArray(HEADER_SIZE + dataSize)

        // "RIFF"
        out[0] = 'R'.code.toByte(); out[1] = 'I'.code.toByte(); out[2] = 'F'.code.toByte(); out[3] = 'F'.code.toByte()
        writeIntLe(out, 4, riffChunkSize)
        // "WAVE"
        out[8] = 'W'.code.toByte(); out[9] = 'A'.code.toByte(); out[10] = 'V'.code.toByte(); out[11] = 'E'.code.toByte()
        // "fmt "
        out[12] = 'f'.code.toByte(); out[13] = 'm'.code.toByte(); out[14] = 't'.code.toByte(); out[15] = ' '.code.toByte()
        writeIntLe(out, 16, 16) // PCM fmt chunk size
        writeShortLe(out, 20, 1) // AudioFormat = 1 (PCM)
        writeShortLe(out, 22, CHANNELS)
        writeIntLe(out, 24, sampleRateHz)
        writeIntLe(out, 28, byteRate)
        writeShortLe(out, 32, blockAlign)
        writeShortLe(out, 34, BITS_PER_SAMPLE)
        // "data"
        out[36] = 'd'.code.toByte(); out[37] = 'a'.code.toByte(); out[38] = 't'.code.toByte(); out[39] = 'a'.code.toByte()
        writeIntLe(out, 40, dataSize)

        System.arraycopy(pcmBytes, 0, out, HEADER_SIZE, dataSize)
        return out
    }

    private fun writeIntLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}

/**
 * Thread-safe bounded accumulator for the learner's current spoken turn (16 kHz mono 16-bit PCM).
 * Caps memory at [maxBytes] (default 8 seconds = 256 KB) so raw audio can be sent to the blind
 * multimodal Tier 2 auditor whenever streaming ASR disagrees with the active target phrase.
 */
class TurnAudioBuffer(
    private val maxBytes: Int = MAX_TURN_AUDIO_BYTES,
) {
    private val lock = Any()
    private val stream = ByteArrayOutputStream(INITIAL_CAPACITY_BYTES)

    fun append(frame: ByteArray, length: Int) {
        if (length <= 0) return
        synchronized(lock) {
            val remaining = maxBytes - stream.size()
            if (remaining <= 0) return
            stream.write(frame, 0, minOf(length, remaining))
        }
    }

    fun snapshotAndClear(): ByteArray = synchronized(lock) {
        if (stream.size() == 0) return ByteArray(0)
        val bytes = stream.toByteArray()
        stream.reset()
        bytes
    }

    fun clear() {
        synchronized(lock) {
            stream.reset()
        }
    }

    companion object {
        private const val INITIAL_CAPACITY_BYTES = 32_000 // ~1s
        const val MAX_TURN_AUDIO_BYTES = 16_000 * 2 * 8 // 8s max (~256 KB)
        const val MIN_AUDITABLE_BYTES = 16_000 * 2 * 3 / 10 // 300ms (~9.6 KB)
    }
}
