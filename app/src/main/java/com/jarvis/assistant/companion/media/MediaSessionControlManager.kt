package com.jarvis.assistant.companion.media

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.service.JarvisNotificationListenerService

data class ActiveMediaSnapshot(
    val hasNotificationAccess: Boolean,
    val hasActiveSession: Boolean,
    val isPlaying: Boolean,
    val sourceAppLabel: String? = null,
    val sourcePackage: String? = null,
    val trackTitle: String? = null,
    val artistName: String? = null,
    val albumName: String? = null,
    val supportsPlay: Boolean = false,
    val supportsPause: Boolean = false,
    val supportsNext: Boolean = false,
    val supportsPrevious: Boolean = false,
    val musicVolume: Int = 0,
    val musicMaxVolume: Int = 15,
    val statusMessage: String,
)

data class MediaActionOutcome(
    val succeeded: Boolean,
    val spokenFeedback: String,
    val snapshot: ActiveMediaSnapshot,
)

interface MediaSessionHandle {
    val packageName: String
    val appLabel: String
    val isPlaying: Boolean
    val trackTitle: String?
    val artistName: String?
    val albumName: String?
    val supportedActionsMask: Long
    fun play(): Boolean
    fun pause(): Boolean
    fun skipToNext(): Boolean
    fun skipToPrevious(): Boolean
}

interface MediaPlatformGateway {
    fun getActiveSessions(): Result<List<MediaSessionHandle>>
    fun getMusicVolume(): Pair<Int, Int>
    fun adjustMusicVolume(direction: Int): Pair<Int, Int>
}

class AndroidMediaPlatformGateway(
    context: Context,
) : MediaPlatformGateway {
    private val appContext = context.applicationContext
    private val mediaSessionManager =
        appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val listenerComponent =
        ComponentName(appContext, JarvisNotificationListenerService::class.java)

    override fun getActiveSessions(): Result<List<MediaSessionHandle>> {
        val manager = mediaSessionManager
            ?: return Result.failure(IllegalStateException("MediaSessionManager unavailable"))
        return try {
            val controllers = manager.getActiveSessions(listenerComponent).orEmpty()
            Result.success(controllers.map { AndroidMediaSessionHandle(it, resolveAppLabel(it.packageName)) })
        } catch (se: SecurityException) {
            Result.failure(se)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override fun getMusicVolume(): Pair<Int, Int> {
        val am = audioManager ?: return 0 to 15
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return cur to max
    }

    override fun adjustMusicVolume(direction: Int): Pair<Int, Int> {
        val am = audioManager ?: return 0 to 15
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        return getMusicVolume()
    }

    private fun resolveAppLabel(packageName: String): String {
        val pm = appContext.packageManager
        return try {
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString().takeIf { it.isNotBlank() } ?: packageName
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        } catch (_: Throwable) {
            packageName
        }
    }

    private class AndroidMediaSessionHandle(
        private val controller: MediaController,
        override val appLabel: String,
    ) : MediaSessionHandle {
        override val packageName: String get() = controller.packageName
        private val pbState: PlaybackState? get() = controller.playbackState
        private val meta: MediaMetadata? get() = controller.metadata

        override val isPlaying: Boolean
            get() = pbState?.state == PlaybackState.STATE_PLAYING

        override val trackTitle: String?
            get() = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }

        override val artistName: String?
            get() = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }

        override val albumName: String?
            get() = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() }

        override val supportedActionsMask: Long
            get() = pbState?.actions ?: 0L

        override fun play(): Boolean = try {
            controller.transportControls.play()
            true
        } catch (_: Throwable) {
            false
        }

        override fun pause(): Boolean = try {
            controller.transportControls.pause()
            true
        } catch (_: Throwable) {
            false
        }

        override fun skipToNext(): Boolean = try {
            controller.transportControls.skipToNext()
            true
        } catch (_: Throwable) {
            false
        }

        override fun skipToPrevious(): Boolean = try {
            controller.transportControls.skipToPrevious()
            true
        } catch (_: Throwable) {
            false
        }
    }
}

/**
 * Standard Android `MediaSessionManager` transport and `STREAM_MUSIC` controller.
 * - Uses only existing Notification Listener access (`JarvisNotificationListenerService`).
 * - Requests zero `MEDIA_CONTENT_CONTROL`, zero Spotify SDK/login/OAuth, zero fake track info.
 */
class MediaSessionControlManager(
    private val accessChecker: NotificationAccessChecker,
    private val gateway: MediaPlatformGateway,
) {
    fun inspectActiveMedia(): ActiveMediaSnapshot {
        val (vol, maxVol) = gateway.getMusicVolume()
        if (!accessChecker.isNotificationAccessGranted()) {
            return ActiveMediaSnapshot(
                hasNotificationAccess = false,
                hasActiveSession = false,
                isPlaying = false,
                musicVolume = vol,
                musicMaxVolume = maxVol,
                statusMessage = "Notification Access is required to inspect or control active media sessions.",
            )
        }

        val sessionsRes = gateway.getActiveSessions()
        if (sessionsRes.isFailure) {
            val err = sessionsRes.exceptionOrNull()
            val msg = if (err is SecurityException) {
                "Enable Notification Access in Android Settings to allow media controls."
            } else {
                "Unable to inspect active media sessions."
            }
            return ActiveMediaSnapshot(
                hasNotificationAccess = err !is SecurityException,
                hasActiveSession = false,
                isPlaying = false,
                musicVolume = vol,
                musicMaxVolume = maxVol,
                statusMessage = msg,
            )
        }

        val sessions = sessionsRes.getOrThrow()
        val chosen = pickPrimarySession(sessions)
            ?: return ActiveMediaSnapshot(
                hasNotificationAccess = true,
                hasActiveSession = false,
                isPlaying = false,
                musicVolume = vol,
                musicMaxVolume = maxVol,
                statusMessage = "No active media player session detected.",
            )

        val mask = chosen.supportedActionsMask
        val supportsPlay = (mask and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)) != 0L
        val supportsPause = (mask and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)) != 0L
        val supportsNext = (mask and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L
        val supportsPrev = (mask and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L

        val summary = buildString {
            append(chosen.appLabel)
            if (!chosen.trackTitle.isNullOrBlank()) {
                append(": ${chosen.trackTitle}")
                if (!chosen.artistName.isNullOrBlank()) {
                    append(" — ${chosen.artistName}")
                }
            } else {
                append(if (chosen.isPlaying) " (Playing)" else " (Paused)")
            }
        }

        return ActiveMediaSnapshot(
            hasNotificationAccess = true,
            hasActiveSession = true,
            isPlaying = chosen.isPlaying,
            sourceAppLabel = chosen.appLabel,
            sourcePackage = chosen.packageName,
            trackTitle = chosen.trackTitle,
            artistName = chosen.artistName,
            albumName = chosen.albumName,
            supportsPlay = supportsPlay,
            supportsPause = supportsPause,
            supportsNext = supportsNext,
            supportsPrevious = supportsPrev,
            musicVolume = vol,
            musicMaxVolume = maxVol,
            statusMessage = summary,
        )
    }

    fun playMusic(): MediaActionOutcome = performSessionAction(
        requireActionFlag = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE,
        actionName = "play",
        invokeAction = { it.play() },
        successFeedback = { s -> "Resuming playback on ${s.appLabel}, sir." },
        unsupportedFeedback = { s -> "${s.appLabel} does not allow remote play right now, sir." },
    )

    fun pauseMusic(): MediaActionOutcome = performSessionAction(
        requireActionFlag = PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE,
        actionName = "pause",
        invokeAction = { it.pause() },
        successFeedback = { s -> "Music paused, sir." },
        unsupportedFeedback = { s -> "${s.appLabel} does not allow pause right now, sir." },
    )

    fun nextTrack(): MediaActionOutcome = performSessionAction(
        requireActionFlag = PlaybackState.ACTION_SKIP_TO_NEXT,
        actionName = "next track",
        invokeAction = { it.skipToNext() },
        successFeedback = { "Skipped to next track, sir." },
        unsupportedFeedback = { s -> "${s.appLabel} does not support skipping forward right now, sir." },
    )

    fun previousTrack(): MediaActionOutcome = performSessionAction(
        requireActionFlag = PlaybackState.ACTION_SKIP_TO_PREVIOUS,
        actionName = "previous track",
        invokeAction = { it.skipToPrevious() },
        successFeedback = { "Going back to previous track, sir." },
        unsupportedFeedback = { s -> "${s.appLabel} does not support skipping backward right now, sir." },
    )

    fun whatIsPlaying(): MediaActionOutcome {
        val snap = inspectActiveMedia()
        if (!snap.hasNotificationAccess) {
            return MediaActionOutcome(
                succeeded = false,
                spokenFeedback = "Please enable Notification Access so I can check what's playing, sir.",
                snapshot = snap,
            )
        }
        if (!snap.hasActiveSession) {
            return MediaActionOutcome(
                succeeded = false,
                spokenFeedback = "Nothing appears to be playing right now, sir.",
                snapshot = snap,
            )
        }
        val line = when {
            !snap.trackTitle.isNullOrBlank() && !snap.artistName.isNullOrBlank() ->
                "${if (snap.isPlaying) "Currently playing" else "Paused on"} ${snap.trackTitle} by ${snap.artistName} on ${snap.sourceAppLabel}."
            !snap.trackTitle.isNullOrBlank() ->
                "${if (snap.isPlaying) "Currently playing" else "Paused on"} ${snap.trackTitle} on ${snap.sourceAppLabel}."
            snap.isPlaying ->
                "Media is playing on ${snap.sourceAppLabel}, sir."
            else ->
                "${snap.sourceAppLabel} is open and paused, sir."
        }
        return MediaActionOutcome(
            succeeded = true,
            spokenFeedback = line,
            snapshot = snap,
        )
    }

    fun volumeUp(): MediaActionOutcome {
        val (vol, max) = gateway.adjustMusicVolume(AudioManager.ADJUST_RAISE)
        val snap = inspectActiveMedia().copy(musicVolume = vol, musicMaxVolume = max)
        return MediaActionOutcome(
            succeeded = true,
            spokenFeedback = "Media volume at $vol of $max, sir.",
            snapshot = snap,
        )
    }

    fun volumeDown(): MediaActionOutcome {
        val (vol, max) = gateway.adjustMusicVolume(AudioManager.ADJUST_LOWER)
        val snap = inspectActiveMedia().copy(musicVolume = vol, musicMaxVolume = max)
        return MediaActionOutcome(
            succeeded = true,
            spokenFeedback = "Media volume lowered to $vol of $max, sir.",
            snapshot = snap,
        )
    }

    private fun performSessionAction(
        requireActionFlag: Long,
        actionName: String,
        invokeAction: (MediaSessionHandle) -> Boolean,
        successFeedback: (MediaSessionHandle) -> String,
        unsupportedFeedback: (MediaSessionHandle) -> String,
    ): MediaActionOutcome {
        val preSnap = inspectActiveMedia()
        if (!preSnap.hasNotificationAccess) {
            return MediaActionOutcome(
                succeeded = false,
                spokenFeedback = "Please enable Notification Access to control media playback, sir.",
                snapshot = preSnap,
            )
        }
        val sessions = gateway.getActiveSessions().getOrNull().orEmpty()
        val chosen = pickPrimarySession(sessions)
        if (chosen == null) {
            return MediaActionOutcome(
                succeeded = false,
                spokenFeedback = "No active media player found to $actionName, sir.",
                snapshot = preSnap,
            )
        }
        if ((chosen.supportedActionsMask and requireActionFlag) == 0L) {
            return MediaActionOutcome(
                succeeded = false,
                spokenFeedback = unsupportedFeedback(chosen),
                snapshot = preSnap,
            )
        }
        val ok = invokeAction(chosen)
        val postSnap = inspectActiveMedia()
        return MediaActionOutcome(
            succeeded = ok,
            spokenFeedback = if (ok) successFeedback(chosen) else unsupportedFeedback(chosen),
            snapshot = postSnap,
        )
    }

    private fun pickPrimarySession(sessions: List<MediaSessionHandle>): MediaSessionHandle? {
        if (sessions.isEmpty()) return null
        return sessions.firstOrNull { it.isPlaying } ?: sessions.first()
    }
}
