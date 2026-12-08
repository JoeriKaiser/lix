package com.lix.app.audio

import com.lix.app.transport.gemini.GeminiTurnAuditor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavEncoderTest {

    @Test
    fun `encodes valid 44-byte RIFF WAVE header for 16kHz mono 16-bit PCM`() {
        val pcm = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
        val wav = WavEncoder.encodePcm16kMono(pcm, sampleRateHz = 16_000)

        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm.size, bb.getInt(4))
        assertEquals(1.toShort(), bb.getShort(20)) // PCM
        assertEquals(1.toShort(), bb.getShort(22)) // mono
        assertEquals(16_000, bb.getInt(24))
        assertEquals(32_000, bb.getInt(28)) // byteRate
        assertEquals(16.toShort(), bb.getShort(34))
        assertEquals(pcm.size, bb.getInt(40))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test
    fun `TurnAudioBuffer caps memory at maxBytes and clears on snapshot`() {
        val buf = TurnAudioBuffer(maxBytes = 10)
        buf.append(byteArrayOf(1, 2, 3, 4, 5, 6), 6)
        buf.append(byteArrayOf(7, 8, 9, 10, 11, 12), 6)

        val snap = buf.snapshotAndClear()
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), snap)
        assertEquals(0, buf.snapshotAndClear().size)
    }

    @Test
    fun `normalizeCjkSpacing collapses spaces between CJK ideographs while preserving Latin spaces`() {
        assertEquals("你还好吗", GeminiTurnAuditor.normalizeCjkSpacing("你 还 好 吗"))
        assertEquals("你好吗？", GeminiTurnAuditor.normalizeCjkSpacing("你好 吗？"))
        assertEquals("hello world 你还好吗", GeminiTurnAuditor.normalizeCjkSpacing("hello world 你 还 好 吗"))
    }
}
