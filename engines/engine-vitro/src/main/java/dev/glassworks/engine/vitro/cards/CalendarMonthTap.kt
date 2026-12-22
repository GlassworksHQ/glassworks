/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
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
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The calendar grid's week container (`weeks` in [CalendarCardView]): hosts the day numbers, events and "+N" links,
 * and in month view delegates empty-cell taps and TalkBack virtual day buttons to [monthTap] without adding a view per
 * day (`HeavyViewGuardrailsTest`).
 */
internal class CalendarWeeksView(context: Context) : ViewGroup(context) {
    var monthTap: CalendarMonthTap? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit

    override fun onTouchEvent(event: MotionEvent): Boolean =
        monthTap?.onTouchEvent(event) ?: super.onTouchEvent(event)

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? = monthTap?.provider

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        monthTap?.dispatchHoverEvent(event) { super.dispatchHoverEvent(it) } ?: super.dispatchHoverEvent(event)
}

/**
 * Month-view day taps and TalkBack virtual day buttons (`ha-full-calendar.ts` `_handleDateClick`, #3485).
 *
 * Interactive children (bars, dots, timed events, "+N" links) sit on top inside [weeks] and consume their own touches
 * and hover events first; anything else in a cell falls through here and opens that day in day view. Drags past touch
 * slop, long presses, multi-touch and cancellations are ignored.
 */
internal class CalendarMonthTap(
    private val weeks: ViewGroup,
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
    private val touchSlop = ViewConfiguration.get(weeks.context).scaledTouchSlop.toFloat()
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()

    private var downIndex = -1
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var moved = false

    private var a11yFocused = NO_NODE
    private var hovered = NO_NODE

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
            info.isAccessibilityFocused = a11yFocused == virtualViewId
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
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
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    open(idx)
                    true
                }
                else -> false
            }
        }

        override fun findFocus(focus: Int): AccessibilityNodeInfo? =
            if (focus == AccessibilityNodeInfo.FOCUS_ACCESSIBILITY && a11yFocused != NO_NODE) {
                createAccessibilityNodeInfo(a11yFocused)
            } else {
                null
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
