package com.novastats.app.service

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata as AndroidMediaMetadata
import android.media.session.PlaybackState as AndroidPlaybackState
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ExecutionException

/**
 * Read-only direct link to GagMusic's Media3 session. The platform MediaSession listener remains the
 * fallback; this controller is used only while Android reports GagMusic's session as active.
 */
internal class GagMusicSessionBridge(
    context: Context,
    private val onSnapshot: (AndroidMediaMetadata?, AndroidPlaybackState?) -> Unit,
    private val onConnected: () -> Unit,
    private val onError: (Throwable) -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainExecutor = androidx.core.content.ContextCompat.getMainExecutor(appContext)
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var released = false
    private var lastConnectFailureAtMs = 0L

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish(player)
    }

    fun connectIfNeeded() {
        if (released || controller?.isConnected == true || future?.isDone == false) return
        if (lastConnectFailureAtMs > 0L && SystemClock.elapsedRealtime() - lastConnectFailureAtMs < RETRY_AFTER_FAILURE_MS) return
        releaseCurrent()
        val token = SessionToken(
            appContext,
            ComponentName(GAGMUSIC_PACKAGE, GAGMUSIC_SERVICE)
        )
        val pending = runCatching { MediaController.Builder(appContext, token).buildAsync() }
            .getOrElse {
                lastConnectFailureAtMs = SystemClock.elapsedRealtime()
                onError(it)
                return
            }
        future = pending
        pending.addListener({
            if (released || future !== pending) {
                MediaController.releaseFuture(pending)
                return@addListener
            }
            try {
                val connected = pending.get()
                lastConnectFailureAtMs = 0L
                controller = connected
                connected.addListener(playerListener)
                onConnected()
                publish(connected)
            } catch (failure: ExecutionException) {
                future = null
                lastConnectFailureAtMs = SystemClock.elapsedRealtime()
                onError(failure.cause ?: failure)
                MediaController.releaseFuture(pending)
            } catch (failure: Exception) {
                future = null
                lastConnectFailureAtMs = SystemClock.elapsedRealtime()
                onError(failure)
                MediaController.releaseFuture(pending)
            }
        }, mainExecutor)
    }

    fun close() {
        released = true
        releaseCurrent()
    }

    private fun publish(player: Player) {
        val current = player.currentMediaItem
        if (current == null) {
            val position = runCatching { player.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
            val playback = player.playbackState.toAndroidState(
                positionMs = position,
                speed = 1f,
            )
            onSnapshot(null, playback)
            return
        }

        val sourceMetadata = player.mediaMetadata
        val duration = runCatching { player.duration }.getOrNull()?.takeIf { it > 0L }
            ?: sourceMetadata.extras?.getLong(EXTRA_DURATION_MS)?.takeIf { it > 0L }
        val position = runCatching { player.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
        val metadata = AndroidMediaMetadata.Builder().apply {
            sourceMetadata.title?.toString()?.takeIf(String::isNotBlank)?.let {
                putString(AndroidMediaMetadata.METADATA_KEY_TITLE, it)
            }
            sourceMetadata.artist?.toString()?.takeIf(String::isNotBlank)?.let {
                putString(AndroidMediaMetadata.METADATA_KEY_ARTIST, it)
            }
            sourceMetadata.albumTitle?.toString()?.takeIf(String::isNotBlank)?.let {
                putString(AndroidMediaMetadata.METADATA_KEY_ALBUM, it)
            }
            sourceMetadata.artist?.toString()?.takeIf(String::isNotBlank)?.let {
                putString(AndroidMediaMetadata.METADATA_KEY_ALBUM_ARTIST, it)
            }
            duration?.let { putLong(AndroidMediaMetadata.METADATA_KEY_DURATION, it) }
        }.build()
        val playback = player.playbackState.toAndroidState(
            positionMs = position,
            speed = 1f,
            playing = player.isPlaying,
        )
        onSnapshot(metadata, playback)
    }

    private fun Int.toAndroidState(positionMs: Long, speed: Float, playing: Boolean = false): AndroidPlaybackState {
        val state = when (this) {
            Player.STATE_BUFFERING -> AndroidPlaybackState.STATE_BUFFERING
            Player.STATE_ENDED -> AndroidPlaybackState.STATE_STOPPED
            Player.STATE_IDLE -> AndroidPlaybackState.STATE_NONE
            else -> if (playing) AndroidPlaybackState.STATE_PLAYING else AndroidPlaybackState.STATE_PAUSED
        }
        return AndroidPlaybackState.Builder()
            .setState(state, positionMs, speed.coerceAtLeast(0f), SystemClock.elapsedRealtime())
            .build()
    }

    private fun releaseCurrent() {
        controller?.removeListener(playerListener)
        controller = null
        val pending = future
        future = null
        if (pending != null) MediaController.releaseFuture(pending)
    }

    private companion object {
        const val GAGMUSIC_PACKAGE = "com.gagmusic.app"
        const val GAGMUSIC_SERVICE = "com.gagmusic.app.playback.PlaybackService"
        const val EXTRA_DURATION_MS = "duration_ms"
        const val RETRY_AFTER_FAILURE_MS = 60_000L
    }
}
