package org.vaulture.project.core.util

import android.content.Context
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private const val TAG = "AndroidAudioPlayer"
private const val PROGRESS_INTERVAL_MS = 500L

/** Must be created and used on the main thread, as ExoPlayer requires. */
class AndroidAudioPlayer(context: Context) : KmpAudioPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var progressJob: Job? = null

    private val exoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            /* handleAudioFocus = */ true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    override val isPlaying = MutableStateFlow(false)
    override val currentPosition = MutableStateFlow(0L)
    override val duration = MutableStateFlow(0L)

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying.value = playing
                if (playing) startProgressUpdates() else stopProgressUpdates()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    duration.value = exoPlayer.duration.coerceAtLeast(0L)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "Audio playback failed: ${error.errorCodeName}", error)
            }
        })
    }

    override fun play(url: String, title: String, artist: String) {
        currentPosition.value = 0L
        duration.value = 0L
        exoPlayer.setMediaItem(MediaItem.fromUri(url))
        exoPlayer.prepare()
        exoPlayer.play()
    }

    override fun pause() = exoPlayer.pause()

    override fun resume() {
        when (exoPlayer.playbackState) {
            // After an error or stop() the player is idle and must load the track again.
            Player.STATE_IDLE -> exoPlayer.prepare()
            Player.STATE_ENDED -> exoPlayer.seekTo(0L)
        }
        exoPlayer.play()
    }

    override fun stop() = exoPlayer.stop()

    override fun seekTo(positionMs: Long) {
        exoPlayer.seekTo(positionMs)
        currentPosition.value = positionMs
    }

    fun release() {
        scope.cancel()
        exoPlayer.release()
    }

    private fun startProgressUpdates() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (true) {
                currentPosition.value = exoPlayer.currentPosition
                delay(PROGRESS_INTERVAL_MS)
            }
        }
    }

    private fun stopProgressUpdates() {
        progressJob?.cancel()
        currentPosition.value = exoPlayer.currentPosition
    }
}
