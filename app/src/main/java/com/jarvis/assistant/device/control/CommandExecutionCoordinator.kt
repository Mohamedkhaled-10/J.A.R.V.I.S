package com.jarvis.assistant.device.control

import com.jarvis.assistant.data.execution.ExecutionHistoryRepository
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.domain.repository.CommandRepository
import kotlinx.coroutines.flow.first

/**
 * Safety-first coordinator executing interpreted commands through [DeviceActionExecutor].
 *
 * Enforces the strict Phase 04 pipeline:
 * 1. Rejects NoMatch, InvalidInput, Suggestion, and Ambiguous results.
 * 2. Reloads database commands fresh from Room (never trusts cached state).
 * 3. Checks existence, enabled flag, and matching action type.
 * 4. Rejects CUSTOM as UNSUPPORTED_ACTION.
 * 5. Enforces explicit confirmation for SHOW_POWER_MENU and flagged commands.
 * 6. Records genuine execution attempts (success & failure) into [ExecutionHistoryRepository].
 */
class CommandExecutionCoordinator(
    private val commandRepository: CommandRepository,
    private val deviceExecutor: DeviceActionExecutor,
    private val historyRepository: ExecutionHistoryRepository,
    private val confirmationHandler: ActionConfirmationHandler = ActionConfirmationHandler(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    suspend fun execute(
        interpretation: InterpretationResult,
        source: ExecutionSource = ExecutionSource.TEXT_TEST,
        confirmedByUser: Boolean = false,
        selectedPackageOverride: String? = null,
    ): ControlResult {
        val now = clock()

        // 1. Validate interpretation outcome
        return when (interpretation) {
            is InterpretationResult.InvalidInput -> recordAndReturn(
                ControlResult(
                    commandId = null,
                    intentId = "INVALID_INPUT",
                    displayName = "Invalid Input",
                    actionType = CommandActionType.CUSTOM,
                    originalInput = interpretation.originalInput,
                    timestamp = now,
                    status = ControlResultStatus.UNSUPPORTED_ACTION,
                    explanation = "Cannot execute invalid input: ${interpretation.reason}",
                    source = source,
                ),
            )

            is InterpretationResult.NoMatch -> recordAndReturn(
                ControlResult(
                    commandId = null,
                    intentId = "NO_MATCH",
                    displayName = "Unrecognized Command",
                    actionType = CommandActionType.CUSTOM,
                    originalInput = interpretation.originalInput,
                    timestamp = now,
                    status = ControlResultStatus.COMMAND_NOT_FOUND,
                    explanation = "Cannot execute unrecognized command: ${interpretation.explanation}",
                    source = source,
                ),
            )

            is InterpretationResult.Suggestion -> recordAndReturn(
                ControlResult(
                    commandId = interpretation.candidate.commandId,
                    intentId = interpretation.candidate.intentId,
                    displayName = interpretation.candidate.displayName,
                    actionType = interpretation.candidate.actionType,
                    originalInput = interpretation.originalInput,
                    timestamp = now,
                    status = ControlResultStatus.CONFIRMATION_REQUIRED,
                    explanation = "Fuzzy suggestions cannot execute directly. Confirm or refine the command phrase first.",
                    source = source,
                ),
            )

            is InterpretationResult.Ambiguous -> recordAndReturn(
                ControlResult(
                    commandId = null,
                    intentId = "AMBIGUOUS",
                    displayName = "Ambiguous Command",
                    actionType = CommandActionType.CUSTOM,
                    originalInput = interpretation.originalInput,
                    timestamp = now,
                    status = ControlResultStatus.CONFIRMATION_REQUIRED,
                    explanation = "Ambiguous interpretation cannot execute automatically. Please clarify the intended command.",
                    source = source,
                ),
            )

            is InterpretationResult.ConfirmedMatch -> executeConfirmedDatabaseCommand(
                interpretation = interpretation,
                source = source,
                confirmedByUser = confirmedByUser,
                selectedPackageOverride = selectedPackageOverride,
                timestamp = now,
            )

            is InterpretationResult.DynamicIntent -> executeDynamicIntent(
                interpretation = interpretation,
                source = source,
                selectedPackageOverride = selectedPackageOverride,
                timestamp = now,
            )
        }
    }

    private suspend fun executeConfirmedDatabaseCommand(
        interpretation: InterpretationResult.ConfirmedMatch,
        source: ExecutionSource,
        confirmedByUser: Boolean,
        selectedPackageOverride: String?,
        timestamp: Long,
    ): ControlResult {
        val match = interpretation.match

        // Reload fresh command state from Room — never trust stale cached objects.
        val liveCommand = commandRepository.observeCommandById(match.commandId).first()
            ?: return recordAndReturn(
                ControlResult(
                    commandId = match.commandId,
                    intentId = match.intentId,
                    displayName = match.displayName,
                    actionType = match.actionType,
                    originalInput = interpretation.originalInput,
                    timestamp = timestamp,
                    status = ControlResultStatus.COMMAND_NOT_FOUND,
                    explanation = "Command \"${match.displayName}\" no longer exists in the local database.",
                    source = source,
                ),
            )

        if (!liveCommand.isEnabled) {
            return recordAndReturn(
                ControlResult(
                    commandId = liveCommand.id,
                    intentId = liveCommand.intentId,
                    displayName = liveCommand.displayName,
                    actionType = liveCommand.actionType,
                    originalInput = interpretation.originalInput,
                    timestamp = timestamp,
                    status = ControlResultStatus.COMMAND_DISABLED,
                    explanation = "Command \"${liveCommand.displayName}\" is disabled and cannot be executed.",
                    source = source,
                ),
            )
        }

        if (liveCommand.actionType != match.actionType) {
            return recordAndReturn(
                ControlResult(
                    commandId = liveCommand.id,
                    intentId = liveCommand.intentId,
                    displayName = liveCommand.displayName,
                    actionType = liveCommand.actionType,
                    originalInput = interpretation.originalInput,
                    timestamp = timestamp,
                    status = ControlResultStatus.EXECUTION_FAILED,
                    explanation = "Command action changed in the database since interpretation. Re-analyze before executing.",
                    source = source,
                ),
            )
        }

        if (liveCommand.actionType == CommandActionType.CUSTOM) {
            return recordAndReturn(
                ControlResult(
                    commandId = liveCommand.id,
                    intentId = liveCommand.intentId,
                    displayName = liveCommand.displayName,
                    actionType = liveCommand.actionType,
                    originalInput = interpretation.originalInput,
                    timestamp = timestamp,
                    status = ControlResultStatus.UNSUPPORTED_ACTION,
                    explanation = "CUSTOM actions are not executable in Phase 04.",
                    source = source,
                ),
            )
        }

        // Enforce confirmation (SHOW_POWER_MENU ALWAYS requires confirmation)
        val needsConfirmation = confirmationHandler.requiresConfirmation(
            actionType = liveCommand.actionType,
            commandRequiresConfirmation = liveCommand.requiresConfirmation,
        )
        if (needsConfirmation && !confirmedByUser) {
            val prompt = confirmationHandler.buildPrompt(liveCommand.actionType, liveCommand.displayName)
            return ControlResult(
                commandId = liveCommand.id,
                intentId = liveCommand.intentId,
                displayName = liveCommand.displayName,
                actionType = liveCommand.actionType,
                originalInput = interpretation.originalInput,
                timestamp = timestamp,
                status = ControlResultStatus.CONFIRMATION_REQUIRED,
                explanation = prompt.message,
                source = source,
            )
        }

        val outcome = when (liveCommand.actionType) {
            CommandActionType.OPEN_APP -> executeOpenApp(
                commandId = liveCommand.id,
                intentId = liveCommand.intentId,
                displayName = liveCommand.displayName,
                originalInput = interpretation.originalInput,
                targetPackageName = selectedPackageOverride ?: liveCommand.targetPackageName,
                targetAppName = if (selectedPackageOverride != null) null else liveCommand.targetAppName,
                source = source,
                timestamp = timestamp,
            )

            CommandActionType.RETURN_HOME,
            CommandActionType.LOCK_SCREEN,
            CommandActionType.SHOW_POWER_MENU,
            CommandActionType.MEDIA_PLAY_PAUSE,
            -> {
                val (status, message) = deviceExecutor.executeGlobalAction(liveCommand.actionType)
                ControlResult(
                    commandId = liveCommand.id,
                    intentId = liveCommand.intentId,
                    displayName = liveCommand.displayName,
                    actionType = liveCommand.actionType,
                    originalInput = interpretation.originalInput,
                    timestamp = timestamp,
                    status = status,
                    explanation = message,
                    source = source,
                )
            }

            CommandActionType.CUSTOM -> ControlResult(
                commandId = liveCommand.id,
                intentId = liveCommand.intentId,
                displayName = liveCommand.displayName,
                actionType = liveCommand.actionType,
                originalInput = interpretation.originalInput,
                timestamp = timestamp,
                status = ControlResultStatus.UNSUPPORTED_ACTION,
                explanation = "CUSTOM actions are not executable in Phase 04.",
                source = source,
            )
        }

        return recordAndReturn(outcome)
    }

    private suspend fun executeDynamicIntent(
        interpretation: InterpretationResult.DynamicIntent,
        source: ExecutionSource,
        selectedPackageOverride: String?,
        timestamp: Long,
    ): ControlResult {
        if (interpretation.actionType != CommandActionType.OPEN_APP) {
            return recordAndReturn(
                ControlResult(
                    commandId = null,
                    intentId = "DYNAMIC_${interpretation.actionType.name}",
                    displayName = interpretation.requestedAppName,
                    actionType = interpretation.actionType,
                    originalInput = interpretation.originalInput,
                    timestamp = timestamp,
                    status = ControlResultStatus.UNSUPPORTED_ACTION,
                    explanation = "Dynamic action type ${interpretation.actionType.name} is not supported.",
                    source = source,
                ),
            )
        }

        val outcome = executeOpenApp(
            commandId = null,
            intentId = "DYNAMIC_OPEN_APP",
            displayName = "Open ${interpretation.requestedAppName}",
            originalInput = interpretation.originalInput,
            targetPackageName = selectedPackageOverride,
            targetAppName = if (selectedPackageOverride != null) null else interpretation.requestedAppName,
            source = source,
            timestamp = timestamp,
        )
        return recordAndReturn(outcome)
    }

    private fun executeOpenApp(
        commandId: Long?,
        intentId: String,
        displayName: String,
        originalInput: String,
        targetPackageName: String?,
        targetAppName: String?,
        source: ExecutionSource,
        timestamp: Long,
    ): ControlResult {
        return when (
            val resolved = deviceExecutor.resolveApp(
                targetPackageName = targetPackageName,
                targetAppName = targetAppName,
            )
        ) {
            is AppResolutionResult.Resolved -> {
                val launchOutcome = deviceExecutor.launchApp(resolved.app)
                val pendingLaunch = if (launchOutcome.requiresUserTapFallback) {
                    PendingAppLaunch(
                        packageName = launchOutcome.targetPackageName ?: resolved.app.packageName,
                        label = launchOutcome.targetLabel ?: resolved.app.label,
                        createdAtMs = timestamp,
                    )
                } else {
                    null
                }
                ControlResult(
                    commandId = commandId,
                    intentId = intentId,
                    displayName = displayName,
                    actionType = CommandActionType.OPEN_APP,
                    originalInput = originalInput,
                    timestamp = timestamp,
                    status = launchOutcome.status,
                    explanation = launchOutcome.message,
                    source = source,
                    pendingAppLaunch = pendingLaunch,
                )
            }

            is AppResolutionResult.Ambiguous -> ControlResult(
                commandId = commandId,
                intentId = intentId,
                displayName = displayName,
                actionType = CommandActionType.OPEN_APP,
                originalInput = originalInput,
                timestamp = timestamp,
                status = ControlResultStatus.AMBIGUOUS_APP,
                explanation = "Multiple installed apps matched \"${resolved.query}\". Please select which app to open.",
                source = source,
                ambiguousApps = resolved.candidates,
            )

            is AppResolutionResult.NotInstalled -> ControlResult(
                commandId = commandId,
                intentId = intentId,
                displayName = displayName,
                actionType = CommandActionType.OPEN_APP,
                originalInput = originalInput,
                timestamp = timestamp,
                status = ControlResultStatus.APP_NOT_INSTALLED,
                explanation = "Application \"${resolved.query}\" is not installed.",
                source = source,
            )

            is AppResolutionResult.Disabled -> ControlResult(
                commandId = commandId,
                intentId = intentId,
                displayName = displayName,
                actionType = CommandActionType.OPEN_APP,
                originalInput = originalInput,
                timestamp = timestamp,
                status = ControlResultStatus.APP_DISABLED,
                explanation = "Application \"${resolved.app.label}\" is currently disabled on this device.",
                source = source,
            )

            is AppResolutionResult.NoLaunchableActivity -> ControlResult(
                commandId = commandId,
                intentId = intentId,
                displayName = displayName,
                actionType = CommandActionType.OPEN_APP,
                originalInput = originalInput,
                timestamp = timestamp,
                status = ControlResultStatus.NO_LAUNCHABLE_ACTIVITY,
                explanation = "Application \"${resolved.label}\" (${resolved.packageName}) has no launchable activity.",
                source = source,
            )

            is AppResolutionResult.InvalidAppName -> ControlResult(
                commandId = commandId,
                intentId = intentId,
                displayName = displayName,
                actionType = CommandActionType.OPEN_APP,
                originalInput = originalInput,
                timestamp = timestamp,
                status = ControlResultStatus.INVALID_APP_NAME,
                explanation = resolved.reason,
                source = source,
            )

            is AppResolutionResult.InvalidPackage -> ControlResult(
                commandId = commandId,
                intentId = intentId,
                displayName = displayName,
                actionType = CommandActionType.OPEN_APP,
                originalInput = originalInput,
                timestamp = timestamp,
                status = ControlResultStatus.INVALID_APP_NAME,
                explanation = "Invalid target package identifier: \"${resolved.packageName}\".",
                source = source,
            )
        }
    }

    /**
     * Persists a genuine execution result (success or failure) to Room.
     * Note: pending confirmation prompts are NOT persisted as executions until confirmed.
     */
    private suspend fun recordAndReturn(result: ControlResult): ControlResult {
        historyRepository.recordExecution(result)
        return result
    }
}
