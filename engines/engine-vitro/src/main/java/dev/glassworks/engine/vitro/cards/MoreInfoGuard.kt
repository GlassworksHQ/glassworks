/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewParent
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.clickLeavesField
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.VideoRedraw
import dev.glassworks.engine.vitro.ui.isNearestGuard
import dev.glassworks.engine.vitro.ui.redrawsWithoutCardCode
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.platform.Platform

/**
 * More Info's guard, as [CardSurface] is a card's: the sheet sits over the dashboard, in no card, so no card's guard
 * catches what its controls throw. A throw in the sheet's measure, layout, draw, touch or keys, or in a control's
 * click ([setOnGuardedClick]) or its state update ([guarded]), is reported to [VitroFailures] once and closes the sheet
 * ([closeAfterFailure], on the next main-thread message, outside the pass it failed in); from then on the sheet draws
 * nothing and takes every touch, so nothing of its own runs again. The app goes on, as it does past a failed card.
 */
abstract class MoreInfoGuardFrame(context: Context) : FrameLayout(context) {
    /** What the sheet threw, once it has; null while it works. */
    internal var failure: Throwable? = null
        private set

    init {
        // Every draw goes through [draw]'s catch, even with no background to draw.
        setWillNotDraw(false)
    }

    /** Closes the sheet at once, without its exit: it threw. Runs once, from the main looper. */
    protected abstract fun closeAfterFailure()

    /** The sheet threw at [where]: reported, then closed. Only the first failure counts. */
    internal fun fail(where: String, error: Throwable) {
        if (failure != null) return
        failure = error
        VitroFailures.report(where, TYPE, error)
        // Not from inside the measure, layout, draw or touch that threw: the host removes the sheet.
        if (isAttachedToWindow) post { closeOnce() } else closeOnce()
    }

    private var closed = false

    private fun closeOnce() {
        if (closed) return
        closed = true
        try {
            closeAfterFailure()
        } catch (e: Exception) {
            VitroFailures.report("update", TYPE, e)
        }
    }

    /** Runs [block], the sheet's own code outside its passes (a state update, a timer): a throw closes the sheet. */
    internal fun guarded(where: String, block: () -> Unit): Boolean {
        if (failure != null) return false
        return try {
            block()
            true
        } catch (e: Exception) {
            fail(where, e)
            false
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (failure == null) {
            try {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            } catch (e: Exception) {
                fail("measure", e)
            }
        }
        setMeasuredDimension(resolveSize(0, widthMeasureSpec), resolveSize(0, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (failure != null) return
        try {
            super.onLayout(changed, left, top, right, bottom)
        } catch (e: Exception) {
            fail("layout", e)
        }
    }

    override fun draw(canvas: Canvas) {
        if (failure != null) return
        val saved = canvas.saveCount
        try {
            super.draw(canvas)
        } catch (e: Exception) {
            canvas.restoreToCount(saved)
            fail("draw", e)
        }
    }

    /**
     * A view in the sheet changed (Android 8 and later, hardware drawing): the sheet records itself again, so the
     * changed view's draw runs inside [draw]'s catch rather than straight from Android's redraw, as a card does. A card
     * inside the sheet guards its own views ([isNearestGuard]), a video frame runs no sheet code.
     */
    @TargetApi(Build.VERSION_CODES.O)
    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        if (!redrawsWithoutCardCode(target) && isNearestGuard(this, target)) invalidate()
    }

    /** As [onDescendantInvalidated], on Android 6 and 7. */
    @Deprecated("ViewGroup's, deprecated in API 26, where onDescendantInvalidated takes over")
    override fun invalidateChildInParent(location: IntArray, dirty: Rect): ViewParent? {
        if (!Platform.hasDescendantInvalidated && isHardwareAccelerated && !VideoRedraw.isVideoFrame(this)) invalidate()
        @Suppress("DEPRECATION")
        return super.invalidateChildInParent(location, dirty)
    }

    final override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Closing after a failure: nothing under it or in it reacts meanwhile.
        if (failure != null) return true
        return try {
            dispatchGuardedTouch(ev)
        } catch (e: Exception) {
            fail("touch", e)
            true
        }
    }

    /** The sheet's touch dispatch, run inside [dispatchTouchEvent]'s catch. */
    protected open fun dispatchGuardedTouch(ev: MotionEvent): Boolean = super.dispatchTouchEvent(ev)

    final override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (failure != null) return true
        return try {
            dispatchGuardedKey(event)
        } catch (e: Exception) {
            // A key's click (Enter on a button) runs its listener right here.
            fail("action", e)
            true
        }
    }

    /** The sheet's key dispatch, run inside [dispatchKeyEvent]'s catch. */
    protected open fun dispatchGuardedKey(event: KeyEvent): Boolean = super.dispatchKeyEvent(event)

    companion object {
        /** The "card type" More Info's failures are reported under ([VitroFailures.report]). */
        const val TYPE = "more-info"
    }
}

/**
 * Runs [block], a callback one of More Info's views (or a row control's) runs on its own: a click, which Android posts
 * outside every touch dispatch, a menu's pick, a slider's change. In the sheet a throw closes it ([MoreInfoGuardFrame]);
 * in a card it goes to the card's guard ([runGuarded]), which shows HA's error card. False when [block] didn't run or
 * threw.
 */
internal fun View.sheetGuarded(where: String, block: () -> Unit): Boolean {
    var v: Any? = this
    while (v is View) {
        if (v is MoreInfoGuardFrame) return v.guarded(where, block)
        if (v is CardSurface || v is ContainedCard) break
        v = v.parent
    }
    return runGuarded(where, block)
}

/** [View.setOnClickListener] through [sheetGuarded]: a click that throws closes the sheet, or fails the card. */
internal fun View.setOnGuardedClick(block: (View) -> Unit) = setOnClickListener { v ->
    v.clickLeavesField()
    v.sheetGuarded("action") { block(v) }
}

/** [View.setOnLongClickListener] through [sheetGuarded]: one that throws counts as handled. */
internal fun View.setOnGuardedLongClick(block: (View) -> Boolean) = setOnLongClickListener { v ->
    var handled = true
    v.sheetGuarded("action") { handled = block(v) }
    handled
}
