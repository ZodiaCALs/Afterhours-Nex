package app.afterhours.core

/** What another app sent here: a link to a show, or some words to search for. */
sealed interface Incoming {
    data class Link(val url: String) : Incoming
    data class Words(val text: String) : Incoming
}

/** Reads what other apps share. */
object Links {
    /** The first link in [text], if it has one (the rest is usually "Listen to … on …"); otherwise the words themselves. */
    fun read(text: String): Incoming? {
        LINK.find(text)?.let { return Incoming.Link(tidy(it.value)) }
        val words = text.replace(SPACES, " ").trim { it.isWhitespace() || it in QUOTES }
        return if (words.isEmpty()) null else Incoming.Words(words.take(120))
    }

    /** A podcast link as a web address: "feed:", "pcast:", "itpc:" and "podcast:" are other names for "http:", and sites that want "https:" send us on there. */
    fun tidy(link: String): String {
        var s = link.trim().trimEnd { it in AFTER || it in QUOTES }
        if (s.endsWith(')') && '(' !in s) s = s.trimEnd(')')
        val app = APP_SCHEME.find(s) ?: return s
        val rest = s.substring(app.range.last + 1)
        return if (WEB.containsMatchIn(rest)) rest else "http://" + rest.trimStart('/')
    }

    /** The number in an Apple Podcasts link, which its directory looks shows up by. */
    fun appleId(url: String): Long? = APPLE_PAGE.find(url)?.groupValues?.get(1)?.toLongOrNull()

    private val LINK = Regex("feed:https?://\\S+|(?:https?|feed|pcast|itpc|podcast)://\\S+", RegexOption.IGNORE_CASE)
    private val APP_SCHEME = Regex("^(?:feed|pcast|itpc|podcast):", RegexOption.IGNORE_CASE)
    private val WEB = Regex("^https?://", RegexOption.IGNORE_CASE)
    private val APPLE_PAGE = Regex("podcasts\\.apple\\.com/.*?/id(\\d+)")
    private val SPACES = Regex("\\s+")
    private const val QUOTES = "\"'“”‘’「」『』《》<>"
    private const val AFTER = ".,;:!?…。，、；：！？]}）】"
}
