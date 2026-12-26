package com.jarvis.assistant.device.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Narrowly scoped AccessibilityService used EXCLUSIVELY to perform explicit
 * global device actions requested by the user:
 * - GLOBAL_ACTION_HOME
 * - GLOBAL_ACTION_LOCK_SCREEN (API 28+)
 * - GLOBAL_ACTION_POWER_DIALOG (explicit confirmation required)
 * - GLOBAL_ACTION_MEDIA_PLAY_PAUSE (API 36+)
 *
 * Strict privacy guarantees:
 * - Does NOT retrieve window content (`canRetrieveWindowContent="false"`).
 * - Does NOT inspect view hierarchies or read text from any app.
 * - Does NOT capture screenshots, gestures, keystrokes, or notifications.
 * - Discards every accessibility event immediately without inspection or persistence.
 */
class JarvisAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityControlBridge.onServiceConnected(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Strictly ignore and discard every event payload immediately.
    }

    override fun onInterrupt() {
        // No continuous observation or feedback loops to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AccessibilityControlBridge.onServiceDisconnected(applicationContext)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityControlBridge.onServiceDisconnected(applicationContext)
        super.onDestroy()
    }
}
