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
import dev.glassworks.engine.vitro.VitroFailures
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
 *
 * What it costs, and what it leaves out:
 *
 * - The replay is *recorded* into the island's display list, so it is part of every frame that replays that list. It is
 *   one layer for all the cards, one more for a card that has an alpha of its own, none when the island's card lets
 *   everything through; an island with nothing to replay records nothing.
 * - A recording holds the cards' places, so it goes stale when one moves without the island changing: [check] runs
 *   before every frame (the island's pre-draw), reads each card's place, size, alpha, shown and culled state, and
 *   asks the island to record again when any of them changed. A card that records itself again (its state changed) says
 *   so through [CardSurface.replayWatchers].
 * - A card [CardSurface.culled] by the masonry view's culling, hidden, or too faint to see isn't replayed, and a card
 *   whose extent (its box and every view under it) doesn't reach the island isn't either.
 * - A card with a surface in it (an island, a camera) is never replayed: a SurfaceView drawn twice has two places in
 *   the window for one surface.
 * - It ignores the clips of the card's ancestors (a rounded card's `clipToOutline`, a swipe-card's off-page clip) and the
 *   card's own outline: the card is drawn into the island's box as it is, whole. Only the island's own clip (its outline)
 *   applies.
 * - A throw, in setup or in a card's draw, is reported once ([VitroFailures]) and ends the replay of that card (of the
 *   whole island, for one in the setup); the island itself isn't failed by it.
 */
internal class IslandSpill(private val island: WebIslandCardView) {
    /** The cards to replay, in draw order, as last found ([rebuild]), and each one's extent in its own coordinates. */
    private var cards = arrayOfNulls<CardSurface>(0)
    private var extents = IntArray(0)
    private var dead = BooleanArray(0)
    private var count = 0

    /** The tree changed since [cards] was found. */
    private var stale = true

    /** A throw ended the replay for this island. */
    private var off = false

    /** What the last [check] read of the cards and the island's card: when it differs, the island records again. */
    private var signature = 0

    private val here = IntArray(2)
    private val there = IntArray(2)

    /** The cards this island draws (their indexes in [cards]) and where, in this recording: tests. */
    private var plan = IntArray(0)
    private var planned = 0
    private var drawn = IntArray(0)

    /** Where the last recording drew each card, from the island's top left corner. */
    internal fun drawnOffsets(): List<Pair<Int, Int>> = (0 until planned).map { drawn[2 * it] to drawn[2 * it + 1] }

    /** The recordings that drew at least one card. */
    internal var recordings = 0
        private set

    /** A card of the list records itself again: what the island recorded of it is old. */
    private val watcher = Runnable { island.invalidate() }

    /** The tree under the window changed (a layout pass): the cards are found again when next needed. */
    fun onTreeChanged() {
        stale = true
    }

    /** The island left the window: it holds none of the cards. */
    fun onDetached() {
        unwatch()
        count = 0
        stale = true
        signature = 0
    }

    /** The native cards that come before the island and paint past their edges, as last found: tests. */
    internal fun cards(): List<CardSurface> {
        if (stale) rebuild()
        return (0 until count).mapNotNull { cards[it] }
    }

    /**
     * Before a frame ([WebIslandCardView]'s pre-draw): the island records again when what it would draw changed. Reads
     * each card's place, size, alpha, shown and culled state, and what the island's card lets through. Main thread.
     */
    fun check() {
        if (off || !island.isAttachedToWindow) return
        try {
            val through = island.letsThrough()
            var h = 0
            if (through >= NOTHING) {
                if (stale) rebuild()
                h = 17 + Math.round(through * 255)
                island.getLocationInWindow(here)
                for (i in 0 until count) {
                    val card = cards[i] ?: continue
                    h *= 31
                    if (dead[i] || !replayable(card)) continue
                    card.getLocationInWindow(there)
                    val dx = there[0] - here[0]
                    val dy = there[1] - here[1]
                    if (!reaches(i, dx, dy)) continue
                    h += 1 + dx * 7 + dy * 13 + card.width * 3 + card.height * 5 + Math.round(card.alpha * 255) * 11 +
                        extents[4 * i] + extents[4 * i + 1] * 3 + extents[4 * i + 2] * 5 + extents[4 * i + 3] * 7
                }
                h = h or 1
            }
            if (h != signature) {
                signature = h
                island.invalidate()
            }
        } catch (e: Exception) {
            fail(e)
        }
    }

    /**
     * Draws the cards before the island that reach into it over its page, as much as its card lets through. [canvas] is
     * the island's, drawn after its page.
     */
    fun replay(canvas: Canvas) {
        if (off || replaying || !island.isAttachedToWindow || island.width <= 0 || island.height <= 0) return
        val saved = canvas.saveCount
        replaying = true
        planned = 0
        try {
            val through = island.letsThrough()
            if (through < NOTHING) return
            if (stale) rebuild()
            if (count == 0) return
            val w = island.width
            val h = island.height
            island.getLocationInWindow(here)
            if (plan.size < count) {
                plan = IntArray(count)
                drawn = IntArray(2 * count)
            }
            planned = 0
            var left = Int.MAX_VALUE
            var top = Int.MAX_VALUE
            var right = Int.MIN_VALUE
            var bottom = Int.MIN_VALUE
            for (i in 0 until count) {
                val card = cards[i] ?: continue
                if (dead[i] || !replayable(card)) continue
                card.getLocationInWindow(there)
                val dx = there[0] - here[0]
                val dy = there[1] - here[1]
                if (!reaches(i, dx, dy)) continue
                drawn[2 * planned] = dx
                drawn[2 * planned + 1] = dy
                plan[planned++] = i
                left = minOf(left, dx + extents[4 * i])
                top = minOf(top, dy + extents[4 * i + 1])
                right = maxOf(right, dx + extents[4 * i + 2])
                bottom = maxOf(bottom, dy + extents[4 * i + 3])
            }
            if (planned == 0) return
            recordings++
            canvas.clipRect(0, 0, w, h)
            // One layer for all the cards, as big as what shows of them, and none when the card lets everything through.
            val alpha = Math.round(through * 255)
            if (alpha < 255) {
                canvas.saveLayerAlpha(
                    maxOf(left, 0).toFloat(), maxOf(top, 0).toFloat(), minOf(right, w).toFloat(), minOf(bottom, h).toFloat(), alpha,
                )
            }
            for (k in 0 until planned) {
                val i = plan[k]
                val card = cards[i] ?: continue
                val mark = canvas.saveCount
                try {
                    card.getLocationInWindow(there)
                    canvas.translate((there[0] - here[0]).toFloat(), (there[1] - here[1]).toFloat())
                    // A card with an alpha of its own: a layer of its own, as big as the card's extent.
                    val own = Math.round(card.alpha * 255)
                    if (own < 255) {
                        canvas.saveLayerAlpha(
                            extents[4 * i].toFloat(), extents[4 * i + 1].toFloat(), extents[4 * i + 2].toFloat(), extents[4 * i + 3].toFloat(), own,
                        )
                    }
                    card.draw(canvas)
                } catch (e: Exception) {
                    // A card that can't be drawn a second time is left where it is, once reported.
                    dead[i] = true
                    unwatch(card)
                    VitroFailures.report("replay", card.cardType, e)
                } finally {
                    canvas.restoreToCount(mark)
                }
            }
        } catch (e: Exception) {
            fail(e)
        } finally {
            canvas.restoreToCount(saved)
            replaying = false
        }
    }

    /** The cards before [island] that paint past their edges: its pre-draw reads them, [replay] draws them. */
    private fun rebuild() {
        unwatch()
        stale = false
        val found = ArrayList<CardSurface>(4)
        val root = (generateSequence(island.parent) { it.parent }.firstOrNull { it is VitroView } ?: island.rootView) as? ViewGroup
        if (root != null) {
            val ancestors = HashSet<View>()
            var p: ViewParent? = island.parent
            while (p is View) {
                ancestors += p
                p = p.parent
            }
            walk(root, ancestors, false, found)
        }
        count = found.size
        cards = arrayOfNulls(count)
        extents = IntArray(count * 4)
        dead = BooleanArray(count)
        val box = IntArray(4)
        for (i in 0 until count) {
            cards[i] = found[i]
            box[0] = 0; box[1] = 0; box[2] = found[i].width; box[3] = found[i].height
            extent(found[i], 0, 0, box)
            System.arraycopy(box, 0, extents, 4 * i, 4)
            watch(found[i])
        }
    }

    /** Whether the island was reached: nothing after it comes before it. */
    private fun walk(group: ViewGroup, ancestors: Set<View>, inSpill: Boolean, out: MutableList<CardSurface>): Boolean {
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c === island) return true
            if (c.visibility != View.VISIBLE) continue
            val spills = inSpill || c is SpillsPastEdges
            if (c in ancestors) {
                // The island is in it: what comes before the island inside it is before it.
                if (walk(c as ViewGroup, ancestors, spills, out)) return true
                continue
            }
            if (c is CardSurface && (spills || c.contentSpills)) {
                if (!hasSurface(c)) out += c
                continue
            }
            // Only where something below can paint past its edges.
            if (c is ViewGroup && (spills || VitroView.spillsPastCard(c))) walk(c, ancestors, spills, out)
        }
        return false
    }

    /** [v] is, or holds, a view that composites on a surface of its own. */
    private fun hasSurface(v: View): Boolean =
        v is WebIslandCardView || v is SurfaceView || v is TextureView ||
            (v is ViewGroup && (0 until v.childCount).any { hasSurface(v.getChildAt(it)) })

    /** [box] grown by [v]'s box and every view's under it, in the coordinates of the card it started from. */
    private fun extent(v: View, ox: Int, oy: Int, box: IntArray) {
        box[0] = minOf(box[0], ox)
        box[1] = minOf(box[1], oy)
        box[2] = maxOf(box[2], ox + v.width)
        box[3] = maxOf(box[3], oy + v.height)
        if (v !is ViewGroup) return
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c.visibility == View.GONE) continue
            extent(c, ox + c.left - v.scrollX, oy + c.top - v.scrollY, box)
        }
    }

    /** Whether card [i], drawn at ([dx], [dy]) from the island, paints anywhere in it. */
    private fun reaches(i: Int, dx: Int, dy: Int): Boolean =
        dx + extents[4 * i] < island.width && dx + extents[4 * i + 2] > 0 &&
            dy + extents[4 * i + 1] < island.height && dy + extents[4 * i + 3] > 0

    /** Whether [card] is drawn now at all: shown, not culled, not too faint to see, and sized. */
    private fun replayable(card: CardSurface): Boolean =
        card.isShown && !card.culled && card.alpha >= NOTHING && card.width > 0 && card.height > 0

    private fun watch(card: CardSurface) {
        (card.replayWatchers ?: ArrayList<Runnable>(1).also { card.replayWatchers = it }).add(watcher)
    }

    private fun unwatch(card: CardSurface) {
        card.replayWatchers?.let {
            it.remove(watcher)
            if (it.isEmpty()) card.replayWatchers = null
        }
    }

    private fun unwatch() {
        for (i in 0 until count) cards[i]?.let(::unwatch)
    }

    /** Setup threw: reported once, the island replays nothing from now on, and records again without it. */
    private fun fail(e: Exception) {
        off = true
        unwatch()
        count = 0
        VitroFailures.report("replay", island.cardType, e)
        runCatching { island.invalidate() }
    }

    companion object {
        /** Under this share, what an island's card lets through isn't worth drawing anything for. */
        const val NOTHING = 0.004f

        /** Set while [replay] draws: a card drawn there doesn't tell the islands it is drawn again ([CardSurface.draw]). Main thread. */
        @JvmStatic
        internal var replaying = false
    }
}
