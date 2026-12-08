package com.lix.app.domain.model

/**
 * Shared PCM audio format invariants between Android audio I/O and the live voice transport.
 *
 * Gemini Live expects 16-bit little-endian mono PCM at 16 kHz upstream and returns
 * 16-bit little-endian mono PCM at 24 kHz downstream.
 */
object AudioConfig {
    const val INPUT_SAMPLE_RATE_HZ = 16_000
    const val OUTPUT_SAMPLE_RATE_HZ = 24_000
    const val CHANNEL_COUNT = 1
    const val BYTES_PER_SAMPLE = 2

    /** 20 ms frames balance low end-to-end latency with reasonable WebSocket framing overhead. */
    const val INPUT_FRAME_DURATION_MS = 20
    const val INPUT_FRAME_SAMPLES = (INPUT_SAMPLE_RATE_HZ * INPUT_FRAME_DURATION_MS) / 1_000
    const val INPUT_FRAME_BYTES = INPUT_FRAME_SAMPLES * CHANNEL_COUNT * BYTES_PER_SAMPLE

    const val INPUT_MIME_TYPE = "audio/pcm;rate=$INPUT_SAMPLE_RATE_HZ"
}
