package com.lix.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.lix.app.domain.model.CallDebriefSummary
import com.lix.app.domain.model.PlacementResult
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillUpdateSummary
import com.lix.app.ui.theme.LixColors
import java.util.Locale

@Composable
fun DebriefScreen(
    debrief: CallDebriefSummary,
    onDone: () -> Unit,
    onPracticeAgain: () -> Unit,
    onPlayReplayUser: (itemId: String) -> Unit,
    onPlayReplayNative: (itemId: String, slow: Boolean) -> Unit,
    onToggleReplayRetry: (itemId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val doneInteraction = remember { MutableInteractionSource() }
    val replayInteraction = remember { MutableInteractionSource() }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "CALL SUMMARY",
                    style = MaterialTheme.typography.labelSmall,
                    color = LixColors.Jade,
                )
                Text(
                    text = debrief.episodeTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    color = LixColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                if (debrief.episodeId != null) {
                    debrief.episodeCompleted?.let { completed ->
                        Text(
                            text = if (completed) {
                                "Episode completed"
                            } else {
                                "Practice saved. Episode not completed in this call."
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = if (completed) LixColors.Jade else LixColors.TextSecondary,
                        )
                    }
                }
                val unit = if (debrief.durationSeconds == 1) "second" else "seconds"
                Text(
                    text = "Call duration: ${debrief.durationSeconds} $unit",
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = LixColors.TextSecondary,
                )
            }
        }

        item(key = "scorecard") {
            Surface(
                color = LixColors.Surface,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ScorecardSummary("Your practice", debrief.scorecard)
            }
        }

        if (debrief.replayFixItems.isNotEmpty()) {
            item(key = "replay_fix_header") {
                Text(
                    text = "30s Replay & Fix",
                    style = MaterialTheme.typography.titleMedium,
                    color = LixColors.TextPrimary,
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .semantics { heading() },
                )
            }
            items(debrief.replayFixItems, key = { "replay_${it.itemId}" }) { item ->
                ReplayFixCard(
                    item = item,
                    onPlayUser = { onPlayReplayUser(item.itemId) },
                    onPlayNative = { slow -> onPlayReplayNative(item.itemId, slow) },
                    onToggleRetry = { onToggleReplayRetry(item.itemId) },
                )
            }
        }

        item(key = "notes") {
            Surface(
                color = LixColors.Surface,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Session notes",
                        style = MaterialTheme.typography.labelMedium,
                        color = LixColors.Jade,
                    )
                    val notesText = when {
                        debrief.annotatedNotes.isNotBlank() -> debrief.annotatedNotes
                        debrief.notesPending -> "Summarizing what you practiced..."
                        else -> "Session notes are unavailable for this call."
                    }
                    Text(
                        text = notesText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (debrief.annotatedNotes.isNotBlank()) LixColors.TextPrimary else LixColors.TextSecondary,
                    )
                }
            }
        }

        if (debrief.skillUpdates.isNotEmpty()) {
            item(key = "skills_group") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Phrases updated (${debrief.skillUpdates.size})",
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        color = LixColors.TextPrimary,
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .semantics { heading() },
                    )
                    Surface(
                        color = LixColors.Surface,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            debrief.skillUpdates.forEachIndexed { idx, update ->
                                SkillUpdateRow(update)
                                if (idx < debrief.skillUpdates.lastIndex) {
                                    HorizontalDivider(
                                        color = LixColors.Border.copy(alpha = 0.45f),
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "actions") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onDone,
                    interactionSource = doneInteraction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LixColors.Jade,
                        contentColor = LixColors.Background,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .pressScale(doneInteraction),
                ) {
                    Text("Done", style = MaterialTheme.typography.labelLarge)
                }

                OutlinedButton(
                    onClick = onPracticeAgain,
                    interactionSource = replayInteraction,
                    border = BorderStroke(1.dp, LixColors.Border),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .pressScale(replayInteraction),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Replay,
                        contentDescription = null,
                        tint = LixColors.TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Practice again", color = LixColors.TextPrimary)
                }
            }
        }
    }
}

@Composable
fun PlacementResultScreen(
    result: PlacementResult,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val continueInteraction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            tint = LixColors.Jade,
            modifier = Modifier.size(44.dp),
        )
        Text(
            text = "Level set",
            style = MaterialTheme.typography.headlineSmall,
            color = LixColors.TextPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Surface(
            color = LixColors.JadeContainer,
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(
                text = "${result.language.displayName} · ${result.recommendedLevel.label}",
                style = MaterialTheme.typography.titleMedium,
                color = LixColors.Jade,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }
        Surface(
            color = LixColors.Surface,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = result.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LixColors.TextPrimary,
                )
                if (result.promotedSkillCount > 0) {
                    Text(
                        text = "${result.promotedSkillCount} starter phrases moved to Building so your first episode matches your pace.",
                        style = MaterialTheme.typography.bodySmall,
                        color = LixColors.TextSecondary,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = onContinue,
            interactionSource = continueInteraction,
            colors = ButtonDefaults.buttonColors(
                containerColor = LixColors.Jade,
                contentColor = LixColors.Background,
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .pressScale(continueInteraction),
        ) {
            Text("Continue to episodes", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun ScorecardSummary(title: String, card: SessionScorecard) {
    val legacy = card.scoringVersion < 2
    val ratio = card.retrievalToIntroRatio
    Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = LixColors.Jade,
            modifier = Modifier.semantics { heading() },
        )
        if (legacy) {
            Text(
                text = "Earlier scoring method. This call did not separate independent recall from practice with help.",
                style = MaterialTheme.typography.bodyMedium,
                color = LixColors.TextSecondary,
            )
            ScoreLine("Recorded recall turns: ${card.retrievalTurns}")
            ScoreLine("Recorded cold recalls (unverified): ${card.coldRecallsPassed}")
            ScoreLine("Recorded introductions: ${card.introTurns}")
        } else {
            val planned = card.plannedTargetCount
            val independent = card.independentTargetCount
            if (planned != null && independent != null) {
                ScoreLine("Planned phrases used on your own: $independent of $planned")
            } else {
                ScoreLine("Planned phrases: ${planned ?: "Unavailable"}")
                ScoreLine("Planned phrases used on your own: ${independent ?: "Unavailable"}")
            }
            ScoreLine("Independent recall turns: ${card.retrievalTurns}")
            ScoreLine("Turns with help: ${card.assistedTurns ?: "Unavailable"}")
            ScoreLine("Phrases reused on your own outside the plan: ${card.outsidePlanReuseCount ?: "Unavailable"}")
            ScoreLine("Verified cold recalls: ${card.coldRecallsPassed}")
            ScoreLine("Verified recalls across calls: ${card.crossSessionWins ?: "Unavailable"}")
            if (ratio == null) {
                ScoreLine("No confirmed introductions")
            } else {
                ScoreLine("New phrases introduced: ${card.introTurns}")
            }
        }
        if (ratio != null) {
            val label = if (legacy) "Recorded recall turns per introduction" else "Recall turns per introduction"
            ScoreLine(String.format(Locale.getDefault(), "%s: %.1f to 1", label, ratio))
        }
        val share = card.userFloorShare?.let { String.format(Locale.getDefault(), "%.0f%%", it * 100f) }
        ScoreLine("Your share of speaking time: ${share ?: "Unavailable"}")
    }
}

@Composable
private fun ScoreLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
        color = LixColors.TextPrimary,
    )
}

@Composable
private fun SkillUpdateRow(update: SkillUpdateSummary) {
    val nextDays = String.format(Locale.US, "%.1fd", update.stabilityDays)
    val stageLabel = update.newStage.displayLabel
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            val phraseTitle = if (update.sandhiPhonetic.isBlank() ||
                update.sandhiPhonetic.equals(update.targetScript, ignoreCase = true)
            ) {
                update.targetScript
            } else {
                "${update.sandhiPhonetic}  ${update.targetScript}"
            }
            Text(
                text = phraseTitle,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = LixColors.TextPrimary,
            )
            Text(
                text = update.gloss,
                style = MaterialTheme.typography.bodySmall,
                color = LixColors.TextSecondary,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = stageLabel,
                style = MaterialTheme.typography.labelMedium,
                color = LixColors.Jade,
            )
            Text(
                text = "Review in $nextDays",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = LixColors.TextSecondary,
            )
        }
    }
}
