/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.Shape
import android.view.View
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssShadow
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.platform.Platform
import java.util.Locale
import kotlin.math.floor
import kotlin.math.min

/**
 * The border and shadow a theme gives Bubble's cards (#3858): `--bubble-<type>-border`, `--bubble-<type>-box-shadow`, and
 * the ones without a type (components/base-card/styles.css). [unreadable]: one of them is something Vitro doesn't draw (a
 * dashed border, an `inset` shadow), so the card is a web card.
 */
internal class BubbleFrame private constructor(val border: BubbleLook.Border?, private val shadows: List<BoxShadow>, val unreadable: Boolean) {
    /** Draws the shadow round [box], whose corners are [corner] px, on its parent's canvas. Null without one. */
    fun shadowOf(box: View, corner: Float, dp: Float, invalidate: () -> Unit = { (box.parent as? View)?.invalidate() }): ((Canvas) -> Unit)? {
        if (shadows.isEmpty()) return null
        // Android 8.1 and older keep these blurred shadows off on hardware canvases (#4418).
        val drawing = BoxShadows(shadows, dp, if (Platform.hasHardwareShapeShadows) corner else Float.POSITIVE_INFINITY)
        val at = RectF()
        val radii = FloatArray(8)
        val again = Runnable { invalidate() }
        val settle: () -> Unit = {
            box.removeCallbacks(again)
            box.postDelayed(again, BoxShadows.SETTLED_MS)
        }
        return { canvas ->
            at.set(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
            radii.fill(min(corner, min(at.width(), at.height()) / 2f))
            drawing.draw(canvas, at, radii, settle = settle)
        }
    }

    companion object {
        private val NONE = BubbleFrame(null, emptyList(), false)
        private val TOKEN = Regex("""[a-z-]+\([^)]*\)|\S+""", RegexOption.IGNORE_CASE)
        private val WIDTH = Regex("""(\d+\.?\d*|\.\d+)px|0""")
        private val WORDS = mapOf("thin" to 1f, "medium" to 3f, "thick" to 5f)

        fun of(ctx: VitroCardContext, type: String): BubbleFrame = of(type, ctx.theme, ctx.cardVars)

        fun of(card: CardConfig, theme: ResolvedTheme, outer: Map<String, String>): BubbleFrame =
            if (hidesBubbleFrame(card.raw)) NONE else of(bubbleType(card), theme, outer)

        /** [type]: `button`, `separator`, `sub-buttons`, `media-player` or `pop-up`. [outer]: what the cards around it set. */
        fun of(type: String, theme: ResolvedTheme, outer: Map<String, String> = emptyMap()): BubbleFrame {
            val vars = if (outer.isEmpty()) theme.vars else CssVariables(theme.vars, outer)
            fun first(vararg names: String) = names.firstNotNullOfOrNull { vars[it]?.trim()?.ifEmpty { null } }
            // A separator's stylesheet says `--bubble-separator-border: none`, and a pop-up has no shadow of the theme's.
            val border = if (type == "separator") null else first("bubble-" + type + "-border", "bubble-border")
            val shadow = if (type == "pop-up") null else first("bubble-" + type + "-box-shadow", "bubble-box-shadow")
            return read(border, shadow, theme)
        }

        /** The close button's border: its own, else the pop-up's. */
        fun ofCloseButton(theme: ResolvedTheme, outer: Map<String, String>): BubbleFrame {
            val vars = if (outer.isEmpty()) theme.vars else CssVariables(theme.vars, outer)
            return vars[CLOSE]?.trim()?.ifEmpty { null }?.let { read(it, null, theme) } ?: of("pop-up", theme, outer)
        }

        private const val CLOSE = "bubble-pop-up-close-button-border"

        private fun read(border: String?, shadow: String?, theme: ResolvedTheme): BubbleFrame {
            if (border == null && shadow == null) return NONE
            val ink = theme.primaryTextColor
            val line = border?.let { border(it, ink) ?: return BubbleFrame(null, emptyList(), true) }?.takeIf { it.width > 0f }
            val cast = BoxShadows.parse(shadow, ink, em = Float.NaN)?.takeIf { shadow?.contains("inset", ignoreCase = true) != true }
            // One no browser takes is none.
            val invalid = shadow != null && CssShadow.kind(shadow) == CssShadow.Kind.INVALID
            return BubbleFrame(line, cast ?: emptyList(), cast == null && !invalid)
        }

        /** A solid border, or one 0 px wide for none; its parts stand in any order. Null for any other. */
        fun border(css: String, ink: Int): BubbleLook.Border? {
            var width: Float? = null
            var style: String? = null
            var color: Int? = null
            for (t in TOKEN.findAll(css).map { it.value.lowercase(Locale.ROOT) }) when {
                width == null && WIDTH.matches(t) -> width = t.removeSuffix("px").toFloat()
                width == null && t in WORDS -> width = WORDS[t]
                style == null && (t == "solid" || t == "none" || t == "hidden") -> style = t
                color == null -> color = if (t == "currentcolor") ink else CssColors.parse(t) ?: return null
                else -> return null
            }
            return BubbleLook.Border(if (style == "solid") width ?: 3f else 0f, color ?: ink)
        }
    }
}

/** One set of CSS corners for the background and both edges of the border. */
internal class BubbleCorners(val radius: Float, val topOnly: Boolean = false, val oval: Boolean = false) {
    fun fill(color: Int) = GradientDrawable().apply {
        when {
            oval -> shape = GradientDrawable.OVAL
            topOnly -> cornerRadii = topCorners(radius)
            else -> cornerRadius = radius
        }
        setColor(color)
    }

    fun background(color: Int, border: BubbleLook.Border?, dp: Float): Drawable {
        val fill = fill(color)
        return border?.over(fill, dp, this) ?: fill
    }

    fun topCorners(r: Float) = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
}

/**
 * CSS rounds the outside of the border box, then insets it for the padding box. GradientDrawable.setStroke
 * rounds the centerline instead, extending the outside radius by half a stroke. Keep the fill under the
 * whole ring, including translucent borders, and cut out the padding box even when its corners are square.
 */
internal fun BubbleLook.Border.over(fill: Drawable, dp: Float, corners: BubbleCorners): Drawable {
    val ring = ShapeDrawable(BubbleRing(corners, widthPx(dp).toFloat()))
    ring.paint.color = color
    return LayerDrawable(arrayOf(fill, ring))
}

private class BubbleRing(private val corners: BubbleCorners, private val inset: Float) : Shape() {
    private val path = Path()

    override fun onResize(width: Float, height: Float) {
        path.rewind()
        path.fillType = Path.FillType.EVEN_ODD
        if (width <= 0f || height <= 0f) return
        val radius = min(corners.radius, min(width / 2f, if (corners.topOnly) height else height / 2f))
        fun contour(pad: Float) {
            val box = RectF(pad, pad, width - pad, height - pad)
            if (box.isEmpty) return
            val r = (radius - pad).coerceAtLeast(0f)
            when {
                corners.oval -> path.addOval(box, Path.Direction.CW)
                corners.topOnly -> path.addRoundRect(box, corners.topCorners(r), Path.Direction.CW)
                else -> path.addRoundRect(box, r, r, Path.Direction.CW)
            }
        }
        contour(0f)
        contour(inset)
    }

    override fun draw(canvas: Canvas, paint: Paint) = canvas.drawPath(path, paint)
}

/** As a browser rounds a border: down to whole device px, and never away. */
internal fun BubbleLook.Border.widthPx(dp: Float): Int = floor(width * dp).toInt().coerceAtLeast(1)
