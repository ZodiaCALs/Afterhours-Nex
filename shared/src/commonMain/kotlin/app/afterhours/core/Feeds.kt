package app.afterhours.core

object Feeds {
    val AUDIO_EXT = Regex("\\.(mp3|m4a|m4b|aac|ogg|oga|opus|wav|flac)(\\?|#|$)", RegexOption.IGNORE_CASE)

    fun looksLikeFeed(text: String): Boolean {
        val head = text.take(6000).lowercase()
        return "<rss" in head || "<feed" in head || ("<channel" in head && "<item" in text.lowercase())
    }

    /** Read an RSS or Atom feed. Episodes without audio are left out. */
    fun parse(text: String, sid: String, feedUrl: String): FeedInfo {
        val items = ArrayList<Episode>()
        val seen = HashSet<String>()
        // each episode is made as its element closes, so only one is ever in memory as XML
        val doc = MiniXml.parse(text) { node ->
            when {
                node.name.equals("item", true) -> { rssEpisode(node, sid, feedUrl, seen)?.let { items.add(it) }; true }
                node.name.equals("entry", true) -> { atomEpisode(node, sid, feedUrl)?.let { items.add(it) }; true }
                else -> false
            }
        }
        val rss = doc.children.firstOrNull { it.name.equals("rss", true) || it.name.endsWith("RDF", true) }
        val atom = doc.children.firstOrNull { it.name.equals("feed", true) }
        return when {
            rss != null -> rss(rss.child("channel") ?: rss, items)
            atom != null -> atom(atom, items)
            else -> throw FetchException("That link doesn’t look like a podcast feed.")
        }
    }

    private const val NOTES = 4000                    // characters of notes kept while reading a feed

    private fun rssEpisode(item: XmlNode, sid: String, base: String, seen: MutableSet<String>): Episode? {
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
            desc = stripHtml(desc, NOTES), guid = guid,
            transcript = item.all("podcast:transcript").firstOrNull()?.attr("url").orEmpty(),
        )
    }

    private fun atomEpisode(e: XmlNode, sid: String, base: String): Episode? {
        val link = e.all("link").firstOrNull { it.attr("rel") == "enclosure" || it.attr("type").startsWith("audio") }?.attr("href") ?: return null
        val url = resolveUrl(base, link)
        val id = e.childText("id")
        return Episode(
            id = episodeId(sid, id.ifBlank { url }), sid = sid, title = clean(e.childText("title")).ifBlank { "Untitled episode" }, url = url,
            date = parseDate(e.childText("published").ifBlank { e.childText("updated") }),
            desc = stripHtml(e.child("content")?.text ?: e.childText("summary"), NOTES), guid = id,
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
