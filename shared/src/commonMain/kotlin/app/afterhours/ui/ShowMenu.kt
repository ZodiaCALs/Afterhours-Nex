package app.afterhours.ui

import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.afterhours.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The sidebar's shows: pinned first, then the listener's groups, then the rest. Hold and drag to put them in order; right-click,
 * or on a touch screen just hold, for more. [before] goes above them in the same list.
 */
@Composable
fun ShowList(app: AppState, shows: List<Show>, current: Screen, modifier: Modifier, before: LazyListScope.() -> Unit = {}) {
    val touch = LocalTouch.current
    val row = if (touch) 44.dp else 34.dp
    val bySid = remember(shows) { shows.associateBy { it.sid } }
    val list = rememberLazyListState()
    var arranged by remember { mutableStateOf(shows) }
    var order by remember { mutableStateOf(sectionsOf(shows)) }
    val carrying = rememberCarrying(list, part = { sid -> order.firstOrNull { sid in it.second }?.second.orEmpty() }) { sid, i, j ->
        order = order.map { (label, sids) -> label to if (sid in sids) sids.toMutableList().apply { add(j, removeAt(i)) } else sids }
    }
    if (arranged !== shows && carrying.key == null) { arranged = shows; order = sectionsOf(shows) }       // news about a show doesn't disturb one being moved

    val band = rememberOverscrollEffect()
    LazyColumn(modifier.stretchy(band, list), list, flingBehavior = gliding(), overscrollEffect = band, contentPadding = PaddingValues(bottom = if (touch) 12.dp else 0.dp)) {
        before()
        order.forEachIndexed { si, (label, sids) ->
            if (label.isNotEmpty()) item(key = "h:$si:$label") {
                Text(label, style = Type.navHead, color = look.text3, modifier = Modifier.animateItem().semantics { heading() }
                    .padding(start = if (touch) 20.dp else 10.dp, top = 12.dp, bottom = 4.dp))
            }
            items(sids, key = { it }, contentType = { "show" }) { sid ->
                val s = bySid[sid] ?: return@items
                val held = carrying.key == sid
                val place = Modifier.animateItem(placementSpec = if (held) null else spring(dampingRatio = 0.82f, stiffness = 420f)).fillMaxWidth().height(row)
                val start = { carrying.start(sid) }
                val drag = { dy: Float -> carrying.drag(dy) }
                val end = { carrying.end(); app.library.reorder(order.flatMap { it.second }) }
                val on = (current as? Screen.ShowPage)?.sid == s.sid
                if (touch) TouchShowRow(app, s, on, held, carrying.away, place, start, drag, end) else ShowRow(app, s, on, held, carrying.away, place, start, drag, end)
            }
        }
    }
}

private fun sectionsOf(shows: List<Show>): List<Pair<String, List<String>>> {
    val pinned = shows.filter { it.pinned }
    val rest = shows.filterNot { it.pinned }
    val groups = rest.filter { it.group.isNotBlank() }.groupBy { it.group }
    val loose = rest.filter { it.group.isBlank() }
    return buildList {
        if (pinned.isNotEmpty()) add(tr("Pinned") to pinned.map { it.sid })
        groups.forEach { (g, list) -> add(g to list.map { it.sid }) }
        if (loose.isNotEmpty()) add((if (pinned.isNotEmpty() || groups.isNotEmpty()) tr("Shows") else "") to loose.map { it.sid })
    }
}

@Composable
private fun ShowRow(app: AppState, s: Show, on: Boolean, held: Boolean, away: State<Float>, modifier: Modifier, onDragStart: () -> Unit, onDrag: (Float) -> Unit, onDragEnd: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var menuAt by remember { mutableStateOf<IntOffset?>(null) }
    val ia = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(8.dp)
    val start by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    Box(modifier.carried(held, away, shape)
        .pointerInput(s.sid) { detectDragGesturesAfterLongPress(onDragStart = { start() }, onDragEnd = { end() }, onDragCancel = { end() }) { change, amount -> change.consume(); drag(amount.y) } }
        .rightClick { menuAt = IntOffset(it.x.roundToInt(), it.y.roundToInt()); menu = true }) {
        Row(Modifier.fillMaxSize().padding(vertical = 0.5.dp).clip(shape).background(if (on || held) look.fill2 else Color.Transparent)
            .hoverFill(ia, shape, look.fill).clickable(ia, null) { app.show(Screen.ShowPage(s.sid)) }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ShowArt(s, Modifier.size(24.dp), corner = 6.dp, shadow = false)
            Spacer(Modifier.width(10.dp))
            Text(s.name, style = Type.nav.copy(fontWeight = FontWeight.Normal), color = if (s.status == "ready") look.text else look.text2,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (s.pinned) Icon(WebIcons.Pin, contentDescription = tr("Pinned"), tint = look.text3, modifier = Modifier.size(14.dp))
        }
        ShowMenu(app, s, menu, menuAt) { menu = false }
    }
}

/** A show in the sidebar of a tablet: holding it lifts it off with its menu, and dragging it from there puts it somewhere else in the list. */
@Composable
private fun TouchShowRow(app: AppState, s: Show, on: Boolean, held: Boolean, away: State<Float>, modifier: Modifier, onDragStart: () -> Unit, onDrag: (Float) -> Unit, onDragEnd: () -> Unit) {
    val lifter = rememberLifter(app)
    val haptics = LocalHapticFeedback.current
    val ia = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(13.dp)
    val far = with(LocalDensity.current) { 12.dp.toPx() }
    val pull = remember { floatArrayOf(0f) }
    var moving by remember { mutableStateOf(false) }
    fun menu(at: Offset? = null) = lifter.open(corner = 13.dp, at = at) { close -> ShowMenuItems(app, s, close = close) }
    Box(modifier.padding(horizontal = 10.dp).carried(held, away, shape).hold(onHold = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        pull[0] = 0f; moving = false
        menu()
    }, onMove = { _, dy ->
        pull[0] += dy
        if (moving) onDrag(dy)
        else if (abs(pull[0]) > far) { moving = true; app.menu?.letGo(); onDragStart(); onDrag(pull[0]) }
    }, onDrop = { if (moving) { moving = false; onDragEnd() } }).rightClick { menu(it) }.semantics { onLongClick(tr("More")) { menu(); true } }) {
        Row(Modifier.fillMaxSize().pressable(ia, 0.98f).liftable(lifter).clip(shape).background(if (held) look.pop else if (on) look.fill2 else Color.Transparent).hoverFill(ia, shape, look.fill)
            .selectable(on, ia, null, role = Role.Tab) { app.show(Screen.ShowPage(s.sid)) }.padding(start = 8.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            ShowArt(s, Modifier.size(32.dp), corner = 7.dp, shadow = false, small = true)
            Text(s.name, style = Type.nav.copy(fontWeight = FontWeight.Normal), color = if (s.status == "ready") look.text else look.text2,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 11.dp))
            if (s.pinned) Icon(WebIcons.Pin, contentDescription = tr("Pinned"), tint = look.text3, modifier = Modifier.padding(start = 8.dp).size(15.dp))
        }
    }
}

/** A show's menu on a computer: a right-click in the sidebar, or on a Library tile. */
@Composable
fun ShowMenu(app: AppState, s: Show, expanded: Boolean, at: IntOffset? = null, onDismiss: () -> Unit) = GlassMenu(expanded, onDismiss, at = at) { ShowMenuItems(app, s, close = onDismiss) }

/** What can be done with a show: from anywhere, or from its own [page]. Anything that needs an answer first is asked by [ShowQuestions]. */
@Composable
fun ShowMenuItems(app: AppState, s: Show, page: Boolean = false, close: () -> Unit) {
    fun ask(what: String) { close(); app.asking = what to s.sid }
    if (page) {
        if (s.source != "local") {
            MenuItem(tr("Check for new episodes"), { close(); app.scope.launch { app.say(tr(app.library.refreshNow(s.sid) ?: "This show is up to date.")) } }, icon = WebIcons.Refresh)
            MenuItem(tr("Change source…"), { ask("source") }, icon = WebIcons.Swap)
        }
        val site = s.link.ifBlank { s.pageUrl }
        if (site.startsWith("http")) MenuItem(tr("Website"), { close(); app.platform.openUrl(site) }, icon = WebIcons.Link)
        if (app.platform.canOpenWindow) MenuItem(tr("Open in a new window"), { close(); app.platform.openWindow(s.sid) }, icon = WebIcons.Window)
        MenuRule()
    } else if (LocalTouch.current) {
        val newest = remember(s.sid) { app.library.episodes.value[s.sid]?.firstOrNull() }
        if (newest != null) MenuItem(tr("Play the latest episode"), { close(); app.playback.listen(newest, app.library.sorted(s.sid)) }, icon = WebIcons.Play)
        if (app.platform.canOpenWindow) MenuItem(tr("Open in a new window"), { close(); app.platform.openWindow(s.sid) }, icon = WebIcons.Window)
        val address = s.link.ifBlank { s.pageUrl }.ifBlank { s.feedUrl }
        if (app.platform.canShare && address.startsWith("http")) MenuItem(tr("Share…"), { close(); app.platform.share("${s.name}\n$address") }, icon = WebIcons.Share)
        MenuRule()
    }
    MenuItem(tr("Rename…"), { ask("rename") }, icon = WebIcons.Edit)
    MenuItem(tr("Change cover…"), { ask("cover") }, icon = WebIcons.Image)
    MenuItem(tr(if (s.pinned) "Unpin" else "Pin to top"), { close(); app.library.setPinned(s.sid, !s.pinned) }, icon = WebIcons.Pin)
    MenuItem(tr("Move to group…"), { ask("group") }, icon = WebIcons.Folder)
    MenuRule()
    MenuItem(tr("Remove…"), { ask("remove") }, danger = true, icon = WebIcons.Trash)
}

/** Asks what a show's menu, or its page, needs to know: a name, a cover, a group, a new source, or whether it should really go. */
@Composable
fun ShowQuestions(app: AppState) {
    val (what, sid) = app.asking ?: return
    val shows by app.library.shows.collectAsState()
    val s = shows.firstOrNull { it.sid == sid }
    val done = { app.asking = null }
    if (s == null) { LaunchedEffect(Unit) { done() }; return }
    key(what, sid) {
        when (what) {
            "cover" -> CoverSheet(app, s, done)
            "source" -> SourceQuestion(app, s, done)
            "rename" -> {
                var name by remember { mutableStateOf(s.name) }
                val save = { app.library.rename(s.sid, name); done() }
                Question(app, tr("Rename show"), tr("Rename"), save, done) {
                    SearchBox(name, { name = it }, s.title, onSubmit = save, modifier = Modifier.fillMaxWidth(), icon = null, height = 38.dp, focus = true)
                    Text(tr("Leave it empty to use the show’s own name."), style = Type.cardSub, color = look.text2, modifier = Modifier.padding(top = 8.dp))
                }
            }
            "group" -> {
                val groups = remember { app.library.shows.value.map { it.group }.filter { it.isNotBlank() }.distinct() }
                var g by remember { mutableStateOf(s.group) }
                val save = { app.library.setGroup(s.sid, g); done() }
                Question(app, tr("Move to group"), tr("Move"), save, done, also = if (s.group.isBlank()) null else tr("No group") to { app.library.setGroup(s.sid, ""); done() }) {
                    SearchBox(g, { g = it }, tr("Group name, such as Commute"), onSubmit = save, modifier = Modifier.fillMaxWidth(), icon = null, height = 38.dp, focus = groups.isEmpty())
                    if (groups.isNotEmpty()) LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(groups) { name -> Chip(name, g == name) { g = name } } }
                }
            }
            "remove" -> Question(app, tr("Remove “${s.name}” from your library?"), tr("Remove"), { done(); app.removeShow(s) }, done, danger = true)
        }
    }
}

/** Takes a show off the shelf, closing its page first, with a way to bring it back. */
private fun AppState.removeShow(s: Show) {
    val here = (screen as? Screen.ShowPage)?.sid == s.sid
    if (here) closePage()
    scope.launch {
        if (here && platform.touch) delay(420)       // once its page has slid away, so nobody sees it empty itself
        library.remove(s.sid)
        sayUndo(tr("Removed ${s.name}.")) { library.undoRemove()?.let { say(tr("${it.name} is back.")) } }
    }
}

/** Points a show at another feed or website. */
@Composable
private fun SourceQuestion(app: AppState, s: Show, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val good = url.trim().startsWith("http")
    val save = {
        if (good && !working) {
            working = true; problem = ""
            scope.launch {
                val err = app.library.changeSource(s.sid, url.trim())
                working = false
                if (err == null) { onDone(); app.say(tr("${s.title} now has a new source.")) } else problem = tr(err)
            }
        }
    }
    Question(app, tr("Change source"), tr(if (working) "Checking…" else "Use this source"), save, onDone, enabled = good, busy = working) {
        SearchBox(url, { url = it; problem = "" }, tr("RSS feed or website address"), onSubmit = save, modifier = Modifier.fillMaxWidth(), icon = null, height = 38.dp, focus = true)
        if (problem.isNotEmpty()) Problem(problem)
        else Text(tr("Paste the show’s RSS feed or website. If there isn’t a feed, Afterhours looks through the website for episodes."), style = Type.cardSub, color = look.text2, modifier = Modifier.padding(top = 10.dp))
    }
}

/** Change a show's cover: upload an image, or design one with its own words, a gradient and a typeface. */
@Composable
private fun CoverSheet(app: AppState, s: Show, onDone: () -> Unit) {
    val touch = LocalTouch.current
    val now = remember { Design.parse(s.coverStyle) }
    var words by remember { mutableStateOf(now?.text ?: s.name) }
    var gradient by remember { mutableStateOf(now?.gradient ?: 0) }
    var serif by remember { mutableStateOf(now?.serif ?: true) }
    val design = Design(gradient, serif, words).toString()
    val upload = {
        app.withFile {
            val f = app.platform.openFile(listOf("png", "jpg", "jpeg", "webp")) ?: return@withFile
            val ext = f.name.substringAfterLast('.', "png").lowercase()
            val uri = app.platform.saveImage("cover-${s.sid.filter { it.isLetterOrDigit() }}-${Clock.now()}.$ext", f.bytes)
            if (uri == null) app.say(tr("Couldn’t save that image.")) else { app.library.setCover(s.sid, uri); onDone() }
        }
    }
    Sheet(app, tr("Cover"), tr("Use this design"), { app.library.setCoverStyle(s.sid, design); onDone() }, onDone) {
        val faces = @Composable {
            Chip(tr("Serif"), serif) { serif = true }
            Chip(tr("Sans"), !serif) { serif = false }
        }
        if (touch) {
            Artwork("", words, Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp, bottom = 22.dp).size(200.dp), corner = 18.dp, style = design)
            SearchBox(words, { words = it }, tr("Words on the cover"), onSubmit = {}, modifier = Modifier.fillMaxWidth(), icon = null)
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { faces() }
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork("", words, Modifier.size(120.dp), corner = 14.dp, style = design)
            Column(Modifier.padding(start = 16.dp)) {
                SearchBox(words, { words = it }, tr("Words on the cover"), onSubmit = {}, modifier = Modifier.width(220.dp), icon = null, height = 36.dp)
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { faces() }
            }
        }
        FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DESIGNS.forEachIndexed { i, colors ->
                Box(Modifier.size(if (touch) 44.dp else 30.dp).clip(CircleShape).background(Brush.linearGradient(colors))
                    .border(if (i == gradient) 2.5.dp else 0.7.dp, if (i == gradient) look.text else look.sep, CircleShape)
                    .selectable(i == gradient, role = Role.RadioButton) { gradient = i }.semantics { contentDescription = tr("Colours") + " ${i + 1}" })
            }
        }
        FlowRow(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(tr("Upload an image…"), WebIcons.Import, filled = false, onClick = upload)
            if (s.cover.isNotBlank() || s.coverStyle.isNotBlank()) Pill(tr("Use the show’s own cover"), null, filled = false, onClick = { app.library.resetCover(s.sid); onDone() })
        }
    }
}
