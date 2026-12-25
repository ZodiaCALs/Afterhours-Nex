package app.afterhours.core

object Feeds {
    val AUDIO_EXT = Regex("\\.(mp3|m4a|m4b|aac|ogg|oga|opus|wav|flac)(\\?|#|$)", RegexOption.IGNORE_CASE)

    fun looksLikeFeed(text: String): Boolean {
        val head = text.take(6000).lowercase()
        return "<rss" in head || "<feed" in head || ("<channel" in head && "<item" in text.lowercase())
    }

    /** Whether [text], a feed or the beginning of one, has something to listen to. */
    fun hasAudio(text: String): Boolean = looksLikeFeed(text) && text.contains("<enclosure", ignoreCase = true)

    /** The link led to something else than a feed. */
    class NotAFeed : FetchException("That link doesn’t look like a podcast feed.")

    /** A feed that has just been fetched, and how it looks now. There's no [info] when it still looks as it did the last time. */
    internal class Fresh(val info: FeedInfo?, val mark: FeedMark)

    suspend fun fetch(url: String, sid: String, notes: Int = NOTES): FeedInfo = refresh(url, sid, null, notes).info!!

    /**
     * Fetches a feed and reads it while it's coming in: that of a daily show can be 20 MB long, and all of it at once is more than a tablet may
     * have room for. [last] is how it looked the last time, and [notes] how much is kept of what's written about each episode.
     */
    internal suspend fun refresh(url: String, sid: String, last: FeedMark?, notes: Int): Fresh =
        Net.open(url, last?.etag.orEmpty(), last?.modified.orEmpty()) { site ->
            fun mark(hash: Int) = FeedMark(url, site.etag, site.modified, hash, Clock.now())
            if (site.unchanged) return@open Fresh(null, mark(last?.hash ?: 0))
            val feed = Reader(sid, site.finalUrl, notes)
            val letters = Letters(site.type)
            val held = ArrayList<ByteArray>()         // some sites always send the whole feed: a short one is only read once it's clear that it's new
            var begun = false
            fun read() {
                for (piece in held) {
                    val text = letters.read(piece)
                    if (!begun && text.isNotEmpty()) { begun = true; if (!ROOT.containsMatchIn(text)) throw NotAFeed() }
                    feed.read(text)
                }
                held.clear()
            }
            var size = 0
            var hash = 1                              // as contentHashCode makes it
            while (size < MOST) {
                val piece = site.next() ?: break
                size += piece.size
                for (b in piece) hash = 31 * hash + b
                held += piece
                if (last == null || size > HELD) read()
            }
            if (hash == last?.hash) return@open Fresh(null, mark(hash))
            read()
            feed.read(letters.rest())
            Fresh(feed.end(), mark(hash))
        }

    private val ROOT = Regex("<(rss|feed|[\\w.-]*:?rdf)\\b", RegexOption.IGNORE_CASE)
    private const val MOST = 25 shl 20                // of a feed longer still, that's as far as it's read: the newest episodes come first
    private const val HELD = 1 shl 20

    /** Reads an RSS or Atom feed. Episodes without audio are left out. */
    fun parse(text: String, sid: String, feedUrl: String): FeedInfo = Reader(sid, feedUrl).run { read(text); end() }

    /** Reads a feed a piece at a time. Each episode is made as its element closes, so only one is ever in memory as XML. */
    class Reader(private val sid: String, private val feedUrl: String, private val notes: Int = NOTES) {
        private val items = ArrayList<Episode>()
        private val seen = HashSet<String>()
        private val xml = MiniXml.Reader { node ->
            when {
                node.name.equals("item", true) -> { rssEpisode(node, sid, feedUrl, seen, notes)?.let { items.add(it) }; true }
                node.name.equals("entry", true) -> { atomEpisode(node, sid, feedUrl, notes)?.let { items.add(it) }; true }
                else -> false
            }
        }

        fun read(piece: String) = xml.read(piece)

        fun end(): FeedInfo {
            val doc = xml.end()
            val rss = doc.children.firstOrNull { it.name.equals("rss", true) || it.name.endsWith("RDF", true) }
            val atom = doc.children.firstOrNull { it.name.equals("feed", true) }
            return when {
                rss != null -> rss(rss.child("channel") ?: rss, items)
                atom != null -> atom(atom, items)
                else -> throw NotAFeed()
            }
        }
    }

    private const val NOTES = 4000                    // characters of notes kept while reading a feed

    private fun rssEpisode(item: XmlNode, sid: String, base: String, seen: MutableSet<String>, notes: Int): Episode? {
        val enclosure = item.child("enclosure")
        var url = enclosure?.attr("url").orEmpty()
        if (url.isBlank()) url = item.all("media:content").firstOrNull { it.attr("type").startsWith("audio") || AUDIO_EXT.containsMatchIn(it.attr("url")) }?.attr("url").orEmpty()
        if (url.isBlank()) return null
        url = resolveUrl(base, url.trim())
        if (!seen.add(url)) return null
        val guid = item.childText("guid")
        val desc = item.child("content:encoded")?.text ?: item.child("description")?.text ?: item.childText("itunes:summary")
        return Episode(
            id = episodeId(sid, guid.ifBlank { url }), sid = sid,
            title = clean(item.childText("title")).ifBlank { "Untitled episode" }, url = url,
            date = parseDate(item.childText("pubDate").ifBlank { item.childText("dc:date") }),
            duration = parseDuration(item.childText("itunes:duration")),
            image = item.child("itunes:image")?.attr("href").orEmpty(),
            desc = stripHtml(desc, notes), guid = guid,
            transcript = item.all("podcast:transcript").firstOrNull()?.attr("url").orEmpty(),
        )
    }

    private fun atomEpisode(e: XmlNode, sid: String, base: String, notes: Int): Episode? {
        val link = e.all("link").firstOrNull { it.attr("rel") == "enclosure" || it.attr("type").startsWith("audio") }?.attr("href") ?: return null
        val url = resolveUrl(base, link)
        val id = e.childText("id")
        return Episode(
            id = episodeId(sid, id.ifBlank { url }), sid = sid, title = clean(e.childText("title")).ifBlank { "Untitled episode" }, url = url,
            date = parseDate(e.childText("published").ifBlank { e.childText("updated") }),
            desc = stripHtml(e.child("content")?.text ?: e.childText("summary"), notes), guid = id,
        )
    }

    private fun rss(ch: XmlNode, episodes: List<Episode>): FeedInfo {
        val image = ch.child("itunes:image")?.attr("href")?.takeIf { it.isNotBlank() } ?: ch.child("image")?.childText("url") ?: ""
        return FeedInfo(
            title = clean(ch.childText("title")), author = clean(ch.childText("itunes:author").ifBlank { ch.childText("author") }),
            image = image.trim(), description = stripHtml(ch.child("description")?.text ?: ch.childText("itunes:summary")),
            link = ch.childText("link"), episodes = episodes,
        )
    }

    private fun atom(feed: XmlNode, episodes: List<Episode>): FeedInfo {
        val home = feed.all("link").firstOrNull { it.attr("rel").isEmpty() || it.attr("rel") == "alternate" }?.attr("href").orEmpty()
        return FeedInfo(clean(feed.childText("title")), clean(feed.child("author")?.childText("name")), feed.childText("logo").ifBlank { feed.childText("icon") },
            stripHtml(feed.childText("subtitle")), home, episodes)
    }
}
