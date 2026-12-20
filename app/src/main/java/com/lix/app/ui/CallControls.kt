package com.lix.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.TipsAndUpdates
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.CallState
import com.lix.app.domain.model.InCallItemStage
import com.lix.app.domain.model.QuickAction
import com.lix.app.domain.model.TurnPhase
import com.lix.app.ui.theme.LixColors
import com.lix.app.ui.theme.LocalReducedMotion

@Composable
fun BottomCallDock(
    state: CallUiState,
    onStartCall: () -> Unit,
    onEndCall: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onQuickAction: (QuickAction) -> Unit,
    onRequestWhisperHint: () -> Unit,
) {
    val isActive = state.callState is CallState.Active
    val isConnecting = state.callState is CallState.Connecting
    val isReconnecting = (state.callState as? CallState.Active)?.phase == TurnPhase.RECONNECTING
    val inCall = isActive || isConnecting
    val showHintButton = isActive &&
        !state.directorHud.isPlacementSession &&
        state.directorHud.activeTargetPhrase.isNotBlank() &&
        state.directorHud.activeTargetStage != InCallItemStage.PENDING
    val showQuickActions = isActive && !state.directorHud.isPlacementSession
    val reducedMotion = LocalReducedMotion.current
    val endInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(LixColors.Surface)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(
            visible = isActive && state.whisperHint != null,
            enter = LixMotion.panelEnter(reducedMotion),
            exit = LixMotion.panelExit(reducedMotion),
        ) {
            state.whisperHint?.let { hint ->
                Column {
                    WhisperHintBanner(
                        hint = hint,
                        onAdvanceHint = onRequestWhisperHint,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
            }
        }

        if (isActive) {
            MicAmplitudeBar(level = state.metrics.inputLevel, muted = state.isMuted)
            if (showHintButton || showQuickActions) {
                Spacer(modifier = Modifier.height(10.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                ) {
                    if (showHintButton) {
                        item(key = "whisper_hint") {
                            val hintOpen = state.whisperHint != null
                            Surface(
                                onClick = onRequestWhisperHint,
                                color = if (hintOpen) LixColors.AmberContainer else LixColors.SurfaceElevated,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (hintOpen) LixColors.Amber.copy(alpha = 0.6f) else LixColors.Border,
                                ),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.TipsAndUpdates,
                                        contentDescription = null,
                                        tint = LixColors.Amber,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (hintOpen) "More hint" else "Hint",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (hintOpen) LixColors.Amber else LixColors.TextPrimary,
                                    )
                                }
                            }
                        }
                    }
                    if (showQuickActions) {
                        items(QuickAction.entries) { action ->
                            Surface(
                                onClick = { onQuickAction(action) },
                                enabled = !isReconnecting,
                                color = if (isReconnecting) LixColors.SurfaceElevated.copy(alpha = 0.45f) else LixColors.SurfaceElevated,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = action.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isReconnecting) LixColors.TextSecondary else LixColors.TextPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            RoundControlButton(
                onClick = onToggleMute,
                enabled = isActive,
                containerColor = if (state.isMuted) LixColors.AmberContainer else LixColors.SurfaceElevated,
                contentColor = if (state.isMuted) LixColors.Amber else LixColors.TextPrimary,
                contentDescription = if (state.isMuted) "Unmute microphone" else "Mute microphone",
            ) {
                Icon(
                    imageVector = if (state.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    contentDescription = null,
                )
            }

            Button(
                onClick = { if (inCall) onEndCall() else onStartCall() },
                interactionSource = endInteraction,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (inCall) LixColors.Vermilion else LixColors.Jade,
                    contentColor = if (inCall) Color.White else Color(0xFF052117),
                ),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .size(68.dp)
                    .pressScale(endInteraction),
            ) {
                Icon(
                    imageVector = if (inCall) Icons.Rounded.CallEnd else Icons.Rounded.Call,
                    contentDescription = if (inCall) "End call" else "Start call",
                    modifier = Modifier.size(30.dp),
                )
            }

            RoundControlButton(
                onClick = onToggleSpeakerphone,
                enabled = true,
                containerColor = if (state.isSpeakerphone) LixColors.JadeContainer else LixColors.SurfaceElevated,
                contentColor = if (state.isSpeakerphone) LixColors.Jade else LixColors.TextPrimary,
                contentDescription = if (state.isSpeakerphone) "Switch to earpiece" else "Switch to speakerphone",
            ) {
                Icon(
                    imageVector = if (state.isSpeakerphone) Icons.AutoMirrored.Rounded.VolumeUp else Icons.Rounded.Hearing,
                    contentDescription = null,
                )
            }
        }
    }
}

@Composable
private fun MicAmplitudeBar(level: Float, muted: Boolean) {
    val reducedMotion = LocalReducedMotion.current
    val animatedLevel by animateFloatAsState(
        targetValue = if (muted) 0f else level.coerceIn(0f, 1f),
        animationSpec = if (reducedMotion) snap() else tween(durationMillis = 70),
        label = "amplitudeBar",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(LixColors.SurfaceElevated),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction = animatedLevel.coerceAtLeast(0.02f))
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (muted) LixColors.Border else LixColors.Jade),
        )
    }
}

@Composable
private fun RoundControlButton(
    onClick: () -> Unit,
    enabled: Boolean,
    containerColor: Color,
    contentColor: Color,
    contentDescription: String,
    icon: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = CircleShape,
        color = if (enabled) containerColor else LixColors.SurfaceElevated.copy(alpha = 0.4f),
        contentColor = if (enabled) contentColor else LixColors.TextSecondary.copy(alpha = 0.4f),
        modifier = Modifier
            .size(56.dp)
            .pressScale(interaction, enabled = enabled)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Box(contentAlignment = Alignment.Center) {
            icon()
        }
    }
}
