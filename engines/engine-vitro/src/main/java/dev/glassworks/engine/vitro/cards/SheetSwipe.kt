/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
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
 * | `ha-slider` in a number's row or under a light's wheel | tagged |
 * | `ha-control-switch` | [VerticalTogglePillView]; [HaControlSwitchView] is tagged |
 * | `ha-control-circular-slider` | [ThermostatDialView] |
 * | `ha-state-control-cover` | [VerticalCoverSliderView]; [CoverControlView] is tagged |
 * | `ha-hs-color-picker` | [RgbColorWheelView] |
 * | `.forecast`, `.camera-player-zoomed` | tagged; [CameraPlayerOverlay] only while it's zoomed in |
 * | `ha-control-slider` on a card | tagged ([SliderAccess.lockSheet]) |
 * | `ha-chart-base` | [ChartView] |
 * | `ha-more-info-control-select-container`, and anything else tagged `vitro_sheet_swipe_locked` | [selectContainer] |
 */
internal fun isSheetSwipeLocked(root: View, x: Float, y: Float): Boolean {
    var view: View = root
    var px = x
    var py = y
    while (true) {
        if (view !== root && (view.locksSheetSwipe() || (view as? BubbleSliderFrame)?.locksSheetAt(px, py) == true)) return true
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

/** The same drag belongs to More Info and the adaptive sheets opened on top of it. */
internal class SheetDrag(
    private val owner: ViewGroup,
    private val panel: View,
    dp: Float,
    private val dismiss: () -> Unit,
) {
    /** Called only once the panel is at rest. Another drag cancels a pending snap-back. */
    var onSettled: (() -> Unit)? = null
    private val swipe = SheetSwipeRecognizer(dp)
    private val touchSlop = android.view.ViewConfiguration.get(panel.context).scaledTouchSlop

    /** A touch on the sheet that may drag it: it started on the sheet, outside anything [isSheetSwipeLocked] keeps. */
    private var swipeTracking = false

    /** The sheet follows the finger: the touch is the sheet's, its content had a cancel. */
    internal var swipeDragging = false
        private set

    /**
     * `ha-bottom-sheet`'s `_handleTouchStart` to `_handleTouchEnd`, as the sheet sees each of a touch's events (its
     * content's first, until it takes them). A touch that starts on the sheet, outside anything that drags or scrolls
     * on its own, moves the sheet down with the finger, never above where it rests; on release a swipe down closes it
     * and one up puts it back, and a slower release closes it once it's down more than half its height, else it goes
     * back over 300 ms (`ease-out`). A second finger puts it back too. The finger has to pass Android's touch slop
     * before the sheet takes the touch from what's under it, so a tap stays a tap. True once the sheet has the touch.
     */
    fun trackSwipe(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeDragging = false
                val x = ev.x - panel.left - panel.translationX
                val y = ev.y - panel.top - panel.translationY
                val onSheet = x >= 0f && y >= 0f && x < panel.width && y < panel.height
                swipeTracking = onSheet && !isSheetSwipeLocked(panel, x, y)
                if (swipeTracking) swipe.start(ev.rawY, ev.eventTime)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // `_cancelResizing`: a pinch never moves the sheet.
                if (swipeTracking) {
                    swipeTracking = false
                    if (swipeDragging) snapBack()
                }
            }
            MotionEvent.ACTION_MOVE -> if (swipeTracking) {
                val delta = swipe.move(ev.rawY, ev.eventTime)
                if (!swipeDragging && -delta > touchSlop) {
                    swipeDragging = true
                    // The finger has the sheet now: an entrance or a snap back still running stops where it is.
                    panel.animate().cancel()
                    owner.parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (swipeDragging && delta < 0f) panel.translationY = -delta
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // HA ends on touchcancel as on touchend.
                if (swipeTracking && swipeDragging) {
                    swipeTracking = false
                    val result = swipe.end(ev.eventTime)
                    val closes = if (result.isSwipe) {
                        result.isDownward
                    } else {
                        panel.height > 0 && result.delta < 0f && -result.delta > panel.height * SheetSwipeRecognizer.CLOSE_SHARE
                    }
                    if (closes) dismiss() else snapBack()
                    return true
                }
                swipeTracking = false
            }
        }
        return swipeDragging
    }

    /** Drops a touch in progress, as when the sheet becomes a dialog: its release must not close or move the new panel. */
    fun reset() {
        if (swipeDragging) owner.parent?.requestDisallowInterceptTouchEvent(false)
        swipeTracking = false
        swipeDragging = false
    }

    /** `_animateSnapBack`: back to where the sheet rests, over 300 ms with CSS's `ease-out`. */
    private fun snapBack() {
        panel.animate().cancel()
        panel.animate().translationY(0f).setDuration(SheetSwipeRecognizer.SNAP_BACK_MS)
            .setInterpolator(android.view.animation.PathInterpolator(0f, 0f, 0.58f, 1f))
            .withEndAction { onSettled?.invoke() }.start()
    }
}
