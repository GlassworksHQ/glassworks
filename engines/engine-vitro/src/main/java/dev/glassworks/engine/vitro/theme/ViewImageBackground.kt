/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import dev.glassworks.engine.vitro.model.text
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject

/**
 * Parsed view or theme image background (#3360): either HA's object form (`{ image, size, alignment, repeat, opacity,
 * attachment }`, as `hui-view-background` and `hui-view-background-editor` read and write it) or a single-layer CSS
 * `background` shorthand containing one `url(...)`.
 *
 * Known limit: multiple `url(...)` layers and `url(...)` combined with a gradient are left to HA's frontend.
 */
data class ViewImageBackground(
    val image: String,
    val fallbackColor: Int,
    /** Explicit background color from CSS shorthand (e.g. `#112233 url(...)`), drawn under the image. */
    val color: Int? = null,
    val size: Size = Size.Cover,
    val alignX: Align = Align.Fraction(0.5f),
    val alignY: Align = Align.Fraction(0.5f),
    val repeatX: Boolean = false,
    val repeatY: Boolean = false,
    val opacity: Float = 1f,
    val fixed: Boolean = false,
) {
    /**
     * Where the picture goes in a box of [w] by [h] px: left, top, width and height, px, from the box's own corner. Its
     * natural size is [natW] by [natH] px, and [dp] turns CSS px into px. Null when nothing of it shows.
     */
    fun place(w: Float, h: Float, natW: Float, natH: Float, dp: Float): FloatArray? {
        fun length(len: Length?, total: Float): Float? = when (len) {
            is Length.Px -> len.cssPx * dp
            is Length.Percent -> total * len.fraction
            null -> null
        }
        fun at(align: Align, room: Float): Float = when (align) {
            is Align.Fraction -> room * align.fraction
            is Align.Px -> align.cssPx * dp
            is Align.EndPx -> room - align.cssPx * dp
        }
        val aspect = natW / natH
        val scale = when (size) {
            Size.Cover -> max(w / natW, h / natH)
            Size.Contain -> min(w / natW, h / natH)
            else -> 1f
        }
        val own = size as? Size.Explicit
        val sw = length(own?.width, w)
        val sh = length(own?.height, h)
        val drawW = sw ?: sh?.let { it * aspect } ?: (natW * scale)
        val drawH = sh ?: sw?.let { it / aspect } ?: (natH * scale)
        if (drawW <= 0f || drawH <= 0f) return null
        return floatArrayOf(at(alignX, w - drawW), at(alignY, h - drawH), drawW, drawH)
    }

    sealed class Length {
        data class Px(val cssPx: Float) : Length()
        data class Percent(val fraction: Float) : Length()
    }

    sealed class Size {
        data object Cover : Size()
        data object Contain : Size()
        data object Auto : Size()
        data class Explicit(val width: Length?, val height: Length?) : Size()
    }

    sealed class Align {
        /** `0f` = start/top, `0.5f` = center, `1f` = end/bottom (matches CSS `background-position` percentage math). */
        data class Fraction(val fraction: Float) : Align()
        data class Px(val cssPx: Float) : Align()

        /** Inward offset from the end edge (`right 20px`, `bottom 20px`): `room - cssPx * dp`. */
        data class EndPx(val cssPx: Float) : Align()

        internal val hasGradientOffset: Boolean
            get() = (this is Px && cssPx != 0f) || (this is EndPx && cssPx != 0f)
    }

    companion object {
        private val URL_TOKEN = Regex("""[uU][rR][lL]\(\s*(?:"([^"]*)"|'([^']*)'|([^()\s"']+))\s*\)""")
        private val MULTI_URL = Regex("""[uU][rR][lL]\(""")
        private val GRADIENT = Regex("""-gradient\(""", RegexOption.IGNORE_CASE)
        private val NUM_UNIT = Regex("""^([-+]?(?:\d+\.?\d*|\.\d+))(px|%|rem|em)?$""", RegexOption.IGNORE_CASE)

        /** Extracts an image URL or `media-source://` id from either a string or `{ media_content_id }`. */
        fun extractImageRef(raw: Any?): String? = when (raw) {
            is String -> raw.trim().takeIf { it.isNotEmpty() }
            is JSONObject -> raw.text("media_content_id")?.trim()?.takeIf { it.isNotEmpty() }
            else -> null
        }

        /**
         * Parses HA's view background object (`hui-view-background.ts`): defaults to `center / cover no-repeat`,
         * `attachment: scroll`, and full opacity. Returns null when the object has no `image` (HA falls back to the
         * theme background).
         */
        fun parseObject(obj: JSONObject, fallbackColor: Int): ViewImageBackground? {
            val image = extractImageRef(obj.opt("image")) ?: return null
            val (alignX, alignY) = parseAlignment(obj.text("alignment") ?: "center")
                ?: (Align.Fraction(0.5f) to Align.Fraction(0.5f))
            val size = parseSize(obj.text("size") ?: "cover") ?: Size.Cover
            val (repeatX, repeatY) = parseRepeat(obj.text("repeat") ?: "no-repeat") ?: (false to false)
            val fixed = obj.text("attachment")?.trim()?.lowercase(Locale.ROOT) == "fixed"
            // HA's hui-view-background: `e.opacity ? `${e.opacity}%` : null` (0 or absent leaves opacity at 100%).
            val rawOpacity = when (val o = obj.opt("opacity")) {
                is Number -> o.toDouble()
                is String -> o.trim().toDoubleOrNull()
                else -> null
            }
            val opacity = if (rawOpacity != null && rawOpacity.isFinite() && rawOpacity > 0.0) {
                (rawOpacity / 100.0).toFloat().coerceIn(0f, 1f)
            } else {
                1f
            }
            return ViewImageBackground(
                image = image,
                fallbackColor = fallbackColor,
                size = size,
                alignX = alignX,
                alignY = alignY,
                repeatX = repeatX,
                repeatY = repeatY,
                opacity = opacity,
                fixed = fixed,
            )
        }

        /**
         * Parses a single-layer CSS `background` shorthand containing one `url(...)`. Returns null for multiple `url()`
         * layers, `url()` mixed with a gradient, CSS `var()`, or unrecognised keywords/syntax so those stay on fallback.
         */
        fun parseCss(spec: String, fallbackColor: Int): ViewImageBackground? {
            val trimmed = spec.trim()
            if (trimmed.isEmpty()) return null
            val urlMatches = MULTI_URL.findAll(trimmed).toList()
            if (urlMatches.size != 1) return null
            if (GRADIENT.containsMatchIn(trimmed) || CssVarCalls.contains(trimmed)) return null
            if (hasTopLevelComma(trimmed)) return null

            val match = URL_TOKEN.find(trimmed) ?: return null
            val url = (match.groupValues[1].ifEmpty { match.groupValues[2].ifEmpty { match.groupValues[3] } }).trim()
            if (url.isEmpty()) return null

            val rest = parseRest(trimmed.substring(0, match.range.first) + " " + trimmed.substring(match.range.last + 1)) ?: return null
            return ViewImageBackground(
                image = url,
                fallbackColor = fallbackColor,
                color = rest.color,
                size = rest.size,
                alignX = rest.alignX,
                alignY = rest.alignY,
                repeatX = rest.repeatX,
                repeatY = rest.repeatY,
                opacity = 1f,
                fixed = rest.fixed,
            )
        }

        /** Extracts the URL from a single `url(...)` token, or null if malformed or referencing a CSS `var()`. */
        internal fun parseLayerUrl(token: String): String? {
            val trimmed = token.trim()
            if (CssVarCalls.contains(trimmed)) return null
            val match = URL_TOKEN.matchEntire(trimmed) ?: return null
            return (match.groupValues[1].ifEmpty { match.groupValues[2].ifEmpty { match.groupValues[3] } })
                .trim()
                .takeIf { it.isNotEmpty() }
        }

        /** What stands beside the image in one layer of a CSS `background`. */
        internal class Rest(
            val color: Int?, val size: Size, val alignX: Align, val alignY: Align, val repeatX: Boolean, val repeatY: Boolean, val fixed: Boolean,
        )

        /** [rest], a layer without its image: color, position and size, repeat, attachment and box, in any order. Null when it isn't valid. */
        internal fun parseRest(rest: String): Rest? {
            val tokens = tokenize(rest)

            // CSS shorthand defaults when omitted: position 0% 0%, size auto, repeat repeat, attachment scroll.
            var color: Int? = null
            var repeatX = true
            var repeatY = true
            var repeatSeen = false
            var fixed = false
            var attachmentSeen = false
            var size: Size = Size.Auto
            var sizeSeen = false
            val posTokens = ArrayList<String>(4)

            var i = 0
            while (i < tokens.size) {
                val tok = tokens[i]
                val low = tok.lowercase(Locale.ROOT)
                when {
                    tok == "/" -> {
                        if (sizeSeen || posTokens.isEmpty()) return null
                        sizeSeen = true
                        val sizeParts = ArrayList<String>(2)
                        i++
                        while (i < tokens.size && sizeParts.size < 2) {
                            val next = tokens[i]
                            val nextLow = next.lowercase(Locale.ROOT)
                            if (nextLow == "cover" || nextLow == "contain" || nextLow == "auto" || parseLength(next) != null) {
                                sizeParts += next
                                i++
                                if (nextLow == "cover" || nextLow == "contain") break
                            } else {
                                break
                            }
                        }
                        size = parseSizeTokens(sizeParts) ?: return null
                        continue
                    }
                    low == "repeat" || low == "no-repeat" || low == "repeat-x" || low == "repeat-y" -> {
                        if (repeatSeen) return null
                        repeatSeen = true
                        val r = parseRepeat(low) ?: return null
                        repeatX = r.first
                        repeatY = r.second
                    }
                    low == "border-box" || low == "padding-box" || low == "content-box" -> Unit // the page has neither
                    low == "fixed" || low == "scroll" || low == "local" -> {
                        if (attachmentSeen) return null
                        attachmentSeen = true
                        fixed = low == "fixed"
                    }
                    low == "center" || low == "left" || low == "right" || low == "top" || low == "bottom" || parseLength(tok) != null -> {
                        if (sizeSeen || posTokens.size >= 4) return null
                        posTokens += tok
                    }
                    else -> {
                        val parsedColor = CssColors.parse(tok) ?: return null
                        if (color != null) return null
                        color = parsedColor
                    }
                }
                i++
            }

            val (alignX, alignY) = if (posTokens.isEmpty()) {
                Align.Fraction(0f) to Align.Fraction(0f)
            } else {
                parsePositionTokens(posTokens) ?: return null
            }

            return Rest(color, size, alignX, alignY, repeatX, repeatY, fixed)
        }

        private fun parseRepeat(raw: String): Pair<Boolean, Boolean>? = when (raw.trim().lowercase(Locale.ROOT)) {
            "repeat" -> true to true
            "no-repeat" -> false to false
            "repeat-x" -> true to false
            "repeat-y" -> false to true
            else -> null
        }

        private fun parseSize(raw: String): Size? = parseSizeTokens(raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() })

        private fun parseSizeTokens(tokens: List<String>): Size? {
            if (tokens.isEmpty() || tokens.size > 2) return null
            if (tokens.size == 1) {
                return when (tokens[0].lowercase(Locale.ROOT)) {
                    "cover" -> Size.Cover
                    "contain" -> Size.Contain
                    "auto" -> Size.Auto
                    else -> Size.Explicit(parseLength(tokens[0]) ?: return null, null)
                }
            }
            val w = if (tokens[0].equals("auto", ignoreCase = true)) null else (parseLength(tokens[0]) ?: return null)
            val h = if (tokens[1].equals("auto", ignoreCase = true)) null else (parseLength(tokens[1]) ?: return null)
            return if (w == null && h == null) Size.Auto else Size.Explicit(w, h)
        }

        private fun parseAlignment(raw: String): Pair<Align, Align>? =
            parsePositionTokens(raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() })

        private fun parsePositionTokens(tokens: List<String>): Pair<Align, Align>? {
            if (tokens.isEmpty() || tokens.size > 4) return null
            if (tokens.size >= 3) return parseEdgeOffsetPosition(tokens)
            fun axis(t: String): Pair<Char?, Align>? = when (t.lowercase(Locale.ROOT)) {
                "left" -> 'x' to Align.Fraction(0f)
                "right" -> 'x' to Align.Fraction(1f)
                "top" -> 'y' to Align.Fraction(0f)
                "bottom" -> 'y' to Align.Fraction(1f)
                "center" -> null to Align.Fraction(0.5f)
                else -> when (val len = parseLength(t)) {
                    is Length.Percent -> null to Align.Fraction(len.fraction)
                    is Length.Px -> null to Align.Px(len.cssPx)
                    null -> null
                }
            }
            if (tokens.size == 1) {
                val (ax, v) = axis(tokens[0]) ?: return null
                return when (ax) {
                    'y' -> Align.Fraction(0.5f) to v
                    else -> v to Align.Fraction(0.5f)
                }
            }
            val (ax1, v1) = axis(tokens[0]) ?: return null
            val (ax2, v2) = axis(tokens[1]) ?: return null
            return when {
                ax1 == 'y' && ax2 == 'y' -> null
                ax1 == 'x' && ax2 == 'x' -> null
                ax1 == 'y' || ax2 == 'x' -> v2 to v1
                else -> v1 to v2
            }
        }

        /** CSS Backgrounds 3 §3.6 3- and 4-value `<bg-position>`: edge keywords (`left|right|top|bottom`) with offsets. */
        private fun parseEdgeOffsetPosition(tokens: List<String>): Pair<Align, Align>? {
            var x: Align? = null
            var y: Align? = null
            var center = false
            var i = 0
            while (i < tokens.size) {
                val kw = tokens[i].lowercase(Locale.ROOT)
                val isX = kw == "left" || kw == "right"
                val isY = kw == "top" || kw == "bottom"
                if (kw == "center") {
                    if (tokens.size == 4 || center) return null
                    center = true
                    i++
                    continue
                }
                if (!isX && !isY) return null
                val len = tokens.getOrNull(i + 1)?.let(::parseLength)
                if (tokens.size == 4 && len == null) return null
                val align = if (len != null) {
                    i += 2
                    edgeOffset(kw, len)
                } else {
                    i++
                    if (kw == "left" || kw == "top") Align.Fraction(0f) else Align.Fraction(1f)
                }
                if (isX) {
                    if (x != null) return null
                    x = align
                } else {
                    if (y != null) return null
                    y = align
                }
            }
            if (center) {
                if (x == null && y != null) x = Align.Fraction(0.5f)
                else if (y == null && x != null) y = Align.Fraction(0.5f)
                else return null
            }
            return if (x != null && y != null) x to y else null
        }

        private fun edgeOffset(edge: String, len: Length): Align = when (edge) {
            "left", "top" -> when (len) {
                is Length.Px -> Align.Px(len.cssPx)
                is Length.Percent -> Align.Fraction(len.fraction)
            }
            else -> when (len) {
                is Length.Px -> Align.EndPx(len.cssPx)
                is Length.Percent -> Align.Fraction(1f - len.fraction)
            }
        }

        private fun parseLength(token: String): Length? {
            val m = NUM_UNIT.matchEntire(token.trim()) ?: return null
            val num = m.groupValues[1].toFloatOrNull() ?: return null
            val unit = m.groupValues[2].lowercase(Locale.ROOT)
            return when (unit) {
                "%" -> Length.Percent(num / 100f)
                "px" -> Length.Px(num)
                "em", "rem" -> Length.Px(num * 16f)
                "" -> if (num == 0f) Length.Px(0f) else null
                else -> null
            }
        }

        /** Splits whitespace-delimited tokens while keeping `/` standalone and parenthesised calls (`rgba(...)`) intact. */
        private fun tokenize(s: String): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var depth = 0
            fun flush() {
                if (cur.isNotEmpty()) {
                    out += cur.toString()
                    cur.setLength(0)
                }
            }
            for (ch in s) {
                when {
                    ch == '(' -> { depth++; cur.append(ch) }
                    ch == ')' -> { if (depth > 0) depth--; cur.append(ch) }
                    depth == 0 && ch == '/' -> { flush(); out += "/" }
                    depth == 0 && ch.isWhitespace() -> flush()
                    else -> cur.append(ch)
                }
            }
            flush()
            return out
        }

        /** Parses a CSS `background` string via [parseCss], falling back to extracting a bare `url(...)` with default styling. */
        fun parseCssOrUrl(spec: String, fallbackColor: Int): ViewImageBackground? =
            parseCss(spec, fallbackColor) ?: run {
                val m = MULTI_URL.find(spec) ?: return@run null
                val tok = URL_TOKEN.matchAt(spec, m.range.first) ?: return@run null
                val url = (tok.groupValues[1].ifEmpty { tok.groupValues[2].ifEmpty { tok.groupValues[3] } }).trim()
                url.takeIf { it.isNotEmpty() }?.let { ViewImageBackground(it, fallbackColor) }
            }

        private fun hasTopLevelComma(s: String): Boolean {
            var depth = 0
            var quote = '\u0000'
            for (ch in s) {
                if (quote != '\u0000') {
                    if (ch == quote) quote = '\u0000'
                    continue
                }
                when (ch) {
                    '\'' -> quote = ch
                    '"' -> quote = ch
                    '(' -> depth++
                    ')' -> if (depth > 0) depth--
                    ',' -> if (depth == 0) return true
                }
            }
            return false
        }
    }
}
