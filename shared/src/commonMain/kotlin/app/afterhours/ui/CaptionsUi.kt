package app.afterhours.ui

import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.hoverable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.afterhours.core.*
import kotlinx.coroutines.launch

/** Caption status and actions in Now Playing: what's happening, and loading, making or stopping captions. */
@Composable
fun CaptionBlock(app: AppState) {
    val cap by app.playback.captions.collectAsState()
    val scope = rememberCoroutineScope()
    val engine = app.platform.captions
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        when {
            cap.working -> {
                Text(tr(cap.status), style = Type.cardSub, color = Color.White.copy(alpha = 0.72f))
                Box(Modifier.padding(top = 8.dp).widthIn(max = 320.dp).fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f))) {
                    if (cap.progress >= 0f) Box(Modifier.fillMaxWidth(cap.progress.coerceIn(0f, 1f)).fillMaxHeight().background(Color.White))
                }
            }
            cap.error.isNotBlank() -> Text(tr(cap.error), style = Type.cardSub, color = Color(0xFFFF8A8A))
            cap.status.isNotBlank() && cap.cues.isEmpty() -> Text(tr(cap.status), style = Type.cardSub, color = Color.White.copy(alpha = 0.6f))
        }
        Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassPill(tr("Load captions"), WebIcons.File) {
                scope.launch {
                    val f = app.platform.openFile(listOf("vtt", "srt", "json")) ?: return@launch
                    app.say(tr(if (app.playback.useCaptionFile(f.name, f.bytes)) "Loaded captions from ${f.name}." else "That file has no timed captions I can read."))
                }
            }
            TranslatePill(app)
            if (engine != null) when {
                cap.working && cap.source == "auto" -> GlassPill(tr("Stop"), WebIcons.Stop) { app.playback.stopCaptions() }
                cap.cues.isEmpty() -> GlassPill(tr("Caption this episode"), WebIcons.Wave) { app.playback.autoCaption() }
                cap.source == "auto" -> GlassPill(tr("Redo captions"), WebIcons.Refresh) { app.playback.autoCaption() }
            }
        }
        if (cap.source.isNotBlank() && cap.cues.isNotEmpty()) {
            Text(tr(when { cap.source == "feed" -> "Captions from the show’s transcript"; cap.source == "file" -> "Captions from your file"
                LocalTouch.current -> "Auto captions, made on your computer"; else -> "Auto captions, made on this computer" }),
                style = Type.meta, color = Color.White.copy(alpha = 0.5f), modifier = Modifier.padding(top = 10.dp))
        }
    }
}

@Composable
private fun GlassPill(text: String, icon: ImageVector?, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    val touch = LocalTouch.current
    Row(Modifier.pressable(ia).height(if (touch) 40.dp else 32.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)).hoverFill(ia, CircleShape, Color.White.copy(alpha = 0.1f))
        .clickable(ia, null, onClick = onClick).padding(horizontal = if (touch) 16.dp else 14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(if (touch) 18.dp else 15.dp)); Spacer(Modifier.width(if (touch) 8.dp else 6.dp)) }
        Text(text, style = Type.pill, color = Color.White, maxLines = 1)
    }
}

/**
 * The captions as the web app rolls them: every line in a list whose edges fade out, the spoken one bright and
 * full-size, the others dimmed and a touch smaller. The list glides each new line to a third of the way down;
 * scroll it yourself and it waits until you've been still for a few seconds. Tap a line to go there.
 */
@Composable
fun Lyrics(app: AppState, cues: List<Cue>, modifier: Modifier = Modifier, compact: Boolean = false) {
    val state = app.playback.state.collectAsState()
    val active by remember(cues) { derivedStateOf { Captions.at(cues, state.value.positionMs) } }
    val settings by app.library.settings.collectAsState()
    val version by app.translator.version.collectAsState()
    val target = if (settings.translateTo == "auto") I18n.lang else settings.translateTo
    LaunchedEffect(active.coerceAtLeast(0), settings.translate, target, cues.size) {
        if (settings.translate) app.translateAhead(cues, active.coerceAtLeast(0), target, settings)
    }
    val list = rememberLazyListState()
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var wasDragged by remember { mutableStateOf(false) }
    var heldUntil by remember { mutableStateOf(0L) }
    LaunchedEffect(dragged) {
        if (dragged) wasDragged = true else if (wasDragged) { heldUntil = Clock.now() + 3500; wasDragged = false }
    }
    // The follower: whenever the spoken line, the captions or the translations change, ease the spoken line to its place,
    // moving a share of the remaining distance each frame. One motion only, so nothing restarts or races when lines grow
    // as translations arrive; and it asks for frames only until the line is in place.
    val activeNow by rememberUpdatedState(active)
    val countNow by rememberUpdatedState(cues.size)
    LaunchedEffect(list) {
        snapshotFlow { Triple(activeNow, version, countNow) }.collectLatest {
            var last = 0L
            while (true) {
                val idx = activeNow
                if (idx < 0 || dragged || Clock.now() < heldUntil) break
                val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == idx }
                if (info == null) { list.scrollToItem(idx); break }          // far away (a seek): go straight there
                val distance = info.offset.toFloat()                          // 0 puts the line exactly at the lead
                if (kotlin.math.abs(distance) < 0.5f) break
                val moved = withFrameNanos { now ->
                    val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceIn(0.001f, 0.05f)
                    last = now
                    list.dispatchRawDelta(distance * (1f - kotlin.math.exp(-dt / 0.14f)))
                }
                if (kotlin.math.abs(moved) < 0.01f) break                     // at an end of the list: nothing more to do
            }
        }
    }
    BoxWithConstraints(modifier.fadingEdges(0.14f, if (compact) 0.7f else 0.78f)) {
        val lead = maxHeight * (if (compact) 0.3f else 0.32f)
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), flingBehavior = gliding(), contentPadding = PaddingValues(top = lead, bottom = maxHeight * (if (compact) 0.6f else 0.45f))) {
            itemsIndexed(cues, key = { i, _ -> i }) { i, cue ->
                val speaker = cue.speaker.isNotBlank() && cue.speaker != cues.getOrNull(i - 1)?.speaker
                val translated = if (settings.translate && version >= 0) app.translator.get(cue.text.trim(), target)?.takeIf { it != cue.text.trim() } else null
                LyricLine(cue, speaker, i == active, compact, settings.translate, translated) { app.playback.seek(cue.start) }
            }
        }
    }
}

@Composable
private fun LyricLine(cue: Cue, speaker: Boolean, active: Boolean, compact: Boolean, translating: Boolean, translated: String?, onClick: () -> Unit) {
    val ia = remember { MutableInteractionSource() }
    val hovered by ia.collectIsHoveredAsState()
    val color by animateColorAsState(when { active -> Color.White; hovered -> Color.White.copy(alpha = 0.58f); else -> Color.White.copy(alpha = 0.32f) },
        tween(420, easing = Motion.EaseStd), label = "lyric")
    val scale by animateFloatAsState(if (active) 1f else 0.975f, tween(520, easing = Motion.EaseOut), label = "lyric")
    val second by animateColorAsState(if (active) Color.White.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.24f), tween(420, easing = Motion.EaseStd), label = "lyric")
    val large = LocalTouch.current && !compact       // there's room for bigger lines beside the cover on a tablet
    val family = Type.body.fontFamily
    Column(Modifier.fillMaxWidth().padding(bottom = if (compact) 18.dp else 22.dp)
        .graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0.5f) }
        .hoverable(ia).clickable(ia, null, onClick = onClick)) {
        if (speaker) Text(cue.speaker, style = Type.meta.copy(fontSize = 13.sp, letterSpacing = 0.02.em), color = Color.White.copy(alpha = 0.55f),
            modifier = Modifier.padding(bottom = 4.dp))
        Text(cue.text, color = color, modifier = Modifier.widthIn(max = if (large) 640.dp else 560.dp),
            style = TextStyle(fontSize = if (compact) 20.sp else if (large) 30.sp else 26.sp, lineHeight = if (compact) 26.sp else if (large) 38.sp else 34.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-0.015).em, fontFamily = family))
        // with translation on, the line below is always there (empty until it arrives), so lines don't grow and push the list
        if (translating) Text(translated ?: " ", color = if (translated == null) Color.Transparent else second, minLines = 1, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp).widthIn(max = 600.dp),
            style = TextStyle(fontSize = if (compact) 16.sp else 19.sp, lineHeight = if (compact) 21.sp else 25.sp, fontWeight = FontWeight.SemiBold, fontFamily = family))
    }
}

/** Fades the top and bottom of a scrolling list into the background, like the web's mask-image. */
private fun Modifier.fadingEdges(top: Float, bottom: Float): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(Brush.verticalGradient(0f to Color.Transparent, top to Color.Black, bottom to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
    }

/** The speech models a paired computer can be asked to use. */
private val MODELS = listOf("tiny", "base", "small", "medium", "large-v3-turbo", "large-v3")

/** Settings › Captions, including Pro mode. On tablets and phones the captions are made on a paired computer. */
@Composable
fun CaptionSettings(app: AppState) {
    val s by app.library.settings.collectAsState()
    val engine = app.platform.captions
    val touch = LocalTouch.current
    Heading(tr("Captions"))
    Group {
        SwitchRow(tr("Show captions"), tr("The current line in Now Playing."), s.captions) { on -> app.library.updateSettings { it.copy(captions = on) } }
        if (engine != null) {
            SwitchRow(tr("Auto captions"), if (touch) tr("When an episode has no captions, your computer listens to it and writes them. Both need to be on the same Wi-Fi.")
                else tr("When an episode has no captions, recognise the speech on this computer with Whisper. The speech model downloads once."), s.autoCaptions) { on ->
                app.library.updateSettings { it.copy(autoCaptions = on) }
            }
            if (!s.pro) {
                ChoiceRow(tr("Recognition quality"), tr("Automatic uses base for most shows and small for Japanese and Chinese ones."),
                    listOf("auto" to tr("Automatic"), "base" to tr("Fast"), "small" to tr("Accurate"), "medium" to tr("Most accurate")), s.captionModel) { v -> app.library.updateSettings { it.copy(captionModel = v) } }
            }
            SwitchRow(tr("Pro mode"), tr("Choose the speech model and fine-tune how it listens."), s.pro) { on -> app.library.updateSettings { it.copy(pro = on) } }
        }
    }
    if (engine == null) {
        if (touch) {
            val open = rememberSettingsLink(app)
            Note(tr("For episodes that have none, captions can be made on your computer. Shows’ own transcripts and caption files work without it."))
            Pill(tr("Connect your computer"), WebIcons.Computer, filled = false, onClick = { open("computer") }, modifier = Modifier.padding(horizontal = gutter, vertical = 8.dp))
        } else Note(tr("Auto captions need the desktop app, on Windows, macOS or Linux. Shows’ own transcripts and caption files work here."))
        return
    }
    if (s.pro) ProSettings(app, engine)
    Group {
        SettingRow(tr("Saved auto captions"), if (touch) tr("Kept on this device, so they load instantly next time.") else tr("Kept on this computer, so they load instantly next time.")) {
            RowButton(tr("Delete")) { val n = app.library.clearSavedCaptions(); app.say(tr(if (n > 0) "Deleted $n saved captions." else "There were no saved captions.")) }
        }
    }
}

/** Pro mode: the speech model, and everything about how it listens. */
@Composable
private fun ProSettings(app: AppState, engine: CaptionEngine) {
    val s by app.library.settings.collectAsState()
    val touch = LocalTouch.current
    val o = s.asr
    fun set(change: (AsrOptions) -> AsrOptions) = app.library.updateSettings { it.copy(asr = change(it.asr)) }
    Group {
        val models = engine.models.map { (name, size) -> name to "$name · $size" + if (engine.hasModel(name)) " ✓" else "" }.ifEmpty { MODELS.map { it to it } }
        ChoiceRow(tr("Model"), tr("Bigger models are more accurate and slower."), models, o.model) { v -> set { it.copy(model = v) } }
        ChoiceRow(tr("Spoken language"), tr("Automatic detects it from the episode."), listOf("auto" to tr("Automatic"), "en" to tr("English"), "ja" to tr("日本語"), "zh" to tr("中文"), "ko" to tr("한국어"),
            "fr" to tr("Français"), "de" to tr("Deutsch"), "es" to tr("Español"), "it" to tr("Italiano"), "pt" to tr("Português")), o.language) { v -> set { it.copy(language = v) } }
        SwitchRow(tr("Translate into English"), tr("Write the captions in English, whatever language is spoken."), o.translate) { on -> set { it.copy(translate = on) } }
        ChoiceRow(tr("Processor threads"), null, listOf("0" to tr("Automatic"), "2" to "2", "4" to "4", "8" to "8", "12" to "12"), o.threads.toString()) { v -> set { it.copy(threads = v.toInt()) } }
        ChoiceRow(tr("Beam size"), tr("How many guesses the model weighs at once. 1 is fastest; 5 is more careful."), listOf("1", "2", "5", "8").map { it to it }, o.beam.toString()) { v -> set { it.copy(beam = v.toInt()) } }
        ChoiceRow(tr("Temperature"), tr("Above 0 adds variety. 0 gives the steadiest results."), listOf("0.0" to "0", "0.2" to "0.2", "0.4" to "0.4"), o.temperature.toString()) { v -> set { it.copy(temperature = v.toFloat()) } }
        ChoiceRow(tr("No-speech threshold"), tr("How sure the model must be that a stretch is silent before skipping it."), listOf("0.4", "0.6", "0.8").map { it to it }, o.noSpeech.toString()) { v -> set { it.copy(noSpeech = v.toFloat()) } }
        ChoiceRow(tr("Longest line"), null, listOf("42" to tr("42 characters"), "64" to "64", "84" to "84", "120" to "120"), o.maxChars.toString()) { v -> set { it.copy(maxChars = v.toInt()) } }
        val hint = tr("e.g. Agatha Christie, Hercule Poirot")
        Column(Modifier.fillMaxWidth().padding(horizontal = if (touch) 18.dp else 16.dp, vertical = if (touch) 12.dp else 6.dp)) {
            Text(tr("Vocabulary hint"))
            Text(tr("Names and words to expect, such as hosts, guests or places."), style = Type.cardSub, color = look.text2)
            val change = { v: String -> set { it.copy(prompt = v.take(400)) } }
            if (touch) SearchBox(o.prompt, change, hint, onSubmit = {}, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), icon = null)
            else OutlinedTextField(value = o.prompt, onValueChange = change, singleLine = true, placeholder = { Text(hint) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        }
    }
    Row(Modifier.padding(horizontal = if (touch) (gutter - 6.dp).coerceAtLeast(0.dp) else 8.dp, vertical = if (touch) 6.dp else 0.dp)) {
        RowButton(tr("Reset to defaults")) { app.library.updateSettings { it.copy(asr = AsrOptions()) }; app.say(tr("Pro settings reset.")) }
        RowButton(tr("Re-caption this episode")) { if (app.playback.current.value == null) app.say(tr("Start an episode first.")) else app.playback.autoCaption() }
    }
}

/** Translate the captions: off, or into a language, chosen right here. */
@Composable
private fun TranslatePill(app: AppState) {
    val s by app.library.settings.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box {
        GlassPill(if (s.translate) tr("Translating · ${languageName(s.translateTo)}") else tr("Translate"), WebIcons.Globe) { open = true }
        GlassMenu(open, { open = false }, width = 220.dp) {
            MenuLabel(tr("Translate captions"))
            MenuItem(tr("Off"), { app.library.updateSettings { it.copy(translate = false) }; open = false }, checked = !s.translate)
            TRANSLATE_TO.forEach { (code, _) ->
                MenuItem(languageName(code), { app.library.updateSettings { it.copy(translate = true, translateTo = code) }; open = false }, checked = s.translate && s.translateTo == code)
            }
        }
    }
}
