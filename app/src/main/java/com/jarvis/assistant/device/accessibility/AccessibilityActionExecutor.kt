package com.jarvis.assistant.device.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Build
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.domain.model.CommandActionType

data class GlobalActionOutcome(
    val status: ControlResultStatus,
    val message: String,
)

interface AccessibilityActionExecutor {
    fun getServiceState(): AccessibilityServiceState
    fun refreshServiceState(): AccessibilityServiceState
    fun getApiLevel(): Int
    fun executeGlobalAction(actionType: CommandActionType): GlobalActionOutcome
}

/**
 * Real Android AccessibilityService global action executor.
 * Enforces API level gates and checks actual Boolean results from `performGlobalAction()`.
 */
class AndroidAccessibilityActionExecutor(
    private val context: Context,
    private val apiLevelProvider: () -> Int = { Build.VERSION.SDK_INT },
) : AccessibilityActionExecutor {

    override fun getServiceState(): AccessibilityServiceState =
        AccessibilityControlBridge.state.value

    override fun refreshServiceState(): AccessibilityServiceState =
        AccessibilityControlBridge.refreshState(context)

    override fun getApiLevel(): Int = apiLevelProvider()

    override fun executeGlobalAction(actionType: CommandActionType): GlobalActionOutcome {
        val apiLevel = apiLevelProvider()

        val (globalActionId, requiredMinApi, successMessage) = when (actionType) {
            CommandActionType.RETURN_HOME -> Triple(
                AccessibilityService.GLOBAL_ACTION_HOME,
                Build.VERSION_CODES.O,
                "Returned to the Android home screen.",
            )

            CommandActionType.LOCK_SCREEN -> Triple(
                AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN,
                Build.VERSION_CODES.P,
                "Screen locked.",
            )

            CommandActionType.SHOW_POWER_MENU -> Triple(
                AccessibilityService.GLOBAL_ACTION_POWER_DIALOG,
                Build.VERSION_CODES.LOLLIPOP,
                "The Android power menu is now open.",
            )

            CommandActionType.MEDIA_PLAY_PAUSE -> Triple(
                GLOBAL_ACTION_MEDIA_PLAY_PAUSE_COMPAT,
                API_MEDIA_PLAY_PAUSE,
                "Media play/pause global action sent.",
            )

            CommandActionType.OPEN_APP, CommandActionType.CUSTOM -> return GlobalActionOutcome(
                status = ControlResultStatus.UNSUPPORTED_ACTION,
                message = "Action type ${actionType.name} is not handled by the Accessibility global action executor.",
            )
        }

        if (apiLevel < requiredMinApi) {
            return GlobalActionOutcome(
                status = ControlResultStatus.UNSUPPORTED_API,
                message = "${actionType.label} requires Android API $requiredMinApi or higher (this device reports API $apiLevel).",
            )
        }

        val currentState = refreshServiceState()
        if (currentState == AccessibilityServiceState.SERVICE_DISABLED) {
            return GlobalActionOutcome(
                status = ControlResultStatus.SERVICE_DISABLED,
                message = "Accessibility Service is disabled. Review the disclosure and enable J.A.R.V.I.S in Android Accessibility Settings to run ${actionType.label}.",
            )
        }
        if (currentState == AccessibilityServiceState.SERVICE_ENABLED_BUT_DISCONNECTED) {
            return GlobalActionOutcome(
                status = ControlResultStatus.SERVICE_NOT_CONNECTED,
                message = "Accessibility Service is enabled in Settings but currently disconnected. Wait briefly or toggle it off and back on in Android Accessibility Settings.",
            )
        }

        return when (val dispatch = AccessibilityControlBridge.performGlobalAction(globalActionId)) {
            is GlobalActionDispatchResult.Executed -> {
                if (dispatch.succeeded) {
                    GlobalActionOutcome(
                        status = ControlResultStatus.SUCCESS,
                        message = successMessage,
                    )
                } else {
                    GlobalActionOutcome(
                        status = ControlResultStatus.EXECUTION_FAILED,
                        message = "Android declined global action ${actionType.label} (performGlobalAction returned false).",
                    )
                }
            }

            GlobalActionDispatchResult.NotReportedBySystem -> GlobalActionOutcome(
                status = ControlResultStatus.UNSUPPORTED_API,
                message = "This device's Accessibility Service did not advertise support for ${actionType.label} in getSystemActions().",
            )

            is GlobalActionDispatchResult.Unavailable -> GlobalActionOutcome(
                status = if (dispatch.state == AccessibilityServiceState.SERVICE_DISABLED) {
                    ControlResultStatus.SERVICE_DISABLED
                } else {
                    ControlResultStatus.SERVICE_NOT_CONNECTED
                },
                message = "Accessibility Service is not connected (${dispatch.state.label}).",
            )

            is GlobalActionDispatchResult.Failed -> GlobalActionOutcome(
                status = ControlResultStatus.EXECUTION_FAILED,
                message = "Global action ${actionType.label} failed: ${dispatch.reason}",
            )
        }
    }

    companion object {
        const val API_MEDIA_PLAY_PAUSE = 36
        const val GLOBAL_ACTION_MEDIA_PLAY_PAUSE_COMPAT =
            AccessibilityService.GLOBAL_ACTION_MEDIA_PLAY_PAUSE
    }
}
