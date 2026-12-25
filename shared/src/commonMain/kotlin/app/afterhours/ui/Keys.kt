package app.afterhours.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.afterhours.core.tr

/** Something the keyboard can do: with Ctrl (or ⌘) held, unless it's one that works alone. */
class Shortcut(val label: String, val cap: String, val key: Key, val ctrl: Boolean = true, val shift: Boolean = false, val run: (AppState) -> Unit)

/** The keyboard's shortcuts, as they're listed when Ctrl or ⌘ is held, and in the system's own list. */
val SHORTCUTS: List<Pair<String, List<Shortcut>>> = listOf(
    "Go to" to listOf(
        Shortcut("Listen Now", "1", Key.One) { it.leave(); it.tab(Screen.Home) },
        Shortcut("Discover", "2", Key.Two) { it.leave(); it.tab(Screen.Discover) },
        Shortcut("Library", "3", Key.Three) { it.leave(); it.tab(Screen.Shelf) },
        Shortcut("Radio", "4", Key.Four) { it.leave(); it.tab(Screen.Stations) },
        Shortcut("Search", "F", Key.F) { it.leave(); it.tab(Screen.Search) },
        Shortcut("Settings", ",", Key.Comma) { it.leave(); it.tab(Screen.Prefs) },
        Shortcut("Back", "[", Key.LeftBracket) { it.back() },
    ),
    "Playback" to listOf(
        Shortcut("Play or pause", "Space", Key.Spacebar, ctrl = false) { it.playback.toggle() },
        Shortcut("Back 15 seconds", "←", Key.DirectionLeft) { it.playback.skip(-15) },
        Shortcut("Forward 30 seconds", "→", Key.DirectionRight) { it.playback.skip(30) },
        Shortcut("Next episode", "→", Key.DirectionRight, shift = true) { it.playback.next() },
        Shortcut("Faster", ".", Key.Period) { it.faster(1) },
        Shortcut("Slower", ".", Key.Period, shift = true) { it.faster(-1) },
        Shortcut("Now Playing", "P", Key.P) { if (it.playback.current.value != null) it.nowPlaying = !it.nowPlaying },
    ),
    "Window" to listOf(
        Shortcut("Show or hide the sidebar", "S", Key.S) { it.toggleSidebar() },
        Shortcut("Check for new episodes", "R", Key.R) { it.library.refreshAll(force = true); it.say(tr("Checking for new episodes…")) },
        Shortcut("New window", "N", Key.N) { if (it.platform.canOpenWindow) it.platform.openWindow("") },
    ),
)

/** Runs the shortcut for a key, if there is one. */
fun AppState.press(key: Key, ctrl: Boolean, shift: Boolean): Boolean {
    val s = SHORTCUTS.firstNotNullOfOrNull { (_, list) -> list.firstOrNull { it.key == key && it.ctrl == ctrl && it.shift == shift } } ?: return false
    shortcuts = false
    s.run(this)
    return true
}

/** Puts away whatever is over the pages, so a page chosen from the keyboard can be seen. */
private fun AppState.leave() { menu?.close(); nowPlaying = false; drawer = false }

/** The next speed up or down from the one in use. */
private fun AppState.faster(by: Int) {
    val now = playback.state.value.speed
    val next = if (by > 0) SPEED_CHOICES.firstOrNull { it > now + 0.01f } else SPEED_CHOICES.lastOrNull { it < now - 0.01f }
    if (next != null) { playback.speed(next); say(speedLabel(next)) }
}

fun AppState.toggleSidebar() { library.updateSettings { it.copy(sidebar = !it.sidebar) } }

/** The shortcuts, over the middle of the window, for as long as Ctrl or ⌘ is held. */
@Composable
internal fun ShortcutCard(app: AppState, modifier: Modifier) {
    AnimatedVisibility(app.shortcuts, modifier, enter = fadeIn(tween(160)) + scaleIn(tween(240, easing = Motion.EaseOut), initialScale = 0.96f),
        exit = fadeOut(tween(120)) + scaleOut(tween(160), targetScale = 0.98f)) {
        val shape = RoundedCornerShape(26.dp)
        FlowRow(Modifier.padding(24.dp).shadow(36.dp, shape, ambientColor = Color(0x66000000), spotColor = Color(0x66000000)).clip(shape)
            .background(look.pop).border(0.6.dp, look.sep, shape).pointerInput(Unit) { detectTapGestures { } }
            .verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 22.dp), horizontalArrangement = Arrangement.spacedBy(34.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) { ShortcutList(Modifier.width(230.dp)) }
    }
}

/** Every shortcut, a group at a time, each group laid out with [group]. */
@Composable
fun ShortcutList(group: Modifier) {
    SHORTCUTS.forEach { (title, list) ->
        Column(group) {
            Text(tr(title), style = Type.navHead, color = look.text2, modifier = Modifier.padding(bottom = 8.dp))
            list.forEach { s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr(s.label), style = Type.sectionSub, color = look.text, modifier = Modifier.weight(1f).padding(end = 10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { if (s.ctrl) KeyCap("Ctrl"); if (s.shift) KeyCap("⇧"); KeyCap(if (s.cap == "Space") tr("Space") else s.cap) }
                }
            }
        }
    }
}

@Composable
private fun KeyCap(text: String) {
    Text(text, style = Type.meta, color = look.text, textAlign = TextAlign.Center, maxLines = 1,
        modifier = Modifier.widthIn(min = 26.dp).clip(RoundedCornerShape(7.dp)).background(look.fill2).padding(horizontal = 7.dp, vertical = 5.dp))
}
