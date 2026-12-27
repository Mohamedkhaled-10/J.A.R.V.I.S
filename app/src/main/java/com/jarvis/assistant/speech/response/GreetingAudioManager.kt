package com.jarvis.assistant.speech.response

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import com.jarvis.assistant.core.common.AppConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Validated metadata parsed from a real RIFF/WAVE PCM header.
 */
data class ParsedWavInfo(
    val audioFormat: Int,
    val channels: Int,
    val sampleRateHz: Int,
    val bitsPerSample: Int,
    val dataSizeBytes: Long,
    val durationMs: Long,
) {
    val formatSummary: String
        get() = "WAV PCM $bitsPerSample-bit • ${sampleRateHz}Hz • ${if (channels == 1) "Mono" else "${channels}ch"}"
}

/**
 * Minimal pure-Kotlin WAV validator rejecting corrupt, truncated, empty, or non-PCM containers
 * without altering a single byte of the owner's supplied clip.
 */
object WavHeaderValidator {
    private val SUPPORTED_SAMPLE_RATES = setOf(8000, 11025, 16000, 22050, 24000, 32000, 44100, 48000)

    fun parse(bytes: ByteArray): Result<ParsedWavInfo> {
        if (bytes.size < 44) {
            return Result.failure(IllegalArgumentException("WAV file is too small (${bytes.size} bytes)."))
        }
        val riff = String(bytes, 0, 4, Charsets.US_ASCII)
        val wave = String(bytes, 8, 4, Charsets.US_ASCII)
        if (riff != "RIFF" || wave != "WAVE") {
            return Result.failure(IllegalArgumentException("File is not a valid RIFF/WAVE container."))
        }

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var byteRate = -1
        var bitsPerSample = -1
        var dataSize = -1L

        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = buffer.getInt(offset + 4).toLong() and 0xFFFFFFFFL
            val payloadStart = offset + 8
            if (payloadStart + chunkSize > bytes.size) {
                return Result.failure(IllegalArgumentException("Truncated WAV chunk '$chunkId'."))
            }
            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16) {
                        return Result.failure(IllegalArgumentException("Invalid WAV 'fmt ' chunk size."))
                    }
                    audioFormat = buffer.getShort(payloadStart).toInt() and 0xFFFF
                    channels = buffer.getShort(payloadStart + 2).toInt() and 0xFFFF
                    sampleRate = buffer.getInt(payloadStart + 4)
                    byteRate = buffer.getInt(payloadStart + 8)
                    bitsPerSample = buffer.getShort(payloadStart + 14).toInt() and 0xFFFF
                }
                "data" -> {
                    dataSize = chunkSize
                }
            }
            val padded = chunkSize + (chunkSize % 2L)
            offset = (payloadStart + padded).toInt()
        }

        if (audioFormat != 1) {
            return Result.failure(IllegalArgumentException("Unsupported WAV encoding ($audioFormat); PCM (1) is required."))
        }
        if (channels !in 1..2) {
            return Result.failure(IllegalArgumentException("Unsupported channel count ($channels); mono or stereo required."))
        }
        if (sampleRate !in SUPPORTED_SAMPLE_RATES) {
            return Result.failure(IllegalArgumentException("Unsupported WAV sample rate (${sampleRate}Hz)."))
        }
        if (bitsPerSample !in setOf(8, 16, 24, 32)) {
            return Result.failure(IllegalArgumentException("Unsupported WAV bit depth ($bitsPerSample-bit)."))
        }
        if (dataSize <= 0L || byteRate <= 0) {
            return Result.failure(IllegalArgumentException("WAV file contains no playable PCM audio frames."))
        }

        val durationMs = ((dataSize * 1000L) / byteRate.toLong()).coerceAtLeast(1L)
        return Result.success(
            ParsedWavInfo(
                audioFormat = audioFormat,
                channels = channels,
                sampleRateHz = sampleRate,
                bitsPerSample = bitsPerSample,
                dataSizeBytes = dataSize,
                durationMs = durationMs,
            ),
        )
    }
}

/**
 * Result of a real greeting clip playback attempt.
 */
sealed interface GreetingPlaybackResult {
    data class Completed(val durationMs: Long) : GreetingPlaybackResult
    data object Cancelled : GreetingPlaybackResult
    data object AlreadyPlaying : GreetingPlaybackResult
    data class Failed(val status: GreetingAssetStatus, val message: String) : GreetingPlaybackResult
}

/**
 * Abstraction over asset reading and MediaPlayer so GreetingAudioManager can be tested thoroughly
 * on JVM/Robolectric without fabricating placeholder WAV assets inside app/src/main/assets.
 */
interface GreetingAssetSource {
    fun readAssetBytes(): ByteArray?
    fun writePrivateCacheCopy(bytes: ByteArray): File
}

class AndroidGreetingAssetSource(
    context: Context,
    private val assetPath: String = AppConstants.GREETING_ASSET_PATH,
) : GreetingAssetSource {
    private val appContext = context.applicationContext

    override fun readAssetBytes(): ByteArray? = try {
        appContext.assets.open(assetPath).use { it.readBytes() }
    } catch (_: IOException) {
        null
    }

    override fun writePrivateCacheCopy(bytes: ByteArray): File {
        val outFile = File(appContext.cacheDir, CACHE_FILE_NAME)
        outFile.outputStream().use { it.write(bytes) }
        return outFile
    }

    companion object {
        private const val CACHE_FILE_NAME = "jarvis_welcome_sir_cache.wav"
    }
}

interface GreetingMediaPlayerHandle {
    val durationMs: Long
    fun prepare(
        file: File,
        audioAttributes: AudioAttributes,
        volume: Float,
    )
    fun start(
        onCompleted: () -> Unit,
        onError: (String) -> Unit,
    )
    fun stop()
    fun release()
}

class AndroidGreetingMediaPlayerHandle : GreetingMediaPlayerHandle {
    private var player: MediaPlayer? = null

    override val durationMs: Long
        get() = try {
            player?.duration?.toLong()?.coerceAtLeast(0L) ?: 0L
        } catch (_: Throwable) {
            0L
        }

    override fun prepare(
        file: File,
        audioAttributes: AudioAttributes,
        volume: Float,
    ) {
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(audioAttributes)
            mp.setDataSource(file.absolutePath)
            mp.isLooping = false
            val clampedVol = volume.coerceIn(0f, 1f)
            mp.setVolume(clampedVol, clampedVol)
            mp.prepare()
            player = mp
        } catch (t: Throwable) {
            try {
                mp.release()
            } catch (_: Throwable) {
                // Safe cleanup
            }
            throw t
        }
    }

    override fun start(
        onCompleted: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val mp = player ?: run {
            onError("MediaPlayer was not prepared.")
            return
        }
        mp.setOnCompletionListener { onCompleted() }
        mp.setOnErrorListener { _, what, extra ->
            onError("MediaPlayer error (what=$what, extra=$extra).")
            true
        }
        mp.start()
    }

    override fun stop() {
        try {
            val mp = player
            if (mp != null && mp.isPlaying) {
                mp.stop()
            }
        } catch (_: Throwable) {
            // Safe stop
        }
    }

    override fun release() {
        val mp = player
        player = null
        try {
            mp?.release()
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }
}

/**
 * Manages the owner-provided `assets/audio/welcome_sir.wav` clip:
 * - Zero modification or re-encoding of audio bytes.
 * - Never substitutes a TTS-generated greeting if missing or corrupt.
 * - Prevents duplicate concurrent playback.
 * - Copies byte-for-byte into app-private cache (zero storage permission).
 * - Guarantees MediaPlayer release on completion, cancellation, or error.
 */
class GreetingAudioManager(
    private val assetSource: GreetingAssetSource,
    private val playerFactory: () -> GreetingMediaPlayerHandle = { AndroidGreetingMediaPlayerHandle() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onEvent: (VoiceResponseEvent) -> Unit = {},
) {
    private val playing = AtomicBoolean(false)

    @Volatile
    private var activePlayer: GreetingMediaPlayerHandle? = null

    @Volatile
    private var activeCompletion: CompletableDeferred<GreetingPlaybackResult>? = null

    @Volatile
    private var activeSettled: AtomicBoolean? = null

    @Volatile
    private var lastInfo: GreetingAssetInfo = GreetingAssetInfo()

    fun isPlaying(): Boolean = playing.get()

    fun inspectAsset(): GreetingAssetInfo {
        val bytes = try {
            assetSource.readAssetBytes()
        } catch (t: Throwable) {
            return GreetingAssetInfo(
                status = GreetingAssetStatus.WELCOME_PLAYBACK_ERROR,
                errorDetail = "Unable to read greeting asset: ${t.message ?: t.javaClass.simpleName}",
            ).also { lastInfo = it }
        }
        if (bytes == null) {
            return GreetingAssetInfo(
                status = GreetingAssetStatus.WELCOME_CLIP_MISSING,
                errorDetail = "Place the original WAV clip at ${AppConstants.GREETING_PROJECT_PATH}.",
            ).also { lastInfo = it }
        }
        val parsed = WavHeaderValidator.parse(bytes)
        return parsed.fold(
            onSuccess = { info ->
                GreetingAssetInfo(
                    status = GreetingAssetStatus.READY,
                    fileName = AppConstants.GREETING_ASSET_FILE_NAME,
                    assetPath = AppConstants.GREETING_PROJECT_PATH,
                    formatLabel = info.formatSummary,
                    sampleRateHz = info.sampleRateHz,
                    channels = info.channels,
                    bitsPerSample = info.bitsPerSample,
                    sizeBytes = bytes.size.toLong(),
                    durationMs = info.durationMs,
                )
            },
            onFailure = { error ->
                GreetingAssetInfo(
                    status = GreetingAssetStatus.INVALID_FORMAT,
                    fileName = AppConstants.GREETING_ASSET_FILE_NAME,
                    assetPath = AppConstants.GREETING_PROJECT_PATH,
                    sizeBytes = bytes.size.toLong(),
                    errorDetail = error.message ?: "Corrupt or unsupported WAV format.",
                )
            },
        ).also { lastInfo = it }
    }

    fun cachedInfo(): GreetingAssetInfo = lastInfo

    suspend fun playGreeting(
        volume: Float = VoiceConfiguration.DEFAULT_MASTER_VOLUME,
        audioAttributes: AudioAttributes = defaultAudioAttributes(),
    ): GreetingPlaybackResult = withContext(ioDispatcher) {
        if (!playing.compareAndSet(false, true)) {
            return@withContext GreetingPlaybackResult.AlreadyPlaying
        }

        val bytes = try {
            assetSource.readAssetBytes()
        } catch (t: Throwable) {
            playing.set(false)
            val msg = "Failed to read ${AppConstants.GREETING_ASSET_FILE_NAME}: ${t.message ?: t.javaClass.simpleName}"
            lastInfo = lastInfo.copy(status = GreetingAssetStatus.WELCOME_PLAYBACK_ERROR, errorDetail = msg)
            onEvent(VoiceResponseEvent.GreetingFailed(GreetingAssetStatus.WELCOME_PLAYBACK_ERROR, msg))
            return@withContext GreetingPlaybackResult.Failed(GreetingAssetStatus.WELCOME_PLAYBACK_ERROR, msg)
        }

        if (bytes == null) {
            playing.set(false)
            val msg = "Greeting asset missing at ${AppConstants.GREETING_PROJECT_PATH}."
            lastInfo = GreetingAssetInfo(status = GreetingAssetStatus.WELCOME_CLIP_MISSING, errorDetail = msg)
            onEvent(VoiceResponseEvent.GreetingFailed(GreetingAssetStatus.WELCOME_CLIP_MISSING, msg))
            return@withContext GreetingPlaybackResult.Failed(GreetingAssetStatus.WELCOME_CLIP_MISSING, msg)
        }

        val wavResult = WavHeaderValidator.parse(bytes)
        if (wavResult.isFailure) {
            playing.set(false)
            val msg = wavResult.exceptionOrNull()?.message ?: "Corrupt or unsupported WAV file."
            lastInfo = GreetingAssetInfo(
                status = GreetingAssetStatus.INVALID_FORMAT,
                sizeBytes = bytes.size.toLong(),
                errorDetail = msg,
            )
            onEvent(VoiceResponseEvent.GreetingFailed(GreetingAssetStatus.INVALID_FORMAT, msg))
            return@withContext GreetingPlaybackResult.Failed(GreetingAssetStatus.INVALID_FORMAT, msg)
        }
        val wavInfo = wavResult.getOrThrow()

        val deferred = CompletableDeferred<GreetingPlaybackResult>()
        val settled = AtomicBoolean(false)
        activeCompletion = deferred
        activeSettled = settled
        val handle = playerFactory()
        activePlayer = handle

        try {
            val cacheFile = assetSource.writePrivateCacheCopy(bytes)
            handle.prepare(cacheFile, audioAttributes, volume.coerceIn(0f, 1f))
            val actualDuration = if (handle.durationMs > 0L) handle.durationMs else wavInfo.durationMs
            lastInfo = GreetingAssetInfo(
                status = GreetingAssetStatus.READY,
                fileName = AppConstants.GREETING_ASSET_FILE_NAME,
                assetPath = AppConstants.GREETING_PROJECT_PATH,
                formatLabel = wavInfo.formatSummary,
                sampleRateHz = wavInfo.sampleRateHz,
                channels = wavInfo.channels,
                bitsPerSample = wavInfo.bitsPerSample,
                sizeBytes = bytes.size.toLong(),
                durationMs = actualDuration,
            )
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("Greeting playback cancelled before start.")
            }
            onEvent(VoiceResponseEvent.GreetingStarted(AppConstants.GREETING_ASSET_FILE_NAME))
            handle.start(
                onCompleted = {
                    if (settled.compareAndSet(false, true)) {
                        onEvent(VoiceResponseEvent.GreetingCompleted(actualDuration))
                    }
                    deferred.complete(GreetingPlaybackResult.Completed(actualDuration))
                },
                onError = { err ->
                    lastInfo = lastInfo.copy(status = GreetingAssetStatus.WELCOME_PLAYBACK_ERROR, errorDetail = err)
                    if (settled.compareAndSet(false, true)) {
                        onEvent(VoiceResponseEvent.GreetingFailed(GreetingAssetStatus.WELCOME_PLAYBACK_ERROR, err))
                    }
                    deferred.complete(GreetingPlaybackResult.Failed(GreetingAssetStatus.WELCOME_PLAYBACK_ERROR, err))
                },
            )
            deferred.await()
        } catch (_: CancellationException) {
            if (settled.compareAndSet(false, true)) {
                onEvent(VoiceResponseEvent.GreetingCancelled)
            }
            GreetingPlaybackResult.Cancelled
        } catch (t: Throwable) {
            val msg = "Greeting playback error: ${t.message ?: t.javaClass.simpleName}"
            lastInfo = lastInfo.copy(status = GreetingAssetStatus.WELCOME_PLAYBACK_ERROR, errorDetail = msg)
            if (settled.compareAndSet(false, true)) {
                onEvent(VoiceResponseEvent.GreetingFailed(GreetingAssetStatus.WELCOME_PLAYBACK_ERROR, msg))
            }
            GreetingPlaybackResult.Failed(GreetingAssetStatus.WELCOME_PLAYBACK_ERROR, msg)
        } finally {
            stopAndReleaseInternal(handle)
            if (activeCompletion === deferred) {
                activeCompletion = null
                playing.set(false)
            }
            if (activeSettled === settled) {
                activeSettled = null
            }
        }
    }

    fun cancelPlayback() {
        val handle = activePlayer
        val deferred = activeCompletion
        val settled = activeSettled
        if (handle != null) {
            try {
                handle.stop()
            } catch (_: Throwable) {
                // Safe stop
            }
        }
        if (deferred != null && !deferred.isCompleted) {
            if (settled == null || settled.compareAndSet(false, true)) {
                onEvent(VoiceResponseEvent.GreetingCancelled)
            }
            deferred.complete(GreetingPlaybackResult.Cancelled)
        }
        release()
    }

    fun release() {
        val handle = activePlayer
        activePlayer = null
        activeCompletion = null
        activeSettled = null
        if (handle != null) {
            stopAndReleaseInternal(handle)
        }
        playing.set(false)
    }

    private fun stopAndReleaseInternal(handle: GreetingMediaPlayerHandle) {
        try {
            handle.stop()
        } catch (_: Throwable) {
            // Safe cleanup
        }
        try {
            handle.release()
        } catch (_: Throwable) {
            // Safe cleanup
        }
        if (activePlayer === handle) {
            activePlayer = null
        }
    }

    companion object {
        fun defaultAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
