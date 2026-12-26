package com.jarvis.assistant.device.accessibility

/**
 * Exact observable state of J.A.R.V.I.S Accessibility Service.
 * Never simulates connected status.
 */
enum class AccessibilityServiceState(val label: String) {
    SERVICE_ENABLED_AND_CONNECTED("Enabled & Connected"),
    SERVICE_ENABLED_BUT_DISCONNECTED("Enabled • Disconnected"),
    SERVICE_DISABLED("Disabled"),
}
