/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.StringReader

/**
 * Whether an SVG is one AndroidSVG draws as HA's `img` does, and in bounded time (#1804, #1811's whole-scan review).
 * It's read with Android's own XML pull parser, the one AndroidSVG 1.4 parses with (namespaces on, no DOCTYPE
 * processing), so ids, hrefs, character references, trimming and duplicate ids resolve as AndroidSVG sees them, never
 * as a pattern over the text guesses them. What it allows is a list, not what it forbids:
 *
 * - **Elements** AndroidSVG draws in bounded time ([DRAWN]): shapes, paths, text, groups, `<use>`/`<symbol>`, gradients,
 *   and `<clipPath>`/`<mask>` used a few times. Any other element in the SVG namespace (`<pattern>`, `<marker>`,
 *   `<image>`, `<filter>`, `<foreignObject>`, animation, `<script>` …) sends the picture to HA's frontend. Elements in
 *   other namespaces (an editor's metadata: Inkscape's, RDF's) are AndroidSVG's to skip, and the check's.
 * - **`<use>`:** the elements they draw, counted from the parsed tree (each id'd element weighs the elements in it; the
 *   first element with an id is the one `getElementById` finds), at most the cap; a loop is past it.
 * - **CSS:** at most [MAX_CSS_CHARS] of `<style>`, its rules times the elements at most [MAX_CSS_WORK], and none of what
 *   AndroidSVG draws differently (a rule qualifying an element type, geometry, filters, animation, spacing).
 * - **What it fetches:** nothing (a `href` or `url()` that isn't `#…` or `data:`, or `@import`, sends it to HA's frontend).
 * - **An entity declaration:** AndroidSVG parses such a file with the platform's SAX parser, whose Expat on Android 6
 *   and 10 has no expansion limit, so it goes to HA's frontend before any parsing.
 *
 * Whatever this lets through that still takes too long, [SvgPicture]'s watchdog stops waiting for: a draw past its time
 * sends the picture to HA's frontend too.
 */
internal object SvgCheck {
    private const val SVG_NS = "http://www.w3.org/2000/svg"
    private const val XLINK_NS = "http://www.w3.org/1999/xlink"
    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"

    /** How deep elements may nest. */
    const val MAX_DEPTH = 64

    /**
     * The most CSS (every `<style>`'s text) an SVG may hold: a draw.io export's font in a `data:` URL is 150 KB of one
     * rule, read once; what the cascade costs is [MAX_CSS_WORK]'s.
     */
    const val MAX_CSS_CHARS = 256 * 1024

    /** The most rule-and-element pairs AndroidSVG's cascade may match. */
    const val MAX_CSS_WORK = 2_000_000L

    /** How often clip paths and masks may be used, and the elements drawn by those uses in all. */
    const val MAX_CLIP_USES = 64
    const val MAX_CLIP_WORK = 20_000L

    /** The elements AndroidSVG draws, in bounded time, as a browser does. */
    private val DRAWN = setOf(
        "svg", "g", "defs", "symbol", "use", "a", "title", "desc", "metadata", "style",
        "path", "rect", "circle", "ellipse", "line", "polyline", "polygon", "text", "tspan", "textPath",
        "linearGradient", "radialGradient", "stop", "clipPath", "mask",
    )

    private val GEOMETRY = setOf("x", "y", "width", "height", "r", "rx", "ry", "cx", "cy", "d")
    private val TYPE_QUALIFIED = Regex("""(?:^|[\s,>+~])[a-zA-Z][\w-]*[.#:\[]""")

    /** Why the SVG goes to HA's frontend (null: draw it), and whether its root gives itself a width and a height. */
    class Result(val reason: String?, val width: Boolean = false, val height: Boolean = false)

    private class Rejected(val reason: String) : Exception(reason, null, false, false)

    private class Frame(val svg: Boolean, val id: String?, val elementsBefore: Long, val usesBefore: Int, val clip: Boolean, val style: Boolean)

    private fun element(name: String): String = when {
        name == "filter" || name.startsWith("fe") -> "a filter"
        name == "foreignObject" -> "a foreignObject"
        name.startsWith("animate") || name == "set" -> "animation"
        name == "script" -> "a script"
        else -> "a <$name>"
    }

    /** [svg] checked, its `<use>`s drawing at most [maxUseReach] elements. */
    fun check(svg: String, maxUseReach: Long): Result = try {
        read(svg, maxUseReach)
    } catch (e: Rejected) {
        Result(e.reason)
    } catch (e: XmlPullParserException) {
        Result("markup AndroidSVG can't read")
    } catch (e: java.io.IOException) {
        Result("markup AndroidSVG can't read")
    }

    private fun read(svg: String, maxUseReach: Long): Result {
        if ("<!ENTITY" in svg) throw Rejected("an entity declaration")
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        // A UTF-8 byte order mark, decoded, leads the text: AndroidSVG reads past it, and so does the check.
        p.setInput(StringReader(if (svg.startsWith('\uFEFF')) svg.substring(1) else svg))
        val open = ArrayList<Frame>()
        val uses = ArrayList<String>()
        // An id'd element (the first with its id): what it weighs (itself and the elements in it), and its <use>s.
        val weight = HashMap<String, Long>()
        val usesIn = HashMap<String, IntRange>()
        val claimed = HashSet<String>()
        val css = StringBuilder()
        var elements = 0L
        var clipUses = 0L
        var clipElements = 0L
        var clipDepth = 0
        var rooted = false
        var width = false
        var height = false
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val ns = p.namespace.orEmpty()
                    val name = p.name
                    val isRoot = !rooted
                    if (ns != SVG_NS && ns != "") {
                        if (isRoot) throw Rejected("markup Vitro doesn't read as an SVG")
                        open += Frame(svg = false, id = null, elementsBefore = elements, usesBefore = uses.size, clip = false, style = false)
                        continue
                    }
                    if (isRoot && name != "svg") throw Rejected("markup Vitro doesn't read as an SVG")
                    rooted = true
                    if (name !in DRAWN) throw Rejected(element(name))
                    if (open.size >= MAX_DEPTH) throw Rejected("elements nested more than $MAX_DEPTH deep")
                    elements++
                    if (clipDepth > 0) clipElements++
                    var id: String? = null
                    var href: String? = null
                    for (i in 0 until p.attributeCount) {
                        val ans = p.getAttributeNamespace(i).orEmpty()
                        val an = p.getAttributeName(i)
                        val v = p.getAttributeValue(i)
                        when {
                            an == "id" && ans == "" -> id = v.trim()
                            an == "id" && ans == XML_NS -> if (id == null) id = v.trim()
                            an == "href" && (ans == "" || ans == XLINK_NS) -> href = v.trim()
                            ans != "" && ans != SVG_NS -> Unit
                            isRoot && an == "width" -> width = true
                            isRoot && an == "height" -> height = true
                            an.startsWith("on") -> throw Rejected("a script")
                            an == "letter-spacing" || an == "word-spacing" -> throw Rejected("letter or word spacing")
                            an == "filter" -> if (v.trim() != "none") throw Rejected("a filter")
                            an == "style" -> {
                                declarations(v, inline = true, isRoot = isRoot)?.let { throw Rejected(it) }
                                if (clipped(v)) clipUses++
                            }
                            (an == "clip-path" || an == "mask") && "url(" in v -> clipUses++
                        }
                        if (external(v)) throw Rejected("an external reference")
                    }
                    if ((name == "use" || name == "textPath") && !href.isNullOrEmpty() && !href.startsWith("#")) {
                        throw Rejected("an external reference")
                    }
                    val clip = name == "clipPath" || name == "mask"
                    val mine = id?.takeIf { it.isNotEmpty() && claimed.add(it) }
                    open += Frame(svg = true, id = mine, elementsBefore = elements - 1, usesBefore = uses.size, clip = clip, style = name == "style")
                    if (clip) clipDepth++
                    if (name == "use") href?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }?.let { uses += it }
                }
                XmlPullParser.END_TAG -> {
                    val f = open.removeAt(open.size - 1)
                    if (f.svg) {
                        f.id?.let { weight[it] = elements - f.elementsBefore; usesIn[it] = f.usesBefore until uses.size }
                        if (f.clip) clipDepth--
                    }
                }
                XmlPullParser.TEXT -> if (open.isNotEmpty() && open.last().style) {
                    css.append(p.text).append('\n')
                    if (css.length > MAX_CSS_CHARS) throw Rejected("more than ${MAX_CSS_CHARS / 1024} KB of CSS")
                }
            }
        }
        if (!rooted) throw Rejected("markup Vitro doesn't read as an SVG")
        if (clipUses > MAX_CLIP_USES || clipUses * maxOf(clipElements, 1L) > MAX_CLIP_WORK) throw Rejected("clip paths or masks used too often")
        if (css.isNotEmpty()) {
            val sheet = SvgScan.withoutComments(css.toString())
            declarations(sheet, inline = false, isRoot = false)?.let { throw Rejected(it) }
            var rules = 0L
            for (selector in selectors(sheet)) {
                if (TYPE_QUALIFIED.containsMatchIn(selector)) throw Rejected("a style rule on an element type with a class or state (`g.bars rect`)")
                rules += selector.count { it == ',' } + 1
            }
            if (rules * elements > MAX_CSS_WORK) throw Rejected("more CSS rules times elements than Vitro draws")
        }
        if (reach(uses, weight, usesIn, maxUseReach) >= maxUseReach) throw Rejected("more than $maxUseReach elements drawn by <use>")
        return Result(null, width, height)
    }

    /** Whether a `url(…)` in [value] (unquoted, or in single or double quotes) names anything but `#…` or `data:`. */
    private fun external(value: String): Boolean {
        var i = value.indexOf("url(")
        while (i >= 0) {
            var j = i + 4
            while (j < value.length && (value[j].isWhitespace() || value[j] == '"' || value[j] == '\'')) j++
            if (!value.startsWith("#", j) && !value.startsWith("data:", j, ignoreCase = true)) return true
            i = value.indexOf("url(", j)
        }
        return false
    }

    /** Whether an inline [style] sets a clip path or a mask. */
    private fun clipped(style: String): Boolean = declarationNames(style).any { (n, v) -> (n == "clip-path" || n == "mask") && "url(" in v }

    /** [css]'s declarations, name (lowercase) and value, split at `;`, `{` and `}` in one pass. */
    private fun declarationNames(css: String): Sequence<Pair<String, String>> = sequence {
        var start = 0
        for (i in 0..css.length) {
            if (i < css.length && css[i] != ';' && css[i] != '{' && css[i] != '}') continue
            val part = css.substring(start, i)
            start = i + 1
            val colon = part.indexOf(':')
            if (colon >= 0) yield(part.substring(0, colon).trim().lowercase() to part.substring(colon + 1).trim())
        }
    }

    /**
     * Why [css]'s declarations are drawn differently by AndroidSVG, or null: geometry (SVG 2's `height:` …; a root's own
     * inline size aside, which the img ignores), a filter, animation, spacing, an import, a clip path or mask a sheet sets
     * (on every element its rule matches).
     */
    private fun declarations(css: String, inline: Boolean, isRoot: Boolean): String? {
        if ("@import" in css) return "an external reference"
        if ("@keyframes" in css) return "animation"
        for ((name, value) in declarationNames(css)) {
            when {
                name in GEOMETRY -> if (!(inline && isRoot)) return "geometry set in CSS"
                name == "filter" -> if (value != "none") return "a filter"
                name.startsWith("animation") -> return "animation"
                name == "letter-spacing" || name == "word-spacing" -> return "letter or word spacing"
                !inline && (name == "clip-path" || name == "mask") && "url(" in value -> return "clip paths or masks set in CSS"
            }
            if (external(value)) return "an external reference"
        }
        return null
    }

    /** The selectors of [sheet]: the text before each `{` back to the last `{`, `}` or `;`, in one pass. */
    private fun selectors(sheet: String): Sequence<String> = sequence {
        var start = 0
        for (i in sheet.indices) {
            when (sheet[i]) {
                '{' -> {
                    yield(sheet.substring(start, i).trim())
                    start = i + 1
                }
                '}', ';' -> start = i + 1
            }
        }
    }

    /**
     * The elements the `<use>`s draw, [cap] at most: each draws its target (every element in it) and again what the
     * `<use>`s in it draw. A loop, or chains deeper than [MAX_DEPTH], is [cap]. Counted generously: a `<use>` inside a
     * referenced element counts there and on its own. Stops as soon as it reaches [cap].
     */
    private fun reach(uses: List<String>, weight: Map<String, Long>, usesIn: Map<String, IntRange>, cap: Long): Long {
        val memo = HashMap<String, Long>()
        val visiting = HashSet<String>()
        fun of(id: String, depth: Int): Long {
            memo[id]?.let { return it }
            if (depth > MAX_DEPTH || !visiting.add(id)) return cap
            var n = weight[id] ?: 1L
            for (k in usesIn[id] ?: IntRange.EMPTY) {
                if (n >= cap) break
                n += of(uses[k], depth + 1)
            }
            visiting.remove(id)
            return minOf(n, cap).also { memo[id] = it }
        }
        var total = 0L
        for (t in uses) {
            total += of(t, 0)
            if (total >= cap) return cap
        }
        return total
    }
}
