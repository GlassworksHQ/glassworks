/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StrikethroughSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.ui.Inter
import kotlin.math.roundToInt

/** One paragraph, heading or list item ([bulleted]) of a description's Markdown, [gapCss] under the one before it. */
internal class TodoTextBlock(val text: CharSequence, val gapCss: Float, val bulleted: Boolean = false)

/**
 * A to-do item's description as HA draws it: `ha-markdown-element` in `.description`, cut at three lines. Its text parts
 * are drawn: paragraphs, headings (bold, at the description's size), lists, quotes and code, with bold, italic, struck
 * out and linked words. Tables, pictures and rules are left out.
 */
internal class TodoMarkdown(private val ctx: VitroCardContext) {
    private val blocks = ArrayList<TodoTextBlock>()
    private var sb = SpannableStringBuilder()

    /** The margins between the last block and the next, collapsed as CSS's are. */
    private var gap = 0f

    /** The blocks of [whole], and the margin under the last. */
    fun blocks(whole: String): Pair<List<TodoTextBlock>, Float> {
        // Three lines show: a page pasted into a description isn't parsed and laid out for them.
        val markdown = whole.take(MAX_CHARS)
        if (isPlain(markdown)) return listOf(TodoTextBlock(markdown.trim(), 0f)) to 0f
        block(MdHtml.fromMarkdown(markdown, breaks = false), 0, null)
        flush(0, null)
        return blocks to if (blocks.isEmpty()) 0f else gap
    }

    private fun margin(css: Float) { gap = maxOf(gap, css) }

    private fun flush(indent: Int, marker: String?) {
        while (sb.isNotEmpty() && sb.last() == ' ') sb.delete(sb.length - 1, sb.length)
        if (sb.isEmpty()) return
        if (indent > 0) span(TodoMarkerSpan((indent * INDENT_CSS * ctx.dp).roundToInt(), marker, ctx.theme.secondaryTextColor), 0)
        blocks += TodoTextBlock(sb, gap, marker == BULLET)
        gap = 0f
        sb = SpannableStringBuilder()
    }

    private fun span(what: Any, from: Int) {
        if (sb.length > from) sb.setSpan(what, from, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** [node]'s children, [indent] levels in; the first block in a list item has its [marker]. */
    private fun block(node: MdNode, indent: Int, marker: String?) {
        var mark = marker
        fun end() { if (sb.isNotEmpty()) { flush(indent, mark); mark = null } }
        for (c in node.children) when (c.tag) {
            "p", "div" -> { end(); block(c, indent, mark); if (c.textContent().isNotBlank()) mark = null }
            "h1", "h2", "h3", "h4", "h5", "h6" -> { end(); inline(c, bold = true); end() }
            "pre" -> { end(); sb.append(c.textContent().trimEnd('\n')); span(TypefaceSpan("monospace"), 0); end() }
            "blockquote" -> { end(); margin(MARGIN_CSS); block(c, indent + 1, null); margin(MARGIN_CSS) }
            "ul", "ol" -> {
                end()
                if (indent == 0) margin(MARGIN_CSS)
                var n = c.attrs["start"]?.toIntOrNull() ?: 1
                for (li in c.elementChildren()) if (li.tag == "li") block(li, indent + 1, if (c.tag == "ol") "${n++}." else BULLET)
                if (indent == 0) margin(MARGIN_CSS)
            }
            "table", "hr" -> end()
            else -> inlineNode(c, bold = false, italic = false)
        }
        end()
    }

    private fun inline(node: MdNode, bold: Boolean = false, italic: Boolean = false) = node.children.forEach { inlineNode(it, bold, italic) }

    private fun inlineNode(c: MdNode, bold: Boolean, italic: Boolean) {
        val from = sb.length
        when {
            c.isText -> {
                for (ch in c.text) {
                    val space = ch == ' ' || ch == '\n' || ch == '\t'
                    if (!space) sb.append(ch) else if (sb.isNotEmpty() && sb.last() != ' ' && sb.last() != '\n') sb.append(' ')
                }
                if (bold || italic) span(MdTypefaceSpan(VitroFonts.typeface(ctx.context, if (bold) Inter.BOLD else Inter.REGULAR, SIZE_CSS, italic)), from)
            }
            c.tag == "br" -> sb.append('\n')
            c.tag == "img" || c.tag == "input" || c.tag == "svg" -> Unit
            else -> {
                inline(c, bold || c.tag == "b" || c.tag == "strong", italic || c.tag == "i" || c.tag == "em")
                when (c.tag) {
                    "del", "s" -> span(StrikethroughSpan(), from)
                    "code" -> span(TypefaceSpan("monospace"), from)
                    "a" -> c.attrs["href"]?.trim()?.takeIf { it.isNotEmpty() }?.let { href ->
                        // As in the Markdown card, only a page of this Home Assistant opens: a panel has no browser.
                        if (href.startsWith("/") && !href.startsWith("//")) span(MdLinkSpan(href, ctx.navigate), from)
                        span(ForegroundColorSpan(ctx.theme.color("primary-color")), from)
                        span(UnderlineSpan(), from)
                    }
                }
            }
        }
    }

    companion object {
        private const val SIZE_CSS = 12f

        /** The most of a description that's read, far past what three lines hold. */
        const val MAX_CHARS = 4_000

        /** A list's and a quote's `margin-block: 1em`, and their 40 px of indent, by the browser's own style. */
        private const val MARGIN_CSS = 12f
        private const val INDENT_CSS = 40f

        /** Whether [s] reads the same as Markdown: one line, none of its marks and nothing it would link. */
        fun isPlain(s: String): Boolean {
            if (s.any { it in "*_[]<>#`~|&\\\n@+=" }) return false
            val t = s.trimStart()
            if (t.startsWith("- ") || "://" in t || "www." in t) return false
            val digits = t.takeWhile { it in '0'..'9' }.length
            return digits == 0 || t.getOrNull(digits) !in setOf('.', ')')
        }
    }
}

private const val BULLET = "•"

/** A list item's or a quote's indent, with the item's bullet or number before its first line, on either side. */
private class TodoMarkerSpan(private val margin: Int, private val marker: String?, private val color: Int) : LeadingMarginSpan {
    override fun getLeadingMargin(first: Boolean): Int = margin

    override fun drawLeadingMargin(
        c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
        text: CharSequence?, start: Int, end: Int, first: Boolean, layout: Layout?,
    ) {
        if (marker == null || start != 0) return
        val before = p.color
        p.color = color
        val em = p.textSize
        val edge = if (dir > 0) x + margin else x - margin
        if (marker == BULLET) {
            // GeckoView's disc, from its own bullet font ([MdListSymbol]).
            c.drawCircle(edge - dir * 0.681f * em, baseline - 0.297f * em, 0.167f * em, p)
        } else {
            // A number ends a space before its text.
            c.drawText(marker, edge - dir * 0.4f * em - if (dir > 0) p.measureText(marker) else 0f, baseline.toFloat(), p)
        }
        p.color = before
    }
}

/**
 * A description on screen: a view per block, three lines among them (`-webkit-line-clamp: 3`), the third ending in "…" when
 * more follows. [lineCss] is a line's height, and [bulletCss] what a bullet adds over an item's first line: GeckoView's
 * bullet font reaches higher there than the text's ([MdListSymbol.markerRun]).
 */
internal class TodoDescription(private val blocks: List<TodoTextBlock>, private val lastGapCss: Float, private val lineCss: Float, private val bulletCss: Float, make: () -> TodoText) {
    /** The views, at most three: every block has a line. */
    val views: List<TodoText> = blocks.take(MAX_LINES).map { b ->
        make().apply {
            clampLines = MAX_LINES
            text = b.text
            val spans = (b.text as? Spanned)?.getSpans(0, b.text.length, MdLinkSpan::class.java)
            // A tap on a link's own words opens it; any other is the row's.
            if (!spans.isNullOrEmpty()) setOnTouchListener(MdLinkSpan.Touch())
        }
    }

    fun gapCss(i: Int): Float = blocks[i].gapCss + if (blocks[i].bulleted) bulletCss else 0f

    val visible: List<Int> get() = views.indices.filter { views[it].visibility == View.VISIBLE }

    private fun linesOf(i: Int): Int = (views[i].layout?.lineCount ?: 1).coerceAtLeast(1)

    /** Everything under the summary but the due line, CSS px. */
    fun heightCss(scale: Float): Float = visible.sumOf { (linesOf(it) * lineCss * scale + gapCss(it)).toDouble() }.toFloat() + bottomCss

    /** The last block's own margin, inside the box when nothing is cut. */
    val bottomCss: Float get() = if (visible.size == blocks.size && views.lastOrNull()?.isCut != true) lastGapCss else 0f

    /** Every block whole again, before a measure at another width. */
    fun reset() = views.forEach {
        it.visibility = View.VISIBLE
        it.clampLines = MAX_LINES
        it.moreFollows = false
    }

    /**
     * Shares the three lines out by the lines the blocks took. True when a view changed: its layout is from before, so the
     * row is measured again.
     */
    fun clamp(): Boolean {
        var left = MAX_LINES
        var changed = false
        for ((i, v) in views.withIndex()) {
            if (left == 0) {
                if (v.visibility != View.GONE) { v.visibility = View.GONE; changed = true }
                continue
            }
            if (v.clampLines != left) { v.clampLines = left; changed = true }
            left = (left - linesOf(i)).coerceAtLeast(0)
            val more = left == 0 && i < blocks.lastIndex
            if (v.moreFollows != more) { v.moreFollows = more; changed = true }
        }
        return changed
    }

    private companion object {
        const val MAX_LINES = 3
    }
}
