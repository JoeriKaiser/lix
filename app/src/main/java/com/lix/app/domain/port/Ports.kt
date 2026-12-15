package com.lix.app.domain.port

import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.EpisodeProgressRecord
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.model.PlacementResult
import com.lix.app.domain.model.PracticeDayRecord
import com.lix.app.domain.model.SessionAnalysisResult
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.model.TransportEvent
import com.lix.app.domain.model.VoiceSessionConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface AudioRoutingPort {
    fun acquire(
        useSpeakerphone: Boolean,
        onFocusPaused: () -> Unit = {},
        onFocusResumed: () -> Unit = {},
    )
    fun setSpeakerphone(enabled: Boolean)
    fun release()
}

interface AudioCapturePort {
    val inputLevel: StateFlow<Float>
    val isAecActive: StateFlow<Boolean>

    /**
     * Starts capturing 16 kHz mono 16-bit PCM frames and invokes [onFrame] for each frame.
     * The buffer passed to [onFrame] may be reused after the callback returns.
     */
    fun start(onFrame: (buffer: ByteArray, length: Int) -> Unit)
    fun stop()
}

/**
 * [renderedMs] counts frames observed at the playback head since start. Discarded PCM does not count.
 * [reliable] describes the cumulative duration, not whether the latest turn finished playing.
 * [lastDrainNanos] is the System.nanoTime observation of a confirmed completed turn's drain.
 * It is null if more audio is queued or the latest drain is interrupted or uncertain.
 */
data class PlaybackTiming(
    val renderedMs: Long = 0L,
    val lastDrainNanos: Long? = null,
    val reliable: Boolean = false,
)

interface AudioPlaybackPort {
    val queuedChunks: StateFlow<Int>

    fun start()
    fun enqueue(pcm24kBytes: ByteArray)

    /** Signals that the server finished generating the current turn so playback can pause cleanly after draining. */
    fun markTurnComplete()

    /** Read cached observations without querying hardware. Stop retains the total until the next start. */
    fun timingSnapshot(): PlaybackTiming

    /** Immediately drops queued audio and flushes hardware output for low-latency barge-in. */
    fun flush()
    fun stop()
}

interface CallServicePort {
    fun start(languageLabel: String)
    fun stop()
}

interface VoiceSessionTransport {
    val events: Flow<TransportEvent>
    val framesSent: StateFlow<Long>
    val framesDropped: StateFlow<Long>

    fun connect(config: VoiceSessionConfig)

    /** Copies the frame into a bounded outbound queue. Never blocks the audio capture thread. */
    fun sendAudio(pcm16kFrame: ByteArray, length: Int)

    /** Signals to the server that the client audio stream paused (silence gate closed or muted). */
    fun sendAudioStreamEnd()

    /** Sends an out-of-band text turn, such as a quick-action instruction during a call. */
    fun sendUserText(text: String)

    /** Injects a hidden backstage [DIRECTOR] instruction with turnComplete = false (verified silent on gemini-4-live). */
    fun sendSilentDirectorDirective(directive: String)

    fun disconnect()
}

data class TurnAuditVerdict(
    val passed: Boolean,
    val heardTranscript: String = "",
    val missingElement: String = "",
    val correctionHint: String = "",
    val fromAudio: Boolean = false,
)

interface TurnAuditorPort {
    suspend fun auditAmbiguousTurn(
        apiKey: String,
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        expectedPhrase: String,
        expectedPhonetic: String,
        learnerTranscript: String,
        turnAudioPcm16k: ByteArray? = null,
    ): TurnAuditVerdict?
}

interface PostSessionAnalyzerPort {
    suspend fun analyze(
        apiKey: String,
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        previousMemory: LearnerMemory?,
        entries: List<TranscriptEntry>,
    ): SessionAnalysisResult?
}

interface EpisodeCatalogPort {
    fun getEpisodes(language: TargetLanguage): List<EpisodeDefinition>
    fun getEpisodeById(episodeId: String): EpisodeDefinition?
}

interface PlacementEvaluatorPort {
    suspend fun evaluatePlacement(
        apiKey: String,
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        entries: List<TranscriptEntry>,
    ): PlacementResult?
}

data class ReferenceAudioClip(
    val wavBytes: ByteArray,
    val voiceName: String,
    val fromCache: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ReferenceAudioClip) return false
        return voiceName == other.voiceName &&
            fromCache == other.fromCache &&
            wavBytes.contentEquals(other.wavBytes)
    }

    override fun hashCode(): Int {
        var result = wavBytes.contentHashCode()
        result = 31 * result + voiceName.hashCode()
        result = 31 * result + fromCache.hashCode()
        return result
    }
}

/**
 * Generates and caches clean pure-target native WAV reference clips (e.g. via gemini-3.8-flash-tts)
 * using blocked single-talker (sessions 1-5) to multi-talker HVPT rotation (session 6+).
 */
interface ReferenceTtsPort {
    suspend fun getReferenceClip(
        apiKey: String,
        language: TargetLanguage,
        itemId: String,
        phraseText: String,
        completedSessionCount: Int,
    ): ReferenceAudioClip?
}

/**
 * On-device fundamental frequency (F0) pitch extractor operating on 16 kHz mono 16-bit PCM.
 */
interface PitchExtractorPort {
    suspend fun extractPitch(pcm16kMono: ByteArray): List<PitchFrame>
}

/**
 * Plays short local PCM or WAV review clips on the post-call Replay & Fix card.
 */
interface ClipPlaybackPort {
    fun playPcm16k(pcm16kBytes: ByteArray)
    fun playWav(wavBytes: ByteArray, speed: Float = 1.0f)
    fun stop()
}

interface SessionRepository {
    val dataVersion: StateFlow<Long>

    suspend fun saveSession(record: SessionRecord): Long
    suspend fun updateSessionAnnotatedSummary(sessionId: Long, annotatedSummary: String)
    suspend fun saveSessionScorecard(scorecard: SessionScorecard)
    suspend fun getLatestScorecard(language: TargetLanguage): SessionScorecard?
    suspend fun getRecentSessions(language: TargetLanguage, limit: Int = 10): List<SessionRecord>
    suspend fun getSessionCount(language: TargetLanguage): Int
    suspend fun getLatestSummary(language: TargetLanguage): String?
    suspend fun getLearnerMemory(language: TargetLanguage): LearnerMemory?
    suspend fun saveLearnerMemory(memory: LearnerMemory)

    suspend fun getSkillItems(language: TargetLanguage): List<SkillItem>
    suspend fun upsertSkillItems(items: List<SkillItem>)
    suspend fun recordPracticeDay(dateIso: String, language: TargetLanguage, coldRecalls: Int, repairedErrors: Int, spokenSeconds: Int)
    suspend fun getPracticeDays(language: TargetLanguage, sinceDateIso: String): List<PracticeDayRecord>
    suspend fun getEpisodeProgress(language: TargetLanguage): Map<String, EpisodeProgressRecord>
    suspend fun recordEpisodeCompleted(episodeId: String, language: TargetLanguage, nowMs: Long)
}

interface AppPreferencesPort {
    fun getApiKey(): String
    fun setApiKey(key: String)
    fun getModelId(): String
    fun setModelId(modelId: String)
    fun getVoiceName(): String
    fun setVoiceName(voiceName: String)
    fun getLanguageCode(): String
    fun setLanguageCode(code: String)
    fun getBridgeLanguageCode(): String
    fun setBridgeLanguageCode(code: String)
    fun getLevelId(): String
    fun setLevelId(levelId: String)
    fun isSpeakerphoneEnabled(): Boolean
    fun setSpeakerphoneEnabled(enabled: Boolean)
    fun isSilenceGateEnabled(): Boolean
    fun setSilenceGateEnabled(enabled: Boolean)
}
