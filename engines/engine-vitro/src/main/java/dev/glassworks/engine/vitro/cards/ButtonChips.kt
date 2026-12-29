/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren

/**
 * `hui-buttons-base`'s chip: its [icon] 8 px in and 18 px wide, its [label] 8 px on, and 16 px after it; without an
 * icon 16 px at both ends. The lengths are added up uncut and each edge is rounded once, as GeckoView lays them out.
 */
@SuppressLint("ViewConstructor")
internal class ButtonChip(private val ctx: VitroCardContext, private val icon: MdiIconView?, val label: TextView) : ViewGroup(ctx.context) {
    private val dp = ctx.dp.toDouble()
    private val beforeLabel = (if (icon != null) 34 else 16) * dp
    private val afterLabel = 16 * dp

    /** Where its line starts it, less the px that's drawn at ([ChipLines]). */
    var originFraction = 0f

    /** Its top in the row, device px, uncut. */
    var exactTopPx = 0.0

    init {
        clipToPadding = false
        icon?.let(::addView)
        addView(label)
    }

    private var picture: RowBadgePicture? = null

    fun setPicture(url: String?, entityId: String) {
        if (url == null && picture == null) return
        (picture ?: RowBadgePicture(this, sizeCss = 18f).also { picture = it }).bind(ctx, url, entityId)
    }

    // The glyph stays available until a picture arrives and whenever one fails to load.
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child === icon && picture?.draw(canvas, child.left, child.top, child.width) == true) return false
        return super.drawChild(canvas, child, drawingTime)
    }

    private val textPx: Double
        get() = GeckoTextCut.appUnitsPerDevPx(ctx.dp).let { per -> GeckoTextCut.cachedAdvances(label.text, label.paint, per).sum().toDouble() / per }

    /** Its width uncut, device px, where it has the room. */
    fun exactWidthPx(): Double = beforeLabel + textPx + afterLabel

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val exact = exactWidthPx()
        val own = ExactOrigin.roundHalfUp(exact)
        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthMeasureSpec)
            MeasureSpec.AT_MOST -> minOf(own, MeasureSpec.getSize(widthMeasureSpec))
            else -> own
        }
        val side = ExactOrigin.roundHalfUp(18 * dp)
        icon?.measure(MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY))
        // A line that has its whole room isn't cut for the part of a px its view is narrower.
        val room = ExactOrigin.roundHalfUp(width - beforeLabel - afterLabel).coerceAtLeast(0)
        label.measure(if (width >= exact - 1) any else MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), any)
        setMeasuredDimension(width, resolveSize(maxOf(side, label.measuredHeight), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun put(v: View, exactLeft: Double) {
            val left = ExactOrigin.snap(originFraction, exactLeft)
            val top = (b - t - v.measuredHeight) / 2
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
        icon?.let { put(it, 8 * dp) }
        put(label, beforeLabel)
        mirrorChildren(this)
    }
}

/**
 * `hui-buttons-base`'s `.ha-scrollbar`: its chips 8 px apart in lines 8 px apart, [side] CSS px in from its sides and
 * [top] and [bottom] from its ends (`display: flex; flex-wrap: wrap`), or all in one line that scrolls ([wraps] false).
 */
@SuppressLint("ViewConstructor")
internal class ChipLines(
    ctx: VitroCardContext, private val chips: List<ButtonChip>, var wraps: Boolean,
    private val side: Float = 0f, private val top: Float = 0f, private val bottom: Float = 0f,
) : ViewGroup(ctx.context) {
    private val dp = ctx.dp.toDouble()
    private var edges = IntArray(0)

    /** Its height uncut, device px. */
    var exactHeightPx = 0.0
        private set

    init { chips.forEach(::addView) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        // In one line the padding belongs outside the scroller.
        val side = if (wraps) this.side else 0f
        val top = if (wraps) this.top else 0f
        val bottom = if (wraps) this.bottom else 0f
        val bounded = wraps && mode != MeasureSpec.UNSPECIFIED
        val origin = ExactOrigin.of(this)
        val room = if (bounded) (MeasureSpec.getSize(widthMeasureSpec) - 2 * side * dp).coerceAtLeast(0.0) else Double.MAX_VALUE
        if (edges.size != 4 * chips.size) edges = IntArray(4 * chips.size)
        var x = 0.0
        var line = 0
        var widest = 0.0
        for ((i, chip) in chips.withIndex()) {
            val width = minOf(chip.exactWidthPx(), room)
            if (x > 0 && x + 8 * dp + width > room + 0.01) {
                line++
                x = 0.0
            }
            if (x > 0) x += 8 * dp
            val left = side * dp + x
            chip.exactTopPx = (top + line * 40) * dp
            edges[4 * i] = ExactOrigin.snap(origin, left)
            edges[4 * i + 1] = ExactOrigin.roundHalfUp(chip.exactTopPx)
            edges[4 * i + 2] = ExactOrigin.snap(origin, left + width)
            edges[4 * i + 3] = ExactOrigin.roundHalfUp(chip.exactTopPx + 32 * dp)
            chip.originFraction = ExactOrigin.fraction(origin + left)
            chip.measure(
                MeasureSpec.makeMeasureSpec(edges[4 * i + 2] - edges[4 * i], MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(edges[4 * i + 3] - edges[4 * i + 1], MeasureSpec.EXACTLY),
            )
            x += width
            widest = maxOf(widest, x)
        }
        exactHeightPx = (top + bottom + if (chips.isEmpty()) 0 else line * 40 + 32) * dp
        setMeasuredDimension(
            // A scroller wider than its line stretches it: a right-to-left one starts at the scroller's right.
            if (bounded || mode == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else ExactOrigin.roundHalfUp(widest + 2 * side * dp),
            ExactOrigin.roundHalfUp(exactHeightPx),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for ((i, chip) in chips.withIndex()) chip.layout(edges[4 * i], edges[4 * i + 1], edges[4 * i + 2], edges[4 * i + 3])
        mirrorChildren(this)
    }
}
