/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import dev.glassworks.engine.vitro.R

/**
 * HA's `SwipeGestureRecognizer` (`common/util/swipe-gesture-recognizer.ts`, frontend 20261125.1), which
 * `ha-bottom-sheet` drags its sheet with. Positions in px, times in ms (a touch's event time); [density] turns HA's
 * thresholds, in CSS px, into px.
 *
 * - [move]'s delta is the start less the finger's place: negative while the finger is below where it started.
 * - [end] calls the release a swipe when the finger moved faster than 0.5 CSS px/ms on average from its start to its
 *   last move, unless that last move is 100 ms or more before the release (a finger that stopped): then it isn't one.
 */
internal class SheetSwipeRecognizer(private val density: Float) {
    private var startY = 0f
    private var startTime = 0L
    private var lastY = 0f
    private var lastTime = 0L

    /** The last [move]'s delta. */
    var delta = 0f
        private set

    fun start(y: Float, time: Long) {
        startY = y
        lastY = y
        startTime = time
        lastTime = time
        delta = 0f
    }

    fun move(y: Float, time: Long): Float {
        delta = startY - y
        lastY = y
        lastTime = time
        return delta
    }

    /** CSS px per ms, positive downward; 0 when the last move is [MOVEMENT_TIME_MS] or more before [now]. */
    fun velocity(now: Long): Float {
        if (now - lastTime >= MOVEMENT_TIME_MS) return 0f
        val dt = lastTime - startTime
        return if (dt > 0) (lastY - startY) / density / dt else 0f
    }

    /** The release at [now]: a swipe (and which way), or a drag [delta] decides. */
    fun end(now: Long): Result {
        val v = velocity(now)
        return Result(isSwipe = kotlin.math.abs(v) > VELOCITY_SWIPE, isDownward = v > 0f, delta = delta)
    }

    data class Result(val isSwipe: Boolean, val isDownward: Boolean, val delta: Float)

    companion object {
        /** `VELOCITY_SWIPE_THRESHOLD`, CSS px per ms. */
        const val VELOCITY_SWIPE = 0.5f

        /** `MOVEMENT_TIME_THRESHOLD`. */
        const val MOVEMENT_TIME_MS = 100L

        /** `_handleTouchEnd`: a slow release closes the sheet past this share of its height. */
        const val CLOSE_SHARE = 0.5f

        /** `BOTTOM_SHEET_ANIMATION_DURATION_MS`: the snap back. */
        const val SNAP_BACK_MS = 300L
    }
}

/**
 * HA's `isSwipeLocked`: whether a touch at ([x], [y]) in [root]'s coordinates belongs to the sheet's content rather
 * than to the sheet. It does when a view under it, from the touched one up to [root], is scrolled away from its top
 * (`scrollTop > 0`) or is a control that drags on its own, HA's `SWIPE_LOCKED_COMPONENTS` and `SWIPE_LOCKED_CLASSES`:
 *
 * | HA | Vitro |
 * |---|---|
 * | `ha-control-slider`, `ha-slider`, `volume-slider-container` | [VerticalSliderPillView], [ColorTempSliderView], [SeekBar] |
 * | `ha-control-switch` | [VerticalTogglePillView] |
 * | `ha-control-circular-slider` | [ThermostatDialView] |
 * | `ha-state-control-cover` | [VerticalCoverSliderView] |
 * | `ha-hs-color-picker` | [RgbColorWheelView] |
 * | `ha-chart-base` | [ChartView] |
 * | `ha-more-info-control-select-container`, and anything else tagged `vitro_sheet_swipe_locked` | [selectContainer] |
 */
internal fun isSheetSwipeLocked(root: View, x: Float, y: Float): Boolean {
    var view: View = root
    var px = x
    var py = y
    while (true) {
        if (view !== root && view.locksSheetSwipe()) return true
        val group = view as? ViewGroup ?: return false
        // The topmost child under the point, as a touch picks it: the last drawn first.
        val cx = px + group.scrollX
        val cy = py + group.scrollY
        var hit: View? = null
        for (i in group.childCount - 1 downTo 0) {
            val c = group.getChildAt(i)
            if (c.visibility != View.VISIBLE) continue
            val lx = cx - c.left - c.translationX
            val ly = cy - c.top - c.translationY
            if (lx >= 0f && ly >= 0f && lx < c.width && ly < c.height) {
                hit = c
                px = lx
                py = ly
                break
            }
        }
        view = hit ?: return false
    }
}

private fun View.locksSheetSwipe(): Boolean =
    scrollY > 0 || getTag(R.id.vitro_sheet_swipe_locked) == true ||
        this is SeekBar || this is VerticalSliderPillView || this is ColorTempSliderView || this is VerticalTogglePillView ||
        this is ThermostatDialView || this is VerticalCoverSliderView || this is RgbColorWheelView || this is ChartView
