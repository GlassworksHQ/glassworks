/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/**
 * Whether an island's GeckoView surface reached the screen only in part: its top drawn, and below one line, down to the
 * island's bottom, nothing but the pure black of a surface never composited.
 *
 * The device run called an island undrawn only when its whole inside was one flat fill (DeviceParityRun's `flat`). On
 * CI's emulator a screen of twelve apexcharts islands drew some of them only down to a line: the title and the top of
 * the chart, then opaque #000000 to the card's bottom (#1442; shard 8 of run 47073588026, twice, and of run
 * 47063149165: `x-census-apexcharts-card-offset-states`, `-pie-energy`, `-line-title` and more at w150 and w498). Such
 * an island counted as drawn, was captured, and failed the run as a regression, while the same screen matched on the
 * local emulator. HA's cards and page are never that black: its dark theme's card is #1c1c1c and its page #18181b, and a
 * light theme is lighter still. So only exact opaque black counts, never a near-black, and only a band that reaches the
 * island's bottom edge, as an uncomposited part does.
 */
internal object IslandComposite {
    /** Opaque pure black: what a GeckoView surface shows where nothing was composited yet. */
    const val BLACK: Int = 0xFF000000.toInt()

    /**
     * How many rows, counted up from the bottom of the rect [x], [y], [w] x [h] of [px] (a screenshot [stride] px wide
     * and [height] tall), are pure [BLACK] all the way across (every third px sampled, as `flat` samples).
     */
    fun blackRowsAtBottom(px: IntArray, stride: Int, height: Int, x: Int, y: Int, w: Int, h: Int): Int {
        if (w <= 0 || h <= 0 || stride <= 0 || height <= 0) return 0
        val x0 = x.coerceIn(0, stride - 1); val y0 = y.coerceIn(0, height - 1)
        val x1 = (x + w).coerceIn(x0 + 1, stride); val y1 = (y + h).coerceIn(y0 + 1, height)
        var rows = 0
        for (yy in y1 - 1 downTo y0) {
            var xx = x0
            while (xx < x1) {
                if (px[yy * stride + xx] != BLACK) return rows
                xx += 3
            }
            rows++
        }
        return rows
    }

    /**
     * Whether the rect's bottom [minRows] rows or more are pure black: an island only partly composited. [minRows] is
     * 8 dp at the screen's density in the run, enough that a card's own black line (a border, a chart's axis) never
     * counts; the CI bands were 100 px and more.
     */
    fun partlyComposited(px: IntArray, stride: Int, height: Int, x: Int, y: Int, w: Int, h: Int, minRows: Int): Boolean =
        blackRowsAtBottom(px, stride, height, x, y, w, h) >= minRows.coerceAtLeast(1)

    /**
     * Whether a card's [slot] (x, y, w and h, screen px), or any island of it ([islands], each its own rect), is only
     * partly composited, each rect inset by [inset] on every side as the run looks inside a card, with [inset] rows as the
     * band's least height. [pixels] reads a rect of the capture, already clamped to its [screenW] x [screenH], as ARGB
     * row by row. A rect with no part on the capture is never partly composited.
     *
     * Each island on its own, too (#1599): a card that holds two islands side by side (a horizontal stack of island
     * button-cards) has the stack's gap between them, drawn in the page's color. Both islands uncomposited, pure black
     * to their bottoms, left the slot black everywhere but that gap: not black all the way across, not one flat fill,
     * so it counted as drawn, and CI graded the card a regression where it couldn't be compared.
     */
    fun slotPartlyComposited(
        screenW: Int, screenH: Int, slot: IntArray, islands: List<IntArray>, inset: Int,
        pixels: (x: Int, y: Int, w: Int, h: Int) -> IntArray,
    ): Boolean = (listOf(slot) + islands).any { r -> rectPartlyComposited(screenW, screenH, r, inset, pixels) }

    /**
     * Whether the island at [island] (x, y, w and h, screen px), whose page's view reaches [reachPx] px past its right
     * edge (the dump's `reach`, the island's overflowEndPx), shows a column of pure [BLACK] there, from [inset] below its
     * top to [inset] above its bottom: that part of the surface not composited yet (#1945).
     *
     * On CI an island drew its card, held still, and its view's reach was still opaque black: the capture showed a black
     * line beside the card (w150/x-grid-island-cardmod-light and -plain-light, run 48808851125: "Vitro island 71, its
     * page's view 73 (reach 1)"; the rerun matched). The island wait looks [inset] inside the island's edges, so it never
     * saw it. Only the reach, past the island, where its card never draws: a card's own black border on its last column
     * is the card. Only a column black all the way down, as only an uncomposited band counts in [partlyComposited], and
     * only with [inset] rows of the island on the capture at least (one all but off the screen leaves too few to tell a
     * seam from a black pixel).
     */
    fun reachSeam(
        screenW: Int, screenH: Int, island: IntArray, reachPx: Int, inset: Int,
        pixels: (x: Int, y: Int, w: Int, h: Int) -> IntArray,
    ): Boolean {
        if (reachPx <= 0 || screenW <= 0 || screenH <= 0) return false
        val edge = island[0] + island[2]
        val x0 = maxOf(edge, 0); val x1 = minOf(edge + reachPx, screenW)
        val y0 = maxOf(island[1] + inset, 0); val y1 = minOf(island[1] + island[3] - inset, screenH)
        if (x1 <= x0 || y1 - y0 < maxOf(inset, 1)) return false
        val w = x1 - x0; val h = y1 - y0
        val px = pixels(x0, y0, w, h)
        return (0 until w).any { c -> (0 until h).all { r -> px[r * w + c] == BLACK } }
    }

    /** One shown island of a dump slot: its [rect] (x, y, w, h, screen px) and how far its page's view [reach]es past it. */
    class Island(val rect: IntArray, val reach: Int)

    /**
     * A dump slot's shown islands (VitroDump's `islandRects` and `islandViews`, both in the order of `islandIds`): each
     * rect with its own view's reach, 0 when the dump has none for it.
     */
    fun islands(slot: org.json.JSONObject): List<Island> {
        val rects = slot.optJSONArray("islandRects") ?: return emptyList()
        val views = slot.optJSONArray("islandViews")
        return (0 until rects.length()).mapNotNull { i ->
            rects.optJSONArray(i)?.let { q -> Island(IntArray(4) { q.optInt(it) }, views?.optJSONObject(i)?.optInt("reach", 0) ?: 0) }
        }
    }

    /**
     * Whether the rect [x], [y], [w] x [h] of [px] (a screenshot [stride] px wide and [height] tall) is one flat fill:
     * every third pixel within 24 RGB levels of the first (an island page not drawn yet, matching DeviceParityRun's
     * `flat` and DeviceParityReportTest's `flatFill`).
     */
    fun isFlat(px: IntArray, stride: Int, height: Int, x: Int, y: Int, w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0 || stride <= 0 || height <= 0) return false
        val x0 = x.coerceIn(0, stride - 1); val y0 = y.coerceIn(0, height - 1)
        val x1 = (x + w).coerceIn(x0 + 1, stride); val y1 = (y + h).coerceIn(y0 + 1, height)
        val first = px[y0 * stride + x0]
        val r0 = first shr 16 and 0xff; val g0 = first shr 8 and 0xff; val b0 = first and 0xff
        for (yy in y0 until y1 step 3) {
            var xx = x0
            while (xx < x1) {
                val p = px[yy * stride + xx]
                val dr = kotlin.math.abs((p shr 16 and 0xff) - r0)
                val dg = kotlin.math.abs((p shr 8 and 0xff) - g0)
                val db = kotlin.math.abs((p and 0xff) - b0)
                if (dr + dg + db > 24) return false
                xx += 3
            }
        }
        return true
    }

    /**
     * Whether any island of a card ([islands], each its own screen rect) is still one flat fill inside [inset] on every
     * side, falling back to the card's whole [slot] rect only when [islands] is empty (#4840).
     *
     * Checking the whole slot missed a blank island whenever a stack slot also held a drawn native sibling (such as a
     * `vertical-stack` with a native tile above a web island) or a lit gap between two islands: the whole slot wasn't
     * flat, so `waitForIslands` counted the slot drawn, let the no-report fallback end early, and left `undrawnIslands`
     * empty. A rect wholly off the capture (a swipe-card's next page) or thinner than `2 * inset` is not looked at.
     */
    fun slotFlat(
        screenW: Int, screenH: Int, slot: IntArray, islands: List<IntArray>, inset: Int,
        pixels: (x: Int, y: Int, w: Int, h: Int) -> IntArray,
    ): Boolean = (islands.ifEmpty { listOf(slot) }).any { r -> rectFlat(screenW, screenH, r, inset, pixels) }

    private fun rectFlat(
        screenW: Int, screenH: Int, r: IntArray, inset: Int, pixels: (x: Int, y: Int, w: Int, h: Int) -> IntArray,
    ): Boolean {
        if (r[2] - 2 * inset <= 0 || r[3] - 2 * inset <= 0 || screenW <= 0 || screenH <= 0) return false
        val x0 = maxOf(r[0] + inset, 0); val y0 = maxOf(r[1] + inset, 0)
        val x1 = minOf(r[0] + r[2] - inset, screenW); val y1 = minOf(r[1] + r[3] - inset, screenH)
        if (x1 <= x0 || y1 <= y0) return false
        val w = x1 - x0; val h = y1 - y0
        return isFlat(pixels(x0, y0, w, h), w, h, 0, 0, w, h)
    }

    private fun rectPartlyComposited(
        screenW: Int, screenH: Int, r: IntArray, inset: Int, pixels: (x: Int, y: Int, w: Int, h: Int) -> IntArray,
    ): Boolean {
        if (r[2] - 2 * inset <= 0 || r[3] - 2 * inset <= 0 || screenW <= 0 || screenH <= 0) return false
        // The rect's part on the capture. None (an island wholly off the screen, a swipe-card's next page): nothing of
        // it to look at, never a strip of the screen's edge in its place.
        val x0 = maxOf(r[0] + inset, 0); val y0 = maxOf(r[1] + inset, 0)
        val x1 = minOf(r[0] + r[2] - inset, screenW); val y1 = minOf(r[1] + r[3] - inset, screenH)
        if (x1 <= x0 || y1 <= y0) return false
        val w = x1 - x0; val h = y1 - y0
        return partlyComposited(pixels(x0, y0, w, h), w, h, 0, 0, w, h, inset)
    }
}
