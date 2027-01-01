/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.clarity

import android.graphics.Rect
import android.view.View
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** One checked flick on the reference dashboard and the two lines it reports to the runner. */
internal class ClaritySwipe private constructor(
    private val i: Int,
    private val x: Int,
    private val lo: Int,
    private val hi: Int,
    private val max: Int,
    private val y0: Int,
) {
    // Updated on the main thread until the listener is removed at the end of the window.
    var first: Double? = null
    var last: Double? = null
    var appliedAt = 0
    var down: Double? = null

    fun ready(ph: JSONObject): JSONObject =
        JSONObject().put("t", "swipe-ready").put("n", i).put("x", x).put("y1", lo).put("y2", hi)
            .put("ms", ph.getInt("swipeMs")).put("checked", true)

    fun step(
        y: Double?,
        applied: Int,
        cap: Double,
        vsync: Double,
        framesIn: (Double, Double) -> List<Double>,
        density: () -> Double,
    ): JSONObject {
        val f0 = first
        val yNow = y ?: y0.toDouble()
        val hitEdge = y0 >= max - 1 || yNow >= max - 1
        if (f0 == null) {
            return JSONObject().put("t", "step").put("stage", "scroll").put("n", i).put("window_ms", 0).put("scrolled_px", 0)
                .put("hit_edge", hitEdge).put("raf", JSONObject().put("n", 0))
        }
        val windowMs = minOf(cap, last!! - f0 + vsync)
        val stamps = framesIn(f0, f0 + windowMs)
        val iv = ClarityStats.intervals(stamps)
        return JSONObject().put("t", "step").put("stage", "scroll").put("n", i).put("window_ms", windowMs.roundToInt())
            .put("scrolled_px", (abs(yNow - y0) / density()).roundToInt()).put("hit_edge", hitEdge)
            .put("changes_during", applied - appliedAt)
            .put("first_scroll_ms", down?.let { (f0 - it).roundToInt() } ?: JSONObject.NULL)
            .put("raf", ClarityStats.frameStats(iv, vsync)).put("raf_intervals", JSONArray(iv.map { ClarityStats.round1(it) }))
    }

    companion object {
        fun start(
            i: Int,
            view: VitroView,
            vp: Rect,
            density: Double,
            cards: Collection<Pair<CardConfig, View>>,
        ): ClaritySwipe {
            val s = view.currentScroll()
            val x = vp.left + swipeX((vp.width() / density).roundToInt(), density)
            val lo = (vp.top + vp.height() * 0.85).roundToInt()
            checkSwipeStart(view, cards, x, lo)
            return ClaritySwipe(i, x, lo, (vp.top + vp.height() * 0.15).roundToInt(),
                s?.let { (it.getChildAt(0)?.height ?: 0) - it.height } ?: 0, s?.scrollY ?: 0)
        }

        /** Screen coordinates. Only the empty space between cards is a swipe target, even on a card
         * that handles touches itself without setting isClickable. Never hunt for a different point. */
        fun checkSwipeStart(view: VitroView, cards: Collection<Pair<CardConfig, View>>, x: Int, y: Int) {
            val scroll = view.currentScroll()
            fun tappableAt(v: View): Boolean {
                if (!v.isShown || !rectOf(v).contains(x, y)) return false
                if (v.isClickable || v.isLongClickable) return true
                return v is android.view.ViewGroup && (0 until v.childCount).any { tappableAt(v.getChildAt(it)) }
            }
            val inGutter = !view.moreInfoOpen && !view.sidebar.open && scroll != null && scroll.isShown &&
                rectOf(scroll).contains(x, y) && !tappableAt(view) && cards.any { rendered(it.second) } &&
                cards.none { (_, card) -> card.isShown && rectOf(card).contains(x, y) }
            if (!inGutter) error("invalid swipe: start outside the dashboard gutter")
        }

        /** stats.js swipeX: the same masonry gap in both engines, in physical pixels. */
        internal fun swipeX(width: Int, density: Double): Int {
            val x = when (width) {
                in 0..599 -> 6.0
                in 900..1199 -> 4.0 + (width - 8) / 3.0
                else -> width / 2.0
            }
            return (x * density).roundToInt()
        }
    }
}

internal fun rectOf(v: View): Rect {
    val loc = IntArray(2)
    v.getLocationOnScreen(loc)
    return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
}

/** Drawn: laid out with a size and shown (harness.js `rendered`: its ha-card laid out). */
internal fun rendered(v: View?): Boolean = v != null && v.height > 0 && v.width > 0 && v.isShown
