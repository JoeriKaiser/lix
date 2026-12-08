package com.lix.app.audio

import kotlin.math.sqrt

/**
 * Allocation-free PCM signal helpers operating directly on 16-bit little-endian buffers.
 */
object PcmSignalProcessor {
    private const val MAX_SAMPLE_VALUE = 32768.0f

    /**
     * Computes normalized RMS amplitude in [0f, 1f] for a 16-bit little-endian PCM frame.
     * Applies gentle speech gain scaling so normal conversational volume reads clearly on meters.
     */
    fun computeNormalizedRms(pcm16Le: ByteArray, length: Int): Float {
        val sampleCount = length / 2
        if (sampleCount <= 0) return 0f

        var sumSquares = 0.0
        var idx = 0
        val limit = sampleCount * 2
        while (idx < limit) {
            val low = pcm16Le[idx].toInt() and 0xFF
            val high = pcm16Le[idx + 1].toInt()
            val sample = (high shl 8) or low
            val normalized = sample / MAX_SAMPLE_VALUE
            sumSquares += normalized * normalized
            idx += 2
        }

        val rms = sqrt(sumSquares / sampleCount).toFloat()
        return (rms * 3.5f).coerceIn(0f, 1f)
    }
}
