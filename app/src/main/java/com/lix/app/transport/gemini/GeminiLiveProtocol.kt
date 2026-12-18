package com.lix.app.transport.gemini

import com.lix.app.domain.model.AudioConfig
import com.lix.app.domain.model.TransportEvent
import com.lix.app.domain.model.VoiceSessionConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

/**
 * Pure Kotlin wire encoder/decoder for the Gemini Live BidiGenerateContent WebSocket protocol.
 */
object GeminiLiveProtocol {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun encodeSetup(config: VoiceSessionConfig): String {
        val payload = buildJsonObject {
            putJsonObject("setup") {
                put("model", GeminiLiveConfig.normalizeModelResource(config.modelId))
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") {
                        add(JsonPrimitive("AUDIO"))
                    }
                    putJsonObject("speechConfig") {
                        put("languageCode", config.language.speechLanguageCode)
                        putJsonObject("voiceConfig") {
                            putJsonObject("prebuiltVoiceConfig") {
                                put("voiceName", config.voiceName)
                            }
                        }
                    }
                }
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(
                            buildJsonObject {
                                put("text", config.systemInstruction)
                            },
                        )
                    }
                }
                putJsonObject("realtimeInputConfig") {
                    putJsonObject("automaticActivityDetection") {
                        put("disabled", false)
                        // Low start sensitivity avoids false speakerphone barge-ins while prefix
                        // padding preserves initial consonants; silenceDurationMs scales by tapering stage.
                        put("startOfSpeechSensitivity", "START_SENSITIVITY_LOW")
                        put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                        put("prefixPaddingMs", 150)
                        put("silenceDurationMs", config.vadSilenceDurationMs.coerceIn(700, 1_500))
                    }
                }
                putJsonObject("sessionResumption") {
                    config.resumptionHandle?.takeIf { it.isNotBlank() }?.let { handle ->
                        put("handle", handle)
                    }
                }
                putJsonObject("inputAudioTranscription") {}
                putJsonObject("outputAudioTranscription") {}
            }
        }
        return json.encodeToString(JsonObject.serializer(), payload)
    }

    fun encodeRealtimeAudio(pcm16kBytes: ByteArray): String {
        val encoded = Base64.getEncoder().encodeToString(pcm16kBytes)
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("audio") {
                    put("mimeType", AudioConfig.INPUT_MIME_TYPE)
                    put("data", encoded)
                }
            }
        }
        return json.encodeToString(JsonObject.serializer(), payload)
    }

    fun encodeAudioStreamEnd(): String {
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                put("audioStreamEnd", true)
            }
        }
        return json.encodeToString(JsonObject.serializer(), payload)
    }

    fun encodeUserTextTurn(text: String): String =
        encodeClientContentTurn(text = text, turnComplete = true)

    /**
     * Encodes a backstage [DIRECTOR] cue with turnComplete = false.
     * Empirically verified on gemini-4-live to stay silent (0 audio chunks) and steer the next reply.
     */
    fun encodeSilentDirectorDirective(directive: String): String =
        encodeClientContentTurn(text = "[DIRECTOR] $directive", turnComplete = false)

    private fun encodeClientContentTurn(text: String, turnComplete: Boolean): String {
        val payload = buildJsonObject {
            putJsonObject("clientContent") {
                putJsonArray("turns") {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            putJsonArray("parts") {
                                add(
                                    buildJsonObject {
                                        put("text", text)
                                    },
                                )
                            }
                        },
                    )
                }
                put("turnComplete", turnComplete)
            }
        }
        return json.encodeToString(JsonObject.serializer(), payload)
    }

    /** Returns true for benign server heartbeat or no-op frames that should not spam logs. */
    fun isBenignNoOpFrame(rawJson: String): Boolean {
        val trimmed = rawJson.trim()
        if (trimmed == "{}") return true
        val root = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return false
        if (root.isEmpty()) return true
        if (root.keys == setOf("serverContent")) {
            val sc = root["serverContent"] as? JsonObject ?: return false
            if (sc.isEmpty() || sc.keys == setOf("generationComplete")) return true
        }
        return false
    }

    fun decodeServerMessage(rawJson: String): List<TransportEvent> {
        val root = try {
            json.parseToJsonElement(rawJson) as? JsonObject
                ?: return listOf(TransportEvent.Failure("Malformed server JSON"))
        } catch (e: Exception) {
            return listOf(TransportEvent.Failure("Malformed server JSON", e))
        }

        val events = mutableListOf<TransportEvent>()

        (root["error"] as? JsonObject)?.let { errorObj ->
            val msg = (errorObj["message"] as? JsonPrimitive)?.contentOrNull ?: "Unknown server error"
            events.add(TransportEvent.Failure(msg))
            return events
        }

        if (root.containsKey("setupComplete")) {
            events.add(TransportEvent.SetupComplete)
        }

        (root["sessionResumptionUpdate"] as? JsonObject)?.let { update ->
            val handle = (update["newHandle"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val resumable = (update["resumable"] as? JsonPrimitive)?.booleanOrNull ?: false
            if (handle.isNotEmpty()) {
                events.add(TransportEvent.SessionResumptionUpdated(handle = handle, resumable = resumable))
            }
        }

        (root["goAway"] as? JsonObject)?.let { goAway ->
            val timeLeft = (goAway["timeLeft"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            events.add(TransportEvent.GoAway(timeLeft = timeLeft))
        }

        (root["voiceActivity"] as? JsonObject)?.let { vad ->
            when ((vad["type"] as? JsonPrimitive)?.contentOrNull) {
                "ACTIVITY_START" -> events.add(TransportEvent.VoiceActivity(speaking = true))
                "ACTIVITY_END" -> events.add(TransportEvent.VoiceActivity(speaking = false))
            }
        }

        val serverContent = root["serverContent"] as? JsonObject ?: return events

        if ((serverContent["interrupted"] as? JsonPrimitive)?.booleanOrNull == true) {
            events.add(TransportEvent.Interrupted)
        }

        (serverContent["inputTranscription"] as? JsonObject)
            ?.get("text")
            ?.let { it as? JsonPrimitive }
            ?.contentOrNull
            ?.takeIf { it.isNotEmpty() }
            ?.let { events.add(TransportEvent.InputTranscriptDelta(it)) }

        (serverContent["outputTranscription"] as? JsonObject)
            ?.get("text")
            ?.let { it as? JsonPrimitive }
            ?.contentOrNull
            ?.takeIf { it.isNotEmpty() }
            ?.let { events.add(TransportEvent.OutputTranscriptDelta(it)) }

        val parts: JsonArray? = (serverContent["modelTurn"] as? JsonObject)
            ?.get("parts") as? JsonArray

        parts?.forEach { element ->
            val partObj = element as? JsonObject ?: return@forEach
            val inlineData = partObj["inlineData"] as? JsonObject ?: return@forEach
            val mimeType = (inlineData["mimeType"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val base64Data = (inlineData["data"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (mimeType.startsWith("audio/pcm") && base64Data.isNotEmpty()) {
                val pcmBytes = runCatching { Base64.getDecoder().decode(base64Data) }.getOrNull() ?: return@forEach
                events.add(TransportEvent.AudioChunk(pcmBytes))
            }
        }

        if ((serverContent["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true) {
            events.add(TransportEvent.TurnComplete)
        }

        return events
    }
}
