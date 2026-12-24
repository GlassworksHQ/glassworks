/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import dev.glassworks.brand.Tokens
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

/**
 * The left rail of setup (#63 round 2): rows, some under a group (Home Assistant, Panes). A group shows
 * its rows while one of them is selected and folds to one row otherwise. Tapping a row selects it;
 * tapping a folded group selects its first open row. Main thread.
 */
class GroupedRail(context: Context) : LinearLayout(context) {

    /** The dot before a row's name. */
    enum class Mark { DONE, CURRENT, PENDING, NONE }

    /** One row. [group]: the group it sits under, or null. [enabled]: it can be tapped. */
    data class Row(
        val id: String, val title: String, val group: String? = null, val mark: Mark = Mark.NONE,
        val enabled: Boolean = true,
    )

    var onTap: ((String) -> Unit)? = null

    /** The rows last bound, in order, with their marks. */
    var rows: List<Row> = emptyList()
        private set

    /** Row heights and the gap between rows, in dp. */
    var rowDp = 39f
    var childDp = 34f
    var gapDp = 4f

    /**
     * The rows side by side, each as wide as its name: a strip across a phone held upright, in a horizontal scroll.
     * An open group's rows follow it, as they do under it in a column. Takes effect at the next [bind].
     */
    var horizontal = false
        set(v) { field = v; orientation = if (v) HORIZONTAL else VERTICAL }

    private val g = Glass(context)

    init { orientation = VERTICAL }

    /** The selected row's view, or the open group's: what a strip scrolls into view. */
    var current: View? = null
        private set

    private var boundKey: BoundKey? = null

    private data class BoundKey(
        val rows: List<Row>,
        val groups: Map<String, String>,
        val selected: String?,
        val horizontal: Boolean,
        val rowDp: Float,
        val childDp: Float,
        val gapDp: Float,
    )

    /** Draws [rows] with [selected] picked; [groups] names each group (id to title). */
    fun bind(rows: List<Row>, groups: Map<String, String>, selected: String?) {
        val key = BoundKey(rows, groups, selected, horizontal, rowDp, childDp, gapDp)
        if (key == boundKey && childCount > 0) return
        boundKey = key
        removeAllViews()
        current = null
        this.rows = rows
        val open = rows.firstOrNull { it.id == selected }?.group
        var i = 0
        while (i < rows.size) {
            val r = rows[i]
            val group = r.group
            if (group == null) {
                add(row(r.title, r.mark, selected == r.id, child = false, enabled = r.enabled) { onTap?.invoke(r.id) })
                i++
                continue
            }
            val members = rows.drop(i).takeWhile { it.group == group }
            val mark = when {
                open == group -> Mark.CURRENT
                members.all { it.mark == Mark.DONE } -> Mark.DONE
                members.any { it.mark == Mark.CURRENT } -> Mark.CURRENT
                members.all { it.mark == Mark.NONE } -> Mark.NONE
                else -> Mark.PENDING
            }
            val first = members.firstOrNull { it.enabled && it.mark != Mark.DONE } ?: members.firstOrNull { it.enabled }
            add(row(groups[group] ?: group, mark, selected = false, child = false, enabled = first != null, emphasis = open == group) { first?.let { onTap?.invoke(it.id) } })
            if (open == group) members.forEach { m ->
                add(row(m.title, m.mark, selected == m.id, child = true, enabled = m.enabled) { onTap?.invoke(m.id) })
            }
            i += members.size
        }
    }

    private fun add(v: View) {
        if (v.isSelected) current = v
        val child = v.tag == CHILD
        val lp = LayoutParams(if (horizontal) -2 else -1, g.px(if (child) childDp else rowDp))
        if (childCount > 0) { if (horizontal) lp.marginStart = g.px(gapDp) else lp.topMargin = g.px(gapDp) }
        if (horizontal) lp.gravity = Gravity.CENTER_VERTICAL
        addView(v, lp)
    }

    private fun row(title: String, mark: Mark, selected: Boolean, child: Boolean, enabled: Boolean, emphasis: Boolean = false, onClick: () -> Unit) =
        LinearLayout(context).apply {
            tag = if (child) CHILD else null
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(g.px(if (child && !horizontal) 36f else if (horizontal) 12f else 15f), 0, g.px(12f), 0)
            if (mark != Mark.NONE) addView(Dot(context, mark), LayoutParams(g.px(if (child) 7f else 9f), g.px(if (child) 7f else 9f)).apply { marginEnd = g.px(13f) })
            val color = when {
                selected || emphasis || mark == Mark.CURRENT -> Glass.TX
                mark == Mark.PENDING -> Glass.FA
                else -> Glass.MU
            }
            addView(g.text(if (child) 15f else 16.5f, color).apply { text = title; setSingleLine(); ellipsize = TextUtils.TruncateAt.END },
                if (horizontal) LayoutParams(-2, -2) else LayoutParams(0, -2, 1f))
            background = if (selected) g.surface(Tokens.R_PANE.toFloat()) else null
            isSelected = selected
            contentDescription = title
            if (enabled) { isClickable = true; setOnClickListener { onClick() } }
        }

    /** Done: green. Current: sky to violet. Pending: a dashed ring. */
    private class Dot(context: Context, private val mark: Mark) : View(context) {
        private val dp = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(c: Canvas) {
            val r = width / 2f
            p.shader = null; p.pathEffect = null; p.style = Paint.Style.FILL
            when (mark) {
                Mark.DONE -> { p.color = Glass.GREEN; c.drawCircle(r, r, r, p) }
                Mark.CURRENT -> {
                    p.color = Color.WHITE
                    p.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), Glass.SKY, Glass.VIOLET, Shader.TileMode.CLAMP)
                    c.drawCircle(r, r, r, p)
                }
                Mark.PENDING -> {
                    p.style = Paint.Style.STROKE; p.color = Glass.FA; p.strokeWidth = 1.5f * dp
                    p.pathEffect = DashPathEffect(floatArrayOf(2f * dp, 1.6f * dp), 0f)
                    c.drawCircle(r, r, r - dp, p)
                }
                Mark.NONE -> {}
            }
        }
    }

    companion object {
        private const val CHILD = "child"
    }
}
