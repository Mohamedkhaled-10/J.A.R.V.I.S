package com.jarvis.assistant.wakeword.engine

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import com.jarvis.assistant.wakeword.model.WakeWordValidationResult
import java.io.FileNotFoundException

/**
 * Validates the presence and ONNX tensor metadata of the custom Jarvis wake word model.
 *
 * Never substitutes any built-in openWakeWord model (`hey_jarvis`, `alexa`, `hey_mycroft`).
 */
interface WakeWordModelManager {
    fun isModelFilePresent(assetPath: String = WakeWordConfiguration.MODEL_ASSET_PATH): Boolean
    fun validateModel(assetPath: String = WakeWordConfiguration.MODEL_ASSET_PATH): WakeWordValidationResult
}

class AndroidWakeWordModelManager(
    context: Context,
) : WakeWordModelManager {

    private val appContext = context.applicationContext

    override fun isModelFilePresent(assetPath: String): Boolean {
        return try {
            appContext.assets.open(assetPath).use { stream ->
                stream.available() >= 0
            }
            true
        } catch (_: FileNotFoundException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    override fun validateModel(assetPath: String): WakeWordValidationResult {
        val bytes = try {
            appContext.assets.open(assetPath).use { it.readBytes() }
        } catch (_: FileNotFoundException) {
            return WakeWordValidationResult.Missing(
                assetPath = assetPath,
                message = "JARVIS WAKE WORD MODEL NOT INSTALLED. Place ${WakeWordConfiguration.MODEL_FILE_NAME} in ${WakeWordConfiguration.MODEL_PROJECT_PATH}.",
            )
        } catch (t: Throwable) {
            return WakeWordValidationResult.Invalid(
                assetPath = assetPath,
                reason = "Unable to read asset $assetPath: ${t.message ?: "I/O error"}",
            )
        }

        if (bytes.isEmpty()) {
            return WakeWordValidationResult.Invalid(
                assetPath = assetPath,
                reason = "Model file $assetPath is empty (0 bytes).",
            )
        }

        return inspectOnnxMetadata(assetPath = assetPath, modelBytes = bytes)
    }

    private fun inspectOnnxMetadata(
        assetPath: String,
        modelBytes: ByteArray,
    ): WakeWordValidationResult {
        var options: OrtSession.SessionOptions? = null
        var session: OrtSession? = null
        return try {
            // Do NOT close the process-wide OrtEnvironment singleton; openWakeWord reuses it.
            val env = OrtEnvironment.getEnvironment()
            options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1)
                setInterOpNumThreads(1)
            }
            session = env.createSession(modelBytes, options)

            val inputTensor = session.inputInfo.values.firstOrNull()?.info as? TensorInfo
            val outputTensor = session.outputInfo.values.firstOrNull()?.info as? TensorInfo

            val inputShape = inputTensor?.shape?.toList().orEmpty()
            val outputShape = outputTensor?.shape?.toList().orEmpty()

            if (!isShapeCompatible(inputShape, WakeWordConfiguration.EXPECTED_INPUT_SHAPE)) {
                return WakeWordValidationResult.Invalid(
                    assetPath = assetPath,
                    reason = "Unexpected input tensor shape $inputShape (expected ${WakeWordConfiguration.EXPECTED_INPUT_SHAPE.toList()}).",
                )
            }
            if (!isShapeCompatible(outputShape, WakeWordConfiguration.EXPECTED_OUTPUT_SHAPE)) {
                return WakeWordValidationResult.Invalid(
                    assetPath = assetPath,
                    reason = "Unexpected output tensor shape $outputShape (expected ${WakeWordConfiguration.EXPECTED_OUTPUT_SHAPE.toList()}).",
                )
            }

            val inputName = session.inputNames.firstOrNull()
            val outputName = session.outputNames.firstOrNull()
            val sha256 = com.jarvis.assistant.wakeword.diagnostic.InstrumentedOpenWakeWordDetector.computeSha256Hex(modelBytes)

            WakeWordValidationResult.Valid(
                assetPath = assetPath,
                byteSize = modelBytes.size.toLong(),
                inputShape = inputShape,
                outputShape = outputShape,
                sha256 = sha256,
                inputName = inputName,
                outputName = outputName,
            )
        } catch (t: Throwable) {
            WakeWordValidationResult.Invalid(
                assetPath = assetPath,
                reason = "ONNX validation failed: ${t.message ?: t.javaClass.simpleName}",
            )
        } finally {
            try {
                session?.close()
            } catch (_: Throwable) {
                // Safe cleanup
            }
            try {
                options?.close()
            } catch (_: Throwable) {
                // Safe cleanup
            }
        }
    }

    companion object {
        /**
         * Accepts exact dimension matches or dynamic batch dimension (`-1`) in position 0.
         */
        internal fun isShapeCompatible(actual: List<Long>, expected: LongArray): Boolean {
            if (actual.size != expected.size) return false
            return expected.indices.all { idx ->
                val actualDim = actual[idx]
                val expectedDim = expected[idx]
                actualDim == expectedDim || (idx == 0 && actualDim <= 0L)
            }
        }
    }
}
