/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver

/**
 * Measuring only: the shadows of all see-through cards in [space], the content that scrolls, drawn in one place behind them. Each card
 * then draws none itself and is a card like any other, with its layer and its outline clip. Places are found after a layout; before a
 * frame each card's own few values are compared.
 */
internal class ShadowPane(private val space: ViewGroup) : ViewTreeObserver.OnGlobalLayoutListener, ViewTreeObserver.OnPreDrawListener {
    private class Piece(val card: CardSurface, val surface: HaCardDrawable, val x: Int, val y: Int) {
        val left = card.left
        val top = card.top
        val width = card.width
        val height = card.height
        val alpha = card.alpha
        val shown = card.visibility

        fun changed() = card.left != left || card.top != top || card.width != width || card.height != height || card.alpha != alpha ||
            card.visibility != shown || card.translationX != 0f || card.translationY != 0f || card.scaleX != 1f || !surface.castsShadow

        fun same(o: Piece) = card === o.card && surface === o.surface && x == o.x && y == o.y && width == o.width && height == o.height
    }

    private var pieces: List<Piece> = emptyList()

    fun attach() {
        space.viewTreeObserver.addOnGlobalLayoutListener(this)
        space.viewTreeObserver.addOnPreDrawListener(this)
    }

    fun detach() {
        space.viewTreeObserver.removeOnGlobalLayoutListener(this)
        space.viewTreeObserver.removeOnPreDrawListener(this)
    }

    override fun onGlobalLayout() = find()

    override fun onPreDraw(): Boolean {
        for (p in pieces) if (p.changed()) { find(); break }
        return true
    }

    private fun find() {
        val now = ArrayList<Piece>(pieces.size)
        for (i in 0 until space.childCount) walk(space.getChildAt(i), 0, 0, now)
        if (now.size == pieces.size && now.indices.all { now[it].same(pieces[it]) }) { pieces = now; return }
        val had = pieces.associateBy { it.surface }
        pieces = now
        for (p in now) if (!p.surface.shadowElsewhere) p.elsewhere(true)
        val kept = now.mapTo(HashSet()) { it.surface }
        for ((s, p) in had) if (s !in kept) p.elsewhere(false)
        space.invalidate()
    }

    private fun Piece.elsewhere(on: Boolean) {
        surface.shadowElsewhere = on
        card.layerHostSpillChanged()
        card.invalidate()
    }

    private fun walk(v: View, ox: Int, oy: Int, into: ArrayList<Piece>) {
        if (v.visibility != View.VISIBLE) return
        val x = ox + v.left
        val y = oy + v.top
        if (v is CardSurface) {
            val s = v.background as? HaCardDrawable
            if (s != null && s.castsShadow) { if (v.width > 0 && v.height > 0) into += Piece(v, s, x, y); return }
            if (v.background != null) return
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), x - v.scrollX, y - v.scrollY, into)
    }

    fun draw(canvas: Canvas) {
        for (p in pieces) p.surface.castAt(canvas, p.x, p.y, p.width, p.height)
    }
}
