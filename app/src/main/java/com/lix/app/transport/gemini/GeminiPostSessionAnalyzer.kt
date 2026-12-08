package com.lix.app.transport.gemini

import android.util.Log
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.SessionAnalysisResult
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.port.PostSessionAnalyzerPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Asynchronous post-call analyzer using Gemini Flash REST API to:
 * 1. Merge the session into a compact per-language [LearnerMemory].
 * 2. Produce script + phonetic review notes (Hanzi + Pinyin for Mandarin, Kanji + Furigana for Japanese).
 */
class GeminiPostSessionAnalyzer(
    private val restClient: GeminiRestClient = GeminiRestClient(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : PostSessionAnalyzerPort {

    override suspend fun analyze(
        apiKey: String,
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        previousMemory: LearnerMemory?,
        entries: List<TranscriptEntry>,
    ): SessionAnalysisResult? = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext null
        val dialogueLines = entries
            .filter { it.speaker != Speaker.SYSTEM && it.text.isNotBlank() }
            .joinToString("\n") { entry ->
                val role = if (entry.speaker == Speaker.USER) "Learner" else "Tutor"
                "$role: ${entry.text.trim()}"
            }
        if (dialogueLines.isBlank()) return@withContext null

        Log.i(TAG, "Starting post-session analysis for ${language.code} (${entries.size} entries)")

        val prompt = buildAnalysisPrompt(
            language = language,
            bridgeLanguage = bridgeLanguage,
            previousMemory = previousMemory,
            transcript = dialogueLines,
        )

        val response = restClient.generateJsonContent(
            apiKey = apiKey,
            payload = buildRequestPayload(prompt),
            logTag = TAG,
        ) ?: return@withContext null

        val parsed = parseCleanedJson(
            cleanedJsonText = response.cleanedJsonText,
            languageCode = language.code,
            nowMs = clockMs(),
        )
        if (parsed != null) {
            Log.i(TAG, "Post-session memory updated via ${response.modelId}: ${parsed.updatedMemory.knownPhrases.size} phrases")
        } else {
            Log.w(TAG, "Failed to parse post-session JSON from ${response.modelId}")
        }
        parsed
    }

    internal fun buildRequestPayload(prompt: String): JsonObject =
        buildJsonObject {
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", prompt) })
                        }
                    },
                )
            }
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                put("temperature", 0.2)
            }
        }

    internal fun parseGenerateContentResponse(
        rawBody: String,
        languageCode: String,
        nowMs: Long,
    ): SessionAnalysisResult? {
        val cleaned = restClient.extractCandidateJsonText(rawBody) ?: return null
        return parseCleanedJson(cleaned, languageCode, nowMs)
    }

    private fun parseCleanedJson(
        cleanedJsonText: String,
        languageCode: String,
        nowMs: Long,
    ): SessionAnalysisResult? {
        val dto = runCatching { restClient.json.decodeFromString(AnalysisDto.serializer(), cleanedJsonText) }
            .getOrNull() ?: return null

        val memory = LearnerMemory(
            languageCode = languageCode,
            knownPhrases = dto.knownPhrases.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_KNOWN_PHRASES),
            strugglePoints = dto.strugglePoints.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_STRUGGLE_POINTS),
            nextTopic = dto.nextTopic.trim(),
            updatedAtMs = nowMs,
        )
        return SessionAnalysisResult(
            updatedMemory = memory,
            annotatedNotes = dto.annotatedNotes.trim(),
        )
    }

    private fun buildAnalysisPrompt(
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        previousMemory: LearnerMemory?,
        transcript: String,
    ): String {
        val scriptGuidance = when (language) {
            TargetLanguage.MANDARIN -> "Always write Mandarin phrases with Simplified Hanzi + tone-marked Pinyin + ${bridgeLanguage.displayName} meaning, e.g. 你好 (Nǐ hǎo) - hello."
            TargetLanguage.JAPANESE -> "Always write Japanese phrases with Kanji/Kana + romaji + ${bridgeLanguage.displayName} meaning, e.g. はじめまして (Hajimemashite) - nice to meet you."
            TargetLanguage.SPANISH -> "Write Spanish phrases with ${bridgeLanguage.displayName} meaning, e.g. ¿Cómo estás? - how are you."
        }
        val prevBlock = previousMemory?.formatForPrompt()?.ifBlank { "(none)" } ?: "(none)"

        return """
            You are updating a compact local language-learner memory after a spoken ${language.displayName} coaching call.
            Return ONLY valid JSON matching this exact schema:
            {
              "knownPhrases": ["string"],
              "strugglePoints": ["string"],
              "nextTopic": "string",
              "annotatedNotes": "string"
            }

            Rules:
            - $scriptGuidance
            - Merge previous knownPhrases with phrases the learner actually said out loud in this session (keep max 25 items).
            - Update strugglePoints (max 8 items) with real pronunciation, tone, recall, or language-fallback issues observed; drop issues that were clearly fixed.
            - Set nextTopic to one concrete, practical follow-up mini-scenario for the next call.
            - Set annotatedNotes to a concise 2 to 5 line review note of what was practiced in this session, written with target script, phonetics, and ${bridgeLanguage.displayName} glosses.

            Previous learner memory:
            $prevBlock

            Session transcript:
            $transcript
        """.trimIndent()
    }

    @Serializable
    private data class AnalysisDto(
        val knownPhrases: List<String> = emptyList(),
        val strugglePoints: List<String> = emptyList(),
        val nextTopic: String = "",
        val annotatedNotes: String = "",
    )

    companion object {
        private const val TAG = "GeminiPostSession"
        private const val MAX_KNOWN_PHRASES = 25
        private const val MAX_STRUGGLE_POINTS = 8
    }
}
