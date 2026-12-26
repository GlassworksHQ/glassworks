/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import dev.glassworks.ui.SetupLight

/**
 * The one light behind setup's glass: where it stands, how far it reaches and whose colors it has. [SetupStage] moves it with
 * its scenes, the screen turns its colors to a home's.
 *
 * For now that's today's glow ([SetupSky]), which only knows colors. The calls are the shared light's own, so that one takes
 * its place here: `Uplight.lamp`, `place`, `level` and `colorNow` (#4471). Main thread.
 */
class SetupLamp(private val sky: SetupSky) {
    /** Where it stands on the glass, in pixels. */
    var x = 0f
        private set
    var y = 0f
        private set

    /** How far it reaches, 0 to 1: where [level] is taking it. */
    var level = SetupStage.LEVELS[0]
        private set

    private var turning: ValueAnimator? = null
    private var from = sky.light

    /** The colors to match with now, also while a home's come in over the last ones. */
    val colorNow: SetupLight get() = if (turning == null) sky.light else SetupLight.between(from, sky.light, sky.mix)

    /** It has [light]'s colors now; [revealMs] above 0: they come in over that long, [after] a moment. */
    fun lamp(light: SetupLight, revealMs: Long = 0, after: Long = 0) {
        from = colorNow
        turning?.cancel()
        turning = null
        sky.turnTo(light)
        if (revealMs <= 0) { sky.mix = 1f; return }
        turning = ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = after
            duration = revealMs
            addUpdateListener { sky.mix = it.animatedFraction }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { if (turning === animation) { turning = null; sky.mix = 1f } }
            })
            start()
        }
    }

    fun place(x: Float, y: Float) { this.x = x; this.y = y }

    /** It reaches as far as [value] in [durationMs]. */
    @Suppress("UNUSED_PARAMETER") // today's glow is always as large
    fun level(value: Float, durationMs: Long = 0) { level = value }

    /** Nothing of it is needed any more: the next setup starts in the brand's colors. */
    fun rest() { turning?.cancel(); turning = null; sky.rest() }
}
