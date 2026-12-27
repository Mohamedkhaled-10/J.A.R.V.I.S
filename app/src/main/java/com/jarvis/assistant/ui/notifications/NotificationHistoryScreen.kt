package com.jarvis.assistant.ui.notifications

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.ScreenTitleHeader
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.model.ContentAvailability
import com.jarvis.assistant.notifications.model.NotificationHistoryRecord
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NotificationHistoryScreen(
    onBack: () -> Unit,
    historyRepository: NotificationHistoryRepository? = null,
    preferencesRepository: NotificationPreferencesRepository? = null,
    accessChecker: NotificationAccessChecker? = null,
    modifier: Modifier = Modifier,
    viewModel: NotificationHistoryViewModel = viewModel(
        factory = NotificationHistoryViewModel.factory(
            historyRepository = historyRepository,
            preferencesRepository = preferencesRepository,
            accessChecker = accessChecker,
        ),
    ),
) {
    BackHandler(onBack = onBack)

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = JarvisThemeTokens.extended
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .testTag("notification_history_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "history_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("notif_history_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    ScreenTitleHeader(
                        title = stringResource(R.string.notif_history_screen_title),
                        subtitle = stringResource(R.string.notif_history_screen_subtitle),
                        badgeLabel = uiState.globalSettings.retentionOption.label.uppercase(),
                        badgeColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            item(key = "history_controls") {
                HudPanel(
                    accentBorder = uiState.globalSettings.masterEnabled && uiState.globalSettings.historyEnabled,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusPill(
                            label = if (uiState.globalSettings.historyEnabled) {
                                "${uiState.records.size} SAVED"
                            } else {
                                "HISTORY DISABLED"
                            },
                            accentColor = if (uiState.globalSettings.historyEnabled) {
                                extended.statusComplete
                            } else {
                                extended.statusAmber
                            },
                        )
                        OutlinedButton(
                            onClick = viewModel::openClearConfirmDialog,
                            enabled = uiState.available && !uiState.isClearing,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, extended.statusDanger.copy(alpha = 0.6f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = extended.statusDanger,
                            ),
                            modifier = Modifier.testTag("notif_history_clear_all_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = stringResource(R.string.notif_clear_history_button))
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = viewModel::updateSearchQuery,
                        singleLine = true,
                        placeholder = { Text("Filter by app or text…") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = {
                            if (uiState.searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { viewModel.updateSearchQuery("") },
                                    modifier = Modifier.testTag("notif_history_clear_search"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Clear,
                                        contentDescription = "Clear search",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("notif_history_search_input"),
                    )

                    if (uiState.appFilterOptions.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = uiState.selectedPackageFilter == null,
                                onClick = { viewModel.selectPackageFilter(null) },
                                label = { Text("All Apps") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                                    selectedLabelColor = MaterialTheme.colorScheme.primary,
                                ),
                                modifier = Modifier.testTag("notif_filter_all"),
                            )
                            uiState.appFilterOptions.forEach { (pkg, label) ->
                                FilterChip(
                                    selected = uiState.selectedPackageFilter == pkg,
                                    onClick = { viewModel.selectPackageFilter(pkg) },
                                    label = {
                                        Text(
                                            text = label,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                                    ),
                                    modifier = Modifier.testTag("notif_filter_$pkg"),
                                )
                            }
                        }
                    }

                    uiState.statusMessage?.let { msg ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
            }

            if (uiState.records.isEmpty()) {
                item(key = "history_empty") {
                    HudPanel(
                        modifier = Modifier.testTag("notif_history_empty_card"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(22.dp),
                            )
                            Column {
                                Text(
                                    text = if (uiState.globalSettings.historyEnabled) {
                                        "No notification history stored."
                                    } else {
                                        "Local notification history is turned off."
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Only apps explicitly enabled in Settings > Notification Intelligence are recorded locally (all apps default OFF).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            } else {
                items(
                    items = uiState.records,
                    key = { it.id },
                ) { record ->
                    NotificationHistoryCard(record = record)
                }
            }
        }
    }

    if (uiState.showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = viewModel::dismissClearConfirmDialog,
            title = { Text(stringResource(R.string.notif_clear_all_title)) },
            text = { Text(stringResource(R.string.notif_clear_all_body)) },
            confirmButton = {
                TextButton(
                    onClick = viewModel::confirmClearAllHistory,
                    modifier = Modifier.testTag("notif_clear_all_confirm_button"),
                ) {
                    Text(
                        text = stringResource(R.string.notif_clear_all_confirm),
                        color = extended.statusDanger,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissClearConfirmDialog,
                    modifier = Modifier.testTag("notif_clear_all_cancel_button"),
                ) {
                    Text(stringResource(R.string.commands_cancel))
                }
            },
        )
    }
}

@Composable
private fun NotificationHistoryCard(
    record: NotificationHistoryRecord,
) {
    val extended = JarvisThemeTokens.extended
    val timestampText = formatTimestamp(record.timestampMs)
    val contentLabel = when {
        record.contentAvailability == ContentAvailability.REDACTED -> "Redacted by Android"
        !record.hasStoredEncryptedContent -> "Metadata only (full text not stored)"
        record.title == null && record.body == null -> "Encrypted body unavailable"
        else -> null
    }

    HudPanel(
        modifier = Modifier.testTag("notif_history_card_${record.id}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = record.appLabel.ifBlank { record.packageName },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$timestampText • ${record.packageName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            StatusPill(
                label = when {
                    record.wasAnnounced -> "ANNOUNCED"
                    record.wasRemoved -> "DISMISSED"
                    else -> "SAVED"
                },
                accentColor = if (record.wasAnnounced) extended.statusComplete else MaterialTheme.colorScheme.secondary,
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        if (contentLabel != null) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, extended.panelStroke),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = extended.textMuted,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = contentLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            record.title?.takeIf { it.isNotBlank() }?.let { title ->
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            record.body?.takeIf { it.isNotBlank() }?.let { body ->
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private fun formatTimestamp(ms: Long): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    return sdf.format(Date(ms))
}
