/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.CssTextShadow
import dev.glassworks.platform.Platform
import kotlin.math.abs
import kotlin.math.max

/** A text view that can draw a CSS `text-shadow` ([TextCast]); null, as nearly all are, costs a null check. */
open class CastingText(context: Context) : TextView(context) {
    var cast: TextCast? = null
        internal set

    override fun setTextColor(color: Int) {
        super.setTextColor(color)
        // A shadow without a color of its own is in the text's. (Null too while TextView's constructor runs.)
        cast?.let { if (it.shadow.color == null) it.on(this) }
    }

    override fun draw(canvas: Canvas) = cast?.draw(canvas, this) { super.draw(canvas) } ?: super.draw(canvas)
}

/** One card's `text-shadow`, for a card that builds its texts itself: [root] holds them all. */
internal class CardCast(private val root: () -> ViewGroup, private val dp: Float) {
    private var shadow: CssTextShadow? = null

    /** The card's card_mod, each time it's applied. */
    fun take(mod: CardModStyle) {
        if (mod.textShadow == shadow) return
        shadow = mod.textShadow
        TextCast.setAll(root(), shadow, dp)
    }

    /** After the card drew itself anew: new texts come without one. One that has it is left alone, as nearly all are on a tick. */
    fun renew() {
        if (shadow != null) TextCast.setAll(root(), shadow, dp)
    }
}

/**
 * How [shadow] is drawn under one text view (#5427). A blurred one is Android's own text shadow, which every version
 * draws in hardware, Android 6 too: no software layer. A sharp one, which Android doesn't have, is the text itself in the
 * shadow's color, moved, drawn first.
 */
class TextCast(val shadow: CssTextShadow, private val dp: Float, /** The text's `opacity`, taken from its view: text and shadow fade as one. */ val opacity: Float) {
    /** How far the shadow reaches past the text, device px. */
    val reach: Float = (max(abs(shadow.dx), abs(shadow.dy)) + shadow.blur) * dp

    /** A sharp shadow's layer, which turns all in it to the shadow's color. Without one of its own, each text keeps its. */
    private val sharp: Paint? = if (shadow.blur > 0f) null else Paint().apply { colorFilter = shadow.color?.let(::only) }

    /**
     * The same for the letters themselves: Android draws dark letters thinner than light ones, by the color its paint ends
     * up with, so a black shadow made from white letters came out too heavy. Opaque, as the layer has the shadow's alpha.
     */
    private val letters = shadow.color?.let { only(it or (255 shl 24)) }

    private fun only(color: Int) = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)

    fun on(view: TextView) {
        if (shadow.blur <= 0f) return
        // TextView lets its text out of its box by the radius it's given, and a blur shows further than Android's radius says.
        view.setShadowLayer(reach.coerceAtLeast(1f), 0f, 0f, Color.BLACK)
        blurOn(view.paint, view.currentTextColor)
        view.invalidate()
    }

    fun blurOn(paint: Paint, textColor: Int, letters: Boolean = true) {
        val full = shadow.color ?: textColor
        val color = if (letters) asLetters(full, paint.textSize) else full
        // Android fades an opaque shadow with its text's own alpha, and one a step less opaque it doesn't: CSS never does.
        val own = if (Color.alpha(color) == 255 && Color.alpha(textColor) < 255) (color and 0xFFFFFF) or (254 shl 24) else color
        paint.setShadowLayer(blurRadius(shadow.blur * dp), shadow.dx * dp, shadow.dy * dp, own)
    }

    /** The shadow of a drawn shape: a list's bullet, a link's underline. Before Android 9 hardware draws none for those. */
    fun blurShape(paint: Paint, color: Int) {
        if (shadow.blur > 0f && Platform.hasHardwareShapeShadows) blurOn(paint, color, letters = false)
    }

    /**
     * The browser blurs letters drawn in the shadow's color, whose edges are thinner the darker it is; Android blurs even ones
     * ([letters] is the same for a sharp shadow). What the edges are of a letter goes with its size: measured beside
     * GeckoView at 1.5x, 14 px text, a heading and a title have as dark a shadow as there, where 14 px ones were a tenth too strong.
     */
    private fun asLetters(color: Int, sizePx: Float): Int {
        val light = (0.2126f * Color.red(color) + 0.7152f * Color.green(color) + 0.0722f * Color.blue(color)) / 255f
        val less = (EDGE_PX * (1f - light) / sizePx.coerceAtLeast(1f)).coerceAtMost(0.15f)
        return (color and 0xFFFFFF) or (Math.round(Color.alpha(color) * (1f - less)) shl 24)
    }

    fun draw(canvas: Canvas, view: View, text: () -> Unit) {
        val left = view.scrollX - reach
        val top = view.scrollY - reach
        val right = view.scrollX + view.width + reach
        val bottom = view.scrollY + view.height + reach
        val save = if (opacity < 1f) canvas.saveLayerAlpha(left, top, right, bottom, Math.round(opacity * 255)) else canvas.save()
        sharp?.let { under ->
            canvas.saveLayer(left, top, right, bottom, under)
            canvas.translate(shadow.dx * dp, shadow.dy * dp)
            val paint = (view as? TextView)?.paint
            val was = paint?.colorFilter
            paint?.colorFilter = letters
            shadowPass = true
            try { text() } finally {
                shadowPass = false
                paint?.colorFilter = was
            }
            canvas.restore()
        }
        text()
        canvas.restoreToCount(save)
    }

    companion object {
        private const val EDGE_PX = 1.4f

        /**
         * The radius [Paint.setShadowLayer] takes for a text's CSS blur of [blurPx] device px, whose Gaussian's sigma is half
         * of it. Android's sigma is 0.57735 times the radius and 0.5 px (hwui/utils/Blur.cpp). Before Android 9 (Skia's
         * renderer) hardware blurs text itself, by 0.4 times the radius and 0.6 px, or 0.3 times it for a short text
         * (FontRenderer.cpp, rsCpuIntrinsicBlur.cpp): between the two, either is about an eighth off. Over 25 px it blurs nothing.
         */
        fun blurRadius(blurPx: Float, skia: Boolean = Platform.hasHardwareShapeShadows): Float {
            val sigma = blurPx / 2
            return if (skia) ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f) else Math.round((sigma - 0.6f) / 0.35f).coerceIn(1, 25).toFloat()
        }

        /** A sharp shadow is being drawn: icons, pictures and fills in the text cast none. Main thread. */
        var shadowPass = false

        /** Gives [view] [shadow], or takes it away. A view that has it already is left alone. */
        fun set(view: TextView, shadow: CssTextShadow?, dp: Float) {
            val caster = view as? CastingText ?: return
            val was = caster.cast
            val wanted = shadow?.takeUnless { it.color != null && Color.alpha(it.color) == 0 }
            if (was?.shadow == wanted) return
            val opacity = was?.opacity ?: view.alpha
            caster.cast = wanted?.let { TextCast(it, dp, opacity) }
            if (wanted == null) {
                view.alpha = opacity
                view.setShadowLayer(0f, 0f, 0f, 0)
            } else {
                view.alpha = 1f
                if (wanted.blur <= 0f) view.setShadowLayer(0f, 0f, 0f, 0)
                caster.cast!!.on(view)
            }
            view.invalidate()
        }

        /** [set]s every text in [group]. What holds a shadowed text no longer cuts at its edges, but for what scrolls, as in CSS. */
        fun setAll(group: ViewGroup, shadow: CssTextShadow?, dp: Float) {
            if (shadow != null) handDownOpacity(group)
            for (i in 0 until group.childCount) when (val v = group.getChildAt(i)) {
                is TextView -> set(v, shadow, dp)
                is ViewGroup -> setAll(v, shadow, dp)
            }
            if (shadow != null) letOut(group)
        }

        private fun letOut(group: ViewGroup) {
            if (group is ScrollView || group is HorizontalScrollView) {
                // Android has the box around a view cut it, and that one doesn't anymore.
                group.outlineProvider = ViewOutlineProvider.BOUNDS
                group.clipToOutline = true
                return
            }
            group.clipChildren = false
            group.clipToPadding = false
        }

        /**
         * A see-through box is drawn as a picture of its own size, which would cut a shadow that runs past it. Its parts, which
         * don't overlap, fade alike instead, each text with its shadow as one ([opacity]).
         */
        private fun handDownOpacity(group: ViewGroup) {
            val opacity = group.alpha
            if (opacity >= 1f) return
            group.alpha = 1f
            for (i in 0 until group.childCount) group.getChildAt(i).alpha *= opacity
        }
    }
}

/** A run whose `text-shadow` isn't its block's: [cast] null has none. */
internal class TextShadowSpan(val cast: TextCast?) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(tp: TextPaint) {
        if (TextCast.shadowPass) {
            tp.color = 0
            tp.bgColor = 0
        } else if (cast == null || cast.shadow.blur <= 0f) {
            tp.clearShadowLayer()
        } else {
            cast.blurOn(tp, tp.color)
        }
    }
}
