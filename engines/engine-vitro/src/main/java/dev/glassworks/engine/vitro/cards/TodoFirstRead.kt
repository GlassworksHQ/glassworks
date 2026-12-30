/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.Piece
import dev.glassworks.engine.vitro.ui.StandInShapes
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.WaitingRoom
import dev.glassworks.engine.vitro.ui.pageRtl

/**
 * The to-do card until its first list is in. From January hui-todo-list-card lays out as many hidden rows as the list's state
 * says are to do, at most 50 and whatever `due_date_period` leaves out, and says "No unchecked items" only once it knows.
 * Before, an empty list stands there. Main thread.
 */
internal class TodoFirstRead(private val ctx: VitroCardContext, private val room: WaitingRoom) {
    val reservesSpace = HaRelease.hasReported(HaChange.CARD_READ_SPACE, ctx.haConfig())
    var received = false

    /** `_itemsFailed`: neither the last subscription nor the read after it was answered. */
    private var failed = false

    /** The count when the card first asks, or the first count after that. */
    private var count: Int? = null
    private var available = false

    /** The list may still come, and nothing in it shows yet. An item added meanwhile is in the answer. */
    val waits: Boolean get() = reservesSpace && !received && !failed

    /** How many rows stand in for the list's own. */
    val rows: Int get() = if (waits) count ?: 0 else 0

    /** A list with no items says so. One that waits only keeps the room for it, if the state is 0. */
    val saysEmpty: Boolean get() = !reservesSpace || received || waits && count == 0

    /** The list's state now; true when the card has to lay its rows out again. */
    fun follow(state: EntityState?): Boolean {
        available = state != null && !state.isUnavailable && state.state != "unknown"
        // An unavailable list may never send its items.
        if (available) room.count() else room.end()
        if (!waits || room.started && count != null) return false
        val number = state?.state?.let(HaFormat::jsNumber)?.takeIf { it >= 0 && it % 1.0 == 0.0 } ?: return false
        val next = number.coerceAtMost(MAX_ROWS).toInt()
        if (next == count) return false
        count = next
        return true
    }

    /** Called as the card comes on the page. */
    fun begin(): () -> Unit = room.follow { waits && available }

    /** A new request, with a new wait for it. True when the card has to lay its rows out again. */
    fun ask(): Boolean {
        if (!failed) return false
        failed = false
        if (available) room.count()
        return waits
    }

    /** True when the card has to lay its rows out again: there's nothing to wait for. */
    fun fail(): Boolean = waits.also {
        failed = true
        room.end()
    }

    /** [rows] rows in [box], as one view; its height, CSS px. */
    fun fill(box: LinearLayout, like: TodoRows): FloatArray {
        val row = like.rowHeightCss(TodoItem("", "", completed = false))
        box.removeAllViews()
        box.addView(StandInRows(ctx, rows, row), LinearLayout.LayoutParams(MATCH_PARENT, 0))
        return floatArrayOf(row * rows)
    }

    class StandInRows(private val ctx: VitroCardContext, val count: Int, val rowCss: Float) : View(ctx.context), StandInShapes {
        /** A checkbox and a line of text for each. */
        override fun shapes(): List<Piece> {
            val dp = ctx.dp
            val rtl = pageRtl(this)
            val size = ctx.pageCssPx(PageSize.M)
            val line = 0.75f * size * dp
            fun piece(start: Float, width: Float, middle: Float, height: Float) =
                Piece(if (rtl) this.width - start - width else start, middle - height / 2, width, height, 4f * dp)
            return (0 until count).flatMap { i ->
                val middle = (i + 0.5f) * rowCss * dp
                val text = minOf(TEXTS[i % TEXTS.size] * size * dp, width - 84f * dp).coerceAtLeast(0f)
                listOf(piece(20f * dp, 20f * dp, middle, 20f * dp), piece(64f * dp, text, middle, line))
            }
        }
    }

    private companion object {
        const val MAX_ROWS = 50.0

        /** The widths of HA's stand-in names (14, 9, 18 and 11 letters x), in ems: 108, 69, 139 and 85 px at 14. */
        val TEXTS = floatArrayOf(7.71f, 4.93f, 9.93f, 6.07f)
    }
}
