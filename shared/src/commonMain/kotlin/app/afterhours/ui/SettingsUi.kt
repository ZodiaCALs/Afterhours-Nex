package app.afterhours.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.afterhours.core.AppInfo
import app.afterhours.core.tr
import app.afterhours.resources.Res
import app.afterhours.resources.afterhours_icon
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import kotlin.math.abs
import kotlin.math.roundToInt

/** A part of Settings, with its name and icon in the list on tablets and phones. */
private class SettingsPart(val id: String, val title: String, val icon: ImageVector, val color: Color, val content: @Composable (AppState) -> Unit)

private val PARTS: List<List<SettingsPart>> = listOf(
    listOf(
        SettingsPart("appearance", "Appearance", WebIcons.Theme, Color(0xFF6C63E8)) { AppearanceSettings(it) },
        SettingsPart("language", "Language", WebIcons.Globe, Color(0xFF2F7CF6)) { LanguageSettings(it) },
        SettingsPart("playback", "Playback", WebIcons.Play, Color(0xFFD9417C)) { PlaybackSettings(it) },
    ),
    listOf(
        SettingsPart("captions", "Captions", WebIcons.Cc, Color(0xFF4A4A52)) { CaptionSettings(it) },
        SettingsPart("translation", "Caption translation", WebIcons.Quote, Color(0xFF1F9FB5)) { TranslateSettings(it) },
        SettingsPart("computer", "Your computer", WebIcons.Computer, Color(0xFF54678F)) { CompanionSettings(it) },
    ),
    listOf(
        SettingsPart("library", "Library", WebIcons.Stack, Color(0xFFF08A24)) { LibrarySettings(it) },
        SettingsPart("storage", "Storage", WebIcons.Disk, Color(0xFF85858E)) { StorageSettings(it) },
        SettingsPart("updates", "Updates", WebIcons.Refresh, Color(0xFF2FA95B)) { UpdateSettings(it) },
    ),
    listOf(
        SettingsPart("keys", "Keyboard shortcuts", WebIcons.Keyboard, Color(0xFF85858E)) { KeySettings() },
        SettingsPart("about", "About", WebIcons.Info, Color(0xFF85858E)) { AboutSettings(it) },
    ),
)

private fun part(id: String): SettingsPart? = PARTS.firstNotNullOfOrNull { g -> g.firstOrNull { it.id == id } }

/** Whether there's room for the list of settings and the chosen part side by side. */
private val sideBySide: Boolean @Composable get() = LocalPageWidth.current >= 700.dp

/** Settings: one long page on the desktop; on tablets a list with the chosen part beside it, and on phones the list alone. */
@Composable
fun SettingsScreen(app: AppState) {
    if (LocalTouch.current) { TouchSettings(app); return }
    val outer = (gutter - 16.dp).coerceAtLeast(0.dp)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = outer, end = outer, bottom = 32.dp + LocalBottomSpace.current)) {
        CompositionLocalProvider(LocalGutter provides 16.dp) {
            PageTitle(tr("Settings"), null)
            LanguageSettings(app)
            AppearanceSettings(app)
            PlaybackSettings(app)
            CaptionSettings(app)
            TranslateSettings(app)
            ModelSettings(app)
            PhoneSettings(app)
            StorageSettings(app)
            UpdateSettings(app)
            LibrarySettings(app)
            AboutSettings(app)
        }
    }
}

@Composable
private fun TouchSettings(app: AppState) {
    PageTop(tr("Settings"))
    if (!sideBySide) {
        PageColumn { PageTitle(tr("Settings"), null); PartList(null) { app.open(Screen.PrefsPage(it)) } }
        return
    }
    val chosen = part(app.settingsPage) ?: PARTS[0][0]
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.width(LocalSideSpace.current + 320.dp).fillMaxHeight()) {
            CompositionLocalProvider(LocalGutter provides 22.dp) { PageColumn { PageTitle(tr("Settings"), null); PartList(chosen.id) { app.settingsPage = it } } }
        }
        Box(Modifier.width(0.6.dp).fillMaxHeight().background(look.sep))
        CompositionLocalProvider(LocalSideSpace provides 0.dp, LocalGutter provides 26.dp) {
            AnimatedContent(chosen, Modifier.weight(1f).fillMaxHeight(), label = "settings", transitionSpec = {
                fadeIn(tween(220, easing = Motion.EaseOut)) togetherWith fadeOut(tween(90, easing = Motion.EaseIn))
            }) { p ->
                PageColumn(beside = true) {
                    Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 780.dp)) {
                        Text(tr(p.title), style = Type.sectionTitle, color = look.text, modifier = Modifier.padding(start = gutter + 4.dp, top = 12.dp, bottom = 6.dp).semantics { heading() })
                        p.content(app)
                    }
                }
            }
        }
    }
}

/** One part of Settings on a page of its own, on phones. When there's suddenly room beside the list, it goes back there. */
@Composable
fun SettingsPartScreen(app: AppState, id: String) {
    val p = part(id) ?: return
    LaunchedEffect(id) { app.settingsPage = id }
    if (sideBySide) { LaunchedEffect(Unit) { if (app.screen is Screen.PrefsPage) app.fold() }; return }
    PageTop(tr(p.title))
    PageColumn { PageTitle(tr(p.title), null); p.content(app) }
}

/** Opens a part of Settings: beside the list where there's room for it, and otherwise on its own page. */
@Composable
fun rememberSettingsLink(app: AppState): (String) -> Unit {
    val beside by rememberUpdatedState(sideBySide)
    return remember(app) { { id ->
        app.settingsPage = id
        if (app.root != Screen.Prefs) app.tab(Screen.Prefs)
        if (!beside) app.open(Screen.PrefsPage(id))
    } }
}

/** The parts of Settings: beside the one that's [selected], or in cards when each opens a page. */
@Composable
private fun PartList(selected: String?, onOpen: (String) -> Unit) {
    val phone = LocalRoom.current == Room.Narrow
    PARTS.forEach { group ->
        val shown = group.filter { it.id != "keys" || !phone }
        if (selected == null) Group(Modifier.padding(top = 12.dp)) {
            shown.forEach { p ->
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(p.id) }.heightIn(min = 54.dp).padding(start = 14.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Tile(p)
                    Text(tr(p.title), style = Type.body, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 14.dp))
                    Icon(WebIcons.Chevright, contentDescription = null, tint = look.text3, modifier = Modifier.size(16.dp))
                }
            }
        } else Column(Modifier.padding(start = gutter - 10.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)) {
            shown.forEach { p ->
                val ia = remember { MutableInteractionSource() }
                val on = p.id == selected
                val shape = RoundedCornerShape(13.dp)
                Row(Modifier.fillMaxWidth().height(48.dp).pressable(ia, 0.98f).clip(shape).background(if (on) look.fill2 else Color.Transparent).hoverFill(ia, shape, look.fill)
                    .selectable(on, ia, null, role = Role.Tab) { onOpen(p.id) }.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Tile(p)
                    Text(tr(p.title), style = Type.body, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 13.dp))
                }
            }
        }
    }
}

@Composable
private fun Tile(p: SettingsPart) {
    Box(Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(p.color), contentAlignment = Alignment.Center) {
        Icon(p.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(19.dp))
    }
}

// ---- the pieces settings are made of ----

/** The heading over a part of Settings on the desktop's one long page. On tablets and phones the part has a page, and a title, of its own. */
@Composable
internal fun Heading(title: String, sub: String? = null) {
    if (!LocalTouch.current) SectionTitle(title, sub) else if (sub != null) Note(sub)
}

/**
 * Settings that belong together: on touch screens a card, with a fine line between its rows. On the desktop they simply follow
 * each other, unless they're a list of things, which is a [card] there too.
 */
@Composable
internal fun Group(modifier: Modifier = Modifier, card: Boolean = false, content: @Composable () -> Unit) {
    val touch = LocalTouch.current
    if (!touch && !card) { Column(modifier) { content() }; return }
    val sep = look.sep
    var lines by remember { mutableStateOf(emptyList<Int>()) }           // where one row ends and the next begins
    val outer = if (touch) modifier.padding(horizontal = gutter, vertical = 8.dp).clip(RoundedCornerShape(24.dp)) else modifier.padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(14.dp))
    Layout(content, outer.fillMaxWidth().background(look.bg2).drawWithContent {
        drawContent()
        val inset = (if (touch) 18.dp else 16.dp).toPx()
        val fine = 0.6.dp.toPx().coerceAtLeast(1f)
        lines.forEach { y -> drawRect(sep, Offset(inset, y - fine / 2), Size(size.width - inset, fine)) }
    }) { rows, c ->
        val placed = rows.map { it.measure(c.copy(minHeight = 0)) }.filter { it.height > 0 }
        val ends = ArrayList<Int>()
        var y = 0
        placed.forEach { y += it.height; ends.add(y) }
        lines = ends.dropLast(1)
        layout(c.maxWidth, y) { placed.forEachIndexed { i, p -> p.place(0, ends[i] - p.height) } }
    }
}

/** A few words about a group of settings, or under it. */
@Composable
internal fun Note(text: String, color: Color = look.text2) {
    val touch = LocalTouch.current
    Text(text, style = Type.cardSub, color = color, modifier = Modifier.padding(horizontal = if (touch) gutter + 18.dp else 16.dp, vertical = if (touch) 4.dp else 6.dp))
}

/** A small heading over a group, within a part. */
@Composable
internal fun GroupLabel(text: String) =
    Text(text, style = Type.navHead, color = look.text2, modifier = Modifier.semantics { heading() }.padding(start = gutter + 18.dp, end = gutter + 18.dp, top = 20.dp, bottom = 2.dp))

/** A row: what it's about, a few words on it, and at its end something to press. [space] is what's above and below it on the desktop. */
@Composable
internal fun SettingRow(title: String, sub: String? = null, modifier: Modifier = Modifier, space: Dp = 4.dp, end: @Composable RowScope.() -> Unit = {}) {
    val touch = LocalTouch.current
    val room = if (touch) Modifier.heightIn(min = 54.dp).padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 10.dp) else Modifier.padding(horizontal = 16.dp, vertical = space)
    Row(modifier.fillMaxWidth().then(room), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = if (touch) Type.body else LocalTextStyle.current, color = look.text)
            if (sub != null) Text(sub, style = Type.cardSub, color = look.text2, modifier = if (touch) Modifier.padding(top = 1.dp) else Modifier)
        }
        end()
    }
}

/** A setting that's on or off. On touch screens the whole row switches it. */
@Composable
fun SwitchRow(title: String, sub: String?, checked: Boolean, space: Dp = 6.dp, onChange: (Boolean) -> Unit) {
    if (LocalTouch.current) SettingRow(title, sub, Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)) { Toggle(checked, null, Modifier.clearAndSetSemantics { }) }
    else SettingRow(title, sub, space = space) { Toggle(checked, onChange) }
}

/** A setting with a few values to choose from: side by side, or on touch screens in a menu that opens from the one in use. */
@Composable
internal fun ChoiceRow(title: String, sub: String?, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    if (LocalTouch.current) {
        var open by remember { mutableStateOf(false) }
        SettingRow(title, sub, Modifier.clickable(role = Role.DropdownList) { open = true }) {
            Box {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(options.firstOrNull { it.first == selected }?.second.orEmpty(), style = Type.body, color = look.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 190.dp))
                    Icon(WebIcons.Updown, contentDescription = null, tint = look.text3, modifier = Modifier.padding(start = 3.dp).size(20.dp))
                }
                GlassMenu(open, { open = false }, width = 220.dp) { options.forEach { (value, label) -> MenuItem(label, { open = false; onSelect(value) }, checked = value == selected) } }
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(title)
        if (sub != null) Text(sub, style = Type.cardSub, color = look.text2)
        Box(Modifier.padding(top = 6.dp).horizontalScrolled()) { Choice(options, selected, onSelect) }
    }
}

/** Something a setting does when it's asked to. */
@Composable
internal fun RowButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (!LocalTouch.current) { TextButton(onClick, modifier, enabled) { Text(text) }; return }
    val ia = remember { MutableInteractionSource() }
    Box(modifier.padding(start = 6.dp).pressable(ia, 0.95f).height(36.dp).clip(CircleShape).background(look.fill).hoverFill(ia, CircleShape, look.fill)
        .clickable(ia, null, enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 15.dp), contentAlignment = Alignment.Center) {
        Text(text, style = Type.pill, color = look.accent.copy(alpha = if (enabled) 1f else 0.4f), maxLines = 1)
    }
}

/** A choice with a tick by the one in use. */
@Composable
private fun PickRow(text: String, on: Boolean, onClick: () -> Unit) =
    SettingRow(text, null, Modifier.selectable(on, role = Role.RadioButton, onClick = onClick)) { if (on) Icon(WebIcons.Check, contentDescription = null, tint = look.accent, modifier = Modifier.size(21.dp)) }

/** A slider for touch screens: a thin track, filled up to its knob. It moves by as much as a finger does, wherever that takes hold of it. */
@Composable
private fun Level(value: Float, description: String, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    val change by rememberUpdatedState(onChange)
    val now by rememberUpdatedState(value)
    var held by remember { mutableStateOf(false) }
    val at = remember { floatArrayOf(0f, 1f) }                           // where the finger has taken it, and how far the knob can go
    val grow by animateFloatAsState(if (held) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 480f), label = "level")
    val fill = look.accent
    val track = look.fill2
    Box(modifier.fillMaxWidth().height(44.dp)
        .semantics { contentDescription = description; progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f); setProgress { change(it.coerceIn(0f, 1f)); true } }
        .pointerInput(Unit) { detectTapGestures { o -> change(((o.x - 14.dp.toPx()) / at[1]).coerceIn(0f, 1f)) } }
        .draggable(rememberDraggableState { dx -> at[0] += dx / at[1]; change(at[0].coerceIn(0f, 1f)) }, Orientation.Horizontal,
            onDragStarted = { at[0] = now; held = true }, onDragStopped = { held = false })
        .drawBehind {
            val r = 14.dp.toPx()
            val h = 6.dp.toPx()
            at[1] = (size.width - r * 2).coerceAtLeast(1f)
            val x = r + at[1] * value.coerceIn(0f, 1f)
            val y = size.height / 2
            drawRoundRect(track, Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h / 2))
            drawRoundRect(fill, Offset(0f, y - h / 2), Size(x, h), CornerRadius(h / 2))
            val k = r * (1f + 0.16f * grow)
            drawCircle(Color.Black.copy(alpha = 0.10f), k + 0.8.dp.toPx(), Offset(x, y + 1.6.dp.toPx()))
            drawCircle(Color.White, k, Offset(x, y))
        })
}

@Composable
internal fun Modifier.horizontalScrolled(): Modifier = horizontalScroll(rememberScrollState())

// ---- the parts themselves (the others are in CaptionsUi.kt, Extras.kt and StageTwo.kt) ----

/** Settings › Appearance. */
@Composable
private fun AppearanceSettings(app: AppState) {
    val s by app.library.settings.collectAsState()
    val touch = LocalTouch.current
    val themes = listOf("system" to tr("System"), "light" to tr("Light"), "dark" to tr("Dark"))
    val setGlass = { v: Float -> app.library.updateSettings { it.copy(glass = v) } }
    val percent = "${(s.glass * 100).roundToInt()}%"
    val about = tr("How much the sidebar, player and tab bar let the page show through. 0% is solid.")
    Heading(tr("Appearance"))
    Group {
        val choice = @Composable { Choice(themes, s.theme) { v -> app.library.updateSettings { it.copy(theme = v) } } }
        when {
            !touch -> Box(Modifier.padding(horizontal = 16.dp)) { choice() }
            LocalCompact.current -> Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 16.dp)) {
                Text(tr("Theme"), style = Type.body, color = look.text, modifier = Modifier.padding(bottom = 10.dp))
                choice()
            }
            else -> SettingRow(tr("Theme")) { choice() }
        }
        if (touch) Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Transparency"), style = Type.body, color = look.text, modifier = Modifier.weight(1f))
                Text(percent, style = Type.body, color = look.text2)
            }
            Level(s.glass, tr("Transparency"), setGlass)
            Text(about, style = Type.cardSub, color = look.text2)
        } else {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Transparency"), style = Type.body, modifier = Modifier.weight(1f))
                Text(percent, style = Type.cardSub, color = look.text2)
            }
            Slider(value = s.glass, onValueChange = setGlass, valueRange = 0f..1f, modifier = Modifier.padding(horizontal = 16.dp),
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = look.accent, inactiveTrackColor = look.fill2))
            Text(about, style = Type.cardSub, color = look.text2, modifier = Modifier.padding(horizontal = 16.dp))
        }
        SwitchRow(tr("Reduce effects"), if (touch) tr("No blur behind the bars, menus and Now Playing: smoother on older tablets and phones.")
            else tr("No blurred cover behind Now Playing and no glow behind the page: less memory, and smoother on older computers."), s.lessEffects) { on -> app.library.updateSettings { it.copy(lessEffects = on) } }
        SwitchRow(tr("Opening animation"), null, s.intro, space = 8.dp) { on -> app.library.updateSettings { it.copy(intro = on) } }
    }
}

/** Settings › Language. */
@Composable
private fun LanguageSettings(app: AppState) {
    val s by app.library.settings.collectAsState()
    val languages = listOf("system" to tr("System"), "en" to "English", "zh-Hans" to "简体中文", "ja" to "日本語")
    val choose = { v: String -> app.library.updateSettings { it.copy(language = v) } }
    Heading(tr("Language"))
    if (LocalTouch.current) {
        Group { languages.forEach { (code, label) -> PickRow(label, s.language == code) { choose(code) } } }
        Note(tr("Podcast titles and descriptions stay as their publishers wrote them."))
    } else {
        Text(tr("Podcast titles and descriptions stay as their publishers wrote them."), style = Type.cardSub, color = look.text2, modifier = Modifier.padding(horizontal = 16.dp))
        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).horizontalScrolled()) { Choice(languages, s.language, choose) }
    }
}

/** Settings › Playback. */
@Composable
private fun PlaybackSettings(app: AppState) {
    val s by app.library.settings.collectAsState()
    Heading(tr("Playback"))
    Group {
        SwitchRow(tr("Play the next episode automatically"), null, s.autoNext, space = 4.dp) { on -> app.library.updateSettings { it.copy(autoNext = on) } }
        if (LocalTouch.current) {
            val speeds = SPEED_CHOICES.map { it.toString() to speedLabel(it) }
            ChoiceRow(tr("Speed"), null, speeds, SPEED_CHOICES.minBy { abs(it - s.speed) }.toString()) { v -> app.playback.speed(v.toFloat()) }
        }
    }
    if (LocalTouch.current) return
    Text(tr("Speed"), modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 6.dp))
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(SPEED_CHOICES) { v -> Chip(speedLabel(v), abs(s.speed - v) < 0.01f) { app.playback.speed(v) } }
    }
}

/** Settings › Library: shows that couldn't be found, and moving shows from and to other podcast apps. */
@Composable
private fun LibrarySettings(app: AppState) {
    val shows by app.library.shows.collectAsState()
    val held by remember { app.library.setup.map { it.note }.distinctUntilChanged() }.collectAsState(app.library.setup.value.note)
    val missing = shows.count { it.status == "missing" }
    val pending = shows.count { it.status == "pending" }
    val found = when {
        missing > 0 -> "$missing show${if (missing > 1) "s" else ""} couldn’t be found automatically."
        pending > 0 -> "Still looking for $pending show${if (pending > 1) "s" else ""}."
        else -> "Every show on your shelf was found."
    }
    Heading(tr("Library"))
    Group {
        SettingRow(tr(found), tr(held).ifBlank { null }) {
            RowButton(tr("Look again"), enabled = missing > 0) { val n = app.library.retryMissing(); app.say(tr(if (n > 0) "Looking for $n show${if (n > 1) "s" else ""} again…" else "Nothing is missing.")) }
        }
        SettingRow(tr("Import OPML"), tr("Add shows from another podcast app.")) {
            RowButton(tr("Import…")) { app.withFile { app.platform.openFile(listOf("opml", "xml"))?.let { app.takeOpml(it.bytes.decodeToString()) } } }
        }
        SettingRow(tr("Export OPML"), tr("Save your shows for another podcast app.")) {
            RowButton(tr("Export…")) { app.withFile(saving = true) { if (app.platform.saveFile("AfterhoursNex.opml", app.library.exportOpml().encodeToByteArray())) app.say(tr("Saved your shows.")) } }
        }
    }
}

/** Settings › Keyboard shortcuts. */
@Composable
private fun KeySettings() {
    ShortcutList(Modifier.padding(horizontal = gutter, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(look.bg2).padding(horizontal = 18.dp, vertical = 14.dp))
    Note(tr("Hold Ctrl or ⌘ for a moment to see these anywhere in the app."))
}

/** Settings › About. */
@Composable
private fun AboutSettings(app: AppState) {
    Heading(tr("About"))
    val version = tr("${AppInfo.NAME} ${AppInfo.VERSION} for ${app.platform.name}.")
    if (!LocalTouch.current) { Text(version, modifier = Modifier.padding(horizontal = 16.dp), style = Type.epDesc, color = look.text2); return }
    Column(Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource(Res.drawable.afterhours_icon), contentDescription = null, modifier = Modifier.size(96.dp).clip(RoundedCornerShape(23.dp)))
        Text(AppInfo.NAME, style = Type.sectionTitle, color = look.text, modifier = Modifier.padding(top = 16.dp))
        Text(version, style = Type.sectionSub, color = look.text2, modifier = Modifier.padding(top = 3.dp))
        Text(tr(AppInfo.SLOGAN), style = Type.sectionSub, color = look.text3, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 18.dp).widthIn(max = 340.dp))
    }
    if (AppInfo.REPO.isNotBlank()) Group {
        SettingRow(tr("AfterhoursNex on GitHub"), null, Modifier.clickable(role = Role.Button) { app.platform.openUrl("https://github.com/${AppInfo.REPO}") }) {
            Icon(WebIcons.Expand, contentDescription = null, tint = look.text3, modifier = Modifier.size(19.dp))
        }
    }
}
