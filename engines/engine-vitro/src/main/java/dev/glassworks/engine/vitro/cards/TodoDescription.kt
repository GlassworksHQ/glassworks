/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import kotlin.math.roundToInt

/** One paragraph, heading, list item ([bulleted], [checkboxed]), table or GitHub alert ([alertType]) of a description's Markdown, [gapCss] under the one before it. */
internal class TodoTextBlock(
    val text: CharSequence,
    val gapCss: Float,
    val bulleted: Boolean = false,
    val alertType: String? = null,
    val checkboxed: Boolean = false,
    val table: MdNode? = null,
)

/**
 * A to-do item's description as HA draws it: `ha-markdown-element` in `.description`, cut at three lines. Its text parts
 * are drawn: paragraphs, headings (bold, at the description's size), lists, quotes and code, with bold, italic, struck
 * out and linked words. The Markdown renderer draws tables and pictures. Rules are left out.
 */
internal class TodoMarkdown(private val ctx: VitroCardContext) {
    private val blocks = ArrayList<TodoTextBlock>()
    private var sb = SpannableStringBuilder()

    /** The margins between the last block and the next, collapsed as CSS's are. */
    private var gap = 0f
    private var hasCheckbox = false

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
        if (sb.isEmpty()) { hasCheckbox = false; return }
        if (indent > 0) span(TodoMarkerSpan((indent * INDENT_CSS * ctx.dp).roundToInt(), marker, ctx.theme.secondaryTextColor), 0)
        blocks += TodoTextBlock(sb, gap, marker == BULLET, checkboxed = hasCheckbox)
        gap = 0f
        hasCheckbox = false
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
            "blockquote" -> {
                end()
                val alert = gitHubAlert(c)
                if (alert != null) {
                    val (alertType, content) = alert
                    blocks += TodoTextBlock(content, gap, alertType = alertType)
                    gap = 0f
                } else {
                    margin(MARGIN_CSS); block(c, indent + 1, null); margin(MARGIN_CSS)
                }
            }
            "ul", "ol" -> {
                end()
                if (indent == 0) margin(MARGIN_CSS)
                var n = c.attrs["start"]?.toIntOrNull() ?: 1
                for (li in c.elementChildren()) if (li.tag == "li") block(li, indent + 1, if (c.tag == "ol") "${n++}." else BULLET)
                if (indent == 0) margin(MARGIN_CSS)
            }
            "table" -> {
                end()
                blocks += TodoTextBlock("", gap, table = c)
                gap = 0f
            }
            "hr" -> end()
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
            c.tag == "input" && c.attrs["type"]?.equals("checkbox", ignoreCase = true) == true -> {
                // Use U+FEFF so GeckoWrap keeps it as an inline object while VitroDump strips it; TalkBack reads MdCheckboxSpan.describe.
                sb.append('\uFEFF')
                span(MdCheckboxSpan("checked" in c.attrs, ctx.dp, ctx.theme.dark), from)
                hasCheckbox = true
            }
            c.tag == "img" -> {
                // Cache only the sanitized node. Two rows with the same description need their own spans and loads.
                if (c.attrs["src"].isNullOrBlank()) sb.append(c.attrs["alt"].orEmpty())
                else { sb.append('\uFFFC'); span(c, from) }
            }
            c.tag == "input" || c.tag == "svg" -> Unit
            else -> {
                inline(c, bold || c.tag == "b" || c.tag == "strong", italic || c.tag == "i" || c.tag == "em")
                when (c.tag) {
                    "del", "s" -> span(StrikethroughSpan(), from)
                    "code" -> span(TypefaceSpan("monospace"), from)
                    "a" -> c.attrs["href"]?.trim()?.takeIf { it.isNotEmpty() }?.let { href ->
                        ctx.markdownPath(href)?.let { span(ctx.markdownLink(it), from) }
                        span(ForegroundColorSpan(ctx.theme.color("primary-color")), from)
                        span(UnderlineSpan(), from)
                    }
                }
            }
        }
    }

    /**
     * `ha-markdown-element.ts`'s `_gitHubMarkdownAlerts`: rewrites a `<blockquote>` whose first element child starts
     * with `[!NOTE|TIP|IMPORTANT|WARNING|CAUTION]` into an `ha-alert` of the mapped type, stripping the marker line.
     * On single-line `> [!NOTE] Hello`, HA's regex drops the whole paragraph (empty alert) whereas we keep `"Hello"`
     * (documented in `docs/vitro-differences.md`).
     */
    private fun gitHubAlert(quote: MdNode): Pair<String, CharSequence>? {
        val firstElem = quote.elementChildren().firstOrNull() ?: return null
        val firstNode = firstElem.children.firstOrNull()?.takeIf { it.isText } ?: return null
        val (alertType, marker) = MarkdownAlerts.marker(firstNode.text) ?: return null
        val saved = sb
        val savedHasCheckbox = hasCheckbox
        sb = SpannableStringBuilder()
        hasCheckbox = false
        var firstChild = true
        fun appendLineBreak() {
            while (sb.isNotEmpty() && sb.last() == ' ') sb.delete(sb.length - 1, sb.length)
            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
        }
        fun appendAlertBlock(node: MdNode) {
            when (node.tag) {
                "ul", "ol" -> {
                    var n = node.attrs["start"]?.toIntOrNull() ?: 1
                    for (li in node.elementChildren()) if (li.tag == "li") {
                        appendLineBreak()
                        sb.append(if (node.tag == "ol") "${n++}. " else "$BULLET ")
                        for (c in li.children) {
                            if (c.tag == "p" || c.tag == "div") {
                                for (p in c.children) inlineNode(p, bold = false, italic = false)
                            } else if (c.tag == "ul" || c.tag == "ol") {
                                appendAlertBlock(c)
                            } else {
                                inlineNode(c, bold = false, italic = false)
                            }
                        }
                    }
                }
                "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    appendLineBreak()
                    inline(node, bold = true)
                }
                "pre" -> {
                    appendLineBreak()
                    val from = sb.length
                    sb.append(node.textContent().trimEnd('\n'))
                    span(TypefaceSpan("monospace"), from)
                }
                "blockquote" -> {
                    for (c in node.children) if (!c.isText || c.text.isNotBlank()) appendAlertBlock(c)
                }
                else -> {
                    if (!firstChild) appendLineBreak()
                    val nodes = if (node.isText) listOf(node) else node.children
                    for (n in nodes) {
                        if (firstChild && n === firstNode) {
                            firstChild = false
                            val rest = if (n.text.contains('\n')) n.text.substringAfter('\n') else n.text.removeRange(marker)
                            if (rest.isNotBlank()) inlineNode(MdNode(MdNode.TEXT, text = rest), bold = false, italic = false)
                            continue
                        }
                        firstChild = false
                        inlineNode(n, bold = false, italic = false)
                    }
                }
            }
        }
        for (child in quote.children) {
            if (child.isText && child.text.isBlank()) continue
            appendAlertBlock(child)
        }
        while (sb.isNotEmpty() && (sb.last() == ' ' || sb.last() == '\n')) sb.delete(sb.length - 1, sb.length)
        val out = sb
        sb = saved
        hasCheckbox = savedHasCheckbox
        return alertType to out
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
            // A rule (`---`), or an empty list (`-`).
            if (t.all { it == '-' || it == ' ' }) return false
            if (t.startsWith("- ") || "://" in t || "www." in t) return false
            val digits = t.takeWhile { it in '0'..'9' }.length
            return digits == 0 || t.getOrNull(digits) !in setOf('.', ')')
        }
    }
}

private const val BULLET = "•"

// The to-do card uses ha-markdown-element directly, without ha-markdown's padded cells and borders.
private val descriptionSheets by lazy {
    val description = MdSheet.parse(
        """
        a { color: var(--primary-color) }
        p { margin: 0 }
        """.trimIndent(),
    )
    listOf(MdCascade.UA to 0, description to 2)
}

internal fun VitroCardContext.descriptionStyle(node: MdNode, size: Float, line: Float) {
    val parent = MdStyle().apply {
        fontSize = size / dp
        lineHeight = line / dp
        lineHeightFactor = line / size
        color = theme.secondaryTextColor
    }
    MdCascade.apply(node, parent, descriptionSheets, theme.vars, pageRtl())
}

internal val TextView.hasInlineImages: Boolean get() = tag == MarkdownRenderer.IMAGE_TAG

/** Replace the cached image markers with view-owned spans, keeping links and list markers around them. */
internal fun TextView.bindTodoImages(ctx: VitroCardContext, body: CharSequence, line: Float, above: Float): Boolean {
    if (body !is Spanned) return false
    val nodes = body.getSpans(0, body.length, MdNode::class.java)
    if (nodes.isEmpty()) return false
    val renderer = MarkdownRenderer(ctx)
    val text = SpannableStringBuilder(body)
    val spoken = SpannableStringBuilder(body)
    val runs = ArrayList<CssLineBoxSpan.Run>()
    val images = ArrayList<MdImageSpan>()
    for (node in nodes.sortedBy { body.getSpanStart(it) }) {
        val start = text.getSpanStart(node)
        text.removeSpan(node)
        spoken.replace(spoken.getSpanStart(node), spoken.getSpanEnd(node), node.attrs["alt"].orEmpty())
        ctx.descriptionStyle(node, textSize, line)
        val image = renderer.imageSpan(node, start, runs, 1f)
        if (image == null) text.replace(start, start + 1, node.attrs["alt"].orEmpty())
        else {
            text.setSpan(image, start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            images += image
        }
    }
    val strut = CssLineBoxSpan.Run(0, 0, above, line - above)
    text.setSpan(CssLineBoxSpan(runs, strut, cumulative = true, snapsBaselines = true), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    this.text = text
    renderer.attachImages(this, images)
    // A picture can be the whole description. Announce its alt text in place of the object marker.
    contentDescription = MdCheckboxSpan.describe(spoken) ?: spoken.toString()
    return true
}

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
 * Disabled inline checkbox drawn for a GFM task list item (`- [ ]` / `- [x]`) in Markdown cards and to-do descriptions (#3773).
 * Gecko centers a whole-pixel square in the 14 CSS px control (Theme::CheckBoxRadioRect).
 * Its baseline is the bottom content edge, one CSS px above the bottom border (nsCheckboxRadioFrame).
 */
internal class MdCheckboxSpan(
    val checked: Boolean, private val dp: Float, private val dark: Boolean,
    // To-do uses ha-markdown-element directly, retaining forms.css's 4px start and 3px end margins.
    private val leftCss: Float = if (pageRtl()) 3f else 4f,
    private val rightCss: Float = if (pageRtl()) 4f else 3f,
) : ReplacementSpan() {
    private val boxRect = RectF()
    private val checkPath = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        ((leftCss + SIZE + rightCss) * dp).roundToInt()

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        // Gecko snaps the control edges before centering the square inside them.
        val startX = (x + leftCss * dp).roundToInt()
        val endX = (x + (leftCss + SIZE) * dp).roundToInt()
        val startY = (y - (SIZE - BORDER) * dp).roundToInt()
        val endY = (y + BORDER * dp).roundToInt()
        val boxPx = minOf(endX - startX, endY - startY).toFloat()
        val left = (startX + endX - boxPx) / 2
        val boxTop = (startY + endY - boxPx) / 2
        boxRect.set(left, boxTop, left + boxPx, boxTop + boxPx)
        val r = 4f * dp
        if (checked) {
            fill.color = if (dark) 0xFF363638.toInt() else 0xFF9E9E9E.toInt()
            canvas.drawRoundRect(boxRect, r, r, fill)
            stroke.color = if (dark) 0xFF868687.toInt() else Color.WHITE
            stroke.strokeWidth = 1.8f * dp
            checkPath.reset()
            checkPath.moveTo(left + boxPx * 0.24f, boxTop + boxPx * 0.52f)
            checkPath.lineTo(left + boxPx * 0.43f, boxTop + boxPx * 0.72f)
            checkPath.lineTo(left + boxPx * 0.78f, boxTop + boxPx * 0.30f)
            canvas.drawPath(checkPath, stroke)
        } else {
            fill.color = if (dark) 0xFF222128.toInt() else 0xFFEEEEEE.toInt()
            canvas.drawRoundRect(boxRect, r, r, fill)
            stroke.color = if (dark) 0xFF37373B.toInt() else 0xFFB0B0B0.toInt()
            stroke.strokeWidth = (BORDER * dp).toInt().coerceAtLeast(1).toFloat()
            val inset = stroke.strokeWidth / 2
            boxRect.inset(inset, inset)
            canvas.drawRoundRect(boxRect, r - inset, r - inset, stroke)
        }
    }

    companion object {
        const val SIZE = 14f
        const val BORDER = 1f

        /** Localized TalkBack description announcing each drawn checkbox's checked state, or null when none are present. */
        fun describe(text: CharSequence): String? {
            val sp = text as? Spanned ?: return null
            val spans = sp.getSpans(0, sp.length, MdCheckboxSpan::class.java)
            if (spans.isEmpty()) return null
            val ordered = spans.sortedBy { sp.getSpanStart(it) }
            val out = StringBuilder(sp.length + ordered.size * 12)
            var cursor = 0
            for (span in ordered) {
                val s = sp.getSpanStart(span)
                val e = sp.getSpanEnd(span)
                if (s > cursor) out.append(sp, cursor, s)
                val label = HaText.ui(
                    if (span.checked) "ui.panel.lovelace.cards.todo-list.checked_items"
                    else "ui.panel.lovelace.cards.todo-list.unchecked_items",
                )
                out.append(label).append(": ")
                cursor = e
            }
            if (cursor < sp.length) out.append(sp, cursor, sp.length)
            return out.toString().replace("\uFEFF", "").replace(Regex(" {2,}"), " ").trim()
        }
    }
}

/**
 * A description on screen: a view per block, three lines among them (`-webkit-line-clamp: 3`), the third ending in "…" when
 * more follows. [lineCss] is a line's height, and [bulletCss] what a bullet adds over an item's first line: GeckoView's
 * bullet font reaches higher there than the text's ([MdListSymbol.markerRun]). GitHub alerts (`ha-alert`) are flex
 * containers, so they show unclipped while text lines remain and hide once three text lines precede them.
 * Tables have their own formatting context. Gecko still shows a table after a third complete line.
 */
internal class TodoDescription(
    allBlocks: List<TodoTextBlock>,
    private val lastGapCss: Float,
    private val lineCss: Float,
    private val bulletCss: Float,
    private val dp: Float,
    make: () -> TodoText,
    makeTable: (MdNode) -> View,
    makeAlert: (String, CharSequence) -> HaAlert,
) {
    private val totalBlocks = allBlocks.size
    private val blocks: List<TodoTextBlock> = buildList {
        var textBlocks = 0
        for (b in allBlocks) {
            if (size >= MAX_BLOCKS || textBlocks >= MAX_LINES && b.table == null) break
            add(b)
            if (b.alertType == null && b.table == null) textBlocks++
        }
    }

    /** Text and inline images, table grids, and GitHub alerts in source order. */
    val views: List<View> = blocks.map { b ->
        val alert = b.alertType
        if (b.table != null) {
            makeTable(b.table)
        } else if (alert != null) {
            makeAlert(alert, b.text)
        } else {
            make().apply {
                clampLines = MAX_LINES
                text = b.text
                val spans = (b.text as? Spanned)?.getSpans(0, b.text.length, MdLinkSpan::class.java)
                // A tap on a link's own words opens it; any other is the row's.
                if (!spans.isNullOrEmpty()) setOnTouchListener(MdLinkSpan.Touch())
            }
        }
    }

    fun gapCss(i: Int): Float =
        blocks[i].gapCss + (if (blocks[i].bulleted) bulletCss else 0f) + (if (blocks[i].checkboxed) CHECKBOX_EXTRA_CSS else 0f)

    val visible: List<Int> get() = views.indices.filter { views[it].visibility == View.VISIBLE }

    private fun linesOf(v: TodoText): Int = (v.layout?.lineCount ?: 1).coerceAtLeast(1)

    /** Everything under the summary but the due line, CSS px. */
    fun heightCss(scale: Float): Float = visible.sumOf { i ->
        val v = views[i]
        val h = if (v is TodoText && !v.hasInlineImages) {
            linesOf(v) * lineCss * scale
        } else {
            // A table, alert or loaded picture can be taller than the first pass allowed for this row.
            if (v.measuredWidth > 0) {
                v.measure(
                    View.MeasureSpec.makeMeasureSpec(v.measuredWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
            }
            MdStack.exactOf(v).toFloat() / dp
        }
        (h + gapCss(i)).toDouble()
    }.toFloat() + bottomCss

    /** The last block's own margin, inside the box when nothing is cut. */
    val bottomCss: Float get() = if (visible.size == totalBlocks && (views.lastOrNull() as? TodoText)?.isCut != true) lastGapCss else 0f

    /** Every block whole again, before a measure at another width. */
    fun reset() = views.forEach { v ->
        v.visibility = View.VISIBLE
        if (v is TodoText) {
            v.clampLines = MAX_LINES
            v.moreFollows = false
        }
    }

    /**
     * Shares the three lines out by the lines the blocks took. True when a view changed: its layout is from before, so the
     * row is measured again.
     */
    fun clamp(): Boolean {
        var left = MAX_LINES
        var changed = false
        for ((i, v) in views.withIndex()) {
            if (left == 0 && blocks[i].table == null) {
                if (v.visibility != View.GONE) { v.visibility = View.GONE; changed = true }
                continue
            }
            if (v.visibility == View.GONE) { v.visibility = View.VISIBLE; changed = true }
            if (v is TodoText) {
                if (v.clampLines != left) { v.clampLines = left; changed = true }
                left = (left - linesOf(v)).coerceAtLeast(0)
                val more = left == 0 && i < totalBlocks - 1 && blocks.getOrNull(i + 1)?.table == null
                if (v.moreFollows != more) { v.moreFollows = more; changed = true }
            }
        }
        return changed
    }

    private companion object {
        const val MAX_LINES = 3
        const val MAX_BLOCKS = 12
        /** Extra vertical room GeckoView's 14 px disabled checkbox + 3 px top/bottom margin adds to a 12 px task line. */
        const val CHECKBOX_EXTRA_CSS = 1.82f
    }
}
