/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import dev.glassworks.engine.vitro.cards.AttributeLink
import dev.glassworks.engine.vitro.panels.ChartZoomBar
import dev.glassworks.engine.vitro.panels.TargetPickerView
import dev.glassworks.engine.vitro.ui.ViewFooterLayout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Per-text drawn color check on the host harness (#3608): catches small texts drawn in a wrong color (such as
 * `card_mod` `--primary-text-color` ignored in #4539, a missing button/marquee tint in #4408, or text drawn in
 * the background's own color so it disappears) that 16 px region-mean color checks miss.
 *
 * Rule (no exception list):
 * - Checks matched texts of at least [MIN_CHARS] non-whitespace characters whose box isn't cut or covered.
 * - Samples background and drawn ink directly from both bitmaps inside each text's box using primitive array
 *   sorts (no per-pixel boxing); skips when HA has no readable ink or when backgrounds differ by more than [LIMIT].
 * - If HA has readable ink (> [LIMIT] from background) and Vitro's box is flat on the same background, fails with
 *   "not visible".
 * - Links that HA leaves to Chromium's dark link color (`rgb(158, 158, 255)`) are compared against GeckoView's
 *   dark link color (`#00cadb`), which Vitro uses on purpose.
 * - Otherwise fails when drawn color differs by more than [LIMIT] levels (of 255) AND either the set color differs
 *   by more than [LIMIT] levels or all three RGB channels differ by more than [LIMIT] levels (so Chromium's
 *   single-channel subpixel fringe never trips it, while a grey/opacity mismatch like #4408 still fails).
 */
object HostTextColor {
    const val LIMIT = 16
    const val MIN_CHARS = 3
    private val CHROMIUM_DARK_LINK = intArrayOf(158, 158, 255)
    private val GECKO_DARK_LINK = rgbOf(AttributeLink.color(dark = true))
    private val RGB_RE = Regex("""^rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:[,/\s]+([\d.]+%?))?\s*\)$""")

    /** Counts of texts checked and skipped per reason during a harness run. */
    class Stats {
        val checked = AtomicInteger()
        val short = AtomicInteger()
        val cut = AtomicInteger()
        val overlap = AtomicInteger()
        val overlay = AtomicInteger()
        val masked = AtomicInteger()
        val bgDiff = AtomicInteger()
        val noInk = AtomicInteger()
        val failed = AtomicInteger()
        val entryNanos = AtomicLong()
        val checkNanos = AtomicLong()

        fun reset() {
            checked.set(0); short.set(0); cut.set(0); overlap.set(0); overlay.set(0)
            masked.set(0); bgDiff.set(0); noInk.set(0); failed.set(0)
            entryNanos.set(0); checkNanos.set(0)
        }

        fun summary(): String {
            val ms = (entryNanos.get() + checkNanos.get()) / 1_000_000L
            return "checked=${checked.get()}, failed=${failed.get()}, time=${ms}ms, skipped=(short=${short.get()}, cut=${cut.get()}, " +
                "overlap=${overlap.get()}, overlay=${overlay.get()}, masked=${masked.get()}, bg=${bgDiff.get()}, noInk=${noInk.get()})"
        }
    }

    val stats = Stats()

    /** Lightweight snapshot of one matched text run (no [View] reference retained past structure measure). */
    data class Entry(
        val text: String,
        val slot: Int,
        val haBoxPx: Rect,
        val vitroBoxPx: Rect,
        val haColor: String?,
        val vitroArgb: Int,
        val vitroAlpha: Float,
    )

    /** A text whose drawn color failed the check, with its box in crop CSS px for the diff strip. */
    data class Finding(
        val text: String,
        val slot: Int,
        val at: Rect,
        val haRgb: IntArray,
        val vitroRgb: IntArray,
        val delta: Int,
        val why: String,
    )

    /** Background and drawn stroke color read from [bmp] inside [box] (`drawn` is null when the box is flat). */
    data class Sample(val bg: IntArray, val drawn: IntArray?)

    /** Builds an [Entry] for a matched text, or null if cut, covered, too short, or unmeasurable. */
    internal fun entry(
        ref: ParityReference,
        references: List<RefText>,
        t: RefText,
        needle: String,
        vt: VitroText,
        start: Int,
        endOffset: Int,
        render: VitroRender,
        overlays: List<View>,
    ): Entry? {
        // A test's hand-made reference, with no picture to read. A case's own always has its clip: its crops fail without.
        if (!ref.json.has("clip")) return null
        val t0 = System.nanoTime()
        try {
            if (needle.count { !it.isWhitespace() } < MIN_CHARS) { stats.short.incrementAndGet(); return null }
            val refSlot = ref.slots.getOrNull(t.slot) ?: run { stats.cut.incrementAndGet(); return null }
            if (t.clipped == true || ParityCompare.haCuts(t, refSlot) || t.shown != null || t.cut != null) { stats.cut.incrementAndGet(); return null }
            if (clippedByRect(t.box, 0.0, 0.0, refSlot.w, refSlot.h)) { stats.cut.incrementAndGet(); return null }
            t.scroll?.let { sc -> if (clippedByRect(t.box, sc.x, sc.y, sc.right, sc.bottom)) { stats.cut.incrementAndGet(); return null } }
            if (overlapsSiblingText(t, references)) { stats.overlap.incrementAndGet(); return null }
            val vBoxRoot = render.rangeBoxPx(vt, start, endOffset) ?: run { stats.cut.incrementAndGet(); return null }
            if (coveredByOverlay(vt.view, vBoxRoot, render.root, overlays)) { stats.overlay.incrementAndGet(); return null }
            val clipTo = render.slotViews.getOrNull(t.slot)
            if (clipTo != null && render.isAncestorClipped(vt, clipTo, vBoxRoot)) { stats.cut.incrementAndGet(); return null }
            val d = render.density.toDouble()
            val clipPxX = (ref.clip.x * d).roundToInt()
            val clipPxY = (ref.clip.y * d).roundToInt()
            val haBoxPx = Rect(
                floor((refSlot.x + t.box.x - ref.clip.x) * d).toInt(),
                floor((refSlot.y + t.box.y - ref.clip.y) * d).toInt(),
                ceil((refSlot.x + t.box.right - ref.clip.x) * d).toInt(),
                ceil((refSlot.y + t.box.bottom - ref.clip.y) * d).toInt(),
            )
            val vitroBoxPx = Rect(
                floor(vBoxRoot.left).toInt() - clipPxX,
                floor(vBoxRoot.top).toInt() - clipPxY,
                ceil(vBoxRoot.right).toInt() - clipPxX,
                ceil(vBoxRoot.bottom).toInt() - clipPxY,
            )
            if (haBoxPx.width() < 3 || haBoxPx.height() < 3 || vitroBoxPx.width() < 3 || vitroBoxPx.height() < 3) {
                stats.cut.incrementAndGet()
                return null
            }
            val argb = textArgb(vt, start, endOffset)
            val alpha = effectiveAlpha(vt.view, render.root)
            return Entry(needle, t.slot, haBoxPx, vitroBoxPx, t.color, argb, alpha)
        } finally {
            stats.entryNanos.addAndGet(System.nanoTime() - t0)
        }
    }

    /** Shown floating overlays inside [root] (picker sheets, history zoom bar, sticky view footer) that cover underlying texts. */
    internal fun shownOverlays(root: View): List<View> =
        ParityViews.all(root).filter {
            (it is TargetPickerView || it is ChartZoomBar || it is ViewFooterLayout) &&
                it.isShown && it.width > 0 && it.height > 0 && it.alpha > 0f
        }.toList()

    /** Checks every [entries] against [ha] and [vitro] bitmaps (excluding [masks] in CSS px); returns the worst failure, or null. */
    fun check(entries: List<Entry>, ha: Bitmap, vitro: Bitmap, masks: List<Rect>, density: Float): Finding? {
        if (entries.isEmpty()) return null
        val t0 = System.nanoTime()
        try {
            val maskPx = masks.map { m ->
                Rect(floor(m.left * density).toInt(), floor(m.top * density).toInt(), ceil(m.right * density).toInt(), ceil(m.bottom * density).toInt())
            }
            var worst: Finding? = null
            for (e in entries) {
                if (maskPx.any { Rect.intersects(it, e.haBoxPx) || Rect.intersects(it, e.vitroBoxPx) }) {
                    stats.masked.incrementAndGet()
                    continue
                }
                val haSet = parseCssColor(e.haColor)
                val vRgb = rgbOf(e.vitroArgb)
                val vAlpha = ((e.vitroArgb ushr 24) / 255.0) * e.vitroAlpha.toDouble()
                val haSample = readColor(ha, e.haBoxPx, haSet?.first, haSet?.second ?: 1.0)
                val vitSample = readColor(vitro, e.vitroBoxPx, vRgb, vAlpha)
                if (haSample == null || vitSample == null || haSample.drawn == null) {
                    stats.noInk.incrementAndGet()
                    continue
                }
                if (maxDiff(haSample.bg, vitSample.bg) > LIMIT) {
                    stats.bgDiff.incrementAndGet()
                    continue
                }
                stats.checked.incrementAndGet()

                val isGeckoLink = haSet != null && maxDiff(haSet.first, CHROMIUM_DARK_LINK) <= 1 &&
                    maxDiff(vRgb, GECKO_DARK_LINK) <= 1
                val refDrawn = if (isGeckoLink) overBg(GECKO_DARK_LINK, vAlpha, vitSample.bg) else haSample.drawn

                // HA has readable ink on a matching background, but Vitro's box is flat (drawn in the background's color or hidden).
                if (vitSample.drawn == null) {
                    val delta = maxDiff(refDrawn, vitSample.bg)
                    if (delta <= LIMIT) continue
                    stats.failed.incrementAndGet()
                    if (worst == null || delta > worst.delta) {
                        val atCss = boxToCss(e.vitroBoxPx, density)
                        val why = "“${e.text.take(40)}”: not visible in Vitro (flat ${hex(vitSample.bg)} against " +
                            "${hex(refDrawn)} in ${if (isGeckoLink) "GeckoView link" else "Home Assistant"}, Δ$delta > $LIMIT)"
                        worst = Finding(e.text, e.slot, atCss, refDrawn, vitSample.bg, delta, why)
                    }
                    continue
                }

                val refSet = when {
                    isGeckoLink -> overBg(GECKO_DARK_LINK, vAlpha, vitSample.bg)
                    haSet != null -> overBg(haSet.first, haSet.second, haSample.bg)
                    else -> null
                }
                val vitSet = overBg(vRgb, vAlpha, vitSample.bg)

                val drawnDiff = maxDiff(refDrawn, vitSample.drawn)
                if (drawnDiff <= LIMIT) continue
                val setDiff = refSet?.let { maxDiff(it, vitSet) } ?: 0
                val all3 = abs(refDrawn[0] - vitSample.drawn[0]) > LIMIT &&
                    abs(refDrawn[1] - vitSample.drawn[1]) > LIMIT &&
                    abs(refDrawn[2] - vitSample.drawn[2]) > LIMIT
                if (!isGeckoLink && setDiff <= LIMIT && !all3) continue

                stats.failed.incrementAndGet()
                if (worst == null || drawnDiff > worst.delta) {
                    val atCss = boxToCss(e.vitroBoxPx, density)
                    val why = "“${e.text.take(40)}”: drawn color ${hex(vitSample.drawn)} in Vitro against " +
                        "${hex(refDrawn)} in ${if (isGeckoLink) "GeckoView link" else "Home Assistant"} (Δ$drawnDiff > $LIMIT)"
                    worst = Finding(e.text, e.slot, atCss, refDrawn, vitSample.drawn, drawnDiff, why)
                }
            }
            return worst
        } finally {
            stats.checkNanos.addAndGet(System.nanoTime() - t0)
        }
    }

    /** Reads the dominant background and strongest-stroke median color of [box] in [bmp] (`drawn` is null if flat). */
    fun readColor(bmp: Bitmap, box: Rect, setRgb: IntArray?, setAlpha: Double): Sample? {
        val x0 = max(0, box.left)
        val y0 = max(0, box.top)
        val x1 = min(bmp.width, box.right)
        val y1 = min(bmp.height, box.bottom)
        val w = x1 - x0
        val h = y1 - y0
        val n = w * h
        if (w <= 0 || h <= 0 || n < 9) return null
        val px = IntArray(n)
        bmp.getPixels(px, 0, w, x0, y0, w, h)

        // Primitive sort to find exact RGB mode without boxing.
        val sortedRgb = IntArray(n) { px[it] and 0xFFFFFF }
        sortedRgb.sort()
        var modeRgb = sortedRgb[0]
        var modeCount = 1
        var runVal = sortedRgb[0]
        var runCount = 1
        for (i in 1 until n) {
            val v = sortedRgb[i]
            if (v == runVal) {
                runCount++
            } else {
                if (runCount > modeCount) { modeCount = runCount; modeRgb = runVal }
                runVal = v; runCount = 1
            }
        }
        if (runCount > modeCount) modeRgb = runVal
        var bg = rgbOf(modeRgb)

        // Tight boxes where opaque text strokes cover >50% of pixels: fall back to the dominant non-stroke bucket.
        if (setRgb != null && setAlpha > 0.9 && maxDiff(bg, setRgb) <= 24) {
            val non = LongArray(n)
            var nonLen = 0
            for (i in 0 until n) {
                val c = px[i] and 0xFFFFFF
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                if (max(abs(r - setRgb[0]), max(abs(g - setRgb[1]), abs(b - setRgb[2]))) > 48) {
                    val q = (((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)).toLong()
                    non[nonLen++] = (q shl 24) or c.toLong()
                }
            }
            if (nonLen >= 9) {
                non.sort(0, nonLen)
                var bestStart = 0; var bestLen = 1
                var curStart = 0; var curQ = non[0] ushr 24
                for (i in 1 until nonLen) {
                    val q = non[i] ushr 24
                    if (q != curQ) {
                        val len = i - curStart
                        if (len > bestLen) { bestLen = len; bestStart = curStart }
                        curStart = i; curQ = q
                    }
                }
                if (nonLen - curStart > bestLen) { bestLen = nonLen - curStart; bestStart = curStart }
                val bestRgb = IntArray(bestLen) { (non[bestStart + it] and 0xFFFFFFL).toInt() }
                bg = medianRgb(bestRgb, bestLen)
            }
        }

        val dists = DoubleArray(n)
        var maxDist = 0.0
        val bgR = bg[0]; val bgG = bg[1]; val bgB = bg[2]
        for (i in 0 until n) {
            val c = px[i]
            val dr = ((c shr 16) and 0xFF) - bgR
            val dg = ((c shr 8) and 0xFF) - bgG
            val db = (c and 0xFF) - bgB
            val d = sqrt((dr * dr + dg * dg + db * db).toDouble())
            dists[i] = d
            if (d > maxDist) maxDist = d
        }
        if (maxDist < 8.0) return Sample(bg, null)

        val sorted = dists.copyOf().apply { sort() }
        val topCount = max(3, n / 100)
        var topSum = 0.0
        for (i in n - topCount until n) topSum += sorted[i]
        val cutoff = (topSum / topCount) * 0.9
        val strong = IntArray(n)
        var strongLen = 0
        for (i in 0 until n) if (dists[i] >= cutoff) strong[strongLen++] = px[i] and 0xFFFFFF
        if (strongLen == 0) return Sample(bg, null)
        return Sample(bg, medianRgb(strong, strongLen))
    }

    /** Parses CSS `rgb(...)` / `rgba(...)` or `#rrggbb` / `#aarrggbb` into RGB + alpha in `[0, 1]`. */
    fun parseCssColor(css: String?): Pair<IntArray, Double>? {
        val s = css?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (s.startsWith("#")) {
            val hex = s.substring(1)
            return when (hex.length) {
                6 -> hex.toIntOrNull(16)?.let { rgbOf(it) to 1.0 }
                8 -> hex.toLongOrNull(16)?.toInt()?.let { rgbOf(it) to ((it ushr 24) / 255.0) }
                else -> null
            }
        }
        val m = RGB_RE.find(s) ?: return null
        val r = m.groupValues[1].toDouble().roundToInt().coerceIn(0, 255)
        val g = m.groupValues[2].toDouble().roundToInt().coerceIn(0, 255)
        val b = m.groupValues[3].toDouble().roundToInt().coerceIn(0, 255)
        val aStr = m.groupValues[4]
        val a = when {
            aStr.isEmpty() -> 1.0
            aStr.endsWith("%") -> (aStr.dropLast(1).toDouble() / 100.0).coerceIn(0.0, 1.0)
            else -> aStr.toDouble().coerceIn(0.0, 1.0)
        }
        return intArrayOf(r, g, b) to a
    }

    private fun boxToCss(boxPx: Rect, density: Float) = Rect(
        floor(boxPx.left / density).toInt(),
        floor(boxPx.top / density).toInt(),
        ceil(boxPx.right / density).toInt(),
        ceil(boxPx.bottom / density).toInt(),
    )

    private fun clippedByRect(box: CssRect, l: Double, t: Double, r: Double, b: Double): Boolean =
        box.x < l - 0.5 || box.y < t - 0.5 || box.right > r + 0.5 || box.bottom > b + 0.5

    private fun overlapsSiblingText(t: RefText, all: List<RefText>): Boolean = all.any { o ->
        if (o === t || o.slot != t.slot) return@any false
        val ow = min(t.box.right, o.box.right) - max(t.box.x, o.box.x)
        val oh = min(t.box.bottom, o.box.bottom) - max(t.box.y, o.box.y)
        ow > 1.0 && oh > 1.0
    }

    private fun coveredByOverlay(v: View, box: RectF, root: View, overlays: List<View>): Boolean {
        if (overlays.isEmpty()) return false
        fun inside(ancestor: View): Boolean {
            var cur: View? = v
            while (cur != null) {
                if (cur === ancestor) return true
                cur = cur.parent as? View
            }
            return false
        }
        return overlays.any { ov ->
            if (inside(ov)) return@any false
            // A TargetPickerView draws a full-panel scrim; floating bars/footers cover only texts intersecting their bounds.
            if (ov is TargetPickerView) return@any true
            val r = ParityViews.drawnRect(root, ov, 0f, 0f, ov.width.toFloat(), ov.height.toFloat())
            RectF.intersects(r, box)
        }
    }

    private fun textArgb(vt: VitroText, start: Int, endOffset: Int): Int {
        var c = vt.paint.color
        val sp = vt.text as? Spanned ?: return c
        val end = min(sp.length, endOffset + 1)
        if (end > start) {
            sp.getSpans(start, end, ForegroundColorSpan::class.java).lastOrNull()?.let { c = it.foregroundColor }
        }
        return c
    }

    private fun effectiveAlpha(v: View, root: View): Float {
        var a = 1f
        var cur: View? = v
        while (cur != null) {
            a *= cur.alpha
            if (cur === root) break
            cur = cur.parent as? View
        }
        return a
    }

    private fun medianRgb(colors: IntArray, len: Int): IntArray {
        val rs = IntArray(len); val gs = IntArray(len); val bs = IntArray(len)
        for (i in 0 until len) {
            val c = colors[i]
            rs[i] = (c shr 16) and 0xFF; gs[i] = (c shr 8) and 0xFF; bs[i] = c and 0xFF
        }
        rs.sort(); gs.sort(); bs.sort()
        val mid = len / 2
        return if (len % 2 == 1) intArrayOf(rs[mid], gs[mid], bs[mid])
        else intArrayOf((rs[mid - 1] + rs[mid]) / 2, (gs[mid - 1] + gs[mid]) / 2, (bs[mid - 1] + bs[mid]) / 2)
    }

    private fun overBg(rgb: IntArray, alpha: Double, bg: IntArray): IntArray = intArrayOf(
        (rgb[0] * alpha + bg[0] * (1.0 - alpha)).roundToInt().coerceIn(0, 255),
        (rgb[1] * alpha + bg[1] * (1.0 - alpha)).roundToInt().coerceIn(0, 255),
        (rgb[2] * alpha + bg[2] * (1.0 - alpha)).roundToInt().coerceIn(0, 255),
    )

    private fun rgbOf(c: Int) = intArrayOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
    private fun maxDiff(a: IntArray, b: IntArray) = max(abs(a[0] - b[0]), max(abs(a[1] - b[1]), abs(a[2] - b[2])))
    private fun hex(rgb: IntArray) = "#%02x%02x%02x".format(rgb[0], rgb[1], rgb[2])
}
