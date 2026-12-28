package com.jarvis.assistant.companion.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.jarvis.assistant.speech.farfield.HeadsetMicPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioDeviceSummary(
    val id: Int,
    val type: Int,
    val productName: String,
    val isSource: Boolean,
    val isSink: Boolean,
    val androidDevice: AudioDeviceInfo? = null,
)

data class AudioRouteState(
    val headphonesConnected: Boolean = false,
    val headphoneMicAvailable: Boolean = false,
    val outputDeviceLabel: String = "Phone Speaker",
    val inputDeviceLabel: String = "Built-in Phone Mic",
    val outputDeviceType: Int? = null,
    val inputDeviceType: Int? = null,
    val isObserving: Boolean = false,
)

interface AudioDeviceRegistry {
    fun listInputDevices(): List<AudioDeviceSummary>
    fun listOutputDevices(): List<AudioDeviceSummary>
    fun startListening(onDevicesChanged: () -> Unit)
    fun stopListening()
}

class AndroidAudioDeviceRegistry(
    context: Context,
) : AudioDeviceRegistry {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeCallback: AudioDeviceCallback? = null

    override fun listInputDevices(): List<AudioDeviceSummary> =
        audioManager?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.map { it.toSummary() }.orEmpty()

    override fun listOutputDevices(): List<AudioDeviceSummary> =
        audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.map { it.toSummary() }.orEmpty()

    override fun startListening(onDevicesChanged: () -> Unit) {
        val am = audioManager ?: return
        if (activeCallback != null) return
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                onDevicesChanged()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                onDevicesChanged()
            }
        }
        activeCallback = callback
        am.registerAudioDeviceCallback(callback, mainHandler)
    }

    override fun stopListening() {
        val am = audioManager ?: return
        val callback = activeCallback ?: return
        activeCallback = null
        try {
            am.unregisterAudioDeviceCallback(callback)
        } catch (_: Throwable) {
            // Safe cleanup if already unregistered.
        }
    }

    private fun AudioDeviceInfo.toSummary(): AudioDeviceSummary = AudioDeviceSummary(
        id = id,
        type = type,
        productName = productName?.toString()?.trim().orEmpty(),
        isSource = isSource,
        isSink = isSink,
        androidDevice = this,
    )
}

/**
 * Monitors real connected audio output/input routes using Android `AudioManager` + `AudioDeviceCallback`.
 * Resolves `AudioRecord.setPreferredDevice(...)` for [HeadsetMicPreference] without faking routes.
 */
class AudioRouteMonitor(
    private val registry: AudioDeviceRegistry,
) {
    private val lock = Any()
    private val _state = MutableStateFlow(computeRouteState(isObserving = false))
    val state: StateFlow<AudioRouteState> = _state.asStateFlow()

    @Volatile
    var onHeadphonesConnectionChanged: ((connected: Boolean) -> Unit)? = null

    fun currentState(): AudioRouteState = _state.value

    fun start() {
        synchronized(lock) {
            if (_state.value.isObserving) return
            registry.startListening { refresh() }
            val next = computeRouteState(isObserving = true)
            val prevConnected = _state.value.headphonesConnected
            _state.value = next
            if (prevConnected != next.headphonesConnected) {
                onHeadphonesConnectionChanged?.invoke(next.headphonesConnected)
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            registry.stopListening()
            _state.value = _state.value.copy(isObserving = false)
        }
    }

    fun refresh(): AudioRouteState {
        var changedTo: Boolean? = null
        val next = synchronized(lock) {
            val prev = _state.value
            val computed = computeRouteState(isObserving = prev.isObserving)
            if (prev.headphonesConnected != computed.headphonesConnected) {
                changedTo = computed.headphonesConnected
            }
            _state.value = computed
            computed
        }
        changedTo?.let { onHeadphonesConnectionChanged?.invoke(it) }
        return next
    }

    /**
     * Queries the live platform output device list right now (never trusts a stale cached route)
     * and synchronizes [state] / disconnect callbacks if the route changed.
     */
    fun hasActiveHeadphoneOutput(): Boolean = refresh().headphonesConnected

    fun resolvePreferredInputSummary(preference: HeadsetMicPreference): AudioDeviceSummary? {
        val inputs = registry.listInputDevices()
        return when (preference) {
            HeadsetMicPreference.AUTO -> null
            HeadsetMicPreference.PHONE_MICROPHONE ->
                inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            HeadsetMicPreference.HEADSET_MICROPHONE ->
                inputs.firstOrNull { isHeadsetInputType(it.type) }
        }
    }

    fun resolvePreferredInputDevice(preference: HeadsetMicPreference): AudioDeviceInfo? =
        resolvePreferredInputSummary(preference)?.androidDevice

    private fun computeRouteState(isObserving: Boolean): AudioRouteState {
        val outputs = registry.listOutputDevices()
        val inputs = registry.listInputDevices()

        val preferredHeadphoneOut = outputs
            .sortedBy { headphoneOutputPriority(it.type) }
            .firstOrNull { isHeadphoneOutputType(it.type) }

        val speakerOut = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?: outputs.firstOrNull()

        val activeOut = preferredHeadphoneOut ?: speakerOut
        val headsetMic = inputs
            .sortedBy { headsetInputPriority(it.type) }
            .firstOrNull { isHeadsetInputType(it.type) }
        val builtInMic = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ?: inputs.firstOrNull()
        val activeIn = headsetMic ?: builtInMic

        return AudioRouteState(
            headphonesConnected = preferredHeadphoneOut != null,
            headphoneMicAvailable = headsetMic != null,
            outputDeviceLabel = activeOut?.let { formatOutputLabel(it) } ?: "Phone Speaker",
            inputDeviceLabel = activeIn?.let { formatInputLabel(it) } ?: "Built-in Phone Mic",
            outputDeviceType = activeOut?.type,
            inputDeviceType = activeIn?.type,
            isObserving = isObserving,
        )
    }

    companion object {
        fun isHeadphoneOutputType(type: Int): Boolean {
            if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                type == AudioDeviceInfo.TYPE_USB_HEADSET
            ) {
                return true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                type == AudioDeviceInfo.TYPE_BLE_HEADSET
            ) {
                return true
            }
            return false
        }

        fun isHeadsetInputType(type: Int): Boolean {
            if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                type == AudioDeviceInfo.TYPE_USB_HEADSET
            ) {
                return true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                type == AudioDeviceInfo.TYPE_BLE_HEADSET
            ) {
                return true
            }
            return false
        }

        private fun headphoneOutputPriority(type: Int): Int = when {
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> 0
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> 1
            type == AudioDeviceInfo.TYPE_USB_HEADSET -> 2
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET -> 3
            type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 4
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 5
            else -> 99
        }

        private fun headsetInputPriority(type: Int): Int = when {
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> 0
            type == AudioDeviceInfo.TYPE_USB_HEADSET -> 1
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET -> 2
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 3
            else -> 99
        }

        private fun formatOutputLabel(device: AudioDeviceSummary): String {
            val base = when {
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ->
                    "LE Bluetooth Headset"
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth Headphones"
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth Headset"
                device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone Speaker"
                else -> "Audio Output"
            }
            val custom = device.productName
            return if (custom.isNotBlank() && isHeadphoneOutputType(device.type)) {
                "$base ($custom)"
            } else {
                base
            }
        }

        private fun formatInputLabel(device: AudioDeviceSummary): String {
            val base = when {
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset Mic"
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset Mic"
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ->
                    "LE Bluetooth Mic"
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth Mic"
                device.type == AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in Phone Mic"
                else -> "Microphone"
            }
            val custom = device.productName
            return if (custom.isNotBlank() && isHeadsetInputType(device.type)) {
                "$base ($custom)"
            } else {
                base
            }
        }
    }
}
