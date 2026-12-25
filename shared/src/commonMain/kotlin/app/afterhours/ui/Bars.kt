package app.afterhours.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.afterhours.core.live
import app.afterhours.core.name
import app.afterhours.core.tr
import app.afterhours.resources.Res
import app.afterhours.resources.afterhours_icon
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource

// What floats over the pages on tablets and phones: the bar at the top, the tabs, the sidebar and the player.

private val Shade = Color(0x42000000)
private val rim: Color @Composable get() = if (look.dark) Color.White.copy(alpha = 0.13f) else Color.Black.copy(alpha = 0.07f)

/** The surfaces that float over a page: frosted glass, with a fine rim and a soft shadow. */
@Composable
internal fun Modifier.floating(shape: Shape, tint: Color = look.pop.copy(alpha = 0.8f - 0.42f * LocalGlass.current)): Modifier =
    shadow(20.dp, shape, ambientColor = Shade, spotColor = Shade).frosted(shape, tint).border(0.7.dp, rim, shape)

/** The small round buttons: the same glass, without working out a blur for each of them. */
@Composable
internal fun Modifier.bubble(shape: Shape): Modifier =
    shadow(9.dp, shape, ambientColor = Color(0x2E000000), spotColor = Color(0x2E000000)).clip(shape).background(if (look.dark) Color(0xE02B2B32) else Color(0xEBFFFFFF)).border(0.7.dp, rim, shape)

/** A round button in the bar over a page. */
@Composable
fun BarButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, tint: Color = look.text, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    Box(modifier.pressable(ia, 0.9f).size(44.dp).bubble(CircleShape).hoverFill(ia, CircleShape, look.fill).clickable(ia, null, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/** A plain button with an icon, as big as a finger needs, for surfaces that are glass already. */
@Composable
fun PlainButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, tint: Color = look.text2, size: Dp = 44.dp, enabled: Boolean = true, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    Box(modifier.pressable(ia, 0.88f).size(size).clip(CircleShape).hoverFill(ia, CircleShape, tint.copy(alpha = 0.1f)).clickable(ia, null, enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = description, tint = if (enabled) tint else tint.copy(alpha = tint.alpha * 0.35f), modifier = Modifier.size(22.dp))
    }
}

/** How solid the bar is. On a page with a header it's clear until the big title there goes through it. */
private fun Density.solid(head: PageHead) = (if (head.hero) (head.own - head.fold + head.tall) / (head.tall + 12.dp.toPx()) else head.scrolled / 22.dp.toPx()).coerceIn(0f, 1f)

/** How much there is to see of the title in the bar, which waits until the page's own is out of its way. */
private fun Density.named(head: PageHead) = if (head.hero) ((head.own - head.fold - 4.dp.toPx()) / 20.dp.toPx()).coerceIn(0f, 1f) else head.folded

/** The bar over a page: back, the page's title once its own has scrolled away, and the page's buttons. It ends at [top], and the page fades out under it. */
@Composable
internal fun PageBar(app: AppState, head: PageHead, back: Boolean, room: Room, start: Dp, end: Dp, top: Dp) {
    val side = LocalSideSpace.current
    val bg = look.bg
    Box(Modifier.fillMaxWidth().height(top + 16.dp).drawWithCache {
        val fade = Brush.verticalGradient(0f to bg.copy(alpha = 0.97f), 0.66f to bg.copy(alpha = 0.92f), 1f to bg.copy(alpha = 0f))
        onDrawBehind {
            val t = solid(head)
            if (t > 0f) drawRect(fade, alpha = t)
        }
    })
    Layout(modifier = Modifier.fillMaxWidth().padding(start = side + 14.dp + start, end = 14.dp + end, top = top - BAR), content = {
        Box { if (back) BarButton(WebIcons.Chevleft, tr("Back")) { app.back() } }
        Text(if (room == Room.Medium) "" else head.title, style = Type.headline, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.graphicsLayer { val t = named(head); alpha = t; translationY = (1f - t) * 5.dp.toPx() })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { head.actions?.invoke(this) }
    }) { (first, title, last), c ->
        val loose = Constraints(maxWidth = c.maxWidth, maxHeight = BAR.roundToPx())
        val gap = 12.dp.roundToPx()
        val a = first.measure(loose)
        val b = last.measure(loose)
        val t = title.measure(loose.copy(maxWidth = (c.maxWidth - a.width - b.width - gap * 2).coerceAtLeast(0)))
        val h = BAR.roundToPx()
        layout(c.maxWidth, h) {
            a.place(0, (h - a.height) / 2)
            b.place(c.maxWidth - b.width, (h - b.height) / 2)
            // in the middle of the page, unless the buttons need that room
            t.place(((c.maxWidth - t.width) / 2).coerceIn(a.width + gap, maxOf(a.width + gap, c.maxWidth - b.width - gap - t.width)), (h - t.height) / 2)
        }
    }
}

// ---- tabs ----

/**
 * Choices side by side, with a highlight that slides to the one in use, its leading edge a little ahead of the other. With [even]
 * they share the width; otherwise each takes what it needs. Nothing is highlighted when [selected] isn't one of them.
 */
@Composable
fun SlidingTabs(count: Int, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, height: Dp = 44.dp, pad: Dp = 4.dp, even: Boolean = false,
                highlight: Color = look.fill2, item: @Composable (index: Int, on: Boolean) -> Unit) {
    val inset = with(LocalDensity.current) { pad.toPx() }
    val edges = remember(count) { mutableStateListOf<Offset>().also { l -> repeat(count) { l.add(Offset.Zero) } } }       // the left and right of each
    val to = edges.getOrNull(selected)?.takeIf { it.y > it.x }
    val left = remember { Animatable(0f) }
    val right = remember { Animatable(0f) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(to) {
        if (to == null) { shown = false; return@LaunchedEffect }
        if (!shown) { left.snapTo(to.x); right.snapTo(to.y); shown = true; return@LaunchedEffect }
        val onward = to.x > left.value
        launch { left.animateTo(to.x, spring(dampingRatio = 0.84f, stiffness = if (onward) 340f else 620f)) }
        launch { right.animateTo(to.y, spring(dampingRatio = 0.84f, stiffness = if (onward) 620f else 340f)) }
    }
    Row(modifier.height(height).drawBehind {
        if (shown) drawRoundRect(highlight, Offset(left.value, inset), Size((right.value - left.value).coerceAtLeast(0f), size.height - inset * 2), CornerRadius(size.height / 2 - inset))
    }.padding(pad), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            val ia = remember { MutableInteractionSource() }
            Box((if (even) Modifier.weight(1f) else Modifier).fillMaxHeight().onPlaced { c -> val r = c.boundsInParent(); val e = Offset(r.left + inset, r.right + inset); if (i < edges.size && edges[i] != e) edges[i] = e }
                .pressable(ia, 0.94f).clip(CircleShape).selectable(selected = i == selected, interactionSource = ia, indication = null, role = Role.Tab) { onSelect(i) }, contentAlignment = Alignment.Center) { item(i, i == selected) }
        }
    }
}

private val PLACES = TABS.filter { it.screen != Screen.Search }

/** For words in a bar, which can't grow with them: they follow Android's text size only up to [most], as in iPadOS's bars. */
@Composable
internal fun InBar(most: Float = 1.15f, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides if (d.fontScale > most) Density(d.density, most) else d, content = content)
}

/** The tabs along the top of a window that hasn't room for the sidebar. */
@Composable
internal fun TopTabs(app: AppState, icons: Boolean, modifier: Modifier) = InBar {
    SlidingTabs(PLACES.size, PLACES.indexOfFirst { it.screen == app.root }, { app.tab(PLACES[it].screen) }, modifier.bubble(CircleShape)) { i, on ->
        val t = PLACES[i]
        if (icons) Icon(t.icon, contentDescription = tr(t.label), tint = if (on) look.accent else look.text, modifier = Modifier.padding(horizontal = 16.dp).size(22.dp))
        else Text(tr(t.label), style = Type.pill, color = if (on) look.accent else look.text, maxLines = 1, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

/** The tabs at the bottom of a phone's window, and Search beside them. */
@Composable
internal fun BottomTabs(app: AppState, modifier: Modifier) = InBar {
    Row(modifier.widthIn(max = 480.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SlidingTabs(PLACES.size, PLACES.indexOfFirst { it.screen == app.root }, { app.tab(PLACES[it].screen) }, Modifier.weight(1f).floating(CircleShape), height = TAB_BAR, even = true) { i, on ->
            val t = PLACES[i]
            val tint = if (on) look.accent else look.text
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(t.icon, contentDescription = null, tint = tint, modifier = Modifier.size(23.dp))
                Text(tr(t.label), style = Type.tab, color = tint, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
            }
        }
        val ia = remember { MutableInteractionSource() }
        val on = app.root == Screen.Search
        Box(Modifier.pressable(ia, 0.92f).size(TAB_BAR).floating(CircleShape).selectable(on, ia, null, role = Role.Tab) { app.tab(Screen.Search) }, contentAlignment = Alignment.Center) {
            Icon(WebIcons.Search, contentDescription = tr("Search"), tint = if (on) look.accent else look.text, modifier = Modifier.size(24.dp))
        }
    }
}

// ---- the sidebar ----

/** The sidebar: the app's pages, then your shows, in one list, on a pane of glass. */
@Composable
internal fun TouchSidebar(app: AppState, top: Dp, bottom: Dp, onHide: () -> Unit, modifier: Modifier) {
    val shows by app.library.shows.collectAsState()
    val show = app.pages.lastOrNull { p -> (p.screen as? Screen.ShowPage)?.let { s -> shows.any { it.sid == s.sid } } == true }?.screen      // an open show is what's highlighted, not the tab it's in
    Column(modifier.floating(RoundedCornerShape(26.dp), look.side.copy(alpha = 0.9f - 0.45f * LocalGlass.current)).pointerInput(Unit) { }) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = top + 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(Res.drawable.afterhours_icon), contentDescription = null, modifier = Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)))
            val accent = look.accent
            Text(buildAnnotatedString { append("Afterhours"); withStyle(SpanStyle(color = accent)) { append("Nex") } }, style = Type.brand, color = look.text, maxLines = 1,
                modifier = Modifier.weight(1f).padding(start = 10.dp))
            PlainButton(WebIcons.Sidebar, tr("Hide sidebar"), onClick = onHide)
        }
        ShowList(app, shows, show ?: app.screen, Modifier.weight(1f)) {
            TABS.forEach { t -> item(key = "tab:" + t.label) { SideItem(tr(t.label), t.icon, app.root == t.screen && show == null) { app.tab(t.screen) } } }
            item(key = "shows") {
                Text(tr("Your shows"), style = Type.navHead, color = look.text2, modifier = Modifier.semantics { heading() }.padding(start = 20.dp, top = 20.dp, bottom = 6.dp))
            }
        }
        Separator(Modifier.padding(horizontal = 18.dp))
        SideItem(tr("Settings"), WebIcons.Gear, app.root == Screen.Prefs, Modifier.padding(vertical = 6.dp)) { app.tab(Screen.Prefs) }
        Spacer(Modifier.height(bottom))
    }
}

@Composable
private fun SideItem(label: String, icon: ImageVector, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(13.dp)
    Row(modifier.padding(horizontal = 10.dp).fillMaxWidth().height(44.dp).pressable(ia, 0.98f).clip(shape).background(if (on) look.fill2 else Color.Transparent).hoverFill(ia, shape, look.fill)
        .selectable(on, ia, null, role = Role.Tab, onClick = onClick).padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = look.accent, modifier = Modifier.size(22.dp))
        Text(label, style = Type.nav, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
    }
}

// ---- the player ----

/** What's playing, floating over the bottom of the page. A tap or a swipe up opens Now Playing. */
@Composable
internal fun PlayerCapsule(app: AppState, width: Dp) {
    val ep by app.playback.current.collectAsState()
    val preparing by app.playback.preparing.collectAsState()
    val shows by app.library.shows.collectAsState()
    val e = ep ?: return
    val show = remember(shows, e.sid) { shows.firstOrNull { it.sid == e.sid } }
    val ia = remember { MutableInteractionSource() }
    val up = with(LocalDensity.current) { -26.dp.toPx() }
    val pulled = remember { floatArrayOf(0f) }
    val room = minOf(width, 720.dp)
    Row(Modifier.width(room).height(PLAYER).pressable(ia, 0.985f).floating(CircleShape)
        .draggable(rememberDraggableState { dy -> pulled[0] += dy; if (pulled[0] < up) app.nowPlaying = true }, Orientation.Vertical, onDragStarted = { pulled[0] = 0f })
        .clickable(ia, null, onClickLabel = tr("Open Now Playing")) { app.nowPlaying = true }.padding(start = 10.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        EpisodeArt(e, show, Modifier.size(44.dp), corner = 11.dp, shadow = false, small = true)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(e.title, style = Type.cardTitle, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val p = preparing
            val under = if (p != null) tr(p.first) else show?.name ?: e.desc.takeIf { e.sid == "radio" || e.sid == "video" }.orEmpty()
            if (under.isNotBlank()) Text(under, style = Type.cardSub, color = if (p?.second == -2f) look.accent else look.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (room >= 420.dp && !e.live) TouchIcon(tr("Back 15 seconds"), { app.playback.skip(-15) }) { SkipIcon(true, 15, look.text, 25.dp) }
        PlayRing(app, 46.dp)
        if (!e.live) TouchIcon(tr("Forward 30 seconds"), { app.playback.skip(30) }) { SkipIcon(false, 30, look.text, 25.dp) }
        if (room >= 560.dp) {
            val settings by app.library.settings.collectAsState()
            if (!e.live) SpeedButton(app, settings.speed, look.text)
            PlainButton(WebIcons.Queue, tr("Up Next"), tint = look.text) { app.panel = "queue"; app.nowPlaying = true }
        }
    }
}
