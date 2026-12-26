package com.jarvis.assistant.wakeword.diagnostic

import android.media.MediaRecorder
import android.os.Build
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Selectable foreground AudioRecord source for diagnostic comparison.
 * Does NOT auto-switch the production source; user selects explicitly while releasing any active recorder.
 */
enum class WakeWordAudioSourceOption(
    val androidSource: Int,
    val displayLabel: String,
) {
    VOICE_RECOGNITION(MediaRecorder.AudioSource.VOICE_RECOGNITION, "VOICE_RECOGNITION"),
    MIC(MediaRecorder.AudioSource.MIC, "MIC");

    companion object {
        fun describeAndroidSource(code: Int): String = when (code) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION ($code)"
            MediaRecorder.AudioSource.MIC -> "MIC ($code)"
            MediaRecorder.AudioSource.DEFAULT -> "DEFAULT ($code)"
            MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED ($code)"
            else -> "SOURCE_$code"
        }
    }
}

/**
 * Mel-spectrogram frame extraction strategy.
 *
 * Production default is [ALL_TIME_FRAMES], matching the upstream openWakeWord Python reference:
 * for a 1760-sample window (`480` context + `1280` fresh PCM16 samples), `melspectrogram.onnx`
 * produces `[1, 1, 8, 32]` (8 consecutive 10 ms frames × 32 mel bins).
 * [OPENWAKEWORD_AAR_SINGLE_FRAME] is retained strictly for legacy reference testing and is NOT
 * the production default because it drops 7 of 8 frames.
 */
enum class MelExtractionMode(
    val shortLabel: String,
    val description: String,
) {
    ALL_TIME_FRAMES(
        shortLabel = "ALL FRAMES (REF)",
        description = "Reference mode: extracts all 8 time frames in order per 1280-sample chunk.",
    ),
    OPENWAKEWORD_AAR_SINGLE_FRAME(
        shortLabel = "LEGACY 1-FRAME",
        description = "Legacy AAR comparison only (drops 7 of 8 mel frames — not recommended).",
    ),
}

/**
 * Explicit real-audio warm-up stages preventing placeholder zero-vector or constant-mel
 * inference before genuine microphone history is accumulated.
 */
enum class WakeWordWarmUpStage(val displayLabel: String) {
    IDLE("IDLE"),
    WARMING_UP_MEL("WARMING_UP_MEL"),
    WARMING_UP_EMBEDDING("WARMING_UP_EMBEDDING"),
    CLASSIFIER_READY("CLASSIFIER_READY"),
}

enum class WakeWordDiagnosticStage(val label: String) {
    NONE("NONE"),
    MODEL_LOAD("MODEL_LOAD"),
    AUDIO_INIT("AUDIO_INIT"),
    AUDIO_READ("AUDIO_READ"),
    MEL("MEL"),
    EMBEDDING("EMBEDDING"),
    CLASSIFIER("CLASSIFIER"),
}

data class StageMetrics(
    val stage: WakeWordDiagnosticStage,
    val attempts: Long = 0L,
    val successes: Long = 0L,
    val failures: Long = 0L,
    val lastSuccessMs: Long? = null,
    val lastError: String? = null,
    val lastInputShape: List<Long>? = null,
    val lastOutputShape: List<Long>? = null,
    val lastNote: String? = null,
)

data class ClassifierScoreStats(
    val latestScore: Float? = null,
    val maxScore: Float? = null,
    val avgScore: Float? = null,
    val inferenceCount: Long = 0L,
    val countLt005: Long = 0L,
    val count005To015: Long = 0L,
    val count015To025: Long = 0L,
    val countGe025: Long = 0L,
    val countGe035: Long = 0L,
    val countGe050: Long = 0L,
    val callbackCount: Long = 0L,
    val lastInferenceMs: Long? = null,
    val classifierReadySinceMs: Long? = null,
    val classifierActiveDurationMs: Long = 0L,
)

data class AudioInputMetrics(
    val audioRecordInitialized: Boolean? = null,
    val recordingStateLabel: String? = null,
    val audioSourceLabel: String? = null,
    val requestedSourceLabel: String? = null,
    val pcmScaleLabel: String = PCM_SCALE_DESCRIPTION,
    val sampleRateHz: Int = REQUIRED_SAMPLE_RATE_HZ,
    val channelLabel: String = "MONO",
    val encodingLabel: String = "PCM_16BIT",
    val frameSizeSamples: Int = REQUIRED_FRAME_SIZE_SAMPLES,
    val overlapSamples: Int = CONTEXT_OVERLAP_SAMPLES,
    val bufferSizeBytes: Int? = null,
    val readCallCount: Long = 0L,
    val successfulReadCount: Long = 0L,
    val partialReadCount: Long = 0L,
    val failedReadCount: Long = 0L,
    val samplesReceived: Long = 0L,
    val completeFramesEmitted: Long = 0L,
    val discardedSamples: Long = 0L,
    val rms: Float? = null,
    val peak: Float? = null,
    val silenceDetected: Boolean? = null,
    val lastReadError: String? = null,
) {
    companion object {
        const val REQUIRED_SAMPLE_RATE_HZ = 16_000
        const val REQUIRED_FRAME_SIZE_SAMPLES = 1_280
        const val CONTEXT_OVERLAP_SAMPLES = 480
        const val MEL_WINDOW_SAMPLES = 1_760
        const val MEL_BINS = 32
        const val EMBEDDING_MEL_FRAMES = 76
        const val EMBEDDING_SIZE = 96
        const val CLASSIFIER_EMBEDDING_FRAMES = 16
        const val MIN_BUFFER_BYTES = 5_120
        const val SILENCE_TEST_TARGET_MS = 30_000L
        const val PCM_SCALE_DESCRIPTION = "int16->float32 [-32768..32767] (no /32768)"
    }
}

data class WarmUpProgress(
    val stage: WakeWordWarmUpStage = WakeWordWarmUpStage.IDLE,
    val melFramesBuffered: Int = 0,
    val melFramesRequired: Int = AudioInputMetrics.EMBEDDING_MEL_FRAMES,
    val embeddingFramesBuffered: Int = 0,
    val embeddingFramesRequired: Int = AudioInputMetrics.CLASSIFIER_EMBEDDING_FRAMES,
)

data class ModelDiagnosticInfo(
    val loaded: Boolean = false,
    val assetPath: String = WakeWordConfiguration.MODEL_ASSET_PATH,
    val byteSize: Long? = null,
    val sha256: String? = null,
    val onnxSessionInitialized: Boolean = false,
    val classifierInputName: String? = null,
    val classifierInputShape: List<Long>? = null,
    val classifierOutputName: String? = null,
    val classifierOutputShape: List<Long>? = null,
    val melInputShape: List<Long>? = null,
    val melOutputShape: List<Long>? = null,
    val embeddingInputShape: List<Long>? = null,
    val embeddingOutputShape: List<Long>? = null,
)

data class WakeWordDiagnosticSnapshot(
    val deviceName: String = defaultDeviceName(),
    val androidVersion: String = defaultAndroidVersion(),
    val selectedAudioSource: WakeWordAudioSourceOption = WakeWordAudioSourceOption.VOICE_RECOGNITION,
    val melExtractionMode: MelExtractionMode = MelExtractionMode.ALL_TIME_FRAMES,
    val observationOnlyMode: Boolean = false,
    val warmUp: WarmUpProgress = WarmUpProgress(),
    val modelInfo: ModelDiagnosticInfo = ModelDiagnosticInfo(),
    val audioMetrics: AudioInputMetrics = AudioInputMetrics(),
    val melStage: StageMetrics = StageMetrics(WakeWordDiagnosticStage.MEL),
    val embeddingStage: StageMetrics = StageMetrics(WakeWordDiagnosticStage.EMBEDDING),
    val classifierStage: StageMetrics = StageMetrics(WakeWordDiagnosticStage.CLASSIFIER),
    val scoreStats: ClassifierScoreStats = ClassifierScoreStats(),
    val productionThreshold: Float = WakeWordConfiguration.DEFAULT_THRESHOLD,
    val detectionCount: Int = 0,
    val lastDetectionMs: Long? = null,
    val debounceMs: Long = WakeWordConfiguration.DEFAULT_DEBOUNCE_MS,
    val debounceActive: Boolean = false,
    val lastErrorStage: WakeWordDiagnosticStage = WakeWordDiagnosticStage.NONE,
    val lastErrorSummary: String? = null,
) {
    companion object {
        fun defaultDeviceName(): String {
            val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
            val model = Build.MODEL?.trim().orEmpty()
            val combined = listOf(manufacturer, model).filter { it.isNotEmpty() }.joinToString(" ")
            return combined.ifEmpty { "Unknown Android Device" }
        }

        fun defaultAndroidVersion(): String {
            val release = Build.VERSION.RELEASE?.trim().orEmpty().ifEmpty { "Unknown" }
            return "Android $release (API ${Build.VERSION.SDK_INT})"
        }
    }
}

object WakeWordDiagnosticReportFormatter {
    fun format(
        snapshot: WakeWordDiagnosticSnapshot,
        permissionStatus: MicrophonePermissionStatus,
    ): String = buildString {
        appendLine("J.A.R.V.I.S WAKE WORD DIAGNOSTIC REPORT")
        appendLine("=======================================")
        appendLine("A. DEVICE")
        appendLine("  Device: ${snapshot.deviceName}")
        appendLine("  OS: ${snapshot.androidVersion}")
        appendLine()
        appendLine("B. MODEL")
        appendLine("  Loaded: ${snapshot.modelInfo.loaded}")
        appendLine("  Asset: ${snapshot.modelInfo.assetPath}")
        appendLine("  Size: ${snapshot.modelInfo.byteSize?.let { "$it bytes" } ?: "N/A"}")
        appendLine("  SHA-256: ${snapshot.modelInfo.sha256 ?: "N/A"}")
        appendLine("  ONNX Session Initialized: ${snapshot.modelInfo.onnxSessionInitialized}")
        appendLine("  Classifier Input: ${snapshot.modelInfo.classifierInputName ?: "N/A"} ${formatShape(snapshot.modelInfo.classifierInputShape)}")
        appendLine("  Classifier Output: ${snapshot.modelInfo.classifierOutputName ?: "N/A"} ${formatShape(snapshot.modelInfo.classifierOutputShape)}")
        appendLine("  Mel Output Shape (runtime): ${formatShape(snapshot.melStage.lastOutputShape ?: snapshot.modelInfo.melOutputShape)}")
        appendLine("  Mel Extraction Mode: ${snapshot.melExtractionMode.shortLabel}")
        appendLine("  Observation-Only Mode: ${snapshot.observationOnlyMode}")
        appendLine("  Embedding Input/Output: ${formatShape(snapshot.embeddingStage.lastInputShape ?: snapshot.modelInfo.embeddingInputShape)} -> ${formatShape(snapshot.embeddingStage.lastOutputShape ?: snapshot.modelInfo.embeddingOutputShape)}")
        appendLine()
        appendLine("C. MICROPHONE")
        appendLine("  Permission: ${permissionStatus.name}")
        appendLine("  Selected Source: ${snapshot.selectedAudioSource.displayLabel}")
        appendLine("  Requested Source (last start): ${snapshot.audioMetrics.requestedSourceLabel ?: "N/A"}")
        appendLine("  Actual Active Source (AudioRecord): ${snapshot.audioMetrics.audioSourceLabel ?: "N/A"}")
        appendLine("  AudioRecord Initialized: ${snapshot.audioMetrics.audioRecordInitialized?.toString() ?: "N/A"}")
        appendLine("  Recording State: ${snapshot.audioMetrics.recordingStateLabel ?: "N/A"}")
        appendLine("  PCM Scale: ${snapshot.audioMetrics.pcmScaleLabel}")
        appendLine("  Format: ${snapshot.audioMetrics.sampleRateHz} Hz / ${snapshot.audioMetrics.channelLabel} / ${snapshot.audioMetrics.encodingLabel}")
        appendLine("  Chunk / Overlap / Mel Window: ${snapshot.audioMetrics.frameSizeSamples} / ${snapshot.audioMetrics.overlapSamples} / ${AudioInputMetrics.MEL_WINDOW_SAMPLES} samples")
        appendLine("  Buffer Bytes: ${snapshot.audioMetrics.bufferSizeBytes?.toString() ?: "N/A"}")
        appendLine("  Read Calls / OK / Partial / Failed: ${snapshot.audioMetrics.readCallCount} / ${snapshot.audioMetrics.successfulReadCount} / ${snapshot.audioMetrics.partialReadCount} / ${snapshot.audioMetrics.failedReadCount}")
        appendLine("  Samples Received / Frames Emitted / Discarded: ${snapshot.audioMetrics.samplesReceived} / ${snapshot.audioMetrics.completeFramesEmitted} / ${snapshot.audioMetrics.discardedSamples}")
        appendLine("  RMS (display-normalized): ${formatFloat(snapshot.audioMetrics.rms, 5)}")
        appendLine("  Peak (display-normalized): ${formatFloat(snapshot.audioMetrics.peak, 5)}")
        appendLine("  Silence Detected: ${snapshot.audioMetrics.silenceDetected?.toString() ?: "N/A"}")
        appendLine()
        appendLine("D. PREPROCESSING & WARM-UP")
        appendLine("  Warm-Up Stage: ${snapshot.warmUp.stage.displayLabel}")
        appendLine("  Mel Buffer (real frames): ${snapshot.warmUp.melFramesBuffered}/${snapshot.warmUp.melFramesRequired}")
        appendLine("  Embedding Buffer (real frames): ${snapshot.warmUp.embeddingFramesBuffered}/${snapshot.warmUp.embeddingFramesRequired}")
        appendLine("  Mel (A/S/F): ${snapshot.melStage.attempts}/${snapshot.melStage.successes}/${snapshot.melStage.failures} | LastOK=${formatTime(snapshot.melStage.lastSuccessMs)} | Note=${snapshot.melStage.lastNote ?: "N/A"}")
        appendLine("  Mel Error: ${snapshot.melStage.lastError ?: "None"}")
        appendLine("  Embedding (A/S/F): ${snapshot.embeddingStage.attempts}/${snapshot.embeddingStage.successes}/${snapshot.embeddingStage.failures} | LastOK=${formatTime(snapshot.embeddingStage.lastSuccessMs)}")
        appendLine("  Embedding Error: ${snapshot.embeddingStage.lastError ?: "None"}")
        appendLine("  Classifier (A/S/F): ${snapshot.classifierStage.attempts}/${snapshot.classifierStage.successes}/${snapshot.classifierStage.failures} | LastOK=${formatTime(snapshot.classifierStage.lastSuccessMs)}")
        appendLine("  Classifier Error: ${snapshot.classifierStage.lastError ?: "None"}")
        appendLine()
        appendLine("E. CLASSIFIER")
        appendLine("  Active Inference Duration: ${snapshot.scoreStats.classifierActiveDurationMs / 1000L}s")
        appendLine("  Inference Count: ${snapshot.scoreStats.inferenceCount}")
        appendLine("  Latest Raw Score: ${formatFloat(snapshot.scoreStats.latestScore, 4)}")
        appendLine("  Max Raw Score: ${formatFloat(snapshot.scoreStats.maxScore, 4)}")
        appendLine("  Avg Raw Score: ${formatFloat(snapshot.scoreStats.avgScore, 4)}")
        appendLine("  Production Threshold: ${formatFloat(snapshot.productionThreshold, 2)}")
        appendLine("  Distribution <0.05 / 0.05-0.15 / 0.15-0.25: ${snapshot.scoreStats.countLt005} / ${snapshot.scoreStats.count005To015} / ${snapshot.scoreStats.count015To025}")
        appendLine("  Scores >= 0.25 / >= 0.35 / >= 0.50: ${snapshot.scoreStats.countGe025} / ${snapshot.scoreStats.countGe035} / ${snapshot.scoreStats.countGe050}")
        appendLine("  Callback Count: ${snapshot.scoreStats.callbackCount}")
        appendLine()
        appendLine("F. DETECTION")
        appendLine("  Actual Detection Count: ${snapshot.detectionCount}")
        appendLine("  Last Detection: ${formatTime(snapshot.lastDetectionMs)}")
        appendLine("  Debounce: ${snapshot.debounceMs} ms (${if (snapshot.debounceActive) "ACTIVE" else "READY"})")
        appendLine()
        appendLine("G. ERRORS")
        appendLine("  Failing Stage: ${snapshot.lastErrorStage.label}")
        appendLine("  Summary: ${snapshot.lastErrorSummary ?: "None"}")
    }

    fun formatShape(shape: List<Long>?): String = shape?.toString() ?: "N/A"

    fun formatFloat(value: Float?, decimals: Int = 4): String =
        if (value == null) "N/A" else String.format(Locale.US, "%.${decimals}f", value)

    fun formatTime(timestampMs: Long?): String {
        if (timestampMs == null || timestampMs <= 0L) return "N/A"
        return SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(timestampMs))
    }
}
