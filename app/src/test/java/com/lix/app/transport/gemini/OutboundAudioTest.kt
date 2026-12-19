package com.lix.app.transport.gemini

import com.lix.app.transport.gemini.GeminiLiveTransport.OutboundPayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboundAudioTest {
    @Test
    fun slowSenderRetainsOwnedFramesInOrderBeforeStreamEnd() {
        val transport = GeminiLiveTransport()
        val channel = transport.newAudioChannel()
        val buffer = ByteArray(640)
        repeat(40) { index ->
            buffer.fill(index.toByte())
            transport.enqueueAudio(channel, buffer, 2)
            buffer.fill(-1)
        }
        assertTrue(channel.trySend(OutboundPayload.AudioStreamEnd).isSuccess)
        assertEquals(9L, transport.framesDropped.value)
        for (index in 9..39) {
            val payload = channel.tryReceive().getOrThrow() as OutboundPayload.AudioFrame
            assertArrayEquals(ByteArray(2) { index.toByte() }, payload.pcm16kBytes)
        }
        assertEquals(OutboundPayload.AudioStreamEnd, channel.tryReceive().getOrThrow())
        channel.close()
        assertTrue(channel.tryReceive().isClosed)
    }
}
