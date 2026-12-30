/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.cards.hasLayerUnsafeChild

/**
 * The hardware layers of a [VitroView]'s cards ([cacheCardAsLayer]): which cards get one on this device ([cardLayers]),
 * the layer budget of the view being built ([buildingLayers]), each card's layer check ([watch]), and the sizes
 * and limits those are decided by. [VitroView] owns one, for as long as it lives.
 *
 * Threading: main thread only, as the cards it looks after (their layout listeners run the checks). Only
 * [CardLayers.forDevice] may be read from any thread: it reads the device once per process. The budget's changes check
 * it ([VitroThreads], in tests).
 */
internal class LayerPool(context: Context) {
    /** The view's own resources (a view's are its context's): the display the budget is sized for. */
    private val resources = context.resources

    /**
     * Which cards get their own hardware layer, read once per process from the device's RAM ([CardLayers.forDevice]).
     * Tests set it.
     */
    var cardLayers: CardLayers = CardLayers.forDevice(context)

    /**
     * The card layers of the view being built ([cacheCardAsLayer]); null outside a build.
     * Set by VitroViewRouting.kt and BuildScheduler.kt, read by VitroCardBuilder.kt.
     */
    var buildingLayers: CardLayerBudget? = null
        set(value) {
            VitroThreads.assertMain("LayerPool.buildingLayers")
            field = value
        }

    /** Only panel views need enumeration ([follow]). Never hold a check here: its budget reaches the whole tree. */
    private val panelCards = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    private val isolatedByDrag = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    private val activeCardMovers = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    private val dragSiblingLayers = ArrayList<View>()
    private val liftedAncestors = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    private val pendingDragSiblings = ArrayDeque<View>()
    private val pendingRestores = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    private val main = Handler(Looper.getMainLooper())
    private var promoteScheduled = false
    private var promoteAnchor: View? = null
    private val cooldownTask = Runnable {
        clearDragSiblings()
        flushPendingRestores()
    }
    private val promoteSiblingTask = Runnable {
        promoteScheduled = false
        promoteAnchor = null
        if (isolatedByDrag.isEmpty()) {
            pendingDragSiblings.clear()
            return@Runnable
        }
        promoteOneDragSibling()
        if (pendingDragSiblings.isNotEmpty()) scheduleNextDragSibling(isolatedByDrag.firstOrNull())
    }

    private class LayerCheck(val pool: LayerPool, val budget: CardLayerBudget, val want: (View, Int, Int) -> Int)

    /** Keep the rule with the card so a spill or animation can find it directly. */
    fun watch(card: View, budget: CardLayerBudget, want: (View, Int, Int) -> Int) {
        card.setTag(R.id.vitro_layer_check, LayerCheck(this, budget, want))
        if (budget.parks) panelCards.add(card)
    }

    private fun checkFor(card: View) = (card.getTag(R.id.vitro_layer_check) as? LayerCheck)?.takeIf { it.pool === this }

    /** [card] takes its layer again by its rule; false when it has none ([cacheCardAsLayer]). */
    fun again(card: View): Boolean {
        val want = (checkFor(card) ?: return false).want(card, card.width, card.height)
        if (card.layerType != want) card.setLayerType(want, null)
        return true
    }

    /**
     * [card] is drawn anew in every frame for now ([moves]), or not any more: a layer would only add a detour, as all of it is
     * drawn into it each time (#4221). It keeps its share of the budget meanwhile. When [isolateSiblings] is true during a
     * finger drag on [CardLayers.BIG] panels, static sibling columns/sections are transiently cached so unlayered tiles in
     * other columns are not re-rasterized on every drag frame. False when it's no card of this view's.
     */
    fun moves(card: View, moves: Boolean, isolateSiblings: Boolean = false, staggerSiblings: Boolean = false): Boolean {
        checkFor(card) ?: return false
        if (!moves) {
            activeCardMovers.remove(card)
            if (isolateSiblings) {
                isolatedByDrag.remove(card)
                pendingRestores.add(card)
                for (a in liftedAncestors) pendingRestores.add(a)
                liftedAncestors.clear()
                if (isolatedByDrag.isEmpty()) {
                    cancelPendingPromotions()
                    if (dragSiblingLayers.isNotEmpty() || pendingRestores.isNotEmpty()) {
                        main.removeCallbacks(cooldownTask)
                        main.postDelayed(cooldownTask, DRAG_COOLDOWN_MS)
                    }
                }
                return true
            }
            val anc = liftedAncestors.toList()
            for (a in anc) if (!hasActiveMover(a)) {
                liftedAncestors.remove(a)
                if (a.parent != null) again(a)
            }
            return again(card)
        }
        activeCardMovers.add(card)
        pendingRestores.remove(card)
        if (card.layerType == View.LAYER_TYPE_HARDWARE) card.setLayerType(View.LAYER_TYPE_NONE, null)
        releaseLayersCovering(card)
        if (isolateSiblings && cardLayers == CardLayers.BIG) {
            main.removeCallbacks(cooldownTask)
            isolatedByDrag.add(card)
            cacheDragSiblings(card, staggerSiblings)
        }
        return true
    }

    private fun flushPendingRestores() {
        if (pendingRestores.isEmpty()) return
        val cards = pendingRestores.toList()
        pendingRestores.clear()
        for (c in cards) {
            if (!hasActiveMover(c) && c.parent != null) again(c)
        }
    }

    private fun cancelPendingPromotions() {
        pendingDragSiblings.clear()
        if (promoteScheduled) {
            promoteAnchor?.removeCallbacks(promoteSiblingTask)
            main.removeCallbacks(promoteSiblingTask)
            promoteScheduled = false
            promoteAnchor = null
        }
    }

    private fun scheduleNextDragSibling(anchor: View?) {
        if (promoteScheduled || pendingDragSiblings.isEmpty() || anchor == null) return
        promoteScheduled = true
        promoteAnchor = anchor
        if (anchor.isAttachedToWindow) anchor.postOnAnimationDelayed(promoteSiblingTask, 16L)
        else main.postDelayed(promoteSiblingTask, 16L)
    }

    private fun releaseLayersCovering(card: View) {
        var v: View? = card.parent as? View
        while (v != null && v !is VitroView) {
            pendingDragSiblings.remove(v)
            if (dragSiblingLayers.remove(v) && v.layerType == View.LAYER_TYPE_HARDWARE) {
                v.setLayerType(View.LAYER_TYPE_NONE, null)
            } else if (v.layerType == View.LAYER_TYPE_HARDWARE) {
                checkFor(v)?.let { check ->
                    v.setLayerType(View.LAYER_TYPE_NONE, null)
                    check.budget.release(v)
                    liftedAncestors.add(v)
                }
            }
            v = v.parent as? View
        }
        pendingDragSiblings.remove(card)
        dragSiblingLayers.remove(card)
    }

    internal fun hasActiveMover(v: View): Boolean {
        if (v in activeCardMovers) return true
        for (mover in activeCardMovers) {
            var p = mover.parent
            while (p is View) {
                if (p === v) return true
                p = p.parent
            }
        }
        return false
    }

    private fun cacheDragSiblings(card: View, stagger: Boolean) {
        var child: View = card
        var p = card.parent
        while (p is ViewGroup && p !is VitroView) {
            if (p is MasonryColumnsLayout || p is SidebarColumnsLayout || (p is HaGridLayout && child is HaGridLayout)) {
                var used = if (stagger) 0L else dragSiblingLayers.sumOf { layerBytes(it.width, it.height) }
                fun handle(sib: View) {
                    if (stagger) enqueueDragSibling(sib)
                    else {
                        val next = tryPromoteSibling(sib, used)
                        if (next >= 0L) used = next
                    }
                }
                for (i in 0 until p.childCount) {
                    val sib = p.getChildAt(i)
                    if (sib !== child) handle(sib)
                }
                val col = child as? ViewGroup
                if (col != null) {
                    for (i in 0 until col.childCount) {
                        val sibCard = col.getChildAt(i)
                        if (sibCard !== card) handle(sibCard)
                    }
                }
                if (stagger) {
                    promoteOneDragSibling()
                    if (pendingDragSiblings.isNotEmpty()) scheduleNextDragSibling(card)
                }
                return
            }
            child = p
            p = p.parent
        }
    }

    private fun tryPromoteSibling(sib: View, used: Long): Long {
        if (sib.visibility != View.VISIBLE || sib.layerType != View.LAYER_TYPE_NONE || sib.parent == null) return -1L
        if (hasActiveMover(sib)) return -1L
        val w = sib.width
        val h = sib.height
        if (w <= 0 || h <= 0 || w > MAX_DRAG_SIBLING_SIDE || h > MAX_DRAG_SIBLING_SIDE) return -1L
        val bytes = layerBytes(w, h)
        if (used + bytes > MAX_DRAG_SIBLING_BYTES) return -1L
        if (spillsPastCard(sib) || hasLayerUnsafeChild(sib)) return -1L
        pendingDragSiblings.remove(sib)
        sib.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        dragSiblingLayers += sib
        return used + bytes
    }

    private fun enqueueDragSibling(sib: View) {
        if (sib.visibility != View.VISIBLE || sib.layerType != View.LAYER_TYPE_NONE) return
        if (sib in pendingDragSiblings || hasActiveMover(sib)) return
        val w = sib.width
        val h = sib.height
        if (w <= 0 || h <= 0 || w > MAX_DRAG_SIBLING_SIDE || h > MAX_DRAG_SIBLING_SIDE) return
        pendingDragSiblings.addLast(sib)
    }

    private fun promoteOneDragSibling() {
        val used = dragSiblingLayers.sumOf { layerBytes(it.width, it.height) }
        while (pendingDragSiblings.isNotEmpty()) {
            if (tryPromoteSibling(pendingDragSiblings.removeFirst(), used) >= 0L) return
        }
    }

    internal fun clearDragSiblings() {
        main.removeCallbacks(cooldownTask)
        cancelPendingPromotions()
        for (v in dragSiblingLayers) {
            if (v.layerType == View.LAYER_TYPE_HARDWARE) v.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        dragSiblingLayers.clear()
        isolatedByDrag.clear()
    }

    /**
     * The view under [root] (its tree, or its pinned cards) is seen again, or isn't any more: another view is shown, the
     * screensaver covers it or the screen is off ([updateCardsHidden]). A hidden panel view holds no layer ([PanelLayers]);
     * those that had one get it back first. The other views keep theirs: giving them back made a masonry view's slowest
     * frame some 15 ms longer as the screensaver goes (S1, 2026-12-24), and HWUI keeps the memory a while anyway. Main thread.
     */
    fun follow(root: View, hidden: Boolean) {
        VitroThreads.assertMain("LayerPool.follow")
        if (hidden) {
            clearDragSiblings()
            activeCardMovers.clear()
            liftedAncestors.clear()
            flushPendingRestores()
        }
        val cards = panelCards.mapNotNull { card -> budgetOf(card)?.takeIf { root in it.roots }?.let { card to it } }
        val budget = cards.firstOrNull()?.second?.takeIf { it.parks } ?: return
        if (hidden) budget.park() else (budget.unpark() + cards.map { it.first }).distinct().forEach(::again)
    }

    /** The layer budget [card] counts against, if [cacheCardAsLayer] looks after it (tests). */
    fun budgetOf(card: View): CardLayerBudget? = checkFor(card)?.budget

    /**
     * The bytes a view's card layers may take on this display ([cardLayerBudgetBytes]): half of HWUI's GPU cache with
     * [CardLayers.ALL], so Skia keeps room for what every card draws with, and [BIG_LAYER_BUDGET_BYTES] on a 2 GB panel
     * ([CardLayers.BIG]), but never more than that half: on a small screen (800 x 480 px, an 18 MB cache) 16 MB would
     * fill the cache as in #960.
     */
    fun budgetBytes(): Long =
        resources.let { cardLayerBudgetBytes(cardLayers, it.displayWidthPx.toLong() * it.displayHeightPx) }

    /** Which cards a view draws through their own hardware layer ([cacheCardAsLayer]). */
    enum class CardLayers {
        /** Every card (that casts no shadow): devices with RAM to spare, 2 GiB and up. */
        ALL,

        /** Only big cards: 2 GB and less, such as the S1 and the Mirror. */
        BIG;

        companion object {
            /**
             * Total RAM from which every card gets a layer: 2 GiB. `MemTotal` reads below a device's nominal size, so
             * a 2 GB panel stays on the big-card rule: on the S1 (2.07 GB) every card's layer cost about 11 MB more
             * PSS than no layers, 17 MB of it GPU memory (2026-11-24), over the 8 MB it could take then. Tablets (the Pixel
             * Tablet reads 7.8 GB) layer every card.
             */
            const val ALL_MIN_TOTAL_MEM = 2_147_483_648L

            fun forTotalMem(bytes: Long): CardLayers = if (bytes >= ALL_MIN_TOTAL_MEM) ALL else BIG

            @Volatile private var deviceMode: CardLayers? = null

            /** [forTotalMem] for this device, read once per process (`ActivityManager.MemoryInfo.totalMem`). */
            fun forDevice(context: Context): CardLayers = deviceMode ?: run {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                val total = am?.let { m -> android.app.ActivityManager.MemoryInfo().also { m.getMemoryInfo(it) }.totalMem } ?: 0L
                forTotalMem(total).also { deviceMode = it }
            }
        }
    }

    /**
     * One built view's card layers and the bytes they take ([layerBytes]), against [limit] ([cacheCardAsLayer]). A card claims its
     * layer's bytes when it's laid out at a size that wants one, and gets it only if every layer of the view still fits.
     * A card that leaves the view ([roots]: its tree and its pinned cards) or loses its layer ([liftLayersAbove]) gives
     * its share back. In a panel view a chart takes the room of other cards ([PanelLayers]). In a masonry view a card
     * takes that of the cards after it in the config, in a sections view that of the cards further down the page, so the layers don't depend on which cards were built first: a page
     * prepared in advance builds its simple cards long before the others ([PreparedMasonry]). Main thread.
     */
    class CardLayerBudget(val limit: Long) {
        /** [place]: the card's place in its view's config; null where the first one laid out goes first. */
        private class Share(val bytes: Long, val rank: Int, val place: Int?) {
            fun before(other: Share) = rank > other.rank || rank == other.rank && place != null && other.place != null && place < other.place
        }

        private val held = LinkedHashMap<View, Share>()

        /** Cards with a place that wanted a layer when none was left: a claim that frees more than it takes leaves them the rest. */
        private val waiting = LinkedHashMap<View, Share>()
        private var usedBytes = 0L
        private var pruneAt = MIN_PRUNE_SIZE

        /** The view's tree and its pinned cards' frame, once built: a card under neither has left the view. */
        val roots = ArrayList<View>(2)

        /** Whether the view gives its layers up while nobody sees it ([LayerPool.follow]). */
        var parks = false

        /** The cards that had a layer when the view was hidden, in their order; null while it's seen ([LayerPool.follow]). */
        private var parked: List<View>? = null

        /** Takes every layer off, and gives none until [unpark]. */
        fun park() {
            if (parked != null) return
            prune()
            parked = held.keys.toList().onEach { it.setLayerType(View.LAYER_TYPE_NONE, null) }
            held.clear()
            waiting.clear()
            usedBytes = 0
            pruneAt = MIN_PRUNE_SIZE
        }

        /** Layers may be claimed again; answers the cards that had one. */
        fun unpark(): List<View> = parked.orEmpty().also { parked = null }

        /** The bytes the view's layers take now. */
        val used: Long get() {
            prune()
            return usedBytes
        }

        /**
         * [card] wants a layer of [w] x [h] px ([layerBytes]): true when it fits beside the others (its own earlier share
         * replaced). Cards of a lower [rank], or as high and with a later [place], give theirs up for it, the lowest and
         * last ones first, if that makes room.
         */
        fun claim(card: View, w: Int, h: Int, rank: Int = 0, place: Int? = null): Boolean {
            VitroThreads.assertMain("CardLayerBudget.claim")
            if (parked != null) return false
            remove(card)
            val share = Share(layerBytes(w, h), rank, place)
            if (held.size >= pruneAt || share.bytes > limit - usedBytes) prune()
            val gone = if (share.bytes > limit - usedBytes) roomFor(share) else emptyList()
            if (gone == null) {
                if (place != null) waiting[card] = share
                return false
            }
            for (other in gone) {
                val lost = held.getValue(other)
                remove(other)
                if (lost.place != null) waiting[other] = lost
                other.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            held[card] = share
            usedBytes += share.bytes
            if (gone.isNotEmpty()) {
                // On its layer first: the claims that follow may look for cards that lost theirs ([prune]).
                card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                offerRest()
            }
            return true
        }

        /** The cards to leave for [share], none if even all of those after it wouldn't suffice: null then. */
        private fun roomFor(share: Share): List<View>? {
            if (share.bytes > limit) return null
            var room = limit - usedBytes
            val gone = ArrayList<View>()
            val after = held.entries.filter { share.before(it.value) }.reversed()
            for ((other, theirs) in after.sortedWith(compareBy({ it.value.rank }, { -(it.value.place ?: 0) }))) {
                if (room >= share.bytes) break
                room += theirs.bytes
                gone += other
            }
            return gone.takeIf { room >= share.bytes }
        }

        /** What a claim freed and didn't take goes to the first cards it fits, each by its own rule ([LayerPool.again]). */
        private fun offerRest() {
            for ((card, share) in waiting.entries.sortedBy { it.value.place }.map { it.toPair() }) {
                if (share.bytes <= limit - usedBytes) (card.getTag(R.id.vitro_layer_check) as? LayerCheck)?.pool?.again(card)
            }
        }

        /**
         * A replaced card can keep its whole tree alive even when its layer is tiny. Check when the number held
         * doubles, so a growing view pays for a linear number of checks across all its claims.
         */
        private fun prune() {
            val entries = held.entries.iterator()
            while (entries.hasNext()) {
                val (card, share) = entries.next()
                if (card.layerType == View.LAYER_TYPE_HARDWARE && (roots.isEmpty() || inView(card))) continue
                usedBytes -= share.bytes
                entries.remove()
            }
            pruneAt = maxOf(MIN_PRUNE_SIZE, held.size * 2)
            if (roots.isNotEmpty()) waiting.keys.retainAll(::inView)
        }

        private fun remove(card: View) {
            waiting.remove(card)
            held.remove(card)?.let { usedBytes -= it.bytes }
        }

        /** [card] draws without a layer: its share is free. */
        fun release(card: View) {
            VitroThreads.assertMain("CardLayerBudget.release")
            remove(card)
        }

        /** Whether [card] holds a share now. */
        fun holds(card: View): Boolean = held.containsKey(card)

        private fun inView(v: View): Boolean {
            var parent: View? = v
            while (parent != null) {
                for (i in roots.indices) if (parent === roots[i]) return true
                parent = parent.parent as? View
            }
            return false
        }
    }

    companion object {
        /** Batch replacements on small views so a handful of cards can lay out without scanning one another. */
        private const val MIN_PRUNE_SIZE = 16
        private const val MAX_DRAG_SIBLING_SIDE = 1536
        private const val MAX_DRAG_SIBLING_BYTES = 8L * 1024 * 1024
        internal const val DRAG_COOLDOWN_MS = 2500L

        /**
         * Takes every hardware layer off the views between [island] and the VitroView holding it ([cacheCardAsLayer]):
         * an island attached into a card that already has a layer (an auto-entities or conditional child made later,
         * in a card whose size doesn't change) would otherwise stay blank under it. Main thread; nothing outside a
         * VitroView (a More Info sheet's island) is touched.
         */
        fun liftLayersAbove(island: View) {
            VitroThreads.assertMain("LayerPool.liftLayersAbove")
            val above = ArrayList<View>()
            var p = island.parent
            while (p is View && p !is VitroView) {
                above += p
                p = p.parent
            }
            if (p !is VitroView) return
            for (v in above) if (v.layerType == View.LAYER_TYPE_HARDWARE) v.setLayerType(View.LAYER_TYPE_NONE, null)
        }

        /** Whether a card is drawn through a hardware layer: never when it casts a shadow, which the layer's bounds would clip. */
        fun cardLayerWanted(themeElevationDp: Float, viewElevation: Float): Boolean =
            themeElevationDp == 0f && viewElevation == 0f

        /**
         * [v] or a card inside it (a stack, a grid) lets its content spill past its edges, as HA's `ha-card` does
         * ([CardSurface.contentSpills]): a hardware layer is the card's size and would cut what spills.
         */
        fun spillsPastCard(v: View): Boolean =
            // Its shadow too, drawn by itself or, with an elevation, by Android.
            (v as? CardSurface)?.let { it.paintsPastEdges || !cardLayerWanted(0f, it.elevation) } == true ||
                // layout-card's grid and columns are `overflow: visible` boxes: a `1fr` track at its card's min-content, or
                // a column wider than the card, paints past it (HA: layout-card at 150 px holding a 254 px tile).
                v is SpillsPastEdges ||
                (v is android.view.ViewGroup && (0 until v.childCount).any { spillsPastCard(v.getChildAt(it)) })

        /**
         * Whether a card in [v] moves or fades just now, as a button-card in its container does while it blinks: a layer of [v] would be painted
         * anew in each frame. One that moves as a whole keeps its layer, which makes that cheap.
         */
        fun movesInside(v: View): Boolean =
            v is android.view.ViewGroup && (0 until v.childCount).any { i -> v.getChildAt(i).let { (it as? CardSurface)?.movesNow == true || movesInside(it) } }

        /** The share of the dashboard's area from which a card gets its own layer. */
        const val BIG_CARD_SHARE = 0.07f

        fun isBigCard(w: Int, h: Int, rootW: Int, rootH: Int): Boolean =
            rootW > 0 && rootH > 0 && w.toLong() * h >= BIG_CARD_SHARE * rootW.toLong() * rootH

        /**
         * A card layer's GPU memory: RGBA 8888 at the size Skia allocates it, each side rounded up as its approximate fit
         * does (`GrResourceProvider::MakeApprox`). A 348 x 314 entities card takes 512 x 512, 1 MB: measured on Android 10,
         * 16 layers held 16.3 MB.
         */
        fun layerBytes(w: Int, h: Int): Long = approxSide(w).toLong() * approxSide(h) * 4

        /** Skia's approximate fit: at least 16, the next power of two up to 1024, then the next half step of one. */
        fun approxSide(px: Int): Int {
            val v = maxOf(16, px)
            if (v and (v - 1) == 0) return v
            val ceil = Integer.highestOneBit(v) shl 1
            if (v <= 1024) return ceil
            val mid = (ceil shr 1) + (ceil shr 2)
            return if (v <= mid) mid else ceil
        }

        /**
         * What a view's card layers may take on a 2 GB panel ([CardLayers.BIG]): 16 MB, under half of HWUI's GPU cache at
         * the S1's 1440 x 720 (about 50 MB, [HWUI_CACHE_BYTES_PER_PIXEL]), the margin [CardLayers.ALL] keeps too, so Skia
         * keeps room for its masks and atlases (#960: layers filling the cache at 36 MB made the S1's scroll frames three
         * times slower). Every card's layer was too much there (816b3b4de measured 17 MB of GPU memory). At 8 MB the
         * Shelly Wall Display XL (1280 x 800 px, 2 GB) spent it on heavy's first 11 big cards, and its render thread
         * drew every other card on each scroll frame: 51.8 to 53.2 fps with a p95 of 33.3 ms. At 16 MB, 58.6 fps with a p95 of 16.7 ms
         * (2026-12-04, Clarity's heavy view, 3 runs each); the S1 stayed at its 60 fps ceiling. A smaller
         * screen gets less ([cardLayerBudgetBytes]).
         */
        const val BIG_LAYER_BUDGET_BYTES = 16L * 1024 * 1024

        /**
         * HWUI's GPU cache per pixel of the display (Android 10's `SURFACE_SIZE_MULTIPLIER`, 12 x 4 bytes; later versions
         * allow more): about 50 MB at 1440 x 720, shared by every layer, mask, glyph atlas and image the app draws.
         */
        const val HWUI_CACHE_BYTES_PER_PIXEL = 48L

        /** [budgetBytes] for a display of [pixels] (tests). */
        fun cardLayerBudgetBytes(mode: CardLayers, pixels: Long): Long {
            val halfCache = pixels * HWUI_CACHE_BYTES_PER_PIXEL / 2
            return when (mode) {
                CardLayers.BIG -> minOf(BIG_LAYER_BUDGET_BYTES, halfCache)
                CardLayers.ALL -> halfCache
            }
        }
    }
}
