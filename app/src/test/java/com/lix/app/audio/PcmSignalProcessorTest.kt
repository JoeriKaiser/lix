package com.lix.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmSignalProcessorTest {

    @Test
    fun `silence produces zero RMS and empty input does not fail`() {
        assertEquals(0f, PcmSignalProcessor.computeNormalizedRms(ByteArray(0), 0), 0.0001f)
        assertEquals(0f, PcmSignalProcessor.computeNormalizedRms(ByteArray(640), 640), 0.0001f)
    }

    @Test
    fun `full scale 16-bit PCM signal saturates cleanly at 1`() {
        // Little-endian 32767 = 0xFF, 0x7F
        val fullScale = ByteArray(100) { idx ->
            if (idx % 2 == 0) 0xFF.toByte() else 0x7F.toByte()
        }
        val level = PcmSignalProcessor.computeNormalizedRms(fullScale, fullScale.size)
        assertEquals(1f, level, 0.0001f)
    }

    @Test
    fun `moderate speech signal lands strictly between 0 and 1`() {
        // Little-endian 2048 = 0x00, 0x08
        val speech = ByteArray(640) { idx ->
            if (idx % 2 == 0) 0x00.toByte() else 0x08.toByte()
        }
        val level = PcmSignalProcessor.computeNormalizedRms(speech, speech.size)
        assertTrue("Expected moderate level in (0.1, 0.5), got $level", level in 0.1f..0.5f)
    }
}
