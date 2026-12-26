package com.jarvis.assistant.ui.commands

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.wakeword.diagnostic.AudioInputMetrics
import com.jarvis.assistant.wakeword.diagnostic.MelExtractionMode
import com.jarvis.assistant.wakeword.diagnostic.WakeWordAudioSourceOption
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticReportFormatter
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticSnapshot
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticStage
import com.jarvis.assistant.wakeword.diagnostic.WakeWordWarmUpStage

@Composable
fun WakeWordDiagnosticPanel(
    diagnostics: WakeWordDiagnosticSnapshot,
    permissionStatus: MicrophonePermissionStatus,
    isExpanded: Boolean,
    isListening: Boolean,
    onToggleExpanded: () -> Unit,
    onSelectAudioSource: (WakeWordAudioSourceOption) -> Unit,
    onSelectMelMode: (MelExtractionMode) -> Unit,
    onSetObservationOnlyMode: (Boolean) -> Unit = {},
    onBuildExportReport: () -> String,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    val context = LocalContext.current
    var copiedFeedback by remember { mutableStateOf(false) }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
        border = BorderStroke(
            width = 1.dp,
            color = if (diagnostics.lastErrorStage != WakeWordDiagnosticStage.NONE) {
                extended.statusDanger.copy(alpha = 0.6f)
            } else {
                extended.panelStroke
            },
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("wake_word_diagnostics_panel"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("wake_word_diagnostics_toggle_header"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BugReport,
                        contentDescription = null,
                        tint = extended.goldAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "WAKE WORD DIAGNOSTICS",
                        style = MaterialTheme.typography.labelMedium,
                        color = extended.goldAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = "Toggle wake word diagnostics",
                    tint = extended.goldAccent,
                    modifier = Modifier.size(20.dp),
                )
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Export Report button
                    OutlinedButton(
                        onClick = {
                            val report = onBuildExportReport()
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("JARVIS Wake Word Diagnostics", report))
                            copiedFeedback = true
                        },
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, extended.goldMuted),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("wake_word_export_diagnostics_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            tint = extended.goldAccent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (copiedFeedback) "DIAGNOSTIC REPORT COPIED" else "COPY DIAGNOSTIC REPORT",
                            color = extended.goldAccent,
                        )
                    }

                    // Observation-only diagnostic mode toggle
                    DiagnosticSectionBlock(
                        title = "OBSERVATION-ONLY MODE",
                        accent = if (diagnostics.observationOnlyMode) extended.goldAccent else null,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = if (diagnostics.observationOnlyMode) {
                                        "ACTIVE — Scores recorded, wake events suppressed"
                                    } else {
                                        "OFF — Production wake callback enabled"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (diagnostics.observationOnlyMode) {
                                        extended.goldAccent
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                Text(
                                    text = "Suppresses green WELCOME, SIR. banner, callbacks, and auto-stop during 30s silence & score tests.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = extended.textMuted,
                                )
                            }
                            Switch(
                                checked = diagnostics.observationOnlyMode,
                                onCheckedChange = onSetObservationOnlyMode,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = extended.goldAccent,
                                    checkedTrackColor = extended.goldSurface,
                                ),
                                modifier = Modifier.testTag("wake_diag_observation_mode_toggle"),
                            )
                        }
                    }

                    // A. DEVICE
                    DiagnosticSectionBlock(title = "A. DEVICE") {
                        KeyValueRow("Device Name", diagnostics.deviceName)
                        KeyValueRow("Android Version", diagnostics.androidVersion, showDivider = false)
                    }

                    // B. MODEL
                    DiagnosticSectionBlock(title = "B. MODEL") {
                        KeyValueRow(
                            label = "Model Loaded",
                            value = diagnostics.modelInfo.loaded.toString().uppercase(),
                            valueColor = if (diagnostics.modelInfo.loaded) extended.statusComplete else extended.statusAmber,
                        )
                        KeyValueRow(
                            label = "ONNX Session",
                            value = if (diagnostics.modelInfo.onnxSessionInitialized) "INITIALIZED" else "NOT INITIALIZED",
                        )
                        KeyValueRow(
                            label = "Model Bytes",
                            value = diagnostics.modelInfo.byteSize?.toString() ?: "N/A",
                        )
                        SelectionContainer {
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text(
                                    text = "Model SHA-256",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extended.textMuted,
                                )
                                Text(
                                    text = diagnostics.modelInfo.sha256 ?: "N/A",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        KeyValueRow(
                            label = "Classifier Input",
                            value = "${diagnostics.modelInfo.classifierInputName ?: "N/A"} ${WakeWordDiagnosticReportFormatter.formatShape(diagnostics.modelInfo.classifierInputShape)}",
                        )
                        KeyValueRow(
                            label = "Classifier Output",
                            value = "${diagnostics.modelInfo.classifierOutputName ?: "N/A"} ${WakeWordDiagnosticReportFormatter.formatShape(diagnostics.modelInfo.classifierOutputShape)}",
                            showDivider = false,
                        )
                    }

                    // C. MICROPHONE
                    DiagnosticSectionBlock(title = "C. MICROPHONE") {
                        Text(
                            text = if (isListening) {
                                "Audio source selector (switching stops & releases current AudioRecord first):"
                            } else {
                                "Select microphone source for next test (single source at a time):"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = extended.textMuted,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WakeWordAudioSourceOption.entries.forEach { option ->
                                val selected = diagnostics.selectedAudioSource == option
                                FilterChip(
                                    selected = selected,
                                    onClick = { onSelectAudioSource(option) },
                                    label = {
                                        Text(
                                            text = option.displayLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.primary,
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("wake_diag_source_${option.name.lowercase()}"),
                                )
                            }
                        }
                        val audio = diagnostics.audioMetrics
                        val sourceMismatch = audio.requestedSourceLabel != null &&
                            audio.audioSourceLabel != null &&
                            !audio.audioSourceLabel.startsWith(audio.requestedSourceLabel.substringBefore(" "))
                        KeyValueRow("Permission Status", permissionStatus.name)
                        KeyValueRow("AudioRecord Init", audio.audioRecordInitialized?.toString()?.uppercase() ?: "N/A")
                        KeyValueRow("Recording State", audio.recordingStateLabel ?: "N/A")
                        KeyValueRow("Selected Source", diagnostics.selectedAudioSource.displayLabel)
                        KeyValueRow("Requested Source (last)", audio.requestedSourceLabel ?: "N/A")
                        KeyValueRow(
                            label = "Actual Active Source",
                            value = audio.audioSourceLabel ?: "N/A",
                            valueColor = if (sourceMismatch) extended.statusAmber else MaterialTheme.colorScheme.onSurface,
                        )
                        KeyValueRow("PCM Scale", audio.pcmScaleLabel)
                        KeyValueRow("Sample Rate / Format", "${audio.sampleRateHz} Hz / ${audio.channelLabel} / ${audio.encodingLabel}")
                        KeyValueRow("Chunk / Overlap / Win", "${audio.frameSizeSamples} / ${audio.overlapSamples} / ${AudioInputMetrics.MEL_WINDOW_SAMPLES} samples")
                        KeyValueRow("Buffer Bytes", audio.bufferSizeBytes?.let { "$it B" } ?: "N/A")
                        KeyValueRow("Reads (Total / OK)", "${audio.readCallCount} / ${audio.successfulReadCount}")
                        KeyValueRow("Reads (Partial / Fail)", "${audio.partialReadCount} / ${audio.failedReadCount}")
                        KeyValueRow("Samples / Frames / Drop", "${audio.samplesReceived} / ${audio.completeFramesEmitted} / ${audio.discardedSamples}")
                        KeyValueRow("RMS", WakeWordDiagnosticReportFormatter.formatFloat(audio.rms, 5))
                        KeyValueRow("Peak Level", WakeWordDiagnosticReportFormatter.formatFloat(audio.peak, 5))
                        KeyValueRow(
                            label = "Silence Detected",
                            value = audio.silenceDetected?.let { if (it) "YES" else "NO" } ?: "N/A",
                            valueColor = when (audio.silenceDetected) {
                                true -> extended.statusAmber
                                false -> extended.statusComplete
                                null -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            showDivider = false,
                        )
                    }

                    // D. PREPROCESSING & WARM-UP
                    DiagnosticSectionBlock(title = "D. PREPROCESSING & WARM-UP") {
                        val warmUp = diagnostics.warmUp
                        KeyValueRow(
                            label = "Warm-Up Stage",
                            value = warmUp.stage.displayLabel,
                            valueColor = when (warmUp.stage) {
                                WakeWordWarmUpStage.CLASSIFIER_READY -> extended.statusComplete
                                WakeWordWarmUpStage.WARMING_UP_MEL,
                                WakeWordWarmUpStage.WARMING_UP_EMBEDDING,
                                -> extended.statusAmber
                                WakeWordWarmUpStage.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        KeyValueRow(
                            label = "Mel Buffer (real frames)",
                            value = "${warmUp.melFramesBuffered}/${warmUp.melFramesRequired}",
                        )
                        KeyValueRow(
                            label = "Embedding Buffer (real)",
                            value = "${warmUp.embeddingFramesBuffered}/${warmUp.embeddingFramesRequired}",
                        )
                        Text(
                            text = "Mel extraction mode (ALL FRAMES (REF) is default; LEGACY 1-FRAME drops 7/8 frames):",
                            style = MaterialTheme.typography.labelSmall,
                            color = extended.textMuted,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MelExtractionMode.entries.forEach { mode ->
                                val selected = diagnostics.melExtractionMode == mode
                                FilterChip(
                                    selected = selected,
                                    onClick = { onSelectMelMode(mode) },
                                    label = {
                                        Text(
                                            text = mode.shortLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = extended.goldSurface,
                                        selectedLabelColor = extended.goldAccent,
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("wake_diag_mel_${mode.name.lowercase()}"),
                                )
                            }
                        }
                        Text(
                            text = diagnostics.melExtractionMode.description,
                            style = MaterialTheme.typography.labelSmall,
                            color = extended.goldAccent,
                        )
                        StageMetricRows(
                            labelPrefix = "Mel",
                            stage = diagnostics.melStage,
                            fallbackIn = diagnostics.modelInfo.melInputShape,
                            fallbackOut = diagnostics.modelInfo.melOutputShape,
                        )
                        StageMetricRows(
                            labelPrefix = "Embedding",
                            stage = diagnostics.embeddingStage,
                            fallbackIn = diagnostics.modelInfo.embeddingInputShape,
                            fallbackOut = diagnostics.modelInfo.embeddingOutputShape,
                        )
                        StageMetricRows(
                            labelPrefix = "Classifier",
                            stage = diagnostics.classifierStage,
                            fallbackIn = diagnostics.modelInfo.classifierInputShape,
                            fallbackOut = diagnostics.modelInfo.classifierOutputShape,
                            showBottomDivider = false,
                        )
                    }

                    // E. CLASSIFIER
                    DiagnosticSectionBlock(title = "E. CLASSIFIER") {
                        val stats = diagnostics.scoreStats
                        val activeSec = stats.classifierActiveDurationMs / 1_000L
                        val targetSec = AudioInputMetrics.SILENCE_TEST_TARGET_MS / 1_000L
                        KeyValueRow(
                            label = "Active Inference Time",
                            value = "${activeSec}s / ${targetSec}s silence target",
                            valueColor = if (activeSec >= targetSec) extended.statusComplete else MaterialTheme.colorScheme.onSurface,
                        )
                        KeyValueRow(
                            label = "Current Raw Score",
                            value = WakeWordDiagnosticReportFormatter.formatFloat(stats.latestScore, 4),
                            valueColor = MaterialTheme.colorScheme.primary,
                        )
                        KeyValueRow(
                            label = "Maximum Score",
                            value = WakeWordDiagnosticReportFormatter.formatFloat(stats.maxScore, 4),
                            valueColor = if ((stats.maxScore ?: 0f) >= diagnostics.productionThreshold) {
                                extended.statusComplete
                            } else {
                                MaterialTheme.colorScheme.secondary
                            },
                        )
                        KeyValueRow("Average Score", WakeWordDiagnosticReportFormatter.formatFloat(stats.avgScore, 4))
                        KeyValueRow("Inference Operations", stats.inferenceCount.toString())
                        KeyValueRow("Production Threshold", WakeWordDiagnosticReportFormatter.formatFloat(diagnostics.productionThreshold, 2))
                        KeyValueRow(
                            label = "Dist <0.05 / 0.05-0.15 / 0.15-0.25",
                            value = "${stats.countLt005} / ${stats.count005To015} / ${stats.count015To025}",
                        )
                        KeyValueRow(
                            label = "Scores >=0.25 / >=0.35 / >=0.50",
                            value = "${stats.countGe025} / ${stats.countGe035} / ${stats.countGe050}",
                        )
                        KeyValueRow("Detection Callbacks", stats.callbackCount.toString(), showDivider = false)
                    }

                    // F. DETECTION
                    DiagnosticSectionBlock(title = "F. DETECTION") {
                        KeyValueRow("Actual Detection Count", diagnostics.detectionCount.toString())
                        KeyValueRow("Last Detection Time", WakeWordDiagnosticReportFormatter.formatTime(diagnostics.lastDetectionMs))
                        KeyValueRow(
                            label = "Debounce State",
                            value = "${if (diagnostics.debounceActive) "ACTIVE" else "READY"} (${diagnostics.debounceMs} ms)",
                            showDivider = false,
                        )
                    }

                    // G. ERRORS
                    DiagnosticSectionBlock(
                        title = "G. ERRORS",
                        accent = if (diagnostics.lastErrorStage != WakeWordDiagnosticStage.NONE) extended.statusDanger else null,
                    ) {
                        KeyValueRow("Failing Stage", diagnostics.lastErrorStage.label)
                        SelectionContainer {
                            Text(
                                text = diagnostics.lastErrorSummary ?: "None",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (diagnostics.lastErrorSummary != null) {
                                    extended.statusDanger
                                } else {
                                    extended.textMuted
                                },
                            )
                        }
                    }

                    // Sequential physical-device validation procedure
                    DiagnosticSectionBlock(title = "DEVICE VALIDATION (TESTS A–D)") {
                        Text(
                            text = "Use ALL FRAMES (REF) and Observation-Only Mode ON first:\n" +
                                "• TEST A (30s Silence): Reset, start, stay completely silent until Active Inference Time reaches 30s. Record max/avg score, distribution, detections (expected: 0). Copy report.\n" +
                                "• TEST B (Speech): Reset, start, wait 5s silent (after CLASSIFIER_READY), say \"Jarvis\" 5 times clearly with 2–3s gaps. Record max score & spikes. Copy report.\n" +
                                "• TEST C (Alt Source): Stop, switch VOICE_RECOGNITION <-> MIC, verify Actual Active Source matches Requested Source, repeat A & B. Copy report.\n" +
                                "• TEST D (Conversation): Talk normally for 30s without saying \"Jarvis\". Record false spikes >= 0.50. Copy report.\n" +
                                "• Turn Observation-Only OFF only after silence passes with 0 false triggers.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    // Vosk comparison test checklist
                    DiagnosticSectionBlock(title = "VOSK COMPARISON TEST") {
                        Text(
                            text = "1. Stop Wake Word Test.\n" +
                                "2. Open Voice Test.\n" +
                                "3. Start Vosk recording.\n" +
                                "4. Say \"Jarvis\".\n" +
                                "5. Confirm Final Transcript.\n" +
                                "6. Stop Vosk recording.\n" +
                                "7. Ensure the microphone is completely released.\n" +
                                "8. Return to Wake Word Test.\n" +
                                "9. Start detection again.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticSectionBlock(
    title: String,
    accent: Color? = null,
    content: @Composable () -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        border = BorderStroke(1.dp, accent?.copy(alpha = 0.55f) ?: extended.panelStroke),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = accent ?: MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}

@Composable
private fun StageMetricRows(
    labelPrefix: String,
    stage: com.jarvis.assistant.wakeword.diagnostic.StageMetrics,
    fallbackIn: List<Long>?,
    fallbackOut: List<Long>?,
    showBottomDivider: Boolean = true,
) {
    val extended = JarvisThemeTokens.extended
    KeyValueRow(
        label = "$labelPrefix (A / S / F)",
        value = "${stage.attempts} / ${stage.successes} / ${stage.failures}",
        valueColor = if (stage.failures > 0L) extended.statusDanger else MaterialTheme.colorScheme.onSurface,
    )
    KeyValueRow(
        label = "$labelPrefix Last OK",
        value = WakeWordDiagnosticReportFormatter.formatTime(stage.lastSuccessMs),
    )
    KeyValueRow(
        label = "$labelPrefix Shapes",
        value = "${WakeWordDiagnosticReportFormatter.formatShape(stage.lastInputShape ?: fallbackIn)} -> ${WakeWordDiagnosticReportFormatter.formatShape(stage.lastOutputShape ?: fallbackOut)}",
        showDivider = showBottomDivider && stage.lastNote == null && stage.lastError == null,
    )
    stage.lastNote?.let { note ->
        Text(
            text = "$labelPrefix note: $note",
            style = MaterialTheme.typography.labelSmall,
            color = extended.textMuted,
        )
    }
    stage.lastError?.let { err ->
        Text(
            text = "$labelPrefix error: $err",
            style = MaterialTheme.typography.labelSmall,
            color = extended.statusDanger,
        )
    }
}
