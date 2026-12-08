package com.lix.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.ui.theme.LixColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryBottomSheet(
    language: TargetLanguage,
    bridgeLanguage: BridgeLanguage,
    skillItems: List<SkillItem>,
    memory: LearnerMemory?,
    latestScorecard: SessionScorecard?,
    sessions: List<SessionRecord>,
    onDismiss: () -> Unit,
) {
    val formatter = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    val activeSkills = remember(skillItems) {
        skillItems.filter { it.masteryStage != MasteryStage.NEW }
            .sortedByDescending { it.masteryStage.ordinal }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LixColors.Surface,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                Text(
                    text = "${language.displayName} memory & sessions",
                    style = MaterialTheme.typography.titleLarge,
                    color = LixColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            }

            latestScorecard?.let { card ->
                item {
                    val floorPct = (card.userFloorShare * 100f).toInt()
                    val ratioStr = String.format(Locale.US, "%.1f:1", card.retrievalToIntroRatio)
                    Surface(
                        color = LixColors.SurfaceElevated,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Last call",
                                style = MaterialTheme.typography.labelMedium,
                                color = LixColors.Jade,
                            )
                            Text(
                                text = "${card.newItemsCount}/${card.maxNewItemsBudget} new · $ratioStr recall ratio · $floorPct% talk share · ${card.coldRecallsPassed} cold recalls",
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = LixColors.TextSecondary,
                            )
                        }
                    }
                }
            }

            if (activeSkills.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Phrases in memory (${activeSkills.size} of ${skillItems.size})",
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                            color = LixColors.TextPrimary,
                        )
                        Surface(
                            color = LixColors.SurfaceElevated,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                activeSkills.forEachIndexed { idx, skill ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 11.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${skill.sandhiPhonetic}  ${skill.targetScript}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = LixColors.TextPrimary,
                                            )
                                            Text(
                                                text = skill.glossFor(bridgeLanguage),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = LixColors.TextSecondary,
                                            )
                                        }
                                        Text(
                                            text = skill.masteryStage.displayLabel,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = when (skill.masteryStage) {
                                                MasteryStage.GRADUATED -> LixColors.Jade
                                                MasteryStage.CONSOLIDATING -> LixColors.Amber
                                                else -> LixColors.TextSecondary
                                            },
                                        )
                                    }
                                    if (idx < activeSkills.lastIndex) {
                                        HorizontalDivider(
                                            color = LixColors.Border.copy(alpha = 0.5f),
                                            modifier = Modifier.padding(horizontal = 14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (memory != null && (memory.strugglePoints.isNotEmpty() || memory.nextTopic.isNotBlank())) {
                item {
                    Surface(
                        color = LixColors.AmberContainer.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (memory.strugglePoints.isNotEmpty()) {
                                Text(
                                    text = "Focus next",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = LixColors.Amber,
                                )
                                memory.strugglePoints.forEach { point ->
                                    Text(
                                        text = "- $point",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = LixColors.TextPrimary,
                                    )
                                }
                            }
                            if (memory.nextTopic.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Suggested next scene: ${memory.nextTopic}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = LixColors.TextSecondary,
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Recent calls (${sessions.size})",
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    color = LixColors.TextPrimary,
                )
            }

            if (sessions.isEmpty()) {
                item {
                    Text(
                        text = "No calls yet. Start an episode on the Home screen to log your first session.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LixColors.TextSecondary,
                    )
                }
            } else {
                items(sessions, key = { it.id }) { session ->
                    Surface(
                        color = LixColors.SurfaceElevated,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = formatter.format(Date(session.startedAtMs)),
                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                    color = LixColors.Jade,
                                )
                                Text(
                                    text = "${session.entries.size} turns",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                    color = LixColors.TextSecondary,
                                )
                            }
                            Text(
                                text = session.annotatedSummary
                                    .ifBlank { session.summary }
                                    .ifBlank { "No transcript recorded." },
                                style = MaterialTheme.typography.bodyMedium,
                                color = LixColors.TextPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}
