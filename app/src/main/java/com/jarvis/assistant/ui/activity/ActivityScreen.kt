package com.jarvis.assistant.ui.activity

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.ScreenTitleHeader
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.data.execution.ExecutionHistoryRepository
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.ExecutionLogRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ACTIVITY_FILTER_CHIPS = listOf(
    ControlResultStatus.SUCCESS,
    ControlResultStatus.LAUNCH_REQUEST_DISPATCHED,
    ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE,
    ControlResultStatus.EXECUTION_FAILED,
    ControlResultStatus.SERVICE_DISABLED,
    ControlResultStatus.APP_NOT_INSTALLED,
    ControlResultStatus.CONFIRMATION_REQUIRED,
    ControlResultStatus.COMMAND_DISABLED,
    ControlResultStatus.UNSUPPORTED_API,
)

@Composable
fun ActivityScreen(
    historyRepository: ExecutionHistoryRepository,
    modifier: Modifier = Modifier,
    viewModel: ActivityViewModel = viewModel(
        factory = ActivityViewModel.factory(historyRepository),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = JarvisThemeTokens.extended
    val formatter = remember {
        SimpleDateFormat("yyyy-MM-dd  HH:mm:ss", Locale.US)
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .testTag("activity_screen_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                ScreenTitleHeader(
                    title = stringResource(R.string.activity_screen_title),
                    subtitle = stringResource(R.string.activity_screen_subtitle),
                    badgeLabel = "${uiState.totalCount} LOGS",
                    badgeColor = if (uiState.totalCount > 0) MaterialTheme.colorScheme.primary else extended.statusOffline,
                )
            }

            // Execution status filter strip
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusFilterChip(
                            label = stringResource(R.string.activity_filter_all),
                            selected = uiState.selectedStatus == null,
                            dotColor = MaterialTheme.colorScheme.primary,
                            onClick = { viewModel.selectStatusFilter(null) },
                            modifier = Modifier.testTag("activity_filter_all"),
                        )
                        ACTIVITY_FILTER_CHIPS.forEach { status ->
                            StatusFilterChip(
                                label = status.label,
                                selected = uiState.selectedStatus == status,
                                dotColor = controlStatusColor(status),
                                onClick = { viewModel.selectStatusFilter(status) },
                                modifier = Modifier.testTag("activity_filter_${status.name.lowercase()}"),
                            )
                        }
                    }

                    Text(
                        text = stringResource(
                            R.string.activity_filter_summary,
                            uiState.filterLabel,
                            uiState.entries.size,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.textMuted,
                    )
                }
            }

            if (uiState.entries.isEmpty()) {
                item {
                    HudPanel(
                        accentBorder = true,
                        showCornerTicks = true,
                        modifier = Modifier.testTag("activity_empty_state"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                                border = BorderStroke(1.dp, extended.cyanStroke),
                                modifier = Modifier.size(56.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.History,
                                        contentDescription = stringResource(R.string.activity_empty_title),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = stringResource(R.string.activity_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.activity_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                items(uiState.entries, key = { it.id }) { record ->
                    ExecutionLogCard(
                        record = record,
                        formattedTime = formatter.format(Date(record.timestamp)),
                    )
                }
            }

            item {
                HudPanel {
                    HudSectionHeader(
                        title = stringResource(R.string.activity_timestamp_title),
                        trailingLabel = "LOCAL TIME",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.activity_timestamp_format),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.activity_timestamp_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun ExecutionLogCard(
    record: ExecutionLogRecord,
    formattedTime: String,
) {
    val extended = JarvisThemeTokens.extended
    val accent = controlStatusColor(record.status)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("activity_log_item_${record.id}"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = record.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    label = record.status.label.uppercase(),
                    accentColor = accent,
                    showIndicatorDot = true,
                )
            }

            Text(
                text = "\"${record.originalInput}\"",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusPill(
                    label = record.intentId,
                    accentColor = MaterialTheme.colorScheme.secondary,
                )
                StatusPill(
                    label = record.actionType.name,
                    accentColor = extended.statusOffline,
                )
                StatusPill(
                    label = record.source.label.uppercase(),
                    accentColor = extended.goldAccent,
                )
            }

            if (!record.errorExplanation.isNullOrBlank()) {
                Text(
                    text = record.errorExplanation,
                    style = MaterialTheme.typography.bodyMedium,
                    color = accent,
                )
            }

            Text(
                text = formattedTime,
                style = MaterialTheme.typography.labelSmall,
                color = extended.textMuted,
            )
        }
    }
}

@Composable
private fun StatusFilterChip(
    label: String,
    selected: Boolean,
    dotColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    FilterChip(
        selected = selected,
        onClick = onClick,
        leadingIcon = {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape),
            )
        },
        label = {
            Text(
                text = label.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        },
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.primary,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = extended.panelStroke,
            selectedBorderColor = extended.cyanStroke,
        ),
    )
}

@Composable
private fun controlStatusColor(status: ControlResultStatus): Color {
    val extended = JarvisThemeTokens.extended
    return when (status) {
        ControlResultStatus.SUCCESS,
        ControlResultStatus.LAUNCH_REQUEST_DISPATCHED,
        -> extended.statusComplete
        ControlResultStatus.CONFIRMATION_REQUIRED,
        ControlResultStatus.AMBIGUOUS_APP,
        ControlResultStatus.NEEDS_FOREGROUND_INTERACTION,
        ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE,
        ControlResultStatus.PERMISSION_REQUIRED,
        -> extended.statusAmber
        ControlResultStatus.SERVICE_DISABLED,
        ControlResultStatus.SERVICE_NOT_CONNECTED,
        ControlResultStatus.COMMAND_DISABLED,
        -> extended.statusOffline
        ControlResultStatus.APP_NOT_INSTALLED,
        ControlResultStatus.APP_DISABLED,
        ControlResultStatus.NO_LAUNCHABLE_ACTIVITY,
        ControlResultStatus.INVALID_APP_NAME,
        ControlResultStatus.LAUNCH_FAILED,
        ControlResultStatus.UNSUPPORTED_API,
        ControlResultStatus.UNSUPPORTED_ACTION,
        ControlResultStatus.COMMAND_NOT_FOUND,
        ControlResultStatus.EXECUTION_FAILED,
        -> extended.statusDanger
    }
}
