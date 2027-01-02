/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewPropertyAnimator
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.roundToInt

internal fun releaseSheetLayer(panel: View) {
    if (panel.layerType == View.LAYER_TYPE_HARDWARE) {
        panel.setLayerType(View.LAYER_TYPE_NONE, null)
    }
}

/**
 * Schedules [MoreInfoSheet]'s entrance animation behind frame 1's traversal after frame 0 has uploaded both
 * [VitroView.shell]'s and [panel]'s hardware layers, avoiding a frame-0/frame-1 stall on low-bandwidth GPUs.
 */
internal class SheetEnterMotion {
    private var prewarm: Runnable? = null
    private var start: Runnable? = null

    fun schedule(panel: View, onStart: () -> Unit) {
        cancel(panel)
        if (!hasLayerUnsafeChild(panel) && panel.layerType != View.LAYER_TYPE_HARDWARE) {
            panel.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        val begin = Runnable {
            start = null
            onStart()
        }
        val afterFrame0 = Runnable {
            prewarm = null
            if (!panel.isAttachedToWindow) return@Runnable
            panel.invalidate()
            start = begin
            panel.post(begin)
        }
        prewarm = afterFrame0
        panel.postOnAnimation(afterFrame0)
    }

    fun cancel(panel: View) {
        prewarm?.let(panel::removeCallbacks)
        prewarm = null
        start?.let(panel::removeCallbacks)
        start = null
    }

    /** Tests: runs queued prewarm + start callbacks synchronously without advancing the looper's animator clock. */
    internal fun runPendingForTests() {
        prewarm?.run()
        start?.run()
    }
}

/**
 * Runs [panel]'s enter or exit [ViewPropertyAnimator] on a transient hardware layer without Android's synchronous
 * `View.buildLayer()` (which `ViewPropertyAnimator.withLayer()` triggers on the UI thread, costing 7–9 ms on
 * RenderThread while HWUI still re-rasterizes the layer on Frame 0).
 */
internal fun startSheetLayerAnim(
    panel: View,
    durationMs: Long,
    interpolator: TimeInterpolator,
    onEnd: (() -> Unit)? = null,
): ViewPropertyAnimator {
    if (!hasLayerUnsafeChild(panel) && panel.layerType != View.LAYER_TYPE_HARDWARE) {
        panel.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }
    val anim = panel.animate().setDuration(durationMs).setInterpolator(interpolator)
    anim.setListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            anim.setListener(null)
            releaseSheetLayer(panel)
            onEnd?.invoke()
        }
    })
    return anim
}

/** HA 20261125.1 ha-bottom-sheet.ts and ha-dialog.ts, over main.globals.ts's brightness(68%). */
internal class MoreInfoScrim(vars: Map<String, String>, wide: Boolean) : ColorDrawable(backdrop(vars, wide)) {
    val durationMs = if (wide) 200L else 300L

    // Web Awesome's show-backdrop runs CSS ease forwards on show and in reverse on hide.
    val enter = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
    val exit = PathInterpolator(0.75f, 0f, 0.75f, 0.9f)

    // ColorDrawable.getAlpha returns the already modulated alpha. Keep the animation's
    // progress separately so dismissing during entrance starts at the current opacity.
    var progress = 255
        set(value) {
            field = value
            alpha = value
        }

    /** The sheet cancels the previous animator before starting a new motion. */
    fun fadeTo(to: Int, onEnd: (() -> Unit)? = null): ValueAnimator =
        ValueAnimator.ofInt(progress, to).apply {
            duration = durationMs
            interpolator = if (to == 0) exit else enter
            addUpdateListener { progress = it.animatedValue as Int }
            if (onEnd != null) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) onEnd() }
                })
            }
            start()
        }
}

private fun backdrop(vars: Map<String, String>, wide: Boolean): Int {
    fun resolve(sheet: String, fallback: String): String =
        ThemeResolver.resolveValue(if (wide) fallback else "var(--$sheet, $fallback)", vars, 0)

    val color = resolve("ha-bottom-sheet-scrim-color", "var(--mdc-dialog-scrim-color, transparent)")
    val tint = ButtonCardCss.color(color) ?: Color.TRANSPARENT
    val filter = resolve("ha-bottom-sheet-scrim-backdrop-filter", "var(--ha-dialog-scrim-backdrop-filter, brightness(68%))")

    // A black overlay scales every dashboard channel by brightness. Composite the CSS
    // background over that overlay once, so fading it needs only one ordinary drawable.
    val brightness = brightnessFactor(filter)
    val a = Color.alpha(tint) / 255f
    val opacity = 1f - brightness * (1f - a)
    if (opacity == 0f) return Color.TRANSPARENT
    fun channel(value: Int) = (value * a / opacity).roundToInt()
    return Color.argb((opacity * 255).roundToInt(), channel(Color.red(tint)), channel(Color.green(tint)), channel(Color.blue(tint)))
}

// Keep dimming even when a theme also requests blur. Vitro doesn't draw blur or capture the dashboard.
private fun brightnessFactor(filter: String): Float {
    var brightness = 1f
    for (token in ButtonCardCss.splitTopLevel(filter)) {
        if (!token.startsWith("brightness(", ignoreCase = true)) continue
        if (!token.endsWith(')')) return 1f
        val value = token.substringAfter('(').dropLast(1).trim()
        val amount = value.removeSuffix("%").toFloatOrNull()?.takeIf { it.isFinite() } ?: return 1f
        val factor = if (value.endsWith('%')) amount / 100f else amount
        brightness *= factor.coerceIn(0f, 1f)
    }
    return brightness
}
