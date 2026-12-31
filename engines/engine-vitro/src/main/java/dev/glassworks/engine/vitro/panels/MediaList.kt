/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.drawnBorderPx
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.ceil
import kotlin.math.roundToInt

/** What a tap in a folder asks for. */
internal interface MediaTaps {
    /** A folder opens. Anything else plays. */
    fun open(item: MediaItem)
    fun play(item: MediaItem)
}

/**
 * lit-virtualizer's grid layout for 175 px cells 16 px apart that share the width (`justify: "space-evenly"`), CSS px: a column more once half of one fits.
 */
internal class MediaColumns(width: Float, val portrait: Boolean, ctx: VitroCardContext) {
    val count: Int
    val cell: Int

    /** From one line to the next. */
    val step: Int

    init {
        val room = width - 2 * GAP
        var fit = 0
        var taken = 0f
        if (room >= CELL) {
            fit = ((room - CELL) / (CELL + GAP)).toInt() + 1
            taken = fit * CELL + (fit - 1) * GAP
        }
        if ((room - taken) / (CELL + GAP) >= .5f) fit++
        count = fit.coerceAtLeast(1)
        cell = ((room - GAP * (count - 1)) / count).roundToInt().coerceAtLeast(1)
        // HA measures a grid card's border box and rounds up. Earlier grids scaled the whole card.
        val height = if (HaRelease.has(HaChange.MEDIA_GRID_HEIGHT, ctx.haConfig())) {
            ceil(MediaCell.high(ctx, cell.toFloat(), portrait)).toInt()
        } else ((if (portrait) 312f else 225f) / CELL * cell).roundToInt()
        step = height + GAP.toInt()
    }

    fun left(column: Int): Float = GAP + column * (cell + GAP)

    companion object {
        const val GAP = 16f
        const val CELL = 175f
    }
}

/** A folder's own scroller: its cells or rows are made for the ones on screen and used again. */
@SuppressLint("ViewConstructor")
internal class MediaList(
    private val ctx: VitroCardContext, private val pictures: MediaPictures, private val taps: MediaTaps, private val newRows: Boolean,
) : ListView(ctx.context) {
    private var folder: MediaFolder? = null
    private var items = emptyList<MediaItem>()
    private var columns: MediaColumns? = null
    private var showsRest = false

    /** The folder as a grid of cards, or in rows. */
    var grid = false
        private set
    private val images get() = folder?.let { MediaClass.of(it.item.mediaClass).images } == true

    /** CSS px. Before 2026.12 they were `ha-list-item`s. */
    private val rowHeight get() = if (!images) 48 else if (newRows) 64 else 72

    init {
        divider = null
        dividerHeight = 0
        itemsCanFocus = true
        isVerticalScrollBarEnabled = false
        selector = android.graphics.drawable.ColorDrawable(0)
        isNestedScrollingEnabled = true
    }

    /** Shows [items] of [folder], at [first] and [offset] when it's a folder come back to. */
    fun show(folder: MediaFolder, items: List<MediaItem>, grid: Boolean, widthPx: Int, rest: Boolean, first: Int = 0, offset: Int = 0) {
        this.folder = folder
        this.items = items
        this.grid = grid
        showsRest = rest && !grid
        columns = if (grid) MediaColumns(widthPx / ctx.dp, folder.look.portrait, ctx) else null
        // A folder's cells are of its own shape. None of the last one's stay, nor their pictures.
        adapter = Entries()
        if (first > 0 || offset != 0) setSelectionFromTop(first, offset)
    }

    fun clear() {
        folder = null
        items = emptyList()
        adapter = null
    }

    /** Another width: another number of columns, with the same first item in view. */
    fun fit(widthPx: Int) {
        val folder = folder ?: return
        val before = columns ?: return
        val now = MediaColumns(widthPx / ctx.dp, folder.look.portrait, ctx)
        if (now.count == before.count && now.cell == before.cell) return
        show(folder, items, true, widthPx, false, firstVisiblePosition * before.count / now.count)
    }

    /** Missing pictures are asked for again: Home Assistant is back, or has the token for the integrations' own. */
    fun askAgain() = (adapter as? BaseAdapter)?.notifyDataSetChanged()

    private inner class Entries : BaseAdapter() {
        private val lines = columns?.let { (items.size + it.count - 1) / it.count } ?: items.size
        override fun getCount() = lines + if (showsRest) 1 else 0
        override fun getItem(position: Int): Any = position
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (position < lines) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            if (position == lines) return rest(convertView)
            val grid = columns
            val view = if (grid != null) (convertView as? MediaLine ?: MediaLine(ctx, pictures, taps, grid)).apply { bind(items, position) }
            else (convertView as? MediaRow ?: MediaRow(ctx, pictures, taps, images, newRows)).apply { bind(items[position]) }
            val high = if (grid != null) lineHeight(grid, position) else px(position + 1) - px(position)
            view.layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, high)
            return view
        }

        private fun px(row: Int) = (row * rowHeight * ctx.dp).roundToInt()

        /** The lines stand at exact places down the page, so a fraction of a px never adds up. */
        private fun lineHeight(grid: MediaColumns, line: Int): Int {
            fun top(n: Int) = ((MediaColumns.GAP + n * grid.step) * ctx.dp).roundToInt()
            return top(line + 1) - if (line == 0) 0 else top(line)
        }

        /** "3 items incompatible with the currently selected player", the last row of a list. */
        private fun rest(convertView: View?): View = (convertView as? MediaRest ?: MediaRest(ctx, images, newRows)).apply {
            bind(folder?.notShown ?: 0)
            // The older list left room for 72 px rows and 26 px, whatever its rows were.
            val gap = if (newRows) 0 else items.size * (72 - rowHeight) + 26
            above = gap.toFloat()
            layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT,
                ((gap + if (newRows) rowHeight else rowHeight + 16) * ctx.dp).roundToInt())
        }
    }
}

/** The grid's text is left to right in any language, as its columns are. */
internal fun mediaText(ctx: VitroCardContext, size: PageSize, color: Int, weight: PageWeight = PageWeight.NORMAL): TextView =
    cssText(ctx, ctx.pageSize(size), color, ctx.pageWeight(weight)).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

/** One line of cards. */
internal class MediaLine(
    ctx: VitroCardContext, pictures: MediaPictures, taps: MediaTaps, private val columns: MediaColumns,
) : PlacedGroup(ctx, mirrors = false) {
    private val cells = List(columns.count) { put(MediaCell(ctx, pictures, taps)) }
    private var first = false
    val portrait = columns.portrait

    fun bind(items: List<MediaItem>, line: Int) {
        first = line == 0
        cells.forEachIndexed { i, cell -> cell.bind(items.getOrNull(line * columns.count + i)) }
        requestLayout()
    }

    override fun arrange(width: Float): Float {
        val top = if (first) MediaColumns.GAP else 0f
        cells.forEachIndexed { i, cell -> place(cell, columns.left(i), top, columns.cell.toFloat(), cell.high(columns.cell.toFloat())) }
        return top + columns.step
    }
}

/** An outlined ha-card: the picture or the class's icon, square or 2:3, over the title. */
internal class MediaCell(ctx: VitroCardContext, pictures: MediaPictures, taps: MediaTaps) : PlacedGroup(ctx, mirrors = false) {
    private val theme = ctx.theme
    private val picture = put(MediaPicture(ctx, pictures))
    private val icon = put(MdiIconView(ctx.context))
    private val title = put(mediaText(ctx, PageSize.L, theme.primaryTextColor))
    private val border = theme.drawnBorderPx(ctx.dp) / ctx.dp
    private val size = ctx.pageCssPx(PageSize.L)
    private val portrait get() = (parent as? MediaLine)?.portrait == true
    private var item: MediaItem? = null

    init {
        background = HaCardDrawable().apply {
            cornerRadius = theme.cardBorderRadiusDp * ctx.dp
            setColor(theme.cardBackgroundColor)
            setStroke(theme.drawnBorderPx(ctx.dp), theme.cardBorderColor)
        }
        applyHaRipple(this, theme.cardBorderRadiusDp * ctx.dp, theme.dark)
        setOnClickListener { item?.let(taps::open) }
        picture.standIn = ::showIcon
    }

    private fun showIcon() {
        icon.setIcon(item?.icon ?: return, theme.secondaryTextColor)
        icon.visibility = VISIBLE
    }

    fun bind(item: MediaItem?) {
        this.item = item
        visibility = if (item == null) INVISIBLE else VISIBLE
        picture.bind(item?.thumbnail, item?.mediaClass != "app" && item?.mediaClass != "directory")
        icon.visibility = GONE
        if (item == null) return
        if (item.thumbnail == null) showIcon()
        title.setLine(ctx, item.title, ctx.pageSize(PageSize.L), LINE)
        VitroAccess.role(this, A11yRole.BUTTON, item.title)
    }

    fun high(width: Float) = high(ctx, width, portrait)

    override fun arrange(width: Float): Float {
        val inner = width - 2 * border
        val square = thumbnail(width, border, portrait)
        // `.centered-image { margin: 0 8px }`. The box is placed by its edges, so only the left one moves it.
        val inset = if (picture.fills) 0f else 8f
        place(picture, border + inset, border, inner - inset * 2, square)
        place(icon, border + (inner - ICON) / 2, border + (square - ICON) / 2, ICON, ICON)
        place(title, border + 16, border + square + 16, inner - 16, size * LINE)
        return high(width)
    }

    companion object {
        fun high(ctx: VitroCardContext, width: Float, portrait: Boolean): Float {
            val border = ctx.theme.drawnBorderPx(ctx.dp) / ctx.dp
            return 2 * border + thumbnail(width, border, portrait) + 16 + ctx.pageCssPx(PageSize.L) * LINE + 16
        }

        private fun thumbnail(width: Float, border: Float, portrait: Boolean) = (width - 2 * border) * if (portrait) 1.5f else 1f

        /** 40 % of the 175 px cell, whatever the cell's own width. */
        private const val ICON = 70f
        private const val LINE = 1.6f
    }
}

/** One row of a list: the picture, a play button or the class's icon, then the title. It runs in the page's direction. */
internal class MediaRow(
    ctx: VitroCardContext, pictures: MediaPictures, private val taps: MediaTaps, private val images: Boolean, private val modern: Boolean,
) : PlacedGroup(ctx, mirrors = true) {
    private val theme = ctx.theme
    private val picture = put(MediaPicture(ctx, pictures))
    private val icon = put(MdiIconView(ctx.context))
    private val title = put(mediaText(ctx, PageSize.M, theme.primaryTextColor).apply { (this as? GeckoCutText)?.pageParagraph = true })

    /** Only a folder that also plays has two things to tap. */
    private val play = put(FrameLayout(ctx.context).apply { applyHaRipple(this, 999f, theme.dark) })
    private val size = ctx.pageCssPx(PageSize.M)
    private var item: MediaItem? = null

    init {
        picture.corners = 4f
        applyHaRipple(this, 0f, theme.dark)
        setOnClickListener { item?.let(taps::open) }
        play.setOnClickListener { item?.let(taps::play) }
        picture.standIn = ::showIcon
        // ha-list-item's own letters stand apart (`letter-spacing: 0.009375em`).
        if (!modern) title.letterSpacing = 0.009375f
    }

    private fun showIcon() {
        val item = item ?: return
        if (item.canPlay) icon.setIcon("mdi:play", if (modern) theme.primaryTextColor else theme.secondaryTextColor) else icon.setIcon(item.icon, theme.secondaryTextColor)
        icon.visibility = VISIBLE
    }

    fun bind(item: MediaItem) {
        this.item = item
        val shown = item.thumbnail.takeIf { images }
        picture.bind(shown, false)
        if (shown == null) showIcon() else icon.visibility = GONE
        play.visibility = if (shown == null && item.canPlay && item.canExpand) VISIBLE else GONE
        if (play.visibility == VISIBLE) VitroAccess.role(play, A11yRole.BUTTON, HaText.ui("ui.components.media-browser.play-media"))
        title.setLine(ctx, item.title, ctx.pageSize(PageSize.M), LINE, right = pageRtl(this))
        VitroAccess.role(this, A11yRole.BUTTON, item.title)
    }

    override fun arrange(width: Float): Float {
        val graphic = if (images) 56f else 40f
        val high = if (!images) 48f else if (modern) 64f else 72f
        val side = if (modern) 16f else 20f
        val top = (high - graphic) / 2
        place(picture, side, top, graphic, graphic)
        // The older rows with pictures drew a class's icon as large as one, and kept the button at its top.
        val glyph = if (!modern && images && item?.canPlay != true) graphic else 24f
        val button = if (!modern && images) top else (high - 40) / 2
        place(icon, side + (graphic - glyph) / 2, if (glyph == graphic) top else button + 8, glyph, glyph)
        place(play, side + (graphic - 40) / 2, button, 40f, 40f)
        val text = side + graphic + 16
        place(title, text, (high - size * LINE) / 2, width - text - side, size * LINE)
        return high
    }

    private companion object {
        const val LINE = 1.6f
    }
}

/** The words for what this player can't use, in italics. Nothing to tap. */
internal class MediaRest(ctx: VitroCardContext, private val images: Boolean, private val modern: Boolean) : PlacedGroup(ctx, mirrors = true) {
    private val title = put(restText(ctx).apply { (this as? GeckoCutText)?.pageParagraph = true })
    private val size = ctx.pageCssPx(PageSize.M)
    var above = 0f

    init {
        if (!modern) title.letterSpacing = 0.009375f
    }

    fun bind(count: Int) = title.setLine(ctx, notShown(count), ctx.pageSize(PageSize.M), 1.6f, right = pageRtl(this))

    override fun arrange(width: Float): Float {
        val high = (if (!images) 48f else if (modern) 64f else 72f) + if (modern) 0 else 16
        val start = 16 + (if (images) 56f else 40f) + 16
        place(title, start, above + (high - size * 1.6f) / 2, width - start - 16, size * 1.6f)
        return above + high
    }

    companion object {
        fun notShown(count: Int) = HaText.ui("ui.components.media-browser.not_shown", mapOf("count" to count))

        fun restText(ctx: VitroCardContext) = mediaText(ctx, PageSize.M, ctx.theme.secondaryTextColor).apply {
            setTypeface(typeface, Typeface.ITALIC)
        }
    }
}
