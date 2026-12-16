package org.vaulture.project.core.util

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.rememberWindowState
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import org.vaulture.project.core.theme.PoppinsTypography
import java.awt.Desktop
import java.net.URI

private const val CONTROLS_HIDE_DELAY_MS = 3_000L
private const val SKIP_MS = 10_000L
private val YouTubeRed = Color(0xFFFF0033)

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
actual fun PlatformYouTubePlayer(
    url: String,
    modifier: Modifier,
    autoPlay: Boolean
) {
    val cleanUrl = url.trim()
    if (cleanUrl.isBlank()) {
        Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black))
        return
    }
    val youtubeId = remember(cleanUrl) { extractYouTubeId(cleanUrl) }
    val engine = remember(cleanUrl) {
        DesktopVideoEngine {
            if (youtubeId != null) YouTubeStreamResolver.resolve(youtubeId) else VideoSource(cleanUrl)
        }
    }
    DisposableEffect(engine) {
        engine.start(autoPlay)
        onDispose {
            PlaybackCoordinator.onReleased(engine)
            engine.release()
        }
    }
    val enginePlaying by engine.isPlaying.collectAsState()
    LaunchedEffect(enginePlaying) {
        if (enginePlaying) PlaybackCoordinator.onStarted(engine) { engine.pause() }
    }

    var isFullscreen by remember { mutableStateOf(false) }
    val thumbnail = youtubeId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }

    if (isFullscreen) {
        Box(
            modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            Text("Playing in full screen", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
        }
        FullscreenPlayerWindow(engine, thumbnail, youtubeId) { isFullscreen = false }
    } else {
        PlayerSurface(
            engine = engine,
            thumbnailUrl = thumbnail,
            youtubeId = youtubeId,
            isFullscreen = false,
            onToggleFullscreen = { isFullscreen = true },
            modifier = modifier.clip(RoundedCornerShape(12.dp))
        )
    }
}

@Composable
private fun FullscreenPlayerWindow(
    engine: DesktopVideoEngine,
    thumbnailUrl: String?,
    youtubeId: String?,
    onExit: () -> Unit
) {
    val state = rememberWindowState(placement = WindowPlacement.Fullscreen)
    Window(
        onCloseRequest = onExit,
        state = state,
        title = "AgriPulse video",
        undecorated = true,
        onKeyEvent = { event ->
            if (event.type != KeyEventType.KeyDown) return@Window false
            when (event.key) {
                Key.Escape -> { onExit(); true }
                Key.Spacebar -> { engine.togglePlay(); true }
                Key.DirectionRight -> { engine.seekBy(SKIP_MS); true }
                Key.DirectionLeft -> { engine.seekBy(-SKIP_MS); true }
                Key.M -> { engine.toggleMute(); true }
                else -> false
            }
        }
    ) {
        PlayerSurface(
            engine = engine,
            thumbnailUrl = thumbnailUrl,
            youtubeId = youtubeId,
            isFullscreen = true,
            onToggleFullscreen = onExit,
            modifier = Modifier.fillMaxSize()
        )
    }
}

/** The picture plus YouTube style controls; used inline and in the full screen window. */
@Composable
private fun PlayerSurface(
    engine: DesktopVideoEngine,
    thumbnailUrl: String?,
    youtubeId: String?,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier
) {
    val frame by engine.frame.collectAsState()
    val position by engine.positionMs.collectAsState()
    val duration by engine.durationMs.collectAsState()
    val isPlaying by engine.isPlaying.collectAsState()
    val isBuffering by engine.isBuffering.collectAsState()
    val isMuted by engine.isMuted.collectAsState()
    val error by engine.error.collectAsState()

    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableStateOf(0) }
    LaunchedEffect(interactionTick, isPlaying) {
        if (isPlaying) {
            delay(CONTROLS_HIDE_DELAY_MS)
            controlsVisible = false
        }
    }
    val poke: () -> Unit = {
        controlsVisible = true
        interactionTick++
    }

    Box(
        modifier = modifier
            .background(Color.Black)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                if (controlsVisible) controlsVisible = false else poke()
            },
        contentAlignment = Alignment.Center
    ) {
        val current = frame
        if (current != null) {
            Image(current, "Video", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else if (thumbnailUrl != null) {
            AsyncImage(thumbnailUrl, "Video thumbnail", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }

        when {
            error != null -> PlaybackError(youtubeId)
            isBuffering && isPlaying -> CircularProgressIndicator(color = YouTubeRed, modifier = Modifier.size(48.dp))
        }

        AnimatedVisibility(
            visible = controlsVisible && error == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            PlayerControls(
                isPlaying = isPlaying,
                isMuted = isMuted,
                isFullscreen = isFullscreen,
                positionMs = position,
                durationMs = duration,
                onTogglePlay = { engine.togglePlay(); poke() },
                onSkip = { delta -> engine.seekBy(delta); poke() },
                onSeek = { ms -> engine.seekTo(ms); poke() },
                onToggleMute = { engine.toggleMute(); poke() },
                onToggleFullscreen = onToggleFullscreen
            )
        }
    }
}

@Composable
private fun PlaybackError(youtubeId: String?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("This video could not be played", color = Color.White, style = PoppinsTypography().bodyMedium)
        if (youtubeId != null) {
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { openInBrowser("https://www.youtube.com/watch?v=$youtubeId") },
                colors = ButtonDefaults.buttonColors(containerColor = YouTubeRed)
            ) { Text("Open on YouTube") }
        }
    }
}

@Composable
private fun PlayerControls(
    isPlaying: Boolean,
    isMuted: Boolean,
    isFullscreen: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onSkip: (Long) -> Unit,
    onSeek: (Long) -> Unit,
    onToggleMute: () -> Unit,
    onToggleFullscreen: () -> Unit
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.45f),
                    0.35f to Color.Transparent,
                    0.65f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.7f)
                )
            )
    ) {
        Row(
            modifier = Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RoundIconButton(Icons.Default.Replay10, "Back 10 seconds", 48.dp) { onSkip(-SKIP_MS) }
            RoundIconButton(
                if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                if (isPlaying) "Pause" else "Play",
                64.dp,
                onTogglePlay
            )
            RoundIconButton(Icons.Default.Forward10, "Forward 10 seconds", 48.dp) { onSkip(SKIP_MS) }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${formatTime(positionMs)} / ${formatTime(durationMs)}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onToggleMute, modifier = Modifier.size(48.dp)) {
                    Icon(
                        if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = if (isMuted) "Unmute" else "Mute",
                        tint = Color.White
                    )
                }
                IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(48.dp)) {
                    Icon(
                        if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                        contentDescription = if (isFullscreen) "Exit full screen" else "Full screen",
                        tint = Color.White
                    )
                }
            }
            SeekBar(positionMs, durationMs, onSeek)
        }
    }
}

@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Long) -> Unit) {
    val duration = durationMs.coerceAtLeast(1L)
    var pendingFraction by remember { mutableStateOf<Float?>(null) }
    ScrubBar(
        fraction = positionMs.toFloat() / duration,
        durationSeconds = durationMs / 1000.0,
        onScrubStart = {},
        onScrub = { pendingFraction = it },
        onScrubEnd = {
            pendingFraction?.let { onSeek((it * duration).toLong()) }
            pendingFraction = null
        },
        accent = YouTubeRed
    )
}

@Composable
private fun RoundIconButton(icon: ImageVector, description: String, size: Dp, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = description, tint = Color.White, modifier = Modifier.size(size * 0.6f))
    }
}

private fun formatTime(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = (total % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$seconds" else "$minutes:$seconds"
}

private fun openInBrowser(url: String) {
    try {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(url))
        }
    } catch (e: Exception) {
        System.err.println("Failed to open browser: ${e.message}")
    }
}

actual fun prefetchVideo(url: String) {
    extractYouTubeId(url.trim())?.let(YouTubeStreamResolver::prefetch)
}

internal actual val platformPlaysDirectVideo: Boolean = false
