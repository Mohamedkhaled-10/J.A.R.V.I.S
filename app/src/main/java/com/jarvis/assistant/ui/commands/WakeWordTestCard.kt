package com.jarvis.assistant.ui.commands

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.speech.permissions.AndroidMicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import com.jarvis.assistant.wakeword.model.WakeWordState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun WakeWordTestCard(
    state: WakeWordTestUiState,
    onToggleExpanded: () -> Unit,
    onLoadModel: () -> Unit,
    onUnloadModel: () -> Unit,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onResetTest: () -> Unit,
    onRefreshStatus: () -> Unit,
    onPermissionDenied: (shouldShowRationale: Boolean) -> Unit,
    onOpenAppSettings: () -> Unit,
    onAppBackgrounded: () -> Unit,
    onContinueToVoiceTest: () -> Unit,
    onToggleDiagnosticsExpanded: () -> Unit = {},
    onSelectDiagnosticAudioSource: (com.jarvis.assistant.wakeword.diagnostic.WakeWordAudioSourceOption) -> Unit = {},
    onSelectDiagnosticMelMode: (com.jarvis.assistant.wakeword.diagnostic.MelExtractionMode) -> Unit = {},
    onSetObservationOnlyMode: (Boolean) -> Unit = {},
    onBuildDiagnosticReport: () -> String = { "" },
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showPermissionRationale by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            onRefreshStatus()
        } else {
            val activity = context.findWakeWordActivity()
            val shouldShowRationale = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    AndroidMicrophonePermissionManager.PERMISSION,
                )
            onPermissionDenied(shouldShowRationale)
        }
    }

    // Strictly foreground-only: immediately stop listening when screen pauses, stops, or leaves composition.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                -> onAppBackgrounded()
                Lifecycle.Event.ON_RESUME -> onRefreshStatus()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onAppBackgrounded()
        }
    }

    val snapshot = state.snapshot
    val isListening = snapshot.state == WakeWordState.LISTENING_FOREGROUND
    val isInitializing = snapshot.state == WakeWordState.INITIALIZING
    val isDetected = snapshot.state == WakeWordState.WAKE_DETECTED
    val isModelMissing = snapshot.state == WakeWordState.MODEL_FILE_MISSING || !snapshot.modelFilePresent
    val stateAccent = wakeWordStateColor(snapshot.state)

    HudPanel(
        accentBorder = isListening || isDetected || snapshot.isModelLoaded,
        showCornerTicks = true,
        modifier = modifier.testTag("wake_word_test_card"),
    ) {
        // Collapsible header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded)
                .padding(vertical = 2.dp)
                .testTag("wake_word_test_toggle_header"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.RecordVoiceOver,
                    contentDescription = null,
                    tint = stateAccent,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                HudSectionHeader(
                    title = stringResource(R.string.wake_word_title),
                    modifier = Modifier.weight(1f),
                )
            }
            Icon(
                imageVector = if (state.isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = stringResource(R.string.wake_word_title),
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
                // Honest foreground-only notice
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = extended.goldSurface.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, extended.goldMuted.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wake_word_foreground_banner"),
                ) {
                    Text(
                        text = stringResource(R.string.wake_word_foreground_banner),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.goldAccent,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }

                // Missing model clear instruction panel
                if (isModelMissing) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = extended.statusAmber.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, extended.statusAmber.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("wake_word_model_missing_banner"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.WarningAmber,
                                    contentDescription = null,
                                    tint = extended.statusAmber,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.wake_word_model_missing_title),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extended.statusAmber,
                                )
                            }
                            Text(
                                text = stringResource(R.string.wake_word_model_missing_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                // Status & Telemetry panel
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, extended.panelStroke),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "ENGINE STATE",
                                style = MaterialTheme.typography.labelSmall,
                                color = extended.textMuted,
                            )
                            StatusPill(
                                label = snapshot.state.displayLabel,
                                accentColor = stateAccent,
                                showIndicatorDot = true,
                                modifier = Modifier.testTag("wake_word_state_pill"),
                            )
                        }
                        KeyValueRow(
                            label = "Wake Phrase",
                            value = "\"${snapshot.config.phrase}\" (${snapshot.config.language})",
                            valueColor = MaterialTheme.colorScheme.primary,
                        )
                        KeyValueRow(
                            label = "Model Status",
                            value = "${snapshot.modelStatusLabel} (${snapshot.config.modelFileName})",
                            valueColor = when {
                                snapshot.isModelLoaded -> extended.statusComplete
                                isModelMissing -> extended.statusAmber
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        KeyValueRow(
                            label = "Microphone Owner",
                            value = if (snapshot.isMicOwnedByWakeWord) "WAKE WORD (ACTIVE)" else "RELEASED",
                            valueColor = if (snapshot.isMicOwnedByWakeWord) MaterialTheme.colorScheme.primary else extended.statusOffline,
                        )
                        KeyValueRow(
                            label = "Session Duration",
                            value = formatWakeDuration(snapshot.sessionDurationMs),
                        )
                        KeyValueRow(
                            label = "Detection Count",
                            value = snapshot.detectionCount.toString(),
                        )
                        val lastEvent = snapshot.lastEvent
                        KeyValueRow(
                            label = "Threshold / Debounce",
                            value = "${formatScore(snapshot.config.threshold)} / ${snapshot.config.debounceMs} ms",
                            showDivider = lastEvent != null,
                        )
                        if (lastEvent != null) {
                            KeyValueRow(
                                label = "Last Detection",
                                value = formatWakeTimestamp(lastEvent.timestampMs),
                                valueColor = extended.statusComplete,
                            )
                            KeyValueRow(
                                label = "Raw Model Score",
                                value = "${formatScore(lastEvent.score)} (raw, uncalibrated)",
                                valueColor = MaterialTheme.colorScheme.secondary,
                                showDivider = false,
                            )
                        }
                    }
                }

                // Subtle state-driven orb indicator (no random/fake waveforms)
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f),
                    border = BorderStroke(
                        1.dp,
                        when {
                            isDetected -> extended.statusComplete
                            isListening -> MaterialTheme.colorScheme.primary
                            else -> extended.panelStroke
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        StateDrivenWakeOrb(
                            state = snapshot.state,
                            accentColor = stateAccent,
                            modifier = Modifier.size(44.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when (snapshot.state) {
                                    WakeWordState.LISTENING_FOREGROUND -> "Listening locally for \"Jarvis\"…"
                                    WakeWordState.WAKE_DETECTED -> "Detection confirmed • Microphone released"
                                    WakeWordState.MODEL_FILE_MISSING -> "Awaiting manual jarvis.onnx asset"
                                    WakeWordState.READY -> "Model validated • Ready for foreground test"
                                    WakeWordState.INITIALIZING -> "Validating ONNX tensor metadata…"
                                    WakeWordState.ERROR -> "Wake word engine encountered an error"
                                    else -> "Foreground wake word engine idle"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (snapshot.lastEvent != null) {
                                    stringResource(R.string.wake_word_raw_score_note)
                                } else {
                                    "Expected input ${WakeWordConfiguration.EXPECTED_INPUT_SHAPE.toList()} -> ${WakeWordConfiguration.EXPECTED_OUTPUT_SHAPE.toList()}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = extended.textMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Visual greeting banner on detection (NO spoken TTS, NO auto execution, NEVER shown in observation-only mode)
                if (!state.diagnostics.observationOnlyMode && (snapshot.greetingVisible || isDetected)) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = extended.statusComplete.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, extended.statusComplete.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("wake_word_greeting_panel"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircle,
                                    contentDescription = null,
                                    tint = extended.statusComplete,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.wake_word_detected_title),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = extended.statusComplete,
                                )
                            }
                            Text(
                                text = stringResource(R.string.wake_word_detected_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.wake_word_detected_greeting),
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            Text(
                                text = stringResource(R.string.wake_word_detected_note),
                                style = MaterialTheme.typography.labelSmall,
                                color = extended.textMuted,
                            )
                            Button(
                                onClick = onContinueToVoiceTest,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("wake_word_continue_voice_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Mic,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.wake_word_continue_voice_test))
                            }
                        }
                    }
                }

                // Error banner
                snapshot.lastError?.let { error ->
                    if (!isModelMissing) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = extended.statusDanger.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, extended.statusDanger.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("wake_word_error_banner"),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "${error.code.label.uppercase()}: ${error.message}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = extended.statusDanger,
                                )
                                if (snapshot.permissionStatus == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
                                    OutlinedButton(
                                        onClick = onOpenAppSettings,
                                        shape = MaterialTheme.shapes.small,
                                        border = BorderStroke(1.dp, extended.goldMuted),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("wake_word_open_settings_button"),
                                    ) {
                                        Text(stringResource(R.string.voice_test_open_app_settings))
                                    }
                                }
                            }
                        }
                    }
                }

                // Primary control row 1: Load / Unload
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onLoadModel,
                        enabled = !snapshot.isModelLoaded && !isInitializing && !isListening,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("wake_word_load_model_button"),
                    ) {
                        if (isInitializing) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = if (isInitializing) "Validating…" else stringResource(R.string.wake_word_load_model),
                            maxLines = 1,
                        )
                    }
                    OutlinedButton(
                        onClick = onUnloadModel,
                        enabled = snapshot.isModelLoaded && !isInitializing,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, extended.panelStroke),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("wake_word_unload_model_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.wake_word_unload),
                            maxLines = 1,
                        )
                    }
                }

                // Primary control row 2: Start / Stop + Reset
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isListening) {
                        Button(
                            onClick = onStopListening,
                            colors = ButtonDefaults.buttonColors(containerColor = extended.statusDanger),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("wake_word_stop_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Stop,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.wake_word_stop),
                                maxLines = 1,
                            )
                        }
                    } else {
                        Button(
                            onClick = {
                                if (snapshot.permissionStatus != MicrophonePermissionStatus.GRANTED) {
                                    showPermissionRationale = true
                                } else {
                                    onStartListening()
                                }
                            },
                            enabled = snapshot.isModelLoaded && !isInitializing,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("wake_word_start_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.wake_word_start),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onResetTest,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, extended.panelStroke),
                        modifier = Modifier
                            .weight(0.75f)
                            .testTag("wake_word_reset_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.wake_word_reset),
                            maxLines = 1,
                        )
                    }
                }

                // Collapsible Wake Word Diagnostic panel (raw scores, audio, warm-up, stages, errors)
                WakeWordDiagnosticPanel(
                    diagnostics = state.diagnostics,
                    permissionStatus = snapshot.permissionStatus,
                    isExpanded = state.isDiagnosticsExpanded,
                    isListening = isListening,
                    onToggleExpanded = onToggleDiagnosticsExpanded,
                    onSelectAudioSource = onSelectDiagnosticAudioSource,
                    onSelectMelMode = onSelectDiagnosticMelMode,
                    onSetObservationOnlyMode = onSetObservationOnlyMode,
                    onBuildExportReport = onBuildDiagnosticReport,
                )
            }
        }
    }

    if (showPermissionRationale) {
        AlertDialog(
            onDismissRequest = { showPermissionRationale = false },
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier.testTag("wake_word_mic_rationale_dialog"),
            title = {
                Text(
                    text = stringResource(R.string.mic_rationale_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.mic_rationale_primary),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.wake_word_mic_rationale_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPermissionRationale = false
                        if (snapshot.permissionStatus == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
                            onOpenAppSettings()
                        } else {
                            permissionLauncher.launch(AndroidMicrophonePermissionManager.PERMISSION)
                        }
                    },
                    modifier = Modifier.testTag("wake_word_rationale_confirm_button"),
                ) {
                    Text(
                        text = if (snapshot.permissionStatus == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
                            stringResource(R.string.voice_test_open_app_settings)
                        } else {
                            stringResource(R.string.mic_rationale_allow)
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showPermissionRationale = false },
                    modifier = Modifier.testTag("wake_word_rationale_cancel_button"),
                ) {
                    Text(stringResource(R.string.mic_rationale_deny))
                }
            },
        )
    }
}

@Composable
private fun StateDrivenWakeOrb(
    state: WakeWordState,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val isListening = state == WakeWordState.LISTENING_FOREGROUND
    val ringScale = if (isListening) {
        val infiniteTransition = rememberInfiniteTransition(label = "wake_orb_pulse")
        val pulse by infiniteTransition.animateFloat(
            initialValue = 0.72f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "wake_orb_radius",
        )
        pulse
    } else {
        0.78f
    }

    Canvas(modifier = modifier) {
        val radius = size.minDimension / 2f
        drawCircle(
            color = accentColor.copy(alpha = if (isListening) 0.22f else 0.12f),
            radius = radius * ringScale,
        )
        drawCircle(
            color = accentColor.copy(alpha = if (isListening) 0.85f else 0.45f),
            radius = radius * 0.78f,
            style = Stroke(width = 2.dp.toPx()),
        )
        drawCircle(
            color = accentColor,
            radius = radius * 0.34f,
        )
    }
}

@Composable
private fun wakeWordStateColor(state: WakeWordState): Color {
    val extended = JarvisThemeTokens.extended
    return when (state) {
        WakeWordState.READY,
        WakeWordState.WAKE_DETECTED,
        -> extended.statusComplete
        WakeWordState.LISTENING_FOREGROUND -> MaterialTheme.colorScheme.primary
        WakeWordState.INITIALIZING,
        WakeWordState.STARTING,
        WakeWordState.STOPPING,
        WakeWordState.COOLDOWN,
        WakeWordState.MODEL_FILE_MISSING,
        -> extended.statusAmber
        WakeWordState.ERROR -> extended.statusDanger
        WakeWordState.NOT_INITIALIZED,
        WakeWordState.STOPPED,
        -> extended.statusOffline
    }
}

private fun formatWakeDuration(ms: Long): String {
    val totalSec = (ms / 1_000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

private fun formatScore(value: Float): String = String.format(Locale.US, "%.2f", value)

private fun formatWakeTimestamp(timestampMs: Long): String {
    val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    return fmt.format(Date(timestampMs))
}

private fun Context.findWakeWordActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
