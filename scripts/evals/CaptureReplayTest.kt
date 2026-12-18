package com.lix.app.audio

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Only injected into an exported copy. Replace hardware operations, leave lifecycle logic intact.
private class ScriptedRecord(vararg args: Int) {
    val state = STATE_INITIALIZED
    val audioSessionId = 1

    fun startRecording() {
        check(starts.incrementAndGet() != 1)
    }

    fun read(buffer: ByteArray, offset: Int, size: Int, mode: Int): Int {
        reads.incrementAndGet()
        reader = Thread.currentThread()
        reading.countDown()
        Thread.sleep(1)
        return -1
    }

    fun release() { releases.incrementAndGet() }
    fun stop() = Unit

    companion object {
        const val STATE_INITIALIZED = 1
        const val READ_BLOCKING = 0
        const val ERROR_DEAD_OBJECT = -6
        val starts = AtomicInteger()
        val reads = AtomicInteger()
        val releases = AtomicInteger()
        val reading = CountDownLatch(1)
        lateinit var reader: Thread
        fun getMinBufferSize(vararg args: Int) = 640
    }
}

class CaptureReplayTest {
    @Test
    fun retryAndStop() {
        val capture = ReplayCapture()
        try {
            assertTrue(runCatching { capture.start { _, _ -> } }.isFailure)
            capture.start { _, _ -> }
            assertTrue("retry never began", ScriptedRecord.reading.await(2, TimeUnit.SECONDS))
            ScriptedRecord.reader.join(3000)
            assertTrue("read loop did not stop", !ScriptedRecord.reader.isAlive)
            assertTrue(ScriptedRecord.reads.get() in 1..100)
        } finally {
            capture.stop()
        }
        assertTrue("native handle leak", ScriptedRecord.releases.get() == 2)
    }
}
