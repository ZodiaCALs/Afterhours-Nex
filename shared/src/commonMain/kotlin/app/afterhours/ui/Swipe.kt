package app.afterhours.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** Something a swipe across a row can do. */
class Swipe(val label: String, val icon: ImageVector, val color: Color, val run: () -> Unit)

/**
 * A row that can be swiped aside for its actions, as in iPadOS's lists: a short swipe shows them, a long one does the first
 * straight away. The first of each list is the one at the edge. A tap on the row puts it back, and so does scrolling or going to
 * another page. Screen readers get them as the row's own actions.
 */
@Composable
fun SwipeRow(app: AppState, id: String, start: List<Swipe>, end: List<Swipe>, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val x = remember(id) { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(1) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val each = with(LocalDensity.current) { 80.dp.toPx() }
    val moving = remember(id) { arrayOfNulls<Job>(1) }
    var far by remember(id) { mutableStateOf(false) }                 // past the point where letting go does the first action
    fun slide(to: Float, velocity: Float = 0f) {
        moving[0]?.cancel()
        moving[0] = scope.launch { animate(x.floatValue, to, velocity, spring(dampingRatio = 0.88f, stiffness = 400f, visibilityThreshold = 0.5f)) { v, _ -> x.floatValue = v } }
    }
    fun side(v: Float) = if (v > 0f) start else end
    val showing by remember(id) { derivedStateOf { x.floatValue != 0f } }
    if (showing) LaunchedEffect(id) { snapshotFlow { app.openRow }.collect { if (it != id && x.floatValue != 0f) slide(0f) } }
    val drag = rememberDraggableState { dx ->
        val to = x.floatValue + dx
        val actions = side(to)
        // no actions that way: the row only gives a little
        x.floatValue = if (actions.isEmpty()) x.floatValue + dx * 0.12f else to.coerceIn(-width * 0.94f, width * 0.94f)
        val now = actions.isNotEmpty() && abs(x.floatValue) > maxOf(width * 0.48f, each * (actions.size + 0.9f))
        if (now != far) { far = now; haptics.performHapticFeedback(if (now) HapticFeedbackType.GestureThresholdActivate else HapticFeedbackType.SegmentTick) }
    }
    val all = start + end
    Box(modifier.onSizeChanged { width = it.width.coerceAtLeast(1) }.semantics { customActions = all.map { a -> CustomAccessibilityAction(a.label) { a.run(); true } } }
        .draggable(drag, Orientation.Horizontal, onDragStarted = { moving[0]?.cancel(); app.openRow = id }, onDragStopped = { v ->
            val actions = side(x.floatValue)
            val open = each * actions.size * sign(x.floatValue)
            when {
                far && actions.isNotEmpty() -> { far = false; actions[0].run(); slide(0f) }
                actions.isEmpty() || v * sign(x.floatValue) < -300f -> slide(0f, v)
                v * sign(x.floatValue) > 300f || abs(x.floatValue) > each * 0.6f -> slide(open, v)
                else -> slide(0f, v)
            }
        })) {
        if (showing) {
            val atStart = x.floatValue > 0f
            Actions(if (atStart) start else end, atStart, far, { abs(x.floatValue) }, Modifier.matchParentSize()) { a -> a.run(); slide(0f) }
        }
        Box(Modifier.graphicsLayer { translationX = x.floatValue }) {
            content()
            if (showing) Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { slide(0f) } })
        }
    }
}

@Composable
private fun Actions(list: List<Swipe>, atStart: Boolean, far: Boolean, open: () -> Float, modifier: Modifier, onRun: (Swipe) -> Unit) {
    Layout(modifier = modifier, content = {
        list.forEach { a ->
            Box(Modifier.clip(RoundedCornerShape(18.dp)).background(a.color).clickable { onRun(a) }, contentAlignment = Alignment.Center) {
                Column(Modifier.requiredWidth(76.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(a.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                    Text(a.label, style = Type.tab, color = Color.White, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp))
                }
            }
        }
    }) { parts, c ->
        val gap = 6.dp.roundToPx()
        val room = open().roundToInt()
        val each = room / parts.size.coerceAtLeast(1)
        val widths = parts.indices.map { i -> ((if (far) (if (i == 0) room else 0) else each) - gap).coerceAtLeast(0) }
        val h = (c.maxHeight - gap * 2).coerceAtLeast(0)
        val placed = parts.mapIndexed { i, p -> p.measure(Constraints.fixed(widths[i], h)) }
        layout(c.maxWidth, c.maxHeight) {
            var at = gap
            placed.forEachIndexed { i, p ->
                if (widths[i] > 0) { p.place(if (atStart) at else c.maxWidth - at - p.width, gap); at += widths[i] + gap }
            }
        }
    }
}
