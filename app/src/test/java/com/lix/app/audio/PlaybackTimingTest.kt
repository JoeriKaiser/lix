package com.lix.app.audio

import com.lix.app.domain.port.PlaybackTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackTimingTest {
    private val tracker = PlaybackFrameTracker().apply { start() }

    @Test
    fun `neither a partial write nor queued PCM passes for a complete drain`() {
        val first = tracker.queued()
        val second = tracker.queued()
        tracker.complete()
        tracker.written(480, first, finalSlice = true, nowNanos = ms(1))
        tracker.sample(480, ms(21))
        assertEquals(PlaybackTiming(20L, null, true), tracker.snapshot(ms(21)))

        tracker.written(480, second, finalSlice = false, nowNanos = ms(22))
        tracker.sample(960, ms(42))
        assertEquals(PlaybackTiming(40L, null, true), tracker.snapshot(ms(42)))

        tracker.written(480, second, finalSlice = true, nowNanos = ms(43))
        tracker.sample(1_200, ms(53))
        assertEquals(PlaybackTiming(50L, null, true), tracker.snapshot(ms(53)))
        tracker.sample(1_440, ms(63))
        assertEquals(PlaybackTiming(60L, ms(63), true), tracker.snapshot(ms(63)))
    }

    @Test
    fun `head can drain before server completion and repeated paused heads do not count twice`() {
        val chunk = tracker.queued()
        tracker.written(960, chunk, finalSlice = true, nowNanos = ms(1))
        tracker.sample(960, ms(41))
        assertNull(tracker.snapshot(ms(41)).lastDrainNanos)

        tracker.complete()
        tracker.sample(960, ms(101))
        tracker.flushed(interrupted = false)
        tracker.sample(0, ms(102))
        assertEquals(PlaybackTiming(40L, ms(41), true), tracker.snapshot(ms(102)))

        tracker.queued()
        assertEquals(PlaybackTiming(40L, null, true), tracker.snapshot(ms(103)))
    }

    @Test
    fun `interruption keeps the final paused head but excludes flushed and queued frames`() {
        val first = tracker.queued()
        tracker.queued()
        tracker.written(2_400, first, finalSlice = true, nowNanos = ms(1))
        tracker.sample(480, ms(21))

        tracker.interrupt()
        tracker.sample(720, ms(31))
        tracker.flushed(interrupted = true)
        assertEquals(PlaybackTiming(30L, null, true), tracker.snapshot(ms(31)))

        val next = tracker.queued()
        tracker.complete()
        tracker.written(960, next, finalSlice = true, nowNanos = ms(100))
        tracker.sample(960, ms(140))
        assertEquals(PlaybackTiming(70L, ms(140), true), tracker.snapshot(ms(140)))

        tracker.start()
        assertEquals(PlaybackTiming(0L, null, true), tracker.snapshot(ms(141)))
    }

    @Test
    fun `wrapped unsigned head counts only frames submitted across the wrap`() {
        val chunk = tracker.queued()
        tracker.complete()
        tracker.written(Int.MAX_VALUE, chunk, finalSlice = false, nowNanos = ms(1))
        tracker.sample(Int.MAX_VALUE, ms(20))
        tracker.written(Int.MAX_VALUE, chunk, finalSlice = false, nowNanos = ms(21))
        tracker.sample(-2, ms(40))
        tracker.written(962, chunk, finalSlice = true, nowNanos = ms(41))
        tracker.sample(960, ms(80))

        val expectedMs = (0x1_0000_0000L + 960L) / 24L
        assertEquals(PlaybackTiming(expectedMs, ms(80), true), tracker.snapshot(ms(80)))
    }

    @Test
    fun `backwards head without enough submitted frames is not a wrap`() {
        val chunk = tracker.queued()
        tracker.complete()
        tracker.written(960, chunk, finalSlice = true, nowNanos = ms(1))
        tracker.sample(480, ms(21))
        tracker.sample(0, ms(22))
        tracker.flushed(interrupted = false)

        assertEquals(PlaybackTiming(20L, null, false), tracker.snapshot(ms(22)))
    }

    @Test
    fun `late head progress can confirm the total without dating the drain`() {
        val chunk = tracker.queued()
        tracker.complete()
        tracker.written(960, chunk, finalSlice = true, nowNanos = ms(1))
        assertFalse(tracker.snapshot(ms(250)).reliable)

        tracker.sample(960, ms(251))
        tracker.flushed(interrupted = false)
        assertEquals(PlaybackTiming(40L, null, true), tracker.snapshot(ms(251)))
    }

    @Test
    fun `a natural drain timeout leaves the session total unreliable`() {
        val chunk = tracker.queued()
        tracker.complete()
        tracker.written(960, chunk, finalSlice = true, nowNanos = ms(1))
        tracker.sample(480, ms(21))
        tracker.flushed(interrupted = false)

        assertEquals(PlaybackTiming(20L, null, false), tracker.snapshot(ms(1001)))
    }

    @Test
    fun `dropped audio prevents a turn drain but does not count against the next turn`() {
        tracker.queued()
        val retained = tracker.queued()
        tracker.dropped()
        tracker.complete()
        tracker.written(480, retained, finalSlice = true, nowNanos = ms(1))
        tracker.sample(480, ms(21))
        assertNull(tracker.snapshot(ms(21)).lastDrainNanos)

        tracker.flushed(interrupted = false)
        val next = tracker.queued()
        tracker.complete()
        tracker.written(480, next, finalSlice = true, nowNanos = ms(40))
        tracker.sample(480, ms(60))
        assertEquals(PlaybackTiming(40L, ms(60), true), tracker.snapshot(ms(60)))
    }

    private fun ms(value: Long) = value * 1_000_000L
}
