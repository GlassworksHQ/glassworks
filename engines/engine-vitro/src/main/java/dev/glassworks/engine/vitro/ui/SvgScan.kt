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
    private val ROOT_START = Regex("""<(?:[\w.-]+:)?svg\b""", RegexOption.IGNORE_CASE)
    private val ID = Regex("""(?:^|\s)id\s*=\s*["']([^"']*)["']""")
    private val HREF = Regex("""(?:^|\s)(?:xlink:)?href\s*=\s*["']\s*#([^"']*)["']""")

    /** How deep elements may nest, and `<use>`s chain, before the reach is taken as past any cap. */
    private const val MAX_DEPTH = 256

    /** The root element's start tag in [svg]: from its `<svg` to its `>` (or to the end, when it's never closed). */
    fun rootTag(svg: String): IntRange? {
        val start = ROOT_START.find(svg)?.range?.first ?: return null
        val end = svg.indexOf('>', start)
        return start..(if (end < 0) svg.length - 1 else end)
    }

    /** The text of every `<style>` element, one after another (a `<style>` never closed: to the end). */
    fun sheets(svg: String): String {
        val out = StringBuilder()
        var i = 0
        while (true) {
            val open = svg.indexOf("<style", i, ignoreCase = true)
            if (open < 0) break
            i = open + 6
            val next = svg.getOrNull(i)
            if (next != null && (next.isLetterOrDigit() || next == '-' || next == '_' || next == ':')) continue
            val gt = svg.indexOf('>', i)
            if (gt < 0) break
            val close = svg.indexOf("</style", gt + 1, ignoreCase = true)
            if (close < 0) {
                out.append(svg, gt + 1, svg.length)
                break
            }
            out.append(svg, gt + 1, close).append('\n')
            i = close + 7
        }
        return out.toString()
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

    /** Each element's `style` attribute: where it starts, and its value. One left open ends the scan. */
    fun styleAttributes(svg: String): Sequence<Pair<Int, String>> = sequence {
        var i = 0
        while (true) {
            val at = svg.indexOf("style", i)
            if (at < 0) break
            i = at + 5
            if (at == 0 || !svg[at - 1].isWhitespace()) continue
            var j = at + 5
            while (j < svg.length && svg[j].isWhitespace()) j++
            if (j >= svg.length || svg[j] != '=') continue
            j++
            while (j < svg.length && svg[j].isWhitespace()) j++
            if (j >= svg.length) break
            val quote = svg[j]
            if (quote != '"' && quote != '\'') continue
            val end = svg.indexOf(quote, j + 1)
            if (end < 0) break
            yield(at to svg.substring(j + 1, end))
            i = end + 1
        }
    }

    /**
     * How many elements [svg]'s `<use>`s draw, [cap] at most: each draws its target, and the `<use>`s inside it draw
     * theirs again, so ten `<use>`s of a group of ten `<use>`s, nine deep, draw ten billion. A loop, or nesting past
     * [MAX_DEPTH], counts as [cap]. Counted generously (a `<use>` inside a referenced group counts there and on its own).
     */
    fun useReach(svg: String, cap: Long): Long {
        if (!svg.contains("<use", ignoreCase = true) && !svg.contains(":use", ignoreCase = true)) return 0
        val inside = HashMap<String, MutableList<String>>()
        val targets = ArrayList<String>()
        val open = ArrayList<Pair<String, String?>>()
        var i = 0
        while (true) {
            val lt = svg.indexOf('<', i)
            if (lt < 0) break
            val skipTo = when {
                svg.startsWith("<!--", lt) -> svg.indexOf("-->", lt + 4).let { if (it < 0) -1 else it + 3 }
                svg.startsWith("<![CDATA[", lt) -> svg.indexOf("]]>", lt + 9).let { if (it < 0) -1 else it + 3 }
                svg.startsWith("<?", lt) || svg.startsWith("<!", lt) -> svg.indexOf('>', lt).let { if (it < 0) -1 else it + 1 }
                else -> 0
            }
            if (skipTo < 0) break
            if (skipTo > 0) {
                i = skipTo
                continue
            }
            val gt = svg.indexOf('>', lt)
            if (gt < 0) break
            val tag = svg.substring(lt + 1, gt)
            i = gt + 1
            if (tag.startsWith("/")) {
                val name = tag.substring(1).trim().substringAfter(':')
                val at = open.indexOfLast { it.first == name }
                if (at >= 0) while (open.size > at) open.removeAt(open.size - 1)
                continue
            }
            val name = tag.takeWhile { !it.isWhitespace() && it != '/' }.substringAfter(':')
            val id = ID.find(tag)?.groupValues?.get(1)
            if (name.equals("use", ignoreCase = true)) {
                HREF.find(tag)?.groupValues?.get(1)?.let { target ->
                    targets += target
                    for ((_, owner) in open) if (owner != null) inside.getOrPut(owner) { ArrayList() } += target
                    if (id != null) inside.getOrPut(id) { ArrayList() } += target
                }
            }
            if (!tag.endsWith("/")) {
                open += name to id
                if (open.size > MAX_DEPTH) return cap
            }
        }
        val memo = HashMap<String, Long>()
        val visiting = HashSet<String>()
        fun reach(id: String, depth: Int): Long {
            memo[id]?.let { return it }
            if (depth > MAX_DEPTH || !visiting.add(id)) return cap
            var n = 1L
            for (t in inside[id].orEmpty()) {
                n += reach(t, depth + 1)
                if (n >= cap) break
            }
            visiting.remove(id)
            return minOf(n, cap).also { memo[id] = it }
        }
        var total = 0L
        for (t in targets) {
            total += reach(t, 0)
            if (total >= cap) return cap
        }
        return total
    }
}
