package com.jarvis.assistant.ui.lab

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.audio.AudioRouteState
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.speech.engine.SpeechEngineSnapshot
import com.jarvis.assistant.speech.engine.SpeechRecognitionEngine
import com.jarvis.assistant.speech.farfield.BenchmarkAcousticCondition
import com.jarvis.assistant.speech.farfield.BenchmarkDistanceBand
import com.jarvis.assistant.speech.farfield.FarFieldBenchmarkEngine
import com.jarvis.assistant.speech.farfield.FarFieldBenchmarkSessionState
import com.jarvis.assistant.speech.farfield.FarFieldSettings
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.farfield.VoiceAccuracyCorpus
import com.jarvis.assistant.speech.farfield.VoiceCorpusPhrase
import com.jarvis.assistant.speech.model.SpeechEngineState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VoiceAccuracyLabUiState(
    val speechSnapshot: SpeechEngineSnapshot = SpeechEngineSnapshot(),
    val farFieldSettings: FarFieldSettings = FarFieldSettings.STABLE_DEFAULT,
    val audioRouteState: AudioRouteState = AudioRouteState(),
    val benchmarkSession: FarFieldBenchmarkSessionState = FarFieldBenchmarkSessionState(),
    val lastStatusNote: String? = null,
)

class VoiceAccuracyLabViewModel(
    private val speechRecognitionEngine: SpeechRecognitionEngine,
    private val farFieldBenchmarkEngine: FarFieldBenchmarkEngine,
    private val farFieldSettingsRepository: FarFieldSettingsRepository? = null,
    private val audioRouteMonitor: AudioRouteMonitor? = null,
    private val commandRepository: CommandRepository? = null,
    private val usageModeManager: com.jarvis.assistant.companion.mode.AssistantUsageModeManager? = null,
) : ViewModel() {

    private val noteFlow = MutableStateFlow<String?>(null)
    private var activeRunJob: Job? = null

    private val _uiState = MutableStateFlow(
        VoiceAccuracyLabUiState(
            speechSnapshot = speechRecognitionEngine.snapshot.value,
            farFieldSettings = farFieldSettingsRepository?.current() ?: FarFieldSettings.STABLE_DEFAULT,
            audioRouteState = audioRouteMonitor?.currentState() ?: AudioRouteState(),
            benchmarkSession = farFieldBenchmarkEngine.state.value,
        ),
    )
    val uiState: StateFlow<VoiceAccuracyLabUiState> = _uiState.asStateFlow()

    init {
        val settingsFlow = farFieldSettingsRepository?.settings
            ?: flowOf(FarFieldSettings.STABLE_DEFAULT)
        val routeFlow = audioRouteMonitor?.state ?: flowOf(AudioRouteState())
        viewModelScope.launch {
            combine(
                speechRecognitionEngine.snapshot,
                settingsFlow,
                routeFlow,
                farFieldBenchmarkEngine.state,
                noteFlow,
            ) { speechSnap, settings, route, bench, note ->
                VoiceAccuracyLabUiState(
                    speechSnapshot = speechSnap,
                    farFieldSettings = settings,
                    audioRouteState = route,
                    benchmarkSession = bench,
                    lastStatusNote = note,
                )
            }.collect { _uiState.value = it }
        }
        if (usageModeManager != null) {
            viewModelScope.launch {
                usageModeManager.settings.collect { modeSettings ->
                    if (modeSettings.activeMode == com.jarvis.assistant.companion.mode.AssistantUsageMode.DISCREET) {
                        if (activeRunJob?.isActive == true ||
                            farFieldBenchmarkEngine.state.value.isCapturingRun ||
                            isSpeechEngineBusy(speechRecognitionEngine.snapshot.value.engineState)
                        ) {
                            activeRunJob?.cancel()
                            activeRunJob = null
                            farFieldBenchmarkEngine.setCapturingRun(false)
                            speechRecognitionEngine.cancelListening()
                            noteFlow.value = "Capture stopped — Discreet Mode activated."
                        }
                    }
                }
            }
        }
    }

    fun selectPhrase(phrase: VoiceCorpusPhrase) {
        farFieldBenchmarkEngine.selectPhrase(phrase)
    }

    fun selectDistance(distance: BenchmarkDistanceBand) {
        farFieldBenchmarkEngine.selectDistance(distance)
    }

    fun selectCondition(condition: BenchmarkAcousticCondition) {
        farFieldBenchmarkEngine.selectCondition(condition)
    }

    fun loadModel() {
        noteFlow.value = "Loading offline Vosk model…"
        viewModelScope.launch {
            val loaded = speechRecognitionEngine.loadModel()
            if (!loaded) {
                noteFlow.value = speechRecognitionEngine.snapshot.value.lastError?.message
                    ?: "Unable to load Vosk speech model."
            } else {
                noteFlow.value = "Vosk speech model loaded."
            }
        }
    }

    fun startBenchmarkCapture() {
        audioRouteMonitor?.refresh()
        val snap = speechRecognitionEngine.snapshot.value
        if (!snap.isModelLoaded) {
            noteFlow.value = "Load the offline Vosk model before running a voice accuracy test."
            return
        }
        if (isSpeechEngineBusy(snap.engineState)) {
            noteFlow.value = "Speech engine is currently busy (${snap.engineState.displayLabel})."
            return
        }
        val baselineResult = snap.finalResult
        farFieldBenchmarkEngine.setCapturingRun(true)
        noteFlow.value = "Speak \"${farFieldBenchmarkEngine.state.value.selectedPhrase.phrase}\" cleanly, then tap Stop or pause."

        activeRunJob?.cancel()
        activeRunJob = viewModelScope.launch {
            val started = speechRecognitionEngine.startListening()
            if (!started) {
                farFieldBenchmarkEngine.setCapturingRun(false)
                noteFlow.value = speechRecognitionEngine.snapshot.value.lastError?.message
                    ?: "Could not start microphone capture (check permission or active service)."
                return@launch
            }
            val finishedSnap = speechRecognitionEngine.snapshot.first { next ->
                val busy = isSpeechEngineBusy(next.engineState)
                val changedResult = next.finalResult != null && next.finalResult !== baselineResult
                !busy && (changedResult || next.lastError != null || next.engineState == SpeechEngineState.READY || next.engineState == SpeechEngineState.RESULT_AVAILABLE)
            }
            val captured = finishedSnap.finalResult
            if (captured != null && captured !== baselineResult) {
                val commands = try {
                    commandRepository?.observeCommands()?.first()
                } catch (_: Throwable) {
                    null
                }
                val run = farFieldBenchmarkEngine.evaluateCapturedResult(
                    result = captured,
                    telemetry = finishedSnap.telemetry,
                    settings = farFieldSettingsRepository?.current() ?: FarFieldSettings.STABLE_DEFAULT,
                    modelId = finishedSnap.modelId,
                    commands = commands,
                )
                noteFlow.value = "Recorded: \"${run.actualTranscript}\" (${run.commandVerdictSummary})"
            } else {
                farFieldBenchmarkEngine.setCapturingRun(false)
                noteFlow.value = finishedSnap.lastError?.message ?: "No transcript captured during test run."
            }
        }
    }

    fun stopBenchmarkCapture() {
        speechRecognitionEngine.stopListening()
    }

    fun cancelBenchmarkCapture() {
        activeRunJob?.cancel()
        activeRunJob = null
        farFieldBenchmarkEngine.setCapturingRun(false)
        speechRecognitionEngine.cancelListening()
        noteFlow.value = "Benchmark capture cancelled."
    }

    fun clearRuns() {
        farFieldBenchmarkEngine.clearResults()
        noteFlow.value = "Cleared session benchmark runs."
    }

    fun onHostBackgrounded() {
        if (isSpeechEngineBusy(speechRecognitionEngine.snapshot.value.engineState) ||
            farFieldBenchmarkEngine.state.value.isCapturingRun
        ) {
            cancelBenchmarkCapture()
        }
        speechRecognitionEngine.onAppBackgrounded()
    }

    private fun isSpeechEngineBusy(state: SpeechEngineState): Boolean =
        state == SpeechEngineState.LOADING_MODEL ||
            state == SpeechEngineState.LISTENING ||
            state == SpeechEngineState.PROCESSING

    override fun onCleared() {
        activeRunJob?.cancel()
        super.onCleared()
    }

    companion object {
        fun factory(
            speechRecognitionEngine: SpeechRecognitionEngine,
            farFieldBenchmarkEngine: FarFieldBenchmarkEngine,
            farFieldSettingsRepository: FarFieldSettingsRepository? = null,
            audioRouteMonitor: AudioRouteMonitor? = null,
            commandRepository: CommandRepository? = null,
            usageModeManager: com.jarvis.assistant.companion.mode.AssistantUsageModeManager? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return VoiceAccuracyLabViewModel(
                    speechRecognitionEngine = speechRecognitionEngine,
                    farFieldBenchmarkEngine = farFieldBenchmarkEngine,
                    farFieldSettingsRepository = farFieldSettingsRepository,
                    audioRouteMonitor = audioRouteMonitor,
                    commandRepository = commandRepository,
                    usageModeManager = usageModeManager,
                ) as T
            }
        }
    }
}
