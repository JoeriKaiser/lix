package com.lix.app.session

import com.lix.app.audio.TurnAudioBuffer
import com.lix.app.audio.WavEncoder
import com.lix.app.domain.model.CallDebriefSummary
import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.model.ReplayFixItem
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.ToneOutcome
import com.lix.app.domain.port.AudioCapturePort
import com.lix.app.domain.port.ClipPlaybackPort
import com.lix.app.domain.port.PitchExtractorPort
import com.lix.app.domain.port.ReferenceAudioClip
import com.lix.app.domain.port.ReferenceTtsPort
import com.lix.app.transport.gemini.GeminiReferenceTtsClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
        assertTrue(telemetryLines.any { it.startsWith("[initial] session=42 ") && it.contains("shapeErr=") })
        assertTrue(telemetryLines.any { it.startsWith("[retry] session=42 ") && it.contains("match=true") })

        fakeCapture.payload = initialUserPcm
        recordRetry(coordinator, repaired.itemId)
        assertEquals(ToneOutcome.SHAPE_MISMATCH, coordinator.state.value.items.single().comparison?.outcome)
        fakeCapture.payload = retryUserPcm
        recordRetry(coordinator, repaired.itemId)
        assertEquals(ToneOutcome.SHAPE_ONLY, coordinator.state.value.items.single().comparison?.outcome)
        assertEquals(1, repairCallbacks)

        coordinator.stopAndClear()
        coordinator.prepareForDebrief(sampleDebrief(42L, initialUserPcm), apiKey = "test-key")
        runCurrent()
        recordRetry(coordinator, repaired.itemId)
        assertEquals(ToneOutcome.SHAPE_ONLY, coordinator.state.value.items.single().comparison?.outcome)
        assertEquals(1, repairCallbacks)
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
    fun `two retries before native arrives leave the newest low-evidence clip playable`() = runTest {
        val native = CompletableDeferred<ReferenceAudioClip>()
        val fixture = fixture(
            reference = { native.await() },
            pitch = { marker ->
                when (marker) {
                    1 -> curve(165f, 165f)
                    4 -> curve(260f, 158f).take(4)
                    else -> curve(260f, 158f)
                }
            },
        )
        val debrief = sampleDebrief(45L, pcm(1))
        val id = debrief.replayFixItems.single().itemId
        fixture.coordinator.prepareForDebrief(debrief, apiKey = "test-key")
        runCurrent()
        fixture.capture.payload = pcm(3)
        recordRetry(fixture.coordinator, id)
        assertTrue(fixture.item.isAnalyzingPitch)
        fixture.capture.payload = pcm(4)
        recordRetry(fixture.coordinator, id)
        assertTrue(fixture.item.isAnalyzingPitch)
        assertNull(fixture.item.comparison)

        native.complete(nativeClip(2))
        runCurrent()

        assertFalse(fixture.item.isAnalyzingPitch)
        assertFalse(fixture.item.isLoadingNative)
        assertNull(fixture.item.comparison)
        assertEquals(0, fixture.repairs)
        fixture.coordinator.playUserClip(id)
        assertTrue(fixture.playedUser.single().contentEquals(pcm(4)))
        val lowEvidence = fixture.telemetry.single { it.startsWith("[retry] session=45 ") }
        assertTrue(lowEvidence.contains("reason=user_too_few_voiced"))
        assertTrue(lowEvidence.contains("userVoiced=4"))
        assertTrue(lowEvidence.contains("attempt=2"))

        fixture.capture.payload = pcm(3)
        recordRetry(fixture.coordinator, id)
        assertEquals(ToneOutcome.SHAPE_ONLY, fixture.item.comparison?.outcome)
        assertEquals(1, fixture.repairs)
    }

    @Test
    fun `a slow cancelled match cannot replace or credit a newer short recording`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val fixture = fixture(pitch = { marker ->
            when (marker) {
                1 -> curve(165f, 165f)
                3 -> {
                    withContext(NonCancellable) {
                        entered.complete(Unit)
                        release.await()
                    }
                    curve(260f, 158f)
                }
                else -> curve(260f, 158f)
            }
        })
        val debrief = sampleDebrief(46L, pcm(1))
        val id = debrief.replayFixItems.single().itemId
        fixture.coordinator.prepareForDebrief(debrief, apiKey = "test-key")
        runCurrent()
        assertEquals(ToneOutcome.SHAPE_MISMATCH, fixture.item.comparison?.outcome)
        fixture.capture.payload = pcm(3)
        recordRetry(fixture.coordinator, id)
        assertTrue(entered.isCompleted)
        assertTrue(fixture.item.isAnalyzingPitch)
        val short = ByteArray(640) { 4 }
        fixture.capture.payload = short
        recordRetry(fixture.coordinator, id)
        assertNull(fixture.item.comparison)
        assertFalse(fixture.item.isAnalyzingPitch)

        release.complete(Unit)
        runCurrent()

        assertEquals(0, fixture.repairs)
        assertNull(fixture.item.comparison)
        assertTrue(fixture.item.userPcm16k.contentEquals(short))
        assertTrue(fixture.telemetry.single { it.startsWith("[retry] session=46 ") }.contains("reason=short_retry"))
    }

    @Test
    fun `native arriving during a fresh capture cannot put the old curve on screen`() = runTest {
        val native = CompletableDeferred<ReferenceAudioClip>()
        val fixture = fixture(reference = { native.await() })
        val debrief = sampleDebrief(47L, pcm(1))
        val id = debrief.replayFixItems.single().itemId
        fixture.coordinator.prepareForDebrief(debrief, apiKey = "test-key")
        runCurrent()
        fixture.coordinator.toggleRetryRecording(id)
        runCurrent()

        native.complete(nativeClip(2))
        runCurrent()
        assertTrue(fixture.item.isRecordingRetry)
        assertNull(fixture.item.comparison)

        fixture.coordinator.toggleRetryRecording(id)
        assertTrue(fixture.item.isAnalyzingPitch)
        assertTrue(fixture.item.userPcm16k.isEmpty())
        assertNull(fixture.item.comparison)
        runCurrent()
        assertEquals(ToneOutcome.SHAPE_ONLY, fixture.item.comparison?.outcome)
    }

    @Test
    fun `cancelled reference clears a waiting retry without losing its playback`() = runTest {
        val native = CompletableDeferred<ReferenceAudioClip>()
        val fixture = fixture(reference = { native.await() })
        val debrief = sampleDebrief(51L, pcm(1))
        val id = debrief.replayFixItems.single().itemId
        fixture.coordinator.prepareForDebrief(debrief, apiKey = "test-key")
        runCurrent()
        recordRetry(fixture.coordinator, id)
        assertTrue(fixture.item.isAnalyzingPitch)

        native.cancel()
        runCurrent()

        assertFalse(fixture.item.isAnalyzingPitch)
        assertFalse(fixture.item.isLoadingNative)
        assertNull(fixture.item.comparison)
        assertTrue(fixture.item.nativeError.isNotBlank())
        fixture.coordinator.playUserClip(id)
        assertTrue(fixture.playedUser.single().contentEquals(pcm(3)))
    }

    @Test
    fun `only usable clips from one native voice establish symmetric speaker bounds`() = runTest {
        val fixture = fixture(
            reference = { id ->
                val index = id.last().digitToInt()
                nativeClip(index + 10, voice = if (index <= 3) "Aoede" else "Zephyr")
            },
            pitch = { marker ->
                if (marker == 16) curve(260f, 158f).take(4) else curve(260f, 158f)
            },
        )
        val base = sampleDebrief(48L, pcm(1))
        val debrief = base.copy(replayFixItems = (1..6).map { index ->
            base.replayFixItems.single().copy(
                itemId = "item_$index",
                userPcm16k = pcm(index),
                contourComparable = index != 5,
            )
        })
        fixture.coordinator.prepareForDebrief(debrief, apiKey = "test-key")
        runCurrent()

        val items = fixture.coordinator.state.value.items.associateBy { it.itemId }
        val bounded = checkNotNull(items.getValue("item_1").comparison)
        assertTrue(bounded.userContour.hasSpeakerBounds)
        assertTrue(bounded.nativeContour.hasSpeakerBounds)
        assertNotNull(bounded.registerShift)
        val unbounded = checkNotNull(items.getValue("item_4").comparison)
        assertFalse(unbounded.userContour.hasSpeakerBounds)
        assertFalse(unbounded.nativeContour.hasSpeakerBounds)
        assertNull(unbounded.registerShift)
        assertNull(items.getValue("item_5").comparison)
        assertNull(items.getValue("item_6").comparison)
        fixture.coordinator.playUserClip("item_5")
        fixture.coordinator.playNativeClip("item_6", slow = false)
        assertTrue(fixture.playedUser.single().contentEquals(pcm(5)))
        assertEquals(1, fixture.playedNative.size)
        assertTrue(fixture.telemetry.any { it.contains("item=item_1 voice=Aoede cal=speaker userClips=5 nativeClips=3") })
        assertTrue(fixture.telemetry.any { it.contains("item=item_4 voice=Zephyr cal=utterance userClips=5 nativeClips=2") })
        assertTrue(fixture.telemetry.any { it.contains("item=item_5 ") && it.contains("userVoiced=0") && it.contains("reason=omission") })
        assertTrue(fixture.telemetry.any { it.contains("item=item_6 ") && it.contains("reason=native_too_few_voiced") })
    }

    @Test
    fun `clearing review stops capture and rejects native returned by a cancelled producer`() = runTest {
        val oldNative = CompletableDeferred<ReferenceAudioClip>()
        var fetches = 0
        val fixture = fixture(reference = {
            if (++fetches == 1) withContext(NonCancellable) { oldNative.await() } else nativeClip(3, "Zephyr")
        })
        val old = sampleDebrief(49L, pcm(1))
        val id = old.replayFixItems.single().itemId
        fixture.coordinator.prepareForDebrief(old, apiKey = "test-key")
        runCurrent()
        fixture.coordinator.toggleRetryRecording(id)
        runCurrent()

        fixture.coordinator.stopAndClear()
        fixture.coordinator.prepareForDebrief(sampleDebrief(50L, pcm(4)), apiKey = "test-key")
        runCurrent()
        oldNative.complete(nativeClip(2))
        runCurrent()

        assertEquals(1, fixture.capture.stops)
        assertEquals(50L, fixture.coordinator.state.value.sessionId)
        assertEquals("Zephyr", fixture.item.nativeVoiceName)
        assertTrue(fixture.item.userPcm16k.contentEquals(pcm(4)))
        assertFalse(fixture.item.isRecordingRetry)
        assertTrue(fixture.telemetry.single().startsWith("[initial] session=50 "))
    }

    @Test
    fun `hydrates multiple native reference clips concurrently`() = runTest {
        val fixture = fixture(
            reference = { id ->
                delay(1_000L)
                nativeClip(if (id == "item_a") 1 else 2, voice = "Aoede")
            },
        )
        val base = sampleDebrief(52L, pcm(1))
        val debrief = base.copy(
            replayFixItems = listOf(
                base.replayFixItems.single().copy(itemId = "item_a"),
                base.replayFixItems.single().copy(itemId = "item_b"),
            ),
        )

        fixture.coordinator.prepareForDebrief(debrief, apiKey = "test-key")
        advanceTimeBy(1_200L)
        runCurrent()

        val items = fixture.coordinator.state.value.items
        assertTrue(items.all { !it.isLoadingNative && it.nativeWavBytes != null })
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

    private fun TestScope.recordRetry(coordinator: ReplayFixCoordinator, id: String) {
        coordinator.toggleRetryRecording(id)
        runCurrent()
        coordinator.toggleRetryRecording(id)
        runCurrent()
    }

    private fun TestScope.fixture(
        reference: suspend (String) -> ReferenceAudioClip = { nativeClip(2) },
        pitch: suspend (Int) -> List<PitchFrame> = { curve(260f, 158f) },
    ): Fixture = Fixture(StandardTestDispatcher(testScheduler), reference, pitch)

    private class Fixture(
        dispatcher: TestDispatcher,
        reference: suspend (String) -> ReferenceAudioClip,
        pitch: suspend (Int) -> List<PitchFrame>,
    ) {
        val capture = FakeCapture(pcm(3))
        val telemetry = mutableListOf<String>()
        val playedUser = mutableListOf<ByteArray>()
        val playedNative = mutableListOf<ByteArray>()
        var repairs = 0
        val coordinator = ReplayFixCoordinator(
            referenceTts = object : ReferenceTtsPort {
                override suspend fun getReferenceClip(
                    apiKey: String,
                    language: TargetLanguage,
                    itemId: String,
                    phraseText: String,
                    completedSessionCount: Int,
                ): ReferenceAudioClip = reference(itemId)
            },
            pitchExtractor = object : PitchExtractorPort {
                override suspend fun extractPitch(pcm16kMono: ByteArray): List<PitchFrame> = pitch(pcm16kMono.first().toInt())
            },
            clipPlayback = object : ClipPlaybackPort {
                override fun playPcm16k(pcm16kBytes: ByteArray) { playedUser += pcm16kBytes }
                override fun playWav(wavBytes: ByteArray, speed: Float) { playedNative += wavBytes }
                override fun stop() = Unit
            },
            audioCapture = capture,
            onTelemetry = { telemetry += it },
            onRepairSucceeded = { repairs++ },
            dispatcher = dispatcher,
            audioLifecycleDispatcher = dispatcher,
        )
        val item get() = coordinator.state.value.items.single()
    }

    private companion object {
        fun pcm(marker: Int): ByteArray = ByteArray(TurnAudioBuffer.MIN_AUDITABLE_BYTES + 128) { marker.toByte() }

        fun nativeClip(marker: Int, voice: String = "Aoede"): ReferenceAudioClip =
            ReferenceAudioClip(WavEncoder.encodePcm16kMono(pcm(marker)), voice, fromCache = true)

        fun curve(first: Float, last: Float): List<PitchFrame> =
            List(18) { i -> PitchFrame(i * 16, first + (last - first) * (i / 17f), 0.9f) }
    }

    private class FakeCapture(var payload: ByteArray) : AudioCapturePort {
        var stops = 0
            private set
        override val inputLevel = MutableStateFlow(0f)
        override val isAecActive = MutableStateFlow(false)
        override fun start(onFrame: (buffer: ByteArray, length: Int) -> Unit) {
            onFrame(payload, payload.size)
        }
        override fun stop() { stops++ }
    }
}
