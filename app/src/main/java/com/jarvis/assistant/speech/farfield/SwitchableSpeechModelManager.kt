package com.jarvis.assistant.speech.farfield

import com.jarvis.assistant.speech.engine.ModelLoadResult
import com.jarvis.assistant.speech.engine.SpeechModelManager
import com.jarvis.assistant.speech.model.SpeechErrorCode
import com.jarvis.assistant.speech.model.SpeechRecognitionError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

sealed interface ModelSwitchResult {
    data class Switched(
        val activeTier: SpeechModelTier,
        val activeModelId: String,
    ) : ModelSwitchResult

    data class FallbackRestored(
        val attemptedTier: SpeechModelTier,
        val restoredTier: SpeechModelTier,
        val restoredModelId: String,
        val reason: String,
    ) : ModelSwitchResult

    data class Failed(
        val attemptedTier: SpeechModelTier,
        val error: SpeechRecognitionError,
    ) : ModelSwitchResult
}

/**
 * Single-model-at-a-time coordinator implementing [SpeechModelManager].
 *
 * Guarantees:
 * - Preserves `vosk-model-small-en-us-0.15` ([SpeechModelTier.STANDARD]) untouched as primary baseline.
 * - Reports optional candidate models ([SpeechModelTier.HIGH_ACCURACY]) ONLY if actually bundled/installed;
 *   never fabricates selectable model stubs.
 * - Stops any active speech capture before unloading/switching so no recognizer accesses a freed model.
 * - Automatically cleans up and restores [SpeechModelTier.STANDARD] if switching to an experimental/larger
 *   model fails with corruption, missing assets, or OutOfMemoryError.
 */
class SwitchableSpeechModelManager<T>(
    private val standardManager: SpeechModelManager<T>,
    private val highAccuracyManager: SpeechModelManager<T>? = null,
    initialTier: SpeechModelTier = SpeechModelTier.STANDARD,
) : SpeechModelManager<T> {

    private val switchMutex = Mutex()

    @Volatile
    private var currentTier: SpeechModelTier = if (
        initialTier == SpeechModelTier.HIGH_ACCURACY &&
        highAccuracyManager?.isAssetModelPresent() == true
    ) {
        SpeechModelTier.HIGH_ACCURACY
    } else {
        SpeechModelTier.STANDARD
    }

    private val _activeTier = MutableStateFlow(currentTier)
    val activeTier: StateFlow<SpeechModelTier> = _activeTier.asStateFlow()

    private fun managerFor(tier: SpeechModelTier): SpeechModelManager<T>? = when (tier) {
        SpeechModelTier.STANDARD -> standardManager
        SpeechModelTier.HIGH_ACCURACY -> highAccuracyManager
    }

    private fun activeDelegate(): SpeechModelManager<T> =
        managerFor(currentTier) ?: standardManager

    override val modelId: String
        get() = activeDelegate().modelId

    override val isLoaded: Boolean
        get() = activeDelegate().isLoaded

    override val loadedModel: T?
        get() = activeDelegate().loadedModel

    fun activeTierSnapshot(): SpeechModelTier = currentTier

    fun loadedModelCount(): Int {
        var count = 0
        if (standardManager.isLoaded) count++
        if (highAccuracyManager != null && highAccuracyManager !== standardManager && highAccuracyManager.isLoaded) {
            count++
        }
        return count
    }

    fun discoverAvailableModels(): List<AvailableSpeechModelInfo> {
        val standardPresent = standardManager.isAssetModelPresent()
        val highPresent = highAccuracyManager?.isAssetModelPresent() == true
        return buildList {
            add(
                AvailableSpeechModelInfo(
                    tier = SpeechModelTier.STANDARD,
                    modelId = standardManager.modelId,
                    displayName = SpeechModelTier.STANDARD.displayName,
                    isAvailableLocally = standardPresent,
                    isActive = currentTier == SpeechModelTier.STANDARD,
                    statusNote = if (standardPresent) {
                        "Bundled offline baseline (~40 MB)"
                    } else {
                        "Bundled assets missing"
                    },
                ),
            )
            add(
                AvailableSpeechModelInfo(
                    tier = SpeechModelTier.HIGH_ACCURACY,
                    modelId = highAccuracyManager?.modelId ?: SpeechModelTier.HIGH_ACCURACY.modelId,
                    displayName = SpeechModelTier.HIGH_ACCURACY.displayName,
                    isAvailableLocally = highPresent,
                    isActive = currentTier == SpeechModelTier.HIGH_ACCURACY,
                    statusNote = if (highPresent) {
                        "Optional high-accuracy model verified locally"
                    } else {
                        "Not bundled in APK (baseline model preserved to protect RAM & storage)"
                    },
                ),
            )
        }
    }

    override fun isAssetModelPresent(): Boolean = activeDelegate().isAssetModelPresent()

    override fun validateModelDirectory(directory: File): Boolean =
        activeDelegate().validateModelDirectory(directory)

    override suspend fun ensureExtracted(): ModelLoadResult<File> =
        activeDelegate().ensureExtracted()

    override suspend fun loadModel(): ModelLoadResult<T> = switchMutex.withLock {
        val primary = activeDelegate()
        val result = primary.loadModel()
        if (result is ModelLoadResult.Failed && currentTier != SpeechModelTier.STANDARD) {
            // Safe fallback to STANDARD when candidate tier fails on load.
            primary.unloadModel()
            currentTier = SpeechModelTier.STANDARD
            _activeTier.value = SpeechModelTier.STANDARD
            return@withLock standardManager.loadModel()
        }
        result
    }

    override fun unloadModel() {
        standardManager.unloadModel()
        if (highAccuracyManager != null && highAccuracyManager !== standardManager) {
            highAccuracyManager.unloadModel()
        }
    }

    /**
     * Switches cleanly between available models. Never keeps two models loaded at once.
     */
    suspend fun switchToTier(
        targetTier: SpeechModelTier,
        stopActiveCaptureBeforeUnload: () -> Unit = {},
    ): ModelSwitchResult = switchMutex.withLock {
        val targetManager = managerFor(targetTier)
        if (targetManager == null || !targetManager.isAssetModelPresent()) {
            val error = SpeechRecognitionError(
                code = SpeechErrorCode.MODEL_ASSETS_MISSING,
                message = "${targetTier.displayName} is not bundled locally. Standard model preserved.",
            )
            return@withLock if (targetTier != SpeechModelTier.STANDARD) {
                currentTier = SpeechModelTier.STANDARD
                _activeTier.value = SpeechModelTier.STANDARD
                ModelSwitchResult.FallbackRestored(
                    attemptedTier = targetTier,
                    restoredTier = SpeechModelTier.STANDARD,
                    restoredModelId = standardManager.modelId,
                    reason = error.message,
                )
            } else {
                ModelSwitchResult.Failed(targetTier, error)
            }
        }

        if (currentTier == targetTier && targetManager.isLoaded) {
            return@withLock ModelSwitchResult.Switched(
                activeTier = currentTier,
                activeModelId = targetManager.modelId,
            )
        }

        // 1. Stop active capture / recognizers before unloading current model.
        stopActiveCaptureBeforeUnload()

        // 2. Unload EVERY loaded model first so two Vosk Models never coexist in RAM.
        standardManager.unloadModel()
        if (highAccuracyManager != null && highAccuracyManager !== standardManager) {
            highAccuracyManager.unloadModel()
        }

        // 3. Load target model cleanly.
        return@withLock when (val loaded = targetManager.loadModel()) {
            is ModelLoadResult.Loaded -> {
                currentTier = targetTier
                _activeTier.value = targetTier
                ModelSwitchResult.Switched(
                    activeTier = targetTier,
                    activeModelId = targetManager.modelId,
                )
            }
            is ModelLoadResult.Failed -> {
                targetManager.unloadModel()
                if (targetTier != SpeechModelTier.STANDARD) {
                    currentTier = SpeechModelTier.STANDARD
                    _activeTier.value = SpeechModelTier.STANDARD
                    val restored = standardManager.loadModel()
                    if (restored is ModelLoadResult.Loaded) {
                        ModelSwitchResult.FallbackRestored(
                            attemptedTier = targetTier,
                            restoredTier = SpeechModelTier.STANDARD,
                            restoredModelId = standardManager.modelId,
                            reason = loaded.error.message,
                        )
                    } else {
                        ModelSwitchResult.Failed(targetTier, loaded.error)
                    }
                } else {
                    ModelSwitchResult.Failed(targetTier, loaded.error)
                }
            }
        }
    }
}
