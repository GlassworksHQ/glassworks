/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.roundToInt

/**
 * The calendar grid's week container (`weeks` in [CalendarCardView]): hosts the day numbers, events and "+N" links,
 * and in month view delegates empty-cell taps, TalkBack virtual day buttons, and keyboard navigation (arrows, Tab,
 * Enter, visible focus ring) to [monthTap] without adding a view per day (`HeavyViewGuardrailsTest`, #3485, #3568).
 */
internal class CalendarWeeksView(
    context: Context,
    private val dp: Float,
    focusColor: Int,
) : ViewGroup(context) {
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * dp
        color = focusColor
    }
    private val focusRectF = RectF()

    // The parent knows which pieces fit after measuring this week's available height.
    fun include(view: View, index: Int) {
        if (view.parent == null) addViewInLayout(view, index, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT), true)
    }

    fun discard(view: View) = removeViewInLayout(view)

    /** A month's, whose weeks may not all fit. */
    var scroll: CalendarWeeksScroll? = null

    override fun canScrollVertically(direction: Int): Boolean = scroll?.can(direction) ?: false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = scroll?.intercept(ev) ?: false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(ev)
        scroll?.let { if (handled || ev.actionMasked != MotionEvent.ACTION_DOWN) it.touched(ev) }
        return handled
    }

    override fun onDetachedFromWindow() {
        scroll?.drop()
        super.onDetachedFromWindow()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val s = scroll
        if (s != null && event.actionMasked == MotionEvent.ACTION_SCROLL) {
            s.stop()
            if (s.by(-event.getAxisValue(MotionEvent.AXIS_VSCROLL) * WHEEL_CSS * dp) != 0f) return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (scroll?.scrolls != true) return
        info.isScrollable = true
        if (canScrollVertically(1)) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (canScrollVertically(-1)) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val way = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
            else -> 0
        }
        val s = scroll
        if (way == 0 || s == null) return super.performAccessibilityAction(action, arguments)
        s.stop()
        if (s.by(way * height * 0.8f) == 0f) return false
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
        return true
    }

    /** Scrolls until the rows from [top] to [bottom] (px, in this view) are in sight. */
    fun reveal(top: Float, bottom: Float) {
        val s = scroll ?: return
        s.stop()
        s.by(if (top < 0f) top else (bottom - height).coerceIn(0f, maxOf(top, 0f)))
    }

    private companion object {
        /** What a step of a mouse wheel scrolls, Android's own (`listPreferredItemHeight`). */
        const val WHEEL_CSS = 64f
    }

    var monthTap: CalendarMonthTap? = null
        set(value) {
            field = value
            isFocusable = value != null
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        monthTap?.syncFocusAfterLayout()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val tap = monthTap ?: return super.onTouchEvent(event)
        if (scroll?.touch(event) == true) {
            tap.forgetTouch()
            return true
        }
        return tap.onTouchEvent(event) || scroll?.scrolls == true
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? = monthTap?.provider

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        monthTap?.dispatchHoverEvent(event) { super.dispatchHoverEvent(it) } ?: super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (monthTap?.dispatchKeyEvent(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean {
        val tap = monthTap ?: return super.requestFocus(direction, previouslyFocusedRect)
        val entryChild = tap.childForEntry(direction)
        if (entryChild != null && entryChild.requestFocus(direction, previouslyFocusedRect)) return true
        return super.requestFocus(direction, previouslyFocusedRect)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        monthTap?.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun getFocusedRect(r: Rect) {
        if (monthTap?.fillFocusedRect(r) == true) return
        super.getFocusedRect(r)
    }

    override fun requestChildFocus(child: View?, focused: View?) {
        super.requestChildFocus(child, focused)
        invalidate()
    }

    override fun clearChildFocus(child: View?) {
        super.clearChildFocus(child)
        invalidate()
    }

    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        val tap = monthTap ?: return super.addFocusables(views, direction, focusableMode)
        if (visibility != VISIBLE || !isEnabled) return
        val touchMode = (focusableMode and FOCUSABLES_TOUCH_MODE) == FOCUSABLES_TOUCH_MODE
        if (hasFocus()) {
            // Once inside the month grid, CalendarMonthTap drives internal Tab/arrow moves; exposing only the
            // currently focused view lets FocusFinder exit cleanly without looping back into earlier grid children.
            val current = if (isFocused) this else focusedChild
            if (current != null && (!touchMode || current.isFocusableInTouchMode)) views.add(current)
            return
        }
        if (tap.hasVisibleTargets() && (!touchMode || isFocusableInTouchMode)) views.add(this)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val half = focusPaint.strokeWidth / 2f
        val maxW = width - half
        val maxH = height - half
        if (maxW <= half || maxH <= half) return
        if (isFocused) {
            val cell = monthTap?.focusedCellRect() ?: return
            val inset = half + dp
            val l = (cell.left + inset).coerceAtMost(maxW)
            val t = (cell.top + inset).coerceAtMost(maxH)
            val r = (cell.right - inset).coerceAtLeast(l)
            val b = (cell.bottom - inset).coerceAtLeast(t)
            if (r > l && b > t) {
                focusRectF.set(l, t, r, b)
                val rad = minOf(3f * dp, focusRectF.width() / 2f, focusRectF.height() / 2f)
                canvas.drawRoundRect(focusRectF, rad, rad, focusPaint)
            }
            return
        }
        val child = focusedChild ?: return
        if (child.visibility != VISIBLE || child.width <= 0 || child.height <= 0) return
        val pad = dp
        val l = (child.left - pad).coerceIn(half, maxW)
        val t = (child.top - pad).coerceIn(half, maxH)
        val r = (child.right + pad).coerceIn(l, maxW)
        val b = (child.bottom + pad).coerceIn(t, maxH)
        if (r > l && b > t) {
            focusRectF.set(l, t, r, b)
            val isDot = child.width == child.height && child.width <= (12f * dp).roundToInt()
            val rad = if (isDot) minOf(focusRectF.width(), focusRectF.height()) / 2f
            else minOf(3f * dp, focusRectF.width() / 2f, focusRectF.height() / 2f)
            canvas.drawRoundRect(focusRectF, rad, rad, focusPaint)
        }
    }
}
