package app.afterhours.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import app.afterhours.core.*
import kotlin.math.roundToInt

// Now Playing on tablets and phones, and the parts of the player that are always in view. The position changes twice a second:
// it's only ever read while drawing, so nothing is composed or laid out again for it.

private val Ink = Color(0xFF18181A)

/** A button around any drawing, as big as a finger needs. */
@Composable
fun TouchIcon(description: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 44.dp, tint: Color = look.text, content: @Composable () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    Box(modifier.pressable(ia, 0.86f).size(size).clip(CircleShape).hoverFill(ia, CircleShape, tint.copy(alpha = 0.1f)).clickable(ia, null, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) { content() }
}

/** Goes round and round for as long as [on]. */
@Composable
private fun turning(on: Boolean): FloatState {
    val turn = remember { mutableFloatStateOf(0f) }
    if (on) LaunchedEffect(Unit) { var start = -1L; while (true) withFrameNanos { if (start < 0) start = it; turn.floatValue = (it - start) % 900_000_000L / 900_000_000f } }
    return turn
}

/** Play or pause, in a ring that fills as the episode goes by, and turns while it's loading. */
@Composable
internal fun PlayRing(app: AppState, size: Dp) {
    val st = app.playback.state.collectAsState()
    val playing by remember(st) { derivedStateOf { st.value.playing } }
    val loading by remember(st) { derivedStateOf { st.value.buffering } }
    val turn = turning(loading)
    val ia = remember { MutableInteractionSource() }
    val track = look.fill2
    val fill = look.accent
    Box(Modifier.pressable(ia, 0.88f).size(size).clip(CircleShape).hoverFill(ia, CircleShape, look.fill).clickable(ia, null, role = Role.Button) { app.playback.toggle() }.drawBehind {
        val w = 2.6.dp.toPx()
        val pad = w / 2 + 3.dp.toPx()
        val at = Offset(pad, pad)
        val box = Size(this.size.width - pad * 2, this.size.height - pad * 2)
        drawArc(track, 0f, 360f, false, at, box, style = Stroke(w))
        val s = st.value
        if (loading) drawArc(fill, turn.floatValue * 360f, 84f, false, at, box, style = Stroke(w, cap = StrokeCap.Round))
        else if (s.durationMs > 0 && s.positionMs > 0) drawArc(fill, -90f, 360f * (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f), false, at, box, style = Stroke(w, cap = StrokeCap.Round))
    }, contentAlignment = Alignment.Center) {
        Icon(if (playing) WebIcons.Pause else WebIcons.Play, contentDescription = tr(if (playing) "Pause" else "Play"), tint = look.text, modifier = Modifier.size(size * 0.46f))
    }
}

/**
 * Now Playing on tablets and phones. In a wide window the cover and controls sit beside the captions, the notes or what's up next;
 * in a tall one those open between the title and the controls, and the cover makes room for them.
 */
@Composable
fun TouchNowPlaying(app: AppState) {
    val ep by app.playback.current.collectAsState()
    val settings by app.library.settings.collectAsState()
    val cap by app.playback.captions.collectAsState()
    val shows by app.library.shows.collectAsState()
    val e = ep
    if (e == null) { LaunchedEffect(Unit) { app.nowPlaying = false }; return }
    val show = remember(shows, e.sid) { shows.firstOrNull { it.sid == e.sid } }
    var lost by remember(e.image) { mutableStateOf(false) }              // the episode's own picture can't be had, so it's the show's cover
    val own = e.image.isNotBlank() && !lost
    val art = if (own) e.image else show?.art.orEmpty()
    val design = if (own) "" else show?.coverStyle.orEmpty()
    val name = show?.name ?: e.title
    LookProvider(DarkLook) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF101014)).pointerInput(Unit) { detectTapGestures { } }) {
            if (LocalBackdrop.current != null) SoftCover(art, name, design) { lost = true }
            else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color.hsl(hueOf(name), 0.42f, 0.3f), Color(0xFF101014)))))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.3f), Color.Black.copy(alpha = 0.62f)))))
            val low = maxHeight < 520.dp && maxWidth > maxHeight          // a phone on its side
            val wide = !low && maxWidth >= 720.dp && maxWidth > maxHeight * 0.95f
            val roomy = maxWidth >= 700.dp           // a tablet held upright, with room for captions as big as beside the cover
            val panel = app.panel?.takeUnless { e.live && it == "captions" } ?: when {          // until the listener chooses: captions when there are some, otherwise the notes if there's room for them
                low -> ""
                settings.captions && cap.cues.isNotEmpty() -> "captions"
                !wide -> ""
                e.desc.isNotBlank() -> "notes"
                else -> "queue"
            }
            val cover = @Composable { m: Modifier -> Cover(app, art, name, design, m) { lost = true } }
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                TopRow(app, e, show)
                when {
                    low -> Row(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(0.42f).fillMaxHeight(), contentAlignment = Alignment.Center) { if (panel.isEmpty()) cover(Modifier) else Panel(app, panel, e, Modifier.fillMaxSize(), compact = true) }
                        Column(Modifier.weight(0.58f)) { Titles(app, e, show); Transport(app, e); Tools(app, panel, e.live) }
                    }
                    wide -> SideBySide(panel.isNotEmpty(), left = {
                        Column(Modifier.fillMaxSize().padding(start = 40.dp, end = 40.dp, bottom = 22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Box(Modifier.weight(1f, fill = false).widthIn(max = 460.dp)) { cover(Modifier) }
                            Column(Modifier.padding(top = 24.dp).widthIn(max = 460.dp)) { Titles(app, e, show); Transport(app, e); Tools(app, panel, e.live) }
                        }
                    }, right = {
                        val last = remember { arrayOf(panel) }
                        if (panel.isNotEmpty()) last[0] = panel
                        Panel(app, last[0], e, Modifier.fillMaxSize().padding(end = 40.dp, bottom = 14.dp), compact = false)
                    })
                    else -> Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 680.dp).fillMaxSize().padding(start = 26.dp, end = 26.dp, bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (panel.isEmpty()) {
                            Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.Center) { cover(Modifier.widthIn(max = 640.dp)) }
                            Titles(app, e, show)
                        } else {
                            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Artwork(art, name, Modifier.size(64.dp), corner = 12.dp, shadow = false, style = design, onLost = { lost = true })
                                Box(Modifier.padding(start = 14.dp)) { Titles(app, e, show, small = true) }
                            }
                            Panel(app, panel, e, Modifier.weight(1f).fillMaxWidth(), compact = !roomy)
                        }
                        Transport(app, e)
                        Tools(app, panel, e.live)
                    }
                }
            }
        }
    }
}

/** The cover, well out of focus, behind everything. It's worked out at a sixteenth of the size: this blurred, nobody can tell. */
@Composable
private fun SoftCover(art: String, name: String, design: String, onLost: () -> Unit) {
    val small = 16
    Box(Modifier.fillMaxSize().layout { m, c ->
        val p = m.measure(Constraints.fixed((c.maxWidth / small).coerceAtLeast(1) + 1, (c.maxHeight / small).coerceAtLeast(1) + 1))
        layout(c.maxWidth, c.maxHeight) { p.placeWithLayer(0, 0) { transformOrigin = TransformOrigin(0f, 0f); scaleX = small.toFloat(); scaleY = small.toFloat() } }
    }.blur(4.5.dp)) { Artwork(art, name, Modifier.fillMaxSize(), corner = 0.dp, shadow = false, small = true, style = if (design.isBlank()) "" else design.substringBefore(";t=") + ";t=", onLost = onLost) }
}

/** The cover: full size while it plays, and a little smaller when it's paused. */
@Composable
private fun Cover(app: AppState, art: String, name: String, design: String, modifier: Modifier, onLost: () -> Unit) {
    val playing by app.playingNow.collectAsState()
    val big = animateFloatAsState(if (playing) 1f else 0.88f, spring(dampingRatio = 0.66f, stiffness = 200f), label = "cover")
    Artwork(art, name, modifier.aspectRatio(1f).graphicsLayer { scaleX = big.value; scaleY = big.value }, corner = 18.dp, style = design, onLost = onLost)
}

@Composable
private fun TopRow(app: AppState, e: Episode, show: Show?) {
    var more by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.align(Alignment.TopCenter).padding(top = 6.dp).size(40.dp, 5.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.34f)))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            PlainButton(WebIcons.Chevdown, tr("Close Now Playing"), tint = Color.White) { app.nowPlaying = false }
            Spacer(Modifier.weight(1f))
            Box {
                PlainButton(WebIcons.More, tr("More"), tint = Color.White) { more = true }
                GlassMenu(more, { more = false }, width = 250.dp) { EpisodeMenuItems(app, e, playing = false) { more = false } }
            }
        }
    }
}

@Composable
private fun Titles(app: AppState, e: Episode, show: Show?, small: Boolean = false) {
    val preparing by app.playback.preparing.collectAsState()
    val st = app.playback.state.collectAsState()
    val error by remember(st) { derivedStateOf { st.value.error } }
    Column(Modifier.fillMaxWidth()) {
        Text(e.title, style = if (small) Type.headline else Type.sectionTitle, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val under = show?.name ?: e.desc.takeIf { e.sid == "radio" || e.sid == "video" }.orEmpty()
        val where = remember(show, e.sid) { show?.let { Screen.ShowPage(it.sid) } }
        if (under.isNotBlank()) Text(under, style = if (small) Type.cardSub else Type.body, color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp).clip(RoundedCornerShape(6.dp)).clickable(enabled = where != null) { app.nowPlaying = false; if (where != null) app.open(where) })
        val note = preparing?.let { it.first to (it.second == -2f) } ?: error?.let { it to true }
        if (note != null) Text(tr(note.first), style = Type.cardSub, color = if (note.second) Color(0xFFFF9B9B) else Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(top = 6.dp))
    }
}

/** The scrubber and the buttons under it. A live station can only be stopped and started. */
@Composable
private fun Transport(app: AppState, e: Episode) {
    val st = app.playback.state.collectAsState()
    val playing by remember(st) { derivedStateOf { st.value.playing } }
    val loading by remember(st) { derivedStateOf { st.value.buffering } }
    val queue by app.playback.queue.collectAsState()
    val episodes by app.library.episodes.collectAsState()
    val more = remember(e.id, queue, episodes) { app.playback.nextEpisode() != null }
    TouchScrubber(app, e.live, Modifier.padding(top = 12.dp))
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        if (!e.live) {
            PlainButton(WebIcons.Prev, tr("Start of episode"), tint = Color.White, size = 52.dp) { app.playback.seek(0) }
            TouchIcon(tr("Back 15 seconds"), { app.playback.skip(-15) }, size = 56.dp, tint = Color.White) { SkipIcon(true, 15, Color.White, 34.dp) }
        } else if (more) Spacer(Modifier.size(52.dp))
        val ia = remember { MutableInteractionSource() }
        val turn = turning(loading)
        Box(Modifier.pressable(ia, 0.9f).size(72.dp).clip(CircleShape).background(Color.White).clickable(ia, null, role = Role.Button) { app.playback.toggle() }.drawBehind {
            if (loading) drawArc(Ink.copy(alpha = 0.6f), turn.floatValue * 360f, 76f, false, Offset(5.dp.toPx(), 5.dp.toPx()), Size(size.width - 10.dp.toPx(), size.height - 10.dp.toPx()), style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round))
        }, contentAlignment = Alignment.Center) {
            Icon(if (playing) WebIcons.Pause else WebIcons.Play, contentDescription = tr(if (playing) "Pause" else "Play"), tint = Ink, modifier = Modifier.size(38.dp))
        }
        if (!e.live) TouchIcon(tr("Forward 30 seconds"), { app.playback.skip(30) }, size = 56.dp, tint = Color.White) { SkipIcon(false, 30, Color.White, 34.dp) }
        if (!e.live || more) PlainButton(WebIcons.Next, tr("Next episode"), tint = Color.White, size = 52.dp, enabled = more) { app.playback.next() }
    }
}

/** Speed, sleep timer and output, then what to show beside the cover. */
@Composable
private fun Tools(app: AppState, panel: String, live: Boolean) {
    val settings by app.library.settings.collectAsState()
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        if (!live) SpeedButton(app, settings.speed, Color.White)
        SleepButton(app, Color.White)
        if (app.platform.canChooseOutput) PlainButton(WebIcons.Output, tr("Speakers and headphones"), tint = Color.White) { app.platform.showOutputs() }
        for ((id, icon, label) in PANELS) if (!live || id != "captions") PanelButton(icon, tr(if (live && id == "notes") STATION else label), panel == id) {
            app.panel = if (panel == id) "" else id
            if (id == "captions" && panel != id && !settings.captions) app.library.updateSettings { it.copy(captions = true) }
        }
    }
}

private val PANELS = listOf(Triple("captions", WebIcons.Quote, "Captions"), Triple("notes", WebIcons.Info, "About this episode"), Triple("queue", WebIcons.Queue, "Up Next"))
private const val STATION = "About this station"      // what the notes are called for one

@Composable
private fun PanelButton(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    Box(Modifier.pressable(ia, 0.88f).size(44.dp).clip(CircleShape).background(if (on) Color.White else Color.Transparent).hoverFill(ia, CircleShape, Color.White.copy(alpha = 0.1f))
        .clickable(ia, null, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = label, tint = if (on) Ink else Color.White, modifier = Modifier.size(22.dp))
    }
}

/** The player's column, and the panel beside it. When the panel comes or goes, only the column is laid out again; the panel keeps its width and slides. */
@Composable
private fun SideBySide(open: Boolean, left: @Composable () -> Unit, right: @Composable () -> Unit) {
    val t = animateFloatAsState(if (open) 1f else 0f, spring(dampingRatio = 1f, stiffness = 280f), label = "panel")
    val there by remember { derivedStateOf { t.value > 0f } }
    Layout(modifier = Modifier.fillMaxSize(), content = { Box { left() }; if (open || there) Box { right() } }) { parts, c ->
        val panel = (c.maxWidth * 0.54f).roundToInt()
        val room = c.maxWidth - (panel * t.value).roundToInt()
        val a = parts[0].measure(Constraints.fixed(room, c.maxHeight))
        val b = parts.getOrNull(1)?.measure(Constraints.fixed(panel, c.maxHeight))
        layout(c.maxWidth, c.maxHeight) { a.place(0, 0); b?.placeWithLayer(room, 0) { alpha = t.value } }
    }
}

/** Where the episode is. It moves with the finger from wherever it's touched, and grows while it's held. */
@Composable
private fun TouchScrubber(app: AppState, station: Boolean, modifier: Modifier) {
    val st = app.playback.state.collectAsState()
    val live by remember(st) { derivedStateOf { st.value.durationMs <= 0 && st.value.positionMs > 2000 } }
    if (station || live) {
        Row(modifier.fillMaxWidth().height(52.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFFFF453A)))
            Text(tr("LIVE"), style = Type.meta.copy(letterSpacing = 1.sp), color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(start = 7.dp))
        }
        return
    }
    val held = remember { mutableFloatStateOf(-1f) }                     // where the finger has taken it, as a share of the episode, or -1
    val gripped by remember { derivedStateOf { held.floatValue >= 0f } }
    val grip = animateFloatAsState(if (gripped) 1f else 0f, spring(dampingRatio = 0.8f, stiffness = 500f), label = "scrubber")
    val haptics = LocalHapticFeedback.current
    fun share(): Float { val s = st.value; return when { held.floatValue >= 0f -> held.floatValue; s.durationMs > 0 -> (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f); else -> 0f } }
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(32.dp).semantics {
            contentDescription = tr("Position")
            progressBarRangeInfo = ProgressBarRangeInfo(share(), 0f..1f)
            setProgress { to -> app.playback.seek((to * st.value.durationMs).toLong()); true }
        }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                if (st.value.durationMs <= 0) return@awaitEachGesture
                val mouse = down.type == PointerType.Mouse                // a click goes straight there; a finger moves it from where it is
                held.floatValue = if (mouse) (down.position.x / size.width).coerceIn(0f, 1f) else share()
                var moved = mouse
                while (true) {
                    val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) break
                    val was = held.floatValue
                    val dx = c.positionChange().x
                    if (dx != 0f) { moved = true; held.floatValue = (was + dx / size.width).coerceIn(0f, 1f) }
                    if (held.floatValue != was && (held.floatValue == 0f || held.floatValue == 1f)) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    c.consume()
                }
                if (moved) app.playback.seek((held.floatValue * st.value.durationMs).toLong())
                held.floatValue = -1f
            }
        }.drawBehind {
            val h = lerp(7.dp, 13.dp, grip.value).toPx()
            val at = Offset(0f, (size.height - h) / 2)
            val r = CornerRadius(h / 2)
            drawRoundRect(Color.White.copy(alpha = 0.24f), at, Size(size.width, h), r)
            val w = size.width * share()
            if (w > 0.5f) drawRoundRect(Color.White.copy(alpha = 0.78f + 0.22f * grip.value), at, Size(w.coerceAtLeast(minOf(h, size.width)), h), r)
        })
        Times(st, held)
    }
}

@Composable
private fun Times(st: State<PlayerState>, held: FloatState) {
    val at by remember(st) { derivedStateOf { val s = st.value; (if (held.floatValue >= 0f) (held.floatValue * s.durationMs).toLong() else s.positionMs) / 1000 } }
    val end by remember(st) { derivedStateOf { st.value.durationMs / 1000 } }
    val style = Type.cardSub.copy(fontFeatureSettings = "tnum")
    Row(Modifier.fillMaxWidth()) {
        Text(fmtClock(at), style = style, color = Color.White.copy(alpha = 0.64f), modifier = Modifier.weight(1f))
        if (end > 0) Text("-" + fmtClock((end - at).coerceAtLeast(0)), style = style, color = Color.White.copy(alpha = 0.64f))
    }
}

// ---- beside the cover: captions, the notes, or what's next ----

@Composable
private fun Panel(app: AppState, panel: String, e: Episode, modifier: Modifier, compact: Boolean) {
    AnimatedContent(panel, modifier, transitionSpec = { fadeIn(tween(260, delayMillis = 60)) togetherWith fadeOut(tween(120)) }, label = "panel") { p ->
        when (p) {
            "captions" -> CaptionPanel(app, compact)
            "queue" -> QueuePanel(app, e)
            "notes" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState(), flingBehavior = gliding())) {
                PanelTitle(tr(if (e.live) STATION else "About this episode"))
                val facts = listOf(if (e.date > 0) fmtDate(e.date) else "", fmtLength(e.duration)).filter { it.isNotBlank() }.joinToString(" · ")
                if (facts.isNotBlank()) Text(facts, style = Type.meta, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(bottom = 10.dp))
                if (e.desc.isBlank()) Text(tr(if (e.live) "There’s nothing more about it in the directory." else "This episode came without notes."), style = Type.body, color = Color.White.copy(alpha = 0.6f))
                else Text(linked(app, e, look.accent), style = Type.body.copy(lineHeight = 26.sp), color = Color.White.copy(alpha = 0.88f), modifier = Modifier.padding(bottom = 32.dp))
            }
            else -> Spacer(Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun PanelTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = Type.sectionTitle, color = Color.White, modifier = modifier.semantics { heading() }.padding(top = 8.dp, bottom = 10.dp))

@Composable
private fun CaptionPanel(app: AppState, compact: Boolean) {
    val cap by app.playback.captions.collectAsState()
    if (cap.cues.isNotEmpty()) Column(Modifier.fillMaxSize()) {
        Lyrics(app, cap.cues, Modifier.weight(1f).fillMaxWidth(), compact)
        CaptionBlock(app)
    } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
        PanelTitle(tr("Captions"))
        if (!cap.working) Text(tr("This episode came without captions. Load a caption file, or connect your computer in Settings to have them made there."), style = Type.epDesc, color = Color.White.copy(alpha = 0.72f))
        CaptionBlock(app)
    }
}

private val QUEUE_ROW = 66.dp
private val LIFTED = Color(0xFF3A3A40)                       // under an episode while it's carried, so that those it passes over don't show through

/** What plays after this: the episodes lined up, which can be put in order or swiped away, then the rest of the list this one came from. */
@Composable
private fun QueuePanel(app: AppState, e: Episode) {
    val queue by app.playback.queue.collectAsState()
    val settings by app.library.settings.collectAsState()
    val episodes by app.library.episodes.collectAsState()
    var order by remember(queue) { mutableStateOf(queue) }
    val list = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val carrying = rememberCarrying(list, part = { order.map { it.id } }) { _, i, j ->
        order = order.toMutableList().apply { add(j, removeAt(i)) }
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }
    val shape = remember { RoundedCornerShape(14.dp) }
    val rest = remember(e.id, queue, episodes, settings.sort) { app.playback.following(20).filterNot { f -> queue.any { it.id == f.id } } }
    LazyColumn(Modifier.fillMaxSize(), list, flingBehavior = gliding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "title") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PanelTitle(tr("Up Next"), Modifier.weight(1f))
                if (queue.isNotEmpty()) Text(tr("Clear"), style = Type.pill, color = Color.White.copy(alpha = 0.8f), modifier = Modifier.clip(CircleShape).clickable {
                    val was = queue
                    app.playback.setQueue(emptyList())
                    app.sayUndo(tr("Cleared what was up next.")) { app.playback.setQueue(was) }
                }.padding(horizontal = 12.dp, vertical = 10.dp))
            }
        }
        if (order.isEmpty()) item(key = "none") {
            Text(tr("Nothing is lined up. Swipe an episode to the right, or hold it, to add it here."), style = Type.epDesc, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(bottom = 10.dp))
        }
        items(order, key = { it.id }) { q ->
            val held = carrying.key == q.id
            SwipeRow(app, "queue:" + q.id, start = emptyList(), end = listOf(Swipe(tr("Remove"), WebIcons.Minus, Color(0xFFE5484D)) { app.playback.unqueue(q.id) }),
                modifier = Modifier.animateItem(placementSpec = if (held) null else spring(dampingRatio = 0.84f, stiffness = 420f)).carried(held, carrying.away, shape, grow = 0.02f)) {
                QueueRow(app, q, held, onClick = { app.playback.playQueued(q) }) {
                    Icon(WebIcons.Handle, contentDescription = tr("Drag to put in order"), tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.size(44.dp).draggable(rememberDraggableState { carrying.drag(it) },
                        Orientation.Vertical, startDragImmediately = true, onDragStarted = { carrying.start(q.id) }, onDragStopped = { carrying.end(); app.playback.setQueue(order) }).padding(11.dp))
                }
            }
        }
        if (settings.autoNext && rest.isNotEmpty()) {
            item(key = "then") { Text(tr("Then, carrying on"), style = Type.meta, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(top = 16.dp, bottom = 6.dp)) }
            items(rest, key = { "rest:" + it.id }) { r -> QueueRow(app, r, held = false, onClick = { app.playback.jumpTo(r) }) {} }
        }
    }
}

@Composable
private fun QueueRow(app: AppState, q: Episode, held: Boolean, onClick: () -> Unit, end: @Composable () -> Unit) {
    val show = app.library.show(q.sid)
    Row(Modifier.fillMaxWidth().height(QUEUE_ROW).clip(RoundedCornerShape(14.dp)).background(if (held) LIFTED else Color.Transparent).clickable(onClick = onClick).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        EpisodeArt(q, show, Modifier.size(48.dp), corner = 9.dp, shadow = false, small = true)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(q.title, style = Type.cardTitle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val facts = listOf(show?.name.orEmpty(), fmtLength(q.duration)).filter { it.isNotBlank() }.joinToString(" · ")
            if (facts.isNotBlank()) Text(facts, style = Type.cardSub, color = Color.White.copy(alpha = 0.62f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        end()
    }
}
