package app.afterhours.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.afterhours.core.*

// Episodes and shows on tablets and phones: rows to tap, swipe or hold, and cards.

private val Indigo = Color(0xFF5E5CE6)
private val Orange = Color(0xFFF0842C)
private val Green = Color(0xFF2FA84F)

/** Opens an episode's own page. */
fun AppState.openEpisode(ep: Episode) {
    val s = library.show(ep.sid)
    open(Screen.EpisodePreview(ep, s?.name.orEmpty(), s?.feedUrl.orEmpty()))
}

/** Lines an episode up, and says so. */
fun AppState.lineUp(ep: Episode, first: Boolean) {
    val alone = playback.current.value == null
    playback.enqueue(ep, first)
    say(tr(when { alone -> "“${ep.title}” is ready to play."; first -> "“${ep.title}” plays next."; else -> "Added “${ep.title}” to Up Next." }))
}

/** Marks an episode as played, or not, with a way back. */
fun AppState.markPlayed(ep: Episode, played: Boolean) {
    val before = library.setPlayed(ep.id, played)
    sayUndo(tr(if (played) "Marked as played." else "Marked as not played.")) { library.putProgress(ep.id, before) }
}

/** What can be done with an episode. In Now Playing ([playing] is false) there's nothing about playing it. */
@Composable
fun EpisodeMenuItems(app: AppState, ep: Episode, list: List<Episode>? = null, playing: Boolean = true, close: () -> Unit) {
    val currentId by app.currentId.collectAsState()
    val playingNow by app.playingNow.collectAsState()
    val progress by app.library.progress.collectAsState()
    val on = currentId == ep.id
    if (playing) {
        MenuItem(tr(if (on && playingNow) "Pause" else "Play"), { close(); app.playback.play(ep, list) }, icon = if (on && playingNow) WebIcons.Pause else WebIcons.Play)
        if (!on) {
            MenuItem(tr("Play next"), { close(); app.lineUp(ep, first = true) }, icon = WebIcons.PlayNext)
            MenuItem(tr("Add to Up Next"), { close(); app.lineUp(ep, first = false) }, icon = WebIcons.PlayLast)
        }
        MenuRule()
    }
    if (ep.sid != "radio") {
        val done = progress[ep.id]?.done == true
        MenuItem(tr(if (done) "Mark as not played" else "Mark as played"), { close(); app.markPlayed(ep, !done) }, icon = if (done) WebIcons.Swap else WebIcons.Check)
    }
    val show = remember(ep.sid) { app.library.show(ep.sid) }
    if (show != null && app.screen != Screen.ShowPage(show.sid)) MenuItem(tr("Go to the show"), { close(); app.nowPlaying = false; app.open(Screen.ShowPage(show.sid)) }, icon = WebIcons.Stack)
    if (app.platform.canShare && ep.url.startsWith("http"))
        MenuItem(tr("Share…"), { close(); app.platform.share(ep.title + show?.let { " — ${it.name}" }.orEmpty() + "\n" + ep.url) }, icon = WebIcons.Share)
}

/** Plays an episode, or pauses it. It says how long the episode is, or how much of it is left. It follows the player by itself, so the row around it needn't. */
@Composable
fun PlayPill(app: AppState, ep: Episode, list: List<Episode>? = null, modifier: Modifier = Modifier, big: Boolean = false) {
    val all = app.library.progress.collectAsState()
    val p by remember(ep.id) { derivedStateOf { all.value[ep.id] } }
    val currentId by app.currentId.collectAsState()
    val playingNow by app.playingNow.collectAsState()
    val going = currentId == ep.id && playingNow
    val pr = p
    val left = if (pr != null && !pr.done && pr.t > 10 && pr.d > pr.t) pr.d - pr.t else 0L
    Pill(when {
        going -> tr("Playing")
        pr?.done == true -> tr("Played")
        left > 0 -> tr(fmtLength(left) + " left")
        else -> fmtLength(ep.duration).ifBlank { tr("Play") }
    }, if (going) WebIcons.Wave else if (pr?.done == true) WebIcons.Check else WebIcons.Play, filled = going || big, big = big, modifier = modifier, level = if (left > 0 && !going) pr!!.t.toFloat() / pr.d else -1f,
        onClick = { app.playback.play(ep, list) })
}

/** An episode in a list: a tap opens it, a swipe lines it up or marks it as played, and holding it lifts it off with its menu. */
@Composable
internal fun TouchEpisodeRow(app: AppState, ep: Episode, showTitle: String?, list: List<Episode>?, modifier: Modifier) {
    val all = app.library.progress.collectAsState()
    val done by remember(ep.id) { derivedStateOf { all.value[ep.id]?.done == true } }
    val ia = remember { MutableInteractionSource() }
    var more by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    val lang = I18n.lang
    val start = remember(ep, lang) {
        listOf(Swipe(tr("Play next"), WebIcons.PlayNext, Indigo) { app.lineUp(ep, first = true) }, Swipe(tr("Add to Up Next"), WebIcons.PlayLast, Orange) { app.lineUp(ep, first = false) })
    }
    val end = remember(ep, lang, done) { listOf(Swipe(tr(if (done) "Not played" else "Played"), if (done) WebIcons.Swap else WebIcons.Check, Green) { app.markPlayed(ep, !done) }) }
    Box(modifier.fillMaxWidth()) {
        SwipeRow(app, "episode:" + ep.id, start, end, Modifier.padding(horizontal = gutter - 12.dp)) {
            Row(Modifier.fillMaxWidth().menuOnHold(app, 20.dp) { close -> EpisodeMenuItems(app, ep, list, close = close) }.clip(shape)
                .clickable(ia, LocalIndication.current) { app.openEpisode(ep) }.padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 10.dp)) {
                if (showTitle != null) {
                    val sh = remember(ep.sid) { app.library.show(ep.sid) }
                    Artwork(ep.image.ifBlank { sh?.art.orEmpty() }, showTitle, Modifier.padding(end = 14.dp).size(80.dp), corner = 12.dp, small = true, style = if (ep.image.isBlank()) sh?.coverStyle.orEmpty() else "")
                }
                Column(Modifier.weight(1f)) {
                    Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (showTitle != null) Text(showTitle, style = Type.meta, color = look.accent, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(end = 9.dp))
                        if (ep.date > 0) Text(fmtDate(ep.date), style = Type.meta, color = look.text3, maxLines = 1)
                    }
                    Text(ep.title, style = Type.epTitle, color = if (done) look.text2 else look.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, end = 8.dp))
                    if (ep.desc.isNotBlank()) Text(remember(ep.desc) { blurb(ep.desc) }, style = Type.epDesc, color = look.text2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, end = 8.dp).widthIn(max = 720.dp))
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        PlayPill(app, ep, list)
                        Spacer(Modifier.weight(1f))
                        Box {
                            PlainButton(WebIcons.More, tr("More")) { more = true }
                            GlassMenu(more, { more = false }, width = 240.dp) { EpisodeMenuItems(app, ep, list) { more = false } }
                        }
                    }
                }
            }
        }
    }
}

/** Rows in a page's list on a touch screen: two abreast when the page is wide, with a fine line between them that starts [inset] from the margin. */
fun <T> LazyListScope.rows(list: List<T>, two: Boolean, inset: Dp, key: (T) -> Any, row: @Composable (T) -> Unit) {
    if (!two) items(list, key = key, contentType = { "row" }) { x -> Column { row(x); Separator(Modifier.padding(start = gutter + inset, end = gutter)) } }
    else items(list.chunked(2), key = { key(it.first()) }, contentType = { "pair" }) { pair ->
        Column {
            Row { pair.forEach { x -> Box(Modifier.weight(1f).clipToBounds()) { row(x) } }; if (pair.size == 1) Spacer(Modifier.weight(1f)) }
            Separator(Modifier.padding(horizontal = gutter))
        }
    }
}

/** Whether a page is wide enough for its rows to go two abreast. */
val twoAbreast: Boolean @Composable get() = LocalTouch.current && LocalPageWidth.current >= 860.dp

/** An episode that was left part of the way through: a tap carries on with it. */
@Composable
internal fun TouchUpNextCard(app: AppState, ep: Episode) {
    val show = remember(ep.sid) { app.library.show(ep.sid) }
    val name = show?.name ?: ep.title
    val ia = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(24.dp)
    val hue = remember(name) { hueOf(name) }
    val dark = look.dark
    val more = 64.dp * (LocalDensity.current.fontScale - 1f).coerceIn(0f, 1f)        // larger text needs a larger card
    Row(Modifier.padding(horizontal = 6.dp).width(minOf(340.dp + more, LocalPageWidth.current - gutter * 2)).height(136.dp + more).pressable(ia).menuOnHold(app, 24.dp) { close -> EpisodeMenuItems(app, ep, close = close) }
        .clip(shape).background(Brush.linearGradient(listOf(Color.hsl(hue, 0.42f, if (dark) 0.25f else 0.92f), Color.hsl((hue + 34f) % 360f, 0.36f, if (dark) 0.18f else 0.88f))))
        .clickable(ia, null) { app.playback.listen(ep) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(ep.image.ifBlank { show?.art.orEmpty() }, name, Modifier.size(108.dp + more / 2), corner = 14.dp, style = if (ep.image.isBlank()) show?.coverStyle.orEmpty() else "")
        Column(Modifier.fillMaxHeight().padding(start = 14.dp)) {
            Text(name, style = Type.meta, color = look.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(ep.title, style = Type.cardTitle, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.weight(1f))
            PlayPill(app, ep)
        }
    }
}

/** A show in a grid: hold it for its menu. */
@Composable
internal fun TouchShowTile(app: AppState, s: Show, modifier: Modifier = Modifier) {
    val ia = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(20.dp)
    Column(modifier.pressable(ia).menuOnHold(app, 20.dp) { close -> ShowMenuItems(app, s, close = close) }.clip(shape).hoverFill(ia, shape, look.fill.copy(alpha = 0.5f))
        .clickable(ia, null) { app.open(Screen.ShowPage(s.sid)) }.padding(6.dp)) {
        ShowArt(s, Modifier.fillMaxWidth().aspectRatio(1f), corner = 16.dp)
        Text(s.name, style = Type.cardTitle, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 9.dp))
        val sub = when (s.status) { "pending" -> tr("Finding feed…"); "missing" -> tr("Not found automatically"); else -> s.author }
        Text(sub, style = Type.cardSub, color = look.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 4.dp))
    }
}
