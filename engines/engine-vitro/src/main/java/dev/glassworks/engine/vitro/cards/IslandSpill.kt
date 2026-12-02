/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.os.SystemClock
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
 * What a card that runs past its edges paints onto an island, handed to the island's page to paint under its card.
 *
 * Home Assistant paints in DOM order, so a later card's `ha-card` lies over an earlier card's spill, and its content over
 * that: a layout-card's second tile that runs onto the next section (a `1fr` column at its card's min-content) is hidden
 * by an opaque card there, and shows through one whose `ha-card` is transparent (`card_mod: background: none`, Bubble
 * Card's pill, which leaves the rest of its card empty) or translucent (the Glass theme's 4.5% white), under the card's
 * own text and icons. Native cards paint in that order already. An island doesn't: its page is a GeckoView SurfaceView,
 * which punches a hole in the window where it sits, and Gecko paints an opaque canvas in it (the page paints what lies
 * under the card itself, [WebIslandCardView.themeCss]), so whatever an earlier card spilled onto the island is cut away.
 *
 * The page can't be made transparent, so it is given the spill to paint: [render] draws the earlier spilling cards,
 * clipped to the island, into a bitmap the island's size, and the island sends it to its page
 * ([WebIslandCardView.sendSpill]), which lays it over its backdrop and under everything else (`#vitro-spill`). The page's
 * own `ha-card`, with its card_mod, Bubble Card's own styles or the Glass fill, then lies over it, and the card's text
 * and icons over that, as in HA. Drawn over the page instead (an earlier build), a spilling tile's opaque fill hid the
 * island's text and icons where HA shows them over the tile (#1404: `x-sections-island-cardmod-dark` and `-light`), and a
 * Bubble Card's pill lay under the alarm chip next to it, where in HA it lies over it (#1221).
 *
 * What it costs, and what it leaves out:
 *
 * - A bitmap the island's size and a PNG, only for an island some card spills onto, again only when what it would draw
 *   changed, at most every [MIN_GAP_MS]; a bitmap equal to the last one sent isn't sent again.
 * - [check] runs before every frame (the island's pre-draw), reads each card's place, size, alpha, shown and culled state,
 *   and what lies between it and the island, and renders again when any of them changed. A card that records itself again
 *   (its state changed, or a view inside it) says so through [CardSurface.replayWatchers].
 * - A card [CardSurface.culled] by the masonry view's culling, hidden, or too faint to see isn't drawn, and a card whose
 *   extent (its box and every view under it, each as its own transform draws it) doesn't reach the island isn't either.
 *   An island that isn't shown, a view-sized one, or one whose page isn't connected holds no cards and watches none.
 * - The cards round the island that don't hold the spilling card lie over it in HA (a stack's card, the island's
 *   section's): their fills are counted ([between]); one that isn't one color hides it.
 * - The cards are found again when a card view attaches or detaches anywhere ([treeChanged]), not on every layout pass; a
 *   layout pass only measures their extents again. The search is one walk down the tree, once per change.
 * - A card with a surface in it (an island, a camera) is never drawn: its surface isn't in its software drawing.
 * - It ignores the clips of the card's ancestors (a rounded card's `clipToOutline`, a swipe-card's off-page clip) and the
 *   card's own outline and elevation shadow: the card is drawn into the island's box as its software drawing is, whole.
 * - A throw, in setup or in a card's draw, is reported once ([VitroFailures]) and ends the drawing of that card for good
 *   ([CardSurface.replayFailed]), or of the whole island for one in the setup; the island itself isn't failed by it.
 */
internal class IslandSpill(private val island: WebIslandCardView) {
    /** The cards to draw, in draw order, as last found ([rebuild]), and each one's extent in its own coordinates. */
    private var cards = NO_CARDS
    private var extents = NO_EXTENTS
    private var count = 0

    /** A card view attached or detached since [cards] was found ([treeChanged]). */
    private var stale = true

    /** [epoch] when [cards] was found. */
    private var seenEpoch = -1

    /** A layout pass ran since [extents] was measured. */
    private var extentsStale = false

    /** A throw ended the spill for this island. */
    private var off = false

    /** What the last [check] read of the cards and the island: when it differs, the spill is rendered again. */
    private var signature = 0

    private val here = IntArray(2)
    private val there = IntArray(2)

    /** The cards the last render drew (their indexes in [cards]) and where: tests. */
    private var plan = IntArray(0)
    private var planned = 0
    private var drawn = IntArray(0)

    /** Where the last render drew each card, from the island's top left corner. */
    internal fun drawnOffsets(): List<Pair<Int, Int>> = (0 until planned).map { drawn[2 * it] to drawn[2 * it + 1] }

    /** The renders that drew at least one card. */
    internal var recordings = 0
        private set

    /** The spill the page was last given ([WebIslandCardView.sendSpill]); null when it was given none. */
    private var sent: Bitmap? = null

    /** The page was told it has a spill, which a [render] with nothing to draw takes away. */
    private var pageHasSpill = false

    /** A [render] is posted. */
    private var pending = false

    /** When the last [render] ran ([SystemClock.uptimeMillis]). */
    private var lastRender = Long.MIN_VALUE / 2

    private val renderTask = Runnable { pending = false; render() }

    /** A card of the list records itself again: what the page was given of it is old. */
    private val watcher = Runnable { schedule() }

    /** A layout pass ran: the cards' extents are measured again when next needed. */
    fun onLayout() {
        extentsStale = true
    }

    /** The island left the window: it holds none of the cards, and renders nothing until it is back. */
    fun onDetached() {
        drop()
        signature = 0
        if (pending) island.removeCallbacks(renderTask)
        pending = false
        sent?.recycle()
        sent = null
        pageHasSpill = false
    }

    /**
     * A page connected: it is given the spill as it is now, if there is one. A page clears its own as its bridge opens
     * (one handed over from an earlier build of the card had that build's), so nothing is sent for none. Main thread.
     */
    fun pageConnected() {
        sent?.recycle()
        sent = null
        pageHasSpill = false
        schedule()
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
     * Before a frame ([WebIslandCardView]'s pre-draw): the spill is rendered again when what it would draw changed. Reads
     * each card's place, size, alpha, shown and culled state, what lies between it and the island, and the island's size.
     * Main thread.
     */
    fun check() {
        if (off) return
        try {
            var h = 0
            if (!island.isShown || !island.spillWanted()) {
                // Nothing to give a page: no cards held, none watched.
                if (count != 0 || cards.isNotEmpty()) drop()
            } else {
                refresh()
                h = 17 + island.width * 3 + island.height * 5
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
                        Math.round(between(card) * 255) * 17 +
                        extents[4 * i] + extents[4 * i + 1] * 3 + extents[4 * i + 2] * 5 + extents[4 * i + 3] * 7
                }
                h = h or 1
            }
            if (h != signature) {
                signature = h
                schedule()
            }
        } catch (e: Exception) {
            fail(e)
        }
    }

    /** A [render] soon: on the next turn of the main thread, and no sooner than [MIN_GAP_MS] after the last one. */
    private fun schedule() {
        if (pending || off) return
        pending = true
        val wait = (lastRender + MIN_GAP_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        island.postDelayed(renderTask, wait)
    }

    /**
     * Draws the spill and gives it to the page: the cards before the island that reach into it, as the fills between
     * them and the island let them through, in a bitmap the island's size. Nothing to draw takes away what the page was
     * given; the same pixels as last time aren't sent again. Main thread.
     */
    internal fun render() {
        lastRender = SystemClock.uptimeMillis()
        if (off) return
        val bitmap = try {
            if (island.isShown && island.spillWanted()) paint() else null
        } catch (e: Exception) {
            fail(e)
            null
        }
        if (bitmap == null) {
            sent?.recycle()
            sent = null
            if (pageHasSpill) {
                pageHasSpill = false
                island.sendSpill(null)
            }
            return
        }
        val last = sent
        if (pageHasSpill && last != null && last.sameAs(bitmap)) {
            bitmap.recycle()
            return
        }
        last?.recycle()
        sent = bitmap
        pageHasSpill = true
        island.sendSpill(bitmap)
    }

    /** The spill as the page is to paint it, or null when no card reaches into the island. */
    private fun paint(): Bitmap? {
        planned = 0
        val w = island.width
        val h = island.height
        if (w <= 0 || h <= 0 || !island.isAttachedToWindow) return null
        refresh()
        if (count == 0) return null
        island.getLocationInWindow(here)
        if (plan.size < count) {
            plan = IntArray(count)
            drawn = IntArray(2 * count)
            through = FloatArray(count)
        }
        for (i in 0 until count) {
            val card = cards[i] ?: continue
            if (!replayable(card)) continue
            card.getLocationInWindow(there)
            val dx = there[0] - here[0]
            val dy = there[1] - here[1]
            if (!reaches(i, dx, dy)) continue
            val lets = between(card)
            if (lets < NOTHING) continue
            drawn[2 * planned] = dx
            drawn[2 * planned + 1] = dy
            through[planned] = lets
            plan[planned++] = i
        }
        if (planned == 0) return null
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        recordings++
        replaying = true
        try {
            for (k in 0 until planned) {
                val i = plan[k]
                val card = cards[i] ?: continue
                // Each card placed from the island's corner, with a save of its own.
                val mark = canvas.save()
                try {
                    canvas.translate(drawn[2 * k].toFloat(), drawn[2 * k + 1].toFloat())
                    // A card with an alpha of its own, or under a translucent card round the island: a layer as big as
                    // the card's extent.
                    val alpha = Math.round(card.alpha * through[k] * 255)
                    if (alpha < 255) {
                        canvas.saveLayerAlpha(
                            extents[4 * i].toFloat(), extents[4 * i + 1].toFloat(), extents[4 * i + 2].toFloat(), extents[4 * i + 3].toFloat(), alpha,
                        )
                    }
                    card.draw(canvas)
                } catch (e: Exception) {
                    // A card that can't be drawn a second time is left out from now on, once reported.
                    card.replayFailed = true
                    unwatch(card)
                    VitroFailures.report("replay", card.cardType, e)
                } finally {
                    canvas.restoreToCount(mark)
                }
            }
        } finally {
            replaying = false
        }
        return bitmap
    }

    /** What each planned card is let through ([between]), by its place in [plan]. */
    private var through = FloatArray(0)

    /**
     * How much of [card] the cards round the island let through, of those that don't hold [card]: HA paints each of them
     * over what an earlier card spilled, and the island's page paints them as its backdrop, under the spill. A card round
     * the island whose fill isn't one color (a gradient) hides it, as it can't be told; the island's own card is the
     * page's to paint, over the spill.
     */
    private fun between(card: View): Float {
        var lets = 1f
        var p = island.parent
        while (p is View && lets >= NOTHING) {
            if (p is CardSurface) {
                if (holds(p, card)) break
                val fill = p.surfaceFill() ?: return 0f
                lets *= 1f - Color.alpha(fill) / 255f * (p.activeCardMod.opacity ?: 1f).coerceIn(0f, 1f)
            }
            p = p.parent
        }
        return lets
    }

    /** Whether [group] holds [v], at any depth. */
    private fun holds(group: View, v: View): Boolean {
        var p = v.parent
        while (p is View) {
            if (p === group) return true
            p = p.parent
        }
        return false
    }

    /** The cards before [island] that paint past their edges: its pre-draw reads them, [render] draws them. */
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

    /** Setup threw: reported once, and the island's page is given no spill from now on (and loses the one it has). */
    private fun fail(e: Exception) {
        off = true
        drop()
        VitroFailures.report("replay", island.cardType, e)
        sent?.recycle()
        sent = null
        if (pageHasSpill) {
            pageHasSpill = false
            runCatching { island.sendSpill(null) }
        }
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

        /** Under this share, what the cards round an island let through isn't worth drawing anything for. */
        const val NOTHING = 0.004f

        /** The shortest time between two renders of one island's spill: a card that animates costs a PNG this often. */
        const val MIN_GAP_MS = 100L

        /** Set while [render] draws: a card drawn there doesn't tell the islands it is drawn again ([CardSurface.draw]). Main thread. */
        @JvmStatic
        internal var replaying = false
    }
}
