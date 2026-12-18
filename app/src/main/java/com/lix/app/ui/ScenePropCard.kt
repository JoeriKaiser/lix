package com.lix.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.RestaurantMenu
import androidx.compose.material.icons.rounded.RoomService
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.LivePropState
import com.lix.app.domain.model.ScenePropItem
import com.lix.app.domain.model.ScenePropType
import com.lix.app.ui.theme.LixColors
import com.lix.app.ui.theme.LocalReducedMotion

/**
 * Collapsible live Scene Prop card shown during episode calls.
 * Auto-expands with an amber alert banner when a mid-scene twist mutates an item,
 * while staying verbally self-sufficient for hands-free calls.
 */
@Composable
fun ScenePropCard(
    propState: LivePropState,
    bridgeLanguage: BridgeLanguage,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    var expanded by remember(propState.prop.title) { mutableStateOf(true) }

    LaunchedEffect(propState.frictionTriggered) {
        if (propState.frictionTriggered) {
            expanded = true
        }
    }

    val propIcon = when (propState.prop.type) {
        ScenePropType.MENU_CARD -> Icons.Rounded.RestaurantMenu
        ScenePropType.RECEIPT_CARD -> Icons.AutoMirrored.Rounded.ReceiptLong
        ScenePropType.MAP_CARD -> Icons.Rounded.Map
        ScenePropType.CHECKIN_CARD -> Icons.Rounded.RoomService
    }

    Surface(
        color = LixColors.Surface,
        shape = RoundedCornerShape(16.dp),
        border = if (propState.frictionTriggered) {
            BorderStroke(1.dp, LixColors.Amber.copy(alpha = 0.65f))
        } else {
            null
        },
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics {
                        stateDescription = if (expanded) "Expanded" else "Collapsed"
                    }
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Icon(
                    imageVector = propIcon,
                    contentDescription = null,
                    tint = if (propState.frictionTriggered) LixColors.Amber else LixColors.Jade,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = propState.prop.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = LixColors.TextPrimary,
                    )
                    if (propState.prop.subtitle.isNotBlank()) {
                        Text(
                            text = propState.prop.subtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = LixColors.TextSecondary,
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse scene card" else "Expand scene card",
                    tint = LixColors.TextSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }

            AnimatedVisibility(
                visible = propState.frictionTriggered && propState.frictionBanner.isNotBlank(),
                enter = LixMotion.panelEnter(reducedMotion),
                exit = LixMotion.panelExit(reducedMotion),
            ) {
                Surface(
                    color = LixColors.AmberContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = "Scene update",
                            tint = LixColors.Amber,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = propState.frictionBanner,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = LixColors.Amber,
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = LixMotion.panelEnter(reducedMotion),
                exit = LixMotion.panelExit(reducedMotion),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HorizontalDivider(color = LixColors.Border.copy(alpha = 0.5f))
                    propState.prop.items.forEach { item ->
                        PropItemRow(
                            item = item,
                            bridgeLanguage = bridgeLanguage,
                            isAlert = propState.frictionTriggered &&
                                (item.id == propState.mutatedItemId || !item.available),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PropItemRow(
    item: ScenePropItem,
    bridgeLanguage: BridgeLanguage,
    isAlert: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) {
                    if (!item.available) {
                        stateDescription = "Unavailable"
                    }
                },
        ) {
            Text(
                text = item.glossFor(bridgeLanguage),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (item.available) LixColors.TextPrimary else LixColors.TextSecondary,
                textDecoration = if (item.available) TextDecoration.None else TextDecoration.LineThrough,
            )
            val secondaryLine = when {
                item.phonetic.isNotBlank() && !item.phonetic.equals(item.script, ignoreCase = true) ->
                    "${item.phonetic} · ${item.script}"
                item.script.isNotBlank() && !item.script.equals(item.glossFor(bridgeLanguage), ignoreCase = true) ->
                    item.script
                else -> ""
            }
            if (secondaryLine.isNotBlank()) {
                Text(
                    text = secondaryLine,
                    style = MaterialTheme.typography.labelMedium,
                    color = LixColors.TextSecondary,
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (item.detail.isNotBlank()) {
                Text(
                    text = item.detail,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = LixColors.TextSecondary,
                )
            }
            if (item.badge.isNotBlank()) {
                Surface(
                    color = if (isAlert || !item.available) LixColors.AmberContainer else LixColors.SurfaceElevated,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = item.badge,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = if (isAlert || !item.available) LixColors.Amber else LixColors.Jade,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}
