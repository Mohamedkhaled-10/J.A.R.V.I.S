package com.jarvis.assistant

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.PlaybackState
import com.jarvis.assistant.companion.audio.AudioDeviceRegistry
import com.jarvis.assistant.companion.audio.AudioDeviceSummary
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.media.MediaPlatformGateway
import com.jarvis.assistant.companion.media.MediaSessionControlManager
import com.jarvis.assistant.companion.media.MediaSessionHandle
import com.jarvis.assistant.companion.mode.AssistantUsageMode
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.companion.mode.InMemoryUsageModeStore
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.speech.farfield.HeadsetMicPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HeadphoneRoutingAndMediaTest {

    private class FakeAudioDeviceRegistry(
        var inputs: List<AudioDeviceSummary> = emptyList(),
        var outputs: List<AudioDeviceSummary> = emptyList(),
    ) : AudioDeviceRegistry {
        var observing: Boolean = false
            private set
        private var callback: (() -> Unit)? = null

        override fun listInputDevices(): List<AudioDeviceSummary> = inputs
        override fun listOutputDevices(): List<AudioDeviceSummary> = outputs

        override fun startListening(onDevicesChanged: () -> Unit) {
            observing = true
            callback = onDevicesChanged
        }

        override fun stopListening() {
            observing = false
            callback = null
        }

        fun emitChange() {
            callback?.invoke()
        }
    }

    @Test
    fun `audio route monitor detects headset disconnect and triggers usage mode silence`() {
        val registry = FakeAudioDeviceRegistry(
            inputs = listOf(
                AudioDeviceSummary(1, AudioDeviceInfo.TYPE_BUILTIN_MIC, "Phone", isSource = true, isSink = false),
                AudioDeviceSummary(2, AudioDeviceInfo.TYPE_WIRED_HEADSET, "Pixel Buds USB-C", isSource = true, isSink = false),
            ),
            outputs = listOf(
                AudioDeviceSummary(3, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker", isSource = false, isSink = true),
                AudioDeviceSummary(4, AudioDeviceInfo.TYPE_WIRED_HEADSET, "Pixel Buds USB-C", isSource = false, isSink = true),
            ),
        )
        val monitor = AudioRouteMonitor(registry)
        val modeManager = AssistantUsageModeManager(
            store = InMemoryUsageModeStore(),
            initialHeadphonesConnected = true,
        )
        var silencedNotificationAudio = 0
        modeManager.onSilenceNotificationAudioRequired = { silencedNotificationAudio++ }
        modeManager.selectMode(AssistantUsageMode.COMMUTE)

        monitor.onHeadphonesConnectionChanged = { connected ->
            modeManager.onHeadsetConnectionChanged(connected)
        }

        monitor.start()
        assertTrue(registry.observing)
        assertTrue(monitor.currentState().headphonesConnected)
        assertTrue(monitor.currentState().headphoneMicAvailable)

        // Mic preference resolution
        assertNull(monitor.resolvePreferredInputSummary(HeadsetMicPreference.AUTO))
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_MIC, monitor.resolvePreferredInputSummary(HeadsetMicPreference.PHONE_MICROPHONE)?.type)
        assertEquals(AudioDeviceInfo.TYPE_WIRED_HEADSET, monitor.resolvePreferredInputSummary(HeadsetMicPreference.HEADSET_MICROPHONE)?.type)

        // Disconnect headset -> should switch route to Phone Speaker and silence Commute notification audio
        registry.inputs = listOf(
            AudioDeviceSummary(1, AudioDeviceInfo.TYPE_BUILTIN_MIC, "Phone", isSource = true, isSink = false),
        )
        registry.outputs = listOf(
            AudioDeviceSummary(3, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker", isSource = false, isSink = true),
        )
        registry.emitChange()

        val afterDisconnect = monitor.currentState()
        assertFalse(afterDisconnect.headphonesConnected)
        assertFalse(afterDisconnect.headphoneMicAvailable)
        assertEquals("Phone Speaker", afterDisconnect.outputDeviceLabel)
        assertNull(monitor.resolvePreferredInputSummary(HeadsetMicPreference.HEADSET_MICROPHONE))
        assertEquals(1, silencedNotificationAudio)

        monitor.stop()
        assertFalse(registry.observing)
        assertFalse(monitor.currentState().isObserving)
    }

    @Test
    fun `media session control handles missing access and security exception safely`() {
        val noAccess = object : NotificationAccessChecker {
            private val snap = MutableStateFlow(NotificationAccessSnapshot())
            override val snapshot: StateFlow<NotificationAccessSnapshot> = snap
            override fun isNotificationAccessGranted(): Boolean = false
            override fun isListenerConnected(): Boolean = false
            override fun refresh(): NotificationAccessSnapshot = snap.value
            override fun setListenerConnected(connected: Boolean) = Unit
            override fun openNotificationListenerSettings(): Boolean = false
        }
        val secExGateway = object : MediaPlatformGateway {
            override fun getActiveSessions(): Result<List<MediaSessionHandle>> =
                Result.failure(SecurityException("Missing listener permission"))
            override fun getMusicVolume(): Pair<Int, Int> = 7 to 15
            override fun adjustMusicVolume(direction: Int): Pair<Int, Int> = 7 to 15
        }
        val managerDenied = MediaSessionControlManager(noAccess, secExGateway)
        val snap = managerDenied.inspectActiveMedia()
        assertFalse(snap.hasNotificationAccess)
        assertFalse(snap.hasActiveSession)
        val playFail = managerDenied.playMusic()
        assertFalse(playFail.succeeded)
        assertTrue(playFail.spokenFeedback.contains("Notification Access", ignoreCase = true))

        // Granted flag true, but SecurityException thrown by OS -> still safe & honest
        val grantedAccess = object : NotificationAccessChecker {
            private val s = MutableStateFlow(NotificationAccessSnapshot())
            override val snapshot: StateFlow<NotificationAccessSnapshot> = s
            override fun isNotificationAccessGranted(): Boolean = true
            override fun isListenerConnected(): Boolean = true
            override fun refresh(): NotificationAccessSnapshot = s.value
            override fun setListenerConnected(connected: Boolean) = Unit
            override fun openNotificationListenerSettings(): Boolean = true
        }
        val secExCaught = MediaSessionControlManager(grantedAccess, secExGateway).inspectActiveMedia()
        assertFalse(secExCaught.hasNotificationAccess)
        assertFalse(secExCaught.hasActiveSession)
    }

    @Test
    fun `media session control dispatches transport actions metadata and music volume only`() {
        val grantedAccess = object : NotificationAccessChecker {
            private val s = MutableStateFlow(NotificationAccessSnapshot())
            override val snapshot: StateFlow<NotificationAccessSnapshot> = s
            override fun isNotificationAccessGranted(): Boolean = true
            override fun isListenerConnected(): Boolean = true
            override fun refresh(): NotificationAccessSnapshot = s.value
            override fun setListenerConnected(connected: Boolean) = Unit
            override fun openNotificationListenerSettings(): Boolean = true
        }

        val actionsLog = mutableListOf<String>()
        var currentVolume = 8
        val spotifyHandle = object : MediaSessionHandle {
            override val packageName: String = "com.spotify.music"
            override val appLabel: String = "Spotify"
            override var isPlaying: Boolean = true
            override val trackTitle: String = "Midnight City"
            override val artistName: String = "M83"
            override val albumName: String = "Hurry Up, We're Dreaming"
            override val supportedActionsMask: Long =
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT

            override fun play(): Boolean {
                actionsLog.add("play")
                isPlaying = true
                return true
            }

            override fun pause(): Boolean {
                actionsLog.add("pause")
                isPlaying = false
                return true
            }

            override fun skipToNext(): Boolean {
                actionsLog.add("next")
                return true
            }

            override fun skipToPrevious(): Boolean {
                actionsLog.add("prev")
                return true
            }
        }

        val volumeAdjustDirections = mutableListOf<Int>()
        val gateway = object : MediaPlatformGateway {
            override fun getActiveSessions(): Result<List<MediaSessionHandle>> = Result.success(listOf(spotifyHandle))
            override fun getMusicVolume(): Pair<Int, Int> = currentVolume to 15
            override fun adjustMusicVolume(direction: Int): Pair<Int, Int> {
                volumeAdjustDirections.add(direction)
                if (direction == AudioManager.ADJUST_RAISE) currentVolume = (currentVolume + 1).coerceAtMost(15)
                if (direction == AudioManager.ADJUST_LOWER) currentVolume = (currentVolume - 1).coerceAtLeast(0)
                return currentVolume to 15
            }
        }

        val manager = MediaSessionControlManager(grantedAccess, gateway)
        val playing = manager.whatIsPlaying()
        assertTrue(playing.succeeded)
        assertTrue(playing.spokenFeedback.contains("Midnight City"))
        assertTrue(playing.spokenFeedback.contains("M83"))
        assertTrue(playing.spokenFeedback.contains("Spotify"))

        assertTrue(manager.pauseMusic().succeeded)
        assertTrue(manager.playMusic().succeeded)
        assertTrue(manager.nextTrack().succeeded)
        // ACTION_SKIP_TO_PREVIOUS intentionally NOT set in mask above:
        val unsupportedPrev = manager.previousTrack()
        assertFalse(unsupportedPrev.succeeded)
        assertTrue(unsupportedPrev.spokenFeedback.contains("does not support", ignoreCase = true))

        assertEquals(listOf("pause", "play", "next"), actionsLog)

        val up = manager.volumeUp()
        assertTrue(up.succeeded)
        assertEquals(9, up.snapshot.musicVolume)
        val down = manager.volumeDown()
        assertTrue(down.succeeded)
        assertEquals(8, down.snapshot.musicVolume)
        assertEquals(listOf(AudioManager.ADJUST_RAISE, AudioManager.ADJUST_LOWER), volumeAdjustDirections)
        assertNotNull(up.snapshot.sourceAppLabel)
    }
}
