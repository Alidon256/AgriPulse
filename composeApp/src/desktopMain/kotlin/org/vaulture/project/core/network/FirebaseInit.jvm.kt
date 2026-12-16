package org.vaulture.project.core.network

import com.google.firebase.FirebasePlatform
import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.initialize
import java.io.File
import java.util.Properties

actual fun initializeFirebase(context: Any?) {
    FirebasePlatform.initializeFirebasePlatform(FileBackedFirebasePlatform)

    // On Desktop, the GitLive SDK internally casts the context to android.app.Application.
    // We provide a dummy instance of the library's own Application stub to avoid the ClassCastException.
    Firebase.initialize(context = android.app.Application(), options = firebaseOptions)
}

/**
 * Keeps Firebase's local state, including the signed-in session, in a file in the user's
 * AgriPulse data folder, so people stay signed in after restarting the desktop app.
 */
private object FileBackedFirebasePlatform : FirebasePlatform() {
    private val file: File = run {
        val os = System.getProperty("os.name").lowercase()
        val home = System.getProperty("user.home")
        val base = when {
            os.contains("win") -> System.getenv("LOCALAPPDATA") ?: "$home/AppData/Local"
            os.contains("mac") -> "$home/Library/Application Support"
            else -> "$home/.local/share"
        }
        File(base, "AgriPulse").apply { mkdirs() }.resolve("firebase-session.properties")
    }
    private val values = Properties().apply {
        if (file.exists()) runCatching { file.inputStream().use { load(it) } }
    }

    @Synchronized
    override fun store(key: String, value: String) {
        values.setProperty(key, value)
        save()
    }

    @Synchronized
    override fun retrieve(key: String): String? = values.getProperty(key)

    @Synchronized
    override fun clear(key: String) {
        values.remove(key)
        save()
    }

    override fun log(msg: String) = println("[Firebase] $msg")

    private fun save() {
        runCatching { file.outputStream().use { values.store(it, "AgriPulse Firebase session") } }
            .onFailure { System.err.println("Could not save Firebase session: ${it.message}") }
    }
}
