/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * [NativeOptions]' `dataImage` spec: whether a `data:` image is one Vitro draws exactly. A raster (png, jpeg, gif,
 * webp) must be base64 that decodes, within `maxChars`. An SVG may hold only the elements, attributes and values the
 * spec's `svg` list names, which are what [dev.glassworks.engine.vitro.cards.MdSvg] draws as a browser does (HA's
 * generated person initials are one). The site's checker (`site/src/lib/vitroNativeOptions.ts`) and the audit script
 * walk the same steps in the same order, so all three give the same first problem.
 */
internal object DataImages {
    /** True when [value] is a `data:` URI, which this spec checks; anything else goes to its `otherwise` spec. */
    fun isDataUri(value: Any?): Boolean = value is String && value.regionMatches(0, "data:", 0, 5, ignoreCase = true)

    /**
     * [uri] as the browser's URL parser leaves it: every tab and newline dropped, and its `#fragment` cut off (a `#`
     * the data doesn't percent-encode ends it).
     */
    fun urlOf(uri: String): String {
        val kept = if (uri.any { it == '\t' || it == '\n' || it == '\r' }) uri.filterNot { it == '\t' || it == '\n' || it == '\r' } else uri
        return kept.substringBefore('#')
    }

    /** The first reason [rawUri] isn't drawn natively, worded as a reason's detail, or null when it is drawn exactly. */
    fun problem(rawUri: String, spec: JSONObject): String? {
        if (rawUri.length > spec.getInt("maxChars")) return "too large"
        val uri = urlOf(rawUri)
        val comma = uri.indexOf(',')
        if (comma < 0) return "not an image Vitro draws"
        val header = uri.substring(0, comma).lowercase(Locale.ROOT)
        val body = uri.substring(comma + 1)
        val params = header.removePrefix("data:").split(';')
        val type = params[0]
        val base64 = params.size > 1 && params.last() == "base64"
        val raster = spec.getJSONArray("raster").let { r -> (0 until r.length()).map { "image/" + r.getString(it) } }
        if (type in raster) {
            if (!base64) return "not base64"
            return if (decodeBase64(body) == null) "base64 that doesn't decode" else null
        }
        if (type != "image/svg+xml") return "not an image Vitro draws"
        val xml = if (base64) {
            decodeBase64(body)?.toString(Charsets.UTF_8) ?: return "base64 that doesn't decode"
        } else {
            percentDecode(body)
        }
        return svgProblem(xml, spec.getJSONObject("svg"))
    }

    // XML's own whitespace (space, tab, CR, LF), spelled out: the three checkers' `\s` differ.
    // A complete attribute can never be part of the closing delimiter. Use possessive lists in TAG and PROLOG
    // so the JVM doesn't keep a stack frame per attribute before we can reject a malformed document.
    private val TAG = java.util.regex.Pattern.compile(
        """<(/?)([A-Za-z][A-Za-z0-9:_.-]*)((?:[ \t\r\n]+[^ \t\r\n=/>]+[ \t\r\n]*=[ \t\r\n]*(?:"[^"]*"|'[^']*'))*+)[ \t\r\n]*(/?)>""",
    )
    private val ATTR = Regex("""([^ \t\r\n=/>]+)[ \t\r\n]*=[ \t\r\n]*(?:"([^"]*)"|'([^']*)')""")
    private val PROLOG = java.util.regex.Pattern.compile("""\A<\?xml(?:[ \t\r\n]+[A-Za-z]+[ \t\r\n]*=[ \t\r\n]*(?:"[^"]*"|'[^']*'))*+[ \t\r\n]*\?>""")
    private val ENTITY = Regex("""&(?:amp|lt|gt|quot|apos|#[0-9]{1,7}|#x[0-9a-fA-F]{1,6});""")
    private val SAFE = Regex("""^[A-Za-z0-9_:-]{1,32}$""")
    private val patterns = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    private fun blank(s: String) = s.all { it == ' ' || it == '\t' || it == '\r' || it == '\n' }

    private fun named(what: String, name: String) = if (SAFE.matches(name)) "SVG $what `$name`" else "an SVG $what"

    /** An open element: its name, whether a `font-family` reaches it, and whether a dash pattern does. */
    private class Open(val name: String, val font: Boolean, val dash: Boolean)

    /** The first problem in [xml] against the `svg` list [svg], or null when MdSvg draws all of it as a browser does. */
    internal fun svgProblem(xml: String, svg: JSONObject): String? {
        val elements = svg.getJSONObject("elements")
        val presentation = strings(svg.getJSONArray("presentation"))
        val containers = strings(svg.getJSONArray("containers"))
        val texts = strings(svg.getJSONArray("texts"))
        val unstyled = strings(svg.getJSONArray("unstyled"))
        val styleProps = strings(svg.getJSONArray("style"))
        val rootStyle = strings(svg.getJSONArray("rootStyle"))
        val values = svg.getJSONObject("values")
        fun valueProblem(element: String, name: String, value: String): String? {
            val pattern = values.optString("$element $name", "").ifEmpty { values.optString(name, "") }
            if (pattern.isEmpty() || !patterns.getOrPut(pattern) { Regex(pattern) }.containsMatchIn(value)) return named("value of", name)
            return null
        }

        val prolog = PROLOG.matcher(xml)
        // On Android 6 and 7 lookingAt() can throw at ICU's stack limit. Anchored find() returns false there.
        var pos = if (prolog.find()) prolog.end() else 0
        // Resetting the region at every tag is quadratic on Android (#4573). Search forward from the end of the prolog.
        val tag = TAG.matcher(xml).region(pos, xml.length)
        val stack = ArrayList<Open>()
        var rootDone = false
        while (true) {
            val lt = xml.indexOf('<', pos)
            val chunk = if (lt < 0) xml.substring(pos) else xml.substring(pos, lt)
            if (chunk.isNotEmpty()) {
                val inText = stack.lastOrNull()?.name?.let { it in texts } == true
                if (inText) {
                    if (ENTITY.replace(chunk, "").contains('&')) return "malformed SVG"
                } else if (!blank(chunk)) {
                    return "malformed SVG"
                }
            }
            if (lt < 0) break
            // A search must never skip a malformed tag to find a later valid one.
            if (!tag.find() || tag.start() != lt) return "malformed SVG"
            pos = tag.end()
            val closing = tag.group(1) == "/"
            val name = tag.group(2).orEmpty()
            val attrs = tag.group(3).orEmpty()
            val selfClose = tag.group(4) == "/"
            if (closing) {
                if (attrs.isNotEmpty() || selfClose) return "malformed SVG"
                if (stack.isEmpty() || stack.last().name != name) return "malformed SVG"
                stack.removeAt(stack.lastIndex)
                if (stack.isEmpty()) rootDone = true
                continue
            }
            if (rootDone) return "malformed SVG"
            val parent = stack.lastOrNull()
            if (parent == null && name != "svg") return "malformed SVG"
            if (parent != null && parent.name !in containers) return named("element inside text or a shape:", name)
            if (!elements.has(name) || (name == "svg" && parent != null)) return named("element", name)
            val own = strings(elements.getJSONArray(name))
            val seen = HashSet<String>()
            var font = parent?.font == true
            var dash = parent?.dash == true
            for (a in ATTR.findAll(attrs)) {
                val attr = a.groupValues[1]
                val value = a.groupValues[2].ifEmpty { a.groupValues[3] }
                if (!seen.add(attr)) return "malformed SVG"
                if ('<' in value || '&' in value) return named("value of", attr)
                val allowed = attr in own || (name !in unstyled && attr in presentation)
                if (!allowed) return named("attribute", attr)
                if (attr == "style") {
                    for (decl in value.split(';')) {
                        if (blank(decl)) continue
                        val colon = decl.indexOf(':')
                        if (colon < 0) return named("value of", "style")
                        val prop = decl.substring(0, colon).trim()
                        val v = decl.substring(colon + 1)
                        // An empty declaration is ignored, by the browser and by MdSvg (a theme without the color).
                        if (blank(v)) continue
                        if (prop !in styleProps && !(parent == null && prop in rootStyle)) return named("style property", prop)
                        valueProblem(name, prop, v)?.let { return it }
                        if (prop == "font-family") font = true
                    }
                    continue
                }
                valueProblem(name, attr, value)?.let { return it }
                if (attr == "font-family") font = true
                if (attr == "stroke-dasharray") dash = value.trim() != "none"
            }
            if (parent == null && !seen.contains("xmlns")) return named("attribute missing:", "xmlns")
            if (name == "text" && !font) return "SVG text without a font-family"
            // MdSvg strokes text solid: a dash pattern it inherits isn't drawn.
            if (name == "text" && dash) return "SVG text with a dashed stroke"
            if (!selfClose) stack += Open(name, font, dash) else if (parent == null) rootDone = true
        }
        if (!rootDone || stack.isNotEmpty()) return "malformed SVG"
        return null
    }

    private fun strings(a: JSONArray): Set<String> = (0 until a.length()).mapTo(HashSet()) { a.getString(it) }

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /**
     * The browser's forgiving base64 (WHATWG), without its whitespace removal: up to two `=` only at the end of a
     * length that's a multiple of 4, no length of 1 mod 4, and only the base64 alphabet. Null when it doesn't decode.
     */
    internal fun decodeBase64(s: String): ByteArray? {
        var t = s
        if (t.length % 4 == 0) t = t.removeSuffix("=").removeSuffix("=")
        if (t.length % 4 == 1) return null
        val out = java.io.ByteArrayOutputStream(t.length * 3 / 4)
        var buf = 0
        var bits = 0
        for (c in t) {
            val v = ALPHABET.indexOf(c)
            if (v < 0) return null
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buf shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    /** Percent-decoding as the browser reads a data URI: `%XX` is a byte, `+` stays a plus, anything else UTF-8. */
    internal fun percentDecode(s: String): String {
        if ('%' !in s) return s
        val bytes = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hi = Character.digit(s[i + 1], 16)
                val lo = Character.digit(s[i + 2], 16)
                if (hi >= 0 && lo >= 0 && s[i + 1].code < 128 && s[i + 2].code < 128) {
                    bytes.write(hi * 16 + lo)
                    i += 3
                    continue
                }
            }
            val cp = s.codePointAt(i)
            val enc = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
            bytes.write(enc, 0, enc.size)
            i += Character.charCount(cp)
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}
