/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.cards.isBidiControl
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The strict gates: what a card must match beyond [ParityDiff]'s share of the whole crop. Pure functions over ARGB
 * pixel arrays and text runs, so both harnesses use the same ones: the device run (DeviceParityReportTest, GeckoView
 * and Vitro on one emulator) and the host harness (VitroParityHarnessTest).
 *
 * - **Ink share** ([inkShare]): differing pixels over the *ink*, the pixels either side draws on its background. A
 *   share of the whole crop shrinks with the blank around a card; over the ink it doesn't.
 * - **Visible text** ([matchTexts]): every text as the reader sees it, exactly: the same characters and the same number
 *   of lines, and the ellipsis at the same place give or take [CUT_SLACK_CHARS] ([cutWithinSlack]).
 * - **Weight and width** ([inkProfile]): each text run's ink per column (how heavy its strokes are) and its ink's
 *   width, Vitro's against the web's.
 * - **Shape** ([worstSsim]): structural similarity of the luma over small squares that hold ink, the worst one. A
 *   clipped badge or a wrong icon keeps the mean color of a square ([PixelDiff.region]) but not its shape.
 */
object ParityGates {
    /**
     * Ink share: the most of the ink that may differ (after the 1 px shift tolerance). Calibrated on the full device run
     * of 2026-11-29 (6,193 cards at four widths): the edges of the same icon, rasterized by Gecko from HA's SVG and by
     * Android from its vector path, reach about 15% of a narrow card's ink with nothing else different; a wrong color
     * that small is the region gate's ([MAX_REGION]), a wrong shape [MIN_SSIM]'s.
     */
    const val MAX_INK_SHARE = 0.15

    /**
     * The worst small region's color distance (ParityDiff's region: a 16 CSS px square's mean color, pixelmatch's YIQ,
     * 0 to 1, with Vitro's square up to 2 px away). A mean over a square ignores antialiasing but not a color: an icon
     * blue where HA's is grey.
     */
    const val MAX_REGION = 0.05

    /** A text run's weight (ink per column) and width may differ by this much, as a ratio of the web side's. */
    const val MAX_WEIGHT = 0.06
    const val MAX_WIDTH = 0.03

    /** A run's width may always differ by this many CSS px: one glyph's rounding on a short run ("On"). */
    const val MIN_WIDTH_SLACK_CSS = 1.5

    /**
     * Below this density (the 1x draw, docs/ci.md) a stroke of text is about one device px wide, and each engine rounds it
     * its own way: on the 2026-12-27 pilot (724 cards at 1x and 1.5x) 20 texts that look the same were 6 to 22% apart in
     * weight, and 3 were 5 to 7% apart in width. So they get [LOW_WEIGHT] and [LOW_WIDTH]. A word drawn bold instead of
     * regular is at least 32% heavier (12 to 28 px) and still fails, and a lost glyph fails by its width. What can pass at
     * 1x, the 1.5x run finds (LowDensityGatesTest): medium for regular, 10 to 27% heavier, and a bold run of one to three
     * characters ("°C", "74%"), whose limit is wider.
     */
    private const val LOW_DENSITY = 1.25f
    private const val LOW_WEIGHT = 0.24
    private const val LOW_WEIGHT_MOST = 0.40
    private const val LOW_WIDTH = 0.07
    private const val LOW_WIDTH_SLACK_CSS = 2.5

    /**
     * The weight gate for a run of [text]: [MAX_WEIGHT], wider for a run of one to three glyphs (°C,
     * 74%, a fan's "3"). Where each engine puts the first glyph within its pixel moves a few percent of so short a run's
     * ink across the profile's contrast cutoff, though the two crops look the same (#1156): ±24% for one glyph, ±12% for
     * two, ±8% for three, so a run that short fails only when its strokes are visibly heavier.
     */
    fun weightTolerance(text: String, density: Float): Double {
        val low = density < LOW_DENSITY
        val most = if (low) LOW_WEIGHT else MAX_WEIGHT
        val glyphs = text.count { !it.isWhitespace() }
        val short = if (glyphs in 1..3) most * 4.0 / glyphs else most
        return if (low) min(short, LOW_WEIGHT_MOST) else short
    }

    fun widthTolerance(density: Float): Double = if (density < LOW_DENSITY) LOW_WIDTH else MAX_WIDTH

    fun widthSlackCss(density: Float): Double = if (density < LOW_DENSITY) LOW_WIDTH_SLACK_CSS else MIN_WIDTH_SLACK_CSS

    /**
     * The worst ink square's SSIM may not fall below this. On the 2026-11-29 full device run the squares split in two:
     * a shape that differs (a missing badge, another icon) scores under 0.2 (910 cards), the same shape antialiased by
     * two engines 0.6 and up, and only 131 cards fall between 0.2 and 0.5.
     */
    const val MIN_SSIM = 0.50

    /** Luma variance under which a square is flat on both sides, and [worstSsim] skips it (a standard deviation of 8 of 255). */
    const val FLAT_VARIANCE = 64.0

    /** Squares [worstSsim] compares, CSS px, and how far Vitro's may sit (CSS px). */
    const val SSIM_SQUARE = 16
    const val SSIM_SHIFT = 2

    /**
     * How much further one side's ink may run past a card than the other's, beyond the crop's margin, device px
     * ([CardOverflow]): the gate fails past it. One device px is where two engines round the same half-pixel edge (a
     * 200 px layout-card column centred at -37.5 device px puts a tile's icon a px apart, #3082), and less is where
     * they antialias the same end: neither is a visible difference.
     */
    const val MAX_OVERFLOW_PX = 1.0

    /** How far a run's ink top or bottom may lie from the web's, CSS px, in a case that gates its rows ([rowProblems]). */
    const val MAX_TEXT_ROWS_CSS = 1.0

    /**
     * How far a run's ink may lie from the web's sideways, device px ([placeProblems]). Two is where Android's whole px and
     * the page's fractions add up in a few cards, and barely seen; more is a text in the wrong place.
     */
    const val MAX_TEXT_SIDEWAYS_PX = 2

    /**
     * The least a run's color stands out from what's behind it, in luma (0..1), for [placeProblems] to read where its ink
     * is: paler than that, a slider's own shades hide its edges (`s-bubble-light_slider_type-white-temp`: a light gray
     * name on light blue, 0.04).
     */
    const val FAINT_TEXT = 0.1

    /**
     * Named panel/dialog chrome region gates (#2122):
     * - [MAX_CHROME_POS]: maximum position or size offset (CSS px) of a named chrome region relative to its slot.
     * - [MAX_CHROME_COLOR]: maximum YIQ colour distance (0..1) of the mean interior colour of a colour-checked chrome
     *   region (such as a bottom-sheet drag handle, which is too thin for the 16x16 whole-image region tile).
     */
    const val MAX_CHROME_POS = 2.0
    const val MAX_CHROME_COLOR = 0.05

    /** One named chrome region reported by either engine, in screen px. */
    class ChromeRegion(val name: String, val box: IntArray, val checkColor: Boolean = false)

    /** Result of comparing named chrome regions across both sides. */
    data class ChromeResult(
        val maxPos: Double,
        val posName: String?,
        val maxColor: Double,
        val colorName: String?,
        val missing: List<String>,
    )

    /** Mean RGB of the interior of [box] (x, y, w, h screen px) in [px] ([w] x [h]), inset 1 px when >= 4 px. */
    private fun meanInteriorColor(px: IntArray, w: Int, h: Int, box: IntArray): Int? {
        val insetX = if (box[2] >= 4) 1 else 0
        val insetY = if (box[3] >= 4) 1 else 0
        val x0 = max(0, box[0] + insetX)
        val y0 = max(0, box[1] + insetY)
        val x1 = min(w, box[0] + box[2] - insetX)
        val y1 = min(h, box[1] + box[3] - insetY)
        if (x1 <= x0 || y1 <= y0) return null
        var sr = 0L; var sg = 0L; var sb = 0L; var n = 0L
        for (y in y0 until y1) {
            val row = y * w
            for (x in x0 until x1) {
                val p = px[row + x]
                sr += r(p); sg += g(p); sb += b(p); n++
            }
        }
        if (n == 0L) return null
        return (0xff shl 24) or ((sr / n).toInt() shl 16) or ((sg / n).toInt() shl 8) or (sb / n).toInt()
    }

    /**
     * Compares named chrome regions emitted by both engines on the same slot ([webSlot], [vitroSlot] in screen px):
     * - Missing on one side is recorded in [ChromeResult.missing].
     * - Position/size offset is max(|dx|, |dy|, |dw|, |dh|) in CSS px relative to each side's slot origin; when
     *   [checkSlotOrigin] is true (More Info dialogs/bottom sheets, where the slot itself is the sheet surface) or a
     *   region is named `"sheet"`, screen-relative `(x, y)` is also checked so a whole sheet that moves together with
     *   its slot on screen cannot hide its displacement.
     * - Colour distance is measured directly on each side's rendered screenshot inside its own region box when either
     *   side marks the region [ChromeRegion.checkColor].
     */
    fun compareChromeRegions(
        web: List<ChromeRegion>,
        vitro: List<ChromeRegion>,
        webSlot: IntArray,
        vitroSlot: IntArray,
        webPx: IntArray, webW: Int, webH: Int,
        vitroPx: IntArray, vitroW: Int, vitroH: Int,
        density: Float,
        checkSlotOrigin: Boolean = false,
    ): ChromeResult {
        val wm = web.associateBy { it.name }
        val vm = vitro.associateBy { it.name }
        val names = (wm.keys + vm.keys).sorted()
        val missing = ArrayList<String>()
        var maxPos = 0.0
        var posName: String? = null
        var maxColor = 0.0
        var colorName: String? = null
        val d = density.toDouble()
        if (checkSlotOrigin) {
            val originPos = maxOf(abs(vitroSlot[0] - webSlot[0]) / d, abs(vitroSlot[1] - webSlot[1]) / d)
            maxPos = originPos
            posName = "sheet"
        }
        for (name in names) {
            val wr = wm[name]
            val vr = vm[name]
            if (wr == null) { missing += "$name missing on web"; continue }
            if (vr == null) { missing += "$name missing in Vitro"; continue }
            val dx = abs((vr.box[0] - vitroSlot[0]) - (wr.box[0] - webSlot[0])) / d
            val dy = abs((vr.box[1] - vitroSlot[1]) - (wr.box[1] - webSlot[1])) / d
            val dw = abs(vr.box[2] - wr.box[2]) / d
            val dh = abs(vr.box[3] - wr.box[3]) / d
            val screenPos = if (name == "sheet" || name == "view-header" || name == "view-footer" || name == "toast" || name == "popup") {
                maxOf(abs(vr.box[0] - wr.box[0]) / d, abs(vr.box[1] - wr.box[1]) / d)
            } else 0.0
            val pos = maxOf(dx, dy, dw, dh, screenPos)
            if (pos > maxPos || posName == null || (pos == maxPos && posName == "sheet" && name != "sheet")) { maxPos = pos; posName = name }
            if (wr.checkColor || vr.checkColor) {
                val wc = meanInteriorColor(webPx, webW, webH, wr.box)
                val vc = meanInteriorColor(vitroPx, vitroW, vitroH, vr.box)
                if (wc != null && vc != null) {
                    val delta = distance(wc, vc)
                    if (delta > maxColor || colorName == null) { maxColor = delta; colorName = name }
                }
            }
        }
        return ChromeResult(maxPos, posName, maxColor, colorName, missing)
    }

    private fun r(p: Int) = (p shr 16) and 0xff
    private fun g(p: Int) = (p shr 8) and 0xff
    private fun b(p: Int) = p and 0xff
    fun luma(p: Int): Double = r(p) * 0.299 + g(p) * 0.587 + b(p) * 0.114

    /** pixelmatch's YIQ distance, squared and normalized to 0..1 (ParityDiff.yiq without android.graphics). */
    fun yiq(a: Int, c: Int): Double {
        val dr = (r(a) - r(c)).toDouble(); val dg = (g(a) - g(c)).toDouble(); val db = (b(a) - b(c)).toDouble()
        val y = dr * 0.29889531 + dg * 0.58662247 + db * 0.11448223
        val i = dr * 0.59597799 - dg * 0.27417610 - db * 0.32180189
        val q = dr * 0.21147017 - dg * 0.52261711 + db * 0.31114694
        return (0.5053 * y * y + 0.299 * i * i + 0.1957 * q * q) / 35215.0
    }

    /** The background of [px]: its most common color, quantized to 4 bits a channel (then the mean of that bucket). */
    fun background(px: IntArray): Int {
        if (px.isEmpty()) return 0
        val counts = HashMap<Int, IntArray>()
        for (p in px) {
            val k = ((r(p) shr 4) shl 8) or ((g(p) shr 4) shl 4) or (b(p) shr 4)
            val c = counts.getOrPut(k) { IntArray(4) }
            c[0]++; c[1] += r(p); c[2] += g(p); c[3] += b(p)
        }
        val best = counts.maxWith(compareBy<Map.Entry<Int, IntArray>> { it.value[0] }.thenBy { -it.key }).value
        return (0xff shl 24) or ((best[1] / best[0]) shl 16) or ((best[2] / best[0]) shl 8) or (best[3] / best[0])
    }

    /** Test a pixel against the direction of a background-to-text blend in RGB. */
    internal class InkDirection(private val bg: Int, color: Int) {
        private val dr = (r(color) - r(bg)).toDouble()
        private val dg = (g(color) - g(bg)).toDouble()
        private val db = (b(color) - b(bg)).toDouble()
        private val dn = sqrt(dr * dr + dg * dg + db * db)

        fun accepts(p: Int): Boolean {
            val vr = (r(p) - r(bg)).toDouble()
            val vg = (g(p) - g(bg)).toDouble()
            val vb = (b(p) - b(bg)).toDouble()
            val vn = sqrt(vr * vr + vg * vg + vb * vb)
            return vn > 0 && dn > 0 && (vr * dr + vg * dg + vb * db) / (vn * dn) >= INK_DIRECTION
        }
    }

    /** Which pixels of [px] are ink: visibly off its background (pixelmatch's threshold, [ParityDiff.MAX_DELTA]). */
    fun ink(px: IntArray, bg: Int = background(px)): BooleanArray = BooleanArray(px.size) { yiq(px[it], bg) > ParityDiff.MAX_DELTA }

    /** The ink share's result: [share] = [differ] / [ink], the union of both sides' ink. */
    data class Ink(val share: Double, val ink: Int, val differ: Int)

    /**
     * The share of the ink that differs: [differs] (a sample differs, e.g. [PixelDiff.differs]) over the union of
     * [a]'s and [b]'s ink at [w] samples per row. [masked] samples (true) are left out. At a shared antialiased
     * corner [sameCorner] judges the ink together. The pixel check still sees each sample as drawn.
     */
    fun inkShare(a: IntArray, b: IntArray, differs: BooleanArray, w: Int, masked: BooleanArray? = null): Ink {
        val ia = ink(a); val ib = ink(b)
        var n = 0; var d = 0
        for (i in a.indices) {
            if (masked?.get(i) == true) continue
            if (!ia[i] && !ib[i]) continue
            n++
            if (differs[i] && !sameCorner(i, w, a, b, ia, ib, differs, masked)) d++
        }
        return Ink(if (n == 0) 0.0 else d.toDouble() / n, n, d)
    }

    /**
     * At the tip of a diagonal stroke Gecko and Android can shade both edges differently even when they draw
     * the same path (#5032). In a 2 x 2 square the two differing samples must flank the same solid ink and
     * the same bare background. Compare the mean of the three ink samples using the usual color distance.
     * A missing edge, a flat fill or a changed stroke has no such corner.
     */
    private fun sameCorner(
        i: Int, w: Int, a: IntArray, b: IntArray, ia: BooleanArray, ib: BooleanArray,
        differs: BooleanArray, masked: BooleanArray?,
    ): Boolean {
        if (!ia[i] || !ib[i]) return false
        for (dy in -1..1 step 2) for (dx in -1..1 step 2) {
            val x = i + dx
            val y = i + dy * w
            if (i % w + dx !in 0 until w || y !in a.indices) continue
            val j = y + dx
            if (!differs[j] || !ia[j] || !ib[j]) continue
            if (masked != null && (masked[x] || masked[y] || masked[j])) continue
            if (ia[x] != ib[x] || ia[y] != ib[y] || ia[x] == ia[y]) continue
            if (yiq(a[x], b[x]) > ParityDiff.MAX_DELTA || yiq(a[y], b[y]) > ParityDiff.MAX_DELTA) continue
            val core = if (ia[x]) x else y
            val bg = if (ia[x]) y else x
            if (!cornerEdges(a, i, j, core, bg) || !cornerEdges(b, i, j, core, bg)) continue
            if (yiq(meanInk(a[i], a[j], a[core]), meanInk(b[i], b[j], b[core])) <= ParityDiff.MAX_DELTA) return true
        }
        return false
    }

    private fun cornerEdges(p: IntArray, i: Int, j: Int, core: Int, bg: Int): Boolean {
        if (yiq(p[i], p[j]) > ParityDiff.MAX_DELTA) return false
        val paper = p[bg]
        val ink = p[core]
        val direction = InkDirection(paper, ink)
        fun between(v: Int, from: Int, to: Int) = v in min(from, to)..max(from, to)
        fun partial(c: Int) = direction.accepts(c) && yiq(c, ink) > ParityDiff.MAX_DELTA &&
            between(r(c), r(paper), r(ink)) && between(g(c), g(paper), g(ink)) && between(b(c), b(paper), b(ink))
        return partial(p[i]) && partial(p[j])
    }

    private fun meanInk(x: Int, y: Int, z: Int) =
        (((r(x) + r(y) + r(z)) / 3) shl 16) or (((g(x) + g(y) + g(z)) / 3) shl 8) or ((b(x) + b(y) + b(z)) / 3)

    /**
     * Which samples of a [w] x [h] grid the [boxes] (x, y, w, h in px of the image the grid samples, [sx] x [sy] px per
     * sample) cover: what [inkShare] leaves out.
     */
    fun boxMask(boxes: List<IntArray>, w: Int, h: Int, sx: Double, sy: Double): BooleanArray {
        val m = BooleanArray(w * h)
        for (r in boxes) {
            val x0 = max(0, (r[0] / sx).toInt()); val y0 = max(0, (r[1] / sy).toInt())
            val x1 = min(w, kotlin.math.ceil((r[0] + r[2]) / sx).toInt()); val y1 = min(h, kotlin.math.ceil((r[1] + r[3]) / sy).toInt())
            for (y in y0 until y1) for (x in x0 until x1) m[y * w + x] = true
        }
        return m
    }

    /**
     * A text run's ink inside its box: [mass] (Σ contrast, 0..1 per px), its ink [width] and [height] (px), and its top
     * ink row in the image (px; -1 with no ink). [columns] holds each column's share of the mass from first ink
     * to last when [rowProblems] asks for the distribution.
     */
    data class Profile(
        val mass: Double, val width: Int, val height: Int, val top: Int = -1, val columns: List<Double> = emptyList(),
        private val weightWidth: Double = width.toDouble(), val localWeight: Double? = null, val unjudged: String? = null,
        val cores: Cores? = null,
        /** Its first ink column in the image, px; -1 where that isn't known (over a picture or a gradient). */
        val left: Int = -1,
        val plain: PlainInk? = null,
    ) {
        val local: Boolean get() = localWeight != null || unjudged != null
        /** Ink per column of the run: how heavy its strokes are, independent of its length. */
        val weight: Double get() = localWeight ?: if (weightWidth == 0.0) 0.0 else mass / weightWidth
    }

    /**
     * A pixel is ink when its contrast is at least this share of its run's strongest (the run's own peak), and below it
     * it's antialiasing fringe or a gradient, not a stroke. Relative, so faint text is weighed as plain text is: a
     * disabled label (`#5e5e5e` on HA's dark card) peaks near 26% contrast, and a fixed 12% cut fell in the middle of
     * its antialiased edges, where each engine's subpixel placement moved more ink across it than its strokes held. For
     * HA's plain text (about 77% white on its dark card, 87% black on its light one) 15% of the peak is the 12% the cut
     * was.
     */
    const val INK_CUT = 0.15

    /** A run whose strongest pixel is below this contrast holds no ink at all (a box over the card's background). */
    const val NO_INK = 0.03

    /**
     * With the run's text color known, a pixel is its ink only when its difference from the background points the way
     * the text color's does: at least this cosine between the two, in RGB. A glyph's antialiased edge is a blend of the
     * background and the text color, so it lies on the line between them; an image under the text (a picture-elements
     * label over its picture: a blue sky behind a light grey "74%") or the blend of the image's edge into the background
     * points elsewhere.
     */
    const val INK_DIRECTION = 0.85

    /**
     * ... and when its contrast is at most this many times the text color's own: a pixel past it is something drawn
     * under or around the text, not a blend of the text into its background.
     */
    const val INK_OVER = 1.5

    /**
     * Vertical separation in em for detached neighbour ink (#3226). For an overlapping stroke of distinct contrast,
     * require this much continuous ink on either side of the line boundary instead (#3236).
     * Keeps a run's own detached marks (acute accents, i/j dots: typically 1–3 px gap) even inside a neighbour's box,
     * while dropping a neighbour row's descenders/ascenders across blank rows (e.g. w324 "10:08": 16 px at 84 px font).
     */
    const val NEIGHBOUR_GAP_EM = 0.15

    // Track the live mask as panels are removed. The retry checks the peer's
    // remaining ink, including strokes too bright to be panel candidates.
    class Strokes(private val peer: Strokes? = null) {
        private var ink: BooleanArray? = null
        private var stride = 0
        var ambiguous = false
            private set

        fun record(on: BooleanArray, width: Int) {
            ink = on
            stride = width
        }

        private fun contains(x: Int, y: Int): Boolean {
            val mask = ink ?: return false
            return x in 0 until stride && y in 0 until mask.size / stride && mask[y * stride + x]
        }

        fun keep(x: Int, y: Int, width: Int, height: Int): Boolean {
            ambiguous = true
            val other = peer ?: return true
            // A retry removes the entire strip, even if a shorter counterpart shares ink.
            // At the corpus density of 1.5x, a one-CSS-pixel shift rounds to one or two
            // device pixels. Shared stems outside the strip cannot stand in for a missing bar.
            for (row in y - 2 until y + height + 2) for (col in x - 2 until x + width + 2) {
                val inside = col in x until x + width && row in y until y + height
                if (other.contains(col, row) && (inside || !contains(col, row))) return true
            }
            return false
        }
    }

    /**
     * The ink of the run in [box] (x, y, w, h px) of [px] ([w] wide): contrast against the box's own [background]
     * as a share of the run's peak, summed over the pixels past [INK_CUT], and the extent of the columns
     * and rows that hold ink. The mass is in shares of the peak, so a run's weight is its strokes' coverage
     * and not its color: a lighter grey weighs what the same strokes in white weigh, and a wrong color is the region
     * gate's ([MAX_REGION]).
     *
     * With the run's [color] (ARGB; its alpha isn't used, since a translucent color or a faded view blends along the
     * same line), only the pixels between the background and that color count ([INK_DIRECTION], [INK_OVER]), and the
     * peak is at most the color's own contrast, so whatever else the box holds (an image under the text) is neither
     * ink nor the peak the ink is measured against.
     *
     * A bright digit can touch a faded link through their antialiased edges (#3246). [CrossingInk] first
     * traces its stronger core from beyond the edge. In the remaining mask an 8-connected component
     * is dropped when all of these hold (#3226):
     * (a) it lies entirely inside another same-slot run's box ([otherBoxes], from [neighbourBoxes] using
     *     `weighBox ?: box` identically on both sides);
     * (b) it does not connect to any of the target's ink outside that box (guaranteed by (a) on an 8-connected
     *     component of the thresholded ink mask);
     * (c) it is separated from the target's anchor ink (outside components at least 5% of the largest outside
     *     component, ignoring tiny unowned edge specks) by a vertical gap of at least [minGapPx]
     *     (`size × density × `[NEIGHBOUR_GAP_EM]);
     * (d) it does not overlap horizontally (with 1 px of slack) the column span of that anchor ink, keeping a
     *     run's own colons, i/j dots, accents, ÷ dots, underlines, and split digit tops even inside a neighbour's box.
     * When a component sits between the target's strokes on the same rows, (c) and (d) cannot separate
     * them. Require a component matching the neighbour’s contrast, confined to its half, with a connected
     * stroke across the line boundary (#3236).
     */
    fun inkProfile(
        px: IntArray, w: Int, h: Int, box: IntArray, color: Int? = null, withColumns: Boolean = false,
        otherBoxes: List<Neighbour> = emptyList(), minGapPx: Double = 0.0, crossings: MutableList<Crossing>? = null, forceLocal: Boolean = false,
        strokes: Strokes? = null, core: Int? = null, shared: SharedEdge.Sides? = null, withRows: Boolean = false,
    ): Profile? {
        val x0 = max(0, box[0]); val y0 = max(0, box[1])
        val x1 = min(w, box[0] + box[2]); val y1 = min(h, box[1] + box[3])
        if (x1 <= x0 || y1 <= y0) return null
        val sub = IntArray((x1 - x0) * (y1 - y0))
        var k = 0
        for (y in y0 until y1) for (x in x0 until x1) sub[k++] = px[y * w + x]
        val bgColor = background(sub)
        val local = forceLocal || color != null && LocalInk.textured(sub, x1 - x0, color, bgColor)
        val boxW = x1 - x0
        fun noInk(): Profile {
            if (!local) return Profile(0.0, 0, 0)
            // A tight crop can have more foreground than paper. Local paper
            // then supplies the bounds as well as the weight.
            return color?.let { LocalInk.profile(sub, boxW, it, null, withColumns, sharedCore = core, originY = y0) }
                ?: Profile(0.0, 0, 0, unjudged = "insufficient stroke contrast")
        }
        val bg = luma(bgColor)
        val contrast = DoubleArray(sub.size) { abs(luma(sub[it]) - bg) / 255.0 }
        val peak = if (color != null) {
            val tc = abs(luma(color) - bg) / 255.0
            if (tc < NO_INK) return noInk()
            val direction = InkDirection(bgColor, color)
            for (i in sub.indices) {
                if (!direction.accepts(sub[i]) || contrast[i] > tc * INK_OVER) contrast[i] = 0.0
            }
            min(tc, contrast.maxOrNull() ?: 0.0)
        } else {
            contrast.maxOrNull() ?: 0.0
        }
        if (peak < NO_INK) return noInk()
        val boxH = y1 - y0
        val on = BooleanArray(sub.size) { min(1.0, contrast[it] / peak) >= INK_CUT }
        val beforeFilter = if (local && (otherBoxes.isNotEmpty() || shared != null)) on.copyOf() else null
        if (shared != null && boxW == box[2]) SharedEdge.drop(on, boxW, shared)
        var measuredPeak = peak
        if (otherBoxes.isNotEmpty() && minGapPx > 0.0) {
            val ink = CrossingInk(boxW, boxH, x0, y0, bg, contrast, minGapPx) { x, y ->
                if (x in 0 until w && y in 0 until h) abs(luma(px[y * w + x]) - bg) / 255.0 else 0.0
            }
            measuredPeak = ink.filter(on, otherBoxes, peak, crossings)
        }
        if (!local && !withColumns && color != null) {
            LocalInk.removePanels(sub, boxW, bgColor, on, contrast, measuredPeak, strokes) { x, y ->
                if (x0 + x in 0 until w && y0 + y in 0 until h) px[(y0 + y) * w + x0 + x] else null
            }
        }
        val columns = if (withColumns) DoubleArray(boxW) else null
        var mass = 0.0
        var left = 0.0; var right = 0.0
        var minX = Int.MAX_VALUE; var maxX = -1; var minY = Int.MAX_VALUE; var maxY = -1
        k = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val idx = k++
            if (!on[idx]) continue
            val c = min(1.0, contrast[idx] / measuredPeak)
            mass += c
            if (columns != null) columns[x - x0] += c
            if (x <= minX) left = if (x < minX) c else max(left, c)
            if (x >= maxX) right = if (x > maxX) c else max(right, c)
            minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
        }
        if (maxX < 0) return Profile(0.0, 0, 0) // Never restore ink removed by neighbour ownership.
        val shares = if (columns == null) emptyList() else (minX..maxX).map { columns[it - x0] / mass }
        // An antialiased edge crossing INK_CUT adds a whole column to the bounds, even for a faint tip.
        // Count each edge by its strongest coverage for weight only. Keep the pixel bounds for width and shape.
        val width = maxX - minX + 1
        val weightWidth = if (width == 1) 1.0 else width - 2 + left + right
        // Keep the luma silhouette when the crop has a patch of flat paper.
        // Honour neighbour ownership even when a ramp needs locally measured bounds.
        val plain = if (withRows && !local && otherBoxes.isEmpty() && shared == null && color != null)
            PlainInk(x0, y0, boxW, sub, color, bgColor, on, contrast) else null
        val profile = Profile(mass, width, maxY - minY + 1, minY, shares, weightWidth, left = minX, plain = plain)
        if (!local) return profile
        val excluded = beforeFilter?.let { before -> BooleanArray(on.size) { before[it] && !on[it] } }
        return color?.let { LocalInk.profile(sub, boxW, it, excluded, withColumns, profile, core, originY = y0) }
            ?: profile.copy(unjudged = "insufficient paper or stroke contrast")
    }

    /** The color a run was weighed against ([chosen]), every supported color in its box and its [paper] ([LocalInk.profile]). */
    data class Cores(val chosen: Int, private val supported: Set<Int>, val paper: Int) {
        fun has(color: Int) = supported.any { LocalInk.same(it, color) }
    }

    data class Neighbour(val box: IntArray, val color: Int?, val text: String = "")
    data class Crossing(val owner: String, val direction: Int)

    /**
     * Other same-slot runs' known boxes (`weighBox ?: box`, identical on both sides) overlapping [target]'s box (#3226).
     * Skips [target] itself and runs sharing its exact rect.
     */
    fun neighbourBoxes(target: Run, slotRuns: List<Run>): List<Neighbour> {
        val tb = target.weighBox ?: target.box ?: return emptyList()
        return slotRuns.mapNotNull { other ->
            if (other === target) return@mapNotNull null
            val ob = other.weighBox ?: other.box ?: return@mapNotNull null
            if (ob[0] == tb[0] && ob[1] == tb[1] && ob[2] == tb[2] && ob[3] == tb[3]) return@mapNotNull null
            if (ob[0] + ob[2] <= tb[0] || ob[0] >= tb[0] + tb[2] || ob[1] + ob[3] <= tb[1] || ob[1] >= tb[1] + tb[3]) return@mapNotNull null
            Neighbour(ob, other.color, other.visible)
        }
    }

    /** A taller line box can admit a crossing on just one side. Only accept the same ownership
     * and direction on both sides. The platform line heights can differ (22 vs 26 px at w672). */
    fun pairedProfiles(
        p: TextPair, web: IntArray, ww: Int, wh: Int, vitro: IntArray, vw: Int, vh: Int, density: Float,
        webRuns: List<Run>, vitroRuns: List<Run>, withColumns: Boolean = false, withRows: Boolean = false,
    ): Pair<Profile?, Profile?>? {
        val v = p.vitro ?: return null
        val wb = p.web.weighBox ?: p.web.box ?: return null
        val vb = v.weighBox ?: v.box ?: return null
        // As the accepted profiles were measured: without their colors where the two sides' crossings differ.
        var webNeighbours = neighbourBoxes(p.web, webRuns)
        var vitroNeighbours = neighbourBoxes(v, vitroRuns)
        val webCrossings = mutableListOf<Crossing>()
        val vitroCrossings = mutableListOf<Crossing>()
        fun measure(a: List<Neighbour>, b: List<Neighbour>, local: Boolean, core: Int? = null): Pair<Profile?, Profile?> {
            fun read(left: Strokes, right: Strokes): Pair<Profile?, Profile?> {
                return inkProfile(web, ww, wh, wb, p.web.color, withColumns, a, p.web.size * density * NEIGHBOUR_GAP_EM, webCrossings, local, left, core, p.web.shared, withRows) to
                    inkProfile(vitro, vw, vh, vb, v.color, withColumns, b, v.size * density * NEIGHBOUR_GAP_EM, vitroCrossings, local, right, core, v.shared, withRows)
            }
            val webInk = Strokes()
            val vitroInk = Strokes()
            val original = read(webInk, vitroInk)
            if (!webInk.ambiguous && !vitroInk.ambiguous) return original
            if (original.first?.local == true || original.second?.local == true) return original
            // A hairline can look like a flat fill. Drop it only when the reported
            // difference grows in both orders, so swapping crops preserves the reading.
            webCrossings.clear()
            vitroCrossings.clear()
            val clean = read(Strokes(vitroInk), Strokes(webInk))
            fun difference(pair: Pair<Profile?, Profile?>, reverse: Boolean): Double {
                val x = (if (reverse) pair.second else pair.first)?.weight ?: return 0.0
                val y = (if (reverse) pair.first else pair.second)?.weight ?: return 0.0
                return if (x > 0) abs(y / x - 1) else 0.0
            }
            fun stronger(reverse: Boolean) = difference(clean, reverse) > difference(original, reverse)
            return if (stronger(false) && stronger(true)) clean else original
        }
        var profiles = measure(webNeighbours, vitroNeighbours, false)
        val local = profiles.first?.local == true || profiles.second?.local == true
        if (profiles.first?.local != profiles.second?.local && local) {
            webCrossings.clear()
            vitroCrossings.clear()
            profiles = measure(webNeighbours, vitroNeighbours, true)
        }
        // Owners and components can be visited in different orders. Repeated crossings still count.
        fun List<Crossing>.counts() = groupingBy { it }.eachCount()
        if (webCrossings != vitroCrossings && webCrossings.counts() != vitroCrossings.counts()) {
            // Preserve the older, independent gap test even when the crossing evidence differs.
            webNeighbours = webNeighbours.map { it.copy(color = null) }
            vitroNeighbours = vitroNeighbours.map { it.copy(color = null) }
            profiles = measure(webNeighbours, vitroNeighbours, local)
        }
        // Missing local paper affects weight only. Keep the measured geometry and
        // the identity of the inkless side for the independent row checks.
        if (withColumns) return profiles
        val reason = profiles.first?.unjudged ?: profiles.second?.unjudged
            ?: "insufficient stroke contrast".takeIf { local && (profiles.first?.local != true || profiles.second?.local != true) }
        if (reason != null) {
            val missing = Profile(0.0, 0, 0, unjudged = reason)
            return missing to missing
        }
        val (w, vp) = profiles
        if (!local || w == null || vp == null) return profiles
        if (samePicture(web, ww, wh, wb, vitro, vw, vh, vb)) return w to vp.copy(localWeight = w.weight)
        val core = p.web.color?.let { c -> w.cores?.let { a -> vp.cores?.let { b -> LocalInk.sharedCore(a, b, c) } } } ?: return profiles
        val (a, b) = measure(webNeighbours, vitroNeighbours, true, core)
        // Only the weight follows from the core.
        return if (a?.localWeight == null || b?.localWeight == null) profiles else w.copy(localWeight = a.localWeight) to vp.copy(localWeight = b.localWeight)
    }

    /**
     * Whether two runs' boxes, over both images at one place, hold the same pixels ([LocalInk.same]): on the screen, or box
     * on box. A row over a gradient takes its paper from the nearest sample, so a pixel two levels off that tips one sample
     * over a cut can move a run's weight by several percent. The same picture has one weight, whichever samples each side
     * kept (#3458).
     */
    private fun samePicture(a: IntArray, aw: Int, ah: Int, ab: IntArray, b: IntArray, bw: Int, bh: Int, bb: IntArray): Boolean {
        fun at(dx: Int, dy: Int): Boolean {
            val x = min(ab[0], bb[0] - dx)
            val y = min(ab[1], bb[1] - dy)
            val right = max(ab[0] + ab[2], bb[0] - dx + bb[2])
            val bottom = max(ab[1] + ab[3], bb[1] - dy + bb[3])
            if (min(min(x, y), min(x + dx, y + dy)) < 0 || right > aw || bottom > ah || right + dx > bw || bottom + dy > bh) return false
            return (y until bottom).all { j -> (x until right).all { i -> LocalInk.same(a[j * aw + i], b[(j + dy) * bw + i + dx]) } }
        }
        return at(0, 0) || at(bb[0] - ab[0], bb[1] - ab[1])
    }

    /** Cumulative ink share inside each column, interpolating across its width. */
    private class InkCdf(private val columns: List<Double>) {
        private val prefix = columns.runningFold(0.0) { total, share -> total + share }

        fun at(fraction: Double): Double {
            val x = fraction * columns.size
            val column = x.toInt()
            return prefix[column] + (x - column) * columns[column]
        }
    }

    /**
     * Horizontal ink movement in device px (#3141). Sample both cumulative distributions at the same
     * fractions of their ink extents. On the average width, a half-pixel step gives both runs the same
     * center even for odd width differences. Uniform stretching belongs to the separate width gate.
     *
     * Integrating the absolute difference gives the 1D earth mover's distance. Take the worst window
     * two glyph heights wide so a local swap can't disappear in a long label. Divide by the window's
     * share of the line length to express movement at the line's average ink density.
     */
    internal fun horizontalDistance(a: Profile, b: Profile): Double {
        val left = InkCdf(a.columns)
        val right = InkCdf(b.columns)
        val steps = a.width + b.width
        val window = min(steps, 4 * max(a.height, b.height))
        val gaps = DoubleArray(window)
        var sum = 0.0
        var worst = 0.0
        for (step in 0 until steps) {
            val fraction = (step + 0.5) / steps
            val gap = abs(left.at(fraction) - right.at(fraction))
            val index = step % window
            sum += gap - gaps[index]
            gaps[index] = gap
            worst = max(worst, sum)
        }
        return worst * 0.5 * steps / window
    }

    /** Keep the plain crop's existing mask and unscaled contrast only for the placement check. */
    class PlainInk(
        val x: Int, val y: Int, val width: Int, private val pixels: IntArray, private val color: Int, private val bg: Int,
        val on: BooleanArray, private val contrast: DoubleArray,
    ) {
        fun flat(row: Int) = row in 0 until pixels.size / width && LocalInk.flatRow(pixels, width, row, color, bg)

        // Luma has three decimal places. Compare in those units so exactly half still fails.
        fun strength(i: Int) = (contrast[i] * 255_000).roundToInt()
    }

    /** A run's ink on both sides and how far Vitro's [top] and [bottom] are from the web's, device px from each slot's top. */
    private class InkRows(val web: Profile, val vitro: Profile, val top: Int, val bottom: Int) {
        // Only excuse a cutoff crossing on plain paper. Every missing web stroke must still
        // hold more than half its local ink summed over neighboring pixels at the same place
        // in the slot, so a stroke split across two subpixels (16+16 vs 6+32+6, #4883) passes
        // while a cut row or shifted stroke still fails.
        fun hasBottomInk(lefts: Pair<Int, Int>?): Boolean {
            val w = web.plain ?: return false
            val v = vitro.plain ?: return false
            val dx = w.x - v.x + (lefts?.let { it.second - it.first } ?: 0)
            for (row in max(0, web.height + bottom) until web.height) {
                val wy = web.top - w.y + row
                val vy = vitro.top - v.y + row - top
                if (!w.flat(wy) || !v.flat(vy)) return false
                for (x in 0 until w.width) {
                    val i = wy * w.width + x
                    if (!w.on[i]) continue
                    val wNear = max(0, x - 1)..min(w.width - 1, x + 1)
                    val vNear = max(0, x + dx - 1)..min(v.width - 1, x + dx + 1)
                    val wSum = wNear.sumOf { w.strength(wy * w.width + it) }
                    val vSum = vNear.sumOf { v.strength(vy * v.width + it) }
                    if (2 * vSum <= wSum) return false
                }
            }
            return true
        }
    }

    /**
     * [p]'s ink rows, or null where there's nothing to compare: no pair, a pair the text gates already fail, more than one
     * line, other words, or no ink on a side, which [notes] says (#3102).
     */
    private fun inkRows(
        p: TextPair, web: IntArray, ww: Int, wh: Int, webTop: Int, vitro: IntArray, vw: Int, vh: Int, vitroTop: Int, density: Float,
        notes: MutableList<String>?, webRuns: List<Run>, vitroRuns: List<Run>, withRows: Boolean = false,
    ): InkRows? {
        val v = p.vitro ?: return null
        if (p.problems.isNotEmpty() || p.web.lines != 1 || v.lines != 1 || norm(p.web.visible) != norm(v.visible)) return null
        val (pw, pv) = pairedProfiles(p, web, ww, wh, vitro, vw, vh, density, webRuns, vitroRuns, withColumns = true, withRows = withRows) ?: return null
        val inkless = listOfNotNull("the web's".takeIf { pw == null || pw.height == 0 }, "Vitro's".takeIf { pv == null || pv.height == 0 })
        if (inkless.isNotEmpty()) {
            notes?.add("rows not measured: “${norm(p.web.visible).take(40)}” has no ink in ${inkless.joinToString(" or ")} box")
            return null
        }
        if (pw == null || pv == null) return null
        return InkRows(pw, pv, (pv.top - vitroTop) - (pw.top - webTop), (pv.top + pv.height - vitroTop) - (pw.top + pw.height - webTop))
    }

    private fun signed(n: Int) = if (n > 0) "+$n" else "$n"

    /**
     * For a case that gates its texts' rows (its `text_rows`, #3072): each pair of one-line runs with the same visible
     * text whose ink top or bottom, from its slot's top ([webTop], [vitroTop]: px in each image), lies more than
     * [MAX_TEXT_ROWS_CSS] from the web's. Apply the same tolerance to [horizontalDistance] within the run.
     * The text gates match text, and the ink and shape gates leave every text box
     * out, so a run drawn a few px lower in its own box passed them all: More Info's Hebrew title, 4 device px low.
     * A pair whose box has no ink on a side (nothing to read its rows from) isn't measured, and says so in [notes] (#3102).
     */
    fun rowProblems(
        pairs: List<TextPair>, web: IntArray, ww: Int, wh: Int, webTop: Int, vitro: IntArray, vw: Int, vh: Int, vitroTop: Int, density: Float,
        notes: MutableList<String>? = null, webRuns: List<Run> = emptyList(), vitroRuns: List<Run> = emptyList(),
    ): List<String> = pairs.mapNotNull { p ->
        val rows = inkRows(p, web, ww, wh, webTop, vitro, vw, vh, vitroTop, density, notes, webRuns, vitroRuns) ?: return@mapNotNull null
        if (max(abs(rows.top), abs(rows.bottom)) <= MAX_TEXT_ROWS_CSS * density) {
            val distance = horizontalDistance(rows.web, rows.vitro)
            if (distance <= MAX_TEXT_ROWS_CSS * density) return@mapNotNull null
            return@mapNotNull "different horizontal ink distribution: “${norm(p.web.visible).take(40)}” peak local shift ${(distance * 10).roundToInt() / 10.0} device px"
        }
        "drawn on other rows: “${norm(p.web.visible).take(40)}” ink top ${signed(rows.top)}, bottom ${signed(rows.bottom)} device px against the web's"
    }

    /**
     * For every case (#3998): each pair of one-line runs with the same visible text that Vitro draws off the web's place,
     * its ink's top and bottom both more than [MAX_TEXT_ROWS_CSS] up or both down, and each whose top is in place, and whose
     * bottom is more than that short with its letters as much shorter: their tails cut off. An edge alone that's off any other way is most
     * often another text's ink or a shape behind it, so only a `text_rows` case fails for that ([rowProblems]).
     * With [lefts], the slots' left edges in the web's and Vitro's image, also each whose ink's left and right are both more than
     * [MAX_TEXT_SIDEWAYS_PX] off the same way: its words are all there and as wide, and stand somewhere else.
     *
     * Not judged, as [notes] says: a run too close in color to what's behind it to read ([FAINT_TEXT]), and the cut of a
     * run that another one's box overlaps, whose ink may be the other's, or that is cut at its side, where the last
     * letter's stem may show on one side only (a "42" sliced through its "4").
     */
    fun placeProblems(
        pairs: List<TextPair>, web: IntArray, ww: Int, wh: Int, webTop: Int, vitro: IntArray, vw: Int, vh: Int, vitroTop: Int, density: Float,
        notes: MutableList<String>? = null, webRuns: List<Run> = emptyList(), vitroRuns: List<Run> = emptyList(), lefts: Pair<Int, Int>? = null,
    ): List<String> = pairs.mapNotNull { p ->
        val rows = inkRows(p, web, ww, wh, webTop, vitro, vw, vh, vitroTop, density, null, webRuns, vitroRuns, withRows = true) ?: return@mapNotNull null
        val limit = MAX_TEXT_ROWS_CSS * density
        val off = (rows.top > limit && rows.bottom > limit) || (rows.top < -limit && rows.bottom < -limit)
        val cut = abs(rows.top) <= limit && rows.bottom < -limit && rows.web.height - rows.vitro.height > limit &&
            !rows.hasBottomInk(lefts)
        val sideways = lefts?.takeIf { rows.web.left >= 0 && rows.vitro.left >= 0 }?.let { (webLeft, vitroLeft) ->
            val left = (rows.vitro.left - vitroLeft) - (rows.web.left - webLeft)
            (left to left + rows.vitro.width - rows.web.width).takeIf { (l, r) -> min(l, r) > MAX_TEXT_SIDEWAYS_PX || max(l, r) < -MAX_TEXT_SIDEWAYS_PX }
        }
        if (!off && !cut && sideways == null) return@mapNotNull null
        val name = "“${norm(p.web.visible).take(40)}”"
        if (faint(p.web, web, ww, wh) || p.vitro?.let { faint(it, vitro, vw, vh) } == true) {
            notes?.add("place not judged: $name is too close in color to what's behind it")
            return@mapNotNull null
        }
        if (off) return@mapNotNull "drawn off its place: $name ink top ${signed(rows.top)}, bottom ${signed(rows.bottom)} device px against the web's"
        val what = if (cut) "cut" else "place"
        if (neighbourBoxes(p.web, webRuns).isNotEmpty() || p.vitro?.let { neighbourBoxes(it, vitroRuns) }.orEmpty().isNotEmpty()) {
            notes?.add("$what not judged: another text lies over $name")
            return@mapNotNull null
        }
        if (norm(p.web.visible) != norm(p.web.text)) {
            notes?.add("$what not judged: $name is cut at its side")
            return@mapNotNull null
        }
        if (!cut && sideways != null) return@mapNotNull "drawn off its place: $name ink left ${signed(sideways.first)}, right ${signed(sideways.second)} device px against the web's"
        "cut off at the bottom: $name ends ${-rows.bottom} device px above the web's"
    }

    /** Whether [run]'s color is within [FAINT_TEXT] of what's behind it in its box. One whose color isn't known is read as it is. */
    private fun faint(run: Run, px: IntArray, w: Int, h: Int): Boolean {
        val color = run.color ?: return false
        val box = run.weighBox ?: run.box ?: return false
        val xs = max(0, box[0]) until min(w, box[0] + box[2])
        val ys = max(0, box[1]) until min(h, box[1] + box[3])
        if (xs.isEmpty() || ys.isEmpty()) return false
        val inBox = IntArray(xs.count() * ys.count())
        var k = 0
        for (y in ys) for (x in xs) inBox[k++] = px[y * w + x]
        return abs(luma(color) - luma(background(inBox))) / 255.0 < FAINT_TEXT
    }

    /** How far apart the vertical cut amounts of a cut one-line text may sit, device px (#4675). */
    const val MAX_CUT_DIFF_PX = 2.0

    /**
     * One text as a side shows it (a dump's run): [visible] with its ellipsis, [lines], [box] (x, y, w, h px), and its
     * text [color] (ARGB) when the dump gives one ([inkProfile]). [weighBox] is where its weight and width are read when
     * that isn't [box]: Vitro's one-line run on a line well under its glyphs (a clock's digits) is weighed in its line
     * box, as the web probe cuts its own box, while [box] keeps the glyphs whole for the ink and shape gates to leave out
     * (VitroDump, RunBox). [inner] and [outer]: what shows read half a device px inside and outside the clip's edges,
     * when a character sits that near one (null: [visible] both ways), each line apart (a "\n" between them), for
     * [sameButEdge] and [sameLinesButEdge]. [faded]: a fade lies over part of it, and [cut]: something
     * above or below cuts into its one line ([cutTop], [cutBottom] in device px, #4675, [rowEnd]). [shared]: the
     * end columns of its crop another text ends in ([SharedEdge]). [covered]: an opaque shape hides all of it ([CoveredText]).
     */
    data class Run(
        val visible: String, val text: String, val lines: Int, val box: IntArray?, val size: Double, val weight: Int,
        val color: Int? = null, val weighBox: IntArray? = null, val inner: String? = null, val outer: String? = null,
        val faded: Boolean = false, val shared: SharedEdge.Sides? = null, val cut: Boolean = false,
        val cutTop: Double = 0.0, val cutBottom: Double = 0.0, val covered: Boolean = false,
    )

    /**
     * Vertical cut differences across paired one-line runs (#4675): when either side cuts into a line's glyphs
     * (`cut == true`), both sides' top and bottom cut amounts (device px) must stay within [MAX_CUT_DIFF_PX].
     * Catches Vitro showing a cut line whole or cutting it 2 px higher or lower than Home Assistant.
     * [rows]: how many rows of a pair look different where it's cut ([CutInk]). Under [MAX_CUT_DIFF_PX] nobody sees it.
     */
    fun cutProblems(pairs: List<TextPair>, rows: (TextPair) -> Int = { Int.MAX_VALUE }): List<String> = buildList {
        for (p in pairs) {
            val v = p.vitro ?: continue
            if (p.problems.isNotEmpty() || !samePairedText(p)) continue
            if (!p.web.cut && !v.cut) continue
            val dt = abs(p.web.cutTop - v.cutTop)
            val db = abs(p.web.cutBottom - v.cutBottom)
            if ((dt >= MAX_CUT_DIFF_PX || db >= MAX_CUT_DIFF_PX) && rows(p) >= MAX_CUT_DIFF_PX) {
                val edge = if (dt >= db) "top" else "bottom"
                val wPx = if (dt >= db) p.web.cutTop else p.web.cutBottom
                val vPx = if (dt >= db) v.cutTop else v.cutBottom
                add("cut differently: “${norm(p.web.visible).take(60)}” is cut at its $edge by ${"%.1f".format(java.util.Locale.ROOT, wPx)} px on the web, ${"%.1f".format(java.util.Locale.ROOT, vPx)} px in Vitro")
            }
        }
    }

    /**
     * How the edge of its row leaves [run] with only part of its ink, or null when it doesn't: the row's fade (a
     * `mask-image`, [Run.faded]) lies over some of it, or a scroller cuts its one line with no "…". The last character
     * is then a few faint or cut pixels, whose weight and width a fraction of a px swings ("12:" of "12:34 (Paused)"
     * under a heading's fade: weight -12%, width +18%, for the same picture). So does a header the line is scrolled
     * behind ([Run.cut]): its box takes in the header's own pixels too (a calendar's "7": +38% for the same picture,
     * #4628). Its words and place are still compared.
     */
    fun rowEnd(run: Run): String? {
        if (run.faded) return "faded at its row's end"
        if (run.cut) return "cut at its top or bottom"
        val shown = norm(run.visible)
        val whole = norm(run.text)
        return "cut at its row's end".takeIf { run.lines == 1 && shown.isNotEmpty() && '…' !in shown && shown.length < whole.length && within(shown, whole) }
    }

    /** Whether [part]'s characters are all in [whole], in their order: a cut in mixed Hebrew and English leaves some from each side. */
    private fun within(part: String, whole: String): Boolean {
        var i = 0
        for (c in whole) if (i < part.length && part[i] == c) i++
        return i == part.length
    }

    /**
     * A web run against Vitro's: [vitro] null when no Vitro run shows those words; [problems] in words. On a Vitro run
     * with text the web doesn't show (its [web] is the run itself, its problem starts with [EXTRA]), [extra] is where
     * that text is: character ranges of its shown text (whitespace collapsed and trimmed), for [matchedBoxes].
     */
    data class TextPair(val web: Run, val vitro: Run?, val problems: List<String>, val extra: List<IntRange> = emptyList())

    /**
     * [s] as both engines' texts are compared: whitespace collapsed, and without bidi controls, which neither draws (a
     * Hebrew number's LRM in HA's text, a page-direction mark in Vitro's), or a zero-width space (where Vitro lets a line end), as the host's reader leaves them out (#3220).
     */
    private fun norm(s: String) = s.filterNot { it.isBidiControl() || it == '\u200B' }.replace(Regex("[\\s\\u00A0]+"), " ").trim()

    /**
     * Whether [p]'s two sides show the same text as pairing reads it ([norm]: bidi controls and spaces aside), so its
     * weight and width are judged: a Hebrew legend value with a direction mark on one side is judged too (#3222 review).
     */
    fun samePairedText(p: TextPair): Boolean = p.vitro != null && norm(p.web.visible) == norm(p.vitro.visible)

    /**
     * Whether [web] and [vitro] show the same characters but for ones on the clip's edge on both engines (#3079). A char
     * whose middle is within half a device px of the edge it's read against, inside or out, may show or not
     * ([Run.inner], [Run.outer]: ShownChars.EDGE, and the same in the web probe). The engines place a glyph a few
     * hundredths of a px apart: Bubble's "Kitchen Pendant" has its "d" at 111.024 device px on HA's page and 110.963 in
     * Vitro, against a scroll port's edge at 111.0, and its pixels are the same. That's sub-px rounding, which the
     * parity bar doesn't chase. The rule is the same for every case: what one side shows for sure, the other shows, and
     * what one side shows, the other could.
     *
     * Char by char, in order ([inOrder]), not as one string inside another: an edge char needn't be at either end of
     * the string. A run on two lines has the right edge on each ("ab" over "cd", the "b" on it: "ab cd" against "a cd"),
     * and an English name's Hebrew word draws its first letter rightmost (#3089).
     */
    fun sameButEdge(web: Run, vitro: Run): Boolean {
        val ws = norm(web.visible)
        val vs = norm(vitro.visible)
        val wi = norm(web.inner ?: web.visible)
        val wo = norm(web.outer ?: web.visible)
        val vi = norm(vitro.inner ?: vitro.visible)
        val vo = norm(vitro.outer ?: vitro.visible)
        return inOrder(vi, ws) && inOrder(wi, vs) && inOrder(vs, wo) && inOrder(ws, vo)
    }

    /**
     * One line cut bare at its end, the same but for a character whose middle is on the edge on one side, where the other is
     * sure of all it shows ([sameButEdge] wants the edge on both): a card's columns end on whole px in Vitro and between them
     * on the page, so the whole line may lie up to [MAX_TEXT_SIDEWAYS_PX] apart, as every text may, and the edge falls to the
     * other side of a letter's middle (the "פ" of a Hebrew "מופעל" in five narrow columns, 1.2 px apart and the same to look
     * at). The end where the text starts, which nothing cuts, is the one that has to stand in the same place: its left, or
     * the right of a right-to-left text. With the edge at a letter of its own on each side the cuts are a letter apart.
     */
    private fun cutAPxApart(web: Run, vitro: Run, webAt: IntArray?, vitroAt: IntArray?): Boolean {
        val a = web.box ?: return false
        val b = vitro.box ?: return false
        if (webAt == null || vitroAt == null || web.lines != 1 || vitro.lines != 1) return false
        val (sure, edge) = when {
            web.inner == null && web.outer == null && vitro.inner != null && vitro.outer != null -> web to vitro
            vitro.inner == null && vitro.outer == null && web.inner != null && web.outer != null -> vitro to web
            else -> return false
        }
        val text = norm(web.text)
        val wv = norm(web.visible)
        val vv = norm(vitro.visible)
        if (norm(vitro.text) != text) return false
        val prefix = text.startsWith(wv) && text.startsWith(vv)
        val suffix = !prefix && text.endsWith(wv) && text.endsWith(vv)
        if (!prefix && !suffix) return false
        val fromLeft = (b[0] - vitroAt[0]) - (a[0] - webAt[0])
        // By its first letter, as `dir="auto"` has it. A suffix cut clips the starting end (#4206), so the anchor flips.
        val rtl = text.firstOrNull { it.isLetter() }?.directionality.let { it == CharDirectionality.RIGHT_TO_LEFT || it == CharDirectionality.RIGHT_TO_LEFT_ARABIC }
        val anchorRight = if (prefix) rtl else !rtl
        if (abs(if (anchorRight) fromLeft + b[2] - a[2] else fromLeft) > MAX_TEXT_SIDEWAYS_PX) return false
        return norm(sure.visible) == norm(requireNotNull(edge.inner)) || norm(sure.visible) == norm(requireNotNull(edge.outer))
    }

    /**
     * Whether all [run] shows past what the other side has ([matched]) is on the clip's edge, none of it for sure: a line
     * the clip's bottom cuts through the middle ("Novem" at a calendar list's end, #3495). The other side may leave it
     * out, as it may a single character there ([sameButEdge]). What shows for sure on one side only still fails.
     */
    private fun onEdge(run: Run, matched: String): Boolean = run.inner != null && inOrder(norm(run.inner), norm(matched))

    /** Whether every char of [a] is in [b], in the same order (a subsequence of it). */
    internal fun inOrder(a: String, b: String): Boolean {
        var j = 0
        for (c in a) {
            while (j < b.length && b[j] != c) j++
            if (j == b.length) return false
            j++
        }
        return true
    }

    /**
     * Whether [web] and [vitro] show as many lines but for a line whose only char is on the edge (#3089): each side's
     * line count is in the other's [edgeLines], as each side's chars must be ([sameButEdge]).
     */
    internal fun sameLinesButEdge(web: Run, vitro: Run): Boolean = web.lines in edgeLines(vitro) && vitro.lines in edgeLines(web)

    /**
     * How many lines [run] shows a char on for sure, up to how many it may: [Run.inner] and [Run.outer] keep each line
     * apart, so a wrapped line whose only char is on the edge is a line that may show. A run with no char on the edge
     * shows [Run.lines] lines.
     */
    internal fun edgeLines(run: Run): IntRange {
        val i = run.inner
        val o = run.outer
        if (i == null || o == null) return run.lines..run.lines
        fun count(s: String) = s.split('\n').count { norm(it).isNotEmpty() }
        return count(i)..count(o)
    }

    /**
     * Pairs every web run with the Vitro run that shows it. Exact first (the same visible string), for every web run
     * before any other kind, so a short label inside a longer one ("Light" before "Hall Light") can't take the Vitro run
     * the longer one shows whole. Then a Vitro run that shows it inside a longer string (Vitro draws "Desk Lamp · 35 min"
     * in one view where HA has two nodes), or that shows, ellipsis and all, a line of several web runs one ellipsis cuts
     * ([cutLines]), then one whose full text is the same but shows other characters (cut elsewhere, by another
     * ellipsis, on more lines). Each Vitro run is used once for an exact match. Problems: the
     * visible text differs, the ellipsis is elsewhere by more than [cutWithinSlack] allows, the line count differs, or
     * Vitro shows nothing like it.
     * [described] is what a view says to screen readers whose drawing the dump reads no text from: a web run whose words
     * are in it, each copy once, is present, with nothing more to compare. "1" isn't in "21" (#4409).
     * [webAt] and [vitroAt] are the card's corner (x, y px) on each side, which a text shown twice is placed from: its
     * nearest other is its own. A tapped chart's value box repeats the legend's names, and Vitro draws that box on its
     * canvas, so from each side's first text Vitro's legend was nearest the web's box (#3998).
     */
    fun matchTexts(web: List<Run>, vitro: List<Run>, described: List<String> = emptyList(), webAt: IntArray? = null, vitroAt: IntArray? = null): List<TextPair> {
        // What of each Vitro run no web run has claimed yet: a web run takes its own occurrence, so one Vitro run never
        // stands for two identical web runs, and what's left at the end is text Vitro shows and the web doesn't. A claimed
        // character becomes a space, so what's left keeps the run's own offsets (for [TextPair.extra]).
        val shown = vitro.map { norm(it.visible) }
        val left = shown.toMutableList()
        // The same, but for what lone symbols claimed: the edge rule reads a Vitro run whole only while no other web run
        // has claimed a word of it. A web "°" takes the first Vitro run with a "°", which needn't be its own (#3089).
        val bySymbols = shown.toMutableList()
        // Those claims: the web run, the Vitro run and where in it.
        val symbolClaims = ArrayList<Triple<Int, Int, IntRange>>()
        val spoken = described.map(::norm).toMutableList()
        val out = arrayOfNulls<TextPair>(web.size)
        fun take(k: Int, range: IntRange) { left[k] = left[k].replaceRange(range, " ".repeat(range.last - range.first + 1)) }
        fun takeAll(k: Int) { left[k] = " ".repeat(left[k].length) }
        // Moves each lone symbol's claim on Vitro run [k] to another Vitro run that still shows that symbol, as the edge
        // rule takes [k] whole: one Vitro "°" never stands for two web runs. False when one has nowhere to go, which
        // means Vitro shows fewer of that symbol than the web does. Called once [k] is taken whole, so it finds no
        // symbol in [k] itself.
        fun rehome(k: Int): Boolean {
            for ((n, claim) in symbolClaims.withIndex()) {
                val (w, at, _) = claim
                if (at != k) continue
                val pattern = Regex(Regex.escape(norm(web[w].visible)))
                val to = vitro.indices.firstOrNull { j -> !vitro[j].visible.contains('…') && pattern.containsMatchIn(left[j]) } ?: return false
                val range = pattern.find(left[to])!!.range
                take(to, range)
                bySymbols[to] = bySymbols[to].replaceRange(range, " ".repeat(range.last - range.first + 1))
                symbolClaims[n] = Triple(w, to, range)
                out[w] = TextPair(web[w], vitro[to], emptyList())
            }
            return true
        }
        // A web run no Vitro run shows exactly: inside a longer run, described, the same text shown otherwise, or none.
        fun partOrNone(i: Int): TextPair {
            val wr = web[i]
            val wv = norm(wr.visible)
            // A word inside a longer run at word boundaries; a symbol alone ("°" after HA's "21") anywhere in it.
            val symbol = wv.none { it.isLetterOrDigit() }
            val pattern = if (symbol) Regex(Regex.escape(wv)) else Regex(WORD_START + Regex.escape(wv) + WORD_END)
            val inside = if (wv.contains('…')) null else vitro.indices.firstOrNull { k -> !vitro[k].visible.contains('…') && pattern.containsMatchIn(left[k]) }
            if (inside != null) {
                val range = pattern.find(left[inside])!!.range
                take(inside, range)
                if (symbol) {
                    bySymbols[inside] = bySymbols[inside].replaceRange(range, " ".repeat(range.last - range.first + 1))
                    symbolClaims += Triple(i, inside, range)
                }
                return TextPair(wr, vitro[inside], emptyList())
            }
            // Not for a run Vitro draws too, the same but for a char on the clip's edge: that one is compared with it below.
            // A row's description holds its whole name, so it stood for the web's "t" of "RF socket", and Vitro's "et" of
            // the same row was left over as extra text (#3822).
            val drawn = vitro.indices.any { k -> left[k] == shown[k] && norm(vitro[k].text) == norm(wr.text) && sameButEdge(wr, vitro[k]) }
            val said = if (drawn || wv.isEmpty()) -1 else spoken.indexOfFirst { pattern.containsMatchIn(it) }
            if (said >= 0) {
                val range = pattern.find(spoken[said])!!.range
                spoken[said] = spoken[said].replaceRange(range, " ".repeat(range.last - range.first + 1))
                val d = described[said]
                return TextPair(wr, Run(d, d, wr.lines, null, wr.size, wr.weight), emptyList())
            }
            val wt = norm(wr.text)
            // Cut text: Android's TextUtils.ellipsize keeps only what it shows, so the other side's full text is gone.
            // Two cuts of one text share their start. A cut against a whole text needs four characters of it to be
            // the same text; two cuts need one, since a narrow box keeps one or two either side ("In…" and "I…" of
            // "Inside" in a 150 px glance card), and the runs both show the same text whole were paired first.
            fun stem(s: String) = norm(s).removeSuffix("…").trimEnd()
            val cut = wv.endsWith('…')
            // A Vitro stem must also be a start of the web's own full text ("Ink…" isn't "Inside"), and of the
            // candidates the one sharing the longest start wins ("Kitch…" takes "Kit…" over "K…").
            val a = stem(wv)
            val sameText = vitro.indices.firstOrNull { k -> left[k].isNotBlank() && (norm(vitro[k].text) == wt || (wt.isNotEmpty() && norm(vitro[k].text).contains(wt))) }
                ?: vitro.indices.filter { k ->
                    val b = stem(vitro[k].visible)
                    val vitroCut = vitro[k].visible.trimEnd().endsWith('…')
                    val least = if (cut && vitroCut) 1 else 4
                    left[k].isNotBlank() && (cut || vitroCut) && minOf(a.length, b.length) >= least && (a.startsWith(b) || b.startsWith(a)) &&
                        (wt.isEmpty() || wt.startsWith(b))
                }.maxByOrNull { k -> minOf(a.length, stem(vitro[k].visible).length) }
            if (sameText != null) {
                val v = vitro[sameText]
                // The edge rule reads the Vitro run whole, so it holds only while no other web run has claimed any of it
                // but a lone symbol, whose claim then moves to another Vitro run ([rehome]): a web "Desk" inside Vitro's
                // "Desk Lam" mustn't let a web "Desk Lamp" pass on the same "Desk" (#3081 review). And on as many lines,
                // but for a line whose only char is on the edge ([sameLinesButEdge]): an edge char never moves a word to
                // another line.
                val whole = left[sameText] == bySymbols[sameText]
                takeAll(sameText)
                val why = when {
                    wv.contains('…') || v.visible.contains('…') ->
                        if (cutWithinSlack(wr, v)) null else "cut differently: web “${wv.take(60)}”, Vitro “${norm(v.visible).take(60)}”"
                    !whole || !(sameButEdge(wr, v) || cutAPxApart(wr, v, webAt, vitroAt)) || !rehome(sameText) -> "shows other characters: web “${wv.take(60)}”, Vitro “${norm(v.visible).take(60)}”"
                    !sameLinesButEdge(wr, v) -> "“${wv.take(60)}”: ${wr.lines} line(s) on the web, ${v.lines} in Vitro"
                    else -> null
                }
                return TextPair(wr, v, listOfNotNull(why))
            }
            return TextPair(wr, null, if (onEdge(wr, "")) emptyList() else listOf("not in Vitro: “${wv.take(60)}”"))
        }
        fun first(runs: List<Run>, i: Int) = runs.mapNotNull { it.box?.get(i) }.minOrNull() ?: 0
        val known = webAt != null && vitroAt != null
        val webX0 = if (known) webAt[0] else first(web, 0)
        val webY0 = if (known) webAt[1] else first(web, 1)
        val vitroX0 = if (known) vitroAt[0] else first(vitro, 0)
        val vitroY0 = if (known) vitroAt[1] else first(vitro, 1)
        fun exactCost(w: Run, v: Run): Int {
            val wb = w.box; val vb = v.box
            val pos = if (wb != null && vb != null) {
                abs((wb[0] - webX0 + wb[2] / 2) - (vb[0] - vitroX0 + vb[2] / 2)) +
                    abs((wb[1] - webY0 + wb[3] / 2) - (vb[1] - vitroY0 + vb[3] / 2))
            } else 0
            val sizeDiff = if (w.size > 0 && v.size > 0) (abs(w.size - v.size) * 5).roundToInt() else 0
            val lineDiff = if (w.lines != v.lines) 500 else 0
            return pos + sizeDiff + lineDiff
        }
        // Repeated names cut against different state widths (#5032): "Liv" over "Li" can read as "Li"
        // over "L". Reserve each proven edge pair in its own row before the exact "Li" crosses rows.
        if (webAt != null && vitroAt != null) {
            val cuts = web.indices.filter { i ->
                val run = web[i]
                run.lines == 1 && run.visible != run.text && '…' !in run.visible
            }
            for (rows in cuts.groupBy { web[it].text }.values) {
                if (rows.size < 2) continue
                for (i in rows) {
                    val w = web[i]
                    val top = (w.box ?: continue)[1] - webAt[1]
                    val k = vitro.indices.singleOrNull { j ->
                        val v = vitro[j]
                        left[j].isNotBlank() && v.text == w.text && v.visible != w.visible && '…' !in v.visible &&
                            v.box != null && abs(v.box[1] - vitroAt[1] - top) <= 1 && cutAPxApart(w, v, webAt, vitroAt)
                    } ?: continue
                    takeAll(k)
                    out[i] = TextPair(w, vitro[k], emptyList())
                }
            }
        }
        // When the same visible text appears more than once on the web (e.g. a tile's 12 px secondary "Heat"
        // and a 14 px dropdown's "Heat"), pair each exact Vitro run with the web run closest in position (and size),
        // leaving the other web run to match inside a compound Vitro view ("Heat · 20.5 °C").
        val webByExact = LinkedHashMap<String, MutableList<Int>>()
        for ((i, wr) in web.withIndex()) if (out[i] == null) webByExact.getOrPut(norm(wr.visible)) { ArrayList() } += i
        for ((wv, ws) in webByExact) {
            val vs = vitro.indices.filterTo(ArrayList()) { left[it] == wv && shown[it] == wv }
            if (vs.isEmpty()) continue
            val usedW = BooleanArray(ws.size)
            val usedV = BooleanArray(vs.size)
            repeat(min(ws.size, vs.size)) {
                var bestWi = -1; var bestVi = -1; var bestCost = Int.MAX_VALUE
                for (a in ws.indices) {
                    if (usedW[a]) continue
                    for (b in vs.indices) {
                        if (usedV[b]) continue
                        val c = if (ws.size == 1 && vs.size == 1) 0 else exactCost(web[ws[a]], vitro[vs[b]])
                        if (c < bestCost) { bestCost = c; bestWi = a; bestVi = b }
                    }
                }
                usedW[bestWi] = true; usedV[bestVi] = true
                val i = ws[bestWi]; val k = vs[bestVi]
                takeAll(k)
                val wr = web[i]; val v = vitro[k]
                val p = if (v.lines != wr.lines) listOf("“${wv.take(60)}”: ${wr.lines} line(s) on the web, ${v.lines} in Vitro") else emptyList()
                out[i] = TextPair(wr, v, p)
            }
        }
        cutLines(web, vitro, shown, left, out)
        linesOfOneView(web, vitro, shown, left, out)
        for (i in web.indices) {
            if (out[i] != null) continue
            out[i] = partOrNone(i)
        }
        val pairs = out.filterNotNull().toMutableList()
        // Text Vitro shows that no web run accounts for (a word or a number; separators and lone symbols aside).
        for ((k, rest) in left.withIndex()) {
            val extra = rest.replace(Regex("[\\s\\u00A0]+"), " ").trim()
            if (extra.count { it.isLetterOrDigit() } < 2 || onEdge(vitro[k], shown[k].filterIndexed { i, _ -> rest[i] == ' ' })) continue
            val ranges = Regex("\\S+").findAll(rest).map { it.range }.toList()
            pairs += TextPair(vitro[k], vitro[k], listOf(EXTRA + "“${extra.take(60)}”"), ranges)
        }
        return pairs
    }

    /**
     * Where a word of a longer text starts and ends ([matchTexts]): letters and digits of any script are words, and a number
     * goes on past its separator. So "21" isn't in "21.5 °C" and "灯" isn't in "客厅灯" (#4409).
     */
    private const val WORD_START = """(?<![\p{L}\p{M}\p{N}_])(?<!\p{N}[.,])"""
    private const val WORD_END = """(?![\p{L}\p{M}\p{N}_])(?![.,]\p{N})"""

    /**
     * How many characters two cuts of one text may keep apart and still pass ([cutWithinSlack]). Vitro cuts a one-line
     * text with Android's own ellipsis (float advances, a whole-px box, a "…" measured at its own size), where GeckoView
     * cuts at app units, so the two may keep a character or two apart at the same box: "Livin…" against "Living…".
     * Copying Gecko's cut point exactly cost a measure at 32 times the font size on the main thread for every cut label
     * (agreed 2026-12-03). Three characters off is a box or a font that differs, and stays a problem.
     */
    const val CUT_SLACK_CHARS = 2

    /**
     * How many characters a text one side shows whole may run past what the other side keeps before its "…", and still
     * pass ([cutWithinSlack]): the text barely fits the one box and barely doesn't fit the other.
     */
    const val BARELY_FITS_CHARS = 1

    /**
     * Whether [web] and [vitro] (one text, matched by its full text or its kept start, at least one of them cut) differ
     * only where they cut, within the slack Android's own ellipsis is allowed:
     *
     * Only for one line each: a cut on a wrapped text's last line is GeckoWrap's, still Gecko's exact point.
     *
     * - both cut, the shorter kept stem a start of the longer, at most [CUT_SLACK_CHARS] apart;
     * - one cut and the other whole, the whole one showing all of its text (and all of the web's, when the web is the
     *   cut side), starting with the cut one's stem and barely fitting: at most [BARELY_FITS_CHARS] longer than that
     *   stem, or its box at most one average glyph (the cut side's box over its shown characters) wider than the cut
     *   side's box. A side that lost its ellipsis (clipped bare, or only its first line shown) isn't whole.
     *
     * Anything else stays a problem: a cut three or more characters off, a whole text that runs well past where the
     * other side cuts it (spilling out of its box instead of being cut), another line count, other characters.
     */
    internal fun cutWithinSlack(web: Run, vitro: Run): Boolean {
        if (web.lines != 1 || vitro.lines != 1) return false
        val wv = norm(web.visible)
        val vv = norm(vitro.visible)
        val webCut = wv.endsWith('…')
        val vitroCut = vv.endsWith('…')
        fun stem(s: String) = s.removeSuffix("…").trimEnd()
        if (webCut && vitroCut) {
            val a = stem(wv)
            val b = stem(vv)
            val (short, long) = if (a.length <= b.length) a to b else b to a
            return long.startsWith(short) && long.length - short.length <= CUT_SLACK_CHARS
        }
        if (webCut == vitroCut) return false
        val (cutRun, wholeRun) = if (webCut) web to vitro else vitro to web
        val cut = if (webCut) wv else vv
        val whole = if (webCut) vv else wv
        // An ellipsis inside the text (not where it ends) is no cut this slack is for.
        if (whole.contains('…') || cut.dropLast(1).contains('…')) return false
        val kept = stem(cut)
        if (!whole.startsWith(kept)) return false
        // Whole means all of it: the side's own full text, and the web's when the web is the one cut.
        if (whole != norm(wholeRun.text)) return false
        if (webCut && whole != norm(web.text)) return false
        if (whole.length - kept.length <= BARELY_FITS_CHARS) return true
        val cb = cutRun.box ?: return false
        val wb = wholeRun.box ?: return false
        val glyph = cb[2].toDouble() / cut.length
        return wb[2] - cb[2] <= glyph
    }

    /**
     * One line HA writes in several nodes and Vitro in one view, cut by one ellipsis: HA's alert card writes its state,
     * an `ha-relative-time` and its area in one `white-space: nowrap; text-overflow: ellipsis` span (frontend 20261125.1,
     * `hui-alert-card.ts` lines 171–178; `ha-tile-info.ts` lines 130–138), and in a narrow card GeckoView cuts that line
     * once, at its end, across the nodes: "Open", "·" and "5 min.…", where Vitro's one view shows "Open · 5 min.…". No
     * part is found alone, since a part is looked for only inside a run with no ellipsis (a cut run's text is gone past
     * the cut). So the web runs that aren't paired yet, one after another on one line, are put back together, with a
     * space where the web's boxes leave one between them, and they pair with an unclaimed one-line Vitro run that shows
     * exactly that line: the same characters, with the ellipsis in the same place. Anything else is left to the other
     * checks, which report it as before.
     */
    private fun cutLines(web: List<Run>, vitro: List<Run>, shown: List<String>, left: MutableList<String>, out: Array<TextPair?>) {
        fun sameLine(a: IntArray?, b: IntArray?): Boolean {
            if (a == null || b == null) return true
            return abs((a[1] + a[3] / 2.0) - (b[1] + b[3] / 2.0)) <= minOf(a[3], b[3]) / 2.0 && b[0] >= a[0]
        }
        // The gap between two runs' boxes, as a share of the line's height: a space (a quarter of an em, the line's
        // height being 1.2 em or more) leaves a gap; two nodes with nothing between them, none past rounding.
        fun gap(a: IntArray?, b: IntArray?): String {
            if (a == null || b == null) return " "
            return if (b[0] - (a[0] + a[2]) >= 0.15 * minOf(a[3], b[3])) " " else ""
        }
        for (k in vitro.indices) {
            val target = shown[k]
            if (left[k] != target || vitro[k].lines != 1 || !target.endsWith('…')) continue
            var i = 0
            while (i < web.size) {
                if (out[i] != null || web[i].lines != 1) { i++; continue }
                var line = norm(web[i].visible)
                var j = i
                while (line.length < target.length && target.startsWith(line) && j + 1 < web.size && out[j + 1] == null &&
                    web[j + 1].lines == 1 && sameLine(web[j].box, web[j + 1].box)) {
                    j++
                    line += gap(web[j - 1].box, web[j].box) + norm(web[j].visible)
                }
                if (j > i && line == target) {
                    for (n in i..j) out[n] = TextPair(web[n], vitro[k], emptyList())
                    left[k] = " ".repeat(left[k].length)
                    break
                }
                i++
            }
        }
    }

    /**
     * Lines HA writes as separate nodes and Vitro in one view, each line cut on its own: a Markdown paragraph with
     * `white-space: nowrap; text-overflow: ellipsis` and a `<br>` ("Now playing: Short<br>Up next: A very long song…").
     * The web probe reads one run per text node, so the `<br>` makes two runs on two lines, while Vitro's dump reads
     * one run per view, both lines joined by a space. A web run is looked for inside a longer run only where that run
     * has no ellipsis, so neither line would pair. Here the web runs that aren't paired yet, one under another, are
     * laid over an unclaimed Vitro run of as many lines that has an ellipsis, line by line from its start: a web line
     * shown whole must be there as it is, and a cut one (on either side) takes the Vitro text up to its next "…". The
     * web runs must use up the whole Vitro run, one line each. Each line is then judged as one line on its own: the
     * same text, or a cut within [cutWithinSlack]. A line cut elsewhere is reported as "cut differently".
     */
    private fun linesOfOneView(web: List<Run>, vitro: List<Run>, shown: List<String>, left: MutableList<String>, out: Array<TextPair?>) {
        // The next web line starts below the one before it (null boxes: in order).
        fun below(a: IntArray?, b: IntArray?) = a == null || b == null || b[1] >= a[1] + a[3] / 2.0
        fun stem(s: String) = s.removeSuffix("…").trimEnd()
        for (k in vitro.indices) {
            val target = shown[k]
            if (left[k] != target || vitro[k].lines < 2 || !target.contains('…')) continue
            for (i in web.indices) {
                if (out[i] != null) continue
                val pieces = ArrayList<Pair<Int, String>>()
                var rest = target
                var j = i
                while (rest.isNotEmpty() && j < web.size && out[j] == null && web[j].lines == 1 &&
                    (j == i || below(web[j - 1].box, web[j].box))) {
                    val wv = norm(web[j].visible)
                    val piece = when {
                        rest == wv || rest.startsWith("$wv ") -> wv
                        rest.contains('…') -> rest.substring(0, rest.indexOf('…') + 1)
                        else -> break
                    }
                    // Two cuts of one line share their start; a line that shares none is another line.
                    val a = stem(wv)
                    val b = stem(piece)
                    if (a.isEmpty() || b.isEmpty() || !(a.startsWith(b) || b.startsWith(a))) break
                    pieces += j to piece
                    rest = rest.substring(piece.length).trimStart()
                    j++
                }
                if (rest.isNotEmpty() || pieces.size != vitro[k].lines) continue
                for ((n, piece) in pieces) {
                    val wr = web[n]
                    val wv = norm(wr.visible)
                    val line = Run(piece, piece, 1, null, vitro[k].size, vitro[k].weight)
                    val why = if (piece == wv || cutWithinSlack(wr, line)) null else "cut differently: web “${wv.take(60)}”, Vitro “${piece.take(60)}”"
                    out[n] = TextPair(wr, vitro[k], listOfNotNull(why))
                }
                left[k] = " ".repeat(left[k].length)
                break
            }
        }
    }

    /**
     * The parts of [run]'s box (x, y, w, h px) that show text the web shows too, for the ink and shape gates' text mask:
     * the box less [extra] ([TextPair.extra], the characters only Vitro shows), which stays in those gates. On one line
     * each part is the box's slice by character share (an estimate: glyphs differ in width), widened by half a
     * character on each side so the shared glyphs' edges stay masked. A run on more lines keeps its whole box (where its
     * lines break isn't in the dump); a run whose every word is extra has no part.
     */
    fun matchedBoxes(run: Run, extra: List<IntRange>): List<IntArray> {
        val box = run.box ?: return emptyList()
        val shown = norm(run.visible)
        if (extra.isEmpty()) return listOf(box)
        val isExtra = BooleanArray(shown.length).also { e -> for (r in extra) for (c in r) if (c in e.indices) e[c] = true }
        // The matched characters: each stretch with no extra character in it, whitespace at its ends dropped.
        val parts = ArrayList<IntRange>()
        var c = 0
        while (c < shown.length) {
            if (isExtra[c] || shown[c].isWhitespace()) { c++; continue }
            var e = c
            while (e + 1 < shown.length && !isExtra[e + 1]) e++
            val next = e + 1
            while (shown[e].isWhitespace()) e--
            parts += c..e
            c = next
        }
        if (parts.isEmpty()) return emptyList()
        if (run.lines > 1) return listOf(box)
        val per = box[2].toDouble() / shown.length
        return parts.map { r ->
            val x0 = max(0.0, (r.first - 0.5) * per).toInt(); val x1 = min(box[2].toDouble(), (r.last + 1.5) * per).roundToInt()
            intArrayOf(box[0] + x0, box[1], x1 - x0, box[3])
        }
    }

    /** The start of the problem [matchTexts] gives a Vitro run (its [TextPair.web] is the run itself) with text the web doesn't show. */
    const val EXTRA = "extra in Vitro: "

    /** Box-filters [px] ([w] x [h]) to [sw] x [sh] luma samples. */
    private fun lumaGrid(px: IntArray, w: Int, h: Int, sw: Int, sh: Int): DoubleArray {
        val out = DoubleArray(sw * sh)
        val sx = w.toDouble() / sw; val sy = h.toDouble() / sh
        for (y in 0 until sh) for (x in 0 until sw) {
            val x0 = (x * sx).toInt(); val x1 = max(x0 + 1, min(w, ((x + 1) * sx).roundToInt()))
            val y0 = (y * sy).toInt(); val y1 = max(y0 + 1, min(h, ((y + 1) * sy).roundToInt()))
            var s = 0.0; var n = 0
            for (yy in y0 until y1) for (xx in x0 until x1) { s += luma(px[yy * w + xx]); n++ }
            out[y * sw + x] = s / n
        }
        return out
    }

    /** The worst square: its SSIM and where it is (x, y, side, in the crop's px). */
    data class Shape(val ssim: Double, val at: IntArray?)

    /**
     * The lowest SSIM over [SSIM_SQUARE] CSS px squares of [a] and [b] (same size, [w] x [h] px, [density] px per CSS
     * px) that hold ink on either side, with Vitro's square allowed [SSIM_SHIFT] CSS px away. Compared at two samples
     * per CSS px: fine enough for a stroke, coarse enough that subpixel antialiasing doesn't count. A square that fails
     * and holds only a line's soft edge is judged once more a little further over, with the line in it ([SoftEdge]).
     * [softEdges] off judges every square where it is (tests).
     */
    fun worstSsim(a: IntArray, b: IntArray, w: Int, h: Int, density: Float, exclude: List<IntArray> = emptyList(), softEdges: Boolean = true): Shape {
        val scale = 2
        val sw = max(1, (w / density * scale).roundToInt()); val sh = max(1, (h / density * scale).roundToInt())
        val la = lumaGrid(a, w, h, sw, sh); val lb = lumaGrid(b, w, h, sw, sh)
        val side = SSIM_SQUARE * scale
        val shift = SSIM_SHIFT * scale
        if (sw < side || sh < side) return Shape(1.0, null)
        val ia = ink(a); val ib = ink(b)
        fun hasInk(x: Int, y: Int): Boolean {
            // In the crop's px.
            val px0 = (x * w / sw); val py0 = (y * h / sh); val px1 = min(w, (x + side) * w / sw); val py1 = min(h, (y + side) * h / sh)
            // A square over a text run is the text gates' (exact text, weight, width): its glyphs' subpixel placement
            // isn't a shape difference.
            if (exclude.any { r -> px0 < r[0] + r[2] && r[0] < px1 && py0 < r[1] + r[3] && r[1] < py1 }) return false
            var n = 0
            for (yy in py0 until py1) for (xx in px0 until px1) if (ia[yy * w + xx] || ib[yy * w + xx]) { n++; if (n > 8) return true }
            return false
        }
        val c1 = (0.01 * 255) * (0.01 * 255); val c2 = (0.03 * 255) * (0.03 * 255)
        fun ssim(x: Int, y: Int, bx: Int, by: Int): Double {
            var ma = 0.0; var mb = 0.0
            val n = side * side
            for (j in 0 until side) for (i in 0 until side) { ma += la[(y + j) * sw + x + i]; mb += lb[(by + j) * sw + bx + i] }
            ma /= n; mb /= n
            var va = 0.0; var vb = 0.0; var cov = 0.0
            for (j in 0 until side) for (i in 0 until side) {
                val da = la[(y + j) * sw + x + i] - ma; val db = lb[(by + j) * sw + bx + i] - mb
                va += da * da; vb += db * db; cov += da * db
            }
            va /= n; vb /= n; cov /= n
            // A near-flat square (a faint outline at 5% white) has no shape to compare: its SSIM is noise.
            if (va < FLAT_VARIANCE && vb < FLAT_VARIANCE) return 1.0
            return ((2 * ma * mb + c1) * (2 * cov + c2)) / ((ma * ma + mb * mb + c1) * (va + vb + c2))
        }
        fun score(x: Int, y: Int): Double {
            var best = -1.0
            for (dy in -shift..shift step scale) for (dx in -shift..shift step scale) {
                val bx = x + dx; val by = y + dy
                if (bx < 0 || by < 0 || bx > sw - side || by > sh - side) continue
                best = max(best, ssim(x, y, bx, by))
                if (best > 0.99) break
            }
            return best
        }
        var worst = 1.0
        var at: IntArray? = null
        val step = 4 * scale
        var y = 0
        while (y <= sh - side) {
            var x = 0
            while (x <= sw - side) {
                if (hasInk(x, y)) {
                    var best = score(x, y)
                    var from = x to y
                    // Only the soft edge of a line beside it: the square that holds the line says whether the shape differs.
                    if (softEdges && best < MIN_SSIM) SoftEdge.move(la, lb, sw, sh, x, y, side, scale)?.let { (dx, dy) ->
                        if (hasInk(x + dx, y + dy)) { best = score(x + dx, y + dy); from = x + dx to y + dy }
                    }
                    if (best < worst) { worst = best; at = intArrayOf(from.first * w / sw, from.second * h / sh, side * w / sw) }
                }
                x += step
            }
            y += step
        }
        return Shape(worst, at)
    }

    /** sqrt for callers that want ParityDiff's 0..1 region scale from [yiq]. */
    fun distance(a: Int, b: Int): Double = sqrt(yiq(a, b))
}
