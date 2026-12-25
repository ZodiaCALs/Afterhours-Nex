package app.afterhours.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.afterhours.core.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// The window on tablets and phones, laid out as on iPadOS: pages that slide over each other, under a floating sidebar (or tabs)
// and a floating player. What moves often is only ever moved or faded, never laid out again.

/** How much room a window has: for a sidebar beside the page, for tabs along its top, or only for tabs at its bottom. */
enum class Room { Wide, Medium, Narrow }

val LocalRoom = staticCompositionLocalOf { Room.Narrow }
/** How wide a page is, not counting the sidebar. */
val LocalPageWidth = staticCompositionLocalOf { 400.dp }

/** The bar over a page: its 44-point buttons, with a little room around them. */
internal val BAR = 56.dp
/** The tabs at the bottom of a phone's window, and the player. */
internal val TAB_BAR = 60.dp
internal val PLAYER = 64.dp
private val GAP = 8.dp
private val EDGE = 10.dp                             // between the sidebar and the window's edges
private val AIR = 12.dp                              // between the tabs along the top and the page under them

private val Calm = spring<Float>(dampingRatio = 1f, stiffness = 320f)

/** The window on tablets and phones. While the [opening] animation plays over it, the system's bars suit that. */
@Composable
fun TouchShell(app: AppState, opening: Boolean) {
    val settings by app.library.settings.collectAsState()
    val platform = app.platform
    val backdrop = remember { Backdrop() }
    val blur = platform.blur && !settings.lessEffects
    val tidy = remember(app) { object : NestedScrollConnection {          // scrolling puts back a row that was swiped aside
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset { if (available.y != 0f) app.openRow = null; return Offset.Zero }
    } }
    platform.SystemBars(dark = look.dark || app.nowPlaying || opening)
    platform.BackGesture(app.canGoBack, { app.dragBack(it) }, { app.endBack(it) })
    CompositionLocalProvider(LocalGlass provides settings.glass.coerceIn(0f, 1f), LocalBackdrop provides if (blur) backdrop else null, LocalOverscrollFactory provides RubberBands) {
        BoxWithConstraints(Modifier.fillMaxSize().background(look.bg).nestedScroll(tidy)) {
            val room = when { maxWidth < 600.dp -> Room.Narrow; maxWidth < 840.dp || maxHeight < 480.dp -> Room.Medium; else -> Room.Wide }
            CompositionLocalProvider(LocalRoom provides room) { Window(app, room, maxWidth, settings.sidebar, backdrop, blur) }
        }
    }
}

@Composable
private fun BoxScope.Window(app: AppState, room: Room, width: Dp, sidebar: Boolean, backdrop: Backdrop, blur: Boolean) {
    val playing by app.playback.current.collectAsState()
    // the system's bars and the camera; the keyboard only takes room from the pages
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
    val left = safe.calculateLeftPadding(LayoutDirection.Ltr)
    val right = safe.calculateRightPadding(LayoutDirection.Ltr)
    val top = safe.calculateTopPadding()
    val bottom = safe.calculateBottomPadding()

    val kept = room == Room.Wide && sidebar          // the sidebar has a place of its own, beside the page…
    val drawer = room == Room.Medium && app.drawer   // …or slides over it for a moment
    LaunchedEffect(room) { if (room != Room.Medium) app.drawer = false }
    val panel = (width * 0.25f).coerceIn(264.dp, 320.dp)
    val panelPx = with(LocalDensity.current) { (panel + EDGE).toPx() }
    val side = left + if (kept) panel + EDGE else 0.dp
    val page = width - side - right
    val sides = if (page > 1320.dp) (page - 1320.dp) / 2 + 48.dp else (page * 0.04f).coerceIn(20.dp, 48.dp)
    val tabs = if (room == Room.Narrow) TAB_BAR + GAP else 0.dp
    val low = bottom + GAP + tabs + if (playing != null) PLAYER + GAP else 0.dp

    // As the sidebar comes and goes, the page takes its new width once, and from then on is only moved along with it.
    val place = if (kept) 1f else 0f
    val slide = remember { Animatable(place) }
    val before = remember { arrayOf(room) }
    LaunchedEffect(kept, room) { if (before[0] == room) slide.animateTo(place, Calm) else { before[0] = room; slide.snapTo(place) } }
    val out = remember { Animatable(place) }         // how far out the sidebar is
    LaunchedEffect(kept || drawer) { out.animateTo(if (kept || drawer) 1f else 0f, Calm) }
    val dim by animateFloatAsState(if (drawer) 1f else 0f, tween(260), label = "drawer")

    val curtain = remember { Animatable(0f) }        // Now Playing: 0 below the window, 1 over all of it
    LaunchedEffect(app.nowPlaying) { curtain.animateTo(if (app.nowPlaying) 1f else 0f, spring(dampingRatio = 1f, stiffness = if (app.nowPlaying) 250f else 320f)) }

    Box(Modifier.fillMaxSize().outOfFocus(app, blur).leftOutWhile { curtain.value >= 1f && app.nudge == 0f }) {
        Box(Modifier.fillMaxSize().then(if (blur) Modifier.backdropSource(backdrop) else Modifier)) {
            CompositionLocalProvider(LocalGutter provides sides, LocalCompact provides (page < 560.dp), LocalPageWidth provides page, LocalSideSpace provides side,
                LocalTopSpace provides top + BAR + if (room == Room.Medium) AIR else 0.dp, LocalBottomSpace provides low) {
                Pages(app, room, start = if (kept) 0.dp else if (room == Room.Narrow) 0.dp else 52.dp, end = if (room == Room.Medium) 52.dp else 0.dp,
                    top + BAR, Modifier.fillMaxSize().padding(end = right).windowInsetsPadding(WindowInsets.ime.only(WindowInsetsSides.Bottom))
                        .graphicsLayer { translationX = (slide.value - place) * panelPx; alpha = app.arriving })
            }
        }
        when (room) {
            Room.Narrow -> BottomTabs(app, Modifier.align(Alignment.BottomCenter).padding(start = left + 16.dp, end = right + 16.dp, bottom = bottom + GAP))
            Room.Medium -> {
                TopTabs(app, icons = width < 680.dp, Modifier.align(Alignment.TopCenter).padding(top = top + 6.dp))
                BarButton(WebIcons.Search, tr("Search"), Modifier.align(Alignment.TopEnd).padding(top = top + 6.dp, end = right + 14.dp),
                    tint = if (app.root == Screen.Search) look.accent else look.text) { app.tab(Screen.Search) }
            }
            Room.Wide -> {}
        }
        if (room != Room.Narrow && !kept) BarButton(WebIcons.Sidebar, tr("Show sidebar"), Modifier.padding(top = top + 6.dp, start = left + 14.dp)
            .graphicsLayer { alpha = 1f - out.value.coerceIn(0f, 1f) }) { if (room == Room.Wide) app.toggleSidebar() else app.drawer = true }
        AnimatedVisibility(playing != null, Modifier.align(Alignment.BottomCenter).padding(start = side + 14.dp, end = right + 14.dp, bottom = bottom + GAP + tabs)
            .graphicsLayer { translationX = (slide.value - place) * panelPx / 2 }, enter = slideInVertically(tween(480, easing = Motion.EaseOut)) { it * 2 } + fadeIn(tween(260)),
            exit = slideOutVertically(tween(240, easing = Motion.EaseIn)) { it * 2 } + fadeOut(tween(200))) { PlayerCapsule(app, page - 28.dp) }
        if (dim > 0f) Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.3f * dim) }.pointerInput(Unit) { detectTapGestures { app.drawer = false } })
        val showing by remember { derivedStateOf { out.value > 0f } }
        val buttons = bottom > 32.dp                 // Android's own buttons or taskbar: the sidebar ends above them, but runs on behind the thin line for gestures
        if (kept || drawer || showing) TouchSidebar(app, top = (top - EDGE).coerceAtLeast(0.dp), bottom = if (buttons) 0.dp else (bottom - EDGE).coerceAtLeast(0.dp),
            onHide = { if (room == Room.Wide) app.toggleSidebar() else app.drawer = false },
            Modifier.offset { IntOffset(((out.value - 1f) * (panelPx + left.toPx() + 30.dp.toPx())).roundToInt(), 0) }.padding(start = left + EDGE, top = EDGE, bottom = if (buttons) bottom + GAP else EDGE).width(panel).fillMaxHeight())
    }
    NowPlayingSheet(app, curtain)
    Messages(app, top + if (room == Room.Narrow) BAR else 0.dp, side, low)
    ShowQuestions(app)
    Menus(app)
    Modals(app, narrow = room == Room.Narrow)
    ShortcutCard(app, Modifier.align(Alignment.Center))
}

/** Messages come at the bottom, above the keyboard; but at the top over Now Playing or a sheet, clear of its buttons. */
@Composable
private fun BoxScope.Messages(app: AppState, top: Dp, side: Dp, low: Dp) {
    val sheet = app.modals.any { it.open }
    SnackbarHost(app.snackbar, if (sheet || app.nowPlaying) Modifier.align(Alignment.TopCenter).zIndex(if (sheet) 1f else 0f).padding(top = top)
        else Modifier.align(Alignment.BottomCenter).padding(start = side)
            .windowInsetsPadding(WindowInsets.ime.only(WindowInsetsSides.Bottom).add(WindowInsets(bottom = GAP)).union(WindowInsets(bottom = low)))) { data -> GlassSnackbar(data) }
}

/** Leaves something out of the picture, without forgetting any of it, for as long as something else covers it. */
private fun Modifier.leftOutWhile(covered: () -> Boolean): Modifier = layout { m, c ->
    val p = m.measure(c)
    layout(p.width, p.height) { if (!covered()) p.place(0, 0) }
}

/** The whole window goes out of focus behind something lifted off it. */
private fun Modifier.outOfFocus(app: AppState, blur: Boolean): Modifier = if (!blur) this else graphicsLayer {
    val m = app.menu
    val r = if (m?.lifts != true) 0f else m.level.value.coerceIn(0f, 1f) * 20.dp.toPx()
    renderEffect = if (r > 0.5f) BlurEffect(r, r, TileMode.Clamp) else null
}

/**
 * The pages open in this tab. A page that's opened slides in over the one before it, which moves aside more slowly, and slides away
 * again when it's closed, or under a finger. The page underneath is kept ready, but takes no part in anything until it can be seen.
 */
@Composable
private fun Pages(app: AppState, room: Room, start: Dp, end: Dp, bar: Dp, modifier: Modifier) {
    val holder = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    val open = app.pages
    val top = open.last()
    val leaving = app.leaving
    val under = if (leaving == null) open.getOrNull(open.size - 2) else null
    val moving = remember(app) { derivedStateOf { app.travel > 0f } }
    var ready by remember { mutableIntStateOf(-1) }  // got ready once things are quiet, so that going back starts straight away
    LaunchedEffect(under?.id) { if (under != null) { delay(350); ready = under.id } }
    LaunchedEffect(top.id) { focus.clearFocus() }    // the keyboard belongs to the page it was typing in
    Box(modifier) {
        for (p in listOfNotNull(under?.takeIf { moving.value || ready == it.id }, top, leaving)) key(p.id) {
            val head = remember { PageHead() }
            if (p === top) SideEffect { app.head = head }
            Box(Modifier.fillMaxSize().turning(app, over = p === (leaving ?: top), moving).background(look.bg).pointerInput(Unit) { }) {
                CompositionLocalProvider(LocalHead provides head) { holder.SaveableStateProvider(p.id) { Content(app, p.screen) } }
                PageBar(app, head, back = open.indexOf(p) != 0 || p.screen == Screen.Prefs && room != Room.Wide, room, start, end, bar)
            }
            DisposableEffect(Unit) { onDispose { if (!app.holds(p.id)) holder.removeState(p.id) } }
        }
        EdgeSwipe(app)
    }
}

/** Where a page is while pages change: the one on top follows [AppState.travel], and the one under it follows more slowly, a little dimmed. */
private fun Modifier.turning(app: AppState, over: Boolean, moving: State<Boolean>): Modifier = layout { m, c ->
    val p = m.measure(c)
    layout(p.width, p.height) {
        if (over || moving.value) p.placeWithLayer(0, 0) { translationX = if (over) app.travel * size.width else (app.travel - 1f) * 0.28f * size.width }
    }
}.drawWithContent {
    if (over && moving.value) {
        val w = 26.dp.toPx()
        drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color(0x26000000)), startX = -w, endX = 0f), Offset(-w, 0f), Size(w, size.height))
    }
    drawContent()
    if (!over) drawRect(Color.Black, alpha = 0.12f * (1f - app.travel))
}

/** A swipe in from the page's left edge pulls it away, as on iPadOS. (At the edge of the screen itself, that's Android's own back gesture.) */
@Composable
private fun EdgeSwipe(app: AppState) {
    if (!app.canDragBack) return
    val width = with(LocalDensity.current) { LocalPageWidth.current.toPx() }
    val side = LocalSideSpace.current
    val drag = rememberDraggableState { dx -> app.dragBack(app.travel + dx / width) }
    Box(Modifier.padding(start = side).width(if (side > 40.dp) 20.dp else 12.dp).fillMaxHeight()
        .draggable(drag, Orientation.Horizontal, onDragStopped = { v -> app.endBack(app.travel > 0.4f && v > -300f || v > 700f, v / width) }))
}

/** Now Playing, drawn up over the whole window. It follows a finger back down. */
@Composable
private fun NowPlayingSheet(app: AppState, level: Animatable<Float, AnimationVector1D>) {
    val there by remember { derivedStateOf { level.value > 0f } }
    if (!there && !app.nowPlaying) return
    val scope = rememberCoroutineScope()
    val height = remember { floatArrayOf(1f) }
    val drag = rememberDraggableState { dy -> scope.launch { level.snapTo((level.value - dy / height[0]).coerceIn(0f, 1f)) } }
    Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.45f * level.value.coerceIn(0f, 1f)) }.graphicsLayer {
        height[0] = size.height.coerceAtLeast(1f)
        val away = level.value < 1f || app.nudge > 0f
        translationY = (1f - level.value) * size.height
        transformOrigin = TransformOrigin(0.5f, 1f)
        scaleX = 1f - 0.08f * app.nudge              // giving way to the system's back gesture
        scaleY = scaleX
        shape = if (away) RoundedCornerShape(32.dp) else RectangleShape
        clip = away
    }.draggable(drag, Orientation.Vertical, enabled = app.nowPlaying, onDragStopped = { v ->
        if (level.value < 0.72f || v > 1500f) {
            scope.launch { level.animateTo(0f, Calm, -v / height[0]) }
            app.nowPlaying = false
        } else level.animateTo(1f, Calm, -v / height[0])
    })) { TouchNowPlaying(app) }
}
