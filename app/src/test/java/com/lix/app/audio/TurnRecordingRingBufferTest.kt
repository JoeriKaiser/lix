package com.lix.app.audio

import com.lix.app.domain.model.RecordedTurnClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnRecordingRingBufferTest {

    private fun fakeClip(
        id: String,
        onsetMs: Int = 1_200,
        hadError: Boolean = false,
        entryId: Long? = null,
        pcmSize: Int = TurnAudioBuffer.MIN_AUDITABLE_BYTES + 64,
        tagByte: Byte = 1,
    ): RecordedTurnClip = RecordedTurnClip(
        itemId = id,
        targetScript = id,
        sandhiPhonetic = id,
        gloss = id,
        orthographyNote = "",
        userTranscript = id,
        onsetMs = onsetMs,
        hadErrorOrRetry = hadError,
        pcm16kBytes = ByteArray(pcmSize) { tagByte },
        turnEntryId = entryId,
    )

    @Test
    fun `evicts oldest clips past 6-turn cap, ignores tiny clips, and prioritizes errors then hesitations`() {
        val ring = TurnRecordingRingBuffer(capacity = 6)
        // Too short -> ignored
        ring.record(fakeClip(id = "too_short", pcmSize = 100))
        assertEquals(0, ring.snapshot().size)

        for (i in 1..8) {
            ring.record(
                fakeClip(
                    id = "item_$i",
                    onsetMs = if (i == 5) 4_200 else 1_100,
                    hadError = false,
                    entryId = i.toLong(),
                ),
            )
        }

        assertEquals(6, ring.snapshot().size)
        assertEquals("item_3", ring.snapshot().first().itemId)

        ring.markTurnAsError(turnEntryId = 7L, itemId = "item_7")

        val selected = ring.selectReplayFixItems(maxCount = 2)
        assertEquals(2, selected.size)
        assertEquals("item_7", selected[0].itemId)
        assertEquals("Slip or retry caught", selected[0].reasonLabel)
        assertEquals("item_5", selected[1].itemId)
        assertEquals("Slow recall (4.2s)", selected[1].reasonLabel)
    }

    @Test
    fun `a missing syllable stays listenable without comparing the shorter utterance`() {
        val ring = TurnRecordingRingBuffer()
        val omission = fakeClip("ni_hai_hao_ma", entryId = 1L, pcmSize = 8_000).copy(
            userTranscript = "你好吗",
            targetScript = "你还好吗",
            contourComparable = false,
        )
        ring.record(omission)
        ring.record(fakeClip(omission.itemId, entryId = 2L, tagByte = 2))
        ring.record(fakeClip("other", onsetMs = 3_100, entryId = 3L))
        ring.markTurnAsError(1L, omission.itemId)

        val items = ring.selectReplayFixItems()
        assertEquals(omission.itemId, items.first().itemId)
        assertTrue(items.first().userPcm16k.contentEquals(omission.pcm16kBytes))
        assertFalse(items.first().contourComparable)
        assertTrue(items.last().contourComparable)
    }

    @Test
    fun `an audit cannot flag a different item in the same turn`() {
        val ring = TurnRecordingRingBuffer()
        ring.record(fakeClip("first", entryId = 7L))
        ring.record(fakeClip("second", entryId = 7L))

        ring.markTurnAsError(7L, "first")

        val clips = ring.snapshot()
        assertTrue(clips.first().hadErrorOrRetry)
        assertFalse(clips.last().hadErrorOrRetry)
    }

    @Test
    fun `unbound and evicted audit turns cannot mark a newer recording as a slip`() {
        val ring = TurnRecordingRingBuffer(capacity = 1)
        ring.record(fakeClip("why", entryId = 1L))
        ring.record(fakeClip("why", entryId = 2L))

        ring.markTurnAsError(1L, "why")
        ring.markTurnAsError(null, "why")

        assertEquals("Tone contour check", ring.selectReplayFixItems().single().reasonLabel)
    }

    @Test
    fun `markTurnAsError targets exact turnEntryId and clean turns break ties by recency`() {
        val ring = TurnRecordingRingBuffer(capacity = 6)
        ring.record(fakeClip(id = "item_a", onsetMs = 1_500, entryId = 10L, tagByte = 1))
        ring.record(fakeClip(id = "item_a", onsetMs = 1_000, entryId = 11L, tagByte = 2))
        ring.record(fakeClip(id = "item_b", onsetMs = 1_200, entryId = 12L, tagByte = 3))
        ring.record(fakeClip(id = "item_c", onsetMs = 900, entryId = 13L, tagByte = 4))

        // Delayed audit flags Turn 1 (entryId = 10), NOT clean retry Turn 2 (entryId = 11).
        ring.markTurnAsError(turnEntryId = 10L, itemId = "item_a")
        val snap = ring.snapshot()
        assertTrue(snap.first { it.turnEntryId == 10L }.hadErrorOrRetry)
        assertFalse(snap.first { it.turnEntryId == 11L }.hadErrorOrRetry)

        // Selection keeps errored Turn 1 for item_a first, then breaks tie between clean item_b and item_c by recency (item_c).
        val selected = ring.selectReplayFixItems(maxCount = 2)
        assertEquals("item_a", selected[0].itemId)
        assertEquals(1.toByte(), selected[0].userPcm16k[0])
        assertEquals("item_c", selected[1].itemId)
    }
}
