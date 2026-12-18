package com.lix.app.transport.gemini

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class GeminiRestResponse(
    val modelId: String,
    val cleanedJsonText: String,
)

/**
 * Shared REST client for Gemini `generateContent` JSON calls (TurnAuditor, PostSessionAnalyzer,
 * and PlacementEvaluator). Passes the API key via `x-goog-api-key` header instead of URL query
 * parameters so secrets stay out of request URLs and exception logs.
 */
class GeminiRestClient(
    private val okHttpClient: OkHttpClient = defaultOkHttpClient(),
) {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun generateJsonContent(
        apiKey: String,
        payload: JsonObject,
        logTag: String,
        modelChain: List<String> = DEFAULT_FLASH_LITE_CHAIN,
    ): GeminiRestResponse? {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) return null

        val bodyStr = json.encodeToString(JsonObject.serializer(), payload)
        for (modelId in modelChain) {
            val url = "$REST_BASE_URL/$modelId:generateContent"
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", trimmedKey)
                .post(bodyStr.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            try {
                executeCancellable(request).use { response ->
                    if (!response.isSuccessful) {
                        Log.w(logTag, "Gemini REST ($modelId) HTTP ${response.code}")
                        if (response.code == 404 || response.code == 429 || response.code in 500..599) {
                            return@use
                        }
                        return null
                    }
                    val cleaned = extractCandidateJsonText(response.body?.string().orEmpty())
                    if (cleaned != null) {
                        return GeminiRestResponse(modelId = modelId, cleanedJsonText = cleaned)
                    }
                    Log.w(logTag, "Gemini REST ($modelId) returned no candidate text")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(logTag, "Gemini REST ($modelId) failed: ${e.javaClass.simpleName}")
            }
        }
        return null
    }

    private suspend fun executeCancellable(request: Request): Response =
        suspendCancellableCoroutine { cont ->
            val call = okHttpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (cont.isActive) {
                            cont.resume(response)
                        } else {
                            response.close()
                        }
                    }
                },
            )
        }

    fun extractCandidateJsonText(rawBody: String): String? {
        val root = runCatching { json.parseToJsonElement(rawBody) as? JsonObject }.getOrNull() ?: return null
        val candidates = root["candidates"] as? JsonArray ?: return null
        val firstCandidate = candidates.firstOrNull() as? JsonObject ?: return null
        val content = firstCandidate["content"] as? JsonObject ?: return null
        val parts = content["parts"] as? JsonArray ?: return null

        val text = parts.asSequence()
            .mapNotNull { it as? JsonObject }
            .filter { (it["thought"] as? JsonPrimitive)?.booleanOrNull != true }
            .mapNotNull { (it["text"] as? JsonPrimitive)?.contentOrNull }
            .firstOrNull { it.isNotBlank() }
            ?: return null

        return text.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }

    companion object {
        private const val REST_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val DEFAULT_FLASH_LITE_CHAIN = listOf("gemini-flash-lite-latest", "gemini-3.5-flash-lite")

        fun defaultOkHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .build()
    }
}
