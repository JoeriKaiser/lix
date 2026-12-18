package com.lix.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lix.app.domain.model.CallState
import com.lix.app.ui.CallScreen
import com.lix.app.ui.CallViewModel
import com.lix.app.ui.theme.LixTheme

class MainActivity : ComponentActivity() {
    private val viewModel: CallViewModel by viewModels {
        CallViewModel.factory((application as LixApplication).container)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            LixTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                var pendingLaunchAction by remember { mutableStateOf<(() -> Unit)?>(null) }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { grants ->
                    if (grants[Manifest.permission.RECORD_AUDIO] == true) {
                        val action = pendingLaunchAction
                        pendingLaunchAction = null
                        if (action != null) action() else viewModel.startCall()
                    } else {
                        pendingLaunchAction = null
                        viewModel.onAudioPermissionDenied()
                    }
                }

                fun launchWithAudioPermission(action: () -> Unit) {
                    val hasAudio = ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasAudio) {
                        action()
                    } else {
                        pendingLaunchAction = action
                        val requested = buildList {
                            add(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }.toTypedArray()
                        permissionLauncher.launch(requested)
                    }
                }

                val keepAwake = uiState.callState is CallState.Active ||
                    uiState.callState is CallState.Connecting

                DisposableEffect(keepAwake) {
                    if (keepAwake) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    onDispose {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                CallScreen(
                    state = uiState,
                    phonetics = viewModel.mandarinPhonetics,
                    onRequestStartCall = { launchWithAudioPermission(viewModel::startCall) },
                    onRequestStartEpisode = { episode ->
                        launchWithAudioPermission { viewModel.startEpisode(episode) }
                    },
                    onRequestStartFreePractice = { launchWithAudioPermission(viewModel::startFreePractice) },
                    onRequestStartPlacement = { launchWithAudioPermission(viewModel::startPlacementCall) },
                    onEndCall = viewModel::endCall,
                    onToggleMute = viewModel::toggleMute,
                    onToggleSpeakerphone = viewModel::toggleSpeakerphone,
                    onCycleScriptMode = viewModel::cycleScriptDisplayMode,
                    onSelectLanguage = viewModel::selectLanguage,
                    onSelectLevel = viewModel::selectLevel,
                    onQuickAction = viewModel::sendQuickAction,
                    onTranscriptPeeked = viewModel::onTranscriptPeeked,
                    onRequestWhisperHint = viewModel::requestWhisperHint,
                    onDismissDebrief = viewModel::dismissDebrief,
                    onPlayReplayUser = viewModel::playReplayUserClip,
                    onPlayReplayNative = viewModel::playReplayNativeClip,
                    onToggleReplayRetry = { itemId ->
                        launchWithAudioPermission { viewModel.toggleReplayRetry(itemId) }
                    },
                    onDismissPlacementResult = viewModel::dismissPlacementResult,
                    onSaveSettings = viewModel::saveSettings,
                    onDismissError = viewModel::dismissError,
                    onPlayMemoryPhrase = viewModel::playMemoryPhrase,
                    onStopMemoryPhrase = viewModel::stopMemoryPhrasePlayback,
                )
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            viewModel.endCall()
        }
        super.onDestroy()
    }
}
