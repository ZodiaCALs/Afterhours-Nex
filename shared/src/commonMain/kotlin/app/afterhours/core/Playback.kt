package app.afterhours.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlayItem(val id: String, val url: String, val title: String, val show: String, val image: String)

data class PlayerState(
    val id: String? = null,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val ended: Boolean = false,
    val error: String? = null,
)

/** The platform's audio player: Media3 on Android, JavaFX on the desktop. */
interface AudioPlayer {
    val state: StateFlow<PlayerState>
    fun load(item: PlayItem, startMs: Long, play: Boolean)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun setSpeed(speed: Float)
}

sealed interface Sleep {
    data class Minutes(val minutes: Int, val endsAt: Long) : Sleep
    data object EndOfEpisode : Sleep
}

/**
 * What's playing: remembers where you are, keeps what's lined up, plays the next episode, and runs the sleep timer.
 * [scope] runs one thing at a time (the app gives it the main thread); anything slow is sent elsewhere from here.
 */
class Playback(private val player: AudioPlayer, private val library: Library, private val scope: CoroutineScope) {
    private val _current = MutableStateFlow<Episode?>(null)
    val current: StateFlow<Episode?> = _current.asStateFlow()
    private val _sleep = MutableStateFlow<Sleep?>(null)
    val sleep: StateFlow<Sleep?> = _sleep.asStateFlow()
    private val _state = MutableStateFlow(player.state.value)
    /** What the player is doing. For an episode brought back from last time and not started yet, where it will carry on from. */
    val state: StateFlow<PlayerState> = _state.asStateFlow()
    private val _queue = MutableStateFlow<List<Episode>>(emptyList())
    /** Episodes the listener lined up. They play before the rest of the show, and are still here the next time the app opens. */
    val queue: StateFlow<List<Episode>> = _queue.asStateFlow()

    private var list: List<Episode>? = null          // where the episode came from; null is its show's own list, as it stands when it's needed
    private var anchor: Episode? = null              // the last one that came from that list, rather than from the queue
    private var waiting = false                      // brought back from last time: nothing is loaded until it's played
    private var noted = 0L                           // when the position was last remembered, and last written down
    private var kept = 0L
    private var lastPlaying = false
    private var finished: String? = null
    private var sleepJob: Job? = null

    private val _preparing = MutableStateFlow<Pair<String, Float>?>(null)
    /** While a video's audio is being fetched: what's happening and how far (-1 unknown, -2 failed). */
    val preparing: StateFlow<Pair<String, Float>?> = _preparing.asStateFlow()

    /** Plays an episode, or pauses it when it's the one playing. The rest of [list] follows; by default, the rest of its show. */
    fun play(ep: Episode, list: List<Episode>? = null) {
        if (_current.value?.id == ep.id) { toggle(); return }
        this.list = list
        anchor = ep
        _queue.update { q -> q.filterNot { it.id == ep.id } }
        start(ep)
    }

    /** Plays an episode, and leaves it be when it's playing already. */
    fun listen(ep: Episode, list: List<Episode>? = null) {
        if (_current.value?.id != ep.id) play(ep, list) else if (!player.state.value.playing) toggle()
    }

    private fun start(ep: Episode) {
        note()                                       // where the last one was left
        library.saveProgress()
        _current.value = ep
        waiting = false
        finished = null
        saveLineup()
        val startMs = placeOf(ep)
        _state.value = PlayerState(id = ep.id, buffering = true, positionMs = startMs, durationMs = ep.duration * 1000, speed = library.settings.value.speed)
        load(ep, startMs)
        loadCaptions(ep)
    }

    /** Where to start an episode: a moment before it was left, or the beginning. */
    fun placeOf(ep: Episode): Long {
        val p = library.progress.value[ep.id]
        return if (p != null && !p.done && p.t > 5 && !ep.live) (p.t - 2) * 1000 else 0L
    }

    /** What the player and the system's media controls show for an episode. */
    fun itemFor(ep: Episode, url: String = ep.url): PlayItem {
        val show = library.show(ep.sid)
        val subtitle = show?.name ?: ep.desc.takeIf { ep.sid == "radio" || ep.sid == "video" }.orEmpty()
        return PlayItem(ep.id, url, ep.title, subtitle, ep.image.ifBlank { show?.art.orEmpty() })
    }

    private fun load(ep: Episode, startMs: Long) {
        _preparing.value = null
        if (!Video.handles(ep.url)) {
            val needs = if (ep.sid == "video" || library.show(ep.sid)?.source == "video") Video.missing(ep.url) else null
            if (needs != null) { pause(); failed(needs); return }
            player.load(itemFor(ep), startMs, play = true)
            player.setSpeed(library.settings.value.speed)
            return
        }
        // a video: fetch its audio first, then play it. Nothing is heard until then, as what's shown isn't what was playing
        pause()
        _preparing.value = "Getting the audio…" to -1f
        scope.launch {
            val file = try {
                withContext(Dispatchers.Default) { Video.bridge!!.audio(ep.url) { msg, p -> if (_current.value?.id == ep.id) _preparing.value = msg to p } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_current.value?.id == ep.id) failed(e.message ?: "Couldn’t get this video’s audio.")
                return@launch
            }
            if (_current.value?.id != ep.id) return@launch
            _preparing.value = null
            player.load(itemFor(ep, file), startMs, play = true)
            player.setSpeed(library.settings.value.speed)
        }
    }

    /** A video's audio can't be had: says why, and Play tries again. */
    private fun failed(why: String) {
        _preparing.value = why to -2f
        _state.update { it.copy(buffering = false) }
        waiting = true
    }

    fun toggle() {
        val ep = _current.value
        if (waiting && ep != null) {
            waiting = false
            _state.update { it.copy(buffering = true) }
            load(ep, _state.value.positionMs)
            if (_captions.value.cues.isEmpty()) loadCaptions(ep)
        } else if (player.state.value.playing) player.pause() else player.play()
    }

    fun pause() { if (player.state.value.playing) player.pause() }

    fun skip(seconds: Int) {
        val st = _state.value
        val target = st.positionMs + seconds * 1000L
        seek(if (st.durationMs > 0) target.coerceIn(0, st.durationMs) else target.coerceAtLeast(0))
    }

    fun seek(ms: Long) {
        if (_current.value?.live == true) return
        _state.update { it.copy(positionMs = ms, ended = false) }        // straight away: the player's own answer takes a moment
        if (!waiting) player.seekTo(ms)
        note(moved = true)
    }

    fun speed(x: Float) {
        player.setSpeed(x)
        _state.update { it.copy(speed = x) }
        library.updateSettings { it.copy(speed = x) }
    }

    // ---- what comes next: the listener's queue, then the rest of the list the episode came from ----
    fun nextEpisode(): Episode? = _queue.value.firstOrNull() ?: following(1).firstOrNull()

    /** The episodes after this one in the list it came from. */
    fun following(limit: Int = 20): List<Episode> {
        val from = anchor ?: return emptyList()
        val all = list ?: library.sorted(from.sid)
        val i = all.indexOfFirst { it.id == from.id }
        return if (i < 0) emptyList() else all.subList(i + 1, minOf(all.size, i + 1 + limit)).toList()
    }

    /** Plays one of the episodes that follow this one, and carries on from there in the same list. */
    fun jumpTo(ep: Episode) = play(ep, list)

    /** Plays one of the episodes lined up, ahead of its turn. The others stay lined up, and what follows them stays the same. */
    fun playQueued(ep: Episode) {
        _queue.update { q -> q.filterNot { it.id == ep.id } }
        if (anchor == null) anchor = ep
        start(ep)
    }

    fun next(): Boolean {
        val queued = _queue.value.firstOrNull()
        val n = queued ?: following(1).firstOrNull() ?: return false
        if (queued == null) anchor = n else { _queue.update { q -> q.filterNot { it.id == n.id } }; if (anchor == null) anchor = n }
        start(n)
        return true
    }

    /** Lines an episode up: straight after this one when [first], otherwise after the others already lined up. */
    fun enqueue(ep: Episode, first: Boolean) {
        if (_current.value == null) { ready(ep); return }                // nothing to come after: have it ready instead
        if (_current.value?.id == ep.id) return
        _queue.update { q -> q.filterNot { it.id == ep.id }.let { if (first) listOf(ep) + it else it + ep } }
        saveLineup()
    }

    fun unqueue(id: String) { _queue.update { q -> q.filterNot { it.id == id } }; saveLineup() }
    fun setQueue(eps: List<Episode>) { _queue.value = eps.distinctBy { it.id }; saveLineup() }

    private fun saveLineup() = library.saveLineup(Lineup(_current.value, _queue.value))

    /** Has an episode in place, to carry on from where it was left when Play is pressed. Nothing is downloaded until then. */
    private fun ready(ep: Episode) {
        _current.value = ep
        list = null
        anchor = ep
        waiting = true
        finished = null
        val p = library.progress.value[ep.id]
        _state.value = PlayerState(id = ep.id, positionMs = placeOf(ep), durationMs = (p?.d?.takeIf { it > 0 } ?: ep.duration) * 1000, speed = library.settings.value.speed)
        saveLineup()
    }

    /** Brings back the last session: its queue, and the episode that was playing, unless something is playing already. */
    suspend fun restore() {
        library.ready.first { it }
        val last = library.lineup()
        if (_queue.value.isEmpty()) _queue.value = last.queue
        if (_current.value != null || player.state.value.id != null) return
        last.now?.takeUnless { library.progress.value[it.id]?.done == true }?.let { ready(it); loadCaptions(it, savedOnly = true) }
    }

    fun sleepAfter(minutes: Int?) {
        sleepJob?.cancel()
        sleepJob = null
        if (minutes == null) { _sleep.value = null; return }
        _sleep.value = Sleep.Minutes(minutes, Clock.now() + minutes * 60_000L)
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            player.pause()
            _sleep.value = null
        }
    }

    fun sleepAtEnd() {
        sleepJob?.cancel()
        sleepJob = null
        _sleep.value = Sleep.EndOfEpisode
    }

    // ---- captions: saved auto captions first, then the feed's transcript, then auto captions ----
    var engine: CaptionEngine? = null
    private val _captions = MutableStateFlow(CaptionState())
    val captions: StateFlow<CaptionState> = _captions.asStateFlow()
    private var captionJob: Job? = null

    private fun loadCaptions(ep: Episode, savedOnly: Boolean = false) {
        captionJob?.cancel()
        if (ep.live) { _captions.value = CaptionState(); return }
        _captions.value = CaptionState(status = "Loading captions…", working = true)
        captionJob = scope.launch {
            val found = withContext(Dispatchers.Default) { library.loadCues(ep.id)?.let { CaptionState(it, source = "auto") } ?: if (savedOnly) null else transcript(ep) }
            _captions.value = found ?: CaptionState()
            if (found == null && !savedOnly && engine != null && library.settings.value.autoCaptions) autoCaption()
        }
    }

    /** The transcript the feed links to, when it has one with times. */
    private suspend fun transcript(ep: Episode): CaptionState? {
        if (ep.transcript.isBlank()) return null
        return try {
            val f = Net.fetch(ep.transcript, 8 shl 20)
            Captions.lines(Captions.parse(f.text, ep.transcript + " " + f.type)).takeIf { it.isNotEmpty() }?.let { CaptionState(it, source = "feed") }
        } catch (e: FetchException) {
            null                                     // no usable transcript: carry on
        }
    }

    /** Uses a caption file the listener chose. Returns false when it has no timed captions. */
    fun useCaptionFile(name: String, bytes: ByteArray): Boolean {
        val cues = Captions.lines(Captions.parse(bytes.decodeToString(), name))
        if (cues.isEmpty()) return false
        captionJob?.cancel()
        _captions.value = CaptionState(cues, source = "file")
        return true
    }

    /** Recognises the speech in the current episode, starting from where the listener is. */
    fun autoCaption() {
        val ep = _current.value ?: return
        val eng = engine ?: return
        captionJob?.cancel()
        val options = asrOptions(ep)
        val startMs = (_state.value.positionMs - 2000).coerceAtLeast(0)
        _captions.value = CaptionState(status = "Getting ready to recognise speech…", working = true, source = "auto")
        captionJob = scope.launch(Dispatchers.Default) {
            val found = ArrayList<Cue>()
            fun show(change: (CaptionState) -> CaptionState) { if (isActive) _captions.update(change) }       // the captions may be another episode's by now
            try {
                eng.transcribe(ep.url, startMs, _state.value.durationMs, options, { message, p -> show { it.copy(status = message, progress = p) } }) { batch ->
                    found.addAll(batch)
                    found.sortBy { it.start }
                    val soFar = found.toList()
                    show { it.copy(cues = soFar) }
                    library.saveCues(ep.id, soFar)
                }
                show { it.copy(working = false, status = "", progress = -1f) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show { it.copy(working = false, status = "", error = e.message ?: "Captions couldn’t be made.") }
            }
        }
    }

    fun stopCaptions() {
        captionJob?.cancel()
        _captions.update { it.copy(working = false, status = "Auto captions stopped", progress = -1f) }
    }

    private fun asrOptions(ep: Episode): AsrOptions {
        val s = library.settings.value
        if (s.pro) return s.asr
        val cjk = (library.show(ep.sid)?.title.orEmpty() + ep.title).any { it in '\u3040'..'\u30ff' || it in '\u3400'..'\u9fff' }
        return AsrOptions(model = if (s.captionModel != "auto") s.captionModel else if (cjk) "small" else "base")
    }

    /** Remembers where the listener is, in memory; [saveNow] writes it down too. An episode that's only waiting counts once it's [moved]. */
    private fun note(saveNow: Boolean = false, moved: Boolean = false) {
        val cur = _current.value ?: return
        val st = _state.value
        if (st.id != cur.id || st.durationMs <= 0 || st.ended || waiting && !moved || finished == cur.id && !moved) return
        library.setProgress(cur.id, st.positionMs / 1000, st.durationMs / 1000, keep = saveNow)
        noted = Clock.now()
        if (saveNow) kept = noted
    }

    private var stranger: String? = null             // something playing that isn't from here at all

    /** Something is playing that wasn't started from here: Android resumed it from its media controls. */
    private fun adopt(id: String) {
        if (id == stranger) return
        val last = library.lineup()
        val ep = last.now?.takeIf { it.id == id } ?: library.episode(id)
        if (ep == null) { if (library.complete.value) stranger = id; return }
        if (_queue.value.isEmpty()) _queue.value = last.queue
        _current.value = ep
        list = null
        anchor = ep
        loadCaptions(ep)
    }

    private fun onState(st: PlayerState) {
        if (_current.value == null && st.id != null) adopt(st.id)
        val cur = _current.value ?: return
        if (st.id != cur.id) return                  // still letting go of the last one
        waiting = false
        _state.value = st
        if (st.playing && finished == cur.id && !st.ended && st.positionMs < st.durationMs - 2000) finished = null      // playing it again
        val now = Clock.now()
        if (now - noted > 5000 || st.playing != lastPlaying) note(saveNow = st.playing != lastPlaying || now - kept > 30_000)
        lastPlaying = st.playing
        if (st.ended && finished != cur.id) {
            finished = cur.id
            library.setProgress(cur.id, st.durationMs / 1000, st.durationMs / 1000, done = true)
            if (_sleep.value == Sleep.EndOfEpisode) { _sleep.value = null; return }
            if (_queue.value.isNotEmpty() || library.settings.value.autoNext) next()
        }
    }

    init {
        scope.launch { player.state.collect { onState(it) } }
        scope.launch { library.complete.first { it }; onState(player.state.value) }       // now an episode Android was already playing can be found
    }
}
