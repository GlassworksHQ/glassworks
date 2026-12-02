/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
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
 * the spill there, and here the spill lies over the page. So a replayed card paints its content and its border but not its
 * fill ([dev.glassworks.engine.vitro.ui.HaCardDrawable]): an opaque tile fill over the page hid the island's own text
 * ("Front Door", under the "Patio Heater" tile that spilled onto it), where HA draws it over the tile. The fill's place
 * shows the island's own backdrop instead, which is what lies under the island's card; a dark card (#1c1c1c) and the
 * page behind it (#111) are 0.06 apart in the region gate's scale (limit 0.10) and under pixelmatch's threshold.
 *
 * Only the replayed card's own surface leaves its fill out ([replayedCard], [skipsFillOf]): a view under it that records
 * its display list during the replay (it was dirty) would otherwise cache a list without its fill, and draw that in every
 * normal frame after. That covers a solid [dev.glassworks.engine.vitro.ui.HaCardDrawable], a card_mod gradient one and a
 * [dev.glassworks.engine.vitro.ui.CssBackgroundDrawable] layer under it; a surface of any other drawable still paints its fill.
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
 *   whose extent (its box and every view under it, each as its own transform draws it) doesn't reach the island isn't
 *   either. An island that isn't shown, or whose card lets nothing through, holds no cards and watches none.
 * - The cards are found again when a card view attaches or detaches anywhere ([treeChanged]), not on every layout pass; a
 *   layout pass only measures their extents again. The search is one walk down the tree, once per change.
 * - A card with a surface in it (an island, a camera) is never replayed: a SurfaceView drawn twice has two places in
 *   the window for one surface.
 * - It ignores the clips of the card's ancestors (a rounded card's `clipToOutline`, a swipe-card's off-page clip) and the
 *   card's own outline: the card is drawn into the island's box as it is, whole. Only the island's own clip (its outline)
 *   applies.
 * - A throw, in setup or in a card's draw, is reported once ([VitroFailures]) and ends the replay of that card for good
 *   ([CardSurface.replayFailed]), or of the whole island for one in the setup; the island itself isn't failed by it.
 */
internal class IslandSpill(private val island: WebIslandCardView) {
    /** The cards to replay, in draw order, as last found ([rebuild]), and each one's extent in its own coordinates. */
    private var cards = NO_CARDS
    private var extents = NO_EXTENTS
    private var count = 0

    /** A card view attached or detached since [cards] was found ([treeChanged]). */
    private var stale = true

    /** [epoch] when [cards] was found. */
    private var seenEpoch = -1

    /** A layout pass ran since [extents] was measured. */
    private var extentsStale = false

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

    /** A layout pass ran: the cards' extents are measured again when next needed. */
    fun onLayout() {
        extentsStale = true
    }

    /** The island left the window: it holds none of the cards. */
    fun onDetached() {
        drop()
        signature = 0
    }

    /** Holds no cards and watches none. */
    private fun drop() {
        unwatch()
        cards = NO_CARDS
        extents = NO_EXTENTS
        count = 0
        stale = true
    }

    /** The cards and their extents, up to date, when something may let through. */
    private fun refresh() {
        if (stale || seenEpoch != epoch) rebuild()
        else if (extentsStale) measure()
    }

    /** The native cards that come before the island and paint past their edges, as last found: tests. */
    internal fun cards(): List<CardSurface> {
        refresh()
        return (0 until count).mapNotNull { cards[it] }
    }

    /**
     * Before a frame ([WebIslandCardView]'s pre-draw): the island records again when what it would draw changed. Reads
     * each card's place, size, alpha, shown and culled state, and what the island's card lets through. Main thread.
     */
    fun check() {
        if (off || !island.isShown) return
        try {
            val through = island.letsThrough()
            var h = 0
            if (through < NOTHING) {
                // Nothing lets through: no cards held, none watched.
                if (count != 0 || cards.isNotEmpty()) drop()
            } else {
                refresh()
                h = 17 + Math.round(through * 255)
                island.getLocationInWindow(here)
                for (i in 0 until count) {
                    val card = cards[i] ?: continue
                    h *= 31
                    if (!replayable(card)) continue
                    card.getLocationInWindow(there)
                    val dx = there[0] - here[0]
                    val dy = there[1] - here[1]
                    if (!reaches(i, dx, dy)) continue
                    h += 1 + System.identityHashCode(card) + dx * 7 + dy * 13 + card.width * 3 + card.height * 5 + Math.round(card.alpha * 255) * 11 +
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
        // Where the canvas goes back to: saved with the first change to it, and a save is what [restoreToCount] undoes.
        var saved = -1
        replaying = true
        planned = 0
        try {
            val through = island.letsThrough()
            if (through < NOTHING) return
            refresh()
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
                if (!replayable(card)) continue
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
            saved = canvas.save()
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
                // Each card is placed from the island's corner: a save of its own, or the next card's offset adds to this one's.
                val mark = canvas.save()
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
                    replayedCard = card
                    card.draw(canvas)
                } catch (e: Exception) {
                    // A card that can't be drawn a second time is left where it is, once reported.
                    card.replayFailed = true
                    unwatch(card)
                    VitroFailures.report("replay", card.cardType, e)
                } finally {
                    replayedCard = null
                    canvas.restoreToCount(mark)
                }
            }
        } catch (e: Exception) {
            fail(e)
        } finally {
            if (saved >= 0) canvas.restoreToCount(saved)
            replayedCard = null
            replaying = false
        }
    }

    /** The cards before [island] that paint past their edges: its pre-draw reads them, [replay] draws them. */
    private fun rebuild() {
        unwatch()
        stale = false
        seenEpoch = epoch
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
        cards = if (count == 0) NO_CARDS else arrayOfNulls(count)
        extents = if (count == 0) NO_EXTENTS else IntArray(count * 4)
        for (i in 0 until count) {
            cards[i] = found[i]
            watch(found[i])
        }
        measure()
    }

    /** Each card's extent: its box and every view's under it, as each one's own transform draws it. */
    private fun measure() {
        extentsStale = false
        val box = RectF()
        val m = Matrix()
        for (i in 0 until count) {
            val card = cards[i] ?: continue
            box.set(0f, 0f, card.width.toFloat(), card.height.toFloat())
            m.reset()
            extent(card, m, box)
            extents[4 * i] = Math.floor(box.left.toDouble()).toInt()
            extents[4 * i + 1] = Math.floor(box.top.toDouble()).toInt()
            extents[4 * i + 2] = Math.ceil(box.right.toDouble()).toInt()
            extents[4 * i + 3] = Math.ceil(box.bottom.toDouble()).toInt()
        }
    }

    /** Whether the island was reached: nothing after it comes before it. */
    private fun walk(group: ViewGroup, ancestors: Set<View>, inSpill: Boolean, out: MutableList<CardSurface>): Boolean {
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c === island) return true
            // Hidden views stay in: [replayable] reads whether one is shown, and showing one needs no new search.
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
            if (c is ViewGroup) walk(c, ancestors, spills, out)
        }
        return false
    }

    /** [v] is, or holds, a view that composites on a surface of its own. */
    private fun hasSurface(v: View): Boolean =
        v is WebIslandCardView || v is SurfaceView || v is TextureView ||
            (v is ViewGroup && (0 until v.childCount).any { hasSurface(v.getChildAt(it)) })

    private val corners = RectF()

    /**
     * [box] grown by every view's box under [v], in the coordinates of the card the walk started from: [toCard] takes
     * [v]'s own coordinates there, and each child adds its place (less the group's scroll), its translation, and its
     * scale, rotation and pivot ([View.getMatrix]).
     */
    private fun extent(v: View, toCard: Matrix, box: RectF) {
        if (v !is ViewGroup) return
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c.visibility == View.GONE) continue
            val m = Matrix(toCard)
            m.preTranslate(c.left - v.scrollX + c.translationX, c.top - v.scrollY + c.translationY)
            m.preConcat(c.matrix)
            corners.set(0f, 0f, c.width.toFloat(), c.height.toFloat())
            m.mapRect(corners)
            box.union(corners)
            extent(c, m, box)
        }
    }

    /** Whether card [i], drawn at ([dx], [dy]) from the island, paints anywhere in it. */
    private fun reaches(i: Int, dx: Int, dy: Int): Boolean =
        dx + extents[4 * i] < island.width && dx + extents[4 * i + 2] > 0 &&
            dy + extents[4 * i + 1] < island.height && dy + extents[4 * i + 3] > 0

    /** Whether [card] is drawn now at all: shown, not culled, not too faint to see, and sized. */
    private fun replayable(card: CardSurface): Boolean =
        card.isShown && !card.culled && !card.replayFailed && card.alpha >= NOTHING && card.width > 0 && card.height > 0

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
        drop()
        VitroFailures.report("replay", island.cardType, e)
        runCatching { island.invalidate() }
    }

    companion object {
        private val NO_CARDS = arrayOfNulls<CardSurface>(0)
        private val NO_EXTENTS = IntArray(0)

        /**
         * Counts the card views that attached to or detached from a window ([treeChanged]): an island finds its cards again
         * when it moved on. Every card view bumps it, which is what any card appearing, going or moving does. Main thread.
         */
        @JvmStatic
        internal var epoch = 0
            private set

        /** A card view attached or detached: every island looks for its cards again before it next draws one. */
        @JvmStatic
        internal fun treeChanged() {
            epoch++
        }

        /** Under this share, what an island's card lets through isn't worth drawing anything for. */
        const val NOTHING = 0.004f

        /** Set while [replay] draws: a card drawn there doesn't tell the islands it is drawn again ([CardSurface.draw]). Main thread. */
        @JvmStatic
        internal var replaying = false

        /**
         * The card [replay] is drawing right now, null outside it. Only that card's own surface leaves its fill out
         * ([skipsFillOf]); everything under it that records a display list while the replay runs (a nested card, a chip
         * a swipe-card clips) keeps its fill, because Android caches that list and draws it again in every normal frame.
         * Main thread.
         */
        @JvmStatic
        internal var replayedCard: View? = null

        /**
         * Whether [background] is the surface of the card being replayed ([replayedCard]), so it paints its border and not
         * its fill. The drawable's owner is found through its callbacks, up through any [android.graphics.drawable.LayerDrawable]
         * it sits in, to the view. Anything else (a nested card's surface, a drawable no view holds) paints whole.
         */
        @JvmStatic
        internal fun skipsFillOf(background: android.graphics.drawable.Drawable): Boolean {
            val card = replayedCard ?: return false
            var owner: android.graphics.drawable.Drawable.Callback? = background.callback
            while (owner is android.graphics.drawable.Drawable) owner = owner.callback
            return owner === card
        }
    }
}
