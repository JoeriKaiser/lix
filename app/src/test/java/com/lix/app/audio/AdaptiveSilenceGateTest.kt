package com.lix.app.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveSilenceGateTest {

    @Test
    fun `gates pure silence, flushes pre-roll on speech onset, and holds hangover tail`() {
        val gate = AdaptiveSilenceGate(
            preRollFrames = 3,
            hangoverFrames = 2,
            minSpeechRms = 0.05f,
            noiseMultiplier = 2.0f,
        )

        val emitted = mutableListOf<Byte>()
        var streamEndCount = 0
        fun push(tag: Byte, rms: Float) {
            val buf = byteArrayOf(tag, 0)
            gate.processFrame(
                frame = buf,
                length = buf.size,
                rms = rms,
                emit = { frame, _ -> emitted.add(frame[0]) },
                onStreamEnded = { streamEndCount += 1 },
            )
        }

        // 5 silent frames: all gated, last 3 retained in pre-roll ring, no stream-end yet.
        for (i in 1..5) push(i.toByte(), 0.005f)
        assertEquals(emptyList<Byte>(), emitted)
        assertEquals(5L, gate.gatedFrameCount)
        assertEquals(0, streamEndCount)

        // Speech onset at frame 6: flushes pre-roll [3, 4, 5] then emits [6].
        push(6, 0.25f)
        assertEquals(listOf<Byte>(3, 4, 5, 6), emitted)
        assertEquals(0, streamEndCount)

        // 2 silent hangover frames still pass through; on the final hangover frame stream-end fires once.
        push(7, 0.005f)
        assertEquals(0, streamEndCount)
        push(8, 0.005f)
        assertEquals(1, streamEndCount)
        push(9, 0.005f)
        assertEquals(listOf<Byte>(3, 4, 5, 6, 7, 8), emitted)
        assertEquals(6L, gate.gatedFrameCount)
        assertEquals(1, streamEndCount)
    }

    @Test
    fun `setHangoverDurationMs scales hangover frames from Stage 0 (1400ms) down to Stage 3 (700ms)`() {
        val gate = AdaptiveSilenceGate()
        gate.setHangoverDurationMs(1_400)
        assertEquals(70, gate.currentHangoverFrames())

        gate.setHangoverDurationMs(700)
        assertEquals(35, gate.currentHangoverFrames())

        // Clamps extreme values safely
        gate.setHangoverDurationMs(100)
        assertEquals(35, gate.currentHangoverFrames())
        gate.setHangoverDurationMs(5_000)
        assertEquals(75, gate.currentHangoverFrames())
    }

    @Test
    fun `reused capture buffer and concurrent resets stay thread-safe and preserve pre-roll order`() {
        val gate = AdaptiveSilenceGate(
            preRollFrames = 3,
            hangoverFrames = 2,
            minSpeechRms = 0.05f,
            noiseMultiplier = 2.0f,
        )

        // Reuse one mutable ByteArray just like AndroidAudioCapture does on its hot thread.
        val sharedBuffer = ByteArray(4)
        val emitted = mutableListOf<Byte>()
        for (i in 1..5) {
            sharedBuffer[0] = i.toByte()
            gate.processFrame(sharedBuffer, sharedBuffer.size, 0.005f, emit = { f, _ -> emitted.add(f[0]) })
        }
        sharedBuffer[0] = 6
        gate.processFrame(sharedBuffer, sharedBuffer.size, 0.25f, emit = { f, _ -> emitted.add(f[0]) })
        assertEquals(listOf<Byte>(3, 4, 5, 6), emitted)

        // Exercise concurrent processFrame() + reset() across threads to confirm zero race exceptions.
        var failure: Throwable? = null
        val resetThread = Thread {
            try {
                repeat(500) { gate.reset() }
            } catch (t: Throwable) {
                failure = t
            }
        }
        resetThread.start()
        repeat(2_000) { idx ->
            sharedBuffer[0] = (idx and 0x7F).toByte()
            val rms = if (idx % 10 == 0) 0.25f else 0.005f
            gate.processFrame(sharedBuffer, sharedBuffer.size, rms, emit = { _, _ -> })
        }
        resetThread.join()
        assertEquals(null, failure)
    }
}
