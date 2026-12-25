/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import kotlin.math.abs

/** Someone explores the screen by touch: three fingers are TalkBack's then. */
internal object TalkBack {
    fun explores(context: Context): Boolean = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
}

/**
 * From home to home with three fingers, the ways the Home Assistant app goes: to the right the next one, to the left the one
 * before, round and round, and up to all of them. The page goes with the fingers, and the other home comes in beside it by its
 * name. Let go early, and nothing has happened. With one home it does nothing.
 *
 * TalkBack has gestures of its own with three fingers: while someone explores by touch, all of this is off.
 *
 * @param over what [moved] are in: the other home comes over them there.
 * @param moved the page and whatever lies on it.
 * @param beside the home that's one further (1) or one back (-1), and what it's called; null with no other one, or when
 *   something is open that these fingers aren't meant for.
 */
internal class HomeSwipe(
    private val over: ViewGroup, private val moved: List<View>, private val beside: (Int) -> Pair<Home, String>?,
    private val open: (Home) -> Unit, private val all: () -> Unit,
) : ThreeFingers.Said {
    private val context = over.context
    private val dp = context.resources.displayMetrics.density
    private val fingers = ThreeFingers(SURE_DP * dp, this)

    private var next: Next? = null
    private var animator: ValueAnimator? = null

    /** This touch began while it could mean something. */
    private var on = false

    /** The window's touches go by here first. True: this one is no longer the page's, [first] with the event that made it so. */
    fun onTouch(e: MotionEvent, first: () -> Unit): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            own = false
            arriveNow()
            on = !TalkBack.explores(context) && beside(1) != null
        }
        if (!on) return false
        val now = fingers.onTouch(e)
        if (now && !own) first()
        own = now
        return now
    }

    private var own = false

    override fun sideways(by: Float) = show(by.coerceIn(-width, width))

    override fun released(by: Float, speed: Float) {
        val far = abs(by) > width * FAR
        val fast = abs(speed) > FAST_DP * dp
        val on = if (fast) speed * by > 0 else far
        settle(if (on && next != null) Math.copySign(width, by) else 0f)
    }

    override fun lost() = settle(0f)

    override fun up() = all()

    /** The window goes, or another page comes: everything back where it was, at once, and the rest of the touch is for nothing. */
    fun stop() {
        fingers.drop()
        back()
    }

    private fun back() {
        val a = animator
        animator = null
        a?.cancel()
        at = 0f
        moved.forEach { it.translationX = 0f }
        next?.let(over::removeView)
        next = null
    }

    /** Someone touches the page while it's still on its way: it's there now, so the touch isn't lost on it. */
    private fun arriveNow() {
        val a = animator ?: return
        animator = null
        a.cancel()
        arrived(to)
    }

    private val width get() = over.width.toFloat()
    private var at = 0f

    /** Where [animator] takes the page. */
    private var to = 0f

    private fun show(by: Float) {
        at = by
        val step = if (by > 0) 1 else -1
        if (by != 0f && next?.step != step) {
            next?.let(over::removeView)
            next = beside(step)?.let { (home, name) -> Next(context, step, home, name) }?.also { over.addView(it, ViewGroup.LayoutParams(-1, -1)) }
        }
        moved.forEach { it.translationX = by }
        next?.let { it.translationX = by - it.step * width }
    }

    private fun settle(to: Float) {
        this.to = to
        if (!Motion.animatorsOn(context) || at == to) return arrived(to)
        animator = ValueAnimator.ofFloat(at, to).apply {
            duration = (SETTLE_MS * abs(to - at) / width).toLong().coerceAtLeast(SHORTEST_MS)
            interpolator = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
            addUpdateListener { if (animator === it) show(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { if (animator === animation) { animator = null; arrived(to) } }
            })
            start()
        }
    }

    private fun arrived(to: Float) {
        val come = next
        if (to == 0f || come == null) return back()
        // The page is the other home's from here on, behind its name, which gives way to it.
        next = null
        back()
        come.translationX = 0f
        open(come.home)
        if (!Motion.animatorsOn(context)) return over.removeView(come)
        come.animate().alpha(0f).setDuration(LEAVE_MS).withEndAction { over.removeView(come) }
    }

    /** The other home as it comes in: its name, and where it is, as on the loading screen that follows. */
    @SuppressLint("ViewConstructor")
    private class Next(context: Context, val step: Int, val home: Home, name: String) : LinearLayout(context) {
        init {
            val ui = Glass(context)
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(PocketActivity.BACKGROUND)
            val side = ui.px(32f)
            setPadding(side, 0, side, 0)
            addView(ui.text(25f, weight = Inter.MEDIUM).apply { text = name; gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            if (home.host != name) addView(ui.text(15f, ui.colors.mu).apply { text = home.host; gravity = Gravity.CENTER; setSingleLine(); ellipsize = TextUtils.TruncateAt.END; setPadding(0, ui.px(8f), 0, 0) })
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        /** Nothing under it gets a touch. */
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent) = true
    }

    private companion object {
        const val SURE_DP = 24f

        /** Let go after this much of the width, the other home comes; or before it, when they're [FAST_DP] a second. */
        const val FAR = 0.35f
        const val FAST_DP = 400f
        const val SETTLE_MS = 320f
        const val SHORTEST_MS = 90L
        const val LEAVE_MS = 200L
    }
}
