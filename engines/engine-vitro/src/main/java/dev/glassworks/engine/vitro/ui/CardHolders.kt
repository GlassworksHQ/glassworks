/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup
import java.util.WeakHashMap

/**
 * Where each thing that holds cards is on [ground], worked out once a frame and not again for every card in it: with 128 cards, each
 * one's whole way up took an NSPanel 4.6 ms in the glass, which does the same as this now ([CardGlass], with a clip of its own).
 */
internal class Holders(private val ground: View) {
    class Holder {
        var frame = 0
        var x = 0f
        var y = 0f
        var alpha = 1f
        var shown = true
        private var scrollX = 0
        private var scrollY = 0

        /** Something of this isn't as it was when it was last worked out. */
        var changed = true
            private set

        /** [v] is there now. */
        fun settle(v: View, x: Float, y: Float, alpha: Float, shown: Boolean, moved: Boolean) {
            changed = this.x != x || this.y != y || this.alpha != alpha || this.shown != shown || this.moved || moved || scrollX != v.scrollX || scrollY != v.scrollY
            this.x = x
            this.y = y
            this.alpha = alpha
            this.shown = shown
            this.moved = moved
            scrollX = v.scrollX
            scrollY = v.scrollY
        }

        /** It, or something that holds it, is moved, turned or scaled: its cards are looked at one by one. */
        var moved = false
    }

    private val all = WeakHashMap<View, Holder>()
    private var frame = 0

    fun next() { frame++ }

    fun of(v: View): Holder {
        val h = all.getOrPut(v) { Holder() }
        if (h.frame == frame) return h
        climbed++
        h.frame = frame
        val parent = v.parent as? ViewGroup
        if (v === ground || parent == null) return h.also { it.settle(v, 0f, 0f, 1f, shown = v === ground, moved = false) }
        val up = of(parent)
        h.settle(
            v, up.x + v.left - parent.scrollX, up.y + v.top - parent.scrollY, up.alpha * v.alpha,
            shown = up.shown && v.visibility == View.VISIBLE && (parent as? HaGridLayout)?.isHeldBack(v) != true, moved = up.moved || !v.matrix.isIdentity,
        )
        return h
    }

    companion object {
        /** Views looked at so far to find out where the cards are, each card's own aside (tests). */
        var climbed = 0
    }
}
