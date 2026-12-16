package org.vaulture.project.core.util

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLIFrameElement
import org.w3c.dom.HTMLVideoElement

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

/**
 * Compose for Web draws everything on one canvas, which cannot decode video. This player puts a
 * real HTML <video> (or a YouTube <iframe>) on top of the canvas and keeps it lined up with the
 * composable's on-screen bounds, so playback, controls and fullscreen are the browser's own.
 */
@Composable
actual fun PlatformYouTubePlayer(
    url: String,
    modifier: Modifier,
    autoPlay: Boolean
) {
    val cleanUrl = url.trim()
    val overlay = remember(cleanUrl, autoPlay) { createOverlay(cleanUrl, autoPlay) }

    DisposableEffect(overlay) {
        overlay?.let { element ->
            document.body?.appendChild(element)
            // Opening a video pauses whatever else is playing; other players can pause this one.
            PlaybackCoordinator.onStarted(element) { pauseOverlay(element) }
        }
        onDispose {
            overlay?.let { element ->
                PlaybackCoordinator.onReleased(element)
                (element.firstElementChild as? HTMLVideoElement)?.pause()
                element.remove()
            }
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0B1320))
            .onGloballyPositioned { coords -> overlay?.let { place(it, coords.boundsInWindow()) } }
    )
}

private fun createOverlay(url: String, autoPlay: Boolean): HTMLElement? {
    if (url.isBlank()) return null
    val container = document.createElement("div") as HTMLElement
    container.style.apply {
        position = "fixed"
        zIndex = "10"
        overflowX = "hidden"
        overflowY = "hidden"
        borderRadius = "12px"
        backgroundColor = "#0B1320"
        display = "none"
    }

    val youtubeId = extractYouTubeId(url)
    val media: HTMLElement = if (youtubeId != null) {
        (document.createElement("iframe") as HTMLIFrameElement).apply {
            src = "https://www.youtube-nocookie.com/embed/$youtubeId?playsinline=1&rel=0&enablejsapi=1" +
                if (autoPlay) "&autoplay=1&mute=1" else ""
            setAttribute("allow", "autoplay; encrypted-media; picture-in-picture; fullscreen")
            setAttribute("allowfullscreen", "true")
            // Lets the embed load while the page is cross-origin isolated (COEP).
            setAttribute("credentialless", "true")
            setAttribute("title", "Video")
            style.border = "0"
        }
    } else {
        (document.createElement("video") as HTMLVideoElement).apply {
            src = url
            controls = true
            preload = "metadata"
            setAttribute("playsinline", "true")
            if (autoPlay) {
                // Browsers only allow autoplay without sound; the viewer can unmute from the controls.
                muted = true
                autoplay = true
            }
            addEventListener("play", {
                PlaybackCoordinator.onStarted(container) { pauseOverlay(container) }
            })
            style.setProperty("object-fit", "contain")
            style.backgroundColor = "#0B1320"
        }
    }
    media.style.width = "100%"
    media.style.height = "100%"
    container.appendChild(media)
    return container
}

/** Pauses the overlay's video: the element directly, or a YouTube embed through its JS API. */
private fun pauseOverlay(container: HTMLElement) {
    when (val media = container.firstElementChild) {
        is HTMLVideoElement -> media.pause()
        is HTMLIFrameElement -> media.contentWindow?.postMessage(
            "{\"event\":\"command\",\"func\":\"pauseVideo\",\"args\":\"\"}",
            "https://www.youtube-nocookie.com"
        )
    }
}

/** Converts Compose window pixels to CSS pixels relative to the page and moves the overlay. */
private fun place(element: HTMLElement, bounds: Rect) {
    val scale = window.devicePixelRatio
    val canvas = document.querySelector("canvas")?.getBoundingClientRect()
    val offsetX = canvas?.left ?: 0.0
    val offsetY = canvas?.top ?: 0.0
    val width = bounds.width / scale
    val height = bounds.height / scale
    if (width < 1.0 || height < 1.0) {
        element.style.display = "none"
        return
    }
    element.style.apply {
        display = "block"
        left = "${offsetX + bounds.left / scale}px"
        top = "${offsetY + bounds.top / scale}px"
        this.width = "${width}px"
        this.height = "${height}px"
    }
}

/** Android and the web stream YouTube through its own player, so there is nothing to warm up. */
actual fun prefetchVideo(url: String) = Unit

internal actual val platformPlaysDirectVideo: Boolean = true
