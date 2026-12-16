package org.vaulture.project.core.util

/**
 * Makes sure only one player makes sound at a time. A player calls [onStarted] when playback
 * begins; whichever player was playing before is asked to pause.
 */
object PlaybackCoordinator {
    private var activeOwner: Any? = null
    private var pauseActive: (() -> Unit)? = null

    fun onStarted(owner: Any, pause: () -> Unit) {
        if (activeOwner !== owner) pauseActive?.invoke()
        activeOwner = owner
        pauseActive = pause
    }

    fun onReleased(owner: Any) {
        if (activeOwner === owner) {
            activeOwner = null
            pauseActive = null
        }
    }
}
