package org.vaulture.project.core.util

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Finds the direct video and audio streams of a YouTube video so the desktop player can play it
 * in the app. It uses yt-dlp: an installed copy if there is one, otherwise the official release
 * binary, fetched once into the app's data folder.
 */
internal object YouTubeStreamResolver {
    private const val RESOLVE_TIMEOUT_SECONDS = 45L
    // 720p H.264 first, then 360p, each with AAC audio; a muxed file as the last resort.
    private const val FORMAT = "136+140/134+140/18/best[vcodec^=avc1][acodec!=none]"
    private const val RELEASE_BASE = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/"

    private const val STREAM_LIFETIME_MS = 5 * 60 * 60 * 1000L // YouTube links expire after ~6 h
    private const val PREFETCH_THREADS = 2

    private class Entry(val future: CompletableFuture<VideoSource>, val createdAt: Long)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val prefetchPool = Executors.newFixedThreadPool(PREFETCH_THREADS) { task ->
        Thread(task, "yt-prefetch").apply { isDaemon = true }
    }

    /** Starts resolving in the background, so a later [resolve] for this video returns at once. */
    fun prefetch(videoId: String) {
        entryFor(videoId) { future -> prefetchPool.execute { complete(future, videoId) } }
    }

    /** Returns the streams for [videoId], resolving them on the calling thread when not cached. */
    fun resolve(videoId: String): VideoSource {
        val entry = entryFor(videoId) { future -> complete(future, videoId) }
        return try {
            entry.future.get()
        } catch (e: ExecutionException) {
            entries.remove(videoId, entry)
            throw e.cause ?: e
        }
    }

    private fun entryFor(videoId: String, start: (CompletableFuture<VideoSource>) -> Unit): Entry {
        val now = System.currentTimeMillis()
        var created: Entry? = null
        val entry = checkNotNull(entries.compute(videoId) { _, existing ->
            val stale = existing == null || now - existing.createdAt > STREAM_LIFETIME_MS ||
                existing.future.isCompletedExceptionally
            if (stale) Entry(CompletableFuture(), now).also { created = it } else existing
        })
        created?.let { start(it.future) }
        return entry
    }

    private fun complete(future: CompletableFuture<VideoSource>, videoId: String) {
        runCatching { fetch(videoId) }
            .onSuccess { future.complete(it) }
            .onFailure { future.completeExceptionally(it) }
    }

    private fun fetch(videoId: String): VideoSource {
        val output = run(
            executable(), "--no-warnings", "--no-playlist", "-f", FORMAT, "-g",
            "https://www.youtube.com/watch?v=$videoId"
        )
        val urls = output.lines().map { it.trim() }.filter { it.startsWith("http") }
        return when (urls.size) {
            0 -> error("No playable stream found for $videoId")
            1 -> VideoSource(urls[0])
            else -> VideoSource(videoUrl = urls[0], audioUrl = urls[1])
        }
    }

    @Synchronized
    private fun executable(): String {
        if (isInstalled("yt-dlp")) return "yt-dlp"
        val os = System.getProperty("os.name").lowercase()
        val fileName = when {
            os.contains("win") -> "yt-dlp.exe"
            os.contains("mac") -> "yt-dlp_macos"
            else -> "yt-dlp_linux"
        }
        val target = File(dataDir(os), fileName)
        if (!target.exists()) download(RELEASE_BASE + fileName, target)
        return target.absolutePath
    }

    private fun dataDir(os: String): File {
        val home = System.getProperty("user.home")
        val base = when {
            os.contains("win") -> System.getenv("LOCALAPPDATA") ?: "$home/AppData/Local"
            os.contains("mac") -> "$home/Library/Application Support"
            else -> "$home/.local/share"
        }
        return File(base, "AgriPulse").apply { mkdirs() }
    }

    private fun download(url: String, target: File) {
        val temp = File(target.parentFile, target.name + ".part")
        URI(url).toURL().openStream().use { input ->
            Files.copy(input, temp.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        target.setExecutable(true)
    }

    private fun isInstalled(command: String): Boolean = runCatching {
        val process = ProcessBuilder(command, "--version").redirectErrorStream(true).start()
        process.inputStream.readAllBytes()
        process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0
    }.getOrDefault(false)

    private fun run(vararg command: String): String {
        val process = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val output = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(RESOLVE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("Timed out finding the video stream")
        }
        return output
    }
}
