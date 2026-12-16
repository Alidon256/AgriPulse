package org.vaulture.project.core.util

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.util.concurrent.CountDownLatch
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/** Where a video plays from: one muxed file, or separate video and audio streams (YouTube). */
data class VideoSource(val videoUrl: String, val audioUrl: String? = null)

/**
 * Decodes a video with FFmpeg on background threads and publishes each frame as a Compose
 * [ImageBitmap], so Compose draws the picture itself. When the source has a separate audio
 * stream, a second thread plays it; both streams open before playback starts so they stay in step.
 */
class DesktopVideoEngine(private val resolveSource: () -> VideoSource) {
    private val _frame = MutableStateFlow<ImageBitmap?>(null)
    val frame: StateFlow<ImageBitmap?> = _frame
    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs
    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying
    private val _isBuffering = MutableStateFlow(true)
    val isBuffering: StateFlow<Boolean> = _isBuffering
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted

    @Volatile private var running = true
    @Volatile private var paused = false
    @Volatile private var seekTargetMs = 0L
    @Volatile private var seekGeneration = 0
    private val lock = Object()

    fun start(autoPlay: Boolean) {
        paused = !autoPlay
        _isPlaying.value = autoPlay
        Thread({ runPlayback() }, "desktop-video-decoder").apply {
            isDaemon = true
            start()
        }
    }

    fun play() = synchronized(lock) {
        paused = false
        _isPlaying.value = true
        lock.notifyAll()
    }

    fun pause() {
        paused = true
        _isPlaying.value = false
    }

    fun togglePlay() = if (paused) play() else pause()

    fun seekTo(positionMs: Long) = synchronized(lock) {
        val duration = _durationMs.value
        seekTargetMs = if (duration > 0) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        seekGeneration++
        _positionMs.value = seekTargetMs
        lock.notifyAll()
    }

    fun seekBy(deltaMs: Long) = seekTo(_positionMs.value + deltaMs)

    fun toggleMute() {
        _isMuted.value = !_isMuted.value
    }

    fun release() = synchronized(lock) {
        running = false
        lock.notifyAll()
    }

    private fun runPlayback() {
        try {
            val source = resolveSource()
            if (!running) return
            val separateAudio = source.audioUrl != null
            val ready = CountDownLatch(if (separateAudio) 2 else 1)
            if (separateAudio) {
                Thread({ audioLoop(source.audioUrl.orEmpty(), ready) }, "desktop-audio-decoder").apply {
                    isDaemon = true
                    start()
                }
            }
            videoLoop(source.videoUrl, playAudio = !separateAudio, ready = ready)
        } catch (e: Throwable) {
            // Errors such as a missing native library must not leave the player stuck on a spinner.
            _error.value = "This video could not be played"
            _isPlaying.value = false
            System.err.println("DesktopVideoEngine: ${e.message}")
        }
    }

    private fun openGrabber(url: String, audioOnly: Boolean): FFmpegFrameGrabber =
        FFmpegFrameGrabber(url).apply {
            setOption("rw_timeout", NETWORK_TIMEOUT_US)
            setOption("user_agent", USER_AGENT)
            sampleFormat = avutil.AV_SAMPLE_FMT_S16
            if (!audioOnly) pixelFormat = avutil.AV_PIX_FMT_BGRA
            start()
        }

    private fun videoLoop(url: String, playAudio: Boolean, ready: CountDownLatch) {
        val grabber = openGrabber(url, audioOnly = false)
        var line: SourceDataLine? = null
        try {
            _durationMs.value = (grabber.lengthInTime / 1000L).coerceAtLeast(0L)
            if (playAudio) line = openAudioLine(grabber)
            ready.countDown()
            ready.await()

            var clockStartNs = System.nanoTime()
            var clockBaseMs = 0L
            var handledSeek = seekGeneration
            while (running) {
                if (waitWhilePaused(line, handledSeek)) {
                    clockStartNs = System.nanoTime()
                    clockBaseMs = _positionMs.value
                }
                if (!running) break
                if (handledSeek != seekGeneration) {
                    handledSeek = seekGeneration
                    _isBuffering.value = true
                    grabber.setVideoTimestamp(seekTargetMs * 1000L)
                    line?.flush()
                    clockStartNs = System.nanoTime()
                    clockBaseMs = seekTargetMs
                }

                val frame = if (playAudio) grabber.grab() else grabber.grabImage()
                if (frame == null) {
                    line?.drain()
                    pause()
                    seekTo(0L)
                    continue
                }
                if (frame.image != null) {
                    val frameMs = frame.timestamp / 1000L
                    if (frameMs + LATE_FRAME_DROP_MS < clockBaseMs + elapsedMs(clockStartNs)) continue
                    waitUntil(clockStartNs, clockBaseMs, frameMs)
                    toImageBitmap(frame)?.let { _frame.value = it }
                    _positionMs.value = frameMs
                    _isBuffering.value = false
                } else if (frame.samples != null) {
                    line?.let { writeAudio(it, frame) }
                }
            }
        } finally {
            _isPlaying.value = false
            line?.run { stop(); close() }
            runCatching { grabber.stop(); grabber.release() }
        }
    }

    private fun audioLoop(url: String, ready: CountDownLatch) {
        val grabber = try {
            openGrabber(url, audioOnly = true)
        } catch (e: Throwable) {
            System.err.println("DesktopVideoEngine audio: ${e.message}")
            ready.countDown()
            return
        }
        val line = openAudioLine(grabber)
        try {
            ready.countDown()
            ready.await()
            var handledSeek = seekGeneration
            while (running) {
                waitWhilePaused(line, handledSeek)
                if (!running) break
                if (handledSeek != seekGeneration) {
                    handledSeek = seekGeneration
                    grabber.setAudioTimestamp(seekTargetMs * 1000L)
                    line?.flush()
                }
                val frame = grabber.grabSamples() ?: run {
                    synchronized(lock) { while (running && handledSeek == seekGeneration) lock.wait() }
                    null
                } ?: continue
                line?.let { writeAudio(it, frame) }
            }
        } catch (e: Throwable) {
            System.err.println("DesktopVideoEngine audio: ${e.message}")
        } finally {
            line?.run { stop(); close() }
            runCatching { grabber.stop(); grabber.release() }
        }
    }

    /** Blocks while paused. Returns true when playback resumed after a pause. */
    private fun waitWhilePaused(line: SourceDataLine?, handledSeek: Int): Boolean {
        if (!paused || handledSeek != seekGeneration) return false
        line?.stop()
        synchronized(lock) {
            while (running && paused && handledSeek == seekGeneration) lock.wait()
        }
        line?.start()
        return true
    }

    private fun elapsedMs(clockStartNs: Long) = (System.nanoTime() - clockStartNs) / 1_000_000L

    private fun waitUntil(clockStartNs: Long, clockBaseMs: Long, frameMs: Long) {
        val waitMs = (frameMs - clockBaseMs) - elapsedMs(clockStartNs)
        if (waitMs in 1..MAX_FRAME_WAIT_MS) Thread.sleep(waitMs)
    }

    /** Copies the BGRA pixels straight into a Skia image, skipping slow AWT conversion. */
    private fun toImageBitmap(frame: Frame): ImageBitmap? {
        val buffer = frame.image?.firstOrNull() as? ByteBuffer ?: return null
        val width = frame.imageWidth
        val height = frame.imageHeight
        val stride = frame.imageStride
        if (width <= 0 || height <= 0) return null
        val bytes = ByteArray(stride * height)
        buffer.duplicate().apply { rewind() }.get(bytes, 0, minOf(bytes.size, buffer.capacity()))
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        return Image.makeRaster(info, bytes, stride).toComposeImageBitmap()
    }

    private fun openAudioLine(grabber: FFmpegFrameGrabber): SourceDataLine? {
        if (grabber.audioChannels <= 0 || grabber.sampleRate <= 0) return null
        return runCatching {
            val format = AudioFormat(grabber.sampleRate.toFloat(), 16, grabber.audioChannels, true, false)
            AudioSystem.getSourceDataLine(format).apply {
                open(format)
                start()
            }
        }.getOrNull()
    }

    private fun writeAudio(line: SourceDataLine, frame: Frame) {
        val samples = frame.samples?.firstOrNull() as? ShortBuffer ?: return
        val bytes = ByteBuffer.allocate(samples.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN)
        val muted = _isMuted.value
        while (samples.hasRemaining()) {
            val sample = samples.get()
            bytes.putShort(if (muted) 0 else sample)
        }
        line.write(bytes.array(), 0, bytes.position())
    }

    private companion object {
        const val NETWORK_TIMEOUT_US = "15000000"
        const val MAX_FRAME_WAIT_MS = 1_000L
        const val LATE_FRAME_DROP_MS = 250L
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0 Safari/537.36"
    }
}
