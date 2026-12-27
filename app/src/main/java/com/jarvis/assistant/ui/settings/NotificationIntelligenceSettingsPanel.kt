package com.jarvis.assistant.ui.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.model.AppNotificationConfigItem
import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.LockScreenPrivacyPolicy
import com.jarvis.assistant.notifications.model.NotificationAccessStatus
import com.jarvis.assistant.notifications.model.NotificationGlobalSettings
import com.jarvis.assistant.notifications.model.NotificationRetentionOption

@Composable
fun NotificationIntelligenceSettingsPanel(
    accessSnapshot: NotificationAccessSnapshot,
    globalSettings: NotificationGlobalSettings,
    appItems: List<AppNotificationConfigItem>,
    appSearchQuery: String,
    historyCount: Int,
    available: Boolean,
    launchError: String?,
    onRequestNotificationAccess: () -> Unit,
    onRefreshAccessStatus: () -> Unit,
    onToggleMaster: (Boolean) -> Unit,
    onToggleAutoAnnounce: (Boolean) -> Unit,
    onToggleGroupRapid: (Boolean) -> Unit,
    onToggleHistoryEnabled: (Boolean) -> Unit,
    onSelectRetention: (NotificationRetentionOption) -> Unit,
    onSelectLockScreenPolicy: (LockScreenPrivacyPolicy) -> Unit,
    onToggleQuietHours: (Boolean) -> Unit,
    onAdjustQuietStartHour: (Int) -> Unit,
    onAdjustQuietEndHour: (Int) -> Unit,
    onSearchAppsChange: (String) -> Unit,
    onUpdateAppRule: (AppNotificationRule) -> Unit,
    onRequestDisableSaveContentWithStoredData: (AppNotificationConfigItem) -> Unit,
    onOpenHistory: () -> Unit,
    onRequestClearAllHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended

    HudPanel(
        accentBorder = accessSnapshot.accessGranted && globalSettings.masterEnabled,
        modifier = modifier.testTag("settings_notification_intelligence_panel"),
    ) {
        HudSectionHeader(
            title = stringResource(R.string.notif_section_title),
            trailingLabel = if (globalSettings.masterEnabled) "ACTIVE" else "OFF BY DEFAULT",
        )
        Spacer(modifier = Modifier.height(8.dp))

        StatusPill(
            label = accessSnapshot.status.displayLabel,
            accentColor = when (accessSnapshot.status) {
                NotificationAccessStatus.GRANTED_CONNECTED -> extended.statusComplete
                NotificationAccessStatus.GRANTED_DISCONNECTED -> extended.statusAmber
                NotificationAccessStatus.CHECK_UNAVAILABLE -> extended.statusAmber
                NotificationAccessStatus.DENIED -> extended.statusOffline
            },
            showIndicatorDot = true,
            modifier = Modifier.testTag("settings_notif_access_status_pill"),
        )
        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onRequestNotificationAccess,
                enabled = available,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .weight(1.3f)
                    .testTag("settings_notif_grant_access_button"),
            ) {
                Text(
                    text = if (accessSnapshot.accessGranted) {
                        stringResource(R.string.notif_open_access_settings_button)
                    } else {
                        stringResource(R.string.notif_grant_access_button)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onRefreshAccessStatus,
                enabled = available,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.panelStroke),
                modifier = Modifier
                    .weight(0.8f)
                    .testTag("settings_notif_refresh_button"),
            ) {
                Text(
                    text = stringResource(R.string.settings_control_refresh),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        launchError?.let { err ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = err,
                style = MaterialTheme.typography.labelSmall,
                color = extended.statusDanger,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(6.dp))

        NotifToggleRow(
            label = "Master Notification Intelligence",
            checked = globalSettings.masterEnabled,
            enabled = available,
            onCheckedChange = onToggleMaster,
            testTag = "settings_notif_master_switch",
        )
        NotifToggleRow(
            label = "Automatic Voice Announcements",
            checked = globalSettings.autoAnnounceEnabled,
            enabled = available && globalSettings.masterEnabled,
            onCheckedChange = onToggleAutoAnnounce,
            testTag = "settings_notif_auto_announce_switch",
        )
        NotifToggleRow(
            label = "Group Rapid Alerts",
            checked = globalSettings.groupRapidEnabled,
            enabled = available && globalSettings.masterEnabled,
            onCheckedChange = onToggleGroupRapid,
            testTag = "settings_notif_group_rapid_switch",
        )
        NotifToggleRow(
            label = "Save Local History (AES-GCM)",
            checked = globalSettings.historyEnabled,
            enabled = available && globalSettings.masterEnabled,
            onCheckedChange = onToggleHistoryEnabled,
            testTag = "settings_notif_history_enabled_switch",
        )

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Retention Window",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NotificationRetentionOption.entries.forEach { option ->
                FilterChip(
                    selected = globalSettings.retentionOption == option,
                    onClick = { onSelectRetention(option) },
                    enabled = available,
                    label = { Text(option.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier.testTag("settings_notif_retention_${option.days}d"),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Lock-Screen Privacy Policy",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LockScreenPrivacyPolicy.entries.forEach { policy ->
                FilterChip(
                    selected = globalSettings.lockScreenPolicy == policy,
                    onClick = { onSelectLockScreenPolicy(policy) },
                    enabled = available,
                    label = { Text(policy.displayLabel) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier.testTag("settings_notif_lock_${policy.name.lowercase()}"),
                )
            }
        }
        Text(
            text = globalSettings.lockScreenPolicy.description,
            style = MaterialTheme.typography.labelSmall,
            color = extended.textMuted,
        )

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(6.dp))

        NotifToggleRow(
            label = "Quiet Hours (${globalSettings.quietHours.formattedRange()})",
            checked = globalSettings.quietHours.enabled,
            enabled = available,
            onCheckedChange = onToggleQuietHours,
            testTag = "settings_notif_quiet_hours_switch",
        )
        if (globalSettings.quietHours.enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Start: ${String.format(java.util.Locale.US, "%02d:00", globalSettings.quietHours.startHour)}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    IconButton(
                        onClick = { onAdjustQuietStartHour(-1) },
                        modifier = Modifier.testTag("settings_notif_quiet_start_minus"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Remove,
                            contentDescription = "Decrease quiet hours start hour",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = { onAdjustQuietStartHour(1) },
                        modifier = Modifier.testTag("settings_notif_quiet_start_plus"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = "Increase quiet hours start hour",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "End: ${String.format(java.util.Locale.US, "%02d:00", globalSettings.quietHours.endHour)}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    IconButton(
                        onClick = { onAdjustQuietEndHour(-1) },
                        modifier = Modifier.testTag("settings_notif_quiet_end_minus"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Remove,
                            contentDescription = "Decrease quiet hours end hour",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = { onAdjustQuietEndHour(1) },
                        modifier = Modifier.testTag("settings_notif_quiet_end_plus"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = "Increase quiet hours end hour",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        KeyValueRow(
            label = "Saved History Records",
            value = "$historyCount local entries",
            showDivider = false,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onOpenHistory,
                enabled = available,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.cyanStroke),
                modifier = Modifier
                    .weight(1.2f)
                    .testTag("settings_notif_open_history_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.notif_open_history_button),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onRequestClearAllHistory,
                enabled = available,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.statusDanger.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = extended.statusDanger),
                modifier = Modifier
                    .weight(0.9f)
                    .testTag("settings_notif_clear_history_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.notif_clear_history_button),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "PER-APP PRIVACY ALLOWLIST (${appItems.count { it.rule.processNotifications }}/${appItems.size} ALLOWED)",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        OutlinedTextField(
            value = appSearchQuery,
            onValueChange = onSearchAppsChange,
            singleLine = true,
            placeholder = { Text("Search installed apps…") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = {
                if (appSearchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { onSearchAppsChange("") },
                        modifier = Modifier.testTag("settings_notif_app_clear_search"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Clear,
                            contentDescription = "Clear app filter",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_notif_app_search"),
        )
        Spacer(modifier = Modifier.height(8.dp))

        val displayedApps = remember(appItems, appSearchQuery) {
            val q = appSearchQuery.trim().lowercase()
            val filtered = if (q.isEmpty()) {
                appItems
            } else {
                appItems.filter {
                    it.appLabel.lowercase().contains(q) || it.packageName.lowercase().contains(q)
                }
            }
            filtered.take(25)
        }
        if (displayedApps.isEmpty()) {
            Text(
                text = "No matching launchable applications found.",
                style = MaterialTheme.typography.bodySmall,
                color = extended.textMuted,
            )
        } else {
            displayedApps.forEachIndexed { idx, item ->
                AppNotificationRuleRow(
                    item = item,
                    enabled = available,
                    onUpdateRule = onUpdateAppRule,
                    onRequestDisableSaveContent = onRequestDisableSaveContentWithStoredData,
                )
                if (idx < displayedApps.lastIndex) {
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
            if (appItems.size > displayedApps.size && appSearchQuery.isBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Showing first ${displayedApps.size} of ${appItems.size} installed apps — use search to locate any app.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.notif_privacy_footer),
            style = MaterialTheme.typography.labelSmall,
            color = extended.textMuted,
        )
    }
}

@Composable
private fun AppNotificationRuleRow(
    item: AppNotificationConfigItem,
    enabled: Boolean,
    onUpdateRule: (AppNotificationRule) -> Unit,
    onRequestDisableSaveContent: (AppNotificationConfigItem) -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    val rule = item.rule
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.62f),
        border = BorderStroke(
            width = 1.dp,
            color = if (rule.processNotifications) extended.cyanStroke else extended.panelStroke,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_notif_app_card_${item.packageName}"),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppLauncherIconBadge(packageName = item.packageName, appLabel = item.appLabel)
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.appLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (item.hasStoredEncryptedContent) {
                    StatusPill(
                        label = "ENCRYPTED DATA",
                        accentColor = MaterialTheme.colorScheme.secondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            NotifToggleRow(
                label = "Process Notifications",
                checked = rule.processNotifications,
                enabled = enabled,
                onCheckedChange = { checked ->
                    onUpdateRule(rule.copy(processNotifications = checked).enforceDependencies())
                },
                testTag = "notif_toggle_process_${item.packageName}",
            )
            NotifToggleRow(
                label = "Automatic Announcement",
                checked = rule.automaticAnnouncement,
                enabled = enabled && rule.processNotifications,
                onCheckedChange = { checked ->
                    onUpdateRule(rule.copy(automaticAnnouncement = checked).enforceDependencies())
                },
                testTag = "notif_toggle_auto_${item.packageName}",
            )
            NotifToggleRow(
                label = "Read Content",
                checked = rule.readContent,
                enabled = enabled && rule.processNotifications,
                onCheckedChange = { checked ->
                    onUpdateRule(rule.copy(readContent = checked).enforceDependencies())
                },
                testTag = "notif_toggle_read_${item.packageName}",
            )
            NotifToggleRow(
                label = "Save Full Content (Encrypted)",
                checked = rule.saveFullContent,
                enabled = enabled && rule.processNotifications,
                onCheckedChange = { checked ->
                    if (!checked && item.hasStoredEncryptedContent) {
                        onRequestDisableSaveContent(item)
                    } else {
                        onUpdateRule(rule.copy(saveFullContent = checked).enforceDependencies())
                    }
                },
                testTag = "notif_toggle_save_${item.packageName}",
            )
        }
    }
}

@Composable
private fun AppLauncherIconBadge(
    packageName: String,
    appLabel: String,
) {
    val context = LocalContext.current
    val bitmap: ImageBitmap? by produceState<ImageBitmap?>(initialValue = null, key1 = packageName) {
        value = withContext(Dispatchers.IO) {
            try {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                drawableToBoundedImageBitmap(drawable, sizePx = 72)
            } catch (_: Throwable) {
                null
            }
        }
    }
    val loadedBitmap = bitmap
    if (loadedBitmap != null) {
        Image(
            bitmap = loadedBitmap,
            contentDescription = "$appLabel icon",
            modifier = Modifier.size(32.dp),
        )
    } else {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
            modifier = Modifier.size(32.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Notifications,
                    contentDescription = "$appLabel icon",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun drawableToBoundedImageBitmap(drawable: Drawable, sizePx: Int): ImageBitmap? {
    return try {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bmp.asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}

@Composable
private fun NotifToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            },
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}

@Composable
fun NotificationAccessDisclosureDialog(
    onAcceptAndOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Outlined.NotificationsActive,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text(stringResource(R.string.notif_disclosure_title)) },
        text = { Text(stringResource(R.string.notif_disclosure_body)) },
        confirmButton = {
            TextButton(
                onClick = onAcceptAndOpenSettings,
                modifier = Modifier.testTag("notif_disclosure_accept_button"),
            ) {
                Text(stringResource(R.string.notif_disclosure_accept))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("notif_disclosure_cancel_button"),
            ) {
                Text(stringResource(R.string.notif_disclosure_cancel))
            }
        },
    )
}

@Composable
fun PurgeStoredContentConfirmDialog(
    appItem: AppNotificationConfigItem,
    onConfirmPurge: () -> Unit,
    onDismiss: () -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.notif_purge_app_title)) },
        text = { Text(stringResource(R.string.notif_purge_app_body, appItem.appLabel)) },
        confirmButton = {
            TextButton(
                onClick = onConfirmPurge,
                modifier = Modifier.testTag("notif_purge_confirm_button"),
            ) {
                Text(
                    text = stringResource(R.string.notif_purge_confirm),
                    color = extended.statusDanger,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("notif_purge_cancel_button"),
            ) {
                Text(stringResource(R.string.commands_cancel))
            }
        },
    )
}
