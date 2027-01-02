/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.drawable.Animatable2
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.platform.Platform
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Small animated WebPs in picture-elements. The ordinary loader owns the first frame, sizing, authentication
 * and errors. Keep the encoded bytes with that exact frame, never look up a second copy by URL. Android 9 and
 * newer can stream the rest into a drawable per visible element, without a bitmap per frame.
 */
internal class AnimatedWebp private constructor(
    private val view: ImageView,
    private val first: Bitmap,
    private val main: Handler,
    private val onEvicted: () -> Unit,
) {
    // The displayed still may be a filtered copy or use nearest-neighbor scaling.
    private val still = view.drawable
    private var pending: Runnable? = null
    private var animation: Animatable2? = null
    private var failed = false
    private var finished = false
    private var evictedNotified = false
    private val reload = Runnable {
        if (!evictedNotified) {
            evictedNotified = true
            onEvicted()
        }
    }

    // Each drawable is used once. An end callback posted before stop must neither keep the card
    // alive nor stop a replacement that has taken its place.
    private class End(player: AnimatedWebp) : Animatable2.AnimationCallback() {
        private val owner = WeakReference(player)

        override fun onAnimationEnd(drawable: Drawable) {
            val player = owner.get() ?: return
            if (player.finished || drawable !== player.animation) return
            player.finished = true
            // The completed drawable owns the last canvas. Leave it in place until hidden or replaced.
            cardMoves(player.view, false)
            player.releaseSlot()
        }
    }

    /**
     * Its bytes are gone: its element loads the picture again, once each time it shows, unless it's hidden first, and has a new
     * player then. This one stays until there is one, also when the picture can't be had now. Always posted: a caller may hold
     * [VitroImageCache]'s lock, and the loader takes its own before that one.
     */
    private fun askForSource(afterMs: Long = 0L) {
        main.removeCallbacks(reload)
        if (!evictedNotified) main.postDelayed(reload, afterMs)
    }

    /** Main thread. A late decode must never put an animation over a different entity state. */
    fun show(visible: Boolean) {
        if (!visible || failed || first.isRecycled) {
            main.removeCallbacks(reload)
            evictedNotified = false
            shown.remove(this)
            if (shown.isEmpty()) {
                stopWatching?.invoke()
                stopWatching = null
            }
            stop()
            finished = false
            return
        }
        shown.add(this)
        if (stopWatching == null) {
            stopWatching = AnimatorScale.follow(view.context.applicationContext) {
                for (player in shown.toList()) player.sync()
            }
        }
        sync()
    }

    private fun sync() {
        if (finished) return
        if (!AnimatorScale.animating(view.context)) {
            stop()
            return
        }
        if (this in active || active.size >= MAX_ACTIVE || first.isRecycled) return
        val bytes = sources.get(first)?.bytes
        if (bytes == null) {
            askForSource()
            return
        }
        active.add(this)
        val task = object : Runnable {
            override fun run() {
                val decoded = try {
                    Platform.decodeAnimatedImage(bytes, MAX_PIXELS)
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
                main.post {
                    if (pending !== this) return@post
                    if (decoded !is Animatable2) {
                        failed = true
                        show(false)
                        return@post
                    }
                    if (!AnimatorScale.animating(view.context) || first.isRecycled) {
                        stop()
                        return@post
                    }
                    pending = null
                    animation = decoded
                    view.setImageDrawable(decoded)
                    cardMoves(view, true)
                    decoded.registerAnimationCallback(End(this@AnimatedWebp))
                    decoded.start()
                }
            }
        }
        pending = task
        ImagePool.executor.execute(task)
    }

    private fun stop() {
        pending?.let { ImagePool.remove(it) }
        pending = null
        animation?.let {
            animation = null
            if (!finished) {
                it.stop()
                cardMoves(view, false)
            }
            if (view.drawable === it && !first.isRecycled) view.setImageDrawable(still)
        }
        releaseSlot()
    }

    private fun releaseSlot() {
        if (!active.remove(this)) return
        // A visible element can lose its source to eviction. Keep looking for a ready one.
        for (next in shown.toList()) {
            if (active.size >= MAX_ACTIVE) break
            if (next !== this && next !in active) next.sync()
        }
    }

    companion object {
        // Each canvas is at most 256 KiB in RGBA. Offscreen views keep no decoder or encoded bytes of their own.
        private const val MAX_ACTIVE = 8
        private const val MAX_PIXELS = 256 * 256
        // Main thread only. Neither set owns a card, its activity or its dashboard.
        private val active = Collections.newSetFromMap(WeakHashMap<AnimatedWebp, Boolean>())
        private val shown = Collections.newSetFromMap(WeakHashMap<AnimatedWebp, Boolean>())
        private var stopWatching: (() -> Unit)? = null
        private class Source(val bytes: ByteArray, val cost: Int)
        private val sources = object : LruCache<Bitmap, Source>(1024 * 1024) {
            // Stable even if a sharp bitmap was recycled between insertion and eviction.
            override fun sizeOf(key: Bitmap, value: Source) = value.cost
        }

        /** Every first frame of an animation there is, also once its bytes had to make room for another's. */
        private val frames = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Bitmap, Boolean>()))

        /** [bitmap] is an animation's first frame without the rest of it: only loading it again brings that back. */
        fun isCut(bitmap: Bitmap): Boolean = bitmap in frames && sources.get(bitmap) == null

        /** The WebP decoder has already recognized the container. Bit 1 in the VP8X flags means animation. */
        fun remember(first: Bitmap, bytes: ByteArray, length: Int, w: Int, h: Int) {
            if (!Platform.hasImageDecoder || length !in 30..(256 * 1024) || w <= 0 || h <= 0 || w.toLong() * h > MAX_PIXELS) return
            if (bytes[20].toInt() and 2 == 0 || String(bytes, 12, 4, Charsets.US_ASCII) != "VP8X") return
            frames += first
            sources.put(first, Source(if (bytes.size == length) bytes else bytes.copyOf(length), first.allocationByteCount + length))
        }

        /** A player for the animation that [first] begins, or null for any other picture. Without its bytes it asks for them as it shows. */
        fun forImage(view: ImageView, first: Bitmap, main: Handler, onEvicted: () -> Unit = {}): AnimatedWebp? =
            if (first in frames) AnimatedWebp(view, first, main, onEvicted) else null

        /** How long a picture on screen stands still after low memory, before it's loaded and plays again. */
        internal const val RELOAD_MS = 10_000L

        /** [again]: those on screen come back by themselves, a little later. Nothing else would start them on a page left alone. */
        fun clear(again: Boolean = false) {
            sources.evictAll()
            if (!again) frames.clear() // another person's
            // A token change can originate on a loader thread. Leave any new arrivals alone.
            fun release() {
                // All of them at once: a place that one of them frees is for a picture that still has its bytes.
                val lost = shown.filter { sources.get(it.first) == null }
                shown.removeAll(lost.toSet())
                for (player in lost) {
                    player.show(false)
                    if (again) player.askForSource(RELOAD_MS)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) release() else Handler(Looper.getMainLooper()).post { release() }
        }
    }
}
