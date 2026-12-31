/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.Piece
import dev.glassworks.engine.vitro.ui.StandInShapes
import dev.glassworks.engine.vitro.ui.WaitingRoom
import dev.glassworks.engine.vitro.ui.shapesOf

/** A calendar's days, whose words wait for its events. */
internal interface CalendarDaysWait {
    /** The views with the words, each inside this one. */
    val words: List<View>

    /** Hides them. Their room, and the box and lines around them, stay. */
    fun hold() = words.forEach { it.visibility = View.INVISIBLE }
}

/**
 * The calendar card until every calendar has answered for the days it shows. From January hui-calendar-card lays the new days
 * out at once and stands gray shapes in for their words after half a second (`SkeletonLoadingController`), again each time it
 * shows other days. Before, a spinner covers the card. Main thread.
 */
internal class CalendarFirstRead(private val card: CardSurface, private val body: FrameLayout, private val waits: () -> Boolean) {
    val showsDays = HaRelease.hasReported(HaChange.CARD_READ_SPACE, card.surfaceContext.haConfig())
    private val standIn = StandIn()
    val room = WaitingRoom(card) { standIn }
    private var stop: (() -> Unit)? = null

    /** The card asks for its events. Other days while it already waits go on waiting: the shapes stay up. */
    fun ask() {
        if (!showsDays) return
        if (stop == null) stop = room.follow(waits) else room.count()
    }

    /** It no longer asks. */
    fun end() {
        stop?.invoke()
        stop = null
    }

    /** [days] is in [body]: its words wait, or show. A card as tall as its events keeps its height until they're in. */
    fun drawn(days: View, waiting: Boolean, height: Int) {
        body.minimumHeight = if (waiting) height else 0
        if (!waiting) return room.end()
        (days as? CalendarDaysWait)?.hold()
        body.addView(standIn, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** Over the days, never drawn or touched itself: where the shapes for their words go. */
    private inner class StandIn : View(card.context), StandInShapes {
        init { visibility = INVISIBLE }

        /** The days alone say how tall they are. */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            fun of(spec: Int) = if (MeasureSpec.getMode(spec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(spec) else 0
            setMeasuredDimension(of(widthMeasureSpec), of(heightMeasureSpec))
        }

        override fun shapes(): List<Piece> {
            val days = body.getChildAt(0) as? CalendarDaysWait ?: return emptyList()
            return days.words.flatMap { words ->
                val x = words.x + (days as View).x
                val y = words.y + days.y
                // A month's weeks scroll in their own box, so what's over or under it isn't seen.
                shapesOf(words, card.surfaceContext.dp).mapNotNull { p ->
                    val top = p.y.coerceAtLeast(0f)
                    val bottom = (p.y + p.height).coerceAtMost(words.height.toFloat())
                    if (bottom <= top) null else p.copy(x = x + p.x, y = y + top, height = bottom - top)
                }
            }
        }
    }
}
