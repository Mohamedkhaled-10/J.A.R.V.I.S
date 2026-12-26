package com.jarvis.assistant.device.control

import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.domain.model.CommandActionType

data class ActionCapabilityItem(
    val actionType: CommandActionType,
    val label: String,
    val available: Boolean,
    val minApiLevel: Int,
    val requiresAccessibility: Boolean,
    val statusDetail: String,
)

/**
 * Snapshot of real Android device control capabilities.
 * [deviceControlReady] is true ONLY when the Accessibility Service is actually
 * enabled AND connected on-device.
 */
data class ControlCapabilitiesSnapshot(
    val accessibilityState: AccessibilityServiceState = AccessibilityServiceState.SERVICE_DISABLED,
    val apiLevel: Int = 26,
    val actions: List<ActionCapabilityItem> = emptyList(),
) {
    val deviceControlReady: Boolean
        get() = accessibilityState == AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED

    val supportedActionCount: Int
        get() = actions.count { it.available }
}
