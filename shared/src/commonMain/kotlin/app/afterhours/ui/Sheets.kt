package app.afterhours.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.afterhours.core.tr
import kotlinx.coroutines.launch

private val Danger = Color(0xFFE5484D)

/** What a question or a sheet offers besides Cancel. */
private class Answer(val text: String, val enabled: Boolean, val danger: Boolean, val run: () -> Unit)

/** Something that waits for an answer over the page: a question in the middle of the window, or a sheet to fill in. */
@Stable
class Modal internal constructor(internal val question: Boolean) {
    internal var title by mutableStateOf("")
    internal var answers by mutableStateOf<List<Any>>(emptyList())
    internal var content by mutableStateOf<(@Composable ColumnScope.() -> Unit)?>(null)
    internal var onDismiss: () -> Unit = {}
    internal var busy by mutableStateOf(false)
    /** False once it has been answered, while it leaves. */
    var open by mutableStateOf(true)
        internal set
    internal val level = Animatable(0f)              // 0 out of sight, 1 in place
    fun dismiss() { if (!busy) onDismiss() }
}

/**
 * A question in the middle of the window, with its answers along the bottom. [also] is a third answer, for the rare
 * question that has one, and while [busy] it can't be dismissed. On the desktop it's the usual dialog.
 */
@Composable
fun Question(app: AppState, title: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, enabled: Boolean = true, danger: Boolean = false,
             busy: Boolean = false, also: Pair<String, () -> Unit>? = null, content: (@Composable ColumnScope.() -> Unit)? = null) {
    if (!LocalTouch.current) {
        AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, containerColor = look.pop, shape = RoundedCornerShape(22.dp), title = { Text(title) },
            text = content?.let { { Column(content = it) } },
            confirmButton = { TextButton(enabled = enabled && !busy, onClick = onConfirm) { Text(confirm) } },
            dismissButton = {
                Row {
                    if (also != null) TextButton(onClick = also.second) { Text(also.first) }
                    TextButton(enabled = !busy, onClick = onDismiss) { Text(tr("Cancel")) }
                }
            })
        return
    }
    Register(app, question = true, title, listOfNotNull(Answer(confirm, enabled && !busy, danger, onConfirm), also?.let { Answer(it.first, !busy, false, it.second) }), onDismiss, busy, content)
}

/** A sheet to fill in: a card over the dimmed page on a tablet, up from the bottom edge on a phone. On the desktop it's the usual dialog. */
@Composable
fun Sheet(app: AppState, title: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, enabled: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    if (!LocalTouch.current) { Question(app, title, confirm, onConfirm, onDismiss, enabled, content = content); return }
    Register(app, question = false, title, listOf(Answer(confirm, enabled, false, onConfirm)), onDismiss, busy = false, content)
}

/** Hands a question or sheet to the window, which shows it over everything, and takes it back when whoever asked is done with it. */
@Composable
private fun Register(app: AppState, question: Boolean, title: String, answers: List<Answer>, onDismiss: () -> Unit, busy: Boolean, content: (@Composable ColumnScope.() -> Unit)?) {
    val m = remember { Modal(question) }
    SideEffect { m.title = title; m.answers = answers; m.onDismiss = onDismiss; m.busy = busy; m.content = content }
    DisposableEffect(m) { app.modals.add(m); onDispose { m.open = false } }
}

/** Shows the window's questions and sheets. */
@Composable
internal fun Modals(app: AppState, narrow: Boolean) {
    app.modals.forEach { m -> key(m) { Presented(app, m, narrow) } }
}

@Composable
private fun Presented(app: AppState, m: Modal, narrow: Boolean) {
    val focus = LocalFocusManager.current
    LaunchedEffect(m.open) {
        if (m.open) m.level.animateTo(1f, if (m.question) tween(240, easing = Motion.EaseOut) else spring(dampingRatio = 0.92f, stiffness = 300f))
        else { focus.clearFocus(); m.level.animateTo(0f, tween(if (m.question) 160 else 260, easing = if (m.question) Motion.EaseStd else Motion.EaseIn)); app.modals.remove(m) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(alpha = 0.34f * m.level.value.coerceIn(0f, 1f))) }
        .pointerInput(m) { detectTapGestures { if (m.open && !m.question) m.dismiss() } }) {
        val low = maxHeight < 640.dp                 // as on a phone held sideways
        val space = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(if (narrow && !m.question) WindowInsetsSides.Horizontal + WindowInsetsSides.Top else WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical))
        val card = Modifier.pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }.semantics { paneTitle = m.title; dismiss { m.dismiss(); true } }
        BoxWithConstraints(space, contentAlignment = if (narrow && !m.question) Alignment.BottomCenter else Alignment.Center) {
            val tight = maxHeight < 210.dp           // the strip that such a phone's keyboard leaves
            if (m.question) QuestionCard(m, card, low, tight, minOf(if (tight) 640.dp else if (low) 460.dp else 330.dp, maxWidth - if (tight) 24.dp else 40.dp))
            else SheetCard(m, card, narrow, tight, maxHeight * if (tight) 0.96f else if (narrow) 0.94f else 0.9f)
        }
    }
}

/**
 * The card a question is on. In a [low] window it's a wide one, so that its answers fit side by side, and leaves less air around everything.
 * Where next to nothing is left ([tight]), the answers go beside the rest instead of under it.
 */
@Composable
private fun QuestionCard(m: Modal, card: Modifier, low: Boolean, tight: Boolean, width: Dp) {
    val shape = RoundedCornerShape(30.dp)
    val edge = if (tight) 10.dp else if (low) 12.dp else 16.dp
    val widest = remember { intArrayOf(0) }              // of the answers beside the field, which stays as it is while one of them says "Checking…"
    Layout(modifier = Modifier.padding(vertical = if (tight) 4.dp else if (low) 8.dp else 20.dp).width(width).graphicsLayer {
        val t = m.level.value
        alpha = t.coerceIn(0f, 1f); val s = 1.07f - 0.07f * t; scaleX = s; scaleY = s
    }.shadow(30.dp, shape, ambientColor = Color(0x66000000), spotColor = Color(0x66000000)).then(card).clip(shape).background(look.pop).border(0.6.dp, look.sep, shape).padding(edge), content = {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = if (tight) 2.dp else 8.dp).verticalScroll(rememberScrollState())) {
            Text(m.title, style = Type.headline, color = look.text)
            m.content?.let { Spacer(Modifier.height(if (tight) 8.dp else 12.dp)); it() }
        }
        Answers(m, low, tight, width - edge * 2)
    }) { (words, answers), c ->              // one layout for both ways, so that a field keeps the keyboard when it changes from one to the other
        if (tight) {
            val a = answers.measure(Constraints(minWidth = minOf(widest[0], c.maxWidth / 2), maxWidth = c.maxWidth / 2, maxHeight = c.maxHeight)).also { widest[0] = it.width }
            val w = words.measure(Constraints.fixedWidth((c.maxWidth - a.width - 8.dp.roundToPx()).coerceAtLeast(0)).copy(maxHeight = c.maxHeight))
            val h = maxOf(a.height, w.height)
            layout(c.maxWidth, h) { w.place(0, 0); a.place(c.maxWidth - a.width, (h - a.height) / 2) }
        } else {
            val gap = (if (low) 14.dp else 20.dp).roundToPx()
            val a = answers.measure(Constraints.fixedWidth(c.maxWidth).copy(maxHeight = c.maxHeight))
            val w = words.measure(Constraints.fixedWidth(c.maxWidth).copy(maxHeight = (c.maxHeight - a.height - gap).coerceAtLeast(0)))
            layout(c.maxWidth, w.height + gap + a.height) { w.place(0, 0); a.place(0, w.height + gap) }
        }
    }
}

/** A question's answers: in a row where they fit, and one above the other where they don't. In a [tight] place the main one is above the rest. */
@Composable
private fun Answers(m: Modal, low: Boolean, tight: Boolean, width: Dp) {
    val given = m.answers.filterIsInstance<Answer>()
    val all = given + Answer(tr("Cancel"), !m.busy, false) { m.dismiss() }
    val button = @Composable { a: Answer, modifier: Modifier -> AnswerButton(a, main = a === all[0], modifier) { if (m.open) a.run() } }
    if (tight) {
        Column(Modifier.width(IntrinsicSize.Max), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            button(all[0], Modifier.weight(1f, fill = false).fillMaxWidth())
            Row(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(6.dp)) { all.drop(1).forEach { button(it, Modifier.weight(1f)) } }
        }
        return
    }
    val measurer = rememberTextMeasurer()
    val share = with(LocalDensity.current) { ((width - 8.dp * (all.size - 1)) / all.size - 24.dp).toPx() }              // what each has for its words when they share a row
    if ((low || given.size == 1) && all.all { measurer.measure(it.text, AnswerText, maxLines = 1).size.width <= share })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { all.asReversed().forEach { button(it, Modifier.weight(1f)) } }
    else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { all.forEach { button(it, Modifier.fillMaxWidth()) } }
}

/** What's wrong with what a field has in it, said under the field. Where there's little room, the rest moves up for it. */
@Composable
internal fun Problem(text: String) {
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(text) { withFrameNanos { }; view.bringIntoView() }
    Text(text, style = Type.cardSub, color = MaterialTheme.colorScheme.error, modifier = Modifier.bringIntoViewRequester(view).padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite })
}

private val AnswerText get() = Type.pill.copy(fontSize = Type.headline.fontSize)

@Composable
private fun AnswerButton(a: Answer, main: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    val bg = when { a.danger -> Danger.copy(alpha = 0.14f); main -> look.accent; else -> look.fill2 }
    val fg = when { a.danger -> Danger; main -> look.accentInk; else -> look.text }
    Box(modifier.pressable(ia, 0.97f).height(46.dp).clip(CircleShape).background(bg.copy(alpha = bg.alpha * if (a.enabled) 1f else 0.45f)).hoverFill(ia, CircleShape, look.fill)
        .clickable(ia, null, enabled = a.enabled, onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(a.text, style = AnswerText, color = fg.copy(alpha = if (a.enabled) 1f else 0.5f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SheetCard(m: Modal, card: Modifier, narrow: Boolean, tight: Boolean, tallest: Dp) {
    val scope = rememberCoroutineScope()
    val pull = remember { Animatable(0f) }
    var height by remember { mutableIntStateOf(0) }
    val shape = if (narrow) RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp) else RoundedCornerShape(30.dp)
    // the sheet follows a finger that drags its title bar down, and goes when it's let go far enough, or fast enough
    val drag = Modifier.draggable(rememberDraggableState { dy -> scope.launch { pull.snapTo((pull.value + if (pull.value + dy < 0f) dy * 0.2f else dy)) } }, Orientation.Vertical,
        onDragStopped = { v -> if (m.open && !m.busy && (pull.value > height * 0.3f || v > 1600f)) m.dismiss() else pull.animateTo(0f, spring(dampingRatio = 0.9f, stiffness = 380f), v) })
    Column(Modifier.padding(horizontal = if (narrow) 0.dp else 24.dp).widthIn(max = 600.dp).fillMaxWidth().heightIn(max = tallest).graphicsLayer {
        height = size.height.toInt()
        translationY = (1f - m.level.value) * (size.height + 80.dp.toPx() + if (narrow) 0f else 120.dp.toPx()) + pull.value
    }.shadow(36.dp, shape, ambientColor = Color(0x66000000), spotColor = Color(0x66000000)).then(card).clip(shape).background(look.pop).border(0.6.dp, look.sep, shape)) {
        Column(Modifier.fillMaxWidth().then(drag)) {
            if (!tight) Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 7.dp).size(38.dp, 5.dp).clip(CircleShape).background(look.fill2))
            InBar {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = if (tight) 2.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BarText(tr("Cancel"), filled = false) { m.dismiss() }
                    Text(m.title, style = Type.headline, color = look.text, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    m.answers.filterIsInstance<Answer>().firstOrNull()?.let { a -> BarText(a.text, filled = true, enabled = a.enabled) { if (m.open) a.run() } }
                }
            }
        }
        m.content?.let {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState(), flingBehavior = gliding()).padding(start = 22.dp, end = 22.dp, top = if (tight) 4.dp else 12.dp, bottom = if (tight) 8.dp else 26.dp)
                .windowInsetsPadding(if (narrow) WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom) else WindowInsets(0)), content = it)
        }
    }
}

/** A button with words in a sheet's title bar. */
@Composable
fun BarText(text: String, filled: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    Box(Modifier.pressable(ia, 0.95f).height(38.dp).clip(CircleShape).background(if (filled) look.accent.copy(alpha = if (enabled) 1f else 0.4f) else look.fill).hoverFill(ia, CircleShape, look.fill)
        .clickable(ia, null, enabled = enabled, onClick = onClick).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        Text(text, style = Type.pill.copy(fontWeight = if (filled) FontWeight.SemiBold else FontWeight.Medium), color = if (filled) look.accentInk else look.text, maxLines = 1)
    }
}
