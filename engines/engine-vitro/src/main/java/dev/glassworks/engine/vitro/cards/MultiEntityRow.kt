/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.Layout
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.RowStateColor
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * `custom:multiple-entity-row` 4.13.1: an entities row with more values than its own, each with a header over it. What they
 * say is [MultiEntityRowModel]'s.
 */
internal object MultiEntityRow {
    fun build(ctx: VitroCardContext, row: EntityRowConfig, rowContentWidth: () -> Int): EntityRowControls.Control {
        val model = MultiEntityRowModel(row.raw ?: JSONObject(), row.entity)
        val view = MultiEntityRowView(ctx, model, row, rowContentWidth)
        return EntityRowControls.Control(
            view, hideName = model.hidesName, spills = true,
            secondary = if (model.ownInfo) { _ -> model.secondLine(ctx.store::get, ctx.now(), ctx.haConfig()).text } else null,
            update = view::bind,
        )
    }
}

/** A row's control that reads other entities than its row's too: the row is drawn again when one changes. */
internal interface ReadsMore {
    val reads: Set<String>

    /** The row's second line as it is at a time, while it changes by itself; else null. */
    val secondLineTicker: (EntityState, Long) -> String?
}

/** `.entities-row`: the values beside each other, centered on each other, 16 px apart, at the row's end. */
@SuppressLint("ViewConstructor")
internal class MultiEntityRowView(
    private val ctx: VitroCardContext, private val model: MultiEntityRowModel, private val row: EntityRowConfig,
    private val rowContentWidth: () -> Int,
) : ViewGroup(ctx.context), SnapsInRow, ReadsMore {
    override val reads: Set<String> get() = model.entities
    override val secondLineTicker: (EntityState, Long) -> String? = { _, now ->
        if (model.ownInfo) model.secondLine(ctx.store::get, now, ctx.haConfig()).takeIf { it.tickMs != null }?.text else null
    }

    private val gap = GAP * ctx.dp

    /** One value and its header. The gap after it belongs to it: a tap there is one on it. */
    private inner class Cell(val value: MultiEntityRowModel.Value, val main: Boolean) : ViewGroup(ctx.context) {
        /** `styles`' own `font-size` (fixed px), else `--ha-font-size-m`; both lines are 1.6 times it. A header stays at its fixed 10 px. */
        private val size = value.styles["font-size"]?.trim()?.removeSuffix("px")?.toFloatOrNull()
            ?.let(ctx::fixedTextSize) ?: ctx.pageSize(PageSize.M)
        private val sizeCss = size * ctx.theme.fontScale
        private val line: Float = sizeCss * LINE * ctx.dp
        private val lineAu = GeckoSnap.au(line, ctx.dp)

        /** The font of the lines both texts stand on, whatever the header's own size. */
        private val strut = EntityRowView.paint(ctx).apply { textSize = sizeCss * ctx.dp }
        val header: TextView? = if (value.isControl && (if (main) model.stateHeader == null else !value.hasHeader)) null else text(ctx.fixedTextSize(HEADER), headerColor())
        private val switch = if (value.toggle) HaSwitchView(ctx) else null
        private val toggle = switch?.let { RowToggle(ctx, value.entity, this, it) }
        private val icon = if (!value.toggle && value.icon != null) MdiIconView(ctx.context) else null
        val words: TextView? = if (value.toggle || icon != null) null else text(size, ctx.theme.primaryTextColor)
        /** Where its entity should be, but Home Assistant has none by that id: the card marks the gap. */
        private val gone = MdiIconView(ctx.context).apply {
            setIcon("mdi:alert-circle-outline", ctx.theme.vars["error-color"]?.let { ThemeResolver.parseColor(it) } ?: MISSING)
            visibility = GONE
        }
        /** `icon: true` of an entity with a picture: 40 px of it, and the icon in its middle until it has come. */
        private val picture = if (icon != null && value.icon == true) Picture(value.entity) else null
        private val isGone: Boolean get() = gone.visibility == VISIBLE
        private val body: View get() = if (isGone) gone else words ?: picture?.takeIf { it.url != null } ?: icon ?: toggle!!.shown
        private val line2: TextView? get() = words.takeUnless { isGone }

        /** The width of its widest line unwrapped, and of its widest word, px. */
        var natural = 0f
        var least = 0f
        var box = 0f
        private var headerLines = 1
        private var wordLines = 1

        init {
            clipChildren = false
            switch?.let(::addView)
            icon?.let { addView(it) }
            picture?.let(::addView)
            words?.let(::addView)
            header?.let(::addView)
            addView(gone)
            val tap = value.tap ?: ActionConfig("more-info")
            setGuardedClickListener { ctx.performAction(tap, value.entity) }
            bindHoldAction(ctx, value.hold ?: ActionConfig("none"), value.entity)
            bindDoubleTapAction(ctx, value.doubleTap, value.entity)
            words?.let { value.styles["color"]?.let { c -> ThemeResolver.parseColor(c)?.let(it::setTextColor) } }
        }

        fun bind() {
            val s = ctx.store[value.entity]
            val hidden = value.hides(s)
            visibility = if (hidden) GONE else VISIBLE
            if (hidden) return rest()
            val title = if (main) model.stateHeader else value.header(s)
            // An icon keeps no line free for a header it doesn't have.
            val keeps = model.keepsHeaderLine && s != null
            header?.setTextIfChanged(title ?: if (keeps) "\u00a0" else "")
            header?.visibility = if (title == null && !keeps) GONE else VISIBLE
            gone.visibility = if (s == null) VISIBLE else GONE
            for (v in listOfNotNull(words, icon, picture)) v.visibility = if (s == null) GONE else VISIBLE
            if (s == null) {
                rest()
                toggle?.bind(null, shown = false, "")
            } else {
                toggle?.bind(s, shown = true, title ?: s.displayName)
                icon?.setIcon(MdiIcons.resolveIconName(value.icon as? String, s), HaStateColor.badge(ctx, s, value.stateColor?.let { on -> if (on) RowStateColor.STATE else RowStateColor.NONE } ?: row.stateColor ?: RowStateColor.UNSET) { rowBadgeTint(ctx, s) })
                picture?.show(EntityRowSupport.badgePictureUrl(s))
                words?.let { w ->
                    val shown = MultiEntityRowModel.display(value, s, ctx.now(), ctx.haConfig())
                    TimestampText.show(w, { w.text }, { inRow { w.text = it } }, s, shown.text, ctx.now, { ctx.store[it] }, ctx.main, ticking)
                }
            }
            contentDescription = listOfNotNull(title ?: s?.displayName ?: value.entity, line2?.text).joinToString(" ")
        }

        /** Its text no longer goes on by itself. */
        fun rest() { words?.let(::still) }
        private fun still(w: TextView) = TimestampText.show(w, { w.text }, {}, null, "", ctx.now, { ctx.store[it] }, ctx.main, ticking)
        private val ticking: (EntityState, Long) -> String? = { s, now ->
            MultiEntityRowModel.display(value, s, now, ctx.haConfig()).takeIf { it.tickMs != null }?.text
        }

        /** Its texts' widths ([natural], [least]). */
        fun weigh() {
            var all = 0f
            var word = 0f
            for (t in listOfNotNull(header?.takeIf { it.visibility != GONE }, line2)) {
                val (full, widest) = widths(t)
                all = max(all, full)
                word = max(word, widest)
            }
            if (line2 == null) {
                val b = body
                if (b is MdiIconView || b is Picture) {
                    val icon = MeasureSpec.makeMeasureSpec(ctx.px(ICON), MeasureSpec.EXACTLY)
                    this.icon?.measure(icon, icon)
                    val side = if (b is Picture) MeasureSpec.makeMeasureSpec(ctx.px(PICTURE), MeasureSpec.EXACTLY) else icon
                    b.measure(side, side)
                } else b.measure(UNSPECIFIED, UNSPECIFIED)
                all = max(all, b.measuredWidth.toFloat())
                word = max(word, b.measuredWidth.toFloat())
            }
            natural = all
            least = word
        }

        /** [t] on one line, and its widest part that can't wrap, px: a % may stand on a line of its own ([MultiEntityRowModel]). */
        private fun widths(t: TextView): Pair<Float, Float> {
            val words = t.text
            fun part(from: Int, to: Int) = Layout.getDesiredWidth(words, from, to, t.paint)
            var widest = 0f
            var from = 0
            for (at in 0..words.length) if (at == words.length || words[at] == '\u200b') {
                val start = from
                widest = max(widest, RowTextWidth.widestRun(words.subSequence(start, at)) { a, b -> part(start + a, start + b) })
                from = at + 1
            }
            return part(0, words.length) to widest
        }

        /** Its height with its texts wrapped in [box], px. A text never wraps for the part of a px its box doesn't have. */
        fun lay(): Float {
            val w = ceil(box - 0.01f).toInt()
            fun lines(t: TextView): Int {
                val apart = line.roundToInt() - t.paint.getFontMetricsInt(null).toFloat()
                if (t.lineSpacingExtra != apart) t.setLineSpacing(apart, 1f)
                t.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), UNSPECIFIED)
                return t.layout?.lineCount?.coerceAtLeast(1) ?: 1
            }
            headerLines = header?.takeIf { it.visibility != GONE }?.let(::lines) ?: 0
            wordLines = line2?.let(::lines) ?: 0
            return headerLines * line + bodyHeight()
        }

        private fun bodyHeight(): Float = when {
            line2 != null -> wordLines * line
            body is MdiIconView -> max(iconTop() + ICON * ctx.dp, line)
            body is Picture -> PICTURE * ctx.dp + line - base()
            // A switch stands on no line of text: its box is all there is.
            else -> body.measuredHeight.toFloat()
        }

        /** Where the line's own text would stand, px from its top. */
        private fun base(): Float = GeckoSnap.baselineInLine(strut, lineAu, ctx.dp) / GeckoSnap.perPx(ctx.dp).toFloat()

        /** `vertical-align: middle` of an icon on a line of text: its middle half an x-height over the baseline. A line it reaches past is taller. */
        private fun iconTop(): Float = max(0f, base() - X_HEIGHT / 2 * strut.textSize - ICON / 2 * ctx.dp)

        /** Places what's in it, its own top [topAu] app units from the row's whole px, this view's at [viewTop] px of the row, its box's left at [from] px of it. */
        fun place(topAu: Int, viewTop: Int, from: Float) {
            val middle = from + box / 2
            fun put(t: TextView, atAu: Int) {
                val left = (when (t.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) {
                    Gravity.LEFT -> from
                    Gravity.RIGHT -> from + box - t.measuredWidth
                    else -> middle - t.measuredWidth / 2f
                }).roundToInt()
                t.layout(left, 0, left + t.measuredWidth, t.measuredHeight)
                val baseline = GeckoSnap.snap(atAu + GeckoSnap.baselineInLine(strut, lineAu, ctx.dp), ctx.dp) - viewTop
                t.offsetTopAndBottom(baseline - (t.top + t.baseline))
            }
            header?.takeIf { it.visibility != GONE }?.let { put(it, topAu) }
            val under = topAu + headerLines * lineAu
            line2?.let { put(it, under) } ?: body.let { b ->
                val down = when (b) {
                    is MdiIconView -> iconTop()
                    is Picture -> 0f
                    else -> (bodyHeight() - b.measuredHeight) / 2
                }
                val top = GeckoSnap.snap(under + GeckoSnap.au(down, ctx.dp), ctx.dp) - viewTop
                val x = (middle - b.measuredWidth / 2f).roundToInt()
                b.layout(x, top, x + b.measuredWidth, top + b.measuredHeight)
                if (b is Picture) icon?.let { i ->
                    val inset = (b.measuredWidth - i.measuredWidth) / 2
                    i.layout(x + inset, top + inset, x + inset + i.measuredWidth, top + inset + i.measuredHeight)
                    i.visibility = if (b.isDrawn) INVISIBLE else VISIBLE
                }
            }
        }

        /** The mark has no actions: a finger on it is one on the row. */
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean = !isGone && super.dispatchTouchEvent(ev)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
    }

    /** A `state-badge`'s picture. */
    private inner class Picture(private val entityId: String) : View(ctx.context) {
        private val badge = RowBadgePicture(this) { inRow { relayout() } }
        val url: String? get() = badge.url
        val isDrawn: Boolean get() = badge.hidesIcon
        fun show(url: String?) = badge.bind(ctx, url, entityId)
        override fun onDraw(canvas: Canvas) { badge.draw(canvas, 0, 0, width) }
    }

    private val cells: List<Cell> = model.values.map { Cell(it, main = false) } + listOfNotNull(model.main?.let { Cell(it, main = true) })
    private val shown: List<Cell> get() = cells.filter { it.visibility != GONE }

    init {
        clipChildren = false
        cells.forEach { c ->
            styled(c)
            addView(c)
        }
    }

    private fun headerColor() = ctx.theme.vars["multiple-entity-row-header-color"]?.let { ThemeResolver.parseColor(it) } ?: ctx.theme.secondaryTextColor

    private fun text(size: Float, color: Int): TextView = EntityRowControls.text(ctx, size, color).apply {
        maxLines = Int.MAX_VALUE
        gravity = Gravity.CENTER_HORIZONTAL
        breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        transformationMethod = PageParagraph
    }

    /** The `styles` the rule lets through: the alignment and the weight are both lines', the size and the color the value's. */
    private fun styled(c: Cell) {
        val s = c.value.styles
        s["text-align"]?.let { align ->
            val at = when (align) {
                "left" -> Gravity.LEFT
                "right" -> Gravity.RIGHT
                "start" -> if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
                "end" -> if (pageRtl(this)) Gravity.LEFT else Gravity.RIGHT
                else -> Gravity.CENTER_HORIZONTAL
            }
            c.words?.gravity = at
            c.header?.gravity = at
        }
        if (s["font-weight"] in BOLD) listOfNotNull(c.words, c.header).forEach { it.setTypeface(it.typeface, Typeface.BOLD) }
    }

    private fun relayout() { requestLayout(); invalidate() }

    /** Runs [change] to what's inside so that the row alone is laid out again for it ([EntityRowLayout.updateContent]), a clock's too. */
    private fun inRow(change: () -> Unit) { (parent as? EntityRowLayout)?.updateContent(change) ?: change() }

    /** Shows every value as it is now; null for the row's own state as the row goes, which stops the ones that count. */
    fun bind(s: EntityState?) {
        if (s == null) return cells.forEach { it.rest() }
        // What changed asks for a layout itself: a state that changes nothing here costs none.
        cells.forEach { it.bind() }
    }

    override val exactRowHeight: Float get() = tallest
    private var tallest = 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val now = shown
        now.forEach { it.weigh() }
        val gaps = gap * (now.size - 1).coerceAtLeast(0)
        // Rounded, not up: the name has the rest, and is cut for a px less than it needs.
        val natural = (now.sumOf { it.natural.toDouble() }.toFloat() + gaps).roundToInt()
        val least = ceil(now.sumOf { it.least.toDouble() } + gaps - 0.01).toInt()
        val width = if (model.hidesName) minOf(natural, max(least, MeasureSpec.getSize(widthMeasureSpec))) else EntityRowSupport.shrinkEndWidth(rowContentWidth(), ctx.dp, natural, least)
        share(now, width - gaps)
        tallest = now.maxOfOrNull { it.lay() } ?: 0f
        setMeasuredDimension(if (model.hidesName) MeasureSpec.getSize(widthMeasureSpec) else width, tallest.roundToInt())
    }

    /** Flex's shrinking: each value gives of its own width in proportion to it, none under its widest word. */
    private fun share(now: List<Cell>, room: Float) {
        now.forEach { it.box = it.natural }
        val open = now.toMutableList()
        while (open.isNotEmpty()) {
            val over = now.sumOf { it.box.toDouble() }.toFloat() - room
            if (over <= 1f) return
            val sum = open.sumOf { it.natural.toDouble() }.toFloat()
            // Empty values: only the gaps are too wide, and they don't give way.
            if (sum <= 0f) return
            open.forEach { it.box -= over * it.natural / sum }
            val stuck = open.filter { it.box <= it.least }
            stuck.forEach { it.box = it.least }
            if (stuck.isEmpty()) return
            open -= stuck.toSet()
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place()

    private var rowTopAu = 0
    private var rowBoxAu = 0
    private var placed: View? = null

    override fun snapIn(row: View, topAu: Int, boxAu: Int) {
        rowTopAu = topAu
        rowBoxAu = boxAu
        placed = row
        place()
    }

    private fun place() {
        val now = shown
        val rtl = pageRtl(this)
        val whole = now.sumOf { it.box.toDouble() }.toFloat() + gap * (now.size - 1).coerceAtLeast(0)
        // At the row's end; values too wide for what the icon and the name's padding leave start there and run out of it.
        val room = if (model.hidesName) width.toFloat() else rowContentWidth() - BEFORE * ctx.dp
        var x = if (whole > room) 0f else width - whole
        val top = if (placed != null) top else 0
        val from = if (placed != null) rowTopAu else 0
        val box = if (placed != null) rowBoxAu else GeckoSnap.au(height.toFloat(), ctx.dp)
        now.forEachIndexed { i, c ->
            val high = GeckoSnap.au(c.lay(), ctx.dp)
            val wide = c.box + if (i < now.lastIndex) gap else 0f
            val exact = if (rtl) width - x - wide else x
            val left = exact.roundToInt()
            val right = (exact + wide).roundToInt()
            c.measure(MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            c.layout(left, 0, right, height)
            c.place(from + (box - high) / 2, top, exact - left + if (rtl) wide - c.box else 0f)
            x += wide
        }
    }

    private companion object {
        /** `font-size: 10px` of a header, and Home Assistant's line height. */
        const val HEADER = 10f
        const val LINE = 1.6f
        const val GAP = 16f

        /** The badge's 40 px and `.info`'s padding, which a name cut to nothing still has. */
        const val BEFORE = 64f
        const val ICON = 24f
        const val PICTURE = 40f

        /** Roboto's, of its size. */
        const val X_HEIGHT = 0.528f
        val MISSING = 0xFFDB4437.toInt()
        val BOLD = setOf("bold", "600", "700", "800", "900")
        val UNSPECIFIED = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    }
}
