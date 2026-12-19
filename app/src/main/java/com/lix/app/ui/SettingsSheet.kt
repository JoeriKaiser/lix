package com.lix.app.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.lix.app.domain.model.BridgeLanguage
import com.lix.app.domain.model.VoiceSessionConfig
import com.lix.app.ui.theme.LixColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    currentApiKey: String,
    currentModelId: String,
    currentVoiceName: String,
    currentBridgeLanguage: BridgeLanguage,
    currentSilenceGateEnabled: Boolean,
    onSave: (String, String, String, BridgeLanguage, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var apiKeyText by rememberSaveable { mutableStateOf(currentApiKey) }
    var modelText by rememberSaveable { mutableStateOf(currentModelId) }
    var voiceText by rememberSaveable { mutableStateOf(currentVoiceName) }
    var bridgeCode by rememberSaveable { mutableStateOf(currentBridgeLanguage.code) }
    val bridgeLanguage = BridgeLanguage.fromCode(bridgeCode)
    var silenceGateEnabled by rememberSaveable { mutableStateOf(currentSilenceGateEnabled) }
    var revealKey by rememberSaveable { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun commitSettings() {
        onSave(apiKeyText, modelText, voiceText, bridgeLanguage, silenceGateEnabled)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LixColors.Surface,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = "Voice engine settings",
                    style = MaterialTheme.typography.titleMedium,
                    color = LixColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            }

            item {
                OutlinedTextField(
                    value = apiKeyText,
                    onValueChange = { apiKeyText = it },
                    label = { Text("Gemini API key") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Next,
                    ),
                    visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { revealKey = !revealKey }) {
                            Icon(
                                imageVector = if (revealKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (revealKey) "Hide API key" else "Show API key",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item {
                Text(
                    text = "Bridge language",
                    style = MaterialTheme.typography.labelMedium,
                    color = LixColors.TextSecondary,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BridgeLanguage.entries.forEach { lang ->
                        FilterChip(
                            selected = bridgeLanguage == lang,
                            onClick = { bridgeCode = lang.code },
                            label = { Text(lang.displayName) },
                        )
                    }
                }
            }

            item {
                Text(
                    text = "Tutor voice timbre",
                    style = MaterialTheme.typography.labelMedium,
                    color = LixColors.TextSecondary,
                )
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(VoiceSessionConfig.SUGGESTED_VOICES) { preset ->
                        FilterChip(
                            selected = voiceText == preset,
                            onClick = { voiceText = preset },
                            label = { Text(preset) },
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = silenceGateEnabled,
                            role = Role.Switch,
                            onValueChange = { silenceGateEnabled = it },
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Adaptive silence gate",
                            style = MaterialTheme.typography.bodyMedium,
                            color = LixColors.TextPrimary,
                        )
                        Text(
                            text = "Stops streaming idle silence frames and sends audioStreamEnd.",
                            style = MaterialTheme.typography.labelMedium,
                            color = LixColors.TextSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = silenceGateEnabled,
                        onCheckedChange = null,
                    )
                }
            }

            item {
                Text(
                    text = "Live model ID",
                    style = MaterialTheme.typography.labelMedium,
                    color = LixColors.TextSecondary,
                )
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(VoiceSessionConfig.SUGGESTED_MODELS) { preset ->
                        FilterChip(
                            selected = modelText == preset,
                            onClick = { modelText = preset },
                            label = { Text(preset, maxLines = 1) },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = modelText,
                    onValueChange = { modelText = it },
                    label = { Text("Custom model ID") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { commitSettings() },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item {
                val saveInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = ::commitSettings,
                    interactionSource = saveInteraction,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .pressScale(saveInteraction),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LixColors.Jade,
                        contentColor = Color(0xFF052117),
                    ),
                ) {
                    Text("Save settings", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
