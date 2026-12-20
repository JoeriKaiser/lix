package com.lix.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.DirectorHudSnapshot
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.ProficiencyLevel
import com.lix.app.domain.model.QuickAction
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TaperingStage
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.model.TurnPhase
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.ui.theme.LixColors
import com.lix.app.ui.theme.LocalReducedMotion

@Composable
fun CallScreen(
    state: CallUiState,
    phonetics: MandarinPhoneticsEngine,
    onRequestStartCall: () -> Unit,
    onRequestStartEpisode: (EpisodeDefinition) -> Unit,
    onRequestStartFreePractice: () -> Unit,
    onRequestStartPlacement: () -> Unit,
    onEndCall: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onCycleScriptMode: () -> Unit,
    onSelectLanguage: (TargetLanguage) -> Unit,
    onSelectLevel: (ProficiencyLevel) -> Unit,
    onQuickAction: (QuickAction) -> Unit,
    onTranscriptPeeked: () -> Unit,
    onRequestWhisperHint: () -> Unit,
    onDismissDebrief: () -> Unit,
    onPlayReplayUser: (String) -> Unit,
    onPlayReplayNative: (String, Boolean) -> Unit,
    onToggleReplayRetry: (String) -> Unit,
    onDismissPlacementResult: () -> Unit,
    onSaveSettings: (apiKey: String, modelId: String, voiceName: String, bridge: BridgeLanguage, silenceGate: Boolean) -> Unit,
    onDismissError: () -> Unit,
    onPlayMemoryPhrase: (SkillItem) -> Unit = {},
    onStopMemoryPhrase: () -> Unit = {},
) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showLanguagePicker by rememberSaveable { mutableStateOf(false) }

    val isCallInProgress = state.callState is CallState.Active || state.callState is CallState.Connecting

    BackHandler(enabled = !isCallInProgress && (state.placementResult != null || state.debriefSummary != null)) {
        if (state.placementResult != null) {
            onDismissPlacementResult()
        } else {
            onDismissDebrief()
        }
    }

    fun guardedLaunch(action: () -> Unit) {
        if (!state.hasApiKey) {
            showSettings = true
        } else {
            action()
        }
    }

    Scaffold(
        containerColor = LixColors.Background,
        topBar = {
            TopHeaderBar(
                state = state,
                isCallInProgress = isCallInProgress,
                onOpenLanguagePicker = { showLanguagePicker = true },
                onCycleScriptMode = onCycleScriptMode,
                onOpenHistory = { showHistory = true },
                onOpenSettings = { showSettings = true },
            )
        },
        bottomBar = {
            if (isCallInProgress) {
                BottomCallDock(
                    state = state,
                    onStartCall = { guardedLaunch(onRequestStartCall) },
                    onEndCall = onEndCall,
                    onToggleMute = onToggleMute,
                    onToggleSpeakerphone = onToggleSpeakerphone,
                    onQuickAction = onQuickAction,
                    onRequestWhisperHint = onRequestWhisperHint,
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
        ) {
            if (state.callState is CallState.Error) {
                ErrorBanner(
                    message = state.callState.message,
                    onDismiss = onDismissError,
                    onOpenSettings = { showSettings = true },
                )
                Spacer(modifier = Modifier.height(10.dp))
            }

            when {
                isCallInProgress -> {
                    CallStatusStrip(
                        callState = state.callState,
                        hud = state.directorHud,
                    )
                    state.directorHud.activeProp?.let { propState ->
                        Spacer(modifier = Modifier.height(10.dp))
                        ScenePropCard(
                            propState = propState,
                            bridgeLanguage = state.selectedBridgeLanguage,
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    if (state.transcript.isEmpty()) {
                        IdleOrConnectingStage(
                            state = state,
                            onOpenSettings = { showSettings = true },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                    } else {
                        val maskLiveTutor = !state.directorHud.isPlacementSession &&
                            state.directorHud.taperingStage.stageIndex <= TaperingStage.STAGE_1_SURVIVAL.stageIndex
                        TranscriptList(
                            entries = state.transcript,
                            language = state.selectedLanguage,
                            displayMode = state.scriptDisplayMode,
                            maskTutorText = maskLiveTutor,
                            phonetics = phonetics,
                            onPeek = onTranscriptPeeked,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                    }
                }

                state.placementResult != null -> {
                    PlacementResultScreen(
                        result = state.placementResult,
                        onContinue = onDismissPlacementResult,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }

                state.debriefSummary != null -> {
                    val debrief = state.debriefSummary
                    DebriefScreen(
                        debrief = debrief,
                        onDone = onDismissDebrief,
                        onPracticeAgain = {
                            val ep = debrief.episodeId?.let { id -> state.episodes.firstOrNull { it.id == id } }
                            onDismissDebrief()
                            if (ep != null) {
                                guardedLaunch { onRequestStartEpisode(ep) }
                            } else {
                                guardedLaunch(onRequestStartFreePractice)
                            }
                        },
                        onPlayReplayUser = onPlayReplayUser,
                        onPlayReplayNative = onPlayReplayNative,
                        onToggleReplayRetry = onToggleReplayRetry,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }

                else -> {
                    HomeScreen(
                        state = state,
                        onStartEpisode = { episode -> guardedLaunch { onRequestStartEpisode(episode) } },
                        onStartFreePractice = { guardedLaunch(onRequestStartFreePractice) },
                        onStartPlacement = { guardedLaunch(onRequestStartPlacement) },
                        onOpenHistory = { showHistory = true },
                        onOpenSettings = { showSettings = true },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }

    if (showLanguagePicker) {
        LanguageAndLevelSheet(
            selectedLanguage = state.selectedLanguage,
            selectedLevel = state.selectedLevel,
            onSelectLanguage = onSelectLanguage,
            onSelectLevel = onSelectLevel,
            onDismiss = { showLanguagePicker = false },
        )
    }

    if (showSettings) {
        SettingsBottomSheet(
            currentApiKey = state.apiKey,
            currentModelId = state.modelId,
            currentVoiceName = state.voiceName,
            currentBridgeLanguage = state.selectedBridgeLanguage,
            currentSilenceGateEnabled = state.isSilenceGateEnabled,
            onSave = { key, model, voice, bridge, gate ->
                onSaveSettings(key, model, voice, bridge, gate)
                showSettings = false
            },
            onDismiss = { showSettings = false },
        )
    }

    if (showHistory) {
        HistoryBottomSheet(
            language = state.selectedLanguage,
            bridgeLanguage = state.selectedBridgeLanguage,
            skillItems = state.skillItems,
            memory = state.learnerMemory,
            latestScorecard = state.latestScorecard,
            sessions = state.recentSessions,
            onDismiss = {
                onStopMemoryPhrase()
                showHistory = false
            },
            phonetics = phonetics,
            displayMode = state.scriptDisplayMode,
            canPlayAudio = state.hasApiKey,
            loadingPhraseId = state.loadingPhraseId,
            phrasePlaybackError = state.phrasePlaybackError,
            onPlayPhrase = onPlayMemoryPhrase,
        )
    }
}

@Composable
private fun TopHeaderBar(
    state: CallUiState,
    isCallInProgress: Boolean,
    onOpenLanguagePicker: () -> Unit,
    onCycleScriptMode: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (isCallInProgress) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = state.directorHud.themeTitle.ifBlank { state.selectedLanguage.displayName },
                    style = MaterialTheme.typography.titleMedium,
                    color = LixColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        state.directorHud.isPlacementSession -> "4 short spoken questions"
                        state.directorHud.isFluencySession -> "${state.selectedLanguage.displayName} · Fluency review"
                        else -> "${state.selectedLanguage.displayName} · ${state.selectedLevel.label}"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = LixColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (state.selectedLanguage == TargetLanguage.MANDARIN) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    onClick = onCycleScriptMode,
                    color = LixColors.SurfaceElevated,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = "Script display mode: ${state.scriptDisplayMode.label}. Tap to switch."
                        },
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = state.scriptDisplayMode.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = LixColors.Amber,
                        )
                    }
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "Lix",
                    style = MaterialTheme.typography.headlineMedium,
                    color = LixColors.TextPrimary,
                )
                Spacer(modifier = Modifier.width(12.dp))
                Surface(
                    color = LixColors.Surface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, LixColors.Border),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClick = onOpenLanguagePicker),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    ) {
                        Text(
                            text = "${state.selectedLanguage.displayName} · ${state.selectedLevel.label}",
                            style = MaterialTheme.typography.labelMedium,
                            color = LixColors.Jade,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Rounded.ExpandMore,
                            contentDescription = "Choose language and level",
                            tint = LixColors.Jade,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenHistory) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = "Open history and phrase memory",
                        tint = LixColors.TextSecondary,
                    )
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Open settings",
                        tint = LixColors.TextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun CallStatusStrip(
    callState: CallState,
    hud: DirectorHudSnapshot,
) {
    val (statusLabel, dotColor) = when (callState) {
        CallState.Connecting -> "Connecting..." to LixColors.Amber
        is CallState.Active -> when (callState.phase) {
            TurnPhase.LISTENING -> "Listening" to LixColors.Jade
            TurnPhase.USER_SPEAKING -> "You're speaking" to LixColors.Jade
            TurnPhase.RESPONDING -> "Tutor speaking" to LixColors.Amber
            TurnPhase.RECONNECTING -> "Reconnecting..." to LixColors.Vermilion
            TurnPhase.MUTED -> "Microphone muted" to LixColors.TextSecondary
            TurnPhase.IDLE -> "Ready" to LixColors.Jade
        }
        else -> "Idle" to LixColors.TextSecondary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelMedium,
                color = LixColors.TextSecondary,
            )
        }

        if (!hud.isPlacementSession && !hud.isFluencySession && hud.newItemBudget > 0) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.semantics {
                    contentDescription = "${hud.introducedNewCount} of ${hud.newItemBudget} episode phrases introduced"
                },
            ) {
                for (idx in 0 until hud.newItemBudget) {
                    val lit = idx < hud.introducedNewCount
                    Box(
                        modifier = Modifier
                            .size(width = if (lit) 16.dp else 7.dp, height = 7.dp)
                            .clip(CircleShape)
                            .background(if (lit) LixColors.Jade else LixColors.SurfaceElevated),
                    )
                }
            }
        } else if (hud.isFluencySession) {
            Text(
                text = "${hud.coldRecallsPassed} recalls",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = LixColors.Jade,
            )
        }
    }
}

@Composable
private fun ErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Surface(
        color = LixColors.VermilionContainer,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, LixColors.Vermilion.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive },
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFFECACA),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onOpenSettings) {
                    Text("Settings", color = Color.White)
                }
                TextButton(onClick = onDismiss) {
                    Text("Dismiss", color = Color(0xFFFECACA))
                }
            }
        }
    }
}

@Composable
private fun IdleOrConnectingStage(
    state: CallUiState,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    val pulseScale by animateFloatAsState(
        targetValue = if (reducedMotion) 1f else 1f + (state.metrics.inputLevel * 0.28f),
        animationSpec = tween(durationMillis = 90),
        label = "micPulse",
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(164.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(144.dp)
                    .scale(pulseScale)
                    .clip(CircleShape)
                    .background(LixColors.Jade.copy(alpha = 0.12f))
                    .border(1.5.dp, LixColors.Jade.copy(alpha = 0.45f), CircleShape),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(96.dp)
                    .clip(CircleShape)
                    .background(LixColors.SurfaceElevated)
                    .border(1.dp, LixColors.Border, CircleShape),
            ) {
                if (state.callState is CallState.Connecting) {
                    CircularProgressIndicator(
                        color = LixColors.Jade,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(32.dp),
                    )
                } else {
                    Text(
                        text = state.selectedLanguage.nativeLabel,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = LixColors.TextPrimary,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        val headline = when (state.callState) {
            CallState.Connecting -> "Opening live voice channel..."
            is CallState.Active -> "Listening. Speak whenever you are ready."
            else -> "Speak ${state.selectedLanguage.displayName} naturally"
        }
        Text(
            text = headline,
            style = MaterialTheme.typography.titleMedium,
            color = LixColors.TextPrimary,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(8.dp))

        val newPhraseCap = if (state.selectedLanguage == TargetLanguage.SPANISH) "4-6" else "3-4"
        val subtext = when {
            !state.hasApiKey -> "Add a Gemini API key in Settings to begin."
            state.directorHud.isPlacementSession -> "Answer 4 short spoken questions at your natural pace."
            state.directorHud.isFluencySession -> "Fluency review with phrases you already practiced."
            state.graduatedSkillCount > 0 -> "${state.graduatedSkillCount} mastered phrases (${state.activeSkillCount} active). Up to $newPhraseCap new phrases this call."
            state.activeSkillCount > 0 -> {
                val peekHint = if (state.selectedLanguage == TargetLanguage.MANDARIN) " Tap any tutor line to peek Pinyin." else " Tap any tutor line to peek the transcript."
                "${state.activeSkillCount} phrases in memory.$peekHint"
            }
            else -> "Up to $newPhraseCap new phrases this call. Coaching language: ${state.selectedBridgeLanguage.displayName}."
        }
        Text(
            text = subtext,
            style = MaterialTheme.typography.bodyMedium,
            color = LixColors.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp),
        )

        if (!state.hasApiKey) {
            Spacer(modifier = Modifier.height(14.dp))
            TextButton(onClick = onOpenSettings) {
                Text("Configure Gemini API key", color = LixColors.Jade)
            }
        }
    }
}

@Composable
private fun TranscriptList(
    entries: List<TranscriptEntry>,
    language: TargetLanguage,
    displayMode: ScriptDisplayMode,
    maskTutorText: Boolean,
    phonetics: MandarinPhoneticsEngine,
    onPeek: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val reducedMotion = LocalReducedMotion.current

    LaunchedEffect(entries.size, entries.lastOrNull()?.text, reducedMotion) {
        if (entries.isNotEmpty()) {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
            val nearBottom = lastVisible == null || lastVisible >= entries.lastIndex - 1
            if (nearBottom) {
                if (reducedMotion) {
                    listState.scrollToItem(entries.lastIndex)
                } else {
                    listState.animateScrollToItem(entries.lastIndex)
                }
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(entries, key = { it.id }) { entry ->
            TranscriptBubble(
                entry = entry,
                language = language,
                displayMode = displayMode,
                maskTutorText = maskTutorText,
                phonetics = phonetics,
                onPeek = onPeek,
            )
        }
    }
}

@Composable
private fun TranscriptBubble(
    entry: TranscriptEntry,
    language: TargetLanguage,
    displayMode: ScriptDisplayMode,
    maskTutorText: Boolean,
    phonetics: MandarinPhoneticsEngine,
    onPeek: () -> Unit,
) {
    when (entry.speaker) {
        Speaker.SYSTEM -> {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = entry.text,
                    style = MaterialTheme.typography.labelMedium,
                    color = LixColors.TextSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(LixColors.Surface)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        Speaker.USER -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    color = LixColors.UserBubble,
                    shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                    modifier = Modifier.widthIn(max = 290.dp),
                ) {
                    ProgressiveTranscriptContent(
                        entry = entry,
                        language = language,
                        displayMode = displayMode,
                        maskTutorText = false,
                        phonetics = phonetics,
                        onPeek = {},
                    )
                }
            }
        }

        Speaker.TUTOR -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
            ) {
                Surface(
                    color = LixColors.TutorBubble,
                    shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp),
                    border = BorderStroke(1.dp, LixColors.Border),
                    modifier = Modifier.widthIn(max = 310.dp),
                ) {
                    ProgressiveTranscriptContent(
                        entry = entry,
                        language = language,
                        displayMode = displayMode,
                        maskTutorText = maskTutorText,
                        phonetics = phonetics,
                        onPeek = onPeek,
                    )
                }
            }
        }
    }
}
