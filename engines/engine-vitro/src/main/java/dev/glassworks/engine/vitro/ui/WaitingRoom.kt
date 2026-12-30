/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.WeatherIconView
import dev.glassworks.engine.vitro.cards.componentInk

/** One view in the place of several, such as a list's rows: the shapes they'd have, from its own top left corner. */
internal interface StandInShapes {
    fun shapes(): List<Piece>
}

/**
 * The part of a card that waits for its first read: [standIn] has the room the answer will fill, INVISIBLE, so no paint, touch,
 * focus or TalkBack gets to it. The rest of the card shows and works from its first frame. After half a second gray shapes
 * stand over that part alone, as Home Assistant has them over the whole card. Main thread.
 */
internal class WaitingRoom(private val card: CardSurface, private val standIn: () -> View) {
    private val ctx = card.surfaceContext
    private var shapes: Shapes? = null
    private val reveal = Runnable {
        if (shapes != null) return@Runnable
        shapes = Shapes().also { card.overlay.add(it) }
        if (card.isShown) ctx.session.loadingSlots?.announce(card.cardScope.build.viewIndex)
    }

    /** Counts from each time the card asks, while it [waits]. A card on a page or behind a condition nobody sees has no timer. */
    fun follow(waits: () -> Boolean): () -> Unit = ctx.whileShown.hold {
        if (waits()) ctx.main.postDelayed(reveal, 500L)
        val stop = { ctx.main.removeCallbacks(reveal) }
        stop
    }

    /** The answer is in, failed, or may never come. */
    fun end() {
        ctx.main.removeCallbacks(reveal)
        shapes?.let { card.overlay.remove(it) }
        shapes = null
    }

    /** Whether the shapes show (tests). */
    internal val shows: Boolean get() = shapes != null

    private inner class Shapes : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val room = Rect()
        private var made = Rect()
        private var pieces: List<Piece> = emptyList()

        init { setBounds(0, 0, Int.MAX_VALUE / 2, Int.MAX_VALUE / 2) }

        override fun draw(canvas: Canvas) {
            val view = standIn()
            if (view.visibility != View.INVISIBLE || view.width == 0 || view.height == 0) return
            room.set(0, 0, view.width, view.height)
            card.offsetDescendantRectToMyCoords(view, room)
            if (room != made) {
                made = Rect(room)
                pieces = shapesOf(view, ctx.dp)
            }
            paint.color = ctx.componentInk("ha-skeleton-color") ?: ctx.componentInk("ha-color-fill-neutral-normal-resting")
                ?: ctx.theme.color("ha-color-fill-neutral-normal-resting")
            val saved = canvas.save()
            canvas.clipRect(room)
            canvas.translate(room.left.toFloat(), room.top.toFloat())
            for (piece in pieces) piece.draw(canvas, paint)
            canvas.restoreToCount(saved)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Drawable's")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

/** A shape for each text, icon and chart laid out in [room], from its top left corner. */
private fun shapesOf(room: View, dp: Float): List<Piece> {
    val parts = ArrayList<Piece>()
    fun round(x: Float, y: Float, size: Float) { parts += Piece(x, y, size, size, size / 2) }
    fun visit(v: View, x: Float, y: Float) {
        if (v !== room && v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) return
        when (v) {
            is StandInShapes -> v.shapes().mapTo(parts) { it.copy(x = x + it.x, y = y + it.y) }
            is ChartView -> parts += Piece(x, y, v.width.toFloat(), v.height.toFloat(), 0f)
            is WeatherIconView, is MdiIconView -> minOf(v.width, v.height).toFloat().let { round(x + (v.width - it) / 2, y + (v.height - it) / 2, it) }
            is TextView -> v.layout?.takeIf { it.text.isNotEmpty() }?.let { text ->
                val h = minOf(v.height.toFloat(), v.textSize * 0.75f)
                parts += Piece(x + v.totalPaddingLeft + text.getLineLeft(0), y + v.totalPaddingTop + (text.height - h) / 2,
                    text.getLineWidth(0).coerceAtMost(v.width.toFloat()), h, 4f * dp)
            }
            is ViewGroup -> for (i in 0 until v.childCount) v.getChildAt(i).let { visit(it, x + it.x - v.scrollX, y + it.y - v.scrollY) }
        }
    }
    visit(room, 0f, 0f)
    return parts
}
