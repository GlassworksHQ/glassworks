/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.followPageParagraph
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import kotlin.math.roundToInt

/** HA's `TodoListEntityFeature`, of what the card shows. */
internal object TodoFeature {
    const val CREATE = 1
    const val DELETE = 2
    const val UPDATE = 4
    const val MOVE = 8
}

/** What the rows read from their card now, and what their taps do. */
internal interface TodoRowHost {
    val features: Int
    val unavailable: Boolean
    fun toggle(item: TodoItem)
    fun edit(item: TodoItem)
    fun delete(item: TodoItem)

    /** The rows have handles to drag them by ([TodoReorder]), or null while they don't. */
    val reorder: TodoReorder?
}

/**
 * The to-do list card's rows: HA 2026.12's `ha-list-item-option` ([modern]) or the `ha-check-list-item` before it. With
 * [toggles] (`item_tap_action: toggle`) a tap on the row checks it, else it opens the item.
 */
internal class TodoRows(private val ctx: VitroCardContext, private val modern: Boolean, private val toggles: Boolean, private val host: TodoRowHost) {
    /** hui-todo-list-card's `showDelete`: the list deletes items and can't change them. */
    private val deletes: Boolean get() = host.features and (TodoFeature.DELETE or TodoFeature.UPDATE) == TodoFeature.DELETE
    private val primarySize = if (modern) ctx.pageSize(PageSize.M) else 14f
    private val secondarySize = if (modern) ctx.pageSize(PageSize.S) else 12f
    private val primaryCss = if (modern) ctx.pageCssPx(PageSize.M) else 14f
    private val secondaryCss = if (modern) ctx.pageCssPx(PageSize.S) else 12f

    /** A due line on screen, with what it says, for [TodoDueClock]. */
    internal class DueLine(val item: TodoItem, val time: TextView, var label: String, var overdue: Boolean) {
        var clock: MdiIconView? = null
    }

    /** The due lines of the rows since [clear]. */
    val dueLines = ArrayList<DueLine>()

    /**
     * The rows as they are, for the next list: in the reorder mode most of them stay the same, and all of them anew after each move
     * would be a stop of 160 ms on an S1 (#4355). [look]: what they show beside their item. Null out of the mode, where every list
     * is built anew.
     */
    private class Kept(val view: View, val due: DueLine?, val built: Built?)
    private var kept = HashMap<TodoItem, Kept>()
    private var before = HashMap<TodoItem, Kept>()
    private var look: Any? = null

    /** [item]'s row: the one it had, if nothing in it changed, else a new one. */
    fun row(item: TodoItem): View {
        val had = before.remove(item)
        if (had == null) {
            val lines = dueLines.size
            val view = newRow(item)
            if (look != null) kept[item] = Kept(view, dueLines.getOrNull(lines), built[view])
            return view
        }
        kept[item] = had
        had.due?.let { dueLines += it }
        had.built?.let { built[had.view] = it }
        item.description?.let { text -> earlier[text]?.let { parsed[text] = it } }
        return had.view
    }

    fun clear() {
        val now = host.reorder?.let { listOf(host.features, host.unavailable) }
        before = if (now != null && now == look) kept else HashMap()
        look = now
        kept = HashMap()
        dueLines.clear()
        built.clear()
        // The descriptions of the rows just cleared: the next ones are mostly the same.
        earlier = parsed
        parsed = HashMap()
    }

    private var earlier = HashMap<String, Pair<List<TodoTextBlock>, Float>>()
    private var parsed = HashMap<String, Pair<List<TodoTextBlock>, Float>>()

    /** [markdown]'s blocks, parsed once while an item has it: every change to the list builds all its rows again. */
    private fun blocks(markdown: String) = parsed.getOrPut(markdown) { earlier[markdown] ?: TodoMarkdown(ctx, secondaryCss).blocks(markdown) }

    /** A kept row and its parsed description contain icon, marker and link colors. Keep both
     * across unrelated answers. During a drag the list defers the render until the row lands. */
    fun followColors(column: View, render: () -> Unit) {
        if (ctx.scope.colors == null) return
        fun colors() = listOf(ctx.primaryInk, ctx.secondaryInk, ctx.liveColor("warning-color"), ctx.liveColor("primary-color"))
        var ink = colors()
        ctx.onColors(column) {
            val next = colors()
            if (next != ink) {
                parsed.clear()
                earlier.clear()
                ink = next
                kept.clear()
                render()
            }
        }
    }

    private fun dueColor(item: TodoItem, overdue: Boolean): Int =
        if (overdue && !item.completed) ctx.liveColor("warning-color") else ctx.secondaryInk

    /** Writes each due line as it reads at [now], where it changed. */
    fun refreshDue(now: Long) {
        for (line in dueLines) {
            val (label, overdue) = todoDueText(line.item, now) ?: continue
            if (label != line.label) {
                line.label = label
                line.time.text = label
                if (modern) lineBox(ctx, line.time, secondarySize, 1.6f, cumulative = true)
            }
            if (overdue != line.overdue) {
                line.overdue = overdue
                val color = dueColor(line.item, overdue)
                line.time.setTextColor(color)
                line.clock?.setIcon("mdi:clock", color)
            }
        }
    }

    /**
     * HA's `.deleteItemButton`: a 48 px icon button at the row's end, 8 px further out, that removes the item without
     * asking. Before 2026.12 it hung from the 24 px `meta` slot's top left, so its icon sits 12 px lower and out; its
     * touch area is the row's height there.
     */
    private fun deleteButton(item: TodoItem): View = FrameLayout(ctx.context).apply {
        val color = if (modern) ctx.primaryInk else ctx.secondaryInk
        val low = if (modern) 0 else ctx.px(12f)
        clipToPadding = false
        addView(MdiIconView(ctx.context).apply { setIcon("mdi:delete", color) },
            FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER).apply { topMargin = low })
        contentDescription = HaText.ui("ui.panel.lovelace.cards.todo-list.delete_item")
        setGuardedClickListener { host.delete(item) }
        isClickable = !host.unavailable && item.uid.isNotEmpty()
        isEnabled = isClickable
        applyHaRipple(this, 999f, ctx.theme.dark)
        layoutParams = LinearLayout.LayoutParams(ctx.px(TODO_DELETE), if (modern) ctx.px(TODO_DELETE) else MATCH_PARENT).apply {
            // `left: 8px` moves it out over the row's padding; the text keeps ha-row-item's 16 px gap to its place.
            marginStart = ctx.px(if (modern) 24f else 8f)
            marginEnd = -ctx.px(if (modern) 8f else 32f)
        }
    }

    /** What a row ends in: its handle in the reorder mode, else a delete button if the list only deletes. */
    private fun LinearLayout.addEnd(item: TodoItem) {
        val reorder = host.reorder?.takeIf { !item.completed }
        if (reorder == null) {
            if (deletes) addView(deleteButton(item))
            return
        }
        val color = if (modern) ctx.primaryInk else ctx.secondaryInk
        clipToPadding = false
        // Before 2026.12 it stands in mwc's 24 px `meta` slot, 8 px after the text.
        addView(reorder.handle(item, this, !host.unavailable && item.named, color, gapCss = if (modern) 16f else 8f, slotCss = if (modern) TodoReorder.SLOT else 24f))
    }

    fun todoLabel(size: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView {
        val label = if (modern) cssLabel(ctx, size, color, weight, cut) else extLabel(ctx, size, color, weight, cut)
        return label.apply { followPageParagraph() }
    }

    /** A text that wraps between words, as [todoLabel] is drawn. */
    private fun wrapLabel(size: Float, color: Int): TodoText = TodoText(ctx.context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (modern) size * ctx.theme.fontScale else size)
        setTextColor(color)
        pageFont(ctx, Inter.REGULAR)
        includeFontPadding = false
        todoSpacing(modern, size)
        cssWrap()
    }

    /** ha-check-list-item: 20 px in, a 20 px square checkbox, 8 px, then the summary (struck through when done). */
    private fun newRow(item: TodoItem): View {
        val canUpdate = host.features and TodoFeature.UPDATE != 0
        val unavailable = host.unavailable
        val row = when {
            modern -> TodoItemRow(ctx.context, item.completed)
            isMultiline(item) -> TodoItemRow(ctx.context, item.completed, oldLinePx = 21f * ctx.dp)
            else -> dev.glassworks.engine.vitro.ui.MirrorLinearLayout(ctx.context)
        }
        row.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.span(0f, 20f), 0, ctx.span(0f, 20f), 0)
            // The delete button reaches into the padding.
            clipToPadding = false
            setGuardedClickListener { if (toggles) host.toggle(item) else host.edit(item) }
            // ha-list-item-option and its ha-checkbox are `disabled` while the list is unavailable.
            isClickable = !unavailable && item.uid.isNotEmpty()
            isEnabled = !unavailable
        }
        // `aria-checked="mixed"`: neither done nor to do.
        val noStatus = if (item.noStatus) HaText.ui("ui.panel.lovelace.cards.todo-list.no_status_items") else null
        if (toggles) {
            VitroAccess.role(row, A11yRole.CHECKBOX, stateDescription = noStatus) { item.completed }
        } else {
            VitroAccess.role(row, A11yRole.BUTTON)
        }
        // Before 2026.12 a list that takes no update leaves the box of a done item empty (mwc's disabled checkbox).
        val mark = if (item.noStatus) "mdi:minus-thick" else if (item.completed && canUpdate) "mdi:check-bold" else null
        val box = if (modern) HaCheckbox(ctx, item.completed, mixed = item.noStatus) else FrameLayout(ctx.context).apply {
            background = GradientDrawable().apply {
                cornerRadius = 4f * ctx.dp
                setStroke(ctx.px(2f), if (mark != null) CHECKED else 0xFF7A7A7A.toInt())
                setColor(if (mark != null) CHECKED else Color.TRANSPARENT)
            }
            if (mark != null) addView(MdiIconView(ctx.context).apply { setIcon(mark, Color.WHITE) },
                FrameLayout.LayoutParams(ctx.px(14f), ctx.px(14f), Gravity.CENTER))
        }
        if (unavailable || !canUpdate) box.alpha = 0.5f
        if (!toggles) {
            val checkLabel = item.summary.ifEmpty { HaText.ui("ui.components.todo.item.completed") }
            VitroAccess.role(box, A11yRole.CHECKBOX, checkLabel, stateDescription = noStatus) { item.completed }
            val boxActive = !unavailable && canUpdate && item.uid.isNotEmpty()
            box.setGuardedClickListener { host.toggle(item) }
            box.isClickable = boxActive
            box.isEnabled = boxActive
            box.isFocusable = boxActive
        }
        row.addView(box, LinearLayout.LayoutParams(ctx.span(20f, 40f), ctx.span(20f, 40f)).apply { marginEnd = ctx.span(40f, if (modern) 64f else 48f) })
        // A one-line row's summary is clipped at its box with no "…": the ellipsis is on the item's text box, and the
        // summary sits in `.column`, a block of its own inside it, which the ellipsis never reaches (GeckoCutText.clip).
        // HA 2026.12: `ha-row-item`'s `.headline` (ha-row-item.ts:195-198) around `<div slot="headline" class="column">`
        // (hui-todo-list-card.ts:769-770, frontend 20261125.1). Before 2026.12: mwc's `.mdc-deprecated-list-item__text`
        // (mwc-list 0.27.0, mwc-list-item.css) around `.column` (hui-todo-list-card.ts:748-749, frontend 20261028.5).
        // A multiline row's summary: see below.
        val clipped = !isMultiline(item)
        // From HA 2026.12 a multiline row's summary wraps ([TodoText]).
        val wraps = modern && !clipped
        val text = (if (wraps) wrapLabel(primarySize, ctx.primaryInk) else todoLabel(primarySize, ctx.primaryInk, cut = clipped)).apply {
            todoSpacing(modern, primarySize)
            this.text = item.summary
            if (!wraps) { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            gravity = Gravity.CENTER_VERTICAL
            if (!modern && item.completed) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            if (clipped) (this as GeckoCutText).clip = true
        }
        if (row is TodoItemRow) row.summary = text
        if (!isMultiline(item)) {
            row.addView(text, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addEnd(item)
            return row
        }
        // A multiline row: the summary and each extra line 21 px tall (14 / 12 px text), 8 px above and below. From HA
        // 2026.12, `.multiline .column { white-space: normal }` (hui-todo-list-card.ts, its styles): the summary and the
        // due line wrap on the row's 1.6 line height, and the description shows up to 3 lines (`-webkit-line-clamp: 3`),
        // so in a narrow card the row is as tall as its lines ([wrapRows]).
        if (wraps) {
            lineBox(ctx, text, primarySize, 1.6f, cumulative = true)
        } else {
            // Before 2026.12, mwc's text box is `white-space: nowrap` for every line of the row: the summary is one line,
            // cut at the column's edge with no "…" (#2936). The same label and line box as before, so where it fits it
            // draws as it did. Until #2927 fixed #2882, the device run drew 2026.11 cases against HA 2026.12, which is
            // why this once read as wrapping in 2026.11 too.
            text.ellipsize = null
            text.setHorizontallyScrolling(true)
        }
        fun lineLp() = LinearLayout.LayoutParams(MATCH_PARENT, if (wraps) WRAP_CONTENT else ctx.px(21f))
        val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(text, lineLp())
        // The description wraps in both (`white-space: initial`), its lines 21 px before 2026.12.
        val description = item.description?.let { description(it, row) }
        description?.views?.forEachIndexed { i, v ->
            column.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(description.gapCss(i)) })
        }
        var dueView: TextView? = null
        todoDueText(item, ctx.now())?.let { (label, overdue) ->
            // `.due`: a 14 px clock, then the time, in the secondary color (`--warning-color` once overdue, unless
            // the item is done: `.completed .due.overdue` is the secondary color again). A flex row centered on its
            // items: the clock stays in the middle of a time that wraps.
            val color = dueColor(item, overdue)
            val time = (if (wraps) wrapLabel(secondarySize, color) else todoLabel(secondarySize, color)).apply {
                todoSpacing(modern, secondarySize)
                this.text = label
                if (wraps) lineBox(ctx, this, secondarySize, 1.6f, cumulative = true) else {
                    // Before 2026.12, mwc's `white-space: nowrap`: the time is one line, cut at the column's edge (#2936).
                    maxLines = 1
                    setHorizontallyScrolling(true)
                }
            }
            dueView = time
            dueLines += DueLine(item, time, label, overdue)
            val clock = MdiIconView(ctx.context).apply { setIcon("mdi:clock", color) }
            dueLines.last().clock = clock
            if (row is TodoItemRow) row.clock = clock
            // `.due { display: flex; align-items: center }` in both: the clock (`ha-svg-icon`, 14 px wide, `flex-shrink: 1`) and
            // the time share the column, so in a narrow card the clock gives up width too and the time keeps more of it
            // than a fixed clock would leave ([DueRow]). Before 2026.12 the time doesn't wrap (mwc's `nowrap`): it keeps its
            // whole width, the clock shrinks to what's left, and the column clips a time that's wider still (#2936).
            // The clock and the gap to its time, from the row's start edge.
            val from = if (modern) 64f else 48f
            column.addView(DueRow(ctx.context, ctx.span(from, from + 14f), ctx.span(from + 14f, from + 18f), nowrap = !wraps).apply {
                addView(clock)
                addView(time)
            }, lineLp())
        }
        row.addView(column, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addEnd(item)
        if (row is TodoItemRow) {
            row.description = description
            row.due = dueView
        }
        val end = if (host.reorder != null && !item.completed) TodoReorder.SLOT else if (deletes) TODO_DELETE else 0f
        built[row] = Built(text, description, dueView, 20f + 44f + 20f + if (end > 0f) 16f + end else 0f)
        return row
    }

    private val renderers = HashMap<View, MarkdownRenderer>()

    /** Reordering and scrolling can detach a live row. Release only rows missing from the rebuilt list. */
    fun releaseRemovedRows() {
        val it = renderers.iterator()
        while (it.hasNext()) {
            val (row, renderer) = it.next()
            if (row !in built) {
                renderer.clearPictures()
                it.remove()
            }
        }
    }

    private fun description(markdown: String, row: View): TodoDescription? {
        fun renderer() = renderers.getOrPut(row) { MarkdownRenderer(ctx) }
        val (blocks, last) = blocks(markdown)
        if (blocks.isEmpty()) return null
        val lineRatio = if (modern) 1.6f else 21f / 12f
        val line = if (modern) secondaryCss * 1.6f else 21f
        val size = wrapLabel(secondarySize, ctx.secondaryInk).paint
        val linePx = lineRatio * size.textSize
        val above = CssLineBoxSpan.geckoAbove(-size.fontMetrics.ascent, size.fontMetrics.descent, size.textSize, linePx)
        val bullet = (MdListSymbol.markerRun(size.textSize, linePx).above - above).coerceAtLeast(0f) / ctx.dp
        return TodoDescription(
            blocks, last, line, bullet, ctx.dp,
            make = { wrapLabel(secondarySize, ctx.secondaryInk) },
            makeTable = { node ->
                ctx.descriptionStyle(node, size.textSize, linePx)
                renderer().table(node)
            },
            makeAlert = { type, body ->
                HaAlert(ctx, type).apply {
                    bindDescription(body, secondarySize, ctx.secondaryInk, if (modern) ctx.theme.fontScale else 1f, ::renderer)
                }
            },
        ).apply {
            for (v in views) if (v is TodoText && !v.bindTodoImages(ctx, v.text, linePx, above, ::renderer)) {
                lineBox(ctx, v, secondarySize, lineRatio, cumulative = true)
            }
        }
    }

    /** A multiline row's texts, whose lines are its height. */
    private class Built(val summary: TextView, val description: TodoDescription?, val due: TextView?, val aroundCss: Float)
    private val built = HashMap<View, Built>()

    /**
     * The texts of the rows' columns, given their width as GeckoView has it in a row [rowPx] wide: less its paddings, checkbox and what
     * it ends in, none of them cut to whole px first. From 2026.12, where they wrap.
     */
    fun fitColumns(rowPx: Float) {
        if (!modern) return
        for (b in built.values) {
            val column = rowPx - b.aroundCss * ctx.dp
            (b.summary as? TodoText)?.let { if (it.exactBox != column) { it.exactBox = column; measureAgain(it) } }
            (b.due?.parent as? DueRow)?.let { if (it.exactWidth != column) { it.exactWidth = column; measureAgain(it) } }
        }
    }

    /** For a change in the middle of the card's measure: what holds [view] measures it again too, and nobody asks for another pass. */
    private fun measureAgain(view: View) {
        var v: View? = view
        while (v != null && v !is TodoListCardView) { v.forceLayout(); v = v.parent as? View }
    }

    /** Before the rows are measured at another width: the descriptions whole again. */
    fun unclamp() = built.values.forEach { it.description?.reset() }

    /** Cuts [row]'s description at three lines, after a measure; true when that changed it and it needs another. */
    fun clamp(row: View): Boolean {
        val d = built[row]?.description ?: return false
        var changed = d.clamp()
        // TodoItemRow centers the block including its last margin. Measure the column with
        // that same margin or its top edge clips the summary above a Markdown list.
        val last = d.visible.lastOrNull()
        d.views.forEachIndexed { i, v ->
            val lp = v.layoutParams as LinearLayout.LayoutParams
            val under = if (i == last) ctx.px(d.bottomCss) else 0
            if (lp.bottomMargin != under) { lp.bottomMargin = under; v.layoutParams = lp; changed = true }
        }
        return changed
    }

    /**
     * A multiline [row]'s height by the lines its texts just took, CSS px, or null for a row of one line: 24 + 16 px around a
     * 22.4 px line per summary line and 19.2 px per description or due line, or before 2026.12 16 px around 21 px lines, of
     * which only the description's wrap.
     */
    fun wrappedHeightCss(row: View): Float? {
        val b = built[row] ?: return null
        fun lines(tv: TextView?): Int = if (tv == null) 0 else (tv.layout?.lineCount ?: 1).coerceAtLeast(1)
        val text = b.description?.heightCss(1f) ?: 0f
        return text + if (modern) multilineHeight(lines(b.summary), lines(b.due)) else 16f + 21f * (1 + if (b.due != null) 1 else 0)
    }

    private fun isMultiline(item: TodoItem) = item.due != null || item.description != null

    fun rowHeight(item: TodoItem): Int =
        if (modern) (rowHeightCss(item) * ctx.dp).roundToInt() else ctx.px(rowHeightCss(item))

    /** A row's height in CSS px. */
    fun rowHeightCss(item: TodoItem): Float {
        val extra = (if (item.due != null) 1 else 0) + (if (item.description != null) 1 else 0)
        if (!modern) return if (isMultiline(item)) 16f + 21f * (1 + extra) else 40f
        // `ha-row-item`: 12 px above and below; a multiline row's column has 8 px more on each side.
        // The delete button is 48 px in the same padding, the drag handle 24.
        val end = if (host.reorder != null && !item.completed) TodoReorder.ICON else if (deletes) TODO_DELETE else 20f
        if (!isMultiline(item)) return 24f + maxOf(end, primaryCss * 1.6f)
        return multilineHeight(1, extra)
    }

    // The column keeps its padding even when a supplied date has no displayable time.
    fun multilineHeight(summaryLines: Int, extraLines: Int): Float =
        40f + (primaryCss * summaryLines + secondaryCss * extraLines) * 1.6f

    private companion object {
        /** HA's checked checkbox: its brand fill (#009ac7, measured). */
        const val CHECKED = 0xFF009AC7.toInt()

        /** The delete button's side, CSS px (`--ha-icon-button-size`'s default). */
        const val TODO_DELETE = 48f
    }
}

/** The card creates its section headers before its item rows. */
internal fun todoSectionTitle(ctx: VitroCardContext, modern: Boolean): TextView {
    val weight = ctx.pageWeight(PageWeight.MEDIUM)
    if (modern) return cssLabel(ctx, ctx.pageSize(PageSize.M), ctx.primaryInk, weight).apply { followPageParagraph() }
    // The older block keeps its longest word whole beside the menu and supplies its own direction. Its h2 inherits the
    // list's text, which Material gives 1rem (mwc-list.css), whatever the page's is.
    return cssBlockText(ctx, 14f / ctx.theme.fontScale, ctx.primaryInk, weight).apply { todoSpacing(modern, 14f) }
}

// HA's h2 has .83em above and below it. Its menu, when visible, sets a fixed minimum.
internal fun todoHeaderCss(ctx: VitroCardContext, h: LinearLayout): Float {
    // Gecko rounds each .83em margin to a CSS app unit before adding it to the line box.
    val em = if (h is TodoHeaderRow) ctx.pageCssPx(PageSize.M) else 14f
    val margin = (0.83f * em * 60f).roundToInt() / 60f
    val title = 2f * margin + if (h is TodoHeaderRow) em * 1.6f * h.lines else 21f
    return if (h.getChildAt(1).visibility == View.VISIBLE) maxOf(48f, title) else title
}

internal fun VitroCardContext.followTodoInput(input: TextView) {
    fun colors() {
        input.setTextColor(inputInk())
        input.setHintTextColor(liveColor("ha-color-neutral-60"))
    }
    colors()
    onColors(input) { colors() }
}

internal inline fun VitroCardContext.todoIcon(name: String, crossinline color: () -> Int) =
    MdiIconView(context).apply {
        setIcon(name, color())
        onColors(this) { tintColor = color() }
    }
