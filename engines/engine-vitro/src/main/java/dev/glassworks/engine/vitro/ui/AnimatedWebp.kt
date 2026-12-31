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
) {
    private var pending: Runnable? = null
    private var animation: Animatable2? = null
    private var failed = false
    private var finished = false
    // Each drawable is used once. An end callback posted before stop must neither keep the card
    // alive nor stop a replacement that has taken its place.
    private class End(player: AnimatedWebp) : Animatable2.AnimationCallback() {
        private val owner = WeakReference(player)

        override fun onAnimationEnd(drawable: Drawable) {
            val player = owner.get() ?: return
            if (drawable !== player.animation) return
            player.finished = true
            player.stop()
        }
    }

    /** Main thread. A late decode must never put an animation over a different entity state. */
    fun show(visible: Boolean) {
        if (!visible) {
            finished = false
            waiting.remove(this)
            stop()
            return
        }
        if (failed || finished || pending != null || animation != null || first.isRecycled) return
        if (active.size >= MAX_ACTIVE) {
            waiting.add(this)
            return
        }
        val bytes = sources.get(first)?.bytes ?: return
        if (!AnimatorScale.animating(view.context)) return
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
        if (!active.remove(this)) return
        pending?.let { ImagePool.remove(it) }
        pending = null
        animation?.let {
            animation = null
            it.stop()
            if (view.drawable === it && !first.isRecycled) view.setImageBitmap(first)
            cardMoves(view, false)
        }
        // An element can still be on screen after its source was evicted. Try the next waiter then.
        while (active.size < MAX_ACTIVE) {
            val next = waiting.firstOrNull() ?: break
            waiting.remove(next)
            next.show(true)
        }
    }

    companion object {
        // Each canvas is at most 256 KiB in RGBA. Offscreen views keep no decoder or encoded bytes of their own.
        private const val MAX_ACTIVE = 8
        private const val MAX_PIXELS = 256 * 256
        // Main thread only. Neither set owns a card, its activity or its dashboard.
        private val active = Collections.newSetFromMap(WeakHashMap<AnimatedWebp, Boolean>())
        private val waiting = Collections.newSetFromMap(WeakHashMap<AnimatedWebp, Boolean>())
        private class Source(val bytes: ByteArray, val cost: Int)
        private val sources = object : LruCache<Bitmap, Source>(1024 * 1024) {
            // Stable even if a sharp bitmap was recycled between insertion and eviction.
            override fun sizeOf(key: Bitmap, value: Source) = value.cost
        }

        /** The WebP decoder has already recognized the container. Bit 1 in the VP8X flags means animation. */
        fun remember(first: Bitmap, bytes: ByteArray, length: Int, w: Int, h: Int) {
            if (!Platform.hasImageDecoder || length !in 30..(256 * 1024) || w <= 0 || h <= 0 || w.toLong() * h > MAX_PIXELS) return
            if (bytes[20].toInt() and 2 == 0 || String(bytes, 12, 4, Charsets.US_ASCII) != "VP8X") return
            sources.put(first, Source(if (bytes.size == length) bytes else bytes.copyOf(length), first.allocationByteCount + length))
        }

        fun forImage(view: ImageView, first: Bitmap, main: Handler): AnimatedWebp? =
            sources.get(first)?.let { AnimatedWebp(view, first, main) }

        fun clear() {
            sources.evictAll()
            // A token change can originate on a loader thread. Leave any new arrivals alone.
            fun release() {
                waiting.removeAll { sources.get(it.first) == null }
                for (player in active.toList()) if (sources.get(player.first) == null) player.stop()
            }
            if (Looper.myLooper() == Looper.getMainLooper()) release() else Handler(Looper.getMainLooper()).post { release() }
        }
    }
}
