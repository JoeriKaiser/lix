package com.lix.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.EpisodeDefinition
import com.lix.app.domain.model.PracticeDayRecord
import com.lix.app.domain.model.ScenePropType
import com.lix.app.ui.theme.LixColors
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
fun HomeScreen(
    state: CallUiState,
    onStartEpisode: (EpisodeDefinition) -> Unit,
    onStartFreePractice: () -> Unit,
    onStartPlacement: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val nextUpEpisode = state.nextUpEpisode
    val completedCount = state.completedEpisodeCount
    val listState = rememberLazyListState()
    var hadHero by remember(state.selectedLanguage) { mutableStateOf(nextUpEpisode != null) }
    var lastLanguageCode by rememberSaveable { mutableStateOf(state.selectedLanguage.code) }

    LaunchedEffect(state.selectedLanguage, nextUpEpisode != null) {
        val hasHero = nextUpEpisode != null
        if (hasHero && !hadHero) {
            listState.scrollToItem(0)
        }
        hadHero = hasHero
    }

    LaunchedEffect(state.selectedLanguage) {
        if (lastLanguageCode != state.selectedLanguage.code) {
            lastLanguageCode = state.selectedLanguage.code
            listState.scrollToItem(0)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        if (!state.hasApiKey) {
            item(key = "api_key_prompt") {
                Surface(
                    color = LixColors.AmberContainer,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, LixColors.Amber.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClick = onOpenSettings),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Text(
                            text = "Add your Gemini API key in Settings to start speaking.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = LixColors.Amber,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Open settings",
                            tint = LixColors.Amber,
                        )
                    }
                }
            }
        }

        // Primary hero action: one clear next step above the fold.
        if (nextUpEpisode != null) {
            item(key = "hero_next_up") {
                NextEpisodeHeroCard(
                    episode = nextUpEpisode,
                    completedTimes = state.episodeProgress[nextUpEpisode.id]?.completedCount ?: 0,
                    onStart = { onStartEpisode(nextUpEpisode) },
                )
            }
        }

        // Quiet progress summary + compact 28-day spark grid + secondary actions.
        item(key = "progress_and_modes") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CompactProgressCard(
                    practiceDays = state.practiceDays,
                    activeSkillCount = state.activeSkillCount,
                    totalSkillCount = state.skillItems.size,
                    dueReviewCount = state.dueReviewCount,
                    onClick = onOpenHistory,
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryActionButton(
                        title = "Free review",
                        subtitle = if (state.dueReviewCount > 0) "${state.dueReviewCount} due now" else "Adaptive call",
                        icon = Icons.Rounded.GraphicEq,
                        iconTint = LixColors.Jade,
                        onClick = onStartFreePractice,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    SecondaryActionButton(
                        title = "Check my level",
                        subtitle = "60s voice check",
                        icon = Icons.Rounded.AutoAwesome,
                        iconTint = LixColors.Amber,
                        onClick = onStartPlacement,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            }
        }

        // Unified grouped episodes list (space + subtle hairlines instead of 10 heavy boxes).
        if (state.episodes.isNotEmpty()) {
            item(key = "episodes_section") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "All episodes",
                            style = MaterialTheme.typography.titleMedium,
                            color = LixColors.TextPrimary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "$completedCount of ${state.episodes.size} completed",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = LixColors.TextSecondary,
                        )
                    }

                    Surface(
                        color = LixColors.Surface,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            state.episodes.forEachIndexed { index, episode ->
                                EpisodeListRow(
                                    episode = episode,
                                    completedCount = state.episodeProgress[episode.id]?.completedCount ?: 0,
                                    isNextUp = episode.id == nextUpEpisode?.id,
                                    onClick = { onStartEpisode(episode) },
                                )
                                if (index < state.episodes.lastIndex) {
                                    HorizontalDivider(
                                        color = LixColors.Border.copy(alpha = 0.45f),
                                        modifier = Modifier.padding(start = 58.dp, end = 16.dp),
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

@Composable
private fun NextEpisodeHeroCard(
    episode: EpisodeDefinition,
    completedTimes: Int,
    onStart: () -> Unit,
) {
    val startInteraction = remember { MutableInteractionSource() }
    val epNum = episode.orderIndex.toString().padStart(2, '0')
    val propLabel = propTypeLabel(episode.prop.type)

    // Outer radius 22dp with 18dp padding; inner primary CTA uses 14dp.
    Surface(
        color = LixColors.Surface,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, LixColors.Jade.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (completedTimes > 0) "Practice again · Episode $epNum" else "Up next · Episode $epNum",
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                color = LixColors.Jade,
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = episode.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = LixColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "${episode.targetItemIds.size} phrases · $propLabel",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = LixColors.TextSecondary,
                )
                Text(
                    text = episode.settingSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LixColors.TextSecondary,
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = onStart,
                interactionSource = startInteraction,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = LixColors.Jade,
                    contentColor = LixColors.Background,
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .pressScale(startInteraction),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (completedTimes > 0) "Practice episode" else "Start episode",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun CompactProgressCard(
    practiceDays: List<PracticeDayRecord>,
    activeSkillCount: Int,
    totalSkillCount: Int,
    dueReviewCount: Int,
    onClick: () -> Unit,
) {
    val daysByDate = remember(practiceDays) { practiceDays.associateBy { it.dateIso } }
    val today = LocalDate.now()
    val last28Dates = remember(today) {
        (27 downTo 0).map { offset ->
            today.minusDays(offset.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
        }
    }
    val activeDays = remember(last28Dates, daysByDate) {
        last28Dates.count { daysByDate.containsKey(it) }
    }
    val interaction = remember { MutableInteractionSource() }

    Surface(
        color = LixColors.Surface,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .clearAndSetSemantics {
                contentDescription = "Memory and history: $activeSkillCount of $totalSkillCount phrases active, $activeDays active days in the last 28 days, $dueReviewCount due for review"
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "$activeSkillCount of $totalSkillCount phrases active",
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    color = LixColors.TextPrimary,
                )
                val dayWord = if (activeDays == 1) "day" else "days"
                Text(
                    text = "$activeDays active $dayWord · $dueReviewCount due for review",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = if (dueReviewCount > 0) LixColors.Jade else LixColors.TextSecondary,
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Whisper-quiet 4x7 mini rhythm spark-grid
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                for (row in 0 until 4) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        for (col in 0 until 7) {
                            val rec = daysByDate[last28Dates[row * 7 + col]]
                            val dotColor = when {
                                rec == null -> LixColors.SurfaceElevated
                                rec.coldRecalls >= 4 || rec.spokenSeconds >= 180 -> LixColors.Jade
                                rec.coldRecalls >= 1 || rec.spokenSeconds >= 60 -> LixColors.Jade.copy(alpha = 0.65f)
                                else -> LixColors.Jade.copy(alpha = 0.35f)
                            }
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(RoundedCornerShape(2.5.dp))
                                    .background(dotColor),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = LixColors.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SecondaryActionButton(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        color = LixColors.Surface,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .heightIn(min = 58.dp)
            .pressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = LixColors.TextPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = LixColors.TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun EpisodeListRow(
    episode: EpisodeDefinition,
    completedCount: Int,
    isNextUp: Boolean,
    onClick: () -> Unit,
) {
    val epNum = episode.orderIndex.toString().padStart(2, '0')
    val subtitle = "With ${episode.npcName} · ${propTypeLabel(episode.prop.type)}"

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .clickable(role = Role.Button, onClickLabel = "Start episode", onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(
                    when {
                        completedCount > 0 -> LixColors.JadeContainer
                        isNextUp -> LixColors.JadeContainer
                        else -> LixColors.SurfaceElevated
                    },
                ),
        ) {
            if (completedCount > 0) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = LixColors.Jade,
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Text(
                    text = epNum,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                    color = if (isNextUp) LixColors.Jade else LixColors.TextSecondary,
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = episode.title,
                style = MaterialTheme.typography.titleSmall,
                color = LixColors.TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = LixColors.TextSecondary,
            )
            if (completedCount > 0 || isNextUp) {
                Text(
                    text = if (completedCount > 0) "Completions: $completedCount" else "Up next",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = LixColors.Jade,
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = LixColors.TextSecondary,
            modifier = Modifier.size(18.dp),
        )
    }
}

private fun propTypeLabel(propType: ScenePropType): String = when (propType) {
    ScenePropType.MENU_CARD -> "Menu card"
    ScenePropType.RECEIPT_CARD -> "Receipt"
    ScenePropType.MAP_CARD -> "Street map"
    ScenePropType.CHECKIN_CARD -> "Front desk"
}
