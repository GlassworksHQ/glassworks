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
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.runGuarded
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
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

    override fun computeScroll() { scroll?.tick() }

    override fun onDetachedFromWindow() {
        scroll?.stop()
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

/**
 * Month-view day taps, TalkBack virtual day buttons, and keyboard focus navigation (`ha-full-calendar.ts`
 * `_handleDateClick`, #3485, #3568).
 *
 * Interactive children (bars, dots, timed events, "+N" links) sit on top inside [weeks] and consume their own touches
 * and hover events first; anything else in a cell falls through here and opens that day in day view. With a keyboard
 * or D-pad, Tab walks each visible day cell followed by its event buttons and "+N more" link in reading order, arrows
 * move across columns/rows (stepping through a day's events and "+N more" link vertically, and across same-row dots
 * horizontally), and Enter/Space/DPAD_CENTER opens the focused day (or lets a focused event/"+N" child handle its own
 * click). Drags past touch slop, long presses, multi-touch and cancellations are ignored.
 */
internal class CalendarMonthTap(
    private val weeks: CalendarWeeksView,
    private val cols: Int,
    private val rows: Int,
    private val dp: Float,
    private val days: List<Long>,
    private val rowTops: FloatArray,
    private val rowHs: FloatArray,
    private val lineCss: () -> Float,
    private val cellCss: () -> Float,
    private val bodyTopInWeeks: () -> Float,
    private val describeDay: (Long) -> String,
    private val onDay: (Long) -> Unit,
) {
    private sealed class Target {
        data class Day(val index: Int) : Target()
        data class Child(val view: View, val dayIndex: Int) : Target()
    }

    private val touchSlop = ViewConfiguration.get(weeks.context).scaledTouchSlop.toFloat()
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()

    private var downIndex = -1
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var moved = false

    private var a11yFocused = NO_NODE
    private var hovered = NO_NODE
    private var keyboardFocused = NO_NODE
    private var pendingFocusNode = NO_NODE
    private var pendingConfirmKey = 0

    /** The finger scrolls the weeks: it opens no day. */
    fun forgetTouch() {
        downIndex = -1
        moved = true
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val idx = dayAt(event.x, event.y)
                if (idx < 0) return false
                downIndex = idx
                downX = event.x
                downY = event.y
                downTime = event.eventTime
                moved = false
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                downIndex = -1
                moved = true
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (downIndex < 0) return false
                if (!moved && hypot(event.x - downX, event.y - downY) > touchSlop) {
                    moved = true
                    downIndex = -1
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                downIndex = -1
                moved = false
                return false
            }
            MotionEvent.ACTION_UP -> {
                val idx = downIndex
                downIndex = -1
                if (idx < 0 || moved) return true
                if (event.eventTime - downTime >= longPressTimeout) return true
                if (dayAt(event.x, event.y) != idx) return true
                weeks.playSoundEffect(SoundEffectConstants.CLICK)
                open(idx)
                return true
            }
        }
        return false
    }

    private fun open(index: Int) {
        val day = days.getOrNull(index) ?: return
        weeks.runGuarded("dayTap") { onDay(day) }
    }

    /** Day index (`0 until days.size`) at `(x, y)` in [weeks]'s coordinates, or `-1` outside any visible cell. */
    fun dayAt(x: Float, y: Float): Int {
        val w = weeks.width
        val h = weeks.height
        if (w <= 0 || h <= 0 || x < 0f || x >= w || y < 0f || y >= h) return -1
        val line = lineCss()
        val cell = cellCss()
        if (cell <= 0f) return -1
        val inset = line * dp
        if (x < inset || x >= w - inset) return -1
        val stride = (cell + line) * dp
        val ltrCol = floor((x - inset) / stride).toInt().coerceIn(0, cols - 1)
        val col = if (pageRtl(weeks)) cols - 1 - ltrCol else ltrCol
        val bodyTop = bodyTopInWeeks()
        for (r in 0 until rows) {
            val top = bodyTop + rowTops[r] * dp
            val bottom = top + rowHs[r] * dp
            if (y >= top && y < bottom) {
                val idx = r * cols + col
                return if (idx in days.indices) idx else -1
            }
        }
        return -1
    }

    /** Cell [index]'s visible rect inside [weeks], or null when clipped completely out of view. */
    fun visibleCellRect(index: Int): Rect? {
        if (index !in days.indices || weeks.width <= 0 || weeks.height <= 0) return null
        val cell = cellCss()
        if (cell <= 0f) return null
        val line = lineCss()
        val r = index / cols
        val c = index % cols
        val cw = cell * dp
        val ltrLeft = dp * (line + c * (cell + line))
        val left = if (pageRtl(weeks)) weeks.width - ltrLeft - cw else ltrLeft
        val top = bodyTopInWeeks() + rowTops[r] * dp
        val rect = Rect(left.roundToInt(), top.roundToInt(), (left + cw).roundToInt(), (top + rowHs[r] * dp).roundToInt())
        return if (rect.intersect(0, 0, weeks.width, weeks.height)) rect else null
    }

    /** Visible rect of the keyboard-focused virtual day cell, or null when none is focused. */
    fun focusedCellRect(): Rect? {
        if (!weeks.isFocused || keyboardFocused == NO_NODE) return null
        return visibleCellRect(keyboardFocused - 1)
    }

    /** Fills [out] with the focused virtual day cell's bounds for Android's [View.getFocusedRect]. */
    fun fillFocusedRect(out: Rect): Boolean {
        val rect = focusedCellRect() ?: return false
        out.set(rect)
        return true
    }

    fun hasVisibleTargets(): Boolean {
        for (i in days.indices) if (visibleCellRect(i) != null) return true
        return false
    }

    /**
     * When Shift+Tab (`FOCUS_BACKWARD`) enters the grid from a control after it, land on the last interactive child
     * of the last visible day if there is one so backward Tab mirrors forward Tab.
     */
    fun childForEntry(direction: Int): View? {
        if (pendingFocusNode != NO_NODE || direction != View.FOCUS_BACKWARD) return null
        return (orderedTargets().lastOrNull() as? Target.Child)?.view
    }

    fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        pendingConfirmKey = 0
        if (!gainFocus) {
            clearKeyboardFocus()
            return
        }
        val pending = pendingFocusNode
        pendingFocusNode = NO_NODE
        if (pending != NO_NODE && visibleCellRect(pending - 1) != null) {
            setKeyboardFocused(pending)
            return
        }
        val initial = pickEntryDay(direction, previouslyFocusedRect)
        if (initial >= 0) setKeyboardFocused(initial + 1) else clearKeyboardFocus()
    }

    fun syncFocusAfterLayout() {
        if (!weeks.isFocused || keyboardFocused == NO_NODE) return
        if (visibleCellRect(keyboardFocused - 1) != null) return
        val first = firstVisibleDay()
        if (first >= 0) setKeyboardFocused(first + 1) else clearKeyboardFocus()
    }

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!weeks.hasFocus()) return false
        val code = event.keyCode
        if (isConfirmKey(code)) {
            if (!weeks.isFocused || keyboardFocused == NO_NODE) return false
            if (!event.hasNoModifiers()) return false
            return when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) pendingConfirmKey = code
                    pendingConfirmKey == code
                }
                KeyEvent.ACTION_UP -> {
                    if (pendingConfirmKey != code) return false
                    pendingConfirmKey = 0
                    if (!event.isCanceled) activateVirtualDay(keyboardFocused)
                    true
                }
                else -> false
            }
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (code == KeyEvent.KEYCODE_TAB) {
            val delta = when {
                event.hasNoModifiers() -> 1
                event.hasModifiers(KeyEvent.META_SHIFT_ON) -> -1
                else -> return false
            }
            return stepTab(delta)
        }
        if (!event.hasNoModifiers()) return false
        return when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> stepHorizontal(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> stepHorizontal(1)
            KeyEvent.KEYCODE_DPAD_UP -> stepVertical(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> stepVertical(1)
            else -> false
        }
    }

    private fun isConfirmKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_SPACE

    private fun activateVirtualDay(node: Int) {
        val idx = node - 1
        if (idx !in days.indices || visibleCellRect(idx) == null) return
        sendVirtualEvent(node, AccessibilityEvent.TYPE_VIEW_CLICKED)
        weeks.playSoundEffect(SoundEffectConstants.CLICK)
        open(idx)
    }

    private fun setKeyboardFocused(node: Int) {
        if (keyboardFocused == node) return
        pendingConfirmKey = 0
        keyboardFocused = node
        visibleCellRect(node - 1)?.let { weeks.requestRectangleOnScreen(Rect(it), false) }
        sendVirtualEvent(node, AccessibilityEvent.TYPE_VIEW_FOCUSED)
        weeks.invalidate()
    }

    private fun clearKeyboardFocus() {
        if (keyboardFocused == NO_NODE) return
        keyboardFocused = NO_NODE
        weeks.invalidate()
    }

    /** Scrolls day [index]'s week into sight, for the keys. */
    private fun reveal(index: Int) {
        val top = bodyTopInWeeks() + rowTops[index / cols] * dp
        weeks.reveal(top, top + rowHs[index / cols] * dp)
    }

    private fun focusTarget(target: Target, fromTouch: Boolean = false): Boolean = when (target) {
        is Target.Day -> {
            val node = target.index + 1
            if (visibleCellRect(target.index) == null) {
                false
            } else if (weeks.isFocused) {
                setKeyboardFocused(node)
                true
            } else {
                pendingFocusNode = node
                val ok = if (fromTouch) weeks.requestFocusFromTouch() else weeks.requestFocus()
                if (!ok) pendingFocusNode = NO_NODE
                ok
            }
        }
        is Target.Child -> {
            pendingConfirmKey = 0
            if (fromTouch) target.view.requestFocusFromTouch() else target.view.requestFocus()
        }
    }

    private fun firstVisibleDay(): Int {
        for (i in days.indices) if (visibleCellRect(i) != null) return i
        return -1
    }

    private fun pickEntryDay(direction: Int, prev: Rect?): Int {
        val visible = ArrayList<Pair<Int, Rect>>(days.size)
        for (i in days.indices) visibleCellRect(i)?.let { visible += i to it }
        if (visible.isEmpty()) return -1
        if (direction == View.FOCUS_FORWARD) return visible.first().first
        if (direction == View.FOCUS_BACKWARD) return visible.last().first
        if (prev == null) return if (direction == View.FOCUS_UP) visible.last().first else visible.first().first
        return when (direction) {
            View.FOCUS_DOWN -> {
                val topRow = visible.minOf { it.first / cols }
                visible.filter { it.first / cols == topRow }.minByOrNull { abs(it.second.centerX() - prev.centerX()) }!!.first
            }
            View.FOCUS_UP -> {
                val bottomRow = visible.maxOf { it.first / cols }
                visible.filter { it.first / cols == bottomRow }.minByOrNull { abs(it.second.centerX() - prev.centerX()) }!!.first
            }
            View.FOCUS_RIGHT -> {
                val leftEdge = visible.minOf { it.second.left }
                val tolerance = (4f * dp).roundToInt()
                visible.filter { it.second.left <= leftEdge + tolerance }
                    .minByOrNull { abs(it.second.centerY() - prev.centerY()) }!!.first
            }
            View.FOCUS_LEFT -> {
                val rightEdge = visible.maxOf { it.second.right }
                val tolerance = (4f * dp).roundToInt()
                visible.filter { it.second.right >= rightEdge - tolerance }
                    .minByOrNull { abs(it.second.centerY() - prev.centerY()) }!!.first
            }
            else -> visible.first().first
        }
    }

    /** Visible focusable real children of [weeks], grouped by owning day index and sorted in visual reading order. */
    private fun childrenByDay(): Map<Int, List<View>> {
        val w = weeks.width
        val h = weeks.height
        if (w <= 0 || h <= 0) return emptyMap()
        val rtl = pageRtl(weeks)
        val grouped = HashMap<Int, ArrayList<View>>()
        for (i in 0 until weeks.childCount) {
            val child = weeks.getChildAt(i)
            if (child.visibility != View.VISIBLE || !child.isEnabled || !child.isFocusable) continue
            if (child.width <= 0 || child.height <= 0) continue
            if (child.right <= 0 || child.left >= w || child.bottom <= 0 || child.top >= h) continue
            val day = ownerDayOf(child, w, h, rtl)
            if (day < 0 || visibleCellRect(day) == null) continue
            grouped.getOrPut(day) { ArrayList() } += child
        }
        for (list in grouped.values) {
            list.sortWith(compareBy<View>({ it.top }, { if (rtl) -it.left else it.left }))
        }
        return grouped
    }

    private fun ownerDayOf(child: View, w: Int, h: Int, rtl: Boolean): Int {
        val anchorX = (if (rtl) child.right - 1f else child.left + 1f).coerceIn(0f, (w - 1).toFloat())
        val anchorY = (child.top + 1f).coerceIn(0f, (h - 1).toFloat())
        val hit = dayAt(anchorX, anchorY)
        if (hit >= 0) return hit
        val cx = ((child.left + child.right) / 2f).coerceIn(0f, (w - 1).toFloat())
        val cy = ((child.top + child.bottom) / 2f).coerceIn(0f, (h - 1).toFloat())
        return dayAt(cx, cy)
    }

    private fun orderedTargets(byDay: Map<Int, List<View>> = childrenByDay()): List<Target> {
        val out = ArrayList<Target>(days.size)
        for (i in days.indices) {
            if (visibleCellRect(i) == null) continue
            out += Target.Day(i)
            byDay[i]?.forEach { out += Target.Child(it, i) }
        }
        return out
    }

    private fun currentTarget(byDay: Map<Int, List<View>>): Target? {
        if (weeks.isFocused && keyboardFocused != NO_NODE) {
            val idx = keyboardFocused - 1
            return if (visibleCellRect(idx) != null) Target.Day(idx) else null
        }
        val child = weeks.focusedChild ?: return null
        for ((day, list) in byDay) {
            if (child in list) return Target.Child(child, day)
        }
        return null
    }

    private fun stepTab(delta: Int): Boolean {
        val byDay = childrenByDay()
        val current = currentTarget(byDay) ?: return false
        val items = orderedTargets(byDay)
        val pos = items.indexOf(current)
        if (pos < 0) return false
        items.getOrNull(pos + delta)?.let { return focusTarget(it) }
        val day = (if (current is Target.Day) current.index else (current as Target.Child).dayIndex) + delta
        if (day !in days.indices) return false
        reveal(day)
        return focusTarget(if (delta > 0) Target.Day(day) else childrenByDay()[day]?.lastOrNull()?.let { Target.Child(it, day) } ?: Target.Day(day))
    }

    /** Moves visually left (`visualDir == -1`) or right (`+1`), stepping across same-row dots before changing column. */
    private fun stepHorizontal(visualDir: Int): Boolean {
        val byDay = childrenByDay()
        val current = currentTarget(byDay) ?: return false
        val dayIndex = when (current) {
            is Target.Day -> current.index
            is Target.Child -> {
                val sameRowTolerance = (4f * dp).roundToInt()
                val siblings = byDay[current.dayIndex].orEmpty()
                    .filter { abs(it.top - current.view.top) <= sameRowTolerance }
                    .sortedBy { it.left }
                val pos = siblings.indexOf(current.view)
                val nextSibling = if (pos >= 0) siblings.getOrNull(pos + visualDir) else null
                if (nextSibling != null) return focusTarget(Target.Child(nextSibling, current.dayIndex))
                current.dayIndex
            }
        }
        val colDelta = if (pageRtl(weeks)) -visualDir else visualDir
        val row = dayIndex / cols
        val nextCol = dayIndex % cols + colDelta
        if (nextCol !in 0 until cols) return false
        val nextIdx = row * cols + nextCol
        if (visibleCellRect(nextIdx) == null) return false
        return focusTarget(Target.Day(nextIdx))
    }

    /** Moves up (`dir == -1`) or down (`+1`) through a day's vertical stack (day cell -> events -> "+N" -> next week). */
    private fun stepVertical(dir: Int): Boolean {
        val byDay = childrenByDay()
        val current = currentTarget(byDay) ?: return false
        val rowTol = (4f * dp).roundToInt()
        if (dir > 0) {
            val dayIndex = when (current) {
                is Target.Day -> {
                    val firstChild = byDay[current.index]?.firstOrNull()
                    if (firstChild != null) return focusTarget(Target.Child(firstChild, current.index))
                    current.index
                }
                is Target.Child -> {
                    val below = byDay[current.dayIndex].orEmpty().firstOrNull { it.top > current.view.top + rowTol }
                    if (below != null) return focusTarget(Target.Child(below, current.dayIndex))
                    current.dayIndex
                }
            }
            val nextIdx = dayIndex + cols
            if (nextIdx !in days.indices) return false
            reveal(nextIdx)
            if (visibleCellRect(nextIdx) == null) return false
            return focusTarget(Target.Day(nextIdx))
        }
        return when (current) {
            is Target.Child -> {
                val above = byDay[current.dayIndex].orEmpty().filter { it.top < current.view.top - rowTol }
                if (above.isNotEmpty()) {
                    val tierTop = above.maxOf { it.top }
                    val pick = above.first { it.top >= tierTop - rowTol }
                    focusTarget(Target.Child(pick, current.dayIndex))
                } else {
                    focusTarget(Target.Day(current.dayIndex))
                }
            }
            is Target.Day -> {
                val prevIdx = current.index - cols
                if (prevIdx < 0) return false
                reveal(prevIdx)
                if (visibleCellRect(prevIdx) == null) return false
                val prevChildren = childrenByDay()[prevIdx].orEmpty()
                if (prevChildren.isNotEmpty()) focusTarget(Target.Child(prevChildren.last(), prevIdx))
                else focusTarget(Target.Day(prevIdx))
            }
        }
    }

    val provider: AccessibilityNodeProvider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == HOST_VIEW_ID) {
                val info = AccessibilityNodeInfo.obtain(weeks)
                weeks.onInitializeAccessibilityNodeInfo(info)
                for (i in days.indices) if (visibleCellRect(i) != null) info.addChild(weeks, i + 1)
                // Preserve real interactive children (events, "+N" links) alongside the virtual day buttons.
                for (i in 0 until weeks.childCount) {
                    val child = weeks.getChildAt(i)
                    if (child.visibility == View.VISIBLE && child.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO) {
                        info.addChild(child)
                    }
                }
                return info
            }
            val idx = virtualViewId - 1
            val rect = visibleCellRect(idx) ?: return null
            val info = AccessibilityNodeInfo.obtain(weeks, virtualViewId)
            info.setParent(weeks)
            info.packageName = weeks.context.packageName
            info.className = A11yRole.BUTTON.className
            info.contentDescription = describeDay(days[idx])
            info.isEnabled = true
            info.isFocusable = true
            info.isClickable = true
            info.isVisibleToUser = true
            val focused = weeks.isFocused && keyboardFocused == virtualViewId
            info.isFocused = focused
            info.isAccessibilityFocused = a11yFocused == virtualViewId
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            info.addAction(
                if (focused) AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_FOCUS
                else AccessibilityNodeInfo.AccessibilityAction.ACTION_FOCUS,
            )
            info.addAction(
                if (a11yFocused == virtualViewId) AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
                else AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS,
            )
            info.setBoundsInParent(rect)
            val screen = Rect(rect)
            val loc = IntArray(2)
            weeks.getLocationOnScreen(loc)
            screen.offset(loc[0], loc[1])
            info.setBoundsInScreen(screen)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == HOST_VIEW_ID) return weeks.performAccessibilityAction(action, arguments)
            val idx = virtualViewId - 1
            if (idx !in days.indices || visibleCellRect(idx) == null) return false
            return when (action) {
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (a11yFocused == virtualViewId) return false
                    a11yFocused = virtualViewId
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                    true
                }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                    if (a11yFocused != virtualViewId) return false
                    a11yFocused = NO_NODE
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    true
                }
                AccessibilityNodeInfo.ACTION_FOCUS -> {
                    if (weeks.isFocused && keyboardFocused == virtualViewId) return false
                    focusTarget(Target.Day(idx), fromTouch = true)
                }
                AccessibilityNodeInfo.ACTION_CLEAR_FOCUS -> {
                    if (!weeks.isFocused || keyboardFocused != virtualViewId) return false
                    clearKeyboardFocus()
                    weeks.clearFocus()
                    true
                }
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    open(idx)
                    true
                }
                else -> false
            }
        }

        override fun findFocus(focus: Int): AccessibilityNodeInfo? = when (focus) {
            AccessibilityNodeInfo.FOCUS_ACCESSIBILITY ->
                if (a11yFocused != NO_NODE) createAccessibilityNodeInfo(a11yFocused) else null
            AccessibilityNodeInfo.FOCUS_INPUT ->
                if (weeks.isFocused && keyboardFocused != NO_NODE) createAccessibilityNodeInfo(keyboardFocused) else null
            else -> null
        }
    }

    fun dispatchHoverEvent(event: MotionEvent, superDispatch: (MotionEvent) -> Boolean): Boolean {
        if (superDispatch(event)) {
            if (hovered != NO_NODE) {
                sendVirtualEvent(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
                hovered = NO_NODE
            }
            return true
        }
        if (!a11yOn()) return false
        val node = when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE ->
                dayAt(event.x, event.y).let { if (it >= 0) it + 1 else NO_NODE }
            else -> NO_NODE
        }
        if (node != hovered) {
            if (hovered != NO_NODE) sendVirtualEvent(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            hovered = node
            if (node != NO_NODE) sendVirtualEvent(node, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
        }
        return node != NO_NODE
    }

    private fun a11yOn(): Boolean =
        (weeks.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)?.isEnabled == true

    private fun sendVirtualEvent(node: Int, type: Int) {
        val idx = node - 1
        if (!a11yOn() || idx !in days.indices) return
        val event = AccessibilityEvent.obtain(type)
        event.packageName = weeks.context.packageName
        event.className = A11yRole.BUTTON.className
        event.contentDescription = describeDay(days[idx])
        event.isEnabled = true
        event.setSource(weeks, node)
        weeks.parent?.requestSendAccessibilityEvent(weeks, event)
    }

    companion object {
        private const val NO_NODE = -1
    }
}
