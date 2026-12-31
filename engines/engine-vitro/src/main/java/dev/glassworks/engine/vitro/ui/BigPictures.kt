/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import dev.glassworks.platform.Platform
import kotlin.math.max
import kotlin.math.min

/**
 * The pictures the cards show at the size they're drawn at ([PictureBox], #4153), and what they may take together: a tablet full of
 * photos would hold several times what it did. Over [limit] the card farthest off screen goes back to a small copy, and is sharp again
 * when it comes within a screen. Main thread.
 *
 * A flat picture, such as a floor plan, is there in full color, twice the bytes. Over [limit] it gives those up before any picture gives up its
 * sharpness, and has them back once the page rests and there's room with nobody giving way (#4039).
 *
 * The card layers have a limit of their own ([LayerPool.budgetBytes], 16 MB on a 2 GB panel), in GPU memory: both can be full at once.
 */
internal class BigPictures(private val limit: Long) {
    /**
     * [stuck]: there was no memory for its small copy, so it gives no way to another ([keep]). [dim]: has it give up its full color, null for one
     * that can't, and not before [dimAfter].
     */
    private class Hold(
        val bitmap: Bitmap,
        val stuck: Boolean = false,
        val dim: (() -> Unit)? = null,
        val dimAfter: Long = 0,
        val key: String? = null,
        val letGo: () -> Unit,
    ) {
        /** Count the saving in admission decisions only. The original still counts in [used]. */
        var dimming = false

        /** Its card gets another one in this very step, so it counts for nothing. */
        var going = false
        val canDim: Boolean get() = dim != null && !dimming && SystemClock.uptimeMillis() >= dimAfter
        val bytes: Long get() = if (going) 0 else bitmap.allocationByteCount.toLong() / if (dimming) 2 else 1
    }

    private class Reservation(val key: String?, val bytes: Long)

    private val holds = LinkedHashMap<SizedPicture, Hold>()
    /** Covers still drawn while their next track loads. No shrinking or dimming callbacks belong to that track. */
    private val previous = LinkedHashMap<SizedPicture, Bitmap>()
    private val waiting = LinkedHashSet<SizedPicture>()
    /** In-flight full-color (ARGB_8888) byte reservations, deduplicated by picture key so shared URLs count once. */
    private val reserved = LinkedHashMap<SizedPicture, Reservation>()
    /** Visible (`away == 0`) initial loads whose full-color reservation has not been decided yet, mapped to their cap deadline. */
    private val deciding = LinkedHashMap<SizedPicture, Long>()
    /** Off-screen prefetchers waiting for [deciding] visible loads to finish their budget decision. */
    private val deferred = LinkedHashMap<SizedPicture, () -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val retry = Runnable { soon() }
    private val flushDeferred = Runnable { resumeDeferred() }
    private val decideCap = Runnable { onDecideCap() }

    /** One entry per outstanding copy, including the frame before its source can be freed. */
    private val outgoing = ArrayList<Bitmap>()
    internal val releasing: Boolean get() = outgoing.isNotEmpty()

    fun copying(bitmap: Bitmap) {
        outgoing.add(bitmap)
        SharpPictures.copying(bitmap)
    }

    fun copiedFrom(bitmap: Bitmap, view: View) {
        SharpPictures.copiedFrom(bitmap, view) {
            outgoing.remove(bitmap)
            if (waiting.isNotEmpty()) soon()
        }
    }

    /** Those that gave up their full color. */
    private val dull = LinkedHashSet<SizedPicture>()
    private val rested = Runnable { brighten() }

    /** The one that's being read, or drawn, in full color again, for all that share its copy. */
    private var reading: SizedPicture? = null

    /** Till when none is, as the last one didn't come. */
    private var brightenAfter = 0L

    /** Till when no photo that shows as a small one gets a sharp one, not even one on its way: there was no memory for a copy just now ([keep]). */
    private var tightUntil = 0L
    val tight: Boolean get() = SystemClock.uptimeMillis() < tightUntil
    private var observer: ViewTreeObserver? = null
    private var look: Runnable? = null
    private val scrolled = ViewTreeObserver.OnScrollChangedListener { soon() }

    /** A view that was hidden, or whose cards above changed, is laid out again. */
    private val laidOut = ViewTreeObserver.OnGlobalLayoutListener { soon() }

    /** What the pictures held take ([cost]), each counted once however many cards show it. */
    val used: Long get() = total(holds.values, outgoing, actual = true)

    /** Shared pictures count once, at the largest depth still needed by any owner or outstanding copy. */
    private fun total(of: Collection<Hold>, copies: List<Bitmap> = emptyList(), allowDim: Boolean = false, actual: Boolean = false): Long {
        val sizes = HashMap<Bitmap, Long>()
        for (hold in of) {
            val bytes = when {
                actual -> hold.bitmap.allocationByteCount.toLong()
                allowDim && hold.canDim -> hold.bytes / 2
                else -> hold.bytes
            }
            sizes[hold.bitmap] = maxOf(sizes[hold.bitmap] ?: 0L, bytes)
        }
        for (cover in previous.values) sizes[cover] = cover.allocationByteCount.toLong()
        for (copy in copies) sizes[copy] = copy.allocationByteCount.toLong()
        return sizes.values.sumOf(::cost)
    }

    /**
     * What a picture of [bytes] takes once it's drawn: its pixels, and the copy Android makes of them for the graphics chip. Twenty photos
     * of 13 MB took 27 MB more than their small ones on an S1 (2026-12-24).
     */
    private fun cost(bytes: Long) = 2 * bytes

    /**
     * [owner] wants to show [bitmap]: true when it may, with others in full color made to do without ([dim]) for it, the farthest first, and
     * if that isn't enough, others sent back to a small copy ([letGo]) if they're farther off.
     * False: it's the farthest itself, or everything's on screen and there's no room.
     */
    fun hold(owner: SizedPicture, bitmap: Bitmap, dim: (() -> Unit)? = null, key: String? = null, letGo: () -> Unit): Boolean {
        VitroThreads.assertMain("BigPictures.hold")
        reserved.remove(owner)
        reserved.keys.removeAll { !it.view.isAttachedToWindow }
        holds.keys.removeAll { !it.view.isAttachedToWindow && it !== owner }
        waiting.removeAll { !it.view.isAttachedToWindow }
        dull.removeAll { it !in holds }
        if (!owner.view.isAttachedToWindow) {
            holds.remove(owner)
            waiting -= owner
            dull -= owner
            listen()
            return false
        }
        holds.remove(owner)
        dull -= owner
        holds[owner] = Hold(bitmap, dim = dim, key = key, letGo = letGo)
        // Evicting another card won't free a copy already on its way out.
        while (total(holds.values) > limit) {
            if (dimOne()) continue
            // The last to ask gives way among those as near.
            val far = holds.keys.reversed().maxByOrNull { it.away() } ?: break
            val hold = holds.remove(far) ?: break
            if (far === owner) return false
            hold.letGo()
        }
        waiting -= owner
        listen()
        rest()
        return true
    }

    /** Ask all cards showing the farthest plan to share one copy. */
    private fun dimOne(): Boolean {
        val owner = holds.keys.reversed().filter { holds.getValue(it).canDim }.maxByOrNull { it.away() } ?: return false
        val bitmap = holds.getValue(owner).bitmap
        for (hold in holds.values) if (hold.bitmap === bitmap && hold.canDim) {
            hold.dimming = true
            hold.dim?.invoke()
        }
        return true
    }

    /** [owner] shows [copy] now, in 16 bits, and would have its colors back. */
    fun dimmed(owner: SizedPicture, copy: Bitmap, letGo: () -> Unit) {
        if (owner !in holds) return
        holds[owner] = Hold(copy, letGo = letGo)
        dull += owner
        rest()
    }

    private var triedAgain = false

    /** Looks for room for colors once the page has been still for [REST_MS]: drawing a floor plan again can take a second. */
    private fun rest() {
        triedAgain = false
        main.removeCallbacks(rested)
        if (dull.isNotEmpty()) main.postDelayed(rested, max(REST_MS, brightenAfter - SystemClock.uptimeMillis()))
    }

    /** One more look without a scroll or layout. A missing picture must not wake a still page forever. */
    private fun later() {
        if (triedAgain || dull.isEmpty()) return
        triedAgain = true
        main.removeCallbacks(rested)
        main.postDelayed(rested, AGAIN_MS)
    }

    /** The nearest that's on the screen, or nearly, has its colors back if all that's held still fits then. One at a time. */
    private fun brighten() {
        dull.removeAll { it !in holds || !it.view.isAttachedToWindow }
        if (reading != null) return
        if (tight || SystemClock.uptimeMillis() < brightenAfter || waiting.any { it.view.isAttachedToWindow && it.due() }) return later()
        val near = dull.filter { it.view.isAttachedToWindow && it.near() }.sortedBy { it.away() }
        // One whose box isn't known now waits for the next time.
        for (owner in near) {
            val copy = holds.getValue(owner).bitmap
            if (!roomFor(owner, copy)) continue
            reading = owner
            if (owner.readAgain { full, key -> brightened(owner, copy, full, key) }) return
            reading = null
        }
        if (near.isNotEmpty()) later()
    }

    /** Whether [copy], in 16 bits, may give way to one in full color: that takes as much again. */
    private fun roomFor(owner: SizedPicture, copy: Bitmap) = used + reservedCost(owner) + cost(copy.allocationByteCount.toLong()) <= limit

    /** [full] is there for [owner], null when it didn't come: it goes to all that show [copy] at once, as they share one picture, not two for a while. */
    private fun brightened(owner: SizedPicture, copy: Bitmap, full: Bitmap?, key: String?) {
        if (reading !== owner) return
        reading = null
        val cards = dull.filter { holds[it]?.bitmap === copy }
        if (full == null) brightenAfter = SystemClock.uptimeMillis() + AGAIN_MS
        if (full == null || owner !in cards) return later()
        // Something else took the room meanwhile.
        if (tight || used - cost(copy.allocationByteCount.toLong()) + cost(full.allocationByteCount.toLong()) > limit) return later()
        cards.forEach { holds.getValue(it).going = true }
        try {
            for (card in cards) if (holds[card]?.bitmap === copy) card.brightened(full, key)
        } finally {
            // A callback can run out of memory before the next card has taken the new picture.
            for (card in cards) holds[card]?.going = false
        }
    }

    /** [owner] goes on showing [bitmap], room or not, as there was no memory for a small copy, or for one in 16 bits: it counts, no other is read sharp in its place ([fits]), and it's asked again in its turn. */
    fun keep(owner: SizedPicture, bitmap: Bitmap, dim: (() -> Unit)? = null, letGo: () -> Unit) {
        waiting -= owner
        if (!owner.view.isAttachedToWindow) return
        tightUntil = SystemClock.uptimeMillis() + TIGHT_MS
        holds[owner] = Hold(bitmap, stuck = true, dim = dim, dimAfter = tightUntil, letGo = letGo)
        main.removeCallbacks(retry)
        main.postDelayed(retry, TIGHT_MS)
        listen()
    }

    /**
     * Those whose cards the page has left behind go back to a small copy, room or not: held up to the limit, they took 18 MB more after a
     * trip down a page of twenty photos than as it opened (S1, 2026-12-25). Not a hidden view's, which comes back as it was.
     */
    private fun leaveBehind() {
        val leaving = holds.filter { (owner, hold) ->
            owner.view.isShown && if (hold.stuck && hold.dim == null) !tight && owner.away() > 0 else owner.leftBehind()
        }
        for (owner in leaving.keys) holds.remove(owner)?.letGo?.invoke()
    }

    private fun reservedCost(excluding: SizedPicture? = null, heldKeys: Set<String> = emptySet(), extraKey: String? = null, extraBytes: Long = 0L): Long {
        reserved.keys.removeAll { !it.view.isAttachedToWindow }
        var anonymous = 0L
        val byKey = HashMap<String, Long>()
        fun add(key: String?, bytes: Long) {
            if (bytes <= 0L) return
            if (key != null && key in heldKeys) return
            if (key == null) anonymous += bytes else byKey[key] = maxOf(byKey[key] ?: 0L, bytes)
        }
        for ((owner, res) in reserved) if (owner !== excluding) add(res.key, res.bytes)
        add(extraKey, extraBytes)
        return cost(anonymous) + byKey.values.sumOf(::cost)
    }

    /** Whether any visible (`away == 0`) initial load is still waiting to decide its full-color reservation. */
    fun hasVisibleDeciding(): Boolean {
        val had = deciding.isNotEmpty()
        val now = SystemClock.uptimeMillis()
        deciding.entries.removeAll { (it, until) ->
            !it.view.isAttachedToWindow || !it.view.isShown || it.away() > 0 || now >= until
        }
        if (deciding.isEmpty()) {
            main.removeCallbacks(decideCap)
            if (had) {
                if (deferred.isNotEmpty()) {
                    main.removeCallbacks(flushDeferred)
                    main.post(flushDeferred)
                }
                listen()
            }
        }
        return deciding.isNotEmpty()
    }

    /** Marks a visible initial load as pending its dimension/budget decision so off-screen prefetchers don't steal its slot. */
    fun starting(owner: SizedPicture) {
        if (!owner.view.isAttachedToWindow || !owner.view.isShown || owner.away() > 0) return
        deciding[owner] = SystemClock.uptimeMillis() + DECIDE_MS
        scheduleDecideCap()
        listen()
    }

    /** Clears [owner] from [deciding] and wakes deferred off-screen prefetchers once all visible loads have decided. */
    fun decided(owner: SizedPicture) {
        if (deciding.remove(owner) != null) {
            if (!hasVisibleDeciding()) {
                if (deferred.isNotEmpty()) {
                    main.removeCallbacks(flushDeferred)
                    main.post(flushDeferred)
                }
            } else {
                scheduleDecideCap()
            }
            listen()
        }
    }

    private fun onDecideCap() {
        if (!hasVisibleDeciding()) {
            main.removeCallbacks(flushDeferred)
            resumeDeferred()
        } else {
            scheduleDecideCap()
        }
    }

    private fun scheduleDecideCap() {
        main.removeCallbacks(decideCap)
        val earliest = deciding.values.minOrNull() ?: return
        main.postDelayed(decideCap, (earliest - SystemClock.uptimeMillis()).coerceAtLeast(0L))
    }

    /** Defers an off-screen prefetcher until visible initial loads finish deciding their reservations. */
    fun deferOffscreen(owner: SizedPicture, start: () -> Unit): Boolean {
        if (!owner.view.isAttachedToWindow || !owner.view.isShown || !hasVisibleDeciding()) return false
        deferred[owner] = start
        listen()
        return true
    }

    private fun resumeDeferred(onlyVisible: Boolean = false) {
        if (deferred.isEmpty()) return
        val allReady = !hasVisibleDeciding()
        if (!allReady && !onlyVisible) return
        val ready = ArrayList<() -> Unit>()
        val it = deferred.entries.iterator()
        while (it.hasNext()) {
            val (owner, run) = it.next()
            if (!owner.view.isAttachedToWindow) {
                it.remove()
            } else if (allReady || (owner.view.isShown && owner.away() == 0)) {
                it.remove()
                ready += run
            }
        }
        listen()
        for (run in ready) run()
    }

    /** Read-only check: whether [fullBytes] fits in full color alongside currently held and in-flight reserved pictures. */
    fun canTakeFull(owner: SizedPicture, key: String?, fullBytes: Long): Boolean {
        if (tight || releasing || !owner.view.isAttachedToWindow) return false
        val away = owner.away()
        if (away > 0 && hasVisibleDeciding()) return false
        val sizes = HashMap<Bitmap, Long>()
        val heldKeys = HashSet<String>()
        for (cover in previous.values) sizes[cover] = cover.allocationByteCount.toLong()
        // brightened swaps every dull card sharing this copy in one step. Other loads still
        // see both the current holds and the reservation until that swap actually happens.
        val replacing = if (reading === owner) holds[owner]?.bitmap else null
        for ((it, hold) in holds) {
            if (it === owner || !it.view.isAttachedToWindow) continue
            if (hold.bitmap === replacing && it in dull) continue
            // A visible picture may dim an off-screen dimmable one (same priority as hold()); prefetch leaves all full.
            val bytes = if (away == 0 && !hold.stuck && it.away() > 0 && hold.canDim) hold.bytes / 2 else hold.bytes
            sizes[hold.bitmap] = maxOf(sizes[hold.bitmap] ?: 0L, bytes)
            if (hold.bitmap.config == Bitmap.Config.ARGB_8888 && !hold.dimming && bytes == hold.bytes && hold.key != null) {
                heldKeys += hold.key
            }
        }
        return sizes.values.sumOf(::cost) + reservedCost(owner, heldKeys, key, fullBytes) <= limit
    }

    /** Whether [owner] already has an in-flight full-color reservation. */
    fun isReserved(owner: SizedPicture): Boolean = owner in reserved

    /** Reserves [fullBytes] for an in-flight full-color load of [owner]; false when held + reserved pictures leave no room. */
    fun reserveFull(owner: SizedPicture, key: String?, fullBytes: Long): Boolean {
        if (owner in reserved || !canTakeFull(owner, key, fullBytes)) return false
        reserved[owner] = Reservation(key, fullBytes)
        return true
    }

    /** Releases any pending full-color reservation for [owner] (delivery, failure, or cancellation). */
    fun releaseFull(owner: SizedPicture) {
        if (reserved.remove(owner) != null) roomFreed(owner)
    }

    private fun roomFreed(owner: SizedPicture) {
        if (waiting.isNotEmpty()) soon()
        else if (reading !== owner && dull.isNotEmpty()) rest()
    }

    /**
     * Whether [owner]'s picture, [bytes] large, would stay: with those as near as it, or nearer, there's room for it, and the others give
     * way. Asked before one is read, so none is read again and again only to be refused.
     */
    fun fits(owner: SizedPicture, bytes: Long, reusing: Bitmap? = null): Boolean {
        if (tight) return false
        val away = owner.away()
        // Until the copies finish, even an empty place may be needed by a visible photo still loading.
        if (away > 0 && reusing == null && releasing) return false
        val nearer = holds.filter { (it, hold) -> it !== owner && it.view.isAttachedToWindow && (hold.stuck || it.away() <= away) }.values
        if (reusing != null) return total(nearer, listOf(reusing), allowDim = true) <= limit
        // Prefetch leaves every other picture sharp. A visible photo may displace a more distant one.
        val keep = if (away > 0) holds.values else nearer
        val inFlight = if (away > 0) reservedCost(owner) else 0L
        if (total(keep, allowDim = true) + inFlight + cost(bytes) > limit) return false
        // Let the worker make space before starting another decode. copiedFrom wakes the waiting photo.
        if (used + cost(bytes) > limit && (holds.values.any { it.dimming } || dimOne())) return false
        return true
    }

    fun drop(owner: SizedPicture, keepCover: Boolean = false) {
        val had = holds.remove(owner)
        if (!keepCover) previous.remove(owner)
        else if (had != null) previous[owner] = had.bitmap
        val hadReserved = reserved.remove(owner) != null
        deferred.remove(owner)
        decided(owner)
        waiting -= owner
        dull -= owner
        if (reading === owner) reading = null
        listen()
        if ((had != null || hadReserved) && waiting.isNotEmpty()) soon() else rest()
    }

    fun coverAnswered(owner: SizedPicture) {
        if (previous.remove(owner) != null) roomFreed(owner)
    }

    /** [owner] shows a small copy until it's near. */
    fun await(owner: SizedPicture) {
        if (!owner.view.isAttachedToWindow) return
        waiting += owner
        listen()
    }

    fun reconsider(owner: SizedPicture) {
        await(owner)
        soon()
    }

    private fun listen() {
        val any = anyone()
        val on = any?.view?.viewTreeObserver
        if (on === observer && (on == null || on.isAlive)) return
        observer?.takeIf { it.isAlive }?.let { it.removeOnScrollChangedListener(scrolled); it.removeOnGlobalLayoutListener(laidOut) }
        observer = on?.also { it.addOnScrollChangedListener(scrolled); it.addOnGlobalLayoutListener(laidOut) }
    }

    private fun anyone(): SizedPicture? =
        (waiting.asSequence() + holds.keys + deciding.keys + deferred.keys).firstOrNull { it.view.isAttachedToWindow }

    /** Looks at who's near now, once a scroll has gone on for [LOOK_MS]: not in each of its frames. */
    private fun soon() {
        rest()
        if (look != null || anyone() == null) return
        look = Runnable {
            look = null
            reserved.keys.removeAll { !it.view.isAttachedToWindow }
            holds.keys.removeAll { !it.view.isAttachedToWindow }
            waiting.removeAll { !it.view.isAttachedToWindow }
            dull.removeAll { it !in holds }
            resumeDeferred(onlyVisible = true)
            leaveBehind()
            // Sharpen on-screen pictures ahead of off-screen prefetch so visible cards claim budget first.
            for ((owner, _) in waiting.map { it to it.away() }.sortedBy { it.second }) {
                if (!owner.view.isAttachedToWindow || !owner.due()) continue
                waiting -= owner
                owner.sharpen()
            }
            listen()
        }.also { main.postDelayed(it, LOOK_MS) }
    }

    companion object {
        private const val LOOK_MS = 80L
        internal const val DECIDE_MS = 1_500L
        internal const val REST_MS = 1_000L
        private const val AGAIN_MS = 60_000L
        internal const val TIGHT_MS = 10_000L
        private const val MB = 1024L * 1024

        /** Area cap for one sharp card picture (6.0 MiB at 4 B/px / 3.0 MiB at 2 B/px), matching backdrop limits (#4153). */
        internal const val MAX_CARD_PIXELS = VitroImageCache.MAX_BACKDROP_BYTES / 2 / 4

        /**
         * [limit] for this device: 8 MB with 1 GB of memory, 12 with 2 GB, 32 above, and never more than an eighth of what Android
         * gives the app, where a bitmap counts against that (before Android 8).
         */
        fun limitFor(context: Context): Long {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 8 * MB
            val total = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
            return limitOf(total, if (Platform.hasNativeBitmaps) null else am.memoryClass)
        }

        /** The most one picture may take while it's read twice as large as it's shown ([ImageBody.largestRead]), on a panel with this [limit]. */
        fun largestRead(limit: Long): Long = limit * 3 / 2

        /** [limitFor] a device with [total] bytes, whose heap of [heapMb] holds the bitmaps too (tests). MemTotal reads below the nominal size. */
        fun limitOf(total: Long, heapMb: Int?): Long {
            val byMemory = when {
                total <= 1_300 * MB -> 8 * MB
                total <= 2_300 * MB -> 12 * MB
                else -> 32 * MB
            }
            return if (heapMb == null) byMemory else min(byMemory, heapMb * MB / 8)
        }
    }
}
