/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.RectF
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.primaryMetrics
import dev.glassworks.ui.Inter
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The text CSS of a `picture-elements` element's `style`, which HA sets inline on the element
 * (`create-styled-hui-element.ts`) and its text inherits. A key admission doesn't claim never gets here.
 */
internal class ElementTextStyle(ctx: VitroCardContext, style: JSONObject?) {
    /** Its font size, CSS px: a percentage is of the size around the element. */
    val size: Float = fontSize(style?.text("font-size"), parentSize(ctx))
    val weight: Int = when (val v = style?.text("font-weight")?.trim()?.lowercase(Locale.ROOT)) {
        null, "normal" -> Inter.REGULAR
        "bold" -> Inter.BOLD
        else -> v.toIntOrNull() ?: Inter.REGULAR
    }
    val italic: Boolean = isItalic(style)
    val color: Int = HaStateColor.rawCssColor(ctx, style?.text("color")) ?: ctx.cardInk

    /** `direction`: true from right to left; null: the page's. It turns the text alone: `left` stays the left. */
    val rtl: Boolean? = style?.text("direction")?.trim()?.lowercase(Locale.ROOT)?.let { it == "rtl" }

    /**
     * `font-family`, null for the page's (`inherit` or unset). With none of its names on the device, Gecko draws the
     * page language's own generic: on Android sans-serif, but serif for the scripts it sets nothing else for
     * (`font.default.*` in all.js).
     */
    val family: String? = resolveFamily(style?.text("font-family"))
    val shadow: TextShadow? = TextShadow.parse(style?.text("text-shadow"), color)

    companion object {
        private val PERCENT = Regex("""^[\u0020\t\n\r\f]*([0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+)%[\u0020\t\n\r\f]*$""")

        /** Whether CSS `font-style` asks for an italic or oblique face (#3994). */
        fun isItalic(style: JSONObject?): Boolean = when (style?.text("font-style")?.trim()?.lowercase(Locale.ROOT)) {
            "italic", "oblique" -> true
            else -> false
        }

        /** Resolves CSS `font-family` (`inherit` or blank -> null), appending `, serif` on [SERIF_PAGES]. */
        fun resolveFamily(raw: String?): String? {
            val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (t.equals("inherit", ignoreCase = true)) return null
            return if (HaLocale.current.language.substringBefore('-') in SERIF_PAGES) "$t, serif" else t
        }

        fun fontSize(css: String?, parent: Float): Float =
            PERCENT.matchEntire(css.orEmpty())?.let { it.groupValues[1].toFloat() / 100f * parent }
                ?: PictureElementsCardView.cssPx(css) ?: parent

        /** The size an element inherits, CSS px: the page's `--ha-font-size-m`, 14 px unless the theme says otherwise. */
        fun parentSize(ctx: VitroCardContext): Float {
            val vars = ctx.theme.vars
            val own = vars["ha-font-size-m"] ?: return PAGE_SIZE * ctx.theme.fontScale
            return MdCascade.length(MdCascade.resolveVars(own, emptyMap(), vars) ?: own, ROOT_SIZE, 0f) ?: PAGE_SIZE
        }

        /** Armenian, Bengali, Georgian, Gujarati, Hindi and its kin, Kannada, Khmer, Malayalam, Punjabi, Sinhala, Tamil, Telugu, Amharic. */
        private val SERIF_PAGES = setOf("hy", "bn", "ka", "gu", "hi", "mr", "ne", "kn", "km", "ml", "pa", "si", "ta", "te", "am")

        private const val PAGE_SIZE = 14f
        private const val ROOT_SIZE = 16f
    }
}

/** A text's CSS `text-shadow`, one of them: its offset and blur in CSS px. */
internal class TextShadow(val dx: Float, val dy: Float, val blur: Float, val color: Int) {
    /**
     * Android's own shadow for a blurred one, whose Gaussian is half the CSS blur radius (Android makes one of
     * 0.57735 times its radius and 0.5 px). A sharp one is drawn by [drawUnder]: Android has no shadow without blur.
     */
    fun on(view: TextView, dp: Float) {
        if (blur > 0f) view.setShadowLayer(((blur * dp / 2 - 0.5f) / 0.57735f).coerceAtLeast(0.1f), dx * dp, dy * dp, color)
    }

    /** A sharp shadow: the text itself in the shadow's color, moved. */
    fun drawUnder(canvas: Canvas, view: TextView, dp: Float) {
        val layout = view.layout?.takeIf { blur <= 0f && it.lineCount > 0 } ?: return
        val paint = view.paint
        val own = paint.color
        paint.color = color
        canvas.save()
        canvas.translate(view.totalPaddingLeft + dx * dp, view.baseline - layout.getLineBaseline(0) + dy * dp)
        layout.draw(canvas)
        canvas.restore()
        paint.color = own
    }

    /** Takes in what [box] and its shadow cover, device px. */
    fun grow(box: RectF, dp: Float) {
        val x = dx * dp
        val y = dy * dp
        val r = blur * dp
        box.union(box.left + x - r, box.top + y - r, box.right + x + r, box.bottom + y + r)
    }

    companion object {
        private val SHADOW = Regex(
            """^[\u0020\t\n\r\f]*(0|-?(?:[0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+)px)[\u0020\t\n\r\f]+(0|-?(?:[0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+)px)""" +
                """(?:[\u0020\t\n\r\f]+(0|(?:[0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+)px))?(?:[\u0020\t\n\r\f]+([a-zA-Z#][^;]*?))?[\u0020\t\n\r\f]*$""",
        )

        /** [css] as admission claims one: two offsets, a blur and a color, the text's own [color] without one. */
        fun parse(css: String?, color: Int): TextShadow? {
            val m = SHADOW.matchEntire(css ?: return null) ?: return null
            fun px(i: Int) = m.groupValues[i].removeSuffix("px").toFloatOrNull() ?: 0f
            val named = m.groupValues[4]
            // A color CSS doesn't know drops the whole declaration.
            val own = if (named.isEmpty() || named.equals("currentcolor", ignoreCase = true)) color else CssColors.parse(named) ?: return null
            return TextShadow(px(1), px(2), px(3), own)
        }
    }
}

/** A text view that may draw past its box, by its [shadow]. */
internal interface ShadowedText { val shadow: TextShadow? }

/** A state label's text: `div { padding: 8px; white-space: nowrap }` on HA's 1.6 line. */
@SuppressLint("ViewConstructor")
internal class ElementLabel(ctx: VitroCardContext, style: ElementTextStyle) : TextView(ctx.context), ShadowedText {
    private val dp = ctx.dp
    private val lineHeightPx = style.size * LINE * dp
    val naturalHeightPx = lineHeightPx + 16f * dp
    override val shadow = style.shadow

    init {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, style.size)
        setTextColor(style.color)
        cssTypeface = VitroFonts.typeface(ctx.context, style.weight, style.size, italic = style.italic, fontFamily = style.family)
        includeFontPadding = false
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f))
        minHeight = naturalHeightPx.roundToInt()
        shadow?.on(this, dp)
    }

    /** Snap the baseline from the same origin as the box. The label starts at zero within its state-label host. */
    fun alignLine(fraction: Float) {
        val metrics = paint.primaryMetrics()
        val above = CssLineBoxSpan.geckoAbove(-metrics.ascent, metrics.descent, textSize, lineHeightPx, typeface) + 8f * dp
        val shift = ExactOrigin.snap(fraction, above.toDouble()) - above.roundToInt()
        offsetTopAndBottom(shift - top)
    }

    override fun onDraw(canvas: Canvas) {
        shadow?.drawUnder(canvas, this, dp)
        super.onDraw(canvas)
    }

    companion object {
        /** `--ha-line-height-normal`. */
        const val LINE = 1.6f
    }
}

/** An element's `opacity`, times its `filter: opacity(…)` (#3335, #3993). Null when it sets neither: its view keeps the alpha it has. */
internal fun elementAlpha(style: JSONObject?): Float? {
    // `toFloatOrNull` takes the spaces around it, as CSS does (" 0.25 ").
    val own = style?.text("opacity")?.toFloatOrNull()?.coerceIn(0f, 1f)
    val m = FILTER_OPACITY.matchEntire(style?.text("filter").orEmpty()) ?: return own
    val by = (m.groupValues[1].toFloatOrNull() ?: 1f) / if (m.groupValues[2].isEmpty()) 1f else 100f
    return (own ?: 1f) * by.coerceIn(0f, 1f)
}

private val FILTER_OPACITY = Regex("""^[\u0020\t\n\r\f]*opacity\([\u0020\t\n\r\f]*([0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+)(%?)[\u0020\t\n\r\f]*\)[\u0020\t\n\r\f]*$""")

/** An element's `z-index`; `auto` is drawn with the zeros. */
internal fun elementLayer(style: JSONObject?): Int = style?.text("z-index")?.trim()?.toIntOrNull() ?: 0
