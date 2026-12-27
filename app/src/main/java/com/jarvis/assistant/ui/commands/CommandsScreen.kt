package com.jarvis.assistant.ui.commands

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SettingsSuggest
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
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
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.repository.CommandRepository
import kotlinx.coroutines.launch

@Composable
fun CommandsScreen(
    commandRepository: CommandRepository,
    commandInterpreter: com.jarvis.assistant.domain.interpreter.CommandInterpreter =
        com.jarvis.assistant.domain.interpreter.CommandInterpreter(commandRepository),
    executionCoordinator: com.jarvis.assistant.device.control.CommandExecutionCoordinator? = null,
    deviceActionExecutor: com.jarvis.assistant.device.control.DeviceActionExecutor? = null,
    speechRecognitionEngine: com.jarvis.assistant.speech.engine.SpeechRecognitionEngine? = null,
    wakeWordDetectionEngine: com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine? = null,
    modifier: Modifier = Modifier,
    viewModel: CommandsViewModel = viewModel(
        factory = CommandsViewModel.factory(
            repository = commandRepository,
            interpreter = commandInterpreter,
            executionCoordinator = executionCoordinator,
            deviceActionExecutor = deviceActionExecutor,
            speechRecognitionEngine = speechRecognitionEngine,
            wakeWordDetectionEngine = wakeWordDetectionEngine,
        ),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = JarvisThemeTokens.extended
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val currentOnResumed by rememberUpdatedState(viewModel::onCommandsHostResumed)
    val currentOnBackgrounded by rememberUpdatedState(viewModel::onCommandsHostBackgrounded)

    // Single screen-level Activity lifecycle observer: LazyColumn item scrolling/disposal NEVER
    // triggers onAppBackgrounded() or duplicate grammar refreshes.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                -> currentOnBackgrounded()
                Lifecycle.Event.ON_RESUME -> currentOnResumed()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            currentOnBackgrounded()
        }
    }

    val voiceTestItemIndex = 2 + if (wakeWordDetectionEngine != null) 1 else 0

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .testTag("commands_screen_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "commands_header") {
                ScreenTitleHeader(
                    title = stringResource(R.string.commands_screen_title),
                    subtitle = stringResource(R.string.commands_screen_subtitle),
                    badgeLabel = "${uiState.summary.totalCommands} TOTAL",
                    badgeColor = MaterialTheme.colorScheme.primary,
                )
            }

            // Honest metadata-only notice
            item(key = "commands_metadata_notice") {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = extended.goldSurface.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, extended.goldMuted.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = extended.goldAccent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.commands_metadata_notice),
                            style = MaterialTheme.typography.labelSmall,
                            color = extended.goldAccent,
                        )
                    }
                }
            }

            // Phase 06 Foreground Wake Word Test (openWakeWord) — scoped state collection
            if (wakeWordDetectionEngine != null) {
                item(key = "wake_word_test_card") {
                    val wakeWordTestState by viewModel.wakeWordTestState.collectAsStateWithLifecycle()
                    WakeWordTestCard(
                        state = wakeWordTestState,
                        onToggleExpanded = viewModel::toggleWakeWordTestExpanded,
                        onLoadModel = viewModel::loadWakeWordModel,
                        onUnloadModel = viewModel::unloadWakeWordModel,
                        onStartListening = viewModel::startWakeWordListening,
                        onStopListening = viewModel::stopWakeWordListening,
                        onResetTest = viewModel::resetWakeWordTest,
                        onRefreshStatus = viewModel::refreshWakeWordStatus,
                        onPermissionDenied = viewModel::recordWakeWordPermissionDenial,
                        onOpenAppSettings = viewModel::openWakeWordPermissionSettings,
                        onContinueToVoiceTest = {
                            viewModel.continueFromWakeWordToVoiceTest()
                            if (speechRecognitionEngine != null) {
                                scope.launch {
                                    listState.animateScrollToItem(index = voiceTestItemIndex)
                                }
                            }
                        },
                        onToggleDiagnosticsExpanded = viewModel::toggleWakeWordDiagnosticsExpanded,
                        onSelectDiagnosticAudioSource = viewModel::selectWakeWordAudioSource,
                        onSelectDiagnosticMelMode = viewModel::selectWakeWordMelExtractionMode,
                        onSetObservationOnlyMode = viewModel::setWakeWordObservationOnlyMode,
                        onBuildDiagnosticReport = viewModel::buildWakeWordDiagnosticReport,
                    )
                }
            }

            // Phase 05 Foreground Offline Voice Test (Vosk) — scoped state collection
            if (speechRecognitionEngine != null) {
                item(key = "voice_test_card") {
                    val voiceTestState by viewModel.voiceTestState.collectAsStateWithLifecycle()
                    VoiceTestCard(
                        state = voiceTestState,
                        onToggleExpanded = viewModel::toggleVoiceTestExpanded,
                        onLoadModel = viewModel::loadVoiceModel,
                        onUnloadModel = viewModel::unloadVoiceModel,
                        onStartListening = viewModel::startVoiceListening,
                        onStopListening = viewModel::stopVoiceListening,
                        onCancelListening = viewModel::cancelVoiceListening,
                        onClearTranscript = viewModel::clearVoiceTranscript,
                        onAnalyzeTranscript = viewModel::analyzeVoiceTranscript,
                        onRefreshPermission = viewModel::refreshVoicePermission,
                        onPermissionDenied = viewModel::recordVoicePermissionDenial,
                        onOpenAppSettings = viewModel::openVoicePermissionSettings,
                    )
                }
            }

            // Local Text-Based Command Intelligence Tester with Manual Execution
            item(key = "command_tester_card") {
                CommandTesterCard(
                    state = uiState.testerState,
                    onToggleExpanded = viewModel::toggleTesterExpanded,
                    onInputChanged = viewModel::onTesterInputChanged,
                    onAnalyze = { viewModel.analyzeTesterInput() },
                    onSelectExample = { example -> viewModel.analyzeTesterInput(example) },
                    onExecute = { viewModel.requestExecuteTester() },
                    onSelectAmbiguousApp = { pkg -> viewModel.requestExecuteTester(selectedPackageOverride = pkg) },
                    onOpenConsent = viewModel::openTesterConsent,
                    onClear = viewModel::clearTester,
                )
            }

            // Feedback / Error banner
            if (uiState.feedbackMessage != null || uiState.errorMessage != null) {
                item(key = "commands_feedback_banner_item") {
                    val isError = uiState.errorMessage != null
                    val message = uiState.errorMessage ?: uiState.feedbackMessage.orEmpty()
                    val accent = if (isError) extended.statusDanger else extended.statusComplete
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = accent.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(if (isError) "commands_error_banner" else "commands_feedback_banner"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = accent,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = viewModel::dismissFeedback) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss message",
                                    tint = accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Search input
            item(key = "commands_search_input_item") {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = viewModel::onSearchQueryChanged,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.commands_search_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { viewModel.onSearchQueryChanged("") },
                                modifier = Modifier.testTag("commands_search_clear"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.commands_clear_search),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = extended.panelStroke,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("commands_search_input"),
                )
            }

            // Category filter tabs (All, System, Applications, Media, General)
            item(key = "commands_category_filters_item") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CommandFilterChip(
                        label = stringResource(R.string.commands_category_all),
                        selected = uiState.selectedCategory == null,
                        onClick = { viewModel.selectCategory(null) },
                        modifier = Modifier.testTag("commands_filter_all"),
                    )
                    uiState.categories.forEach { category ->
                        CommandFilterChip(
                            label = category.pluralTitle,
                            selected = uiState.selectedCategory == category,
                            onClick = { viewModel.selectCategory(category) },
                            modifier = Modifier.testTag("commands_filter_${category.name.lowercase()}"),
                        )
                    }
                }
            }

            // Compact summary strip
            item(key = "commands_summary_strip_item") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusPill(
                        label = "ALIASES ${uiState.summary.totalAliases}",
                        accentColor = MaterialTheme.colorScheme.secondary,
                    )
                    StatusPill(
                        label = "ON ${uiState.summary.enabledCommands}",
                        accentColor = extended.statusComplete,
                    )
                    StatusPill(
                        label = "OFF ${uiState.summary.disabledCommands}",
                        accentColor = extended.statusOffline,
                    )
                }
            }

            // Content states
            if (uiState.isLoading) {
                item(key = "commands_loading_item") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
            } else if (uiState.commands.isEmpty()) {
                item(key = "commands_empty_item") {
                    val isDbEmpty = uiState.summary.totalCommands == 0
                    HudPanel(
                        accentBorder = true,
                        showCornerTicks = true,
                        modifier = Modifier.testTag("commands_empty_state"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Terminal,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(36.dp),
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(
                                    if (isDbEmpty) R.string.commands_empty_db_title else R.string.commands_empty_title,
                                ),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(
                                    if (isDbEmpty) R.string.commands_empty_db_body else R.string.commands_empty_body,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                items(uiState.commands, key = { it.id }) { command ->
                    CommandListCard(
                        command = command,
                        onClick = { viewModel.openCommandDetail(command) },
                        onToggleEnabled = { enabled -> viewModel.toggleCommandEnabled(command, enabled) },
                    )
                }
            }
        }

        // Primary Add Command Floating Action Button
        FloatingActionButton(
            onClick = viewModel::openCreateEditor,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 18.dp, bottom = 18.dp)
                .testTag("commands_add_fab"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = stringResource(R.string.commands_add_button),
            )
        }
    }

    // Command Detail Bottom Sheet
    uiState.detailCommand?.let { command ->
        CommandDetailSheet(
            command = command,
            onDismiss = viewModel::dismissCommandDetail,
            onEdit = { viewModel.openEditEditor(command) },
            onDelete = { viewModel.requestDeleteCommand(command) },
            onToggleEnabled = { enabled -> viewModel.toggleCommandEnabled(command, enabled) },
        )
    }

    // Add / Edit Bottom Sheet
    uiState.editorState?.let { editorState ->
        CommandEditorSheet(
            state = editorState,
            onUpdate = viewModel::updateEditor,
            onAddAlias = viewModel::addAliasToEditor,
            onRemoveAlias = viewModel::removeAliasFromEditor,
            onSave = viewModel::saveEditor,
            onDismiss = viewModel::dismissEditor,
        )
    }

    // Delete Confirmation Dialog (custom commands only)
    uiState.deleteCandidate?.let { candidate ->
        AlertDialog(
            onDismissRequest = viewModel::dismissDeleteDialog,
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    text = stringResource(R.string.commands_delete_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Text(
                    text = stringResource(
                        R.string.commands_delete_body,
                        candidate.displayName,
                        candidate.aliases.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::confirmDeleteCommand,
                    colors = ButtonDefaults.textButtonColors(contentColor = extended.statusDanger),
                    modifier = Modifier.testTag("delete_dialog_confirm"),
                ) {
                    Text(stringResource(R.string.commands_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissDeleteDialog,
                    modifier = Modifier.testTag("delete_dialog_cancel"),
                ) {
                    Text(stringResource(R.string.commands_cancel))
                }
            },
        )
    }

    // Explicit Dangerous Action Confirmation Dialog (always shown for SHOW_POWER_MENU)
    uiState.testerState.pendingConfirmation?.let { prompt ->
        AlertDialog(
            onDismissRequest = viewModel::dismissTesterConfirmation,
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    text = prompt.title,
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Text(
                    text = prompt.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::confirmTesterExecution,
                    colors = ButtonDefaults.textButtonColors(contentColor = extended.goldAccent),
                    modifier = Modifier.testTag("tester_confirm_dialog_confirm"),
                ) {
                    Text(prompt.confirmLabel)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissTesterConfirmation,
                    modifier = Modifier.testTag("tester_confirm_dialog_cancel"),
                ) {
                    Text(prompt.cancelLabel)
                }
            },
        )
    }

    if (uiState.testerState.showAccessibilityConsent) {
        com.jarvis.assistant.ui.settings.AccessibilityConsentDialog(
            onConsentAndOpenSettings = {
                com.jarvis.assistant.ui.settings.openAndroidAccessibilitySettings(context)
                viewModel.dismissTesterConsent()
            },
            onDismiss = viewModel::dismissTesterConsent,
        )
    }
}

@Composable
private fun CommandFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    FilterChip(
        selected = selected,
        onClick = onClick,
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
private fun CommandListCard(
    command: CommandItem,
    onClick: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    val categoryIcon: ImageVector = when (command.category) {
        CommandCategory.SYSTEM -> Icons.Outlined.SettingsSuggest
        CommandCategory.APPLICATION -> Icons.Outlined.Apps
        CommandCategory.MEDIA -> Icons.Outlined.MusicNote
        CommandCategory.GENERAL -> Icons.Outlined.Extension
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("command_card_${command.intentId.lowercase()}"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (command.isEnabled) 0.78f else 0.45f),
        border = BorderStroke(
            width = 1.dp,
            color = if (command.isEnabled) extended.panelStroke else extended.panelStroke.copy(alpha = 0.45f),
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (command.isEnabled) 0.45f else 0.18f),
                    border = BorderStroke(
                        1.dp,
                        if (command.isEnabled) extended.cyanStroke else extended.panelStroke,
                    ),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = categoryIcon,
                            contentDescription = command.category.title,
                            tint = if (command.isEnabled) MaterialTheme.colorScheme.primary else extended.statusOffline,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = command.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (command.isEnabled) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = command.intentId,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (command.isEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.85f) else extended.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = command.isEnabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("command_toggle_${command.intentId.lowercase()}"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.background,
                        checkedTrackColor = MaterialTheme.colorScheme.primary,
                        uncheckedThumbColor = extended.statusOffline,
                        uncheckedTrackColor = MaterialTheme.colorScheme.background,
                    ),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    label = command.category.title.uppercase(),
                    accentColor = MaterialTheme.colorScheme.secondary,
                )
                StatusPill(
                    label = command.actionType.name,
                    accentColor = extended.statusOffline,
                )
                StatusPill(
                    label = "${command.aliases.size} ALIASES",
                    accentColor = MaterialTheme.colorScheme.primary,
                )
                if (command.isBuiltIn) {
                    StatusPill(
                        label = stringResource(R.string.commands_built_in),
                        accentColor = extended.goldAccent,
                    )
                }
                if (command.requiresConfirmation) {
                    StatusPill(
                        label = "CONFIRM",
                        accentColor = extended.statusAmber,
                    )
                }
            }
        }
    }
}
