package com.jarvis.assistant

import android.media.MediaRecorder
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandAlias
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.speech.engine.GrammarBuildStatus
import com.jarvis.assistant.speech.engine.ModelLoadResult
import com.jarvis.assistant.speech.engine.RecognitionMode
import com.jarvis.assistant.speech.engine.SpeechModelManager
import com.jarvis.assistant.speech.farfield.AdaptiveSpeechEndpointDetector
import com.jarvis.assistant.speech.farfield.AndroidAudioEffectsController
import com.jarvis.assistant.speech.farfield.AudioCaptureTelemetry
import com.jarvis.assistant.speech.farfield.AudioEffectsStatus
import com.jarvis.assistant.speech.farfield.AudioInputSourceOption
import com.jarvis.assistant.speech.farfield.BenchmarkAcousticCondition
import com.jarvis.assistant.speech.farfield.BenchmarkDistanceBand
import com.jarvis.assistant.speech.farfield.BenchmarkMetricsCalculator
import com.jarvis.assistant.speech.farfield.FarFieldBenchmarkEngine
import com.jarvis.assistant.speech.farfield.FarFieldSettings
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.farfield.HeadsetMicPreference
import com.jarvis.assistant.speech.farfield.InMemoryFarFieldSettingsStore
import com.jarvis.assistant.speech.farfield.ModelSwitchResult
import com.jarvis.assistant.speech.farfield.SpeechModelTier
import com.jarvis.assistant.speech.farfield.SwitchableSpeechModelManager
import com.jarvis.assistant.speech.farfield.VoiceAccuracyCorpus
import com.jarvis.assistant.speech.farfield.VoiceRecognitionProfile
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.integration.TranscriptAcceptanceStatus
import com.jarvis.assistant.speech.model.SpeechErrorCode
import com.jarvis.assistant.speech.model.SpeechRecognitionError
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FarFieldVoiceIntelligenceTest {

    @Test
    fun `settings repository keeps STABLE default and reverts cleanly`() {
        val repo = FarFieldSettingsRepository(InMemoryFarFieldSettingsStore())
        assertEquals(VoiceRecognitionProfile.STABLE, repo.current().profile)
        assertEquals(AudioInputSourceOption.VOICE_RECOGNITION, repo.current().inputSource)
        assertEquals(HeadsetMicPreference.AUTO, repo.current().headsetMicPreference)
        assertFalse(repo.current().noiseSuppressorEnabled)
        assertFalse(repo.current().automaticGainControlEnabled)
        assertFalse(repo.current().adaptiveVadEnabled)

        repo.selectProfile(VoiceRecognitionProfile.FAR_FIELD_EXPERIMENTAL)
        repo.selectInputSource(AudioInputSourceOption.UNPROCESSED)
        repo.selectHeadsetMicPreference(HeadsetMicPreference.HEADSET_MICROPHONE)
        assertEquals(VoiceRecognitionProfile.FAR_FIELD_EXPERIMENTAL, repo.current().profile)
        assertTrue(repo.current().adaptiveVadEnabled)
        assertTrue(repo.current().noiseSuppressorEnabled)
        assertTrue(repo.current().automaticGainControlEnabled)

        repo.resetToStableDefault()
        assertEquals(FarFieldSettings.STABLE_DEFAULT, repo.current())
    }

    @Test
    fun `adaptive endpoint detector measures real silence clipping adaptive noise floor and trailing margin`() {
        val policy = FarFieldSettings(profile = VoiceRecognitionProfile.FAR_FIELD_EXPERIMENTAL).resolveCapturePolicy()
        val detector = AdaptiveSpeechEndpointDetector(policy, initialSessionStartMs = 1_000L)

        // Zero PCM produces exact 0 RMS and no clipping.
        val silentBytes = ByteArray(1_024)
        val silent = detector.processChunk(silentBytes, silentBytes.size, 1_050L)
        assertEquals(0f, silent.rms, 0.0001f)
        assertEquals(0, silent.peakAmplitude)
        assertFalse(silent.clippingDetected)
        assertFalse(silent.isSpeechActive)

        // Feed low steady fan-like floor (~0.004 amplitude) for a few frames.
        val floorPcm = sinePcm16(amplitude = 140, samples = 512)
        for (i in 0 until 6) {
            detector.processChunk(floorPcm, floorPcm.size, 1_100L + i * 32L)
        }

        // Far-field speech chunk (~0.03 amplitude) triggers speech detection.
        val farSpeechPcm = sinePcm16(amplitude = 1_200, samples = 512)
        val speechAnalysis = detector.processChunk(farSpeechPcm, farSpeechPcm.size, 1_350L)
        assertTrue(speechAnalysis.isSpeechActive)
        assertTrue(speechAnalysis.heardSpeech)
        assertFalse(speechAnalysis.isSilenceEndpointReached)

        // Immediately dropping to quiet right after speech MUST preserve trailing words before silence window expires.
        val justAfterSpeech = detector.processChunk(floorPcm, floorPcm.size, 1_800L)
        assertFalse(justAfterSpeech.isSilenceEndpointReached)

        // Exceeding silenceAfterSpeechMs + trailingWordHangoverMs triggers clean endpoint.
        val afterHangover = detector.processChunk(
            floorPcm,
            floorPcm.size,
            1_350L + policy.silenceAfterSpeechMs + policy.trailingWordHangoverMs + 100L,
        )
        assertTrue(afterHangover.isSilenceEndpointReached)

        // Saturated clipping samples (>= 32760) report clipping honestly.
        val clippedPcm = sinePcm16(amplitude = 32_765, samples = 512)
        val clipped = detector.processChunk(clippedPcm, clippedPcm.size, 5_000L)
        assertTrue(clipped.clippingDetected)
        assertTrue(clipped.peakAmplitude >= 32_760)
    }

    @Test
    fun `audio effects controller avoids double processing on VOICE_COMMUNICATION and handles unsupported effects safely`() {
        val controller = AndroidAudioEffectsController(
            isNsAvailableFn = { true },
            isAgcAvailableFn = { true },
        )
        val status = controller.attach(
            audioSessionId = 42,
            audioSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            requestNoiseSuppressor = true,
            requestAutomaticGainControl = true,
        )
        assertTrue(status.doubleProcessingAvoided)
        assertFalse(status.noiseSuppressorEnabled)
        assertFalse(status.automaticGainControlEnabled)
        controller.release()

        val unavailableController = AndroidAudioEffectsController(
            isNsAvailableFn = { false },
            isAgcAvailableFn = { false },
        )
        val unavailable = unavailableController.attach(
            audioSessionId = 42,
            audioSource = MediaRecorder.AudioSource.UNPROCESSED,
            requestNoiseSuppressor = true,
            requestAutomaticGainControl = true,
        )
        assertFalse(unavailable.noiseSuppressorAvailable)
        assertFalse(unavailable.automaticGainControlAvailable)
        assertFalse(unavailable.noiseSuppressorEnabled)
        assertFalse(unavailable.automaticGainControlEnabled)
        unavailableController.release()
    }

    @Test
    fun `switchable model manager reports real local availability enforces single model and restores STANDARD on candidate failure`() = runTest {
        val standard = FakeSpeechModelManager(
            modelId = SpeechModelTier.STANDARD.modelId,
            assetPresent = true,
            failWithError = null,
        )
        val corruptHigh = FakeSpeechModelManager(
            modelId = SpeechModelTier.HIGH_ACCURACY.modelId,
            assetPresent = true,
            failWithError = SpeechRecognitionError(
                code = SpeechErrorCode.OUT_OF_MEMORY,
                message = "Simulated OOM loading large graph",
            ),
        )
        val absentHigh = FakeSpeechModelManager(
            modelId = SpeechModelTier.HIGH_ACCURACY.modelId,
            assetPresent = false,
            failWithError = null,
        )

        // When candidate assets are NOT bundled, discoverAvailableModels reports isAvailableLocally = false.
        val offlineMissingManager = SwitchableSpeechModelManager(standard, absentHigh)
        val missingList = offlineMissingManager.discoverAvailableModels()
        assertTrue(missingList.first { it.tier == SpeechModelTier.STANDARD }.isAvailableLocally)
        assertFalse(missingList.first { it.tier == SpeechModelTier.HIGH_ACCURACY }.isAvailableLocally)

        // Switching to missing candidate returns FallbackRestored without corrupting STANDARD.
        val missingSwitch = offlineMissingManager.switchToTier(SpeechModelTier.HIGH_ACCURACY)
        assertTrue(missingSwitch is ModelSwitchResult.FallbackRestored)
        assertEquals(SpeechModelTier.STANDARD, offlineMissingManager.activeTierSnapshot())

        // With available candidate that fails OOM on load, manager stops capture first, never loads 2 models, and restores STANDARD.
        val oomManager = SwitchableSpeechModelManager(standard, corruptHigh)
        oomManager.loadModel()
        assertEquals(1, oomManager.loadedModelCount())

        var stopCaptureInvoked = false
        val switchRes = oomManager.switchToTier(SpeechModelTier.HIGH_ACCURACY) {
            stopCaptureInvoked = true
        }
        assertTrue(stopCaptureInvoked)
        assertTrue(switchRes is ModelSwitchResult.FallbackRestored)
        assertEquals(SpeechModelTier.STANDARD, oomManager.activeTierSnapshot())
        assertTrue(standard.isLoaded)
        assertFalse(corruptHigh.isLoaded)
        assertEquals(1, oomManager.loadedModelCount())

        // Valid candidate switches cleanly with single-model guarantee.
        val validHigh = FakeSpeechModelManager(
            modelId = SpeechModelTier.HIGH_ACCURACY.modelId,
            assetPresent = true,
            failWithError = null,
        )
        val workingSwitchMgr = SwitchableSpeechModelManager(standard, validHigh)
        workingSwitchMgr.loadModel()
        val okRes = workingSwitchMgr.switchToTier(SpeechModelTier.HIGH_ACCURACY)
        assertTrue(okRes is ModelSwitchResult.Switched)
        assertEquals(SpeechModelTier.HIGH_ACCURACY, workingSwitchMgr.activeTierSnapshot())
        assertFalse(standard.isLoaded)
        assertTrue(validHigh.isLoaded)
        assertEquals(1, workingSwitchMgr.loadedModelCount())
    }

    @Test
    fun `benchmark metrics and engine compute real WER CER false acceptances and clear session cleanly`() = runTest {
        assertEquals(0.0, BenchmarkMetricsCalculator.wordErrorRate("open whatsapp", "Open WhatsApp!"), 0.0001)
        assertEquals(1.0, BenchmarkMetricsCalculator.wordErrorRate("open whatsapp", "open weight app"), 0.0001)
        assertEquals(0.5, BenchmarkMetricsCalculator.wordErrorRate("open whatsapp", "open google"), 0.0001)
        assertTrue(BenchmarkMetricsCalculator.charErrorRate("open whatsapp", "open weight app") > 0.2)

        val commands = listOf(
            CommandItem(
                id = 1L,
                intentId = "NAV_HOME",
                displayName = "Go Home",
                description = "Navigate Home",
                category = CommandCategory.SYSTEM,
                actionType = CommandActionType.RETURN_HOME,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                isBuiltIn = true,
                requiresConfirmation = false,
                createdAt = 1L,
                updatedAt = 1L,
                aliases = listOf(CommandAlias(1L, 1L, "go home", "go home")),
            ),
        )
        val installedApps = listOf(
            InstalledAppModel(packageName = "com.whatsapp", label = "WhatsApp", normalizedLabel = "whatsapp"),
            InstalledAppModel(packageName = "com.spotify.music", label = "Spotify", normalizedLabel = "spotify"),
        )
        val bridge = SpeechCommandBridge(
            commandInterpreter = CommandInterpreter(),
            appResolver = { _, name ->
                val norm = name?.trim()?.lowercase().orEmpty()
                val matched = installedApps.firstOrNull { it.normalizedLabel == norm }
                if (matched != null) AppResolutionResult.Resolved(matched) else AppResolutionResult.NotInstalled(name.orEmpty())
            },
        )
        val engine = FarFieldBenchmarkEngine(speechCommandBridge = bridge, clockMs = { 99_000L })
        val whatsappPhrase = VoiceAccuracyCorpus.PHRASES.first { it.id == "app_whatsapp" }
        engine.selectPhrase(whatsappPhrase)
        engine.selectDistance(BenchmarkDistanceBand.FAR_2_0M)
        engine.selectCondition(BenchmarkAcousticCondition.FAN_AC)

        val telemetry = AudioCaptureTelemetry(
            activeSourceLabel = "VOICE_RECOGNITION",
            routedInputDeviceName = "Built-in Mic",
            inputRms = 0.08f,
            peakAmplitude = 3_200,
            ambientNoiseRms = 0.005f,
            audioEffectsStatus = AudioEffectsStatus(statusSummary = "NS:ON"),
        )

        // Exact command match run
        val exactRun = engine.evaluateCapturedResult(
            result = SpeechRecognitionResult(
                transcript = "open whatsapp",
                durationMs = 640L,
                recognitionMode = RecognitionMode.COMMAND_GRAMMAR,
                grammarStatus = GrammarBuildStatus.READY,
                grammarPhraseCount = 12,
            ),
            telemetry = telemetry,
            settings = FarFieldSettings(profile = VoiceRecognitionProfile.CLEAR_SPEECH),
            modelId = SpeechModelTier.STANDARD.modelId,
            commands = commands,
        )
        assertTrue(exactRun.exactMatch)
        assertTrue(exactRun.commandMatched)
        assertFalse(exactRun.falseAcceptance)
        assertEquals(TranscriptAcceptanceStatus.ACCEPTED, exactRun.acceptanceStatus)

        // Misrecognition triggering a DIFFERENT command must flag falseAcceptance = true
        val wrongCommandRun = engine.evaluateCapturedResult(
            result = SpeechRecognitionResult(
                transcript = "open spotify",
                durationMs = 710L,
                recognitionMode = RecognitionMode.COMMAND_GRAMMAR,
                grammarStatus = GrammarBuildStatus.READY,
                grammarPhraseCount = 12,
            ),
            telemetry = telemetry,
            settings = FarFieldSettings(profile = VoiceRecognitionProfile.CLEAR_SPEECH),
            modelId = SpeechModelTier.STANDARD.modelId,
            commands = commands,
        )
        assertFalse(wrongCommandRun.exactMatch)
        assertFalse(wrongCommandRun.commandMatched)
        assertTrue(wrongCommandRun.falseAcceptance)
        assertEquals(2, engine.state.value.stats.totalRuns)
        assertEquals(1, engine.state.value.stats.falseAcceptanceCount)

        val report = engine.buildSummaryReport()
        assertTrue(report.contains("False Acceptances: 1"))

        engine.clearResults()
        assertTrue(engine.state.value.runs.isEmpty())
        assertEquals(0, engine.state.value.stats.totalRuns)
    }

    private fun sinePcm16(amplitude: Int, samples: Int): ByteArray {
        val out = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val sample = (amplitude * sin(2.0 * PI * i / 16.0)).roundToInt().coerceIn(-32768, 32767)
            out[i * 2] = (sample and 0xFF).toByte()
            out[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private class FakeSpeechModelManager(
        override val modelId: String,
        private val assetPresent: Boolean,
        private val failWithError: SpeechRecognitionError?,
    ) : SpeechModelManager<String> {
        private var loaded: String? = null
        override val isLoaded: Boolean get() = loaded != null
        override val loadedModel: String? get() = loaded

        override fun isAssetModelPresent(): Boolean = assetPresent
        override fun validateModelDirectory(directory: File): Boolean = assetPresent
        override suspend fun ensureExtracted(): ModelLoadResult<File> =
            ModelLoadResult.Loaded(File("/tmp/$modelId"), "/tmp/$modelId")

        override suspend fun loadModel(): ModelLoadResult<String> {
            if (failWithError != null) return ModelLoadResult.Failed(failWithError)
            loaded = "loaded:$modelId"
            return ModelLoadResult.Loaded(loaded!!, "/tmp/$modelId")
        }

        override fun unloadModel() {
            loaded = null
        }
    }
}
