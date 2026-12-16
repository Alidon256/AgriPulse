package org.vaulture.project.core.util

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import javafx.embed.swing.JFXPanel
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.Scene
import javafx.scene.control.Button
import javafx.scene.control.Label
import javafx.scene.control.Slider
import javafx.scene.layout.BorderPane
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.StackPane
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import javafx.scene.media.MediaView
import javafx.util.Duration
import org.vaulture.project.core.theme.PoppinsTypography
import java.awt.Desktop
import java.net.URI

private fun extractYouTubeId(url: String): String? {
    if (url.isBlank()) return null
    val trimmed = url.trim()
    val pattern = Regex(
        "(?:youtube\\.com/(?:[^/]+/.+/|(?:v|e(?:mbed)?)/|.*[?&]v=)|youtu\\.be/)([^\"&?/\\s]{11})",
        RegexOption.IGNORE_CASE
    )
    val match = pattern.find(trimmed)
    if (match != null) return match.groupValues[1]
    if (trimmed.length == 11 && trimmed.matches(Regex("^[a-zA-Z0-9_-]{11}$"))) {
        return trimmed
    }
    return null
}

@Composable
actual fun NativeVideoPlayer(
    url: String,
    modifier: Modifier,
    autoPlay: Boolean
) {
    val cleanUrl = url.trim()
    val youtubeId = remember(cleanUrl) { extractYouTubeId(cleanUrl) }
    when {
        cleanUrl.isBlank() -> Box(modifier.background(Color(0xFF0B1320)).clip(RoundedCornerShape(12.dp)))
        youtubeId != null -> YouTubeLaunchCard("https://www.youtube.com/watch?v=$youtubeId", modifier)
        else -> JavaFxVideoPlayer(cleanUrl, modifier, autoPlay)
    }
}

/** Plays direct video files (MP4/H.264, HLS) inside the window with JavaFX media. */
@Composable
private fun JavaFxVideoPlayer(url: String, modifier: Modifier, autoPlay: Boolean) {
    val controller = remember(url) { DesktopVideoController(url, autoPlay) }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    SwingPanel(
        modifier = modifier.clip(RoundedCornerShape(12.dp)),
        factory = {
            JavaFxRuntime.ensureStarted()
            JFXPanel().also { panel -> JavaFxRuntime.runLater { controller.attach(panel) } }
        }
    )
}

private class DesktopVideoController(private val url: String, private val autoPlay: Boolean) {
    private var player: MediaPlayer? = null
    private var released = false

    fun attach(panel: JFXPanel) {
        if (released) return
        val mediaPlayer = try {
            MediaPlayer(Media(url))
        } catch (e: Exception) {
            panel.scene = Scene(StackPane(Label("This video format cannot be played on desktop")))
            System.err.println("NativeVideoPlayer: cannot open video: ${e.message}")
            return
        }
        player = mediaPlayer

        val view = MediaView(mediaPlayer).apply { isPreserveRatio = true }
        val videoArea = StackPane(view).apply { style = "-fx-background-color: #0B1320;" }
        view.fitWidthProperty().bind(videoArea.widthProperty())
        view.fitHeightProperty().bind(videoArea.heightProperty())

        val playButton = Button("Play").apply { minWidth = 64.0 }
        val seekBar = Slider(0.0, 1.0, 0.0)
        val timeLabel = Label("0:00").apply { style = "-fx-text-fill: white;" }
        HBox.setHgrow(seekBar, Priority.ALWAYS)

        playButton.setOnAction {
            if (mediaPlayer.status == MediaPlayer.Status.PLAYING) mediaPlayer.pause() else mediaPlayer.play()
        }
        videoArea.setOnMouseClicked { playButton.fire() }
        mediaPlayer.setOnPlaying { playButton.text = "Pause" }
        mediaPlayer.setOnPaused { playButton.text = "Play" }
        mediaPlayer.setOnEndOfMedia {
            mediaPlayer.pause()
            mediaPlayer.seek(Duration.ZERO)
        }
        mediaPlayer.setOnReady { seekBar.max = mediaPlayer.totalDuration.toSeconds().coerceAtLeast(1.0) }
        mediaPlayer.currentTimeProperty().addListener { _, _, now ->
            if (!seekBar.isValueChanging) seekBar.value = now.toSeconds()
            timeLabel.text = formatSeconds(now.toSeconds())
        }
        seekBar.valueChangingProperty().addListener { _, _, changing ->
            if (!changing) mediaPlayer.seek(Duration.seconds(seekBar.value))
        }
        seekBar.setOnMouseReleased { mediaPlayer.seek(Duration.seconds(seekBar.value)) }
        mediaPlayer.setOnError {
            System.err.println("NativeVideoPlayer: playback error: ${mediaPlayer.error?.message}")
        }

        val controls = HBox(10.0, playButton, seekBar, timeLabel).apply {
            alignment = Pos.CENTER_LEFT
            padding = Insets(6.0, 10.0, 6.0, 10.0)
            style = "-fx-background-color: rgba(0,0,0,0.75);"
        }
        val root = BorderPane(videoArea).apply {
            bottom = controls
            style = "-fx-background-color: #0B1320;"
        }
        panel.scene = Scene(root)
        if (autoPlay) mediaPlayer.play()
    }

    fun release() {
        released = true
        JavaFxRuntime.runLater {
            player?.let {
                it.stop()
                it.dispose()
            }
            player = null
        }
    }

    private fun formatSeconds(seconds: Double): String {
        val total = seconds.toInt().coerceAtLeast(0)
        return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
    }
}

/** YouTube cannot be decoded by JavaFX, so YouTube links open in the system browser. */
@Composable
private fun YouTubeLaunchCard(watchUrl: String, modifier: Modifier) {
    val openVideo: () -> Unit = {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(watchUrl))
            }
        } catch (e: Exception) {
            System.err.println("Failed to open YouTube video: ${e.message}")
        }
    }

    Box(
        modifier = modifier
            .background(Color(0xFF0B1320))
            .clip(RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(16.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(64.dp)
                    .clickable(onClick = openVideo)
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Play YouTube video",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.fillMaxSize().padding(14.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Watch on YouTube",
                style = PoppinsTypography().titleSmall,
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Opens in your browser",
                style = PoppinsTypography().bodySmall,
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 11.sp
            )
        }
    }
}
