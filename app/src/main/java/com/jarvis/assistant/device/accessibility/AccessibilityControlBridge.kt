package com.jarvis.assistant.device.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

/**
 * Lifecycle bridge between [JarvisAccessibilityService] and the rest of J.A.R.V.I.S.
 *
 * Strictly exposes connection state and explicit global action dispatch.
 * Never caches screen content or accessibility events.
 */
object AccessibilityControlBridge {

    private val _state = MutableStateFlow(AccessibilityServiceState.SERVICE_DISABLED)
    val state: StateFlow<AccessibilityServiceState> = _state.asStateFlow()

    @Volatile
    private var serviceRef: WeakReference<AccessibilityService>? = null

    internal fun onServiceConnected(service: AccessibilityService) {
        serviceRef = WeakReference(service)
        _state.value = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
    }

    internal fun onServiceDisconnected(context: Context? = null) {
        serviceRef = null
        if (context != null) {
            refreshState(context)
        } else {
            _state.value = AccessibilityServiceState.SERVICE_DISABLED
        }
    }

    /**
     * Reads the real Android Accessibility Settings state to distinguish:
     * - [AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED]
     * - [AccessibilityServiceState.SERVICE_ENABLED_BUT_DISCONNECTED]
     * - [AccessibilityServiceState.SERVICE_DISABLED]
     */
    fun refreshState(context: Context): AccessibilityServiceState {
        val enabledInSettings = isServiceEnabledInSettings(context)
        val connected = serviceRef?.get() != null
        val computed = when {
            enabledInSettings && connected -> AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
            enabledInSettings && !connected -> AccessibilityServiceState.SERVICE_ENABLED_BUT_DISCONNECTED
            else -> AccessibilityServiceState.SERVICE_DISABLED
        }
        _state.value = computed
        return computed
    }

    fun isServiceEnabledInSettings(context: Context): Boolean {
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false

        val expectedComponent = ComponentName(
            context.packageName,
            JarvisAccessibilityService::class.java.name,
        )
        val expectedFull = expectedComponent.flattenToString()
        val expectedShort = expectedComponent.flattenToShortString()

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val componentString = splitter.next()
            if (componentString.equals(expectedFull, ignoreCase = true) ||
                componentString.equals(expectedShort, ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Checks whether the connected service reports [actionId] inside [AccessibilityService.getSystemActions]
     * on API 30+, then invokes [AccessibilityService.performGlobalAction] and returns its exact Boolean result.
     */
    fun performGlobalAction(actionId: Int): GlobalActionDispatchResult {
        val service = serviceRef?.get()
            ?: return GlobalActionDispatchResult.Unavailable(_state.value)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val supportedIds = try {
                service.systemActions.map { it.id }.toSet()
            } catch (_: Exception) {
                null
            }
            if (supportedIds != null && supportedIds.isNotEmpty() && actionId !in supportedIds) {
                return GlobalActionDispatchResult.NotReportedBySystem
            }
        }

        return try {
            val succeeded = service.performGlobalAction(actionId)
            GlobalActionDispatchResult.Executed(succeeded)
        } catch (e: Exception) {
            GlobalActionDispatchResult.Failed(e.message ?: "Unexpected AccessibilityService error.")
        }
    }

    /**
     * Helper strictly for deterministic unit testing of bridge state resets.
     */
    internal fun resetForTesting() {
        serviceRef = null
        _state.value = AccessibilityServiceState.SERVICE_DISABLED
    }
}

sealed interface GlobalActionDispatchResult {
    data class Executed(val succeeded: Boolean) : GlobalActionDispatchResult
    data object NotReportedBySystem : GlobalActionDispatchResult
    data class Unavailable(val state: AccessibilityServiceState) : GlobalActionDispatchResult
    data class Failed(val reason: String) : GlobalActionDispatchResult
}
