package app.afterhours.core

/** A forgiving XML reader for feeds: it never throws, and it copes with the broken markup real feeds contain. */
class XmlNode(val name: String, val attrs: Map<String, String> = emptyMap()) {
    val children = ArrayList<XmlNode>(4)
    private var first = ""                            // nearly every element has one piece of text, so there's rarely more to join
    private var more: StringBuilder? = null
    val text: String get() = more?.toString() ?: first
    internal fun addText(s: String) { if (first.isEmpty()) first = s else (more ?: StringBuilder(first).also { more = it }).append(s) }
    fun child(n: String): XmlNode? = children.firstOrNull { it.name.equals(n, ignoreCase = true) }
    fun all(n: String): List<XmlNode> = children.filter { it.name.equals(n, ignoreCase = true) }
    fun childText(n: String): String = child(n)?.text?.trim() ?: ""
    fun attr(n: String): String = attrs[n] ?: attrs.entries.firstOrNull { it.key.equals(n, ignoreCase = true) }?.value ?: ""
}

object MiniXml {
    private val NONE = emptyMap<String, String>()
    private val ATTR = Regex("([^\\s=/]+)\\s*(?:=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+)))?")

    /** Reads [src] into a tree. */
    fun parse(src: String): XmlNode = Reader().run { read(src); end() }

    /**
     * Reads XML that arrives a piece at a time into a tree. With [take], each element is offered as it closes: when it's taken, the tree lets
     * go of it, so a feed of thousands of episodes is never in memory all at once.
     */
    class Reader(private val take: ((XmlNode) -> Boolean)? = null) {
        private val root = XmlNode("#document")
        private val stack = ArrayDeque<XmlNode>().apply { addLast(root) }
        private val waiting = StringBuilder()         // a tag, or some text, whose end hasn't arrived
        private var enough = 0                        // how long it has to be before looking for its end again is worthwhile

        fun read(piece: String) {
            waiting.append(piece)
            if (waiting.length < enough) return
            val src = waiting.toString()
            val at = go(src, last = false)
            waiting.clear()
            waiting.append(src, at, src.length)
            enough = waiting.length * 2
        }

        /** The tree, once everything has arrived. */
        fun end(): XmlNode {
            go(waiting.toString(), last = true)
            waiting.clear()
            while (stack.size > 1) close()            // a feed cut off partway: what's open counts too
            return root
        }

        private fun close() {
            val done = stack.removeAt(stack.lastIndex)
            if (take != null && take(done)) stack.last().children.let { if (it.lastOrNull() === done) it.removeAt(it.lastIndex) else it.remove(done) }
        }

        /** Reads [src] as far as it goes, and returns where it stopped: at something that isn't all there yet, unless it's the [last] of it. */
        private fun go(src: String, last: Boolean): Int {
            val n = src.length
            var i = 0
            while (i < n) {
                val lt = src.indexOf('<', i)
                if (lt < 0 && !last) return i
                if (lt < 0) { stack.last().addText(decodeEntities(src.substring(i))); return n }
                if (lt > i) stack.last().addText(decodeEntities(src.substring(i, lt)))
                val tag = lt + 1 < n && (src[lt + 1].isLetter() || src[lt + 1] == '_')
                val e = when {
                    tag -> tagEnd(src, lt + 1)
                    src.startsWith("<!--", lt) -> src.indexOf("-->", lt + 4)
                    src.startsWith("<![CDATA[", lt) -> src.indexOf("]]>", lt + 9)
                    src.startsWith("<?", lt) -> src.indexOf("?>", lt + 2)
                    src.startsWith("<!", lt) || src.startsWith("</", lt) -> src.indexOf('>', lt + 2)
                    else -> lt
                }.let { if (it >= 0) it else n }
                if ((e == n || lt == n - 1) && !last) return lt
                when {
                    tag -> {
                        val selfClosing = src[e - 1] == '/'
                        val end = if (selfClosing) e - 1 else e
                        var nameEnd = lt + 1
                        while (nameEnd < end && !src[nameEnd].isWhitespace()) nameEnd++
                        val node = XmlNode(src.substring(lt + 1, nameEnd), if (nameEnd == end) NONE else attrs(src.substring(nameEnd, end)))
                        stack.last().children.add(node)
                        if (!selfClosing) stack.addLast(node)
                        i = e + 1
                    }
                    src.startsWith("<!--", lt) -> i = e + 3
                    src.startsWith("<![CDATA[", lt) -> { stack.last().addText(src.substring(lt + 9, e)); i = e + 3 }
                    src.startsWith("<?", lt) -> i = e + 2
                    src.startsWith("</", lt) -> {
                        val name = src.substring(lt + 2, e).trim()
                        val at = stack.indexOfLast { it.name.equals(name, ignoreCase = true) }
                        if (at > 0) while (stack.size > at) close()
                        i = e + 1
                    }
                    src.startsWith("<!", lt) -> i = e + 1
                    else -> { stack.last().addText("<"); i = lt + 1 }          // a stray "<" in text
                }
            }
            return n
        }
    }

    /** The '>' that ends a tag, skipping quoted attribute values. */
    private fun tagEnd(s: String, from: Int): Int {
        var quote = '\u0000'
        var i = from
        while (i < s.length) {
            val c = s[i]
            if (quote != '\u0000') { if (c == quote) quote = '\u0000' }
            else if (c == '"' || c == '\'') quote = c
            else if (c == '>') return i
            i++
        }
        return s.length
    }

    private fun attrs(s: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (m in ATTR.findAll(s)) {
            val g = m.groups
            out[m.groupValues[1]] = decodeEntities(g[3]?.value ?: g[4]?.value ?: g[5]?.value ?: "")
        }
        return out
    }
}
