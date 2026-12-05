/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator
import java.util.Locale

/**
 * custom:button-card's own keyframes ([CustomButtonCardView]): `blink` (opacity 1, 0, 1) and `rotating` (a full turn),
 * repeated. They run only while the card doesn't wait ([paused]: culled, its view hidden, HA's frontend in front or the
 * screen off), and a resumed one picks up in phase, where it would be had it never stopped. Main thread.
 */
internal class ButtonCardAnimations(private val paused: () -> Boolean) {
    private val keys = HashMap<ValueAnimator, String?>()

    /**
     * When each animation first ran ([SystemClock.uptimeMillis], the animators' clock): one that stopped while the card
     * waited picks up where it would be had it kept running, as a CSS animation follows its document's timeline.
     */
    private val origin = HashMap<ValueAnimator, Long>()

    /**
     * Each blink's view at rest, its alpha before the blink: a blink stopped part way (the card waiting, culled) leaves
     * its view dimmed, so one replaced or removed puts it back, and the next blink starts from it.
     */
    private val rest = HashMap<ValueAnimator, Pair<View, Float>>()

    /** How many times an animation was started (tests: Robolectric's idle plays one to its end, so `isStarted` can't tell). */
    var starts = 0
        private set

    /**
     * The animation [value] (`blink 2s infinite`) asks for on [v]: [running] when it's the same one, else a new one
     * (not started: [run] starts it), or null for none. A replaced or removed one stops, its view back at rest.
     */
    fun animate(v: View, value: String?, running: ValueAnimator?): ValueAnimator? {
        val spec = value?.let { ButtonCardCss.animation(it.trim().lowercase(Locale.ROOT)) }
        val key = spec?.let { "${it.first}/${it.second}" }
        if (running != null && keys[running] == key) return running
        running?.cancel()
        running?.let {
            keys.remove(it)
            origin.remove(it)
            rest.remove(it)?.let { (view, alpha) -> view.alpha = alpha }
        }
        v.rotation = 0f
        if (spec == null || spec.second <= 0L) return null
        val anim = when (spec.first) {
            "rotating" -> ObjectAnimator.ofFloat(v, View.ROTATION, 0f, 360f)
            else -> ObjectAnimator.ofFloat(v, View.ALPHA, v.alpha, 0f, v.alpha)
        }.apply {
            duration = spec.second
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
        }
        if (spec.first != "rotating") rest[anim] = v to v.alpha
        keys[anim] = key
        return anim
    }

    /**
     * Runs [anim] unless the card waits ([paused]), in phase with when it first ran: a resumed blink or turn is where it
     * would be had it never stopped, so two cards blinking together still do.
     */
    fun run(anim: ValueAnimator) {
        val now = SystemClock.uptimeMillis()
        val first = origin.getOrPut(anim) { now }
        if (paused() || anim.isStarted) return
        starts++
        anim.start()
        if (anim.duration > 0L) anim.currentPlayTime = (now - first) % anim.duration
    }

    /** The card left the window: attached again, its animations start over, as a re-inserted element's CSS animations do. */
    fun restart() = origin.clear()
}
