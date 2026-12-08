package com.lix.app.audio

import com.lix.app.domain.model.AudioConfig
import kotlin.math.roundToInt

data class DecodedWav(
    val sampleRateHz: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val pcmBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedWav) return false
        return sampleRateHz == other.sampleRateHz &&
            channels == other.channels &&
            bitsPerSample == other.bitsPerSample &&
            pcmBytes.contentEquals(other.pcmBytes)
    }

    override fun hashCode(): Int {
        var result = sampleRateHz
        result = 31 * result + channels
        result = 31 * result + bitsPerSample
        result = 31 * result + pcmBytes.contentHashCode()
        return result
    }
}

/**
 * Pure Kotlin RIFF/WAVE parser and linear resampler for converting cached reference TTS WAV
 * files (typically 24 kHz mono) into 16 kHz mono 16-bit PCM for on-device SwiftF0 analysis.
 */
object WavDecoder {

    private const val MIN_SAMPLE_RATE_HZ = 8_000
    private const val MAX_SAMPLE_RATE_HZ = 192_000

    fun parseWav(wavBytes: ByteArray): DecodedWav? {
        if (wavBytes.size < 44) return null
        if (!matchesTag(wavBytes, 0, "RIFF") || !matchesTag(wavBytes, 8, "WAVE")) return null

        val totalLen = wavBytes.size.toLong()
        var cursor = 12L
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var pcmData: ByteArray? = null

        while (cursor + 8L <= totalLen) {
            val offsetInt = cursor.toInt()
            val chunkSize = readUInt32Le(wavBytes, offsetInt + 4)
            val dataStart = cursor + 8L
            if (dataStart > totalLen) break
            val safeEnd = minOf(totalLen, dataStart + chunkSize).toInt()
            val dataStartInt = dataStart.toInt()

            when {
                matchesTag(wavBytes, offsetInt, "fmt ") && safeEnd - dataStartInt >= 16 -> {
                    audioFormat = readShortLe(wavBytes, dataStartInt)
                    channels = readShortLe(wavBytes, dataStartInt + 2)
                    sampleRate = readIntLe(wavBytes, dataStartInt + 4)
                    bitsPerSample = readShortLe(wavBytes, dataStartInt + 14)
                }

                matchesTag(wavBytes, offsetInt, "data") -> {
                    if (safeEnd > dataStartInt) {
                        pcmData = wavBytes.copyOfRange(dataStartInt, safeEnd)
                    } else {
                        pcmData = ByteArray(0)
                    }
                }
            }

            // RIFF chunks are word-aligned (even byte boundary); use Long arithmetic to avoid Int overflow.
            val paddedSize = chunkSize + (chunkSize and 1L)
            val nextCursor = dataStart + paddedSize
            if (nextCursor <= cursor || nextCursor > totalLen) break
            cursor = nextCursor
        }

        val data = pcmData ?: return null
        if (audioFormat != 1 ||
            channels !in 1..2 ||
            bitsPerSample != 16 ||
            sampleRate !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ
        ) {
            return null
        }
        return DecodedWav(
            sampleRateHz = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            pcmBytes = data,
        )
    }

    /**
     * Decodes a 16-bit PCM WAV byte array and resamples to 16 kHz mono 16-bit little-endian PCM.
     */
    fun toPcm16kMono(wavBytes: ByteArray): ByteArray? {
        val decoded = parseWav(wavBytes) ?: return null
        val monoSamples = extractMonoSamples(decoded.pcmBytes, decoded.channels)
        if (monoSamples.isEmpty()) return ByteArray(0)

        val resampled = if (decoded.sampleRateHz == AudioConfig.INPUT_SAMPLE_RATE_HZ) {
            monoSamples
        } else {
            resampleLinear(monoSamples, decoded.sampleRateHz, AudioConfig.INPUT_SAMPLE_RATE_HZ)
        }
        return encodeSamplesLe(resampled)
    }

    private fun extractMonoSamples(pcmBytes: ByteArray, channels: Int): ShortArray {
        val bytesPerFrame = channels * 2
        val frameCount = pcmBytes.size / bytesPerFrame
        val out = ShortArray(frameCount)
        for (i in 0 until frameCount) {
            val base = i * bytesPerFrame
            if (channels == 1) {
                out[i] = readSignedShortLe(pcmBytes, base)
            } else {
                val left = readSignedShortLe(pcmBytes, base).toInt()
                val right = readSignedShortLe(pcmBytes, base + 2).toInt()
                out[i] = ((left + right) / 2).toShort()
            }
        }
        return out
    }

    private fun resampleLinear(input: ShortArray, srcRate: Int, dstRate: Int): ShortArray {
        if (input.size <= 1 || srcRate == dstRate) return input
        val outLen = ((input.size.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, input.lastIndex)
            val idx1 = (idx0 + 1).coerceAtMost(input.lastIndex)
            val frac = srcPos - idx0
            val interpolated = input[idx0] * (1.0 - frac) + input[idx1] * frac
            out[i] = interpolated.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun encodeSamplesLe(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun matchesTag(buf: ByteArray, offset: Int, tag: String): Boolean {
        if (offset < 0 || offset + 4 > buf.size) return false
        for (i in 0 until 4) {
            if (buf[offset + i].toInt().toChar() != tag[i]) return false
        }
        return true
    }

    private fun readShortLe(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun readSignedShortLe(buf: ByteArray, offset: Int): Short =
        ((buf[offset].toInt() and 0xFF) or (buf[offset + 1].toInt() shl 8)).toShort()

    private fun readIntLe(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)

    private fun readUInt32Le(buf: ByteArray, offset: Int): Long =
        readIntLe(buf, offset).toLong() and 0xFFFFFFFFL
}
