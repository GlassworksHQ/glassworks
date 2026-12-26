/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.view.View
import java.util.WeakHashMap

/**
 * A button-card's blinks, and the opacity its styles ask for meanwhile (#4563). In a browser an animation lies over the styles: as it goes, by
 * itself or taken away, what they say now shows. Here both set the view's own opacity. Main thread.
 */
internal class ButtonCardBlinks {
    private class Blink(val animator: ObjectAnimator, var rest: Float)

    private val on = WeakHashMap<View, Blink>()

    /** [animator] is a blink on [v] from now on. However it ends, [v] has the opacity its styles asked for last. */
    fun add(v: View, animator: ObjectAnimator) {
        val blink = Blink(animator, v.alpha)
        on[v] = blink
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { v.alpha = blink.rest }
        })
    }

    /** Runs [style], which may set [v]'s opacity, as if nothing blinked there. A blink goes on from where it was. */
    inline fun beside(v: View, style: () -> Unit) {
        val at = lift(v)
        style()
        settle(v, at)
    }

    /** Takes a running blink off [v], and returns how faint it had it, or null. */
    fun lift(v: View): Float? {
        val blink = on[v]?.takeIf { it.animator.isStarted } ?: return null
        return v.alpha.also { v.alpha = blink.rest }
    }

    fun settle(v: View, at: Float?) {
        on[v]?.rest = v.alpha
        if (at != null) v.alpha = at
    }
}
