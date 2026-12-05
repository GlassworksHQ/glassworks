/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import android.graphics.RectF

/**
 * The audio halo's numbers, with no views in them: how the sheet follows a drag and where it settles ([Drag]), and
 * where the tab and the peek go when the timers sit at the bottom ([tabPlace], [peekBottom]). Everything is in dp.
 */
object HaloMath {
    /** How far the sheet travels from closed to open, dp: it follows the finger 1 : 1 over it. */
    const val TRAVEL_DP = 270f
    /** Past the top the sheet gives 30 % of the drag, and at most 6 % more. */
    const val RUBBER = 0.3f
    const val RUBBER_MAX = 0.06f
    /** Opens when pulled past this much of the way. */
    const val OPEN_AT = 0.35f
    /** Dragged down from open below this, it closes. */
    const val CLOSE_BELOW = 0.65f
    /** A flick faster than this opens or closes it, whatever the distance, dp per second. */
    const val FLICK_DP_S = 500f

    /** The tab's touch area: 200 × 56 dp, centered on the bottom edge. */
    const val TOUCH_W_DP = 200f
    const val TOUCH_H_DP = 56f
    /** The tab's glass, 88 dp wide: the narrowest its touch area gets beside the timers. */
    const val TAB_W_DP = 88f
    /** The tab's touch area keeps this far from the timers. */
    const val CLEAR_DP = 16f

    /** Where the tab's touch area goes along the bottom edge: its [center] and its [width], dp. */
    data class TabPlace(val center: Float, val width: Float)

    /**
     * Where the sheet is during a drag that started at [start] (0 closed, 1 open) and moved [upDp] up (negative: down):
     * 0 to 1, a little past 1 with the rubber band.
     */
    fun follow(start: Float, upDp: Float): Float {
        val s = start + upDp / TRAVEL_DP
        if (s <= 1f) return s.coerceAtLeast(0f)
        return 1f + ((s - 1f) * RUBBER).coerceAtMost(RUBBER_MAX)
    }

    /**
     * Whether a released drag opens the sheet: [start] where it began, [at] where it is, [upDpS] its speed upward (dp
     * per second; negative is downward). A flick wins; otherwise a closed sheet opens past [OPEN_AT], and an open one
     * stays open above [CLOSE_BELOW].
     */
    fun settlesOpen(start: Float, at: Float, upDpS: Float): Boolean = when {
        upDpS > FLICK_DP_S -> true
        upDpS < -FLICK_DP_S -> false
        start >= 1f -> at >= CLOSE_BELOW
        else -> at > OPEN_AT
    }

    /**
     * Where the tab's touch area goes along the bottom edge of a [w] × [h] dp screen, given the timers' dock ([dock], dp,
     * or null), or null when it has no room. The touch area always keeps [CLEAR_DP] clear of the dock: if the timers sit
     * at the bottom middle, it slides to the side with more room; where neither side has its full [TOUCH_W_DP], it
     * narrows to fill the wider side, and below the tab's own [TAB_W_DP] there's no tab until the timers move. Timers
     * higher up don't move it.
     */
    fun tabPlace(w: Float, h: Float, dock: RectF?): TabPlace? {
        val mid = w / 2f
        val full = TabPlace(mid, TOUCH_W_DP)
        if (dock == null) return full
        val half = TOUCH_W_DP / 2f
        val area = RectF(mid - half, h - TOUCH_H_DP, mid + half, h)
        val keep = RectF(dock.left - CLEAR_DP, dock.top - CLEAR_DP, dock.right + CLEAR_DP, dock.bottom + CLEAR_DP)
        if (!RectF.intersects(area, keep)) return full
        val leftRoom = keep.left.coerceAtLeast(0f)
        val rightRoom = (w - keep.right).coerceAtLeast(0f)
        val right = rightRoom >= leftRoom
        val room = if (right) rightRoom else leftRoom
        if (room >= TOUCH_W_DP) {
            return TabPlace(if (right) (keep.right + half).coerceAtMost(w - half) else (keep.left - half).coerceAtLeast(half), TOUCH_W_DP)
        }
        if (room < TAB_W_DP) return null
        return TabPlace(if (right) w - room / 2f else room / 2f, room)
    }

    /** The tab's center: [tabPlace]'s, or the middle when it has no place. */
    fun tabCenter(w: Float, h: Float, dock: RectF?): Float = tabPlace(w, h, dock)?.center ?: (w / 2f)

    /**
     * Where the bottom of the peek goes, dp from the top of an [h]-dp-tall screen: [gap] above the edge, or on the
     * Mirror, [CLEAR_DP] above timers docked at the bottom when they'd be under it.
     */
    fun peekBottom(h: Float, gap: Float, peek: RectF, dock: RectF?): Float {
        val bottom = h - gap
        if (dock == null) return bottom
        val placed = RectF(peek.left, bottom - peek.height(), peek.right, bottom)
        val keep = RectF(dock.left, dock.top - CLEAR_DP, dock.right, dock.bottom)
        return if (RectF.intersects(placed, keep) && dock.top > h / 2f) minOf(bottom, dock.top - CLEAR_DP) else bottom
    }
}
