package com.lix.app.domain.model

enum class Speaker {
    USER,
    TUTOR,
    SYSTEM,
}

data class TranscriptEntry(
    val id: Long,
    val speaker: Speaker,
    val text: String,
    val timestampMs: Long,
    val isFinal: Boolean = true,
)

enum class TurnPhase {
    IDLE,
    LISTENING,
    USER_SPEAKING,
    RESPONDING,
    RECONNECTING,
    MUTED,
}

sealed interface CallState {
    data object Idle : CallState
    data object Connecting : CallState
    data class Active(val phase: TurnPhase) : CallState
    data class Error(val message: String) : CallState
}

data class AudioMetrics(
    val inputLevel: Float = 0f,
    val framesSent: Long = 0L,
    val framesGated: Long = 0L,
    val framesDropped: Long = 0L,
    val playbackQueuedChunks: Int = 0,
    val aecActive: Boolean = false,
)

data class LearnerMemory(
    val languageCode: String,
    val knownPhrases: List<String> = emptyList(),
    val strugglePoints: List<String> = emptyList(),
    val nextTopic: String = "",
    val updatedAtMs: Long = 0L,
) {
    fun isNotEmpty(): Boolean =
        knownPhrases.isNotEmpty() || strugglePoints.isNotEmpty() || nextTopic.isNotBlank()

    fun formatForPrompt(): String {
        val parts = mutableListOf<String>()
        if (knownPhrases.isNotEmpty()) {
            parts.add("Known phrases: ${knownPhrases.joinToString("; ")}")
        }
        if (strugglePoints.isNotEmpty()) {
            parts.add("Watch out for / practice again: ${strugglePoints.joinToString("; ")}")
        }
        if (nextTopic.isNotBlank()) {
            parts.add("Suggested next step: $nextTopic")
        }
        return parts.joinToString("\n")
    }
}

data class SessionAnalysisResult(
    val updatedMemory: LearnerMemory,
    val annotatedNotes: String,
)

data class SessionRecord(
    val id: Long,
    val languageCode: String,
    val levelId: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val summary: String,
    val annotatedSummary: String = "",
    val entries: List<TranscriptEntry>,
)

sealed interface TransportEvent {
    data object Connected : TransportEvent
    data object SetupComplete : TransportEvent
    data class AudioChunk(val pcm24kBytes: ByteArray) : TransportEvent
    data class InputTranscriptDelta(val text: String) : TransportEvent
    data class OutputTranscriptDelta(val text: String) : TransportEvent
    data class VoiceActivity(val speaking: Boolean) : TransportEvent
    data class SessionResumptionUpdated(val handle: String, val resumable: Boolean) : TransportEvent
    data class GoAway(val timeLeft: String) : TransportEvent
    data object Interrupted : TransportEvent
    data object TurnComplete : TransportEvent
    data class Closed(val code: Int, val reason: String) : TransportEvent
    data class Failure(val message: String, val cause: Throwable? = null) : TransportEvent
}

data class VoiceSessionConfig(
    val apiKey: String,
    val modelId: String,
    val language: TargetLanguage,
    val bridgeLanguage: BridgeLanguage,
    val level: ProficiencyLevel,
    val systemInstruction: String,
    val voiceName: String = language.defaultVoiceName,
    val vadSilenceDurationMs: Int = 1_400,
    val resumptionHandle: String? = null,
) {
    companion object {
        val SUGGESTED_MODELS: List<String> = listOf(
            "gemini-4-live",
            "gemini-3.8-live",
            "gemini-2.5-flash-native-audio-preview-12-2025",
        )

        val SUGGESTED_VOICES: List<String> = listOf(
            "Aoede",
            "Kore",
            "Puck",
            "Charon",
            "Fenrir",
            "Zephyr",
        )
    }
}
