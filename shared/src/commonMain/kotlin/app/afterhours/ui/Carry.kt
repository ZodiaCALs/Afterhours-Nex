package app.afterhours.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/**
 * Carrying a row of [list] somewhere else in it. The row stays under the finger, but never leaves the list; held near the top or the bottom,
 * it scrolls the list along. [part] gives the keys of the part of the list a row can be moved in, and [move] puts it at another place there.
 */
internal class Carrying(private val list: LazyListState, private val part: (key: String) -> List<String>, private val move: (key: String, from: Int, to: Int) -> Unit) {
    var key by mutableStateOf<String?>(null); private set
    private val top = mutableFloatStateOf(0f)                            // where the row's top would be, right under the finger
    /** How far the row is from its place in the list. */
    val away: State<Float> = derivedStateOf {
        val at = slot(key) ?: return@derivedStateOf 0f
        val view = list.layoutInfo
        val first = view.viewportStartOffset.toFloat()
        top.floatValue.coerceIn(first, (view.viewportEndOffset - at.size).toFloat().coerceAtLeast(first)) - at.offset
    }

    private fun slot(key: String?) = if (key == null) null else list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    fun start(row: String) { top.floatValue = slot(row)?.offset?.toFloat() ?: 0f; key = row }
    fun drag(dy: Float) { top.floatValue += dy }
    fun end() { arrange(); key = null }

    /** Gives the row the place it's over. */
    private fun arrange() {
        val row = key ?: return
        val size = slot(row)?.size ?: return
        val rows = part(row)
        val i = rows.indexOf(row)
        val j = (i + (away.value / size).roundToInt()).coerceIn(0, rows.lastIndex.coerceAtLeast(0))
        if (i < 0 || i == j) return
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)       // or the list would follow the row at its top, if that's one that moves
        move(row, i, j)
    }

    /** Keeps the list in step for as long as a row is being carried. */
    suspend fun run() {
        val row = key ?: return
        while (true) {
            withFrameNanos { }
            arrange()
            val at = slot(row) ?: continue
            val rows = part(row)
            val view = list.layoutInfo
            val high = top.floatValue - (view.viewportStartOffset + at.size / 2)
            val low = top.floatValue + at.size - (view.viewportEndOffset - at.size / 2)
            val by = when {      // until its own place there can be seen
                high < 0f && (rows.firstOrNull() != row || at.offset < view.viewportStartOffset) -> high
                low > 0f && (rows.lastOrNull() != row || at.offset + at.size > view.viewportEndOffset) -> low
                else -> 0f
            }
            if (by != 0f) list.scrollBy((by * 0.2f).coerceIn(-at.size / 5f, at.size / 5f))
        }
    }
}

@Composable
internal fun rememberCarrying(list: LazyListState, part: (key: String) -> List<String>, move: (key: String, from: Int, to: Int) -> Unit): Carrying {
    val parts by rememberUpdatedState(part)
    val moves by rememberUpdatedState(move)
    val carrying = remember(list) { Carrying(list, { parts(it) }) { k, i, j -> moves(k, i, j) } }
    LaunchedEffect(carrying, carrying.key) { carrying.run() }
    return carrying
}

/** A row that's being carried grows a little, and has a shadow. Let go, it glides into its place. */
@Composable
internal fun Modifier.carried(held: Boolean, away: State<Float>, corner: RoundedCornerShape, grow: Float = 0.035f): Modifier {
    val height = animateFloatAsState(if (held) 1f else 0f, tween(220, easing = Motion.EaseOut), label = "lift")
    val raised by remember { derivedStateOf { height.value > 0f } }
    val last = remember { floatArrayOf(0f) }
    return zIndex(if (held) 2f else if (raised) 1f else 0f).graphicsLayer {
        val lift = height.value
        translationY = if (held) away.value.also { last[0] = it } else last[0] * lift
        scaleX = 1f + grow * lift; scaleY = 1f + grow * lift
        shadowElevation = 18f * lift; shape = corner; clip = false
    }
}
