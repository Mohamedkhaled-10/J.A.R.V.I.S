package com.jarvis.assistant.ui.commands

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.jarvis.assistant.core.common.AliasNormalizer
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CommandEditorSheet(
    state: CommandEditorState,
    onUpdate: ((CommandEditorState) -> CommandEditorState) -> Unit,
    onAddAlias: () -> Unit,
    onRemoveAlias: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val extended = JarvisThemeTokens.extended

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.testTag("command_editor_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = if (state.isEditing) "EDIT COMMAND" else "NEW COMMAND",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )

            if (state.validationError != null) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = extended.statusDanger.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, extended.statusDanger.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_validation_error"),
                ) {
                    Text(
                        text = state.validationError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = extended.statusDanger,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            OutlinedTextField(
                value = state.displayName,
                onValueChange = { value -> onUpdate { it.copy(displayName = value) } },
                label = { Text("Command Name *") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_name_input"),
            )

            OutlinedTextField(
                value = state.intentId,
                onValueChange = { value ->
                    if (!state.isBuiltIn) {
                        onUpdate { it.copy(intentId = value.uppercase().replace(" ", "_")) }
                    }
                },
                label = {
                    Text(if (state.isBuiltIn) "Intent ID (Locked for built-in)" else "Unique Intent ID *")
                },
                supportingText = {
                    Text(
                        text = "Uppercase letters, digits, underscores (e.g. OPEN_CAMERA)",
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
                enabled = !state.isBuiltIn,
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_intent_input"),
            )

            OutlinedTextField(
                value = state.description,
                onValueChange = { value -> onUpdate { it.copy(description = value) } },
                label = { Text("Description") },
                minLines = 2,
                maxLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_description_input"),
            )

            // Category selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HudSectionHeader(title = "CATEGORY")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CommandCategory.entries.forEach { category ->
                        FilterChip(
                            selected = state.category == category,
                            onClick = { onUpdate { it.copy(category = category) } },
                            label = {
                                Text(
                                    text = category.title.uppercase(),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.primary,
                            ),
                            modifier = Modifier.testTag("editor_category_${category.name.lowercase()}"),
                        )
                    }
                }
            }

            // Action type selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HudSectionHeader(title = "ACTION TYPE (METADATA ONLY)")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CommandActionType.entries.forEach { actionType ->
                        FilterChip(
                            selected = state.actionType == actionType,
                            onClick = { onUpdate { it.copy(actionType = actionType) } },
                            label = {
                                Text(
                                    text = actionType.label.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.secondary,
                            ),
                            modifier = Modifier.testTag("editor_action_${actionType.name.lowercase()}"),
                        )
                    }
                }
                Text(
                    text = state.actionType.description,
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }

            // Optional Target App & Package
            OutlinedTextField(
                value = state.targetAppName,
                onValueChange = { value -> onUpdate { it.copy(targetAppName = value) } },
                label = { Text("Target App Name (optional)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_target_app_input"),
            )

            OutlinedTextField(
                value = state.targetPackageName,
                onValueChange = { value -> onUpdate { it.copy(targetPackageName = value) } },
                label = { Text("Android Package Name (optional)") },
                supportingText = {
                    Text(
                        text = "Example: com.spotify.music",
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_package_input"),
            )

            // Aliases builder
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HudSectionHeader(
                    title = "ALIASES *",
                    trailingLabel = "${state.aliases.size} ADDED",
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = state.aliasInput,
                        onValueChange = { value ->
                            onUpdate { it.copy(aliasInput = value, aliasError = null) }
                        },
                        label = { Text(stringResource(R.string.commands_add_alias_hint)) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("editor_alias_input"),
                    )
                    Button(
                        onClick = onAddAlias,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .height(52.dp)
                            .testTag("editor_add_alias_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = stringResource(R.string.commands_add_alias_button),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (state.aliasInput.isNotBlank()) {
                    Text(
                        text = "Normalized: \"${AliasNormalizer.normalize(state.aliasInput)}\"",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                    )
                }
                if (state.aliasError != null) {
                    Text(
                        text = state.aliasError,
                        style = MaterialTheme.typography.bodySmall,
                        color = extended.statusDanger,
                        modifier = Modifier.testTag("editor_alias_error"),
                    )
                }
                if (state.aliases.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        state.aliases.forEach { alias ->
                            InputChip(
                                selected = false,
                                onClick = { onRemoveAlias(alias) },
                                label = {
                                    Text(
                                        text = alias,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "Remove alias $alias",
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                            )
                        }
                    }
                }
            }

            // Enabled / Confirmation switches
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, extended.panelStroke),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Enabled in Registry",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Switch(
                            checked = state.isEnabled,
                            onCheckedChange = { checked -> onUpdate { it.copy(isEnabled = checked) } },
                            modifier = Modifier.testTag("editor_enabled_switch"),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Requires Manual Confirmation",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = "Recommended for sensitive actions like Show Power Menu.",
                                style = MaterialTheme.typography.labelSmall,
                                color = extended.textMuted,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = state.requiresConfirmation,
                            onCheckedChange = { checked ->
                                onUpdate { it.copy(requiresConfirmation = checked) }
                            },
                            modifier = Modifier.testTag("editor_confirmation_switch"),
                        )
                    }
                }
            }

            // Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !state.isSaving,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = stringResource(R.string.commands_cancel))
                }
                Button(
                    onClick = onSave,
                    enabled = !state.isSaving,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_save_button"),
                ) {
                    Text(
                        text = if (state.isSaving) "Saving…" else stringResource(R.string.commands_save),
                    )
                }
            }
        }
    }
}
