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
 * HA's `highlightElement` (common/dom/highlight-element.ts, frontend 20261125.5) on its sources pane: a [widthPx] outline
 * in [outlineColor] just inside the pane's edges (`ha-filter-pane`'s `outline-offset`), which fades over 1.5 s. Where
 * animations are off it stands for as long, then goes.
 */
internal class PaneHighlight(private val parent: ViewGroup, outlineColor: Int, widthPx: Int) {
    private val outline = GradientDrawable().apply { setStroke(widthPx, outlineColor) }
    private var fade: ValueAnimator? = null

    /** Whether it's around something now (tests). */
    internal var shown = false
        private set

    /** [pane] and its end [border], which is part of HA's pane. */
    fun over(pane: View, border: View) {
        clear()
        outline.setBounds(minOf(pane.left, border.left), pane.top, maxOf(pane.right, border.right), pane.bottom)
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

    /** It goes: its time is up, or the pane does. */
    fun clear() {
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
