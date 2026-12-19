package com.lix.app.transport.gemini

import com.lix.app.domain.model.VoiceSessionConfig

object GeminiLiveConfig {
    const val WEBSOCKET_BASE_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    const val DEFAULT_MODEL_ID = "gemini-4-live"

    val SUGGESTED_MODELS: List<String> = VoiceSessionConfig.SUGGESTED_MODELS

    val SUGGESTED_VOICES: List<String> = VoiceSessionConfig.SUGGESTED_VOICES

    fun buildEndpointUrl(apiKey: String): String =
        "$WEBSOCKET_BASE_URL?key=${apiKey.trim()}"

    fun normalizeModelResource(modelId: String): String {
        val trimmed = modelId.trim()
        return if (trimmed.startsWith("models/")) trimmed else "models/$trimmed"
    }
}
