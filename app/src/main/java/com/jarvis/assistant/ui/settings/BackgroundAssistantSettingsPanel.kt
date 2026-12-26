package com.jarvis.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.StatusPill

@Composable
fun BackgroundAssistantSettingsPanel(
    snapshot: BackgroundAssistantSnapshot,
    settings: BackgroundAssistantSettings,
    backgroundAvailable: Boolean,
    onToggleScreenOff: (Boolean) -> Unit,
    onToggleLowBatteryPause: (Boolean) -> Unit,
    onStopService: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    val isRunning = snapshot.serviceState.isActive

    HudPanel(
        accentBorder = isRunning,
        modifier = modifier.testTag("settings_background_assistant_panel"),
    ) {
        HudSectionHeader(
            title = stringResource(R.string.bg_panel_title),
            trailingLabel = snapshot.serviceState.displayLabel,
        )
        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.bg_privacy_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(10.dp))

        KeyValueRow(
            label = "Foreground Service",
            value = snapshot.serviceState.displayLabel,
            valueColor = if (isRunning) extended.statusComplete else extended.statusOffline,
        )
        KeyValueRow(
            label = "Notification Permission",
            value = if (snapshot.notificationPermissionGranted) "GRANTED" else "DENIED",
            valueColor = if (snapshot.notificationPermissionGranted) extended.statusComplete else extended.statusAmber,
        )
        KeyValueRow(
            label = "Microphone Permission",
            value = if (snapshot.microphonePermissionGranted) "GRANTED" else "DENIED",
            valueColor = if (snapshot.microphonePermissionGranted) extended.statusComplete else extended.statusAmber,
        )
        KeyValueRow(
            label = "Battery / WakeLock",
            value = when {
                snapshot.lowBatteryPaused -> "PAUSED (${snapshot.batteryPercent ?: "?"}%)"
                snapshot.wakeLockHeld -> "PARTIAL_WAKE_LOCK HELD"
                snapshot.batteryPercent != null -> "${snapshot.batteryPercent}% • NO WAKELOCK"
                else -> "NO WAKELOCK"
            },
            valueColor = if (snapshot.wakeLockHeld || snapshot.lowBatteryPaused) {
                extended.statusAmber
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            showDivider = false,
        )

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onOpenNotificationSettings,
                enabled = backgroundAvailable,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.panelStroke),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("settings_bg_open_notif_button"),
            ) {
                Text(
                    text = stringResource(R.string.bg_notif_open_settings),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onOpenAppSettings,
                enabled = backgroundAvailable,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.cyanStroke),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("settings_bg_open_app_info_button"),
            ) {
                Text(
                    text = stringResource(R.string.bg_open_app_info),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        )
        Spacer(modifier = Modifier.height(8.dp))

        // Screen-off WakeLock toggle (defaults FALSE until explicitly enabled)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.bg_screen_off_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.bg_screen_off_warning),
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.statusAmber,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = settings.continueListeningWithScreenOff,
                onCheckedChange = onToggleScreenOff,
                enabled = backgroundAvailable,
                modifier = Modifier.testTag("settings_bg_screen_off_switch"),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Critically low battery pause toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.bg_stop_critical_battery),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Pauses background listening at or below ${settings.criticalBatteryPercent}% battery.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = settings.stopOnCriticalBattery,
                onCheckedChange = onToggleLowBatteryPause,
                enabled = backgroundAvailable,
                modifier = Modifier.testTag("settings_bg_low_battery_switch"),
            )
        }

        if (isRunning) {
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = onStopService,
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = extended.statusDanger,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("settings_bg_stop_button"),
            ) {
                Text(stringResource(R.string.bg_stop_button))
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, extended.panelStroke),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_bg_vivo_guide"),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.bg_vivo_guide_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusPill(
                        label = "MANUAL",
                        accentColor = extended.goldAccent,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.bg_vivo_guide_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.bg_manual_stop_note),
            style = MaterialTheme.typography.labelSmall,
            color = extended.textMuted,
        )
    }
}
