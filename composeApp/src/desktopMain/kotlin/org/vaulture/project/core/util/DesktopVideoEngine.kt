package org.vaulture.project.core.util

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import org.bytedeco.javacv.Java2DFrameConverter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/**
 * Decodes a video with FFmpeg on a background thread and publishes each frame as a Compose
 * [ImageBitmap], so the picture is drawn by Compose itself and never freezes behind a Swing panel.
 * Audio goes to the system mixer and video frames are timed against a clock that
 * pauses and seeks with the player.
 */
class DesktopVideoEngine(private val url: String) {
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
    @Volatile private var seekRequestMs: Long = -1L
    private val lock = Object()

    fun start(autoPlay: Boolean) {
        paused = !autoPlay
        _isPlaying.value = autoPlay
        Thread({ decodeLoop() }, "desktop-video-decoder").apply {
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
        val target = positionMs.coerceIn(0L, _durationMs.value.coerceAtLeast(0L))
        seekRequestMs = target
        _positionMs.value = target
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

    private fun decodeLoop() {
        val grabber = FFmpegFrameGrabber(url).apply {
            sampleFormat = avutil.AV_SAMPLE_FMT_S16
            setOption("rw_timeout", NETWORK_TIMEOUT_US)
        }
        val converter = Java2DFrameConverter()
        var line: SourceDataLine? = null
        try {
            grabber.start()
            _durationMs.value = (grabber.lengthInTime / 1000L).coerceAtLeast(0L)
            line = openAudioLine(grabber)
            var clockStartNs = System.nanoTime()
            var clockBaseMs = 0L

            while (running) {
                if (waitWhilePaused(line)) {
                    clockStartNs = System.nanoTime()
                    clockBaseMs = _positionMs.value
                }
                if (!running) break

                val seekMs = seekRequestMs
                if (seekMs >= 0) {
                    seekRequestMs = -1L
                    _isBuffering.value = true
                    grabber.setTimestamp(seekMs * 1000L)
                    line?.flush()
                    clockStartNs = System.nanoTime()
                    clockBaseMs = seekMs
                }

                val frame = grabber.grab()
                if (frame == null) {
                    onEnded(line)
                    continue
                }
                when {
                    frame.image != null -> {
                        val frameMs = frame.timestamp / 1000L
                        waitUntil(clockStartNs, clockBaseMs, frameMs)
                        converter.convert(frame)?.let { _frame.value = it.toComposeImageBitmap() }
                        _positionMs.value = frameMs
                        _isBuffering.value = false
                    }
                    frame.samples != null -> line?.let { writeAudio(it, frame) }
                }
            }
        } catch (e: Throwable) {
            // Errors such as a missing native library must not leave the player stuck on a spinner.
            _error.value = "This video could not be played"
            System.err.println("DesktopVideoEngine: ${e.message}")
        } finally {
            _isPlaying.value = false
            line?.run { stop(); close() }
            runCatching { grabber.stop(); grabber.release() }
        }
    }

    /** Blocks while paused. Returns true when playback resumed after a pause. */
    private fun waitWhilePaused(line: SourceDataLine?): Boolean {
        if (!paused || seekRequestMs >= 0) return false
        line?.stop()
        synchronized(lock) {
            while (running && paused && seekRequestMs < 0) lock.wait()
        }
        line?.start()
        return true
    }

    private fun onEnded(line: SourceDataLine?) {
        line?.drain()
        pause()
        seekTo(0L)
    }

    private fun waitUntil(clockStartNs: Long, clockBaseMs: Long, frameMs: Long) {
        val elapsedMs = (System.nanoTime() - clockStartNs) / 1_000_000L
        val waitMs = (frameMs - clockBaseMs) - elapsedMs
        if (waitMs in 1..MAX_FRAME_WAIT_MS) Thread.sleep(waitMs)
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
    }
}
