/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.util.Property
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.OnScreenWatch
import dev.glassworks.engine.vitro.ui.cardMoves
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/** Mushroom 5.3.0's keyframes (`utils/entity-styles.ts`), each [durationMs] a round: `icon_animation`'s, and an alarm's `pulse`. */
internal enum class IconMotion(val durationMs: Long) {
    /** The fan's: 0 to 360 deg; its speed sets the time ([fanSpinDurationMs]). */
    SPIN(1_000L),

    /** The vacuum's while it cleans: a hop straight on, one turned 30 deg each way, and a rest. */
    CLEANING(5_000L),

    /** The vacuum's on its way home: a sway of 20 deg each way. */
    RETURNING(2_000L),

    /** An alarm's that needs attention (`shouldPulse`): to no opacity and back, CSS's `ease` on each half. */
    PULSE(1_000L),
}

/**
 * Mushroom 5.3.0's motions on [view] (`fan-card.ts` `.spin ha-state-icon`, `vacuum-card.ts`, `alarm-control-panel-card.ts`,
 * `utils/entity-styles.ts`): [motion], linear, at [durationMs] a round, only while [on] and visible (attached, shown, on
 * screen, not paused, and Android's animations enabled). It only turns and moves the icon's own view, so nothing is laid
 * out or drawn again, and a rest in the motion asks for no frame at all ([rest]). Otherwise the icon stands upright and at full opacity. Its owner calls [sync] when
 * it's shown or hidden; the rest it follows itself. Main thread.
 */
internal class MushroomSpin(private val view: View, initialPaused: Boolean = false) {
    var on = false
        set(value) {
            if (field == value) return
            field = value
            sync()
        }

    /** The keyframes that play ([play]). */
    var motion = IconMotion.SPIN
        private set

    /** Turn duration in ms (`fanSpinDurationMs`). Updating while spinning re-checks visibility/animations via [sync]. */
    var durationMs = 1_000L
        set(value) {
            val clamped = value.coerceAtLeast(1L)
            if (field == clamped) return
            field = clamped
            val running = animator ?: return
            val angle = view.rotation % 360f
            animator = null
            running.cancel()
            sync(fromAngle = angle)
        }

    /** Plays [motion] at [durationMs] a round from now on, from its start when it's another than before. */
    fun play(motion: IconMotion, durationMs: Long = motion.durationMs) {
        if (this.motion != motion) {
            stop()
            this.motion = motion
        }
        this.durationMs = durationMs
        if (on) sync()
    }

    /** The card waits (`CardSurface.paused`). */
    var paused = initialPaused
        set(value) {
            if (field == value) return
            field = value
            sync()
        }

    /** The spin under way; null while the icon stands still, in a motion's rest ([resting]) too. */
    internal var animator: ObjectAnimator? = null
        private set
    private var watching = false

    /** Ends the following of Android's animator scale ([AnimatorScale.follow]), while [watching]. */
    private var unfollow: (() -> Unit)? = null

    /** The scale changed. The system hands it to this process's animators on its own way: one started before that would end at once. */
    private val afterScale = Runnable { sync() }

    /**
     * The card is drawn anew for each frame while [animator] runs: a layer on it, or on what holds it, would only add a
     * detour ([cardMoves]). [resting] counts as moving: a layer made and dropped every 5 s would cost more than it saves.
     */
    private var marked = false
        set(value) {
            if (field == value) return
            field = value
            cardMoves(view, value)
        }
    private val watch = OnScreenWatch(view) { sync() }

    /** `cleaning`'s last 30 % is a rest: no animator asks for frames then, and this starts the next round. */
    private var resting = false
    private val afterRest = Runnable {
        resting = false
        sync()
    }

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = sync()
            override fun onViewDetachedFromWindow(v: View) {
                stop()
                watch(false)
            }
        })
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (watching && animator == null) sync() }
    }

    fun sync(fromAngle: Float = 0f) {
        watch(on && view.isAttachedToWindow)
        if (watching) watch.follow()
        if (watching && !paused && watch.onScreen && view.windowVisibility == View.VISIBLE && AnimatorScale.animating(view.context)) {
            start(fromAngle)
        } else {
            stop()
        }
    }

    private fun watch(want: Boolean) {
        if (watching == want) return
        watching = want
        if (want) {
            watch.attach()
            unfollow = AnimatorScale.follow(view.context) {
                view.removeCallbacks(afterScale)
                view.postDelayed(afterScale, SCALE_SETTLES_MS)
            }
        } else {
            watch.detach()
            unfollow?.invoke()
            unfollow = null
            view.removeCallbacks(afterScale)
        }
    }

    private fun start(fromAngle: Float = 0f) {
        if (animator != null || resting) return
        val moves = when (motion) {
            IconMotion.SPIN -> ObjectAnimator.ofFloat(view, View.ROTATION, fromAngle, fromAngle + 360f)
            IconMotion.RETURNING -> ObjectAnimator.ofFloat(view, View.ROTATION, 0f, 20f, 0f, -20f, 0f)
            IconMotion.CLEANING -> ObjectAnimator.ofFloat(view, CleaningMotion, 0f, CleaningMotion.MOVES)
            IconMotion.PULSE -> ObjectAnimator.ofPropertyValuesHolder(view, pulse())
        }
        animator = moves.apply {
            if (motion == IconMotion.CLEANING) {
                duration = (durationMs * CleaningMotion.MOVES).toLong()
            } else {
                duration = durationMs
                repeatCount = ValueAnimator.INFINITE
            }
            interpolator = LinearInterpolator()
            doOnEnd(::ended)
            addUpdateListener { if (!watch.onScreen) view.post(::sync) }
            start()
        }
        marked = true
    }

    /** `@keyframes pulse`, each half with the `ease` of `animation: 1s ease 0s infinite`. */
    private fun pulse(): PropertyValuesHolder = PropertyValuesHolder.ofKeyframe(
        View.ALPHA,
        Keyframe.ofFloat(0f, 1f),
        Keyframe.ofFloat(0.5f, 0f).apply { interpolator = EASE },
        Keyframe.ofFloat(1f, 1f).apply { interpolator = EASE },
    )

    /**
     * [which] came to its end, not [stop]ped: `cleaning` rests now, as long as its moves took by the same scale. Android ends
     * any other one, repeats and all, as its animations are turned off: the icon stands, until they're back ([afterScale]).
     */
    private fun ended(which: Animator) {
        if (animator !== which) return
        val scale = AnimatorScale.reader(view.context)
        if (motion != IconMotion.CLEANING || scale == 0f) {
            stop()
            return
        }
        animator = null
        resting = true
        view.postDelayed(afterRest, ((durationMs - (durationMs * CleaningMotion.MOVES).toLong()) * scale).toLong())
    }

    private fun ObjectAnimator.doOnEnd(then: (Animator) -> Unit) = addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) = then(animation)
    })

    private fun stop() {
        if (resting) {
            resting = false
            view.removeCallbacks(afterRest)
        }
        val running = animator
        if (running != null) {
            animator = null
            running.cancel()
        }
        marked = false
        if (motion == IconMotion.PULSE) view.alpha = 1f
        if (view.rotation != 0f) view.rotation = 0f
        if (view.translationX != 0f) view.translationX = 0f
        if (view.translationY != 0f) view.translationY = 0f
    }

    private companion object {
        const val SCALE_SETTLES_MS = 500L

        /** CSS's `ease`. */
        val EASE = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
    }
}

/** `@keyframes cleaning` at a moment from 0 to 1: `rotate(angle) translate(0, y)`, the hop along the turned icon's own axis. */
internal object CleaningMotion : Property<View, Float>(Float::class.java, "cleaning") {
    /** The part of a round in which something moves. */
    const val MOVES = .7f

    private val AT = floatArrayOf(0f, .05f, .1f, .15f, .2f, .25f, .3f, .35f, .4f, .45f, .5f, .55f, .6f, .7f, 1f)
    private val ANGLE = floatArrayOf(0f, 0f, 0f, 0f, 30f, 30f, 30f, 30f, 0f, -30f, -30f, -30f, -30f, 0f, 0f)
    private val HOP = floatArrayOf(0f, -3f, 1f, 0f, 0f, -3f, 1f, 0f, 0f, 0f, -3f, 1f, 0f, 0f, 0f)

    /** Where it stands is the view's own rotation and translation: nobody reads it back. */
    override fun get(view: View): Float = 0f

    override fun set(view: View, value: Float) {
        val next = AT.indexOfFirst { it >= value }.coerceAtLeast(1)
        val part = (value - AT[next - 1]) / (AT[next] - AT[next - 1])
        fun at(frames: FloatArray) = frames[next - 1] + (frames[next] - frames[next - 1]) * part
        val angle = at(ANGLE)
        val y = at(HOP) * view.resources.displayMetrics.density
        val turned = Math.toRadians(angle.toDouble())
        view.rotation = angle
        view.translationX = -y * sin(turned).toFloat()
        view.translationY = y * cos(turned).toFloat()
    }
}

/**
 * Mushroom 5.3.0 `fan-card.ts` `renderIcon`: `speed = 1.5 * (percentage / 100) ** 0.5`, `duration = 1 / speed` s
 * when `getPercentage(stateObj)` is truthy (> 0), else `1s`.
 */
internal fun fanSpinDurationMs(s: EntityState): Long {
    val pct = (s.attributes["percentage"] as? Number)?.toDouble()?.roundToInt()?.takeIf { it > 0 }
    return if (pct != null) (1_000.0 / (1.5 * sqrt(pct / 100.0))).roundToLong().coerceAtLeast(1L) else 1_000L
}

/** Keeps a control-less `custom:mushroom-fan-card` on [TileCardView] spinning in step with [s]. */
internal fun syncMushroomFanSpin(card: TileCardView, icon: View, config: CardConfig, s: EntityState?) {
    if (config.type != "custom:mushroom-fan-card" || !config.raw.optBoolean("icon_animation", false)) return
    val spins = s != null && mushroomActive(s)
    if (spins && card.fanSpin == null) card.fanSpin = MushroomSpin(icon, card.paused)
    card.fanSpin?.let {
        if (spins) it.durationMs = fanSpinDurationMs(s)
        it.on = spins
    }
}
