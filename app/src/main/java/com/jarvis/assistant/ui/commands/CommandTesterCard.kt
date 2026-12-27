package com.jarvis.assistant.ui.commands

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.domain.model.CommandMatch
import com.jarvis.assistant.domain.model.InterpretationResult

private val TESTER_EXAMPLES = listOf(
    "Please launch Spotify",
    "Lock my phone",
    "Turn off the screen",
    "Power off the phone",
    "Open WhatsApp",
)

@Composable
fun CommandTesterCard(
    state: CommandTesterState,
    onToggleExpanded: () -> Unit,
    onInputChanged: (String) -> Unit,
    onAnalyze: () -> Unit,
    onSelectExample: (String) -> Unit,
    onExecute: () -> Unit,
    onSelectAmbiguousApp: (String) -> Unit,
    onOpenConsent: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended

    HudPanel(
        accentBorder = true,
        showCornerTicks = true,
        modifier = modifier.testTag("command_tester_card"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded)
                .padding(vertical = 2.dp)
                .testTag("tester_toggle_header"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Psychology,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                HudSectionHeader(
                    title = stringResource(R.string.tester_title),
                    modifier = Modifier.weight(1f),
                )
            }
            Icon(
                imageVector = if (state.isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = stringResource(R.string.tester_title),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }

        AnimatedVisibility(visible = state.isExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Honest non-microphone notice
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, extended.statusOffline.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tester_simulation_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MicOff,
                            contentDescription = null,
                            tint = extended.statusOffline,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.tester_simulation_banner),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Input field
                OutlinedTextField(
                    value = state.inputText,
                    onValueChange = onInputChanged,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.tester_input_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = extended.panelStroke,
                        focusedContainerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.75f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tester_input_field"),
                )

                // Quick-tap example chips
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.tester_examples_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.textMuted,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TESTER_EXAMPLES.forEachIndexed { idx, phrase ->
                            SuggestionChip(
                                onClick = { onSelectExample(phrase) },
                                label = {
                                    Text(
                                        text = phrase,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                    )
                                },
                                shape = MaterialTheme.shapes.small,
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    labelColor = MaterialTheme.colorScheme.onSurface,
                                ),
                                border = BorderStroke(1.dp, extended.panelStroke),
                                modifier = Modifier.testTag("tester_example_$idx"),
                            )
                        }
                    }
                }

                // Action buttons (Analyze never auto-executes)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onAnalyze,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tester_analyze_button"),
                    ) {
                        Text(text = stringResource(R.string.tester_analyze_button))
                    }
                    OutlinedButton(
                        onClick = onClear,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, extended.panelStroke),
                        modifier = Modifier
                            .weight(0.6f)
                            .testTag("tester_clear_button"),
                    ) {
                        Text(text = stringResource(R.string.tester_cancel_button))
                    }
                }

                // Structured interpretation result panel
                state.result?.let { result ->
                    InterpretationResultPanel(result = result)

                    // Action preview & explicit Execute trigger (disabled for fuzzy/ambiguous/CUSTOM/no-match)
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, extended.panelStroke),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tester_action_preview"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            HudSectionHeader(
                                title = stringResource(R.string.tester_action_preview_title),
                                trailingLabel = if (state.canExecute) "READY" else "BLOCKED",
                            )
                            state.executionDisabledReason?.let { reason ->
                                Text(
                                    text = reason,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = extended.statusAmber,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = onExecute,
                                    enabled = state.canExecute && !state.isExecuting,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("tester_execute_button"),
                                ) {
                                    Text(
                                        text = if (state.isExecuting) "Executing…" else stringResource(R.string.tester_execute_button),
                                    )
                                }
                            }
                        }
                    }
                }

                // Real execution result panel
                state.executionResult?.let { execResult ->
                    ExecutionResultPanel(
                        result = execResult,
                        onSelectAmbiguousApp = onSelectAmbiguousApp,
                        onOpenConsent = onOpenConsent,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExecutionResultPanel(
    result: com.jarvis.assistant.device.control.ControlResult,
    onSelectAmbiguousApp: (String) -> Unit,
    onOpenConsent: () -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    val accent = when {
        result.status.isSuccess -> extended.statusComplete
        result.status == com.jarvis.assistant.device.control.ControlResultStatus.SERVICE_DISABLED ||
            result.status == com.jarvis.assistant.device.control.ControlResultStatus.SERVICE_NOT_CONNECTED ||
            result.status == com.jarvis.assistant.device.control.ControlResultStatus.AMBIGUOUS_APP ||
            result.status == com.jarvis.assistant.device.control.ControlResultStatus.NEEDS_FOREGROUND_INTERACTION ||
            result.status == com.jarvis.assistant.device.control.ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE ||
            result.status == com.jarvis.assistant.device.control.ControlResultStatus.CONFIRMATION_REQUIRED -> extended.statusAmber
        else -> extended.statusDanger
    }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tester_execution_result_panel"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.tester_execution_result_title),
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
                StatusPill(
                    label = result.status.label.uppercase(),
                    accentColor = accent,
                    showIndicatorDot = true,
                    modifier = Modifier.testTag("tester_execution_status_pill"),
                )
            }
            Text(
                text = result.explanation,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            // Ambiguous app disambiguation choices
            if (result.status == com.jarvis.assistant.device.control.ControlResultStatus.AMBIGUOUS_APP &&
                result.ambiguousApps.isNotEmpty()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    result.ambiguousApps.forEach { app ->
                        OutlinedButton(
                            onClick = { onSelectAmbiguousApp(app.packageName) },
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, extended.cyanStroke),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text = "${app.label} (${app.packageName})")
                        }
                    }
                }
            }

            // Permission guidance CTA when Accessibility is disabled/disconnected
            if (result.status == com.jarvis.assistant.device.control.ControlResultStatus.SERVICE_DISABLED ||
                result.status == com.jarvis.assistant.device.control.ControlResultStatus.SERVICE_NOT_CONNECTED
            ) {
                OutlinedButton(
                    onClick = onOpenConsent,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, extended.goldMuted),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tester_open_consent_button"),
                ) {
                    Text(text = stringResource(R.string.tester_open_settings_guidance))
                }
            }
        }
    }
}

@Composable
private fun InterpretationResultPanel(result: InterpretationResult) {
    val extended = JarvisThemeTokens.extended

    val (badgeLabel, badgeColor) = when (result) {
        is InterpretationResult.ConfirmedMatch -> "CONFIRMED MATCH" to extended.statusComplete
        is InterpretationResult.Suggestion -> "SUGGESTION" to extended.statusAmber
        is InterpretationResult.Ambiguous -> "AMBIGUOUS" to extended.statusAmber
        is InterpretationResult.DynamicIntent -> "DYNAMIC INTENT" to MaterialTheme.colorScheme.secondary
        is InterpretationResult.NoMatch -> "NO MATCH" to extended.statusOffline
        is InterpretationResult.InvalidInput -> "INVALID INPUT" to extended.statusDanger
    }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.8f),
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tester_result_panel"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    label = badgeLabel,
                    accentColor = badgeColor,
                    showIndicatorDot = true,
                    modifier = Modifier.testTag("tester_result_status"),
                )
                Text(
                    text = "NO ACTION EXECUTED",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }

            if (result.normalizedInput.isNotBlank()) {
                KeyValueRow(
                    label = "Normalized",
                    value = "\"${result.normalizedInput}\"",
                    valueColor = MaterialTheme.colorScheme.primary,
                    showDivider = true,
                )
            }

            when (result) {
                is InterpretationResult.ConfirmedMatch -> {
                    MatchDetailSection(match = result.match, accent = badgeColor)
                }

                is InterpretationResult.Suggestion -> {
                    Text(
                        text = result.explanation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = extended.statusAmber,
                    )
                    ConfirmationRequiredBanner()
                    MatchDetailSection(match = result.candidate, accent = badgeColor)
                }

                is InterpretationResult.Ambiguous -> {
                    Text(
                        text = result.explanation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = extended.statusAmber,
                    )
                    ConfirmationRequiredBanner(label = "CLARIFICATION REQUIRED")
                    result.candidates.forEach { candidate ->
                        CandidateRowCard(candidate = candidate)
                    }
                }

                is InterpretationResult.DynamicIntent -> {
                    KeyValueRow(
                        label = "Action Type",
                        value = result.actionType.name,
                    )
                    KeyValueRow(
                        label = "Requested App",
                        value = result.requestedAppName,
                        valueColor = MaterialTheme.colorScheme.secondary,
                    )
                    KeyValueRow(
                        label = "Resolution",
                        value = result.resolutionStatus.label,
                        valueColor = extended.goldAccent,
                        showDivider = false,
                    )
                    Text(
                        text = result.explanation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is InterpretationResult.NoMatch -> {
                    Text(
                        text = result.explanation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is InterpretationResult.InvalidInput -> {
                    Text(
                        text = result.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = extended.statusDanger,
                    )
                }
            }
        }
    }
}

@Composable
private fun MatchDetailSection(
    match: CommandMatch,
    accent: Color,
) {
    val extended = JarvisThemeTokens.extended
    Column {
        KeyValueRow(
            label = "Intent ID",
            value = match.intentId,
            valueColor = accent,
        )
        KeyValueRow(
            label = "Display Name",
            value = match.displayName,
        )
        KeyValueRow(
            label = "Action Type",
            value = match.actionType.name,
        )
        KeyValueRow(
            label = "Matched Alias",
            value = "\"${match.matchedAlias}\"",
        )
        KeyValueRow(
            label = "Strategy",
            value = match.strategy.label,
        )
        KeyValueRow(
            label = "Confidence",
            value = "${match.confidence.label} (${(match.similarityScore * 100).toInt()}%)",
            valueColor = accent,
            showDivider = match.requiresConfirmation,
        )
        if (match.requiresConfirmation) {
            Spacer(modifier = Modifier.height(6.dp))
            ConfirmationRequiredBanner(
                label = "CONFIRMATION REQUIRED",
                accent = extended.goldAccent,
            )
        }
    }
}

@Composable
private fun CandidateRowCard(candidate: CommandMatch) {
    val extended = JarvisThemeTokens.extended
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, extended.panelStroke),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = candidate.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                StatusPill(
                    label = "${(candidate.similarityScore * 100).toInt()}%",
                    accentColor = extended.statusAmber,
                )
            }
            Text(
                text = "${candidate.intentId} • ${candidate.actionType.name}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
            )
            if (candidate.requiresConfirmation) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Manual confirmation required",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.goldAccent,
                )
            }
        }
    }
}

@Composable
private fun ConfirmationRequiredBanner(
    label: String = "USER CONFIRMATION REQUIRED",
    accent: Color = JarvisThemeTokens.extended.goldAccent,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Shield,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
            )
        }
    }
}
