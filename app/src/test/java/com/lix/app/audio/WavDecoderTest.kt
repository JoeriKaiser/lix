package com.lix.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class WavDecoderTest {

    @Test
    fun `parses 24 kHz mono WAV and resamples cleanly to 16 kHz mono PCM`() {
        val pcm24k = ByteArray(2400 * 2) { idx -> (idx % 127).toByte() }
        val wav24k = WavEncoder.encodePcm16kMono(pcm24k, sampleRateHz = 24_000)

        val decoded = WavDecoder.parseWav(wav24k)
        assertNotNull(decoded)
        assertEquals(24_000, decoded!!.sampleRateHz)
        assertEquals(1, decoded.channels)
        assertEquals(16, decoded.bitsPerSample)
        assertEquals(pcm24k.size, decoded.pcmBytes.size)

        val pcm16k = WavDecoder.toPcm16kMono(wav24k)
        assertNotNull(pcm16k)
        assertEquals(1600 * 2, pcm16k!!.size)
    }

    @Test
    fun `downmixes stereo 16 kHz WAV and skips odd-length extra RIFF chunks`() {
        // Stereo frame: left = 1000, right = 3000 -> mono average = 2000.
        val stereoData = ByteArray(8)
        writeShortLe(stereoData, 0, 1000)
        writeShortLe(stereoData, 2, 3000)
        writeShortLe(stereoData, 4, -2000)
        writeShortLe(stereoData, 6, 0)

        val wav = buildCustomWav(
            sampleRate = 16_000,
            channels = 2,
            extraOddJunkBytes = byteArrayOf(0x11, 0x22, 0x33), // 3 bytes -> 1 pad byte
            dataBytes = stereoData,
        )

        val mono = requireNotNull(WavDecoder.toPcm16kMono(wav))
        assertEquals(4, mono.size)
        assertEquals(2000, readSignedShortLe(mono, 0))
        assertEquals(-1000, readSignedShortLe(mono, 2))
    }

    @Test
    fun `rejects corrupt chunk sizes, Int MAX_VALUE overflow, and extreme sample rates safely`() {
        assertNull(WavDecoder.parseWav(byteArrayOf(1, 2, 3, 4)))
        assertNull(WavDecoder.toPcm16kMono("not a wav file at all, just plain text bytes".toByteArray()))

        // Malformed chunkSize = Int.MAX_VALUE must not overflow Int arithmetic or crash.
        val overflowWav = WavEncoder.encodePcm16kMono(ByteArray(64), 16_000)
        writeIntLe(overflowWav, 40, Int.MAX_VALUE)
        val parsedOverflow = WavDecoder.parseWav(overflowWav)
        assertNotNull(parsedOverflow)
        assertEquals(64, parsedOverflow!!.pcmBytes.size)

        // Malformed JUNK chunk with Int.MAX_VALUE size must terminate safely without crashing.
        val badJunk = buildCustomWav(
            sampleRate = 16_000,
            channels = 1,
            extraOddJunkBytes = byteArrayOf(1, 2),
            dataBytes = ByteArray(32),
            overrideJunkChunkSize = Int.MAX_VALUE,
        )
        assertNull(WavDecoder.parseWav(badJunk))

        // Extreme sample rates (1 Hz or 500 kHz) must be rejected to prevent OOM during resampling.
        val rate1Hz = WavEncoder.encodePcm16kMono(ByteArray(320), sampleRateHz = 1)
        assertNull(WavDecoder.parseWav(rate1Hz))
        val rate500kHz = WavEncoder.encodePcm16kMono(ByteArray(320), sampleRateHz = 500_000)
        assertNull(WavDecoder.parseWav(rate500kHz))

        assertTrue(WavDecoder.toPcm16kMono(WavEncoder.encodePcm16kMono(ByteArray(320), 16_000))!!.size == 320)
    }

    private fun buildCustomWav(
        sampleRate: Int,
        channels: Int,
        extraOddJunkBytes: ByteArray,
        dataBytes: ByteArray,
        overrideJunkChunkSize: Int? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray())
        out.write(ByteArray(4)) // placeholder
        out.write("WAVE".toByteArray())

        // fmt chunk (16 bytes)
        out.write("fmt ".toByteArray())
        val fmt = ByteArray(20)
        writeIntLe(fmt, 0, 16)
        writeShortLe(fmt, 4, 1)
        writeShortLe(fmt, 6, channels)
        writeIntLe(fmt, 8, sampleRate)
        writeIntLe(fmt, 12, sampleRate * channels * 2)
        writeShortLe(fmt, 16, channels * 2)
        writeShortLe(fmt, 18, 16)
        out.write(fmt)

        // JUNK chunk with odd length + word-alignment pad byte
        out.write("JUNK".toByteArray())
        val junkLenBuf = ByteArray(4)
        writeIntLe(junkLenBuf, 0, overrideJunkChunkSize ?: extraOddJunkBytes.size)
        out.write(junkLenBuf)
        out.write(extraOddJunkBytes)
        if (extraOddJunkBytes.size % 2 == 1) out.write(0)

        // data chunk
        out.write("data".toByteArray())
        val dataLenBuf = ByteArray(4)
        writeIntLe(dataLenBuf, 0, dataBytes.size)
        out.write(dataLenBuf)
        out.write(dataBytes)

        val bytes = out.toByteArray()
        writeIntLe(bytes, 4, bytes.size - 8)
        return bytes
    }

    private fun writeShortLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeIntLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun readSignedShortLe(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)).toShort().toInt()
}
