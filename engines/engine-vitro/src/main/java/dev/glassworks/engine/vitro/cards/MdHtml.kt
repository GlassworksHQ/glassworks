/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.util.Log
import java.util.Locale

/**
 * A tolerant HTML parser with Home Assistant's sanitizer rules built in. HA runs every Markdown block through
 * `xss` with its default whitelist plus a few HA tags (`resources/markdown-worker.ts`): tags outside it are
 * escaped (shown as text), and every attribute outside the tag's own list is dropped. So `style`, `class` and
 * `id` never reach the page, which is why a Markdown card is styled through card-mod sheets instead.
 */
object MdHtml {
    /** The `xss` default whitelist plus HA's additions: tag to the attributes it keeps. */
    val WHITELIST: Map<String, Set<String>> = buildMap {
        val none = emptySet<String>()
        listOf(
            "abbr", "address", "article", "aside", "b", "big", "br", "caption", "center", "cite", "code", "dd",
            "div", "dl", "dt", "em", "figcaption", "figure", "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header",
            "hr", "i", "kbd", "li", "mark", "nav", "ol", "p", "pre", "s", "section", "small", "span", "sub",
            "summary", "sup", "strong", "strike", "tt", "u", "ul", "picture",
        ).forEach { put(it, none) }
        put("abbr", setOf("title"))
        put("a", setOf("target", "href", "title"))
        put("area", setOf("shape", "coords", "href", "alt"))
        put("audio", setOf("autoplay", "controls", "crossorigin", "loop", "muted", "preload", "src"))
        put("bdi", setOf("dir"))
        put("bdo", setOf("dir"))
        put("blockquote", setOf("cite"))
        put("col", setOf("align", "valign", "span", "width"))
        put("colgroup", setOf("align", "valign", "span", "width"))
        put("del", setOf("datetime"))
        put("details", setOf("open"))
        put("font", setOf("color", "size", "face"))
        put("img", setOf("src", "alt", "title", "width", "height", "loading"))
        put("ins", setOf("datetime"))
        put("table", setOf("width", "border", "align", "valign", "role"))
        put("tbody", setOf("align", "valign"))
        put("tfoot", setOf("align", "valign"))
        put("thead", setOf("align", "valign"))
        put("td", setOf("width", "rowspan", "colspan", "align", "valign"))
        put("th", setOf("width", "rowspan", "colspan", "align", "valign"))
        put("tr", setOf("rowspan", "align", "valign"))
        put("video", setOf("autoplay", "controls", "crossorigin", "loop", "muted", "playsinline", "poster", "preload", "src", "height", "width"))
        put("input", setOf("type", "disabled", "checked"))
        put("source", setOf("src", "srcset", "sizes", "media", "type"))
        put("ha-icon", setOf("icon"))
        put("ha-svg-icon", setOf("path"))
        put("ha-alert", setOf("alert-type", "title"))
        put("ha-qr-code", setOf("data", "scale", "width", "margin", "error-correction-level", "center-image"))
    }

    val VOID = setOf("br", "hr", "img", "input", "source", "col", "wbr", "area")

    /** Opening one of these closes an open `<p>`, as the HTML parser does. */
    private val CLOSES_P = setOf(
        "address", "article", "aside", "blockquote", "center", "details", "div", "dl", "fieldset", "figcaption",
        "figure", "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "nav", "ol", "p", "pre",
        "section", "table", "ul", "summary",
    )
    private val TABLE_SECTIONS = setOf("thead", "tbody", "tfoot")

    private val TAG = Regex(
        """<(/?)([a-zA-Z][a-zA-Z0-9-]*)((?:\s+[^\s"'>/=]+(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s"'=<>`]+))?)*)\s*(/?)>""",
    )
    private val ATTR = Regex("""([^\s"'>/=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?""")
    private val COMMENT = Regex("""<!--[\s\S]*?(?:-->|$)""")

    /** Markdown (already template-rendered) to a sanitized DOM rooted at `ha-markdown-element`. */
    fun fromMarkdown(markdown: String, breaks: Boolean = true): MdNode =
        runCatching { parse(MarkedLite.toHtml(markdown, breaks)) }
            .getOrElse { e -> if (e is RuntimeException || e is StackOverflowError) asTyped(markdown, e) else throw e }

    /** A text whose Markdown can't be read still shows, as it's typed. */
    private fun asTyped(markdown: String, e: Throwable): MdNode {
        Log.w("VitroMarkdown", "Markdown shown as typed: ${e.javaClass.simpleName}")
        return parse("<p>" + MarkedLite.escapeText(markdown).replace("\n", "<br>") + "</p>")
    }

    /** Parses [html] into a sanitized DOM rooted at `ha-markdown-element`. */
    fun parse(html: String): MdNode {
        val root = MdNode(MdNode.ROOT)
        val stack = ArrayList<MdNode>().apply { add(root) }
        val cur = { stack.last() }
        val text = StringBuilder()
        fun flushText() {
            if (text.isEmpty()) return
            cur().add(MdNode(MdNode.TEXT, text = decodeEntities(text.toString())))
            text.setLength(0)
        }
        fun popTo(index: Int) { while (stack.size > index && stack.size > 1) stack.removeAt(stack.size - 1) }
        /** Index of the nearest open [name] that isn't hidden behind a table boundary. */
        fun inScope(name: String, boundary: Set<String> = setOf("table", "td", "th")): Int {
            for (k in stack.indices.reversed()) {
                val t = stack[k].tag
                if (t == name) return k
                if (t in boundary) return -1
            }
            return -1
        }

        var i = 0
        while (i < html.length) {
            val c = html[i]
            if (c != '<') { text.append(c); i++; continue }
            if (html.startsWith("<!--", i)) {
                val m = COMMENT.matchAt(html, i)!!
                flushText(); i = m.range.last + 1; continue
            }
            val m = TAG.matchAt(html, i)
            if (m == null) { text.append(c); i++; continue }
            val closing = m.groupValues[1] == "/"
            val name = m.groupValues[2].lowercase(Locale.ROOT)
            val allowed = WHITELIST[name]
            if (allowed == null) {
                // xss escapes a tag outside the whitelist: the browser shows it as text.
                text.append(m.value.replace("&", "&amp;"))
                i = m.range.last + 1
                continue
            }
            flushText()
            i = m.range.last + 1
            if (closing) {
                when (name) {
                    "br" -> cur().add(MdNode("br"))
                    "p" -> {
                        val k = inScope("p")
                        if (k >= 0) popTo(k) else cur().add(MdNode("p"))
                    }
                    else -> {
                        val boundary = when (name) {
                            "table" -> emptySet()
                            "td", "th", "tr", in TABLE_SECTIONS -> setOf("table")
                            else -> setOf("table", "td", "th")
                        }
                        val k = inScope(name, boundary)
                        if (k >= 1) popTo(k)
                    }
                }
                continue
            }
            val attrs = LinkedHashMap<String, String>()
            // The browser keeps the first attribute, even if xss reduced it to a bare href or src.
            var rejectedUrl: String? = null
            ATTR.findAll(m.groupValues[3]).forEach { a ->
                val key = a.groupValues[1].lowercase(Locale.ROOT)
                if (key in allowed && key !in attrs && key != rejectedUrl) {
                    val v = a.groupValues[2].ifEmpty { a.groupValues[3].ifEmpty { a.groupValues[4] } }
                    if (key == "src" || key == "href") {
                        val url = safeUrl(v)
                        if (url == null) rejectedUrl = key else attrs[key] = url
                    } else {
                        attrs[key] = decodeEntities(v)
                    }
                }
            }
            // Implied end tags and table structure, as the HTML parser builds them.
            if (name in CLOSES_P) inScope("p").takeIf { it >= 0 }?.let { popTo(it) }
            when (name) {
                "li" -> inScope("li", setOf("ul", "ol", "table")).takeIf { it >= 0 }?.let { popTo(it) }
                "dt", "dd" -> (inScope("dt", setOf("dl")).takeIf { it >= 0 } ?: inScope("dd", setOf("dl")).takeIf { it >= 0 })?.let { popTo(it) }
                "td", "th" -> {
                    val cell = maxOf(inScope("td", setOf("table", "tr")), inScope("th", setOf("table", "tr")))
                    if (cell >= 0) popTo(cell)
                    if (cur().tag != "tr") {
                        if (cur().tag == "table") stack += cur().add(MdNode("tbody"))
                        if (cur().tag in TABLE_SECTIONS) stack += cur().add(MdNode("tr"))
                    }
                }
                "tr" -> {
                    val row = inScope("tr", setOf("table"))
                    if (row >= 0) popTo(row)
                    if (cur().tag == "table") stack += cur().add(MdNode("tbody"))
                }
                in TABLE_SECTIONS -> {
                    val t = inScope("table", emptySet())
                    if (t >= 0) popTo(t + 1)
                }
            }
            val node = cur().add(MdNode(name, attrs))
            // HTML ignores the `/` of `<ha-icon .../>`: only void elements close themselves.
            if (name !in VOID) stack += node
        }
        flushText()
        return root
    }

    private val URL_PREFIXES = listOf("http://", "https://", "mailto:", "tel:", "data:image/", "ftp://", "./", "../", "#", "/")

    private val URL_NUMBER = Regex("""&#([a-zA-Z0-9]*);?""")
    private val URL_COLON = Regex("&colon;?", RegexOption.IGNORE_CASE)
    private val URL_SPACE = Regex("""&newline;?|[\x00-\x1F]""", RegexOption.IGNORE_CASE)

    /** xss safeAttrValue checks the prefix before the browser decodes named entities such as &nbsp;. */
    private fun safeUrl(value: String): String? {
        val numeric = URL_NUMBER.replace(value) { match ->
            val code = match.groupValues[1]
            val hex = code.startsWith("x", ignoreCase = true)
            val radix = if (hex) 16 else 10
            val digits = if (hex) code.drop(1) else code
            val number = digits.takeWhile { it.digitToIntOrNull(radix) != null }.toIntOrNull(radix)
            number?.toChar()?.toString() ?: match.value
        }
        val url = URL_SPACE.replace(URL_COLON.replace(numeric, ":"), " ").trim()
        return if (URL_PREFIXES.any { url.startsWith(it) }) decodeEntities(url) else null
    }

    private val NAMED_ENTITIES = mapOf(
        "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "deg" to "°",
        "middot" to "·", "bull" to "•", "mdash" to "—", "ndash" to "–", "hellip" to "…", "times" to "×",
        "copy" to "©", "reg" to "®", "trade" to "™", "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢",
        "rarr" to "→", "larr" to "←", "uarr" to "↑", "darr" to "↓", "harr" to "↔", "laquo" to "«", "raquo" to "»",
        "ensp" to " ", "emsp" to " ", "thinsp" to " ", "plusmn" to "±", "frac12" to "½",
        "frac14" to "¼", "frac34" to "¾", "sup2" to "²", "sup3" to "³", "micro" to "µ", "para" to "¶",
        "sect" to "§", "divide" to "÷", "minus" to "−", "le" to "≤", "ge" to "≥", "ne" to "≠", "infin" to "∞",
        "hearts" to "♥", "check" to "✓", "starf" to "★", "star" to "☆",
    )
    private val ENTITY = Regex("""&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,31});""")

    fun decodeEntities(s: String): String {
        if ('&' !in s) return s
        return ENTITY.replace(s) { m ->
            val body = m.groupValues[1]
            if (body.startsWith("#")) {
                val code = if (body.length > 1 && (body[1] == 'x' || body[1] == 'X')) body.substring(2).toIntOrNull(16)
                else body.substring(1).toIntOrNull()
                code?.takeIf { Character.isValidCodePoint(it) && it != 0 }?.let { String(Character.toChars(it)) } ?: m.value
            } else {
                NAMED_ENTITIES[body] ?: NAMED_ENTITIES[body.lowercase(Locale.ROOT)] ?: m.value
            }
        }
    }
}
