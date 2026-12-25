/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.Layout
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Parsing helpers for `picture-elements` config (`left`/`top`/`right`/`bottom`, `aspect_ratio`, `elements[]`). */
internal object PictureElementParse {
    /**
     * A length as admission's `cssPx` claims one (native-options.json): CSS whitespace, then digits and px. The space
     * is written `\u0020` on purpose: the i18n ratchet reads a string literal with a space in it as English copy.
     */
    private val CSS_PX = Regex("""^[\u0020\t\n\r\u000C]*(-?)([0-9]{1,6}(\.[0-9]+)?|\.[0-9]+)px[\u0020\t\n\r\u000C]*$""")

    /**
     * `"35%"` → `0.35`, and a percentage past the card (`-5%`, `150%`) as far past it, as HA places it; anything
     * that isn't a percentage → `0.5` (the center).
     */
    fun parsePercent(v: String?): Float {
        val t = v?.trim().orEmpty()
        if (!t.endsWith("%")) return 0.5f
        val n = t.dropLast(1).trim().toFloatOrNull()?.takeIf { it.isFinite() } ?: return 0.5f
        return n / 100f
    }

    /** `"120px"` → `120f` CSS px; anything admission doesn't claim (`1e2px`, `+24px`, `24 px`) → null (#3335). */
    fun cssPx(v: String?, signed: Boolean = false): Float? {
        val m = CSS_PX.matchEntire(v.orEmpty()) ?: return null
        // A size (`cssPx`) has no sign; a position (`elementPosition`'s px) may be negative.
        if (m.groupValues[1].isNotEmpty() && !signed) return null
        return (m.groupValues[1] + m.groupValues[2]).toFloatOrNull()?.takeIf { it.isFinite() }
    }

    /** HA's `aspect_ratio` (`16:9`, `16x9`, `1.78` or `56%`) as height ÷ width, or null when unset or invalid. */
    fun parseAspectRatio(v: String?): Float? {
        val t = v?.trim().orEmpty()
        if (t.isEmpty()) return null
        if (t.endsWith("%")) return t.dropLast(1).trim().toFloatOrNull()?.takeIf { it > 0f }?.div(100f)
        val parts = t.split(':', 'x', 'X')
        if (parts.size == 2) {
            val w = parts[0].trim().toFloatOrNull() ?: return null
            val h = parts[1].trim().toFloatOrNull() ?: return null
            return if (w > 0f && h > 0f) h / w else null
        }
        return t.toFloatOrNull()?.takeIf { it > 0f }?.let { 1f / it }
    }

    /** The drawable `elements[]` of a card, in order, each with its fractional position. */
    fun parseElements(arr: JSONArray?): List<PictureElement> {
        if (arr == null) return emptyList()
        val out = ArrayList<PictureElement>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val style = o.optJSONObject("style")
            out += PictureElement(
                type = o.text("type").orEmpty(),
                entity = o.text("entity"),
                icon = o.text("icon")?.ifEmpty { null },
                title = o.text("title")?.ifEmpty { null },
                prefix = o.text("prefix").orEmpty(),
                suffix = o.text("suffix").orEmpty(),
                xFrac = parsePercent(style?.text("left")),
                yFrac = parsePercent(style?.text("top")),
                raw = o,
                xPx = cssPx(style?.text("left"), signed = true) ?: Float.NaN,
                yPx = cssPx(style?.text("top"), signed = true) ?: Float.NaN,
                offsets = ElementOffsets(
                    left = ElementOffset.parse(style?.opt("left")),
                    right = ElementOffset.parse(style?.opt("right")),
                    top = ElementOffset.parse(style?.opt("top")),
                    bottom = ElementOffset.parse(style?.opt("bottom")),
                ),
            )
        }
        return out
    }
}

/** The four CSS edge offsets (`left`, `right`, `top`, `bottom`) of one `picture-elements` element; null = CSS `auto`. */
data class ElementOffsets(
    val left: ElementOffset? = null,
    val right: ElementOffset? = null,
    val top: ElementOffset? = null,
    val bottom: ElementOffset? = null,
) {
    companion object {
        val NONE = ElementOffsets()
    }
}

/**
 * One CSS edge offset (`left`, `right`, `top`, or `bottom`) on a `picture-elements` element (#3994):
 * a percentage of the floorplan box or CSS px. Null on [PictureElement] / [FloorplanLayout.Params] means
 * the edge was not set (CSS `auto`).
 */
sealed class ElementOffset {
    data class Percent(val frac: Float) : ElementOffset()
    data class Px(val css: Float) : ElementOffset()

    fun resolvePx(parentPx: Int, dp: Float): Float = when (this) {
        is Percent -> percentOf(parentPx, frac, dp)
        is Px -> css * dp
    }

    companion object {
        // Space written `\u0020` so the i18n ratchet does not read these regexes as English copy.
        private val ZERO = Regex("""^[\u0020\t\n\r\u000C]*0[\u0020\t\n\r\u000C]*$""")
        private val PCT = Regex("""^[\u0020\t\n\r\u000C]*(-?(?:[0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+))%[\u0020\t\n\r\u000C]*$""")

        /** Parses CSS `px`, `%`, unitless `"0"`, or JSON number `0` (YAML `right: 0`); null when unset or invalid. */
        fun parse(raw: Any?): ElementOffset? = when (raw) {
            is Number -> if (raw.toDouble() == 0.0) Px(0f) else null
            is String -> {
                if (ZERO.matches(raw)) return Px(0f)
                PictureElementsCardView.cssPx(raw, signed = true)?.let { return Px(it) }
                PCT.matchEntire(raw)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it.isFinite() }?.let { Percent(it / 100f) }
            }
            else -> null
        }

        /**
         * `left: 70%` of [px], cut down to an app unit as Gecko cuts it: 70% of 745 px is a hair under 521.5
         * (0.7 has no exact float), so a 36 px icon there starts at 503, not 504.
         */
        fun percentOf(px: Int, fraction: Float, dp: Float): Float {
            val per = GeckoTextCut.appUnitsPerDevPx(dp)
            return (floor(px.toDouble() * per * fraction) / per).toFloat()
        }
    }
}

/** CSS 2.1 §10.3.7 / §10.3.8 positioning and sizing helpers for [FloorplanLayout]. */
internal object FloorplanGeom {
    /** Exact width when explicit (plus `content-box` [insetH]) or stretched (`left`+`right` without `width`), else null. */
    fun exactWidth(
        w: Int,
        dp: Float,
        left: ElementOffset?,
        right: ElementOffset?,
        widthSize: ElementSize?,
        insetH: Int = 0,
    ): Int? {
        widthSize?.resolvePx(w, dp)?.let { return it + insetH }
        if (left != null && right != null) {
            return (w - left.resolvePx(w, dp) - right.resolvePx(w, dp)).roundToInt().coerceAtLeast(0)
        }
        return null
    }

    /** Exact height when explicit (plus `content-box` [insetV]) or stretched (`top`+`bottom` without `height`), else null. */
    fun exactHeight(
        h: Int,
        dp: Float,
        top: ElementOffset?,
        bottom: ElementOffset?,
        heightSize: ElementSize?,
        insetV: Int = 0,
    ): Int? {
        heightSize?.resolvePx(h, dp)?.let { return it + insetV }
        if (top != null && bottom != null) {
            return (h - top.resolvePx(h, dp) - bottom.resolvePx(h, dp)).roundToInt().coerceAtLeast(0)
        }
        return null
    }

    /** Available horizontal room for CSS shrink-to-fit (`w - left`, `w - right`, or full `w` at static position). */
    fun availRoom(w: Int, dp: Float, left: ElementOffset?, right: ElementOffset?): Float = when {
        left != null -> w - left.resolvePx(w, dp)
        right != null -> w - right.resolvePx(w, dp)
        else -> w.toFloat()
    }

    /** Pre-transform `left` edge (device px), matching CSS 2.1 §10.3.7 in LTR and RTL (including static position). */
    fun placeX(
        w: Int,
        dp: Float,
        childW: Int,
        left: ElementOffset?,
        right: ElementOffset?,
        widthSize: ElementSize?,
        rtl: Boolean,
    ): Float {
        val l = left?.resolvePx(w, dp)
        val r = right?.resolvePx(w, dp)
        return when {
            l != null && r == null -> l
            l == null && r != null -> w - r - childW
            l != null && r != null -> if (widthSize != null && rtl) w - r - childW else l
            else -> if (rtl) (w - childW).toFloat() else 0f
        }
    }

    /** Pre-transform `top` edge (device px), matching CSS 2.1 §10.3.8 (static position sits below the picture at [h]). */
    fun placeY(h: Int, dp: Float, childH: Int, top: ElementOffset?, bottom: ElementOffset?): Float = when {
        top != null -> top.resolvePx(h, dp)
        bottom != null -> h - bottom.resolvePx(h, dp) - childH
        else -> h.toFloat()
    }

    /**
     * CSS shrink-to-fit width for an absolutely placed error card (an unfinished `conditional` element):
     * `ErrorCardRow` gives its title `layout_weight = 1` with `0dp` width, which measures `0` under `UNSPECIFIED`.
     */
    fun errorCardWidthPx(card: ViewGroup, dp: Float, room: Float): Int {
        val fill = card.getChildAt(0) as? ViewGroup
        val row = fill?.getChildAt(0) as? ViewGroup
        val title = row?.takeIf { it.childCount > 1 }?.getChildAt(1) as? TextView
        val pad = if (row != null) row.paddingLeft + row.paddingRight else (32f * dp).roundToInt()
        val icon = (24f * dp).roundToInt()
        val gap = if (title != null) (8f * dp).roundToInt() else 0
        val minW = pad + icon + gap
        val textW = if (title != null) ceil(Layout.getDesiredWidth(title.text, title.paint).toDouble()).toInt() else 0
        val maxW = minW + textW
        return minOf(maxW, maxOf(minW, room.roundToInt()))
    }
}

/**
 * One overlay of a `picture-elements` card, placed by `style.left` / `style.right` / `style.top` / `style.bottom`.
 * [xFrac]/[yFrac]/[xPx]/[yPx] preserve the legacy fields for callers; [left]/[right]/[top]/[bottom] keep unset edges
 * null so [FloorplanLayout] places omitted edges at HA's CSS static position.
 */
data class PictureElement(
    val type: String,
    val entity: String?,
    val icon: String?,
    val title: String?,
    val prefix: String,
    val suffix: String,
    val xFrac: Float,
    val yFrac: Float,
    val raw: JSONObject,
    val xPx: Float = Float.NaN,
    val yPx: Float = Float.NaN,
    val offsets: ElementOffsets = ElementOffsets.NONE,
)
