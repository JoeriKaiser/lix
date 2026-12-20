package com.lix.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.phonetics.MandarinPhoneticsEngine
import com.lix.app.ui.theme.LixColors
import com.lix.app.ui.theme.LocalReducedMotion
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
    phonetics: MandarinPhoneticsEngine? = null,
    displayMode: ScriptDisplayMode = ScriptDisplayMode.PINYIN_FIRST,
    canPlayAudio: Boolean = false,
    loadingPhraseId: String? = null,
    phrasePlaybackError: String? = null,
    onPlayPhrase: ((SkillItem) -> Unit)? = null,
) {
    val formatter = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    val reducedMotion = LocalReducedMotion.current
    val nowMs = remember(skillItems) { System.currentTimeMillis() }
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
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp),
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
                    Surface(
                        color = LixColors.SurfaceElevated,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ScorecardSummary("Latest scored call", card)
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
                            modifier = Modifier.semantics { heading() },
                        )
                        if (!phrasePlaybackError.isNullOrBlank()) {
                            Surface(
                                color = LixColors.VermilionContainer,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            ) {
                                Text(
                                    text = phrasePlaybackError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                        }
                        Surface(
                            color = LixColors.SurfaceElevated,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                activeSkills.forEachIndexed { idx, skill ->
                                    val isDue = skill.dueAtMs in 1L..nowMs
                                    val isLoadingAudio = loadingPhraseId == skill.id
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 11.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            val phraseTitle = if (skill.sandhiPhonetic.isBlank() ||
                                                skill.sandhiPhonetic.equals(skill.targetScript, ignoreCase = true)
                                            ) {
                                                skill.targetScript
                                            } else {
                                                "${skill.sandhiPhonetic}  ${skill.targetScript}"
                                            }
                                            Text(
                                                text = phraseTitle,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = LixColors.TextPrimary,
                                            )
                                            Text(
                                                text = skill.glossFor(bridgeLanguage),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = LixColors.TextSecondary,
                                            )
                                            if (skill.orthographyNote.isNotBlank()) {
                                                Text(
                                                    text = skill.orthographyNote,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = LixColors.Amber,
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    text = skill.masteryStage.displayLabel,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = when (skill.masteryStage) {
                                                        MasteryStage.GRADUATED -> LixColors.Jade
                                                        MasteryStage.CONSOLIDATING -> LixColors.Amber
                                                        else -> LixColors.TextSecondary
                                                    },
                                                )
                                                if (isDue) {
                                                    Text(
                                                        text = "Due",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = LixColors.Jade,
                                                    )
                                                }
                                            }
                                            if (onPlayPhrase != null) {
                                                IconButton(
                                                    onClick = { onPlayPhrase(skill) },
                                                    enabled = canPlayAudio && !isLoadingAudio,
                                                ) {
                                                    if (isLoadingAudio) {
                                                        CircularProgressIndicator(
                                                            color = LixColors.Jade,
                                                            strokeWidth = 2.dp,
                                                            modifier = Modifier
                                                                .size(18.dp)
                                                                .semantics {
                                                                    contentDescription = "Loading native pronunciation for ${skill.targetScript}"
                                                                },
                                                        )
                                                    } else {
                                                        Icon(
                                                            imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                                            contentDescription = "Hear native pronunciation for ${skill.targetScript}",
                                                            tint = if (canPlayAudio) LixColors.Jade else LixColors.TextSecondary.copy(alpha = 0.45f),
                                                            modifier = Modifier.size(20.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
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
                    modifier = Modifier.semantics { heading() },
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
                    PastSessionCard(
                        session = session,
                        dateLabel = formatter.format(Date(session.startedAtMs)),
                        language = language,
                        phonetics = phonetics,
                        displayMode = displayMode,
                        reducedMotion = reducedMotion,
                    )
                }
            }
        }
    }
}

@Composable
private fun PastSessionCard(
    session: SessionRecord,
    dateLabel: String,
    language: TargetLanguage,
    phonetics: MandarinPhoneticsEngine?,
    displayMode: ScriptDisplayMode,
    reducedMotion: Boolean,
) {
    var expanded by rememberSaveable(session.id) { mutableStateOf(false) }
    val spokenEntries = remember(session.entries) {
        session.entries.filter { it.speaker != Speaker.SYSTEM && it.text.isNotBlank() }
    }
    val durationLabel = remember(session.startedAtMs, session.endedAtMs) {
        formatSessionDuration(session.startedAtMs, session.endedAtMs)
    }
    val turnWord = if (spokenEntries.size == 1) "turn" else "turns"

    Surface(
        color = LixColors.SurfaceElevated,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics {
                        if (spokenEntries.isNotEmpty()) {
                            stateDescription = if (expanded) "Transcript expanded" else "Transcript collapsed"
                        }
                    }
                    .clickable(
                        enabled = spokenEntries.isNotEmpty(),
                        role = Role.Button,
                        onClickLabel = if (expanded) "Hide transcript" else "Show transcript",
                    ) { expanded = !expanded }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "$dateLabel · $durationLabel",
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = LixColors.Jade,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "${spokenEntries.size} $turnWord",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = LixColors.TextSecondary,
                        )
                        if (spokenEntries.isNotEmpty()) {
                            Icon(
                                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = LixColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                Text(
                    text = session.annotatedSummary
                        .ifBlank { session.summary }
                        .ifBlank { "No transcript recorded." },
                    style = MaterialTheme.typography.bodyMedium,
                    color = LixColors.TextPrimary,
                )
            }

            AnimatedVisibility(
                visible = expanded && spokenEntries.isNotEmpty(),
                enter = LixMotion.panelEnter(reducedMotion),
                exit = LixMotion.panelExit(reducedMotion),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HorizontalDivider(color = LixColors.Border.copy(alpha = 0.5f))
                    spokenEntries.forEach { entry ->
                        val isUser = entry.speaker == Speaker.USER
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (isUser) "You" else "Tutor",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isUser) LixColors.Jade else LixColors.Amber,
                            )
                            Surface(
                                color = if (isUser) LixColors.UserBubble else LixColors.TutorBubble,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (phonetics != null && language == TargetLanguage.MANDARIN) {
                                    ProgressiveTranscriptContent(
                                        entry = entry,
                                        language = language,
                                        displayMode = displayMode,
                                        maskTutorText = false,
                                        phonetics = phonetics,
                                        onPeek = {},
                                    )
                                } else {
                                    Text(
                                        text = entry.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = LixColors.TextPrimary,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatSessionDuration(startedAtMs: Long, endedAtMs: Long): String {
    val totalSeconds = ((endedAtMs - startedAtMs) / 1_000L).coerceAtLeast(0L)
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    return if (mins > 0) "${mins}m ${secs.toString().padStart(2, '0')}s" else "${secs}s"
}
