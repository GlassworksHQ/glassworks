/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.widget.TextView
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter

/** A fallback face can lose the requested weight, especially on Android 6–8. Keep the
 * CSS request so the incoming font gets the original weight, style and family. */
internal class PageFont private constructor(val weight: Int, val italic: Boolean, val family: String?) {
    fun face(ctx: VitroCardContext, size: Float): Typeface =
        VitroFonts.typeface(ctx.context, weight, size, italic, family)

    companion object {
        private val regular = PageFont(Inter.REGULAR, false, null)
        private val medium = PageFont(Inter.MEDIUM, false, null)
        private val bold = PageFont(Inter.BOLD, false, null)

        fun of(weight: Int, italic: Boolean = false, family: String? = null): PageFont = when {
            italic || family != null -> PageFont(weight, italic, family)
            weight == Inter.REGULAR -> regular
            weight == Inter.MEDIUM -> medium
            weight == Inter.BOLD -> bold
            else -> PageFont(weight, false, null)
        }
    }
}

/** Optical sizing follows the used CSS size, including any scaling, on both passes. */
internal fun TextView.pageFont(ctx: VitroCardContext, weight: Int, italic: Boolean = false, family: String? = null) {
    val font = PageFont.of(weight, italic, family)
    useFont(ctx, font)
}

/** A changed size can select another optical variant, including on the very first bind. */
internal fun TextView.pageTextSize(ctx: VitroCardContext, css: Float) {
    val px = css * ctx.theme.fontScale * ctx.dp
    if (textSize == px) return
    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
    (getTag(R.id.vitro_page_font) as? PageFont)?.let { useFont(ctx, it) }
}

private fun TextView.useFont(ctx: VitroCardContext, font: PageFont) {
    cssTypeface = font.face(ctx, textSize / ctx.dp)
    setTag(R.id.vitro_page_font, font)
}

/** A run can have a different family and optical size from the surrounding text. */
class MdTypefaceSpan private constructor(
    val face: Typeface,
    private val font: PageFont?,
    internal val size: Float,
) : MetricAffectingSpan() {
    constructor(face: Typeface) : this(face, null, 0f)
    internal constructor(ctx: VitroCardContext, font: PageFont, css: Float) : this(font.face(ctx, css), font, css)

    internal fun refreshed(ctx: VitroCardContext): MdTypefaceSpan? {
        val request = font ?: return null
        val next = request.face(ctx, size)
        return if (next === face) null else MdTypefaceSpan(next, request, size)
    }

    override fun updateDrawState(tp: TextPaint) { tp.typeface = face }
    override fun updateMeasureState(textPaint: TextPaint) { textPaint.typeface = face }
}

internal fun TextView.refreshPageFont(ctx: VitroCardContext) {
    val font = getTag(R.id.vitro_page_font) as? PageFont
    if (font != null) useFont(ctx, font)
    val original = text as? Spanned ?: return
    var edited: Spannable? = null
    for (span in original.getSpans(0, original.length, MdTypefaceSpan::class.java)) {
        val next = span.refreshed(ctx) ?: continue
        val start = original.getSpanStart(span)
        val end = original.getSpanEnd(span)
        val flags = original.getSpanFlags(span)
        val target = edited ?: (original as? Spannable ?: SpannableString(original)).also { edited = it }
        target.removeSpan(span)
        target.setSpan(next, start, end, flags)
    }
    val current = edited ?: original
    for (box in current.getSpans(0, current.length, CssLineBoxSpan::class.java)) box.refresh(current, paint, ctx.dp)
    if (edited != null && edited !== original) text = edited
}
