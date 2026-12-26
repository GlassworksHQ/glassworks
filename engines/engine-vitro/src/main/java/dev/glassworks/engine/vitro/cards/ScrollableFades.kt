/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.PathInterpolator
import android.widget.ScrollView
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.SafeArea
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** HA's ScrollableFadeMixin, shared by the centered dialog, bottom sheet and target picker. */
internal class ScrollableFades(private val view: View, ctx: VitroCardContext, topThresholdDp: Float = 4f) {
    // ha-more-info-dialog overrides scrollFadeThreshold, never scrollFadeSafeAreaPadding.
    private val topThreshold = topThresholdDp * ctx.dp
    private val bottomPadding = 4f * ctx.dp
    private val depth = ThemeResolver.parseDimensionDp(ctx.theme.vars["ha-space-2"], 8f) * ctx.dp
    private val paint = Paint().apply {
        val ink = ctx.theme.color("ha-color-shadow-scrollable-fade")
        shader = LinearGradient(0f, 0f, 0f, depth, ink, ink and 0x00ffffff, Shader.TileMode.CLAMP)
    }
    private val top = Edge()
    private val bottom = Edge()
    private var safeBottom = 0

    init {
        view.setOnApplyWindowInsetsListener { v, insets ->
            val safe = SafeArea.of(insets, v).bottom
            if (safeBottom != safe) {
                safeBottom = safe
                v.invalidate()
            }
            v.onApplyWindowInsets(insets)
        }
    }

    /** Only threshold crossings animate. Reversing a CSS transition shortens it by the distance left to travel. */
    private inner class Edge {
        private var target = 0f
        private var from = 0f
        private var start = 0L
        private var duration = 0f

        fun alpha(visible: Boolean): Int {
            val next = if (visible) 1f else 0f
            if (duration == 0f && target == next) return if (visible) 255 else 0
            val now = AnimationUtils.currentAnimationTimeMillis()
            val elapsed = now - start
            val current = if (elapsed >= duration) target else {
                val progress = ease.getInterpolation(elapsed / duration)
                from + (target - from) * progress
            }
            if (target != next) {
                from = current
                target = next
                start = now
                duration = if (view.isAttachedToWindow && !HaMotion.settling && AnimatorScale.animating(view.context)) {
                    180f * abs(target - from)
                } else 0f
            }
            if (duration == 0f || current == target) {
                duration = 0f
                return if (visible) 255 else 0
            }
            view.postInvalidateOnAnimation()
            return (255f * current).roundToInt()
        }
    }

    /** The scrolling canvas has its origin in the content. Draw the same gradient from either viewport edge. */
    fun draw(canvas: Canvas, above: Int, below: Int) {
        if (depth <= 0f) return
        val upper = top.alpha(above > topThreshold)
        val lower = bottom.alpha(below > bottomPadding + safeBottom)
        if (upper == 0 && lower == 0) return
        val saved = canvas.save()
        canvas.translate(view.scrollX.toFloat(), view.scrollY.toFloat())
        if (upper > 0) {
            paint.alpha = upper
            canvas.drawRect(0f, 0f, view.width.toFloat(), depth, paint)
        }
        if (lower > 0) {
            canvas.translate(0f, view.height.toFloat())
            canvas.scale(1f, -1f)
            paint.alpha = lower
            canvas.drawRect(0f, 0f, view.width.toFloat(), depth, paint)
        }
        canvas.restoreToCount(saved)
    }

    private companion object {
        val ease = PathInterpolator(0.42f, 0f, 0.58f, 1f)
    }
}

/** The fades cover only the body, leaving the fixed header and any sticky footer alone. */
internal class DialogBodyScroll(ctx: VitroCardContext, topThresholdDp: Float = 4f) : ScrollView(ctx.context) {
    private val fades = ScrollableFades(this, ctx, topThresholdDp)

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val content = getChildAt(0) ?: return
        val range = (content.bottom + paddingBottom - height).coerceAtLeast(0)
        val offset = scrollY.coerceIn(0, range)
        fades.draw(canvas, offset, range - offset)
    }
}
