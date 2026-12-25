package app.afterhours.android

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import app.afterhours.ui.AppCore
import app.afterhours.ui.AppState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The app behind its windows and its playback service: they all share one shelf and one player. */
class AfterhoursApp : Application() {
    val platform by lazy { AndroidPlatform(this) }
    /** Made by whatever needs it first: a window, or the service when Android carries on with an episode by itself. */
    val core by lazy { AppCore(platform).also { settleIn(it) } }
    /** What other apps have sent, until one of the windows shows it. */
    val arrivals = Channel<(AppState) -> Unit>(Channel.UNLIMITED)

    private var shown = 0                            // how many windows can be seen

    fun windowShown() { if (++shown == 1) platform.player.watched = true }

    /** Once the last window is out of sight, Android may close the app at any moment, so what's still to be saved is saved now. */
    fun windowHidden() {
        if (--shown > 0) return
        platform.player.watched = false
        core.library.saveProgress()
        core.work.launch { platform.saveNow() }
    }

    private fun settleIn(core: AppCore) {
        // Android draws the window that appears while the app starts, so it needs to know the theme chosen in Settings
        if (Build.VERSION.SDK_INT >= 31) core.work.launch {
            val modes = getSystemService(UiModeManager::class.java)
            core.library.settings.map { it.theme }.distinctUntilChanged().collect { theme ->
                modes.setApplicationNightMode(when (theme) { "dark" -> UiModeManager.MODE_NIGHT_YES; "light" -> UiModeManager.MODE_NIGHT_NO; else -> UiModeManager.MODE_NIGHT_AUTO })
            }
        }
        core.work.launch {
            core.library.complete.first { it }
            val last = core.library.lineup()
            platform.dropCopies(keep = (core.library.episodes.value["local"].orEmpty() + last.queue + listOfNotNull(last.now)).mapTo(HashSet()) { it.url })
        }
    }
}

val Context.afterhours: AfterhoursApp get() = applicationContext as AfterhoursApp
