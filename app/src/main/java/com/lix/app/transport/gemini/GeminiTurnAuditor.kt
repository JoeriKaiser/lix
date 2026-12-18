package com.lix.app.transport.gemini

import android.util.Log
import com.lix.app.audio.TurnAudioBuffer
import com.lix.app.audio.WavEncoder
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.port.TurnAuditVerdict
import com.lix.app.domain.port.TurnAuditorPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

/**
 * Tier 2 side-channel turn auditor backed by gemini-flash-lite-latest (~0.8-1.2 s) with
 * automatic fallback to gemini-3.5-flash-lite.
 *
 * Requires raw 16 kHz turn PCM and runs a strictly blind verbatim multimodal transcription
 * (never mentioning the expected target phrase in the prompt, preventing confirmation hallucination)
 * so [com.lix.app.pedagogy.PedagogicalDirector] can deterministically verify whether streaming ASR
 * dropped a syllable or the learner genuinely omitted it.
 */
class GeminiTurnAuditor(
    private val restClient: GeminiRestClient = GeminiRestClient(),
) : TurnAuditorPort {

    override suspend fun auditAmbiguousTurn(
        apiKey: String,
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        expectedPhrase: String,
        expectedPhonetic: String,
        learnerTranscript: String,
        turnAudioPcm16k: ByteArray?,
    ): TurnAuditVerdict? = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || turnAudioPcm16k == null || turnAudioPcm16k.size < TurnAudioBuffer.MIN_AUDITABLE_BYTES) {
            return@withContext null
        }
        runBlindAudioAudit(apiKey, language, bridgeLanguage, turnAudioPcm16k)
    }

    private suspend fun runBlindAudioAudit(
        apiKey: String,
        language: TargetLanguage,
        bridgeLanguage: BridgeLanguage,
        pcm16k: ByteArray,
    ): TurnAuditVerdict? {
        val wavBytes = WavEncoder.encodePcm16kMono(pcm16k)
        val wavBase64 = Base64.getEncoder().encodeToString(wavBytes)

        val scriptInstruction = when (language) {
            TargetLanguage.MANDARIN ->
                "The speaker is practicing Mandarin Chinese (Putonghua). Transcribe spoken Mandarin verbatim using Simplified Chinese characters (简体中文) ONLY. Never output Romanized Pinyin, Spanish, or other unrelated languages for Mandarin speech."
            TargetLanguage.JAPANESE ->
                "The speaker is practicing Japanese. Transcribe spoken Japanese verbatim using Japanese script (Hiragana/Katakana/Kanji)."
            TargetLanguage.SPANISH ->
                "The speaker is practicing Spanish. Transcribe spoken Spanish verbatim."
        }

        // Intentionally BLIND to expectedPhrase so the model cannot hallucinate the expected answer.
        val prompt = """
            $scriptInstruction
            Preserve every spoken syllable strictly without auto-correcting into more common greetings.
            If the speaker speaks only ${bridgeLanguage.displayName}, transcribe the ${bridgeLanguage.displayName}.
            If the clip contains only silence or background noise with no intelligible speech, return {"speechDetected": false, "transcript": ""}.
            Return ONLY valid JSON: {"speechDetected": boolean, "transcript": "string"}.
        """.trimIndent()

        val payload = buildJsonObject {
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(
                                buildJsonObject {
                                    putJsonObject("inlineData") {
                                        put("mimeType", "audio/wav")
                                        put("data", wavBase64)
                                    }
                                },
                            )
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

        Log.i(TAG, "Blind audio audit started")
        val response = restClient.generateJsonContent(apiKey, payload, TAG) ?: run {
            Log.i(TAG, "Blind audio result status=unavailable")
            return null
        }
        return try {
            val dto = restClient.json.decodeFromString(BlindAudioDto.serializer(), response.cleanedJsonText)
            val normalized = if (dto.speechDetected) normalizeCjkSpacing(dto.transcript.trim()) else ""
            val status = when {
                !dto.speechDetected -> "no_speech"
                normalized.isEmpty() -> "empty_transcript"
                else -> "transcribed"
            }
            Log.i(TAG, "Blind audio result model=${response.modelId} status=$status")
            if (normalized.isEmpty()) return null
            TurnAuditVerdict(
                passed = false,
                heardTranscript = normalized,
                fromAudio = true,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Blind audio result model=${response.modelId} status=invalid_response error=${e.javaClass.simpleName}")
            null
        }
    }

    @Serializable
    private data class BlindAudioDto(
        val speechDetected: Boolean = false,
        val transcript: String = "",
    )

    companion object {
        private const val TAG = "GeminiTurnAuditor"

        /** Removes extraneous spaces inserted between adjacent CJK ideographs (e.g. "你 还 好 吗" -> "你还好吗"). */
        internal fun normalizeCjkSpacing(text: String): String {
            if (text.length < 3) return text
            val out = StringBuilder(text.length)
            for (i in text.indices) {
                val ch = text[i]
                if (ch == ' ' && i > 0 && i < text.lastIndex &&
                    text[i - 1].isCjkChar() && text[i + 1].isCjkChar()
                ) {
                    continue
                }
                out.append(ch)
            }
            return out.toString()
        }

        private fun Char.isCjkChar(): Boolean =
            code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0x3040..0x30FF
    }
}
