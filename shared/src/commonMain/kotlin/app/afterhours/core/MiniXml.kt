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

    /**
     * Reads [src] into a tree. With [take], each element is offered as it closes: when it's taken, the tree lets go of it,
     * so a feed of thousands of episodes is never in memory all at once.
     */
    fun parse(src: String, take: ((XmlNode) -> Boolean)? = null): XmlNode {
        val root = XmlNode("#document")
        val stack = ArrayDeque<XmlNode>()
        stack.addLast(root)
        fun close() {
            val done = stack.removeAt(stack.lastIndex)
            if (take != null && take(done)) stack.last().children.let { if (it.lastOrNull() === done) it.removeAt(it.lastIndex) else it.remove(done) }
        }
        val n = src.length
        var i = 0
        while (i < n) {
            val lt = src.indexOf('<', i)
            if (lt < 0) { stack.last().addText(decodeEntities(src.substring(i))); break }
            if (lt > i) stack.last().addText(decodeEntities(src.substring(i, lt)))
            when {
                src.startsWith("<!--", lt) -> { val e = src.indexOf("-->", lt + 4); i = if (e < 0) n else e + 3 }
                src.startsWith("<![CDATA[", lt) -> {
                    val e = src.indexOf("]]>", lt + 9)
                    stack.last().addText(src.substring(lt + 9, if (e < 0) n else e))
                    i = if (e < 0) n else e + 3
                }
                src.startsWith("<?", lt) -> { val e = src.indexOf("?>", lt + 2); i = if (e < 0) n else e + 2 }
                src.startsWith("<!", lt) -> { val e = src.indexOf('>', lt + 2); i = if (e < 0) n else e + 1 }
                src.startsWith("</", lt) -> {
                    val e = src.indexOf('>', lt + 2)
                    val name = src.substring(lt + 2, if (e < 0) n else e).trim()
                    val at = stack.indexOfLast { it.name.equals(name, ignoreCase = true) }
                    if (at > 0) while (stack.size > at) close()
                    i = if (e < 0) n else e + 1
                }
                else -> {
                    val e = tagEnd(src, lt + 1)
                    val selfClosing = e > lt + 1 && src[e - 1] == '/'
                    val end = if (selfClosing) e - 1 else e
                    var nameEnd = lt + 1
                    while (nameEnd < end && !src[nameEnd].isWhitespace()) nameEnd++
                    val name = src.substring(lt + 1, nameEnd)
                    if (name.isEmpty() || !(name[0].isLetter() || name[0] == '_')) {
                        stack.last().addText("<")   // a stray "<" in text
                        i = lt + 1
                    } else {
                        val node = XmlNode(name, if (nameEnd == end) NONE else attrs(src.substring(nameEnd, end)))
                        stack.last().children.add(node)
                        if (!selfClosing) stack.addLast(node)
                        i = e + 1
                    }
                }
            }
        }
        while (stack.size > 1) close()                // a feed cut off partway: what's open counts too
        return root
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
