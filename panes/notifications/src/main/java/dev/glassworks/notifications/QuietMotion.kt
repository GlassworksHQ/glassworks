/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import dev.glassworks.ui.Motion
import kotlin.math.abs

/** Only the small surface moves. A departing view leaves the touch and accessibility trees immediately. */
internal class QuietMotion(private val host: NotificationOverlay, private val changed: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val leaving = mutableSetOf<View>()
    private val guards = mutableSetOf<Rect>()
    val active get() = guards.isNotEmpty() || leaving.isNotEmpty()

    fun catches(x: Float, y: Float) = guards.any { it.contains(x.toInt(), y.toInt()) }

    fun enter(view: View) {
        if (!host.canTick() || !Motion.animatorsOn(host.context)) return
        view.alpha = 0f
        view.translationY = -host.px(6f).toFloat()
        view.animate().translationY(0f).alpha(1f).setDuration(260).start()
    }

    fun beginDrag(view: View): Boolean {
        view.animate().cancel()
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
        return Motion.animatorsOn(view.context)
    }

    fun settle(view: View) {
        if (view.translationX == 0f && view.translationY == 0f) return
        if (Motion.animatorsOn(view.context)) {
            view.animate().translationX(0f).translationY(0f).setDuration(160).start()
        } else {
            view.translationX = 0f
            view.translationY = 0f
        }
    }

    fun leave(view: View, animate: Boolean = true, swipeX: Float = 0f, swipeY: Float = 0f) {
        if (!view.isShown || view.width == 0 || !host.canTick()) return
        val area = Rect(0, 0, view.width, view.height)
        host.offsetDescendantRectToMyCoords(view, area)
        // Even on timeout, replacement or with animations off, a tap aimed at the departing
        // card must not toggle a dashboard control underneath it. Guard the original bounds.
        if (host.touch) {
            guards.add(area)
            main.postDelayed({ guards.remove(area); changed() }, 200)
        }
        val right = view is NotificationCard && view.swiped
        if ((!animate && !right) || !Motion.animatorsOn(host.context)) return
        view.animate().cancel()
        leaving.add(view)
        // Overlay.add offsets the child into the host's coordinates. Restore the drag on top.
        val dx = view.translationX
        val dy = view.translationY
        view.translationX = 0f
        view.translationY = 0f
        host.overlay.add(view)
        view.translationX = dx
        view.translationY = dy
        val exit = view.animate().alpha(0f).setDuration(180)
        when {
            right -> exit.translationX(maxOf(dx, (host.width - area.left).toFloat()))
            // A pill can be in the middle of the panel. Fade over one more pill, along the swipe.
            -swipeY > abs(swipeX) -> exit.translationY(dy - view.height)
            swipeX > 0 -> exit.translationX(dx + view.width)
            swipeX < 0 -> exit.translationX(dx - view.width)
            else -> exit.translationY(-host.px(6f).toFloat())
        }
        exit.withEndAction {
            host.overlay.remove(view)
            leaving.remove(view)
            changed()
        }.start()
    }

    fun clear() {
        main.removeCallbacksAndMessages(null)
        guards.clear()
        for (v in leaving) {
            v.animate().cancel()
            host.overlay.remove(v)
        }
        leaving.clear()
    }
}

internal fun View.dismissAction(dismiss: () -> Unit) {
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.isDismissable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)
        }

        override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
            if (action != AccessibilityNodeInfo.ACTION_DISMISS) return super.performAccessibilityAction(host, action, args)
            dismiss()
            return true
        }
    }
}

/** Let the body scroll and dashboard controls inside a view keep their own horizontal gestures. */
internal class NotificationCard(private val owner: NotificationOverlay) : LinearLayout(owner.context) {
    var dismiss: (() -> Unit)? = null
    var block: ViewInCard? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var dragging = false
    private var followsFinger = false
    var swiped = false
        private set

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = e.rawX
            downY = e.rawY
            dragging = false
            tracking = dismiss != null && block?.let {
                // The scroller clips the dashboard block. Its offscreen part can extend behind the header.
                val bounds = Rect()
                it.getLocalVisibleRect(bounds) && run {
                    offsetDescendantRectToMyCoords(it, bounds)
                    bounds.contains(e.x.toInt(), e.y.toInt())
                }
            } != true
        }
        return drag(e)
    }

    private fun drag(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            tracking = false
            if (dragging) owner.motion.settle(this)
            dragging = false
        }
        if (tracking && e.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = e.rawX - downX
            val dy = abs(e.rawY - downY)
            if (!dragging && dy > slop && dy > dx) tracking = false
            if (!dragging && tracking && dx > slop && dx > dy) {
                followsFinger = owner.motion.beginDrag(this)
                dragging = true
            }
            if (dragging && followsFinger) translationX = dx.coerceAtLeast(0f)
        }
        return dragging
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!drag(e)) return super.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            dragging = false
            isPressed = false
            swiped = e.actionMasked == MotionEvent.ACTION_UP && e.rawX - downX >= owner.px(72f)
            if (swiped) dismiss?.invoke() else owner.motion.settle(this)
        }
        return true
    }
}

internal class House(context: Context, ink: Int) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.STROKE
        strokeWidth = 1.3f
        strokeJoin = Paint.Join.ROUND
    }
    private val roof = Path().apply {
        moveTo(2f, 7f); lineTo(8f, 2f); lineTo(14f, 7f); lineTo(14f, 14f)
        lineTo(10f, 14f); lineTo(10f, 10f); lineTo(6f, 10f); lineTo(6f, 14f); lineTo(2f, 14f); close()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.scale(width / 16f, height / 16f)
        canvas.drawPath(roof, pen)
    }
}
