package app.afterhours.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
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
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/feed.xml") { x ->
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
        start()
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @AfterTest fun stop() { scope.cancel(); server.stop(0) }

    @Test fun asksOnlyForWhatIsNew() = runBlocking {
        var time = 1_750_000_000_000L
        Clock.now = { time }
        val disk = Disk()
        val json = Json { encodeDefaults = true }
        disk.write("removed.json", json.encodeToString(ListSerializer(String.serializer()), Catalog.data.presets.map { it.key }))
        disk.write("shows.json", json.encodeToString(ListSerializer(Show.serializer()), listOf(Show(sid = "s", title = "Local", feedUrl = "http://127.0.0.1:${server.address.port}/feed.xml"))))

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
}
