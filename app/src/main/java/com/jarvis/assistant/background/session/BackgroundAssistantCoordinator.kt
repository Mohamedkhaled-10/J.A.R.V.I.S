package com.jarvis.assistant.background.session

import com.jarvis.assistant.background.audio.BackgroundAudioOwnershipController
import com.jarvis.assistant.background.power.PartialWakeLockController
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.device.control.CommandExecutionCoordinator
import com.jarvis.assistant.device.control.ControlResult
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.ExecutionSource
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.response.GreetingAssetStatus
import com.jarvis.assistant.speech.response.GreetingPlaybackResult
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.PlaybackPriority
import com.jarvis.assistant.speech.response.VoiceResponseTemplate
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Core Phase 07 orchestrator coordinating:
 * 1. Continuous local openWakeWord standby (exact Phase 06 pipeline, threshold 0.50, debounce 2000ms).
 * 2. Strict single-recorder ownership handoff (Wake -> Release -> Verify -> Vosk -> Release -> Wake).
 * 3. Bounded single-command Vosk capture with endpoint detection and empty-speech handling.
 * 4. Existing Phase 03 [SpeechCommandBridge] / [CommandInterpreter].
 * 5. Existing Phase 04 [CommandExecutionCoordinator] with [ExecutionSource.VOICE_BACKGROUND].
 * 6. Secure single-use, expiring confirmation tokens for SHOW_POWER_MENU (never auto-executes).
 * 7. Notification state callbacks (no TTS audio in Phase 07).
 */
class BackgroundAssistantCoordinator(
    private val wakeSession: WakeSession,
    private val commandCaptureSession: CommandCaptureSession,
    private val ownershipController: BackgroundAudioOwnershipController,
    private val speechCommandBridge: SpeechCommandBridge,
    private val executionCoordinator: CommandExecutionCoordinator,
    private val microphonePermissionManager: MicrophonePermissionManager,
    private val notificationPermissionChecker: NotificationPermissionChecker,
    private val repository: BackgroundAssistantRepository,
    private val wakeLockController: PartialWakeLockController? = null,
    private val audioOutputCoordinator: JarvisAudioOutputCoordinator? = null,
    private val onNotificationUpdate: (BackgroundAssistantSnapshot) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val rearmCooldownMs: Long = DEFAULT_REARM_COOLDOWN_MS,
    private val confirmationTimeoutMs: Long = DEFAULT_CONFIRMATION_TIMEOUT_MS,
    private val wakeDebounceMs: Long = WakeWordConfiguration.DEFAULT_DEBOUNCE_MS,
    private val wakeThreshold: Float = WakeWordConfiguration.DEFAULT_THRESHOLD,
    private val captureConfig: CommandCaptureConfig = CommandCaptureConfig(),
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val sessionMutex = Mutex()
    private val running = AtomicBoolean(false)
    private val handlingWake = AtomicBoolean(false)
    private val lastWakeTimestampMs = AtomicLong(0L)

    @Volatile
    private var activeFlowJob: Job? = null

    @Volatile
    private var confirmationExpiryJob: Job? = null

    @Volatile
    private var runtimeTimerJob: Job? = null

    @Volatile
    private var pendingConfirmation: PendingConfirmation? = null

    @Volatile
    private var sessionStartMs: Long = 0L

    fun isRunning(): Boolean = running.get()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        handlingWake.set(false)
        lastWakeTimestampMs.set(0L)
        invalidatePendingConfirmation()

        sessionStartMs = clockMs()
        updateState(
            serviceState = AssistantServiceState.STARTING,
            currentModeLabel = "INITIALIZING",
            notificationText = "Initializing local assistant…",
            wakeWordStateLabel = "INITIALIZING",
            speechEngineStateLabel = "IDLE",
            startedAtMs = sessionStartMs,
            runtimeDurationMs = 0L,
            lastErrorMessage = null,
            needsForegroundAction = false,
            lowBatteryPaused = false,
            pendingConfirmation = null,
            greetingStatusLabel = audioOutputCoordinator?.snapshot?.value?.greetingInfo?.status?.displayLabel
                ?: repository.currentSnapshot().greetingStatusLabel,
        )

        activeFlowJob = scope.launch {
            try {
                // Verify mandatory runtime permissions before touching models or AudioRecord.
                if (!microphonePermissionManager.isGranted()) {
                    failAndStop("Microphone permission (RECORD_AUDIO) is required.")
                    return@launch
                }
                if (!notificationPermissionChecker.isGranted()) {
                    failAndStop("Notification permission (POST_NOTIFICATIONS) is required to show active microphone status.")
                    return@launch
                }

                updateState(
                    serviceState = AssistantServiceState.LOADING_MODELS,
                    currentModeLabel = "LOADING MODELS",
                    notificationText = "Loading local wake word and speech models…",
                    wakeModelAvailable = wakeSession.isModelAssetPresent(),
                    voskModelAvailable = commandCaptureSession.isModelAssetPresent(),
                )

                when (val wakeInit = wakeSession.ensureModelLoaded()) {
                    is WakeModelInitResult.Ready -> Unit
                    is WakeModelInitResult.Missing -> {
                        failAndStop(wakeInit.message)
                        return@launch
                    }
                    is WakeModelInitResult.Failed -> {
                        failAndStop(wakeInit.message)
                        return@launch
                    }
                }

                val voskInit = commandCaptureSession.ensureModelLoaded()
                if (voskInit.isFailure) {
                    failAndStop(
                        "Vosk speech model failed to load: ${voskInit.exceptionOrNull()?.message ?: "unknown error"}",
                    )
                    return@launch
                }

                if (!running.get()) return@launch
                startRuntimeTimer()
                enterWakeStandby()
            } catch (_: CancellationException) {
                // Clean cancellation during stop()
            } catch (t: Throwable) {
                failAndStop("Background assistant error: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    private suspend fun enterWakeStandby() {
        sessionMutex.withLock {
            if (!running.get()) return
            updateState(
                serviceState = AssistantServiceState.STARTING_WAKE_DETECTION,
                currentModeLabel = "STARTING WAKE",
                notificationText = "Starting local Jarvis wake detection…",
                wakeModelLoaded = wakeSession.isModelLoaded,
                voskModelLoaded = commandCaptureSession.isModelLoaded,
            )

            // Ensure no greeting or TTS playback is still active before restarting wake microphone.
            if (audioOutputCoordinator?.isAnyOutputActive() == true) {
                audioOutputCoordinator.stopAllOutput()
            }

            // Guarantee previous recorder is fully released before acquiring wake ownership.
            if (!ownershipController.isReleased()) {
                ownershipController.releaseVoskOwnership()
                if (!ownershipController.isReleased()) {
                    ownershipController.releaseWakeWordOwnership()
                }
            }
            if (!ownershipController.tryAcquireForWakeWord()) {
                failAndStop("Microphone is currently busy with ${ownershipController.activeGlobalOwner().displayLabel}.")
                return
            }

            try {
                wakeSession.startListening { score ->
                    handleWakeCallback(score)
                }
                updateState(
                    serviceState = AssistantServiceState.STANDBY_LISTENING,
                    micOwnership = ownershipController.currentState(),
                    wakeWordStateLabel = "STANDBY LISTENING",
                    speechEngineStateLabel = "READY (IDLE)",
                    currentModeLabel = "WAKE STANDBY",
                    notificationText = "Listening for Jarvis — processed locally",
                    needsForegroundAction = false,
                    lastErrorMessage = null,
                )
            } catch (t: Throwable) {
                ownershipController.releaseWakeWordOwnership()
                ownershipController.markAudioError()
                failAndStop("Failed to start wake word AudioRecord: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    /**
     * Handles a raw wake callback from [WakeSession]. Internal visibility allows deterministic unit testing.
     */
    internal fun handleWakeCallback(score: Float) {
        if (!running.get()) return
        if (score < wakeThreshold) return
        if (pendingConfirmation != null) return // Do not interrupt active confirmation prompt.

        val now = clockMs()
        val prev = lastWakeTimestampMs.get()
        if (prev > 0L && (now - prev) < wakeDebounceMs) return
        if (!handlingWake.compareAndSet(false, true)) return
        lastWakeTimestampMs.set(now)

        activeFlowJob = scope.launch {
            try {
                runWakeToCommandCycle(score)
            } catch (_: CancellationException) {
                // Clean cancellation during stop()
            } catch (t: Throwable) {
                updateState(
                    lastErrorMessage = "Command cycle error: ${t.message ?: t.javaClass.simpleName}",
                    notificationText = "Error during command — returning to standby",
                )
                returnToStandbyAfterCooldown()
            } finally {
                handlingWake.set(false)
            }
        }
    }

    private suspend fun runWakeToCommandCycle(wakeScore: Float) {
        // 1. Update wake-detected state & notification immediately.
        updateState(
            serviceState = AssistantServiceState.WAKE_DETECTED,
            wakeWordStateLabel = "DETECTED",
            currentModeLabel = "WAKE DETECTED",
            notificationText = "Jarvis detected — listening for your command",
            lastWakeScore = wakeScore,
            wakeSessionCount = repository.currentSnapshot().wakeSessionCount + 1,
            needsForegroundAction = false,
        )

        // 2. Stop wake AudioRecord and wait for verified release BEFORE acquiring Vosk.
        ownershipController.beginTransferToVosk()
        updateState(micOwnership = ownershipController.currentState())
        wakeSession.stopAndWaitReleased()
        ownershipController.releaseWakeWordOwnership()
        if (!ownershipController.isReleased()) {
            ownershipController.markAudioError()
            failAndStop("Microphone could not be verified released before starting Vosk.")
            return
        }

        if (!running.get()) return

        // 2b. Play the owner's ORIGINAL welcome_sir.wav strictly AFTER wake mic is released
        // and BEFORE Vosk command capture starts (never substitute TTS for the greeting).
        val output = audioOutputCoordinator
        if (output != null) {
            updateState(
                serviceState = AssistantServiceState.PLAYING_GREETING,
                micOwnership = ownershipController.currentState(),
                wakeWordStateLabel = "PAUSED (GREETING)",
                speechEngineStateLabel = "WAITING FOR GREETING",
                currentModeLabel = "GREETING",
                notificationText = "Jarvis detected — playing greeting",
                voiceResponseStateLabel = "PLAYING GREETING",
            )
            when (val greetResult = output.playOriginalGreeting(PlaybackPriority.GREETING)) {
                is GreetingPlaybackResult.Completed -> {
                    updateState(
                        greetingStatusLabel = GreetingAssetStatus.READY.displayLabel,
                        voiceResponseStateLabel = "IDLE",
                    )
                }
                GreetingPlaybackResult.Cancelled -> {
                    if (!running.get()) return
                }
                GreetingPlaybackResult.AlreadyPlaying -> Unit
                is GreetingPlaybackResult.Failed -> {
                    // Never block workflow when greeting clip is missing/corrupt; never fake with TTS.
                    updateState(
                        greetingStatusLabel = greetResult.status.displayLabel,
                        voiceResponseStateLabel = "IDLE",
                        notificationText = if (greetResult.status == GreetingAssetStatus.WELCOME_CLIP_MISSING) {
                            "Greeting clip missing — listening for your command"
                        } else {
                            "Greeting playback error — listening for your command"
                        },
                        lastErrorMessage = greetResult.message,
                    )
                }
            }
        }

        if (!running.get()) return

        // 3. Acquire exclusive ownership for Vosk & capture ONE command.
        if (!ownershipController.tryAcquireForVosk()) {
            ownershipController.markAudioError()
            failAndStop("Unable to acquire exclusive microphone ownership for Vosk.")
            return
        }
        updateState(
            serviceState = AssistantServiceState.COMMAND_LISTENING,
            micOwnership = ownershipController.currentState(),
            wakeWordStateLabel = "PAUSED (HANDOFF)",
            speechEngineStateLabel = "LISTENING",
            currentModeLabel = "COMMAND CAPTURE",
            notificationText = "Jarvis detected — listening for your command",
        )

        val captureResult = try {
            commandCaptureSession.captureSingleCommand(config = captureConfig)
        } finally {
            // 4. ALWAYS release Vosk microphone ownership right after single command capture.
            commandCaptureSession.cancel()
            ownershipController.releaseVoskOwnership()
        }

        if (!running.get()) return

        when (captureResult) {
            CommandCaptureResult.Cancelled -> {
                if (running.get()) returnToStandbyAfterCooldown()
            }
            is CommandCaptureResult.Empty -> {
                // Do NOT log empty sessions as command executions.
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    micOwnership = ownershipController.currentState(),
                    speechEngineStateLabel = "NO SPEECH",
                    currentModeLabel = "NO SPEECH",
                    notificationText = "No command heard — returning to standby",
                    lastActionResult = "No speech detected (${captureResult.reason})",
                )
                returnToStandbyAfterCooldown()
            }
            is CommandCaptureResult.Failed -> {
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    micOwnership = ownershipController.currentState(),
                    speechEngineStateLabel = "ERROR",
                    currentModeLabel = "CAPTURE ERROR",
                    notificationText = "Speech capture error — returning to standby",
                    lastErrorMessage = captureResult.message,
                )
                returnToStandbyAfterCooldown()
            }
            is CommandCaptureResult.Captured -> {
                handleCapturedTranscript(captureResult.transcript)
            }
        }
    }

    private suspend fun handleCapturedTranscript(exactTranscript: String) {
        updateState(
            serviceState = AssistantServiceState.COMMAND_PROCESSING,
            micOwnership = ownershipController.currentState(),
            speechEngineStateLabel = "PROCESSING",
            currentModeLabel = "INTERPRETING",
            notificationText = "Processing your command",
            lastRecognizedCommand = exactTranscript,
        )

        val interpretation = speechCommandBridge.interpretTranscriptFromDatabase(exactTranscript)
        when (interpretation) {
            is InterpretationResult.ConfirmedMatch -> {
                handleConfirmedMatch(interpretation)
            }
            is InterpretationResult.DynamicIntent -> {
                if (interpretation.actionType == CommandActionType.OPEN_APP) {
                    executeAutomatically(interpretation)
                } else {
                    updateState(
                        serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                        notificationText = "Unsupported command — returning to standby",
                        lastActionResult = "Unsupported dynamic action: ${interpretation.actionType.name}",
                    )
                    returnToStandbyAfterCooldown()
                }
            }
            is InterpretationResult.Suggestion -> {
                // Never auto-execute or fake-confirm fuzzy suggestions.
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    notificationText = "Command not recognized — returning to standby",
                    lastActionResult = "Fuzzy suggestion ignored: \"${interpretation.candidate.displayName}\"",
                )
                speakResponseAndWait(VoiceResponseTemplate.UNKNOWN_COMMAND)
                returnToStandbyAfterCooldown()
            }
            is InterpretationResult.Ambiguous -> {
                // Never auto-execute or fake-confirm ambiguous phrases.
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    notificationText = "Ambiguous command — returning to standby",
                    lastActionResult = "Ambiguous phrase ignored: \"$exactTranscript\"",
                )
                speakResponseAndWait(VoiceResponseTemplate.AMBIGUOUS_COMMAND)
                returnToStandbyAfterCooldown()
            }
            is InterpretationResult.NoMatch -> {
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    notificationText = "Command not recognized — returning to standby",
                    lastActionResult = "Not recognized: \"$exactTranscript\"",
                )
                speakResponseAndWait(VoiceResponseTemplate.UNKNOWN_COMMAND)
                returnToStandbyAfterCooldown()
            }
            is InterpretationResult.InvalidInput -> {
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    notificationText = "Command not recognized — returning to standby",
                    lastActionResult = "Invalid input ignored.",
                )
                speakResponseAndWait(VoiceResponseTemplate.UNKNOWN_COMMAND)
                returnToStandbyAfterCooldown()
            }
        }
    }

    private suspend fun handleConfirmedMatch(interpretation: InterpretationResult.ConfirmedMatch) {
        // Delegate validation (fresh Room reload, enabled flag, action check, confirmation gate)
        // strictly to the existing Phase 04 CommandExecutionCoordinator.
        updateState(
            serviceState = AssistantServiceState.COMMAND_EXECUTING,
            currentModeLabel = "EXECUTING",
            notificationText = "Processing your command",
        )
        val result = executionCoordinator.execute(
            interpretation = interpretation,
            source = ExecutionSource.VOICE_BACKGROUND,
            confirmedByUser = false,
        )
        if (result.status == ControlResultStatus.CONFIRMATION_REQUIRED &&
            (result.actionType == CommandActionType.SHOW_POWER_MENU || interpretation.match.requiresConfirmation)
        ) {
            beginConfirmationWait(interpretation, result)
        } else {
            finishExecutionResult(result)
        }
    }

    private suspend fun executeAutomatically(interpretation: InterpretationResult.DynamicIntent) {
        updateState(
            serviceState = AssistantServiceState.COMMAND_EXECUTING,
            currentModeLabel = "EXECUTING",
            notificationText = "Processing your command",
        )
        val result = executionCoordinator.execute(
            interpretation = interpretation,
            source = ExecutionSource.VOICE_BACKGROUND,
            confirmedByUser = false,
        )
        finishExecutionResult(result)
    }

    private fun beginConfirmationWait(
        interpretation: InterpretationResult.ConfirmedMatch,
        result: ControlResult,
    ) {
        val now = clockMs()
        val pending = PendingConfirmation(
            sessionId = UUID.randomUUID().toString(),
            token = UUID.randomUUID().toString(),
            interpretation = interpretation,
            displayName = result.displayName,
            message = if (result.actionType == CommandActionType.SHOW_POWER_MENU) {
                "JARVIS needs confirmation to open the Android power menu."
            } else {
                "Confirmation required: ${result.displayName}"
            },
            createdAtMs = now,
            expiresAtMs = now + confirmationTimeoutMs,
        )
        pendingConfirmation = pending
        confirmationExpiryJob?.cancel()
        confirmationExpiryJob = scope.launch {
            delay(confirmationTimeoutMs)
            if (pendingConfirmation?.matches(pending.sessionId, pending.token) == true) {
                invalidatePendingConfirmation()
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    pendingConfirmation = null,
                    notificationText = "Confirmation expired — returning to standby",
                    lastActionResult = "Confirmation expired for ${pending.displayName}.",
                )
                speakResponseAndWait(VoiceResponseTemplate.POWER_MENU_EXPIRED)
                returnToStandbyAfterCooldown()
            }
        }
        updateState(
            serviceState = AssistantServiceState.AWAITING_CONFIRMATION,
            currentModeLabel = "CONFIRMATION",
            notificationText = pending.message,
            pendingConfirmation = pending,
            lastActionResult = pending.message,
            lastActionStatus = ControlResultStatus.CONFIRMATION_REQUIRED,
        )
        // Speak confirmation question asynchronously while preserving notification CONFIRM / CANCEL actions.
        val spokenPrompt = if (result.actionType == CommandActionType.SHOW_POWER_MENU) {
            VoiceResponseTemplate.POWER_MENU_CONFIRMATION
        } else {
            VoiceResponseTemplate.forControlResult(result)
        }
        scope.launch {
            speakResponseAndWait(spokenPrompt)
            if (running.get() && pendingConfirmation?.matches(pending.sessionId, pending.token) == true) {
                updateState(
                    serviceState = AssistantServiceState.AWAITING_CONFIRMATION,
                    currentModeLabel = "CONFIRMATION",
                    notificationText = pending.message,
                    pendingConfirmation = pending,
                )
            }
        }
    }

    /**
     * Validates and consumes a one-time CONFIRM notification action.
     * Rejects expired, cancelled, mismatched, or replayed tokens safely.
     */
    fun confirmPendingAction(sessionId: String?, token: String?) {
        val pending = pendingConfirmation ?: return
        val now = clockMs()
        if (pending.consumed || !pending.matches(sessionId, token)) {
            return
        }
        if (pending.isExpired(now)) {
            invalidatePendingConfirmation()
            activeFlowJob = scope.launch {
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    pendingConfirmation = null,
                    notificationText = "Confirmation expired — returning to standby",
                    lastActionResult = "Confirmation expired for ${pending.displayName}.",
                )
                if (running.get()) returnToStandbyAfterCooldown()
            }
            return
        }

        // Consume atomically before launching execution so replays are impossible.
        pendingConfirmation = pending.copy(consumed = true)
        confirmationExpiryJob?.cancel()
        confirmationExpiryJob = null
        pendingConfirmation = null

        activeFlowJob = scope.launch {
            try {
                updateState(
                    serviceState = AssistantServiceState.COMMAND_EXECUTING,
                    pendingConfirmation = null,
                    currentModeLabel = "EXECUTING",
                    notificationText = "Opening Android power menu…",
                )
                val result = executionCoordinator.execute(
                    interpretation = pending.interpretation,
                    source = ExecutionSource.VOICE_BACKGROUND,
                    confirmedByUser = true,
                )
                finishExecutionResult(result)
            } catch (t: Throwable) {
                updateState(
                    lastErrorMessage = "Confirmed execution error: ${t.message ?: t.javaClass.simpleName}",
                    notificationText = "Command failed — returning to standby",
                )
                if (running.get()) returnToStandbyAfterCooldown()
            }
        }
    }

    /**
     * Cancels a pending confirmation notification action safely.
     */
    fun cancelPendingAction(sessionId: String?, token: String?) {
        val pending = pendingConfirmation ?: return
        if (!pending.matches(sessionId, token)) return
        invalidatePendingConfirmation()
        activeFlowJob = scope.launch {
            updateState(
                serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                pendingConfirmation = null,
                notificationText = "Confirmation cancelled — returning to standby",
                lastActionResult = "Cancelled ${pending.displayName}.",
            )
            speakResponseAndWait(VoiceResponseTemplate.POWER_MENU_CANCELLED)
            if (running.get()) returnToStandbyAfterCooldown()
        }
    }

    private suspend fun finishExecutionResult(result: ControlResult) {
        val feedback = buildFeedbackText(result)
        updateState(
            serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
            currentModeLabel = "FEEDBACK",
            notificationText = feedback,
            lastActionResult = result.explanation,
            lastActionStatus = result.status,
            needsForegroundAction = result.status == ControlResultStatus.NEEDS_FOREGROUND_INTERACTION,
            pendingConfirmation = null,
        )
        // Speak actual execution result strictly AFTER microphone is released & BEFORE wake restarts.
        speakResponseAndWait(VoiceResponseTemplate.forControlResult(result))
        returnToStandbyAfterCooldown()
    }

    private suspend fun speakResponseAndWait(text: String) {
        val output = audioOutputCoordinator ?: return
        if (!running.get() || !ownershipController.isReleased()) return
        if (!output.configuration.value.spokenResponsesEnabled) return
        updateState(
            serviceState = AssistantServiceState.VOICE_RESPONSE_ACTIVE,
            voiceResponseStateLabel = "VOICE_RESPONSE_ACTIVE",
            lastSpokenResponse = text,
        )
        try {
            output.speakTextAndWait(text = text, priority = PlaybackPriority.COMMAND_RESPONSE)
        } catch (_: CancellationException) {
            // Clean cancel on Stop
        } catch (_: Throwable) {
            // Never crash foreground service if TTS fails
        } finally {
            updateState(voiceResponseStateLabel = "IDLE")
        }
    }

    private suspend fun returnToStandbyAfterCooldown() {
        if (!running.get()) return
        ownershipController.beginTransferToWakeWord()
        updateState(
            serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
            micOwnership = ownershipController.currentState(),
            speechEngineStateLabel = "READY (IDLE)",
        )
        if (rearmCooldownMs > 0L) {
            delay(rearmCooldownMs)
        }
        if (running.get()) {
            enterWakeStandby()
        }
    }

    fun pauseForLowBattery(batteryPercent: Int) {
        if (!running.get()) return
        invalidatePendingConfirmation()
        activeFlowJob?.cancel()
        scope.launch {
            audioOutputCoordinator?.stopAllOutput()
            commandCaptureSession.cancel()
            wakeSession.stopAndWaitReleased()
            ownershipController.releaseAllBackgroundOwnership()
            wakeLockController?.release()
            updateState(
                serviceState = AssistantServiceState.PAUSED,
                micOwnership = ownershipController.currentState(),
                wakeWordStateLabel = "PAUSED",
                speechEngineStateLabel = "PAUSED",
                currentModeLabel = "PAUSED (BATTERY)",
                notificationText = "Assistant paused — battery critically low ($batteryPercent%)",
                lowBatteryPaused = true,
                batteryPercent = batteryPercent,
                wakeLockHeld = false,
                voiceResponseStateLabel = "IDLE",
                pendingConfirmation = null,
            )
        }
    }

    fun stop(reason: String = "Assistant stopped") {
        val wasRunning = running.getAndSet(false)
        handlingWake.set(false)
        invalidatePendingConfirmation()
        runtimeTimerJob?.cancel()
        runtimeTimerJob = null
        activeFlowJob?.cancel()
        activeFlowJob = null

        audioOutputCoordinator?.stopAllOutput()
        commandCaptureSession.cancel()
        wakeSession.release()
        ownershipController.releaseAllBackgroundOwnership()
        wakeLockController?.release()

        val elapsed = if (sessionStartMs > 0L && wasRunning) {
            (clockMs() - sessionStartMs).coerceAtLeast(0L)
        } else {
            repository.currentSnapshot().runtimeDurationMs
        }
        updateState(
            serviceState = AssistantServiceState.STOPPED,
            micOwnership = ownershipController.currentState(),
            wakeWordStateLabel = "STOPPED",
            speechEngineStateLabel = "IDLE",
            currentModeLabel = "INACTIVE",
            notificationText = reason,
            wakeModelLoaded = false,
            runtimeDurationMs = elapsed,
            wakeLockHeld = false,
            voiceResponseStateLabel = "IDLE",
            pendingConfirmation = null,
        )
    }

    fun isAudioPipelineHealthy(): Boolean {
        val state = repository.currentSnapshot().serviceState
        return running.get() && (
            state == AssistantServiceState.STANDBY_LISTENING ||
                state == AssistantServiceState.PLAYING_GREETING ||
                state == AssistantServiceState.COMMAND_LISTENING ||
                state == AssistantServiceState.WAKE_DETECTED ||
                state == AssistantServiceState.COMMAND_PROCESSING ||
                state == AssistantServiceState.COMMAND_EXECUTING ||
                state == AssistantServiceState.VOICE_RESPONSE_ACTIVE ||
                state == AssistantServiceState.RETURNING_TO_STANDBY
            )
    }

    private fun failAndStop(message: String) {
        running.set(false)
        handlingWake.set(false)
        invalidatePendingConfirmation()
        runtimeTimerJob?.cancel()
        runtimeTimerJob = null
        audioOutputCoordinator?.stopAllOutput()
        commandCaptureSession.cancel()
        wakeSession.release()
        ownershipController.releaseAllBackgroundOwnership()
        wakeLockController?.release()

        updateState(
            serviceState = AssistantServiceState.ERROR,
            micOwnership = ownershipController.currentState(),
            wakeWordStateLabel = "ERROR",
            speechEngineStateLabel = "IDLE",
            currentModeLabel = "ERROR",
            notificationText = "Assistant stopped — $message",
            wakeModelLoaded = false,
            wakeLockHeld = false,
            voiceResponseStateLabel = "IDLE",
            lastErrorMessage = message,
            pendingConfirmation = null,
        )
    }

    private fun invalidatePendingConfirmation() {
        confirmationExpiryJob?.cancel()
        confirmationExpiryJob = null
        pendingConfirmation = null
    }

    private fun startRuntimeTimer() {
        runtimeTimerJob?.cancel()
        runtimeTimerJob = scope.launch {
            while (running.get()) {
                val elapsed = (clockMs() - sessionStartMs).coerceAtLeast(0L)
                repository.updateSnapshot {
                    it.copy(
                        runtimeDurationMs = elapsed,
                        wakeLockHeld = wakeLockController?.isHeld?.value ?: false,
                        wakeLockError = wakeLockController?.lastError?.value,
                    )
                }
                delay(1_000L)
            }
        }
    }

    private fun updateState(
        serviceState: AssistantServiceState = repository.currentSnapshot().serviceState,
        micOwnership: BackgroundMicOwnershipState = repository.currentSnapshot().micOwnership,
        wakeWordStateLabel: String = repository.currentSnapshot().wakeWordStateLabel,
        speechEngineStateLabel: String = repository.currentSnapshot().speechEngineStateLabel,
        currentModeLabel: String = repository.currentSnapshot().currentModeLabel,
        notificationText: String = repository.currentSnapshot().notificationText,
        wakeModelAvailable: Boolean = repository.currentSnapshot().wakeModelAvailable,
        voskModelAvailable: Boolean = repository.currentSnapshot().voskModelAvailable,
        wakeModelLoaded: Boolean = repository.currentSnapshot().wakeModelLoaded,
        voskModelLoaded: Boolean = repository.currentSnapshot().voskModelLoaded,
        lastWakeScore: Float? = repository.currentSnapshot().lastWakeScore,
        lastRecognizedCommand: String? = repository.currentSnapshot().lastRecognizedCommand,
        lastActionResult: String? = repository.currentSnapshot().lastActionResult,
        lastActionStatus: ControlResultStatus? = repository.currentSnapshot().lastActionStatus,
        needsForegroundAction: Boolean = repository.currentSnapshot().needsForegroundAction,
        startedAtMs: Long = repository.currentSnapshot().startedAtMs,
        runtimeDurationMs: Long = repository.currentSnapshot().runtimeDurationMs,
        wakeSessionCount: Int = repository.currentSnapshot().wakeSessionCount,
        wakeLockHeld: Boolean = wakeLockController?.isHeld?.value ?: false,
        batteryPercent: Int? = repository.currentSnapshot().batteryPercent,
        lowBatteryPaused: Boolean = repository.currentSnapshot().lowBatteryPaused,
        pendingConfirmation: PendingConfirmation? = repository.currentSnapshot().pendingConfirmation,
        greetingStatusLabel: String = repository.currentSnapshot().greetingStatusLabel,
        voiceResponseStateLabel: String = repository.currentSnapshot().voiceResponseStateLabel,
        lastSpokenResponse: String? = repository.currentSnapshot().lastSpokenResponse,
        lastErrorMessage: String? = repository.currentSnapshot().lastErrorMessage,
    ) {
        val next = repository.currentSnapshot().copy(
            serviceState = serviceState,
            micOwnership = micOwnership,
            wakeWordStateLabel = wakeWordStateLabel,
            speechEngineStateLabel = speechEngineStateLabel,
            currentModeLabel = currentModeLabel,
            notificationText = notificationText,
            wakeModelAvailable = wakeModelAvailable,
            voskModelAvailable = voskModelAvailable,
            wakeModelLoaded = wakeModelLoaded,
            voskModelLoaded = voskModelLoaded,
            notificationPermissionGranted = notificationPermissionChecker.isGranted(),
            microphonePermissionGranted = microphonePermissionManager.isGranted(),
            lastWakeScore = lastWakeScore,
            lastRecognizedCommand = lastRecognizedCommand,
            lastActionResult = lastActionResult,
            lastActionStatus = lastActionStatus,
            needsForegroundAction = needsForegroundAction,
            startedAtMs = startedAtMs,
            runtimeDurationMs = runtimeDurationMs,
            wakeSessionCount = wakeSessionCount,
            wakeLockHeld = wakeLockHeld,
            wakeLockError = wakeLockController?.lastError?.value,
            batteryPercent = batteryPercent,
            lowBatteryPaused = lowBatteryPaused,
            pendingConfirmation = pendingConfirmation,
            greetingStatusLabel = greetingStatusLabel,
            voiceResponseStateLabel = voiceResponseStateLabel,
            lastSpokenResponse = lastSpokenResponse,
            lastErrorMessage = lastErrorMessage,
        )
        repository.setSnapshot(next)
        onNotificationUpdate(next)
    }

    private fun buildFeedbackText(result: ControlResult): String = when (result.status) {
        ControlResultStatus.SUCCESS -> when (result.actionType) {
            CommandActionType.RETURN_HOME -> "Returning to Home"
            CommandActionType.LOCK_SCREEN -> "Screen lock requested"
            CommandActionType.SHOW_POWER_MENU -> "Android power menu opened — manual shutdown required"
            CommandActionType.OPEN_APP -> result.displayName
            CommandActionType.MEDIA_PLAY_PAUSE -> "Media play/pause toggled"
            CommandActionType.CUSTOM -> "Command executed — returning to standby"
        }
        ControlResultStatus.NEEDS_FOREGROUND_INTERACTION -> "Open JARVIS to complete this action"
        ControlResultStatus.APP_NOT_INSTALLED -> "App not installed — returning to standby"
        ControlResultStatus.AMBIGUOUS_APP -> "Multiple matching apps — open JARVIS to choose"
        ControlResultStatus.SERVICE_DISABLED,
        ControlResultStatus.SERVICE_NOT_CONNECTED,
        -> "Enable Accessibility Service for ${result.displayName}"
        ControlResultStatus.COMMAND_DISABLED -> "Command is disabled — returning to standby"
        else -> "Command failed (${result.status.label}) — returning to standby"
    }

    companion object {
        const val DEFAULT_REARM_COOLDOWN_MS = 1_000L
        const val DEFAULT_CONFIRMATION_TIMEOUT_MS = 30_000L
    }
}
