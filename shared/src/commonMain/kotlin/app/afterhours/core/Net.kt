package app.afterhours.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException

/** What a site sent. */
class Fetched(val bytes: ByteArray, val type: String, val finalUrl: String) {
    val text: String by lazy { Net.decode(bytes, type) }
}

/** What a site is sending, while it's still on its way. [unchanged] means it has nothing newer than the copy described by [etag] and [modified], and sends nothing. */
class Reply(private val body: ByteReadChannel, val type: String, val finalUrl: String, val etag: String, val modified: String, val length: Long?, val unchanged: Boolean) {
    private val room = ByteArray(64 shl 10)

    /** The next piece, or null once that was all. */
    suspend fun next(): ByteArray? {
        var n = 0
        try {
            while (n < room.size) { val more = body.readAvailable(room, n, room.size - n); if (more < 0) break; n += more }
            body.closedCause?.let { throw it }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { throw NoAnswer("The site stopped answering partway through.") }
        return if (n == 0) null else room.copyOf(n)
    }
}

/** Fetching from podcast sites, with a second, browser-like try when a site turns Afterhours away. */
object Net {
    const val APP_UA = "Mozilla/5.0 (compatible; ${AppInfo.NAME}/${AppInfo.VERSION}; podcast player)"
    const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Mobile Safari/537.36"
    private const val ACCEPT = "application/rss+xml, application/xml;q=0.9, text/xml;q=0.9, application/json;q=0.8, text/html;q=0.7, */*;q=0.5"
    private val RETRY = setOf(403, 405, 406, 429, 451, 503)

    /** Decodes text in a charset other than UTF-8; set by the platform. */
    var charsetDecoder: (ByteArray, String) -> String? = { _, _ -> null }

    val client: HttpClient by lazy {
        HttpClient {
            followRedirects = true
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 30_000
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 30_000
            }
        }
    }

    /** Fetches [url]: all of it, or with [enough], only as much as that says is enough. */
    suspend fun fetch(url: String, maxBytes: Int = 25 shl 20, enough: ((String) -> Boolean)? = null): Fetched = open(url) { site ->
        val pieces = Pieces()
        val tooLong = (site.length ?: 0) > maxBytes
        var done = false
        var ask = 1
        while (!done && pieces.size < maxBytes && (enough != null || !tooLong)) {
            pieces += site.next() ?: break
            if (enough != null && pieces.size >= ask) { done = enough(decode(pieces.joined(), site.type)); ask = pieces.size * 2 }
        }
        if (tooLong && !done) throw FetchException("That file is too large to load.")
        Fetched(pieces.joined(maxBytes), site.type, site.finalUrl)
    }

    /**
     * Asks for [url], and lets [use] read the answer as it comes in, so that a long one needn't be in memory all at once. With the [etag] or
     * [modified] date of an earlier copy, a site with nothing new just says so.
     */
    suspend fun <T> open(url: String, etag: String = "", modified: String = "", use: suspend (Reply) -> T): T {
        if (!url.startsWith("http://") && !url.startsWith("https://")) throw FetchException("That isn't a web address Afterhours can open.")
        return try { ask(url, APP_UA, etag, modified, use) } catch (e: TurnedAway) { ask(url, BROWSER_UA, etag, modified, use) }
    }

    private class TurnedAway : Exception()

    private suspend fun <T> ask(url: String, ua: String, etag: String, modified: String, use: suspend (Reply) -> T): T {
        var answered = false
        try {
            return client.prepareGet(url) {
                if (etag.isNotEmpty()) header(HttpHeaders.IfNoneMatch, etag)
                if (modified.isNotEmpty()) header(HttpHeaders.IfModifiedSince, modified)
                header(HttpHeaders.UserAgent, ua)
                header(HttpHeaders.Accept, ACCEPT)
                if (ua == BROWSER_UA) header(HttpHeaders.AcceptLanguage, "en-GB,en;q=0.9,ja;q=0.8,zh;q=0.7")
            }.execute { r ->
                answered = true
                val code = r.status.value
                if (code in RETRY && ua == APP_UA) throw TurnedAway()
                if (code >= 400) throw FetchException("The site answered with an error ($code).")
                val same = code == 304
                val body = r.bodyAsChannel()
                try {
                    use(Reply(body, r.headers[HttpHeaders.ContentType].orEmpty(), r.call.request.url.toString(), if (same) etag else r.headers[HttpHeaders.ETag].orEmpty(),
                        if (same) modified else r.headers[HttpHeaders.LastModified].orEmpty(), r.headers[HttpHeaders.ContentLength]?.toLongOrNull(), same))
                } finally { body.cancel() }              // if there's more of it, nobody's waiting for that
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpRequestTimeoutException) {
            throw NoAnswer("The site took too long to answer.")
        } catch (e: Exception) {
            throw if (answered) e else NoAnswer("Couldn’t reach the site. Check the connection, then try again.")
        }
    }

    private val XML_CHARSET = Regex("<\\?xml[^>]*encoding=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val TYPE_CHARSET = Regex("charset=[\"']?([^;\"'\\s]+)", RegexOption.IGNORE_CASE)

    /** The charset of what begins with [bytes], or null for UTF-8. */
    fun charset(bytes: ByteArray, type: String): String? {
        val head = bytes.copyOf(minOf(bytes.size, 300)).decodeToString()
        val charset = XML_CHARSET.find(head)?.groupValues?.get(1) ?: TYPE_CHARSET.find(type)?.groupValues?.get(1)
        return charset?.takeUnless { it.equals("utf-8", true) || it.equals("utf8", true) }
    }

    fun decode(bytes: ByteArray, type: String): String = charset(bytes, type)?.let { charsetDecoder(bytes, it) } ?: bytes.decodeToString()
}

/** Bytes that came in one after another. */
internal class Pieces {
    private val all = ArrayList<ByteArray>()
    var size = 0
        private set

    operator fun plusAssign(piece: ByteArray) { all += piece; size += piece.size }

    /** All of them as one, or the first [most] bytes. */
    fun joined(most: Int = size): ByteArray {
        val out = ByteArray(minOf(most, size))
        var at = 0
        for (piece in all) { val n = minOf(piece.size, out.size - at); piece.copyInto(out, at, 0, n); at += n }
        return out
    }
}

/** Turns what's coming in into text a piece at a time, without cutting a letter in two. */
internal class Letters(private val type: String) {
    private var begun = false
    private var charset: String? = null
    private var over = ByteArray(0)                   // the beginning of a letter, whose end comes with the next piece
    private val whole = Pieces()                      // everything, in the few old charsets that can't be read from just anywhere

    fun read(piece: ByteArray): String {
        if (!begun) { begun = true; charset = Net.charset(piece, type)?.takeIf { Net.charsetDecoder(piece, it) != null } }
        val old = charset
        if (old != null) return if (ONE_BYTE.containsMatchIn(old)) Net.charsetDecoder(piece, old).orEmpty() else { whole += piece; "" }
        val bytes = if (over.isEmpty()) piece else over + piece
        val end = lastLetter(bytes)
        over = bytes.copyOfRange(end, bytes.size)
        return bytes.decodeToString(0, end)
    }

    /** What's left once everything has come in. */
    fun rest(): String = charset?.let { if (whole.size > 0) Net.charsetDecoder(whole.joined(), it) else "" } ?: over.decodeToString()

    /** Where the last letter begins if it isn't all there, or the end. */
    private fun lastLetter(b: ByteArray): Int {
        var i = b.size - 1
        while (i > 0 && b.size - i < 4 && b[i].toInt() and 0xC0 == 0x80) i--
        if (i < 0) return b.size
        val first = b[i].toInt() and 0xFF
        val long = when { first >= 0xF0 -> 4; first >= 0xE0 -> 3; first >= 0xC0 -> 2; else -> 1 }
        return if (i + long > b.size) i else b.size
    }

    private companion object { val ONE_BYTE = Regex("^(iso[-_]?8859|windows-125|cp-?125|latin|(us-)?ascii|koi8|mac)", RegexOption.IGNORE_CASE) }
}
