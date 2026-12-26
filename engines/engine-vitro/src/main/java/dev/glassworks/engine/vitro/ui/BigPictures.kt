/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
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
 * The card layers have a limit of their own ([LayerPool.budgetBytes], 16 MB on a 2 GB panel), in GPU memory: both can be full at once.
 */
internal class BigPictures(private val limit: Long) {
    /** [stuck]: there was no memory for its small copy, so it gives no way to another ([keep]). */
    private class Hold(val bitmap: Bitmap, val stuck: Boolean = false, val letGo: () -> Unit)

    private val holds = LinkedHashMap<SizedPicture, Hold>()
    private val waiting = LinkedHashSet<SizedPicture>()
    private val main = Handler(Looper.getMainLooper())
    private val retry = Runnable { soon() }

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

    /** Till when no photo that shows as a small one gets a sharp one, not even one on its way: there was no memory for a copy just now ([keep]). */
    private var tightUntil = 0L
    val tight: Boolean get() = SystemClock.uptimeMillis() < tightUntil
    private var observer: ViewTreeObserver? = null
    private var look: Runnable? = null
    private val scrolled = ViewTreeObserver.OnScrollChangedListener { soon() }

    /** A view that was hidden, or whose cards above changed, is laid out again. */
    private val laidOut = ViewTreeObserver.OnGlobalLayoutListener { soon() }

    /** What the pictures held take ([cost]), each counted once however many cards show it. */
    val used: Long get() = total(holds.values, outgoing)

    private fun total(of: Collection<Hold>, copies: List<Bitmap> = emptyList()) =
        (of.map { it.bitmap } + copies).distinct().sumOf { cost(it.allocationByteCount.toLong()) }

    /**
     * What a picture of [bytes] takes once it's drawn: its pixels, and the copy Android makes of them for the graphics chip. Twenty photos
     * of 13 MB took 27 MB more than their small ones on an S1 (2026-12-24).
     */
    private fun cost(bytes: Long) = 2 * bytes

    /**
     * [owner] wants to show [bitmap]: true when it may, with others sent back to a small copy ([letGo]) for it if they're farther off.
     * False: it's the farthest itself, or everything's on screen and there's no room.
     */
    fun hold(owner: SizedPicture, bitmap: Bitmap, letGo: () -> Unit): Boolean {
        VitroThreads.assertMain("BigPictures.hold")
        holds.keys.filter { !it.view.isAttachedToWindow && it !== owner }.forEach(holds::remove)
        holds.remove(owner)
        holds[owner] = Hold(bitmap, letGo = letGo)
        // Choose what stays. Evicting another can't free a copy that's already on its way out.
        while (total(holds.values) > limit) {
            // The last to ask gives way among those as near.
            val far = holds.keys.reversed().maxByOrNull { it.away() } ?: break
            val hold = holds.remove(far) ?: break
            if (far === owner) return false
            hold.letGo()
        }
        waiting -= owner
        listen()
        return true
    }

    /** [owner] goes on showing [bitmap], room or not, as there was no memory for a small copy: it counts, no other is read sharp in its place ([fits]), and it's asked again in its turn. */
    fun keep(owner: SizedPicture, bitmap: Bitmap, letGo: () -> Unit) {
        waiting -= owner
        if (!owner.view.isAttachedToWindow) return
        holds[owner] = Hold(bitmap, stuck = true, letGo = letGo)
        tightUntil = SystemClock.uptimeMillis() + TIGHT_MS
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
            owner.view.isShown && if (hold.stuck) !tight && owner.away() > 0 else owner.leftBehind()
        }
        for (owner in leaving.keys) holds.remove(owner)?.letGo?.invoke()
    }

    /**
     * Whether [owner]'s picture, [bytes] large, would stay: with those as near as it, or nearer, there's room for it, and the others give
     * way. Asked before one is read, so none is read again and again only to be refused.
     */
    fun fits(owner: SizedPicture, bytes: Long, reusing: Bitmap? = null): Boolean {
        if (tight) return false
        val away = owner.away()
        // Until the copies finish, even an empty place may be needed by a visible photo still loading.
        if (away > 0 && reusing == null) return !releasing && used + cost(bytes) <= limit
        val nearer = holds.filter { (it, hold) -> it !== owner && it.view.isAttachedToWindow && (hold.stuck || it.away() <= away) }.values
        return if (reusing != null) total(nearer, listOf(reusing)) <= limit else total(nearer) + cost(bytes) <= limit
    }

    fun drop(owner: SizedPicture) {
        val had = holds.remove(owner)
        waiting -= owner
        listen()
        if (had != null && waiting.isNotEmpty()) soon()
    }

    /** [owner] shows a small copy until it's near. */
    fun await(owner: SizedPicture) {
        waiting += owner
        listen()
    }

    private fun listen() {
        val any = anyone()
        val on = any?.view?.viewTreeObserver
        if (on === observer && (on == null || on.isAlive)) return
        observer?.takeIf { it.isAlive }?.let { it.removeOnScrollChangedListener(scrolled); it.removeOnGlobalLayoutListener(laidOut) }
        observer = on?.also { it.addOnScrollChangedListener(scrolled); it.addOnGlobalLayoutListener(laidOut) }
    }

    private fun anyone(): SizedPicture? = (waiting.asSequence() + holds.keys).firstOrNull { it.view.isAttachedToWindow }

    /** Looks at who's near now, once a scroll has gone on for [LOOK_MS]: not in each of its frames. */
    private fun soon() {
        if (look != null || anyone() == null) return
        look = Runnable {
            look = null
            leaveBehind()
            for (owner in waiting.toList()) {
                if (!owner.view.isAttachedToWindow || !owner.due()) continue
                waiting -= owner
                owner.sharpen()
            }
            listen()
        }.also { main.postDelayed(it, LOOK_MS) }
    }

    companion object {
        private const val LOOK_MS = 80L
        internal const val TIGHT_MS = 10_000L
        private const val MB = 1024L * 1024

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

/**
 * One picture of a card, shown in [view], read at the size it's drawn at once that's known: after the first layout, and in a card
 * within a screen of what's seen. One farther down shows a copy as small as before until the page comes near it, and one whose box grows keeps
 * what it shows until the sharper one is there. [box] says what it's drawn in now, null while that isn't known.
 */
internal class SizedPicture(private val ctx: VitroCardContext, val view: View, private val box: () -> PictureBox?) : View.OnLayoutChangeListener, View.OnAttachStateChangeListener {
    private val pictures get() = ctx.session.bigPictures(ctx.context)
    internal val picturesForTests: BigPictures get() = pictures
    private var url: String? = null
    private var show: ((Bitmap?) -> Unit)? = null
    private var refused: () -> Unit = {}
    private var asked = 0
    private var first: (() -> Unit)? = null

    /** The long side of what's shown, and the picture's own size, px. */
    private var shown = 0
    private var natural: Pair<Int, Int>? = null

    /** For an SVG, which can be drawn at any size: how many times as wide as high it is, the size of the one shown, and the last asked for. */
    private var svg: Float? = null
    private var size: Pair<Int, Int>? = null
    private var tried: Pair<Int, Int>? = null

    /** How many bytes a pixel of it takes, by its kind. */
    private var config: Bitmap.Config? = null

    /** Counts what's shown and what's on its way to be, so a small copy that comes late isn't shown over a sharp one. */
    private var step = 0

    /** The large one it holds, if it does. */
    private var held: Bitmap? = null

    /** Still shown while the small copy is made. A quick return cancels the swap without another decode. */
    private var shrinking: Bitmap? = null

    /** Loads [url] and hands it to [done], as [VitroCardContext.loadImage] does with this view, and again, sharper, when that's due. */
    fun load(url: String, refused: () -> Unit = {}, done: (Bitmap?) -> Unit) {
        val ask = ++asked
        this.url = url
        show = done
        this.refused = refused
        shown = 0
        natural = null
        svg = null
        tried = null
        held = null
        shrinking = null
        pictures.drop(this)
        unlisten()
        view.addOnLayoutChangeListener(this)
        view.addOnAttachStateChangeListener(this)
        val go = { if (ask == asked) begin(ask) }
        // A card being built has no size yet: the layout in the same frame gives it one. One that has none after it (squeezed away)
        // loads as before.
        fun waits() = view.isAttachedToWindow && !view.isLaidOut
        if (view.isLaidOut) go() else if (waits()) first = go else ctx.main.post { if (waits()) first = go else go() }
    }

    /** Shows nothing more, and lets go of what it holds. */
    fun clear() {
        asked++
        url = null
        show = null
        first = null
        held = null
        shrinking = null
        SharpPictures.forget(this)
        unlisten()
        pictures.drop(this)
    }

    private fun unlisten() {
        view.removeOnLayoutChangeListener(this)
        view.removeOnAttachStateChangeListener(this)
    }

    private fun begin(ask: Int) {
        val url = url ?: return
        val at = if (near() && !isCamera(url)) box() else null
        ctx.loadImage(url, view, box = at, refused = { if (ask == asked && shown == 0) refused() }) { got(ask, it) }
    }

    private fun got(ask: Int, bitmap: Bitmap?) {
        if (ask != asked) return
        // Freed while it was on its way here, as the last card that had it let it go: read again.
        if (bitmap?.isRecycled == true) return begin(ask)
        if (bitmap == null) { if (shown == 0) show?.invoke(null); return }
        svg = VitroImageCache.drawnRatio(bitmap)
        natural = VitroImageCache.naturalSize(bitmap) ?: (bitmap.width to bitmap.height)
        val long = max(bitmap.width, bitmap.height)
        val big = long > VitroCardContext.MAX_IMAGE_DIM
        if (big && shown > 0 && pictures.tight) return pictures.await(this)
        if (big && !pictures.hold(this, bitmap) { small(bitmap) }) return small(bitmap)
        put(bitmap)
        held = bitmap.takeIf { big }
        if ((!big || svg != null) && wants()) whenDue()
    }

    private fun put(bitmap: Bitmap) {
        step++
        shrinking = null
        shown = max(bitmap.width, bitmap.height)
        size = bitmap.width to bitmap.height
        config = bitmap.config
        show?.invoke(bitmap)
        SharpPictures.shows(this, bitmap.takeIf { shown > VitroCardContext.MAX_IMAGE_DIM })
    }

    /** Is sharp once there's reason and room for it: at once, or as the page comes near. */
    private fun whenDue() { if (due()) sharpen() else pictures.await(this) }

    /** Whether to read it sharp now: it's near, its box needs it, and it would stay. */
    fun due(): Boolean {
        if (!near() || !wants()) return false
        shrinking?.let { return pictures.fits(this, it.allocationByteCount.toLong(), it) }
        svg?.let { ratio ->
            val (w, h) = box()?.drawn(ratio) ?: return false
            return max(w, h) <= VitroCardContext.MAX_IMAGE_DIM || pictures.fits(this, 4L * w * h)
        }
        val (w, h) = natural ?: return false
        val long = (box() ?: return false).longSide(w, h).toLong()
        return pictures.fits(this, long * long * min(w, h) / max(w, h) * (if (config == Bitmap.Config.RGB_565) 2 else 4) * 101 / 100)
    }

    /** The key the usual, small picture of this address is cached under, as [VitroCardContext.loadImage] has it; null for one it doesn't cache there. */
    private fun smallKey(): String? = url?.trim()?.takeUnless { it.startsWith("data:", ignoreCase = true) || MediaSourceResolver.isMediaSource(it) || VitroCardContext.isLive(it) }?.let(ctx::absoluteUrl)

    /**
     * Shows a copy of [bitmap] as small as pictures were before: there's no room for it, or the page has gone far from it. The one the
     * cache still has, else a new one, which goes there: twenty photos were in memory twice as small ones (S1, 2026-12-25). Made off the
     * main thread, as this runs while somebody scrolls. The outgoing picture counts until the swap and its last frame.
     */
    private fun small(bitmap: Bitmap) {
        shrinking = bitmap.takeIf { held === it }
        held = null
        tried = null
        val key = smallKey()
        val generation = VitroImageCache.generation
        val trim = VitroImageCache.trimEpoch
        key?.let(VitroImageCache::getBitmap)?.takeIf { max(it.width, it.height) <= VitroCardContext.MAX_IMAGE_DIM }?.let { cached ->
            // Not while the one that asked is still counting what it holds ([BigPictures.hold]).
            val (ask, turn) = asked to ++step
            postCopy(bitmap) { if (stillSmall(ask, turn)) put(cached) }
            pictures.copying(bitmap)
            pictures.await(this)
            return
        }
        val own = natural?.let { (w, h) -> max(w, h) } ?: max(bitmap.width, bitmap.height)
        val ratio = svg
        val usual = if (ratio != null) VitroCardContext.MAX_IMAGE_DIM else own / ImageBody.sampleOf(own, VitroCardContext.MAX_IMAGE_DIM)
        val scale = usual.toFloat() / max(bitmap.width, bitmap.height)
        if (shrinking == null) shown = (max(bitmap.width, bitmap.height) * scale).toInt()
        config = bitmap.config
        val ask = asked
        val turn = ++step
        // Ahead of what's being loaded: until it's there the large one is still held.
        ImagePool.runFirst {
            // A rejected resize must wake the same waiters as one that ran out of memory.
            val copy = runCatching {
                shrink(bitmap, max(1, (bitmap.width * scale).toInt()), max(1, (bitmap.height * scale).toInt()))
            }.getOrNull()
            postCopy(bitmap) {
                // Unless another picture, or this one sharp again, came first.
                if (copy != null && ratio != null) VitroImageCache.recordDrawn(copy, ratio)
                if (copy != null && key != null) VitroImageCache.putBitmap(key, copy, generation, trim)
                if (stillSmall(ask, turn)) {
                    natural?.let { (w, h) -> VitroImageCache.recordNaturalSize(copy ?: bitmap, w, h) }
                    put(copy ?: bitmap)
                    if (copy == null) {
                        held = bitmap
                        pictures.keep(this, bitmap) { small(bitmap) }
                    }
                }
            }
        }
        // Register only once queued. Neither the swap nor recycling can run until this main-thread call returns.
        pictures.copying(bitmap)
        pictures.await(this)
    }

    private inline fun postCopy(bitmap: Bitmap, crossinline swap: () -> Unit) {
        ctx.main.post {
            try {
                swap()
            } finally {
                pictures.copiedFrom(bitmap, view)
            }
        }
    }

    /** The copy can arrive after a scroll back but before the next look. Reclaim the original while it's still shown. */
    private fun stillSmall(ask: Int, turn: Int): Boolean {
        if (ask != asked || turn != step) return false
        if (shrinking != null && away() == 0 && due()) sharpen()
        return turn == step
    }

    /** Whether its box needs a sharper copy than the one shown. */
    private fun wants(): Boolean {
        val (w, h) = natural ?: return false
        if (shown == 0 || isCamera(url ?: return false)) return false
        svg?.let { ratio ->
            val target = box()?.drawn(ratio) ?: return false
            // Reclaim a shrinking SVG only if it still matches the box. Otherwise redraw after the copy lands.
            return if (shrinking != null) target == size else target != size && target != tried
        }
        return (box() ?: return false).longSide(w, h) > if (shrinking != null) VitroCardContext.MAX_IMAGE_DIM else shown + 1
    }

    /** Reads it at its size now, what's shown staying until it's there. */
    fun sharpen() {
        val url = url ?: return
        val at = box() ?: return
        if (!wants()) return
        shrinking?.let { bitmap ->
            if (pictures.hold(this, bitmap) { small(bitmap) }) {
                step++
                shrinking = null
                held = bitmap
            } else pictures.await(this)
            return
        }
        val ask = asked
        val target = svg?.let(at::drawn)
        tried = target
        ctx.loadImage(url, view, box = at) { sharper ->
            if (ask != asked) return@loadImage
            if (sharper != null) {
                if (target != null || max(sharper.width, sharper.height) > shown) got(ask, sharper)
            } else if (target != null && tried === target) {
                // Only this attempt failed. Wait for a scroll or layout, as for a small photo.
                tried = null
                if (view.isAttachedToWindow && wants()) pictures.await(this)
            }
        }
    }

    /** A camera's still: it changes by itself and is read again and again, at the usual size, as the camera cards' own are. */
    private fun isCamera(url: String) = VitroCardContext.isLive(url) || "/api/camera_proxy" in url

    /** How far off screen, px down or up, 0 for one that's on it; the farthest for one that isn't shown. */
    fun away(): Int {
        if (!view.isAttachedToWindow || !view.isShown) return Int.MAX_VALUE
        val at = IntArray(2).also(view::getLocationInWindow)
        val window = Rect(0, 0, view.rootView.width, view.rootView.height)
        return max(0, max(at[1] - window.bottom, -(at[1] + view.height)) + 1)
    }

    /** Farther off screen than [near], by half a screen: one at the edge doesn't come and go. */
    fun leftBehind(): Boolean = away() > view.rootView.height * 3 / 2

    /** On screen, or within one screen of it. */
    fun near(): Boolean = away() <= view.rootView.height + 1

    /** A card that left the page (its view rebuilt) counts for nothing there, and isn't kept for its picture. */
    override fun onViewDetachedFromWindow(v: View) = pictures.drop(this)

    /** Back on the page: it counts again. */
    override fun onViewAttachedToWindow(v: View) {
        val bitmap = held
        if (bitmap != null) { if (!pictures.hold(this, bitmap) { small(bitmap) }) small(bitmap) } else if (wants()) whenDue()
    }

    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
        first?.let { first = null; it(); return }
        if ((r - l != or - ol || b - t != ob - ot) && wants()) whenDue()
    }

    companion object {
        /** Makes a small copy, or a test's stand-in. */
        internal var shrink: (Bitmap, Int, Int) -> Bitmap = { from, w, h -> Bitmap.createScaledBitmap(from, w, h, true) }
    }
}
