/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.CssTextShadow
import dev.glassworks.platform.Platform
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/** A text view that can draw a CSS `text-shadow` ([TextCast]); null, as nearly all are, costs a null check. */
open class CastingText(context: Context) : TextView(context) {
    var cast: TextCast? = null
        internal set

    /** Whether this text is cut at its own box (`overflow: hidden`), where its shadow is cut too. */
    internal open val cutsItself: Boolean get() = false

    override fun draw(canvas: Canvas) = cast?.draw(canvas, this) { super.draw(canvas) } ?: super.draw(canvas)

    /**
     * TextView draws in its own color, however see-through; a shadow drawn by itself has letters of its own ([TextCast.ink]). The
     * cut at the box moved with the shadow, and what is drawn in its own place then ([TextCast.beneath]) lies past it.
     */
    override fun onDraw(canvas: Canvas) {
        val reach = cast?.reach ?: 0f
        if (TextCast.casting || paint.letterSpacing != 0f || layout?.text.hasInlineSpacing()) {
            if (drawText(canvas, ceil(reach).toInt(), side = reach)) return
        }
        super.onDraw(canvas)
    }
}

/**
 * One card's `text-shadow`, for a card that builds its texts itself: [root] holds them all. What holds a shadowed text no
 * longer cuts at its edges, but for what scrolls, as in CSS. Without the shadow each view is as it was.
 */
internal class CardCast(private val root: () -> ViewGroup, private val dp: Float) {
    /** What a view was before the shadow. */
    private class Before(view: View) {
        val alpha = view.alpha
        val outline: ViewOutlineProvider? = view.outlineProvider
        val clipToOutline = view.clipToOutline
        val clipChildren = (view as? ViewGroup)?.clipChildren == true
        val clipToPadding = (view as? ViewGroup)?.clipToPadding == true
        var letOut = false
    }

    private var shadow: CssTextShadow? = null
    private val before = WeakHashMap<View, Before>()
    private var drawn: List<Any?>? = null

    private fun note(view: View) = before.getOrPut(view) { Before(view) }

    /** The card's card_mod, each time it's applied. */
    fun take(mod: CardModStyle) {
        if (mod.textShadow == shadow) return
        shadow = mod.textShadow
        if (shadow == null) undo() else cast(root())
    }

    /** After the card drew itself: texts it made anew come without a shadow. [parts] are the same as long as it made none. */
    fun renew(vararg parts: Any?) {
        if (shadow == null || drawn?.let { was -> parts.indices.all { was[it] === parts[it] } } == true) return
        drawn = parts.asList()
        cast(root())
    }

    private fun cast(group: ViewGroup) {
        val was = note(group)
        if (!was.letOut) letOut(group)
        was.letOut = true
        for (i in 0 until group.childCount) when (val v = group.getChildAt(i)) {
            is TextView -> { note(v); TextCast.set(v, shadow, dp) }
            is ViewGroup -> cast(v)
        }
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
        // A see-through box is drawn as a picture of its own size, which would cut a shadow that runs past it. Its parts,
        // which don't overlap, fade alike instead, each text with its shadow as one ([TextCast.opacity]).
        val opacity = group.alpha
        if (opacity >= 1f) return
        group.alpha = 1f
        for (i in 0 until group.childCount) group.getChildAt(i).let { note(it); it.alpha *= opacity }
    }

    /** Each view it changed, also one the card keeps but doesn't show now (the hourly strip without a forecast). */
    private fun undo() {
        for ((view, was) in before) {
            (view as? TextView)?.let { TextCast.set(it, null, dp) }
            view.alpha = was.alpha
            view.outlineProvider = was.outline
            view.clipToOutline = was.clipToOutline
            if (view is ViewGroup) {
                view.clipChildren = was.clipChildren
                view.clipToPadding = was.clipToPadding
            }
        }
        before.clear()
    }
}

/**
 * How [shadow] is drawn under one text view (#5427). A blurred one is Android's own text shadow, which every version
 * draws in hardware, Android 6 too. A sharp one, which Android doesn't have, is the text itself in the shadow's color, moved,
 * drawn first. Of a list, the top one comes with the text if it's blurred; each other is drawn by itself before it, the
 * lowest first, a blurred one under letters nobody sees. None takes a layer; only a faded text ([opacity]) does, of its own
 * size, so that it fades with its shadows.
 */
class TextCast(val shadow: CssTextShadow, private val dp: Float, /** The text's `opacity`, taken from its view. */ val opacity: Float) {
    private val all = shadow.all()

    /** How far the shadows reach past the text, device px. */
    val reach: Float = all.maxOf { max(abs(it.dx), abs(it.dy)) + it.blur } * dp

    /** The blurred one that Android draws with the text. */
    private val own = shadow.takeIf { it.blur > 0f }

    /** The others, in the order they're drawn. */
    private val passes = (if (own == null) all else all.drop(1)).asReversed().map(::Pass)

    private class Pass(val shadow: CssTextShadow) {
        val sharp = shadow.blur <= 0f

        /** Turns all a text draws to a sharp shadow's color. Android draws dark letters thinner than light ones, and does here too. */
        val filter = if (sharp) PorterDuffColorFilter(shadow.color, PorterDuff.Mode.SRC_IN) else null
    }

    fun on(view: TextView) {
        if (own == null) return
        // TextView lets its text out of its box by the radius it's given, and a blur shows further than Android's radius says.
        view.setShadowLayer(reach.coerceAtLeast(1f), 0f, 0f, Color.BLACK)
        blur(view.paint, own, asLetters(own.color, view.paint.textSize))
        view.invalidate()
    }

    /**
     * Android fades an opaque shadow with the letters over it, each run's own (`color: transparent`), and one a step less
     * opaque it doesn't. CSS never does.
     */
    private fun blur(paint: Paint, shadow: CssTextShadow, color: Int) {
        val still = (color and 0xFFFFFF) or (Color.alpha(color).coerceAtMost(254) shl 24)
        paint.setShadowLayer(blurRadius(shadow.blur * dp), shadow.dx * dp, shadow.dy * dp, still)
    }

    /** Whether a drawn shape has a shadow now: a list's bullet, a link's underline. Before Android 9 hardware blurs none for those. */
    val shapes: Boolean get() = pass?.sharp == true || (pass != null || own != null) && Platform.hasHardwareShapeShadows

    /** [paint] with the shadow of the shape it draws. */
    fun shape(paint: Paint) {
        paint.clearShadowLayer()
        val now = pass?.shadow ?: own ?: return
        // A sharp one in its own alpha: no filter gives it back here, as one does for letters ([ink]).
        pass?.let { paint.color = if (it.sharp) now.color else ink(now.color) }
        if (now.blur > 0f && shapes) blur(paint, now, now.color)
    }

    /**
     * The browser blurs letters drawn in the shadow's color, whose edges are thinner the darker it is; Android blurs even ones.
     * What the edges are of a letter goes with its size: 14 px ones were a tenth too strong. The fit is GeckoView's at 1.5x.
     * What's left there, added up over a text of 14 px, is 1 to 6 % more shadow than the browser's (a clock's digits: up to 16 %),
     * at 1x 3 to 5 % (up to 25 %), at 2x 1 to 2 % (up to 8 %), and at 2.625x from 3 % less to 5 % more (2 % less).
     */
    private fun asLetters(color: Int, sizePx: Float): Int {
        val light = (0.2126f * Color.red(color) + 0.7152f * Color.green(color) + 0.0722f * Color.blue(color)) / 255f
        val less = (EDGE_PX * (1f - light) / sizePx.coerceAtLeast(1f)).coerceAtMost(0.15f)
        return (color and 0xFFFFFF) or (Math.round(Color.alpha(color) * (1f - less)) shl 24)
    }

    /**
     * Android copies a text's paint for each of its runs, the native half as it is, and a filter gets there only once something
     * is drawn with that paint: without the empty box, every run after the first kept its own color (Android 10).
     */
    private fun color(paint: Paint, filter: ColorFilter?, canvas: Canvas) {
        paint.colorFilter = filter
        canvas.drawRect(0f, 0f, 0f, 0f, paint)
    }

    /** Draws a [box] behind the text once and in its place, under all its shadows, as CSS does. */
    fun beneath(canvas: Canvas, box: () -> Unit) {
        val first = passes.firstOrNull()
        if (pass !== first) return
        if (first == null || !first.sharp) return box()
        val shadow = first.shadow
        canvas.save()
        canvas.translate(-shadow.dx * dp, -shadow.dy * dp)
        box()
        canvas.restore()
    }

    fun draw(canvas: Canvas, view: View, text: () -> Unit) {
        // A line's letters reach past it ([ShowsInkPastLine]), "everywhere" at most as far as it's high.
        val tall = reach + ((view as? ShowsInkPastLine)?.inkPast ?: 0).coerceAtMost(view.height)
        val save = if (opacity >= 1f) canvas.save() else canvas.saveLayerAlpha(
            view.scrollX - reach, view.scrollY - tall, view.scrollX + view.width + reach, view.scrollY + view.height + tall,
            Math.round(opacity * 255),
        )
        try {
            // `overflow: hidden` cuts every shadow where it cuts the text. Android would let what is cut off out by the blur's
            // reach, and a sharp shadow's own cut moves with it.
            if (view is GeckoCutText) cut(canvas, view, view.inkPast) else if (view is CastingText && view.cutsItself) cut(canvas, view, 0)
            if (passes.isNotEmpty()) drawPasses(canvas, (view as? TextView)?.paint, text)
            text()
        } finally {
            canvas.restoreToCount(save)
        }
    }

    /** Each shadow drawn by itself. Whatever happens, [paint] is then as it was. */
    private fun drawPasses(canvas: Canvas, paint: Paint?, text: () -> Unit) {
        val filter = paint?.colorFilter
        try {
            for (p in passes) {
                val under = canvas.save()
                try {
                    if (p.sharp) canvas.translate(p.shadow.dx * dp, p.shadow.dy * dp)
                    paint?.let {
                        if (p.sharp) it.clearShadowLayer() else blur(it, p.shadow, asLetters(p.shadow.color, it.textSize))
                        color(it, p.filter ?: filter, canvas)
                    }
                    pass = p
                    text()
                } finally {
                    pass = null
                    canvas.restoreToCount(under)
                }
            }
        } finally {
            paint?.let {
                if (own == null) it.clearShadowLayer() else blur(it, own, asLetters(own.color, it.textSize))
                color(it, filter, canvas)
            }
        }
    }

    private fun cut(canvas: Canvas, view: TextView, past: Int) = canvas.clipRect(
        view.scrollX + view.compoundPaddingLeft, view.scrollY - past,
        view.scrollX + view.width - view.compoundPaddingRight, view.scrollY + view.height + past,
    )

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

        /** The shadow that is being drawn by itself. Main thread. */
        private var pass: Pass? = null

        /** Whether one is: icons and pictures in the text cast none. */
        val casting: Boolean get() = pass != null

        /**
         * The color to draw letters of [color] in: in a sharp shadow opaque, as the shadow's alpha is its own. A filter that
         * makes them so would fill a color emoji's box, and on Android 6 every letter's. Over a blurred one drawn by itself
         * they're as good as gone; with no alpha at all Android would draw neither.
         */
        fun ink(color: Int): Int = pass?.let { if (it.sharp) color or (255 shl 24) else (it.shadow.color and 0xFFFFFF) or (1 shl 24) } ?: color

        /** Gives [view] [shadow], or takes it away. A view that has it already is left alone. */
        fun set(view: TextView, shadow: CssTextShadow?, dp: Float) {
            val caster = view as? CastingText ?: return
            val was = caster.cast
            if (was?.shadow == shadow) return
            val opacity = was?.opacity ?: view.alpha
            view.setShadowLayer(0f, 0f, 0f, 0)
            view.alpha = if (shadow == null) opacity else 1f
            caster.cast = shadow?.let { TextCast(it, dp, opacity) }
            caster.cast?.on(view)
            view.invalidate()
        }
    }
}
