package org.vaulture.project.core.util

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

private var appContext: Context? = null

/** Call from the activity before the app starts Koin, which creates the shared audio player. */
fun initAudioPlayer(context: Context) {
    appContext = context.applicationContext
}

actual fun createAudioPlayer(): KmpAudioPlayer =
    AndroidAudioPlayer(checkNotNull(appContext) { "initAudioPlayer(context) must be called first" })

@Composable
actual fun rememberKmpAudioPlayer(): KmpAudioPlayer {
    val context = LocalContext.current
    val player = remember { AndroidAudioPlayer(context) }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    return player
}
