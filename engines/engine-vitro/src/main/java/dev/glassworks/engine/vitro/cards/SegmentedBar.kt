/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener

/**
 * `ha-segmented-bar`'s bar: each segment's share of the whole beside the one before, from the right in a right-to-left page, in a
 * [barPx] high strip with rounded corners in the middle of the view. Each edge is rounded where it falls, as GeckoView rounds it. The
 * segments are views of their own, as high as this view: a strip of 12 px is hard to hit with a finger, and TalkBack reads each.
 */
internal class SegmentedBar(context: Context, private val barPx: Float, private val onTap: (String) -> Unit) : ViewGroup(context) {
    /** [value] is more than 0. [said] is what TalkBack reads of it, before its share (HA's tooltip, which takes a pointer, has both). */
    data class Segment(val entityId: String, val value: Double, val color: Int, val said: String)

    private var segments: List<Segment> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strip = Path()
    private val pieces = ArrayList<Path>()
    private val box = RectF()

    var trackColor: Int = Color.TRANSPARENT
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The strip's corners, px. */
    var radius: Float = 0f
        set(v) { if (field != v) { field = v; place(); invalidate() } }

    init { setWillNotDraw(false) }

    /** How many times the parts were laid out anew (tests). */
    internal var changes = 0
        private set

    fun show(segments: List<Segment>) {
        if (segments == this.segments) return
        changes++
        this.segments = segments
        while (childCount > segments.size) removeViewAt(childCount - 1)
        while (childCount < segments.size) addView(segmentView(childCount))
        val total = segments.sumOf { it.value }
        for ((i, s) in segments.withIndex()) getChildAt(i).contentDescription = "${s.said}, ${HaFormat.formatPercent(100 * s.value / total, 1)}"
        // New shares move the segments in the same strip: nothing around it is laid out again.
        place()
        invalidate()
    }

    private fun segmentView(index: Int) = View(context).apply {
        isClickable = true
        setGuardedClickListener { segments.getOrNull(index)?.let { onTap(it.entityId) } }
        VitroAccess.role(this, A11yRole.BUTTON)
    }

    /** Each segment's start and end, px from the left. */
    internal fun edges(): List<Pair<Int, Int>> {
        val total = segments.sumOf { it.value }
        val rtl = pageRtl(this)
        var before = 0.0
        return segments.map {
            val from = ExactOrigin.roundHalfUp(width * before / total)
            before += it.value
            val to = ExactOrigin.roundHalfUp(width * before / total)
            if (rtl) width - to to width - from else from to to
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place()

    private fun place() {
        pieces.clear()
        strip.reset()
        if (width == 0 || height == 0) return
        val top = ExactOrigin.roundHalfUp((height - barPx) / 2.0).toFloat()
        val bottom = top + ExactOrigin.roundHalfUp(barPx.toDouble())
        box.set(0f, top, width.toFloat(), bottom)
        strip.addRoundRect(box, radius, radius, Path.Direction.CW)
        for ((i, edge) in edges().withIndex()) {
            val (from, to) = edge
            getChildAt(i).layout(from, 0, to, height)
            val piece = Path()
            if (to > from) {
                piece.addRect(from.toFloat(), top, to.toFloat(), bottom, Path.Direction.CW)
                piece.op(strip, Path.Op.INTERSECT)
            }
            pieces += piece
        }
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = trackColor
        canvas.drawPath(strip, paint)
        for ((i, piece) in pieces.withIndex()) {
            paint.color = segments[i].color
            canvas.drawPath(piece, paint)
        }
    }

    override fun hasOverlappingRendering(): Boolean = true
}
