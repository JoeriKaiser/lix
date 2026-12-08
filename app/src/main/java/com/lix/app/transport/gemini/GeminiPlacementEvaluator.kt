package com.lix.app.transport.gemini

import android.util.Log
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.PlacementResult
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.port.PlacementEvaluatorPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Classifies a 60-second Voice Placement transcript into a starting [ProficiencyLevel]
 * via gemini-flash-lite-latest with automatic fallback to gemini-3.5-flash-lite.
 */
class GeminiPlacementEvaluator(
    private val restClient: GeminiRestClient = GeminiRestClient(),
) : PlacementEvaluatorPort {

    override suspend fun evaluatePlacement(
        apiKey: String,
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        entries: List<TranscriptEntry>,
    ): PlacementResult? = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext null
        val dialogue = entries
            .filter { it.speaker != Speaker.SYSTEM && it.text.isNotBlank() }
            .joinToString("\n") { entry ->
                val role = if (entry.speaker == Speaker.USER) "Learner" else "Tutor"
                "$role: ${entry.text.trim()}"
            }
        if (dialogue.isBlank()) return@withContext null

        val prompt = """
            You are evaluating a short spoken placement check for ${language.displayName}.
            Choose the learner's starting level strictly from their spoken turns:
            - "zero": little or no target-language speech, mostly ${bridgeLanguage.displayName} or single repeated words.
            - "beginner": can handle basic greetings/orders with short memorized phrases.
            - "elementary": can form simple multi-word answers about everyday topics.
            - "conversational": comfortable holding spontaneous open-ended turns in ${language.displayName}.

            Return ONLY valid JSON: {"levelId": "zero|beginner|elementary|conversational", "summary": "1 concise sentence in ${bridgeLanguage.displayName} explaining the placement"}.

            Transcript:
            $dialogue
        """.trimIndent()

        val payload = buildJsonObject {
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
                put("temperature", 0.0)
            }
        }

        val response = restClient.generateJsonContent(apiKey, payload, TAG) ?: return@withContext null
        return@withContext try {
            val dto = restClient.json.decodeFromString(PlacementDto.serializer(), response.cleanedJsonText)
            val level = ProficiencyLevel.fromId(dto.levelId.lowercase().trim())
            PlacementResult(
                language = language,
                recommendedLevel = level,
                promotedSkillCount = 0,
                summary = dto.summary.trim().ifBlank { "Placed at ${level.label}." },
            )
        } catch (e: Exception) {
            Log.w(TAG, "Placement eval (${response.modelId}) JSON parse failed: ${e.message}")
            null
        }
    }

    @Serializable
    private data class PlacementDto(
        val levelId: String = "zero",
        val summary: String = "",
    )

    companion object {
        private const val TAG = "GeminiPlacementEval"
    }
}
