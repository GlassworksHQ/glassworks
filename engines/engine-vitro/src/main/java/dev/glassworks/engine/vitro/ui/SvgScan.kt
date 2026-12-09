/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

/**
 * The parts of an SVG's markup [SvgPicture]'s scan reads, each found in one pass with `indexOf` from where the last
 * stopped: no regex that runs to the end of the text from every start when nothing closes it (#1811 review: a root tag,
 * a `<style>` or a comment left open made the scan quadratic, 400 KB of `<svg ` took 41 s).
 */
internal object SvgScan {
    /**
     * Where the markup at [lt] (a `<`) that isn't an element ends: past a comment, a CDATA section, a processing
     * instruction or a DOCTYPE (its internal subset too). 0 for an element; -1 for one left open.
     */
    private fun pastMarkup(svg: String, lt: Int): Int = when {
        svg.startsWith("<!--", lt) -> svg.indexOf("-->", lt + 4).let { if (it < 0) -1 else it + 3 }
        svg.startsWith("<![CDATA[", lt) -> svg.indexOf("]]>", lt + 9).let { if (it < 0) -1 else it + 3 }
        svg.startsWith("<?", lt) -> svg.indexOf("?>", lt + 2).let { if (it < 0) -1 else it + 2 }
        svg.startsWith("<!", lt) -> {
            // A DOCTYPE with an internal subset (`[ … ]`) ends at the `>` after its `]`. The `[` is looked for between the
            // `<!` and its first `>` only: searched to the end, `<!a>` over and over was quadratic (#1811 review).
            val gt = svg.indexOf('>', lt)
            if (gt < 0) {
                -1
            } else {
                var bracket = -1
                for (j in lt until gt) if (svg[j] == '[') { bracket = j; break }
                if (bracket < 0) gt + 1
                else svg.indexOf(']', bracket).let { if (it < 0) -1 else svg.indexOf('>', it).let { e -> if (e < 0) -1 else e + 1 } }
            }
        }
        else -> 0
    }

    /** The `>` that ends the tag at [lt], outside its quoted attribute values (`data-x="a>b"`); -1 when it never ends. */
    private fun tagEnd(svg: String, lt: Int): Int {
        var quote = 0.toChar()
        var j = lt + 1
        while (j < svg.length) {
            val c = svg[j]
            if (quote != 0.toChar()) {
                if (c == quote) quote = 0.toChar()
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == '>') {
                return j
            }
            j++
        }
        return -1
    }

    /**
     * The root element's start tag in [svg] when the root is an `<svg>` (`<svg:svg>` too): the first element, past
     * comments, CDATA, processing instructions and the DOCTYPE (an `<svg …>` in a comment isn't the root, CodeRabbit on
     * #1811), from its `<` to its `>` (or to the end, when it's never closed). Null when the first element isn't one.
     */
    fun rootTag(svg: String): IntRange? {
        var i = 0
        while (true) {
            val lt = svg.indexOf('<', i)
            if (lt < 0) return null
            val past = pastMarkup(svg, lt)
            if (past < 0) return null
            if (past > 0) {
                i = past
                continue
            }
            var j = lt + 1
            while (j < svg.length && !svg[j].isWhitespace() && svg[j] != '>' && svg[j] != '/') j++
            if (!svg.substring(lt + 1, j).substringAfter(':').equals("svg", ignoreCase = true)) return null
            val gt = tagEnd(svg, lt)
            return lt..(if (gt < 0) svg.length - 1 else gt)
        }
    }

    /** [css] without its comments (one never closed: to the end), each a space. */
    fun withoutComments(css: String): String {
        val out = StringBuilder(css.length)
        var i = 0
        while (true) {
            val start = css.indexOf("/*", i)
            if (start < 0) {
                out.append(css, i, css.length)
                break
            }
            out.append(css, i, start).append(' ')
            val end = css.indexOf("*/", start + 2)
            if (end < 0) break
            i = end + 2
        }
        return out.toString()
    }
}
