package org.vaulture.project.core.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import javafx.util.Duration
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Desktop audio player backed by JavaFX media. It streams the file instead of downloading it
 * first, and supports real pause, resume and seeking (MP3, AAC/M4A, WAV and HLS).
 */
class JvmAudioPlayer : KmpAudioPlayer {
    override val isPlaying = MutableStateFlow(false)
    override val currentPosition = MutableStateFlow(0L)
    override val duration = MutableStateFlow(0L)

    @Volatile
    private var player: MediaPlayer? = null

    override fun play(url: String, title: String, artist: String) {
        if (url.isBlank()) return
        JavaFxRuntime.runLater {
            releasePlayer()
            currentPosition.value = 0L
            duration.value = 0L
            try {
                val mediaPlayer = MediaPlayer(Media(url))
                bind(mediaPlayer)
                player = mediaPlayer
                mediaPlayer.play()
            } catch (e: Exception) {
                isPlaying.value = false
                System.err.println("JvmAudioPlayer: cannot play '$title': ${e.message}")
            }
        }
    }

    private fun bind(mediaPlayer: MediaPlayer) {
        mediaPlayer.setOnReady {
            duration.value = mediaPlayer.totalDuration.toMillis().toLong().coerceAtLeast(0L)
        }
        mediaPlayer.currentTimeProperty().addListener { _, _, now ->
            currentPosition.value = now.toMillis().toLong()
        }
        mediaPlayer.setOnPlaying { isPlaying.value = true }
        mediaPlayer.setOnPaused { isPlaying.value = false }
        mediaPlayer.setOnStopped { isPlaying.value = false }
        mediaPlayer.setOnEndOfMedia {
            isPlaying.value = false
            mediaPlayer.stop()
        }
        mediaPlayer.setOnError {
            isPlaying.value = false
            System.err.println("JvmAudioPlayer: playback error: ${mediaPlayer.error?.message}")
        }
    }

    override fun pause() {
        JavaFxRuntime.runLater { player?.pause() }
    }

    override fun resume() {
        JavaFxRuntime.runLater { player?.play() }
    }

    override fun stop() {
        JavaFxRuntime.runLater {
            player?.stop()
            currentPosition.value = 0L
        }
    }

    override fun seekTo(positionMs: Long) {
        JavaFxRuntime.runLater { player?.seek(Duration.millis(positionMs.toDouble())) }
    }

    private fun releasePlayer() {
        player?.let {
            it.stop()
            it.dispose()
        }
        player = null
        isPlaying.value = false
    }

    fun release() {
        JavaFxRuntime.runLater { releasePlayer() }
    }
}

actual fun createAudioPlayer(): KmpAudioPlayer = JvmAudioPlayer()

@Composable
actual fun rememberKmpAudioPlayer(): KmpAudioPlayer {
    val player = remember { JvmAudioPlayer() }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    return player
}
