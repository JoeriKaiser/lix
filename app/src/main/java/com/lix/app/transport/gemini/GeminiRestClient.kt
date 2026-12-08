package com.lix.app.transport.gemini

import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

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

    fun generateJsonContent(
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
                okHttpClient.newCall(request).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        Log.w(logTag, "Gemini REST ($modelId) HTTP ${response.code}: ${raw.take(160)}")
                        if (response.code == 404 || response.code == 429 || response.code in 500..599) {
                            return@use
                        }
                        return null
                    }
                    val cleaned = extractCandidateJsonText(raw)
                    if (cleaned != null) {
                        return GeminiRestResponse(modelId = modelId, cleanedJsonText = cleaned)
                    }
                    Log.w(logTag, "Gemini REST ($modelId) returned no candidate text: ${raw.take(200)}")
                }
            } catch (e: Exception) {
                Log.w(logTag, "Gemini REST ($modelId) failed: ${e.message}")
            }
        }
        return null
    }

    fun extractCandidateJsonText(rawBody: String): String? {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull() ?: return null
        val text = root["candidates"]
            ?.jsonArray
            ?.firstOrNull()
            ?.jsonObject
            ?.get("content")
            ?.jsonObject
            ?.get("parts")
            ?.jsonArray
            ?.firstOrNull()
            ?.jsonObject
            ?.get("text")
            ?.jsonPrimitive
            ?.contentOrNull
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
