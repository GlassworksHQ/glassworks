/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.ByteArrayInputStream

/**
 * Whether an SVG is one AndroidSVG draws as HA's `img` does, and in bounded time (#1804, #1811's reviews). It reads the
 * same bytes AndroidSVG 1.4 is given, with the same parser (Android's kxml, namespaces on, token by token), and is
 * **strict, not faithful**: wherever the check and AndroidSVG could read a file differently, the file goes to HA's
 * frontend rather than the check modelling AndroidSVG more closely. Losing a few unusual SVGs to the frontend is the
 * price. What it allows is a list, not what it forbids:
 *
 * - **Text:** UTF-8 (or plain ASCII declared ISO-8859-1 or US-ASCII, which decodes the same), as the parser reads it;
 *   no entity declaration, no DOCTYPE internal subset, no character or entity reference in text (AndroidSVG drops it).
 * - **Elements** AndroidSVG draws in bounded time ([DRAWN]; not `<a>`, which AndroidSVG 1.4 never closes): shapes, paths, text, groups, `<use>`/`<symbol>`, gradients
 *   (inheriting at most [MAX_GRADIENT_CHAIN] deep, never in a loop), and `<clipPath>`/`<mask>` used a few times. Any
 *   other element in the SVG namespace goes to HA's frontend. Elements in other namespaces (an editor's metadata) are
 *   AndroidSVG's to skip.
 * - **Attributes:** ids used once. In another namespace, only an editor's own: Inkscape's and Sodipodi's anywhere, and
 *   RDF's, Dublin Core's and Creative Commons' inside `<metadata>`, and of those none whose name AndroidSVG reads on that
 *   element (it reads attributes by local name, so `inkscape:style` would style). Any other namespace's attribute goes
 *   to HA's frontend whatever its name. `xlink:href`, `xml:space` and `xml:lang` alone of xlink's and xml's.
 * - **`<use>`:** the elements they draw, counted from the parsed tree (a path's data counts one per
 *   [PATH_CHARS_PER_ELEMENT] characters), at most the cap; a loop is past it.
 * - **CSS:** at most [MAX_CSS_CHARS] in `<style>`s with no element in them, its rules times the elements at most
 *   [MAX_CSS_WORK]; selectors a type, a class (or classes), an id, or one of those inside another; no at-rule but
 *   `@font-face`; and none of what AndroidSVG draws differently (geometry, filters, animation, spacing).
 * - **What it fetches:** nothing (a `href` or `url()` that isn't `#…` or `data:`, or `@import`).
 *
 * Whatever this lets through that still takes too long, [SvgPicture]'s watchdog stops waiting for.
 */
internal object SvgCheck {
    private const val SVG_NS = "http://www.w3.org/2000/svg"
    private const val XLINK_NS = "http://www.w3.org/1999/xlink"
    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"

    /** The editors' namespaces whose attributes may stay: Inkscape's and Sodipodi's anywhere. */
    private val EDITOR_NS = setOf("http://www.inkscape.org/namespaces/inkscape", "http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd")

    /** RDF's, Dublin Core's and Creative Commons', inside `<metadata>`. */
    private val METADATA_NS = setOf("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "http://purl.org/dc/elements/1.1/", "http://creativecommons.org/ns#")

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

    /** How deep gradients may inherit from one another (`href`). */
    const val MAX_GRADIENT_CHAIN = 8

    /** A path's (or polyline's) data counts as one more element per this many characters. */
    const val PATH_CHARS_PER_ELEMENT = 100

    /** The elements AndroidSVG draws, in bounded time, as a browser does. */
    private val DRAWN = setOf(
        "svg", "g", "defs", "symbol", "use", "title", "desc", "metadata", "style",
        "path", "rect", "circle", "ellipse", "line", "polyline", "polygon", "text", "tspan",
        "linearGradient", "radialGradient", "stop", "clipPath", "mask",
    )

    /** The names AndroidSVG reads on any element: presentation, styling, ids, links, transforms, conditions. */
    private val READ_EVERYWHERE = setOf(
        "id", "class", "style", "href", "transform", "space", "lang",
        "requiredFeatures", "requiredExtensions", "requiredFormats", "requiredFonts", "systemLanguage",
        "clip", "clip-path", "clip-rule", "mask", "color", "direction", "display", "overflow", "visibility", "opacity",
        "fill", "fill-rule", "fill-opacity", "stroke", "stroke-dasharray", "stroke-dashoffset", "stroke-linecap",
        "stroke-linejoin", "stroke-miterlimit", "stroke-opacity", "stroke-width", "vector-effect", "paint-order",
        "font", "font-family", "font-size", "font-weight", "font-style", "font-variant", "font-stretch",
        "text-anchor", "text-decoration", "letter-spacing", "word-spacing", "marker", "marker-start", "marker-mid",
        "marker-end", "stop-color", "stop-opacity", "solid-color", "solid-opacity", "viewport-fill",
        "viewport-fill-opacity", "filter", "isolation", "mix-blend-mode", "image-rendering", "shape-rendering",
        "text-rendering", "color-interpolation", "color-interpolation-filters", "dominant-baseline", "baseline-shift",
        "alignment-baseline", "writing-mode", "unicode-bidi", "flood-color", "flood-opacity", "lighting-color",
    )

    /** The geometry names AndroidSVG reads, by element: an editor's own `sodipodi:cx` on a path is no circle's centre. */
    private val GEOMETRY_READ: Map<String, Set<String>> = mapOf(
        "svg" to setOf("x", "y", "width", "height", "viewBox", "preserveAspectRatio"),
        "use" to setOf("x", "y", "width", "height"),
        "rect" to setOf("x", "y", "width", "height", "rx", "ry"),
        "circle" to setOf("cx", "cy", "r"),
        "ellipse" to setOf("cx", "cy", "rx", "ry"),
        "line" to setOf("x1", "y1", "x2", "y2"),
        "polyline" to setOf("points"),
        "polygon" to setOf("points"),
        "path" to setOf("d", "pathLength"),
        "text" to setOf("x", "y", "dx", "dy", "rotate"),
        "tspan" to setOf("x", "y", "dx", "dy", "rotate"),
        "linearGradient" to setOf("x1", "y1", "x2", "y2", "gradientUnits", "gradientTransform", "spreadMethod"),
        "radialGradient" to setOf("cx", "cy", "r", "fx", "fy", "fr", "gradientUnits", "gradientTransform", "spreadMethod"),
        "stop" to setOf("offset"),
        "clipPath" to setOf("clipPathUnits"),
        "mask" to setOf("x", "y", "width", "height", "maskUnits", "maskContentUnits"),
        "symbol" to setOf("viewBox", "preserveAspectRatio"),
        "style" to setOf("type", "media"),
    )
    private val GEOMETRY_NAMES = GEOMETRY_READ.values.flatten().toSet()

    private val GEOMETRY = setOf("x", "y", "width", "height", "r", "rx", "ry", "cx", "cy", "d")
    private val TYPE_QUALIFIED = Regex("""(?:^|[\s,>+~])[a-zA-Z][\w-]*[.#:\[]""")
    private val SIMPLE_SELECTOR = Regex("""[a-zA-Z][\w-]*|#[\w-]+|(?:\.[\w-]+)+""")
    private val WHITESPACE = Regex("""\s+""")

    /** Encodings that read plain ASCII as UTF-8 does. */
    private val ASCII_ALIKE = setOf("us-ascii", "ascii", "iso-8859-1", "iso8859-1", "iso_8859-1", "latin1", "l1")

    /** Why the SVG goes to HA's frontend (null: draw it), and whether its root gives itself a width and a height. */
    class Result(val reason: String?, val width: Boolean = false, val height: Boolean = false)

    /** A rejection, thrown out of the parse. No stack trace: Android 6 lacks the constructor that skips it (API 24). */
    private class Rejected(val reason: String) : Exception(reason) {
        override fun fillInStackTrace(): Throwable = this
    }

    private class Frame(
        val svg: Boolean, val id: String?, val costBefore: Long, val usesBefore: Int, val clip: Boolean, val style: Boolean,
        val metadata: Boolean = false,
    )

    private fun element(name: String): String = when {
        name == "filter" || name.startsWith("fe") -> "a filter"
        name == "foreignObject" -> "a foreignObject"
        name.startsWith("animate") || name == "set" -> "animation"
        name == "script" -> "a script"
        else -> "a <$name>"
    }

    /** Whether an attribute in namespace [ns] named [local] may stay on [element] ([inMetadata]: inside `<metadata>`). */
    private fun editorsOwn(ns: String, element: String, local: String, inMetadata: Boolean): Boolean =
        (ns in EDITOR_NS || (inMetadata && ns in METADATA_NS)) && !readByAndroidSvg(element, local)

    /** Whether a [local] attribute name in another namespace is one AndroidSVG reads on [element]. */
    private fun readByAndroidSvg(element: String, local: String): Boolean =
        if (local in GEOMETRY_NAMES) GEOMETRY_READ[element]?.contains(local) == true else local in READ_EVERYWHERE

    /** [bytes] (its first [length]) checked, its `<use>`s drawing at most [maxUseReach] elements. */
    fun check(bytes: ByteArray, length: Int, maxUseReach: Long): Result = try {
        read(bytes, length, maxUseReach)
    } catch (e: Rejected) {
        Result(e.reason)
    } catch (e: XmlPullParserException) {
        Result("markup AndroidSVG can't read")
    } catch (e: java.io.IOException) {
        Result("markup AndroidSVG can't read")
    }

    private fun read(bytes: ByteArray, length: Int, maxUseReach: Long): Result {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        // The bytes, as AndroidSVG gets them: the parser picks the encoding (a byte order mark, the XML declaration).
        p.setInput(ByteArrayInputStream(bytes, 0, length), null)
        val encoding = p.inputEncoding ?: "UTF-8"
        if (!encoding.equals("UTF-8", ignoreCase = true)) {
            val ascii = (0 until length).none { bytes[it] < 0 }
            if (!(ascii && encoding.lowercase() in ASCII_ALIKE)) throw Rejected("a text encoding other than UTF-8 ($encoding)")
        }
        // UTF-8 or ASCII: a declaration's bytes are its text.
        if ("<!ENTITY" in String(bytes, 0, length, Charsets.ISO_8859_1)) throw Rejected("an entity declaration")
        val open = ArrayList<Frame>()
        val uses = ArrayList<String>()
        // An id'd element: what it weighs (itself and the elements in it, with their path data), and its <use>s.
        val weight = HashMap<String, Long>()
        val usesIn = HashMap<String, IntRange>()
        val ids = HashSet<String>()
        // Each gradient's href (by its id, when it has one), and every gradient's, to follow from.
        val inherits = HashMap<String, String>()
        val gradientHrefs = ArrayList<String>()
        val css = StringBuilder()
        var elements = 0L
        var cost = 0L
        var clipUses = 0L
        var clipElements = 0L
        var clipDepth = 0
        var metadataDepth = 0
        var rooted = false
        var width = false
        var height = false
        while (true) {
            when (p.nextToken()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.ENTITY_REF -> throw Rejected("a character or entity reference in text")
                XmlPullParser.DOCDECL -> if ('[' in p.text.orEmpty()) throw Rejected("a DOCTYPE with declarations")
                XmlPullParser.START_TAG -> {
                    if (open.lastOrNull()?.style == true) throw Rejected("a <style> with elements in it")
                    val ns = p.namespace.orEmpty()
                    val name = p.name
                    val isRoot = !rooted
                    if (ns != SVG_NS && ns != "") {
                        if (isRoot) throw Rejected("markup Vitro doesn't read as an SVG")
                        for (i in 0 until p.attributeCount) {
                            if (p.getAttributeName(i) == "id" && p.getAttributeNamespace(i).isNullOrEmpty()) claim(ids, p.getAttributeValue(i))
                        }
                        open += Frame(svg = false, id = null, costBefore = cost, usesBefore = uses.size, clip = false, style = false)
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
                    var pathChars = 0L
                    for (i in 0 until p.attributeCount) {
                        val ans = p.getAttributeNamespace(i).orEmpty()
                        val an = p.getAttributeName(i)
                        val v = p.getAttributeValue(i)
                        when (ans) {
                            "" -> when {
                                an == "id" -> id = claim(ids, v)
                                an == "href" -> {
                                    if (href != null) throw Rejected("an element with two hrefs")
                                    href = v.trim()
                                }
                                an == "d" || an == "points" -> pathChars += v.length
                                isRoot && an == "width" -> width = true
                                isRoot && an == "height" -> height = true
                                an.startsWith("on") -> throw Rejected("a script")
                                an == "letter-spacing" || an == "word-spacing" -> throw Rejected("letter or word spacing")
                                an == "filter" -> if (v.trim() != "none") throw Rejected("a filter")
                                an == "style" -> {
                                    declarations(v, inline = true, isRoot = isRoot)?.let { throw Rejected(it) }
                                    if (clipped(v)) clipUses++
                                }
                                (an == "clip-path" || an == "mask") && v.contains("url(", ignoreCase = true) -> clipUses++
                            }
                            XLINK_NS -> {
                                if (an != "href") throw Rejected("an attribute in another namespace")
                                if (href != null) throw Rejected("an element with two hrefs")
                                href = v.trim()
                            }
                            XML_NS -> if (an != "space" && an != "lang") throw Rejected("an attribute in another namespace")
                            else -> if (!editorsOwn(ans, name, an, metadataDepth > 0)) throw Rejected("an attribute in another namespace")
                        }
                        if (external(v)) throw Rejected("an external reference")
                    }
                    if (name == "use" && !href.isNullOrEmpty() && !href.startsWith("#")) throw Rejected("an external reference")
                    if ((name == "linearGradient" || name == "radialGradient") && href?.startsWith("#") == true) {
                        val target = href.substring(1).trim()
                        gradientHrefs += target
                        if (id != null) inherits[id] = target
                    }
                    val clip = name == "clipPath" || name == "mask"
                    open += Frame(svg = true, id = id, costBefore = cost, usesBefore = uses.size, clip = clip, style = name == "style", metadata = name == "metadata")
                    cost += 1 + pathChars / PATH_CHARS_PER_ELEMENT
                    if (clip) clipDepth++
                    if (name == "metadata") metadataDepth++
                    if (name == "use") href?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }?.let { uses += it }
                }
                XmlPullParser.END_TAG -> {
                    val f = open.removeAt(open.size - 1)
                    if (f.svg) {
                        f.id?.let { weight[it] = cost - f.costBefore; usesIn[it] = f.usesBefore until uses.size }
                        if (f.clip) clipDepth--
                        if (f.metadata) metadataDepth--
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (open.lastOrNull()?.style == true) {
                    css.append(p.text).append('\n')
                    if (css.length > MAX_CSS_CHARS) throw Rejected("more than ${MAX_CSS_CHARS / 1024} KB of CSS")
                }
            }
        }
        if (!rooted) throw Rejected("markup Vitro doesn't read as an SVG")
        if (clipUses > MAX_CLIP_USES || clipUses * maxOf(clipElements, 1L) > MAX_CLIP_WORK) throw Rejected("clip paths or masks used too often")
        for (start in gradientHrefs) {
            var at: String? = start
            val seen = HashSet<String>()
            while (at != null) {
                if (!seen.add(at) || seen.size > MAX_GRADIENT_CHAIN) throw Rejected("gradients that inherit in a loop or more than $MAX_GRADIENT_CHAIN deep")
                at = inherits[at]
            }
        }
        if (css.isNotEmpty()) {
            val sheet = SvgScan.withoutComments(css.toString())
            declarations(sheet, inline = false, isRoot = false)?.let { throw Rejected(it) }
            var rules = 0L
            for (selector in selectors(sheet)) {
                if (selector.startsWith("@")) {
                    if (!selector.startsWith("@font-face")) throw Rejected("a CSS at-rule other than @font-face")
                    continue
                }
                if (TYPE_QUALIFIED.containsMatchIn(selector)) throw Rejected("a style rule on an element type with a class or state (`g.bars rect`)")
                for (one in selector.split(',')) {
                    val parts = one.trim().split(WHITESPACE).filter { it.isNotEmpty() }
                    if (parts.isEmpty() || parts.size > 2 || parts.any { !SIMPLE_SELECTOR.matches(it) }) {
                        throw Rejected("a CSS selector other than a type, class or id, or one inside another")
                    }
                    rules++
                }
            }
            if (rules * elements > MAX_CSS_WORK) throw Rejected("more CSS rules times elements than Vitro draws")
        }
        if (reach(uses, weight, usesIn, maxUseReach) >= maxUseReach) throw Rejected("more than $maxUseReach elements drawn by <use>")
        return Result(null, width, height)
    }

    /** [value] trimmed, as AndroidSVG takes an id, added to [ids]: one used twice goes to HA's frontend. */
    private fun claim(ids: HashSet<String>, value: String): String? {
        val id = value.trim().takeIf { it.isNotEmpty() } ?: return null
        if (!ids.add(id)) throw Rejected("an id used twice")
        return id
    }

    /** Whether a `url(…)` in [value] (unquoted, or in single or double quotes) names anything but `#…` or `data:`. */
    private fun external(value: String): Boolean {
        var i = value.indexOf("url(", ignoreCase = true)
        while (i >= 0) {
            var j = i + 4
            while (j < value.length && (value[j].isWhitespace() || value[j] == '"' || value[j] == '\'')) j++
            if (!value.startsWith("#", j) && !value.startsWith("data:", j, ignoreCase = true)) return true
            i = value.indexOf("url(", j, ignoreCase = true)
        }
        return false
    }

    /** Whether an inline [style] sets a clip path or a mask. */
    private fun clipped(style: String): Boolean = declarationNames(style).any { (n, v) -> (n == "clip-path" || n == "mask") && v.contains("url(", ignoreCase = true) }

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
                !inline && (name == "clip-path" || name == "mask") && value.contains("url(", ignoreCase = true) -> return "clip paths or masks set in CSS"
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
