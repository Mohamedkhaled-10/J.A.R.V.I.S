package com.jarvis.assistant.background.session

import com.jarvis.assistant.background.audio.BackgroundAudioOwnershipController
import com.jarvis.assistant.background.power.PartialWakeLockController
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.companion.mode.SpeechOutputCategory
import com.jarvis.assistant.companion.voice.CompanionVoiceCommandHandler
import com.jarvis.assistant.companion.voice.CompanionVoiceCommandMatchers
import com.jarvis.assistant.device.control.CommandExecutionCoordinator
import com.jarvis.assistant.device.control.ControlResult
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.ExecutionSource
import com.jarvis.assistant.device.control.PendingAppLaunch
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.notifications.service.NotificationProcessingCoordinator
import com.jarvis.assistant.notifications.service.PendingNotificationAnnouncement
import com.jarvis.assistant.notifications.voice.NotificationAnnouncementFormatter
import com.jarvis.assistant.notifications.voice.NotificationCommandMatchers
import com.jarvis.assistant.notifications.voice.NotificationVoiceQueryHandler
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.model.CandidateSelectionReason
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.response.GreetingAssetStatus
import com.jarvis.assistant.speech.response.GreetingPlaybackResult
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.PlaybackPriority
import com.jarvis.assistant.speech.response.SpeechPlaybackResult
import com.jarvis.assistant.speech.response.VoiceResponseTemplate
import com.jarvis.assistant.speech.response.WakeAcknowledgementProvider
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Core service-owned orchestrator coordinating Phase 07/08/09:
 * 1. Continuous local openWakeWord standby (exact Phase 06 pipeline).
 * 2. Strict exclusive single-recorder microphone ownership across Wake Word, Vosk, Greeting, and TTS.
 * 3. First wake per explicit user [start] session plays unmodified `welcome_sir.wav` **exactly once**.
 *    Subsequent wakes in the same session play randomized non-repeating offline TTS acknowledgements.
 * 4. Continuous multi-turn conversation loop (no repeat wake word required between commands).
 * 5. Dedicated high-priority exact `STAND_BY` command returning cleanly to `WAKE_WORD_STANDBY`
 *    while keeping the Background Assistant Foreground Service running.
 * 6. Cancellation-safe, user-adjustable inactivity timeout (`30s`, `60s` default, `90s`, `120s`, `Never`)
 *    reset ONLY by meaningful recognized speech/commands (never ambient noise RMS alone).
 * 7. Honest execution & app-launch reporting with user-mediated notification fallback on Android 16 BAL.
 * 8. Secure single-use, expiring confirmation tokens for SHOW_POWER_MENU (never auto-executes).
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
    private val continuousConversationEnabled: Boolean = true,
    private val postTtsGuardMs: Long = DEFAULT_POST_TTS_GUARD_MS,
    private val wakeAcknowledgementProvider: WakeAcknowledgementProvider = WakeAcknowledgementProvider(),
    private val timeoutOverrideMs: Long? = null,
    private val notificationProcessingCoordinator: NotificationProcessingCoordinator? = null,
    private val notificationVoiceQueryHandler: NotificationVoiceQueryHandler? = null,
    private val usageModeManager: AssistantUsageModeManager? = null,
    private val companionVoiceCommandHandler: CompanionVoiceCommandHandler? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val sessionMutex = Mutex()
    private val stateLock = Any()
    private val running = AtomicBoolean(false)
    private val handlingWake = AtomicBoolean(false)
    private val conversationActive = AtomicBoolean(false)
    private val hasPlayedInitialGreeting = AtomicBoolean(false)
    private val sessionGeneration = AtomicLong(0L)
    private val conversationGeneration = AtomicLong(0L)
    private val drainGeneration = AtomicLong(0L)
    private val lastWakeTimestampMs = AtomicLong(0L)
    private val lastMeaningfulSpeechMs = AtomicLong(0L)

    @Volatile
    private var activeFlowJob: Job? = null

    @Volatile
    private var confirmationExpiryJob: Job? = null

    @Volatile
    private var runtimeTimerJob: Job? = null

    @Volatile
    private var inactivityTimerJob: Job? = null

    @Volatile
    private var notificationDrainJob: Job? = null

    @Volatile
    private var pendingConfirmation: PendingConfirmation? = null

    @Volatile
    private var sessionStartMs: Long = 0L

    fun isRunning(): Boolean = running.get()

    fun startedAtMs(): Long = sessionStartMs

    fun isConversationActive(): Boolean = conversationActive.get()

    fun hasPlayedGreetingForCurrentSession(): Boolean = hasPlayedInitialGreeting.get()

    fun recentDiagnosticEvents(): List<HandoffDiagnosticEvent> = repository.currentDiagnosticEvents()

    /**
     * Triggers safe playback of queued notification announcements ONLY when Background Assistant is
     * actively running in WAKE_WORD_STANDBY and not inside an active conversation or confirmation.
     */
    fun notifyNotificationQueued() {
        if (!running.get()) return
        val jobToStart: Job = synchronized(stateLock) {
            if (conversationActive.get() || handlingWake.get() || pendingConfirmation != null) return
            if (repository.currentSnapshot().conversationState != ConversationState.WAKE_WORD_STANDBY) return
            if (notificationDrainJob?.isActive == true) return
            val sessionGen = sessionGeneration.get()
            val expectedConvGen = conversationGeneration.get()
            val drainGen = drainGeneration.incrementAndGet()
            val job = scope.launch(start = CoroutineStart.LAZY) {
                drainPendingNotificationAnnouncements(sessionGen, expectedConvGen, drainGen)
            }
            notificationDrainJob = job
            job
        }
        jobToStart.start()
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val sessionGen = sessionGeneration.incrementAndGet()
        val convGen = conversationGeneration.incrementAndGet()
        drainGeneration.incrementAndGet()
        handlingWake.set(false)
        conversationActive.set(false)
        hasPlayedInitialGreeting.set(false)
        wakeAcknowledgementProvider.reset()
        lastWakeTimestampMs.set(0L)
        lastMeaningfulSpeechMs.set(0L)
        cancelInactivityTimer()
        invalidatePendingConfirmation()
        notificationDrainJob?.cancel()
        notificationDrainJob = null

        sessionStartMs = clockMs()
        mutateState { prev ->
            prev.copy(
                serviceState = AssistantServiceState.STARTING,
                conversationState = ConversationState.SERVICE_STOPPED,
                hasPlayedInitialGreeting = false,
                lastWakeAcknowledgement = null,
                conversationTimeoutOption = repository.currentSettings().conversationTimeoutOption,
                pendingAppLaunch = null,
                currentModeLabel = "INITIALIZING",
                notificationText = "Initializing local assistant…",
                wakeWordStateLabel = "INITIALIZING",
                speechEngineStateLabel = "IDLE",
                startedAtMs = sessionStartMs,
                runtimeDurationMs = 0L,
                lastErrorMessage = null,
                lastErrorCategory = CommandCaptureErrorCategory.NONE,
                needsForegroundAction = false,
                lowBatteryPaused = false,
                pendingConfirmation = null,
                greetingStatusLabel = audioOutputCoordinator?.snapshot?.value?.greetingInfo?.status?.displayLabel
                    ?: prev.greetingStatusLabel,
            )
        }
        recordHandoffEvent(
            sessionGen = sessionGen,
            convGen = convGen,
            eventType = HandoffDiagnosticEventType.SESSION_STARTED,
        )

        activeFlowJob = scope.launch {
            try {
                if (!microphonePermissionManager.isGranted()) {
                    failAndStop(
                        "Microphone permission (RECORD_AUDIO) is required.",
                        CommandCaptureErrorCategory.PERMISSION_DENIED,
                    )
                    return@launch
                }
                if (!notificationPermissionChecker.isGranted()) {
                    failAndStop(
                        "Notification permission (POST_NOTIFICATIONS) is required to show active microphone status.",
                        CommandCaptureErrorCategory.PERMISSION_DENIED,
                    )
                    return@launch
                }

                mutateState {
                    it.copy(
                        serviceState = AssistantServiceState.LOADING_MODELS,
                        currentModeLabel = "LOADING MODELS",
                        notificationText = "Loading local wake word and speech models…",
                        wakeModelAvailable = wakeSession.isModelAssetPresent(),
                        voskModelAvailable = commandCaptureSession.isModelAssetPresent(),
                    )
                }

                when (val wakeInit = wakeSession.ensureModelLoaded()) {
                    is WakeModelInitResult.Ready -> Unit
                    is WakeModelInitResult.Missing -> {
                        failAndStop(wakeInit.message, CommandCaptureErrorCategory.MODEL_UNAVAILABLE)
                        return@launch
                    }
                    is WakeModelInitResult.Failed -> {
                        failAndStop(wakeInit.message, CommandCaptureErrorCategory.MODEL_UNAVAILABLE)
                        return@launch
                    }
                }

                val voskInit = commandCaptureSession.ensureModelLoaded()
                if (voskInit.isFailure) {
                    failAndStop(
                        "Vosk speech model failed to load: ${voskInit.exceptionOrNull()?.message ?: "unknown error"}",
                        CommandCaptureErrorCategory.MODEL_UNAVAILABLE,
                    )
                    return@launch
                }

                if (!isCurrentSession(sessionGen)) return@launch
                startRuntimeTimer(sessionGen)
                enterWakeStandby(sessionGen, convGen)
            } catch (_: CancellationException) {
                // Clean cancellation during stop()
            } catch (t: Throwable) {
                if (isCurrentSession(sessionGen)) {
                    failAndStop(
                        "Background assistant error: ${t.message ?: t.javaClass.simpleName}",
                        CommandCaptureErrorCategory.UNEXPECTED_ERROR,
                    )
                }
            }
        }
    }

    /**
     * Explicit user or UI request to exit continuous conversation and return to wake-word standby
     * WITHOUT stopping the Background Assistant Foreground Service.
     */
    fun requestStandBy() {
        if (!running.get()) return
        val sessionGen = sessionGeneration.get()
        val currentConvState = repository.currentSnapshot().conversationState
        if (!conversationActive.get() && currentConvState == ConversationState.WAKE_WORD_STANDBY) {
            return
        }
        val wasInConversation = conversationActive.getAndSet(false)
        val newConvGen = conversationGeneration.incrementAndGet()
        drainGeneration.incrementAndGet()
        cancelInactivityTimer()
        invalidatePendingConfirmation()
        notificationDrainJob?.cancel()
        notificationDrainJob = null
        activeFlowJob?.cancel()
        commandCaptureSession.cancel()
        audioOutputCoordinator?.stopAllOutput()
        recordHandoffEvent(
            sessionGen = sessionGen,
            convGen = newConvGen,
            eventType = HandoffDiagnosticEventType.STAND_BY_REQUESTED,
        )

        activeFlowJob = scope.launch {
            try {
                if (!isCurrentConversation(sessionGen, newConvGen)) return@launch
                ownershipController.releaseVoskOwnership()
                if (wasInConversation && ownershipController.isReleased()) {
                    speakResponseAndWait(
                        text = VoiceResponseTemplate.STAND_BY_RESPONSE,
                        sessionGen = sessionGen,
                        convGen = newConvGen,
                        updateConvState = true,
                    )
                }
                if (newConvGen == conversationGeneration.get()) {
                    handlingWake.set(false)
                }
                returnToStandbyAfterCooldown(sessionGen, newConvGen)
            } catch (_: CancellationException) {
                // Clean cancel
            } finally {
                if (newConvGen == conversationGeneration.get()) {
                    handlingWake.set(false)
                }
            }
        }
    }

    /**
     * Applies a newly selected inactivity timeout safely by cancelling any obsolete timer.
     */
    fun onConversationTimeoutChanged(option: ConversationTimeoutOption) {
        updateState(conversationTimeoutOption = option)
        val sessionGen = sessionGeneration.get()
        val convGen = conversationGeneration.get()
        if (!running.get() || !conversationActive.get()) {
            cancelInactivityTimer()
            return
        }
        scheduleInactivityTimer(sessionGen = sessionGen, convGen = convGen, optionOverride = option)
    }

    private suspend fun enterWakeStandby(
        sessionGen: Long,
        expectedConvGen: Long = conversationGeneration.get(),
    ) {
        val entered = sessionMutex.withLock {
            if (!isCurrentConversation(sessionGen, expectedConvGen) || conversationActive.get() || handlingWake.get()) {
                recordHandoffEvent(
                    sessionGen = sessionGen,
                    convGen = expectedConvGen,
                    eventType = HandoffDiagnosticEventType.STANDBY_SKIPPED_STALE,
                    detail = "convActive=${conversationActive.get()},handlingWake=${handlingWake.get()}",
                )
                return@withLock false
            }
            conversationActive.set(false)
            cancelInactivityTimer()
            mutateState {
                it.copy(
                    serviceState = AssistantServiceState.STARTING_WAKE_DETECTION,
                    conversationState = ConversationState.RETURNING_TO_STANDBY,
                    currentModeLabel = "STARTING WAKE",
                    notificationText = "Starting local Jarvis wake detection…",
                    wakeModelLoaded = wakeSession.isModelLoaded,
                    voskModelLoaded = commandCaptureSession.isModelLoaded,
                )
            }

            // Guarantee no greeting or TTS playback is still active before restarting wake microphone.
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
                failAndStop(
                    "Microphone is currently busy with ${ownershipController.activeGlobalOwner().displayLabel}.",
                    CommandCaptureErrorCategory.MIC_OWNERSHIP_FAILED,
                )
                return@withLock false
            }

            try {
                wakeSession.startListening { score ->
                    handleWakeCallback(score)
                }
                mutateState {
                    it.copy(
                        serviceState = AssistantServiceState.STANDBY_LISTENING,
                        conversationState = ConversationState.WAKE_WORD_STANDBY,
                        micOwnership = ownershipController.currentState(),
                        wakeWordStateLabel = "STANDBY LISTENING",
                        speechEngineStateLabel = "READY (IDLE)",
                        currentModeLabel = "WAKE STANDBY",
                        notificationText = "Listening for Jarvis — processed locally",
                        needsForegroundAction = false,
                        lastErrorMessage = null,
                        lastErrorCategory = CommandCaptureErrorCategory.NONE,
                    )
                }
                recordHandoffEvent(
                    sessionGen = sessionGen,
                    convGen = expectedConvGen,
                    eventType = HandoffDiagnosticEventType.ENTER_STANDBY,
                    resourceReleased = false,
                )
                true
            } catch (t: Throwable) {
                ownershipController.releaseWakeWordOwnership()
                ownershipController.markAudioError()
                failAndStop(
                    "Failed to start wake word AudioRecord: ${t.message ?: t.javaClass.simpleName}",
                    CommandCaptureErrorCategory.AUDIO_RECORD_START_FAILED,
                )
                false
            }
        }
        if (entered &&
            isCurrentConversation(sessionGen, expectedConvGen) &&
            (notificationProcessingCoordinator?.pendingQueueSize() ?: 0) > 0
        ) {
            notifyNotificationQueued()
        }
    }

    private suspend fun drainPendingNotificationAnnouncements(
        sessionGen: Long,
        expectedConvGen: Long,
        drainGen: Long,
    ) {
        val notifCoord = notificationProcessingCoordinator ?: return

        fun canContinueDrain(): Boolean =
            isCurrentConversation(sessionGen, expectedConvGen) &&
                drainGen == drainGeneration.get() &&
                !conversationActive.get() &&
                !handlingWake.get() &&
                pendingConfirmation == null

        if (!canContinueDrain() || !currentCoroutineContext().isActive) {
            recordHandoffEvent(
                sessionGen = sessionGen,
                convGen = expectedConvGen,
                eventType = HandoffDiagnosticEventType.NOTIF_DRAIN_ABORTED_STALE,
            )
            return
        }

        val next = notifCoord.pollNextPlayableAnnouncement() ?: return

        val releasedForSpeech = sessionMutex.withLock {
            if (!canContinueDrain() || !currentCoroutineContext().isActive) {
                recordHandoffEvent(
                    sessionGen = sessionGen,
                    convGen = expectedConvGen,
                    eventType = HandoffDiagnosticEventType.NOTIF_DRAIN_ABORTED_STALE,
                )
                false
            } else {
                val wakeReleased = wakeSession.stopAndVerifyReleased()
                if (!wakeReleased) {
                    recordHandoffEvent(
                        sessionGen = sessionGen,
                        convGen = expectedConvGen,
                        eventType = HandoffDiagnosticEventType.WAKE_RELEASE_FAILED,
                        errorCategory = CommandCaptureErrorCategory.WAKE_RELEASE_FAILED,
                        resourceReleased = false,
                        detail = "Notification drain wake release failed",
                    )
                    ownershipController.markAudioError()
                    failAndStop(
                        "Microphone could not be verified released before notification announcement.",
                        CommandCaptureErrorCategory.WAKE_RELEASE_FAILED,
                    )
                    false
                } else {
                    ownershipController.releaseWakeWordOwnership()
                    if (!ownershipController.isReleased()) {
                        ownershipController.markAudioError()
                        failAndStop(
                            "Microphone could not be verified released before notification announcement.",
                            CommandCaptureErrorCategory.MIC_OWNERSHIP_FAILED,
                        )
                        false
                    } else {
                        recordHandoffEvent(
                            sessionGen = sessionGen,
                            convGen = expectedConvGen,
                            eventType = HandoffDiagnosticEventType.NOTIF_DRAIN_STARTED,
                            resourceReleased = true,
                        )
                        true
                    }
                }
            }
        }
        if (!releasedForSpeech) return

        var abortedStale = false
        try {
            var current: PendingNotificationAnnouncement? = next
            while (current != null && canContinueDrain() && currentCoroutineContext().isActive) {
                val item = current
                val output = audioOutputCoordinator
                val modeAllowsNotificationSpeech =
                    usageModeManager?.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT) ?: true
                if (output != null &&
                    output.configuration.value.spokenResponsesEnabled &&
                    modeAllowsNotificationSpeech &&
                    ownershipController.isReleased()
                ) {
                    mutateState {
                        it.copy(
                            serviceState = AssistantServiceState.VOICE_RESPONSE_ACTIVE,
                            voiceResponseStateLabel = "VOICE_RESPONSE_ACTIVE",
                            wakeWordStateLabel = "PAUSED (NOTIFICATION)",
                            lastSpokenResponse = item.spokenText,
                            notificationText = "Notification alert",
                        )
                    }
                    val res = try {
                        output.speakTextAndWait(
                            text = item.spokenText,
                            priority = PlaybackPriority.NOTIFICATION_ANNOUNCEMENT,
                        )
                    } catch (c: CancellationException) {
                        abortedStale = true
                        throw c
                    } catch (_: Throwable) {
                        null
                    }
                    if (!canContinueDrain() || !currentCoroutineContext().isActive) {
                        abortedStale = true
                        break
                    }
                    if (res is SpeechPlaybackResult.Completed) {
                        notifCoord.markAnnouncementSpoken(item)
                    }
                    guardAfterAudioOutput()
                }
                if (!canContinueDrain() || !currentCoroutineContext().isActive) {
                    abortedStale = true
                    break
                }
                current = notifCoord.pollNextPlayableAnnouncement()
            }
        } finally {
            if (!abortedStale && canContinueDrain() && currentCoroutineContext().isActive) {
                recordHandoffEvent(
                    sessionGen = sessionGen,
                    convGen = expectedConvGen,
                    eventType = HandoffDiagnosticEventType.NOTIF_DRAIN_COMPLETED,
                )
                mutateState { it.copy(voiceResponseStateLabel = "IDLE") }
                enterWakeStandby(sessionGen, expectedConvGen)
            } else {
                recordHandoffEvent(
                    sessionGen = sessionGen,
                    convGen = expectedConvGen,
                    eventType = if (abortedStale) {
                        HandoffDiagnosticEventType.NOTIF_DRAIN_CANCELLED
                    } else {
                        HandoffDiagnosticEventType.NOTIF_DRAIN_ABORTED_STALE
                    },
                )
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
        if (conversationActive.get()) return // Already inside an active conversation session.

        val now = clockMs()
        val prev = lastWakeTimestampMs.get()
        if (prev > 0L && (now - prev) < wakeDebounceMs) return
        if (!handlingWake.compareAndSet(false, true)) return
        lastWakeTimestampMs.set(now)

        val sessionGen: Long
        val convGen: Long
        val jobToCancelDrain: Job?
        val previousActiveFlow: Job?
        synchronized(stateLock) {
            sessionGen = sessionGeneration.get()
            convGen = conversationGeneration.incrementAndGet()
            drainGeneration.incrementAndGet()
            jobToCancelDrain = notificationDrainJob
            notificationDrainJob = null
            previousActiveFlow = activeFlowJob
        }
        jobToCancelDrain?.cancel()
        previousActiveFlow?.cancel()

        val newFlowJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                runWakeToConversationCycle(wakeScore = score, sessionGen = sessionGen, convGen = convGen)
            } catch (_: CancellationException) {
                // Clean cancellation during stop() or standBy()
            } catch (t: Throwable) {
                if (isCurrentConversation(sessionGen, convGen)) {
                    failAndStop(
                        "Command cycle error: ${t.message ?: t.javaClass.simpleName}",
                        CommandCaptureErrorCategory.UNEXPECTED_ERROR,
                    )
                }
            } finally {
                if (convGen == conversationGeneration.get()) {
                    handlingWake.set(false)
                }
            }
        }
        synchronized(stateLock) {
            if (convGen == conversationGeneration.get()) {
                activeFlowJob = newFlowJob
            }
        }
        newFlowJob.start()
    }

    private suspend fun runWakeToConversationCycle(
        wakeScore: Float,
        sessionGen: Long,
        convGen: Long,
    ) {
        if (!isCurrentConversation(sessionGen, convGen)) return

        // 1. Update wake-detected state & notification immediately.
        mutateState {
            it.copy(
                serviceState = AssistantServiceState.WAKE_DETECTED,
                conversationState = ConversationState.CONVERSATION_ACTIVE,
                wakeWordStateLabel = "DETECTED",
                currentModeLabel = "WAKE DETECTED",
                notificationText = "Jarvis detected — preparing to listen",
                lastWakeScore = wakeScore,
                wakeSessionCount = it.wakeSessionCount + 1,
                needsForegroundAction = false,
                pendingAppLaunch = null,
            )
        }
        recordHandoffEvent(
            sessionGen = sessionGen,
            convGen = convGen,
            eventType = HandoffDiagnosticEventType.WAKE_DETECTED,
        )

        // 2. Stop wake AudioRecord and wait for verified release BEFORE any playback or Vosk capture.
        val wakeReleased = sessionMutex.withLock {
            if (!isCurrentConversation(sessionGen, convGen)) return@withLock null
            ownershipController.beginTransferToVosk()
            mutateState { it.copy(micOwnership = ownershipController.currentState()) }
            recordHandoffEvent(
                sessionGen = sessionGen,
                convGen = convGen,
                eventType = HandoffDiagnosticEventType.MIC_OWNER_CHANGED,
                detail = ownershipController.currentState().displayLabel,
            )
            val released = wakeSession.stopAndVerifyReleased()
            if (!released) {
                false
            } else {
                ownershipController.releaseWakeWordOwnership()
                ownershipController.isReleased()
            }
        }
        if (wakeReleased == null || !isCurrentConversation(sessionGen, convGen)) return
        if (!wakeReleased) {
            recordHandoffEvent(
                sessionGen = sessionGen,
                convGen = convGen,
                eventType = HandoffDiagnosticEventType.WAKE_RELEASE_FAILED,
                errorCategory = CommandCaptureErrorCategory.WAKE_RELEASE_FAILED,
                resourceReleased = false,
                detail = "Wake word AudioRecord release could not be verified",
            )
            ownershipController.markAudioError()
            failAndStop(
                "Wake word AudioRecord failed to release — preventing overlapping capture.",
                CommandCaptureErrorCategory.WAKE_RELEASE_FAILED,
            )
            return
        }
        recordHandoffEvent(
            sessionGen = sessionGen,
            convGen = convGen,
            eventType = HandoffDiagnosticEventType.WAKE_RELEASE_OK,
            resourceReleased = true,
        )

        if (!isCurrentConversation(sessionGen, convGen)) return

        // 3. Exact first-wake rule:
        //    - First wake per explicit user Start session: play unmodified welcome_sir.wav ONCE.
        //    - Subsequent wakes in same session: play randomized non-repeating offline TTS acknowledgement.
        val isFirstWakeOfSession = hasPlayedInitialGreeting.compareAndSet(false, true)
        val output = audioOutputCoordinator
        if (output != null) {
            if (isFirstWakeOfSession) {
                val modeAllowsGreeting = usageModeManager?.canSpeak(SpeechOutputCategory.GREETING) ?: true
                if (!modeAllowsGreeting) {
                    mutateState {
                        it.copy(
                            hasPlayedInitialGreeting = true,
                            voiceResponseStateLabel = "IDLE",
                        )
                    }
                } else {
                    mutateState {
                        it.copy(
                            serviceState = AssistantServiceState.PLAYING_GREETING,
                            conversationState = ConversationState.INITIAL_GREETING,
                            hasPlayedInitialGreeting = true,
                            micOwnership = ownershipController.currentState(),
                            wakeWordStateLabel = "PAUSED (GREETING)",
                            speechEngineStateLabel = "WAITING FOR GREETING",
                            currentModeLabel = "GREETING",
                            notificationText = "Jarvis detected — playing greeting",
                            voiceResponseStateLabel = "PLAYING GREETING",
                        )
                    }
                    recordHandoffEvent(
                        sessionGen = sessionGen,
                        convGen = convGen,
                        eventType = HandoffDiagnosticEventType.GREETING_STARTED,
                    )
                    when (val greetResult = output.playOriginalGreeting(PlaybackPriority.GREETING)) {
                    is GreetingPlaybackResult.Completed -> {
                        mutateState {
                            it.copy(
                                greetingStatusLabel = GreetingAssetStatus.READY.displayLabel,
                                voiceResponseStateLabel = "IDLE",
                            )
                        }
                        recordHandoffEvent(
                            sessionGen = sessionGen,
                            convGen = convGen,
                            eventType = HandoffDiagnosticEventType.GREETING_COMPLETED,
                        )
                    }
                    GreetingPlaybackResult.Cancelled -> {
                        recordHandoffEvent(
                            sessionGen = sessionGen,
                            convGen = convGen,
                            eventType = HandoffDiagnosticEventType.GREETING_CANCELLED,
                        )
                        if (!isCurrentConversation(sessionGen, convGen)) return
                    }
                    GreetingPlaybackResult.AlreadyPlaying -> Unit
                    is GreetingPlaybackResult.Failed -> {
                        // Never block workflow or substitute TTS for welcome_sir.wav.
                        mutateState {
                            it.copy(
                                greetingStatusLabel = greetResult.status.displayLabel,
                                voiceResponseStateLabel = "IDLE",
                                notificationText = if (greetResult.status == GreetingAssetStatus.WELCOME_CLIP_MISSING) {
                                    "Greeting clip missing — listening for your command"
                                } else {
                                    "Greeting playback error — listening for your command"
                                },
                                lastErrorMessage = greetResult.message,
                                lastErrorCategory = CommandCaptureErrorCategory.GREETING_ERROR,
                            )
                        }
                        recordHandoffEvent(
                            sessionGen = sessionGen,
                            convGen = convGen,
                            eventType = HandoffDiagnosticEventType.GREETING_FAILED,
                            errorCategory = CommandCaptureErrorCategory.GREETING_ERROR,
                            detail = greetResult.status.displayLabel,
                        )
                    }
                }
                }
            } else if (usageModeManager?.canSpeak(SpeechOutputCategory.WAKE_ACKNOWLEDGEMENT) != false) {
                val ackPhrase = wakeAcknowledgementProvider.next()
                mutateState {
                    it.copy(
                        conversationState = ConversationState.SPEAKING_RESPONSE,
                        hasPlayedInitialGreeting = true,
                        lastWakeAcknowledgement = ackPhrase,
                        wakeWordStateLabel = "PAUSED (ACK)",
                        speechEngineStateLabel = "WAITING FOR ACK",
                        currentModeLabel = "ACKNOWLEDGEMENT",
                        notificationText = ackPhrase,
                    )
                }
                recordHandoffEvent(
                    sessionGen = sessionGen,
                    convGen = convGen,
                    eventType = HandoffDiagnosticEventType.ACK_STARTED,
                )
                speakResponseAndWait(
                    text = ackPhrase,
                    sessionGen = sessionGen,
                    convGen = convGen,
                    updateConvState = true,
                )
                recordHandoffEvent(
                    sessionGen = sessionGen,
                    convGen = convGen,
                    eventType = HandoffDiagnosticEventType.ACK_COMPLETED,
                )
            }
            if (!isCurrentConversation(sessionGen, convGen)) return
            guardAfterAudioOutput()
        } else if (isFirstWakeOfSession) {
            mutateState { it.copy(hasPlayedInitialGreeting = true) }
        }

        if (!isCurrentConversation(sessionGen, convGen)) return

        // 4. Enter conversation loop (or single command turn when continuousConversationEnabled == false).
        conversationActive.set(true)
        if (convGen == conversationGeneration.get()) {
            handlingWake.set(false)
        }
        val startedConvAt = clockMs()
        lastMeaningfulSpeechMs.set(startedConvAt)
        mutateState {
            it.copy(
                conversationState = ConversationState.CONVERSATION_ACTIVE,
                currentModeLabel = "CONVERSATION",
                notificationText = "Conversation active — preparing speech engine",
            )
        }
        if (continuousConversationEnabled) {
            scheduleInactivityTimer(sessionGen = sessionGen, convGen = convGen)
        }

        var consecutiveCaptureErrors = 0
        var keepListening = true

        while (keepListening && isCurrentConversation(sessionGen, convGen) && conversationActive.get()) {
            // Check inactivity timeout before starting another Vosk capture.
            if (continuousConversationEnabled && isInactivityExpired(clockMs())) {
                handleConversationTimeout(sessionGen, convGen)
                return
            }

            // Guarantee mic permission and Vosk model availability before claiming capture.
            if (!microphonePermissionManager.isGranted()) {
                ownershipController.markAudioError()
                failAndStop(
                    "Microphone permission (RECORD_AUDIO) is required for command capture.",
                    CommandCaptureErrorCategory.PERMISSION_DENIED,
                )
                return
            }
            if (!commandCaptureSession.isModelLoaded && !commandCaptureSession.isModelAssetPresent()) {
                ownershipController.markAudioError()
                failAndStop(
                    "Vosk speech model is unavailable for command capture.",
                    CommandCaptureErrorCategory.MODEL_UNAVAILABLE,
                )
                return
            }

            // Guarantee no TTS playback is active before opening Vosk AudioRecord.
            if (audioOutputCoordinator?.isAnyOutputActive() == true) {
                audioOutputCoordinator.stopAllOutput()
            }

            if (!ownershipController.tryAcquireForVosk()) {
                ownershipController.markAudioError()
                failAndStop(
                    "Unable to acquire exclusive microphone ownership for Vosk.",
                    CommandCaptureErrorCategory.MIC_OWNERSHIP_FAILED,
                )
                return
            }
            mutateState {
                it.copy(
                    serviceState = AssistantServiceState.STARTING,
                    conversationState = ConversationState.CONVERSATION_ACTIVE,
                    micOwnership = ownershipController.currentState(),
                    wakeWordStateLabel = "PAUSED (CONVERSATION)",
                    speechEngineStateLabel = "INITIALIZING",
                    currentModeLabel = "STARTING VOSK",
                    notificationText = "Starting speech recognition…",
                )
            }
            recordHandoffEvent(
                sessionGen = sessionGen,
                convGen = convGen,
                eventType = HandoffDiagnosticEventType.MIC_OWNER_CHANGED,
                detail = ownershipController.currentState().displayLabel,
            )
            recordHandoffEvent(
                sessionGen = sessionGen,
                convGen = convGen,
                eventType = HandoffDiagnosticEventType.VOSK_STARTING,
            )

            val captureResult = try {
                commandCaptureSession.captureSingleCommand(
                    config = captureConfig,
                    onPartialTranscript = {},
                    onListeningStarted = {
                        if (isCurrentConversation(sessionGen, convGen) && conversationActive.get()) {
                            mutateState {
                                it.copy(
                                    serviceState = AssistantServiceState.COMMAND_LISTENING,
                                    conversationState = ConversationState.LISTENING_FOR_COMMAND,
                                    micOwnership = ownershipController.currentState(),
                                    wakeWordStateLabel = "PAUSED (CONVERSATION)",
                                    speechEngineStateLabel = "LISTENING",
                                    currentModeLabel = "LISTENING",
                                    notificationText = "Listening for your command",
                                )
                            }
                            recordHandoffEvent(
                                sessionGen = sessionGen,
                                convGen = convGen,
                                eventType = HandoffDiagnosticEventType.VOSK_LISTENING,
                                detail = "AudioRecord active",
                            )
                        }
                    },
                )
            } finally {
                // ALWAYS release Vosk microphone ownership right after capture ends.
                commandCaptureSession.cancel()
                ownershipController.releaseVoskOwnership()
                recordHandoffEvent(
                    sessionGen = sessionGen,
                    convGen = convGen,
                    eventType = HandoffDiagnosticEventType.MIC_OWNER_CHANGED,
                    resourceReleased = ownershipController.isReleased(),
                    detail = ownershipController.currentState().displayLabel,
                )
            }

            if (!isCurrentConversation(sessionGen, convGen)) return

            when (captureResult) {
                CommandCaptureResult.Cancelled -> {
                    keepListening = false
                    recordHandoffEvent(
                        sessionGen = sessionGen,
                        convGen = convGen,
                        eventType = HandoffDiagnosticEventType.VOSK_CAPTURE_RESULT,
                        detail = "Cancelled",
                    )
                    if (isCurrentConversation(sessionGen, convGen)) {
                        conversationActive.set(false)
                        cancelInactivityTimer()
                        returnToStandbyAfterCooldown(sessionGen, convGen)
                    }
                    return
                }

                is CommandCaptureResult.Empty -> {
                    recordHandoffEvent(
                        sessionGen = sessionGen,
                        convGen = convGen,
                        eventType = HandoffDiagnosticEventType.VOSK_CAPTURE_RESULT,
                        detail = "Empty",
                    )
                    // Ambient noise / silence alone MUST NOT reset lastMeaningfulSpeechMs.
                    if (!continuousConversationEnabled || isInactivityExpired(clockMs())) {
                        conversationActive.set(false)
                        cancelInactivityTimer()
                        mutateState {
                            it.copy(
                                serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                                conversationState = ConversationState.RETURNING_TO_STANDBY,
                                micOwnership = ownershipController.currentState(),
                                speechEngineStateLabel = "NO SPEECH",
                                currentModeLabel = "NO SPEECH",
                                notificationText = "No command heard — returning to standby",
                                lastActionResult = "No speech detected (${captureResult.reason})",
                            )
                        }
                        if (continuousConversationEnabled) {
                            speakResponseAndWait(
                                text = VoiceResponseTemplate.CONVERSATION_TIMEOUT_RESPONSE,
                                sessionGen = sessionGen,
                                convGen = convGen,
                                updateConvState = true,
                            )
                        }
                        returnToStandbyAfterCooldown(sessionGen, convGen)
                        return
                    }
                    // Continue listening silently without speaking an error or resetting timeout.
                    mutateState {
                        it.copy(
                            conversationState = ConversationState.CONVERSATION_ACTIVE,
                            micOwnership = ownershipController.currentState(),
                            speechEngineStateLabel = "LISTENING",
                            currentModeLabel = "CONVERSATION",
                            notificationText = "Listening for your command",
                        )
                    }
                    if (captureResult.durationMs < 50L) {
                        delay(50L)
                    }
                }

                is CommandCaptureResult.Failed -> {
                    consecutiveCaptureErrors++
                    recordHandoffEvent(
                        sessionGen = sessionGen,
                        convGen = convGen,
                        eventType = HandoffDiagnosticEventType.VOSK_CAPTURE_FAILED,
                        errorCategory = captureResult.errorCategory,
                        resourceReleased = ownershipController.isReleased(),
                        detail = captureResult.errorCategory.displayLabel,
                    )
                    val nonRecoverable = captureResult.errorCategory in NON_RECOVERABLE_CAPTURE_ERRORS
                    mutateState {
                        it.copy(
                            micOwnership = ownershipController.currentState(),
                            speechEngineStateLabel = "ERROR",
                            currentModeLabel = "CAPTURE ERROR",
                            notificationText = "Speech capture error",
                            lastErrorMessage = captureResult.message,
                            lastErrorCategory = captureResult.errorCategory,
                        )
                    }
                    if (nonRecoverable ||
                        !continuousConversationEnabled ||
                        consecutiveCaptureErrors >= MAX_CONSECUTIVE_CAPTURE_ERRORS
                    ) {
                        failAndStop(
                            "Vosk capture failed (${captureResult.errorCategory.displayLabel}): ${captureResult.message}",
                            captureResult.errorCategory,
                        )
                        return
                    }
                    delay(100L)
                }

                is CommandCaptureResult.Captured -> {
                    consecutiveCaptureErrors = 0
                    recordHandoffEvent(
                        sessionGen = sessionGen,
                        convGen = convGen,
                        eventType = HandoffDiagnosticEventType.VOSK_CAPTURE_RESULT,
                        detail = "Captured",
                    )
                    // Meaningful recognized speech resets the inactivity timeout cleanly.
                    val now = clockMs()
                    lastMeaningfulSpeechMs.set(now)
                    if (continuousConversationEnabled) {
                        scheduleInactivityTimer(sessionGen = sessionGen, convGen = convGen)
                    }

                    val outcome = handleCapturedTranscript(
                        exactTranscript = captureResult.transcript,
                        recognitionResult = captureResult.result,
                        sessionGen = sessionGen,
                        convGen = convGen,
                    )

                    when (outcome) {
                        TurnOutcome.EXIT_TO_STANDBY -> {
                            conversationActive.set(false)
                            cancelInactivityTimer()
                            returnToStandbyAfterCooldown(sessionGen, convGen)
                            return
                        }
                        TurnOutcome.AWAITING_CONFIRMATION -> {
                            // Keep conversationPaused while confirmation prompt waits for user tap.
                            conversationActive.set(false)
                            cancelInactivityTimer()
                            return
                        }
                        TurnOutcome.CONTINUE_CONVERSATION -> {
                            if (!continuousConversationEnabled) {
                                conversationActive.set(false)
                                cancelInactivityTimer()
                                returnToStandbyAfterCooldown(sessionGen, convGen)
                                return
                            }
                            if (!isCurrentConversation(sessionGen, convGen)) return
                            if (audioOutputCoordinator != null) {
                                guardAfterAudioOutput()
                            }
                            mutateState {
                                it.copy(
                                    conversationState = ConversationState.CONVERSATION_ACTIVE,
                                    currentModeLabel = "CONVERSATION",
                                    notificationText = "Conversation active — listening",
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private enum class TurnOutcome {
        CONTINUE_CONVERSATION,
        EXIT_TO_STANDBY,
        AWAITING_CONFIRMATION,
    }

    private suspend fun handleCapturedTranscript(
        exactTranscript: String,
        recognitionResult: SpeechRecognitionResult? = null,
        sessionGen: Long,
        convGen: Long,
    ): TurnOutcome {
        updateState(
            serviceState = AssistantServiceState.COMMAND_PROCESSING,
            conversationState = ConversationState.PROCESSING_COMMAND,
            micOwnership = ownershipController.currentState(),
            speechEngineStateLabel = "PROCESSING",
            currentModeLabel = "PROCESSING",
            notificationText = "Processing your command",
            lastRecognizedCommand = exactTranscript,
        )

        // 1. Dedicated high-priority exact STAND_BY command (zero fuzzy matching).
        if (ConversationMatchers.isStandByCommand(exactTranscript)) {
            updateState(
                serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                conversationState = ConversationState.RETURNING_TO_STANDBY,
                notificationText = "Standing by — listening for Jarvis",
                lastActionResult = "Entered standby by voice command.",
                clearPendingAppLaunch = true,
            )
            speakResponseAndWait(
                text = VoiceResponseTemplate.STAND_BY_RESPONSE,
                sessionGen = sessionGen,
                convGen = convGen,
                updateConvState = true,
            )
            return TurnOutcome.EXIT_TO_STANDBY
        }

        // 2. Local offline time query (supports natural multi-turn conversation demos).
        if (ConversationMatchers.isLocalTimeQuery(exactTranscript)) {
            val timeReply = VoiceResponseTemplate.formatLocalTime(clockMs())
            updateState(
                lastActionResult = timeReply,
                notificationText = timeReply,
            )
            speakResponseAndWait(
                text = timeReply,
                sessionGen = sessionGen,
                convGen = convGen,
                updateConvState = true,
            )
            return TurnOutcome.CONTINUE_CONVERSATION
        }

        // 2b. Phase 10 Notification Intelligence voice queries & isolated notification stop.
        val notificationCommand = NotificationCommandMatchers.match(exactTranscript)
        if (notificationCommand != null) {
            val notifReply = try {
                notificationVoiceQueryHandler?.handle(notificationCommand)
                    ?: NotificationAnnouncementFormatter.FEATURE_DISABLED_RESPONSE
            } catch (_: Throwable) {
                "Unable to process notification query right now, sir."
            }
            updateState(
                lastActionResult = notifReply,
                notificationText = notifReply,
            )
            speakResponseAndWait(
                text = notifReply,
                sessionGen = sessionGen,
                convGen = convGen,
                updateConvState = true,
            )
            return TurnOutcome.CONTINUE_CONVERSATION
        }

        // 2c. Phase 11 Daily Companion (weather, usage modes, MediaSession, far-field status).
        val companionCommand = CompanionVoiceCommandMatchers.match(exactTranscript)
        if (companionCommand != null) {
            val companionRes = try {
                companionVoiceCommandHandler?.handle(companionCommand)
            } catch (_: Throwable) {
                null
            }
            if (companionRes != null) {
                updateState(
                    lastActionResult = companionRes.statusSummary,
                    notificationText = companionRes.statusSummary,
                )
                if (companionRes.stopListeningForDiscreet) {
                    stop(companionRes.statusSummary)
                    return TurnOutcome.EXIT_TO_STANDBY
                }
                if (companionRes.spokenText.isNotBlank()) {
                    val category = when (companionCommand) {
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.MorningBriefing,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.WeatherHome,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.WeatherUniversity,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.ClothingAdvice,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.CommuteRain,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.MorningTemperature,
                        -> SpeechOutputCategory.MORNING_BRIEFING
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.PauseMusic,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.ResumeMusic,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.NextTrack,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.PreviousTrack,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.WhatIsPlaying,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.VolumeUp,
                        com.jarvis.assistant.companion.voice.CompanionVoiceCommand.VolumeDown,
                        -> SpeechOutputCategory.MEDIA_RESPONSE
                        else -> SpeechOutputCategory.COMMAND_RESPONSE
                    }
                    speakResponseAndWait(
                        text = companionRes.spokenText,
                        sessionGen = sessionGen,
                        convGen = convGen,
                        updateConvState = true,
                        category = category,
                    )
                }
                return if (companionRes.enterStandbyAfter) {
                    TurnOutcome.EXIT_TO_STANDBY
                } else {
                    TurnOutcome.CONTINUE_CONVERSATION
                }
            }
        }

        // 3. Existing Phase 03/08 N-best + CommandInterpreter resolution.
        val resolution = if (recognitionResult != null) {
            speechCommandBridge.resolveWithAlternativesFromDatabase(recognitionResult)
        } else {
            null
        }
        val interpretation = resolution?.interpretation
            ?: speechCommandBridge.interpretTranscriptFromDatabase(exactTranscript)

        val selectionNote = resolution?.let { res ->
            when (res.selectionReason) {
                CandidateSelectionReason.ALTERNATIVE_RECOVERED ->
                    " (recovered from alternative \"${res.selectedTranscript}\")"
                CandidateSelectionReason.AMBIGUOUS_ALTERNATIVES ->
                    " (ambiguous N-best alternatives)"
                else -> ""
            }
        }.orEmpty()

        return when (interpretation) {
            is InterpretationResult.ConfirmedMatch -> {
                handleConfirmedMatch(interpretation, sessionGen, convGen)
            }
            is InterpretationResult.DynamicIntent -> {
                if (interpretation.actionType == CommandActionType.OPEN_APP) {
                    executeAutomatically(interpretation, sessionGen, convGen)
                } else {
                    updateState(
                        notificationText = "Unsupported command",
                        lastActionResult = "Unsupported dynamic action: ${interpretation.actionType.name}$selectionNote",
                    )
                    speakResponseAndWait(
                        text = VoiceResponseTemplate.UNKNOWN_COMMAND,
                        sessionGen = sessionGen,
                        convGen = convGen,
                        updateConvState = true,
                    )
                    TurnOutcome.CONTINUE_CONVERSATION
                }
            }
            is InterpretationResult.Suggestion -> {
                // Never auto-execute or fake-confirm fuzzy suggestions.
                updateState(
                    notificationText = "Command not recognized",
                    lastActionResult = "Fuzzy suggestion ignored: \"${interpretation.candidate.displayName}\"$selectionNote",
                )
                speakResponseAndWait(
                    text = VoiceResponseTemplate.UNKNOWN_COMMAND,
                    sessionGen = sessionGen,
                    convGen = convGen,
                    updateConvState = true,
                )
                TurnOutcome.CONTINUE_CONVERSATION
            }
            is InterpretationResult.Ambiguous -> {
                // Never auto-execute or fake-confirm ambiguous phrases.
                updateState(
                    notificationText = "Ambiguous command",
                    lastActionResult = "Ambiguous phrase ignored: \"$exactTranscript\"$selectionNote",
                )
                speakResponseAndWait(
                    text = VoiceResponseTemplate.AMBIGUOUS_COMMAND,
                    sessionGen = sessionGen,
                    convGen = convGen,
                    updateConvState = true,
                )
                TurnOutcome.CONTINUE_CONVERSATION
            }
            is InterpretationResult.NoMatch -> {
                updateState(
                    notificationText = "Command not recognized",
                    lastActionResult = "Not recognized: \"$exactTranscript\"",
                )
                speakResponseAndWait(
                    text = VoiceResponseTemplate.UNKNOWN_COMMAND,
                    sessionGen = sessionGen,
                    convGen = convGen,
                    updateConvState = true,
                )
                TurnOutcome.CONTINUE_CONVERSATION
            }
            is InterpretationResult.InvalidInput -> {
                updateState(
                    notificationText = "Command not recognized",
                    lastActionResult = "Invalid input ignored.",
                )
                speakResponseAndWait(
                    text = VoiceResponseTemplate.UNKNOWN_COMMAND,
                    sessionGen = sessionGen,
                    convGen = convGen,
                    updateConvState = true,
                )
                TurnOutcome.CONTINUE_CONVERSATION
            }
        }
    }

    private suspend fun handleConfirmedMatch(
        interpretation: InterpretationResult.ConfirmedMatch,
        sessionGen: Long,
        convGen: Long,
    ): TurnOutcome {
        updateState(
            serviceState = AssistantServiceState.COMMAND_EXECUTING,
            conversationState = ConversationState.PROCESSING_COMMAND,
            currentModeLabel = "EXECUTING",
            notificationText = "Processing your command",
        )
        val result = executionCoordinator.execute(
            interpretation = interpretation,
            source = ExecutionSource.VOICE_BACKGROUND,
            confirmedByUser = false,
        )
        return if (result.status == ControlResultStatus.CONFIRMATION_REQUIRED &&
            (result.actionType == CommandActionType.SHOW_POWER_MENU || interpretation.match.requiresConfirmation)
        ) {
            beginConfirmationWait(interpretation, result, sessionGen)
            TurnOutcome.AWAITING_CONFIRMATION
        } else {
            finishExecutionResult(result, sessionGen, convGen)
            TurnOutcome.CONTINUE_CONVERSATION
        }
    }

    private suspend fun executeAutomatically(
        interpretation: InterpretationResult.DynamicIntent,
        sessionGen: Long,
        convGen: Long,
    ): TurnOutcome {
        updateState(
            serviceState = AssistantServiceState.COMMAND_EXECUTING,
            conversationState = ConversationState.PROCESSING_COMMAND,
            currentModeLabel = "EXECUTING",
            notificationText = "Processing your command",
        )
        val result = executionCoordinator.execute(
            interpretation = interpretation,
            source = ExecutionSource.VOICE_BACKGROUND,
            confirmedByUser = false,
        )
        finishExecutionResult(result, sessionGen, convGen)
        return TurnOutcome.CONTINUE_CONVERSATION
    }

    private fun beginConfirmationWait(
        interpretation: InterpretationResult.ConfirmedMatch,
        result: ControlResult,
        sessionGen: Long,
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
            if (!isCurrentSession(sessionGen)) return@launch
            if (pendingConfirmation?.matches(pending.sessionId, pending.token) == true) {
                invalidatePendingConfirmation()
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    conversationState = ConversationState.RETURNING_TO_STANDBY,
                    clearPendingConfirmation = true,
                    notificationText = "Confirmation expired — returning to standby",
                    lastActionResult = "Confirmation expired for ${pending.displayName}.",
                )
                val currentConvGen = conversationGeneration.get()
                speakResponseAndWait(
                    text = VoiceResponseTemplate.POWER_MENU_EXPIRED,
                    sessionGen = sessionGen,
                    convGen = currentConvGen,
                    updateConvState = true,
                )
                returnToStandbyAfterCooldown(sessionGen, currentConvGen)
            }
        }
        updateState(
            serviceState = AssistantServiceState.AWAITING_CONFIRMATION,
            conversationState = ConversationState.CONVERSATION_ACTIVE,
            currentModeLabel = "CONFIRMATION",
            notificationText = pending.message,
            pendingConfirmation = pending,
            lastActionResult = pending.message,
            lastActionStatus = ControlResultStatus.CONFIRMATION_REQUIRED,
        )
        val spokenPrompt = if (result.actionType == CommandActionType.SHOW_POWER_MENU) {
            VoiceResponseTemplate.POWER_MENU_CONFIRMATION
        } else {
            VoiceResponseTemplate.forControlResult(result)
        }
        scope.launch {
            speakResponseAndWait(
                text = spokenPrompt,
                sessionGen = sessionGen,
                convGen = conversationGeneration.get(),
                updateConvState = false,
            )
            if (isCurrentSession(sessionGen) && pendingConfirmation?.matches(pending.sessionId, pending.token) == true) {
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
        val sessionGen = sessionGeneration.get()
        val now = clockMs()
        if (pending.consumed || !pending.matches(sessionId, token)) {
            return
        }
        if (pending.isExpired(now)) {
            invalidatePendingConfirmation()
            activeFlowJob = scope.launch {
                updateState(
                    serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                    conversationState = ConversationState.RETURNING_TO_STANDBY,
                    clearPendingConfirmation = true,
                    notificationText = "Confirmation expired — returning to standby",
                    lastActionResult = "Confirmation expired for ${pending.displayName}.",
                )
                if (isCurrentSession(sessionGen)) returnToStandbyAfterCooldown(sessionGen)
            }
            return
        }

        // Consume atomically before launching execution so replays are impossible.
        pendingConfirmation = pending.copy(consumed = true)
        confirmationExpiryJob?.cancel()
        confirmationExpiryJob = null
        pendingConfirmation = null

        val convGen = conversationGeneration.incrementAndGet()
        activeFlowJob = scope.launch {
            try {
                updateState(
                    serviceState = AssistantServiceState.COMMAND_EXECUTING,
                    conversationState = ConversationState.PROCESSING_COMMAND,
                    clearPendingConfirmation = true,
                    currentModeLabel = "EXECUTING",
                    notificationText = "Opening Android power menu…",
                )
                val result = executionCoordinator.execute(
                    interpretation = pending.interpretation,
                    source = ExecutionSource.VOICE_BACKGROUND,
                    confirmedByUser = true,
                )
                finishExecutionResult(result, sessionGen, convGen)
                if (isCurrentConversation(sessionGen, convGen)) returnToStandbyAfterCooldown(sessionGen, convGen)
            } catch (t: Throwable) {
                updateState(
                    lastErrorMessage = "Confirmed execution error: ${t.message ?: t.javaClass.simpleName}",
                    notificationText = "Command failed — returning to standby",
                )
                if (isCurrentConversation(sessionGen, convGen)) returnToStandbyAfterCooldown(sessionGen, convGen)
            }
        }
    }

    /**
     * Cancels a pending confirmation notification action safely.
     */
    fun cancelPendingAction(sessionId: String?, token: String?) {
        val pending = pendingConfirmation ?: return
        if (!pending.matches(sessionId, token)) return
        val sessionGen = sessionGeneration.get()
        val convGen = conversationGeneration.incrementAndGet()
        invalidatePendingConfirmation()
        activeFlowJob = scope.launch {
            updateState(
                serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                conversationState = ConversationState.RETURNING_TO_STANDBY,
                clearPendingConfirmation = true,
                notificationText = "Confirmation cancelled — returning to standby",
                lastActionResult = "Cancelled ${pending.displayName}.",
            )
            speakResponseAndWait(
                text = VoiceResponseTemplate.POWER_MENU_CANCELLED,
                sessionGen = sessionGen,
                convGen = convGen,
                updateConvState = true,
            )
            if (isCurrentConversation(sessionGen, convGen)) returnToStandbyAfterCooldown(sessionGen, convGen)
        }
    }

    private suspend fun finishExecutionResult(
        result: ControlResult,
        sessionGen: Long,
        convGen: Long,
    ) {
        val feedback = buildFeedbackText(result)
        val pendingLaunch: PendingAppLaunch? = result.pendingAppLaunch
        updateState(
            serviceState = if (continuousConversationEnabled && conversationActive.get()) {
                AssistantServiceState.COMMAND_EXECUTING
            } else {
                AssistantServiceState.RETURNING_TO_STANDBY
            },
            currentModeLabel = "FEEDBACK",
            notificationText = feedback,
            lastActionResult = result.explanation,
            lastActionStatus = result.status,
            needsForegroundAction = result.status == ControlResultStatus.NEEDS_FOREGROUND_INTERACTION ||
                result.status == ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE,
            pendingAppLaunch = pendingLaunch,
            clearPendingAppLaunch = pendingLaunch == null,
            clearPendingConfirmation = true,
        )
        // Speak actual execution result strictly AFTER microphone is released & BEFORE mic resumes.
        speakResponseAndWait(
            text = VoiceResponseTemplate.forControlResult(result),
            sessionGen = sessionGen,
            convGen = convGen,
            updateConvState = true,
        )
    }

    private suspend fun speakResponseAndWait(
        text: String,
        sessionGen: Long,
        convGen: Long,
        updateConvState: Boolean,
        category: SpeechOutputCategory = SpeechOutputCategory.COMMAND_RESPONSE,
    ) {
        val output = audioOutputCoordinator ?: return
        if (!isCurrentConversation(sessionGen, convGen) || !ownershipController.isReleased()) return
        if (!output.configuration.value.spokenResponsesEnabled) return
        if (usageModeManager?.canSpeak(category) == false) return
        mutateState { prev ->
            prev.copy(
                serviceState = AssistantServiceState.VOICE_RESPONSE_ACTIVE,
                conversationState = if (updateConvState) {
                    ConversationState.SPEAKING_RESPONSE
                } else {
                    prev.conversationState
                },
                voiceResponseStateLabel = "VOICE_RESPONSE_ACTIVE",
                lastSpokenResponse = text,
            )
        }
        try {
            output.speakTextAndWait(text = text, priority = PlaybackPriority.COMMAND_RESPONSE)
        } catch (_: CancellationException) {
            // Clean cancel on Stop / Stand by
        } catch (_: Throwable) {
            // Never crash foreground service if TTS fails
        } finally {
            if (isCurrentConversation(sessionGen, convGen)) {
                mutateState { it.copy(voiceResponseStateLabel = "IDLE") }
            }
        }
    }

    private suspend fun handleConversationTimeout(sessionGen: Long, convGen: Long) {
        if (!isCurrentConversation(sessionGen, convGen)) return
        conversationActive.set(false)
        cancelInactivityTimer()
        commandCaptureSession.cancel()
        ownershipController.releaseVoskOwnership()
        recordHandoffEvent(
            sessionGen = sessionGen,
            convGen = convGen,
            eventType = HandoffDiagnosticEventType.CONVERSATION_TIMEOUT,
        )
        mutateState {
            it.copy(
                serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                conversationState = ConversationState.RETURNING_TO_STANDBY,
                micOwnership = ownershipController.currentState(),
                speechEngineStateLabel = "READY (IDLE)",
                notificationText = "Conversation timed out — returning to standby",
                lastActionResult = "Conversation inactivity timeout reached.",
            )
        }
        speakResponseAndWait(
            text = VoiceResponseTemplate.CONVERSATION_TIMEOUT_RESPONSE,
            sessionGen = sessionGen,
            convGen = convGen,
            updateConvState = true,
        )
        returnToStandbyAfterCooldown(sessionGen, convGen)
    }

    private fun scheduleInactivityTimer(
        sessionGen: Long,
        convGen: Long,
        optionOverride: ConversationTimeoutOption? = null,
    ) {
        cancelInactivityTimer()
        if (!continuousConversationEnabled) return
        val timeoutMs = resolveTimeoutMs(optionOverride) ?: return
        val elapsed = (clockMs() - lastMeaningfulSpeechMs.get()).coerceAtLeast(0L)
        val remainingMs = (timeoutMs - elapsed).coerceAtLeast(0L)
        inactivityTimerJob = scope.launch {
            if (remainingMs > 0L) {
                delay(remainingMs)
            }
            if (!isCurrentConversation(sessionGen, convGen) || !conversationActive.get()) return@launch
            if (!isInactivityExpired(clockMs(), optionOverride)) {
                // Reschedule if meaningful speech moved lastMeaningfulSpeechMs forward.
                scheduleInactivityTimer(sessionGen, convGen, optionOverride)
                return@launch
            }
            // Clear self-reference and launch standby transition as activeFlowJob so
            // returnToStandbyAfterCooldown() calling cancelInactivityTimer() cannot self-cancel.
            inactivityTimerJob = null
            conversationActive.set(false)
            activeFlowJob?.cancel()
            activeFlowJob = scope.launch {
                commandCaptureSession.cancel()
                ownershipController.releaseVoskOwnership()
                recordHandoffEvent(
                    sessionGen = sessionGen,
                    convGen = convGen,
                    eventType = HandoffDiagnosticEventType.CONVERSATION_TIMEOUT,
                )
                mutateState {
                    it.copy(
                        serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                        conversationState = ConversationState.RETURNING_TO_STANDBY,
                        micOwnership = ownershipController.currentState(),
                        speechEngineStateLabel = "READY (IDLE)",
                        notificationText = "Conversation timed out — returning to standby",
                        lastActionResult = "Conversation inactivity timeout reached.",
                    )
                }
                speakResponseAndWait(
                    text = VoiceResponseTemplate.CONVERSATION_TIMEOUT_RESPONSE,
                    sessionGen = sessionGen,
                    convGen = convGen,
                    updateConvState = true,
                )
                returnToStandbyAfterCooldown(sessionGen, convGen)
            }
        }
    }

    private fun cancelInactivityTimer() {
        inactivityTimerJob?.cancel()
        inactivityTimerJob = null
    }

    private fun resolveTimeoutMs(optionOverride: ConversationTimeoutOption? = null): Long? =
        timeoutOverrideMs ?: (optionOverride ?: repository.currentSettings().conversationTimeoutOption).timeoutMs

    private fun isInactivityExpired(nowMs: Long, optionOverride: ConversationTimeoutOption? = null): Boolean {
        val timeoutMs = resolveTimeoutMs(optionOverride) ?: return false
        val last = lastMeaningfulSpeechMs.get()
        return last > 0L && (nowMs - last) >= timeoutMs
    }

    private suspend fun guardAfterAudioOutput() {
        if (postTtsGuardMs > 0L) {
            delay(postTtsGuardMs)
        }
    }

    private suspend fun returnToStandbyAfterCooldown(
        sessionGen: Long,
        expectedConvGen: Long = conversationGeneration.get(),
    ) {
        if (!isCurrentConversation(sessionGen, expectedConvGen)) return
        conversationActive.set(false)
        if (expectedConvGen == conversationGeneration.get()) {
            handlingWake.set(false)
        }
        cancelInactivityTimer()
        ownershipController.beginTransferToWakeWord()
        mutateState {
            it.copy(
                serviceState = AssistantServiceState.RETURNING_TO_STANDBY,
                conversationState = ConversationState.RETURNING_TO_STANDBY,
                micOwnership = ownershipController.currentState(),
                speechEngineStateLabel = "READY (IDLE)",
            )
        }
        if (rearmCooldownMs > 0L) {
            delay(rearmCooldownMs)
        }
        if (isCurrentConversation(sessionGen, expectedConvGen)) {
            enterWakeStandby(sessionGen, expectedConvGen)
        }
    }

    fun pauseForLowBattery(batteryPercent: Int) {
        if (!running.get()) return
        sessionGeneration.incrementAndGet()
        conversationGeneration.incrementAndGet()
        drainGeneration.incrementAndGet()
        conversationActive.set(false)
        cancelInactivityTimer()
        invalidatePendingConfirmation()
        notificationDrainJob?.cancel()
        notificationDrainJob = null
        activeFlowJob?.cancel()
        scope.launch {
            audioOutputCoordinator?.stopAllOutput()
            commandCaptureSession.cancel()
            wakeSession.stopAndVerifyReleased()
            ownershipController.releaseAllBackgroundOwnership()
            wakeLockController?.release()
            mutateState {
                it.copy(
                    serviceState = AssistantServiceState.PAUSED,
                    conversationState = ConversationState.SERVICE_STOPPED,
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
    }

    fun stop(reason: String = "Assistant stopped") {
        val wasRunning = running.getAndSet(false)
        val newSessionGen = sessionGeneration.incrementAndGet()
        val newConvGen = conversationGeneration.incrementAndGet()
        drainGeneration.incrementAndGet()
        handlingWake.set(false)
        conversationActive.set(false)
        hasPlayedInitialGreeting.set(false)
        wakeAcknowledgementProvider.reset()
        cancelInactivityTimer()
        invalidatePendingConfirmation()
        notificationDrainJob?.cancel()
        notificationDrainJob = null
        notificationProcessingCoordinator?.clearPendingAnnouncements()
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
        mutateState {
            it.copy(
                serviceState = AssistantServiceState.STOPPED,
                conversationState = ConversationState.SERVICE_STOPPED,
                hasPlayedInitialGreeting = false,
                pendingAppLaunch = null,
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
        recordHandoffEvent(
            sessionGen = newSessionGen,
            convGen = newConvGen,
            eventType = HandoffDiagnosticEventType.SESSION_STOPPED,
            resourceReleased = true,
            detail = reason,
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

    private fun failAndStop(
        message: String,
        errorCategory: CommandCaptureErrorCategory = CommandCaptureErrorCategory.UNEXPECTED_ERROR,
    ) {
        running.set(false)
        val newSessionGen = sessionGeneration.incrementAndGet()
        val newConvGen = conversationGeneration.incrementAndGet()
        drainGeneration.incrementAndGet()
        handlingWake.set(false)
        conversationActive.set(false)
        hasPlayedInitialGreeting.set(false)
        wakeAcknowledgementProvider.reset()
        cancelInactivityTimer()
        invalidatePendingConfirmation()
        notificationDrainJob?.cancel()
        notificationDrainJob = null
        notificationProcessingCoordinator?.clearPendingAnnouncements()
        runtimeTimerJob?.cancel()
        runtimeTimerJob = null
        audioOutputCoordinator?.stopAllOutput()
        commandCaptureSession.cancel()
        wakeSession.release()
        ownershipController.releaseAllBackgroundOwnership()
        wakeLockController?.release()

        mutateState {
            it.copy(
                serviceState = AssistantServiceState.ERROR,
                conversationState = ConversationState.SERVICE_STOPPED,
                hasPlayedInitialGreeting = false,
                pendingAppLaunch = null,
                micOwnership = ownershipController.currentState(),
                wakeWordStateLabel = "ERROR",
                speechEngineStateLabel = "ERROR",
                currentModeLabel = "ERROR",
                notificationText = "Assistant stopped — $message",
                wakeModelLoaded = false,
                wakeLockHeld = false,
                voiceResponseStateLabel = "IDLE",
                lastErrorMessage = message,
                lastErrorCategory = errorCategory,
                pendingConfirmation = null,
            )
        }
        recordHandoffEvent(
            sessionGen = newSessionGen,
            convGen = newConvGen,
            eventType = HandoffDiagnosticEventType.SESSION_ERROR,
            errorCategory = errorCategory,
            resourceReleased = ownershipController.isReleased(),
            detail = errorCategory.displayLabel,
        )
    }

    private fun isCurrentSession(expectedSessionGen: Long): Boolean =
        running.get() && sessionGeneration.get() == expectedSessionGen

    private fun isCurrentConversation(expectedSessionGen: Long, expectedConvGen: Long): Boolean =
        isCurrentSession(expectedSessionGen) && conversationGeneration.get() == expectedConvGen

    private fun invalidatePendingConfirmation() {
        confirmationExpiryJob?.cancel()
        confirmationExpiryJob = null
        pendingConfirmation = null
    }

    private fun startRuntimeTimer(sessionGen: Long) {
        runtimeTimerJob?.cancel()
        runtimeTimerJob = scope.launch {
            while (isCurrentSession(sessionGen)) {
                val elapsed = (clockMs() - sessionStartMs).coerceAtLeast(0L)
                synchronized(stateLock) {
                    repository.updateSnapshot {
                        it.copy(
                            runtimeDurationMs = elapsed,
                            wakeLockHeld = wakeLockController?.isHeld?.value ?: false,
                            wakeLockError = wakeLockController?.lastError?.value,
                        )
                    }
                }
                delay(1_000L)
            }
        }
    }

    private fun recordHandoffEvent(
        sessionGen: Long,
        convGen: Long,
        eventType: HandoffDiagnosticEventType,
        errorCategory: CommandCaptureErrorCategory = CommandCaptureErrorCategory.NONE,
        resourceReleased: Boolean? = null,
        detail: String? = null,
    ) {
        val snap = repository.currentSnapshot()
        repository.recordDiagnosticEvent(
            HandoffDiagnosticEvent(
                timestampMs = clockMs(),
                sessionGen = sessionGen,
                convGen = convGen,
                eventType = eventType,
                serviceState = snap.serviceState,
                conversationState = snap.conversationState,
                micOwner = ownershipController.currentState(),
                errorCategory = errorCategory,
                resourceReleased = resourceReleased,
                detail = detail,
            ),
        )
    }

    private fun mutateState(
        transform: (BackgroundAssistantSnapshot) -> BackgroundAssistantSnapshot,
    ) {
        val next = synchronized(stateLock) {
            val updated = transform(repository.currentSnapshot()).copy(
                notificationPermissionGranted = notificationPermissionChecker.isGranted(),
                microphonePermissionGranted = microphonePermissionManager.isGranted(),
                wakeLockError = wakeLockController?.lastError?.value,
            )
            repository.setSnapshot(updated)
            updated
        }
        onNotificationUpdate(next)
    }

    private fun updateState(
        serviceState: AssistantServiceState? = null,
        conversationState: ConversationState? = null,
        hasPlayedInitialGreeting: Boolean? = null,
        lastWakeAcknowledgement: String? = null,
        conversationTimeoutOption: ConversationTimeoutOption? = null,
        pendingAppLaunch: PendingAppLaunch? = null,
        micOwnership: BackgroundMicOwnershipState? = null,
        wakeWordStateLabel: String? = null,
        speechEngineStateLabel: String? = null,
        currentModeLabel: String? = null,
        notificationText: String? = null,
        wakeModelAvailable: Boolean? = null,
        voskModelAvailable: Boolean? = null,
        wakeModelLoaded: Boolean? = null,
        voskModelLoaded: Boolean? = null,
        lastWakeScore: Float? = null,
        lastRecognizedCommand: String? = null,
        lastActionResult: String? = null,
        lastActionStatus: ControlResultStatus? = null,
        needsForegroundAction: Boolean? = null,
        startedAtMs: Long? = null,
        runtimeDurationMs: Long? = null,
        wakeSessionCount: Int? = null,
        wakeLockHeld: Boolean? = null,
        batteryPercent: Int? = null,
        lowBatteryPaused: Boolean? = null,
        pendingConfirmation: PendingConfirmation? = null,
        clearPendingConfirmation: Boolean = false,
        clearPendingAppLaunch: Boolean = false,
        greetingStatusLabel: String? = null,
        voiceResponseStateLabel: String? = null,
        lastSpokenResponse: String? = null,
        lastErrorMessage: String? = null,
        lastErrorCategory: CommandCaptureErrorCategory? = null,
    ) {
        mutateState { prev ->
            prev.copy(
                serviceState = serviceState ?: prev.serviceState,
                conversationState = conversationState ?: prev.conversationState,
                hasPlayedInitialGreeting = hasPlayedInitialGreeting ?: prev.hasPlayedInitialGreeting,
                lastWakeAcknowledgement = lastWakeAcknowledgement ?: prev.lastWakeAcknowledgement,
                conversationTimeoutOption = conversationTimeoutOption ?: prev.conversationTimeoutOption,
                pendingAppLaunch = if (clearPendingAppLaunch) null else pendingAppLaunch ?: prev.pendingAppLaunch,
                micOwnership = micOwnership ?: prev.micOwnership,
                wakeWordStateLabel = wakeWordStateLabel ?: prev.wakeWordStateLabel,
                speechEngineStateLabel = speechEngineStateLabel ?: prev.speechEngineStateLabel,
                currentModeLabel = currentModeLabel ?: prev.currentModeLabel,
                notificationText = notificationText ?: prev.notificationText,
                wakeModelAvailable = wakeModelAvailable ?: prev.wakeModelAvailable,
                voskModelAvailable = voskModelAvailable ?: prev.voskModelAvailable,
                wakeModelLoaded = wakeModelLoaded ?: prev.wakeModelLoaded,
                voskModelLoaded = voskModelLoaded ?: prev.voskModelLoaded,
                lastWakeScore = lastWakeScore ?: prev.lastWakeScore,
                lastRecognizedCommand = lastRecognizedCommand ?: prev.lastRecognizedCommand,
                lastActionResult = lastActionResult ?: prev.lastActionResult,
                lastActionStatus = lastActionStatus ?: prev.lastActionStatus,
                needsForegroundAction = needsForegroundAction ?: prev.needsForegroundAction,
                startedAtMs = startedAtMs ?: prev.startedAtMs,
                runtimeDurationMs = runtimeDurationMs ?: prev.runtimeDurationMs,
                wakeSessionCount = wakeSessionCount ?: prev.wakeSessionCount,
                wakeLockHeld = wakeLockHeld ?: (wakeLockController?.isHeld?.value ?: false),
                batteryPercent = batteryPercent ?: prev.batteryPercent,
                lowBatteryPaused = lowBatteryPaused ?: prev.lowBatteryPaused,
                pendingConfirmation = if (clearPendingConfirmation) null else pendingConfirmation ?: prev.pendingConfirmation,
                greetingStatusLabel = greetingStatusLabel ?: prev.greetingStatusLabel,
                voiceResponseStateLabel = voiceResponseStateLabel ?: prev.voiceResponseStateLabel,
                lastSpokenResponse = lastSpokenResponse ?: prev.lastSpokenResponse,
                lastErrorMessage = lastErrorMessage ?: prev.lastErrorMessage,
                lastErrorCategory = lastErrorCategory ?: prev.lastErrorCategory,
            )
        }
    }

    private fun buildFeedbackText(result: ControlResult): String = when (result.status) {
        ControlResultStatus.SUCCESS -> when (result.actionType) {
            CommandActionType.RETURN_HOME -> "Returning to Home"
            CommandActionType.LOCK_SCREEN -> "Screen lock requested"
            CommandActionType.SHOW_POWER_MENU -> "Android power menu opened — manual shutdown required"
            CommandActionType.OPEN_APP -> result.displayName
            CommandActionType.MEDIA_PLAY_PAUSE -> "Media play/pause toggled"
            CommandActionType.CUSTOM -> "Command executed"
        }
        ControlResultStatus.LAUNCH_REQUEST_DISPATCHED -> result.explanation
        ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE ->
            result.pendingAppLaunch?.let { "Tap notification to open ${it.label}" }
                ?: "Open JARVIS to launch app"
        ControlResultStatus.APP_DISABLED -> result.explanation
        ControlResultStatus.NO_LAUNCHABLE_ACTIVITY -> result.explanation
        ControlResultStatus.INVALID_APP_NAME -> result.explanation
        ControlResultStatus.LAUNCH_FAILED -> result.explanation
        ControlResultStatus.NEEDS_FOREGROUND_INTERACTION -> "Open JARVIS to complete this action"
        ControlResultStatus.APP_NOT_INSTALLED -> "App not installed"
        ControlResultStatus.AMBIGUOUS_APP -> "Multiple matching apps — open JARVIS to choose"
        ControlResultStatus.SERVICE_DISABLED,
        ControlResultStatus.SERVICE_NOT_CONNECTED,
        -> "Enable Accessibility Service for ${result.displayName}"
        ControlResultStatus.COMMAND_DISABLED -> "Command is disabled"
        else -> "Command failed (${result.status.label})"
    }

    companion object {
        const val DEFAULT_REARM_COOLDOWN_MS = 1_000L
        const val DEFAULT_CONFIRMATION_TIMEOUT_MS = 30_000L
        const val DEFAULT_POST_TTS_GUARD_MS = 250L
        const val MAX_CONSECUTIVE_CAPTURE_ERRORS = 2

        private val NON_RECOVERABLE_CAPTURE_ERRORS = setOf(
            CommandCaptureErrorCategory.WAKE_RELEASE_FAILED,
            CommandCaptureErrorCategory.MODEL_UNAVAILABLE,
            CommandCaptureErrorCategory.PERMISSION_DENIED,
            CommandCaptureErrorCategory.MIC_OWNERSHIP_FAILED,
            CommandCaptureErrorCategory.AUDIO_RECORD_UNAVAILABLE,
            CommandCaptureErrorCategory.AUDIO_RECORD_INIT_FAILED,
            CommandCaptureErrorCategory.AUDIO_RECORD_START_FAILED,
            CommandCaptureErrorCategory.RECOGNIZER_INIT_FAILED,
            CommandCaptureErrorCategory.ALREADY_CAPTURING,
        )
    }
}
