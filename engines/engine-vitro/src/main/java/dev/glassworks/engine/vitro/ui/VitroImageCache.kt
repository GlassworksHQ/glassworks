/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.LruCache
import dev.glassworks.engine.vitro.cards.MdSvg
import kotlin.math.max

/**
 * Process-wide decoded bitmap and parsed SVG caches for [VitroCardContext], bounded and trimmed under Android memory
 * pressure ([trim], [registerTrim], #1549). Lock order matches [VitroCardContext]: `IMAGES_IN_FLIGHT` / `SVG_IN_FLIGHT`
 * -> [bitmaps] -> [svgs].
 */
internal object VitroImageCache {
    private const val IMAGE_CACHE_KB = 12 * 1024
    private const val MAX_SVGS = 32

    private val bitmaps = object : LruCache<String, Bitmap>(IMAGE_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.allocationByteCount / 1024)
    }

    /** Intrinsic CSS/file pixel dimensions (packed `w << 32 | h`) per decoded bitmap, freed when the bitmap is GC'd. */
    private val naturalSizes = java.util.WeakHashMap<Bitmap, Long>()

    fun recordNaturalSize(bitmap: Bitmap, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        synchronized(naturalSizes) {
            naturalSizes[bitmap] = (width.toLong() shl 32) or (height.toLong() and 0xFFFFFFFFL)
        }
    }

    fun naturalSize(bitmap: Bitmap): Pair<Int, Int>? = synchronized(naturalSizes) {
        val packed = naturalSizes[bitmap] ?: return@synchronized null
        (packed ushr 32).toInt() to (packed and 0xFFFFFFFFL).toInt()
    }

    private val svgs = object : LinkedHashMap<String, MdSvg>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MdSvg>?) = size > MAX_SVGS
    }

    /** Bumped by [clear] (sign-in or server change) so loads still in flight under the old session don't land here. */
    @Volatile var generation: Int = 0
        private set

    /** Bumped by critical [trim] and [clear] so pre-trim loads still deliver to cards without repopulating the cache. */
    @Volatile var trimEpoch: Int = 0
        private set

    /** Who the cached images were fetched as: the sign-in of the last token used ([noteToken]). */
    private var signIn: String? = null

    fun getBitmap(key: String): Bitmap? = synchronized(bitmaps) { bitmaps.get(key)?.takeIf { !it.isRecycled } }

    fun putBitmap(key: String, bitmap: Bitmap, gen: Int, trim: Int = trimEpoch) = synchronized(bitmaps) {
        if (gen == generation && trim == trimEpoch) bitmaps.put(key, bitmap)
    }

    fun getSvg(url: String): MdSvg? = synchronized(svgs) { svgs[url] }

    fun putSvg(url: String, svg: MdSvg, gen: Int, trim: Int = trimEpoch) = synchronized(bitmaps) {
        if (gen == generation && trim == trimEpoch) synchronized(svgs) { svgs[url] = svg }
    }

    fun clear() {
        synchronized(bitmaps) {
            generation++
            trimEpoch++
            bitmaps.evictAll()
            synchronized(svgs) { svgs.clear() }
        }
        for (l in clearListeners) l()
    }

    /** Told after each [clear], on the thread that cleared: a card's planned retry of a picture that failed comes at once. */
    private val clearListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** [listener] after each [clear], until the returned handle is called. */
    fun onClear(listener: () -> Unit): () -> Unit {
        clearListeners += listener
        return { clearListeners.remove(listener) }
    }

    /** Tests: drops what earlier tests' cards, still attached in their activities, left listening. */
    internal fun forgetClearListenersForTests() = clearListeners.clear()

    fun noteToken(who: String?) = synchronized(bitmaps) {
        if (who == null) return@synchronized
        if (signIn != null && signIn != who) clear()
        signIn = who
    }

    /**
     * Releases cached images when Android signals memory pressure: ignores `UI_HIDDEN` (screen off / Settings visit),
     * trims the bitmap cache to half on `RUNNING_LOW`, and evicts both bitmap and SVG caches from `RUNNING_CRITICAL`
     * onward (including background levels and `onLowMemory`). Bumps [trimEpoch] on critical eviction without bumping
     * [generation], so in-flight loads still deliver to cards without repopulating the cache.
     */
    @Suppress("DEPRECATION")
    fun trim(level: Int) = synchronized(bitmaps) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return@synchronized
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                trimEpoch++
                bitmaps.evictAll()
                synchronized(svgs) { svgs.clear() }
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                bitmaps.trimToSize(bitmaps.maxSize() / 2)
            }
        }
    }

    /** Registers a [ComponentCallbacks2] on [app] that calls [trim]; returns the unregistration handle. */
    @Suppress("DEPRECATION")
    fun registerTrim(app: Application): () -> Unit {
        val cb = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) { trim(level) }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Deprecated in Android")
            override fun onLowMemory() { trim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE) }
        }
        app.registerComponentCallbacks(cb)
        return { app.unregisterComponentCallbacks(cb) }
    }

    internal fun bitmapSizeKb(): Int = bitmaps.size()
    internal fun bitmapMaxKb(): Int = bitmaps.maxSize()
}
