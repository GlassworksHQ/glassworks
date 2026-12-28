/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A CSS `background` value as the browser paints it: gradient layers over a color, first layer on top. Parses
 * `linear-gradient()` (angle or `to <side>`) and `radial-gradient()` (`circle` / `ellipse`, a length or two, the
 * `closest-` / `farthest-` keywords and `at <position>`), with color stops at `%` or `px`. [geometry] works out each
 * layer's shader geometry for a box, in the same units as the box (lengths are CSS px times [scale]).
 */
data class CssBackground(val layers: List<Layer>, val color: Int?) {
    sealed class Layer {
        abstract val stops: List<Stop>

        /** Its size and place, for one that isn't as large as the box. */
        abstract val tile: Tile?

        /** Whether this layer has CSS `background-attachment: fixed`. */
        abstract val fixed: Boolean
    }

    /** One `background-size` of a gradient, where it stands and which ways it repeats (`0 0 / 42px 42px`, a grid of lines). */
    data class Tile(
        val size: ViewImageBackground.Size.Explicit, val alignX: ViewImageBackground.Align, val alignY: ViewImageBackground.Align,
        val repeatX: Boolean, val repeatY: Boolean,
    )

    /** One color stop; [pos] is a fraction of the gradient ray, or null to spread evenly, [px] a CSS px offset. */
    data class Stop(val color: Int, val pos: Float?, val px: Float?)

    /**
     * [corner]: a `to top right` style direction, as (vertical, horizontal) signs (-1 top/left, 1 bottom/right). Its
     * angle depends on the box (the line through the two other corners is perpendicular to the gradient), so it is
     * resolved in [geometry]; [angleDeg] is then its angle for a square box.
     */
    data class Linear(
        val angleDeg: Float,
        override val stops: List<Stop>,
        val corner: Pair<Int, Int>? = null,
        override val tile: Tile? = null,
        override val fixed: Boolean = false,
    ) : Layer()

    /** [sizeX] / [sizeY]: explicit radii (`px`, or `%` of the box when [sizeXPct]); null uses [extent]. */
    data class Radial(
        val circle: Boolean,
        val extent: String,
        val sizeX: Float?,
        val sizeY: Float?,
        val sizeXPct: Boolean,
        val sizeYPct: Boolean,
        val posX: Length,
        val posY: Length,
        override val stops: List<Stop>,
        override val tile: Tile? = null,
        override val fixed: Boolean = false,
    ) : Layer()

    /** A `url(...)` image layer inside a multi-layer page background (#4424). */
    data class Image(val style: ViewImageBackground, override val fixed: Boolean = style.fixed) : Layer() {
        override val stops: List<Stop> get() = emptyList()
        override val tile: Tile? get() = null
    }

    val hasImages: Boolean get() = layers.any { it is Image }
    val allFixed: Boolean get() = layers.isNotEmpty() && layers.all { it.fixed }

    /** True when a `fixed` layer sits above (before) a scrolling layer: kept all-fixed to avoid per-scroll shader matrices. */
    val hasFixedAboveScroll: Boolean
        get() {
            var seenFixed = false
            for (l in layers) {
                if (l.fixed) seenFixed = true else if (seenFixed) return true
            }
            return false
        }

    /** Copy with every layer marked `fixed = true` (matches HA's `hui-view-background` standalone `fixed` rule). */
    fun withAllFixed(): CssBackground = if (allFixed) this else copy(
        layers = layers.map { l ->
            when (l) {
                is Linear -> l.copy(fixed = true)
                is Radial -> l.copy(fixed = true)
                is Image -> l.copy(style = l.style.copy(fixed = true), fixed = true)
            }
        },
    )

    /**
     * Splits into `(fixedBottom, scrollTop)` for two-surface rendering without per-scroll shader updates:
     * - all-fixed or fixed-above-scroll -> `(this, null)`
     * - all-scroll -> `(null, this)`
     * - scroll-above-fixed -> `(fixedBottom with color, scrollTop with null color)`
     */
    fun splitByAttachment(): Pair<CssBackground?, CssBackground?> {
        if (layers.isEmpty()) return null to null
        if (allFixed || hasFixedAboveScroll) return this to null
        if (layers.none { it.fixed }) return null to this
        val scroll = layers.takeWhile { !it.fixed }
        val fixed = layers.dropWhile { !it.fixed }
        return CssBackground(fixed, color) to CssBackground(scroll, null)
    }

    /** Wraps this parsed background as the tightest [ThemeBackground] variant (keeping single-image and single-linear fast paths). */
    internal fun toThemeBackground(fallbackColor: Int): ThemeBackground {
        val single = layers.singleOrNull()
        if (single is Image) {
            val style = single.style.copy(fallbackColor = fallbackColor, color = color ?: single.style.color)
            return ThemeBackground.ImageUrl(style.image, fallbackColor, style)
        }
        if (single is Linear && color == null && single.corner == null && single.tile == null) {
            return ThemeBackground.LinearGradient(single.angleDeg, single.stops.map { it.color }.toIntArray(), single.stops, single.fixed)
        }
        return ThemeBackground.Layers(this, fallbackColor)
    }

    data class Length(val value: Float, val pct: Boolean)

    /** Where a layer's gradient sits in a [w] x [h] box: the ray (linear: start and end; radial: center and radii). */
    data class Geometry(
        val x0: Float, val y0: Float, val x1: Float, val y1: Float,
        val rx: Float, val ry: Float, val rayLength: Float,
        val colors: IntArray, val positions: FloatArray,
    )

    fun geometry(layer: Layer, w: Float, h: Float, scale: Float): Geometry? = when (layer) {
        is Image -> null
        is Linear -> {
            val a = layer.corner?.let { (v, hz) -> kotlin.math.atan2((hz * h).toDouble(), (-v * w).toDouble()) }
                ?: Math.toRadians(layer.angleDeg.toDouble())
            val len = (abs(w * sin(a)) + abs(h * cos(a))).toFloat()
            val dx = (sin(a) * len / 2).toFloat()
            val dy = (-cos(a) * len / 2).toFloat()
            val (c, p) = resolveStops(layer.stops, len, scale) ?: return@geometry null
            // Android's gradients take positions from 0 to 1 only: with a stop outside (`#1565c0 130%`), the line runs from the
            // first to the last one instead.
            val from = min(0f, p.first())
            val to = max(1f, p.last())
            Geometry(
                w / 2 - dx + 2 * dx * from, h / 2 - dy + 2 * dy * from, w / 2 - dx + 2 * dx * to, h / 2 - dy + 2 * dy * to,
                0f, 0f, len, c, if (from == 0f && to == 1f) p else FloatArray(p.size) { (p[it] - from) / (to - from) },
            )
        }
        is Radial -> {
            val cx = if (layer.posX.pct) w * layer.posX.value / 100f else layer.posX.value * scale
            val cy = if (layer.posY.pct) h * layer.posY.value / 100f else layer.posY.value * scale
            val sideX = listOf(abs(cx), abs(w - cx))
            val sideY = listOf(abs(cy), abs(h - cy))
            var rx: Float
            var ry: Float
            if (layer.sizeX != null) {
                rx = if (layer.sizeXPct) w * layer.sizeX / 100f else layer.sizeX * scale
                ry = layer.sizeY?.let { if (layer.sizeYPct) h * it / 100f else it * scale } ?: rx
            } else {
                val corners = listOf(hypot(cx, cy), hypot(w - cx, cy), hypot(cx, h - cy), hypot(w - cx, h - cy))
                when (layer.extent) {
                    "closest-side" -> { rx = if (layer.circle) min(sideX.min(), sideY.min()) else sideX.min(); ry = if (layer.circle) rx else sideY.min() }
                    "farthest-side" -> { rx = if (layer.circle) max(sideX.max(), sideY.max()) else sideX.max(); ry = if (layer.circle) rx else sideY.max() }
                    "closest-corner" -> if (layer.circle) { rx = corners.min(); ry = rx } else {
                        rx = sideX.min() * SQRT2; ry = sideY.min() * SQRT2
                    }
                    else -> if (layer.circle) { rx = corners.max(); ry = rx } else {
                        rx = sideX.max() * SQRT2; ry = sideY.max() * SQRT2
                    }
                }
            }
            rx = rx.coerceAtLeast(0.5f)
            ry = ry.coerceAtLeast(0.5f)
            val (c, p) = resolveStops(layer.stops, rx, scale) ?: return@geometry null
            // As above: with a stop past the end, the circle reaches it.
            val to = max(1f, p.last())
            Geometry(cx, cy, cx, cy, rx * to, ry * to, rx, c, if (to == 1f) p else FloatArray(p.size) { p[it] / to })
        }
    }

    companion object {
        private val WHITESPACE = Regex("""\s+""")
        private val SQRT2 = sqrt(2f)
        private val FN = Regex("""^(repeating-)?(linear|radial)-gradient\((.*)\)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val LINEAR_FALLBACK = Regex("""linear-gradient\(\s*(?:([\d.]+)deg\s*,)?\s*(.+)\)""", RegexOption.IGNORE_CASE)
        private val RADIAL_FALLBACK = Regex("""radial-gradient\(\s*(.+)\)""", RegexOption.IGNORE_CASE)
        private val STOP_PERCENT = Regex("""\s+[\d.]+%$""")
        private val STOP_POSITION = Regex("""\s+[\d.]+(?:%|px)$""")
        private val WS = Regex("""\s+""")
        private val LEN = Regex("""^(-?[\d.]+)(px|%)?$""")

        /** HA 20261125.5 `hui-view-background._isFixedBackground`: standalone `"fixed"` token in a background string. */
        internal fun hasStandaloneFixed(spec: String): Boolean =
            spec.trim().split(' ').any { it.equals("fixed", ignoreCase = true) }

        /** Parses a view or theme background string into the tightest [ThemeBackground] variant. */
        internal fun parseThemeBackground(spec: String?, fallbackColor: Int, forceAllFixed: Boolean = false): ThemeBackground {
            if (spec.isNullOrBlank()) return ThemeBackground.Solid(fallbackColor)
            ViewImageBackground.parseCss(spec, fallbackColor)?.let { parsed ->
                val style = if (forceAllFixed && !parsed.fixed) parsed.copy(fixed = true) else parsed
                return ThemeBackground.ImageUrl(style.image, fallbackColor, style)
            }
            parse(spec, allowImages = true)
                ?.let { if (forceAllFixed) it.withAllFixed() else it }
                ?.let { return it.toThemeBackground(fallbackColor) }
            ViewImageBackground.parseCssOrUrl(spec, fallbackColor)?.let { parsed ->
                val style = if (forceAllFixed && !parsed.fixed) parsed.copy(fixed = true) else parsed
                return ThemeBackground.ImageUrl(style.image, fallbackColor, style)
            }
            val fixedFallback = forceAllFixed || hasStandaloneFixed(spec)
            LINEAR_FALLBACK.find(spec)?.let { m ->
                val parts = splitTopLevel(m.groupValues[2], ',')
                val side = parts.firstOrNull()?.trim()?.lowercase(Locale.ROOT)
                    ?.takeIf { it.startsWith("to ") }?.let { sideAngle(it.removePrefix("to ").trim()) }
                val angle = m.groupValues[1].toFloatOrNull() ?: side ?: 180f
                val stopParts = if (side != null) parts.drop(1) else parts
                val stops = stopParts.mapNotNull { ThemeResolver.parseColor(it.trim().replace(STOP_PERCENT, "")) }
                if (stops.size >= 2) return ThemeBackground.LinearGradient(angle, stops.toIntArray(), null, fixedFallback)
            }
            RADIAL_FALLBACK.find(spec)?.let { m ->
                val stops = splitTopLevel(m.groupValues[1], ',').mapNotNull {
                    ThemeResolver.parseColor(it.trim().replace(STOP_POSITION, ""))
                }
                if (stops.size >= 2) return ThemeBackground.RadialGradient(stops.toIntArray(), fixedFallback)
            }
            (ThemeResolver.parseColor(spec) ?: lastColor(spec))?.let { return ThemeBackground.Solid(it) }
            return ThemeBackground.Solid(fallbackColor)
        }

        /**
         * Parses a `background` value; null when it holds no drawable layer.
         * Each layer is an image with its own position, size, repeat and attachment, in any order, and only the last has a color
         * (CSS Backgrounds 3, §2.10). One Vitro can't draw (a repeating or conic gradient, or a picture unless [allowImages]) is
         * left out, the others stay. With [strict] it rejects the whole value instead, as does a layer that has its own size or is `fixed`.
         */
        fun parse(spec: String?, strict: Boolean = false, allowImages: Boolean = false): CssBackground? {
            // Theme YAML can fold a long value over several lines: whitespace runs outside quotes are one space, as in CSS.
            val s = spec?.let(::collapseWhitespace).orEmpty()
            val lower = s.lowercase(Locale.ROOT)
            if ("gradient(" !in lower && (!allowImages || "url(" !in lower)) return null
            val parts = splitTopLevel(s, ',')
            val layers = ArrayList<Layer>()
            var color: Int? = null
            for ((i, raw) in parts.withIndex()) {
                val toks = splitTopLevel(raw.trim(), ' ')
                if (toks.isEmpty()) {
                    if (strict) return null
                    continue
                }
                val image = toks.firstOrNull { FN.matches(it) || (allowImages && ViewImageBackground.parseLayerUrl(it) != null) }
                val rest = ViewImageBackground.parseRest(toks.filter { it !== image }.joinToString(" "))
                val last = i == parts.lastIndex
                if (last) color = rest?.color ?: toks.firstNotNullOfOrNull(CssColors::parse)
                val layer = image?.let { layer(it, rest, allowImages) }
                if (layer != null && (last || rest?.color == null)) layers.add(layer)
                else if (strict && (image != null || rest?.color == null || !last)) return null
                if (strict && (rest == null || rest.fixed || layer?.tile != null)) return null
            }
            return if (layers.isEmpty()) null else CssBackground(layers, color)
        }

        /** The color a `background` ends in, whatever its images are. */
        fun lastColor(spec: String): Int? = splitTopLevel(splitTopLevel(collapseWhitespace(spec), ',').last().trim(), ' ').firstNotNullOfOrNull(CssColors::parse)

        /** Collapses runs of unquoted whitespace to single spaces while preserving spaces inside single/double quotes. */
        private fun collapseWhitespace(spec: String): String {
            val out = StringBuilder(spec.length)
            var quote = '\u0000'
            var escaped = false
            var pendingSpace = false
            for (c in spec) {
                if (quote != '\u0000') {
                    out.append(c)
                    if (escaped) escaped = false
                    else if (c == '\\') escaped = true
                    else if (c == quote) quote = '\u0000'
                    continue
                }
                if (c == '\'' || c == '\u0022') {
                    if (pendingSpace && out.isNotEmpty()) out.append(' ')
                    pendingSpace = false
                    quote = c
                    out.append(c)
                } else if (c.isWhitespace()) {
                    pendingSpace = true
                } else {
                    if (pendingSpace && out.isNotEmpty()) out.append(' ')
                    pendingSpace = false
                    out.append(c)
                }
            }
            return out.toString()
        }

        /** The gradient or picture [image] as [rest] places it, or null for one Vitro can't draw. */
        private fun layer(image: String, rest: ViewImageBackground.Companion.Rest?, allowImages: Boolean): Layer? {
            if (rest == null) return null
            if (allowImages) {
                ViewImageBackground.parseLayerUrl(image)?.let { url ->
                    val style = ViewImageBackground(
                        image = url,
                        fallbackColor = 0,
                        color = null,
                        size = rest.size,
                        alignX = rest.alignX,
                        alignY = rest.alignY,
                        repeatX = rest.repeatX,
                        repeatY = rest.repeatY,
                        opacity = 1f,
                        fixed = rest.fixed,
                    )
                    return Image(style, fixed = rest.fixed)
                }
            }
            val m = FN.matchEntire(image)?.takeIf { it.groupValues[1].isEmpty() } ?: return null
            val hasOffset = rest.alignX.hasGradientOffset || rest.alignY.hasGradientOffset
            val tileSize = (rest.size as? ViewImageBackground.Size.Explicit) ?: if (hasOffset) {
                ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Percent(1f), ViewImageBackground.Length.Percent(1f))
            } else {
                null
            }
            val tile = tileSize?.let { Tile(it, rest.alignX, rest.alignY, rest.repeatX, rest.repeatY) }
            val body = m.groupValues[3]
            return if (m.groupValues[2].equals("linear", true)) {
                linear(body)?.copy(tile = tile, fixed = rest.fixed)
            } else {
                radial(body)?.copy(tile = tile, fixed = rest.fixed)
            }
        }

        private fun linear(body: String): Linear? {
            val args = splitTopLevel(body, ',').map { it.trim() }
            if (args.isEmpty()) return null
            val first = args[0].lowercase(Locale.ROOT)
            val angle = when {
                first.endsWith("deg") -> first.removeSuffix("deg").trim().toFloatOrNull()
                first.endsWith("turn") -> first.removeSuffix("turn").trim().toFloatOrNull()?.times(360f)
                first.endsWith("rad") -> first.removeSuffix("rad").trim().toFloatOrNull()?.let { Math.toDegrees(it.toDouble()).toFloat() }
                first.startsWith("to ") -> sideAngle(first.removePrefix("to ").trim())
                else -> null
            }
            val stops = stops(if (angle != null) args.drop(1) else args) ?: return null
            return Linear(angle ?: 180f, stops, if (first.startsWith("to ")) corner(first.removePrefix("to ").trim()) else null)
        }

        /** A corner direction (`top right`) as (vertical, horizontal) signs; null for a side (`top`) or nothing. */
        private fun corner(side: String): Pair<Int, Int>? {
            val words = side.split(WHITESPACE).toSet()
            val v = when { "top" in words -> -1; "bottom" in words -> 1; else -> 0 }
            val hz = when { "left" in words -> -1; "right" in words -> 1; else -> 0 }
            return if (v != 0 && hz != 0) v to hz else null
        }

        private fun sideAngle(side: String): Float? {
            val words = side.split(WHITESPACE).toSet()
            val v = when { "top" in words -> -1; "bottom" in words -> 1; else -> 0 }
            val hz = when { "left" in words -> -1; "right" in words -> 1; else -> 0 }
            return when {
                v == 0 && hz == 0 -> null
                v == -1 && hz == 0 -> 0f
                v == 0 && hz == 1 -> 90f
                v == 1 && hz == 0 -> 180f
                v == 0 && hz == -1 -> 270f
                v == -1 && hz == 1 -> 45f
                v == 1 && hz == 1 -> 135f
                v == 1 && hz == -1 -> 225f
                else -> 315f
            }
        }

        private fun radial(body: String): Radial? {
            val args = splitTopLevel(body, ',').map { it.trim() }
            if (args.isEmpty()) return null
            val head = args[0].lowercase(Locale.ROOT)
            // The first argument is a color stop when it starts with a color, functional ones (`rgba(0, 0, 0, .5) 10%`)
            // included, so split it outside parentheses.
            val firstToken = splitTopLevel(head, ' ').firstOrNull()?.trim().orEmpty()
            val isShape = CssColors.parse(head) == null && CssColors.parse(firstToken) == null
            var circle = false
            var extent = "farthest-corner"
            var sx: Float? = null
            var sy: Float? = null
            var sxPct = false
            var syPct = false
            var px = Length(50f, true)
            var py = Length(50f, true)
            if (isShape) {
                val shapePart = head.substringBefore(" at ").let { if (head.startsWith("at ")) "" else it }.trim()
                val posPart = if (head.startsWith("at ")) head.removePrefix("at ") else head.substringAfter(" at ", "")
                val sizes = ArrayList<Pair<Float, Boolean>>()
                for (tok in shapePart.split(WHITESPACE).filter { it.isNotEmpty() }) {
                    when (tok) {
                        "circle" -> circle = true
                        "ellipse" -> circle = false
                        "closest-side", "closest-corner", "farthest-side", "farthest-corner" -> extent = tok
                        else -> LEN.find(tok)?.let { m ->
                            sizes += (m.groupValues[1].toFloatOrNull() ?: return null) to (m.groupValues[2] == "%")
                        } ?: return null
                    }
                }
                if (sizes.isNotEmpty()) {
                    sx = sizes[0].first; sxPct = sizes[0].second
                    if (sizes.size > 1) { sy = sizes[1].first; syPct = sizes[1].second } else circle = true
                }
                if (posPart.isNotBlank()) position(posPart.trim())?.let { (x, y) -> px = x; py = y } ?: return null
            }
            val stops = stops(if (isShape) args.drop(1) else args) ?: return null
            return Radial(circle, extent, sx, sy, sxPct, syPct, px, py, stops)
        }

        /** `at` positions: one or two of `left|center|right|top|bottom|<length>`. */
        private fun position(s: String): Pair<Length, Length>? {
            val toks = s.split(WHITESPACE)
            fun kw(t: String): Length? = when (t) {
                "left", "top" -> Length(0f, true)
                "center" -> Length(50f, true)
                "right", "bottom" -> Length(100f, true)
                else -> LEN.matchEntire(t)?.let { m -> m.groupValues[1].toFloatOrNull()?.let { Length(it, m.groupValues[2] == "%") } }
            }
            // The edge-offset forms (`right 20px bottom 30px`, valid CSS) aren't placed yet: the gradient is rejected,
            // not misplaced.
            if (toks.size > 2) return null
            if (toks.size == 1) {
                val t = toks[0]
                return when (t) {
                    "top", "bottom" -> Length(50f, true) to kw(t)!!
                    else -> (kw(t) ?: return null) to Length(50f, true)
                }
            }
            var a = toks[0]
            var b = toks[1]
            if (a == "top" || a == "bottom" || b == "left" || b == "right") { val t = a; a = b; b = t }
            return (kw(a) ?: return null) to (kw(b) ?: return null)
        }

        private fun stops(args: List<String>): List<Stop>? {
            val out = ArrayList<Stop>()
            // Transition hints (`#000 0%, 20%, #fff`): where between two stops their mix sits, by index into [out].
            val hints = ArrayList<Pair<Int, Stop>>()
            for (a in args) {
                val toks = splitTopLevel(a.trim(), ' ').map { it.trim() }.filter { it.isNotEmpty() }
                if (toks.isEmpty()) continue
                val color = CssColors.parse(toks[0]) ?: run {
                    // A bare position is a transition hint: it needs a stop on each side and no other token.
                    val m = LEN.matchEntire(toks[0]) ?: return null
                    if (toks.size != 1 || out.isEmpty()) return null
                    val v = m.groupValues[1].toFloatOrNull() ?: return null
                    hints += out.size to (if (m.groupValues[2] == "px") Stop(0, null, v) else Stop(0, v / 100f, null))
                    null
                } ?: continue
                // At most two positions, each a length or percentage: anything else (`#fff bogus`) makes the browser
                // drop the declaration, so an earlier valid background stays.
                if (toks.size > 3) return null
                val positions = toks.drop(1).map { t ->
                    LEN.matchEntire(t)?.let { m -> m.groupValues[1].toFloatOrNull()?.let { v -> if (m.groupValues[2] == "px") Stop(color, null, v) else Stop(color, v / 100f, null) } }
                        ?: return null
                }
                if (positions.isEmpty()) out += Stop(color, null, null) else out += positions
            }
            // A hint after the last stop (or two in a row) is invalid: the browser drops the declaration.
            if (hints.any { (at, _) -> at >= out.size } || hints.map { it.first }.toSet().size != hints.size) return null
            // Each hint becomes a stop of the two colors' mix at its position: the midpoint lands where the hint puts
            // it, the curve on each side approximated by a straight run.
            for ((at, h) in hints.asReversed()) out.add(at, h.copy(color = mix(out[at - 1].color, out[at].color)))
            // A gradient needs two stops; with fewer the browser drops the whole declaration.
            return if (out.size >= 2) out else null
        }

        /** The color halfway from [a] to [b], premultiplied as the browser interpolates (alpha weighs the channels). */
        private fun mix(a: Int, b: Int): Int {
            val aa = a ushr 24
            val ba = b ushr 24
            val alpha = (aa + ba) / 2
            if (alpha == 0) return ((((a shr 16 and 0xFF) + (b shr 16 and 0xFF)) / 2) shl 16) or
                ((((a shr 8 and 0xFF) + (b shr 8 and 0xFF)) / 2) shl 8) or (((a and 0xFF) + (b and 0xFF)) / 2)
            fun ch(shift: Int) = (((a shr shift and 0xFF) * aa + (b shr shift and 0xFF) * ba) / (aa + ba)).coerceIn(0, 255)
            return (alpha shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        /**
         * Stop positions as fractions of [rayLength] (CSS px times [scale] for `px` stops): missing ones spread
         * evenly, each at least the one before. A fully transparent stop takes its neighbors' color at alpha 0, as
         * the browser's premultiplied interpolation shows it (no dark fringe).
         */
        internal fun resolveStops(stops: List<Stop>, rayLength: Float, scale: Float): Pair<IntArray, FloatArray>? {
            if (stops.isEmpty() || rayLength <= 0f) return null
            val pos = FloatArray(stops.size) { i -> stops[i].pos ?: stops[i].px?.let { it * scale / rayLength } ?: Float.NaN }
            if (pos[0].isNaN()) pos[0] = 0f
            if (pos[pos.lastIndex].isNaN()) pos[pos.lastIndex] = 1f
            // CSS: an explicit position under an earlier one is raised to it first; the missing ones then spread
            // evenly between their corrected neighbors.
            var floor = Float.NEGATIVE_INFINITY
            for (k in pos.indices) if (!pos[k].isNaN()) { if (pos[k] < floor) pos[k] = floor; floor = pos[k] }
            var i = 1
            while (i < pos.size) {
                if (pos[i].isNaN()) {
                    var j = i
                    while (pos[j].isNaN()) j++
                    val a = pos[i - 1]
                    val b = pos[j]
                    for (k in i until j) pos[k] = a + (b - a) * (k - i + 1) / (j - i + 1)
                    i = j
                }
                i++
            }
            for (k in 1 until pos.size) if (pos[k] < pos[k - 1]) pos[k] = pos[k - 1]
            val colors = ArrayList<Int>()
            val positions = ArrayList<Float>()
            for ((k, s) in stops.withIndex()) {
                val c = s.color
                if (c ushr 24 == 0) {
                    val prev = stops.getOrNull(k - 1)?.color?.takeIf { it ushr 24 != 0 }
                    val next = stops.getOrNull(k + 1)?.color?.takeIf { it ushr 24 != 0 }
                    val left = (prev ?: next ?: c) and 0xFFFFFF
                    val right = (next ?: prev ?: c) and 0xFFFFFF
                    colors += left; positions += pos[k]
                    if (right != left) { colors += right; positions += pos[k] }
                } else {
                    colors += c; positions += pos[k]
                }
            }
            return colors.toIntArray() to positions.toFloatArray()
        }

        /** Splits [s] at [sep] outside parentheses and quotes. */
        fun splitTopLevel(s: String, sep: Char): List<String> {
            val out = ArrayList<String>()
            var depth = 0
            var quote = '\u0000'
            val cur = StringBuilder()
            for (ch in s) {
                if (quote != '\u0000') {
                    cur.append(ch)
                    if (ch == quote) quote = '\u0000'
                    continue
                }
                when {
                    ch == '\'' || ch == '\u0022' -> { quote = ch; cur.append(ch) }
                    ch == '(' -> { depth++; cur.append(ch) }
                    ch == ')' -> { if (depth > 0) depth--; cur.append(ch) }
                    ch == sep && depth == 0 -> { out += cur.toString(); cur.setLength(0) }
                    else -> cur.append(ch)
                }
            }
            out += cur.toString()
            return if (sep == ' ') out.filter { it.isNotBlank() } else out
        }
    }
}

/**
 * A theme's `--ha-card-background` as gradients (#4297), or null when it's a color, or holds something Vitro doesn't draw (a
 * picture, a gradient placed or sized or repeated): the cards then keep the color. A theme's own card_mod background wins.
 */
internal fun themeCardLayers(background: String?, cardMod: CardModStyle): CssBackground? =
    if (cardMod.backgroundColor != null || cardMod.backgroundGradient != null || cardMod.backgroundLayers != null) null
    else CssBackground.parse(background, strict = true)
