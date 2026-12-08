package com.lix.app.data

import android.content.Context
import android.util.Log
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.port.EpisodeCatalogPort
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Loads hand-authored survival episodes from bundled assets (`assets/episodes/<lang>.json`).
 * Keeps JSON decoding pure in [parseEpisodesJson] so JVM unit tests verify every bundled asset.
 */
class AssetEpisodeCatalog(
    context: Context,
) : EpisodeCatalogPort {
    private val appContext = context.applicationContext
    private val cache: Map<String, List<EpisodeDefinition>> = buildMap {
        for (lang in TargetLanguage.entries) {
            val loaded = loadLanguageEpisodes(lang.code)
            put(lang.code, loaded)
        }
    }

    override fun getEpisodes(language: TargetLanguage): List<EpisodeDefinition> =
        cache[language.code].orEmpty()

    override fun getEpisodeById(episodeId: String): EpisodeDefinition? =
        cache.values.asSequence().flatten().firstOrNull { it.id == episodeId }

    private fun loadLanguageEpisodes(languageCode: String): List<EpisodeDefinition> {
        val assetPath = "episodes/$languageCode.json"
        return try {
            val raw = appContext.assets.open(assetPath).bufferedReader().use { it.readText() }
            parseEpisodesJson(raw)
        } catch (e: Exception) {
            Log.w(TAG, "Could not load $assetPath: ${e.message}")
            emptyList()
        }
    }

    companion object {
        private const val TAG = "AssetEpisodeCatalog"
        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
        private val episodeListSerializer = ListSerializer(EpisodeDefinition.serializer())

        fun parseEpisodesJson(rawJson: String): List<EpisodeDefinition> =
            json.decodeFromString(episodeListSerializer, rawJson)
                .sortedBy { it.orderIndex }
    }
}
