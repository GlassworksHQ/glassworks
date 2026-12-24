/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.ActionGestures
import kotlin.math.hypot

/**
 * Which picture element a touch belongs to: HA's `picture-elements/nearest-hit.ts` (frontend 20261125.6, the same since
 * 2026.10). Icons are a point in the middle of their [box]; labels a line across the middle of their text's [box].
 */
internal class HitTarget<T>(val element: T, val isIcon: Boolean, val box: RectF) {
    /** Squared distance to the point or the line. */
    fun distanceSquared(x: Float, y: Float): Float {
        val x1 = if (isIcon) box.centerX() else box.left
        val x2 = if (isIcon) box.centerX() else box.right
        val dx = maxOf(x1 - x, x - x2, 0f)
        val dy = y - box.centerY()
        return dx * dx + dy * dy
    }

    fun contains(x: Float, y: Float): Boolean = x >= box.left && x <= box.right && y >= box.top && y <= box.bottom
}

/**
 * `pickNearestTarget`: a label whose own text is touched, else an icon whose box is, else the nearest icon within
 * [reach], else the nearest label within it, else none (the picture).
 */
internal fun <T> pickNearestTarget(targets: List<HitTarget<T>>, x: Float, y: Float, reach: Float): HitTarget<T>? {
    fun nearest(icons: Boolean, limit: Float, test: (HitTarget<T>) -> Boolean): HitTarget<T>? {
        var best: HitTarget<T>? = null
        var bestDistance = limit
        for (t in targets) {
            if (t.isIcon != icons || !test(t)) continue
            val d = t.distanceSquared(x, y)
            if (d < bestDistance) {
                bestDistance = d
                best = t
            }
        }
        return best
    }
    val inside = { t: HitTarget<T> -> t.contains(x, y) }
    return nearest(false, Float.POSITIVE_INFINITY, inside)
        ?: nearest(true, Float.POSITIVE_INFINITY, inside)
        ?: nearest(true, reach * reach) { true }
        ?: nearest(false, reach * reach) { true }
}

/**
 * An element whose touches the card routes (`delegatedActions`: state-icon, state-badge, icon, state-label): [target]
 * has its tap, hold and double tap. [text] is the label's view, whose text alone counts, or null for an icon, which
 * counts whole. [acts] is false while nothing would run (every action `none`, or HA's warning in its place).
 */
internal class RoutedElement(val target: View, val text: android.widget.TextView?, val acts: () -> Boolean)

/**
 * hui-picture-elements-card's `_resolveGesture` over [floor]'s children: the press goes to the nearest routed element
 * ([pickNearestTarget]), whose own handler times it, and counts only when the finger lifts over the same one. A press
 * on another element (a service button, an image with an action) is that element's own; one that belongs to none is
 * left to the page, which scrolls.
 */
internal class PictureElementsTouch(private val floor: ViewGroup, private val density: Float) {
    /** In the config's order, which HA's `querySelectorAll` has: of two as near, the first. A `z-index` doesn't change it. */
    private val routed = LinkedHashMap<View, RoutedElement>()
    private var active: RoutedElement? = null
    private var downX = 0f
    private var downY = 0f

    /** Routes the touches of [child], one of [floor]'s children, to [element]. */
    fun route(child: View, element: RoutedElement) {
        routed[child] = element
    }

    fun isRouted(child: View): Boolean = child in routed

    /** A press at [ev]: true when it's an element's now, and the rest of the touch comes to [follow]. */
    fun press(ev: MotionEvent): Boolean {
        val hit = pick(ev.x, ev.y) ?: return false
        active = hit
        downX = ev.x
        downY = ev.y
        send(hit, ev)
        return true
    }

    /** The rest of a touch [press] took: false when it took none. */
    fun follow(ev: MotionEvent): Boolean {
        val element = active ?: return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_UP -> {
                active = null
                send(element, ev, cancel = pick(ev.x, ev.y) !== element)
            }
            // More than one finger is a pinch or a scroll.
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                active = null
                send(element, ev, cancel = true)
            }
            // Past HA's touch slop a press is a drag, wherever it ends: [send] hides the move from the element itself.
            MotionEvent.ACTION_MOVE -> {
                val dragged = hypot(ev.x - downX, ev.y - downY) > ActionGestures.TOUCH_SLOP_PX * density
                if (dragged) active = null
                send(element, ev, cancel = dragged)
            }
            else -> send(element, ev)
        }
        return true
    }

    private fun pick(x: Float, y: Float): RoutedElement? {
        val targets = ArrayList<HitTarget<RoutedElement>>(routed.size)
        for ((child, element) in routed) {
            if (child.visibility != View.VISIBLE || !element.acts()) continue
            val box = boxOf(child, element) ?: continue
            targets += HitTarget(element, element.text == null, box)
        }
        return pickNearestTarget(targets, x, y, REACH_CSS * density)?.element
    }

    /** `getHitInfo().rect` in [floor]'s px: the element's box, or its text's; null for one with no size. */
    private fun boxOf(child: View, element: RoutedElement): RectF? {
        val text = element.text
        val box = if (text == null) RectF(0f, 0f, child.width.toFloat(), child.height.toFloat()) else textBox(text) ?: return null
        var v: View = text ?: child
        while (v !== child) {
            box.offset(v.left.toFloat(), v.top.toFloat())
            v = v.parent as? View ?: return null
        }
        if (!child.matrix.isIdentity) child.matrix.mapRect(box)
        box.offset(child.left.toFloat(), child.top.toFloat())
        return box.takeIf { it.width() > 0f && it.height() > 0f }
    }

    private fun textBox(v: android.widget.TextView): RectF? {
        val layout = v.layout ?: return null
        if (v.visibility != View.VISIBLE || layout.lineCount == 0) return null
        val left = v.totalPaddingLeft + layout.getLineLeft(0)
        val baseline = v.baseline.toFloat()
        val fm = v.paint.fontMetrics
        return RectF(left, baseline + fm.ascent, left + layout.getLineWidth(0), baseline + fm.descent)
    }

    /** [ev] for [element]'s target, held inside it: a press may land beside it. Its handler measures moves on the screen. */
    private fun send(element: RoutedElement, ev: MotionEvent, cancel: Boolean = false) {
        val v = element.target
        val copy = MotionEvent.obtain(ev)
        if (cancel) copy.action = MotionEvent.ACTION_CANCEL
        copy.setLocation(v.width / 2f, v.height / 2f)
        try {
            v.dispatchTouchEvent(copy)
        } finally {
            copy.recycle()
        }
    }

    private companion object {
        /** `NEAREST_HIT_REACH`. */
        const val REACH_CSS = 24f
    }
}
