package app.afterhours.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.DragEvent
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.afterhours.core.Links
import app.afterhours.core.tr
import app.afterhours.ui.App
import app.afterhours.ui.AppState
import app.afterhours.ui.SHORTCUTS
import app.afterhours.ui.Screen
import app.afterhours.ui.press
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A window of AfterhoursNex. A tablet can have several, side by side, each with its own pages over the one shelf and player. */
class MainActivity : ComponentActivity() {
    private val platform get() = afterhours.platform
    private var app: AppState? = null                            // this window's pages…
    private val pages = CompletableDeferred<AppState>()          // …for what has to wait until they're there
    private val extra get() = intent?.action == WINDOW           // opened next to the first
    private var filled = false                                   // the shelf is on the page

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        platform.window = this
        val core = afterhours.core                               // all there before the first page is put together, even if it's still being made
        setContent { App(platform, core, onReady = { app = it; pages.complete(it) }, onShelf = { filled = true }) }
        waitForShelf()
        if (savedInstanceState == null) take(intent)
        window.decorView.setOnDragListener { _, e -> dragged(e) }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.RESUMED) { val app = pages.await(); for (show in afterhours.arrivals) show(app) } }
    }

    /** Keeps Android's opening screen up for the moment it takes to read the shelf, so that it's never seen empty. */
    private fun waitForShelf() {
        val view = window.decorView
        val since = SystemClock.uptimeMillis()
        view.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!filled && SystemClock.uptimeMillis() - since < 1_000) return false
                view.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); if (!extra) setIntent(intent); take(intent) }

    /** Shows what this window was opened for. */
    private fun take(i: Intent) {
        when (i.action) {
            WINDOW -> i.getStringExtra(SHOW)?.takeIf { it.isNotEmpty() }?.let { sid -> later { it.show(Screen.ShowPage(sid)) } }
            PLAYING -> later { if (it.playback.current.value != null) it.nowPlaying = true }
        }
    }

    private fun later(act: (AppState) -> Unit) { lifecycleScope.launch { act(pages.await()) } }

    override fun onStart() { super.onStart(); afterhours.windowShown(); if (app != null) afterhours.core.wake() }
    override fun onStop() { afterhours.windowHidden(); super.onStop() }
    override fun onDestroy() { if (platform.window === this) platform.window = null; super.onDestroy() }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) platform.window = this else letGo() }

    /** An extra window that's closed is gone for good, rather than left among the recent apps. */
    override fun finish() = if (extra) finishAndRemoveTask() else super.finish()

    // ---- the keyboard: whatever is on screen has the keys first, and then the shortcuts ----
    private val showShortcuts = Runnable { app?.shortcuts = true }
    private fun letGo() { window.decorView.removeCallbacks(showShortcuts); app?.shortcuts = false }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        when {                                       // Ctrl or ⌘ on its own, held for a moment, brings up the list of shortcuts, as on iPadOS
            event.keyCode !in MODIFIERS -> window.decorView.removeCallbacks(showShortcuts)
            event.action == KeyEvent.ACTION_UP -> letGo()
            event.repeatCount == 0 -> window.decorView.postDelayed(showShortcuts, 700)
        }
        if (super.dispatchKeyEvent(event)) return true
        val app = this.app ?: return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return false
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && app.canGoBack) return app.back()
        return !event.isAltPressed && app.press(Key(event.keyCode), event.isCtrlPressed || event.isMetaPressed, event.isShiftPressed)
    }

    /** The same shortcuts, for the system's own list of them (⌘ or Search, and /). */
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        SHORTCUTS.forEach { (title, list) ->
            data += KeyboardShortcutGroup(tr(title), list.map { s ->
                KeyboardShortcutInfo(tr(s.label), s.key.nativeKeyCode, (if (s.ctrl) KeyEvent.META_CTRL_ON else 0) or (if (s.shift) KeyEvent.META_SHIFT_ON else 0))
            })
        }
    }

    // ---- dragged in from another window: links, words, audio files and lists of shows ----
    private fun dragged(e: DragEvent): Boolean = when (e.action) {
        DragEvent.ACTION_DRAG_STARTED -> e.clipDescription.let { it != null && e.localState == null && (it.hasMimeType("text/*") || it.hasMimeType("audio/*") || it.hasMimeType("application/*")) }
        DragEvent.ACTION_DROP -> {
            val items = (0 until e.clipData.itemCount).map { e.clipData.getItemAt(it) }
            val files = items.mapNotNull { i -> i.uri?.takeIf { it.scheme == "content" } }
            if (files.isEmpty()) items.firstNotNullOfOrNull { i -> Links.read((i.uri ?: i.text ?: i.htmlText ?: "").toString()) }?.let { sent -> later { it.receive(sent) } }
            else {
                val leave = requestDragAndDropPermissions(e)
                lifecycleScope.launch { try { afterhours.takeFiles(files) } finally { leave?.release() } }
            }
            true
        }
        else -> true
    }

    // ---- the system's pickers ----
    private var answer: CompletableDeferred<List<Uri>>? = null
    private fun answered(uris: List<Uri>) { answer?.complete(uris); answer = null }
    private val opener = registerForActivityResult(ActivityResultContracts.OpenDocument()) { answered(listOfNotNull(it)) }
    private val saver = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { answered(listOfNotNull(it)) }
    private val audio = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { answered(it) }

    private suspend fun ask(open: () -> Unit): List<Uri> = withContext(Dispatchers.Main) {
        answered(emptyList())
        val mine = CompletableDeferred<List<Uri>>().also { answer = it }
        try { open() } catch (e: ActivityNotFoundException) { answered(emptyList()) }
        mine.await()
    }

    suspend fun chooseFile(type: String): Uri? = ask { opener.launch(arrayOf(type)) }.firstOrNull()
    suspend fun choosePlace(name: String): Uri? = ask { saver.launch(name) }.firstOrNull()
    suspend fun chooseAudio(): List<Uri> = ask { audio.launch(arrayOf("audio/*", "application/ogg")) }

    companion object {
        /** Opens another window, at the show in [SHOW] if there is one. */
        const val WINDOW = "app.afterhoursnex.WINDOW"
        const val SHOW = "show"
        /** Opens Now Playing: what tapping the media controls does. */
        const val PLAYING = "app.afterhoursnex.PLAYING"
        private val MODIFIERS = setOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT, KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT)
    }
}
