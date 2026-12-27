package com.jarvis.assistant.ui.commands

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Psychology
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import com.example.R
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.speech.model.SpeechEngineState
import com.jarvis.assistant.speech.permissions.AndroidMicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import java.util.Locale

@Composable
fun VoiceTestCard(
    state: VoiceTestUiState,
    onToggleExpanded: () -> Unit,
    onLoadModel: () -> Unit,
    onUnloadModel: () -> Unit,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onCancelListening: () -> Unit,
    onClearTranscript: () -> Unit,
    onAnalyzeTranscript: () -> Unit,
    onRefreshPermission: () -> Unit,
    onPermissionDenied: (shouldShowRationale: Boolean) -> Unit,
    onOpenAppSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    val context = LocalContext.current
    var showPermissionRationale by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            onRefreshPermission()
        } else {
            val activity = context.findActivity()
            val shouldShowRationale = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    AndroidMicrophonePermissionManager.PERMISSION,
                )
            onPermissionDenied(shouldShowRationale)
        }
    }

    val snapshot = state.snapshot
    val isListening = snapshot.engineState == SpeechEngineState.LISTENING
    val isLoadingModel = snapshot.engineState == SpeechEngineState.LOADING_MODEL
    val isProcessing = snapshot.engineState == SpeechEngineState.PROCESSING
    val stateAccent = voiceStateColor(snapshot.engineState)

    HudPanel(
        accentBorder = isListening || snapshot.isModelLoaded,
        showCornerTicks = true,
        modifier = modifier.testTag("voice_test_card"),
    ) {
        // Collapsible header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded)
                .padding(vertical = 2.dp)
                .testTag("voice_test_toggle_header"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = if (isListening) Icons.Outlined.Mic else Icons.Outlined.GraphicEq,
                    contentDescription = null,
                    tint = stateAccent,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                HudSectionHeader(
                    title = stringResource(R.string.voice_test_title),
                    modifier = Modifier.weight(1f),
                )
            }
            Icon(
                imageVector = if (state.isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = stringResource(R.string.voice_test_title),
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
                        .testTag("voice_test_foreground_banner"),
                ) {
                    Text(
                        text = stringResource(R.string.voice_test_foreground_banner),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.goldAccent,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }

                // Model & Permission status rows
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, extended.panelStroke),
                    modifier = Modifier.fillMaxWidth(),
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
                                text = "ENGINE STATE",
                                style = MaterialTheme.typography.labelSmall,
                                color = extended.textMuted,
                            )
                            StatusPill(
                                label = snapshot.engineState.displayLabel,
                                accentColor = stateAccent,
                                showIndicatorDot = true,
                                modifier = Modifier.testTag("voice_engine_state_pill"),
                            )
                        }
                        KeyValueRow(
                            label = "Model",
                            value = snapshot.modelId,
                            valueColor = MaterialTheme.colorScheme.primary,
                        )
                        KeyValueRow(
                            label = "Assets Bundled",
                            value = if (snapshot.modelAssetsPresent) "PRESENT (OFFLINE)" else "MISSING",
                            valueColor = if (snapshot.modelAssetsPresent) extended.statusComplete else extended.statusDanger,
                        )
                        KeyValueRow(
                            label = "Microphone",
                            value = snapshot.permissionStatus.displayLabel,
                            valueColor = when (snapshot.permissionStatus) {
                                MicrophonePermissionStatus.GRANTED -> extended.statusComplete
                                MicrophonePermissionStatus.DENIED -> extended.statusAmber
                                MicrophonePermissionStatus.PERMANENTLY_DENIED -> extended.statusDanger
                            },
                        )
                        KeyValueRow(
                            label = "Decode Mode",
                            value = snapshot.recognitionMode.displayLabel,
                            valueColor = if (snapshot.recognitionMode == com.jarvis.assistant.speech.engine.RecognitionMode.COMMAND_GRAMMAR) {
                                extended.statusComplete
                            } else {
                                extended.statusAmber
                            },
                        )
                        KeyValueRow(
                            label = "Grammar",
                            value = buildString {
                                append(snapshot.grammarStatus.displayLabel)
                                if (snapshot.isCompactGrammar) append(" • COMPACT")
                                append(" (${snapshot.grammarPhraseCount} phrases)")
                            },
                            valueColor = if (snapshot.grammarStatus == com.jarvis.assistant.speech.engine.GrammarBuildStatus.READY) {
                                extended.statusComplete
                            } else {
                                extended.textMuted
                            },
                            showDivider = false,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onLoadModel,
                                enabled = !snapshot.isModelLoaded && !isLoadingModel && !isListening,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("voice_load_model_button"),
                            ) {
                                if (isLoadingModel) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    text = if (isLoadingModel) "Loading…" else stringResource(R.string.voice_test_model_load),
                                    maxLines = 1,
                                )
                            }
                            OutlinedButton(
                                onClick = onUnloadModel,
                                enabled = snapshot.isModelLoaded && !isLoadingModel,
                                shape = MaterialTheme.shapes.small,
                                border = BorderStroke(1.dp, extended.panelStroke),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("voice_unload_model_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.voice_test_model_unload),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                // Error banner (permission / model / hardware)
                snapshot.lastError?.let { error ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = extended.statusDanger.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, extended.statusDanger.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_error_banner"),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.WarningAmber,
                                    contentDescription = null,
                                    tint = extended.statusDanger,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = error.code.label.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extended.statusDanger,
                                )
                            }
                            Text(
                                text = error.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (snapshot.permissionStatus == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
                                OutlinedButton(
                                    onClick = onOpenAppSettings,
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, extended.goldMuted),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("voice_open_app_settings_button"),
                                ) {
                                    Text(stringResource(R.string.voice_test_open_app_settings))
                                }
                            }
                        }
                    }
                }

                // Push-to-talk microphone controls + real audio level indicator
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = BorderStroke(
                        1.dp,
                        if (isListening) MaterialTheme.colorScheme.primary else extended.panelStroke,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Circular mic trigger (minimum 64.dp >= 48.dp touch target)
                        Surface(
                            onClick = {
                                when {
                                    isListening -> onStopListening()
                                    snapshot.permissionStatus != MicrophonePermissionStatus.GRANTED ->
                                        showPermissionRationale = true
                                    else -> onStartListening()
                                }
                            },
                            enabled = !isLoadingModel && !isProcessing && (isListening || snapshot.isModelLoaded || snapshot.permissionStatus != MicrophonePermissionStatus.GRANTED),
                            shape = CircleShape,
                            color = if (isListening) {
                                extended.statusDanger.copy(alpha = 0.22f)
                            } else {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            },
                            border = BorderStroke(
                                width = 2.dp,
                                color = if (isListening) extended.statusDanger else MaterialTheme.colorScheme.primary,
                            ),
                            modifier = Modifier
                                .size(68.dp)
                                .testTag("voice_mic_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = when {
                                        isListening -> Icons.Outlined.Stop
                                        snapshot.permissionStatus == MicrophonePermissionStatus.GRANTED -> Icons.Outlined.Mic
                                        else -> Icons.Outlined.MicOff
                                    },
                                    contentDescription = if (isListening) {
                                        stringResource(R.string.voice_test_stop)
                                    } else {
                                        stringResource(R.string.voice_test_start)
                                    },
                                    tint = if (isListening) extended.statusDanger else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }

                        // Real recording timer (15s cap)
                        Text(
                            text = "${formatSeconds(snapshot.elapsedMs)} / ${formatSeconds(snapshot.maxDurationMs)}",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (isListening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("voice_timer_text"),
                        )

                        // Real PCM RMS level bar (zero simulation when idle/silent)
                        RealAudioLevelBar(
                            level = if (isListening) snapshot.audioLevel else 0f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_audio_level_bar"),
                        )

                        if (snapshot.silenceWarning && isListening) {
                            Text(
                                text = stringResource(R.string.voice_test_silence_warning),
                                style = MaterialTheme.typography.labelSmall,
                                color = extended.statusAmber,
                            )
                        }

                        // Explicit Start / Stop / Cancel buttons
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
                                        .weight(1f)
                                        .testTag("voice_stop_button"),
                                ) {
                                    Text(stringResource(R.string.voice_test_stop))
                                }
                                OutlinedButton(
                                    onClick = onCancelListening,
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, extended.panelStroke),
                                    modifier = Modifier
                                        .weight(0.75f)
                                        .testTag("voice_cancel_button"),
                                ) {
                                    Text(stringResource(R.string.voice_test_cancel))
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
                                    enabled = !isLoadingModel && !isProcessing &&
                                        (snapshot.isModelLoaded || snapshot.permissionStatus != MicrophonePermissionStatus.GRANTED),
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("voice_start_button"),
                                ) {
                                    Text(
                                        if (snapshot.permissionStatus != MicrophonePermissionStatus.GRANTED) {
                                            "Request Mic Access"
                                        } else {
                                            stringResource(R.string.voice_test_start)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // Live Partial Transcript (clearly distinct from final)
                if (snapshot.partialTranscript.isNotBlank() && isListening) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_partial_transcript_panel"),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = stringResource(R.string.voice_test_partial_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = snapshot.partialTranscript,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Final Transcript panel + Analyze Transcript (never executes automatically)
                snapshot.finalResult?.let { result ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
                        border = BorderStroke(
                            1.dp,
                            if (result.isEmpty) extended.statusOffline else extended.statusComplete.copy(alpha = 0.65f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_final_transcript_panel"),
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
                                    text = stringResource(R.string.voice_test_final_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (result.isEmpty) extended.textMuted else extended.statusComplete,
                                )
                                Text(
                                    text = "${formatSeconds(result.durationMs)}${if (result.reachedMaxDuration) " (MAX)" else ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extended.textMuted,
                                )
                            }
                            Text(
                                text = if (result.isEmpty) {
                                    "No speech recognized. Try again closer to the microphone."
                                } else {
                                    result.transcript
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (result.isEmpty) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("voice_final_transcript_text"),
                            )
                            if (!result.isEmpty && result.confidence.averageWordConfidence != null) {
                                val pct = (result.confidence.averageWordConfidence * 100).toInt()
                                Text(
                                    text = "Acoustic word confidence: $pct% (${result.confidence.wordCount} words — informational only)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extended.textMuted,
                                )
                            }
                            VoiceDiagnosticsBlock(
                                result = result,
                                analysisDiagnostics = state.lastAnalysisDiagnostics,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = onAnalyzeTranscript,
                                    enabled = !result.isEmpty,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("voice_analyze_transcript_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Psychology,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.voice_test_analyze),
                                        maxLines = 1,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        clipboard?.setPrimaryClip(ClipData.newPlainText("JARVIS Transcript", result.transcript))
                                    },
                                    enabled = !result.isEmpty,
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, extended.panelStroke),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("voice_copy_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.voice_test_copy), maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = onClearTranscript,
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, extended.panelStroke),
                                    modifier = Modifier
                                        .weight(0.8f)
                                        .testTag("voice_clear_button"),
                                ) {
                                    Text(stringResource(R.string.voice_test_clear), maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (snapshot.permissionStatus != MicrophonePermissionStatus.GRANTED) {
                                            showPermissionRationale = true
                                        } else {
                                            onStartListening()
                                        }
                                    },
                                    enabled = snapshot.isModelLoaded,
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, extended.cyanStroke),
                                    modifier = Modifier
                                        .weight(0.8f)
                                        .testTag("voice_retry_button"),
                                ) {
                                    Text(stringResource(R.string.voice_test_retry), maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPermissionRationale) {
        AlertDialog(
            onDismissRequest = { showPermissionRationale = false },
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier.testTag("mic_permission_rationale_dialog"),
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
                        text = "• Audio is processed strictly locally using Vosk.\n• No cloud transcription is used.\n• No audio is uploaded or stored persistently.\n• Recording starts only when you press Start.\n• You can stop or cancel recording at any time.",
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
                    modifier = Modifier.testTag("mic_rationale_confirm_button"),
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
                    modifier = Modifier.testTag("mic_rationale_cancel_button"),
                ) {
                    Text(stringResource(R.string.mic_rationale_deny))
                }
            },
        )
    }
}

@Composable
private fun RealAudioLevelBar(
    level: Float,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    val clamped = level.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(8.dp)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.85f)),
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .fillMaxHeight()
                    .background(
                        if (clamped > 0.8f) extended.statusAmber else MaterialTheme.colorScheme.primary,
                    ),
            )
        }
    }
}

@Composable
private fun voiceStateColor(state: SpeechEngineState): Color {
    val extended = JarvisThemeTokens.extended
    return when (state) {
        SpeechEngineState.READY,
        SpeechEngineState.RESULT_AVAILABLE,
        -> extended.statusComplete
        SpeechEngineState.LISTENING -> MaterialTheme.colorScheme.primary
        SpeechEngineState.LOADING_MODEL,
        SpeechEngineState.PROCESSING,
        SpeechEngineState.REQUESTING_PERMISSION,
        -> extended.statusAmber
        SpeechEngineState.ERROR -> extended.statusDanger
        SpeechEngineState.NOT_INITIALIZED,
        SpeechEngineState.UNLOADED,
        -> extended.statusOffline
    }
}

@Composable
private fun VoiceDiagnosticsBlock(
    result: com.jarvis.assistant.speech.model.SpeechRecognitionResult,
    analysisDiagnostics: VoiceDiagnosticsUiState?,
) {
    val extended = JarvisThemeTokens.extended
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, extended.panelStroke),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_diagnostics_panel"),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "RECOGNITION DIAGNOSTICS",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            KeyValueRow(
                label = "Mode",
                value = result.recognitionMode.displayLabel,
                valueColor = if (result.recognitionMode == com.jarvis.assistant.speech.engine.RecognitionMode.COMMAND_GRAMMAR) {
                    extended.statusComplete
                } else {
                    extended.statusAmber
                },
            )
            KeyValueRow(
                label = "Grammar Status",
                value = "${result.grammarStatus.displayLabel} • ${result.grammarPhraseCount} phrases",
                valueColor = if (result.grammarStatus == com.jarvis.assistant.speech.engine.GrammarBuildStatus.READY) {
                    extended.statusComplete
                } else {
                    extended.statusAmber
                },
            )
            KeyValueRow(
                label = "Primary Transcript",
                value = result.transcript.ifBlank { "(empty)" },
                valueColor = MaterialTheme.colorScheme.onSurface,
            )
            if (result.alternatives.isNotEmpty()) {
                val altSummary = result.alternatives.mapIndexed { idx, alt ->
                    val confLabel = alt.confidence?.let { " [${String.format(Locale.US, "%.2f", it)}]" }.orEmpty()
                    "${idx + 1}. ${alt.text}$confLabel"
                }.joinToString("\n")
                Text(
                    text = "N-best Alternatives:\n$altSummary",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("voice_diagnostics_alternatives"),
                )
            }
            if (analysisDiagnostics != null) {
                KeyValueRow(
                    label = "Candidate Selected",
                    value = analysisDiagnostics.selectedTranscript ?: "None",
                    valueColor = MaterialTheme.colorScheme.primary,
                )
                analysisDiagnostics.selectionReason?.let { reason ->
                    KeyValueRow(
                        label = "Selection Reason",
                        value = reason.displayLabel,
                        valueColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                KeyValueRow(
                    label = "Interpreter Result",
                    value = analysisDiagnostics.interpretationSummary,
                    valueColor = MaterialTheme.colorScheme.onSurface,
                )
                analysisDiagnostics.acceptanceStatus?.let { status ->
                    KeyValueRow(
                        label = "Decision",
                        value = status.displayLabel,
                        valueColor = when (status) {
                            com.jarvis.assistant.speech.integration.TranscriptAcceptanceStatus.ACCEPTED -> extended.statusComplete
                            com.jarvis.assistant.speech.integration.TranscriptAcceptanceStatus.AMBIGUOUS -> extended.statusAmber
                            com.jarvis.assistant.speech.integration.TranscriptAcceptanceStatus.REJECTED -> extended.statusDanger
                        },
                        showDivider = result.grammarError != null || result.parseError != null,
                    )
                }
            }
            result.grammarError?.let { err ->
                Text(
                    text = "Grammar note/error: $err",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.statusAmber,
                    modifier = Modifier.testTag("voice_diagnostics_grammar_error"),
                )
            }
            result.parseError?.let { err ->
                Text(
                    text = "Parse error: $err",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.statusDanger,
                    modifier = Modifier.testTag("voice_diagnostics_parse_error"),
                )
            }
        }
    }
}

private fun formatSeconds(ms: Long): String {
    val totalSec = (ms / 1_000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
