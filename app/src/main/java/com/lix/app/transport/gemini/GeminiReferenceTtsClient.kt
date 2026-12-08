package com.lix.app.transport.gemini

import android.util.Log
import com.lix.app.audio.WavDecoder
import com.lix.app.audio.WavEncoder
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.port.ReferenceAudioClip
import com.lix.app.domain.port.ReferenceTtsPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.Base64
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Generates and caches native reference WAV clips via `gemini-3.8-flash-tts` (verified ~2.6 s
 * returning `audio/wav`; avoids `gemini-3.8-flash-lite-tts` which timed out past 12 s).
 *
 * Implements Perrachione et al. (2011) and Wang et al. (1999) HVPT staging:
 * - Sessions 1-5 (`completedSessionCount < 5`): pinned single native voice (blocked talker).
 * - Session 6+: rotates across 6 distinct voices for speaker-independent tone generalization.
 */
class GeminiReferenceTtsClient(
    private val cacheRootDir: File,
    private val okHttpClient: OkHttpClient = GeminiRestClient.defaultOkHttpClient(),
    private val logInfo: (String) -> Unit = { Log.i(TAG, it) },
    private val logWarning: (String) -> Unit = { Log.w(TAG, it) },
) : ReferenceTtsPort {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override suspend fun getReferenceClip(
        apiKey: String,
        language: TargetLanguage,
        itemId: String,
        phraseText: String,
        completedSessionCount: Int,
    ): ReferenceAudioClip? = withContext(Dispatchers.IO) {
        val cleanPhrase = phraseText.trim()
        if (cleanPhrase.isEmpty()) return@withContext null

        val voiceName = selectVoiceForSession(language, itemId, completedSessionCount)
        val cacheFile = cacheFileFor(language.code, voiceName, itemId)
        readValidCachedWav(cacheFile)?.let { cachedBytes ->
            return@withContext ReferenceAudioClip(
                wavBytes = cachedBytes,
                voiceName = voiceName,
                fromCache = true,
            )
        }

        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) return@withContext null

        val payload = encodeTtsRequest(
            phraseText = cleanPhrase,
            languageCode = language.speechLanguageCode,
            voiceName = voiceName,
        )
        val request = Request.Builder()
            .url("$REST_BASE_URL/$TTS_MODEL_ID:generateContent")
            .header("x-goog-api-key", trimmedKey)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        try {
            val raw = executeCancellable(request) ?: return@withContext null
            val wavBytes = decodeAudioResponseToWav(raw) ?: return@withContext null
            writeAtomically(cacheFile, wavBytes)
            logInfo("Synthesized and cached reference WAV ($voiceName, ${wavBytes.size} bytes) for $itemId")
            ReferenceAudioClip(
                wavBytes = wavBytes,
                voiceName = voiceName,
                fromCache = false,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarning("Reference TTS failed for $itemId: ${e.message}")
            null
        }
    }

    private suspend fun executeCancellable(request: Request): String? =
        suspendCancellableCoroutine { cont ->
            val call = okHttpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            val raw = res.body?.string().orEmpty()
                            if (!res.isSuccessful) {
                                logWarning("Reference TTS HTTP ${res.code}: ${raw.take(160)}")
                                if (cont.isActive) cont.resume(null)
                                return
                            }
                            if (cont.isActive) cont.resume(raw)
                        }
                    }
                },
            )
        }

    private fun readValidCachedWav(cacheFile: File): ByteArray? {
        if (!cacheFile.exists() || cacheFile.length() <= 44L) return null
        val cachedBytes = runCatching { cacheFile.readBytes() }.getOrNull() ?: return null
        val decoded = WavDecoder.parseWav(cachedBytes)
        if (decoded == null || decoded.pcmBytes.isEmpty()) {
            logWarning("Deleting corrupt cached WAV file: ${cacheFile.name}")
            runCatching { cacheFile.delete() }
            return null
        }
        return cachedBytes
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: return
        parent.mkdirs()
        val tmp = File(parent, "${target.name}.${System.nanoTime()}.tmp")
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        } catch (e: Exception) {
            logWarning("Failed to cache reference WAV: ${e.message}")
            runCatching { tmp.delete() }
        }
    }

    internal fun encodeTtsRequest(
        phraseText: String,
        languageCode: String,
        voiceName: String,
    ): String {
        val payload = buildJsonObject {
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", phraseText) })
                        }
                    },
                )
            }
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") {
                    add(JsonPrimitive("AUDIO"))
                }
                putJsonObject("speechConfig") {
                    put("languageCode", languageCode)
                    putJsonObject("voiceConfig") {
                        putJsonObject("prebuiltVoiceConfig") {
                            put("voiceName", voiceName)
                        }
                    }
                }
            }
        }
        return json.encodeToString(JsonObject.serializer(), payload)
    }

    internal fun decodeAudioResponseToWav(rawBody: String): ByteArray? {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull() ?: return null
        val parts = root["candidates"]
            ?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray
            ?: return null

        for (part in parts) {
            val inline = part.jsonObject["inlineData"]?.jsonObject ?: continue
            val mime = inline["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            val b64 = inline["data"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (b64.isEmpty()) continue

            val bytes = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: continue
            val wavBytes = when {
                mime.startsWith("audio/wav") || mime.startsWith("audio/x-wav") -> bytes
                mime.startsWith("audio/l16") || mime.startsWith("audio/pcm") -> {
                    val rate = parseSampleRate(mime) ?: DEFAULT_PCM_RATE_HZ
                    WavEncoder.encodePcm16kMono(bytes, sampleRateHz = rate)
                }
                else -> continue
            }
            val parsed = WavDecoder.parseWav(wavBytes)
            if (parsed != null && parsed.pcmBytes.isNotEmpty()) {
                return wavBytes
            }
        }
        return null
    }

    internal fun cacheFileFor(languageCode: String, voiceName: String, itemId: String): File {
        val safeId = itemId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val safeVoice = voiceName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(File(File(cacheRootDir, languageCode), safeVoice), "$safeId.wav")
    }

    private fun parseSampleRate(mimeType: String): Int? =
        RATE_REGEX.find(mimeType)?.groupValues?.getOrNull(1)?.toIntOrNull()

    companion object {
        private const val TAG = "GeminiReferenceTts"
        private const val REST_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        private const val TTS_MODEL_ID = "gemini-3.8-flash-tts"
        private const val BLOCKED_TALKER_SESSION_LIMIT = 5
        private const val DEFAULT_PCM_RATE_HZ = 24_000
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val RATE_REGEX = Regex("rate=(\\d+)")

        // Fenrir is excluded for Mandarin reference clips: empirical Session 21 WAV analysis showed
        // an ultra-narrow ~4.5-semitone bass span (87-113 Hz) that drops trailing neutral tones.
        private val MANDARIN_HVPT_VOICES = listOf("Aoede", "Kore", "Puck", "Charon", "Zephyr")

        internal fun selectVoiceForSession(
            language: TargetLanguage,
            itemId: String,
            completedSessionCount: Int,
        ): String {
            if (completedSessionCount < BLOCKED_TALKER_SESSION_LIMIT) {
                return language.defaultVoiceName
            }
            val pool = if (language == TargetLanguage.MANDARIN) {
                MANDARIN_HVPT_VOICES
            } else {
                GeminiLiveConfig.SUGGESTED_VOICES
            }
            val idx = Math.floorMod(completedSessionCount + itemId.hashCode(), pool.size)
            return pool[idx]
        }
    }
}
