/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.OnScreenWatch
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Mushroom 5.3.0's `spin` on [view] (`fan-card.ts` `.spin ha-state-icon`, `utils/entity-styles.ts`): linear 0..360 deg
 * rotation at [durationMs] per turn, only while [on] and visible (attached, shown, on screen, not paused, and Android's
 * animations enabled). Otherwise the icon stands upright at 0 deg. Main thread.
 */
internal class MushroomSpin(private val view: View, initialPaused: Boolean = false) {
    var on = false
        set(value) {
            if (field == value) return
            field = value
            sync()
        }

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

    /** The card waits (`CardSurface.paused`). */
    var paused = initialPaused
        set(value) {
            if (field == value) return
            field = value
            sync()
        }

    /** The spin under way; null while the icon stands still. */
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
        if (want) watch.attach() else watch.detach()
    }

    private fun start(fromAngle: Float = 0f) {
        if (animator != null) return
        animator = ObjectAnimator.ofFloat(view, View.ROTATION, fromAngle, fromAngle + 360f).apply {
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { if (!watch.onScreen) view.post(::sync) }
            start()
        }
    }

    private fun stop() {
        val running = animator
        if (running != null) {
            animator = null
            running.cancel()
        }
        if (view.rotation != 0f) view.rotation = 0f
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
