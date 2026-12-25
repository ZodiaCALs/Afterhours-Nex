package app.afterhours.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import app.afterhours.core.*
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How often the connection has come back since the app opened. */
private var reconnects by mutableIntStateOf(0)
/** Waits until the connection comes back. */
internal suspend fun reconnected() { val before = reconnects; snapshotFlow { reconnects }.first { it != before } }

/**
 * What the whole app shares, however many windows it has open and however often they come and go: the shelf, the player,
 * and the work that goes on behind them.
 */
class AppCore(val platform: Platform) {
    val trouble = CoroutineExceptionHandler { _, e -> println("Afterhours: ${e.message}") }
    /** Feeds, the directory and updates work off the main thread; one failed task never stops the others. */
    val work = CoroutineScope(SupervisorJob() + Dispatchers.Default + trouble)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + trouble)
    val library: Library
    val playback: Playback
    val translator = Translator(platform.storage)
    /** The playing episode's id, and whether it's playing: they change rarely, so lists can follow them cheaply. */
    val currentId: StateFlow<String?>
    val playingNow: StateFlow<Boolean>

    init {
        Clock.now = { platform.now() }
        Clock.utcOffsetMinutes = { platform.utcOffsetMinutes() }
        Net.charsetDecoder = { bytes, charset -> platform.decode(bytes, charset) }
        // Covers: on a computer 4% of the memory is plenty; a tablet's app gets far less memory, and scrolls through more of them. This comes
        // before anything can ask for one, as the media controls do when Android starts playback without a window.
        SingletonImageLoader.setSafe { ctx -> ImageLoader.Builder(ctx).memoryCache { MemoryCache.Builder().maxSizePercent(ctx, if (platform.touch) 0.22 else 0.04).build() }.build() }
        library = Library(platform.storage, work)
        library.loadSettings()                       // the rest of the shelf follows in the background
        I18n.lang = I18n.pick(library.settings.value.language, platform.locale())       // the media controls speak it too, before any window is open
        playback = Playback(platform.player, library, main)
        playback.engine = platform.captions
        Paired.link = library.settings.value.companion
        work.launch { library.load(); Covers.attach(platform.storage) }
        work.launch { library.settings.collect { s -> Paired.link = s.companion; playback.engine = platform.captions } }
        if (platform.touch) main.launch { playback.restore() }
        currentId = playback.current.map { it?.id }.distinctUntilChanged().stateIn(work, SharingStarted.Eagerly, playback.current.value?.id)
        playingNow = playback.state.map { it.playing }.distinctUntilChanged().stateIn(work, SharingStarted.Eagerly, false)
    }

    /** A window opened, or came back: finish finding the poster shows, and look for new episodes and releases that are due. */
    fun wake() { work.launch { library.ready.first { it }; library.startSetup(); checkUpdates(force = false) } }

    /** The connection is back, or better than it was: what was waiting for it goes on. */
    fun online() { reconnects++; wake() }

    // ---- updates: a new release on GitHub ----
    private val _update = MutableStateFlow<Release?>(null)
    val update: StateFlow<Release?> = _update
    var updateNote by mutableStateOf("")
    @Volatile private var checking: Job? = null

    /** Looks for a newer release, at most about once a day unless [force]d. */
    fun checkUpdates(force: Boolean) {
        val s = library.settings.value
        if (!force && (!s.checkUpdates || Clock.now() - s.lastUpdateCheck < 20 * 3_600_000L || checking?.isActive == true)) return
        val repo = s.updateRepo.ifBlank { AppInfo.REPO }
        if (repo.isBlank()) { if (force) updateNote = "Add the GitHub repository AfterhoursNex is released from."; return }
        updateNote = if (force) "Checking…" else ""
        checking = work.launch {
            try {
                val r = Updates.latest(repo, platform.name)
                library.updateSettings { it.copy(lastUpdateCheck = Clock.now()) }
                _update.value = r?.takeIf { Updates.newer(it.version, AppInfo.VERSION) && (force || it.version != s.skippedVersion) }
                updateNote = if (_update.value == null) "AfterhoursNex is up to date." else ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateNote = e.message ?: "Couldn’t check for updates."
            }
        }
    }

    fun skipUpdate() {
        val r = _update.value ?: return
        library.updateSettings { it.copy(skippedVersion = r.version) }
        _update.value = null
    }

    /** Translates the lines around the one being spoken, in the background. */
    fun translateAhead(cues: List<Cue>, active: Int, target: String, s: Settings) {
        if (cues.isEmpty()) return
        val from = (active - 1).coerceAtLeast(0)
        val lines = cues.subList(from.coerceAtMost(cues.size), (from + 6).coerceAtMost(cues.size)).map { it.text }
        work.launch { translator.ensure(lines, target, s) }
    }

    /** Everything that can be cleaned, with its size. */
    fun cacheItems(ctx: PlatformContext): List<CacheItem> {
        val st = platform.storage
        fun stored(id: String, label: String, names: List<String>, note: String, everyday: Boolean) = CacheItem(id, label, names.sumOf { st.bytes(it) }, names.size, note, everyday)
        val art = runCatching { SingletonImageLoader.get(ctx).diskCache?.size }.getOrNull() ?: 0L
        return listOf(
            CacheItem("art", "Cover art", art, -1, "Downloaded again as you browse.", true),
            stored("episodes", "Episode lists", library.fetchedLists(), "Downloaded again from each show’s feed.", true),
            stored("translations", "Caption translations", st.list("tr-"), "Translated again when needed.", true),
            stored("captions", "Saved captions", st.list("cap-"), "Transcripts, your caption files and auto captions, kept so they load instantly.", false),
        ) + platform.cacheItems()
    }

    fun clearCache(id: String, ctx: PlatformContext): Boolean = when (id) {
        "art" -> runCatching { SingletonImageLoader.get(ctx).let { it.diskCache?.clear(); it.memoryCache?.clear() } }.isSuccess
        "episodes" -> { library.clearEpisodeCache(); true }
        "translations" -> { translator.clear(); true }
        "captions" -> { library.clearSavedCaptions(); true }
        else -> platform.clearCache(id)
    }
}

/** The pages that have a place in the sidebar or the tab bar. */
val ROOTS: List<Screen> = listOf(Screen.Home, Screen.Discover, Screen.Shelf, Screen.Stations, Screen.Search, Screen.Prefs)

/** A page that's open, with a number of its own, so its scroll position stays with it. */
@Serializable
data class Place(val screen: Screen, val id: Int)

/** What a window has open, written down so it can be put back when Android has had to close the app. */
@Serializable
private data class Places(val root: Screen = Screen.Home, val pages: List<List<Place>> = emptyList(), val settings: String = "", val panel: String? = null)

/** One window: the pages open in it, and what's showing over them. */
@Stable
class AppState(val core: AppCore, val scope: CoroutineScope, saved: String = "") {
    val platform: Platform get() = core.platform
    val library: Library get() = core.library
    val playback: Playback get() = core.playback
    val translator: Translator get() = core.translator
    val currentId: StateFlow<String?> get() = core.currentId
    val playingNow: StateFlow<Boolean> get() = core.playingNow
    val update: StateFlow<Release?> get() = core.update
    val updateNote: String get() = core.updateNote
    fun checkUpdates(force: Boolean) = core.checkUpdates(force)
    fun skipUpdate() = core.skipUpdate()
    fun translateAhead(cues: List<Cue>, active: Int, target: String, s: Settings) = core.translateAhead(cues, active, target, s)
    fun cacheItems(ctx: PlatformContext): List<CacheItem> = core.cacheItems(ctx)
    fun clearCache(id: String, ctx: PlatformContext): Boolean = core.clearCache(id, ctx)

    // ---- the pages. On touch screens each tab keeps its own, as on iPadOS; on the desktop a tab starts afresh ----
    private var lastId = ROOTS.size
    private val stacks: Map<Screen, SnapshotStateList<Place>> = ROOTS.withIndex().associate { (i, r) -> r to mutableStateListOf(Place(r, i)) }
    var root by mutableStateOf<Screen>(Screen.Home)
        private set
    /** The pages open in the current tab, the one on screen last. */
    val pages: SnapshotStateList<Place> get() = stacks.getValue(root)
    val screen: Screen get() = pages.last().screen
    var nowPlaying by mutableStateOf(false)
    /** Words, or a link, waiting for the Search page to look them up. */
    var searchTerm by mutableStateOf("")
    /** The last search, kept while other tabs are looked at (touch screens). */
    val finder = Finder()
    val snackbar = SnackbarHostState()

    fun tab(s: Screen) {
        val open = stacks.getValue(s)
        drawer = false
        when {
            !platform.touch -> { while (open.size > 1) open.removeAt(open.lastIndex); root = s }
            s != root -> { settle(); root = s; arrive() }
            open.size > 1 -> { while (open.size > 2) open.removeAt(1); back() }        // a second tap goes back to the tab's first page…
            else -> head?.let { h -> scope.launch { h.toTop() } }                       // …and another, to the top of it
        }
    }

    fun open(s: Screen) {
        if (platform.touch) {
            drawer = false
            if (screen == s) return                  // a double tap opens a page once
            leaving = null
        }
        pages.add(Place(s, ++lastId))
        if (platform.touch) travelTo(0f, from = 1f)
    }

    /** Puts [s] where the page on screen is, as when a preview becomes a show on the shelf. */
    fun swap(s: Screen) { if (pages.size > 1) { pages[pages.lastIndex] = Place(s, ++lastId); if (platform.touch) arrive() } else open(s) }

    /** Closes the page on screen without any movement, as when turning the tablet has made room for it beside the one it came from. */
    fun fold() { if (pages.size > 1) { settle(); pages.removeAt(pages.lastIndex) } }

    /** Shows what was chosen in the sidebar: a show takes the place of the one that was open. */
    fun show(s: Screen) {
        if (!platform.touch) { if (screen is Screen.ShowPage) pages.removeAt(pages.lastIndex); open(s); return }
        drawer = false
        if (screen == s) return
        settle()
        while (pages.size > 1) pages.removeAt(pages.lastIndex)
        pages.add(Place(s, ++lastId))
        arrive()
    }

    /** Whether a page is still open somewhere in this window. */
    fun holds(id: Int): Boolean = stacks.values.any { s -> s.any { it.id == id } }

    /** Whether going back would do anything here, rather than leave the app. */
    val canGoBack: Boolean get() = shortcuts || menu != null || modals.any { it.open } || nowPlaying || drawer || pages.size > 1 || platform.touch && root != Screen.Home

    fun back(): Boolean {
        val m = menu
        val top = modals.lastOrNull { it.open }
        when {
            shortcuts -> shortcuts = false
            m != null -> m.close()
            top != null -> top.dismiss()
            nowPlaying -> nowPlaying = false
            drawer -> drawer = false
            pages.size > 1 -> closePage()
            platform.touch && root != Screen.Home -> { settle(); root = Screen.Home; arrive() }
            else -> return false
        }
        return true
    }

    /** Goes back to the page before this one, whatever is showing over them. */
    fun closePage() {
        if (pages.size < 2) return
        val gone = pages.removeAt(pages.lastIndex)
        if (platform.touch) { leaving = gone; travelTo(1f, from = travel) }
    }

    /** Opens what another app sent: a link becomes a show to look at, and words are searched for. */
    fun receive(i: Incoming) {
        nowPlaying = false
        when (i) {
            is Incoming.Link -> open(Screen.Preview(title = hostOf(i.url), feedUrl = i.url))
            is Incoming.Words -> search(i.text)
        }
    }

    fun search(words: String) { searchTerm = words.trim(); if (root != Screen.Search || pages.size > 1) tab(Screen.Search) }

    /** Audio files from this device, as a show of their own, which opens. With [play], the first of them starts. */
    fun takeAudio(files: List<LocalAudio>, play: Boolean = false) {
        if (files.isEmpty()) return
        val s = library.addLocal(files)
        say(tr("Imported ${files.size} audio file${if (files.size > 1) "s" else ""}."))
        if (screen != Screen.ShowPage(s.sid)) open(Screen.ShowPage(s.sid))
        if (play) library.episodes.value[s.sid]?.firstOrNull { it.url == files.first().uri }?.let { playback.listen(it) }
    }

    /** The shows in another podcast app's OPML file. */
    fun takeOpml(text: String) {
        val n = library.importOpml(text)
        say(tr(if (n > 0) "Imported $n show${if (n > 1) "s" else ""}." else "No new shows in that file."))
    }

    // ---- moving between pages, on touch screens ----
    /** How far the top page is from its place: 0 when it's there, 1 when it has slid off to the right. */
    var travel by mutableFloatStateOf(0f)
        private set
    /** The page that has just been closed, until it's out of sight. */
    var leaving by mutableStateOf<Place?>(null)
        private set
    /** 0 just after changing tabs and 1 a moment later, as the new page fades in. */
    var arriving by mutableFloatStateOf(1f)
        private set
    /** How far the system's back gesture has come over Now Playing, which gives way to it a little. */
    var nudge by mutableFloatStateOf(0f)
        private set
    private var trip: Job? = null
    private var arrival: Job? = null

    private fun travelTo(target: Float, from: Float, velocity: Float = 0f) {
        trip?.cancel()
        openRow = null
        travel = from                                // straight away, so the page never shows for a frame where it's going to be
        trip = scope.launch {
            animate(from, target, velocity, spring(dampingRatio = 1f, stiffness = 330f, visibilityThreshold = 0.0005f)) { v, _ -> travel = v.coerceIn(0f, 1f) }
            if (leaving != null) { leaving = null; travel = 0f }
        }
    }

    private fun settle() { trip?.cancel(); openRow = null; leaving = null; travel = 0f }

    private fun arrive() {
        arrival?.cancel()
        arriving = 0f
        arrival = scope.launch { animate(0f, 1f, animationSpec = tween(260, easing = Motion.EaseOut)) { v, _ -> arriving = v } }
    }

    /** Whether a finger can pull the page on screen away to the right. */
    val canDragBack: Boolean get() = pages.size > 1 && leaving == null && !nowPlaying && menu == null && modals.none { it.open } && !drawer

    /** The page follows the finger, or the system's back gesture; [endBack] says whether it was carried through. */
    fun dragBack(fraction: Float) {
        if (canDragBack) { trip?.cancel(); travel = fraction.coerceIn(0f, 1f) }
        else if (nowPlaying && !shortcuts && menu == null && modals.none { it.open }) nudge = fraction.coerceIn(0f, 1f)
    }
    fun endBack(done: Boolean, velocity: Float = 0f) {
        if (nudge > 0f) scope.launch { animate(nudge, 0f, animationSpec = tween(220, easing = Motion.EaseOut)) { v, _ -> nudge = v } }
        if (!canDragBack) { if (done) back(); return }
        if (!done) { if (travel > 0f) travelTo(0f, from = travel, velocity = velocity); return }
        val gone = pages.removeAt(pages.lastIndex)
        leaving = gone
        travelTo(1f, from = travel, velocity = velocity)
    }

    // ---- what the touch layouts keep for each window ----
    /** The page on screen: its title, and how far it has scrolled. */
    var head by mutableStateOf<PageHead?>(null)
    /** The sidebar, slid over the page on windows too narrow to keep it open. */
    var drawer by mutableStateOf(false)
    /** The menu that's open over everything, if there is one. */
    var menu by mutableStateOf<LiftedMenu?>(null)
    /** The sheets and questions on screen, the newest last. */
    val modals: SnapshotStateList<Modal> = mutableStateListOf()
    /** What a show's menu asked for, as (what, the show's id): "rename", "cover", "group", "source" or "remove". */
    var asking by mutableStateOf<Pair<String, String>?>(null)
    /** The row whose swipe actions are showing. */
    var openRow by mutableStateOf<Any?>(null)
    /** The keyboard shortcuts, while Ctrl or ⌘ is held. */
    var shortcuts by mutableStateOf(false)
    /** The part of Settings that's open next to the list. */
    var settingsPage by mutableStateOf("")
    /** What Now Playing shows beside the cover: "captions", "queue", "notes" or "" for nothing; null until the listener has chosen. */
    var panel by mutableStateOf<String?>(null)

    init {
        val places = if (saved.isBlank()) null else runCatching { JSON.decodeFromString(Places.serializer(), saved) }.getOrNull()
        if (places != null) {
            ROOTS.zip(places.pages).forEach { (r, open) -> if (open.firstOrNull()?.screen == r) stacks.getValue(r).addAll(open.drop(1)) }
            lastId = maxOf(lastId, stacks.values.maxOf { s -> s.maxOf { it.id } })
            if (places.root in ROOTS) root = places.root
            settingsPage = places.settings
            panel = places.panel
        }
    }

    fun places(): String = JSON.encodeToString(Places.serializer(), Places(root, ROOTS.map { stacks.getValue(it).toList() }, settingsPage, panel))

    fun say(text: String) { scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) } }

    /** Does something with a file the listener picks, and says so when it can't be read or written: it may have gone, or be somewhere out of reach. */
    fun withFile(saving: Boolean = false, act: suspend () -> Unit) {
        scope.launch {
            try { act() } catch (e: CancellationException) { throw e } catch (e: Exception) { say(tr(if (saving) "That file couldn’t be saved." else "That file couldn’t be opened.")) }
        }
    }

    /** A message with an Undo button. */
    fun sayUndo(text: String, undo: () -> Unit) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar(text, actionLabel = tr("Undo"), duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) undo()
        }
    }

    private companion object { val JSON = Json { ignoreUnknownKeys = true } }
}
