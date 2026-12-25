package app.afterhours.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.afterhours.core.*
import kotlinx.coroutines.launch

// A show's page, and an episode's, on tablets and phones: the cover out on its own colour, which goes on behind the bar and
// the sidebar, and everything else below it.

/** The top of a page about something with a cover: beside it on a tablet, under it and in the middle on a phone. [cover] gets its size from here. */
@Composable
private fun PageHero(name: String, cover: @Composable (Modifier) -> Unit, words: @Composable ColumnScope.(middle: Boolean) -> Unit) {
    val head = LocalHead.current
    val top = LocalTopSpace.current
    val hue = remember(name) { hueOf(name) }
    val tint = Color.hsl(hue, 0.5f, if (look.dark) 0.25f else 0.85f)
    val room = Modifier.fillMaxWidth().onPlaced { head?.header = it }.wash(tint, look.bg).padding(start = gutter, end = gutter, top = top + 6.dp, bottom = 6.dp)
    if (LocalCompact.current) Column(room, horizontalAlignment = Alignment.CenterHorizontally) {
        cover(Modifier.size(minOf(210.dp, LocalPageWidth.current * 0.56f)))
        Spacer(Modifier.height(18.dp))
        words(true)
    } else Row(room, verticalAlignment = Alignment.CenterVertically) {
        cover(Modifier.size(minOf(240.dp, LocalPageWidth.current * 0.3f)))
        Column(Modifier.padding(start = 30.dp).weight(1f)) { words(false) }
    }
}

/** The big title in the header. It tells the bar when it goes through there, and when it's out of the way of the small one. */
@Composable
private fun HeroTitle(text: String, middle: Boolean, size: Float) {
    val head = LocalHead.current
    val past = with(LocalDensity.current) { (LocalTopSpace.current - BAR / 2 - 7.dp).toPx() }                     // where the small one starts, near enough
    var cut by remember(text) { mutableStateOf(false) }
    Text(text, color = look.text, maxLines = 4, overflow = TextOverflow.Ellipsis, textAlign = if (middle) TextAlign.Center else TextAlign.Start, onTextLayout = { if (it.hasVisualOverflow) cut = true },
        style = Type.pageTitle.copy(fontSize = (if (middle) size - 8f else size).sp, lineHeight = (if (middle) size - 3f else size + 5f).sp).unspaced(middle && cut),
        modifier = Modifier.onPlaced { c ->
            val h = head?.header?.takeIf { it.isAttached } ?: return@onPlaced
            head.tall = c.size.height.toFloat(); head.fold = h.localPositionOf(c, Offset(0f, head.tall)).y - past
        }.padding(top = 3.dp).semantics { heading() })
}

/** For text in the middle of the page that may end in "…". Android 9 to 14 put such a line off to one side, by the letter spacing of everything they leave out; so there it has none. */
private fun TextStyle.unspaced(yes: Boolean) = if (yes) copy(letterSpacing = 0.sp) else this

/** Text that shows a few lines, and the rest of them after a tap. */
@Composable
private fun Shortened(text: String, middle: Boolean) {
    var open by remember(text) { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    Text(text, style = Type.epDesc.unspaced(middle), color = look.text2, maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis, textAlign = if (middle) TextAlign.Center else TextAlign.Start,
        onTextLayout = { if (!open) cut = it.hasVisualOverflow },
        modifier = Modifier.padding(top = 10.dp).widthIn(max = 640.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = cut || open, onClickLabel = tr(if (open) "Show less" else "Show more")) { open = !open })
}

/** A show on the shelf: its cover and what it's about, then its episodes. Pulling the page down looks for new ones. */
@Composable
internal fun TouchShowPage(app: AppState, show: Show, list: List<Episode>, loading: Boolean, note: Pair<String, Color>?) {
    val settings by app.library.settings.collectAsState()
    val scope = rememberCoroutineScope()
    var more by remember { mutableStateOf(false) }
    val site = show.link.ifBlank { show.pageUrl }
    val address = site.ifBlank { show.feedUrl }
    val category = remember(show.preset) { Catalog.data.presets.firstOrNull { it.key == show.preset }?.cat?.let { c -> Catalog.data.categories.firstOrNull { it.id == c }?.label } }
    val newest = if (settings.sort == "oldest") list.lastOrNull() else list.firstOrNull()
    val refresh: suspend () -> Unit = { if (show.status != "ready") app.library.retryMissing() else app.library.refreshNow(show.sid)?.let { app.say(tr(it)) } }
    PageTop(show.name, hero = true) {
        if (app.platform.canShare && address.startsWith("http")) BarButton(WebIcons.Share, tr("Share")) { app.platform.share("${show.name}\n$address") }
        Box {
            BarButton(WebIcons.More, tr("More")) { more = true }
            GlassMenu(more, { more = false }, width = 250.dp) { ShowMenuItems(app, show, page = true) { more = false } }
        }
    }
    PageList(hero = true, onRefresh = if (show.source == "local") null else refresh) {
        item(key = "hero") {
            PageHero(show.title, { m -> ShowArt(show, m, corner = 20.dp, shadow = true) }) { middle ->
                if (category != null) Text(tr(category), style = Type.meta, color = look.text2)
                HeroTitle(show.name, middle, 38f)
                val dark = look.dark
                val hue = remember(show.title) { hueOf(show.title) }
                if (show.author.isNotBlank()) Text(show.author, style = Type.headline, color = Color.hsl(hue, if (dark) 0.82f else 0.6f, if (dark) 0.76f else 0.36f), textAlign = if (middle) TextAlign.Center else TextAlign.Start,
                    modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = site.startsWith("http")) { app.platform.openUrl(site) })
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (newest != null) Pill(tr("Latest episode"), WebIcons.Play, filled = true, big = true, onClick = { app.playback.listen(newest) })
                    if (show.source == "local") Pill(tr("Import audio"), WebIcons.Plus, filled = false, big = true, onClick = {
                        app.scope.launch { app.takeAudio(app.platform.openAudio()) }
                    })
                    if (show.status == "missing") Pill(tr("Change source"), WebIcons.Swap, filled = true, big = true, onClick = { app.asking = "source" to show.sid })
                }
                if (show.description.isNotBlank()) Shortened(show.description, middle)
            }
        }
        if (loading && list.isEmpty()) item(key = "busy") {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Busy(24.dp, 0.dp)
                Text(tr(if (show.source == "web") "Looking through the show’s website…" else "Finding this show’s feed…"), style = Type.sectionSub, color = look.text2)
            }
        } else if (note != null) item(key = "note") { Text(note.first, style = Type.sectionSub, color = note.second, modifier = Modifier.padding(horizontal = gutter, vertical = 12.dp).widthIn(max = 720.dp)) }
        if (list.isNotEmpty()) item(key = "episodes") {
            SectionTitle(tr("Episodes"), null) {
                val ia = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                Row(Modifier.pressable(ia).height(36.dp).glass(CircleShape).clickable(ia, null) { app.library.updateSettings { it.copy(sort = if (it.sort == "oldest") "newest" else "oldest") } }.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(WebIcons.Sort, contentDescription = null, tint = look.text, modifier = Modifier.padding(end = 6.dp).size(17.dp))
                    Text(tr(if (settings.sort == "oldest") "Oldest first" else "Newest first"), style = Type.pill, color = look.text)
                }
            }
        }
        rows(list, two = false, inset = 0.dp, key = { it.id }) { ep -> EpisodeRow(app, ep) }
    }
}

/** A show that isn't on the shelf yet: its episodes play from here, and Add puts it there. Pulling the page down looks at its feed again. */
@Composable
internal fun TouchPreviewPage(app: AppState, title: String, image: String, info: FeedInfo?, error: String?, onShelf: Show?, adding: Boolean, onAdd: () -> Unit, onRefresh: suspend () -> Unit) {
    PageTop(title, hero = true)
    PageList(hero = true, onRefresh = onRefresh) {
        item(key = "hero") {
            PageHero(title, { m -> Artwork(image, title, m, corner = 20.dp, shadow = true) }) { middle ->
                Text(tr("Preview"), style = Type.meta, color = look.accent)
                HeroTitle(title, middle, 36f)
                info?.author?.takeIf { it.isNotBlank() }?.let { Text(it, style = Type.headline, color = look.text2, textAlign = if (middle) TextAlign.Center else TextAlign.Start, modifier = Modifier.padding(top = 4.dp)) }
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onShelf != null) Pill(tr("Open"), WebIcons.Stack, filled = true, big = true, onClick = { app.swap(Screen.ShowPage(onShelf.sid)) })
                    else Pill(tr(if (adding) "Adding…" else "Add to library"), WebIcons.Plus, filled = true, big = true, onClick = onAdd)
                }
                info?.description?.takeIf { it.isNotBlank() }?.let { Shortened(it, middle) }
            }
        }
        when {
            error != null -> item(key = "error") { Text(error, style = Type.body, color = Color(0xFFE5484D), modifier = Modifier.padding(horizontal = gutter, vertical = 16.dp)) }
            info == null -> item(key = "busy") { Busy(24.dp) }
            else -> {
                item(key = "episodes") { SectionTitle(tr("Episodes"), tr("Play any of them before you decide.")) }
                rows(info.episodes, two = false, inset = 0.dp, key = { it.id }) { ep -> EpisodeRow(app, ep, list = info.episodes) }
            }
        }
    }
}

/** An episode's own page: its cover, what it's called, Play, and its notes. */
@Composable
internal fun TouchEpisodePage(app: AppState, ep: Episode, showName: String, openShow: (() -> Unit)?) {
    var more by remember { mutableStateOf(false) }
    val show = remember(ep.sid) { app.library.show(ep.sid) }
    val name = showName.ifBlank { ep.title }
    PageTop(ep.title, hero = true) {
        Box {
            BarButton(WebIcons.More, tr("More")) { more = true }
            GlassMenu(more, { more = false }, width = 250.dp) { EpisodeMenuItems(app, ep, listOf(ep).takeIf { show == null }) { more = false } }
        }
    }
    PageList(hero = true) {
        item(key = "hero") {
            PageHero(name, { m -> EpisodeArt(ep, show, m, corner = 20.dp, shadow = true, name = name) }) { middle ->
                val facts = listOf(if (ep.date > 0) fmtDate(ep.date) else "", fmtLength(ep.duration)).filter { it.isNotBlank() }.joinToString(" · ")
                if (facts.isNotBlank()) Text(facts, style = Type.meta, color = look.text2)
                HeroTitle(ep.title, middle, 30f)
                if (showName.isNotBlank()) Row(Modifier.padding(top = 5.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = openShow != null) { openShow?.invoke() }, verticalAlignment = Alignment.CenterVertically) {
                    Text(showName, style = Type.headline, color = look.accent, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (openShow != null) Icon(WebIcons.Chevright, contentDescription = null, tint = look.accent.copy(alpha = 0.6f), modifier = Modifier.padding(start = 3.dp, end = 4.dp).size(15.dp))
                }
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { PlayPill(app, ep, listOf(ep).takeIf { show == null }, big = true) }
            }
        }
        if (ep.desc.isNotBlank()) item(key = "notes") {
            Column(Modifier.padding(horizontal = gutter).widthIn(max = 760.dp)) {
                Spacer(Modifier.height(18.dp))
                SelectionContainer { Text(linked(app, ep, look.accent), style = Type.body.copy(lineHeight = 26.sp), color = look.text) }
            }
        }
    }
}

private val ADDRESS = Regex("""https?://[^\s<>"“”）)\]]+[^\s<>"“”）)\].,;:!?。，；：！？]""")
private val TIME = Regex("""(?<![\d:.])(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?![\d:])""")

/** An episode's notes, with the web addresses in them to tap, and the times, which play it from there. */
@Composable
internal fun linked(app: AppState, ep: Episode, color: Color): AnnotatedString = remember(ep.id, ep.desc, color) {
    val style = TextLinkStyles(SpanStyle(color = color, fontWeight = FontWeight.Medium))
    val spots = ADDRESS.findAll(ep.desc).map { m -> m.range to (LinkAnnotation.Url(m.value, style) as LinkAnnotation) }.toMutableList()
    for (m in TIME.findAll(ep.desc)) {
        val (h, min, s) = m.destructured
        val at = ((h.toIntOrNull() ?: 0) * 3600L + min.toInt() * 60L + s.toInt())
        if (s.toInt() > 59 || ep.duration > 0 && at >= ep.duration || spots.any { m.range.first in it.first }) continue
        spots.add(m.range to LinkAnnotation.Clickable("t$at", style) { app.playback.listen(ep); app.playback.seek(at * 1000) })
    }
    spots.sortBy { it.first.first }
    buildAnnotatedString {
        var from = 0
        for ((range, link) in spots) {
            append(ep.desc.substring(from, range.first))
            withLink(link) { append(ep.desc.substring(range)) }
            from = range.last + 1
        }
        append(ep.desc.substring(from))
    }
}
