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
import android.view.MotionEvent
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

    /** Once the card has asked, later state changes leave its estimate alone. */
    var started = false
        private set

    /** Whether it still waits for the answer, for as long as the card asks for one. */
    private var waits: (() -> Boolean)? = null
    private var counting = false
    private val reveal = Runnable {
        counting = false
        if (!canShow()) return@Runnable end()
        shapes = Shapes().also { card.overlay.add(it) }
        ctx.session.loadingSlots?.announce(card.cardScope.build.viewIndex)
    }

    /** While the card asks, it may wait ([waits]). One behind a condition or on a page nobody sees doesn't ask. */
    fun follow(waits: () -> Boolean): () -> Unit = ctx.whileShown.hold {
        started = true
        this.waits = waits
        count()
        val stop = {
            this.waits = null
            end()
        }
        stop
    }

    /** Starts the half second: as the card asks, as its state says there's something to wait for, and as it's seen again. */
    fun count() {
        if (counting || shapes != null || !canShow()) return
        val loading = ctx.session.loadingSlots ?: return
        loading.rooms.add(this)
        counting = true
        ctx.main.postDelayed(reveal, 500L)
    }

    private fun canShow() = card.failure == null && !card.paused && card.isShown && waits?.invoke() == true

    /** No timer or shapes while the card is out of sight, even if its page hides while it is scrolled off. */
    fun visibilityChanged() = if (canShow()) count() else end()

    /** The answer is in, the wait stopped, or the card went away. */
    fun end() {
        ctx.session.loadingSlots?.rooms?.remove(this)
        ctx.main.removeCallbacks(reveal)
        counting = false
        shapes?.let {
            standIn().removeOnLayoutChangeListener(it.layout)
            card.overlay.remove(it)
        }
        shapes = null
    }

    /** Whether the shapes show (tests). */
    internal val shows: Boolean get() = shapes != null

    private val room = Rect()

    private fun locate(): Boolean {
        val view = standIn()
        if (view.visibility != View.INVISIBLE || view.width == 0 || view.height == 0) return false
        var parent = view.parent
        while (parent !== card) parent = parent?.parent ?: return false
        room.set(0, 0, view.width, view.height)
        card.offsetDescendantRectToMyCoords(view, room)
        return true
    }

    // Android skips an invisible child and offers its tap to the card. Keep that finger out of
    // the card's gesture handler even if the answer arrives before UP. Parents can still scroll.
    private var downInRoom = false

    fun consumes(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downInRoom = (counting || shapes != null) && (card.isClickable || card.isLongClickable) &&
                locate() && room.contains(event.x.toInt(), event.y.toInt())
        }
        return downInRoom
    }

    private inner class Shapes : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var pieces = shapesOf(standIn(), ctx.dp)
        val layout = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            pieces = shapesOf(view, ctx.dp)
            invalidateSelf()
        }

        init {
            setBounds(0, 0, Int.MAX_VALUE / 2, Int.MAX_VALUE / 2)
            standIn().addOnLayoutChangeListener(layout)
        }

        override fun draw(canvas: Canvas) {
            if (!locate()) return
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
internal fun shapesOf(room: View, dp: Float): List<Piece> {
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
