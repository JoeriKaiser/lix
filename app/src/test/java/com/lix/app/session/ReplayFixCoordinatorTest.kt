package com.lix.app.session

import com.lix.app.audio.TurnAudioBuffer
import com.lix.app.audio.WavEncoder
import com.lix.app.domain.model.CallDebriefSummary
import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.model.ReplayFixItem
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.port.AudioCapturePort
import com.lix.app.domain.port.ClipPlaybackPort
import com.lix.app.domain.port.PitchExtractorPort
import com.lix.app.domain.port.ReferenceAudioClip
import com.lix.app.domain.port.ReferenceTtsPort
import com.lix.app.transport.gemini.GeminiReferenceTtsClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Base64

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayFixCoordinatorTest {

    @Test
    fun `hydrates native WAV, runs pitch contour comparison, plays clips, and scores isolated retry`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val nativeWav = WavEncoder.encodePcm16kMono(ByteArray(2400 * 2) { 2 }, sampleRateHz = 24_000)
        val initialUserPcm = ByteArray(TurnAudioBuffer.MIN_AUDITABLE_BYTES + 128) { 1 }
        val retryUserPcm = ByteArray(TurnAudioBuffer.MIN_AUDITABLE_BYTES + 256) { 3 }

        val fakeTts = object : ReferenceTtsPort {
            override suspend fun getReferenceClip(
                apiKey: String,
                language: TargetLanguage,
                itemId: String,
                phraseText: String,
                completedSessionCount: Int,
            ): ReferenceAudioClip = ReferenceAudioClip(
                wavBytes = nativeWav,
                voiceName = "Aoede",
                fromCache = true,
            )
        }

        // First user clip is flat Tone 1; native & retry clips are falling Tone 4.
        val fakePitch = object : PitchExtractorPort {
            override suspend fun extractPitch(pcm16kMono: ByteArray): List<PitchFrame> {
                val firstByte = pcm16kMono.firstOrNull()?.toInt() ?: 0
                return if (firstByte == 1) {
                    List(18) { i -> PitchFrame(i * 16, 165f, 0.9f) }
                } else {
                    List(18) { i -> PitchFrame(i * 16, 260f - (i * 6f), 0.9f) }
                }
            }
        }

        var playedUserCount = 0
        var lastNativeSpeed = 0f
        val fakePlayback = object : ClipPlaybackPort {
            override fun playPcm16k(pcm16kBytes: ByteArray) { playedUserCount += 1 }
            override fun playWav(wavBytes: ByteArray, speed: Float) { lastNativeSpeed = speed }
            override fun stop() = Unit
        }

        val fakeCapture = FakeCapture(retryUserPcm)
        val telemetryLines = mutableListOf<String>()
        var repairCallbacks = 0

        val coordinator = ReplayFixCoordinator(
            referenceTts = fakeTts,
            pitchExtractor = fakePitch,
            clipPlayback = fakePlayback,
            audioCapture = fakeCapture,
            onTelemetry = { telemetryLines.add(it) },
            onRepairSucceeded = { repairCallbacks += 1 },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )

        coordinator.prepareForDebrief(sampleDebrief(42L, initialUserPcm), apiKey = "test-key")
        advanceUntilIdle()

        val hydrated = coordinator.state.value.items.single()
        assertEquals(42L, coordinator.state.value.sessionId)
        assertFalse(hydrated.isLoadingNative)
        assertNotNull(hydrated.nativeWavBytes)
        assertEquals("Aoede", hydrated.nativeVoiceName)
        assertNotNull(hydrated.comparison)
        assertFalse("Initial flat Tone 1 should flag mismatch against falling Tone 4", hydrated.comparison!!.isGoodMatch)

        coordinator.playUserClip("zh-CN:bu_yao")
        coordinator.playNativeClip("zh-CN:bu_yao", slow = true)
        assertEquals(1, playedUserCount)
        assertEquals(0.75f, lastNativeSpeed, 0.001f)

        // Toggle retry recording on then let the 3.5s auto-stop timer fire cleanly.
        coordinator.toggleRetryRecording("zh-CN:bu_yao")
        advanceTimeBy(1_000L)
        assertTrue(coordinator.state.value.items.single().isRecordingRetry)
        advanceTimeBy(3_000L)
        advanceUntilIdle()

        val repaired = coordinator.state.value.items.single()
        assertFalse(repaired.isRecordingRetry)
        assertTrue(repaired.hasRetried)
        assertTrue("Expected retry contour to match native Tone 4", repaired.comparison!!.isGoodMatch)
        assertEquals("Repaired", repaired.reasonLabel)
        assertEquals(1, repairCallbacks)
        assertTrue("Expected [initial] contour telemetry", telemetryLines.any { it.startsWith("[initial]") && it.contains("shapeErr=") })
        assertTrue("Expected [retry] contour telemetry", telemetryLines.any { it.startsWith("[retry]") && it.contains("match=true") })
    }

    @Test
    fun `handles TTS failure, capture start error, and stopAndClear without leaking across sessions`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val loggedErrors = mutableListOf<String>()
        val pcm = ByteArray(TurnAudioBuffer.MIN_AUDITABLE_BYTES + 128) { 1 }

        val slowFailingTts = object : ReferenceTtsPort {
            override suspend fun getReferenceClip(
                apiKey: String,
                language: TargetLanguage,
                itemId: String,
                phraseText: String,
                completedSessionCount: Int,
            ): ReferenceAudioClip? {
                delay(500L)
                return null
            }
        }
        val failingCapture = object : AudioCapturePort {
            override val inputLevel = MutableStateFlow(0f)
            override val isAecActive = MutableStateFlow(false)
            override fun start(onFrame: (buffer: ByteArray, length: Int) -> Unit) {
                throw IllegalStateException("mic busy")
            }
            override fun stop() = Unit
        }

        val coordinator = ReplayFixCoordinator(
            referenceTts = slowFailingTts,
            pitchExtractor = object : PitchExtractorPort {
                override suspend fun extractPitch(pcm16kMono: ByteArray) = emptyList<PitchFrame>()
            },
            clipPlayback = object : ClipPlaybackPort {
                override fun playPcm16k(pcm16kBytes: ByteArray) = Unit
                override fun playWav(wavBytes: ByteArray, speed: Float) = Unit
                override fun stop() = Unit
            },
            audioCapture = failingCapture,
            onNonFatalError = { op, _ -> loggedErrors.add(op) },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )

        coordinator.prepareForDebrief(sampleDebrief(1L, pcm), apiKey = "k")
        advanceUntilIdle()

        val failed = coordinator.state.value.items.single()
        assertFalse(failed.isLoadingNative)
        assertTrue(failed.nativeError.isNotBlank())

        // Capture exception resets isRecordingRetry and logs non-fatal error.
        coordinator.toggleRetryRecording("zh-CN:bu_yao")
        advanceUntilIdle()
        assertFalse(coordinator.state.value.items.single().isRecordingRetry)
        assertTrue("start retry capture" in loggedErrors)

        // Start hydration for session 2, then clear before delay completes -> zero stale leak.
        coordinator.prepareForDebrief(sampleDebrief(2L, pcm), apiKey = "k")
        advanceTimeBy(100L)
        coordinator.stopAndClear()
        advanceUntilIdle()
        assertEquals(-1L, coordinator.state.value.sessionId)
        assertTrue(coordinator.state.value.items.isEmpty())
    }

    @Test
    fun `GeminiReferenceTtsClient encodes TTS request, decodes WAV and PCM responses, rotates HVPT, and self-heals corrupt cache`() = runTest {
        for (sessionCount in 0..4) {
            assertEquals(
                TargetLanguage.MANDARIN.defaultVoiceName,
                GeminiReferenceTtsClient.selectVoiceForSession(TargetLanguage.MANDARIN, "zh-CN:kafei", sessionCount),
            )
        }
        val hvptVoices = (5..20).map { s ->
            GeminiReferenceTtsClient.selectVoiceForSession(TargetLanguage.MANDARIN, "zh-CN:kafei", s)
        }.toSet()
        assertTrue("Expected >= 4 distinct HVPT voices, got $hvptVoices", hvptVoices.size >= 4)
        assertFalse("Monotone Fenrir should be excluded from Mandarin HVPT pool", "Fenrir" in hvptVoices)

        val tempDir = Files.createTempDirectory("lix_tts_cache_test").toFile()
        try {
            val client = GeminiReferenceTtsClient(
                cacheRootDir = tempDir,
                logInfo = {},
                logWarning = {},
            )

            val reqJson = client.encodeTtsRequest("咖啡", "cmn-CN", "Aoede")
            assertTrue(reqJson.contains("AUDIO"))
            assertTrue(reqJson.contains("cmn-CN"))
            assertTrue(reqJson.contains("Aoede"))

            val wav = WavEncoder.encodePcm16kMono(ByteArray(400) { 5 }, sampleRateHz = 24_000)
            val wavB64 = Base64.getEncoder().encodeToString(wav)
            val wavResponse = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/wav","data":"$wavB64"}}]}}]}"""
            assertNotNull(client.decodeAudioResponseToWav(wavResponse))

            val pcmB64 = Base64.getEncoder().encodeToString(ByteArray(400) { 7 })
            val pcmResponse = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/l16;rate=24000","data":"$pcmB64"}}]}}]}"""
            assertNotNull(client.decodeAudioResponseToWav(pcmResponse))

            // Corrupt WAV payload rejected cleanly.
            val junkB64 = Base64.getEncoder().encodeToString("not-a-wav-at-all".toByteArray())
            val corruptResponse = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/wav","data":"$junkB64"}}]}}]}"""
            assertNull(client.decodeAudioResponseToWav(corruptResponse))

            // Corrupt cached file (>44 bytes of garbage) is deleted instead of served.
            val voice = GeminiReferenceTtsClient.selectVoiceForSession(TargetLanguage.MANDARIN, "zh-CN:kafei", 1)
            val cacheFile = client.cacheFileFor(TargetLanguage.MANDARIN.code, voice, "zh-CN:kafei")
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeBytes(ByteArray(128) { 0x42 })
            assertNull(client.getReferenceClip("", TargetLanguage.MANDARIN, "zh-CN:kafei", "咖啡", 1))
            assertFalse("Corrupt cache file should be deleted", cacheFile.exists())

            // Valid cached WAV returns immediately with zero network call.
            cacheFile.writeBytes(wav)
            val loaded = client.getReferenceClip("", TargetLanguage.MANDARIN, "zh-CN:kafei", "咖啡", 1)
            assertNotNull(loaded)
            assertTrue(loaded!!.fromCache)
            assertEquals(wav.size, loaded.wavBytes.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun sampleDebrief(sessionId: Long, userPcm: ByteArray): CallDebriefSummary = CallDebriefSummary(
        sessionId = sessionId,
        language = TargetLanguage.MANDARIN,
        episodeId = "zh_ep01_cafe_order",
        episodeTitle = "Lin's Coffee Counter",
        durationSeconds = 180,
        scorecard = SessionScorecard(sessionId = sessionId),
        skillUpdates = emptyList(),
        crossSessionColdWins = 0,
        completedSessionCount = 2,
        replayFixItems = listOf(
            ReplayFixItem(
                itemId = "zh-CN:bu_yao",
                targetScript = "不要",
                sandhiPhonetic = "bú yào",
                gloss = "don't want",
                reasonLabel = "Tone contour check",
                userPcm16k = userPcm,
                isLoadingNative = true,
            ),
        ),
    )

    private class FakeCapture(private val payload: ByteArray) : AudioCapturePort {
        override val inputLevel = MutableStateFlow(0f)
        override val isAecActive = MutableStateFlow(false)
        override fun start(onFrame: (buffer: ByteArray, length: Int) -> Unit) {
            onFrame(payload, payload.size)
        }
        override fun stop() = Unit
    }
}
