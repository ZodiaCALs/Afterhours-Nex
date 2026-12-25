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
        val low = maxHeight < 640.dp                 // as on a phone held sideways, where the keyboard leaves little room
        val space = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(if (narrow && !m.question) WindowInsetsSides.Horizontal + WindowInsetsSides.Top else WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical))
        val card = Modifier.pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }.semantics { paneTitle = m.title; dismiss { m.dismiss(); true } }
        BoxWithConstraints(space, contentAlignment = if (narrow && !m.question) Alignment.BottomCenter else Alignment.Center) {
            if (m.question) QuestionCard(m, card, low, minOf(if (low) 460.dp else 330.dp, maxWidth - 40.dp)) else SheetCard(m, card, narrow, maxHeight * if (narrow) 0.94f else 0.9f)
        }
    }
}

/** The card a question is on. In a [low] window it's a wide one, so that its answers fit side by side, and leaves less air around everything. */
@Composable
private fun QuestionCard(m: Modal, card: Modifier, low: Boolean, width: Dp) {
    val shape = RoundedCornerShape(30.dp)
    val edge = if (low) 12.dp else 16.dp
    Column(Modifier.padding(vertical = if (low) 8.dp else 20.dp).width(width).graphicsLayer {
        val t = m.level.value
        alpha = t.coerceIn(0f, 1f); val s = 1.07f - 0.07f * t; scaleX = s; scaleY = s
    }.shadow(30.dp, shape, ambientColor = Color(0x66000000), spotColor = Color(0x66000000)).then(card).clip(shape).background(look.pop).border(0.6.dp, look.sep, shape).padding(edge)) {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp).weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            Text(m.title, style = Type.headline, color = look.text)
            m.content?.let { Spacer(Modifier.height(12.dp)); it() }
        }
        Spacer(Modifier.height(if (low) 14.dp else 20.dp))
        val answers = m.answers.filterIsInstance<Answer>()
        val cancel = Answer(tr("Cancel"), !m.busy, false) { m.dismiss() }
        val measurer = rememberTextMeasurer()
        val half = with(LocalDensity.current) { ((width - edge * 2 - 8.dp) / 2 - 24.dp).toPx() }              // what a button has for its words when two share the row
        val short = (answers + cancel).all { measurer.measure(it.text, AnswerText, maxLines = 1).size.width <= half }
        if (answers.size == 1 && short) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AnswerButton(cancel, main = false, Modifier.weight(1f)) { cancel.run() }
            AnswerButton(answers[0], main = true, Modifier.weight(1f)) { if (m.open) answers[0].run() }
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            answers.forEachIndexed { i, a -> AnswerButton(a, main = i == 0, Modifier.fillMaxWidth()) { if (m.open) a.run() } }
            AnswerButton(cancel, main = false, Modifier.fillMaxWidth()) { cancel.run() }
        }
    }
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
private fun SheetCard(m: Modal, card: Modifier, narrow: Boolean, tallest: Dp) {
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
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 7.dp).size(38.dp, 5.dp).clip(CircleShape).background(look.fill2))
            InBar {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BarText(tr("Cancel"), filled = false) { m.dismiss() }
                    Text(m.title, style = Type.headline, color = look.text, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    m.answers.filterIsInstance<Answer>().firstOrNull()?.let { a -> BarText(a.text, filled = true, enabled = a.enabled) { if (m.open) a.run() } }
                }
            }
        }
        m.content?.let {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState(), flingBehavior = gliding()).padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 26.dp)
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
