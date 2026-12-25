package app.afterhours.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinksTest {
    private fun link(text: String) = (Links.read(text) as? Incoming.Link)?.url
    private fun words(text: String) = (Links.read(text) as? Incoming.Words)?.text

    @Test fun findsTheLinkInWhatAnotherAppShares() {
        assertEquals("https://example.com/show/12", link("Listen to “The Show” on Example: https://example.com/show/12"))
        assertEquals("https://example.com/a?b=c&d=e#f", link("https://example.com/a?b=c&d=e#f\n\nSent from my tablet"))
        assertEquals("http://example.com/feed.xml", link("Try this (http://example.com/feed.xml)."))
        assertEquals("https://example.com/节目", link("听听这个：https://example.com/节目。"))
    }

    @Test fun keepsBracketsThatBelongToTheLink() {
        assertEquals("https://en.wikipedia.org/wiki/Serial_(podcast)", link("See https://en.wikipedia.org/wiki/Serial_(podcast)"))
        assertEquals("https://example.com/a", link("(https://example.com/a)"))
    }

    @Test fun podcastLinksAreWebAddresses() {
        assertEquals("https://example.com/feed.xml", Links.tidy("feed:https://example.com/feed.xml"))
        assertEquals("http://example.com/feed.xml", Links.tidy("feed:http://example.com/feed.xml"))
        assertEquals("http://example.com/feed.xml", Links.tidy("feed://example.com/feed.xml"))
        assertEquals("http://example.com/feed.xml", Links.tidy("pcast://example.com/feed.xml"))
        assertEquals("http://example.com/feed.xml", Links.tidy("ITPC://example.com/feed.xml"))
        assertEquals("http://example.com/feed.xml", Links.tidy("podcast://example.com/feed.xml"))
        assertEquals("https://example.com/feed.xml", link("subscribe: feed:https://example.com/feed.xml"))
    }

    @Test fun readsTheShowInAnAppleLink() {
        assertEquals(1200361736L, Links.appleId("https://podcasts.apple.com/us/podcast/the-daily/id1200361736"))
        assertEquals(1200361736L, Links.appleId("https://podcasts.apple.com/us/podcast/the-daily/id1200361736?i=1000650000000"))
        assertNull(Links.appleId("https://example.com/id1200361736"))
    }

    @Test fun wordsAreSearchedFor() {
        assertEquals("a history of ideas", words("  “a history\n of ideas” "))
        assertNull(Links.read("   "))
        assertNull(Links.read("“”"))
        assertEquals(120, words("a".repeat(500))!!.length)
    }
}
