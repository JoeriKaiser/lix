package com.lix.app.di

import android.content.Context
import android.util.Log
import com.lix.app.audio.AndroidAudioCapture
import com.lix.app.audio.AndroidAudioPlayback
import com.lix.app.audio.AudioSessionCoordinator
import com.lix.app.data.AssetEpisodeCatalog
import com.lix.app.data.SharedPrefsAppPreferences
import com.lix.app.data.SqliteSessionRepository
import com.lix.app.domain.port.AppPreferencesPort
import com.lix.app.domain.port.EpisodeCatalogPort
import com.lix.app.domain.port.SessionRepository
import com.lix.app.pedagogy.PedagogicalDirector
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.service.VoiceCallForegroundService
import com.lix.app.session.VoiceSessionController
import com.lix.app.transport.gemini.GeminiLiveTransport
import com.lix.app.transport.gemini.GeminiPlacementEvaluator
import com.lix.app.transport.gemini.GeminiPostSessionAnalyzer
import com.lix.app.transport.gemini.GeminiRestClient
import com.lix.app.transport.gemini.GeminiTurnAuditor

/**
 * Explicit manual dependency graph. No reflection or codegen magic.
 */
class AppContainer(appContext: Context) {
    val preferences: AppPreferencesPort = SharedPrefsAppPreferences(appContext)
    val sessionRepository: SessionRepository = SqliteSessionRepository(appContext)
    val episodeCatalog: EpisodeCatalogPort = AssetEpisodeCatalog(appContext)

    val mandarinPhonetics: MandarinPhoneticsEngine = loadMandarinPhonetics(appContext)

    private val wsOkHttpClient = GeminiLiveTransport.defaultOkHttpClient()
    private val geminiRestClient = GeminiRestClient(GeminiRestClient.defaultOkHttpClient())
    private val audioRouting = AudioSessionCoordinator(appContext)
    private val audioCapture = AndroidAudioCapture()
    private val audioPlayback = AndroidAudioPlayback()
    private val transport = GeminiLiveTransport(wsOkHttpClient)
    private val callService = VoiceCallForegroundService.createPort(appContext)
    private val director = PedagogicalDirector(mandarinPhonetics)
    private val turnAuditor = GeminiTurnAuditor(geminiRestClient)
    private val postSessionAnalyzer = GeminiPostSessionAnalyzer(geminiRestClient)
    private val placementEvaluator = GeminiPlacementEvaluator(geminiRestClient)

    val sessionController = VoiceSessionController(
        audioRouting = audioRouting,
        audioCapture = audioCapture,
        audioPlayback = audioPlayback,
        transport = transport,
        repository = sessionRepository,
        preferences = preferences,
        callService = callService,
        director = director,
        turnAuditor = turnAuditor,
        postSessionAnalyzer = postSessionAnalyzer,
        placementEvaluator = placementEvaluator,
        onNonFatalError = { operation, error ->
            Log.w(TAG, "VoiceSessionController $operation failed: ${error.message}", error)
        },
    )

    private fun loadMandarinPhonetics(context: Context): MandarinPhoneticsEngine = try {
        context.assets.open("lexicon/mandarin_pinyin.tsv").bufferedReader().use { reader ->
            MandarinPhoneticsEngine.fromReader(reader)
        }
    } catch (e: Exception) {
        Log.w(TAG, "Failed to load mandarin_pinyin.tsv asset: ${e.message}")
        MandarinPhoneticsEngine(emptyMap())
    }

    companion object {
        private const val TAG = "AppContainer"
    }
}
