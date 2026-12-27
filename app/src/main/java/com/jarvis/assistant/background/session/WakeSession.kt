package com.jarvis.assistant.background.session

import android.content.Context
import com.jarvis.assistant.wakeword.diagnostic.InstrumentedOpenWakeWordDetector
import com.jarvis.assistant.wakeword.diagnostic.MelExtractionMode
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticTracker
import com.jarvis.assistant.wakeword.engine.WakeWordDetectorHandle
import com.jarvis.assistant.wakeword.engine.WakeWordModelManager
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import com.jarvis.assistant.wakeword.model.WakeWordValidationResult
import com.jarvis.assistant.wakeword.repository.WakeWordSettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Result of initializing or verifying the wake word model for background standby.
 */
sealed interface WakeModelInitResult {
    data object Ready : WakeModelInitResult
    data class Missing(val message: String) : WakeModelInitResult
    data class Failed(val message: String) : WakeModelInitResult
}

/**
 * Interface wrapping the Phase 06 wake word detector for background standby & clean testing.
 */
interface WakeSession {
    val isModelLoaded: Boolean
    val isListening: Boolean
    fun isModelAssetPresent(): Boolean
    suspend fun ensureModelLoaded(): WakeModelInitResult
    fun startListening(onWakeDetected: (score: Float) -> Unit)
    suspend fun stopAndWaitReleased()
    suspend fun stopAndVerifyReleased(): Boolean {
        stopAndWaitReleased()
        return !isListening
    }
    fun release()
}

/**
 * Background wake word session reusing the exact corrected Phase 06 openWakeWord pipeline:
 * - Custom `assets/wakeword/jarvis.onnx` (415,224 bytes, unchanged)
 * - `ALL_TIME_FRAMES` (all 8 mel frames, 1280 fresh + 480 context = 1760 window)
 * - Signed `int16 -> float32` (no /32768)
 * - 1 embedding per chunk, 76 real mel frames, 16 real embeddings, empty buffer init
 * - Production threshold `0.50f` and debounce `2000L`
 */
class OpenWakeWordBackgroundWakeSession(
    context: Context,
    private val modelManager: WakeWordModelManager,
    private val settingsRepository: WakeWordSettingsRepository,
    private val diagnosticTracker: WakeWordDiagnosticTracker,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val detectorFactory: (WakeWordConfiguration) -> WakeWordDetectorHandle = { cfg ->
        val diag = diagnosticTracker.current()
        InstrumentedOpenWakeWordDetector(
            context = context.applicationContext,
            config = cfg,
            tracker = diagnosticTracker,
            audioSourceOption = diag.selectedAudioSource,
            melExtractionMode = MelExtractionMode.ALL_TIME_FRAMES,
        )
    },
) : WakeSession {

    @Volatile
    private var detector: WakeWordDetectorHandle? = null

    @Volatile
    private var listening = false

    override val isModelLoaded: Boolean get() = detector != null
    override val isListening: Boolean
        get() {
            if (!listening) return false
            val active = detector
            return when {
                active == null -> false
                active is InstrumentedOpenWakeWordDetector -> !active.isAudioReleased
                else -> true
            }
        }

    override fun isModelAssetPresent(): Boolean {
        val path = settingsRepository.loadConfiguration().modelAssetPath
        return modelManager.isModelFilePresent(path)
    }

    override suspend fun ensureModelLoaded(): WakeModelInitResult = withContext(ioDispatcher) {
        if (detector != null) {
            return@withContext WakeModelInitResult.Ready
        }
        val config = settingsRepository.loadConfiguration()
        // Enforce production pipeline defaults for background standby.
        val bgConfig = config.copy(
            threshold = maxOf(config.threshold, WakeWordConfiguration.MIN_THRESHOLD),
            debounceMs = config.debounceMs.coerceIn(
                WakeWordConfiguration.MIN_DEBOUNCE_MS,
                WakeWordConfiguration.MAX_DEBOUNCE_MS,
            ),
        )
        // Ensure observation-only mode is OFF when real background service is actively listening.
        diagnosticTracker.setObservationOnlyMode(false)
        diagnosticTracker.setMelExtractionMode(MelExtractionMode.ALL_TIME_FRAMES)
        diagnosticTracker.updateConfiguration(bgConfig.threshold, bgConfig.debounceMs)

        when (val validation = modelManager.validateModel(bgConfig.modelAssetPath)) {
            is WakeWordValidationResult.Missing -> WakeModelInitResult.Missing(validation.message)
            is WakeWordValidationResult.Invalid -> WakeModelInitResult.Failed(validation.reason)
            is WakeWordValidationResult.Valid -> {
                try {
                    val created = detectorFactory(bgConfig)
                    detector = created
                    WakeModelInitResult.Ready
                } catch (t: Throwable) {
                    detector = null
                    WakeModelInitResult.Failed(
                        "Failed to initialize wake word ONNX sessions: ${t.message ?: t.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    override fun startListening(onWakeDetected: (score: Float) -> Unit) {
        val active = detector ?: throw IllegalStateException("Wake word model is not loaded.")
        if (listening) {
            if (active is InstrumentedOpenWakeWordDetector && active.isAudioReleased) {
                listening = false
            } else {
                return
            }
        }
        listening = true
        try {
            active.start(onWakeDetected)
        } catch (t: Throwable) {
            listening = false
            throw t
        }
    }

    override suspend fun stopAndWaitReleased() {
        stopAndVerifyReleased()
    }

    override suspend fun stopAndVerifyReleased(): Boolean = withContext(ioDispatcher) {
        val active = detector ?: run {
            listening = false
            return@withContext true
        }
        return@withContext try {
            active.stop()
            val released = if (active is InstrumentedOpenWakeWordDetector) {
                active.isAudioReleased
            } else {
                true
            }
            if (released) {
                listening = false
            }
            released
        } catch (_: Throwable) {
            false
        }
    }

    override fun release() {
        listening = false
        val active = detector
        detector = null
        try {
            active?.stop()
        } catch (_: Throwable) {
            // Safe cleanup
        }
        try {
            active?.release()
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }
}
