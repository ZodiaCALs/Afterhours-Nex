package app.afterhours.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.afterhours.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
private fun bottomPadding() = PaddingValues(bottom = 32.dp + LocalBottomSpace.current)

@Composable
fun HomeScreen(app: AppState) {
    val touch = LocalTouch.current
    val shows by app.library.shows.collectAsState()
    val setup by app.library.setup.collectAsState()
    val complete by app.library.complete.collectAsState()
    val upNext by app.library.upNext.collectAsState()
    val latest by app.library.latest.collectAsState()
    val picks = remember(shows) { Catalog.data.extras.filter { p -> shows.none { it.preset == p.key || it.title.equals(p.title, ignoreCase = true) } }.take(14) }
    val hour = (((Clock.now() + Clock.utcOffsetMinutes() * 60_000L) / 3_600_000L) % 24).toInt()
    val greeting = when { hour < 5 -> tr("Up late"); hour < 12 -> tr("Good morning"); hour < 18 -> tr("Good afternoon"); else -> tr("Good evening") }
    val compact = LocalCompact.current
    val two = twoAbreast
    val update by app.update.collectAsState()
    PageTop(tr("Listen Now")) { if (LocalRoom.current != Room.Wide) BarButton(WebIcons.Gear, tr("Settings")) { app.tab(Screen.Prefs) } }
    PageList(onRefresh = { app.library.refreshEvery(force = true) }) {
        item(key = "title") { PageTitle(tr("Listen Now"), tr("$greeting. Here’s what’s new on your shelf.")) }
        update?.let { r ->
            item(key = "update") {
                InfoCard(Modifier.padding(top = 14.dp)) {
                    Text(tr("AfterhoursNex ${r.version} is available"), style = Type.epTitle, color = look.text)
                    Text(tr("A new release is on GitHub."), style = Type.cardSub, color = look.text2, modifier = Modifier.padding(top = 4.dp))
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill(tr("Download"), WebIcons.Export, filled = true, onClick = { app.platform.openUrl(r.download) })
                        Pill(tr("What’s new"), null, filled = false, onClick = { app.platform.openUrl(r.page) })
                        Pill(tr("Not now"), null, filled = false, onClick = { app.skipUpdate() })
                    }
                }
            }
        }
        if (compact && !touch) item {
            Row(Modifier.padding(start = gutter, top = 14.dp)) { RoundButton(WebIcons.Gear, tr("Settings"), { app.tab(Screen.Prefs) }, size = 38.dp) }
        }
        if (setup.running) item(key = "setup") {
            InfoCard(Modifier.padding(top = 14.dp)) {
                Text(tr("Setting up your shelf"), style = Type.epTitle, color = look.text)
                Text(tr("Finding the ${setup.total} shows from your poster. ${setup.done} of ${setup.total} ready. Apple’s directory is queried gently, so this takes about a minute the first time."),
                    style = Type.epDesc, color = look.text2, modifier = Modifier.padding(vertical = 8.dp))
                LinearProgressIndicator(progress = { if (setup.total > 0) setup.done.toFloat() / setup.total else 0f }, modifier = Modifier.fillMaxWidth().clip(CircleShape),
                    color = look.accent, trackColor = look.fill2)
                if (setup.note.isNotBlank()) Text(tr(setup.note), style = Type.cardSub, color = look.text2, modifier = Modifier.padding(top = 8.dp))
            }
        }
        if (upNext.isNotEmpty()) item(key = "upnext") {
            CardRow(tr("Up Next"), tr("Pick up where you left off."), first = upNext.first().id) {
                items(upNext, key = { it.id }) { ep -> if (touch) Box(Modifier.animateItem()) { TouchUpNextCard(app, ep) } else UpNextCard(app, ep) }
            }
        }
        item(key = "latest") { SectionTitle(tr("Latest episodes"), tr("New from the shows on your shelf.")) }
        if (latest.isEmpty() && complete) item(key = "none") {
            Text(tr(if (shows.any { it.status == "pending" }) "Gathering the latest episodes…" else "No episodes yet. Open a show to load it."),
                Modifier.padding(horizontal = gutter, vertical = 8.dp), style = Type.body, color = look.text2)
        }
        if (touch) rows(latest, two, inset = 94.dp, key = { it.id }) { ep -> EpisodeRow(app, ep, showTitle = app.library.show(ep.sid)?.name, list = latest) }
        else items(latest, key = { it.id }) { ep -> EpisodeRow(app, ep, showTitle = app.library.show(ep.sid)?.name, list = latest, modifier = Modifier.animateItem()) }
        if (picks.isNotEmpty()) item(key = "picks") {
            CardRow(tr("Picked for you"), tr("Related shows that sit well next to your shelf."), onSeeAll = { app.tab(Screen.Discover) }) {
                items(picks, key = { it.key }) { pick -> PickCard(app, pick, shows) }
            }
        }
    }
}

@Composable
private fun UpNextCard(app: AppState, ep: Episode) {
    val show = app.library.show(ep.sid)
    val all = app.library.progress.collectAsState()
    val p by remember(ep.id) { derivedStateOf { all.value[ep.id] } }
    val ia = remember { MutableInteractionSource() }
    Column(Modifier.width(174.dp).pressable(ia).clip(RoundedCornerShape(12.dp)).hoverFill(ia, RoundedCornerShape(12.dp), look.fill.copy(alpha = 0.5f))
        .clickable(ia, null) { app.playback.play(ep) }.padding(6.dp)) {
        Artwork(ep.image.ifBlank { show?.art.orEmpty() }, show?.name ?: ep.title, Modifier.fillMaxWidth().aspectRatio(1f), corner = 10.dp)
        val pr = p
        if (pr != null && pr.d > 0) {
            Box(Modifier.padding(top = 9.dp).fillMaxWidth().height(3.dp).clip(CircleShape).background(look.fill2)) {
                Box(Modifier.fillMaxWidth((pr.t.toFloat() / pr.d).coerceIn(0f, 1f)).fillMaxHeight().background(look.accent))
            }
        }
        Text(ep.title, style = Type.cardTitle, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(show?.name.orEmpty(), style = Type.cardSub, color = look.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
fun DiscoverScreen(app: AppState) {
    val shows by app.library.shows.collectAsState()
    var cat by rememberSaveable { mutableStateOf("") }
    val compact = LocalCompact.current
    val cols = if (LocalTouch.current) ((LocalPageWidth.current - gutter * 2) / 184.dp).toInt().coerceAtLeast(2) else if (compact) 2 else 5
    val cats = Catalog.data.categories
    val all = remember { Catalog.data.extras + Catalog.data.presets }
    val liked = remember(shows) { cats.filter { c -> shows.any { s -> Catalog.data.presets.any { it.key == s.preset && it.cat == c.id } } }.map { it.id }.toSet() }
    PageTop(tr("Discover"))
    PageList {
        item { PageTitle(tr("Discover"), tr("Related shows, picked around what you love.")) }
        item {
            ChipRow(Modifier.padding(top = if (LocalTouch.current) 10.dp else 18.dp, bottom = 6.dp)) {
                item { Chip(tr("For you"), cat == "") { cat = "" } }
                items(cats, key = { it.id }) { c -> Chip(tr(c.label), cat == c.id) { cat = c.id } }
            }
        }
        if (cat == "") {
            item { Hero(shows, compact) }
            for (c in cats.sortedByDescending { it.id in liked }) {
                val picks = all.filter { it.cat == c.id }
                if (picks.isEmpty()) continue
                item(key = "row-" + c.id) {
                    if (c.id in liked) CardRow(tr("Because you like ${c.label}"), tr("From the interests you told me about."), onSeeAll = { cat = c.id }) {
                        items(picks, key = { it.key }) { pick -> PickCard(app, pick, shows) }
                    } else CardRow(tr("More ${c.label}"), null, onSeeAll = { cat = c.id }) {
                        items(picks, key = { it.key }) { pick -> PickCard(app, pick, shows) }
                    }
                }
            }
        } else {
            val picks = all.filter { it.cat == cat }
            item { SectionTitle(tr(cats.firstOrNull { it.id == cat }?.label.orEmpty()), null) }
            items(picks.chunked(cols)) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = gutter - 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { pick -> PickCard(app, pick, shows, Modifier.weight(1f)) }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** The banner at the top of Discover, with three of your shows fanned out on the right. */
@Composable
private fun Hero(shows: List<Show>, compact: Boolean) {
    Box(Modifier.padding(horizontal = gutter, vertical = 14.dp).fillMaxWidth().heightIn(min = if (compact) 0.dp else 220.dp).clip(RoundedCornerShape(if (LocalTouch.current) 28.dp else 22.dp))
        .background(Brush.linearGradient(listOf(Color(0xFF34277E), Color(0xFF7A3496), Color(0xFFD9467A), Color(0xFFF7926D))))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = if (compact) 22.dp else 34.dp, vertical = if (compact) 22.dp else 30.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Made for your evenings"), style = Type.meta, color = Color.White.copy(alpha = 0.8f))
                Text(tr("City pop, slow jazz, good books and big ideas"), color = Color.White, modifier = Modifier.padding(top = 8.dp),
                    style = Type.pageTitle.copy(fontSize = if (compact) 24.sp else 30.sp, lineHeight = if (compact) 28.sp else 34.sp))
                Text(tr("Related shows for everything on your shelf. Press + to add one, or open it to preview its episodes first."),
                    style = Type.body, color = Color.White.copy(alpha = 0.86f), modifier = Modifier.padding(top = 10.dp).widthIn(max = 520.dp))
            }
            if (!compact) {
                val fan = shows.filter { it.image.isNotBlank() }.ifEmpty { shows }.take(3)
                val touch = LocalTouch.current
                val z = if (touch && LocalPageWidth.current < 720.dp) 0.76f else 1f          // smaller beside another app
                Box((if (touch) Modifier.padding(start = 14.dp).width(284.dp * z) else Modifier.width(270.dp)).height(160.dp), contentAlignment = Alignment.Center) {
                    fan.forEachIndexed { i, s ->
                        val k = i - 1
                        Artwork(s.image, s.title, Modifier.zIndex(if (k == 0) 2f else 1f).offset(x = 72.dp * z * k, y = if (k == 0) (-6).dp else 8.dp).rotate(k * 9f).size(124.dp * z), corner = 12.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun PickCard(app: AppState, pick: Pick, shows: List<Show>, modifier: Modifier = Modifier.width(174.dp)) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val onShelf = shows.firstOrNull { it.preset == pick.key || it.title.equals(pick.title, ignoreCase = true) }
    val ia = remember { MutableInteractionSource() }
    val round = if (LocalTouch.current) 20.dp else 12.dp
    Column(modifier.pressable(ia).clip(RoundedCornerShape(round)).hoverFill(ia, RoundedCornerShape(round), look.fill.copy(alpha = 0.5f))
        .clickable(ia, null) {
            if (onShelf != null) app.open(Screen.ShowPage(onShelf.sid))
            else app.open(Screen.Preview(title = pick.title, term = pick.term.ifBlank { pick.title }, country = pick.countries.firstOrNull() ?: "us", site = pick.site))
        }.padding(6.dp)) {
        var cover by remember(pick.key) { mutableStateOf(onShelf?.image?.ifBlank { null } ?: Covers.cached(pick.key)) }
        LaunchedEffect(pick.key) { while (cover.isBlank()) { cover = Covers.find(pick); if (cover.isBlank()) reconnected() } }      // only for cards on screen; remembered after
        Artwork(cover, pick.title, Modifier.fillMaxWidth().aspectRatio(1f), corner = if (LocalTouch.current) 16.dp else 10.dp)
        Text(pick.title, style = Type.cardTitle, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
        Text(pick.why, style = Type.cardSub, color = look.text2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        if (onShelf != null) {
            Text(tr("On your shelf"), style = Type.meta, color = look.accent, modifier = Modifier.padding(top = 10.dp))
        } else {
            Pill(tr(if (busy) "Adding…" else "Add"), WebIcons.Plus, filled = false, modifier = Modifier.padding(top = 10.dp), onClick = {
                if (busy) return@Pill
                busy = true
                scope.launch {
                    try {
                        val found = Apple.search(pick.term.ifBlank { pick.title }, pick.countries.firstOrNull() ?: "us", 10).firstOrNull { related(it.title, pick.title) }
                        val show = when {
                            found != null -> app.library.addFromApple(found)
                            pick.site.isNotBlank() -> app.library.addByLink(pick.site)
                            else -> throw FetchException("Couldn’t find a public feed for ${pick.title}.")
                        }
                        app.say(tr("Added ${show.title} to your library."))
                    } catch (e: FetchException) {
                        app.say(tr(e.message ?: "Couldn’t add that show."))
                    } finally {
                        busy = false
                    }
                }
            })
        }
    }
}

/** A show from a link: a feed, an Apple Podcasts page or a website. Calls [onAdded] once it's on the shelf, or [onProblem] with what went wrong. */
private suspend fun AppState.addShow(url: String, onProblem: (String) -> Unit = { say(it) }, onAdded: () -> Unit) {
    try {
        val s = library.addByLink(url)
        onAdded()
        say(tr("Added ${s.title} to your library."))
        open(Screen.ShowPage(s.sid))
    } catch (e: FetchException) {
        onProblem(tr(e.message ?: "Couldn’t add that show."))
    }
}

@Composable
fun ShelfScreen(app: AppState) {
    val shows by app.library.shows.collectAsState()
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    val compact = LocalCompact.current
    val g = gutter
    fun add() {
        val url = link.trim()
        if (!url.startsWith("http") || adding) return
        adding = true
        scope.launch { try { app.addShow(url) { link = "" } } finally { adding = false } }
    }
    val catOf = remember { Catalog.data.presets.associate { it.key to it.cat } }
    val groups = remember(shows) {
        val mine = shows.filter { it.group.isNotBlank() }.groupBy { it.group }.map { (g, list) -> g to list }       // the listener's groups first
        val byCat = shows.filter { it.group.isBlank() }.groupBy { catOf[it.preset].orEmpty() }
        mine + Catalog.data.categories.mapNotNull { c -> byCat[c.id]?.let { tr(c.label) to it } } + listOfNotNull(byCat[""]?.let { tr("Added by you") to it })
    }
    val addRow = @Composable { m: Modifier ->
        Row(m, verticalAlignment = Alignment.CenterVertically) {
            SearchBox(link, { link = it }, tr("Paste a feed or Apple Podcasts link"), onSubmit = { add() }, modifier = Modifier.weight(1f), icon = null, height = 34.dp)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.height(34.dp).clip(RoundedCornerShape(9.dp)).background(look.fill2).clickable(enabled = !adding) { add() }.padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center) {
                Text(tr(if (adding) "Adding…" else "Add"), style = Type.pill.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold), color = look.text)
            }
            Spacer(Modifier.width(8.dp))
            Pill(tr("Import audio"), WebIcons.Import, filled = false, onClick = { scope.launch { app.takeAudio(app.platform.openAudio()) } }, modifier = Modifier.height(34.dp))
        }
    }
    if (LocalTouch.current) { TouchShelf(app, shows.size, groups); return }
    LazyVerticalGrid(GridCells.Adaptive(if (compact) 150.dp else 170.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = g - 6.dp, end = g - 6.dp, bottom = 32.dp + LocalBottomSpace.current)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            CompositionLocalProvider(LocalGutter provides 6.dp) {
                Column {
                    if (compact) {
                        PageTitle(tr("Library"), tr("${shows.size} shows"))
                        addRow(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 14.dp))
                    } else PageTitle(tr("Library"), tr("${shows.size} shows")) { addRow(Modifier.width(380.dp)) }
                }
            }
        }
        groups.forEachIndexed { i, (label, list) ->           // numbered, because a group can have a category's name
            item(key = "h:$i:$label", span = { GridItemSpan(maxLineSpan) }) { CompositionLocalProvider(LocalGutter provides 6.dp) { SectionTitle(label, null) } }
            items(list, key = { it.sid }) { s ->
                var menu by remember { mutableStateOf(false) }
                Box {
                    ShowTile(s, onMenu = { menu = true }) { app.open(Screen.ShowPage(s.sid)) }
                    ShowMenu(app, s, menu) { menu = false }
                }
            }
        }
    }
}

/** The Library on tablets and phones: a wall of covers, in the listener's groups. */
@Composable
private fun TouchShelf(app: AppState, count: Int, groups: List<Pair<String, List<Show>>>) {
    val ready by app.library.ready.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    PageTop(tr("Library")) {
        Box {
            BarButton(WebIcons.Plus, tr("Add a show")) { menu = true }
            GlassMenu(menu, { menu = false }, width = 240.dp) {
                MenuItem(tr("Add from a link…"), { menu = false; asking = true }, icon = WebIcons.Link)
                MenuItem(tr("Import audio files…"), { menu = false; app.scope.launch { app.takeAudio(app.platform.openAudio()) } }, icon = WebIcons.Import)
                MenuItem(tr("Find shows"), { menu = false; app.tab(Screen.Search) }, icon = WebIcons.Search)
            }
        }
    }
    PageGrid(GridCells.Adaptive(if (LocalCompact.current) 150.dp else 176.dp), gutter - 6.dp) {
        item(key = "title", span = { GridItemSpan(maxLineSpan) }) { CompositionLocalProvider(LocalGutter provides 6.dp) { PageTitle(tr("Library"), if (ready) tr("$count shows") else null) } }
        groups.forEachIndexed { i, (label, list) ->
            item(key = "h:$i:$label", span = { GridItemSpan(maxLineSpan) }) { CompositionLocalProvider(LocalGutter provides 6.dp) { Box(Modifier.padding(top = if (i == 0) 0.dp else 4.dp)) { SectionTitle(label, null) } } }
            items(list, key = { it.sid }, contentType = { "show" }) { s -> TouchShowTile(app, s, Modifier.padding(bottom = 6.dp)) }
        }
        if (ready && count == 0) item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
            Text(tr("Nothing here yet. Add a show from a link, or find one in Search."), style = Type.body, color = look.text2, modifier = Modifier.padding(horizontal = 6.dp, vertical = 14.dp))
        }
    }
    if (asking) AddByLink(app) { asking = false }
}

/** Asks for a link to a show, and puts the show on the shelf. */
@Composable
fun AddByLink(app: AppState, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val url = Links.tidy(link.trim())
    val add = { if (url.startsWith("http") && !busy) { busy = true; problem = ""; scope.launch { try { app.addShow(url, { problem = it }, onDone) } finally { busy = false } } } }
    Sheet(app, tr("Add a show"), tr(if (busy) "Adding…" else "Add"), add, onDone, enabled = url.startsWith("http") && !busy) {
        SearchBox(link, { link = it; problem = "" }, tr("Paste a feed or Apple Podcasts link"), onSubmit = add, modifier = Modifier.fillMaxWidth(), icon = WebIcons.Link, focus = true, link = true)
        if (problem.isNotEmpty()) Problem(problem)
        else Text(tr("A podcast’s RSS feed, its page in Apple Podcasts, or its website all work."), style = Type.cardSub, color = look.text2, modifier = Modifier.padding(top = 10.dp))
        if (busy) CompositionLocalProvider(LocalGutter provides 0.dp) { Busy(6.dp) }
    }
}

@Composable
fun ShowScreen(app: AppState, sid: String) {
    val scope = rememberCoroutineScope()
    val shows by app.library.shows.collectAsState()
    val episodes by app.library.episodes.collectAsState()
    val settings by app.library.settings.collectAsState()
    val loading by app.library.loading.collectAsState()
    val errors by app.library.errors.collectAsState()
    val ready by app.library.ready.collectAsState()
    val show = shows.firstOrNull { it.sid == sid }
    if (show == null) {
        if (ready) Column(Modifier.fillMaxSize().padding(start = LocalSideSpace.current + gutter, end = gutter, top = LocalTopSpace.current + if (LocalTouch.current) 12.dp else 32.dp)) {
            Text(tr("This show isn’t in your library"), style = Type.sectionTitle, color = look.text)
            Text(tr("It may have been removed."), style = Type.body, color = look.text2, modifier = Modifier.padding(top = 6.dp))
            Pill(tr("Open Library"), null, filled = true, onClick = { app.tab(Screen.Shelf) }, modifier = Modifier.padding(top = 16.dp))
        }
        return
    }
    val list = remember(episodes, settings.sort, sid) { app.library.sorted(sid) }
    LaunchedEffect(sid) {
        app.library.complete.first { it }
        if (app.library.episodes.value[sid].isNullOrEmpty() && show.status == "ready") app.library.refreshNow(sid)
    }
    val held by remember { app.library.setup.map { it.note }.distinctUntilChanged() }.collectAsState(app.library.setup.value.note)      // what keeps the search for the poster shows waiting
    val busy = sid in loading || show.status == "pending" && held.isBlank()
    val note = showNote(show, errors[sid], held)
    if (LocalTouch.current) { TouchShowPage(app, show, list, busy, note); return }
    var limit by remember(sid) { mutableStateOf(60) }
    val compact = LocalCompact.current
    val dark = look.dark
    val hue = remember(show.title) { hueOf(show.title) }
    val tint = Color.hsl(hue, 0.5f, if (dark) 0.26f else 0.84f)
    val authorColor = Color.hsl(hue, if (dark) 0.82f else 0.6f, if (dark) 0.74f else 0.40f)
    val category = remember(show.preset) {
        Catalog.data.presets.firstOrNull { it.key == show.preset }?.cat?.let { c -> Catalog.data.categories.firstOrNull { it.id == c }?.label }
    }
    val site = show.link.ifBlank { show.pageUrl }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = bottomPadding()) {
        item {
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(tint, look.bg)))) {
                Column(Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = 14.dp, bottom = 8.dp)) {
                    RoundButton(WebIcons.Chevleft, tr("Back"), { app.back() }, size = 32.dp)
                    val texts = @Composable {
                        if (category != null) Text(tr(category), style = Type.meta, color = look.text2)
                        Text(show.name, style = Type.pageTitle.copy(fontSize = if (compact) 30.sp else 40.sp, lineHeight = if (compact) 34.sp else 44.sp),
                            color = look.text, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                        if (show.author.isNotBlank()) Text(show.author, style = Type.body.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold), color = authorColor,
                            modifier = Modifier.padding(top = 6.dp).clickable(enabled = site.startsWith("http")) { app.platform.openUrl(site) })
                        if (show.description.isNotBlank()) Text(show.description, style = Type.epDesc, color = look.text2, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 8.dp).widthIn(max = 620.dp))
                        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (list.isNotEmpty()) Pill(tr("Latest episode"), WebIcons.Play, filled = true, big = true, onClick = { app.playback.play(list.first(), list) })
                            if (show.source == "local") RoundButton(WebIcons.Plus, tr("Import audio files"), {
                                scope.launch { app.takeAudio(app.platform.openAudio()) }
                            }) else {
                                RoundButton(WebIcons.Refresh, tr("Check for new episodes"), { if (show.status != "ready") app.library.retryMissing() else scope.launch { val err = app.library.refreshNow(sid); app.say(tr(err ?: "This show is up to date.")) } })
                                RoundButton(WebIcons.Swap, tr("Change source"), { app.asking = "source" to sid })
                            }
                            if (site.startsWith("http")) RoundButton(WebIcons.Link, tr("Website"), { app.platform.openUrl(site) })
                            RoundButton(WebIcons.Trash, tr("Remove from library"), { app.asking = "remove" to sid })
                        }
                    }
                    if (compact) {
                        ShowArt(show, Modifier.padding(top = 14.dp, bottom = 16.dp).size(150.dp), corner = 12.dp)
                        texts()
                    } else {
                        Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            ShowArt(show, Modifier.size(190.dp), corner = 12.dp)
                            Column(Modifier.padding(start = 28.dp).weight(1f)) { texts() }
                        }
                    }
                }
            }
        }
        item {
            if (busy) Column(Modifier.padding(horizontal = gutter, vertical = 12.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape), color = look.accent, trackColor = look.fill2)
                Text(tr(if (show.source == "web") "Looking through the show’s website…" else "Finding this show’s feed…"), style = Type.cardSub, color = look.text2, modifier = Modifier.padding(top = 8.dp))
            } else if (note != null) Text(note.first, style = Type.cardSub, color = note.second, modifier = Modifier.padding(horizontal = gutter, vertical = 12.dp))
        }
        item {
            SectionTitle(tr("Episodes"), null) {
                Row(Modifier.height(30.dp).glass(CircleShape)
                    .clickable { app.library.updateSettings { it.copy(sort = if (it.sort == "oldest") "newest" else "oldest") } }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(WebIcons.Sort, contentDescription = null, tint = look.text, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(tr(if (settings.sort == "oldest") "Oldest first" else "Newest first"), style = Type.pill, color = look.text)
                }
            }
        }
        items(list.take(limit), key = { it.id }) { ep -> EpisodeRow(app, ep, list = list, modifier = Modifier.animateItem()) }
        if (list.size > limit) item {
            Text(tr("Show more episodes (${list.size - limit})"), style = Type.body, color = look.accent,
                modifier = Modifier.padding(horizontal = gutter, vertical = 14.dp).clip(RoundedCornerShape(6.dp)).clickable { limit += 100 }.padding(4.dp))
        }
    }
}

/** What there is to say about where a show's episodes come from, if anything. */
@Composable
internal fun showNote(show: Show, error: String?, held: String): Pair<String, Color>? = when {
    show.status == "pending" -> if (held.isBlank()) null else tr(held) to look.text2
    error != null -> tr("Couldn’t load episodes. $error") to MaterialTheme.colorScheme.error
    show.status == "missing" -> tr("Afterhours couldn’t find this show’s feed in Apple’s directory or on its website. Use Change source to point it at one.") to look.text2
    show.source == "web" -> tr("No working RSS feed, so these episodes come from the show’s website.") to look.text2
    else -> null
}

/** A search: what was asked for, and what came back. */
@Stable
class Finder {
    var query by mutableStateOf("")
    /** Whether single episodes (and videos) are looked for as well as shows. */
    var topics by mutableStateOf(false)
    var shows by mutableStateOf<List<AppleShow>>(emptyList())
    var episodes by mutableStateOf<List<EpisodeHit>>(emptyList())
    var videos by mutableStateOf<List<VideoHit>>(emptyList())
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var job: Job? = null
    private var turn = 0

    /** Looks for [words] in Apple's directory, or puts the show behind a link on the shelf. A search that's still going on gives way to it. */
    fun run(app: AppState, words: String) {
        val term = words.trim()
        if (term.isEmpty()) return
        val mine = ++turn
        job?.cancel()
        busy = true; error = null
        val link = Links.tidy(term)
        val address = link.startsWith("http://") || link.startsWith("https://")
        job = app.scope.launch {
            var later = false
            try {
                if (address) {
                    val s = app.library.addByLink(link)
                    app.say(tr("Added ${s.title} to your library."))
                    app.open(Screen.ShowPage(s.sid))
                } else {
                    val found = Apple.search(term, "us", 25).distinctBy { it.feedUrl }
                    val single = if (topics) attempt { Topics.episodes(term) } else emptyList()
                    val seen = if (topics) Video.bridge?.takeIf { it.available }?.let { b -> attempt { b.search(term, 6).distinctBy { it.url } } }.orEmpty() else emptyList()
                    shows = found; episodes = single; videos = seen
                    if (found.isEmpty() && single.isEmpty() && seen.isEmpty()) error = tr("No shows found. Try fewer words, or paste the feed link.")
                }
            } catch (e: FetchException) {
                error = tr(e.message ?: "Couldn’t add that show.")
                later = e is NoAnswer && !address
            } finally {
                if (mine == turn) busy = false
            }
            if (later) { reconnected(); run(app, term) }         // the same words again, once the connection is back
        }
    }

    /** What a part of the search finds, or nothing when it fails: the rest is still worth showing. */
    private suspend fun <T> attempt(find: suspend () -> List<T>): List<T> = try { find() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }

    fun clear() { turn++; job?.cancel(); query = ""; busy = false; error = null; shows = emptyList(); episodes = emptyList(); videos = emptyList() }
}

@Composable
fun SearchScreen(app: AppState) {
    val touch = LocalTouch.current
    val shows by app.library.shows.collectAsState()
    val f = if (touch) app.finder else remember { Finder().also { it.query = app.searchTerm } }
    val cols = ((LocalPageWidth.current - gutter * 2) / 210.dp).toInt().coerceAtLeast(2)
    val two = twoAbreast
    fun run(q: String) { f.query = q; f.run(app, q) }
    LaunchedEffect(app.searchTerm) { val term = app.searchTerm; if (term.isNotBlank()) { app.searchTerm = ""; run(term) } }
    PageTop(tr("Search"))
    PageList {
        item(key = "title") { PageTitle(tr("Search"), tr("Apple’s podcast directory, or any feed or website.")) }
        item(key = "field") {
            SearchBox(f.query, { f.query = it; if (touch && it.isEmpty()) f.clear() }, tr(if (f.topics) "A topic, such as cyberpunk edgerunners review" else "Shows, topics, or a feed link"), onSubmit = { run(f.query) },
                modifier = Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = if (touch) 10.dp else 18.dp), height = 40.dp)
        }
        item(key = "kinds") {
            Row(Modifier.padding(start = gutter, end = gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(tr("Shows"), !f.topics) { if (f.topics) { f.topics = false; run(f.query) } }
                Chip(tr("Episodes & topics"), f.topics) { if (!f.topics) { f.topics = true; run(f.query) } }
            }
        }
        if (f.busy) item(key = "busy") { Busy(14.dp) }
        f.error?.let { e -> item(key = "error") { Text(e, style = Type.body, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = gutter, vertical = 14.dp)) } }
        if (f.shows.isEmpty() && f.episodes.isEmpty() && !f.busy) {
            item(key = "try") { SectionTitle(tr("Try a topic"), null) }
            if (touch) items(Catalog.data.categories.chunked(cols), key = { it.first().id }) { row ->
                Row(Modifier.padding(horizontal = gutter, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { c -> TopicTile(c, Modifier.weight(1f)) { run(c.keywords.firstOrNull()?.firstOrNull() ?: c.label) } }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            } else item { ChipRow { items(Catalog.data.categories.flatMap { c -> c.keywords.take(1).map { it.first() } }) { term -> Chip(term, false) { run(term) } } } }
        }
        if (f.episodes.isNotEmpty()) {
            item(key = "episodes") { SectionTitle(tr("Episodes"), tr("Single episodes about your topic, best matches first.")) }
            val list = f.episodes.take(25)
            if (touch) rows(list, two, inset = 78.dp, key = { "e" + it.url }) { h -> TopicResult(app, h) } else items(list, key = { "e" + it.url }) { h -> TopicResult(app, h) }
        }
        val bridge = Video.bridge
        if (f.topics && f.episodes.isNotEmpty() && bridge != null && bridge.manageable && !bridge.available) {
            item { InfoCard(Modifier.padding(top = 8.dp)) { Text(tr("Videos about this, too"), style = Type.epTitle, color = look.text); VideoTools(app, Modifier.padding(top = 6.dp)) } }
        }
        if (f.videos.isNotEmpty()) {
            item(key = "videos") { SectionTitle(tr("Videos"), tr("Played as audio.")) }
            if (touch) rows(f.videos, two, inset = 126.dp, key = { "v" + it.url }) { v -> VideoResult(app, v) } else items(f.videos, key = { "v" + it.url }) { v -> VideoResult(app, v) }
        }
        if (f.shows.isNotEmpty()) item(key = "shows") { SectionTitle(tr("Shows"), null) }
        val found = if (f.topics) f.shows.take(8) else f.shows
        if (touch) rows(found, two, inset = 74.dp, key = { it.feedUrl }) { r -> ShowResult(app, r, shows) } else items(found, key = { it.feedUrl }) { r -> ShowResult(app, r, shows) }
    }
}

/** A topic to look into, on its own colour. */
@Composable
private fun TopicTile(c: Category, modifier: Modifier, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    val hue = remember(c.id) { hueOf(c.id) }
    Box(modifier.pressable(ia).height(92.dp).clip(RoundedCornerShape(20.dp)).background(Brush.linearGradient(listOf(Color.hsl(hue, 0.5f, 0.52f), Color.hsl((hue + 38f) % 360f, 0.52f, 0.36f))))
        .clickable(ia, null, onClick = onClick).padding(14.dp), contentAlignment = Alignment.BottomStart) {
        Text(tr(c.label), style = Type.headline, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** A show in Apple's directory. */
@Composable
private fun ShowResult(app: AppState, r: AppleShow, shows: List<Show>) {
    val on = shows.firstOrNull { it.feedUrl == r.feedUrl }
    Column(Modifier.padding(horizontal = gutter)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable { if (on != null) app.open(Screen.ShowPage(on.sid)) else app.open(Screen.Preview(title = r.title, feedUrl = r.feedUrl, image = r.artwork)) }
            .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(r.artwork, r.title, Modifier.size(if (LocalTouch.current) 60.dp else 56.dp), corner = if (LocalTouch.current) 11.dp else 8.dp)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(r.title, style = Type.epTitle, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(tr(listOf(r.artist, r.genre).filter { it.isNotBlank() }.joinToString(" · ")), style = Type.cardSub, color = look.text2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            if (on != null) Pill(tr("Open"), null, filled = false, onClick = { app.open(Screen.ShowPage(on.sid)) })
            else Pill(tr("Add"), WebIcons.Plus, filled = false, onClick = { val s = app.library.addFromApple(r); app.say(tr("Added ${s.title} to your library.")) })
        }
        if (!LocalTouch.current) Separator()
    }
}
