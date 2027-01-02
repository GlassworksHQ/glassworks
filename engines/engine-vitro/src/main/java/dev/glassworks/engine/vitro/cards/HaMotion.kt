/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.runGuarded

/**
 * HA 2026's motion tokens (Material Web): the standard ease for state changes, the decelerate ease for things
 * entering and the accelerate ease for things leaving.
 */
internal object HaMotion {
    fun standard() = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    fun decelerate() = PathInterpolator(0f, 0f, 0.2f, 1f)
    fun accelerate() = PathInterpolator(0.4f, 0f, 1f, 1f)
    /** CSS `ease-out` (`cubic-bezier(0, 0, 0.58, 1)`). */
    fun easeOut() = PathInterpolator(0f, 0f, 0.58f, 1f)

    /** Straight per-channel ARGB blend from [from] (t = 0) to [to] (t = 1). */
    fun lerpColor(from: Int, to: Int, t: Float): Int {
        if (t <= 0f) return from
        if (t >= 1f) return to
        fun ch(shift: Int): Int {
            val a = (from ushr shift) and 0xFF
            val b = (to ushr shift) and 0xFF
            return ((a + (b - a) * t).roundToInt() and 0xFF) shl shift
        }
        return ch(24) or ch(16) or ch(8) or ch(0)
    }

    fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t

    /** Cards are catching up with what changed while they were hidden ([settled]). Main thread. */
    var settling = false
        private set

    /**
     * Runs [catchUp], in which nothing moves: a state that changed while nobody saw the card shows as it is now. It's no
     * change someone could have watched, and on the S1 the frames of a fade as the screen comes on use up the window's
     * buffers while the display still powers on, which can cost the window its surface (#3917).
     */
    fun settled(catchUp: () -> Unit) {
        val outer = settling
        settling = true
        try { catchUp() } finally { settling = outer }
    }

    /**
     * Runs [onFrame] with 0 → 1 over [durationMs] and returns the animator, or calls `onFrame(1f)` straight away
     * (and returns null) when [view] isn't on screen, its card catches up ([settled]), or it sits inside a covered
     * hardware-layered [VitroView.shell] behind an open modal overlay (where a 60 fps animator would re-rasterize
     * the full-screen shell FBO on every frame).
     */
    fun run(view: View, durationMs: Long, onFrame: (Float) -> Unit): ValueAnimator? =
        run(view, durationMs, standard(), onFrame)

    private val active = WeakHashMap<ValueAnimator, Pair<WeakReference<View>, () -> Unit>>()

    /** Whether something on [page] moves where it's seen. What moves in another window, or on a page that isn't shown, doesn't count. */
    internal fun movesOn(page: View): Boolean = active.values.any { (moving, _) ->
        val view = moving.get()
        view != null && view.isShown && generateSequence(view) { it.parent as? View }.any { it === page }
    }

    fun run(
        view: View,
        durationMs: Long,
        easing: android.animation.TimeInterpolator,
        onFrame: (Float) -> Unit,
    ): ValueAnimator? {
        if (!view.isAttachedToWindow || settling || isUnderLayeredShell(view)) {
            onFrame(1f)
            return null
        }
        var snapped = false
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = easing
            val snap = {
                if (!snapped) {
                    snapped = true
                    view.runGuarded("frame") { onFrame(1f) }
                    cancel()
                }
            }
            active[this] = WeakReference(view) to snap
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { active.remove(animation) }
                override fun onAnimationCancel(animation: Animator) { active.remove(animation) }
            })
            // An animator's frame runs outside every card guard: a throw in [onFrame] goes to the card's ([runGuarded]).
            addUpdateListener { a ->
                if (!snapped && isUnderLayeredShell(view)) {
                    snap()
                    return@addUpdateListener
                }
                if (!snapped) view.runGuarded("frame") { onFrame(a.animatedValue as Float) }
            }
            start()
        }
    }

    /** Snaps any in-flight card transitions under [root] to their end value so a newly layered shell doesn't re-rasterize. */
    internal fun settleUnder(root: View) {
        for ((_, entry) in active.entries.toList()) {
            var v: View? = entry.first.get()
            while (v != null) {
                if (v === root) {
                    entry.second()
                    break
                }
                v = v.parent as? View
            }
        }
    }

    internal fun isUnderLayeredShell(view: View): Boolean {
        var p = view.parent
        while (p is View) {
            val grand = p.parent
            if (grand is VitroView) return grand.shell === p && p.layerType == View.LAYER_TYPE_HARDWARE
            p = grand
        }
        return false
    }
}
