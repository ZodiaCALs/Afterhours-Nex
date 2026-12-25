package app.afterhours.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A disk in memory that remembers what was written to it. */
private class MemoryDisk : Storage {
    val files = MutableStateFlow<Map<String, String>>(emptyMap())
    private val log = MutableStateFlow<List<String>>(emptyList())
    var full = false
    override fun read(name: String) = files.value[name]
    override fun write(name: String, text: String) { if (full) throw IllegalStateException("disk full"); files.update { it + (name to text) }; log.update { it + name } }
    /** How often a file has been written. */
    fun writes(name: String) = log.value.count { it == name }
    override fun delete(name: String) { files.update { it - name } }
    override fun list(prefix: String) = files.value.keys.filter { it.startsWith(prefix) }
}

/** A player that does what it's told straight away. */
private class FakePlayer : AudioPlayer {
    override val state = MutableStateFlow(PlayerState())
    val loads = ArrayList<Pair<PlayItem, Long>>()
    override fun load(item: PlayItem, startMs: Long, play: Boolean) {
        loads.add(item to startMs)
        state.value = PlayerState(id = item.id, playing = play, positionMs = startMs, durationMs = 3_600_000)
    }
    override fun play() { state.update { if (it.ended) it.copy(playing = true, ended = false, positionMs = 0) else it.copy(playing = true) } }
    override fun pause() { state.update { it.copy(playing = false) } }
    override fun seekTo(ms: Long) { state.update { it.copy(positionMs = ms, ended = false) } }
    override fun setSpeed(speed: Float) { state.update { it.copy(speed = speed) } }
    fun at(seconds: Long) { state.update { it.copy(positionMs = seconds * 1000) } }
    fun end() { state.update { it.copy(playing = false, positionMs = it.durationMs, ended = true) } }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryTest {
    private var time = 1_750_000_000_000L
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { encodeDefaults = true }

    @BeforeTest fun clock() { Clock.now = { time } }
    @AfterTest fun stop() { background.cancel() }

    private fun episodes(sid: String, n: Int, from: Int = 0) = List(n) { i -> Episode(id = "$sid-${from + i}", sid = sid, title = "Episode ${from + i}", url = "https://x.example/$sid/${from + i}.mp3", date = 1_000_000L - from - i, duration = 3600) }

    private fun shelf(vararg sids: String, episodes: Int = 5): MemoryDisk = MemoryDisk().apply {
        write("removed.json", json.encodeToString(ListSerializer(kotlinx.serialization.serializer<String>()), Catalog.data.presets.map { it.key }))
        write("shows.json", json.encodeToString(ListSerializer(Show.serializer()), sids.map { Show(sid = it, title = it.uppercase(), feedUrl = "https://x.example/$it.xml") }))
        for (s in sids) write("eps-$s.json", json.encodeToString(ListSerializer(Episode.serializer()), episodes(s, episodes)))
    }

    // ---- storage that writes in the background ----
    @Test fun writesLaterButReadsStraightAway() = runTest {
        val disk = MemoryDisk()
        val st = WriteBehind(disk, backgroundScope, quietMs = 400)
        repeat(50) { st.write("settings.json", "v$it") }
        assertEquals("v49", st.read("settings.json"), "what was just written can be read back")
        assertEquals(listOf("settings.json"), st.list("sett"))
        assertEquals(0, disk.writes("settings.json"), "nothing waits for the disk")
        advanceTimeBy(1000)
        assertEquals(1, disk.writes("settings.json"), "fifty changes are one write")
        assertEquals("v49", disk.read("settings.json"))
        st.delete("settings.json")
        assertNull(st.read("settings.json"))
        assertEquals(emptyList(), st.list("sett"))
        st.flush()
        assertNull(disk.read("settings.json"))
    }

    @Test fun putsTextTogetherOnlyWhenItIsWritten() = runTest {
        var made = 0
        val st = WriteBehind(MemoryDisk(), backgroundScope)
        repeat(20) { st.write("progress.json") { made++; "p" } }
        st.flush()
        assertEquals(1, made)
    }

    @Test fun keepsWhatCouldNotBeWritten() = runTest {
        val disk = MemoryDisk().apply { full = true }
        val st = WriteBehind(disk, backgroundScope)
        st.write("a.json", "1")
        st.flush()
        assertEquals("1", st.read("a.json"))
        disk.full = false
        st.flush()
        assertEquals("1", disk.read("a.json"))
    }

    // ---- the shelf ----
    @Test fun loadsTheShelfInTheBackground() = runTest {
        val lib = Library(shelf("a", "b", "c"), background)
        assertFalse(lib.ready.value)
        lib.load()
        assertTrue(lib.ready.value && lib.complete.value)
        assertEquals(listOf("a", "b", "c"), lib.shows.value.map { it.sid })
        assertEquals("Episode 3", lib.episode("b-3")?.title)
        assertNull(lib.episode("b-99"))
        assertEquals(listOf("a-0", "a-1"), lib.sorted("a").take(2).map { it.id })
        lib.updateSettings { it.copy(sort = "oldest") }
        assertEquals(listOf("a-4", "a-3"), lib.sorted("a").take(2).map { it.id })
        assertEquals(12, lib.latest.first { it.isNotEmpty() }.size, "the four newest of each show")
    }

    @Test fun showsTheFrontPageBeforeTheListsAreRead() = runTest {
        val disk = shelf("a", "b", "c")
        disk.write("progress.json", """{"a-1":{"t":500,"d":3600,"at":2},"b-2":{"t":80,"d":3600,"at":1}}""")
        Library(disk, background).run { load(); upNext.first { it.size == 2 }; latest.first { it.size == 12 } }
        disk.files.first { "a-1" in it["front.json"].orEmpty() && "c-3" in it["front.json"].orEmpty() }
        // the next time, b has been removed on another day and a-1 heard to the end, and the lists take their time
        disk.write("progress.json", """{"a-1":{"t":3600,"d":3600,"at":2,"done":true},"c-0":{"t":90,"d":3600,"at":3}}""")
        disk.write("shows.json", json.encodeToString(ListSerializer(Show.serializer()), listOf("a", "c").map { Show(sid = it, title = it.uppercase()) }))
        val gate = Semaphore(1, 1)
        val slow = object : Storage by disk { override fun read(name: String): String? { if (name.startsWith("eps-")) runBlocking { gate.acquire(); gate.release() }; return disk.read(name) } }
        val lib = Library(slow, background)
        val reading = background.launch { lib.load() }
        lib.ready.first { it }
        assertFalse(lib.complete.value)
        assertEquals(setOf("a", "c"), lib.latest.value.map { it.sid }.toSet(), "it’s there already, without the show that’s gone")
        assertEquals(emptyList(), lib.upNext.value, "what has been heard isn’t offered again")
        gate.release(); reading.join()
        assertEquals(listOf("c-0"), lib.upNext.first { it.isNotEmpty() }.map { it.id }, "then it’s worked out afresh")
        assertEquals(8, lib.latest.first { it.size == 8 }.size)
    }

    @Test fun neverSavesAHalfReadShelf() = runTest {
        // Android can resume an episode, and save where it is, before the shelf has been read
        val disk = shelf("a", "b")
        disk.write("progress.json", """{"a-0":{"t":500,"d":3600,"at":1},"b-1":{"t":80,"d":3600,"at":2}}""")
        val before = disk.files.value
        val lib = Library(disk, background)
        lib.setProgress("b-1", 90, 3600)
        lib.addFromApple(AppleShow(1, title = "New", artist = "", feedUrl = "https://x.example/new.xml", artwork = "", genre = ""))
        lib.saveProgress()
        assertEquals(before, disk.files.value, "nothing is written over a shelf that hasn’t been read")
        lib.load()
        assertEquals(500L, lib.progress.value["a-0"]?.t, "the rest of the listener’s places are still there")
        assertEquals(90L, lib.progress.value["b-1"]?.t, "and the newer place wins")
        assertEquals(listOf("A", "B", "New"), lib.shows.value.map { it.title })
        assertTrue("\"t\":500" in disk.read("progress.json").orEmpty() && "\"t\":90" in disk.read("progress.json").orEmpty())
        assertTrue("New" in disk.read("shows.json").orEmpty() && "\"B\"" in disk.read("shows.json").orEmpty(), "what was changed early is written once it’s safe")
    }

    @Test fun followsWhatIsBeingListenedTo() = runTest {
        val lib = Library(shelf("a", "b"), background)
        lib.load()
        lib.setProgress("a-1", 120, 3600); time += 1000
        lib.setProgress("b-2", 300, 3600)
        assertEquals(listOf("b-2", "a-1"), lib.upNext.first { it.size == 2 }.map { it.id }, "the most recent first")
        lib.setPlayed("b-2", true)
        assertEquals(listOf("a-1"), lib.upNext.first { it.size == 1 }.map { it.id })
        val before = lib.setPlayed("a-1", false)
        assertNull(lib.progress.value["a-1"])
        lib.putProgress("a-1", before)
        assertEquals(120L, lib.progress.value["a-1"]?.t)
    }

    @Test fun writesSettingsOnlyWhenTheyChange() = runTest {
        val disk = shelf("a")
        val lib = Library(disk, background)
        lib.load()
        repeat(10) { lib.updateSettings { it.copy(glass = 0.5f) } }
        assertEquals(1, disk.writes("settings.json"))
    }

    @Test fun readsTheListsWrittenByEarlierVersions() = runTest {
        // earlier versions kept episodes in the feed's order, and could keep the same one twice
        val disk = shelf("a")
        disk.write("eps-a.json", json.encodeToString(ListSerializer(Episode.serializer()), episodes("a", 5).reversed() + episodes("a", 1)))
        val lib = Library(disk, background)
        lib.load()
        assertEquals(listOf("a-0", "a-1", "a-2", "a-3", "a-4"), lib.sorted("a").map { it.id })
    }

    // ---- playing ----
    private suspend fun TestScope.playing(disk: MemoryDisk = shelf("a", "b"), check: suspend (Library, Playback, FakePlayer) -> Unit) {
        val lib = Library(disk, background)
        lib.load()
        lib.updateSettings { it.copy(autoCaptions = false) }
        val player = FakePlayer()
        val playback = Playback(player, lib, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))
        check(lib, playback, player)
    }

    @Test fun startsWhereTheListenerLeftOff() = runTest {
        playing { lib, playback, player ->
            lib.setProgress("a-1", 600, 3600)
            playback.play(lib.episode("a-1")!!)
            assertEquals(598_000L, player.loads.last().second, "a moment before the place it was left")
            player.at(700)
            playback.play(lib.episode("a-2")!!)
            assertEquals(700L, lib.progress.value["a-1"]?.t, "the place is kept when another episode starts")
        }
    }

    @Test fun listensWithoutWearingOutTheDisk() = runTest {
        val disk = shelf("a")
        playing(disk) { lib, playback, player ->
            playback.play(lib.episode("a-0")!!)
            for (s in 1L..600L) { time += 1000; player.at(s) }
            assertTrue(lib.progress.value["a-0"]!!.t >= 595, "the place in memory is at most a few seconds old")
            assertTrue(disk.writes("progress.json") <= 21, "about one write each half minute, not ${disk.writes("progress.json")}")
            player.at(601)
            playback.toggle()
            assertEquals(601L, lib.progress.value["a-0"]?.t)
            assertTrue("\"t\":601" in disk.read("progress.json").orEmpty(), "pausing writes the exact place")
        }
    }

    @Test fun playsTheQueueBeforeTheRestOfTheShow() = runTest {
        playing { lib, playback, player ->
            playback.play(lib.episode("a-0")!!)
            playback.enqueue(lib.episode("b-3")!!, first = false)
            playback.enqueue(lib.episode("b-1")!!, first = true)
            assertEquals(listOf("b-1", "b-3"), playback.queue.value.map { it.id })
            assertEquals(listOf("a-1", "a-2", "a-3", "a-4"), playback.following().map { it.id })
            player.end()
            assertEquals("b-1", playback.current.value?.id)
            assertTrue(lib.progress.value["a-0"]!!.done)
            player.end()
            assertEquals("b-3", playback.current.value?.id)
            assertEquals(emptyList(), playback.queue.value)
            player.end()
            assertEquals("a-1", playback.current.value?.id, "then back to the show it came from")
        }
    }

    @Test fun playsAQueuedEpisodeAheadOfItsTurn() = runTest {
        playing { lib, playback, _ ->
            playback.play(lib.episode("a-0")!!)
            for (id in listOf("b-1", "b-2", "b-3")) playback.enqueue(lib.episode(id)!!, first = false)
            playback.playQueued(lib.episode("b-2")!!)
            assertEquals("b-2", playback.current.value?.id)
            assertEquals(listOf("b-1", "b-3"), playback.queue.value.map { it.id }, "the others stay lined up")
            assertEquals(listOf("a-1", "a-2", "a-3", "a-4"), playback.following().map { it.id }, "and so does the rest of the show")
        }
    }

    @Test fun jumpsAheadInTheSameList() = runTest {
        playing { lib, playback, player ->
            val mixed = listOf("a-0", "b-0", "a-3", "b-4").map { lib.episode(it)!! }
            playback.play(mixed[0], mixed)
            playback.jumpTo(playback.following()[1])
            assertEquals("a-3", playback.current.value?.id)
            player.end()
            assertEquals("b-4", playback.current.value?.id, "the list it came from carries on, not the show")
        }
    }

    @Test fun listensWithoutPausingWhatIsPlaying() = runTest {
        playing { lib, playback, player ->
            playback.listen(lib.episode("a-0")!!)
            playback.listen(lib.episode("a-0")!!)
            assertTrue(playback.state.value.playing, "asking for what's playing leaves it playing")
            assertEquals(1, player.loads.size)
            playback.pause()
            playback.listen(lib.episode("a-0")!!)
            assertTrue(playback.state.value.playing, "and carries on when it's paused")
            assertEquals(1, player.loads.size)
        }
    }

    @Test fun stopsWhenNothingWasLinedUp() = runTest {
        playing { lib, playback, player ->
            lib.updateSettings { it.copy(autoNext = false) }
            playback.play(lib.episode("a-0")!!)
            player.end()
            assertEquals("a-0", playback.current.value?.id)
            playback.enqueue(lib.episode("a-3")!!, first = false)
            playback.toggle(); player.at(3)                          // played again, to the end
            player.end()
            assertEquals("a-3", playback.current.value?.id, "an episode the listener lined up plays all the same")
        }
    }

    @Test fun stopsAtTheEndForTheSleepTimer() = runTest {
        playing { lib, playback, player ->
            playback.play(lib.episode("a-0")!!)
            playback.sleepAtEnd()
            player.end()
            assertEquals("a-0", playback.current.value?.id)
            assertNull(playback.sleep.value)
        }
    }

    @Test fun carriesOnFromTheLastSession() = runTest {
        val disk = shelf("a", "b")
        playing(disk) { lib, playback, player ->
            playback.play(lib.episode("a-2")!!)
            player.at(900); time += 60_000; player.at(901)
            playback.enqueue(lib.episode("b-0")!!, first = false)
            playback.toggle()
        }
        playing(disk) { lib, playback, player ->
            playback.restore()
            assertEquals("a-2", playback.current.value?.id)
            assertEquals(899_000L, playback.state.value.positionMs)
            assertEquals(3_600_000L, playback.state.value.durationMs)
            assertFalse(playback.state.value.playing)
            assertEquals(listOf("b-0"), playback.queue.value.map { it.id })
            assertTrue(player.loads.isEmpty(), "nothing is downloaded before it's played")
            playback.skip(-15)
            assertEquals(884_000L, playback.state.value.positionMs)
            playback.toggle()
            assertEquals("a-2" to 884_000L, player.loads.single().let { it.first.id to it.second })
            assertTrue(playback.state.value.playing)
        }
    }

    @Test fun remembersAStationButNotAPlaceInIt() = runTest {
        val disk = shelf("a")
        val station = Radio.episode(Station(stationuuid = "7", name = "Night FM", url_resolved = "https://x.example/live"))
        playing(disk) { lib, playback, player ->
            playback.play(station)
            player.at(900); time += 60_000; player.at(901)
            playback.skip(30)
            assertEquals(901_000L, player.state.value.positionMs, "there's nowhere to skip to")
            assertTrue(lib.progress.value.isEmpty())
        }
        playing(disk) { _, playback, player ->
            playback.restore()
            assertEquals(station, playback.current.value)
            playback.toggle()
            assertEquals(station.id to 0L, player.loads.single().let { it.first.id to it.second })
        }
    }

    @Test fun picksUpWhatAndroidResumed() = runTest {
        val disk = shelf("a")
        playing(disk) { lib, playback, _ -> playback.play(lib.episode("a-1")!!) }
        playing(disk) { _, playback, player ->
            player.state.value = PlayerState(id = "a-1", playing = true, positionMs = 5000, durationMs = 3_600_000)
            assertEquals("a-1", playback.current.value?.id)
            assertEquals("a-2", playback.nextEpisode()?.id)
            player.state.value = PlayerState(id = "something else", playing = true)
            assertEquals("a-1", playback.current.value?.id)
        }
    }

    // ---- videos, heard as audio, and captions that take a while ----
    private fun film(url: String) = Video.episode(VideoHit(url, "A film", "Someone", 60, "", "video"))

    @Test fun nothingIsHeardWhileAVideoIsFetched() = runTest {
        val audio = CompletableDeferred<String>()
        Video.bridge = object : VideoBridge {
            override val available = true
            override fun handles(url: String) = "films.example" in url
            override suspend fun feed(url: String, sid: String) = FeedInfo("", "", "", "", "", emptyList())
            override suspend fun audio(url: String, status: (String, Float) -> Unit) = audio.await()
            override suspend fun search(query: String, limit: Int) = emptyList<VideoHit>()
        }
        try {
            playing { lib, playback, player ->
                playback.play(lib.episode("a-1")!!)
                player.at(100)
                playback.play(film("https://films.example/1"))
                assertFalse(player.state.value.playing, "the episode before it is quiet, since it's no longer what's shown")
                assertEquals(100L, lib.progress.value["a-1"]?.t)
                assertTrue(playback.state.value.buffering)
                audio.complete("file:///1.m4a")
                player.state.first { it.playing }
                assertEquals("file:///1.m4a", player.loads.last().first.url)
                assertNull(playback.preparing.value)
            }
        } finally { Video.bridge = null }
    }

    @Test fun aVideoSaysWhenItNeedsTheComputer() = runTest {
        Video.bridge = RemoteVideo()                         // no computer has been connected
        try {
            playing { lib, playback, player ->
                playback.play(lib.episode("a-1")!!)
                playback.play(film("https://www.youtube.com/watch?v=1"))
                assertEquals("Video podcasts come from your computer: connect it in Settings › Your computer." to -2f, playback.preparing.value)
                assertFalse(player.state.value.playing || playback.state.value.buffering)
                playback.toggle()
                assertEquals(-2f, playback.preparing.value?.second, "Play tries again")
                assertEquals(1, player.loads.size, "the player is never handed a page to play")
                // an episode in a feed can be a file on such a site, and needs nothing but the player
                playback.play(Episode(id = "f", sid = "a", title = "A file", url = "https://player.vimeo.com/external/1.mp4"))
                assertEquals("https://player.vimeo.com/external/1.mp4", player.loads.last().first.url)
            }
        } finally { Video.bridge = null }
    }

    @Test fun lateCaptionsStayWithTheirEpisode() = runTest {
        val begun = Semaphore(1, 1); val busy = Semaphore(1, 1); val done = Semaphore(1, 1)
        playing { lib, playback, _ ->
            playback.engine = object : CaptionEngine {
                override val models = emptyList<Pair<String, String>>()
                override fun hasModel(name: String) = true
                override suspend fun transcribe(url: String, startMs: Long, durationMs: Long, options: AsrOptions, status: (String, Float) -> Unit, onCues: (List<Cue>) -> Unit) {
                    begun.release()
                    withContext(NonCancellable) { busy.acquire() }       // it's in the middle of something, and doesn't notice straight away
                    status("Recognising speech", 0.5f)
                    onCues(listOf(Cue(0, 1000, "from the first")))
                    done.release()
                }
            }
            lib.updateSettings { it.copy(autoCaptions = false) }
            playback.play(lib.episode("a-1")!!)
            playback.autoCaption()
            begun.acquire()
            playback.play(lib.episode("a-2")!!)
            playback.captions.first { !it.working }
            busy.release(); done.acquire()
            assertEquals(CaptionState(), playback.captions.value, "another episode's words don't turn up here")
            assertEquals("from the first", lib.loadCues("a-1")?.single()?.text, "but they're kept for their own")
        }
    }
}
