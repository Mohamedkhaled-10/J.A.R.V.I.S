package com.jarvis.assistant.device.control

import com.jarvis.assistant.device.accessibility.AccessibilityActionExecutor
import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.accessibility.AndroidAccessibilityActionExecutor
import com.jarvis.assistant.device.apps.AppLaunchOutcome
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.ApplicationLauncher
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.domain.model.CommandActionType

/**
 * Real Android implementation of [DeviceActionExecutor].
 * Combines narrow-visibility app launching with privacy-scoped global Accessibility actions.
 */
class AndroidControlEngine(
    private val appResolver: InstalledAppResolver,
    private val appLauncher: ApplicationLauncher,
    private val accessibilityExecutor: AccessibilityActionExecutor,
) : DeviceActionExecutor {

    override fun getCapabilities(): ControlCapabilitiesSnapshot =
        buildSnapshot(accessibilityExecutor.getServiceState())

    override fun refreshCapabilities(): ControlCapabilitiesSnapshot =
        buildSnapshot(accessibilityExecutor.refreshServiceState())

    override fun getAccessibilityState(): AccessibilityServiceState =
        accessibilityExecutor.refreshServiceState()

    override fun resolveApp(
        targetPackageName: String?,
        targetAppName: String?,
    ): AppResolutionResult = appResolver.resolve(
        targetPackageName = targetPackageName,
        targetAppName = targetAppName,
    )

    override fun launchApp(app: InstalledAppModel): AppLaunchOutcome =
        appLauncher.launchApp(app)

    override fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String> {
        val outcome = accessibilityExecutor.executeGlobalAction(actionType)
        return outcome.status to outcome.message
    }

    private fun buildSnapshot(serviceState: AccessibilityServiceState): ControlCapabilitiesSnapshot {
        val apiLevel = accessibilityExecutor.getApiLevel()
        val serviceConnected = serviceState == AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED

        val actions = listOf(
            ActionCapabilityItem(
                actionType = CommandActionType.OPEN_APP,
                label = "Open App",
                available = true,
                minApiLevel = 26,
                requiresAccessibility = false,
                statusDetail = "Available independently (foreground launch)",
            ),
            ActionCapabilityItem(
                actionType = CommandActionType.RETURN_HOME,
                label = "Return Home",
                available = serviceConnected,
                minApiLevel = 26,
                requiresAccessibility = true,
                statusDetail = if (serviceConnected) {
                    "Ready via GLOBAL_ACTION_HOME"
                } else {
                    "Requires Accessibility (${serviceState.label})"
                },
            ),
            ActionCapabilityItem(
                actionType = CommandActionType.LOCK_SCREEN,
                label = "Lock Screen",
                available = serviceConnected && apiLevel >= 28,
                minApiLevel = 28,
                requiresAccessibility = true,
                statusDetail = when {
                    apiLevel < 28 -> "Requires API 28+ (current API $apiLevel)"
                    serviceConnected -> "Ready via GLOBAL_ACTION_LOCK_SCREEN"
                    else -> "Requires Accessibility (${serviceState.label})"
                },
            ),
            ActionCapabilityItem(
                actionType = CommandActionType.SHOW_POWER_MENU,
                label = "Power Menu",
                available = serviceConnected,
                minApiLevel = 26,
                requiresAccessibility = true,
                statusDetail = if (serviceConnected) {
                    "Ready • Confirmation required"
                } else {
                    "Requires Accessibility (${serviceState.label})"
                },
            ),
            ActionCapabilityItem(
                actionType = CommandActionType.MEDIA_PLAY_PAUSE,
                label = "Media Play / Pause",
                available = serviceConnected && apiLevel >= AndroidAccessibilityActionExecutor.API_MEDIA_PLAY_PAUSE,
                minApiLevel = AndroidAccessibilityActionExecutor.API_MEDIA_PLAY_PAUSE,
                requiresAccessibility = true,
                statusDetail = when {
                    apiLevel < AndroidAccessibilityActionExecutor.API_MEDIA_PLAY_PAUSE ->
                        "Requires API 36+ (current API $apiLevel)"
                    serviceConnected -> "Ready via GLOBAL_ACTION_MEDIA_PLAY_PAUSE"
                    else -> "Requires Accessibility (${serviceState.label})"
                },
            ),
        )

        return ControlCapabilitiesSnapshot(
            accessibilityState = serviceState,
            apiLevel = apiLevel,
            actions = actions,
        )
    }
}
