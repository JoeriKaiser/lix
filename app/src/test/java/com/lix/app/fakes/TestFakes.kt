package com.lix.app.fakes

import com.lix.app.data.StarterCurriculum
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.EpisodeProgressRecord
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.PitchFrame
import com.lix.app.domain.model.PracticeDayRecord
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.SessionAnalysisResult
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.model.TransportEvent
import com.lix.app.domain.model.VoiceSessionConfig
import com.lix.app.domain.port.AppPreferencesPort
import com.lix.app.domain.port.AudioCapturePort
import com.lix.app.domain.port.AudioPlaybackPort
import com.lix.app.domain.port.AudioRoutingPort
import com.lix.app.domain.port.CallServicePort
import com.lix.app.domain.port.ClipPlaybackPort
import com.lix.app.domain.port.EpisodeCatalogPort
import com.lix.app.domain.port.PitchExtractorPort
import com.lix.app.domain.port.PlaybackTiming
import com.lix.app.domain.port.PostSessionAnalyzerPort
import com.lix.app.domain.port.ReferenceAudioClip
import com.lix.app.domain.port.ReferenceTtsPort
import com.lix.app.domain.port.SessionRepository
import com.lix.app.domain.port.TurnAuditVerdict
import com.lix.app.domain.port.TurnAuditorPort
import com.lix.app.domain.port.VoiceSessionTransport
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared stateful port fakes for fast JVM unit tests.
 * Keep fakes strict and contract-tested against production implementations so tests cannot silently drift.
 */
class ScopedFakePreferences(
    private var apiKey: String = "test-key",
    private var bridgeCode: String = BridgeLanguage.ENGLISH.code,
    private var silenceGate: Boolean = true,
) : AppPreferencesPort {
    private var modelId = "gemini-4-live"
    private var languageCode = TargetLanguage.MANDARIN.code
    private val levelsByLanguage = mutableMapOf<String, String>()
    private val voicesByLanguage = mutableMapOf<String, String>()
    private var speaker = true

    override fun getApiKey(): String = apiKey
    override fun setApiKey(key: String) { apiKey = key.trim() }
    override fun getModelId(): String = modelId.ifEmpty { "gemini-4-live" }
    override fun setModelId(modelId: String) { this.modelId = modelId.trim() }
    override fun getVoiceName(): String =
        voicesByLanguage[languageCode] ?: TargetLanguage.fromCode(languageCode).defaultVoiceName
    override fun setVoiceName(voiceName: String) {
        val cleaned = voiceName.trim()
        val defaultVoice = TargetLanguage.fromCode(languageCode).defaultVoiceName
        if (cleaned.isEmpty() || cleaned == defaultVoice) {
            voicesByLanguage.remove(languageCode)
        } else {
            voicesByLanguage[languageCode] = cleaned
        }
    }
    override fun getLanguageCode(): String = languageCode
    override fun setLanguageCode(code: String) { languageCode = code }
    override fun getBridgeLanguageCode(): String = bridgeCode
    override fun setBridgeLanguageCode(code: String) { bridgeCode = code }
    override fun getLevelId(): String = levelsByLanguage[languageCode] ?: ProficiencyLevel.ZERO.id
    override fun setLevelId(levelId: String) { levelsByLanguage[languageCode] = levelId }
    override fun isSpeakerphoneEnabled(): Boolean = speaker
    override fun setSpeakerphoneEnabled(enabled: Boolean) { speaker = enabled }
    override fun isSilenceGateEnabled(): Boolean = silenceGate
    override fun setSilenceGateEnabled(enabled: Boolean) { silenceGate = enabled }
}

/**
 * In-memory [SessionRepository] mirroring [com.lix.app.data.SqliteSessionRepository] semantics.
 * Verified by [InMemorySessionRepositoryContractTest] alongside [SqliteSessionRepositoryContractTest].
 */
class InMemorySessionRepository(
    seedStarterCurriculum: Boolean = true,
) : SessionRepository {
    private val _dataVersion = MutableStateFlow(0L)
    override val dataVersion: StateFlow<Long> = _dataVersion.asStateFlow()

    private var nextSessionId = 1L
    private val sessions = mutableListOf<SessionRecord>()
    private val scorecards = mutableListOf<SessionScorecard>()
    private val memories = mutableMapOf<String, LearnerMemory>()
    private val skillsById = linkedMapOf<String, SkillItem>()
    private val practiceDays = linkedMapOf<Pair<String, String>, PracticeDayRecord>()
    private val episodeProgress = linkedMapOf<String, EpisodeProgressRecord>()

    init {
        if (seedStarterCurriculum) {
            StarterCurriculum.seedItems().forEach { skillsById[it.id] = it }
        }
    }

    override suspend fun saveSession(record: SessionRecord): Long {
        val id = nextSessionId++
        val saved = record.copy(id = id)
        sessions.add(saved)
        _dataVersion.value += 1L
        return id
    }

    override suspend fun updateSessionAnnotatedSummary(sessionId: Long, annotatedSummary: String) {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx >= 0) {
            sessions[idx] = sessions[idx].copy(annotatedSummary = annotatedSummary)
            _dataVersion.value += 1L
        }
    }

    override suspend fun saveSessionScorecard(scorecard: SessionScorecard) {
        scorecards.removeAll { it.sessionId == scorecard.sessionId }
        scorecards.add(scorecard)
        _dataVersion.value += 1L
    }

    override suspend fun getLatestScorecard(language: TargetLanguage): SessionScorecard? {
        val sessionsById = sessions.associateBy { it.id }
        return scorecards
            .mapNotNull { sc ->
                val session = sessionsById[sc.sessionId]?.takeIf { it.languageCode == language.code }
                    ?: return@mapNotNull null
                sc to session
            }
            .maxWithOrNull(compareBy<Pair<SessionScorecard, SessionRecord>> { it.second.startedAtMs }.thenBy { it.second.id })
            ?.first
    }

    override suspend fun getRecentSessions(language: TargetLanguage, limit: Int): List<SessionRecord> =
        sessions.filter { it.languageCode == language.code }
            .sortedWith(compareByDescending<SessionRecord> { it.startedAtMs }.thenByDescending { it.id })
            .take(limit)

    override suspend fun getSessionCount(language: TargetLanguage): Int =
        sessions.count { it.languageCode == language.code }

    override suspend fun getLatestSummary(language: TargetLanguage): String? =
        sessions.asSequence()
            .filter { it.languageCode == language.code && it.summary.isNotEmpty() }
            .maxByOrNull { it.startedAtMs }
            ?.summary

    override suspend fun getLearnerMemory(language: TargetLanguage): LearnerMemory? =
        memories[language.code]

    override suspend fun saveLearnerMemory(memory: LearnerMemory) {
        memories[memory.languageCode] = memory
        _dataVersion.value += 1L
    }

    override suspend fun getSkillItems(language: TargetLanguage): List<SkillItem> =
        skillsById.values.filter { it.languageCode == language.code }

    override suspend fun upsertSkillItems(items: List<SkillItem>) {
        if (items.isEmpty()) return
        items.forEach { skillsById[it.id] = it }
        _dataVersion.value += 1L
    }

    override suspend fun recordPracticeDay(
        dateIso: String,
        language: TargetLanguage,
        coldRecalls: Int,
        repairedErrors: Int,
        spokenSeconds: Int,
    ) {
        val key = dateIso to language.code
        val prev = practiceDays[key]
        practiceDays[key] = PracticeDayRecord(
            dateIso = dateIso,
            languageCode = language.code,
            coldRecalls = (prev?.coldRecalls ?: 0) + coldRecalls,
            repairedErrors = (prev?.repairedErrors ?: 0) + repairedErrors,
            spokenSeconds = (prev?.spokenSeconds ?: 0) + spokenSeconds,
        )
        _dataVersion.value += 1L
    }

    override suspend fun getPracticeDays(language: TargetLanguage, sinceDateIso: String): List<PracticeDayRecord> =
        practiceDays.values
            .filter { it.languageCode == language.code && it.dateIso >= sinceDateIso }
            .sortedBy { it.dateIso }

    override suspend fun getEpisodeProgress(language: TargetLanguage): Map<String, EpisodeProgressRecord> =
        episodeProgress.values
            .filter { it.languageCode == language.code }
            .associateBy { it.episodeId }

    override suspend fun recordEpisodeCompleted(episodeId: String, language: TargetLanguage, nowMs: Long) {
        val prev = episodeProgress[episodeId]
        episodeProgress[episodeId] = EpisodeProgressRecord(
            episodeId = episodeId,
            languageCode = language.code,
            status = "COMPLETED",
            completedCount = (prev?.completedCount ?: 0) + 1,
            lastPlayedMs = nowMs,
        )
        _dataVersion.value += 1L
    }
}

class FakeAudioRouting : AudioRoutingPort {
    var acquired = false
    var speakerphoneEnabled = true
    override fun acquire(useSpeakerphone: Boolean, onFocusPaused: () -> Unit, onFocusResumed: () -> Unit) {
        acquired = true
        speakerphoneEnabled = useSpeakerphone
    }
    override fun setSpeakerphone(enabled: Boolean) { speakerphoneEnabled = enabled }
    override fun release() { acquired = false }
}

class FakeAudioCapture : AudioCapturePort {
    override val inputLevel: StateFlow<Float> = MutableStateFlow(0f)
    override val isAecActive: StateFlow<Boolean> = MutableStateFlow(true)
    var started = false
    override fun start(onFrame: (buffer: ByteArray, length: Int) -> Unit) { started = true }
    override fun stop() { started = false }
}

class FakeAudioPlayback(
    private val timing: PlaybackTiming = PlaybackTiming(),
) : AudioPlaybackPort {
    override val queuedChunks: StateFlow<Int> = MutableStateFlow(0)
    var started = false
    var flushCount = 0
    override fun start() { started = true }
    override fun enqueue(pcm24kBytes: ByteArray) = Unit
    override fun markTurnComplete() = Unit
    override fun flush() { flushCount += 1 }
    override fun stop() { started = false }
    override fun timingSnapshot(): PlaybackTiming = timing
}

class FakeTransport : VoiceSessionTransport {
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<TransportEvent> = _events
    override val framesSent: StateFlow<Long> = MutableStateFlow(0L)
    override val framesDropped: StateFlow<Long> = MutableStateFlow(0L)

    val sentDirectives = mutableListOf<String>()
    val sentUserTexts = mutableListOf<String>()
    var connectCount = 0
    var disconnectCount = 0

    suspend fun emit(event: TransportEvent) {
        _events.emit(event)
    }

    override fun connect(config: VoiceSessionConfig) { connectCount += 1 }
    override fun sendAudio(pcm16kFrame: ByteArray, length: Int) = Unit
    override fun sendAudioStreamEnd() = Unit
    override fun sendUserText(text: String) { sentUserTexts.add(text) }
    override fun sendSilentDirectorDirective(directive: String) { sentDirectives.add(directive) }
    override fun disconnect() { disconnectCount += 1 }
}

class FakeCallService : CallServicePort {
    var running = false
    override fun start(languageLabel: String) { running = true }
    override fun stop() { running = false }
}

class FakeTurnAuditor(
    private val verdict: TurnAuditVerdict? = null,
) : TurnAuditorPort {
    override suspend fun auditAmbiguousTurn(
        apiKey: String,
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        expectedPhrase: String,
        expectedPhonetic: String,
        learnerTranscript: String,
        turnAudioPcm16k: ByteArray?,
    ): TurnAuditVerdict? = verdict
}

class FakePostSessionAnalyzer(
    private val result: SessionAnalysisResult? = null,
) : PostSessionAnalyzerPort {
    override suspend fun analyze(
        apiKey: String,
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        previousMemory: LearnerMemory?,
        entries: List<TranscriptEntry>,
    ): SessionAnalysisResult? = result
}

class FakeReferenceTts(
    private val wavBytes: ByteArray = byteArrayOf(1, 2, 3, 4),
    var returnNull: Boolean = false,
) : ReferenceTtsPort {
    val requestedIds = mutableListOf<String>()
    override suspend fun getReferenceClip(
        apiKey: String,
        language: TargetLanguage,
        itemId: String,
        phraseText: String,
        completedSessionCount: Int,
    ): ReferenceAudioClip? {
        requestedIds.add(itemId)
        if (returnNull) return null
        return ReferenceAudioClip(wavBytes = wavBytes, voiceName = language.defaultVoiceName, fromCache = true)
    }
}

class FakeClipPlayer : ClipPlaybackPort {
    val playedWavs = mutableListOf<ByteArray>()
    val playedPcms = mutableListOf<ByteArray>()
    var stopCalls = 0
    override fun playPcm16k(pcm16kBytes: ByteArray) { playedPcms.add(pcm16kBytes) }
    override fun playWav(wavBytes: ByteArray, speed: Float) { playedWavs.add(wavBytes) }
    override fun stop() { stopCalls += 1 }
}

class FakePitchExtractor(
    private val frames: List<PitchFrame> = emptyList(),
) : PitchExtractorPort {
    override suspend fun extractPitch(pcm16kMono: ByteArray): List<PitchFrame> = frames
}

class FakeEpisodeCatalog(
    private val episodes: List<EpisodeDefinition> = emptyList(),
) : EpisodeCatalogPort {
    override fun getEpisodes(language: TargetLanguage): List<EpisodeDefinition> =
        episodes.filter { it.languageCode == language.code }
    override fun getEpisodeById(episodeId: String): EpisodeDefinition? =
        episodes.firstOrNull { it.id == episodeId }
}
