package app.afterhours.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sign

// How things move under a finger on tablets and phones: a long even glide, lists that stretch past their ends and spring
// back, a quiet highlight on what's touched, and pages that know how far they've scrolled.

// ---- scrolling ----

/** Animations here keep their own pace: a scroll that's under way isn't a decoration for the system's animation setting to switch off. */
private object Steady : MotionDurationScale { override val scaleFactor = 1f }

/** Scrolling slows down as it does on iPadOS, by the same share of its speed every moment (0.998 a millisecond). */
private object Glide : FlingBehavior {
    private val decay = exponentialDecay<Float>(frictionMultiplier = 0.4767f, absVelocityThreshold = 10f)
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        if (abs(initialVelocity) < 1f) return initialVelocity
        var last = 0f
        var left = initialVelocity
        withContext(Steady) {
            AnimationState(initialValue = 0f, initialVelocity = initialVelocity).animateDecay(decay) {
                val step = value - last
                val moved = scrollBy(step)
                last = value
                left = velocity
                if (abs(step - moved) > 0.5f) cancelAnimation()      // the end of the list: what's left of the speed goes into the stretch
            }
        }
        return left
    }
}

/** How lists slow down: the glide on touch screens, the platform's own way elsewhere. */
@Composable
fun gliding(): FlingBehavior = if (LocalTouch.current) Glide else ScrollableDefaults.flingBehavior()

/** Every list on a tablet or phone stretches past its ends. */
object RubberBands : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = RubberBand()
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 17
}

/**
 * Pulled past its end, a list follows the finger less and less, and springs back when it's let go; thrown at its end, it
 * carries on a little and comes back. The list is only moved, never laid out again, so it costs next to nothing.
 */
class RubberBand : OverscrollEffect {
    /** How far the list is from its place, in pixels. */
    var pulled by mutableStateOf(Offset.Zero)
        private set
    /** Where it comes to rest when it's let go: a little way down while it refreshes, otherwise in its place. */
    var rest by mutableStateOf(Offset.Zero)
    /** Told when the finger lets go, with how far the list had been pulled. */
    var onRelease: (Offset) -> Unit = {}
    private var size = Size.Zero
    private var hold = 0                             // goes up when a finger takes hold, which stops a spring that's under way

    /** Whether it's on its way somewhere, which the next touch then stops. In its place, or at rest, it leaves touches to the rows. */
    override val isInProgress: Boolean get() = pulled != rest && pulled != Offset.Zero

    /** The stretch for a pull of [x] in a list [length] long: UIKit's formula. */
    private fun give(x: Float, length: Float): Float = if (length <= 0f) 0f else (1f - 1f / (abs(x) * 0.55f / length + 1f)) * length * sign(x)
    /** The pull that gives a stretch of [y]. */
    private fun pull(y: Float, length: Float): Float = if (length <= 0f) 0f else abs(y).coerceAtMost(length * 0.98f).let { it * length / (0.55f * (length - it)) } * sign(y)
    /** The part of [delta] that takes a pull of [x] back towards nothing. */
    private fun undo(x: Float, delta: Float): Float = if (x > 0f && delta < 0f) maxOf(delta, -x) else if (x < 0f && delta > 0f) minOf(delta, -x) else 0f

    override fun applyToScroll(delta: Offset, source: NestedScrollSource, performScroll: (Offset) -> Offset): Offset {
        if (source != NestedScrollSource.UserInput) return performScroll(delta)
        var raw = Offset(pull(pulled.x, size.width), pull(pulled.y, size.height))
        val back = Offset(undo(raw.x, delta.x), undo(raw.y, delta.y))
        val left = delta - back
        val moved = performScroll(left)
        val over = left - moved
        if (back == Offset.Zero && abs(over.x) < 0.5f && abs(over.y) < 0.5f) return moved
        hold++
        raw += back + over
        pulled = Offset(give(raw.x, size.width), give(raw.y, size.height))
        return delta
    }

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        if (pulled != Offset.Zero) {
            onRelease(pulled)
            performFling(Velocity.Zero)
            settle(Offset.Zero)
            return
        }
        val left = velocity - performFling(velocity)
        if (abs(left.x) > 60f || abs(left.y) > 60f) settle(Offset(left.x, left.y))
    }

    private class Held : CancellationException("a finger took hold")

    /** Springs back to where the list rests. Its far end has only the one place. */
    suspend fun settle(velocity: Offset = Offset.Zero) {
        val mine = ++hold
        val to = if (pulled.y < 0f || velocity.y < 0f) Offset.Zero else rest
        try {
            withContext(Steady) {
                animate(Offset.VectorConverter, pulled, to, velocity, spring(dampingRatio = 1f, stiffness = 130f, visibilityThreshold = Offset(0.5f, 0.5f))) { v, _ ->
                    if (mine != hold) throw Held()
                    pulled = v
                }
            }
        } catch (e: Held) {
            // the finger has it now
        }
    }

    override val node: DelegatableNode = object : Modifier.Node(), LayoutModifierNode {
        override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
            val p = measurable.measure(constraints)
            size = Size(p.width.toFloat(), p.height.toFloat())
            return layout(p.width, p.height) { p.placeWithLayer(0, 0) { translationX = pulled.x; translationY = pulled.y } }
        }
    }
}

/**
 * Lets something that scrolls stretch even when it all fits, as everything on iPadOS does. Compose only stretches what can be scrolled,
 * so the start of a pull is handed to the [band] here; once that's under way, Compose carries on with it.
 */
@Composable
fun Modifier.stretchy(band: OverscrollEffect?, list: ScrollableState): Modifier = if (band !is RubberBand) this else nestedScroll(remember(band, list) {
    object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (available.y == 0f || list.canScrollForward || list.canScrollBackward || band.isInProgress) Offset.Zero
            else band.applyToScroll(Offset(0f, available.y), source) { Offset.Zero }
    }
})

// ---- touching ----

/** What a finger, the pointer or the keyboard is on lights up quietly, instead of ink spreading out from it. */
object Highlight : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = HighlightNode(interactionSource)
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 19
}

private class HighlightNode(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private val level = Animatable(0f)
    override fun onAttach() {
        coroutineScope.launch {
            var pressed = 0; var hovered = 0; var focused = 0
            source.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> pressed++
                    is PressInteraction.Release, is PressInteraction.Cancel -> pressed--
                    is HoverInteraction.Enter -> hovered++
                    is HoverInteraction.Exit -> hovered--
                    is FocusInteraction.Focus -> focused++
                    is FocusInteraction.Unfocus -> focused--
                }
                val to = when { pressed > 0 -> 0.12f; focused > 0 -> 0.1f; hovered > 0 -> 0.055f; else -> 0f }
                launch { level.animateTo(to, tween(if (to > level.value) 70 else 240)) }
            }
        }
    }
    override fun ContentDrawScope.draw() {
        drawContent()
        if (level.value > 0f) drawRect(currentValueOf(LocalLook).text.copy(alpha = level.value))
    }
}

/**
 * A long press, and the drag that may carry on from it: [onHold] once a finger has stayed put for long enough, [onMove] with where it is
 * and how far down it has moved each time after that, and [onDrop] at the end, with whether it lifted or was called off. Anything shorter
 * is left for what's inside, or for the list it's in.
 */
@Composable
fun Modifier.hold(onHold: () -> Unit, onMove: (at: Offset, dy: Float) -> Unit = { _, _ -> }, onDrop: (lifted: Boolean) -> Unit = {}): Modifier {
    val hold by rememberUpdatedState(onHold)
    val move by rememberUpdatedState(onMove)
    val drop by rememberUpdatedState(onDrop)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            val short = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                var over = false
                while (!over) {
                    val c = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id }
                    // a button inside takes the touch itself, which is fine; whatever takes what follows is scrolling or being dragged
                    over = c == null || !c.pressed || c.isConsumed && c.previousPressed || (c.position - down.position).getDistance() > slop
                }
                true
            }
            if (short == true) return@awaitEachGesture   // a tap, a scroll or a swipe
            hold()
            var lifted = false
            try {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == down.id }
                    if (c != null) { if (c.pressed) move(c.position, c.positionChange().y) else lifted = !c.isConsumed }
                    e.changes.forEach { it.consume() }   // so that letting go isn't a tap as well
                    if (c == null || !c.pressed) break
                }
            } finally { drop(lifted) }
        }
    }
}

// ---- pages ----

/** What the bar over a page needs to know: the page's title and buttons, and how far it has scrolled. */
@Stable
class PageHead {
    var title by mutableStateOf("")
    var actions by mutableStateOf<(@Composable RowScope.() -> Unit)?>(null)
    /** How far the page scrolls before its own big title has gone under the bar, in pixels; or, on a page with a header, has passed the small one there. */
    var fold by mutableFloatStateOf(120f)
    /** True when the page starts behind the bar, with a header of its own. The bar stays clear until the title in that goes through it. */
    var hero by mutableStateOf(false)
    /** The header of such a page, and how tall the title in it is, in pixels. */
    internal var header: LayoutCoordinates? = null
    internal var tall by mutableFloatStateOf(0f)
    internal var list: LazyListState? by mutableStateOf(null)
    internal var grid: LazyGridState? by mutableStateOf(null)
    internal var column: ScrollState? by mutableStateOf(null)
    /** What scrolls beside the page's own list, as in Settings on a tablet. */
    internal var beside: ScrollState? by mutableStateOf(null)

    internal val own: Float get() {
        list?.let { return if (it.firstVisibleItemIndex > 0) FAR else it.firstVisibleItemScrollOffset.toFloat() }
        grid?.let { return if (it.firstVisibleItemIndex > 0) FAR else it.firstVisibleItemScrollOffset.toFloat() }
        return column?.value?.toFloat() ?: 0f
    }
    /** How far the page has scrolled, in pixels. Once its first item has gone, that's simply "a long way". */
    val scrolled: Float get() = maxOf(own, beside?.value?.toFloat() ?: 0f)
    /** 0 while the page's big title is in view, 1 once it has gone under the bar. */
    val folded: Float get() = ((own - fold * 0.6f) / (fold * 0.4f).coerceAtLeast(1f)).coerceIn(0f, 1f)

    suspend fun toTop() {
        list?.let { if (it.firstVisibleItemIndex > 15) it.scrollToItem(15); it.animateScrollToItem(0) }
        grid?.let { if (it.firstVisibleItemIndex > 30) it.scrollToItem(30); it.animateScrollToItem(0) }
        column?.animateScrollTo(0)
    }

    private companion object { const val FAR = 1e6f }
}

/** The page's bar, on touch screens. */
val LocalHead = staticCompositionLocalOf<PageHead?> { null }

/** What the bar over this page shows (touch screens only): the page's title once its own has scrolled away, and its buttons. [hero] pages start behind the bar. */
@Composable
fun PageTop(title: String, hero: Boolean = false, actions: (@Composable RowScope.() -> Unit)? = null) {
    val head = LocalHead.current ?: return
    val now by rememberUpdatedState(actions)
    SideEffect { head.title = title; head.hero = hero }
    val some = actions != null
    DisposableEffect(head, some) { head.actions = if (some) { { now?.invoke(this) } } else null; onDispose { head.actions = null } }
}

/**
 * A page's list. On touch screens it goes under the bar at the top and the player at the bottom, takes the page's big
 * title with it, and with [onRefresh] can be pulled down to look for something new. [hero] pages start behind the bar.
 */
@Composable
fun PageList(modifier: Modifier = Modifier, bottom: Dp = 32.dp, hero: Boolean = false, onRefresh: (suspend () -> Unit)? = null, content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    if (!LocalTouch.current) {
        LazyColumn(modifier.fillMaxSize(), state, contentPadding = PaddingValues(bottom = bottom + LocalBottomSpace.current), content = content)
        return
    }
    val head = LocalHead.current
    val top = LocalTopSpace.current
    val band = remember { RubberBand() }
    SideEffect { head?.list = state }
    LazyColumn(modifier.fillMaxSize().stretchy(band, state), state, flingBehavior = Glide, overscrollEffect = band, content = content,
        contentPadding = PaddingValues(start = LocalSideSpace.current, top = if (hero) 0.dp else top, bottom = bottom + LocalBottomSpace.current))
    if (onRefresh != null) Refresher(band, top, onRefresh)
}

/** The same for a page that's a grid. */
@Composable
fun PageGrid(columns: GridCells, sides: Dp, modifier: Modifier = Modifier, bottom: Dp = 32.dp, content: LazyGridScope.() -> Unit) {
    val state = rememberLazyGridState()
    val touch = LocalTouch.current
    val head = LocalHead.current
    val band = rememberOverscrollEffect()
    SideEffect { head?.grid = state }
    LazyVerticalGrid(columns, modifier.fillMaxSize().stretchy(band, state), state, flingBehavior = gliding(), overscrollEffect = band, content = content,
        contentPadding = PaddingValues(start = LocalSideSpace.current + sides, end = sides, top = if (touch) LocalTopSpace.current else 0.dp, bottom = bottom + LocalBottomSpace.current))
}

/** The same for a page that isn't long enough to need a list. With [beside] it's the pane next to the page's own list. */
@Composable
fun PageColumn(modifier: Modifier = Modifier, bottom: Dp = 32.dp, beside: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberScrollState()
    val head = LocalHead.current
    val band = rememberOverscrollEffect()
    SideEffect { if (beside) head?.beside = state else head?.column = state }
    Column(Modifier.fillMaxSize().stretchy(band, state).verticalScroll(state, band, flingBehavior = gliding()).padding(start = LocalSideSpace.current, top = LocalTopSpace.current, bottom = bottom + LocalBottomSpace.current).then(modifier), content = content)
}

/** The colour behind a page's header. It goes on under the sidebar, and above the page for when that's pulled down. */
@Composable
fun Modifier.wash(top: Color, end: Color): Modifier {
    val side = LocalSideSpace.current
    return drawBehind {
        val x = side.toPx()
        val up = 900.dp.toPx()
        drawRect(top, Offset(-x, -up), Size(size.width + x, up + 1f))
        drawRect(Brush.verticalGradient(listOf(top, end)), Offset(-x, 0f), Size(size.width + x, size.height))
    }
}

/** Lets a row of cards run on under the sidebar, instead of being cut off beside it. */
@Composable
fun Modifier.underSidebar(): Modifier {
    val side = LocalSideSpace.current
    if (side == 0.dp) return this
    return layout { m, c ->
        val more = side.roundToPx()
        val p = m.measure(c.copy(minWidth = c.minWidth + more, maxWidth = c.maxWidth + more))
        layout(p.width - more, p.height) { p.place(-more, 0) }
    }
}

/** Pull down past the top to look for something new: the spokes fill in as it's pulled, then turn until it's done. */
@Composable
private fun Refresher(band: RubberBand, top: Dp, onRefresh: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val enough = with(density) { 72.dp.toPx() }
    val room = with(density) { 54.dp.toPx() }
    var busy by remember { mutableStateOf(false) }
    val refresh by rememberUpdatedState(onRefresh)
    val far by remember { derivedStateOf { band.pulled.y >= enough } }
    LaunchedEffect(far) { if (far && !busy) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
    SideEffect {
        band.onRelease = { pulled ->
            if (pulled.y >= enough && !busy) {
                busy = true
                band.rest = Offset(0f, room)
                scope.launch { try { refresh() } finally { busy = false; band.rest = Offset.Zero; band.settle() } }
            }
        }
    }
    val showing by remember { derivedStateOf { band.pulled.y > 1f } }
    if (showing) Box(Modifier.fillMaxWidth().padding(start = LocalSideSpace.current, top = top), contentAlignment = Alignment.TopCenter) {
        val leaving = Modifier.graphicsLayer { if (busy) { translationY = (band.pulled.y - room).coerceAtMost(0f); alpha = (band.pulled.y / room).coerceIn(0f, 1f) } }      // with the page, when that's scrolled on
        Spokes(leaving.padding(top = 14.dp).size(26.dp), look.text2, busy) { (band.pulled.y / enough).coerceIn(0f, 1f) }
    }
}

/** The spinner made of eight spokes. While [turning] they light up in turn; otherwise as many show as there's [progress]. */
@Composable
fun Spokes(modifier: Modifier, color: Color, turning: Boolean = true, progress: () -> Float = { 1f }) {
    val turn = remember { mutableFloatStateOf(0f) }
    if (turning) LaunchedEffect(Unit) { val start = withFrameNanos { it }; while (true) withFrameNanos { turn.floatValue = ((it - start) / 1_000_000L % 800L) / 800f } }
    Box(modifier.drawBehind {
        val shown = progress() * SPOKES
        val step = (turn.floatValue * SPOKES).toInt()
        val r = size.minDimension / 2
        for (i in 0 until SPOKES) {
            val alpha = if (turning) 0.18f + 0.82f * (1f - ((step - i).mod(SPOKES)) / SPOKES.toFloat()) else (shown - i).coerceIn(0f, 1f) * 0.8f
            if (alpha > 0f) rotate(i * 360f / SPOKES) {
                drawLine(color.copy(alpha = color.alpha * alpha), Offset(center.x, center.y - r * 0.5f), Offset(center.x, center.y - r * 0.92f), strokeWidth = r * 0.2f, cap = StrokeCap.Round)
            }
        }
    })
}
private const val SPOKES = 8
