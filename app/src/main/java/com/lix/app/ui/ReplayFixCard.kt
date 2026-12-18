package com.lix.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.ReplayFixItem
import com.lix.app.domain.model.ToneComparisonResult
import com.lix.app.domain.model.ToneOutcome
import com.lix.app.ui.theme.LixColors

private val StopButtonContainer = Color(0xFF991B1B)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReplayFixCard(
    item: ReplayFixItem,
    onPlayUser: () -> Unit,
    onPlayNative: (slow: Boolean) -> Unit,
    onToggleRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var movedOn by rememberSaveable(item.itemId) { mutableStateOf(false) }
    val recording = item.isRecordingRetry
    val nativeReady = !item.isLoadingNative && item.nativeError.isBlank() && item.nativeWavBytes?.isNotEmpty() == true
    val userReady = item.userPcm16k.isNotEmpty()

    Surface(
        color = LixColors.Surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(
            1.dp,
            if (item.isRecordingRetry) LixColors.Vermilion.copy(alpha = 0.7f) else LixColors.Border,
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val phraseTitle = if (item.sandhiPhonetic.isBlank() ||
                        item.sandhiPhonetic.equals(item.targetScript, ignoreCase = true)
                    ) {
                        item.targetScript
                    } else {
                        "${item.sandhiPhonetic}  ${item.targetScript}"
                    }
                    Text(
                        text = phraseTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = LixColors.TextPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = item.gloss,
                        style = MaterialTheme.typography.bodySmall,
                        color = LixColors.TextSecondary,
                    )
                }
                if (!movedOn) {
                    Text(
                        text = when {
                            recording -> "Recording"
                            item.hasRetried -> "Latest retry"
                            !item.contourComparable -> "Listen only"
                            else -> "Call recording"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (recording) MaterialTheme.colorScheme.onErrorContainer else LixColors.TextSecondary,
                        modifier = Modifier.padding(start = 8.dp, top = 4.dp),
                    )
                }
            }

            if (movedOn) {
                ReplayActionChip(
                    label = "Review again",
                    tint = LixColors.TextPrimary,
                    containerColor = LixColors.SurfaceElevated,
                    enabled = true,
                    accessibilityLabel = "Review again: ${item.targetScript}",
                    onClick = { movedOn = false },
                )
                return@Column
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReplayActionChip(
                        label = "Play yours",
                        icon = Icons.Rounded.GraphicEq,
                        tint = LixColors.TextPrimary,
                        containerColor = LixColors.SurfaceElevated,
                        enabled = userReady && !recording,
                        accessibilityLabel = "Play yours: ${item.targetScript}",
                        onClick = onPlayUser,
                        modifier = Modifier.weight(1f),
                    )
                    ReplayActionChip(
                        label = "Play native",
                        icon = Icons.AutoMirrored.Rounded.VolumeUp,
                        tint = LixColors.Jade,
                        containerColor = LixColors.JadeContainer,
                        enabled = nativeReady && !recording,
                        accessibilityLabel = "Play native reference for ${item.targetScript}",
                        onClick = { onPlayNative(false) },
                        modifier = Modifier.weight(1f),
                    )
                    ReplayActionChip(
                        label = "Play at 0.75x",
                        tint = LixColors.Jade,
                        containerColor = LixColors.SurfaceElevated,
                        enabled = nativeReady && !recording,
                        accessibilityLabel = "Play at 0.75x: native reference for ${item.targetScript}",
                        onClick = { onPlayNative(true) },
                    )
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReplayActionChip(
                        label = if (recording) "Stop recording" else "Record retry",
                        icon = if (recording) Icons.Rounded.Stop else Icons.Rounded.Mic,
                        tint = if (recording) Color.White else LixColors.Amber,
                        containerColor = if (recording) StopButtonContainer else LixColors.AmberContainer,
                        enabled = true,
                        accessibilityLabel = if (recording) {
                            "Stop recording ${item.targetScript}"
                        } else {
                            "Record retry for ${item.targetScript}"
                        },
                        onClick = onToggleRetry,
                        modifier = Modifier.weight(1f),
                    )
                    ReplayActionChip(
                        label = "Move on",
                        tint = LixColors.TextPrimary,
                        containerColor = LixColors.SurfaceElevated,
                        enabled = !recording,
                        accessibilityLabel = "Move on from ${item.targetScript}",
                        onClick = { movedOn = true },
                    )
                }
            }

            ReplayFeedback(item, nativeReady, userReady)
        }
    }
}

@Composable
private fun ReplayFeedback(item: ReplayFixItem, nativeReady: Boolean, userReady: Boolean) {
    // Capture can begin while the previous result is still in the card model.
    val canShowComparison = !item.isRecordingRetry && !item.isAnalyzingPitch &&
        item.contourComparable && nativeReady && userReady
    val comparison = item.comparison.takeIf { canShowComparison }
    val nativeStatus = when {
        item.isRecordingRetry || nativeReady -> null
        item.isLoadingNative -> "Loading native audio..."
        else -> item.nativeError.ifBlank { "Native audio is unavailable." }
    }
    val feedback = when {
        item.isRecordingRetry -> "Say just this phrase."
        item.isAnalyzingPitch -> nativeStatus ?: "Comparing pitch..."
        !item.contourComparable -> if (nativeReady) {
            "Part of the phrase is missing, so there's no pitch comparison. Listen for the full phrase."
        } else {
            "Part of the phrase is missing, so there's no pitch comparison. Try recording the full phrase."
        }
        !userReady -> "No recording to compare. Try recording the phrase again."
        nativeStatus != null -> nativeStatus
        else -> when (comparison?.outcome) {
            null -> "Not enough clear speech to compare pitch. Try recording just this phrase."
            ToneOutcome.SHAPE_MISMATCH -> "The pitch shapes differ. ${comparison.diagnosis}"
            ToneOutcome.SHAPE_ONLY -> "The pitch shapes are close. Pitch height is uncertain."
            ToneOutcome.HEIGHT_DIFFERENCE -> "The pitch shapes are close, but the heights differ. ${comparison.diagnosis}"
            ToneOutcome.AGREEMENT -> "Pitch shape and relative height are both close to the reference."
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = feedback,
            style = MaterialTheme.typography.bodyMedium,
            color = LixColors.TextPrimary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (nativeStatus != null && feedback != nativeStatus) {
            Text(
                text = nativeStatus,
                style = MaterialTheme.typography.bodySmall,
                color = LixColors.TextSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (comparison != null) {
            PitchContourOverlay(comparison, item.nativeVoiceName)
            if (item.orthographyNote.isNotBlank() &&
                (comparison.outcome == ToneOutcome.AGREEMENT || comparison.outcome == ToneOutcome.SHAPE_ONLY)
            ) {
                Text(
                    text = item.orthographyNote,
                    style = MaterialTheme.typography.labelMedium,
                    color = LixColors.Amber,
                )
            }
        }
    }
}

@Composable
private fun PitchContourOverlay(
    comparison: ToneComparisonResult,
    nativeVoiceName: String,
) {
    val hasRelativeHeight = comparison.registerShift != null
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            color = LixColors.Background.copy(alpha = 0.7f),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 104.dp)
                .clearAndSetSemantics {},
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasRelativeHeight) {
                    Column(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(end = 6.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("5", style = MaterialTheme.typography.labelSmall, color = LixColors.TextSecondary)
                        Text("3", style = MaterialTheme.typography.labelSmall, color = LixColors.TextSecondary)
                        Text("1", style = MaterialTheme.typography.labelSmall, color = LixColors.TextSecondary)
                    }
                }

                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 88.dp)
                        .fillMaxHeight(),
                ) {
                    val w = size.width
                    val h = size.height
                    val padY = 6.dp.toPx()
                    val usableH = (h - padY * 2f).coerceAtLeast(1f)

                    fun yForChao(chao: Float): Float {
                        val norm = ((chao - 1f) / 4f).coerceIn(0f, 1f)
                        return padY + (1f - norm) * usableH
                    }

                    // Subtle Chao 5 / 3 / 1 reference grid lines.
                    for (level in 5 downTo 1 step 2) {
                        val y = yForChao(level.toFloat())
                        drawLine(
                            color = LixColors.Border.copy(alpha = 0.55f),
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }

                    // Dashed native reference curve (density-independent dash intervals).
                    val nativePath = buildContourPath(comparison.nativeContour.points, w, ::yForChao)
                    drawPath(
                        path = nativePath,
                        color = LixColors.Jade.copy(alpha = 0.85f),
                        style = Stroke(
                            width = 2.2.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                            pathEffect = PathEffect.dashPathEffect(
                                floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                                0f,
                            ),
                        ),
                    )

                    // Solid learner curve.
                    val userPath = buildContourPath(comparison.userContour.points, w, ::yForChao)
                    drawPath(
                        path = userPath,
                        color = LixColors.TextPrimary,
                        style = Stroke(
                            width = 2.8.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                }
            }
        }

        val nativeLabel = if (nativeVoiceName.isBlank()) "Native" else "Native ($nativeVoiceName)"
        Text(
            text = if (!hasRelativeHeight) {
                "Your pitch: solid. $nativeLabel: dashed. The lines show shape only."
            } else {
                "Your pitch: solid. $nativeLabel: dashed."
            },
            style = MaterialTheme.typography.labelMedium,
            color = LixColors.TextSecondary,
        )
    }
}

private fun buildContourPath(
    points: List<Float>,
    width: Float,
    yForChao: (Float) -> Float,
): Path {
    val path = Path()
    if (points.isEmpty()) return path
    val lastIdx = (points.size - 1).coerceAtLeast(1).toFloat()
    points.forEachIndexed { idx, value ->
        val x = (idx / lastIdx) * width
        val y = yForChao(value)
        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    return path
}

@Composable
private fun ReplayActionChip(
    label: String,
    tint: Color,
    containerColor: Color,
    enabled: Boolean,
    accessibilityLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = if (enabled) containerColor else LixColors.SurfaceElevated.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics {
                role = Role.Button
                contentDescription = accessibilityLabel
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clearAndSetSemantics {},
        ) {
            val foreground = if (enabled) tint else LixColors.TextSecondary
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = foreground,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = foreground,
            )
        }
    }
}
