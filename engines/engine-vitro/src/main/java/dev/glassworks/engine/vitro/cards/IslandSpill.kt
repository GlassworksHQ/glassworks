/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.VitroView

/**
 * What a card that runs past its edges paints over an island's card that lets it through.
 *
 * Home Assistant paints in DOM order, so a later card's `ha-card` lies over an earlier card's spill: a layout-card's
 * second tile that runs onto the next section (a `1fr` column at its card's min-content) is hidden by an opaque card
 * there, and shows through one whose `ha-card` is transparent (`card_mod: background: none`) or translucent (the Glass
 * theme's 4.5% white). Native cards paint in that order already. An island doesn't: its page is a GeckoView
 * SurfaceView, which punches a hole in the window where it sits, and Gecko paints an opaque canvas in it (the page
 * paints what lies under the card itself, [WebIslandCardView.themeCss]), so whatever an earlier card spilled onto the
 * island is cut away, whatever the island's card lets through.
 *
 * The page can't be made transparent, so the spill is painted again over the island, after its hole is punched: the
 * island's [WebIslandCardView.dispatchDraw] runs [replay], which draws the earlier spilling cards clipped to the
 * island, as much of them as the island's card lets through. Anything drawn after a SurfaceView in the window's own
 * canvas lies over it. What stays different from HA is the order inside the island's box: the island's own ink lies over
 * the spill there, and here the spill lies over the page.
 */
internal object IslandSpill {
    /** Under this share, what an island's card lets through isn't worth a layer per card each frame. */
    private const val NOTHING = 0.004f

    /** Set while [replay] draws: an island inside a card that is replayed draws no replay of its own. */
    private var replaying = false

    /**
     * The native cards that paint past their own edges and come before [island] in draw order, the order HA paints
     * in (the cards of a [SpillsPastEdges] view, such as layout-card's tiles, and a card whose [CardSurface.contentSpills]
     * is set), each a card of its own so that a replay draws it alone. A card with an island, a camera or another
     * surface in it is left out: a SurfaceView drawn twice has two places in the window for one surface.
     */
    fun cardsBefore(island: View): List<CardSurface> {
        val root = (generateSequence(island.parent) { it.parent }.firstOrNull { it is VitroView } ?: island.rootView) as? ViewGroup
            ?: return emptyList()
        val ancestors = HashSet<View>()
        var p: ViewParent? = island.parent
        while (p is View) {
            ancestors += p
            p = p.parent
        }
        val out = ArrayList<CardSurface>()
        walk(root, island, ancestors, false, out)
        return out
    }

    /** Whether [island] was reached: nothing after it comes before it. */
    private fun walk(group: ViewGroup, island: View, ancestors: Set<View>, inSpill: Boolean, out: MutableList<CardSurface>): Boolean {
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c === island) return true
            if (c.visibility != View.VISIBLE) continue
            val spills = inSpill || c is SpillsPastEdges
            if (c in ancestors) {
                // The island is in it: what comes before the island inside it is before it.
                if (walk(c as ViewGroup, island, ancestors, spills, out)) return true
                continue
            }
            if (c is CardSurface && (spills || c.contentSpills)) {
                if (!hasSurface(c)) out += c
                continue
            }
            if (c is ViewGroup) walk(c, island, ancestors, spills, out)
        }
        return false
    }

    /** [v] is, or holds, a view that composites on a surface of its own. */
    private fun hasSurface(v: View): Boolean =
        v is WebIslandCardView || v is SurfaceView || v is TextureView ||
            (v is ViewGroup && (0 until v.childCount).any { hasSurface(v.getChildAt(it)) })

    /**
     * Draws, over [island]'s page, the cards before it that reach into it, each at [through] (how much of what lies
     * under the island its card lets through, 0..1) times its own alpha. [canvas] is the island's.
     */
    fun replay(island: View, canvas: Canvas, through: Float) {
        if (replaying || through < NOTHING || !island.isAttachedToWindow || island.width <= 0 || island.height <= 0) return
        val cards = cardsBefore(island)
        if (cards.isEmpty()) return
        val here = IntArray(2)
        val there = IntArray(2)
        island.getLocationInWindow(here)
        replaying = true
        try {
            for (card in cards) {
                if (card.width <= 0 || card.height <= 0) continue
                card.getLocationInWindow(there)
                val dx = there[0] - here[0]
                val dy = there[1] - here[1]
                // A card whose box misses the island paints nothing in it, unless its content runs past its box.
                if (!card.contentSpills && (dx >= island.width || dy >= island.height || dx + card.width <= 0 || dy + card.height <= 0)) continue
                val saved = canvas.saveCount
                try {
                    canvas.clipRect(0, 0, island.width, island.height)
                    canvas.translate(dx.toFloat(), dy.toFloat())
                    val alpha = (through * card.alpha).coerceIn(0f, 1f)
                    if (alpha < 1f) {
                        // The island's box, in the card's coordinates: the layer is as big as what shows of the card.
                        canvas.saveLayerAlpha(-dx.toFloat(), -dy.toFloat(), (island.width - dx).toFloat(), (island.height - dy).toFloat(), Math.round(alpha * 255))
                    }
                    card.draw(canvas)
                } catch (e: Exception) {
                    // A card that can't paint a second time stays where it is: the island isn't the one to fail.
                } finally {
                    canvas.restoreToCount(saved)
                }
            }
        } finally {
            replaying = false
        }
    }
}
