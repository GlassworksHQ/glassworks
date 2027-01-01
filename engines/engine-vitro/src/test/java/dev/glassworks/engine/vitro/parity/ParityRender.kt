/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.device.CardTapStep
import dev.glassworks.engine.vitro.device.CardZoomStep
import dev.glassworks.engine.vitro.cards.isBidiControl
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.panels.showMediaPanel
import dev.glassworks.engine.vitro.panels.showRecorderPanel
import dev.glassworks.engine.vitro.panels.RecorderPanelView
import dev.glassworks.engine.vitro.panels.showTodoPanel
import dev.glassworks.engine.vitro.panels.showCalendarPanel
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Looper
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.RelativeSizeSpan
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.text.Layout
import android.text.TextPaint
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.DrawnTextSource
import dev.glassworks.engine.vitro.cards.HaStateControlToggle
import dev.glassworks.engine.vitro.fontWorkLeft
import dev.glassworks.engine.vitro.graphWorkLeft
import dev.glassworks.engine.vitro.testSession
import dev.glassworks.engine.vitro.useTestSession
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.AnalogClockCardView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCentre
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.ScrollPath
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf
import java.io.Closeable
import java.io.File
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * A text Vitro shows: the view that draws it (a TextView, or an entities row that draws its own, [EntityRowView]), its
 * words and layout, where that layout sits in the view (px), and its text with whitespace collapsed (with a map back to
 * the original offsets).
 */
/**
 * The signed-in user's name, as the corpus's home.json gives HA's page: Vitro's `{{ user }}` then renders what HA's
 * does, so the text compares.
 */
private val home by lazy { JSONObject(File(ParityFiles.committed, "home.json").readText()) }
internal val HOME_USER_NAME: String by lazy { home.optJSONObject("user")?.optString("name", "")?.ifEmpty { null } ?: "Harness" }

private val fixtureZone by lazy { ZoneId.of(home.getJSONObject("config").getString("time_zone")) }

/** The instant fakehome.py uses for a fixture, in the home's time zone. */
internal val fixtureNowMs by lazy {
    java.time.LocalDateTime.parse(home.getString("now")).atZone(fixtureZone).toInstant().toEpochMilli()
}

private val bareSeconds = Regex("""[+-]?\d+(?:\.\d+)?""")
private val offsetPart = Regex("""(\d+(?:\.\d+)?)([smhdw])""")
private val unitSeconds = mapOf("s" to 1, "m" to 60, "h" to 3600, "d" to 86400, "w" to 604800)

/** fakehome.py offset(): bare numbers are signed seconds. A duration without a sign is in the past. */
internal fun fixtureOffsetSeconds(spec: String): Double {
    val value = spec.trim()
    if (bareSeconds.matches(value)) return value.toDouble() // Double alone accepts "1d" as one second.
    var i = if (value.startsWith('+') || value.startsWith('-')) 1 else 0
    require(i < value.length) { "Empty fixture time offset: $spec" }
    var seconds = 0.0
    while (i < value.length) {
        val part = requireNotNull(offsetPart.matchAt(value, i)) { "Invalid fixture time offset: $spec" }
        val (amount, unit) = part.destructured
        seconds += amount.toDouble() * unitSeconds.getValue(unit)
        i = part.range.last + 1
    }
    return if (value.startsWith('+')) seconds else -seconds
}

private val localDay = Regex("""D([+-]\d+)(?: (\d\d):(\d\d)(?::(\d\d))?)?""")
private val isoSeconds = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxxx", Locale.ROOT)
private val isoMicros = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSxxx", Locale.ROOT)

/** fakehome.py resolve(): D specs are local calendar days. Elapsed offsets produce UTC timestamps. */
private fun fixtureTime(value: String, nowMs: Long): String {
    if (!value.startsWith('@')) return value
    val spec = value.drop(1)
    val now = Instant.ofEpochMilli(nowMs)
    localDay.matchEntire(spec)?.let {
        val (days, hour, minute, second) = it.destructured
        val day = now.atZone(fixtureZone).toLocalDate().plusDays(days.toLong())
        if (hour.isEmpty()) return day.toString()
        val local = day.atTime(hour.toInt(), minute.toInt(), second.toIntOrNull() ?: 0)
        return local.atOffset(fixtureZone.rules.getOffset(local)).format(isoSeconds)
    }
    val micros = (fixtureOffsetSeconds(spec) * 1_000_000).roundToLong()
    val utc = now.plus(micros, java.time.temporal.ChronoUnit.MICROS).atOffset(ZoneOffset.UTC)
    return utc.format(if (utc.nano == 0) isoSeconds else isoMicros)
}

internal fun fixtureValue(value: Any, nowMs: Long): Any = when (value) {
    is JSONObject -> JSONObject().also { out ->
        for (key in value.keys()) out.put(key, fixtureValue(value.get(key), nowMs))
    }
    is JSONArray -> JSONArray().also { out ->
        for (i in 0 until value.length()) out.put(fixtureValue(value.get(i), nowMs))
    }
    is String -> fixtureTime(value, nowMs)
    else -> value
}

class VitroText(
    val view: View,
    val text: CharSequence,
    val layout: Layout?,
    val originX: Float,
    val originY: Float,
    val paint: TextPaint,
    val normalized: String,
    val offsets: IntArray,
)

/** Across, a TextView's own clip ([ParityViews.ownRows]) is left open this far past the view, px. */
private const val OPEN = 1e6f

/** One Vitro render of a case on a frame. Rectangles are CSS px in the page (the scrolled content). */
class VitroRender(
    val bitmap: Bitmap,
    val density: Float,
    val slots: List<CssRect>,
    val slotViews: List<View>,
    val root: View,
    val templatesAsked: List<String>,
    val templatesMissing: List<String>,
    val assetsMissing: List<String>,
    /** History or statistics calls Vitro made that HA's page didn't (ParityWs.canonical form). */
    val wsUnmatched: List<String> = emptyList(),
    /** What each island drawn by Chromium shows (ParityIslands): text no TextView of Vitro's holds. */
    val islandTexts: Map<View, String> = emptyMap(),
    /** Service calls Vitro made when its card's controls were tapped where HA's card disables them all. */
    val disabledTaps: List<String> = emptyList(),
    /**
     * HA's elements an island's card draws with that an island page doesn't have, which the page reported
     * (`needsFrontend`, frontend-watch.js): on a panel, Vitro opens the card's view in HA's frontend instead.
     */
    val needsFrontend: List<String> = emptyList(),
    /** Why Vitro handed the case's More Info to HA's dialog ([ParityCase.moreInfoHandoff]), or null: it drew a sheet. */
    val handedOff: String? = null,
) {
    /**
     * The texts slot [i] draws on a canvas (a thermostat dial, a gauge), from the content description those views set
     * for screen readers: whitespace collapsed. They have no position or size to compare, only presence.
     */
    fun describedTexts(i: Int): List<String> = (ParityViews.describedViews(slotViews[i])
        .map { it.contentDescription.toString() } + islandTexts.filterKeys { isUnder(it, slotViews[i]) }.values)
        .map { it.replace(Regex("[\\s\\u00A0]+"), " ").trim() }

    private fun isUnder(v: View, ancestor: View): Boolean {
        var cur: View? = v
        while (cur != null) { if (cur === ancestor) return true; cur = cur.parent as? View }
        return false
    }

    /**
     * The texts under slot [i]: every visible TextView with text, and each canvas-drawn text source ([DrawnTextSource],
     * shared with device `VitroDump`, #3441). Other canvas-drawn text is in [describedTexts].
     */
    fun texts(i: Int): List<VitroText> = ParityViews.drawnTexts(slotViews[i]).map { (view, d) ->
        val raw = d.text.toString()
        val sb = StringBuilder()
        val map = ArrayList<Int>()
        // Where each char is in the layout, when that has line breaks of its own in it.
        val broken = d.layout?.text?.let { ParityViews.withBreaks(raw, it) }
        var lastSpace = true
        raw.forEachIndexed { idx, ch ->
            // A bidi control (the direction mark a layout holds, [ParityViews.laidOutText]) isn't text HA shows: it
            // stays out of what the reader compares, and the offsets still index the layout (#3076 review).
            if (ch.isBidiControl()) return@forEachIndexed
            val space = ch.isWhitespace() || ch == ' '
            if (space) {
                if (!lastSpace) { sb.append(' '); map += idx }
            } else {
                sb.append(ch); map += idx
            }
            lastSpace = space
        }
        VitroText(view, if (broken == null) d.text else d.layout.text, d.layout, d.originX, d.originY, d.paint, sb.toString().trimEnd(),
            IntArray(map.size) { broken?.get(map[it]) ?: map[it] })
    }

    /**
     * Whether [vt]'s chars [start, end) show in [slot] (CSS px, in the page) by capture.mjs's rule for HA's runs (its
     * `within`): more than a pixel inside the slot both across and down. A text laid out past the slot's edge is cut off
     * there, by the card or a scroller in it, and HA's reference has no run for it. With [clipTo] (the slot's view), only
     * what the ancestors up to it let show counts, as the capture's `showing` reads HA's run.
     */
    fun showsIn(vt: VitroText, start: Int, end: Int, slot: CssRect, clipTo: View? = null): Boolean {
        val (x0, center, size) = textMetrics(vt, start)
        val d = density.toDouble()
        // The match's other end: its last char's left plus that char's advance, or its first line's right edge when the
        // match wraps (a layout's lines may stop short of the text's length, so no offset past the last char is asked);
        // and the line's top and bottom. Without a layout: the start, and the font size around the center.
        val last = (end - 1).coerceAtLeast(start)
        val box = vt.layout?.let { layout ->
            runCatching {
                val (vx, vy) = ParityViews.contentOrigin(root, vt.view)
                val line = layout.getLineForOffset(start)
                val px = if (layout.getLineForOffset(last) == line) {
                    layout.getPrimaryHorizontal(last) + vt.paint.measureText(vt.text, last, last + 1)
                } else layout.getLineRight(line)
                val top = vy + vt.originY + layout.getLineTop(line)
                val bottom = vy + vt.originY + layout.getLineBottom(line)
                Triple((vx + vt.originX + px) / d, top / d, bottom / d)
            }.getOrNull()
        } ?: Triple(x0, center - size / 2, center + size / 2)
        val (x1, top, bottom) = box
        val edges = horizontalBounds(vt, start, end)
        var l = edges?.first ?: minOf(x0, x1)
        var r = edges?.second ?: maxOf(x0, x1)
        var t = top
        var b = bottom
        // Where a scaled or rotated view draws it (#3172).
        if (ParityViews.transformed(root, vt.view)) {
            val allowRotated = isUnclippedRotatedLeaf(vt, clipTo ?: root)
            val m = drawn(vt.view, (l * d).toFloat(), (t * d).toFloat(), (r * d).toFloat(), (b * d).toFloat(), allowRotated)
            l = m.left / d; r = m.right / d; t = m.top / d; b = m.bottom / d
        }
        // What its ancestors let show, as the capture's `showing` cuts HA's run by each ancestor that hides its overflow
        // (a forecast's scroller inside a wider dialog), up to the slot's own view.
        if (clipTo != null) {
            ancestorClip(vt, clipTo)?.let { c -> l = maxOf(l, c.left / d); r = minOf(r, c.right / d); t = maxOf(t, c.top / d); b = minOf(b, c.bottom / d) }
            if (r <= l || b <= t) return false
        }
        return r - slot.x > 1.0 && l - slot.x < slot.w - 1.0 && b - slot.y > 1.0 && t - slot.y < slot.h - 1.0
    }

    /**
     * Whether more than half a CSS px of line [line]'s glyphs shows through the ancestors of [vt] that clip it, up to
     * [clipTo]: the capture's rule for HA's lines (#2987, `lineBreaks` in lib/texts.mjs). Its glyphs, from its baseline
     * less the paint's ascent to its descent, not its line box, which a line spacing makes taller.
     */
    fun lineGlyphsShow(vt: VitroText, line: Int, clipTo: View?): Boolean {
        val layout = vt.layout ?: return true
        val (_, vy) = ParityViews.contentOrigin(root, vt.view)
        val baseline = vy + vt.originY + layout.getLineBaseline(line)
        val (vx, _) = ParityViews.contentOrigin(root, vt.view)
        val allowRotated = isUnclippedRotatedLeaf(vt, clipTo ?: root)
        val glyphs = drawn(vt.view, vx + vt.originX + layout.getLineLeft(line), baseline + vt.paint.ascent(),
            vx + vt.originX + layout.getLineRight(line), baseline + vt.paint.descent(), allowRotated)
        var t = glyphs.top
        var b = glyphs.bottom
        if (clipTo != null) ancestorClip(vt, clipTo)?.let { c -> t = maxOf(t, c.top); b = minOf(b, c.bottom) }
        return b - t > 0.5f * density
    }

    /**
     * [l], [t], [r], [b], in [root]'s px as laid out (each view's place and translation, [ParityViews.offsetIn]), where
     * [v] draws it: through the scale and rotation of [v] and the views above it, about their pivots (#3172). Unchanged
     * where none of them is scaled or rotated.
     */
    private fun drawn(v: View, l: Float, t: Float, r: Float, b: Float, allowArbitraryRotation: Boolean = false): RectF {
        if (!ParityViews.transformed(root, v)) return RectF(l, t, r, b)
        val (ox, oy) = ParityViews.offsetIn(root, v)
        return ParityViews.drawnRect(root, v, l - ox, t - oy, r - ox, b - oy, allowArbitraryRotation)
    }

    /**
     * Whether [vt]'s view is an off-axis 2D-rotated leaf TextView whose text is completely unclipped: neither its own
     * padded box nor any ancestor up to [clipTo] hides any pixel of it. Only such a leaf can be judged safely without
     * approximating a rotated clip by its axis-aligned bounding box (#3186).
     */
    private fun isUnclippedRotatedLeaf(vt: VitroText, clipTo: View): Boolean {
        val v = vt.view
        if (v.rotation % 90f == 0f || v.rotationX != 0f || v.rotationY != 0f || v.clipBounds != null) return false
        if (v !is TextView || v.scrollX != 0 || v.scrollY != 0) return false
        val layout = vt.layout ?: v.layout ?: return false
        val (ownTop, ownBottom) = ParityViews.ownRows(v) ?: return false
        var minL = Float.POSITIVE_INFINITY
        var maxR = Float.NEGATIVE_INFINITY
        for (i in 0 until layout.lineCount) {
            if (layout.getEllipsisCount(i) > 0) return false
            minL = minOf(minL, layout.getLineLeft(i))
            maxR = maxOf(maxR, layout.getLineRight(i))
        }
        if (!minL.isFinite() || !maxR.isFinite()) return false
        val minT = vt.originY + layout.getLineTop(0)
        val maxB = vt.originY + layout.getLineBottom(layout.lineCount - 1)
        if (minT < ownTop - 0.5f || maxB > ownBottom + 0.5f) return false
        if (layout.height > v.height - v.compoundPaddingTop - v.compoundPaddingBottom) return false
        if (vt.originX + minL < -0.5f || vt.originX + maxR > v.width.toFloat() + 0.5f) return false
        var anc = v.parent as? View
        while (anc != null && anc !== root) {
            if (anc.rotation % 90f != 0f || anc.rotationX != 0f || anc.rotationY != 0f) return false
            anc = anc.parent as? View
        }
        val contentBox = ParityViews.drawnRect(
            root,
            v,
            minOf(0f, vt.originX + minL),
            minOf(0f, minT),
            maxOf(v.width.toFloat(), vt.originX + maxR),
            maxOf(v.height.toFloat(), maxB),
            allowArbitraryRotation = true,
        )
        var parentClip: RectF? = null
        fun cutParent(box: RectF) {
            parentClip = parentClip?.apply {
                set(maxOf(left, box.left), maxOf(top, box.top), minOf(right, box.right), minOf(bottom, box.bottom))
            } ?: RectF(box)
        }
        var child: View = v
        while (child !== root) {
            val p = child.parent as? android.view.ViewGroup ?: break
            if (p.clipChildren && child !== v) {
                cutParent(ParityViews.drawnRect(root, child, 0f, 0f, child.width.toFloat(), child.height.toFloat()))
            }
            if (p.clipToPadding && (p.paddingLeft or p.paddingTop or p.paddingRight or p.paddingBottom) != 0) {
                cutParent(
                    ParityViews.drawnRect(
                        root,
                        p,
                        p.paddingLeft.toFloat(),
                        p.paddingTop.toFloat(),
                        (p.width - p.paddingRight).toFloat(),
                        (p.height - p.paddingBottom).toFloat(),
                    ),
                )
            }
            if (child === clipTo) break
            p.clipBounds?.let { c ->
                cutParent(ParityViews.drawnRect(root, p, c.left.toFloat(), c.top.toFloat(), c.right.toFloat(), c.bottom.toFloat()))
            }
            child = p
        }
        val clip = parentClip ?: return true
        return contentBox.left >= clip.left && contentBox.top >= clip.top && contentBox.right <= clip.right && contentBox.bottom <= clip.bottom
    }

    /**
     * What [vt]'s ancestors up to [clipTo] let show of it, in [root]'s px, as Android draws it: a parent that clips its
     * children cuts each child at the child's own bounds, from the text's view up to [clipTo] itself; a parent with
     * padding that clips to it (`clipToPadding`, on by default) cuts them at its padded content box; and one with clip
     * bounds cuts at those, whether it clips its children or not (Markdown's MdBox clips `overflow: hidden` that way,
     * #2987). A TextView cuts its own text at its padded box, down ([ParityViews.ownRows], #3172), and every box is cut
     * where it's drawn, scaled or rotated ([ParityViews.drawnRect]). Null where none cuts. Each view is cut at its own
     * bounds, not its parent's: a date card's flex column
     * shrinks the date's box below its three lines, and read at the column's bounds the third line, which the box hides,
     * counted as shown (#3025).
     */
    private fun ancestorClip(vt: VitroText, slot: View): RectF? {
        // A badge's own row may scroll (`badges_wrap: scroll`): that is around the slot, and cuts it (#2225).
        val row = if (slot is dev.glassworks.engine.vitro.ui.BadgePill) generateSequence(slot.parent) { it.parent }.firstOrNull { it is android.widget.HorizontalScrollView } as View? else null
        val clipTo = row ?: slot
        if (isUnclippedRotatedLeaf(vt, clipTo)) return null
        var clip: RectF? = null
        fun cut(l: Float, t: Float, r: Float, b: Float) {
            clip = clip?.apply { set(maxOf(left, l), maxOf(top, t), minOf(right, r), minOf(bottom, b)) } ?: RectF(l, t, r, b)
        }
        fun cut(v: View, l: Float, t: Float, r: Float, b: Float) =
            ParityViews.drawnRect(root, v, l, t, r, b).let { cut(it.left, it.top, it.right, it.bottom) }
        ParityViews.ownRows(vt.view)?.let { (t, b) -> cut(vt.view, -OPEN, t, vt.view.width + OPEN, b) }
        var child: View = vt.view
        while (child !== root) {
            val p = child.parent as? android.view.ViewGroup ?: break
            if (p.clipChildren) cut(child, 0f, 0f, child.width.toFloat(), child.height.toFloat())
            // ViewGroup.dispatchDraw clips to the padded box at the view's own place, whatever it has scrolled.
            if (p.clipToPadding && (p.paddingLeft or p.paddingTop or p.paddingRight or p.paddingBottom) != 0) {
                cut(p, p.paddingLeft.toFloat(), p.paddingTop.toFloat(), (p.width - p.paddingRight).toFloat(), (p.height - p.paddingBottom).toFloat())
            }
            if (child === clipTo) break
            p.clipBounds?.let { c -> cut(p, c.left.toFloat(), c.top.toFloat(), c.right.toFloat(), c.bottom.toFloat()) }
            child = p
        }
        return clip
    }

    /**
     * HA measures the physical rectangle of a range. At a bidi boundary the primary caret can be on the other
     * side of the run. Read only the matched characters' boxes, excluding both adjacent text and line breaks.
     */
    fun rangeMetrics(vt: VitroText, start: Int, last: Int): Triple<Double, Double, Double> {
        val first = textMetrics(vt, start)
        val layout = vt.layout ?: return first
        // A line clamp can leave the original text in the view but a shorter string in its layout.
        val end = minOf(last + 1, layout.text.length, layout.getLineEnd(layout.lineCount - 1))
        if (end <= start) return first
        val bounds = horizontalBounds(vt, start, end)
        val x = bounds?.first ?: first.first
        val firstLine = layout.getLineForOffset(start)
        val lastLine = layout.getLineForOffset(end - 1)
        val center = if (firstLine == lastLine) first.second
            else (first.second + textMetrics(vt, layout.getLineStart(lastLine)).second) / 2
        if (vt.view.rotation % 90f != 0f && isUnclippedRotatedLeaf(vt, root)) {
            val d = density.toDouble()
            val (vx, vy) = ParityViews.contentOrigin(root, vt.view)
            val fm = vt.paint.fontMetrics
            val ratio = first.third.toFloat() * density / vt.paint.textSize
            val lPx = (bounds?.first ?: first.first) * d
            val rPx = (bounds?.second ?: first.first) * d
            val topPx = vy + vt.originY + layout.getLineBaseline(firstLine) + fm.ascent * ratio
            val botPx = vy + vt.originY + layout.getLineBaseline(lastLine) + fm.descent * ratio
            val m = drawn(vt.view, lPx.toFloat(), topPx, rPx.toFloat(), botPx, allowArbitraryRotation = true)
            return Triple(m.left / d, (m.top + m.bottom) / (2.0 * d), first.third)
        }
        return Triple(x, center, first.third)
    }

    /** Where `[start, last]` of [vt]'s text is drawn in [root]'s device px, or null when unmeasurable (#3608). */
    fun rangeBoxPx(vt: VitroText, start: Int, last: Int): RectF? {
        val layout = vt.layout ?: return null
        val end = minOf(last + 1, layout.text.length, layout.getLineEnd(layout.lineCount - 1))
        if (end <= start) return null
        val bounds = horizontalBounds(vt, start, end) ?: return null
        val firstLine = layout.getLineForOffset(start)
        val lastLine = layout.getLineForOffset(end - 1)
        val (vx, vy) = ParityViews.contentOrigin(root, vt.view)
        val d = density.toDouble()
        val fm = vt.paint.fontMetrics
        val ratio = textMetrics(vt, start).third.toFloat() * density / vt.paint.textSize
        val top = vy + vt.originY + layout.getLineBaseline(firstLine) + fm.ascent * ratio
        val bottom = vy + vt.originY + layout.getLineBaseline(lastLine) + fm.descent * ratio
        val l = (bounds.first * d).toFloat()
        val r = (bounds.second * d).toFloat()
        if (r <= l || bottom <= top) return null
        return drawn(vt.view, l, top, r, bottom, allowArbitraryRotation = true)
    }

    /** Whether any ancestor up to [slot] clips [box] (in [root]'s device px, #3608). */
    fun isAncestorClipped(vt: VitroText, slot: View, box: RectF): Boolean {
        val clip = ancestorClip(vt, slot) ?: return false
        return box.left < clip.left - 0.5f || box.top < clip.top - 0.5f || box.right > clip.right + 0.5f || box.bottom > clip.bottom + 0.5f
    }

    /** Where offset [o] of [vt]'s text sits (left, vertical center, CSS px, in the page) and its font size (CSS px). */
    fun textMetrics(vt: VitroText, o: Int): Triple<Double, Double, Double> {
        val (vx, vy) = ParityViews.contentOrigin(root, vt.view)
        var size = vt.paint.textSize / density
        (vt.text as? Spanned)?.let { sp ->
            for (s in sp.getSpans(o, o + 1, AbsoluteSizeSpan::class.java)) size = if (s is dev.glassworks.engine.vitro.cards.MdSizeSpan) s.px / density else if (s.dip) s.size.toFloat() else s.size / density
            for (s in sp.getSpans(o, o + 1, RelativeSizeSpan::class.java)) size *= s.sizeChange
        }
        val layout = vt.layout ?: return Triple(vx / density.toDouble(), vy / density.toDouble(), size.toDouble())
        val line = layout.getLineForOffset(o)
        val x = vx + vt.originX + layout.getPrimaryHorizontal(o)
        val fm = vt.paint.fontMetrics
        val ratio = size * density / vt.paint.textSize
        val center = vy + vt.originY + layout.getLineBaseline(line) + (fm.ascent + fm.descent) / 2f * ratio
        return Triple(x / density.toDouble(), center / density.toDouble(), size.toDouble())
    }
}

object ParityViews {
    /** Whether any char of [vt]'s text in [start, end) falls in a range its layout replaces with an ellipsis. */
    fun elided(vt: VitroText, start: Int, end: Int): Boolean = elided(vt.layout, start, end)

    /** [elided] for a TextView's own text. */
    fun elided(tv: TextView, start: Int, end: Int): Boolean = elided(tv.layout, start, end)

    private fun elided(layout: Layout?, start: Int, end: Int): Boolean {
        layout ?: return false
        for (line in 0 until layout.lineCount) {
            val count = layout.getEllipsisCount(line)
            if (count <= 0) continue
            val from = layout.getLineStart(line) + layout.getEllipsisStart(line)
            if (start < from + count && end > from) return true
        }
        return false
    }

    /** [v]'s parents, nearest first. */
    fun ancestors(v: View): Sequence<View> = generateSequence(v.parent as? View) { it.parent as? View }

    fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    /**
     * Where [v] draws its own content's (0, 0) in [root]'s content, px: its top-left ([offsetIn]) less its own scroll. A
     * one-line TextView that scrolls horizontally lays its text out on a line a million px wide and scrolls itself to
     * where its gravity puts the text: a centered name sits half that line in, and only the view's scroll brings it back.
     */
    fun contentOrigin(root: View, v: View): Pair<Float, Float> = offsetIn(root, v).let { (x, y) -> x - v.scrollX to y - v.scrollY }

    /** Whether [v] or a view above it, up to [root], is scaled or rotated: drawn other than where it's laid out (#3172). */
    fun transformed(root: View, v: View): Boolean {
        var cur: View? = v
        while (cur != null && cur !== root) {
            if (cur.scaleX != 1f || cur.scaleY != 1f || cur.rotation != 0f || cur.rotationX != 0f || cur.rotationY != 0f) return true
            cur = cur.parent as? View
        }
        return false
    }

    /**
     * The box [l], [t], [r], [b] in [v]'s own px, in [root]'s where it's drawn: through each view's matrix (its
     * translation, and its scale and rotation about its pivot), its place, and its parent's scroll, up to [root]; the
     * bounds of what it covers there. Where nothing is scaled or rotated, [offsetIn] plus the box (#3172).
     *
     * Only a box stays a box: a view rotated by other than a quarter turn, or in 3D, would make a clip its bounding box
     * and count text it hides as shown, so it fails the case instead ("rotated clip not modelled", #3186).
     */
    fun drawnRect(
        root: View,
        v: View,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        allowArbitraryRotation: Boolean = false,
    ): RectF {
        if (!transformed(root, v)) return offsetIn(root, v).let { (x, y) -> RectF(x + l, y + t, x + r, y + b) }
        val m = android.graphics.Matrix()
        var cur: View? = v
        while (cur != null && cur !== root) {
            val ok2d = cur.rotationX == 0f && cur.rotationY == 0f && (allowArbitraryRotation || cur.rotation % 90f == 0f)
            check(ok2d) {
                "rotated clip not modelled: ${cur.javaClass.simpleName} is rotated ${cur.rotation}° (${cur.rotationX}° and " +
                    "${cur.rotationY}° in 3D), so a clip there isn't a box on the screen (#3186)"
            }
            m.postConcat(cur.matrix)
            m.postTranslate(cur.left.toFloat(), cur.top.toFloat())
            val parent = cur.parent as? View
            if (parent != null && parent !== root) m.postTranslate(-parent.scrollX.toFloat(), -parent.scrollY.toFloat())
            cur = parent
        }
        return RectF(l, t, r, b).also { m.mapRect(it) }
    }

    /**
     * The rows a TextView's own draw lets its text show in, in its own px: TextView.onDraw clips to its padded box, its
     * top at the view's while it isn't scrolled and its bottom at the view's once it's scrolled to its end, and out by
     * its shadow. GeckoCutText's line on its CSS line box clips at the view's bounds. Null for a view that isn't a
     * TextView. Across, the clip readers cut characters themselves (ExactTextClip, an elided line).
     */
    fun ownRows(v: View): Pair<Float, Float>? {
        val tv = v as? TextView ?: return null
        if (tv is dev.glassworks.engine.vitro.ui.GeckoCutText && tv.lineBoxShiftPx != 0) return 0f to tv.height.toFloat()
        val layout = tv.layout ?: return null
        // As TextView.onDraw: how far it scrolls is its layout past its text space, the box less its compound padding;
        // the extended padding (a maxLines box's room below its lines) is clipped only short of that end.
        val maxScrollY = layout.height - (tv.height - tv.compoundPaddingTop - tv.compoundPaddingBottom)
        var top = if (tv.scrollY == 0) 0f else tv.extendedPaddingTop.toFloat()
        var bottom = (tv.height - if (tv.scrollY == maxScrollY) 0 else tv.extendedPaddingBottom).toFloat()
        if (tv.shadowRadius != 0f) {
            top += minOf(0f, tv.shadowDy - tv.shadowRadius)
            bottom += maxOf(0f, tv.shadowDy + tv.shadowRadius)
        }
        return top to bottom
    }

    /** [v]'s top-left in [root]'s content. Nested viewports move text and clip boxes together. */
    fun offsetIn(root: View, v: View): Pair<Float, Float> {
        var x = 0f
        var y = 0f
        var cur: View? = v
        while (cur != null && cur !== root) {
            x += cur.left + cur.translationX
            y += cur.top + cur.translationY
            val parent = cur.parent as? View
            if (parent != null && parent !== root) {
                x -= parent.scrollX
                y -= parent.scrollY
            }
            cur = parent
        }
        return x to y
    }

    private fun shown(v: View, stop: View): Boolean {
        var cur: View? = v
        while (cur != null) {
            if (cur.visibility != View.VISIBLE || cur.alpha <= 0f) return false
            if (cur === stop) return true
            cur = cur.parent as? View
        }
        return true
    }

    /** The HA toggle's explicit commands are icon-only. Require named buttons in the same order. */
    private fun toggleButtons(surface: View): List<String> = all(surface).filterIsInstance<HaStateControlToggle>()
        .flatMap { all(it) }
        .filter { it.width > 0 && it.height > 0 && it.isClickable && shown(it, surface) }
        .map { it.createAccessibilityNodeInfo() }
        .filter { it.className == "android.widget.Button" }
        .map { it.contentDescription?.toString().orEmpty() }
        .toList()

    fun checkToggleButtons(entityId: String, slot: JSONObject?, surface: View) {
        // The five more-info controls that mount ha-state-control-toggle at 20261125.1,
        // plus group, whose commands the shared control routes through homeassistant.
        val domain = entityId.substringBefore('.')
        val required = domain in setOf("light", "fan", "switch", "input_boolean", "siren", "group")
        if (slot?.has("toggleButtons") != true && !required) return
        val names = checkNotNull(slot?.optJSONArray("toggleButtons")) {
            "$domain More Info needs a measured toggleButtons list. Refresh the HA reference."
        }
        val expected = List(names.length()) { names.getString(it) }
        val actual = toggleButtons(surface)
        check(actual == expected) { "$entityId: expected toggle buttons $expected, got $actual" }
    }

    fun textViews(slot: View): List<TextView> = all(slot).filterIsInstance<TextView>()
        .filter { it.text.isNotBlank() && it.width > 0 && it.height > 0 && shown(it, slot) }.toList()

    /** One text a view draws, for [VitroRender.texts]: its words, layout, paint and the layout's origin in the view. */
    data class Drawn(val text: CharSequence, val layout: Layout?, val originX: Float, val originY: Float, val paint: TextPaint)

    /** How far a line that [GeckoCutText.centreExactly] centers is drawn from where its layout has it, px: the layout doesn't know. */
    private fun centreShift(v: TextView): Float {
        val layout = v.layout ?: return 0f
        if (v !is GeckoCutText || !v.centreExactly || layout.lineCount != 1 || layout.getEllipsisCount(0) > 0) return 0f
        if (!GeckoTextCentre.isHorizontallyCentred(v.gravity, v.layoutDirection)) return 0f
        val box = v.width - v.compoundPaddingLeft - v.compoundPaddingRight
        return GeckoTextCentre.androidCentredLeft(layout, box, v.paint) + v.textOriginPx - layout.getLineLeft(0)
    }

    /**
     * The texts shown under [slot], in tree order: each visible TextView's ([textViews]), and every visible view that
     * draws its own text via [DrawnTextSource] (the same contract device `VitroDump` reads, #3441).
     */
    fun drawnTexts(slot: View): List<Pair<View, Drawn>> = all(slot)
        .filter { (it is TextView || it is DrawnTextSource) && it.width > 0 && it.height > 0 && shown(it, slot) }
        .flatMap { v ->
            when (v) {
                // A password's box draws dots, not its text, and the capture reads none there (lib/texts.mjs).
                is TextView -> if (v.text.isBlank() || v.transformationMethod is PasswordTransformationMethod) emptyList() else listOf(v to Drawn(laidOutText(v), v.layout, v.totalPaddingLeft + centreShift(v), v.totalPaddingTop.toFloat(), v.paint))
                is DrawnTextSource -> v.drawnTexts().filter { it.text.isNotBlank() }
                    .map { v to Drawn(it.text, it.layout, it.left.toFloat(), it.top.toFloat(), it.paint) }
                else -> emptyList()
            }
        }.toList()

    /**
     * GeckoCutText adds a direction mark before a title (#3033), Markdown before each email.
     * Keep those marks until we've mapped visible characters to offsets in the layout. Otherwise
     * every run after an address is measured a character early.
     */
    fun laidOutText(v: TextView): CharSequence {
        val shown = v.layout?.text ?: return v.text
        val text = v.text
        return if (shown.length > text.length &&
            shown.toString().filterNot { it.isBidiControl() } == text.toString().filterNot { it.isBidiControl() }) shown else text
    }

    /**
     * Where each char of [text] is in [shown] when the layout inserts breaks or replaces a space with a newline.
     * A narrow to-do alert does both (#5032). For a hyphenated state, using the view's offsets for "living-room-"
     * over "lamp" made the second line start at "amp" (#4110). Return null for any other change to the text.
     */
    fun withBreaks(text: CharSequence, shown: CharSequence): IntArray? {
        if (shown.length <= text.length) return null
        var k = 0
        val at = IntArray(text.length) { i ->
            val before = k
            while (k < shown.length && shown[k] != text[i] && shown[k].isPutInBreak()) k++
            when {
                k < shown.length && shown[k] == text[i] -> k++
                text[i] == ' ' && k > before && shown[k - 1] == '\n' -> k - 1
                else -> return null
            }
        }
        return at.takeIf { (k until shown.length).all { shown[it].isPutInBreak() } }
    }

    private fun Char.isPutInBreak() = this == '\n' || this == '\u200b'

    /** The views that draw their own text, described for screen readers: shown leaves that aren't TextViews. */
    fun describedViews(slot: View): List<View> = all(slot)
        .filter { it !is TextView && it !is android.view.ViewGroup && !it.contentDescription.isNullOrBlank() }
        .filter { it.width > 0 && it.height > 0 && shown(it, slot) }.toList()

    /**
     * The top-level card slots of a sections view, in order: each section's grid cells, like the HA side's
     * `hui-grid-section .container > .card`. Hidden cards (GONE) and a section's title are skipped; a pinned card
     * (in [pinned], VitroView's overlay, in order) takes its placeholder's place.
     */
    fun cardSlots(viewRoot: View, pinned: List<View> = emptyList()): List<View> = viewCards(viewRoot, pinned) + VitroDump.badges(viewRoot)

    private fun viewCards(viewRoot: View, pinned: List<View>): List<View> {
        otherViewSlots(viewRoot)?.let { return it }
        val grids = all(viewRoot).filterIsInstance<HaGridLayout>().toList()
        val sectionsGrid = grids.firstOrNull() ?: return panelViewSlots(viewRoot)
        val out = ArrayList<View>()
        // The view's sections, then its sidebar's (`hui-view-sidebar` comes after them in HA's document), if it shows.
        val frame = all(viewRoot).filterIsInstance<dev.glassworks.engine.vitro.ui.SectionsViewLayout>().firstOrNull()
        val sectionViews = frame?.sectionsInDocumentOrder() ?: (0 until sectionsGrid.childCount).map(sectionsGrid::getChildAt)
        // A pinned card (card-mod `position: fixed`) leaves a bare placeholder in its grid and draws in the overlay, which
        // holds the pins in build order: the sidebar's first, a hidden section's too. Each placeholder takes its own.
        val pinOf = java.util.IdentityHashMap<View, View>()
        val pins = pinned.iterator()
        for (section in frame?.sectionsInBuildOrder() ?: sectionViews) {
            val grid = all(section).filterIsInstance<HaGridLayout>().firstOrNull() ?: continue
            for (j in 0 until grid.childCount) {
                val c = grid.getChildAt(j)
                if (c.javaClass == View::class.java && pins.hasNext()) pinOf[c] = pins.next()
            }
        }
        for (section in sectionViews) {
            val grid = all(section).filterIsInstance<HaGridLayout>().firstOrNull() ?: continue
            // Hidden: nothing of it is reported.
            if (section.visibility != View.VISIBLE) continue
            for (j in 0 until grid.childCount) {
                val c = grid.getChildAt(j)
                if (c.javaClass == View::class.java) {
                    val pin = pinOf[c]
                    if (pin != null && c.visibility == View.VISIBLE && pin.visibility == View.VISIBLE && pin.width > 0 && pin.height > 0) out += pin
                    continue
                }
                if (c.visibility != View.VISIBLE) continue
                if (c.width == 0 || c.height == 0) continue
                if (c is TextView) continue // the section's title
                out += c
            }
        }
        frame?.footer?.takeIf { it.visibility == View.VISIBLE && it.shown() }?.card
            ?.takeIf { it.visibility == View.VISIBLE && it.width > 0 && it.height > 0 }
            ?.let { out += it }
        return out
    }
}

/**
 * The top-level cards of a masonry, sidebar or layout-card view, in HA's document order (each column's cards, the
 * columns in order; a layout-card grid's rows), or null for a sections view.
 */
private fun otherViewSlots(viewRoot: View): List<View>? {
    fun kids(g: android.view.ViewGroup) = (0 until g.childCount).map { g.getChildAt(it) }
    fun shown(v: View) = v.visibility == View.VISIBLE && v.width > 0 && v.height > 0 && v !is android.widget.Space
    val views = ParityViews.all(viewRoot)
    views.filterIsInstance<dev.glassworks.engine.vitro.ui.MasonryColumnsLayout>().firstOrNull()?.let { row ->
        return kids(row).flatMap { col -> kids(col as android.view.ViewGroup) }.filter(::shown)
    }
    views.filterIsInstance<dev.glassworks.engine.vitro.ui.SidebarColumnsLayout>().firstOrNull()?.let { row ->
        return kids(row).flatMap { col -> kids(col as android.view.ViewGroup) }.filter(::shown)
    }
    // Under 760 px: one column, the cards in config order.
    views.filterIsInstance<dev.glassworks.engine.vitro.ui.SidebarStackLayout>().firstOrNull()?.let { stack ->
        return kids(stack).flatMap { col -> kids(col as android.view.ViewGroup) }.filter(::shown)
    }
    views.filterIsInstance<dev.glassworks.engine.vitro.cards.LayoutCardView>().firstOrNull()
        ?.takeIf { it.parent is android.widget.ScrollView }
        ?.let { grid -> return grid.tracks.flatMap { kids(it) }.filter(::shown) }
    return null
}

/** A panel view's single card (a FrameLayout or PanelScrollView holding the card, or a panel subview's LinearLayout ending in one). */
private fun panelViewSlots(viewRoot: View): List<View> {
    val nonPanelScroll = viewRoot is android.widget.ScrollView && viewRoot !is dev.glassworks.engine.vitro.ui.PanelScrollView
    if (nonPanelScroll || viewRoot is dev.glassworks.engine.vitro.ui.SubviewFrame) return emptyList()
    val frame = (viewRoot as? android.widget.FrameLayout)
        ?: ((viewRoot as? android.widget.LinearLayout)?.takeIf { it.childCount > 0 }?.let { it.getChildAt(it.childCount - 1) } as? android.widget.FrameLayout)
        ?: return emptyList()
    if (frame is android.widget.ScrollView && frame !is dev.glassworks.engine.vitro.ui.PanelScrollView) return emptyList()
    return (0 until frame.childCount).map { frame.getChildAt(it).let { c -> (c as? dev.glassworks.engine.vitro.ui.PanelWarning)?.card ?: c } }
        .filter { it.visibility == View.VISIBLE && it.width > 0 && it.height > 0 }
}

/**
 * Serves a corpus's assets/ folder on 127.0.0.1, as Home Assistant serves /static: what Vitro's image loader fetches.
 * Paths under [ParityCase.FIXTURE_PREFIX] come from [fixtures] instead (a case's own stylesheets and fonts).
 */
class FixtureHttp(
    private val assets: File,
    /** Paths HA's page couldn't load (the reference's imagesHaMissing): never served, even if a file is there. */
    private val haMissing: Set<String> = emptySet(),
    private val fixtures: File? = null,
    /**
     * HA's REST history (`/api/history/period/…`, raw path and query) as an island's card reads it: the status and
     * body HA's page got for the same URL ([ParityWs.restHistoryHttp]). Null: such a path is a missing file.
     */
    private val restHistory: ((String, String?) -> Pair<Int, String>)? = null,
    /** The fixture an image entity's own address is the picture of ([ParityImageEntities.pictureAt]). */
    private val imageAt: (String) -> String? = { null },
    private val serveStartPage: Boolean = false,
) : Closeable {
    val missing = CopyOnWriteArrayList<String>()
    /** True once this server has served a 13 MiB `*.oversized.png` fixture for the active case (#3576). */
    val servedOversized = java.util.concurrent.atomic.AtomicBoolean(false)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            // As the capture saved it: `%20` stays in the file name (and in imagesHaMissing).
            val path = when (ex.requestURI.toString()) {
                "/api/brands/integration/daylight/icon.png?token=fixture" -> ParityCase.FIXTURE_PREFIX + "images/brand.png"
                "/api/brands/integration/daylight/dark_icon.png?token=fixture" -> ParityCase.FIXTURE_PREFIX + "images/brand-dark.png"
                // The capture saved the address HA's page asked for: one it got nothing from isn't its fixture's here either.
                else -> ex.requestURI.rawPath.let { asked -> if (asked in haMissing) asked else imageAt(asked) ?: asked }
            }
            // IconSetFiles first checks HA's start page for extra imports. Here all scripts are dashboard resources.
            if (serveStartPage && path == "/") {
                val bytes = "<!doctype html><title>Home Assistant</title>".toByteArray()
                ex.responseHeaders.add("Content-Type", "text/html")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
                return@createContext
            }
            if (restHistory != null && path.startsWith("/api/history/period")) {
                val (code, body) = restHistory.invoke(path, ex.requestURI.rawQuery)
                val bytes = body.toByteArray(Charsets.UTF_8)
                if (bytes.isEmpty()) {
                    ex.sendResponseHeaders(code, -1)
                    ex.close()
                } else {
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(code, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                return@createContext
            }
            // A pinned community card's script, for a case whose islands are drawn (ParityIslands).
            if (path.startsWith("/hacsfiles/")) {
                val card = ParityIslands.cardFile(path)
                if (card != null) {
                    val bytes = card.readBytes()
                    ex.responseHeaders.add("Content-Type", "application/javascript; charset=utf-8")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                    return@createContext
                }
            }
            val fixture = fixtures != null && path.startsWith(ParityCase.FIXTURE_PREFIX)
            val dir = if (fixture) fixtures!! else assets
            val rel = if (fixture) path.removePrefix(ParityCase.FIXTURE_PREFIX) else path.removePrefix("/")
            val f = File(dir, rel).canonicalFile
            // A `<name>.oversized.png` fixture, streamed straight from `<name>.png` without allocating 13 MiB (#3576).
            val big = if (fixture && path !in haMissing && !f.isFile) ParityFixtures.oversizedPlan(dir, rel) else null
            if (big != null) {
                servedOversized.set(true)
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, big.size.toLong())
                java.io.BufferedOutputStream(ex.responseBody, 64 shl 10).use { big.writeTo(it) }
                return@createContext
            }
            // Contained by path component, not by string prefix: `assets-other/x` isn't inside `assets`.
            if (path !in haMissing && f.isFile && f.toPath().startsWith(dir.canonicalFile.toPath())) {
                val bytes = f.readBytes()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } else {
                // What an island's card script asks for besides pictures (Bubble Card's bubble-modules.yaml) isn't
                // a capture input: HA's page got nothing for it either.
                if (!path.startsWith("/local/") || Regex("(?i)\\.(png|jpe?g|gif|svg|webp|bmp|ico)$").containsMatchIn(path)) missing += path
                ex.sendResponseHeaders(404, -1)
                ex.close()
            }
        }
        start()
    }
    val base: String get() = "http://127.0.0.1:${server.address.port}"

    override fun close() = server.stop(0)
}

/**
 * Draws a case in Vitro as the engine would: a [VitroView] fed the reference's entity states, HA's themes and
 * config, and the templates HA rendered, laid out at the frame's px size (taller when the content scrolls).
 */
class ParityRenderer(private val activity: Activity, private val frame: ParityFrame, private val root: File, private val shared: ParityShared?) {
    companion object {
        /** How long a case's images may take to load from the fixture server before the case fails. */
        const val IMAGE_TIMEOUT_MS = 10_000L

        /**
         * Headroom for a case that served a 13 MiB `*.oversized.png` fixture (#3576): Robolectric's
         * `ShadowNativeBitmapFactory.nativeDecodeStream` reads an `inSampleSize = 1` PNG's 13.6 MiB trailing `vtPd`
         * chunk through tens of thousands of cold-JIT JNI/shadow `InputStream.read` callbacks (~5–10 s on the first
         * decode on a busy runner).
         */
        const val OVERSIZED_IMAGE_TIMEOUT_MS = 30_000L

        /** [settle]'s wait for a case's own work ([drainPending]): [IMAGE_TIMEOUT_MS], shorter only in a test of the wait. */
        @Volatile internal var settleTimeoutMs = IMAGE_TIMEOUT_MS

        /**
         * How long a render first waits for picture loads already counted when it starts: one still on the image pool
         * lands within its connect and read timeouts (CardSurface: 5 s and 8 s), and one that never lands never will.
         */
        @Volatile internal var landingMs = 15_000L

        /**
         * Picture loads counted in [VitroCardContext.pendingImageLoads] that will never be counted down: their answer
         * was posted to the main looper of a test that ended, and Robolectric dropped it with that looper. Found once, by
         * waiting out [landingMs], and not waited for again.
         */
        @Volatile internal var lostImageLoads = 0
    }

    private fun hasStates(case: ParityCase): Boolean = File(root, "corpus/${case.id}.json").takeIf(File::isFile)
        ?.let { JSONObject(it.readText()).optJSONObject("fixture")?.optJSONObject("states")?.length() ?: 0 } ?: 0 > 0

    /** Runs after each layout pass of the view, as a global layout listener does on the device. */
    internal var afterLayout: ((View) -> Unit)? = null

    /** [render] for [ParityHarnessCase], which reports a case without a reference itself, and draws a new one to learn what to ask HA for. */
    fun renderForHarness(case: ParityCase, ref: ParityReference?): VitroRender = render(case, ref, bare = ref == null)

    /**
     * [case] as Vitro draws it. Its entities' states come with [ref]: without them most cards say their entity isn't there, and two
     * such drawings are alike whatever changed (#3493). So a case whose fixture has states needs its reference, unless the caller says [bare].
     */
    fun render(
        case: ParityCase,
        ref: ParityReference?,
        drawBitmap: Boolean = true,
        drawIslands: Boolean = true,
        probeDisabledTaps: Boolean = true,
        keepServing: Boolean = false,
        bare: Boolean = false,
        whileShown: (VitroRender) -> Unit = {},
    ): VitroRender {
        check(bare || ref != null || case.frontendFixture != null || !hasStates(case)) { "${case.id}: its fixture has states, and without its reference none of them get here" }
        // First, before the case's own state below: loads an earlier case or test left in flight land now, so their late
        // callbacks run under the default display and locale (the last render's `finally` reset them), not this case's.
        caseId = case.id
        landInFlightImages()
        takeImageFloor()
        // HaDisplay and HaLocale are process-wide: hold the case's display data and its user's language and formats
        // while it renders, and nothing after. The browser's own locale and zone are the harness's (en-US, HA's zone),
        // as capture.mjs gives Chromium.
        HaDisplay.reset()
        HaLocale.reset()
        // HA's page is captured with `prefers-reduced-motion: reduce` and the device run has animations off.
        val animatorScale = dev.glassworks.engine.vitro.cards.AnimatorScale.reader
        dev.glassworks.engine.vitro.cards.AnimatorScale.reader = { 0f }
        // The picture is of the whole page, as HA's is: every card in it is drawn, not only those near the window.
        val cull = ScrollPath.cull
        ScrollPath.cull = false
        try {
            // A tick during layout or capture must read the same instant as renderAt (#5118).
            if (ref != null) VitroClock.freeze(ref.now)
            // Inside the try: a setup that fails halfway (a bad `requested.domains`) is cleared too.
            shared?.haConfig?.let(HaLocale::applyConfig)
            (ref?.json?.optJSONObject("locale") ?: case.device?.language)?.let(HaLocale::applyUserData)
            // HA's frontend strings in the case's language, as HaFrontend installs them from HA (the tests' copy of
            // the pinned frontend's; English is the classpath's).
            HaLocale.current.language.takeIf { it != "en" }?.let { lang ->
                javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/locale/strings-$lang.json")?.use { s ->
                    val o = JSONObject(s.readBytes().toString(Charsets.UTF_8))
                    HaText.install(lang, o.keys().asSequence().associateWith { o.getString(it) })
                }
            }
            (if (ref == null) case.frontendFixture else ref.display)?.let(::applyDisplay)
            // Open device-only surfaces before their language, registry and animation settings are reset.
            return renderWithDisplay(case, ref, drawBitmap, drawIslands, probeDisabledTaps, keepServing).also(whileShown)
        } finally {
            if (ref != null) VitroClock.reset()
            ScrollPath.cull = cull
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = animatorScale
            HaDisplay.reset()
            HaLocale.reset()
            HaText.reset()
        }
    }

    /**
     * Takes the scrollbars that fade off [view]: Android shows one as a view opens and fades it out within a second, which
     * no picture here waits for, and HA's pictures have none. One that stays is drawn.
     */
    private fun withoutFadedBars(view: View) {
        for (v in ParityViews.all(view)) if (v.isScrollbarFadingEnabled) {
            v.isVerticalScrollBarEnabled = false
            v.isHorizontalScrollBarEnabled = false
        }
    }

    /**
     * A vacuum's clean-areas view (#1907, [ParityCase.moreInfoCleanAreas]), as capture.mjs opens HA's: the sheet's
     * "Cleaning · By area" button, then the areas [picks] names, in order, each found by its name in the area registry.
     */
    private fun openCleanAreas(view: VitroView, id: String, picks: List<String>, settle: () -> Unit) {
        val sheet = view.openSheet ?: error("$id: the More Info sheet didn't open")
        val button = ParityViews.all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.VacuumCleanAreasButton>().firstOrNull { it.isShown }
            ?: error("$id: the vacuum's More Info has no clean-areas button")
        button.performClick()
        settle()
        for (area in picks) {
            val name = HaDisplay.areas[area]?.name ?: error("$id: no area $area in the reference's registry")
            ParityViews.all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.AreaPickCard>()
                .singleOrNull { it.isShown && it.contentDescription == name }?.performClick() ?: error("$id: the clean-areas view has no area $area")
        }
        settle()
    }

    /**
     * Feeds the reference's `display` block to HaDisplay the way HaDashboardClient feeds it HA's answers: the
     * registry (`list_for_display`), the devices, then the icons and state labels of the requested domains and
     * integrations.
     */
    private fun applyDisplay(d: JSONObject) {
        // `ec` indexes HA's fixed table (core's list_for_display sends it with every answer).
        val categories = JSONObject().put("0", "config").put("1", "diagnostic")
        HaDisplay.applyRegistry(JSONObject().put("entity_categories", categories).put("entities", d.optJSONArray("entities") ?: org.json.JSONArray()))
        d.optJSONArray("devices")?.let(HaDisplay::applyDevices)
        // Home Assistant answers with none too: a target waits for all three.
        HaDisplay.applyAreas(d.optJSONArray("areas") ?: org.json.JSONArray())
        d.optJSONArray("floors")?.let(HaDisplay::applyFloors)
        val requested = d.optJSONObject("requested") ?: JSONObject()
        fun names(key: String) = requested.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        val domains = names("domains")
        val platforms = names("platforms")
        val icons = d.optJSONObject("icons") ?: JSONObject()
        val labels = d.optJSONObject("translations") ?: JSONObject()
        HaDisplay.applyIcons(JSONObject().put("resources", icons.optJSONObject("entity_component") ?: JSONObject()), true, domains)
        HaDisplay.applyIcons(JSONObject().put("resources", icons.optJSONObject("entity") ?: JSONObject()), false, platforms)
        HaDisplay.applyTranslations(JSONObject().put("resources", labels.optJSONObject("entity_component") ?: JSONObject()), true, domains)
        HaDisplay.applyTranslations(JSONObject().put("resources", labels.optJSONObject("entity") ?: JSONObject()), false, platforms)
    }

    /**
     * HA's compressed `subscribe_entities` event for fixture or `before` states: each entity added (`a`) with its state
     * and attributes, or removed (`r`) when it's `null`.
     */
    private fun fixtureEvent(states: JSONObject, nowMs: Long? = null): JSONObject {
        val added = JSONObject()
        val removed = org.json.JSONArray()
        for (id in states.keys()) {
            val st = states.optJSONObject(id)
            if (st == null) removed.put(id)
            else {
                val raw = st.optString("state")
                val attrs = st.optJSONObject("attributes") ?: JSONObject()
                val state = JSONObject().put("s", raw).put("a", attrs)
                if (nowMs != null) {
                    // Only states may be literal @ text (e.g. @standby), as in fakehome.py resolve_state().
                    state.put("s", runCatching { fixtureTime(raw, nowMs) }.getOrDefault(raw))
                    state.put("a", fixtureValue(attrs, nowMs))
                    val now = nowMs / 1000.0
                    state.put("lc", now + fixtureOffsetSeconds(st.optString("last_changed", "-3600")))
                    if (st.has("last_updated")) state.put("lu", now + fixtureOffsetSeconds(st.getString("last_updated")))
                }
                added.put(id, state)
            }
        }
        return JSONObject().put("a", added).put("r", removed)
    }

    private fun renderWithDisplay(
        case: ParityCase,
        ref: ParityReference?,
        drawBitmap: Boolean,
        drawIslands: Boolean,
        probeDisabledTaps: Boolean,
        keepServing: Boolean,
    ): VitroRender {
        // Each reference is a fresh HA page: its timeline's generic state colors start over.
        dev.glassworks.engine.vitro.cards.HaTimelineChart.resetGenericColors()
        val store = EntityStore()
        val clock = ref?.now ?: case.frontendFixture?.let { fixtureNowMs }
        // A transition case draws its first states, then the change (below); any other case draws HA's states.
        val before = ref?.statesBefore
        val images = ParityImageEntities()
        (before ?: ref?.states)?.let { if (it.length() > 0) store.applyCompressedEvent(JSONObject().put("a", images.withTokens(it))) }
        // A reference's states are every one HA's page held for the case's entities: one it had none for doesn't exist
        // in HA, as the first event of the view's subscription tells Vitro on a panel (a tile's "Entity not found").
        // Frontend-only sweeps have no capture. Seed their store for the accessibility walk (#2477).
        if (ref != null) store.markSnapshot(emptySet())
        else case.frontendFixture?.optJSONObject("states")?.let { store.applyCompressedEvent(fixtureEvent(it, clock)) }
        // A state-change case: the `before` states first ([ParityCase.before]).
        case.before?.let { store.applyCompressedEvent(fixtureEvent(it.getJSONObject("states"))) }
        val templates = ref?.templates.orEmpty()
        val asked = CopyOnWriteArrayList<String>()
        val missing = CopyOnWriteArrayList<String>()
        // The config Vitro reads, with the version of the HA that drew the reference: Vitro draws what that release's
        // frontend draws (HaRelease), so a reference from an older HA still compares like for like. An island's card
        // reads it on every render too (Mushroom 5.3 draws nothing without it).
        val haConfig = JSONObject((shared?.haConfig ?: JSONObject()).toString()).apply {
            if (case.device?.generated == true) put("state", "RUNNING")
            case.components?.let { put("components", it) }
            (ref?.json?.optString("haVersion")?.takeIf { it.isNotBlank() && it != "?" } ?: shared?.haVersion?.takeIf { it != "?" })
                ?.let { put("version", it) }
        }
        val ws = ParityWs(ref?.ws)
        val main = android.os.Handler(Looper.getMainLooper())
        val serviceCalls = CopyOnWriteArrayList<String>()
        val needsFrontend = CopyOnWriteArrayList<String>()
        // An island's card that reads HA's REST history itself (apexcharts-card, mini-graph-card) gets HA's answer to
        // the same URL from the fixture server; one HA's page never fetched fails the case (ws.unmatched).
        FixtureHttp(File(root, "assets"), ref?.imagesHaMissing.orEmpty(), File(root, "fixtures"), restHistory = ws::restHistoryHttp,
            imageAt = images::pictureAt, serveStartPage = case.device != null && case.resources.any { it.type == "module" }).let { http ->
            currentHttp = http
            try {
            // A case whose islands are drawn (`islands: true`): every pinned card is a Lovelace resource, as on a panel,
            // and Vitro's own island server and bridge serve its islands, which Chromium draws (ParityIslands).
            val islands = case.islands && drawIslands
            val islandServer = if (islands) ParityIslands.server(http.base) else null
            val view = VitroView(activity, store, Color.BLACK)
            view.layerPool.cardLayers = LayerPool.CardLayers.forTotalMem(frame.memTotalKb * 1024)
            // The dashboard's resources, as the engine sets them on a panel: every view build's cards get them.
            view.resourcesList = if (case.islands) case.resources + ParityIslands.resources else case.resources
            view.useTestSession(
                testSession(
                    haBase = http.base,
                    // A two-way camera's case (#2880): a WebRTC player that can talk and never plays, as CameraTalkProbe says,
                    // and the fake's HLS of its still, which plays as HA's does in the host capture (#2967).
                    cameraPlayers = if (case.cameraCanTalk || case.moreInfoCameraTalk != null) {
                        dev.glassworks.engine.vitro.camera.CameraPlayers(mapOf(
                            dev.glassworks.engine.vitro.camera.CameraStreamKind.WEB_RTC to dev.glassworks.engine.vitro.device.CameraTalkProbe.webRtc,
                            dev.glassworks.engine.vitro.camera.CameraStreamKind.HLS to
                                ParityStillStream.factory(activity, File(root, "fixtures")) { id -> store[id]?.entityPicture },
                        ))
                    } else null,
                    store = store,
                    accessToken = { if (islands) ParityIslands.TOKEN else null },
                    islandServer = islandServer,
                    openIslandPage = if (islands) ({ _ -> ParityIslands.page(activity) }) else null,
                    haConfig = { haConfig },
                    pageStorage = { case.device?.storage ?: case.storage },
                    pageUrl = { case.panel.takeIf { case.device != null } },
                    // HA's registries, which an island's card reads as `hass.entities` and `hass.devices` (Bubble Card's
                    // state at the entity's display precision, Mushroom's names): what HA's page had for the case's
                    // entities (the reference's display block), as VitroEngine feeds them to an island on a panel.
                    watchRegistries = if (islands) ({ onChange ->
                        val set = ParityIslands.registries(ref?.display ?: case.frontendFixture)
                        main.post { onChange(set) }
                        ({ })
                    }) else ({ _ -> ({ }) }),
                    // The user HA's page drew for (a `user` condition names its id): an administrator, unless the
                    // reference says it wasn't one.
                    haUser = { JSONObject().put("is_admin", ref?.json?.optJSONObject("user")?.optBoolean("is_admin", true)
                        ?: case.frontendFixture?.optBoolean("admin", true) ?: true).put("name", HOME_USER_NAME)
                        .put("id", home.getJSONObject("user").getString("id")) },
                    callService = { domain, service, data, _ -> serviceCalls += "$domain.$service ${data ?: ""}".trim() },
                    // An island whose card draws with HA's elements the page lacks: on a panel its view goes to HA's frontend.
                    needsFrontend = { _, card, tags, _ -> needsFrontend += "${card.type}: ${tags.joinToString()}" },
                    navigate = {},
                    openMoreInfo = {},
                    // HA's REST history, as mini-graph-card read it in HA's page (`rest/history/period` in the reference).
                    fetchHistory = { ids, hours, done -> ws.restHistory(ids, hours, clock ?: System.currentTimeMillis()) { main.post { done(it) } } },
                    fetchHistoryUntil = { ids, hours, endMs, done -> ws.restHistory(ids, hours, endMs) { main.post { done(it) } } },
                    fetchStateHistory = { id, hours, endMs, value, done ->
                        ws.restHistory(listOf(id), hours, endMs ?: clock ?: System.currentTimeMillis(), { value }) { main.post { done(it[id].orEmpty()) } }
                    },
                    callWs = { msg, done ->
                        val answer = case.device?.answer(msg)
                        when {
                            answer != null -> main.post { done(true, answer, null) }
                            // A service a card calls over the socket (a to-do item's checkbox): what the disabled-control
                            // probe counts, answered as HA would.
                            msg.optString("type") == "call_service" -> {
                                serviceCalls += "${msg.optString("domain")}.${msg.optString("service")} ${msg.optJSONObject("service_data") ?: ""}".trim()
                                main.post { done(true, JSONObject(), null) }
                            }
                            // Every entity's state, as the add-target picker reads them (#1736): the states HA's page
                            // held, the reference's (HA's page keeps them from `subscribe_entities`, never asking).
                            case.panel != null && msg.optString("type") == "get_states" ->
                                main.post { done(true, statesAnswer(ref?.states), null) }
                            // The registry entries a calendar card reads its colors from (HA's page reads the whole registry,
                            // which a reference doesn't keep): the case's own, as the fake HA has them.
                            msg.optString("type") == "config/entity_registry/get_entries" ->
                                main.post { done(true, registryOptions(root, case.id), null) }
                            // One entity's entry, which a card on a page reads (an alarm's default code): the fixture's, as the
                            // fake HA answers. A More Info case's reference records its own.
                            msg.optString("type") == "config/entity_registry/get" && ws.find(msg) == null -> {
                                val entry = registryOptions(root, case.id).optJSONObject(msg.optString("entity_id"))
                                main.post { if (entry != null) done(true, entry, null) else done(false, null, JSONObject().put("code", "not_found")) }
                            }
                            // Whether there's an energy dashboard to link to (HA's page has its panels from the start): as the
                            // fake HA has it, for a home with its energy set up.
                            msg.optString("type") == "get_panels" -> main.post { done(true, panels(root, case.id), null) }
                            // HA's icon data, which an island's card asks for itself (Bubble Card resolves an entity's
                            // icon from `frontend/get_icons`): what HA gave the page for the case's domains and
                            // integrations (the reference's display icons), as HA answers the card on a panel.
                            islands && msg.optString("type") == "frontend/get_icons" ->
                                main.post { done(true, iconsAnswer(msg, ref?.json?.optJSONObject("display")?.optJSONObject("icons")), null) }
                            // An island card's own command HA's page never made for it (Bubble Card's module list): HA's
                            // "unknown command", not a graph call that differs.
                            islands && ws.find(msg) == null -> main.post { done(false, null, JSONObject().put("code", "unknown_command").put("message", "Unknown command.")) }
                            else -> ws.call(msg) { ok, result, error -> main.post { done(ok, result, error) } }
                        }
                    },
                    // An island page's own `hass.services` listeners (service_registered, service_removed) go to the
                    // recording like any subscription, which accepts them as HA's page's own (page-subscriptions.json).
                    // A card's own `render_template` (a Mushroom title's subtitle in an island, the updates tile's count):
                    // what HA rendered for the same template, as Vitro's own cards get it ([subscribeTemplate] below),
                    // unless the reference records full subscriptions. New Mushroom captures match every
                    // title and template chip request exactly, even when the field produced no event.
                    subscribeWs = { msg, onEvent, onError ->
                        val tpl = ws.templateKey(msg)
                        val event = case.device?.event(msg)
                        when {
                            event != null -> {
                                val deliver = Runnable { onEvent(event) }
                                main.post(deliver)
                                ({ main.removeCallbacks(deliver) })
                            }
                            tpl != null -> {
                                if (tpl !in asked) asked += tpl
                                val r = templates[tpl]
                                if (r != null) main.post { onEvent(ParityWs.templateEvent(r)) } else if (tpl !in missing) missing += tpl
                                ({ })
                            }
                            else -> ws.subscribe(msg, { main.post(it) }, onEvent, onError)
                        }
                    },
                    // HaDashboardClient's held forecast, answered from HA's own `weather/subscribe_forecast`.
                    subscribeForecast = { entityId, type, onForecast ->
                        val msg = JSONObject().put("type", "weather/subscribe_forecast").put("entity_id", entityId).put("forecast_type", type)
                        ws.subscribe(msg, { main.post(it) }, { ev ->
                            ev.optJSONArray("forecast")?.let { onForecast(dev.glassworks.engine.vitro.data.ForecastDay.parseList(it)) }
                        })
                    },
                    // HA's page drew at the pinned instant (refs/*.json "now"): the graphs' time windows end there too.
                    now = { clock ?: System.currentTimeMillis() },
                    // The pointer HA's page had: coarse when the capture emulated the frame's touch screen.
                    touch = ref?.json?.optJSONObject("viewport")?.optBoolean("touch", false) ?: (case.device != null),
                    subscribeTemplate = { tpl, onRendered ->
                        if (tpl !in asked) asked += tpl
                        val r = templates[tpl]
                        if (r != null) onRendered(r) else if (tpl !in missing) missing += tpl
                        ({})
                    },
                ),
            )
            // A Talk case (#2880): a page that can talk, as a panel's, whose host grants no microphone.
            if (case.cameraCanTalk || case.moreInfoCameraTalk != null) view.session?.cameraTalk = dev.glassworks.engine.vitro.camera.CameraTalkPage(ParityTalkHost)
            // HA's themes, with the case's own (#3438) as the fake HA served them while it captured the case.
            shared?.themes?.let { view.setThemes(ThemeCatalog.parse(case.themesFor(it), haConfig.optString("version").takeIf { v -> v.isNotEmpty() })) }
            view.setUserTheme(null, case.dark)
            // A panel case (#1736) draws over a view with nothing in it, as the panel opens over whatever was on screen.
            val dash = case.device?.dashboard(view)?.let { LovelaceParser.parseDashboard(it) }
                ?: if (case.panel != null) LovelaceParser.parseDashboard(JSONObject().put("views", org.json.JSONArray().put(JSONObject().put("path", case.id).put("cards", org.json.JSONArray()))))
                else LovelaceParser.parseDashboard(ParityStrategy.expand(case.dashboardJson(root), case, root, ref))
            view.setDashboard(dash, case.view ?: case.id)
            activity.setContentView(view)
            // A panel's window shows: what waits for it (a live camera's still) starts, as on the panel.
            dev.glassworks.engine.vitro.showWindow(activity.window.decorView)
            val w = frame.pxWidth
            if (case.panel != null) pinPanelViewport(view, w, frame.pxHeight)
            var h = frame.pxHeight
            layout(view, w, h)
            settle(view, ref, w, h)
            // A comparison (`energy_compare`), as the energy date picker's menu asks the card's collection for one.
            case.energyCompare?.let { mode ->
                view.session!!.energyCollection(case.card!!.getString("collection_key")).apply {
                    setCompare(if (mode == "yoy") dev.glassworks.engine.vitro.energy.CompareMode.YOY else dev.glassworks.engine.vitro.energy.CompareMode.PREVIOUS)
                    refresh()
                }
                settle(view, ref, w, h)
            }
            // A transition case whose reference recorded the states HA's page drew first (`statesBefore`): the
            // entities change as HA's subscription tells it, an entity HA no longer has removed, and the view draws again.
            if (before != null) {
                val after = ref.states
                val removed = org.json.JSONArray(before.keys().asSequence().filter { !after.has(it) }.toList())
                store.applyCompressedEvent(JSONObject().put("a", images.withTokens(after)).put("r", removed))
                settle(view, ref, w, h)
            } else if (case.before != null) {
                // Then the reference's states, as HA's subscription would send them, an entity it has none for removed, and the card draws again.
                ref?.states?.let { after ->
                    val removed = org.json.JSONArray(case.before.getJSONObject("states").keys().asSequence().filter { !after.has(it) }.toList())
                    store.applyCompressedEvent(JSONObject().put("a", images.withTokens(after)).put("r", removed))
                }
                layout(view, w, h)
                settle(view, ref, w, h)
            }
            // A More Info case (#885): the sheet opens over the view, as a tap on the card opens it, at the panel's size
            // (HA's dialog is shot in the window as it shows it). Its surface is the one slot.
            case.moreInfo?.let { id ->
                // A hand-off case (#1908): what Vitro hands to HA's dialog, at open or once an answer comes (a camera's
                // capabilities, replayed from HA's page). Only there: elsewhere the view has no frontend to hand off to.
                val handedOff = ArrayList<Pair<String, String>>()
                // HA's dialog is captured with `prefers-reduced-motion: reduce` (capture.mjs): Android's equivalent,
                // "Remove animations", while the sheet draws (a vacuum's robot stands still, as HA's does).
                val resolver = activity.contentResolver
                val scale = android.provider.Settings.Global.getFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
                android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
                try {
                    if (case.moreInfoHandoff) view.onMoreInfoInFrontend = { _, entity, reason, _ -> handedOff += entity to reason }
                    if (case.device?.spec?.optString("more_info_tab")?.startsWith("details") == true) view.openMoreInfoDetails(id)
                    else view.openMoreInfo(id)
                    // HA's page has its sidebar, and an administrator so the gear and the menu (#2473). There's nowhere to go here.
                    (0 until view.childCount).map(view::getChildAt).filterIsInstance<dev.glassworks.engine.vitro.cards.MoreInfoSheet>().lastOrNull { it.inFrontend == null }?.let { sheet ->
                        sheet.inFrontend = { _, _, _ -> }
                        sheet.actions.sidebarInView = true
                        sheet.actions.refresh()
                    }
                    settle(view, ref, w, h)
                    // With a reference only: without one (collecting templates) the vacuum has no state, and its view
                    // asks for none.
                    if (ref != null && case.moreInfoLightColor) {
                        val sheet = view.openSheet ?: error("$id: the light dialog didn't open")
                        val label = HaText.ui("ui.dialogs.more_info_control.light.color")
                        ParityViews.all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.LightModeButton>()
                            .single { it.isShown && it.contentDescription == label }.performClick()
                        settle(view, ref, w, h)
                        // A group's member at the bottom; a single light has none (#3087).
                        if (store[id]?.attributes?.get("entity_id") is List<*>) {
                            check(ParityViews.all(sheet).any { it.isShown && it.tag == "tile-feature:light-color" })
                            ParityViews.all(sheet).filterIsInstance<ScrollView>().single { it.isShown }.apply { scrollTo(0, getChildAt(0).height) }
                            settle(view, ref, w, h)
                        }
                    }
                    if (ref != null) case.moreInfoCleanAreas?.let { picks -> openCleanAreas(view, case.id, picks) { settle(view, ref, w, h) } }
                    // A Talk case (#2880): the sheet's microphone row in the case's state, as HA's dialog is told it.
                    if (ref != null || case.device != null) case.moreInfoCameraTalk?.let { talk ->
                        val sheet = view.openSheet ?: error("$id: the camera dialog didn't open")
                        ParityViews.all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.CameraTalkRow>().singleOrNull { it.isShown }
                            ?.probeMicrophone(dev.glassworks.engine.vitro.device.CameraTalkProbe.state(talk), dev.glassworks.engine.vitro.device.CameraTalkProbe.level(talk))
                            ?: error("${case.id}: Vitro's camera sheet shows no Talk row")
                        settle(view, ref, w, h)
                    }
                } finally {
                    android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, scale)
                    // Whatever the open did, the recorder goes with it: no later case's hand-off lands in this list.
                    if (case.moreInfoHandoff) view.onMoreInfoInFrontend = null
                }
                if (case.moreInfoHandoff) {
                    val reason = handedOff.lastOrNull { it.first == id }?.second
                    // Checked against the reference's states only: collecting templates (no reference yet) has none,
                    // and a hand-off can hang on them (an update's BACKUP bit). What the open asked for still counts.
                    if (ref != null) check(reason != null && view.openSheet == null) {
                        "${case.id}: Vitro drew its own sheet for $id, where the case says it hands More Info to HA's dialog"
                    }
                    return VitroRender(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), frame.density, emptyList(), emptyList(), view,
                        asked.toList(), missing.toList(), http.missing.toList(), ws.unmatched.toList(), handedOff = reason)
                }
                val sheet = view.openSheet ?: error("${case.id}: the More Info sheet didn't open")
                if (case.cardZoom && ref != null) {
                    check(CardZoomStep.zoom(sheet)) { "${case.id}: no chart to zoom" }
                    settle(view, ref, w, h)
                }
                val surface = sheet.surface
                // Template collection reads the previous ref before HA can replace its measurements.
                if (ref != null && !ParityFiles.collect) {
                    ParityViews.checkToggleButtons(id, ref.json.optJSONArray("slots")?.optJSONObject(0), surface)
                }
                val bmp = if (drawBitmap) {
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                        Canvas(it).apply { drawColor(Color.BLACK) }.also { c -> withoutFadedBars(view); view.draw(c) }
                    }
                } else Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                val (x, y) = ParityViews.offsetIn(view, surface)
                val d = frame.density.toDouble()
                val slot = CssRect(x / d, y / d, surface.width / d, surface.height / d)
                return VitroRender(bmp, frame.density, listOf(slot), listOf(surface), view, asked.toList(), missing.toList(), http.missing.toList(), ws.unmatched.toList())
            }
            // A panel case (#1736): HA's History panel over the view, at the instant HA's page drew, as tall as HA's page
            // grew to show all of it (capture.mjs). The panel is the one slot.
            case.panel?.takeUnless { case.device?.generated == true }?.let { url ->
                // In HA's wide layout beside its sources pane on a frame wider than HA's narrow breakpoint.
                val now = ref?.now ?: System.currentTimeMillis()
                val ok = if (url.substringBefore('?') == "/todo") view.showTodoPanel(url, {}, {})
                else if (url.startsWith("/media-browser/")) view.showMediaPanel(dev.glassworks.engine.vitro.panels.MediaRoute.parse(url)!!) {}
                else if (url == "/calendar") view.showCalendarPanel(url, {})
                else view.showRecorderPanel(url, now, {}, {}, {},
                    query = case.recorderQuery(now),
                    wide = frame.width > dev.glassworks.engine.vitro.panels.NativePanels.NARROW_MAX_CSS,
                    worker = java.util.concurrent.Executor { it.run() })
                check(ok) { "${case.id}: the panel needs the view's session" }
                h = max(h, ref?.json?.optJSONObject("docSize")?.optDouble("height")?.let { Math.round(it * frame.density).toInt() } ?: 0)
                layout(view, w, h)
                settle(view, ref, w, h)
                val panel = view.nativePanel ?: error("${case.id}: the panel didn't open")
                // The case's step (`panel_action`): Add target in the sources pane opens the picker, then its search.
                if (case.panelAction == "add_target") {
                    val add = dev.glassworks.engine.vitro.data.HaText.ui("ui.components.target-picker.add_target")
                    ParityViews.all(panel).firstOrNull { it.contentDescription?.toString() == add }?.performClick()
                        ?: error("${case.id}: the sources pane has no Add target")
                    settle(view, ref, w, h)
                    val picker = (panel as RecorderPanelView).shownPicker ?: error("${case.id}: the add-target picker didn't open")
                    case.panelSearch?.let { picker.type(it); settle(view, ref, w, h) }
                }
                if (case.panelAction == "zoom") {
                    val zoom = ParityViews.all(panel).filterIsInstance<dev.glassworks.engine.vitro.panels.HistoryZoom>().single()
                    zoom.show(40.0, 60.0)
                    settle(view, ref, w, h)
                    // Two pages that aren't zoomed would match too. Collecting templates (no reference yet) may have no charts.
                    check(ref == null || zoom.zoom == dev.glassworks.engine.vitro.cards.ChartZoom(40.0, 60.0)) { "${case.id}: the charts aren't zoomed: ${zoom.zoom}" }
                }
                // Template collection has no HA snapshot yet. Filters have no templates and need HA metadata.
                val filterKey = when (case.panelAction) {
                    "filter_types", "filter_types_scrolled" -> "ui.components.filter-entity-types.caption"
                    "filter_integrations" -> "ui.panel.config.integrations.caption"
                    "filter_causes" -> "ui.components.logbook.cause_filter.caption"
                    else -> null
                }
                if (filterKey != null && ref != null) {
                    val label = dev.glassworks.engine.vitro.data.HaText.ui(filterKey)
                    ParityViews.all(panel).first { it.contentDescription == label }.performClick()
                    settle(view, ref, w, h)
                    case.panelSearch?.let {
                        val input = ParityViews.all(panel).filterIsInstance<android.widget.EditText>().single()
                        input.requestFocus()
                        input.setText(it)
                        settle(view, ref, w, h)
                    }
                    if (case.panelAction == "filter_types_scrolled") {
                        val pane = ParityViews.all(panel).filterIsInstance<dev.glassworks.engine.vitro.panels.SourcesPaneView>().single()
                        ParityViews.all(pane).filterIsInstance<ScrollView>().single().scrollTo(0, h)
                        settle(view, ref, w, h)
                    }
                }
                // With the picker over it, the whole view is the slot: the picker isn't inside the panel.
                val slotView: View = if (case.panelAction == "add_target") view else panel
                val bmp = if (drawBitmap) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(Color.BLACK) }.also { c -> withoutFadedBars(view); view.draw(c) } }
                    else Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                val (x, y) = ParityViews.offsetIn(view, slotView)
                val d = frame.density.toDouble()
                return VitroRender(bmp, frame.density, listOf(CssRect(x / d, y / d, slotView.width / d, slotView.height / d)), listOf(slotView), view,
                    asked.toList(), missing.toList(), http.missing.toList(), ws.unmatched.toList())
            }
            // Like a full-page screenshot: as tall as the content.
            val scroll = ParityViews.all(view).filterIsInstance<ScrollView>().firstOrNull { it.isShown && it.childCount > 0 }
            // HA's page may run longer than its cards (its view's bottom padding): lay Vitro out as tall, so the
            // extra is compared as page background, not as a missing strip. Card bounds still tell the two apart.
            val haPageH = ref?.json?.optJSONObject("docSize")?.optDouble("height")?.let { Math.round(it * frame.density).toInt() } ?: 0
            val contentH = max(scroll?.getChildAt(0)?.height ?: h, haPageH)
            if (contentH > h) {
                h = contentH
                layout(view, w, h)
                settle(view, ref, w, h)
            }
            fun draw(): Bitmap {
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                // What shows through where Vitro paints nothing (a radial backdrop's transparent stops): the window
                // behind the engine, black like the kiosk's.
                val c = Canvas(b)
                c.drawColor(Color.BLACK)
                withoutFadedBars(view)
                view.draw(c)
                // A tapped chart's box is a window over this one.
                dev.glassworks.engine.vitro.cards.ChartTips.placed?.let { (box, at) ->
                    val from = IntArray(2).also(view::getLocationInWindow)
                    layout(box, at.width(), at.height())
                    c.translate((at.left - from[0]).toFloat(), (at.top - from[1]).toFloat())
                    box.draw(c)
                }
                return b
            }
            case.cardTap?.takeIf { ref != null }?.let { tap ->
                val content = scroll?.getChildAt(0) ?: view
                val card = ParityViews.cardSlots(content, emptyList()).firstOrNull() ?: error("${case.id}: no card to tap")
                val (x, y) = ParityViews.offsetIn(view, card)
                val at = tap.point(x.toFloat(), y.toFloat(), card.width.toFloat(), card.height.toFloat())
                CardTapStep.send(at) { view.dispatchTouchEvent(it) }
                settle(view, ref, w, h)
            }
            if (case.cardZoom && ref != null) {
                check(CardZoomStep.zoom(scroll?.getChildAt(0) ?: view)) { "${case.id}: no chart to zoom" }
                settle(view, ref, w, h)
            }
            val islandTexts = HashMap<View, String>()
            // A tapped chart's box is gone when its words are read.
            dev.glassworks.engine.vitro.cards.ChartTips.run { owner?.let { islandTexts[it] = showing!!.words } }
            val bmp: Bitmap = when {
                islands -> try {
                    // A web card inside a Bubble pop-up needs its page open before we draw the islands.
                    case.device?.spec?.opt("popup")?.let { hash ->
                        dev.glassworks.engine.vitro.device.PopUpStep.open(view, hash.toString())
                        settle(view, ref, w, h)
                    }
                    // island-shot.mjs fixes Date at ref.now. A frozen VitroClock would also inject the
                    // device clock, advancing it 1 ms per read and changing the graph history requests.
                    if (ref != null) VitroClock.reset()
                    val (shot, why) = ParityIslands.shoot(
                        view, frame.density, case.dark, ref,
                        relayout = {
                            // The pages have finished. Pin native clock cards again before the final layout.
                            if (ref != null) VitroClock.freeze(ref.now)
                            settle(view, ref, w, h)
                        },
                        bitmapAfter = ::draw, texts = islandTexts,
                    )
                    shot ?: error("${case.id}: islands: $why")
                } finally {
                    islandServer?.stop()
                }
                drawBitmap -> draw()
                else -> Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            }
            // panelViewSlots needs the frame around the card, as in VitroDump. Its child is already the card.
            val content = if (scroll is dev.glassworks.engine.vitro.ui.PanelScrollView) scroll
                else scroll?.getChildAt(0) ?: view.viewCache[view.currentViewIndex] ?: view
            val overlay = (0 until view.overlayLayer.childCount).map { view.overlayLayer.getChildAt(it) }.firstOrNull { it.visibility == View.VISIBLE }
            val pinned = (overlay as? ViewGroup)?.let { g -> (0 until g.childCount).map { g.getChildAt(it) } }.orEmpty()
            val slotViews = ParityViews.cardSlots(content, pinned)
            val slots = slotViews.map { s ->
                val (x, y) = ParityViews.offsetIn(view, s)
                CssRect(x / frame.density.toDouble(), y / frame.density.toDouble(), s.width / frame.density.toDouble(), s.height / frame.density.toDouble(), VitroDump.badgeCorners(s, frame.density))
            }
            // HA's card disables every control it has after the change (an entity gone unavailable): a tap on each of
            // Vitro's controls in it must call no service. Tapped after the shot, so the picture is the one HA drew.
            val disabledTaps = if (!probeDisabledTaps) emptyList() else ref?.controls?.takeIf { it.optInt("total") > 0 && it.optInt("enabled") == 0 }?.let {
                serviceCalls.clear()
                for (s in slotViews) {
                    for (v in ParityViews.all(s).toList()) {
                        if (v === s || !v.isShown || !v.isEnabled || !v.isClickable) continue
                        // the card's own surface opens More Info, as HA's does: not a control
                        if (v.width >= s.width - 2 && v.height >= s.height - 2) continue
                        // nor is a tile's icon: HA's `ha-tile-icon` keeps its action, and the capture doesn't count it
                        if (ParityViews.ancestors(v).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().any { it.isIconView(v) }) continue
                        v.performClick()
                        shadowOf(Looper.getMainLooper()).idle()
                    }
                }
                serviceCalls.toList()
            }.orEmpty()
            return VitroRender(bmp, frame.density, slots, slotViews, view, asked.toList(), missing.toList(), http.missing.toList(), ws.unmatched.toList(), islandTexts, disabledTaps, needsFrontend.distinct())
            } finally {
                dev.glassworks.engine.vitro.cards.ChartTips.close()
                if (!keepServing) stopServing()
            }
        }
    }

    /**
     * Lays [v] out at [w] x [h]. A render taller than the panel (a full page, like HA's screenshot) keeps the pinned
     * cards' overlay at the panel's own size, as on the device: a `position: fixed` card stays anchored to the
     * panel's edges (HA's page is captured at scroll 0, where its fixed cards sit too), not to the content's.
     */
    private fun layout(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val overlay = (v as? VitroView)?.overlayLayer ?: return
        val panelH = minOf(h, frame.pxHeight)
        overlay.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(panelH, View.MeasureSpec.EXACTLY))
        overlay.layout(0, 0, w, panelH)
        afterLayout?.invoke(v)
    }

    /**
     * Runs the main looper (animations end, posted work runs), then keeps running it until every image load has
     * reached its card, or fails the case after [IMAGE_TIMEOUT_MS].
     */
    private fun step(view: View, sleepMs: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        if (sleepMs > 0L) Thread.sleep(sleepMs)
        layout(view, view.width, view.height)
    }

    private fun hasPendingWork(view: View): Boolean =
        ownImageLoads() > 0 ||
            ownFontLoads() > 0 ||
            GraphWork.pending.get() > graphAtStart ||
            dev.glassworks.engine.vitro.cards.MediaControlCardView.pendingColorExtractions.get() > 0 ||
            (view as? VitroView)?.buildInProgress == true

    /**
     * HA's answer to `frontend/get_icons` from [icons] (a reference's `display.icons`): `entity_component` gives every
     * domain's icons the capture kept, `entity` the integration's (`{resources: {<integration>: …}}`).
     */
    private fun iconsAnswer(msg: JSONObject, icons: JSONObject?): JSONObject {
        val resources = when (msg.optString("category")) {
            "entity_component" -> icons?.optJSONObject("entity_component") ?: JSONObject()
            "entity" -> msg.optString("integration").takeIf { it.isNotEmpty() }
                ?.let { JSONObject().put(it, icons?.optJSONObject("entity")?.optJSONObject(it) ?: JSONObject()) } ?: JSONObject()
            else -> JSONObject()
        }
        return JSONObject().put("resources", resources)
    }

    /**
     * Where this renderer's own picture loads start ([ownImageLoads]): [settle] and [drainPending] wait for those, not
     * for every load counted in the process.
     *
     * [VitroCardContext.pendingImageLoads] is one count for the whole test process. A load hands its picture back
     * through the main looper, and Robolectric drops a test's pending main-looper messages when the test ends, so a load
     * whose answer was already posted when its test ended is never counted down. Waiting for 0 then times out every
     * parity render after it (CI, exp/vitro run 47094986531: FontViewsTest and three ParityHarnessSelfTest renders,
     * "1 image … still pending after 10000 ms", each passing on its own). A load still on the image pool when its test
     * ended, or when an earlier case in the same test timed out on it, does land, in this render's looper: a floor taken
     * before it landed would let its count-down stand in for this render's own picture, so it's waited for first
     * ([landInFlightImages]).
     *
     * Landing waits only [landingMs], though, and a load can stay in flight longer (a fetch's redirects and timeouts, the
     * spool's wait): counted as lost, it lands later and its count-down could still stand in for this render's own. So
     * the floor is by identity: Vitro's loads are named ([ImageLoads]), each with its start, and this renderer's own are
     * the named ones started since [loadsSince]. Counts a test makes without a name are taken by difference from
     * [unnamedAtStart].
     *
     * The floor is taken when this renderer is made and again when a render starts. A drain with no render first
     * (A11yCorpusRetentionTest) once took a floor of 0 and waited for every load earlier tests had lost, timing out
     * with all of them named (#2199, CI run 50015989377).
     */
    private var loadsSince = 0L
    private var unnamedAtStart = 0

    /** The font jobs earlier tests lost, as of the same moment: only those above them are this renderer's ([fontWorkLeft], #4889). */
    private var fontAtStart = 0

    /** The graph jobs earlier tests lost, as of the same moment: only those above them are this renderer's ([graphWorkLeft]). */
    private var graphAtStart = 0

    private fun unnamedImageLoads(): Int = VitroCardContext.pendingImageLoads.get() - ImageLoads.size

    private fun takeImageFloor() {
        loadsSince = System.nanoTime()
        unnamedAtStart = unnamedImageLoads()
        fontAtStart = fontWorkLeft()
        graphAtStart = graphWorkLeft()
    }

    /** This renderer's own picture loads still in flight: named ones started since its floor, and unnamed counts above it. */
    private fun ownImageLoads(): Int = ImageLoads.startedSince(loadsSince) + maxOf(0, unnamedImageLoads() - unnamedAtStart)

    /** This renderer's own font jobs still in flight: those above the floor taken after earlier in-flight work landed (#4889). */
    private fun ownFontLoads(): Int = maxOf(0, WebFonts.pending.get() - fontAtStart)

    init {
        takeImageFloor()
    }
    private var caseId = "parity"
    @Volatile private var currentHttp: FixtureHttp? = null

    /**
     * Closes the case's picture server, which [render] leaves open with `keepServing` for a caller that goes on using the
     * view, and gives the pictures it was asked for and didn't have. A closed server's port is soon another test process's:
     * the accessibility walk's More Info sheets asked a closed one for their pictures, and the case the comparison was
     * drawing in the process beside it failed for a picture it never asked for (#3936).
     */
    internal fun stopServing(): List<String> {
        val http = currentHttp ?: return emptyList()
        currentHttp = null
        http.close()
        return http.missing.toList()
    }

    /**
     * Runs the main looper until every picture load already counted has landed, for up to [landingMs] (none of this
     * render's own has started yet), and returns what's left: loads that will never land, remembered in
     * [lostImageLoads] so later renders don't wait for them again.
     */
    private fun landInFlightImages(): Int {
        val count = VitroCardContext.pendingImageLoads
        if (count.get() > lostImageLoads) {
            val until = System.nanoTime() + landingMs * 1_000_000L
            while (count.get() > lostImageLoads && System.nanoTime() < until) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
                Thread.sleep(10)
            }
        }
        // More than before: those are lost too. Fewer: a load counted as lost did land after all (it can't go below 0).
        // One counted as lost can still land later only when a case timed out with more slow loads than the pool runs
        // at once (3 threads, up to 13 s each); that case has already failed the run.
        lostImageLoads = count.get().coerceAtLeast(0)
        return lostImageLoads
    }

    /**
     * Drains every async image, font, graph, color-extraction and sliced-build job started on [view] through the main
     * looper so none outlives the activity or leaks into the next case's [settle] (#2199).
     */
    internal fun drainPending(view: View, timeoutMs: Long = IMAGE_TIMEOUT_MS) {
        // Images load on a pool and reach their card through the main looper: run it until none is in flight, so a
        // late image can't leave a card drawn without its picture or spill into the next case's settle.
        val startedAt = System.nanoTime()
        // Web fonts too: the view draws again in a font once it has arrived, as HA's page swaps it in. And graph
        // data, which statistics charts build and down-sample off the main thread. And a masonry view's cards, which
        // a slow build adds a slice per frame (SlicedBuild): the shot is of the finished view.
        while (hasPendingWork(view)) {
            val effectiveTimeoutMs = if (timeoutMs == IMAGE_TIMEOUT_MS && currentHttp?.servedOversized?.get() == true) {
                OVERSIZED_IMAGE_TIMEOUT_MS
            } else {
                timeoutMs
            }
            if (System.nanoTime() - startedAt > effectiveTimeoutMs * 1_000_000L) {
                throw IllegalStateException(
                    "$caseId: ${ownImageLoads()} image, ${ownFontLoads()} font and ${GraphWork.pending.get() - graphAtStart} graph job(s) still pending after $effectiveTimeoutMs ms" +
                        (if ((view as? VitroView)?.buildInProgress == true) "; the masonry build still adding cards" else "") +
                        (if (ownFontLoads() > 0) "; fonts: ${WebFonts.describe()}" else "") +
                        // Which pictures, from where, since when: the count alone can't say which load hung (#2199).
                        "; image loads: ${ImageLoads.describe()}",
                )
            }
            if (ownImageLoads() > 0) {
                // Delivery is a main-thread post. Advancing virtual time here can start the next
                // LiveCameraFeed poll while waiting for this snapshot to finish in real time.
                shadowOf(Looper.getMainLooper()).idle()
                if (ownImageLoads() > 0) Thread.sleep(10L)
            } else {
                step(view, 10L)
            }
        }
    }

    /**
     * Runs the case until it has settled, then lays [view] out at [w] x [h] again: the window's own pass, which runs
     * with the looper, sizes it to the activity's content area (the panel less Robolectric's system bars), and drawn
     * at that height the page's bottom would stay black. The kiosk has no system bars.
     */
    private fun settle(view: View, ref: ParityReference?, w: Int, h: Int) {
        // Advance virtual looper time without burning wall-clock sleep when no background task is in flight;
        // real async work (images, web fonts, graphs, sliced builds) is polled below.
        repeat(8) { step(view, if (hasPendingWork(view)) 10L else 0L) }
        drainPending(view, settleTimeoutMs)
        // The clock shows the instant HA's page was frozen at (refs/*.json "now"); an analog clock also holds its
        // hands at 0 deg as capture.mjs's FREEZE_JS cancels HA's infinite `ha-clock-rotate` CSS animation.
        ref?.let { r ->
            val allViews = ParityViews.all(view)
            allViews.filterIsInstance<ClockCardView>().forEach { it.renderAt(Date(r.now)) }
            allViews.filterIsInstance<AnalogClockCardView>().forEach {
                it.renderAt(Date(r.now))
                it.holdStill()
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        layout(view, w, h)
        (view as? VitroView)?.backdropController?.glass?.let { awaitGlass(view, it, w, h) }
    }

    /**
     * A theme's glass shows the page's background, blurred on a thread of its own for the page's size, and follows its cards before each
     * frame. After [settle]'s last layout no frame comes, so it would keep the window's lower page, or none at all, by how fast that thread was.
     */
    private fun awaitGlass(view: VitroView, glass: dev.glassworks.engine.vitro.ui.CardGlass, w: Int, h: Int) {
        val until = System.nanoTime() + IMAGE_TIMEOUT_MS * 1_000_000L
        glass.onPreDraw()
        while (glass.late) {
            check(System.nanoTime() < until) { "$caseId: the blurred background behind the cards isn't there after $IMAGE_TIMEOUT_MS ms" }
            Thread.sleep(5L)
            shadowOf(Looper.getMainLooper()).idle()
            layout(view, w, h)
            glass.onPreDraw()
        }
    }
}

/**
 * `get_states`' answer from a reference's states (`subscribe_entities`' compressed `{s, a, lc, lu}` by entity id): each
 * as HA's state object, `{entity_id, state, attributes}`, in the reference's order.
 */
internal fun statesAnswer(states: JSONObject?): org.json.JSONArray {
    val out = org.json.JSONArray()
    if (states == null) return out
    for (id in states.keys()) {
        val s = states.optJSONObject(id) ?: continue
        out.put(JSONObject().put("entity_id", id).put("state", s.optString("s")).put("attributes", s.optJSONObject("a") ?: JSONObject()))
    }
    return out
}

/**
 * A whole-page capture uses the panel viewport even while Robolectric drains the main looper.
 * MATCH_PARENT briefly gives it the activity window minus system bars. On the S1 this makes Android
 * scroll a focused search into view and keep the offset after the full-size layout is restored.
 */
internal fun pinPanelViewport(view: View, width: Int, height: Int) {
    view.layoutParams = view.layoutParams.apply {
        this.width = width
        this.height = height
    }
}

/** A Talk case's page host (#2880): it grants no microphone permission and never hands Assist's microphone over. */
private object ParityTalkHost : dev.glassworks.engine.PageHost {
    override fun onPageStart(url: String) {}
    override fun onPageStop(success: Boolean) {}
    override fun onFirstPaint() {}
    override fun onLocationChange(url: String?) {}
    override fun redirect(url: String): String? = null
    override fun onContentGone(killed: Boolean) {}
    override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
    override fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit { ready(false); return {} }
    override fun trusts(url: String): Boolean = false
    override fun onConnect(port: dev.glassworks.engine.PagePort) {}
    override fun onPortMessage(port: dev.glassworks.engine.PagePort, message: org.json.JSONObject) {}
}

/** Each entity's registry options in case [id]'s fixture (`entities[].op`), as `config/entity_registry/get_entries` gives them. */
private fun registryOptions(root: java.io.File, id: String): JSONObject {
    val out = JSONObject()
    val entities = fixture(root, id)?.optJSONArray("entities") ?: return out
    for (i in 0 until entities.length()) entities.getJSONObject(i).let { e -> out.put(e.getString("ei"), JSONObject().put("options", e.optJSONObject("op") ?: JSONObject())) }
    return out
}

/** The panels the fake HA has beside its dashboards that a card asks for (fakehome.py `panels`). */
private fun panels(root: java.io.File, id: String): JSONObject =
    JSONObject().apply { if (fixture(root, id)?.has("energy_prefs") == true) put("energy", JSONObject().put("url_path", "energy")) }

private fun fixture(root: java.io.File, id: String): JSONObject? =
    java.io.File(root, "corpus/$id.json").takeIf { it.isFile }?.let { JSONObject(it.readText()).optJSONObject("fixture") }
