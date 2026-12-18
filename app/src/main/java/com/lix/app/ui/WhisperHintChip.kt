package com.lix.app.ui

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
import androidx.compose.material.icons.rounded.TipsAndUpdates
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.WhisperHint
import com.lix.app.ui.theme.LixColors

/**
 * Floating local Whisper Hint banner shown above the call dock only when requested.
 * Tap once for full phrase, tap again to hide. Zero audio interruption.
 */
@Composable
fun WhisperHintBanner(
    hint: WhisperHint,
    onAdvanceHint: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = LixColors.AmberContainer,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, LixColors.Amber.copy(alpha = 0.55f)),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .clickable(role = Role.Button, onClick = onAdvanceHint),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.TipsAndUpdates,
                    contentDescription = "Whisper hint",
                    tint = LixColors.Amber,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val cueLine = if (hint.step == 1) {
                        val showScript = hint.cueHanzi.isNotBlank() &&
                            !hint.cuePhonetic.startsWith(hint.cueHanzi, ignoreCase = true)
                        if (showScript) {
                            "Starts with ${hint.cuePhonetic} (${hint.cueHanzi})"
                        } else {
                            "Starts with ${hint.cuePhonetic}"
                        }
                    } else {
                        val sameScript = hint.cueHanzi.isBlank() ||
                            hint.cuePhonetic.equals(hint.cueHanzi, ignoreCase = true)
                        if (sameScript) {
                            "${hint.cuePhonetic} · ${hint.gloss}"
                        } else {
                            "${hint.cuePhonetic} · ${hint.cueHanzi} · ${hint.gloss}"
                        }
                    }
                    Text(
                        text = cueLine,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = LixColors.TextPrimary,
                    )
                    if (hint.orthographyNote.isNotBlank()) {
                        Text(
                            text = hint.orthographyNote,
                            style = MaterialTheme.typography.labelMedium,
                            color = LixColors.Amber,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = if (hint.step == 1) "More" else "Hide",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = LixColors.Amber,
            )
        }
    }
}
