/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.cards.AnimatorScale

/**
 * HA's `highlightElement` (common/dom/highlight-element.ts, frontend 20261125.5): a [width] px outline in [color] around
 * a child of [parent], which fades over 1.5 s. Where animations are off it stands for as long, then goes.
 */
internal class PaneHighlight(private val parent: ViewGroup, private val color: Int, private val width: Float) {
    private val outline = GradientDrawable().apply { setStroke(Math.round(width).coerceAtLeast(1), color) }
    private var fade: ValueAnimator? = null

    /** Whether it's around something now (tests). */
    internal var shown = false
        private set

    fun over(child: View) {
        clear()
        val w = Math.round(width).coerceAtLeast(1)
        // An outline lies around its element's box, not in it.
        outline.setBounds(child.left - w, child.top - w, child.right + w, child.bottom + w)
        outline.alpha = 255
        parent.overlay.add(outline)
        shown = true
        if (!AnimatorScale.animating(parent.context)) {
            parent.postDelayed(end, DURATION_MS)
            return
        }
        fade = ValueAnimator.ofInt(255, 0).apply {
            duration = DURATION_MS
            interpolator = PathInterpolator(0f, 0f, 0.58f, 1f)
            addUpdateListener { outline.alpha = it.animatedValue as Int }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = clear()
            })
            start()
        }
    }

    private val end = Runnable { clear() }

    private fun clear() {
        parent.removeCallbacks(end)
        val running = fade
        fade = null
        running?.cancel()
        parent.overlay.remove(outline)
        shown = false
    }

    private companion object {
        const val DURATION_MS = 1_500L
    }
}
