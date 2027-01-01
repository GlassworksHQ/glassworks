/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.text.TextPaint
import android.text.method.TransformationMethod
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.compat.AttributeValues
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoUnderline
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import dev.glassworks.engine.vitro.ui.UnderlinesAll
import kotlin.math.ceil

/**
 * `ha-attribute-value`'s `<a>` for an address: its text underlined, in the browser's own link color. It's a look alone: the
 * card's or row's action handler cancels the browser's click (action-handler-directive.ts, `preventDefault`), so a tap on
 * it runs the card's tap action.
 */
internal object AttributeLink {
    /**
     * GeckoView's link color (`browser.anchor_color` and its `.dark`, StaticPrefList.yaml) for the page's color scheme,
     * which HA sets with its theme (themes-mixin.ts): dark with a dark one, else light. (HA leaves a light theme without
     * modes of its own to the browser; this takes it as light.)
     */
    fun color(dark: Boolean): Int = if (dark) 0xFF00CADB.toInt() else 0xFF0000EE.toInt()

    /** Breaks [view]'s address into lines of [width] px, or puts it back on one line (0). */
    fun wrap(view: GeckoUnderlineText, width: Int) {
        val now = view.transformationMethod as? LineBreaks
        val text = view.text.toString()
        val lines = if (width > 0 && view.underlineAll) broken(text, width) { a, b -> view.paint.measureText(text, a, b) } else text
        view.widestLine = if (lines == text) 0 else lines.split('\n').maxOf { ceil(view.paint.measureText(it)).toInt() }
        if (lines == text) { if (now != null) view.transformationMethod = null }
        else if (now?.of != text || now.lines != lines) view.transformationMethod = LineBreaks(text, lines)
    }

    /**
     * [text] with a line break wherever the next piece, up to a slash, a hyphen or a "?" GeckoView breaks after, no longer fits
     * [width]: the pieces the row's own width was worked out from ([RowTextWidth.widestRun]).
     */
    internal fun broken(text: String, width: Int, measure: (Int, Int) -> Float): String {
        val out = StringBuilder()
        var line = 0
        var fits = 0
        val between = RowTextWidth.betweenChars(text)
        for (end in 1..text.length) {
            if (end < text.length && !EntityRowView.breaksAfterSlash(text, end - 1) && end !in between) continue
            if (fits > line && measure(line, end) > width) {
                out.append(text, line, fits).append('\n')
                line = fits
            }
            fits = end
        }
        return out.append(text, line, text.length).toString()
    }

    /** [view]'s text as a link, whatever it holds: a piece of a long address isn't one by itself. */
    fun link(view: TextView, theme: ResolvedTheme): TextView {
        (view as? LinkCutText)?.underlineAll = true
        view.setTextColor(color(theme.dark))
        return view
    }

    /** [view], a [LinkCutText] or [GeckoUnderlineText], drawn as a link while [value] is an address, else in the primary text color. */
    fun style(view: TextView, value: Any?, theme: ResolvedTheme, plain: Int = theme.primaryTextColor) {
        val link = AttributeValues.isLink(value)
        (view as? LinkCutText)?.underlineAll = link
        (view as? GeckoUnderlineText)?.underlineAll = link
        (view as? LinkCutText)?.plainColor = plain
        val color = if (link) color(theme.dark) else plain
        if (view.currentTextColor != color) view.setTextColor(color)
    }
}

/** Breaks a row's address as GeckoView does, after a slash ([EntityRowView.breaksAfterSlash]); Android breaks one before it. */
private class LineBreaks(val of: String, val lines: String) : TransformationMethod {
    override fun getTransformation(source: CharSequence?, view: View?): CharSequence? = if (source?.toString() == of) lines else source
    override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) = Unit
}

/** A cut line that can be underlined ([AttributeLink]). Its "…" is the box's, not the link's: in [plainColor], no line under it. */
internal class LinkCutText(context: Context) : GeckoCutText(context), UnderlinesAll {
    var plainColor = 0
    override var underlineAll = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        if (!underlineAll) return super.onDraw(canvas)
        val x = markerX()
        canvas.save()
        if (x != null) canvas.clipRect(-BIG, -BIG, x, BIG)
        super.onDraw(canvas)
        GeckoUnderline.draw(this, canvas)
        canvas.restore()
        if (x != null) canvas.drawText(ELLIPSIS, x, (baseline + lineBoxShiftPx).toFloat(), marker.apply { set(paint); letterSpacing = 0f; color = plainColor })
    }

    private val marker = TextPaint()

    /** Where the cut line's "…" starts, Android's own or one [GeckoCutText] wrote, or null for a line that isn't cut. */
    private fun markerX(): Float? {
        val l = layout?.takeIf { it.lineCount == 1 } ?: return null
        val at = if (l.getEllipsisCount(0) > 0) l.getEllipsisStart(0) else l.text.length - 1
        val cut = l.getEllipsisCount(0) > 0 || at >= 0 && l.text[at] == ELLIPSIS[0] && !text.endsWith(ELLIPSIS)
        return if (cut) compoundPaddingLeft + textOriginPx + l.getPrimaryHorizontal(at) else null
    }

    private companion object {
        const val ELLIPSIS = "…"
        const val BIG = 1e5f
    }
}
