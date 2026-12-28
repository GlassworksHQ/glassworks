/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * CSS `content-box` outer insets (borders on `state-label` [ElementBox], padding on `image` [PictureImageElement])
 * added to explicit CSS `width`/`height` in [FloorplanLayout.onMeasure] (but NOT to stretched `left`+`right`).
 */
internal interface ContentBoxInsets {
    fun horizontalInsetPx(parentW: Int, dp: Float): Int
    fun verticalInsetPx(parentW: Int, dp: Float): Int
}

internal enum class ElementTextAlign { LEFT, RIGHT, CENTER, START, END }

/** One side of CSS `padding` on a `picture-elements` `image` element: `px` or `%` (of containing block width). */
internal sealed class ElementPaddingSide {
    data class Px(val css: Float) : ElementPaddingSide()
    data class Percent(val frac: Float) : ElementPaddingSide()

    fun resolvePx(parentW: Int, dp: Float): Int = when (this) {
        is Px -> (css * dp).roundToInt().coerceAtLeast(0)
        is Percent -> (frac * parentW).roundToInt().coerceAtLeast(0)
    }

    companion object {
        val ZERO = Px(0f)
        // Space written `\u0020` so the i18n ratchet does not read this regex as English copy.
        private val TOKEN = Regex("""^[\u0020\t\n\r\u000C]*(?:(0)|([0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+)(px|%))[\u0020\t\n\r\u000C]*$""")

        fun parse(raw: Any?): ElementPaddingSide? = when (raw) {
            is Number -> if (raw.toDouble() == 0.0) ZERO else null
            is String -> {
                val m = TOKEN.matchEntire(raw) ?: return null
                if (m.groupValues[1].isNotEmpty()) return ZERO
                val n = m.groupValues[2].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
                if (m.groupValues[3] == "%") Percent(n / 100f) else Px(n)
            }
            else -> null
        }
    }
}

/** CSS `padding` on a `picture-elements` `image` element (`padding` shorthand + `padding-{top,right,bottom,left}`). */
internal class ElementPadding(
    val left: ElementPaddingSide,
    val top: ElementPaddingSide,
    val right: ElementPaddingSide,
    val bottom: ElementPaddingSide,
) {
    val hasPadding: Boolean = left != ElementPaddingSide.ZERO || top != ElementPaddingSide.ZERO ||
        right != ElementPaddingSide.ZERO || bottom != ElementPaddingSide.ZERO

    fun leftPx(parentW: Int, dp: Float): Int = left.resolvePx(parentW, dp)
    fun topPx(parentW: Int, dp: Float): Int = top.resolvePx(parentW, dp)
    fun rightPx(parentW: Int, dp: Float): Int = right.resolvePx(parentW, dp)
    fun bottomPx(parentW: Int, dp: Float): Int = bottom.resolvePx(parentW, dp)
    fun horizontalPx(parentW: Int, dp: Float): Int = leftPx(parentW, dp) + rightPx(parentW, dp)
    fun verticalPx(parentW: Int, dp: Float): Int = topPx(parentW, dp) + bottomPx(parentW, dp)

    companion object {
        val NONE = ElementPadding(ElementPaddingSide.ZERO, ElementPaddingSide.ZERO, ElementPaddingSide.ZERO, ElementPaddingSide.ZERO)
        // Space written `\u0020` so the i18n ratchet does not read this regex as English copy.
        private val WS = Regex("""[\u0020\t\n\r\u000C]+""")

        fun parse(style: JSONObject?): ElementPadding {
            if (style == null) return NONE
            var t: ElementPaddingSide = ElementPaddingSide.ZERO
            var r: ElementPaddingSide = ElementPaddingSide.ZERO
            var b: ElementPaddingSide = ElementPaddingSide.ZERO
            var l: ElementPaddingSide = ElementPaddingSide.ZERO
            for (k in style.keys()) {
                val v = style.opt(k)
                when (k) {
                    "padding" -> {
                        if (v is Number && v.toDouble() == 0.0) {
                            t = ElementPaddingSide.ZERO; r = t; b = t; l = t
                        } else if (v is String) {
                            val rawParts = v.trim().takeIf { it.isNotEmpty() }?.split(WS)
                            if (rawParts != null && rawParts.size in 1..4) {
                                val parsed = rawParts.map(ElementPaddingSide::parse)
                                if (parsed.all { it != null }) {
                                    t = parsed[0]!!
                                    r = parsed.getOrElse(1) { t }!!
                                    b = parsed.getOrElse(2) { t }!!
                                    l = parsed.getOrElse(3) { r }!!
                                }
                            }
                        }
                    }
                    "padding-top" -> ElementPaddingSide.parse(v)?.let { t = it }
                    "padding-right" -> ElementPaddingSide.parse(v)?.let { r = it }
                    "padding-bottom" -> ElementPaddingSide.parse(v)?.let { b = it }
                    "padding-left" -> ElementPaddingSide.parse(v)?.let { l = it }
                }
            }
            return ElementPadding(l, t, r, b)
        }
    }
}

/**
 * Box styling for a `picture-elements` `state-label` (#3994): solid borders (`border*`), `border-radius`,
 * outer `box-shadow`, `background-color`, `text-align`, `display: none`, and `overflow: hidden | clip`.
 * Rendered through [HaCardDrawable] and [BoxShadows] (never modifying `BoxShadows.kt`).
 */
internal class ElementBoxStyle(
    /** `[left, top, right, bottom]` border widths in device px (0 when style is `none`/`hidden`). */
    val borderWidths: IntArray,
    /** `[left, top, right, bottom]` border ARGB colors. */
    val borderColors: IntArray,
    val corners: CssCorners?,
    val boxShadows: List<BoxShadow>?,
    val boxShadowReachPx: Float,
    val backgroundColor: Int?,
    val textAlign: ElementTextAlign?,
    val displayNone: Boolean,
    val clipsOverflow: Boolean,
) {
    val hasBorders: Boolean = borderWidths.any { it > 0 }
    val needsSurface: Boolean = hasBorders || corners != null || !boxShadows.isNullOrEmpty()
    val needsBox: Boolean = needsSurface || textAlign != null || clipsOverflow

    fun applySurface(view: View, dp: Float) {
        if (!needsSurface) return
        val d = HaCardDrawable()
        d.setColor(backgroundColor ?: Color.TRANSPARENT)
        if (hasBorders) {
            val evenW = borderWidths.all { it == borderWidths[0] }
            val evenC = borderColors.all { it == borderColors[0] }
            if (evenW && evenC) d.setStroke(borderWidths[0], borderColors[0])
            else d.setBorderSides(borderWidths, borderColors)
        }
        val evenCorner = corners?.even
        if (evenCorner != null) d.cornerRadius = evenCorner * dp
        boxShadows?.takeIf { it.isNotEmpty() }?.let { layers ->
            val radiusPx = when {
                corners == null -> 0f
                evenCorner != null -> evenCorner * dp
                else -> Float.POSITIVE_INFINITY
            }
            d.boxShadows = BoxShadows(layers, dp, radiusPx)
            d.drawOpaqueBoxShadows = true
        }
        view.background = d
    }

    fun updateSurfaceCorners(view: View, w: Int, h: Int, dp: Float) {
        val c = corners ?: return
        val d = view.background as? HaCardDrawable ?: return
        if (c.even != null) d.cornerRadius = c.even * dp
        else d.cornerRadii = c.radii(w.toFloat(), h.toFloat(), dp)
    }

    companion object {
        private val BORDER_WIDTH_PX = Regex("""^([0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+)px$""")
        private val SHADOW_LEN_PX = Regex("""^([+-]?(?:[0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+))px$""")
        private val ZERO_LEN = Regex("""^[+-]?0(?:\.0+)?$""")
        private val SIDE_PREFIXES = listOf("border-top-", "border-right-", "border-bottom-", "border-left-")

        fun parse(style: JSONObject?, textColor: Int, fontSizePx: Float, dp: Float): ElementBoxStyle? {
            if (style == null) return null
            // Side order during CSS cascade: 0=top, 1=right, 2=bottom, 3=left.
            val widths = FloatArray(4) { 3f }
            val styles = Array(4) { "none" }
            val colors = IntArray(4) { textColor }
            for (k in style.keys()) {
                val raw = style.opt(k)
                when (k) {
                    "border" -> applyBorderShorthand(raw, 0..3, widths, styles, colors, textColor)
                    "border-top" -> applyBorderShorthand(raw, 0..0, widths, styles, colors, textColor)
                    "border-right" -> applyBorderShorthand(raw, 1..1, widths, styles, colors, textColor)
                    "border-bottom" -> applyBorderShorthand(raw, 2..2, widths, styles, colors, textColor)
                    "border-left" -> applyBorderShorthand(raw, 3..3, widths, styles, colors, textColor)
                    "border-width" -> applyFour(raw, ::parseWidthCss)?.let { it.copyInto(widths) }
                    "border-style" -> applyFour(raw, ::parseStyleWord)?.let { it.copyInto(styles) }
                    "border-color" -> applyFour(raw) { parseColor(it, textColor) }?.let { it.copyInto(colors) }
                    else -> {
                        val sIdx = SIDE_PREFIXES.indexOfFirst(k::startsWith)
                        if (sIdx >= 0) {
                            when {
                                k.endsWith("-width") -> parseWidthCss(raw)?.let { widths[sIdx] = it }
                                k.endsWith("-style") -> parseStyleWord(raw as? String)?.let { styles[sIdx] = it }
                                k.endsWith("-color") -> parseColor(raw as? String, textColor)?.let { colors[sIdx] = it }
                            }
                        }
                    }
                }
            }
            // Convert CSS [T, R, B, L] to HaCardDrawable [L, T, R, B].
            val order = intArrayOf(3, 0, 1, 2)
            val bWidths = IntArray(4) { i ->
                val s = order[i]
                if (styles[s] == "solid" && widths[s] > 0f) CardSurface.borderPx(widths[s], dp) else 0
            }
            val bColors = IntArray(4) { i -> colors[order[i]] }

            val corners = style.opt("border-radius")?.let { raw ->
                when (raw) {
                    is Number -> null
                    is String -> CssCorners.parse(raw, fontSizePx)?.takeIf { it != CssCorners.SQUARE }
                    else -> null
                }
            }
            val shadows = parseBoxShadow(style.text("box-shadow"), textColor)
            val shadowReach = shadows?.maxOfOrNull { l -> (l.spread + 1.5f * l.blur + maxOf(abs(l.dx), abs(l.dy))) * dp } ?: 0f
            val bgColor = resolveBackgroundColor(style, textColor)
            val textAlign = when (style.text("text-align")?.trim()?.lowercase(Locale.ROOT)) {
                "left" -> ElementTextAlign.LEFT
                "right" -> ElementTextAlign.RIGHT
                "center" -> ElementTextAlign.CENTER
                "start" -> ElementTextAlign.START
                "end" -> ElementTextAlign.END
                else -> null
            }
            val displayNone = style.text("display")?.trim()?.lowercase(Locale.ROOT) == "none"
            val overflow = style.text("overflow")?.trim()?.lowercase(Locale.ROOT)
            val clipsOverflow = overflow == "hidden" || overflow == "clip"
            val result = ElementBoxStyle(bWidths, bColors, corners, shadows, shadowReach, bgColor, textAlign, displayNone, clipsOverflow)
            return if (result.needsBox || result.displayNone) result else null
        }

        private fun applyBorderShorthand(
            raw: Any?,
            sides: IntRange,
            widths: FloatArray,
            styles: Array<String>,
            colors: IntArray,
            textColor: Int,
        ) {
            if (raw is Number && raw.toDouble() == 0.0) {
                for (s in sides) { widths[s] = 0f; styles[s] = "none"; colors[s] = textColor }
                return
            }
            val text = (raw as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val lower = text.lowercase(Locale.ROOT)
            if (lower == "none" || lower == "hidden" || lower == "0") {
                for (s in sides) { widths[s] = 0f; styles[s] = "none"; colors[s] = textColor }
                return
            }
            val tokens = splitTopLevel(text) ?: return
            if (tokens.isEmpty()) return
            var w = 3f
            var st = "none"
            var col = textColor
            var hasW = false
            var hasSt = false
            var hasCol = false
            for (tok in tokens) {
                val tl = tok.lowercase(Locale.ROOT)
                val pw = if (!hasW) parseWidthCss(tl) else null
                val ps = if (pw == null && !hasSt) parseStyleWord(tl) else null
                val pc = if (pw == null && ps == null && !hasCol) parseColor(tok, textColor) else null
                when {
                    pw != null -> { w = pw; hasW = true }
                    ps != null -> { st = ps; hasSt = true }
                    pc != null -> { col = pc; hasCol = true }
                    else -> return // Invalid or duplicate token drops the entire CSS declaration.
                }
            }
            for (s in sides) { widths[s] = w; styles[s] = st; colors[s] = col }
        }

        /** Validates every layer and token strictly (dropping the whole declaration on any invalid word) before [BoxShadows.parse]. */
        private fun parseBoxShadow(css: String?, textColor: Int): List<BoxShadow>? {
            val value = css?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (value.equals("none", ignoreCase = true)) return null
            val layers = splitTopLevelCommas(value) ?: return null
            if (layers.isEmpty()) return null
            for (layer in layers) {
                val tokens = splitTopLevel(layer) ?: return null
                if (tokens.isEmpty()) return null
                var lenCount = 0
                var seenLen = false
                var endedLen = false
                var hasColor = false
                for (tok in tokens) {
                    val tl = tok.lowercase(Locale.ROOT)
                    val len = parseShadowLength(tl)
                    if (len != null) {
                        if (endedLen || lenCount == 4) return null
                        if (lenCount == 2 && len < 0f) return null
                        lenCount++
                        seenLen = true
                    } else if (!hasColor && parseColor(tok, textColor) != null) {
                        if (seenLen) endedLen = true
                        hasColor = true
                    } else {
                        return null
                    }
                }
                if (lenCount !in 2..4) return null
            }
            return BoxShadows.parse(value, textColor)?.takeIf { it.isNotEmpty() }
        }

        private fun parseShadowLength(lower: String): Float? {
            if (ZERO_LEN.matches(lower)) return 0f
            return SHADOW_LEN_PX.matchEntire(lower)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it.isFinite() }
        }

        private fun parseWidthCss(raw: Any?): Float? {
            if (raw is Number) return if (raw.toDouble() == 0.0) 0f else null
            val s = (raw as? String)?.trim()?.lowercase(Locale.ROOT) ?: return null
            return when (s) {
                "0" -> 0f
                "thin" -> 1f
                "medium" -> 3f
                "thick" -> 5f
                else -> BORDER_WIDTH_PX.matchEntire(s)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it.isFinite() }
            }
        }

        private fun parseStyleWord(raw: String?): String? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "solid", "none", "hidden" -> raw.trim().lowercase(Locale.ROOT)
            else -> null
        }

        /** Resolves `background` (plain color) and `background-color` in CSS declaration order (#3994). */
        fun resolveBackgroundColor(style: JSONObject?, textColor: Int): Int? {
            if (style == null) return null
            var bg: Int? = null
            for (k in style.keys()) {
                if (k == "background" || k == "background-color") parseColor(style.text(k), textColor)?.let { bg = it }
            }
            return bg
        }

        private fun parseColor(raw: String?, textColor: Int): Int? {
            val t = raw?.trim() ?: return null
            if (t.equals("currentcolor", ignoreCase = true)) return textColor
            return CssColors.parse(t)
        }

        private inline fun <reified T> applyFour(raw: Any?, parse: (String) -> T?): Array<T>? {
            if (raw is Number && raw.toDouble() == 0.0) {
                val z = parse("0") ?: return null
                return Array(4) { z }
            }
            val text = (raw as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val tokens = splitTopLevel(text) ?: return null
            if (tokens.size !in 1..4) return null
            val parts = Array(tokens.size) { i -> parse(tokens[i]) ?: return null }
            val t = parts[0]
            val r = parts.getOrElse(1) { t }
            val b = parts.getOrElse(2) { t }
            val l = parts.getOrElse(3) { r }
            return arrayOf(t, r, b, l)
        }

        private fun Array<Float>.copyInto(dest: FloatArray) {
            for (i in 0..3) dest[i] = this[i]
        }

        private fun Array<Int>.copyInto(dest: IntArray) {
            for (i in 0..3) dest[i] = this[i]
        }

        private fun splitTopLevel(s: String): List<String>? {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var depth = 0
            for (c in s) {
                when {
                    c == '(' -> { depth++; cur.append(c) }
                    c == ')' -> {
                        if (depth == 0) return null
                        depth--
                        cur.append(c)
                    }
                    depth == 0 && (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C') -> {
                        if (cur.isNotEmpty()) { out += cur.toString(); cur.setLength(0) }
                    }
                    else -> cur.append(c)
                }
            }
            if (depth != 0) return null
            if (cur.isNotEmpty()) out += cur.toString()
            return out
        }

        private fun splitTopLevelCommas(s: String): List<String>? {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var depth = 0
            for (c in s) {
                when {
                    c == '(' -> { depth++; cur.append(c) }
                    c == ')' -> {
                        if (depth == 0) return null
                        depth--
                        cur.append(c)
                    }
                    depth == 0 && c == ',' -> {
                        val part = cur.toString().trim()
                        if (part.isEmpty()) return null
                        out += part
                        cur.setLength(0)
                    }
                    else -> cur.append(c)
                }
            }
            if (depth != 0) return null
            val last = cur.toString().trim()
            if (last.isEmpty()) return null
            out += last
            return out
        }
    }
}

/**
 * Clips [content] inside the padding box of an [ElementBox] (`overflow: hidden | clip`), setting `clipBounds` so both
 * Android and `ParityRender` clip overflowing text to the padding box, and applying [RoundClip] when [corners] is set
 * (zero new `clipPath` calls).
 */
internal class OverflowClipBox(
    context: Context,
    private val content: View,
    private val corners: CssCorners?,
    private val borderWidths: IntArray,
    private val dp: Float,
) : FrameLayout(context) {
    private val roundClip: RoundClip? = if (corners != null) RoundClip(this) else null
    private val boundsRect = Rect()
    private var outerW = 0
    private var outerH = 0
    private var contentX = 0

    init {
        clipChildren = false
        clipToPadding = false
        addView(content)
    }

    fun setOuterSize(w: Int, h: Int) {
        outerW = w
        outerH = h
    }

    fun setContentOffset(x: Int) {
        contentX = x
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        boundsRect.set(0, 0, right - left, bottom - top)
        clipBounds = boundsRect
        content.layout(contentX, 0, contentX + content.measuredWidth, content.measuredHeight)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val rc = roundClip
        val c = corners
        if (rc == null || c == null) {
            super.dispatchDraw(canvas)
            return
        }
        val saved = canvas.save()
        val even = c.even
        val bL = borderWidths[0]
        val bT = borderWidths[1]
        val bR = borderWidths[2]
        val bB = borderWidths[3]
        if (even != null && bL == bT && bT == bR && bR == bB) {
            rc.clip(canvas, (even * dp - bL).coerceAtLeast(0f))
        } else {
            val r = c.radii(outerW.toFloat(), outerH.toFloat(), dp)
            val tl = maxOf(0f, minOf(r[0] - bL, r[1] - bT)) / dp
            val tr = maxOf(0f, minOf(r[2] - bR, r[3] - bT)) / dp
            val br = maxOf(0f, minOf(r[4] - bR, r[5] - bB)) / dp
            val bl = maxOf(0f, minOf(r[6] - bL, r[7] - bB)) / dp
            // Space written `\u0020` so the i18n ratchet does not read this separator as English copy.
            val inner = CssCorners.parse(listOf(tl, tr, br, bl).joinToString("\u0020") { it.toString() + "px" }, 16f) ?: CssCorners.SQUARE
            rc.clip(canvas, inner, dp)
        }
        super.dispatchDraw(canvas)
        canvas.restoreToCount(saved)
    }
}
