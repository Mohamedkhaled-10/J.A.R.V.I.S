package com.jarvis.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.background.session.ConversationState
import com.jarvis.assistant.background.session.ConversationTimeoutOption
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.speech.response.GreetingAssetStatus
import com.jarvis.assistant.speech.response.VoiceConfiguration
import com.jarvis.assistant.speech.response.VoiceResponseSnapshot
import com.jarvis.assistant.speech.response.VoiceResponseState
import java.util.Locale

@Composable
fun VoiceResponseSettingsPanel(
    snapshot: VoiceResponseSnapshot,
    config: VoiceConfiguration,
    audioAvailable: Boolean,
    launchError: String?,
    onRefreshStatus: () -> Unit,
    onPlayGreeting: () -> Unit,
    onTestOfflineTts: () -> Unit,
    onTestCommandSuccess: () -> Unit,
    onTestErrorResponse: () -> Unit,
    onStopPlayback: () -> Unit,
    onToggleSpokenResponses: (Boolean) -> Unit,
    onSelectVoiceId: (String) -> Unit,
    onUpdateSpeechRate: (Float) -> Unit,
    onUpdatePitch: (Float) -> Unit,
    onUpdateMasterVolume: (Float) -> Unit,
    onToggleRespectSystemVolume: (Boolean) -> Unit,
    onToggleDuckOtherMedia: (Boolean) -> Unit,
    onToggleStopOnShutdown: (Boolean) -> Unit,
    onOpenInstallVoiceData: () -> Unit,
    backgroundSnapshot: BackgroundAssistantSnapshot = BackgroundAssistantSnapshot(),
    conversationTimeoutOption: ConversationTimeoutOption = ConversationTimeoutOption.SECONDS_60,
    backgroundAvailable: Boolean = audioAvailable,
    onSelectConversationTimeout: (ConversationTimeoutOption) -> Unit = {},
    onStandByClicked: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    val greeting = snapshot.greetingInfo
    val greetingReady = greeting.status == GreetingAssetStatus.READY
    val ttsReady = snapshot.state == VoiceResponseState.READY ||
        snapshot.state == VoiceResponseState.VOICE_RESPONSE_ACTIVE

    HudPanel(
        accentBorder = greetingReady || ttsReady,
        modifier = modifier.testTag("settings_voice_audio_panel"),
    ) {
        HudSectionHeader(
            title = stringResource(R.string.voice_audio_section_title),
            trailingLabel = if (snapshot.state.isPlaying) snapshot.activePlaybackLabel else "OFFLINE ONLY",
        )
        Spacer(modifier = Modifier.height(8.dp))

        // Section A: Original Greeting Audio
        Text(
            text = stringResource(R.string.voice_audio_greeting_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        StatusPill(
            label = greeting.status.displayLabel,
            accentColor = when (greeting.status) {
                GreetingAssetStatus.READY -> extended.statusComplete
                GreetingAssetStatus.WELCOME_CLIP_MISSING -> extended.statusAmber
                GreetingAssetStatus.INVALID_FORMAT,
                GreetingAssetStatus.WELCOME_PLAYBACK_ERROR,
                -> extended.statusDanger
            },
            showIndicatorDot = true,
            modifier = Modifier.testTag("settings_greeting_status_pill"),
        )
        Spacer(modifier = Modifier.height(6.dp))
        KeyValueRow(
            label = "Greeting Filename",
            value = greeting.fileName,
        )
        KeyValueRow(
            label = "Required Asset Path",
            value = greeting.assetPath,
        )
        KeyValueRow(
            label = "Format / Size",
            value = if (greetingReady) {
                "${greeting.formatLabel} (${greeting.sizeBytes} B)"
            } else {
                "Unavailable"
            },
        )
        KeyValueRow(
            label = "Duration",
            value = if (greetingReady && greeting.durationMs > 0L) {
                "${greeting.durationMs} ms"
            } else {
                "N/A"
            },
            showDivider = false,
        )

        if (!greetingReady) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = MaterialTheme.shapes.small,
                color = extended.goldSurface.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, extended.statusAmber.copy(alpha = 0.65f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_greeting_missing_banner"),
            ) {
                Text(
                    text = greeting.errorDetail ?: stringResource(R.string.voice_audio_greeting_missing_guidance),
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.goldAccent,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(12.dp))

        // Section B: Spoken Responses (Offline Android TTS)
        Text(
            text = stringResource(R.string.voice_audio_spoken_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(6.dp))

        ToggleSettingRow(
            label = stringResource(R.string.voice_audio_enable_responses),
            checked = config.spokenResponsesEnabled,
            enabled = audioAvailable,
            onCheckedChange = onToggleSpokenResponses,
            testTag = "settings_tts_enabled_switch",
        )

        KeyValueRow(
            label = "TTS State",
            value = snapshot.state.displayLabel,
            valueColor = when (snapshot.state) {
                VoiceResponseState.READY,
                VoiceResponseState.VOICE_RESPONSE_ACTIVE,
                VoiceResponseState.PLAYING_GREETING,
                -> extended.statusComplete
                VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE,
                VoiceResponseState.INITIALIZING,
                -> extended.statusAmber
                VoiceResponseState.ERROR -> extended.statusDanger
                else -> extended.textMuted
            },
        )
        KeyValueRow(
            label = "Selected Offline Voice",
            value = snapshot.selectedVoice?.displayName ?: "None selected",
            valueColor = if (snapshot.selectedVoice != null) extended.statusComplete else extended.statusAmber,
        )
        KeyValueRow(
            label = "Locale / Network Policy",
            value = "${config.localeTag} • OFFLINE ONLY",
        )
        snapshot.enginePackageName?.let { pkg ->
            KeyValueRow(
                label = "Active TTS Engine",
                value = pkg,
                showDivider = false,
            )
        }

        if (snapshot.availableOfflineVoices.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Available Offline Voices (${snapshot.availableOfflineVoices.size})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                snapshot.availableOfflineVoices.forEach { voice ->
                    val selected = snapshot.selectedVoice?.id == voice.id
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectVoiceId(voice.id) },
                        enabled = audioAvailable,
                        label = {
                            Text(
                                text = voice.displayName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("settings_tts_voice_chip_${voice.id}"),
                    )
                }
            }
        } else if (snapshot.state == VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                border = BorderStroke(1.dp, extended.statusAmber.copy(alpha = 0.65f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_offline_voice_missing_banner"),
            ) {
                Text(
                    text = stringResource(R.string.voice_audio_offline_unavailable),
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.goldAccent,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedButton(
                onClick = onOpenInstallVoiceData,
                enabled = audioAvailable,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.statusAmber.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("settings_install_tts_data_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = stringResource(R.string.voice_audio_install_voice_data))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Speech Rate (TTS only): ${String.format(Locale.US, "%.2fx", config.speechRate)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Slider(
            value = config.speechRate,
            onValueChange = onUpdateSpeechRate,
            valueRange = VoiceConfiguration.MIN_SPEECH_RATE..VoiceConfiguration.MAX_SPEECH_RATE,
            enabled = audioAvailable,
            modifier = Modifier.testTag("settings_tts_rate_slider"),
        )

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Pitch (TTS only): ${String.format(Locale.US, "%.2f", config.pitch)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Slider(
            value = config.pitch,
            onValueChange = onUpdatePitch,
            valueRange = VoiceConfiguration.MIN_PITCH..VoiceConfiguration.MAX_PITCH,
            enabled = audioAvailable,
            modifier = Modifier.testTag("settings_tts_pitch_slider"),
        )

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(12.dp))

        // Section C: Audio Behavior
        Text(
            text = stringResource(R.string.voice_audio_behavior_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Assistant Volume Scale: ${(config.masterVolume * 100).toInt()}%",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Slider(
            value = config.masterVolume,
            onValueChange = onUpdateMasterVolume,
            valueRange = VoiceConfiguration.MIN_VOLUME..VoiceConfiguration.MAX_VOLUME,
            enabled = audioAvailable,
            modifier = Modifier.testTag("settings_audio_volume_slider"),
        )
        ToggleSettingRow(
            label = stringResource(R.string.voice_audio_respect_system_vol),
            checked = config.respectSystemVolume,
            enabled = audioAvailable,
            onCheckedChange = onToggleRespectSystemVolume,
            testTag = "settings_respect_system_volume_switch",
        )
        ToggleSettingRow(
            label = stringResource(R.string.voice_audio_duck_media),
            checked = config.duckOtherMedia,
            enabled = audioAvailable,
            onCheckedChange = onToggleDuckOtherMedia,
            testTag = "settings_duck_media_switch",
        )
        ToggleSettingRow(
            label = stringResource(R.string.voice_audio_stop_on_shutdown),
            checked = config.stopSpeechOnShutdown,
            enabled = audioAvailable,
            onCheckedChange = onToggleStopOnShutdown,
            testTag = "settings_stop_on_shutdown_switch",
        )

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(12.dp))

        // Section C2: Phase 09 Continuous Conversation Engine
        Text(
            text = stringResource(R.string.conversation_section_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        KeyValueRow(
            label = "Conversation State",
            value = backgroundSnapshot.conversationState.displayLabel,
            valueColor = when (backgroundSnapshot.conversationState) {
                ConversationState.LISTENING_FOR_COMMAND,
                ConversationState.CONVERSATION_ACTIVE,
                ConversationState.INITIAL_GREETING,
                ConversationState.SPEAKING_RESPONSE,
                -> extended.statusComplete
                ConversationState.PROCESSING_COMMAND,
                ConversationState.RETURNING_TO_STANDBY,
                -> MaterialTheme.colorScheme.primary
                ConversationState.WAKE_WORD_STANDBY -> MaterialTheme.colorScheme.secondary
                ConversationState.SERVICE_STOPPED -> extended.textMuted
            },
        )
        KeyValueRow(
            label = "Inactivity Timeout",
            value = conversationTimeoutOption.label,
            valueColor = MaterialTheme.colorScheme.onSurface,
        )
        KeyValueRow(
            label = "Initial Greeting (Session)",
            value = if (backgroundSnapshot.hasPlayedInitialGreeting) "Played (once)" else "Pending next wake",
            showDivider = false,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.conversation_timeout_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ConversationTimeoutOption.entries.forEach { option ->
                val selected = conversationTimeoutOption == option
                FilterChip(
                    selected = selected,
                    onClick = { onSelectConversationTimeout(option) },
                    enabled = backgroundAvailable,
                    label = {
                        Text(
                            text = option.label,
                            maxLines = 1,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("settings_conversation_timeout_${option.name.lowercase(Locale.US)}"),
                )
            }
        }
        val canStandBy = backgroundSnapshot.serviceState.isActive &&
            backgroundSnapshot.conversationState != ConversationState.WAKE_WORD_STANDBY &&
            backgroundSnapshot.conversationState != ConversationState.SERVICE_STOPPED
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onStandByClicked,
            enabled = backgroundAvailable && canStandBy,
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(
                1.dp,
                if (canStandBy) extended.cyanStroke else extended.panelStroke,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("settings_conversation_standby_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.PauseCircleOutline,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.bg_standby_button),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.conversation_standby_hint),
            style = MaterialTheme.typography.labelSmall,
            color = extended.textMuted,
        )

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(12.dp))

        // Section D: Dedicated Voice Response Test Console (5 required actions)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.voice_audio_console_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            OutlinedButton(
                onClick = onRefreshStatus,
                enabled = audioAvailable,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.panelStroke),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("voice_console_refresh_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.voice_audio_refresh),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        KeyValueRow(
            label = "Active Playback",
            value = snapshot.activePlaybackLabel,
            valueColor = if (snapshot.state.isPlaying) extended.statusComplete else extended.textMuted,
        )
        KeyValueRow(
            label = "Last Result",
            value = snapshot.lastPlaybackResult ?: "None yet",
        )
        snapshot.lastError?.let { err ->
            KeyValueRow(
                label = "Last Error",
                value = err,
                valueColor = extended.statusDanger,
                showDivider = false,
            )
        }
        launchError?.let { err ->
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = err,
                style = MaterialTheme.typography.labelSmall,
                color = extended.statusDanger,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 1. Play Original Greeting
        Button(
            onClick = onPlayGreeting,
            enabled = audioAvailable,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("voice_console_play_greeting_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.voice_audio_greeting_play),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))

        // 2. Test Offline TTS
        OutlinedButton(
            onClick = onTestOfflineTts,
            enabled = audioAvailable,
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, extended.cyanStroke),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("voice_console_test_tts_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.VolumeUp,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.voice_audio_test_tts),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))

        // 3. Test Command Success Response + 4. Test Error Response
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onTestCommandSuccess,
                enabled = audioAvailable,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.panelStroke),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("voice_console_test_success_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Success",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onTestErrorResponse,
                enabled = audioAvailable,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.panelStroke),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("voice_console_test_error_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Error",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))

        // 5. Stop Playback
        Button(
            onClick = onStopPlayback,
            enabled = audioAvailable,
            shape = MaterialTheme.shapes.small,
            colors = ButtonDefaults.buttonColors(
                containerColor = extended.statusDanger,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("voice_console_stop_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Stop,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.voice_audio_stop_playback),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.GraphicEq,
                contentDescription = null,
                tint = extended.textMuted,
                modifier = Modifier
                    .size(16.dp)
                    .padding(top = 2.dp),
            )
            Text(
                text = stringResource(R.string.voice_audio_privacy_note),
                style = MaterialTheme.typography.labelSmall,
                color = extended.textMuted,
            )
        }
    }
}

@Composable
private fun ToggleSettingRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}
