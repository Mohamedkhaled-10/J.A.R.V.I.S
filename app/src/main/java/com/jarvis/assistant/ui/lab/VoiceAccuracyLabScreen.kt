package com.jarvis.assistant.ui.lab

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.ScreenTitleHeader
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.speech.engine.SpeechRecognitionEngine
import com.jarvis.assistant.speech.farfield.BenchmarkAcousticCondition
import com.jarvis.assistant.speech.farfield.BenchmarkDistanceBand
import com.jarvis.assistant.speech.farfield.FarFieldBenchmarkEngine
import com.jarvis.assistant.speech.farfield.FarFieldBenchmarkRun
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.farfield.VoiceAccuracyCorpus
import com.jarvis.assistant.speech.model.SpeechEngineState
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import java.util.Locale

@Composable
fun VoiceAccuracyLabScreen(
    onBack: () -> Unit,
    speechRecognitionEngine: SpeechRecognitionEngine,
    farFieldBenchmarkEngine: FarFieldBenchmarkEngine,
    farFieldSettingsRepository: FarFieldSettingsRepository? = null,
    audioRouteMonitor: AudioRouteMonitor? = null,
    commandRepository: CommandRepository? = null,
    usageModeManager: com.jarvis.assistant.companion.mode.AssistantUsageModeManager? = null,
    modifier: Modifier = Modifier,
    viewModel: VoiceAccuracyLabViewModel = viewModel(
        factory = VoiceAccuracyLabViewModel.factory(
            speechRecognitionEngine = speechRecognitionEngine,
            farFieldBenchmarkEngine = farFieldBenchmarkEngine,
            farFieldSettingsRepository = farFieldSettingsRepository,
            audioRouteMonitor = audioRouteMonitor,
            commandRepository = commandRepository,
            usageModeManager = usageModeManager,
        ),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = JarvisThemeTokens.extended
    val lifecycleOwner = LocalLifecycleOwner.current

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        speechRecognitionEngine.refreshPermissionStatus()
        if (granted) {
            viewModel.startBenchmarkCapture()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                viewModel.onHostBackgrounded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onHostBackgrounded()
        }
    }

    val speechSnap = uiState.speechSnapshot
    val bench = uiState.benchmarkSession
    val stats = bench.stats
    val telemetry = speechSnap.telemetry

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .testTag("voice_accuracy_lab_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            viewModel.onHostBackgrounded()
                            onBack()
                        },
                        modifier = Modifier.testTag("voice_lab_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    ScreenTitleHeader(
                        title = stringResource(R.string.voice_lab_screen_title),
                        subtitle = stringResource(R.string.voice_lab_screen_subtitle),
                        badgeLabel = uiState.farFieldSettings.profile.displayLabel.uppercase(),
                        badgeColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Safety disclaimer + Live pipeline & DSP telemetry
            item {
                HudPanel(
                    accentBorder = speechSnap.engineState == SpeechEngineState.LISTENING,
                    modifier = Modifier.testTag("voice_lab_telemetry_panel"),
                ) {
                    HudSectionHeader(
                        title = "AUDIO TELEMETRY",
                        trailingLabel = speechSnap.engineState.displayLabel,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.voice_lab_disclaimer),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.goldAccent,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    KeyValueRow(
                        label = "Model",
                        value = "${speechSnap.modelId} (${if (speechSnap.isModelLoaded) "LOADED" else "NOT LOADED"})",
                        valueColor = if (speechSnap.isModelLoaded) extended.statusComplete else extended.statusAmber,
                    )
                    KeyValueRow(
                        label = "Audio Source",
                        value = telemetry.activeSourceLabel,
                    )
                    KeyValueRow(
                        label = "Routed Input Mic",
                        value = telemetry.routedInputDeviceName.ifBlank { uiState.audioRouteState.inputDeviceLabel },
                    )
                    KeyValueRow(
                        label = "Headphones / Route",
                        value = uiState.audioRouteState.outputDeviceLabel,
                    )
                    KeyValueRow(
                        label = "RMS / Ambient Floor",
                        value = String.format(
                            Locale.US,
                            "%.4f / %.4f (%s)",
                            telemetry.inputRms,
                            telemetry.ambientNoiseRms,
                            if (telemetry.clippingDetected) "CLIPPING" else "Peak ${telemetry.peakAmplitude}",
                        ),
                        valueColor = if (telemetry.clippingDetected) extended.statusDanger else MaterialTheme.colorScheme.onSurface,
                    )
                    KeyValueRow(
                        label = "DSP Effects",
                        value = telemetry.audioEffectsStatus.statusSummary,
                    )
                    KeyValueRow(
                        label = "Buffer Size",
                        value = telemetry.formatBufferSizeLabel(),
                        modifier = Modifier.testTag("voice_lab_buffer_size"),
                    )
                    val startupError = speechSnap.lastCaptureStartupError
                    KeyValueRow(
                        label = "Capture Startup Error",
                        value = startupError?.let { "${it.kind.label}: ${it.message}" } ?: "None",
                        valueColor = if (startupError != null) extended.statusDanger else extended.statusComplete,
                        showDivider = false,
                        modifier = Modifier.testTag("voice_lab_capture_startup_error"),
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.voice_lab_buffer_size_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.textMuted,
                    )
                }
            }

            // Corpus phrase, Distance, Acoustic condition selectors
            item {
                HudPanel(modifier = Modifier.testTag("voice_lab_corpus_panel")) {
                    HudSectionHeader(
                        title = "TEST CORPUS & CONDITIONS",
                        trailingLabel = "${VoiceAccuracyCorpus.PHRASES.size} PHRASES",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Distance Band",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BenchmarkDistanceBand.entries.forEach { band ->
                            FilterChip(
                                selected = bench.selectedDistance == band,
                                onClick = { viewModel.selectDistance(band) },
                                label = { Text(band.displayLabel, maxLines = 1) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                ),
                                modifier = Modifier.testTag("voice_lab_dist_${band.name.lowercase()}"),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Acoustic Condition",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BenchmarkAcousticCondition.entries.forEach { cond ->
                            FilterChip(
                                selected = bench.selectedCondition == cond,
                                onClick = { viewModel.selectCondition(cond) },
                                label = { Text(cond.displayLabel, maxLines = 1) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                ),
                                modifier = Modifier.testTag("voice_lab_cond_${cond.name.lowercase()}"),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Target Phrase",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VoiceAccuracyCorpus.PHRASES.forEach { item ->
                            FilterChip(
                                selected = bench.selectedPhrase.id == item.id,
                                onClick = { viewModel.selectPhrase(item) },
                                label = { Text(item.phrase, maxLines = 1) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                ),
                                modifier = Modifier.testTag("voice_lab_phrase_${item.id}"),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!speechSnap.isModelLoaded) {
                            Button(
                                onClick = viewModel::loadModel,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("voice_lab_load_model_button"),
                            ) {
                                Text("Load Model", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        } else if (
                            bench.isCapturingRun ||
                            speechSnap.engineState == SpeechEngineState.LISTENING ||
                            speechSnap.engineState == SpeechEngineState.PROCESSING ||
                            speechSnap.engineState == SpeechEngineState.LOADING_MODEL
                        ) {
                            Button(
                                onClick = viewModel::stopBenchmarkCapture,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("voice_lab_stop_button"),
                            ) {
                                Text("Stop Run", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        } else {
                            Button(
                                onClick = {
                                    if (speechSnap.permissionStatus == MicrophonePermissionStatus.GRANTED) {
                                        viewModel.startBenchmarkCapture()
                                    } else {
                                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("voice_lab_start_button"),
                            ) {
                                Text("Start Run", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        OutlinedButton(
                            onClick = viewModel::clearRuns,
                            enabled = bench.runs.isNotEmpty(),
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, extended.panelStroke),
                            modifier = Modifier
                                .weight(0.75f)
                                .testTag("voice_lab_clear_button"),
                        ) {
                            Text("Clear", maxLines = 1)
                        }
                    }

                    uiState.lastStatusNote?.let { note ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // Session Metrics Summary
            item {
                HudPanel(
                    accentBorder = stats.totalRuns > 0,
                    modifier = Modifier.testTag("voice_lab_metrics_panel"),
                ) {
                    HudSectionHeader(
                        title = "SESSION ACCURACY METRICS",
                        trailingLabel = "${stats.totalRuns} RUNS",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    KeyValueRow(
                        label = "Exact Phrase Match",
                        value = "${stats.exactMatchCount}/${stats.totalRuns} (${(stats.exactMatchRate * 100.0).toInt()}%)",
                    )
                    KeyValueRow(
                        label = "Command Verdict Accuracy",
                        value = "${stats.commandMatchCount}/${stats.totalRuns} (${(stats.commandAccuracyRate * 100.0).toInt()}%)",
                        valueColor = if (stats.totalRuns > 0) extended.statusComplete else extended.statusOffline,
                    )
                    KeyValueRow(
                        label = "Average WER / CER",
                        value = String.format(Locale.US, "%.2f / %.2f", stats.averageWer, stats.averageCer),
                    )
                    KeyValueRow(
                        label = "False Acceptances",
                        value = stats.falseAcceptanceCount.toString(),
                        valueColor = if (stats.falseAcceptanceCount > 0) extended.statusDanger else extended.statusComplete,
                    )
                    KeyValueRow(
                        label = "Avg Latency",
                        value = "${stats.averageLatencyMs} ms",
                        showDivider = false,
                    )
                }
            }

            if (bench.runs.isEmpty()) {
                item {
                    HudPanel {
                        Text(
                            text = "No benchmark runs recorded in this session yet. Select a distance and target phrase above, then press Start Run.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(
                    items = bench.runs,
                    key = { it.id },
                ) { run ->
                    BenchmarkRunRowCard(run = run)
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun BenchmarkRunRowCard(run: FarFieldBenchmarkRun) {
    val extended = JarvisThemeTokens.extended
    val accent = when {
        run.falseAcceptance -> extended.statusDanger
        run.commandMatched -> extended.statusComplete
        else -> extended.statusAmber
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_lab_run_card"),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${run.distanceBand.displayLabel} • ${run.acousticCondition.displayLabel}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(
                    label = when {
                        run.falseAcceptance -> "FALSE ACCEPT"
                        run.exactMatch -> "EXACT"
                        run.commandMatched -> "CMD OK"
                        else -> "MISS"
                    },
                    accentColor = accent,
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Expected: \"${run.expectedPhrase}\"",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Heard: \"${run.actualTranscript.ifBlank { "(empty)" }}\"",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = String.format(
                    Locale.US,
                    "WER %.2f • CER %.2f • %d ms • RMS %.3f • %s",
                    run.wordErrorRate,
                    run.charErrorRate,
                    run.endToEndLatencyMs,
                    run.inputRms,
                    run.commandVerdictSummary,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = extended.textMuted,
            )
            Text(
                text = "Source: ${run.audioSourceLabel} • Mic: ${run.routedDeviceName} • Effects: ${run.effectsSummary}",
                style = MaterialTheme.typography.labelSmall,
                color = extended.textMuted,
            )
        }
    }
}
