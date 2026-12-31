/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import dev.glassworks.engine.vitro.cards.PictureFallback

/**
 * How a picture's load ended: with [bitmap], or without one, and then whether anything [answered] (a 404 does, a lost connection
 * doesn't). [refused]: there's no such picture, an answer that isn't one, where a browser's `<img>` has its `error`. Not a load
 * that was given up, that a new sign-in cut off, or of an SVG that sends its view to Home Assistant's frontend. [stopped]: the page
 * that asked first closed. Whoever waited with it asks again.
 */
internal class LoadedPicture(val bitmap: Bitmap?, val answered: Boolean = true, val refused: Boolean = false,
    val body: ByteArray? = null, val failedDepth: Boolean? = null, val stopped: Boolean = false,
)

/**
 * Deliver a cache hit on the revealing frame when requested. A worker's answer always goes through the main queue. [again]: asks for
 * the picture once more, when the load it waited for was stopped and this one wasn't.
 */
internal class PictureDelivery(
    private val main: Handler, name: String, private val shape: ShapeFirst?, private val snapshot: SnapshotFetch?,
    private val done: (LoadedPicture) -> Unit, private val stop: SnapshotFetch? = null, private val again: (() -> Unit)? = null,
) : (LoadedPicture?) -> Unit {
    private val load = ImageLoads.start("image", name)
    val generation = VitroImageCache.generation

    override fun invoke(got: LoadedPicture?) {
        main.post { finish(got) }
    }

    fun cached(hit: Bitmap, reveal: Boolean) {
        if (reveal) finish(LoadedPicture(hit)) else invoke(LoadedPicture(hit))
    }

    private fun finish(got: LoadedPicture?) {
        try {
            // Share even a fast 404 with other sizes until delivery. It leaves no cached bitmap.
            shape?.over(got ?: LoadedPicture(null))
            if (got?.stopped == true && again != null && stop?.cancelled != true && generation == VitroImageCache.generation) again.invoke()
            else if (got != null && generation == VitroImageCache.generation) done(got) else {
                if (snapshot != null) got?.bitmap?.recycle()
                done(LoadedPicture(null))
            }
        } finally {
            ImageLoads.end(load)
        }
    }
}

/**
 * The pictures of a page that got no answer (#4126), asked for once more when Home Assistant's connection is back: those
 * on screen first, [AT_ONCE] under way at a time. A connection that stays up says nothing about pictures (a proxy may have lost
 * only their route), so while it's up they're asked for again after [FIRST_MS], and then at most every [LATER_MS]. Listens, and has
 * a timer, only while one waits. Main thread.
 */
internal class PicturesAgain(private val session: VitroSession) {
    private val waiting = LinkedHashSet<PictureAsk>()
    private val ready = ArrayDeque<PictureAsk>()
    private var unwatch: (() -> Unit)? = null
    private var underWay = 0

    /** The slow second chance: its next turn, and when it had the last ([SystemClock.uptimeMillis]). */
    private var timer: Runnable? = null
    private var lastTurn = -LATER_MS

    val epoch: Long get() = session.haConnectionEpoch()

    /** [ask], sent over the connection of [since], waits for the next one, which may be up by now. */
    fun add(ask: PictureAsk, since: Long) {
        // A card that asks again by itself has one waiting already; one whose picture keeps changing leaves old ones.
        val own = waiting.filter { it.view === ask.view }
        (own.filter { it.url == ask.url && it.box == ask.box } + own.dropLast(MOST_IN_A_VIEW - 1)).forEach { waiting -= it; it.forget() }
        waiting += ask
        schedule()
        if (unwatch == null) unwatch = session.watchConnection { up -> session.main.post { heard(up) } }
        if (!session.haConnected()) ask.release()
        if (session.haConnected() && epoch != since) back()
    }

    fun remove(ask: PictureAsk) {
        waiting -= ask
        ready -= ask
        listen()
    }

    /** No answer is no failure: a card built while the connection is out asks too, and waits here with the others. */
    private fun heard(up: Boolean) {
        waiting.forEach { it.release() }
        if (up) back()
    }

    /** The next turn while the connection is up; one that's down brings the pictures itself when it's back. */
    private fun schedule() {
        if (timer != null || !session.haConnected()) return
        val now = SystemClock.uptimeMillis()
        timer = Runnable {
            timer = null
            if (!session.haConnected()) return@Runnable
            lastTurn = SystemClock.uptimeMillis()
            back()
        }.also { session.main.postDelayed(it, maxOf(FIRST_MS, lastTurn + LATER_MS - now)) }
    }

    private fun back() {
        ready += waiting.sortedByDescending { it.view.isShown }
        waiting.clear()
        listen()
        next()
    }

    private fun next() {
        while (underWay < AT_ONCE) {
            val ask = ready.removeFirstOrNull() ?: return
            underWay++
            ask.again { underWay--; next() }
        }
    }

    private fun listen() {
        if (waiting.isNotEmpty()) return
        unwatch?.invoke()
        unwatch = null
        timer?.let(session.main::removeCallbacks)
        timer = null
    }

    private companion object {
        /** The loader's own threads ([ImagePool.THREADS]). */
        const val AT_ONCE = ImagePool.THREADS

        const val FIRST_MS = 2 * 60_000L
        const val LATER_MS = 10 * 60_000L

        /** More than any card shows, and an end to what a player's changing artwork leaves behind. */
        const val MOST_IN_A_VIEW = 32
    }
}

/** One changing picture on a view. Other pictures on that view, such as a player's placeholder, wait independently. */
class PictureSlot {
    internal var current: PictureAsk? = null

    fun clear() {
        current?.cancel()
        current = null
    }
}

/**
 * One picture for [view]: fetched once the view is on screen, as HA's page never loads a hidden card's images, and again
 * when it got no answer ([PicturesAgain]). It waits on its view and goes with it: a view that leaves the page takes the
 * wait along, and goes on with it when it's back. [done] hears once, and a second time only with a picture; [refused], before it,
 * when there is none to be had ([LoadedPicture.refused]). Main thread.
 */
internal class PictureAsk(
    val url: String,
    val view: View,
    private val pictures: PicturesAgain,
    private val main: Handler,
    private val fetch: (done: (LoadedPicture) -> Unit) -> Unit,
    private val done: (Bitmap?) -> Unit,
    /** The size it's asked at: one address at two sizes is two pictures. */
    val box: PictureBox? = null,
    private val refused: () -> Unit = {},
    private val slot: PictureSlot? = null,
) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    /** Waits for the first frame that shows [view] ([observer]), for the connection after [since], or for nothing. */
    private enum class Wait { NONE, SHOWN, CONNECTION }

    private var wait = Wait.NONE
    private var observer: ViewTreeObserver? = null
    private var since = 0L
    private var told = false
    private var ended: (() -> Unit)? = null

    /** The cache's generation it was asked under: a sign-in change since ends it, nothing is asked with old credentials. */
    private val generation = VitroImageCache.generation

    init {
        slot?.clear()
        slot?.current = this
    }

    private val current get() = slot == null || slot.current === this

    /** A shared fetch already under way can finish, but can't show its result or start another wait. */
    fun cancel() {
        if (wait == Wait.CONNECTION) pictures.remove(this)
        stopWaiting()
    }

    /**
     * A view not attached yet decides on the next turn of the main loop (the build attaches a card in the turn that
     * creates it); one never attached (built on its own) loads then.
     */
    fun start() { if (view.isAttachedToWindow) decide() else main.post(::decide) }

    /** The connection is back; [ended] once this no longer takes the loader's time. */
    fun again(ended: () -> Unit) {
        this.ended = ended
        stopWaiting()
        decide()
    }

    private fun decide() {
        if (!current) return end()
        if (generation != VitroImageCache.generation && told) {
            slot?.current = null
            return end()
        }
        if (view.isAttachedToWindow && !view.isShown) {
            waitFor(Wait.SHOWN)
            observer = view.viewTreeObserver.also { it.addOnPreDrawListener(this) }
            end()
        } else load()
    }

    private fun load() {
        since = pictures.epoch
        fetch { got ->
            end()
            if (!current) return@fetch
            if (got.refused) refused()
            if (got.bitmap != null || !told) {
                told = true
                done(got.bitmap)
            }
            if (!current) return@fetch // done may have replaced the picture
            if (got.bitmap == null && !got.answered && generation == VitroImageCache.generation) {
                waitFor(Wait.CONNECTION)
                // A view that left meanwhile asks when it's back.
                if (view.isAttachedToWindow) pictures.add(this, since)
            } else slot?.current = null
        }
    }

    /** Lifts [PictureFallback]'s minute, which is for what the server answered. */
    fun release() = PictureFallback.loaded(url)

    /** Another ask took its place. */
    fun forget() {
        stopWaiting()
        if (current) slot?.current = null
    }

    private fun end() { ended?.invoke(); ended = null }

    private fun waitFor(what: Wait) {
        wait = what
        view.addOnAttachStateChangeListener(this)
    }

    private fun stopWaiting() {
        wait = Wait.NONE
        view.removeOnAttachStateChangeListener(this)
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        observer = null
    }

    override fun onPreDraw(): Boolean {
        if (wait == Wait.SHOWN && view.isShown) {
            stopWaiting()
            load()
        }
        return true
    }

    override fun onViewDetachedFromWindow(v: View) {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        observer = null
        if (wait == Wait.CONNECTION) pictures.remove(this)
    }

    override fun onViewAttachedToWindow(v: View) {
        when (wait) {
            Wait.SHOWN -> { stopWaiting(); start() }
            Wait.CONNECTION -> pictures.add(this, since)
            Wait.NONE -> Unit
        }
    }
}
