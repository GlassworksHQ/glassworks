/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.widget.ScrollView
import kotlin.math.max
import kotlin.math.min

/**
 * One picture of a card, shown in [view], read at the size it's drawn at once that's known: after the first layout, and in a card
 * within a screen of what's seen. One farther down shows a copy as small as before until the page comes near it, and one whose box grows keeps
 * what it shows until the sharper one is there. [box] says what it's drawn in now, null while that isn't known.
 */
internal class SizedPicture(
    private val ctx: VitroCardContext,
    val view: View,
    private val public: Boolean = false,
    box: () -> PictureBox?,
) : View.OnLayoutChangeListener, View.OnAttachStateChangeListener {
    private val measured = box

    // A tiny button may still crop a panorama. Once its shape is known, promote that crop
    // to the same page budget as a wide card if the ordinary sample would stretch.
    private fun box(): PictureBox? {
        val at = measured() ?: return null
        if (!at.small) return at
        val (w, h) = natural ?: return at
        return if (at.longSide(w, h) > usualLong()) at.copy(small = false) else at
    }

    private val pictures get() = ctx.session.bigPictures(ctx.context)
    internal val picturesForTests: BigPictures get() = pictures
    private var url: String? = null
    private var show: ((Bitmap?) -> Unit)? = null
    private var refused: () -> Unit = {}
    private var asked = 0
    private var deferredLoad = false
    private val sourceSlot = PictureSlot()
    private var first: (() -> Unit)? = null

    /** The long side of what's shown, and the picture's own size, px. */
    private var shown = 0
    private var natural: Pair<Int, Int>? = null

    /** For an SVG, which can be drawn at any size: how many times as wide as high it is, the size of the one shown, and the last asked for. */
    private var svg: Float? = null
    private var size: Pair<Int, Int>? = null
    private var tried: Pair<Int, Int>? = null

    /** A filtered PNG or a fitted JPEG belongs to one box. Wait for a resize to settle before replacing it. */
    private var plan = false
    private var jpeg = false
    private var resizing = false
    private val resized = Runnable {
        resizing = false
        if (view.isAttachedToWindow && wants()) whenDue()
    }

    /** The usual copy can stand in for a filtered PNG. Retry once for this size, after the last trim. */
    private var retryFor: Pair<Int, Int>? = null
    private val retryPlan = object : Runnable {
        override fun run() {
            if (retryFor != tried) return
            if (PlanPng.cooling) {
                ctx.main.postAtTime(this, PlanPng.waitUntil)
                return
            }
            tried = null
            if (view.isAttachedToWindow && wants()) whenDue()
        }
    }

    private fun deferPlan(target: Pair<Int, Int>) {
        tried = target
        if (retryFor == target) return
        retryFor = target
        ctx.main.removeCallbacks(retryPlan)
        if (PlanPng.cooling) ctx.main.postAtTime(retryPlan, PlanPng.waitUntil)
        else ctx.main.postDelayed(retryPlan, BigPictures.TIGHT_MS)
    }

    /** How many bytes a pixel of a sharp one takes at least: 4 for one that's see-through in parts, 2 for the rest, a flat one too ([PictureColors.canDim]). */
    private var least = 2

    /** It gave up its full color for want of room. */
    private var dull = false

    /** Loaded in 16-bit while off-screen or tight; eligible to upgrade to full color once budget allows. */
    private var pale = false
    private var preview = false

    /** Counts what's shown and what's on its way to be, so a small copy that comes late isn't shown over a sharp one. */
    private var step = 0

    /** The large one it holds, if it does. */
    private var held: Bitmap? = null
    private var heldKey: String? = null

    /** Still shown while the small copy is made. A quick return cancels the swap without another decode. */
    private var shrinking: Bitmap? = null

    /** Generation token for the active full-color reservation so an older callback can't clear a newer one. */
    private var reserving = 0

    /** Non-zero while a [sharpen] load is in flight; prevents duplicate concurrent loads for one card. */
    private var sharpening = 0
    private var sharpenSeq = 0

    /** Backoff after failed or no-larger [sharpen] attempts for [failedBox], reset on URL, box, or connection change. */
    private var sharpenFails = 0
    private var sharpenRetryAt = 0L
    private var failedBox: PictureBox? = null
    private var failedEpoch = -1L

    private fun resetSharpenFails() {
        sharpenFails = 0
        sharpenRetryAt = 0L
        failedBox = null
        failedEpoch = -1L
    }

    private fun sharpenBlocked(at: PictureBox): Boolean {
        if (sharpenFails == 0) return false
        if (at != failedBox || ctx.session.picturesAgain.epoch != failedEpoch) {
            resetSharpenFails()
            return false
        }
        return sharpenFails >= MAX_SHARPEN_FAILS || SystemClock.uptimeMillis() < sharpenRetryAt
    }

    /** Loads [url] and hands it to [done], as [VitroCardContext.loadImage] does with this view, and again, sharper, when that's due. */
    fun load(url: String, refused: () -> Unit = {}, keepCover: Boolean = false, done: (Bitmap?) -> Unit) {
        val ask = ++asked
        deferredLoad = false
        sourceSlot.clear()
        this.url = url
        show = done
        this.refused = refused
        shown = 0
        natural = null
        plan = false
        jpeg = false
        svg = null
        tried = null
        held = null
        shrinking = null
        dull = false
        pale = false
        preview = false
        sharpening = 0
        resetSharpenFails()
        pictures.drop(this, keepCover)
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
        deferredLoad = false
        sourceSlot.clear()
        url = null
        show = null
        first = null
        held = null
        shrinking = null
        sharpening = 0
        resetSharpenFails()
        SharpPictures.forget(this)
        unlisten()
        pictures.drop(this)
    }

    private fun unlisten() {
        ctx.main.removeCallbacks(retryPlan)
        retryFor = null
        ctx.main.removeCallbacks(resized)
        resizing = false
        view.removeOnLayoutChangeListener(this)
        view.removeOnAttachStateChangeListener(this)
    }

    private fun fullBytes(at: PictureBox): Long? = svg?.let { ratio ->
        val (w, h) = at.drawn(ratio) ?: return null
        4L * w * h
    } ?: natural?.let { (w, h) ->
        val long = max(at.longSide(w, h), usualLong()).coerceAtMost(max(w, h)).toLong()
        if (long <= 0L) return null
        4L * long * long * min(w, h) / max(w, h)
    } ?: run {
        // All first requests for the same source must allow for the same worst case, even
        // at different widths. A crop can fill the screen limit in either direction.
        val side = max(at.most, VitroCardContext.MAX_IMAGE_DIM).toLong()
        val pixels = if (at.maxPixels > 0) min(side * side, at.maxPixels.toLong()) else side * side
        4L * pixels
    }

    private fun fullKey(at: PictureBox?): String? = if (at != null) smallKey()?.let { "$it|$at" } else null

    private fun canTakeFull(at: PictureBox): Boolean = fullBytes(at)?.let { pictures.canTakeFull(this, fullKey(at), it) } == true

    private fun reserveFull(at: PictureBox): Int =
        if (fullBytes(at)?.let { pictures.reserveFull(this, fullKey(at), it) } == true) ++reserving else 0

    private fun releaseFull(token: Int) {
        if (token != 0 && token == reserving) pictures.releaseFull(this)
    }

    private fun wantsColor(): Boolean {
        if (!pale || dull || shrinking != null || pictures.isReserved(this)) return false
        val (w, h) = natural ?: return false
        return !isCamera(url ?: return false) && w.toLong() * h > ImageBody.FEW_PX
    }

    private fun usualLong(bitmap: Bitmap? = null): Int {
        if (svg != null) return VitroCardContext.MAX_IMAGE_DIM
        val own = natural?.let { (w, h) -> max(w, h) } ?: bitmap?.let { max(it.width, it.height) } ?: return VitroCardContext.MAX_IMAGE_DIM
        return own / ImageBody.sampleOf(own, VitroCardContext.MAX_IMAGE_DIM)
    }

    /** Whether [bitmap] holds bytes above the usual small copy (larger dimensions or full color past [ImageBody.FEW_PX]). */
    private fun isBig(bitmap: Bitmap, fullRequested: Boolean): Boolean {
        val isPlan = VitroImageCache.isPlan(bitmap)
        if (isPlan && !VitroImageCache.deferred(bitmap) && max(bitmap.width, bitmap.height) <= PlanPng.MAX_THUMB) return false
        val ratio = VitroImageCache.drawnRatio(bitmap) ?: svg
        if (ratio != null) return max(bitmap.width, bitmap.height) > VitroCardContext.MAX_IMAGE_DIM
        val (nw, nh) = VitroImageCache.naturalSize(bitmap) ?: natural ?: (bitmap.width to bitmap.height)
        val usual = max(nw, nh) / ImageBody.sampleOf(max(nw, nh), VitroCardContext.MAX_IMAGE_DIM)
        if (max(bitmap.width, bitmap.height) > usual) return true
        return fullRequested && bitmap.config == Bitmap.Config.ARGB_8888 && !bitmap.hasAlpha() && nw.toLong() * nh > ImageBody.FEW_PX
    }

    private fun begin(ask: Int) {
        deferredLoad = false
        val url = url ?: return
        val at = if (isCamera(url)) null else box()?.takeIf { it.small || near() }
        if (at?.small == true) {
            ctx.loadImage(url, view, public = public, box = at, slot = sourceSlot, refused = { if (ask == asked) refused() }) {
                got(ask, it, fullRequested = false, key = null)
            }
            return
        }
        val key = smallKey()
        if (at != null && key != null && at.maxPixels > 0) {
            val small = VitroImageCache.getBitmap(key)
            if (small != null && VitroImageCache.naturalSize(small) != null) {
                natural = VitroImageCache.naturalSize(small)
                pictures.coverAnswered(this)
                put(small, false)
                // Above it, Markdown images still have zero height. Keep the warm thumbnail until visible.
                preview = true
                if (wantsSize(at) || wantsColor()) pictures.reconsider(this)
                return
            }
        }
        val measured = at != null && key != null
        if (measured && away() > 0 && pictures.deferOffscreen(this) { if (ask == asked) begin(ask) }) {
            deferredLoad = true
            return
        }
        var token = if (at != null && !measured) reserveFull(at) else 0
        if (measured && away() == 0) pictures.starting(this)
        val choose: ((Int, Int) -> Boolean)? = if (at == null || !measured) null else { w, h ->
            if (ask == asked) {
                if (view.isAttachedToWindow) {
                    natural = w to h
                    token = reserveFull(at)
                }
                pictures.decided(this)
            }
            token != 0
        }
        ctx.loadImage(url, view, public = public, fullColor = token != 0, choose = choose, box = at, slot = sourceSlot, refused = { if (ask == asked && shown == 0) refused() }) {
            if (ask == asked) {
                pictures.decided(this)
                releaseFull(token)
            }
            got(ask, it, token != 0, fullKey(at))
        }
    }

    private fun got(ask: Int, bitmap: Bitmap?, fullRequested: Boolean, key: String?) {
        if (ask != asked) return
        // Freed while it was on its way here, as the last card that had it let it go: read again.
        if (bitmap?.isRecycled == true) return begin(ask)
        pictures.coverAnswered(this)
        if (bitmap == null) { if (shown == 0) show?.invoke(null); return }
        val deferred = VitroImageCache.deferred(bitmap)
        if (deferred && shown > 0) {
            // A resize can wait. Never replace the good thumbnail with the fallback.
            planSize(box())?.let(::deferPlan)
            return
        }
        jpeg = VitroImageCache.isJpeg(bitmap)
        svg = VitroImageCache.drawnRatio(bitmap)
        natural = VitroImageCache.naturalSize(bitmap) ?: (bitmap.width to bitmap.height)
        preview = false
        val big = isBig(bitmap, fullRequested)
        // A resize may already have changed box(). Only the original request can share this hold.
        if (big && shown > 0 && pictures.tight && view.isAttachedToWindow) return pictures.await(this)
        if (big) heldKey = key
        if (!view.isAttachedToWindow) {
            plan = VitroImageCache.isPlan(bitmap)
            put(bitmap, big)
            held = bitmap.takeIf { big }
            return
        }
        dull = false
        if (big && !hold(bitmap)) return small(bitmap)
        if (!big && held != null) pictures.drop(this)
        plan = VitroImageCache.isPlan(bitmap)
        put(bitmap, big)
        held = bitmap.takeIf { big }
        if (deferred) {
            size = null
            planSize(box())?.let(::deferPlan)
        } else {
            ctx.main.removeCallbacks(retryPlan)
            retryFor = null
        }
        if (wants()) whenDue() else if (wantsColor()) pictures.await(this)
    }

    private fun planSize(at: PictureBox?) = if (plan) natural?.let { PlanPng.size(at, it.first, it.second) } else null

    private fun hold(bitmap: Bitmap): Boolean =
        pictures.hold(this, bitmap, dim = if (PictureColors.canDim(bitmap)) ({ dim(bitmap) }) else null, key = heldKey) { small(bitmap) }

    /** Shows a copy of [bitmap] in 16 bits, once that's made: there's no room for its full color. */
    private fun dim(bitmap: Bitmap) {
        val ask = asked
        // Not while the one that asked is still counting what it holds, or before this one is shown itself ([got]).
        ctx.main.post {
            if (ask != asked || held !== bitmap) return@post
            val turn = ++step
            pictures.copying(bitmap)
            dimmed(bitmap, ctx.main) { copy ->
                val due = ask == asked && turn == step && held === bitmap
                if (due && copy != null) {
                    svg?.let { VitroImageCache.recordDrawn(copy, it) }
                    natural?.let { (w, h) -> VitroImageCache.recordNaturalSize(copy, w, h, plan, jpeg = jpeg) }
                    val stillBig = isBig(copy, fullRequested = false)
                    held = copy.takeIf { stillBig }
                    dull = stillBig
                    put(copy, stillBig)
                    if (stillBig) {
                        pictures.dimmed(this, copy) { small(copy) }
                    } else {
                        pictures.drop(this)
                        if (wantsColor()) pictures.await(this)
                    }
                } else if (due) {
                    pictures.keep(this, bitmap, dim = { dim(bitmap) }) { small(bitmap) }
                }
                pictures.copiedFrom(bitmap, view)
                due && copy != null
            }
        }
    }

    /**
     * Reads, or draws, it in full color again, what's shown staying until then, and hands it to [done]: null for one that didn't come, or is
     * smaller than what's shown. False when that can't be now.
     */
    fun readAgain(done: (Bitmap?, String?) -> Unit): Boolean {
        val url = url ?: return false
        val at = box() ?: return false
        val ask = asked
        if (jpeg && resizing) return false
        val token = reserveFull(at)
        if (token == 0) return false
        val key = fullKey(at)
        // BigPictures owns the one retry, including when a card leaves while this is on its way.
        ctx.loadImage(url, public = public, fullColor = true, box = at) { full ->
            try {
                if (ask == asked) {
                    releaseFull(token)
                    done(full?.takeIf { !it.isRecycled && PictureColors.canDim(it) && max(it.width, it.height) >= shown }, key)
                }
            } finally {
                if (full != null && !full.isRecycled && isBig(full, fullRequested = true)) {
                    SharpPictures.unused(full, view)
                }
            }
        }
        return true
    }

    /** [full] is what it shows in 16 bits. */
    fun brightened(full: Bitmap, key: String?) = got(asked, full, fullRequested = true, key)

    private fun put(bitmap: Bitmap, big: Boolean) {
        step++
        shrinking = null
        shown = max(bitmap.width, bitmap.height)
        size = bitmap.width to bitmap.height
        least = if (bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.hasAlpha()) 4 else 2
        pale = !dull && bitmap.config == Bitmap.Config.RGB_565
        show?.invoke(bitmap)
        SharpPictures.shows(this, bitmap.takeIf { big })
    }

    /** Is sharp once there's reason and room for it: at once, or as the page comes near. */
    private fun whenDue() { if (due()) sharpen() else pictures.await(this) }

    /** Whether to read it sharp now: it's near, its box needs it, and it would stay. */
    fun due(): Boolean {
        if (preview && away() != 0) return false
        if (sharpening != 0 || pictures.isReserved(this) || !near() || !wants()) return false
        shrinking?.let { return pictures.fits(this, it.allocationByteCount.toLong(), it) }
        val at = box() ?: return false
        if (sharpenBlocked(at)) return false
        svg?.let { ratio ->
            val (w, h) = at.drawn(ratio) ?: return false
            return max(w, h) <= VitroCardContext.MAX_IMAGE_DIM || pictures.fits(this, least.toLong() * w * h)
        }
        val (w, h) = natural ?: return false
        if (plan && PlanPng.size(at, w, h) != null) return !pictures.tight
        if (at.small) return true
        if (!wantsSize(at)) return canTakeFull(at)
        val long = at.longSide(w, h).toLong()
        return pictures.fits(this, long * long * min(w, h) / max(w, h) * least * 101 / 100)
    }

    /** The key the usual, small picture of this address is cached under, as [VitroCardContext.loadImage] has it; null for one it doesn't cache there. */
    private fun smallKey(): String? = url?.trim()?.takeUnless {
        it.startsWith("data:", ignoreCase = true) || MediaSourceResolver.isMediaSource(it) || VitroCardContext.isLive(it)
    }?.let(ctx::absoluteUrl)?.let { VitroImageCache.accessKey(it, public) }

    /**
     * Shows a copy of [bitmap] as small as pictures were before: there's no room for it, or the page has gone far from it. The one the
     * cache still has, else a new one, which goes there: twenty photos were in memory twice as small ones (S1, 2026-12-25). Made off the
     * main thread, as this runs while somebody scrolls. The outgoing picture counts until the swap and its last frame.
     */
    private fun small(bitmap: Bitmap) {
        shrinking = bitmap.takeIf { held === it }
        held = null
        tried = null
        // One made of 16 bits is for this card alone, not for the cache.
        val pale = dull
        val key = smallKey()
        val generation = VitroImageCache.generation
        val trim = VitroImageCache.trimEpoch
        val usual = usualLong(bitmap)
        key?.let(VitroImageCache::getBitmap)?.takeIf { max(it.width, it.height) <= usual && it.allocationByteCount < bitmap.allocationByteCount }?.let { cached ->
            // Not while the one that asked is still counting what it holds ([BigPictures.hold]).
            val (ask, turn) = asked to ++step
            postCopy(bitmap) {
                if (stillSmall(ask, turn)) {
                    dull = false
                    put(cached, false)
                }
            }
            pictures.copying(bitmap)
            pictures.await(this)
            return
        }
        val ratio = svg
        val sourceSize = natural
        val sourcePlan = plan
        val sourceJpeg = jpeg
        val scale = usual.toFloat() / max(bitmap.width, bitmap.height)
        if (shrinking == null) shown = (max(bitmap.width, bitmap.height) * min(1f, scale)).toInt()
        val ask = asked
        val turn = ++step
        // Ahead of what's being loaded: until it's there the large one is still held.
        ImagePool.runFirst {
            // A rejected resize must wake the same waiters as one that ran out of memory.
            val copy = runCatching {
                if (scale >= 1f) dimmer(bitmap)
                else shrink(bitmap, max(1, (bitmap.width * scale).toInt()), max(1, (bitmap.height * scale).toInt()))
            }.getOrNull()
            postCopy(bitmap) {
                // Record natural size before caching so concurrent readers see it immediately.
                if (copy != null && ratio != null) VitroImageCache.recordDrawn(copy, ratio)
                if (copy != null) sourceSize?.let { (w, h) -> VitroImageCache.recordNaturalSize(copy, w, h, sourcePlan, jpeg = sourceJpeg) }
                if (copy != null && key != null && !pale) VitroImageCache.putBitmap(key, copy, generation, trim)
                if (stillSmall(ask, turn)) {
                    if (copy == null) natural?.let { (w, h) -> VitroImageCache.recordNaturalSize(bitmap, w, h, plan, jpeg = jpeg) }
                    if (copy != null) dull = false
                    put(copy ?: bitmap, copy == null)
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

    /** Whether [at] needs more pixels than the bitmap currently shown. */
    private fun wantsSize(at: PictureBox): Boolean {
        val (w, h) = natural ?: return false
        svg?.let { ratio ->
            val target = at.drawn(ratio) ?: return false
            // Reclaim a shrinking SVG only if it still matches the box. Otherwise redraw after the copy lands.
            return if (shrinking != null) target == size else target != size && target != tried
        }
        if (jpeg && at.jpegHeight != null) {
            at.jpegSize(w, h)?.let { return shrinking == null && it != size && it != tried }
        }
        if (plan && at.filterPng) {
            if (resizing) return false
            PlanPng.size(at, w, h)?.let { return shrinking == null && it != size && it != tried }
        }
        if (at.small) {
            val side = max(w, h) / at.part(w, h)
            return shrinking == null && kotlin.math.abs(side - shown) > 2
        }
        val want = if (at.maxPixels > 0) {
            ImageBody.decodedLongSide(w, h, VitroCardContext.MAX_IMAGE_DIM, at, 4)
        } else {
            at.longSide(w, h)
        }
        val usual = usualLong()
        return want > if (shrinking != null) usual else shown + 2
    }

    /** Whether its box needs a sharper or full-color copy than the one shown. */
    private fun wants(): Boolean {
        if (natural == null || shown == 0 || isCamera(url ?: return false)) return false
        if (resizing && jpeg) return false
        val at = box() ?: return false
        // A read before layout can have the right dimensions but only 16-bit color.
        // A small box gets full color from ImageBody without a page reservation.
        return wantsSize(at) || (wantsColor() && (at.small || canTakeFull(at)))
    }

    /** Reads it at its size now, what's shown staying until it's there. */
    fun sharpen() {
        val url = url ?: return
        val at = box() ?: return
        if (sharpening != 0 || pictures.isReserved(this) || !wants() || sharpenBlocked(at)) return
        shrinking?.let { bitmap ->
            if (hold(bitmap)) {
                step++
                shrinking = null
                held = bitmap
                if (dull) pictures.dimmed(this, bitmap) { small(bitmap) }
            } else pictures.await(this)
            return
        }
        val needsSize = wantsSize(at)
        val token = if (at.small) 0 else reserveFull(at)
        val full = token != 0
        if (!needsSize && !full && !at.small) {
            pictures.await(this)
            return
        }
        val ask = asked
        val photo = if (jpeg) natural?.let { (w, h) -> at.jpegSize(w, h) } else null
        val target = photo ?: svg?.let(at::drawn) ?: planSize(at)
        tried = target
        val req = ++sharpenSeq
        sharpening = req
        ctx.loadImage(url, view, public = public, fullColor = full, box = at) { sharper ->
            if (ask != asked) return@loadImage
            if (sharpening == req) sharpening = 0
            releaseFull(token)
            if ((photo != null || plan && (target != null || planSize(box()) != null)) && (resizing || at != box())) {
                if (sharper != null && !sharper.isRecycled && isBig(sharper, full)) {
                    SharpPictures.unused(sharper, view)
                }
                if (tried === target) tried = null
                if (!resizing && wants()) whenDue()
                return@loadImage
            }
            val side = sharper?.let { max(it.width, it.height) } ?: 0
            val resized = side > shown || (at.small && side < shown)
            val fitted = photo == null || sharper?.let { it.width == photo.first && it.height == photo.second } == true
            if (fitted && sharper != null && (target != null || resized || (pale && sharper.config == Bitmap.Config.ARGB_8888))) {
                resetSharpenFails()
                got(ask, sharper, full, fullKey(at))
            } else {
                // Failed or no-larger sharpen attempt: allow one quick retry on the next scroll/layout, then back off
                // (10 s, 20 s) and stop after MAX_SHARPEN_FAILS until the box, URL, or HA connection changes.
                if (!plan && target != null && tried === target) tried = null
                val fails = ++sharpenFails
                failedBox = at
                failedEpoch = ctx.session.picturesAgain.epoch
                sharpenRetryAt = if (fails == 1) 0L else SystemClock.uptimeMillis() + (SHARPEN_BACKOFF_MS shl (fails - 2).coerceAtMost(3))
                if (view.isAttachedToWindow && wants()) pictures.await(this)
            }
        }
    }

    /** A camera's still: it changes by itself and is read again and again, at the usual size, as the camera cards' own are. */
    private fun isCamera(url: String) = VitroCardContext.isLive(url) || "/api/camera_proxy" in url

    /** Vertical distance of [top]..[bottom] outside [boundsTop]..[boundsBottom], 0 when overlapping (including 0-height unloaded views inside the bounds). */
    private fun outside(top: Int, bottom: Int, boundsTop: Int, boundsBottom: Int): Int =
        max(0, max(top - boundsBottom, boundsTop - max(bottom, top + 1)) + 1)

    /** Height of the page's scroller (outermost enclosing [ScrollView]), or the window when none encloses [view]. */
    private fun pageHeight(): Int {
        var outer = 0
        var p = view.parent
        while (p is View) {
            if (p is ScrollView && p.height > 0) outer = p.height
            p = p.parent
        }
        return if (outer > 0) outer else view.rootView.height
    }

    /** How far off screen, px down or up, 0 for one that's on it; largest distance across the window and every enclosing [ScrollView]. */
    fun away(): Int {
        if (!view.isAttachedToWindow || !view.isShown) return Int.MAX_VALUE
        val at = IntArray(2).also(view::getLocationInWindow)
        val top = at[1]
        val bottom = top + view.height
        var dist = outside(top, bottom, 0, view.rootView.height)
        val loc = IntArray(2)
        var p = view.parent
        while (p is View) {
            if (p is ScrollView && p.height > 0) {
                p.getLocationInWindow(loc)
                dist = max(dist, outside(top, bottom, loc[1], loc[1] + p.height))
            }
            p = p.parent
        }
        return dist
    }

    /** Farther off screen than [near], by half a screen: one at the edge doesn't come and go. */
    fun leftBehind(): Boolean = away() > pageHeight() * 3 / 2

    /** On screen, or within one screen of it. */
    fun near(): Boolean = away() <= pageHeight() + 1

    /** A card that left the page (its view rebuilt) counts for nothing there, and isn't kept for its picture. */
    override fun onViewDetachedFromWindow(v: View) = pictures.drop(this)

    /** Back on the page: it counts again. */
    override fun onViewAttachedToWindow(v: View) {
        if (deferredLoad) {
            deferredLoad = false
            begin(asked)
            return
        }
        val bitmap = held
        if (bitmap != null) {
            if (!hold(bitmap)) small(bitmap)
            else {
                if (dull) pictures.dimmed(this, bitmap) { small(bitmap) }
                if (wants()) whenDue()
            }
        } else if (wants()) whenDue()
    }

    /** CSS can resize a picture inside a card whose bounds stayed the same. */
    fun resizedBox() {
        if (wants()) whenDue()
    }

    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
        first?.let { first = null; it(); return }
        if (r - l == or - ol && b - t == ob - ot) return
        if (plan && box()?.filterPng == true || jpeg && box()?.jpegHeight != null) {
            resizing = true
            ctx.main.removeCallbacks(resized)
            ctx.main.postDelayed(resized, 150L)
        } else if (wants()) whenDue()
    }

    companion object {
        private const val SHARPEN_BACKOFF_MS = 10_000L
        private const val MAX_SHARPEN_FAILS = 4

        /** The copies in 16 bits by the picture they're of, so that cards with the same picture share one, and who waits for one. Main thread. */
        private val DIMMED = java.util.WeakHashMap<Bitmap, java.lang.ref.WeakReference<Bitmap>>()
        private val DIMMING = java.util.IdentityHashMap<Bitmap, MutableList<(Bitmap?) -> Boolean>>()

        /** Makes a copy in 16 bits, or a test's stand-in. */
        internal var dimmer: (Bitmap) -> Bitmap? = PictureColors::dimmed

        /** Hands the copy of [bitmap] in 16 bits to [done], null when there's no memory for it. [done] says whether it took it; one nobody did is freed. */
        private fun dimmed(bitmap: Bitmap, main: Handler, done: (Bitmap?) -> Boolean) {
            DIMMED[bitmap]?.get()?.takeIf { !it.isRecycled }?.let { done(it); return }
            DIMMING[bitmap]?.let { it += done; return }
            DIMMING[bitmap] = mutableListOf(done)
            ImagePool.runFirst {
                val copy = try { if (bitmap.isRecycled) null else dimmer(bitmap) } catch (_: OutOfMemoryError) { null }
                main.post {
                    val taken = DIMMING.remove(bitmap).orEmpty().count { it(copy) }
                    if (copy != null && taken > 0) DIMMED[bitmap] = java.lang.ref.WeakReference(copy) else copy?.recycle()
                }
            }
        }

        /** Makes a small copy, or a test's stand-in. */
        internal var shrink: (Bitmap, Int, Int) -> Bitmap = { from, w, h ->
            val copy = Bitmap.createScaledBitmap(from, w, h, true)
            // Match an ordinary thumbnail. Scaling can return the original, which the card may still be drawing.
            if (copy !== from && PictureColors.canDim(copy)) PictureColors.lighter(copy) else copy
        }
    }
}
