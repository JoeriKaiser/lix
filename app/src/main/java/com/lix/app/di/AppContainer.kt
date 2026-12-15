package com.lix.app.di

import android.content.Context
import android.util.Log
import com.lix.app.audio.AndroidAudioCapture
import com.lix.app.audio.AndroidAudioPlayback
import com.lix.app.audio.AndroidClipPlayer
import com.lix.app.audio.AudioSessionCoordinator
import com.lix.app.audio.SwiftF0PitchExtractor
import com.lix.app.data.AssetEpisodeCatalog
import com.lix.app.data.SharedPrefsAppPreferences
import com.lix.app.data.SqliteSessionRepository
import com.lix.app.domain.port.AppPreferencesPort
import com.lix.app.domain.port.AudioCapturePort
import com.lix.app.domain.port.ClipPlaybackPort
import com.lix.app.domain.port.EpisodeCatalogPort
import com.lix.app.domain.port.PitchExtractorPort
import com.lix.app.domain.port.ReferenceTtsPort
import com.lix.app.domain.port.SessionRepository
import com.lix.app.pedagogy.PedagogicalDirector
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.service.VoiceCallForegroundService
import com.lix.app.session.ReplayFixCoordinator
import com.lix.app.session.VoiceSessionController
import com.lix.app.transport.gemini.GeminiLiveTransport
import com.lix.app.transport.gemini.GeminiPlacementEvaluator
import com.lix.app.transport.gemini.GeminiPostSessionAnalyzer
import com.lix.app.transport.gemini.GeminiReferenceTtsClient
import com.lix.app.transport.gemini.GeminiRestClient
import com.lix.app.transport.gemini.GeminiTurnAuditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Explicit manual dependency graph. No reflection or codegen magic.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppContainer(appContext: Context) {
    val preferences: AppPreferencesPort = SharedPrefsAppPreferences(appContext)
    val sessionRepository: SessionRepository = SqliteSessionRepository(appContext)
    val episodeCatalog: EpisodeCatalogPort = AssetEpisodeCatalog(appContext)

    val mandarinPhonetics: MandarinPhoneticsEngine = loadMandarinPhonetics(appContext)

    private val wsOkHttpClient = GeminiLiveTransport.defaultOkHttpClient()
    private val restOkHttpClient = GeminiRestClient.defaultOkHttpClient()
    private val geminiRestClient = GeminiRestClient(restOkHttpClient)
    private val audioLifecycleDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val audioRouting = AudioSessionCoordinator(appContext)
    val audioCapture: AudioCapturePort = AndroidAudioCapture()
    private val audioPlayback = AndroidAudioPlayback()
    private val transport = GeminiLiveTransport(wsOkHttpClient)
    private val callService = VoiceCallForegroundService.createPort(appContext)
    private val director = PedagogicalDirector(
        phonetics = mandarinPhonetics,
        onTelemetry = { message -> Log.i("LixDirector", message) },
    )
    private val turnAuditor = GeminiTurnAuditor(geminiRestClient)
    private val postSessionAnalyzer = GeminiPostSessionAnalyzer(geminiRestClient)
    private val placementEvaluator = GeminiPlacementEvaluator(geminiRestClient)

    val referenceTts: ReferenceTtsPort = GeminiReferenceTtsClient(
        cacheRootDir = File(appContext.cacheDir, "ref_tts"),
        okHttpClient = restOkHttpClient,
    )
    val pitchExtractor: PitchExtractorPort = SwiftF0PitchExtractor(appContext)
    val clipPlayer: ClipPlaybackPort = AndroidClipPlayer()

    val replayFixCoordinator = ReplayFixCoordinator(
        referenceTts = referenceTts,
        pitchExtractor = pitchExtractor,
        clipPlayback = clipPlayer,
        audioCapture = audioCapture,
        onNonFatalError = { operation, error ->
            Log.w(TAG, "ReplayFixCoordinator $operation failed: ${error.javaClass.simpleName}")
        },
        onTelemetry = { message ->
            Log.i("ReplayFix", message)
        },
        onRepairSucceeded = { language ->
            val todayIso = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
            sessionRepository.recordPracticeDay(
                dateIso = todayIso,
                language = language,
                coldRecalls = 0,
                repairedErrors = 1,
                spokenSeconds = 0,
            )
        },
        audioLifecycleDispatcher = audioLifecycleDispatcher,
    )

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
            Log.w(TAG, "VoiceSessionController $operation failed: ${error.javaClass.simpleName}")
        },
        audioLifecycleDispatcher = audioLifecycleDispatcher,
        onTelemetry = { message -> Log.i("LixCall", message) },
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
