package com.jarvis.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.speech.farfield.AudioInputSourceOption
import com.jarvis.assistant.speech.farfield.VoiceRecognitionProfile

@Composable
fun VoiceRecognitionAdvancedPanel(
    state: FarFieldSettingsUiState,
    onSelectProfile: (VoiceRecognitionProfile) -> Unit,
    onSelectInputSource: (AudioInputSourceOption) -> Unit,
    onToggleAdaptiveVad: (Boolean) -> Unit,
    onToggleNoiseSuppressor: (Boolean) -> Unit,
    onToggleAutomaticGainControl: (Boolean) -> Unit,
    onSelectModelTier: (com.jarvis.assistant.speech.farfield.SpeechModelTier) -> Unit,
    onResetToStableDefault: () -> Unit,
    onOpenVoiceAccuracyLab: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.available) return

    val context = LocalContext.current
    val extended = JarvisThemeTokens.extended
    val cfg = state.settings

    HudPanel(
        accentBorder = cfg.profile != VoiceRecognitionProfile.STABLE,
        modifier = modifier.testTag("settings_farfield_voice_panel"),
    ) {
        HudSectionHeader(
            title = stringResource(R.string.companion_farfield_title),
            trailingLabel = cfg.profile.displayLabel.uppercase(),
        )
        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Recognition Profile",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VoiceRecognitionProfile.entries.forEach { profile ->
                FilterChip(
                    selected = cfg.profile == profile,
                    onClick = { onSelectProfile(profile) },
                    label = { Text(profile.displayLabel, maxLines = 1) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                    modifier = Modifier.testTag("settings_voice_profile_${profile.name.lowercase()}"),
                )
            }
        }
        Text(
            text = cfg.profile.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Audio Input Source (with automatic MIC fallback)",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AudioInputSourceOption.entries.forEach { option ->
                val supported = option.isSupportedOnDevice(context)
                FilterChip(
                    selected = cfg.inputSource == option,
                    onClick = { onSelectInputSource(option) },
                    label = {
                        Text(
                            text = if (supported) option.displayLabel else "${option.displayLabel} (Fallback)",
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier.testTag("settings_input_source_${option.name.lowercase()}"),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Adaptive Ambient VAD + Hangover", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Calibrates ambient noise floor & protects trailing words.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = cfg.adaptiveVadEnabled,
                onCheckedChange = onToggleAdaptiveVad,
                modifier = Modifier.testTag("settings_adaptive_vad_switch"),
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Android Noise Suppressor (NS)", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Skipped automatically if VOICE_COMMUNICATION already cancels noise.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = cfg.noiseSuppressorEnabled,
                onCheckedChange = onToggleNoiseSuppressor,
                modifier = Modifier.testTag("settings_noise_suppressor_switch"),
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Automatic Gain Control (AGC)", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Helps 1m–3m speech when hardware AGC is supported.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = cfg.automaticGainControlEnabled,
                onCheckedChange = onToggleAutomaticGainControl,
                modifier = Modifier.testTag("settings_agc_switch"),
            )
        }

        if (state.availableModels.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Offline Vosk Speech Models",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            state.availableModels.forEach { modelInfo ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                    border = BorderStroke(
                        1.dp,
                        if (modelInfo.isActive) extended.cyanStroke else extended.panelStroke,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .testTag("settings_speech_model_${modelInfo.tier.name.lowercase()}"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(modelInfo.displayName, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                modelInfo.statusNote,
                                style = MaterialTheme.typography.labelSmall,
                                color = extended.textMuted,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        if (modelInfo.isActive) {
                            StatusPill(label = "ACTIVE", accentColor = extended.statusComplete)
                        } else if (modelInfo.isAvailableLocally) {
                            OutlinedButton(
                                onClick = { onSelectModelTier(modelInfo.tier) },
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Text("Activate")
                            }
                        } else {
                            StatusPill(label = "NOT BUNDLED", accentColor = extended.statusOffline)
                        }
                    }
                }
            }
        }

        state.statusMessage?.let { msg ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = msg,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onResetToStableDefault,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.goldMuted),
                modifier = Modifier
                    .weight(1f)
                    .testTag("settings_farfield_reset_button"),
            ) {
                Text(
                    text = "Reset to Stable Default",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(
                onClick = onOpenVoiceAccuracyLab,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .weight(1f)
                    .testTag("settings_open_voice_lab_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Voice Lab",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
