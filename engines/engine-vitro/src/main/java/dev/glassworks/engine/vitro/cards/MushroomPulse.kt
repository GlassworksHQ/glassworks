/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.ui.OnScreenWatch

/**
 * Mushroom's `pulse` on [view] (`utils/entity-styles.ts`, `animation: 1s ease 0s infinite normal none running pulse`):
 * from full opacity to none and back each second, CSS's `ease` on each half. It runs only while [on] and while someone
 * can see it: attached, shown, inside its window, the screen on and Android's animations not turned off. Otherwise the
 * view stands at full opacity. Its owner calls [sync] when it is shown or hidden; the rest it follows itself. Main thread.
 */
internal class MushroomPulse(private val view: View) {
    var on = false
        set(value) {
            if (field == value) return
            field = value
            sync()
        }

    /** The card waits (`CardSurface.paused`). */
    var paused = false
        set(value) {
            if (field == value) return
            field = value
            sync()
        }

    /** The pulse under way; null while the view stands still. */
    internal var animator: ObjectAnimator? = null
        private set
    private var watching = false
    private val watch = OnScreenWatch(view) { sync() }

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = sync()
            override fun onViewDetachedFromWindow(v: View) {
                stop()
                watch(false)
            }
        })
    }

    fun sync() {
        watch(on && view.isAttachedToWindow)
        if (watching) watch.follow()
        if (watching && !paused && watch.onScreen && view.windowVisibility == View.VISIBLE && AnimatorScale.animating(view.context)) start() else stop()
    }

    private fun watch(want: Boolean) {
        if (watching == want) return
        watching = want
        if (want) watch.attach() else watch.detach()
    }

    private fun start() {
        if (animator != null) return
        val alpha = PropertyValuesHolder.ofKeyframe(
            View.ALPHA,
            Keyframe.ofFloat(0f, 1f),
            Keyframe.ofFloat(0.5f, 0f).apply { interpolator = EASE },
            Keyframe.ofFloat(1f, 1f).apply { interpolator = EASE },
        )
        animator = ObjectAnimator.ofPropertyValuesHolder(view, alpha).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            // Scrolled away: no more frames until it's back ([watch]). After this one, whose value is set once the
            // listeners have run and would undo [stop]'s full opacity.
            addUpdateListener { if (!watch.onScreen) view.post(::sync) }
            start()
        }
    }

    private fun stop() {
        val running = animator ?: return
        animator = null
        running.cancel()
        view.alpha = 1f
    }

    private companion object {
        /** CSS's `ease`. */
        val EASE = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
    }
}
