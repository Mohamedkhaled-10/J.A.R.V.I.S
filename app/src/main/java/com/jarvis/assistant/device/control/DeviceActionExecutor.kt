package com.jarvis.assistant.device.control

import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.apps.AppLaunchOutcome
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.domain.model.CommandActionType

/**
 * Abstraction over Android platform device actions so execution logic
 * can be thoroughly unit-tested with fakes.
 */
interface DeviceActionExecutor {
    fun getCapabilities(): ControlCapabilitiesSnapshot
    fun refreshCapabilities(): ControlCapabilitiesSnapshot
    fun getAccessibilityState(): AccessibilityServiceState
    fun resolveApp(
        targetPackageName: String? = null,
        targetAppName: String? = null,
    ): AppResolutionResult
    fun launchApp(app: InstalledAppModel): AppLaunchOutcome
    fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String>
}
