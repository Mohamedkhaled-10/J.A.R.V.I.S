package com.jarvis.assistant.speech.engine

import android.content.Context
import android.content.res.AssetManager
import com.jarvis.assistant.core.common.AppConstants
import com.jarvis.assistant.speech.model.SpeechErrorCode
import com.jarvis.assistant.speech.model.SpeechRecognitionError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vosk.Model
import java.io.File
import java.io.IOException

sealed interface ModelLoadResult<out T> {
    data class Loaded<T>(val model: T, val modelPath: String) : ModelLoadResult<T>
    data class Failed(val error: SpeechRecognitionError) : ModelLoadResult<Nothing>
}

interface SpeechModelManager<T> {
    val modelId: String
    val isLoaded: Boolean
    val loadedModel: T?
    fun isAssetModelPresent(): Boolean
    fun validateModelDirectory(directory: File): Boolean
    suspend fun ensureExtracted(): ModelLoadResult<File>
    suspend fun loadModel(): ModelLoadResult<T>
    fun unloadModel()
}

/**
 * Manages lazy, single-instance offline extraction and initialization of the official
 * bundled Vosk English model (`vosk-model-small-en-us-0.15`).
 *
 * - NEVER downloads from the internet at runtime.
 * - Extracts from APK assets strictly into app-private internal storage (`filesDir`).
 * - Prevents duplicate concurrent initialization with a [Mutex].
 * - Verifies `uuid` and required Vosk acoustic/graph/ivector files before marking READY.
 */
class VoskSpeechModelManager(
    context: Context,
    override val modelId: String = AppConstants.VOICE_MODEL_ID,
    private val assetFolderName: String = DEFAULT_ASSET_FOLDER,
    private val targetFolderName: String = DEFAULT_TARGET_FOLDER,
    private val modelFactory: (String) -> Model = { path -> Model(path) },
) : SpeechModelManager<Model> {

    private val appContext = context.applicationContext
    private val mutex = Mutex()

    @Volatile
    private var modelInstance: Model? = null

    override val isLoaded: Boolean get() = modelInstance != null
    override val loadedModel: Model? get() = modelInstance

    private val targetDir: File
        get() = File(appContext.filesDir, targetFolderName)

    override fun isAssetModelPresent(): Boolean {
        val assetManager = appContext.assets
        return try {
            REQUIRED_RELATIVE_FILES.all { rel ->
                assetManager.open("$assetFolderName/$rel").use { true }
            }
        } catch (_: IOException) {
            false
        }
    }

    override fun validateModelDirectory(directory: File): Boolean {
        if (!directory.exists() || !directory.isDirectory) return false
        return REQUIRED_RELATIVE_FILES.all { rel ->
            val file = File(directory, rel)
            file.exists() && file.isFile && file.length() > 0L
        }
    }

    override suspend fun ensureExtracted(): ModelLoadResult<File> = withContext(Dispatchers.IO) {
        mutex.withLock {
            extractLocked()
        }
    }

    override suspend fun loadModel(): ModelLoadResult<Model> = withContext(Dispatchers.IO) {
        mutex.withLock {
            modelInstance?.let { existing ->
                return@withLock ModelLoadResult.Loaded(existing, targetDir.absolutePath)
            }

            val extraction = extractLocked()
            if (extraction is ModelLoadResult.Failed) {
                return@withLock extraction
            }
            val extractedDir = (extraction as ModelLoadResult.Loaded<File>).model

            if (!validateModelDirectory(extractedDir)) {
                return@withLock ModelLoadResult.Failed(
                    SpeechRecognitionError(
                        code = SpeechErrorCode.MODEL_INVALID,
                        message = "Extracted Vosk model directory is incomplete or invalid.",
                    ),
                )
            }

            try {
                val created = modelFactory(extractedDir.absolutePath)
                modelInstance = created
                ModelLoadResult.Loaded(created, extractedDir.absolutePath)
            } catch (e: UnsatisfiedLinkError) {
                ModelLoadResult.Failed(
                    SpeechRecognitionError(
                        code = SpeechErrorCode.NATIVE_LIBRARY_ERROR,
                        message = "Failed to load native Vosk library: ${e.message ?: "UnsatisfiedLinkError"}",
                        recoverable = false,
                    ),
                )
            } catch (e: OutOfMemoryError) {
                ModelLoadResult.Failed(
                    SpeechRecognitionError(
                        code = SpeechErrorCode.OUT_OF_MEMORY,
                        message = "Insufficient memory to load the offline speech model (~300 MB required).",
                    ),
                )
            } catch (e: IOException) {
                ModelLoadResult.Failed(
                    SpeechRecognitionError(
                        code = SpeechErrorCode.MODEL_CORRUPT,
                        message = "Failed to initialize Vosk model: ${e.message ?: "IO error"}",
                    ),
                )
            } catch (t: Throwable) {
                ModelLoadResult.Failed(
                    SpeechRecognitionError(
                        code = SpeechErrorCode.MODEL_INIT_FAILED,
                        message = t.message ?: "Unexpected error initializing Vosk model.",
                    ),
                )
            }
        }
    }

    override fun unloadModel() {
        val current = modelInstance
        modelInstance = null
        try {
            current?.close()
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }

    private fun extractLocked(): ModelLoadResult<File> {
        val assets = appContext.assets
        val bundledUuid = readAssetText(assets, "$assetFolderName/uuid")?.trim()
        if (bundledUuid.isNullOrEmpty()) {
            return ModelLoadResult.Failed(
                SpeechRecognitionError(
                    code = SpeechErrorCode.MODEL_ASSETS_MISSING,
                    message = "Bundled Vosk model assets ($assetFolderName) are missing required uuid file.",
                    recoverable = false,
                ),
            )
        }

        val currentUuidFile = File(targetDir, "uuid")
        if (currentUuidFile.exists() &&
            currentUuidFile.readText().trim() == bundledUuid &&
            validateModelDirectory(targetDir)
        ) {
            return ModelLoadResult.Loaded(targetDir, targetDir.absolutePath)
        }

        if (!isAssetModelPresent()) {
            return ModelLoadResult.Failed(
                SpeechRecognitionError(
                    code = SpeechErrorCode.MODEL_ASSETS_MISSING,
                    message = "Bundled Vosk English model files are missing from APK assets.",
                    recoverable = false,
                ),
            )
        }

        val stagingDir = File(appContext.filesDir, "${targetFolderName}_tmp")
        return try {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            copyAssetRecursively(assets, assetFolderName, stagingDir)

            if (!validateModelDirectory(stagingDir)) {
                stagingDir.deleteRecursively()
                return ModelLoadResult.Failed(
                    SpeechRecognitionError(
                        code = SpeechErrorCode.MODEL_CORRUPT,
                        message = "Model extraction completed but required files failed integrity verification.",
                    ),
                )
            }

            if (targetDir.exists()) targetDir.deleteRecursively()
            val renamed = stagingDir.renameTo(targetDir)
            if (!renamed) {
                stagingDir.copyRecursively(targetDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            if (!validateModelDirectory(targetDir)) {
                return ModelLoadResult.Failed(
                    SpeechRecognitionError(
                        code = SpeechErrorCode.MODEL_EXTRACTION_FAILED,
                        message = "Unable to verify extracted Vosk model in app-private storage.",
                    ),
                )
            }
            ModelLoadResult.Loaded(targetDir, targetDir.absolutePath)
        } catch (e: OutOfMemoryError) {
            stagingDir.deleteRecursively()
            ModelLoadResult.Failed(
                SpeechRecognitionError(
                    code = SpeechErrorCode.OUT_OF_MEMORY,
                    message = "Insufficient memory while extracting speech model.",
                ),
            )
        } catch (e: IOException) {
            stagingDir.deleteRecursively()
            ModelLoadResult.Failed(
                SpeechRecognitionError(
                    code = SpeechErrorCode.MODEL_EXTRACTION_FAILED,
                    message = "Model extraction failed: ${e.message ?: "IO error"}",
                ),
            )
        }
    }

    private fun readAssetText(assets: AssetManager, path: String): String? = try {
        assets.open(path).bufferedReader().use { it.readText() }
    } catch (_: IOException) {
        null
    }

    private fun copyAssetRecursively(assets: AssetManager, assetPath: String, destFile: File) {
        val children = assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            destFile.parentFile?.mkdirs()
            assets.open(assetPath).use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 16 * 1024)
                }
            }
        } else {
            destFile.mkdirs()
            children.forEach { child ->
                copyAssetRecursively(
                    assets = assets,
                    assetPath = "$assetPath/$child",
                    destFile = File(destFile, child),
                )
            }
        }
    }

    companion object {
        const val DEFAULT_ASSET_FOLDER = "model-en-us"
        const val DEFAULT_TARGET_FOLDER = "vosk-model-en-us"

        val REQUIRED_RELATIVE_FILES = listOf(
            "am/final.mdl",
            "conf/mfcc.conf",
            "conf/model.conf",
            "graph/Gr.fst",
            "graph/HCLr.fst",
            "ivector/final.ie",
            "uuid",
        )
    }
}
