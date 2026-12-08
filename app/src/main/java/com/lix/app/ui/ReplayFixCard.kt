package com.lix.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.ReplayFixItem
import com.lix.app.domain.model.ToneComparisonResult
import com.lix.app.ui.theme.LixColors

private val RecordingOnContainer = Color(0xFFFECACA)
private val StopButtonContainer = Color(0xFF991B1B)

/**
 * Lean 30-second post-call Replay & Fix card comparing the learner's recorded 16 kHz turn against
 * a cached native reference WAV with a Chao 1-5 pitch contour overlay and one-tap repair retry.
 */
@Composable
fun ReplayFixCard(
    item: ReplayFixItem,
    onPlayUser: () -> Unit,
    onPlayNative: (slow: Boolean) -> Unit,
    onToggleRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isGood = item.comparison?.isGoodMatch == true
    val badgeColor = when {
        isGood -> LixColors.Jade
        item.isRecordingRetry -> RecordingOnContainer
        else -> LixColors.Amber
    }
    val badgeBg = when {
        isGood -> LixColors.JadeContainer
        item.isRecordingRetry -> LixColors.VermilionContainer
        else -> LixColors.AmberContainer
    }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "${item.sandhiPhonetic}  ${item.targetScript}",
                        style = MaterialTheme.typography.titleMedium,
                        color = LixColors.TextPrimary,
                    )
                    Text(
                        text = item.gloss,
                        style = MaterialTheme.typography.bodySmall,
                        color = LixColors.TextSecondary,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    color = badgeBg,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = if (item.isRecordingRetry) "Recording..." else item.reasonLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            when {
                item.isLoadingNative -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(vertical = 8.dp),
                    ) {
                        CircularProgressIndicator(
                            color = LixColors.Jade,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Loading native reference and pitch contour...",
                            style = MaterialTheme.typography.bodySmall,
                            color = LixColors.TextSecondary,
                        )
                    }
                }

                item.comparison != null -> {
                    PitchContourOverlay(
                        comparison = item.comparison,
                        nativeVoiceName = item.nativeVoiceName,
                    )
                }

                item.nativeError.isNotBlank() -> {
                    Text(
                        text = item.nativeError,
                        style = MaterialTheme.typography.bodySmall,
                        color = LixColors.TextSecondary,
                    )
                }

                item.nativeWavBytes != null -> {
                    Text(
                        text = "Audio ready. Tap Try once and speak clearly to plot your pitch curve.",
                        style = MaterialTheme.typography.bodySmall,
                        color = LixColors.TextSecondary,
                    )
                }
            }

            if (item.orthographyNote.isNotBlank()) {
                Text(
                    text = item.orthographyNote,
                    style = MaterialTheme.typography.labelMedium,
                    color = LixColors.Amber,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReplayActionChip(
                        label = "Yours",
                        icon = Icons.Rounded.GraphicEq,
                        tint = LixColors.TextPrimary,
                        containerColor = LixColors.SurfaceElevated,
                        enabled = !item.isRecordingRetry,
                        accessibilityLabel = "Play your recording of ${item.targetScript}",
                        onClick = onPlayUser,
                        modifier = Modifier.weight(1f),
                    )
                    ReplayActionChip(
                        label = "Native",
                        icon = Icons.AutoMirrored.Rounded.VolumeUp,
                        tint = LixColors.Jade,
                        containerColor = LixColors.JadeContainer,
                        enabled = item.nativeWavBytes != null && !item.isRecordingRetry,
                        accessibilityLabel = "Play native reference for ${item.targetScript}",
                        onClick = { onPlayNative(false) },
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        onClick = { onPlayNative(true) },
                        enabled = item.nativeWavBytes != null && !item.isRecordingRetry,
                        color = LixColors.SurfaceElevated,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .widthIn(min = 56.dp)
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = "Play native reference for ${item.targetScript} at 0.75x speed"
                            },
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = "0.75x",
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                color = if (item.nativeWavBytes != null && !item.isRecordingRetry) {
                                    LixColors.Jade
                                } else {
                                    LixColors.TextSecondary.copy(alpha = 0.45f)
                                },
                            )
                        }
                    }
                }

                ReplayActionChip(
                    label = if (item.isRecordingRetry) "Stop recording" else "Try once",
                    icon = if (item.isRecordingRetry) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    tint = if (item.isRecordingRetry) Color.White else LixColors.Amber,
                    containerColor = if (item.isRecordingRetry) StopButtonContainer else LixColors.AmberContainer,
                    enabled = true,
                    accessibilityLabel = if (item.isRecordingRetry) {
                        "Stop retry recording for ${item.targetScript}"
                    } else {
                        "Record one isolated retry of ${item.targetScript}"
                    },
                    onClick = onToggleRetry,
                    modifier = Modifier.fillMaxWidth(),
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
    val userColor = if (comparison.isGoodMatch) LixColors.Jade else LixColors.Amber

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            color = LixColors.Background.copy(alpha = 0.7f),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clearAndSetSemantics {
                    contentDescription = "Pitch contour comparison: ${comparison.diagnosis}"
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.padding(end = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("5", style = MaterialTheme.typography.labelSmall, color = LixColors.TextSecondary)
                    Spacer(modifier = Modifier.weight(1f))
                    Text("3", style = MaterialTheme.typography.labelSmall, color = LixColors.TextSecondary)
                    Spacer(modifier = Modifier.weight(1f))
                    Text("1", style = MaterialTheme.typography.labelSmall, color = LixColors.TextSecondary)
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val padY = 6.dp.toPx()
                    val usableH = (h - padY * 2f).coerceAtLeast(1f)

                    fun yForChao(chao: Float): Float {
                        val norm = ((chao - 1f) / 4f).coerceIn(0f, 1f)
                        return padY + (1f - norm) * usableH
                    }

                    // Subtle Chao 5 / 3 / 1 reference grid lines.
                    for (level in listOf(5f, 3f, 1f)) {
                        val y = yForChao(level)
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
                        color = userColor,
                        style = Stroke(
                            width = 2.8.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = comparison.diagnosis,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = if (comparison.isGoodMatch) LixColors.Jade else LixColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            if (nativeVoiceName.isNotBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Native ($nativeVoiceName) dashed",
                    style = MaterialTheme.typography.labelSmall,
                    color = LixColors.TextSecondary,
                )
            }
        }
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
    icon: ImageVector,
    tint: Color,
    containerColor: Color,
    enabled: Boolean,
    accessibilityLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = if (enabled) containerColor else LixColors.SurfaceElevated.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = accessibilityLabel },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) tint else LixColors.TextSecondary.copy(alpha = 0.45f),
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) tint else LixColors.TextSecondary.copy(alpha = 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
