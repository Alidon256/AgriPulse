package org.vaulture.project.core.util

import javafx.application.Platform
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Starts the JavaFX toolkit once for the desktop app, so JavaFX media can play audio and video
 * inside the Compose window. The toolkit stays alive when the last JavaFX panel closes.
 */
internal object JavaFxRuntime {
    private const val STARTUP_TIMEOUT_SECONDS = 10L

    @Volatile
    private var started = false

    @Synchronized
    fun ensureStarted() {
        if (started) return
        val latch = CountDownLatch(1)
        try {
            Platform.startup { latch.countDown() }
        } catch (alreadyRunning: IllegalStateException) {
            latch.countDown()
        }
        latch.await(STARTUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        Platform.setImplicitExit(false)
        started = true
    }

    /** Runs [block] on the JavaFX application thread. */
    fun runLater(block: () -> Unit) {
        ensureStarted()
        if (Platform.isFxApplicationThread()) block() else Platform.runLater(block)
    }
}
