package app.afterhours.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import app.afterhours.core.tr
import kotlin.math.roundToInt

/**
 * A menu for something on the page. A long press lifts the thing itself off the page, with its menu beside it and
 * everything else out of focus, as on iPadOS; a right-click opens just the menu, at the pointer.
 */
@Stable
class LiftedMenu internal constructor(internal val from: Rect, picture: GraphicsLayer?, internal val at: Offset?, internal val corner: Dp,
                                      private val onGone: () -> Unit, internal val content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    /** Whether something is lifted along with it, rather than it opening at the pointer. */
    internal val lifts = picture != null
    internal var picture by mutableStateOf(picture)
        private set
    internal var open by mutableStateOf(true)
        private set
    internal val level = Animatable(0f)              // 0 on the page, 1 lifted
    private var over = false

    internal val choices = ArrayList<Choice>()
    /** The item under the finger that opened the menu, once it has slid there without lifting. Letting go chooses it. */
    internal var under by mutableStateOf<Choice?>(null)
        private set
    private var start: Offset? = null
    private var sliding = false

    /** That finger is now at [to], in the window. True when it has come to another item. */
    internal fun slide(to: Offset, slop: Float): Boolean {
        sliding = sliding || (to - (start ?: to.also { start = it })).getDistance() > slop
        val was = under
        under = if (sliding) choices.firstOrNull { c -> c.place?.takeIf { it.isAttached }?.boundsInRoot()?.contains(to) == true } else null
        return under != null && under !== was
    }
    internal fun lift(choose: Boolean) { val c = under; under = null; if (choose) c?.click?.invoke() }

    fun close() { open = false }
    /** Puts what was lifted straight back on the page, because it's about to be dragged. The menu fades away after it. */
    fun letGo() { finish(); open = false }
    internal fun finish() { if (!over) { over = true; picture = null; onGone() } }
}

/** An item in an open [LiftedMenu]: where it is, and what it does. */
internal class Choice { var place: LayoutCoordinates? = null; var click: () -> Unit = {} }

/** The menu an item is in, if it's one that was opened by holding something. */
internal val LocalLiftedMenu = staticCompositionLocalOf<LiftedMenu?> { null }

/** Keeps track of where something is on screen, and takes its picture when it's lifted. */
@Stable
class Lifter internal constructor(private val app: AppState, private val graphics: GraphicsContext) {
    internal var place: LayoutCoordinates? = null
    internal var picture by mutableStateOf<GraphicsLayer?>(null)
    internal var taken = false

    /** Opens [menu]: with the thing lifted, or, for a right-click, [at] the pointer (measured from the thing's own corner). */
    fun open(corner: Dp = 14.dp, at: Offset? = null, menu: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
        val here = place?.takeIf { it.isAttached } ?: return
        if (app.menu != null) return
        val layer = if (at == null) graphics.createGraphicsLayer() else null
        taken = false
        picture = layer
        app.menu = LiftedMenu(here.boundsInRoot(), layer, at?.let { here.positionInRoot() + it }, corner, onGone = { picture = null; if (layer != null) graphics.releaseGraphicsLayer(layer) }, menu)
    }
}

@Composable
fun rememberLifter(app: AppState): Lifter { val g = LocalGraphicsContext.current; return remember(app, g) { Lifter(app, g) } }

/** What [lifter] lifts. While it's off the page it isn't drawn here. */
fun Modifier.liftable(lifter: Lifter): Modifier = onPlaced { lifter.place = it }.drawWithContent {
    val layer = lifter.picture
    if (layer == null) drawContent()
    else if (!lifter.taken) { lifter.taken = true; layer.record { this@drawWithContent.drawContent() } }
}

/** Runs [onClick] for a click of the right button, with where it was. It's taken before anything inside can see it as a click of its own. */
@Composable
fun Modifier.rightClick(onClick: (Offset) -> Unit): Modifier {
    val now by rememberUpdatedState(onClick)
    return pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) { now(e.changes.first().position); e.changes.forEach { it.consume() } }
            }
        }
    }
}

/**
 * Gives something a [menu]: hold it, and it's lifted off the page with its menu beside it. The finger can lift then, or slide straight on
 * to an item and let go there. A right-click opens just the menu.
 */
@Composable
fun Modifier.menuOnHold(app: AppState, corner: Dp = 14.dp, menu: @Composable ColumnScope.(close: () -> Unit) -> Unit): Modifier {
    val lifter = rememberLifter(app)
    val haptics = LocalHapticFeedback.current
    val now by rememberUpdatedState(menu)
    val slop = with(LocalDensity.current) { 14.dp.toPx() }
    return hold(onHold = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); lifter.open(corner, menu = now) }, onMove = { at, _ ->
        val here = lifter.place?.takeIf { it.isAttached }
        if (here != null && app.menu?.slide(here.localToRoot(at), slop) == true) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }, onDrop = { lifted -> app.menu?.lift(choose = lifted) })
        .rightClick { lifter.open(corner, it, now) }.semantics { onLongClick(tr("More")) { lifter.open(corner, menu = now); true } }.liftable(lifter)
}

/** Shows the window's open menu, over everything else in it. */
@Composable
internal fun Menus(app: AppState) {
    val m = app.menu ?: return
    key(m) { MenuOverPage(app, m) }
}

@Composable
private fun MenuOverPage(app: AppState, m: LiftedMenu) {
    LaunchedEffect(m.open) {
        if (m.open) m.level.animateTo(1f, spring(dampingRatio = 0.76f, stiffness = 360f))
        else { m.level.animateTo(0f, tween(200, easing = Motion.EaseOut)); m.finish(); if (app.menu === m) app.menu = null }
    }
    DisposableEffect(m) { onDispose { m.finish(); if (app.menu === m) app.menu = null } }       // the window itself went away
    Box(Modifier.fillMaxSize().pointerInput(m) { detectTapGestures(onPress = { m.close() }) }.semantics { isTraversalGroup = true; dismiss { m.close(); true } }) {
        if (m.lifts) {
            // the shell puts the rest of the window out of focus; where it can't, it's only dimmed, and more
            val veil = if (LocalBackdrop.current == null) 0.42f else if (look.dark) 0.4f else 0.16f
            Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = veil * m.level.value.coerceIn(0f, 1f)) })
        }
        val insets = WindowInsets.safeDrawing.asPaddingValues()
        val shape = RoundedCornerShape(20.dp)
        val origin = remember { mutableStateOf(TransformOrigin(0f, 0f)) }
        Layout(modifier = Modifier.fillMaxSize(), content = {
            Picture(m)
            Column(Modifier.graphicsLayer {
                val t = m.level.value
                alpha = (t * 1.6f).coerceIn(0f, 1f)
                val s = lerp(0.5f, 1f, t); scaleX = s; scaleY = s
                transformOrigin = origin.value
            }.width(260.dp).shadow(34.dp, shape, ambientColor = Color(0x66000000), spotColor = Color(0x66000000)).clip(shape)
                .background(if (look.dark) Color(0xF52A2A31) else Color(0xFAFBFBFD)).border(0.7.dp, if (look.dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.07f), shape)
                .pointerInput(Unit) { detectTapGestures { } }.verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) { CompositionLocalProvider(LocalLiftedMenu provides m) { m.content(this) { m.close() } } }
        }) { parts, c ->
            val edge = 12.dp.roundToPx()
            val gap = 10.dp.roundToPx()
            val top = insets.calculateTopPadding().roundToPx() + edge
            val bottom = c.maxHeight - insets.calculateBottomPadding().roundToPx() - edge
            val menu = parts[1].measure(Constraints(maxHeight = (bottom - top).coerceAtLeast(1)))
            // the picture grows a little as it's lifted, or shrinks if it's too big to leave room for anything else
            val big = minOf(1.03f, (bottom - top) * 0.5f / m.from.height.coerceAtLeast(1f), (c.maxWidth - edge * 2) / m.from.width.coerceAtLeast(1f))
            val w = m.from.width * big
            val h = m.from.height * big
            val picture = parts[0].measure(Constraints.fixed(m.from.width.roundToInt().coerceAtLeast(1), m.from.height.roundToInt().coerceAtLeast(1)))
            val onRight = m.from.center.x > c.maxWidth / 2f && m.from.width < c.maxWidth * 0.6f
            val x = (m.from.center.x - w / 2).coerceIn(edge.toFloat(), maxOf(edge.toFloat(), c.maxWidth - edge - w))
            val stacked = h + gap + menu.height <= bottom - top
            val y = if (stacked) (m.from.center.y - h / 2).coerceIn(top.toFloat(), bottom - h - gap - menu.height) else (m.from.center.y - h / 2).coerceIn(top.toFloat(), maxOf(top.toFloat(), bottom - h))
            val mx: Float; val my: Float
            if (m.at != null) {
                mx = m.at.x.coerceIn(edge.toFloat(), (c.maxWidth - edge - menu.width).toFloat().coerceAtLeast(edge.toFloat()))
                my = if (m.at.y + menu.height <= bottom) m.at.y else (m.at.y - menu.height).coerceAtLeast(top.toFloat())
                origin.value = TransformOrigin(((m.at.x - mx) / menu.width).coerceIn(0f, 1f), if (my >= m.at.y) 0f else 1f)
            } else if (stacked) {
                mx = (if (onRight) x + w - menu.width else x).coerceIn(edge.toFloat(), (c.maxWidth - edge - menu.width).toFloat().coerceAtLeast(edge.toFloat()))
                my = y + h + gap
                origin.value = TransformOrigin(if (onRight) 1f else 0f, 0f)
            } else {
                mx = (if (onRight) x - gap - menu.width else x + w + gap).coerceIn(edge.toFloat(), (c.maxWidth - edge - menu.width).toFloat().coerceAtLeast(edge.toFloat()))
                my = y.coerceIn(top.toFloat(), (bottom - menu.height).toFloat().coerceAtLeast(top.toFloat()))
                origin.value = TransformOrigin(if (onRight) 1f else 0f, 0.2f)
            }
            layout(c.maxWidth, c.maxHeight) {
                picture.placeWithLayer(0, 0) {
                    val t = m.level.value
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationX = lerp(m.from.left, x, t); translationY = lerp(m.from.top, y, t)
                    val s = lerp(1f, big, t); scaleX = s; scaleY = s
                }
                menu.place(mx.roundToInt(), my.roundToInt())
            }
        }
    }
}

/** What was lifted, on a card of its own. */
@Composable
private fun Picture(m: LiftedMenu) {
    val layer = m.picture
    if (layer == null) { Spacer(Modifier); return }
    val card = look.pop
    Box(Modifier.graphicsLayer {
        val t = m.level.value.coerceIn(0f, 1f)
        shape = RoundedCornerShape(lerp(10.dp, m.corner, t)); clip = true
        shadowElevation = 30.dp.toPx() * t
        ambientShadowColor = Color(0x80000000); spotShadowColor = Color(0x80000000)
    }.drawBehind {
        drawRect(card.copy(alpha = m.level.value.coerceIn(0f, 1f)))
        val s = if (layer.size.width > 0) size.width / layer.size.width else 1f
        scale(s, s, Offset.Zero) { drawLayer(layer) }
    })
}
