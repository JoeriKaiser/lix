package com.lix.app.transport.gemini

object GeminiLiveConfig {
    const val WEBSOCKET_BASE_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    const val DEFAULT_MODEL_ID = "gemini-4-live"

    val SUGGESTED_MODELS = listOf(
        "gemini-4-live",
        "gemini-3.8-live",
        "gemini-2.5-flash-native-audio-preview-12-2025",
    )

    val SUGGESTED_VOICES = listOf(
        "Aoede",
        "Kore",
        "Puck",
        "Charon",
        "Fenrir",
        "Zephyr",
    )

    fun buildEndpointUrl(apiKey: String): String =
        "$WEBSOCKET_BASE_URL?key=${apiKey.trim()}"

    fun normalizeModelResource(modelId: String): String {
        val trimmed = modelId.trim()
        return if (trimmed.startsWith("models/")) trimmed else "models/$trimmed"
    }
}
