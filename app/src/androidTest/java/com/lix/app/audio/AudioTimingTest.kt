package com.lix.app.audio

import android.os.Debug
import android.util.Log
import com.lix.app.transport.gemini.GeminiLiveTransport
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

/** Advisory only. Process-wide ART allocation estimates include background work. */
class AudioTimingTest {
    @Test
    fun syntheticCaptureAndPlaybackFlush() {
        val transport = GeminiLiveTransport()
        val channel = transport.newAudioChannel()
        val playback = AndroidAudioPlayback()
        val pcm16 = ByteArray(640) { 0x20 }
        val silence24 = ByteArray(960)
        val gate = AdaptiveSilenceGate()
        val emit: (ByteArray, Int) -> Unit = { bytes, size -> transport.enqueueAudio(channel, bytes, size) }
        val end: () -> Unit = {}
        fun frame() {
            gate.processFrame(pcm16, pcm16.size, PcmSignalProcessor.computeNormalizedRms(pcm16, pcm16.size), emit, end)
        }
        try {
            playback.start()
            repeat(4) { run ->
                val capture = LongArray(500)
                val flush = LongArray(20)
                val start = allocated()
                for (i in capture.indices) {
                    capture[i] = measureNanoTime { frame() }
                    while (channel.tryReceive().isSuccess) Unit
                }
                val finish = allocated()
                val bytes = if (start != null && finish != null) (finish - start) / capture.size else null
                for (i in flush.indices) {
                    playback.enqueue(silence24)
                    Thread.sleep(10)
                    flush[i] = measureNanoTime { playback.flush() }
                }
                if (run > 0) {
                    Log.i(
                        "LixAudioTest",
                        "run=$run captureNs=${stats(capture)} flushNs=${stats(flush)} " +
                            "processBytesPerFrame=$bytes drops=${transport.framesDropped.value} " +
                            "underruns=${playback.underrunCount()}",
                    )
                }
            }
            assertEquals(0L, transport.framesDropped.value)
        } finally {
            playback.stop()
            channel.close()
        }
    }

    private fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()

    private fun stats(values: LongArray): String {
        values.sort()
        return "n=${values.size},min=${values.first()},median=${values[values.size / 2]}," +
            "p95=${values[values.size * 95 / 100 - 1]},max=${values.last()}"
    }
}
