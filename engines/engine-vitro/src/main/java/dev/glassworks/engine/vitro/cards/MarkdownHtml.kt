/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import java.util.Locale

/**
 * One node of a sanitized Markdown document: an element, or a text node ([tag] == [TEXT]). The tree is what
 * Home Assistant's `ha-markdown-element` holds after `marked` and the `xss` sanitizer ran: the root is an
 * element named `ha-markdown-element`, so card-mod sheets written against HA's DOM match it.
 */
class MdNode(val tag: String, val attrs: Map<String, String> = emptyMap(), val text: String = "") {
    var parent: MdNode? = null
        private set
    val children = ArrayList<MdNode>(2)

    val isText: Boolean get() = tag == TEXT

    /** The computed style, once [MdCascade.apply] ran (a text node shares its parent's). */
    var style: MdStyle? = null

    fun add(child: MdNode): MdNode {
        child.parent = this
        children += child
        return child
    }

    internal fun replaceChild(index: Int, child: MdNode) {
        children[index].parent = null
        child.parent = this
        children[index] = child
    }

    /** Element children only (text nodes don't count for `:first-child` and friends). */
    fun elementChildren(): List<MdNode> = children.filter { !it.isText }

    /** All the text below this node, as the DOM's `textContent`. */
    fun textContent(): String = if (isText) text else buildString { children.forEach { append(it.textContent()) } }

    /** What an image's `alt` says of this: its text, and the `alt` of an image in it. */
    fun altText(): String = if (tag == "img") attrs["alt"].orEmpty() else if (isText) text else children.joinToString("") { it.altText() }

    override fun toString(): String = if (isText) "\"$text\"" else "<$tag$attrs>$children"

    companion object {
        const val TEXT = "#text"
        const val ROOT = "ha-markdown-element"
    }
}

/**
 * Markdown to HTML the way Home Assistant's markdown worker does it: `marked` with GFM and `breaks: true`
 * (every newline inside a paragraph is a `<br>`), raw HTML blocks and inline tags passed through, pipe tables
 * wrapped in a `<div>`. The result goes through [MdHtml.parse], which applies HA's `xss` whitelist.
 */
object MarkedLite {
    /**
     * [breaks]: `marked`'s option, as `ha-markdown`'s `breaks` passes it (the markdown card sets it; HA's other uses,
     * an update's release notes say, leave it off). Off, a newline inside a paragraph is a space, and only a hard
     * break (two spaces or a backslash before it) is a `<br>`.
     */
    fun toHtml(markdown: String, breaks: Boolean = true): String {
        val before = hardBreaksOnly.get()
        hardBreaksOnly.set(!breaks)
        try {
            return blocksOf(markdown)
        } finally {
            hardBreaksOnly.set(before)
        }
    }

    /** The current [toHtml]'s `breaks` off, for the inline pass deep under it (any thread). */
    private val hardBreaksOnly = object : ThreadLocal<Boolean>() {
        override fun initialValue() = false
    }

    private class InlineMd(val text: String)

    private fun blocksOf(markdown: String): String {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ").split('\n')
        val parts = ArrayList<Any>()
        val defs = HashMap<String, LinkDef>()
        blocks(lines, parts, defs)
        val out = StringBuilder()
        // Cap total reference URL/title expansion like cmark-gfm so a single large definition can't blow up memory.
        val refBudget = intArrayOf(maxOf(100_000, markdown.length))
        for (p in parts) {
            if (p is InlineMd) inlineInto(p.text, 0, p.text.length, out, 0, defs, false, null, refBudget)
            else out.append(p as String)
        }
        return out.toString()
    }

    private val ATX = Regex("""^ {0,3}(#{1,6})(?:[ \t]+(.*?))?(?:[ \t]+#+)?[ \t]*$""")
    private val HR = Regex("""^ {0,3}(?:(?:\*[ \t]*){3,}|(?:-[ \t]*){3,}|(?:_[ \t]*){3,})$""")
    private val SETEXT = Regex("""^ {0,3}(=+|-+)[ \t]*$""")
    private val FENCE = Regex("""^( {0,3})(`{3,}|~{3,})(.*)$""")
    private val QUOTE = Regex("""^ {0,3}> ?(.*)$""")
    private val BULLET = Regex("""^( {0,3})([-*+])( +|$)(.*)$""")
    private val ORDERED = Regex("""^( {0,3})(\d{1,9})([.)])( +|$)(.*)$""")
    private val TASK_PREFIX = Regex("""^\[([ xX])][ \t]+(\S[\s\S]*)$""")
    private val TABLE_DELIM = Regex("""^ {0,3}\|?[ \t]*:?-+:?[ \t]*(?:\|[ \t]*:?-+:?[ \t]*)*\|?[ \t]*$""")
    private val HTML_TYPE1 = Regex("""^ {0,3}<(script|pre|style|textarea)(?:[\s>]|$)""", RegexOption.IGNORE_CASE)
    private val HTML_TYPE6 = Regex("""^ {0,3}</?([a-zA-Z][a-zA-Z0-9-]*)(?:[\s/>]|$)""")
    private val HTML_TYPE7 = Regex(
        """^ {0,3}(?:<[a-zA-Z][a-zA-Z0-9-]*(?:\s+[a-zA-Z_:][a-zA-Z0-9_.:-]*(?:\s*=\s*(?:[^\s"'=<>`]+|'[^']*'|"[^"]*"))?)*+\s*/?>|</[a-zA-Z][a-zA-Z0-9-]*\s*>)[ \t]*$""",
    )
    private val BLOCK_TAGS = setOf(
        "address", "article", "aside", "base", "basefont", "blockquote", "body", "caption", "center", "col",
        "colgroup", "dd", "details", "dialog", "dir", "div", "dl", "dt", "fieldset", "figcaption", "figure",
        "footer", "form", "frame", "frameset", "h1", "h2", "h3", "h4", "h5", "h6", "head", "header", "hr", "html",
        "iframe", "legend", "li", "link", "main", "menu", "menuitem", "nav", "noframes", "ol", "optgroup", "option",
        "p", "param", "search", "section", "summary", "table", "tbody", "td", "tfoot", "th", "thead", "title", "tr",
        "track", "ul",
    )

    private fun isBlank(s: String) = s.isBlank()

    /** The kind of HTML block [line] opens (1, 2 or 6, 7 when [canBe7]), or 0. */
    private fun htmlBlockKind(line: String, canBe7: Boolean): Int {
        val t = line.trimStart()
        if (!t.startsWith("<")) return 0
        if (HTML_TYPE1.containsMatchIn(line)) return 1
        if (t.startsWith("<!--")) return 2
        HTML_TYPE6.find(line)?.let { m -> if (m.groupValues[1].lowercase(Locale.ROOT) in BLOCK_TAGS) return 6 }
        if (canBe7 && HTML_TYPE7.matches(line)) {
            val name = Regex("""</?([a-zA-Z][a-zA-Z0-9-]*)""").find(t)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
            if (name !in setOf("script", "style", "pre")) return 7
        }
        return 0
    }

    /** How many leading characters make [line] an indented code line (four spaces, or a tab), or null. */
    private fun codeIndent(line: String): Int? = when {
        line.startsWith("    ") -> 4
        line.startsWith("\t") -> 1
        else -> null
    }

    /** True when [line] ends the paragraph above it (CommonMark's interrupting blocks). */
    private fun interruptsParagraph(line: String): Boolean =
        ATX.matches(line) || HR.matches(line) || FENCE.matches(line) || QUOTE.matches(line) ||
            htmlBlockKind(line, canBe7 = false) != 0 ||
            BULLET.find(line)?.let { it.groupValues[4].isNotBlank() } == true ||
            ORDERED.find(line)?.let { it.groupValues[2] == "1" && it.groupValues[5].isNotBlank() } == true

    /** An item's own paragraphs, until its list is known to be spaced out or not ([list]): characters no text has. */
    private const val PARAGRAPH = "\uFDD0"
    private const val PARAGRAPH_END = "\uFDD1"

    /**
     * Whether a blank line stands between two of the blocks themselves, which spaces out the list they're an item of
     * ([inItem]). As in `marked`, one inside a nested list or a code block doesn't.
     */
    private fun blocks(lines: List<String>, out: MutableList<Any>, defs: MutableMap<String, LinkDef>, inItem: Boolean = false): Boolean {
        var i = 0
        val n = lines.size
        var apart = false
        var first = true
        val defScan = MarkdownLinks.DefScanState()
        while (i < n) {
            val line = lines[i]
            if (isBlank(line)) { i++; continue }
            // The line above, even where the block before this one read past it.
            if (!first && isBlank(lines[i - 1])) apart = true
            first = false

            // An indented code block (four spaces or a tab): literal text, as marked reads it. It can't interrupt a
            // paragraph, so it's only checked where a block starts.
            if (codeIndent(line) != null) {
                val body = ArrayList<String>()
                var j = i
                while (j < n && (isBlank(lines[j]) || codeIndent(lines[j]) != null)) {
                    body += if (isBlank(lines[j])) "" else lines[j].substring(codeIndent(lines[j])!!)
                    j++
                }
                while (body.isNotEmpty() && body.last().isEmpty()) body.removeAt(body.lastIndex)
                out += "<pre><code>"
                out += escapeText(body.joinToString("\n") + "\n")
                out += "</code></pre>\n"
                i = j
                continue
            }

            val fence = FENCE.find(line)
            if (fence != null && (fence.groupValues[2][0] == '~' || '`' !in fence.groupValues[3])) {
                val marker = fence.groupValues[2]
                // Each content line loses up to the opening fence's own indentation; more than that is kept.
                val fenceIndent = fence.groupValues[1].length
                val body = StringBuilder()
                var j = i + 1
                while (j < n) {
                    val t = lines[j].trim()
                    // A closing fence is indented three spaces at most; four makes it code.
                    val indent = lines[j].length - lines[j].trimStart().length
                    if (indent <= 3 && t.length >= marker.length && t.all { it == marker[0] }) break
                    val lead = lines[j].takeWhile { it == ' ' }.length.coerceAtMost(fenceIndent)
                    body.append(lines[j], lead, lines[j].length).append('\n')
                    j++
                }
                out += "<pre><code>"
                out += escapeText(body.toString())
                out += "</code></pre>\n"
                i = j + 1
                continue
            }

            ATX.find(line)?.let { m ->
                val level = m.groupValues[1].length
                out += "<h$level>"
                out += InlineMd(m.groupValues[2].trim())
                out += "</h$level>\n"
                i++
            }?.let { continue }

            if (HR.matches(line)) { out += "<hr>\n"; i++; continue }

            val html = htmlBlockKind(line, canBe7 = true)
            if (html != 0) {
                var j = i
                val end: (String) -> Boolean = when (html) {
                    1 -> { l -> Regex("""</(script|pre|style|textarea)>""", RegexOption.IGNORE_CASE).containsMatchIn(l) }
                    2 -> { l -> "-->" in l }
                    else -> { _ -> false }
                }
                val buf = StringBuilder()
                while (j < n) {
                    if ((html == 6 || html == 7) && isBlank(lines[j])) break
                    buf.append(lines[j]).append('\n')
                    if (end(lines[j])) { j++; break }
                    j++
                }
                out += buf.toString()
                i = j
                continue
            }

            if (QUOTE.matches(line)) {
                val inner = ArrayList<String>()
                var j = i
                while (j < n) {
                    val q = QUOTE.find(lines[j])
                    if (q != null) {
                        inner += q.groupValues[1]
                    } else if (!isBlank(lines[j]) && inner.isNotEmpty() && !isBlank(inner.last()) && !interruptsParagraph(lines[j])) {
                        inner += lines[j] // lazy continuation
                    } else {
                        break
                    }
                    j++
                }
                out += "<blockquote>\n"
                blocks(inner, out, defs)
                out += "</blockquote>\n"
                i = j
                continue
            }

            val bullet = BULLET.find(line)
            val ordered = if (bullet == null) ORDERED.find(line) else null
            if (bullet != null || ordered != null) {
                i = list(lines, i, out, defs)
                continue
            }

            // Link reference definition (`[id]: url "title"`): collected across the whole document before inline links resolve.
            val afterDef = MarkdownLinks.parseDef(lines, i, defs, defScan)
            if (afterDef > i) {
                i = afterDef
                continue
            }

            // A GFM pipe table: a header row, then a delimiter row with as many cells.
            if ('|' in line && i + 1 < n && TABLE_DELIM.matches(lines[i + 1])) {
                val header = splitRow(line)
                val delim = splitRow(lines[i + 1])
                if (header.size == delim.size) {
                    val aligns = delim.map { c ->
                        val l = c.startsWith(":")
                        val r = c.endsWith(":")
                        when {
                            l && r -> "center"
                            r -> "right"
                            l -> "left"
                            else -> null
                        }
                    }
                    fun appendCell(tag: String, idx: Int, md: String) {
                        out += "<$tag${aligns.getOrNull(idx)?.let { " align=\"$it\"" } ?: ""}>"
                        out += InlineMd(md)
                        out += "</$tag>"
                    }
                    out += "<div><table>\n<thead>\n<tr>"
                    header.forEachIndexed { idx, h -> appendCell("th", idx, h) }
                    out += "</tr>\n</thead>\n"
                    var j = i + 2
                    var body = false
                    while (j < n && !isBlank(lines[j]) && !interruptsParagraph(lines[j])) {
                        if (!body) { out += "<tbody>"; body = true }
                        val cells = splitRow(lines[j])
                        out += "<tr>"
                        for (idx in header.indices) appendCell("td", idx, cells.getOrElse(idx) { "" })
                        out += "</tr>\n"
                        j++
                    }
                    if (body) out += "</tbody>"
                    out += "</table>\n</div>"
                    i = j
                    continue
                }
            }

            // A paragraph: lines until a blank line or a block that may interrupt it.
            val para = ArrayList<String>()
            var j = i
            var setext = 0
            while (j < n && !isBlank(lines[j])) {
                if (para.isNotEmpty()) {
                    val s = SETEXT.find(lines[j])
                    if (s != null) { setext = if (s.groupValues[1][0] == '=') 1 else 2; j++; break }
                    if (interruptsParagraph(lines[j])) break
                    if ('|' in lines[j] && j + 1 < n && TABLE_DELIM.matches(lines[j + 1])) break
                }
                // Leading spaces go; trailing ones stay for the inline pass (two before a newline are a hard break).
                para += lines[j].trimStart()
                j++
            }
            val text = para.joinToString("\n").trimEnd()
            when {
                setext != 0 -> { out += "<h$setext>"; out += InlineMd(text); out += "</h$setext>\n" }
                inItem -> { out += PARAGRAPH; out += InlineMd(text); out += PARAGRAPH_END }
                else -> { out += "<p>"; out += InlineMd(text); out += "</p>\n" }
            }
            i = j
        }
        return apart
    }

    /** One list starting at [start]; returns the line after it. */
    private fun list(lines: List<String>, start: Int, out: MutableList<Any>, defs: MutableMap<String, LinkDef>): Int {
        val first = BULLET.find(lines[start])
        val ordered = first == null
        val firstMatch = first ?: ORDERED.find(lines[start])!!
        val marker = if (ordered) firstMatch.groupValues[3] else firstMatch.groupValues[2]
        val startNo = if (ordered) firstMatch.groupValues[2].toIntOrNull() ?: 1 else 1
        val items = ArrayList<List<String>>()
        var loose = false
        var i = start
        val n = lines.size
        while (i < n) {
            val m = if (ordered) ORDERED.find(lines[i])?.takeIf { it.groupValues[3] == marker }
            else BULLET.find(lines[i])?.takeIf { it.groupValues[2] == marker }
            if (m == null) break
            val indent = m.groupValues[1].length
            val markerLen = if (ordered) m.groupValues[2].length + 1 else 1
            val spaces = m.groupValues[if (ordered) 4 else 3].length.coerceIn(1, 4)
            val contentIndent = indent + markerLen + spaces
            val item = ArrayList<String>()
            item += m.groupValues[if (ordered) 5 else 4]
            i++
            var sawBlank = false
            while (i < n) {
                val l = lines[i]
                if (isBlank(l)) { sawBlank = true; item += ""; i++; continue }
                val lead = l.length - l.trimStart().length
                if (lead >= contentIndent) {
                    item += l.substring(contentIndent)
                    sawBlank = false
                    i++
                    continue
                }
                if (!sawBlank && !interruptsParagraph(l) && BULLET.find(l) == null && ORDERED.find(l) == null) {
                    item += l.trimStart() // lazy continuation
                    i++
                    continue
                }
                break
            }
            // Blank lines at the end of an item belong between items: they make the list loose if more follow.
            while (item.isNotEmpty() && item.last().isEmpty()) item.removeAt(item.size - 1)
            if (sawBlank && i < n) {
                val next = if (ordered) ORDERED.find(lines[i]) else BULLET.find(lines[i])
                if (next != null) loose = true
            }
            items += item
            if (sawBlank && (i >= n || (if (ordered) ORDERED.find(lines[i]) else BULLET.find(lines[i])) == null)) break
        }
        val tag = if (ordered) "ol" else "ul"
        out += "<$tag"
        if (ordered && startNo != 1) { out += " start=\""; out += "$startNo"; out += "\"" }
        out += ">\n"
        val drawn = items.map { item ->
            ArrayList<Any>().also { itemParts ->
                if (blocks(item, itemParts, defs, inItem = true)) loose = true
                // GFM task list item: `[ ] ` / `[x] ` / `[X] ` at the start of an item's opening paragraph.
                if (itemParts.size >= 2 && itemParts[0] == PARAGRAPH && itemParts[1] is InlineMd) {
                    val m = TASK_PREFIX.matchEntire((itemParts[1] as InlineMd).text)
                    if (m != null) {
                        val checked = m.groupValues[1] != " "
                        val attrs = if (checked) listOf("checked=\"\"", "disabled=\"\"", "type=\"checkbox\"") else listOf("disabled=\"\"", "type=\"checkbox\"")
                        itemParts[1] = InlineMd(m.groupValues[2])
                        itemParts.add(1, "<input ${attrs.joinToString(" ")}> ")
                    }
                }
            }
        }
        val (from, to) = if (loose) "<p>" to "</p>\n" else "" to "\n"
        for (item in drawn) {
            out += "<li>"
            for (part in item) {
                out += when (part) {
                    PARAGRAPH -> from
                    PARAGRAPH_END -> to
                    else -> part
                }
            }
            out += "</li>\n"
        }
        out += "</$tag>\n"
        return i
    }

    private fun splitRow(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|") && !s.endsWith("\\|")) s = s.dropLast(1)
        val cells = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length && s[i + 1] == '|') { cur.append('|'); i += 2; continue }
            if (c == '|') { cells += cur.toString().trim(); cur.setLength(0) } else cur.append(c)
            i++
        }
        cells += cur.toString().trim()
        return cells
    }

    private const val PUNCT = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
    private val INLINE_TAG = Regex(
        """<[a-zA-Z][a-zA-Z0-9-]*(?:\s+[a-zA-Z_:][a-zA-Z0-9_.:-]*(?:\s*=\s*(?:[^\s"'=<>`]+|'[^']*'|"[^"]*"))?)*+\s*/?>|</[a-zA-Z][a-zA-Z0-9-]*\s*>|<!--[\s\S]*?-->""",
    )
    private val AUTOLINK = Regex("""<((?:https?|mailto|ftp):[^\s<>]*)>""", RegexOption.IGNORE_CASE)
    private val ENTITY = Regex("""&(?:#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,31});""")
    private val BARE_URL = Regex("""(?:https?://|www\.)[^\s<]*[^\s<?!.,:*_~)]""")

    /** How many links and emphases may be inside one another. */
    private const val MAX_DEPTH = 20

    /** Inline Markdown to HTML: code spans, emphasis, links, images, raw tags and entities; newlines become `<br>`. */
    fun inline(src: String): String {
        val sb = StringBuilder()
        inlineInto(src, 0, src.length, sb, 0, emptyMap(), false, null, intArrayOf(maxOf(100_000, src.length)))
        return sb.toString()
    }

    private fun inlineInto(
        s: String, from: Int, to: Int, sb: StringBuilder, depth: Int,
        defs: Map<String, LinkDef>, inLink: Boolean, linkEmitted: BooleanArray?, refBudget: IntArray,
    ) {
        // Deeper than anyone writes: the rest as it's typed, rather than a stack as deep as a text of marks.
        if (depth > MAX_DEPTH) { sb.append(escapeText(s.substring(from, to))); return }
        var i = from
        val text = s.substring(from, to)
        val emphasis = MarkdownEmphasis(text, ::tagEnd)
        val lastLink = from + text.lastIndexOf("](") // no `[` after it opens an inline link
        val hasAt = '@' in text
        val bracketMatch = if ('[' in text && ']' in text) MarkdownLinks.pairBrackets(s, from, to) else null
        var rawLinkDepth = 0
        // The last character of text, for [MarkdownEmphasis]: none after a link, code, a break or other emphasis.
        var previous = ""
        fun resolveBracket(open: Int): MdLink? {
            val close = bracketMatch?.get(open - from) ?: -1
            if (close < 0) return null
            val inline = if (open < lastLink) link(s, open, to, close) else null
            if (inline != null) return inline
            if (defs.isEmpty()) return null
            return MarkdownLinks.refLink(s, open, to, defs, close)
        }
        fun takeBudget(lnk: MdLink): Boolean {
            if (!lnk.fromRef) return true
            val cost = lnk.url.length + (lnk.title?.length ?: 0)
            if (refBudget[0] < cost) return false
            refBudget[0] -= cost
            return true
        }
        while (i < to) {
            val c = s[i]
            val insideLink = inLink || rawLinkDepth > 0
            var token = false
            when {
                c == '\\' && i + 1 < to && s[i + 1] in PUNCT -> { sb.append(escapeText(s[i + 1].toString())); i += 2; token = true }
                c == '\\' && i + 1 < to && s[i + 1] == '\n' -> { sb.append("<br>"); i += 2; token = true }
                c == '\n' -> {
                    // `breaks: true`: every newline is a hard break; trailing spaces before it go. Without it, only
                    // two or more trailing spaces make one; else the newline stays, a space once laid out.
                    var spaces = 0
                    while (sb.endsWith(" ")) { sb.setLength(sb.length - 1); spaces++ }
                    token = hardBreaksOnly.get() != true || spaces >= 2
                    sb.append(if (token) "<br>" else "\n")
                    i++
                    while (i < to && s[i] == ' ') i++
                }
                c == '`' -> {
                    var run = 0
                    while (i + run < to && s[i + run] == '`') run++
                    val ticks = "`".repeat(run)
                    // The closer is a whole run of exactly as many backticks: a longer run is skipped as a whole.
                    var close = -1
                    var k = i + run
                    while (k < to) {
                        val p = s.indexOf('`', k)
                        if (p < 0 || p >= to) break
                        var len = 0
                        while (p + len < to && s[p + len] == '`') len++
                        if (len == run) { close = p; break }
                        k = p + len
                    }
                    if (close in 0 until to) {
                        var code = s.substring(i + run, close).replace('\n', ' ')
                        if (code.length > 2 && code.startsWith(" ") && code.endsWith(" ") && code.isNotBlank()) code = code.substring(1, code.length - 1)
                        sb.append("<code>").append(escapeText(code)).append("</code>")
                        i = close + run
                        token = true
                    } else {
                        sb.append(ticks); i += run
                    }
                }
                c == '<' -> {
                    val auto = AUTOLINK.matchAt(s, i)
                    val emailEnd = if (auto == null) MarkdownLinks.matchAngleEmail(s, i, to) else -1
                    val tag = if (auto == null && emailEnd < 0) INLINE_TAG.matchAt(s, i) else null
                    when {
                        auto != null && auto.range.last < to -> {
                            val url = auto.groupValues[1]
                            if (insideLink) sb.append(escapeText(url)) else appendLink(sb, url, null, escapeText(url))
                            i = auto.range.last + 1
                            token = true
                        }
                        emailEnd in 0..to -> {
                            val email = s.substring(i + 1, emailEnd - 1)
                            if (insideLink) sb.append(escapeText(email)) else appendLink(sb, "mailto:$email", null, escapeText(email))
                            i = emailEnd
                            token = true
                        }
                        tag != null && tag.range.last < to -> {
                            val tv = tag.value
                            if (tv.startsWith("<a", ignoreCase = true) && tv.length > 2 && (tv[2] == '>' || tv[2].isWhitespace())) rawLinkDepth++
                            else if (tv.startsWith("</a", ignoreCase = true) && tv.length > 3 && (tv[3] == '>' || tv[3].isWhitespace())) rawLinkDepth = (rawLinkDepth - 1).coerceAtLeast(0)
                            sb.append(tv); i = tag.range.last + 1; token = true
                        }
                        else -> { sb.append("&lt;"); i++ }
                    }
                }
                c == '&' -> {
                    val e = ENTITY.matchAt(s, i)
                    if (e != null && e.range.last < to) { sb.append(e.value); i = e.range.last + 1 } else { sb.append("&amp;"); i++ }
                }
                c == '!' && i + 1 < to && s[i + 1] == '[' -> {
                    val img = resolveBracket(i + 1)
                    if (img != null && takeBudget(img)) {
                        val altHtml = buildString { inlineInto(s, img.labelStart, img.labelEnd, this, depth + 1, defs, true, null, refBudget) }
                        sb.append("<img src=\"").append(markdownUrl(img.url)).append("\" alt=\"")
                            .append(escapeAttr(MdHtml.parse(altHtml).altText())).append("\"")
                        img.title?.let { sb.append(" title=\"").append(escapeAttr(it)).append("\"") }
                        sb.append('>')
                        i = img.end
                        token = true
                    } else {
                        sb.append('!'); i++
                    }
                }
                c == '[' -> {
                    val lnk = resolveBracket(i)
                    if (lnk != null && takeBudget(lnk)) {
                        if (inLink && linkEmitted != null) {
                            linkEmitted[0] = true
                            return
                        }
                        val innerLink = BooleanArray(1)
                        val body = StringBuilder()
                        inlineInto(s, lnk.labelStart, lnk.labelEnd, body, depth + 1, defs, true, innerLink, refBudget)
                        if (innerLink[0]) {
                            sb.append('['); i++
                        } else {
                            linkEmitted?.set(0, true)
                            appendLink(sb, lnk.url, lnk.title, body)
                            i = lnk.end
                            token = true
                        }
                    } else {
                        sb.append('['); i++
                    }
                }
                c == '*' || c == '_' || c == '~' -> {
                    val alone = emphasis.unclosed(i - from)
                    if (alone > 0) {
                        sb.append(s, i, i + alone)
                        i += alone
                        previous = c.toString()
                        continue
                    }
                    val e = if (c == '~') emphasis.struck(i - from, previous) else emphasis.at(i - from, previous)
                    if (e != null) {
                        sb.append('<').append(e.tag).append('>')
                        inlineInto(text, e.from, e.to, sb, depth + 1, defs, insideLink, linkEmitted, refBudget)
                        if (linkEmitted?.get(0) == true) return
                        sb.append("</").append(e.tag).append('>')
                        i = from + e.end
                        token = true
                    } else {
                        sb.append(c); i++
                    }
                }
                !insideLink && (c == 'h' || c == 'w') && (i == from || !s[i - 1].isLetterOrDigit()) -> {
                    val m = BARE_URL.matchAt(s, i)
                    if (m != null && m.range.last < to) {
                        val href = if (m.value.startsWith("www.")) "http://${m.value}" else m.value
                        appendLink(sb, href, null, escapeText(m.value))
                        i = m.range.last + 1
                        token = true
                    } else {
                        val em = if (hasAt) MarkdownLinks.matchBareEmail(s, i, to, from) else null
                        if (em != null) {
                            appendLink(sb, em.first, null, escapeText(s.substring(i, em.second)))
                            i = em.second
                            token = true
                        } else {
                            sb.append(c); i++
                        }
                    }
                }
                !insideLink && hasAt && (c.isLetterOrDigit() || c == '.' || c == '_' || c == '+' || c == '-') -> {
                    val em = MarkdownLinks.matchBareEmail(s, i, to, from)
                    if (em != null) {
                        appendLink(sb, em.first, null, escapeText(s.substring(i, em.second)))
                        i = em.second
                        token = true
                    } else {
                        sb.append(c); i++
                    }
                }
                c == '>' -> { sb.append("&gt;"); i++ }
                c == '"' -> { sb.append("&quot;"); i++ }
                else -> { sb.append(c); i++ }
            }
            // `marked` leaves a `_` out of it.
            if (token) previous = "" else if (s[i - 1] != '_') previous = s[i - 1].toString()
        }
    }

    /** Where the tag or `<url>`/`<email>` at [i] ends, or null for none. */
    private fun tagEnd(s: String, i: Int): Int? =
        (INLINE_TAG.matchAt(s, i) ?: AUTOLINK.matchAt(s, i))?.let { it.range.last + 1 }
            ?: MarkdownLinks.matchAngleEmail(s, i, s.length).takeIf { it > i }

    /** What a link's parentheses may hold: an address without spaces, or one in `<…>`, then a title. Anything else is text. */
    private val DESTINATION = Regex(
        """[ \t\n]*(?:<(?:\\.|[^\n<>\\])*+>|(?!<)[^ \t\n\x00-\x1f]*)(?:[ \t\n]+(?:"(?:[^"\\]|\\[\s\S])*+"|'(?:[^'\\]|\\[\s\S])*+'|\((?:[^)\\]|\\[\s\S])*+\)))?[ \t\n]*""",
    )

    private fun link(s: String, open: Int, to: Int, j: Int): MdLink? {
        if (j < 0 || j + 1 >= to || s[j + 1] != '(') return null
        // The destination's own balanced (or escaped) parentheses stay in it: `/local/plan(v2).png`.
        var close = -1
        var parens = 0
        var k = j + 2
        while (k < to && (s[k] == ' ' || s[k] == '\t')) k++
        if (k < to && s[k] == '<') {
            // `<…>` destination: anything up to `>` is the URL (parentheses too), then the `)` that ends the link.
            val gt = s.indexOf('>', k).takeIf { it in 0 until to } ?: return null
            k = gt + 1
            parens = -1 // no balancing after the `<…>`: the next `)` closes
        }
        while (k < to) {
            // A quoted title after the destination (`"Floor (draft"`): its parentheses don't count.
            if ((s[k] == '"' || s[k] == '\'') && k > 0 && (s[k - 1] == ' ' || s[k - 1] == '\t')) {
                // The closing quote, past any escaped one (`\"`).
                var end = k + 1
                while (end < to && s[end] != s[k]) end += if (s[end] == '\\') 2 else 1
                if (end in 0 until to) {
                    k = end + 1
                    continue
                }
            }
            when (s[k]) {
                '\\' -> k++
                '(' -> if (parens >= 0) parens++
                ')' -> if (parens <= 0) { close = k; break } else parens--
            }
            k++
        }
        if (close < 0 || !DESTINATION.matches(s.substring(j + 2, close))) return null
        val dest = s.substring(j + 2, close).trim()
        val raw = if (dest.startsWith("<") && ">" in dest) dest.substring(1, dest.indexOf('>')) else dest.substringBefore(' ')
        // Backslash escapes of punctuation come off (`plan\(v2\).png` is `plan(v2).png`), as marked does.
        val url = MarkdownLinks.unescapePunct(raw)
        return MdLink(open + 1, j, url, null, close + 1)
    }

    private fun appendLink(sb: StringBuilder, href: String, title: String?, body: CharSequence) {
        sb.append("<a").append(' ').append("href=\"").append(markdownUrl(href)).append('"')
        title?.let { sb.append(' ').append("title=\"").append(escapeAttr(it)).append('"') }
        sb.append('>').append(body).append("</a>")
    }

    fun escapeText(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    // Marked cleanUrl uses encodeURI and keeps existing percent escapes. Leave & for the worker's
    // sanitizer: an encoded slash at the start of a destination can be the / of a local path.
    private fun markdownUrl(url: String): String = android.net.Uri.encode(url, ";/?:@&=+$,#%")

    private fun escapeAttr(s: String): String = escapeText(s).replace("\"", "&quot;")
}
