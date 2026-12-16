/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.animation.PathInterpolator
import android.widget.ScrollView
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** HA's ScrollableFadeMixin paints over the scrollport, leaving the header, footer and hit targets alone. */
internal class CodeScrollView(ctx: VitroCardContext) : ScrollView(ctx.context) {
    private val threshold = 4f * ctx.dp
    private val depth = 8f * ctx.dp
    private val paint = Paint().apply {
        val tint = ctx.theme.vars["ha-color-shadow-scrollable-fade"]?.let {
            ThemeResolver.parseColor(ThemeResolver.resolveValue(it, ctx.theme.vars, 0))
        } ?: 0x14000000
        shader = LinearGradient(0f, 0f, 0f, depth, tint, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }
    private val upper = Fade()
    private val lower = Fade()

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        updateEdges()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        updateEdges()
    }

    private fun updateEdges() {
        val range = (getChildAt(0)?.bottom ?: 0) - height
        val offset = scrollY.coerceIn(0, range.coerceAtLeast(0))
        upper.show(offset > threshold)
        lower.show(range - offset > threshold)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        upper.draw(canvas, scrollY, 1f)
        lower.draw(canvas, scrollY + height, -1f)
    }

    override fun onDetachedFromWindow() {
        upper.finish()
        lower.finish()
        super.onDetachedFromWindow()
    }

    private inner class Fade {
        private var visible = false
        private var opacity = 0
        private var transition: ValueAnimator? = null

        fun show(show: Boolean) {
            if (visible == show) return
            visible = show
            if (!isAttachedToWindow || !AnimatorScale.animating(context)) {
                finish()
                invalidate()
                return
            }
            transition?.cancel()
            transition = ValueAnimator.ofInt(opacity, if (show) 255 else 0).apply {
                duration = 180L
                interpolator = PathInterpolator(0.42f, 0f, 0.58f, 1f)
                addUpdateListener {
                    opacity = it.animatedValue as Int
                    invalidate()
                }
                start()
            }
        }

        fun finish() {
            transition?.cancel()
            transition = null
            opacity = if (visible) 255 else 0
        }

        fun draw(canvas: Canvas, y: Int, direction: Float) {
            if (opacity == 0) return
            canvas.save()
            canvas.translate(0f, y.toFloat())
            canvas.scale(1f, direction)
            paint.alpha = opacity
            canvas.drawRect(0f, 0f, width.toFloat(), depth, paint)
            canvas.restore()
        }
    }
}
