package org.vaulture.project.core.util

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kdroidfilter.composemediaplayer.InitialPlayerState
import io.github.kdroidfilter.composemediaplayer.VideoPlayerState
import io.github.kdroidfilter.composemediaplayer.VideoPlayerSurface
import io.github.kdroidfilter.composemediaplayer.rememberVideoPlayerState
import kotlinx.coroutines.delay

private const val SLIDER_MAX = 1000f
private const val CONTROLS_HIDE_DELAY_MS = 3_000L
private const val SKIP_SECONDS = 10.0
private val PlayerRed = Color(0xFFFF0033)

/**
 * Plays a YouTube link through the platform's YouTube player (embed on Android and the web,
 * the FFmpeg stream player on desktop). On the web it also plays direct video files.
 */
@Composable
expect fun PlatformYouTubePlayer(url: String, modifier: Modifier, autoPlay: Boolean)

/**
 * True where direct video files must also go to [PlatformYouTubePlayer]. On the web the shared
 * player fetches video with CORS, which most hosts (Firebase Storage included) do not allow, so
 * the browser's own video element plays them instead.
 */
internal expect val platformPlaysDirectVideo: Boolean

/**
 * Warms up a video so it starts quickly when opened. Only desktop needs it: there a YouTube
 * link must first be resolved to its streams, which takes a few seconds.
 */
expect fun prefetchVideo(url: String)

internal fun isYouTubeUrl(url: String): Boolean =
    Regex("(youtube\\.com|youtu\\.be)/", RegexOption.IGNORE_CASE).containsMatchIn(url)

/**
 * The app's video player. Direct video files play through Compose Media Player with
 * AgriPulse's own controls; YouTube links go to [PlatformYouTubePlayer].
 */
@Composable
fun NativeVideoPlayer(
    url: String,
    modifier: Modifier = Modifier,
    autoPlay: Boolean = true
) {
    val cleanUrl = url.trim()
    when {
        cleanUrl.isBlank() -> Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black))
        isYouTubeUrl(cleanUrl) || platformPlaysDirectVideo -> PlatformYouTubePlayer(cleanUrl, modifier, autoPlay)
        else -> AgriVideoPlayer(cleanUrl, modifier, autoPlay)
    }
}

@Composable
private fun AgriVideoPlayer(url: String, modifier: Modifier, autoPlay: Boolean) {
    val state = rememberVideoPlayerState()
    LaunchedEffect(url) {
        state.openUri(url, if (autoPlay) InitialPlayerState.PLAY else InitialPlayerState.PAUSE)
    }
    LaunchedEffect(state.isPlaying) {
        if (state.isPlaying) PlaybackCoordinator.onStarted(state) { state.pause() }
    }
    DisposableEffect(state) {
        onDispose { PlaybackCoordinator.onReleased(state) }
    }

    VideoPlayerSurface(
        playerState = state,
        modifier = modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black)
    ) {
        VideoControlsOverlay(state)
    }
}

@Composable
private fun VideoControlsOverlay(state: VideoPlayerState) {
    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableStateOf(0) }
    LaunchedEffect(interactionTick, state.isPlaying, state.userDragging) {
        if (state.isPlaying && !state.userDragging) {
            delay(CONTROLS_HIDE_DELAY_MS)
            controlsVisible = false
        }
    }
    val poke: () -> Unit = {
        controlsVisible = true
        interactionTick++
    }

    Box(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                if (controlsVisible) controlsVisible = false else poke()
            },
        contentAlignment = Alignment.Center
    ) {
        val error = state.error
        when {
            error != null -> PlayerMessage("This video could not be played") { state.clearError(); poke() }
            state.isLoading -> CircularProgressIndicator(color = PlayerRed, strokeWidth = 3.dp, modifier = Modifier.size(52.dp))
        }

        AnimatedVisibility(
            visible = (controlsVisible || !state.isPlaying) && error == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.4f),
                        0.3f to Color.Transparent,
                        0.6f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.75f)
                    )
                )
            ) {
                CenterControls(state, poke, Modifier.align(Alignment.Center))
                BottomBar(state, poke, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
private fun CenterControls(state: VideoPlayerState, poke: () -> Unit, modifier: Modifier) {
    if (state.isLoading) return
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(36.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RoundButton(Icons.Default.Replay10, "Back 10 seconds", 48.dp) { skip(state, -SKIP_SECONDS); poke() }
        RoundButton(
            if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
            if (state.isPlaying) "Pause" else "Play",
            68.dp
        ) {
            if (state.isPlaying) state.pause() else state.play()
            poke()
        }
        RoundButton(Icons.Default.Forward10, "Forward 10 seconds", 48.dp) { skip(state, SKIP_SECONDS); poke() }
    }
}

@Composable
private fun BottomBar(state: VideoPlayerState, poke: () -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${state.positionText} / ${state.durationText}",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.weight(1f))
            val muted = state.volume == 0f
            IconButton(onClick = { state.volume = if (muted) 1f else 0f; poke() }, modifier = Modifier.size(44.dp)) {
                Icon(
                    if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = if (muted) "Unmute" else "Mute",
                    tint = Color.White
                )
            }
            IconButton(onClick = { state.toggleFullscreen(); poke() }, modifier = Modifier.size(44.dp)) {
                Icon(
                    if (state.isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                    contentDescription = if (state.isFullscreen) "Exit full screen" else "Full screen",
                    tint = Color.White
                )
            }
        }
        ScrubBar(
            fraction = state.sliderPos / SLIDER_MAX,
            durationSeconds = state.duration,
            onScrubStart = { state.userDragging = true },
            onScrub = { state.seekStart(it * SLIDER_MAX); poke() },
            onScrubEnd = { state.seekFinished(); poke() }
        )
    }
}

/**
 * A YouTube style progress bar: thin at rest, thicker with a thumb and a time bubble while
 * dragging. Tapping anywhere on it jumps there.
 */
@Composable
fun ScrubBar(
    fraction: Float,
    durationSeconds: Double,
    onScrubStart: () -> Unit,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = PlayerRed
) {
    var widthPx by remember { mutableStateOf(1f) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf(0f) }
    val shown = (if (dragging) dragFraction else fraction).coerceIn(0f, 1f)
    val trackHeight by animateDpAsState(if (dragging) 6.dp else 3.dp)
    val thumbRadius by animateDpAsState(if (dragging) 8.dp else 6.dp)
    val density = LocalDensity.current

    Box(modifier.fillMaxWidth().height(32.dp)) {
        if (dragging && durationSeconds > 0) {
            val bubbleX = with(density) { (shown * widthPx).toDp() } - 18.dp
            Text(
                text = formatSeconds(shown * durationSeconds),
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(x = bubbleX.coerceAtLeast(0.dp))
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.8f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(20.dp)
                .align(Alignment.BottomCenter)
                .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        onScrubStart()
                        onScrub((offset.x / widthPx).coerceIn(0f, 1f))
                        onScrubEnd()
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragging = true
                            dragFraction = (offset.x / widthPx).coerceIn(0f, 1f)
                            onScrubStart()
                            onScrub(dragFraction)
                        },
                        onHorizontalDrag = { change, _ ->
                            dragFraction = (change.position.x / widthPx).coerceIn(0f, 1f)
                            onScrub(dragFraction)
                        },
                        onDragEnd = { dragging = false; onScrubEnd() },
                        onDragCancel = { dragging = false; onScrubEnd() }
                    )
                }
        ) {
            val h = trackHeight.toPx()
            val y = size.height / 2 - h / 2
            val radius = CornerRadius(h / 2, h / 2)
            drawRoundRect(Color.White.copy(alpha = 0.3f), Offset(0f, y), Size(size.width, h), radius)
            drawRoundRect(accent, Offset(0f, y), Size(size.width * shown, h), radius)
            drawCircle(accent, thumbRadius.toPx(), Offset(size.width * shown, size.height / 2))
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, description: String, size: Dp, onClick: () -> Unit) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = description, tint = Color.White, modifier = Modifier.size(size * 0.6f))
    }
}

@Composable
private fun PlayerMessage(text: String, onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = Color.White, fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        Text(
            "Try again",
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(PlayerRed)
                .clickable(onClick = onRetry)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

private fun skip(state: VideoPlayerState, seconds: Double) {
    val duration = state.duration
    if (duration <= 0) return
    val target = ((state.currentTime + seconds) / duration).coerceIn(0.0, 1.0)
    state.seekTo((target * SLIDER_MAX).toFloat())
}

internal fun formatSeconds(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0L)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = (total % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$s" else "$m:$s"
}
