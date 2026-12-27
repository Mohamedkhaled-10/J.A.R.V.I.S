package com.jarvis.assistant.ui.home

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.background.session.ConversationState
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.StatusPill
import java.util.Locale

@Composable
fun BackgroundAssistantHomePanel(
    snapshot: BackgroundAssistantSnapshot,
    settings: BackgroundAssistantSettings,
    backgroundAvailable: Boolean,
    errorMessage: String?,
    onStartClicked: () -> Unit,
    onStopClicked: () -> Unit,
    onStandByClicked: () -> Unit = {},
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    val isRunning = snapshot.serviceState.isActive
    val stateAccent = when (snapshot.serviceState) {
        AssistantServiceState.STANDBY_LISTENING,
        AssistantServiceState.WAKE_DETECTED,
        AssistantServiceState.PLAYING_GREETING,
        AssistantServiceState.COMMAND_LISTENING,
        AssistantServiceState.VOICE_RESPONSE_ACTIVE,
        -> extended.statusComplete
        AssistantServiceState.STARTING,
        AssistantServiceState.LOADING_MODELS,
        AssistantServiceState.STARTING_WAKE_DETECTION,
        AssistantServiceState.COMMAND_PROCESSING,
        AssistantServiceState.COMMAND_EXECUTING,
        AssistantServiceState.RETURNING_TO_STANDBY,
        -> MaterialTheme.colorScheme.primary
        AssistantServiceState.AWAITING_CONFIRMATION,
        AssistantServiceState.PAUSED,
        -> extended.statusAmber
        AssistantServiceState.ERROR -> extended.statusDanger
        AssistantServiceState.STOPPED -> extended.statusOffline
    }

    HudPanel(
        accentBorder = isRunning,
        showCornerTicks = isRunning,
        modifier = modifier.testTag("home_background_assistant_panel"),
    ) {
        HudSectionHeader(
            title = stringResource(R.string.bg_panel_title),
            trailingLabel = snapshot.serviceState.displayLabel,
        )
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            StatusPill(
                label = snapshot.currentModeLabel,
                accentColor = stateAccent,
                showIndicatorDot = true,
                modifier = Modifier.testTag("home_bg_service_status_pill"),
            )
            if (isRunning) {
                Text(
                    text = formatDuration(snapshot.runtimeDurationMs),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("home_bg_runtime_duration"),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        KeyValueRow(
            label = "Service Status",
            value = snapshot.serviceState.displayLabel,
            valueColor = stateAccent,
        )
        KeyValueRow(
            label = "Conversation State",
            value = snapshot.conversationState.displayLabel,
            valueColor = when (snapshot.conversationState) {
                ConversationState.LISTENING_FOR_COMMAND,
                ConversationState.CONVERSATION_ACTIVE,
                ConversationState.INITIAL_GREETING,
                ConversationState.SPEAKING_RESPONSE,
                -> extended.statusComplete
                ConversationState.PROCESSING_COMMAND,
                ConversationState.RETURNING_TO_STANDBY,
                -> MaterialTheme.colorScheme.primary
                ConversationState.WAKE_WORD_STANDBY -> MaterialTheme.colorScheme.secondary
                ConversationState.SERVICE_STOPPED -> extended.statusOffline
            },
        )
        KeyValueRow(
            label = "Session Greeting / Timeout",
            value = "${if (snapshot.hasPlayedInitialGreeting) "PLAYED" else "PENDING"} • ${snapshot.conversationTimeoutOption.label}",
            valueColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        KeyValueRow(
            label = "Wake Word Engine",
            value = snapshot.wakeWordStateLabel,
            valueColor = if (snapshot.wakeWordStateLabel.contains("LISTENING") ||
                snapshot.wakeWordStateLabel.contains("DETECTED")
            ) {
                extended.statusComplete
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        KeyValueRow(
            label = "Speech Engine",
            value = snapshot.speechEngineStateLabel,
            valueColor = if (snapshot.speechEngineStateLabel.contains("LISTEN") ||
                snapshot.speechEngineStateLabel.contains("PROCESS")
            ) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        KeyValueRow(
            label = "Mic Ownership",
            value = snapshot.micOwnership.displayLabel,
            valueColor = if (snapshot.micOwnership.displayLabel.contains("ERROR")) {
                extended.statusDanger
            } else {
                MaterialTheme.colorScheme.secondary
            },
        )
        KeyValueRow(
            label = "Models (Wake / Vosk)",
            value = "${if (snapshot.wakeModelAvailable) "OK" else "MISSING"} / ${if (snapshot.voskModelAvailable) "OK" else "MISSING"}",
            valueColor = if (snapshot.wakeModelAvailable && snapshot.voskModelAvailable) {
                extended.statusComplete
            } else {
                extended.statusAmber
            },
        )
        KeyValueRow(
            label = "Permissions (Mic / Notif)",
            value = "${if (snapshot.microphonePermissionGranted) "GRANTED" else "DENIED"} / ${if (snapshot.notificationPermissionGranted) "GRANTED" else "DENIED"}",
            valueColor = if (snapshot.microphonePermissionGranted && snapshot.notificationPermissionGranted) {
                extended.statusComplete
            } else {
                extended.statusAmber
            },
        )
        KeyValueRow(
            label = "Battery Continuity",
            value = when {
                snapshot.lowBatteryPaused -> "PAUSED (LOW BATTERY)"
                snapshot.wakeLockHeld -> "WAKELOCK HELD"
                settings.continueListeningWithScreenOff -> "SCREEN-OFF ENABLED"
                else -> "SCREEN-ON ONLY"
            },
            valueColor = when {
                snapshot.lowBatteryPaused -> extended.statusAmber
                snapshot.wakeLockHeld -> MaterialTheme.colorScheme.primary
                settings.continueListeningWithScreenOff -> extended.statusAmber
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        KeyValueRow(
            label = "Greeting Clip",
            value = snapshot.greetingStatusLabel,
            valueColor = if (snapshot.greetingStatusLabel.contains("READY")) {
                extended.statusComplete
            } else {
                extended.statusAmber
            },
        )
        KeyValueRow(
            label = "Voice Response",
            value = snapshot.voiceResponseStateLabel,
            valueColor = if (snapshot.voiceResponseStateLabel.contains("ACTIVE") ||
                snapshot.voiceResponseStateLabel.contains("PLAYING")
            ) {
                extended.statusComplete
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        KeyValueRow(
            label = "Last Recognized Command",
            value = snapshot.lastRecognizedCommand ?: "None yet",
        )
        KeyValueRow(
            label = "Last Action Result",
            value = snapshot.lastActionResult ?: "None yet",
            showDivider = false,
        )

        if (snapshot.pendingAppLaunch != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = MaterialTheme.shapes.small,
                color = extended.goldSurface.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, extended.statusAmber.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_bg_pending_launch_banner"),
            ) {
                Text(
                    text = "Tap OPEN ${snapshot.pendingAppLaunch.label.uppercase(Locale.US)} in notification to open on Android 16.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.goldAccent,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }

        if (snapshot.pendingConfirmation != null && !snapshot.pendingConfirmation.consumed) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = MaterialTheme.shapes.small,
                color = extended.goldSurface.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, extended.statusAmber.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_bg_pending_confirmation_banner"),
            ) {
                Text(
                    text = "Confirmation required in notification: ${snapshot.pendingConfirmation.displayName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.goldAccent,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }

        if (!errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, extended.statusDanger.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_bg_error_banner"),
            ) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.statusDanger,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }

        if (!snapshot.notificationPermissionGranted) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, extended.statusAmber.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Notifications,
                        contentDescription = null,
                        tint = extended.statusAmber,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.bg_notif_denied_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!isRunning) {
                Button(
                    onClick = onStartClicked,
                    enabled = backgroundAvailable,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("home_bg_start_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.bg_start_button),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                val canStandBy = snapshot.conversationState != ConversationState.WAKE_WORD_STANDBY &&
                    snapshot.conversationState != ConversationState.SERVICE_STOPPED
                if (canStandBy) {
                    OutlinedButton(
                        onClick = onStandByClicked,
                        enabled = backgroundAvailable,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, extended.cyanStroke),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("home_bg_standby_button"),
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
                }
                Button(
                    onClick = onStopClicked,
                    enabled = backgroundAvailable,
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = extended.statusDanger,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("home_bg_stop_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.bg_stop_button),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (!snapshot.notificationPermissionGranted && backgroundAvailable) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenNotificationSettings,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.statusAmber.copy(alpha = 0.65f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("home_bg_open_notif_settings_button"),
            ) {
                Text(
                    text = stringResource(R.string.bg_notif_open_settings),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.bg_privacy_note),
            style = MaterialTheme.typography.labelSmall,
            color = extended.textMuted,
        )
    }
}

@Composable
fun BackgroundNotificationRationaleDialog(
    permanentlyDenied: Boolean,
    onRequestPermission: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Outlined.Notifications,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                text = stringResource(R.string.bg_notif_rationale_title),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.bg_notif_rationale_body),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            if (permanentlyDenied) {
                Button(
                    onClick = onOpenNotificationSettings,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bg_notif_dialog_open_settings_button"),
                ) {
                    Text(stringResource(R.string.bg_notif_open_settings))
                }
            } else {
                Button(
                    onClick = onRequestPermission,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bg_notif_dialog_allow_button"),
                ) {
                    Text(stringResource(R.string.bg_notif_rationale_allow))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bg_notif_dialog_dismiss_button"),
            ) {
                Text(stringResource(R.string.mic_rationale_deny))
            }
        },
        modifier = Modifier.testTag("bg_notif_rationale_dialog"),
    )
}

@Composable
fun BackgroundMicRationaleDialog(
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Outlined.Mic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                text = stringResource(R.string.mic_rationale_title),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.bg_mic_rationale_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(
                    onClick = onOpenAppSettings,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.voice_test_open_app_settings))
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onRequestPermission,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bg_mic_dialog_allow_button"),
            ) {
                Text(stringResource(R.string.mic_rationale_allow))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bg_mic_dialog_dismiss_button"),
            ) {
                Text(stringResource(R.string.mic_rationale_deny))
            }
        },
        modifier = Modifier.testTag("bg_mic_rationale_dialog"),
    )
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}
