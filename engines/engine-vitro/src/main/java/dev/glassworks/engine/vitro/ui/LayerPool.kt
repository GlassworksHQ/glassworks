/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.camera.CameraFitFrame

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

    /** All active view budgets owned by this pool so [CardLayers.BIG] small layers respect one shared cross-page cap. */
    private val budgets = java.util.Collections.newSetFromMap(java.util.WeakHashMap<CardLayerBudget, Boolean>())

    /** Watched ancestors whose covering hardware layer was lifted while a descendant moved. */
    private val liftedAncestors = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

    /** Views whose moving/lifted state was cleared on page hide and should re-evaluate when that page shows again. */
    private val restorableOnShow = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

    private class LayerCheck(val pool: LayerPool, val budget: CardLayerBudget, val want: (View, Int, Int) -> Int)

    /** Keep the rule with the card so a spill or animation can find it directly. */
    fun watch(card: View, budget: CardLayerBudget, place: Int? = null, want: (View, Int, Int) -> Int) {
        card.setTag(R.id.vitro_layer_check, LayerCheck(this, budget, want))
        budget.watch(card, place)
        if (budget.parks) panelCards.add(card)
    }

    /** Creates a view's layer budget tracked by this pool ([allowSmall] and [kept] start false for unopened prepared pages). */
    fun createBudget(allowSmall: Boolean = true, kept: Boolean = allowSmall): CardLayerBudget =
        CardLayerBudget(budgetBytes(), this, allowSmall, kept).also {
            if (allowSmall && cardLayers == CardLayers.BIG) releaseSmallElsewhere(it)
            budgets.add(it)
        }

    /** Marks [active]'s view as opened ([CardLayerBudget.kept]) and the only page allowed to hold [CardLayers.BIG] small-card layers. */
    fun showBudget(active: CardLayerBudget?) {
        active?.kept = true
        if (cardLayers != CardLayers.BIG) return
        for (b in budgets) if (b !== active && b.allowSmall) b.setSmallAllowed(false)
        if (active != null && !active.allowSmall) {
            active.setSmallAllowed(true)
            active.offerSmall(this)
        }
    }

    /** Stops counting a dropped view's budget toward the pool's shared cross-page cap. */
    fun dropBudget(budget: CardLayerBudget) {
        budgets.remove(budget)
    }

    internal fun otherUsedBytes(except: CardLayerBudget): Long {
        var sum = 0L
        for (b in budgets) if (b !== except && b.kept) sum += b.used
        return sum
    }

    private fun releaseSmallElsewhere(except: CardLayerBudget) {
        for (b in budgets) if (b !== except && b.allowSmall) b.setSmallAllowed(false)
    }

    internal fun trimSmall(limit: Long) {
        if (cardLayers != CardLayers.BIG) return
        var excess = budgets.filter { it.kept }.sumOf { it.used } - limit
        if (excess <= 0L) return
        for (b in budgets) if (b.kept && !b.allowSmall && excess > 0L) excess -= b.trimSmall(excess)
        for (b in budgets) if (b.kept && b.allowSmall && excess > 0L) excess -= b.trimSmall(excess)
    }

    internal fun onEvicted(card: View) {
        restoreChildCardLayers(card)
    }

    private fun checkFor(card: View) = (card.getTag(R.id.vitro_layer_check) as? LayerCheck)?.takeIf { it.pool === this }

    /** [card] takes its layer again by its rule; false when it has none ([cacheCardAsLayer]). */
    fun again(card: View): Boolean {
        val check = checkFor(card) ?: return false
        if (hasActiveMover(card)) {
            if (card.layerType == View.LAYER_TYPE_HARDWARE) card.setLayerType(View.LAYER_TYPE_NONE, null)
            if (!movers.containsKey(card)) liftedAncestors.add(card)
            return true
        }
        val want = check.want(card, card.width, card.height)
        if (card.layerType != want) card.setLayerType(want, null)
        return true
    }

    /** What moves in each card just now: two sliders under a finger each, or one and the icon's fade. Weak, as they lead back to their card. */
    private val movers = java.util.WeakHashMap<View, MutableSet<View>>()

    /**
     * [card] is drawn anew in every frame for now, as [mover] in it [moves], or not any more: a layer on [card] or any
     * watched ancestor covering it would only add a detour, as all of it is drawn into it each time (#4221). [card]
     * keeps its share of the budget meanwhile, while covering ancestors release theirs until the last moving control
     * under them stops. False when [card] is no watched view of this pool's.
     */
    fun moves(card: View, mover: View, moves: Boolean): Boolean {
        checkFor(card) ?: return false
        if (!moves) {
            movers[card]?.let { now ->
                now -= mover
                if (now.isEmpty()) movers -= card
            }
            val it = liftedAncestors.iterator()
            val restore = ArrayList<View>()
            while (it.hasNext()) {
                val ancestor = it.next()
                if (!hasActiveMover(ancestor)) {
                    it.remove()
                    if (ancestor.parent != null) restore += ancestor
                }
            }
            for (ancestor in restore) again(ancestor)
            return if (hasActiveMover(card)) true else again(card)
        }
        val now = movers.getOrPut(card) { java.util.Collections.newSetFromMap(java.util.WeakHashMap()) }
        now += mover
        restorableOnShow.remove(card)
        if (card.layerType == View.LAYER_TYPE_HARDWARE) card.setLayerType(View.LAYER_TYPE_NONE, null)
        releaseLayersCovering(card)
        return true
    }

    /** The still cards beside [card] take their own layers meanwhile: each frame would draw them anew else. */
    private fun releaseLayersCovering(card: View) {
        val lifted = ArrayList<View>(1)
        var v: View? = card.parent as? View
        while (v != null && v !is VitroView) {
            if (v.layerType == View.LAYER_TYPE_HARDWARE) {
                checkFor(v)?.let { check ->
                    v.setLayerType(View.LAYER_TYPE_NONE, null)
                    check.budget.release(v)
                    liftedAncestors.add(v)
                    restorableOnShow.remove(v)
                    lifted += v
                }
            }
            v = v.parent as? View
        }
        lifted.forEach(::restoreChildCardLayers)
    }

    internal fun hasActiveMover(v: View): Boolean {
        for ((card, owners) in movers) {
            if (owners.isNotEmpty() && isUnder(card, v)) return true
        }
        return false
    }

    /** True when an ancestor up to [VitroView] already holds a hardware layer managed by this pool. */
    internal fun hasLayeredAncestor(v: View): Boolean {
        var p = v.parent as? View
        while (p != null && p !is VitroView) {
            if (p.layerType == View.LAYER_TYPE_HARDWARE && checkFor(p) != null) return true
            p = p.parent as? View
        }
        return false
    }

    /**
     * Caches a static sibling column or section on [CardLayers.BIG] panels when another card in the view keeps
     * animating ([keepsMoving]): without partial updates, animated icons otherwise re-rasterize every unlayered tile
     * on screen on every tick. Shares the view's [CardLayerBudget], lifts any inner card layers to avoid nested FBOs,
     * and restores them if the container ever drops its layer.
     */
    internal fun cacheStaticColumn(host: VitroView, container: View) {
        if (cardLayers != CardLayers.BIG) return
        val budget = buildingLayers ?: return
        val want: (View, Int, Int) -> Int = { v, w, h ->
            val eligible = w in 1..MAX_STATIC_COLUMN_SIDE && h in 1..MAX_STATIC_COLUMN_SIDE &&
                v.visibility == View.VISIBLE &&
                host.islandsIn(v).isEmpty() && !hasLiveSurface(v) &&
                !spillsPastCard(v) && !movesInside(v) && !hasActiveMover(v)
            if (!eligible) {
                val wasHardware = v.layerType == View.LAYER_TYPE_HARDWARE
                budget.release(v)
                if (wasHardware) {
                    v.setLayerType(View.LAYER_TYPE_NONE, null)
                    restoreChildCardLayers(v)
                }
                View.LAYER_TYPE_NONE
            } else {
                liftChildCardLayers(v, budget)
                if (budget.claim(v, w, h, rank = cardLayerRank(cardLayers, 0, big = true, preferLayer = true))) {
                    View.LAYER_TYPE_HARDWARE
                } else {
                    budget.release(v)
                    v.setLayerType(View.LAYER_TYPE_NONE, null)
                    restoreChildCardLayers(v)
                    View.LAYER_TYPE_NONE
                }
            }
        }
        watch(container, budget, want = want)
        container.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            // A deferred card can replace a placeholder without changing the section's size.
            if (r - l != or - ol || b - t != ob - ot ||
                (v.layerType == View.LAYER_TYPE_HARDWARE && spillsPastCard(v))) again(v)
        }
    }

    private fun liftChildCardLayers(container: View, budget: CardLayerBudget) {
        val g = container as? ViewGroup ?: return
        for (i in 0 until g.childCount) {
            val child = g.getChildAt(i)
            if (child.layerType == View.LAYER_TYPE_HARDWARE && checkFor(child) != null) {
                child.setLayerType(View.LAYER_TYPE_NONE, null)
                budget.release(child)
            }
        }
    }

    private fun restoreChildCardLayers(container: View) {
        val g = container as? ViewGroup ?: return
        for (i in 0 until g.childCount) again(g.getChildAt(i))
    }

    internal fun liftCoveringLayers(above: List<View>) {
        for (v in above) {
            if (v.layerType == View.LAYER_TYPE_HARDWARE) {
                v.setLayerType(View.LAYER_TYPE_NONE, null)
                checkFor(v)?.budget?.release(v)
                restoreChildCardLayers(v)
            }
        }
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
            val moverIt = movers.entries.iterator()
            while (moverIt.hasNext()) {
                val card = moverIt.next().key
                if (isUnder(card, root)) {
                    moverIt.remove()
                    restorableOnShow.add(card)
                }
            }
            val liftedIt = liftedAncestors.iterator()
            while (liftedIt.hasNext()) {
                val ancestor = liftedIt.next()
                if (isUnder(ancestor, root) && !hasActiveMover(ancestor)) {
                    liftedIt.remove()
                    restorableOnShow.add(ancestor)
                }
            }
        }
        val cards = panelCards.mapNotNull { card -> budgetOf(card)?.takeIf { root in it.roots }?.let { card to it } }
        val budget = cards.firstOrNull()?.second?.takeIf { it.parks }
        if (budget != null) {
            if (hidden) budget.park() else (budget.unpark() + cards.map { it.first }).distinct().forEach(::again)
        }
        val viewBudget = budgets.firstOrNull { root in it.roots }
        if (viewBudget != null && cardLayers == CardLayers.BIG) {
            if (hidden && root.visibility != View.VISIBLE) {
                viewBudget.setSmallAllowed(false)
            } else if (!hidden && root.visibility == View.VISIBLE) {
                showBudget(viewBudget)
            }
        }
        if (!hidden && restorableOnShow.isNotEmpty()) {
            val toRestore = ArrayList<View>()
            val it = restorableOnShow.iterator()
            while (it.hasNext()) {
                val v = it.next()
                if (isUnder(v, root)) {
                    it.remove()
                    if (v.parent != null && !hasActiveMover(v)) toRestore += v
                }
            }
            toRestore.sortBy { depthUnder(it, root) }
            for (v in toRestore) again(v)
        }
    }

    /** [cards] had a layer when their view was put away ([CardLayerBudget.park]). One that takes none now leaves it to the cards in it. */
    fun backAgain(cards: List<View>) {
        for (card in cards) if (again(card) && card.layerType != View.LAYER_TYPE_HARDWARE) restoreChildCardLayers(card)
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

        /** Big cards, and with what those leave the small ones of the page that's shown: 2 GB and less, such as the S1 and the Mirror. */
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
    class CardLayerBudget(
        val limit: Long,
        private val pool: LayerPool? = null,
        allowSmall: Boolean = true,
        internal var kept: Boolean = allowSmall,
    ) {
        /** [place]: the card's place in its view's config; null where the first one laid out goes first. */
        private class Share(val bytes: Long, val rank: Int, val place: Int?) {
            fun before(other: Share) = rank > other.rank || rank == other.rank && place != null && other.place != null && place < other.place
        }

        private val held = LinkedHashMap<View, Share>()

        /** Cards with a place that wanted a layer when none was left: a claim that frees more than it takes leaves them the rest. */
        private val waiting = LinkedHashMap<View, Share>()

        /** Watched cards of this view with their config [place], for offering leftover budget when the page becomes visible. */
        private val watched = java.util.WeakHashMap<View, Int>()
        /** Updated config places after an in-place sections reflow changes column count. */
        private val placeOverrides = java.util.WeakHashMap<View, Int>()
        private var usedBytes = 0L
        private var pruneAt = MIN_PRUNE_SIZE
        private var offering = false

        /** Whether small cards in [CardLayers.BIG] may claim leftover headroom on this view (false while unopened/hidden). */
        var allowSmall: Boolean = allowSmall
            private set

        internal fun watch(card: View, place: Int?) {
            watched[card] = place ?: Int.MAX_VALUE
        }

        internal fun setSmallAllowed(allowed: Boolean) {
            allowSmall = allowed
            if (!allowed) releaseSmall()
        }

        private fun releaseSmall() {
            if (pool?.cardLayers != CardLayers.BIG) return
            val it = held.entries.iterator()
            while (it.hasNext()) {
                val (card, share) = it.next()
                if (share.rank != 0) continue
                usedBytes -= share.bytes
                it.remove()
                waiting.remove(card)
                card.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            waiting.entries.removeAll { it.value.rank == 0 }
        }

        internal fun trimSmall(excess: Long): Long {
            if (pool?.cardLayers != CardLayers.BIG || excess <= 0L) return 0L
            prune()
            var freed = 0L
            val candidates = held.entries.filter { it.value.rank == 0 }.sortedByDescending { it.value.place ?: Int.MAX_VALUE }
            for ((card, share) in candidates) {
                if (freed >= excess) break
                remove(card)
                if (share.place != null) waiting[card] = share
                card.setLayerType(View.LAYER_TYPE_NONE, null)
                freed += share.bytes
            }
            return freed
        }

        internal fun offerSmall(owner: LayerPool) {
            // With no room left there's nothing to ask a page of a hundred cards, each time it's opened.
            if (!allowSmall || parked != null || used >= limit - owner.otherUsedBytes(this)) return
            val ordered = watched.entries.sortedBy { it.value }.map { it.key }
            for (card in ordered) {
                if (card.layerType == View.LAYER_TYPE_NONE && card.width > 0 && card.height > 0 && !held.containsKey(card)) {
                    owner.again(card)
                }
            }
        }

        /** Updates card places after an in-place sections reflow so layer priority matches a fresh build at the new column count. */
        internal fun updatePlaces(places: Map<View, Int>, owner: LayerPool) {
            for ((card, place) in places) {
                placeOverrides[card] = place
                watched[card] = place
                held[card]?.let { held[card] = Share(it.bytes, it.rank, place) }
                waiting[card]?.let { waiting[card] = Share(it.bytes, it.rank, place) }
            }
            if (pool?.cardLayers == CardLayers.BIG && allowSmall) {
                releaseSmall()
                offerSmall(owner)
            }
        }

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
            val small = pool?.cardLayers == CardLayers.BIG && rank == 0
            if (small && !allowSmall) {
                remove(card)
                return false
            }
            val prevBytes = held[card]?.bytes ?: 0L
            remove(card)
            val effectivePlace = placeOverrides[card] ?: place
            val share = Share(layerBytes(w, h), rank, effectivePlace)
            val cap = if (small && pool != null) (limit - pool.otherUsedBytes(this)).coerceAtLeast(0L) else limit
            if (held.size >= pruneAt || share.bytes > cap - usedBytes) prune()
            val gone = if (share.bytes > cap - usedBytes) roomFor(share, cap) else emptyList()
            if (gone == null) {
                if (effectivePlace != null) waiting[card] = share
                if (prevBytes > 0L) offerRest()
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
            val needTrim = !small && kept && pool != null
            if (needTrim || gone.isNotEmpty() || prevBytes > share.bytes) {
                // On its layer first: the claims or trims that follow may look for cards that lost theirs ([prune]).
                card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                if (needTrim) pool.trimSmall(limit)
                if (gone.isNotEmpty()) for (other in gone) (pool ?: (other.getTag(R.id.vitro_layer_check) as? LayerCheck)?.pool)?.onEvicted(other)
                if (gone.isNotEmpty() || prevBytes > share.bytes) offerRest()
            }
            return true
        }

        /** The cards to leave for [share], none if even all of those after it wouldn't suffice: null then. */
        private fun roomFor(share: Share, cap: Long): List<View>? {
            if (share.bytes > cap) return null
            var room = cap - usedBytes
            val gone = ArrayList<View>()
            val after = held.entries.filter { share.before(it.value) }.reversed()
            for ((other, theirs) in after.sortedWith(compareBy({ it.value.rank }, { -(it.value.place ?: 0) }))) {
                if (room >= share.bytes) break
                room += theirs.bytes
                gone += other
            }
            return gone.takeIf { room >= share.bytes }
        }

        /** What a claim freed and didn't take goes to the highest-ranked, earliest cards it fits, each by its own rule ([LayerPool.again]). */
        private fun offerRest() {
            if (offering || waiting.isEmpty()) return
            offering = true
            try {
                for ((card, share) in waiting.entries.sortedWith(compareBy({ -it.value.rank }, { it.value.place ?: Int.MAX_VALUE })).map { it.toPair() }) {
                    val cap = if (pool?.cardLayers == CardLayers.BIG && share.rank == 0) (limit - pool.otherUsedBytes(this)).coerceAtLeast(0L) else limit
                    if (share.bytes <= cap - usedBytes) (card.getTag(R.id.vitro_layer_check) as? LayerCheck)?.pool?.again(card)
                }
            } finally {
                offering = false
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

        /**
         * [shell], a pop-up that slides in or out, wants a layer for as long as that takes. The small cards behind it make
         * room, and have theirs again once it gives it back ([slid]).
         */
        fun claimSlide(shell: View, w: Int, h: Int): Boolean =
            claim(shell, w, h, rank = pool?.let { cardLayerRank(it.cardLayers, 0, big = true, preferLayer = false) } ?: 0)

        /** [shell] is where it goes ([claimSlide]). */
        fun slid(shell: View) {
            release(shell)
            offerRest()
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
        private const val MAX_STATIC_COLUMN_SIDE = 1536

        /**
         * Takes every hardware layer off the views between [child] and the VitroView holding it ([cacheCardAsLayer]):
         * an island or live camera surface attached into a card or column that already has a layer (an auto-entities,
         * conditional, or late-starting camera in a container whose size doesn't change) would otherwise stay blank or
         * re-rasterize the covering layer on every video frame. Main thread; nothing outside a VitroView (a More Info
         * sheet) is touched.
         */
        fun liftLayersAbove(child: View) {
            VitroThreads.assertMain("LayerPool.liftLayersAbove")
            val above = ArrayList<View>()
            var p = child.parent
            while (p is View && p !is VitroView) {
                above += p
                p = p.parent
            }
            val host = p as? VitroView ?: return
            host.layerPool.liftCoveringLayers(above)
        }

        /** True when [v] or any descendant hosts a live camera frame, video surface, or web surface. */
        fun hasLiveSurface(v: View): Boolean = when (v) {
            is SurfaceView, is TextureView, is WebView, is CameraFitFrame -> true
            is ViewGroup -> (0 until v.childCount).any { hasLiveSurface(v.getChildAt(it)) }
            else -> false
        }

        private fun isUnder(view: View, ancestor: View): Boolean {
            var p: Any? = view
            while (p is View) {
                if (p === ancestor) return true
                p = p.parent
            }
            return false
        }

        private fun depthUnder(view: View, ancestor: View): Int {
            var depth = 0
            var p: Any? = view
            while (p is View && p !== ancestor) {
                depth++
                p = p.parent
            }
            return depth
        }

        /** Whether a card is drawn through a hardware layer: never when it casts a shadow, which the layer's bounds would clip. */
        fun cardLayerWanted(themeElevationDp: Float, viewElevation: Float): Boolean =
            themeElevationDp == 0f && viewElevation == 0f

        /**
         * [v] or a card inside it (a stack, a grid) lets its content spill past its edges, as HA's `ha-card` does
         * ([CardSurface.contentSpills]): a hardware layer is the card's size and would cut what spills. So does the shadow of a card
         * that [v] draws for it, where that goes on past [v]'s edge ([CardShadows]).
         */
        fun spillsPastCard(v: View): Boolean =
            // Its shadow too, drawn by itself or, with an elevation, by Android.
            (v as? CardSurface)?.let { it.paintsPastEdges || !cardLayerWanted(0f, it.elevation) } == true ||
                // layout-card's grid and columns are `overflow: visible` boxes: a `1fr` track at its card's min-content, or
                // a column wider than the card, paints past it (HA: layout-card at 150 px holding a 254 px tile).
                v is SpillsPastEdges || (v.background as? CardShadows.Sheet)?.pastEdge == true ||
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
         * Budget priority for a card layer: in [CardLayers.BIG], big cards and [preferLayer] cards sit above every small
         * one, which is 0 whatever its [baseRank] (a short chart in a panel view too: [PanelLayers.rank]), so leftover [BIG_LAYER_BUDGET_BYTES] caches visible tiles/sensors
         * without evicting big cards when the budget fills.
         */
        fun cardLayerRank(mode: CardLayers, baseRank: Int, big: Boolean, preferLayer: Boolean): Int =
            if (mode != CardLayers.BIG) baseRank else if (big || preferLayer) baseRank * 2 + 1 else 0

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
