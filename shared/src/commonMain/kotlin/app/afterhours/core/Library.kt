package app.afterhours.core

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** How a feed looked when it was last read, so one that hasn't changed isn't downloaded or read again. */
@Serializable
internal data class FeedMark(val url: String = "", val etag: String = "", val modified: String = "", val hash: Int = 0, val at: Long = 0)

/** What Listen Now had on it: the episodes to carry on with, and the newest ones. */
@Serializable
internal data class FrontPage(val next: List<Episode> = emptyList(), val latest: List<Episode> = emptyList())

data class SetupState(val total: Int = 0, val done: Int = 0, val running: Boolean = false, val note: String = "")

/** The shelf: shows, their episodes, listening progress and settings. */
class Library(private val storage: Storage, private val scope: CoroutineScope) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val showList = ListSerializer(Show.serializer())
    private val episodeList = ListSerializer(Episode.serializer())
    private val progressMap = MapSerializer(String.serializer(), Progress.serializer())
    private val stringList = ListSerializer(String.serializer())
    private val cueList = ListSerializer(Cue.serializer())
    private val markMap = MapSerializer(String.serializer(), FeedMark.serializer())

    private val _shows = MutableStateFlow<List<Show>>(emptyList())
    val shows: StateFlow<List<Show>> = _shows.asStateFlow()
    private val _episodes = MutableStateFlow<Map<String, List<Episode>>>(emptyMap())
    val episodes: StateFlow<Map<String, List<Episode>>> = _episodes.asStateFlow()
    private val _progress = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val progress: StateFlow<Map<String, Progress>> = _progress.asStateFlow()
    private val _settings = MutableStateFlow(Settings())
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    private val _setup = MutableStateFlow(SetupState())
    val setup: StateFlow<SetupState> = _setup.asStateFlow()
    private val _loading = MutableStateFlow<Set<String>>(emptySet())
    val loading: StateFlow<Set<String>> = _loading.asStateFlow()
    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()
    @Volatile private var removed: Set<String> = emptySet()
    private val marks = MutableStateFlow<Map<String, FeedMark>>(emptyMap())

    private val _ready = MutableStateFlow(false)
    /** True once the shows, progress and settings have been read. The episode lists follow; [complete] says when they're all in. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()
    private val _complete = MutableStateFlow(false)
    val complete: StateFlow<Boolean> = _complete.asStateFlow()

    /** The front page as it was last. It stands in until every list has been read, so Listen Now is all there from the first moment. */
    private val front = MutableStateFlow<FrontPage?>(null)
    /** Episodes started but not finished, most recent first. Worked out in the background, whenever progress or the shelf changes. */
    val upNext: StateFlow<List<Episode>> = combine(_progress, _episodes, front) { _, _, was -> was?.let { underway(it.next) } ?: findUpNext() }
        .distinctUntilChanged().flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, emptyList())
    /** The newest episodes across the shelf. */
    val latest: StateFlow<List<Episode>> = combine(_episodes, front) { _, was -> was?.latest ?: findLatest() }
        .distinctUntilChanged().flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, emptyList())

    private var settingsRead = false
    /** Reads only the settings: quick, and the first frame needs them for its colours and language. */
    fun loadSettings() {
        _settings.value = read("settings.json") { json.decodeFromString(Settings.serializer(), it) } ?: Settings()
        settingsRead = true
    }

    /** Reads the shelf in the background: the shows and progress first, then the episode lists, several at once. */
    suspend fun load() = withContext(Dispatchers.Default) {
        if (!settingsRead) loadSettings()
        // Android can have an episode playing before this has run (resumed from its media controls), so what's here already is kept
        val listened = read("progress.json") { json.decodeFromString(progressMap, it) }.orEmpty()
        _progress.update { now -> listened + now }
        val marked = read("feeds.json") { json.decodeFromString(markMap, it) }.orEmpty()
        marks.update { now -> marked + now }
        removed = removed + read("removed.json") { json.decodeFromString(stringList, it) }.orEmpty()
        val saved = read("shows.json") { json.decodeFromString(showList, it) }
        val shows = saved.orEmpty().distinctBy { it.sid }.toMutableList()
        val have = shows.mapTo(HashSet()) { it.sid }
        for (p in Catalog.data.presets) {   // poster shows not on the shelf yet, unless they were removed
            val sid = "p-" + p.key
            if (sid !in have && p.key !in removed)
                shows.add(Show(sid = sid, title = p.title, author = p.author.ifBlank { p.artist }, cat = p.cat, preset = p.key, status = "pending", link = p.site))
        }
        _shows.update { now -> shows + now.filter { n -> shows.none { it.sid == n.sid } } }
        if (saved == null) saveShows()
        val was = read("front.json") { json.decodeFromString(FrontPage.serializer(), it) }
        if (was != null && was.latest.isNotEmpty()) bringBack(was)
        _ready.value = true
        early.getAndUpdate { null }.orEmpty().forEach { (name, text) -> storage.write(name, text) }
        for (part in shows.chunked(12)) {
            val lists = coroutineScope { part.map { s -> async { s.sid to readEpisodes(s.sid) } }.awaitAll() }
            _episodes.update { now -> lists.toMap() + now }      // a list that was refreshed meanwhile is newer: it stays
        }
        front.value = null
        _complete.value = true
        scope.launch { keepFront(was) }
    }

    /** Puts the front page back as it was, without the shows that have gone since, and waits until it's there to be seen. */
    private suspend fun bringBack(was: FrontPage) {
        val here = _shows.value.mapTo(HashSet()) { it.sid }
        val page = FrontPage(was.next.filter { it.sid in here }, was.latest.filter { it.sid in here })
        front.value = page
        withTimeoutOrNull(300) { latest.first { it == page.latest }; upNext.first { it == underway(page.next) } }
    }

    /** Writes the front page down whenever it changes, for the next time the app opens. */
    private suspend fun keepFront(was: FrontPage?) {
        var kept = was
        combine(upNext, latest, ::FrontPage).collect { page ->
            if (page != kept) { kept = page; storage.write("front.json") { json.encodeToString(FrontPage.serializer(), page) } }
        }
    }

    private fun underway(list: List<Episode>): List<Episode> = _progress.value.let { heard -> list.filter { heard[it.id]?.done == false } }

    private fun readEpisodes(sid: String): List<Episode> =
        read("eps-$sid.json") { newestFirst(json.decodeFromString(episodeList, it).distinctBy { e -> e.id }) } ?: emptyList()

    private inline fun <T> read(name: String, parse: (String) -> T): T? = try { storage.read(name)?.let(parse) } catch (e: Exception) { null }

    /** What was to be written before the shelf had been read. It waits until then, so a half-empty shelf never replaces the saved one; null from then on. */
    private val early = MutableStateFlow<Map<String, () -> String>?>(emptyMap())
    private fun keep(name: String, text: () -> String) {
        early.update { it?.plus(name to text) }
        if (early.value == null) storage.write(name, text)
    }

    private fun saveShows() = keep("shows.json") { json.encodeToString(showList, _shows.value) }
    private fun saveEpisodes(sid: String) = storage.write("eps-$sid.json") { json.encodeToString(episodeList, _episodes.value[sid].orEmpty()) }
    private fun saveRemoved() = keep("removed.json") { json.encodeToString(stringList, removed.toList()) }

    @Volatile private var unsaved = false
    /** Writes any listening progress that's only in memory so far. The app calls this when it goes to the background or closes. */
    fun saveProgress() {
        if (!unsaved) return
        unsaved = false
        keep("progress.json") { json.encodeToString(progressMap, _progress.value) }
    }

    // ---- reading ----
    fun show(sid: String): Show? = _shows.value.firstOrNull { it.sid == sid }

    /** A show's episodes by id, put together the first time one is looked for, and again only when that show's list changes. */
    private class Index(val list: List<Episode>) { val byId: Map<String, Episode> = list.associateBy { it.id } }
    private val indexes = MutableStateFlow<Map<String, Index>>(emptyMap())
    private fun index(sid: String, list: List<Episode>): Index =
        indexes.value[sid]?.takeIf { it.list === list } ?: Index(list).also { fresh -> indexes.update { it + (sid to fresh) } }

    fun episode(id: String): Episode? = _episodes.value.entries.firstNotNullOfOrNull { (sid, list) -> index(sid, list).byId[id] }

    /** A show's episodes in the listener's order. They're kept newest first, so neither order needs sorting again. */
    fun sorted(sid: String): List<Episode> = _episodes.value[sid].orEmpty().let { if (_settings.value.sort == "oldest") it.asReversed() else it }

    private fun newestFirst(list: List<Episode>): List<Episode> {
        for (i in 1 until list.size) if (list[i].date > list[i - 1].date) return list.sortedByDescending { it.date }
        return list
    }

    private fun findUpNext(): List<Episode> {
        val started = _progress.value.entries.filter { !it.value.done && it.value.t > 10 }.sortedByDescending { it.value.at }
        return started.asSequence().mapNotNull { episode(it.key) }.take(12).toList()
    }

    private fun findLatest(limit: Int = 24): List<Episode> = _episodes.value.values.flatMap { it.take(4) }.sortedByDescending { it.date }.take(limit)

    // ---- first launch: find the 30 poster shows ----
    private fun unfound(): List<Pair<Show, Pick>> = _shows.value.mapNotNull { s -> if (s.status != "pending") null else s.preset?.let { Catalog.pick(it) }?.let { s to it } }
    private fun SetupState.counted(): SetupState = _shows.value.filter { it.preset != null }.let { all -> copy(total = all.size, done = all.count { it.status != "pending" }) }
    /** Sent when a window comes back, or the connection does: a search that's waiting for one goes on at once. */
    private val nudge = Channel<Unit>(Channel.CONFLATED)

    fun startSetup() {
        if (!_ready.value) return
        refreshAll()   // the shows already found get fresh episodes straight away, unless they were just looked at
        if (unfound().isEmpty()) return
        if (_setup.getAndUpdate { if (it.running) it else SetupState(running = true).counted() }.running) { nudge.trySend(Unit); return }
        scope.launch {
            val unanswered = HashSet<String>()                           // these get another turn once the others have had theirs
            var pause = 5_000L
            while (true) {
                val left = unfound()                                     // some may have been removed since, or have come in with a list of shows
                if (left.all { (s, _) -> s.sid in unanswered }) unanswered.clear()
                val (s, pick) = left.firstOrNull { (s, _) -> s.sid !in unanswered } ?: break
                val found = try { find(s, pick) } catch (e: CancellationException) { throw e } catch (e: Exception) { s.copy(status = "missing") }
                if (found == null) {
                    unanswered += s.sid
                    _setup.update { it.copy(note = "There’s no connection at the moment. This carries on by itself as soon as there is.") }
                    pause = if (withTimeoutOrNull(pause) { nudge.receive() } != null) 5_000L else minOf(pause * 2, 40_000L)
                    continue
                }
                pause = 5_000L
                if (show(s.sid)?.status == "pending") {
                    if (has(found.feedUrl)) takeOff(s) else alter(s.sid) { found.copy(alias = it.alias, pinned = it.pinned, group = it.group, cover = it.cover, coverStyle = it.coverStyle) }
                    if (found.status == "ready" && found.source == "rss") launch { refreshNow(found.sid) }
                }
                _setup.update { it.counted().copy(note = "") }
            }
            _setup.update { it.copy(running = false, note = "") }
            if (unfound().isNotEmpty()) startSetup()                     // one was asked for again just now
        }
    }

    /** Looks for a show. Null when neither it nor anything else answers, as when the tablet is offline, or Android has cut off an app that's out of sight. */
    private suspend fun find(show: Show, pick: Pick): Show? =
        resolve(show, pick) ?: if (!connected()) null else resolve(show, pick) ?: show.copy(status = "missing")

    /** Whether there's a connection, going by the feeds of shows that have been found already. */
    private suspend fun connected(): Boolean =
        _shows.value.filter { it.status == "ready" && it.source == "rss" && it.feedUrl.startsWith("http") }.shuffled().take(2).any { s ->
            try { Net.fetch(s.feedUrl, etag = marks.value[s.sid]?.etag.orEmpty(), modified = marks.value[s.sid]?.modified.orEmpty()); true } catch (e: NoAnswer) { false } catch (e: FetchException) { true }
        }

    /** What Apple's directory has for [term]; null when it doesn't answer. */
    private suspend fun appleSearch(term: String, country: String): List<AppleShow>? = try {
        Apple.search(term, country, 10)
    } catch (e: NoAnswer) {
        null
    } catch (e: FetchException) {
        if ("slow down" !in e.message.orEmpty()) emptyList() else {
            _setup.update { it.copy(note = "Apple’s directory asked for a short pause. Carrying on in a moment…") }
            delay(20_000)
            try { Apple.search(term, country, 10) } catch (e2: NoAnswer) { null } catch (e2: FetchException) { emptyList() }
        }
    }

    /** Finds a show in Apple's directory, or on its website. Null when it's in neither as far as they answered, and one of them didn't. */
    private suspend fun resolve(show: Show, pick: Pick): Show? {
        val artist = pick.artist.ifBlank { pick.author }
        var silent = false
        for (country in pick.countries.ifEmpty { listOf("us") }) {
            val listed = appleSearch(pick.term.ifBlank { pick.title }, country)
            if (listed == null) { silent = true; break }
            val best = listed.filter { related(it.title, pick.title) }
                .maxByOrNull { (if (artist.isNotBlank() && related(it.artist, artist)) 2 else 0) + (if (it.title.equals(pick.title, true)) 1 else 0) }
            if (best != null) return show.copy(feedUrl = best.feedUrl, image = best.artwork, author = show.author.ifBlank { best.artist }, status = "ready")
        }
        if (pick.site.isNotBlank()) try {
            val c = Crawler.crawl(pick.site, pick.title, show.sid)
            if (c.source == "rss") return show.copy(feedUrl = c.feedUrl, image = show.image.ifBlank { c.image }, status = "ready")
            setEpisodes(show.sid, c.episodes)
            return show.copy(source = "web", pageUrl = c.pageUrl, image = c.image, description = c.description, status = "ready")
        } catch (e: NoAnswer) { silent = true } catch (e: FetchException) { /* there's nothing on it */ }
        return if (silent) null else show.copy(status = "missing")
    }

    /** Look again for the poster shows that couldn't be found. */
    fun retryMissing(): Int {
        val missing = _shows.value.count { it.status == "missing" && it.preset != null }
        if (missing > 0) {
            _shows.update { list -> list.map { if (it.status == "missing" && it.preset != null) it.copy(status = "pending") else it } }
            saveShows()
        }
        startSetup()
        return missing
    }

    // ---- keeping episodes up to date ----
    fun refresh(sid: String) { scope.launch { refreshNow(sid) } }

    /** Looks for new episodes of every show; a show looked at in the last quarter of an hour is left alone, unless [force]d. */
    fun refreshAll(force: Boolean = false) { scope.launch { refreshEvery(force) } }

    /** The same, returning when they've all been looked at. */
    suspend fun refreshEvery(force: Boolean = false) = coroutineScope {
        _complete.first { it }                           // only then is it clear which lists are here already
        val gate = Semaphore(4)
        val old = Clock.now() - 15 * 60_000L
        for (s in _shows.value.filter { it.status == "ready" && (force || _episodes.value[it.sid].isNullOrEmpty() || (marks.value[it.sid]?.at ?: 0L) < old) })
            launch { gate.withPermit { refreshNow(s.sid) } }
    }

    /** Fetches a show's episodes. Returns an error message, or null when it worked. */
    suspend fun refreshNow(sid: String): String? = withContext(Dispatchers.Default) { fetchShow(sid) }

    private suspend fun fetchShow(sid: String): String? {
        val show = show(sid) ?: return null
        if (show.source == "local") return null           // files on this device: nothing to fetch
        if (show.status != "ready" || sid in _loading.value) return null
        _loading.update { it + sid }
        try {
            if (show.source == "video") {
                val bridge = Video.bridge?.takeIf { it.available } ?: throw FetchException(Video.bridge?.needs ?: "Couldn’t load episodes.")
                setEpisodes(sid, bridge.feed(show.feedUrl, sid).episodes)
            } else if (show.source == "web") {
                val c = Crawler.crawl(show.pageUrl, show.title, sid)
                if (c.source == "rss") { alter(sid) { it.copy(source = "rss", feedUrl = c.feedUrl) }; readFeed(sid) } else setEpisodes(sid, c.episodes)
            } else {
                try {
                    readFeed(sid)
                } catch (e: FetchException) {
                    val site = show.link.ifBlank { show.preset?.let { Catalog.pick(it)?.site }.orEmpty() }
                    if (site.isBlank() || show(sid)?.feedUrl != show.feedUrl) throw e
                    val c = Crawler.crawl(site, show.title, sid)   // the feed failed: look on the show's website
                    when {
                        c.source == "rss" && c.feedUrl != show.feedUrl -> { alter(sid) { it.copy(feedUrl = c.feedUrl) }; readFeed(sid) }
                        c.source == "web" && (e !is NoAnswer || _episodes.value[sid].isNullOrEmpty()) -> { alter(sid) { it.copy(source = "web", pageUrl = c.pageUrl) }; setEpisodes(sid, c.episodes) }
                        else -> throw e
                    }
                }
            }
            _errors.update { it - sid }
            mark(sid) { it.copy(at = Clock.now()) }
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = e.message ?: "Couldn’t load episodes."
            _errors.update { it + (sid to message) }
            return message
        } finally {
            _loading.update { it - sid }
        }
    }

    private suspend fun readFeed(sid: String) {
        val show = show(sid) ?: return
        val last = marks.value[sid]?.takeIf { it.url == show.feedUrl && !_episodes.value[sid].isNullOrEmpty() }
        val f = Net.fetch(show.feedUrl, etag = last?.etag.orEmpty(), modified = last?.modified.orEmpty())
        if (show(sid).let { it?.source != show.source || it.feedUrl != show.feedUrl }) return      // it was removed meanwhile, or given another source
        if (f.unchanged) return
        val hash = f.bytes.contentHashCode()
        val now = FeedMark(show.feedUrl, f.etag, f.modified, hash, Clock.now())
        if (hash == last?.hash) { mark(sid) { now }; return }   // some sites always send the whole feed: at least it needn't be read again
        val info = Feeds.parse(f.text, sid, f.finalUrl)
        if (info.episodes.isEmpty()) throw FetchException("This feed has no playable episodes.")
        alter(sid) { it.copy(title = it.title.ifBlank { info.title }, author = it.author.ifBlank { info.author }, image = it.image.ifBlank { info.image },
            description = info.description.ifBlank { it.description }, link = it.link.ifBlank { info.link }) }
        setEpisodes(sid, info.episodes)
        mark(sid) { now }
    }

    private fun mark(sid: String, change: (FeedMark) -> FeedMark) {
        if (show(sid) == null) return
        marks.update { it + (sid to change(it[sid] ?: FeedMark())) }
        keep("feeds.json") { json.encodeToString(markMap, marks.value) }
    }

    /** Changes a show as it is by now: what's found out about it takes a while, and the listener may have moved or renamed it since. */
    private fun alter(sid: String, change: (Show) -> Show) {
        val before = _shows.value
        _shows.update { list -> list.map { if (it.sid == sid) change(it) else it } }
        if (_shows.value != before) saveShows()
    }

    private fun setEpisodes(sid: String, all: List<Episode>) {
        if (show(sid) == null) return                    // removed while they were on their way
        val tidy = all.distinctBy { it.id }.map { if (it.desc.length > NOTES) it.copy(desc = it.desc.take(NOTES) + "…") else it }   // long show notes cost memory
        val list = newestFirst(tidy)
        if (_episodes.value[sid] == list && sid in marks.value) return    // saved already; with no mark, the saved lists have been cleared
        _episodes.update { it + (sid to list) }
        saveEpisodes(sid)
    }

    // ---- adding and removing ----
    fun has(feedUrl: String) = _shows.value.any { it.feedUrl == feedUrl && feedUrl.isNotBlank() }

    /** The show with this feed, or the one that was added from it and has moved to another address since. */
    private fun byFeed(url: String): Show? { val sid = stableId("u-", url); return _shows.value.firstOrNull { it.feedUrl == url || it.sid == sid } }

    fun addFromApple(a: AppleShow): Show {
        byFeed(a.feedUrl)?.let { return it }
        val s = Show(sid = stableId("u-", a.feedUrl), title = a.title, author = a.artist, image = a.artwork, feedUrl = a.feedUrl, addedAt = Clock.now())
        _shows.update { it + s }
        saveShows()
        refresh(s.sid)
        return s
    }

    /** Audio files from this device (MP3, Ogg, FLAC and the rest), kept together as one show. */
    fun addLocal(files: List<LocalAudio>): Show {
        val sid = "local"
        val show = show(sid) ?: Show(sid = sid, title = "On this device", source = "local", description = "Audio files you’ve imported.", addedAt = Clock.now())
            .also { s -> _shows.update { it + s }; saveShows() }
        val have = _episodes.value[sid].orEmpty()
        val now = Clock.now()
        val fresh = files.filter { f -> have.none { it.url == f.uri } }.mapIndexed { i, f ->
            Episode(id = stableId("l-", f.uri), sid = sid, title = f.name.substringBeforeLast('.'), url = f.uri, date = now - i)
        }
        setEpisodes(sid, fresh + have)
        return show
    }

    /** A YouTube or Bilibili channel or playlist, as a show of its videos. */
    private suspend fun addVideo(url: String): Show {
        val sid = stableId("v-", url)
        _shows.value.firstOrNull { it.sid == sid }?.let { return it }
        val info = Video.bridge!!.feed(url, sid)
        if (info.episodes.isEmpty()) throw FetchException("No videos found at that link.")
        val s = Show(sid = sid, title = info.title.ifBlank { hostOf(url) }, author = info.author, image = info.image, source = "video", feedUrl = url,
            description = info.description, link = url, addedAt = Clock.now())
        _shows.update { it + s }
        saveShows()
        setEpisodes(sid, info.episodes)
        return s
    }

    /** Adds a show from a feed, an Apple Podcasts link or the show's website. Whatever goes wrong with it comes as a [FetchException]. */
    suspend fun addByLink(url: String): Show = withContext(Dispatchers.Default) {
        _ready.first { it }
        try { add(url) } catch (e: Exception) { throw if (e is CancellationException || e is FetchException) e else FetchException("Couldn’t add that show.") }
    }

    private suspend fun add(url: String): Show {
        if (Video.handles(url)) return addVideo(url)
        Links.appleId(url)?.let { id ->
            val a = Apple.lookup(id) ?: throw FetchException("Apple doesn’t list a public feed for that show.")
            return addFromApple(a)
        }
        val c = Video.without(url) { Crawler.crawl(url, "", stableId("u-", url)) }
        if (c.source == "rss") {
            byFeed(c.feedUrl)?.let { return it }
            val f = Net.fetch(c.feedUrl)
            val sid = stableId("u-", f.finalUrl)
            byFeed(f.finalUrl)?.let { return it }
            val info = Feeds.parse(f.text, sid, f.finalUrl)
            if (info.episodes.isEmpty()) throw FetchException("This feed has no playable episodes.")
            val s = Show(sid = sid, title = info.title.ifBlank { "Untitled show" }, author = info.author, image = info.image, feedUrl = f.finalUrl,
                description = info.description, link = info.link, addedAt = Clock.now())
            _shows.update { it + s }
            saveShows()
            setEpisodes(sid, info.episodes)
            return s
        }
        val sid = stableId("u-", c.pageUrl)
        val s = Show(sid = sid, title = c.title.ifBlank { hostOf(c.pageUrl) }, image = c.image, source = "web", pageUrl = c.pageUrl,
            description = c.description, link = c.pageUrl, addedAt = Clock.now())
        _shows.update { list -> list.filterNot { it.sid == sid } + s }
        saveShows()
        setEpisodes(sid, c.episodes.map { it.copy(sid = sid, id = episodeId(sid, it.url)) })
        return s
    }

    /** Points a show at a different feed or website. Returns an error message, or null when it worked. */
    suspend fun changeSource(sid: String, url: String): String? {
        val show = show(sid) ?: return null
        return try {
            val c = withContext(Dispatchers.Default) { Crawler.crawl(url.trim(), show.title, sid) }
            if (c.source == "rss") {
                alter(sid) { it.copy(source = "rss", feedUrl = c.feedUrl, status = "ready") }
                _loading.first { sid !in it }            // a look at the old address may still be going on
                refreshNow(sid)
            } else {
                alter(sid) { it.copy(source = "web", pageUrl = c.pageUrl, status = "ready", image = it.image.ifBlank { c.image }) }
                setEpisodes(sid, c.episodes)
                _errors.update { it - sid }
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: "Couldn’t use that address."
        }
    }

    // ---- the listener's own arrangement: names, pins, groups and order ----
    fun rename(sid: String, name: String) = alter(sid) { it.copy(alias = name.trim().takeIf { n -> n != it.title }.orEmpty()) }
    fun setPinned(sid: String, pinned: Boolean) = alter(sid) { it.copy(pinned = pinned) }
    fun setGroup(sid: String, group: String) = alter(sid) { it.copy(group = group.trim()) }

    /** Puts the shows in this order (any not listed keep their place at the end). */
    fun reorder(sids: List<String>) {
        _shows.update { list -> val bySid = list.associateBy { it.sid }; sids.mapNotNull { bySid[it] } + list.filter { it.sid !in sids } }
        saveShows()
    }

    fun setCover(sid: String, uri: String) = alter(sid) { it.copy(cover = uri, coverStyle = "") }
    fun setCoverStyle(sid: String, style: String) = alter(sid) { it.copy(coverStyle = style, cover = "") }
    fun resetCover(sid: String) = alter(sid) { it.copy(cover = "", coverStyle = "") }

    private var lastRemoved: Triple<Show, List<Episode>, Int>? = null

    /** Puts back the show removed last, in its place, with its episodes. */
    fun undoRemove(): Show? {
        val (show, eps, index) = lastRemoved ?: return null
        lastRemoved = null
        _shows.update { list -> if (list.any { it.sid == show.sid }) list else list.toMutableList().apply { add(index.coerceIn(0, size), show) } }
        saveShows()
        if (eps.isNotEmpty()) setEpisodes(show.sid, eps)
        show.preset?.let { removed = removed - it; saveRemoved() }
        if (show.status == "pending") startSetup()       // it hadn't been found yet, and the search may be over
        return show
    }

    fun remove(sid: String) {
        val show = show(sid) ?: return
        lastRemoved = Triple(show, _episodes.value[sid].orEmpty(), _shows.value.indexOfFirst { it.sid == sid })
        takeOff(show)
    }

    private fun takeOff(show: Show) {
        _shows.update { list -> list.filterNot { it.sid == show.sid } }
        _episodes.update { it - show.sid }
        saveShows()
        storage.delete("eps-${show.sid}.json")
        marks.update { it - show.sid }
        show.preset?.let { removed = removed + it; saveRemoved() }
    }

    // ---- captions and OPML ----
    fun loadCues(id: String): List<Cue>? = read("cap-$id.json") { json.decodeFromString(cueList, it) }?.takeIf { it.isNotEmpty() }
    fun saveCues(id: String, cues: List<Cue>) = storage.write("cap-$id.json") { json.encodeToString(cueList, cues) }

    fun lineup(): Lineup = read("queue.json") { json.decodeFromString(Lineup.serializer(), it) } ?: Lineup()
    fun saveLineup(l: Lineup) = storage.write("queue.json") { json.encodeToString(Lineup.serializer(), l) }

    /** The saved episode lists that can be downloaded again. That of the imported audio can't, so it isn't one of them. */
    fun fetchedLists(): List<String> = storage.list("eps-").filter { it != "eps-local.json" }

    /** Deletes the cached episode lists; each show downloads its list again the next time it's refreshed. */
    fun clearEpisodeCache(): Int {
        val names = fetchedLists()
        names.forEach { storage.delete(it) }
        marks.value = emptyMap()                         // so the next refresh downloads each feed again
        storage.delete("feeds.json")
        storage.delete("front.json")
        return names.size
    }

    fun clearSavedCaptions(): Int {
        val names = storage.list("cap-")
        names.forEach { storage.delete(it) }
        return names.size
    }

    fun exportOpml(): String = Opml.export(_shows.value)

    /** Adds the shows in an OPML file that aren't on the shelf yet. A poster show that's still being looked for gets its feed from there. Returns how many came in. */
    fun importOpml(text: String): Int {
        val awaited = _shows.value.filter { it.preset != null && it.status != "ready" }.associateBy { it.title.lowercase() }.toMutableMap()
        val fresh = Opml.read(text).filter { (_, url) -> byFeed(url) == null }.map { (title, url) ->
            awaited.remove(title.lowercase())?.copy(feedUrl = url, status = "ready") ?: Show(sid = stableId("u-", url), title = title, feedUrl = url, addedAt = Clock.now())
        }.distinctBy { it.sid }
        if (fresh.isEmpty()) return 0
        _shows.update { list -> list.map { s -> fresh.firstOrNull { it.sid == s.sid } ?: s } + fresh.filter { f -> list.none { it.sid == f.sid } } }
        saveShows()
        scope.launch {
            val gate = Semaphore(4)
            for (s in fresh) launch { gate.withPermit { refreshNow(s.sid) } }
        }
        return fresh.size
    }

    // ---- progress and settings ----
    /** Remembers where the listener is. [keep] writes it to the disk too; while an episode plays that's done only now and then. */
    fun setProgress(id: String, seconds: Long, length: Long, done: Boolean = false, keep: Boolean = true) {
        if (id.startsWith("radio:")) return          // a live station has no position to come back to
        _progress.update { it + (id to Progress(seconds, length, Clock.now(), done)) }
        unsaved = true
        if (keep) saveProgress()
    }

    /** Marks an episode as played, or as not started. Returns how it was, for undoing with [putProgress]. */
    fun setPlayed(id: String, played: Boolean): Progress? {
        val before = _progress.value[id]
        if (played) setProgress(id, before?.t ?: 0L, before?.d ?: 0L, done = true) else putProgress(id, null)
        return before
    }

    fun putProgress(id: String, p: Progress?) {
        _progress.update { if (p == null) it - id else it + (id to p) }
        unsaved = true
        saveProgress()
    }

    fun updateSettings(change: (Settings) -> Settings) {
        val before = _settings.value
        _settings.update(change)
        if (_settings.value != before) storage.write("settings.json") { json.encodeToString(Settings.serializer(), _settings.value) }
    }

    private companion object {
        const val NOTES = 1000                       // characters of an episode's notes kept on the shelf
    }
}
