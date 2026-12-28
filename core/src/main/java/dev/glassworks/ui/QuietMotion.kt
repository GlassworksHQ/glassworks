/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.abs

/** Only the small surface moves. A departing view leaves the touch and accessibility trees immediately. */
class QuietMotion(
    private val host: ViewGroup,
    private val canTick: () -> Boolean,
    private val touch: () -> Boolean,
    private val changed: () -> Unit = {},
) {
    private fun px(dp: Float) = (dp * host.resources.displayMetrics.density).toInt()
    private val main = Handler(Looper.getMainLooper())
    private val leaving = mutableSetOf<View>()
    private val guards = mutableListOf<Rect>()
    val active get() = guards.isNotEmpty() || leaving.isNotEmpty()

    fun catches(x: Float, y: Float) = guards.any { it.contains(x.toInt(), y.toInt()) }

    fun glide(view: View, x: Float, y: Float) {
        if (!canTick() || !Motion.animatorsOn(host.context)) return
        view.translationX = x - view.left
        view.translationY = y - view.top
        view.animate().translationX(0f).translationY(0f).setDuration(240).start()
    }

    fun enter(view: View) {
        if (!canTick() || !Motion.animatorsOn(host.context)) return
        view.alpha = 0f
        view.translationY = -px(6f).toFloat()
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

    fun leave(view: View, animate: Boolean = true, swipeX: Float = 0f, swipeY: Float = 0f, snapshot: Boolean = false) {
        view.animate().cancel()
        if (!view.isShown || view.width == 0 || view.height == 0 || !canTick()) return
        val area = Rect(0, 0, view.width, view.height)
        host.offsetDescendantRectToMyCoords(view, area)
        // Even on timeout, replacement or with animations off, a tap aimed at the departing
        // card must not toggle a dashboard control underneath it. Guard the original bounds.
        if (touch()) {
            guards.add(area)
            main.postDelayed({ guards.remove(area); changed() }, 200)
        }
        val right = view is QuietCard && view.swiped
        if ((!animate && !right) || !Motion.animatorsOn(host.context)) return
        // A shard must be able to reuse its view as soon as dismiss returns. Keep only the visible
        // card pixels during its exit. Notification views can move straight to the overlay.
        val dx = view.translationX
        val dy = view.translationY
        val outgoing = if (snapshot) {
            // A hardware-only bitmap in a custom shard cannot be drawn to a software canvas.
            // The guard and dismissal still stand if a snapshot isn't possible.
            val image = try {
                Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            } catch (_: RuntimeException) {
                return
            } catch (_: OutOfMemoryError) {
                return
            }
            ImageView(host.context).apply {
                setImageBitmap(image)
                measure(View.MeasureSpec.makeMeasureSpec(area.width(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(area.height(), View.MeasureSpec.EXACTLY))
                layout(area.left, area.top, area.right, area.bottom)
                alpha = view.alpha
            }
        } else view
        leaving.add(outgoing)
        outgoing.translationX = 0f
        outgoing.translationY = 0f
        host.overlay.add(outgoing)
        outgoing.translationX = dx
        outgoing.translationY = dy
        val exit = outgoing.animate().alpha(0f).setDuration(180)
        when {
            right -> exit.translationX(maxOf(dx, (host.width - area.left).toFloat()))
            // A pill can be in the middle of the panel. Fade over one more pill, along the swipe.
            -swipeY > abs(swipeX) -> exit.translationY(dy - view.height)
            swipeX > 0 -> exit.translationX(dx + view.width)
            swipeX < 0 -> exit.translationX(dx - view.width)
            else -> exit.translationY(-px(6f).toFloat())
        }
        exit.withEndAction {
            host.overlay.remove(outgoing)
            if (snapshot) (outgoing as ImageView).setImageDrawable(null)
            leaving.remove(outgoing)
            changed()
        }.start()
    }

    fun clear() {
        main.removeCallbacksAndMessages(null)
        guards.clear()
        for (v in leaving) {
            v.animate().cancel()
            host.overlay.remove(v)
            if (v is ImageView) v.setImageDrawable(null)
        }
        leaving.clear()
    }
}

fun View.dismissAction(dismiss: () -> Unit) {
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
abstract class QuietCard(context: Context, protected val motion: QuietMotion) : LinearLayout(context) {
    var dismiss: (() -> Unit)? = null
    protected abstract fun keepsGesture(e: MotionEvent): Boolean
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    protected var dragging = false
        private set
    /** A custom child accepted DOWN and owns the rest of this gesture. */
    internal fun childClaimedTouch() { tracking = false }

    private var followsFinger = false
    var swiped = false
        private set

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = e.rawX
            downY = e.rawY
            dragging = false
            tracking = dismiss != null && !keepsGesture(e)
        }
        return drag(e)
    }

    private fun drag(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            tracking = false
            if (dragging) motion.settle(this)
            dragging = false
        }
        if (tracking && e.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = e.rawX - downX
            val dy = abs(e.rawY - downY)
            if (!dragging && dy > slop && dy > dx) tracking = false
            if (!dragging && tracking && dx > slop && dx > dy) {
                followsFinger = motion.beginDrag(this)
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
            swiped = e.actionMasked == MotionEvent.ACTION_UP && e.rawX - downX >= 72f * resources.displayMetrics.density
            if (swiped) dismiss?.invoke() else motion.settle(this)
        }
        return true
    }
}
