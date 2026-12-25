package app.afterhours.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import app.afterhours.core.LocalAudio
import app.afterhours.core.Links
import app.afterhours.core.tr
import app.afterhours.ui.AppState
import app.afterhours.ui.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where links, words and files from other apps arrive, and the shortcuts on the app's icon. There's nothing to see: it brings the
 * app's own window forward, which shows what came.
 */
class OpenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val files = if (savedInstanceState == null) files(intent) else emptyList()
        if (savedInstanceState == null && files.isEmpty()) act(intent)?.let { afterhours.arrivals.trySend(it) }
        packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it) }
        // files can only be read for as long as this is open
        if (files.isEmpty()) finish() else lifecycleScope.launch { try { afterhours.takeFiles(files, play = intent.action == Intent.ACTION_VIEW) } finally { finish() } }
    }

    private fun act(i: Intent): ((AppState) -> Unit)? = when (i.action) {
        SEARCH -> { app -> app.nowPlaying = false; app.tab(Screen.Search) }
        LIBRARY -> { app -> app.nowPlaying = false; app.tab(Screen.Shelf) }
        RESUME -> { app -> app.scope.launch { app.library.ready.first { it }; app.playback.restore(); app.playback.current.value?.let { app.playback.listen(it); app.nowPlaying = true } } }
        Intent.ACTION_VIEW -> i.dataString?.let { Links.read(it) }?.let { sent -> { app -> app.receive(sent) } }
        Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let { Links.read(it) }?.let { sent -> { app -> app.receive(sent) } }
        else -> null
    }

    private fun files(i: Intent): List<Uri> = when (i.action) {
        Intent.ACTION_VIEW -> listOfNotNull(i.data)
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
    }.filter { it.scheme == "content" }              // never a path, which could lead to this app's own private files

    companion object {
        const val SEARCH = "app.afterhoursnex.SEARCH"
        const val LIBRARY = "app.afterhoursnex.LIBRARY"
        const val RESUME = "app.afterhoursnex.RESUME"
    }
}

/** Files from another app: lists of shows are imported, and audio is copied and put on the shelf. */
suspend fun AfterhoursApp.takeFiles(files: List<Uri>, play: Boolean = false) {
    val (lists, audio) = withContext(Dispatchers.IO) { files.partition { isList(it) } }
    for (f in lists) {
        val text = withContext(Dispatchers.IO) { runCatching { contentResolver.openInputStream(f)?.use { it.readBytes().decodeToString() } }.getOrNull() } ?: continue
        core.library.complete.first { it }
        arrivals.send { it.takeOpml(text) }
    }
    if (audio.isEmpty()) return
    val copied: List<LocalAudio> = platform.copyAudio(audio)
    core.library.complete.first { it }
    arrivals.send { app -> if (copied.isEmpty()) app.say(tr("That file couldn’t be opened.")) else app.takeAudio(copied, play) }
}

/** Whether a file is a podcast app's list of shows (OPML), rather than audio. */
private fun AfterhoursApp.isList(file: Uri): Boolean {
    val type = contentResolver.getType(file).orEmpty()
    return "opml" in type || "xml" in type || platform.describe(file).first.substringAfterLast('.').lowercase() in setOf("opml", "xml")
}
