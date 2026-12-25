package app.afterhours.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Refreshing shows from a real (local) web server: what's asked for, and what's left alone. */
class RefreshTest {
    private class Disk : Storage {
        val files = ConcurrentHashMap<String, String>()
        override fun read(name: String) = files[name]
        override fun write(name: String, text: String) { files[name] = text }
        override fun delete(name: String) { files.remove(name) }
        override fun list(prefix: String) = files.keys.filter { it.startsWith(prefix) }
    }

    private val asked = CopyOnWriteArrayList<String>()          // the If-None-Match of each request
    @Volatile private var items = 2
    @Volatile private var tags = true
    @Volatile private var connected = true
    @Volatile private var listed = setOf<String>()               // the shows Apple's directory has…
    @Volatile private var silentOn = setOf<String>()             // …and those it never answers about
    @Volatile private var lastAnswer = "nothing"                 // the connection goes after the answer about this one
    private val looked = CopyOnWriteArrayList<String>()          // what it has been asked for
    @Volatile private var mood = ""
    @Volatile private var computer = ""                          // what the paired computer says
    @Volatile private var daily = 0                              // how many episodes the daily show has…
    @Volatile private var cutOff = false                         // …and whether the connection goes while they're on their way
    private val called = Semaphore(0)                            // the slow feed has been asked for
    private val answer = Semaphore(0)                            // and may answer
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/feed.xml") { x ->
            if (!connected) { x.close(); return@createContext }
            asked.add(x.requestHeaders.getFirst("If-None-Match").orEmpty())
            val tag = "\"v$items\""
            if (tags) x.responseHeaders.add("ETag", tag)
            if (tags && x.requestHeaders.getFirst("If-None-Match") == tag) { x.sendResponseHeaders(304, -1); x.close(); return@createContext }
            val body = buildString {
                append("<rss><channel><title>Local</title>")
                for (i in items downTo 1) append("<item><title>No. $i</title><guid>g$i</guid><pubDate>2024-01-0${i}T08:00:00Z</pubDate><enclosure url=\"/$i.mp3\" type=\"audio/mpeg\"/></item>")
                append("<item><title>No. 1, listed twice</title><guid>g1</guid><enclosure url=\"/1.mp3\" type=\"audio/mpeg\"/></item></channel></rss>")
            }.encodeToByteArray()
            x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.use { it.write(body) }
        }
        createContext("/api/nex/video") { x ->                  // the paired computer, or whatever has its address
            if (!connected) { x.close(); return@createContext }
            val body = computer.encodeToByteArray()
            x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.use { it.write(body) }
        }
        createContext("/slow.xml") { x ->
            called.release()
            answer.acquire()
            val body = "<rss><channel><title>Slow</title><description>It takes its time.</description><item><title>No. 1</title><guid>g1</guid><enclosure url=\"/1.mp3\" type=\"audio/mpeg\"/></item></channel></rss>".encodeToByteArray()
            x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.use { it.write(body) }
        }
        createContext("/daily.xml") { x ->                      // 2 KB about each of thousands of episodes
            val notes = "<p>What’s behind today’s story, and what’s next.</p>".repeat(40)
            val body = (daily downTo 1).joinToString("", "<rss><channel><title>Daily</title>", "</channel></rss>") {
                "<item><title>No. $it</title><guid>g$it</guid><description><![CDATA[$notes]]></description><enclosure url=\"/$it.mp3\" type=\"audio/mpeg\"/></item>"
            }.encodeToByteArray()
            x.sendResponseHeaders(200, body.size.toLong())
            x.responseBody.write(body, 0, if (cutOff) body.size / 2 else body.size)
            x.close()
        }
        createContext("/old.xml") { x ->                        // a feed in the charset that's asked for
            val (charset, title) = URLDecoder.decode(x.requestURI.rawQuery, "UTF-8").split(":")
            val body = (1..2000).joinToString("", "<?xml version=\"1.0\" encoding=\"$charset\"?><rss><channel><title>$title</title>", "</channel></rss>") {
                "<item><title>$title$it</title><enclosure url=\"/$it.mp3\" type=\"audio/mpeg\"/></item>"
            }.toByteArray(charset(charset))
            x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.use { it.write(body) }
        }
        createContext("/search") { x ->                         // Apple's directory, which hangs up without a word when there's no connection
            val words = URLDecoder.decode(x.requestURI.rawQuery.substringAfter("term="), "UTF-8")
            looked.add(words)
            if (!connected || silentOn.any { it in words }) { x.close(); return@createContext }
            val found = listed.firstOrNull { it in words }?.let { """{"collectionId":1,"collectionName":"$it","artistName":"","feedUrl":"http://127.0.0.1:${address.port}/feed.xml?${it.length}"}""" }.orEmpty()
            val body = """{"results":[$found]}""".encodeToByteArray()
            if (lastAnswer in words) connected = false
            x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.use { it.write(body) }
        }
        createContext("/moody.xml") { x ->                      // a feed that has bad days
            when (mood) {
                "silent" -> x.close()
                "gone" -> { x.sendResponseHeaders(404, -1); x.close() }
                else -> { val body = "<rss><channel><title>Moody</title><item><title>No. 1</title><guid>g1</guid><enclosure url=\"/1.mp3\" type=\"audio/mpeg\"/></item></channel></rss>".encodeToByteArray(); x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.use { it.write(body) } }
            }
        }
        createContext("/player") { x ->                         // a page with something to play on it, and no feed
            val body = "<html><head><title>Moody</title></head><body><audio src=\"/from-the-page.mp3\"></audio></body></html>".encodeToByteArray()
            x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.use { it.write(body) }
        }
        createContext("/") { x ->                               // pages with nothing to hear on them, one of which links to a feed
            val found = x.requestURI.path.let { it.startsWith("/watch") || it == "/page" }
            val body = "<html><head><title>A page</title>${if ("feed" in x.requestURI.path) "<link rel=\"alternate\" type=\"application/rss+xml\" href=\"/feed.xml\">" else ""}</head><body>Hello.</body></html>".encodeToByteArray()
            x.sendResponseHeaders(if (found) 200 else 404, body.size.toLong()); x.responseBody.use { it.write(body) }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @AfterTest fun stop() { scope.cancel(); server.stop(0) }

    private val site get() = "http://127.0.0.1:${server.address.port}"
    private val json = Json { encodeDefaults = true }

    /** A disk with these shows on it, and without the poster shows. */
    private fun shelf(vararg shows: Show) = Disk().apply {
        write("removed.json", json.encodeToString(ListSerializer(String.serializer()), Catalog.data.presets.map { it.key }))
        write("shows.json", json.encodeToString(ListSerializer(Show.serializer()), shows.toList()))
    }

    /** A tablet the app has just been installed on, with only these poster shows to find, and a directory of our own to find them in. */
    private suspend fun justInstalled(vararg shows: String): Library {
        Apple.base = site; Apple.intervalMs = 0
        val disk = Disk()
        disk.write("removed.json", json.encodeToString(ListSerializer(String.serializer()), Catalog.data.presets.map { it.key } - shows.toSet()))
        return Library(disk, scope).also { it.load() }
    }
    private fun Library.states() = shows.value.associate { it.title to it.status }
    private suspend fun <T> soon(wait: suspend () -> T): T = withTimeout(20_000) { wait() }
    private val personal = "Take It Personal"
    private val composer = "Composer of the Week"
    @AfterTest fun appleAgain() { Apple.base = "https://itunes.apple.com"; Apple.intervalMs = 3100 }

    @Test fun waitsForAConnectionToFindThePosterShows() = runBlocking {
        connected = false; listed = setOf(personal, composer)
        val lib = justInstalled("takeitpersonal", "composer")
        lib.startSetup()
        soon { lib.setup.first { it.note.isNotEmpty() } }
        lib.startSetup()                                         // the window is opened again, and there's still no connection
        soon { while (looked.toSet().size < 2) delay(20) }
        delay(200)
        assertEquals(mapOf(personal to "pending", composer to "pending"), lib.states(), "a show that couldn't be asked about hasn't been missed")
        assertEquals(listOf(true, 2, 0), lib.setup.value.let { listOf(it.running, it.total, it.done) })
        connected = true
        lib.startSetup()
        val end = soon { lib.setup.first { !it.running } }
        assertEquals(mapOf(personal to "ready", composer to "ready"), lib.states())
        assertEquals(listOf<Any>(2, 2, ""), listOf(end.total, end.done, end.note))
    }

    @Test fun carriesOnWhereTheConnectionWasLost() = runBlocking {
        listed = setOf(personal, composer); lastAnswer = personal
        val lib = justInstalled("takeitpersonal", "composer")
        lib.startSetup()
        soon { lib.setup.first { it.note.isNotEmpty() } }
        assertEquals(mapOf(personal to "ready", composer to "pending"), lib.states(), "neither it nor the show that was found answers, so it's the connection")
        assertEquals(1, lib.setup.value.done)
        lastAnswer = "nothing"; connected = true
        lib.startSetup()
        soon { lib.setup.first { !it.running } }
        assertEquals(mapOf(personal to "ready", composer to "ready"), lib.states())
    }

    @Test fun saysWhichShowsAreNotThere() = runBlocking {
        listed = setOf(personal)
        val lib = justInstalled("takeitpersonal", "composer")
        lib.startSetup()
        soon { lib.setup.first { !it.running && it.total > 0 } }
        assertEquals(mapOf(personal to "ready", composer to "missing"), lib.states(), "the directory answered, and doesn't have it")
    }

    @Test fun aShowThatNeverAnswersDoesNotKeepTheOthers() = runBlocking {
        listed = setOf(personal, composer); silentOn = setOf(personal)
        val lib = justInstalled("takeitpersonal", "composer")
        lib.startSetup()
        soon { lib.setup.first { !it.running && it.total > 0 } }
        assertEquals(mapOf(personal to "missing", composer to "ready"), lib.states(), "the others answer, so it isn't the connection")
        silentOn = emptySet()
        assertEquals(1, lib.retryMissing())
        soon { lib.shows.first { l -> l.all { it.status == "ready" } } }
        soon { lib.setup.first { !it.running } }
        Unit
    }

    @Test fun looksForAShowThatWasBroughtBack() = runBlocking {
        listed = setOf(personal, composer)
        val lib = justInstalled("takeitpersonal", "composer")
        lib.remove("p-composer")
        lib.startSetup()
        soon { lib.setup.first { !it.running && it.total > 0 } }
        assertEquals(mapOf(personal to "ready"), lib.states())
        lib.undoRemove()
        soon { lib.shows.first { l -> l.size == 2 && l.all { it.status == "ready" } } }
        Unit
    }

    @Test fun keepsAFeedThatDoesNotAnswerToday() = runBlocking {
        val lib = Library(shelf(Show(sid = "s", title = "Moody", feedUrl = "$site/moody.xml", link = "$site/player")), scope)
        lib.load()
        assertNull(lib.refreshNow("s"))
        mood = "silent"
        assertEquals("Couldn’t reach the site. Check the connection, then try again.", lib.refreshNow("s"))
        assertEquals(listOf("rss", "No. 1"), listOf(lib.show("s")!!.source, lib.sorted("s").single().title), "a lost connection is no reason to give up its feed")
        mood = "gone"
        assertNull(lib.refreshNow("s"))
        assertEquals("web", lib.show("s")!!.source, "a feed that isn't there any more is another matter")
    }

    @Test fun asksOnlyForWhatIsNew() = runBlocking {
        var time = 1_750_000_000_000L
        Clock.now = { time }
        val disk = shelf(Show(sid = "s", title = "Local", feedUrl = "$site/feed.xml"))

        val lib = Library(disk, scope)
        lib.load()
        assertNull(lib.refreshNow("s"))
        assertEquals(listOf("No. 2", "No. 1"), lib.sorted("s").map { it.title }, "an episode listed twice appears once")
        val first = lib.episodes.value["s"]

        lib.refreshEvery()
        assertEquals(1, asked.size, "a show just looked at is left alone")

        time += 3_600_000
        lib.refreshEvery()
        assertEquals(listOf("", "\"v2\""), asked.toList(), "the site is told which copy is here")
        assertSame(first, lib.episodes.value["s"], "nothing new, nothing changed")

        items = 3; time += 3_600_000
        lib.refreshEvery()
        assertEquals("No. 3", lib.sorted("s").first().title)

        tags = false; time += 3_600_000                      // a site that always sends everything
        lib.refreshEvery()
        lib.refreshEvery(force = true)
        assertEquals(5, asked.size)
        assertEquals(3, lib.sorted("s").size)

        val reopened = Library(disk, scope)                  // what it knows about the feed outlives the app
        reopened.load()
        reopened.refreshEvery()
        assertEquals(5, asked.size)
        lib.clearEpisodeCache()
        assertTrue(disk.list("eps-").isEmpty() && disk.read("feeds.json") == null)
    }

    @Test fun readsTheFeedOfADailyShow() = runBlocking {
        daily = 2100
        val lib = Library(shelf(), scope)
        lib.load()
        val sid = lib.addByLink("$site/daily.xml").sid
        fun shown() = lib.episodes.value[sid]!!.let { it.size to it.first().title }
        assertEquals(2100 to "No. 2100", shown(), "a feed of 5 MB is as good as any other")
        assertEquals(2100, Peek.feed("$site/daily.xml").episodes.size)
        assertNull(lib.refreshNow(sid))
        val first = lib.episodes.value[sid]
        assertNull(lib.refreshNow(sid))
        assertSame(first, lib.episodes.value[sid], "the same feed again")

        daily = 2101; cutOff = true
        assertEquals("The site stopped answering partway through.", lib.refreshNow(sid))
        assertEquals(2100 to "No. 2100", shown(), "half a feed doesn't cost the other half")
        cutOff = false
        assertNull(lib.refreshNow(sid))
        assertEquals(2101 to "No. 2101", shown(), "and the next time it's read from the start")
    }

    @Test fun hangsUpOnWhatItNoLongerNeeds() = runBlocking {
        daily = 2100
        withTimeout(10_000) { Net.open("$site/daily.xml") { delay(300) } }      // by then more has come in than is kept, and nobody reads it
    }

    @Test fun readsFeedsInOldCharsets() = runBlocking {
        Net.charsetDecoder = { bytes, name -> try { String(bytes, charset(name)) } catch (e: IllegalArgumentException) { null } }
        try {
            for ((name, title) in listOf("ISO-8859-1" to "Café à Orléans", "windows-1251" to "Радио", "GBK" to "随机波动", "Shift_JIS" to "落語の時間", "UTF-8" to "Ünïcödé 😀")) {
                val info = Peek.feed("$site/old.xml?" + URLEncoder.encode("$name:$title", "UTF-8"))
                assertEquals(title, info.title)
                assertEquals((1..2000).map { "$title$it" }, info.episodes.map { it.title }, name)
            }
        } finally { Net.charsetDecoder = { _, _ -> null } }
    }

    @Test fun previewsTheFeedOfAPage() = runBlocking {
        assertEquals("Local", Peek.feed("$site/watch/with-a-feed").title)
        assertEquals("Afterhours couldn’t find a feed or any episodes on that page.", try { Peek.feed("$site/page"); null } catch (e: FetchException) { e.message })
        assertEquals("The site answered with an error (404).", try { Peek.feed("$site/nothing"); null } catch (e: FetchException) { e.message })
    }

    @Test fun keepsWhatTheListenerDoesMeanwhile() = runBlocking {
        val lib = Library(shelf(Show(sid = "s", title = "Slow", feedUrl = "$site/slow.xml")), scope)
        lib.load()
        val looking = async(Dispatchers.Default) { lib.refreshNow("s") }
        called.acquire()
        lib.setPinned("s", true); lib.rename("s", "Mine"); lib.setGroup("s", "Evenings"); lib.setCoverStyle("s", "g=1")
        answer.release()
        assertNull(looking.await())
        val s = lib.show("s")!!
        assertEquals("It takes its time.", s.description, "what the feed says is taken in")
        assertEquals(listOf(true, "Mine", "Evenings", "g=1"), listOf(s.pinned, s.alias, s.group, s.coverStyle), "and the show stays as it was arranged meanwhile")
    }

    @Test fun leavesNothingOfAShowRemovedMeanwhile() = runBlocking {
        val disk = shelf(Show(sid = "s", title = "Slow", feedUrl = "$site/slow.xml"))
        val lib = Library(disk, scope)
        lib.load()
        val looking = async(Dispatchers.Default) { lib.refreshNow("s") }
        called.acquire()
        lib.remove("s")
        answer.release()
        looking.await()
        assertTrue(lib.shows.value.isEmpty() && lib.episodes.value.isEmpty(), "its episodes don't come back without it")
        assertTrue(disk.list("eps-").isEmpty())
    }

    @Test fun followsANewSourceGivenMeanwhile() = runBlocking {
        val lib = Library(shelf(Show(sid = "s", title = "Slow", feedUrl = "$site/slow.xml")), scope)
        lib.load()
        val looking = async(Dispatchers.Default) { lib.refreshNow("s") }
        called.acquire()
        val changing = async(Dispatchers.Default) { lib.changeSource("s", "$site/feed.xml") }
        lib.shows.first { it.single().feedUrl == "$site/feed.xml" }
        answer.release()
        assertNull(looking.await())
        assertNull(changing.await())
        assertEquals("$site/feed.xml", lib.show("s")?.feedUrl)
        assertEquals(listOf("No. 2", "No. 1"), lib.sorted("s").map { it.title }, "the episodes are the new source's")
    }

    @Test fun clearsOnlyWhatCanBeDownloadedAgain() = runBlocking {
        val disk = shelf(Show(sid = "s", title = "Local", feedUrl = "$site/feed.xml"))
        val lib = Library(disk, scope)
        lib.load()
        lib.refreshNow("s")
        lib.addLocal(listOf(LocalAudio("content://media/7", "Voice memo.m4a", 1000)))
        lib.clearEpisodeCache()
        val reopened = Library(disk, scope)
        reopened.load()
        assertEquals(listOf("Voice memo"), reopened.sorted("local").map { it.title }, "imported files can't be downloaded again, so their list stays")
        assertNull(lib.refreshNow("s"))
        assertTrue("No. 2" in disk.read("eps-s.json").orEmpty(), "the next look at a show saves its list again, even when nothing's new")
    }

    @Test fun neverHasAShowTwice() = runBlocking {
        // this show was added from one address, and has moved to another since
        val old = "$site/old.xml"
        val moved = Show(sid = stableId("u-", old), title = "Moved", feedUrl = "$site/feed.xml")
        val disk = shelf(moved, moved)                           // and an earlier version managed to keep it twice
        val lib = Library(disk, scope)
        lib.load()
        assertEquals(1, lib.shows.value.size)
        assertEquals(moved.sid, lib.addFromApple(AppleShow(1, title = "Moved", artist = "", feedUrl = old, artwork = "", genre = "")).sid)
        assertEquals(moved.sid, lib.addByLink("$site/feed.xml").sid)
        assertEquals(0, lib.importOpml("""<opml><body><outline title="Moved" xmlUrl="$old"/><outline title="Moved" xmlUrl="$site/feed.xml"/></body></opml>"""))
        assertEquals(1, lib.shows.value.size)
    }

    @Test fun fillsInThePosterShowsFromAnotherList() = runBlocking {
        val disk = Disk()                                        // just installed: the poster shows are still to be found
        val lib = Library(disk, scope)
        lib.load()
        val before = lib.shows.value
        val known = before.first()
        lib.setPinned(known.sid, true)
        val n = lib.importOpml("""<opml><body><outline title="${known.title.uppercase()}" xmlUrl="$site/feed.xml"/><outline title="${known.title}" xmlUrl="$site/slow.xml"/><outline title="Another" xmlUrl="$site/feed.xml?2"/></body></opml>""")
        assertEquals(3, n)
        assertEquals(before.size + 2, lib.shows.value.size, "the poster show isn't there a second time")
        val s = lib.show(known.sid)!!
        assertEquals(listOf("ready", "$site/feed.xml", known.title, true), listOf(s.status, s.feedUrl, s.title, s.pinned))
        assertEquals(listOf("$site/slow.xml", "$site/feed.xml?2"), lib.shows.value.takeLast(2).map { it.feedUrl }, "another feed of the same name is a show of its own")
        assertEquals("No. 2", lib.episodes.first { !it[known.sid].isNullOrEmpty() }[known.sid]!!.first().title)
        answer.release()
    }

    @Test fun aSearchThatIsNoLongerWantedIsNotAFailure() = runBlocking {
        var ended: Throwable? = null
        val job = scope.async { coroutineContext[Job]!!.cancel(); try { Radio.stations("XX") } catch (e: Throwable) { ended = e } }
        job.join()
        assertTrue(ended is CancellationException, "it ended with $ended")
    }

    @Test fun aVideoLinkSaysWhatItNeeds() = runBlocking {
        Video.bridge = object : VideoBridge {
            override val available = false
            override val needs = "It needs a computer."
            override fun handles(url: String) = "/watch" in url
            override suspend fun feed(url: String, sid: String) = throw IllegalStateException()
            override suspend fun audio(url: String, status: (String, Float) -> Unit) = throw IllegalStateException()
            override suspend fun search(query: String, limit: Int) = emptyList<VideoHit>()
        }
        try {
            val lib = Library(shelf(), scope)
            lib.load()
            suspend fun answerTo(look: suspend () -> Unit) = try { look(); null } catch (e: FetchException) { e.message }
            assertEquals("It needs a computer.", answerTo { lib.addByLink("$site/watch/alone") })
            assertEquals("It needs a computer.", answerTo { Peek.feed("$site/watch/alone") })
            assertEquals("Afterhours couldn’t find a feed or any episodes on that page.", answerTo { lib.addByLink("$site/page") }, "any other page is what it was")
            assertEquals("$site/feed.xml", lib.addByLink("$site/watch/with-a-feed").feedUrl, "a page that links to the show's feed needs nothing else")
        } finally { Video.bridge = null }
    }

    @Test fun aComputerThatIsNotThereIsSaidSo() = runBlocking {
        val bridge = RemoteVideo()
        val films = "https://www.youtube.com/playlist?list=1"
        Video.bridge = bridge
        Paired.link = "$site/?key=k"
        try {
            val lib = Library(shelf(), scope)
            lib.load()
            suspend fun answerTo(look: suspend () -> Unit) = try { look(); null } catch (e: FetchException) { e.message }
            val away = "Couldn’t reach your computer. Check that both are on the same Wi-Fi and that phone access is on."
            suspend fun allSayAway(why: String) {
                assertEquals(away, answerTo { lib.addByLink(films) }, why)
                assertEquals(away, answerTo { Peek.feed(films) }, why)
                assertEquals(away, answerTo { bridge.audio(films) { _, _ -> } }, why)
                assertEquals(away, answerTo { bridge.search("films", 6) }, why)
            }
            computer = "<html><body>Welcome! Sign in to use the Wi-Fi.</body></html>"
            allSayAway("something else has its address")
            connected = false
            allSayAway("nobody answers")
            connected = true
            computer = """{"error":"Install yt-dlp on this computer to play videos as audio."}"""
            assertEquals("Install yt-dlp on this computer to play videos as audio.", answerTo { bridge.audio(films) { _, _ -> } }, "its own words, when it has some")
            computer = Json.encodeToString(FeedInfo.serializer(), FeedInfo("Films", "Someone", "", "", films, listOf(Episode(id = "v", sid = "", title = "A film", url = "https://youtu.be/1"))))
            val show = lib.addByLink(films)
            assertEquals("Films" to "video", show.title to show.source)
            assertEquals(1, lib.episodes.value[show.sid]?.size)
        } finally { Video.bridge = null; Paired.link = "" }
    }

    @Test fun whateverGoesWrongWithALinkIsSaid() = runBlocking {
        Video.bridge = object : VideoBridge {
            override val available = true
            override fun handles(url: String) = "/watch" in url
            override suspend fun feed(url: String, sid: String) = throw IllegalStateException("anything at all")
            override suspend fun audio(url: String, status: (String, Float) -> Unit) = throw IllegalStateException()
            override suspend fun search(query: String, limit: Int) = emptyList<VideoHit>()
        }
        try {
            val lib = Library(shelf(), scope)
            lib.load()
            assertEquals("Couldn’t add that show.", try { lib.addByLink("$site/watch/1"); null } catch (e: FetchException) { e.message })
        } finally { Video.bridge = null }
    }
}
