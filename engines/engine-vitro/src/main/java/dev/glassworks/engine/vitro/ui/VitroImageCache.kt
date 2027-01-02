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
    /** URL fragments can look like suffixes. Keep the access mode ahead of the entire URL. */
    fun accessKey(url: String, public: Boolean) = if (public) "public|$url" else "signed|$url"

    private const val IMAGE_CACHE_KB = 12 * 1024
    private const val MAX_SVGS = 32
    private const val MAX_SIZES = 64
    /** Marks a key as a picture's read for a box. No address has it: the control character would be encoded there ([ImageBody.browserUrl]). */
    private const val BOX = "\u0000box"
    /** Like [BOX], but a thumbnail lives in the bounded cache with the other small pictures. */
    private const val PNG = "\u0000png"
    /**
     * Bounded LRU for decoded view backgrounds (#3360, #4153): full-color ARGB_8888 wallpapers stay free of
     * 16-bit dithering patterns on dark/soft gradients (~3.9-4.7 MiB on 1280x800 and 1440x720 panels), capped
     * by [MAX_BACKDROPS] / [MAX_BACKDROP_BYTES].
     */
    internal const val MAX_BACKDROPS = 3
    internal const val MAX_BACKDROP_BYTES = 12 * 1024 * 1024
    internal const val LARGE_BACKDROP_BYTES = 15 * 1024 * 1024

    /** Backdrop cache budget: 12 MiB on 1 GB panels, 15 MiB where [ImageBody.largestRead] indicates >= 2 GB RAM (#4153). */
    internal fun maxBackdropBytes(): Int =
        if (ImageBody.largestRead > MAX_BACKDROP_BYTES) LARGE_BACKDROP_BYTES else MAX_BACKDROP_BYTES

    /** Cache key for decoded view backgrounds: always raw config/media-source id (never a signed URL) and stepped decode long side. */
    internal data class BackdropKey(val haBase: String, val rawImage: String, val maxDim: Int, val decodeLong: Int = 0)

    private class CachedBackdrop(
        val decoded: MediaSourceResolver.DecodedBitmap,
        val entityStamp: Int?,
        val bytes: Int,
    )

    private class Encoded(val bytes: ByteArray, val expires: Long)
    private val bitmaps = object : LruCache<String, Any>(IMAGE_CACHE_KB * 1024) {
        override fun sizeOf(key: String, value: Any): Int =
            if (value is Encoded) value.bytes.size else (value as Bitmap).allocationByteCount
    }

    /** Compressed sources share the thumbnail allowance. They always give way before a thumbnail. */
    private fun makeRoom(bytes: Int): Boolean {
        if (bitmaps.size() + bytes <= bitmaps.maxSize()) return true
        for ((key, value) in bitmaps.snapshot()) if (value is Encoded) {
            bitmaps.remove(key)
            if (bitmaps.size() + bytes <= bitmaps.maxSize()) return true
        }
        return false
    }

    fun encoded(key: String): ByteArray? = synchronized(bitmaps) {
        val value = bitmaps.get(key + BODY) as? Encoded ?: return null
        if (android.os.SystemClock.elapsedRealtime() < value.expires) return value.bytes
        bitmaps.remove(key + BODY)
        null
    }

    private const val BODY = "\u0000body"
    fun keepEncoded(key: String, bytes: ByteArray, expires: Long, gen: Int, trim: Int) = synchronized(bitmaps) {
        if (gen == generation && trim == trimEpoch && expires > android.os.SystemClock.elapsedRealtime() && makeRoom(bytes.size)) {
            bitmaps.put(key + BODY, Encoded(bytes, expires))
        }
    }

    /** Intrinsic CSS/file dimensions, and whether a smaller box can get its own filtered PNG. */
    private class Shape(val width: Int, val height: Int, val plan: Boolean, val deferred: Boolean, val jpeg: Boolean)
    private val naturalSizes = java.util.WeakHashMap<Bitmap, Shape>()

    fun recordNaturalSize(bitmap: Bitmap, width: Int, height: Int, plan: Boolean = false, deferred: Boolean = false, jpeg: Boolean = false) {
        if (width <= 0 || height <= 0) return
        synchronized(naturalSizes) {
            naturalSizes[bitmap] = Shape(width, height, plan, deferred, jpeg)
        }
    }

    private fun shapeOf(bitmap: Bitmap) = synchronized(naturalSizes) { naturalSizes[bitmap] }
    fun naturalSize(bitmap: Bitmap) = shapeOf(bitmap)?.let { it.width to it.height }
    fun isJpeg(bitmap: Bitmap) = shapeOf(bitmap)?.jpeg == true
    fun isPlan(bitmap: Bitmap) = shapeOf(bitmap)?.plan == true
    fun deferred(bitmap: Bitmap) = shapeOf(bitmap)?.deferred == true

    /** The bitmaps drawn from an SVG, and how many times as wide as high each SVG is. */
    private val drawn = java.util.WeakHashMap<Bitmap, Float>()

    /** [bitmap] is an SVG's, [ratio] times as wide as high: it can be drawn at any size ([PictureBox.drawn]). */
    fun recordDrawn(bitmap: Bitmap, ratio: Float) = synchronized(drawn) { drawn[bitmap] = ratio }

    /** [recordDrawn]'s ratio; null for a photo. */
    fun drawnRatio(bitmap: Bitmap): Float? = synchronized(drawn) { drawn[bitmap] }

    /** Backdrop target accepted for a reduced fallback bitmap (e.g. inline SVG sized-draw failure, #4153). */
    private val fallbackTargets = java.util.WeakHashMap<Bitmap, Any>()
    fun recordFallbackTarget(bitmap: Bitmap, target: Any) = synchronized(fallbackTargets) { fallbackTargets[bitmap] = target }
    fun fallbackTarget(bitmap: Bitmap): Any? = synchronized(fallbackTargets) { fallbackTargets[bitmap] }

    /** How many times as wide as high the picture in [bitmap] is, by its own size where that's known, and not the px it was read at. */
    fun ratioOf(bitmap: Bitmap): Float = drawnRatio(bitmap) ?: (naturalSize(bitmap) ?: (bitmap.width to bitmap.height)).let { (w, h) -> w.toFloat() / h }

    /** The pictures' own longest sides, px, by address, of the last [MAX_SIZES] loaded for a size of their own. */
    private val longest = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > MAX_SIZES
    }

    /**
     * What a cache key says of the size [url]'s picture is asked for at, nothing for the usual [VitroCardContext.MAX_IMAGE_DIM].
     * A picture is decoded at a half, a quarter, … of its size, so once its size is known (from [loaded] or a load before) the
     * key names that part: cards of many sizes share the few copies there can be, and the usual one where it's the same.
     */
    fun sizeKey(url: String, maxDim: Int, loaded: Bitmap? = null): String {
        val usual = VitroCardContext.MAX_IMAGE_DIM
        if (maxDim == usual) return ""
        val side = synchronized(longest) {
            loaded?.let { b -> naturalSize(b)?.let { (w, h) -> max(w, h).takeIf { kotlin.math.abs(it / ImageBody.sampleOf(it, maxDim) - max(b.width, b.height)) <= 1 }?.let { longest[url] = it } } }
            longest[url]
        } ?: return "#$maxDim"
        val part = ImageBody.sampleOf(side, maxDim)
        return if (part == ImageBody.sampleOf(side, usual)) "" else "#1/$part"
    }

    /** Own sizes, by address, of the last [MAX_SIZES] pictures loaded for a box. */
    private val shapes = object : LinkedHashMap<String, Shape>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Shape>?) = size > MAX_SIZES
    }

    /** The SVGs' among them, by [drawnRatio]. */
    private val ratios = object : LinkedHashMap<String, Float>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?) = size > MAX_SIZES
    }

    /**
     * What a cache key says of the [box] [url]'s picture is read for, nothing for none or where the usual size does. Once the
     * picture's own size is known (from [loaded] or a load before) it's the long side it's read at, which many boxes share. An SVG's
     * is the size it's drawn at; one no larger than usual is kept with the small pictures.
     */
    fun boxKey(url: String, box: PictureBox?, loaded: Bitmap? = null, fullColor: Boolean = false): String {
        if (box == null && loaded == null) return ""
        val ratio: Float?
        val shape: Shape?
        synchronized(shapes) {
            // One address can change from an SVG to a photo or back, even on a load without a box.
            if (loaded != null) {
                val svg = drawnRatio(loaded)
                if (svg != null) {
                    shapes.remove(url)
                    if (box != null) ratios[url] = svg
                } else {
                    ratios.remove(url)
                    if (box != null) shapeOf(loaded)?.let { shapes[url] = it }
                }
            }
            ratio = ratios[url]
            shape = shapes[url]
        }
        if (box == null) return ""
        // Even a small SVG is drawn at its exact size. Only photos share a sampled copy.
        if (ratio != null) {
            val (w, h) = loaded?.let { it.width to it.height } ?: box.drawn(ratio) ?: return ""
            return if (max(w, h) <= VitroCardContext.MAX_IMAGE_DIM) "#${w}x$h" else "$BOX${w}x$h"
        }
        if (shape == null) return if (box.small) "#s${box.width}x${box.height}" else "$BOX${box.width}x${box.height}${if (box.fills) "c" else ""}"
        val w = shape.width
        val h = shape.height
        // Keep the fallback under its ordinary key. After a trim, look for the filtered size again.
        if (shape.plan && (!shape.deferred || loaded == null && !PlanPng.cooling)) {
            PlanPng.size(box, w, h)?.let { (x, y) -> return "$PNG${x}x$y" }
        }
        if (shape.jpeg) box.jpegSize(w, h)?.let { (x, y) ->
            if (loaded == null || loaded.width == x && loaded.height == y) return "$BOX${x}x${y}j"
        }
        // As [sizeKey] names it: a part of its size, which the shared cache keeps.
        if (box.small) return box.part(w, h).let { if (it == ImageBody.sampleOf(max(w, h), VitroCardContext.MAX_IMAGE_DIM)) "" else "#1/$it" }
        val long = max(w, h)
        val usual = long / ImageBody.sampleOf(long, VitroCardContext.MAX_IMAGE_DIM)
        // One there was no memory for at its size came in at the usual one.
        val side = loaded?.let { max(it.width, it.height) } ?: box.longSide(w, h)
        // Full-color card pictures above [ImageBody.FEW_PX] live in [large] alongside sharp boxes so [BigPictures] and [SharpPictures] own them.
        val extraColor = fullColor && w.toLong() * h > ImageBody.FEW_PX
        return if (side <= usual && !extraColor) "" else "$BOX${max(side, usual)}"
    }

    /** Whether [url]'s own size is known, and with it the size any box needs. */
    fun dimensions(key: String) = synchronized(shapes) { shapes[key]?.let { it.width to it.height } }

    fun knowsShape(url: String): Boolean = synchronized(shapes) { url in shapes || url in ratios }

    /**
     * The pictures read for a box, as long as a card shows one: they're too large to be kept beside the small ones, whose place three
     * photos would take, and [BigPictures] says how many a page may hold.
     */
    private val large = HashMap<String, java.lang.ref.WeakReference<Bitmap>>()

    private val svgs = object : LinkedHashMap<String, MdSvg>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MdSvg>?) = size > MAX_SVGS
    }

    private val backdrops = LinkedHashMap<BackdropKey, CachedBackdrop>(4, 0.75f, true)
    private var backdropBytes = 0

    /** Bumped by [clear] (sign-in or server change) so loads still in flight under the old session don't land here. */
    @Volatile var generation: Int = 0
        private set

    /** Bumped by critical [trim] and [clear] so pre-trim loads still deliver to cards without repopulating the cache. */
    @Volatile var trimEpoch: Int = 0
        private set

    /** Who the cached images were fetched as: the sign-in of the last token used ([noteToken]). */
    private var signIn: String? = null

    /**
     * ImageBody keeps small originals in full color either way. A second download would wait
     * for the single disk spool (#1783). Only try the other depth for an ordinary-sized box
     * request with no size suffix, and never share a scaled or filtered copy here.
     */
    fun forRequest(key: String, depthKey: String, accessKey: String, box: PictureBox?): Bitmap? {
        getBitmap(key)?.let { return it }
        if (box == null || box.small || key != depthKey) return null
        val other = if (depthKey == accessKey) "$accessKey#argb8888" else accessKey
        val picture = getBitmap(other) ?: return null
        val shape = shapeOf(picture) ?: return null
        return picture.takeIf {
            shape.width.toLong() * shape.height <= ImageBody.FEW_PX && it.config == Bitmap.Config.ARGB_8888 &&
                it.width == shape.width && it.height == shape.height
        }
    }

    /** An animation's first frame whose other ones are gone is no hit: it would stand still for as long as it's cached. */
    fun getBitmap(key: String): Bitmap? = synchronized(bitmaps) {
        (if (BOX in key) large[key]?.get() else bitmaps.get(key) as? Bitmap)?.takeIf { !it.isRecycled && !AnimatedWebp.isCut(it) }
    }

    fun putBitmap(key: String, bitmap: Bitmap, gen: Int, trim: Int = trimEpoch): Unit = synchronized(bitmaps) {
        if (gen != generation || trim != trimEpoch) return@synchronized
        if (BOX in key) {
            large.values.removeAll { it.get() == null }
            large[key] = java.lang.ref.WeakReference(bitmap)
        } else {
            makeRoom(bitmap.allocationByteCount)
            bitmaps.put(key, bitmap)
        }
    }

    /** [bitmap], read for a box, is about to be freed: no card gets it any more. */
    fun forgetSharp(bitmap: Bitmap): Unit = synchronized(bitmaps) { large.values.removeAll { it.get().let { b -> b == null || b === bitmap } } }

    fun getSvg(url: String): MdSvg? = synchronized(svgs) { svgs[url] }

    fun putSvg(url: String, svg: MdSvg, gen: Int, trim: Int = trimEpoch) = synchronized(bitmaps) {
        if (gen == generation && trim == trimEpoch) synchronized(svgs) { svgs[url] = svg }
    }

    /**
     * Returns a cached decoded view background for [key] when its [entityStamp] still matches, or another cached entry
     * for the same `(haBase, rawImage)` accepted by [accept] (for example, an already-sharp copy decoded before layout
     * or at a larger surface size), else null.
     */
    fun getBackdrop(
        key: BackdropKey,
        entityStamp: Int? = null,
        accept: ((MediaSourceResolver.DecodedBitmap) -> Boolean)? = null,
    ): MediaSourceResolver.DecodedBitmap? = synchronized(bitmaps) {
        val exact = backdrops[key]
        if (exact != null) {
            if (exact.entityStamp != entityStamp || exact.decoded.bitmap.isRecycled) {
                backdrops.remove(key)
                backdropBytes = (backdropBytes - exact.bytes).coerceAtLeast(0)
            } else if (accept == null || accept(exact.decoded)) {
                return@synchronized exact.decoded
            }
        }
        if (accept == null) return@synchronized null
        val stale = ArrayList<BackdropKey>()
        var hitKey: BackdropKey? = null
        for ((k, entry) in backdrops) {
            if (k.haBase != key.haBase || k.rawImage != key.rawImage) continue
            if (entry.entityStamp != entityStamp || entry.decoded.bitmap.isRecycled) {
                stale += k
            } else if (hitKey == null && accept(entry.decoded)) {
                hitKey = k
            }
        }
        for (k in stale) {
            backdrops.remove(k)?.let { backdropBytes = (backdropBytes - it.bytes).coerceAtLeast(0) }
        }
        hitKey?.let { backdrops[it]?.decoded }
    }

    /** Stores a decoded view background in the bounded LRU (at most [MAX_BACKDROPS] / [MAX_BACKDROP_BYTES]). */
    fun putBackdrop(
        key: BackdropKey,
        decoded: MediaSourceResolver.DecodedBitmap,
        entityStamp: Int? = null,
        gen: Int = generation,
        trim: Int = trimEpoch,
    ) = synchronized(bitmaps) {
        if (gen != generation || trim != trimEpoch || decoded.bitmap.isRecycled) return@synchronized
        backdrops.remove(key)?.let { backdropBytes = (backdropBytes - it.bytes).coerceAtLeast(0) }
        val limit = maxBackdropBytes()
        val bytes = max(1, decoded.bitmap.allocationByteCount)
        if (bytes > limit) return@synchronized
        backdrops[key] = CachedBackdrop(decoded, entityStamp, bytes)
        backdropBytes += bytes
        val it = backdrops.entries.iterator()
        while (it.hasNext() && (backdrops.size > MAX_BACKDROPS || backdropBytes > limit)) {
            val eldest = it.next()
            it.remove()
            backdropBytes = (backdropBytes - eldest.value.bytes).coerceAtLeast(0)
        }
    }

    fun removeBackdrop(key: BackdropKey) = synchronized(bitmaps) {
        backdrops.remove(key)?.let { backdropBytes = (backdropBytes - it.bytes).coerceAtLeast(0) }
    }

    fun clearBackdrops() = synchronized(bitmaps) {
        backdrops.clear()
        backdropBytes = 0
    }

    fun clear() {
        synchronized(longest) { longest.clear() }
        synchronized(shapes) { shapes.clear(); ratios.clear() }
        synchronized(bitmaps) {
            large.clear()
            generation++
            trimEpoch++
            bitmaps.evictAll()
            AnimatedWebp.clear()
            synchronized(svgs) { svgs.clear() }
            backdrops.clear()
            backdropBytes = 0
        }
    }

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
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE || level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            dev.glassworks.engine.vitro.cards.DialCachePool.trim()
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return@synchronized
        for ((key, value) in bitmaps.snapshot()) if (value is Encoded) bitmaps.remove(key)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            AnimatedWebp.clear(again = true)
            PlanPng.lowMemory()
            WeatherPictures.evictAll()
            BoxShadows.lowMemory()
        }
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                trimEpoch++
                bitmaps.evictAll()
                synchronized(svgs) { svgs.clear() }
                backdrops.clear()
                backdropBytes = 0
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                bitmaps.trimToSize(bitmaps.maxSize() / 2)
                backdrops.clear()
                backdropBytes = 0
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> {
                backdrops.clear()
                backdropBytes = 0
            }
        }
    }

    /** Registers a [ComponentCallbacks2] on [app] that calls [trim], then [also]; returns the unregistration handle. */
    @Suppress("DEPRECATION")
    fun registerTrim(app: Application, also: (level: Int) -> Unit = {}): () -> Unit {
        val cb = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) { trim(level); also(level) }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Deprecated in Android")
            override fun onLowMemory() = onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        }
        app.registerComponentCallbacks(cb)
        return { app.unregisterComponentCallbacks(cb) }
    }

    internal fun bitmapSizeKb(): Int = bitmaps.size() / 1024
    internal fun bitmapMaxKb(): Int = bitmaps.maxSize() / 1024
    internal fun backdropCountForTests(): Int = synchronized(bitmaps) { backdrops.size }
    internal fun backdropBytesForTests(): Int = synchronized(bitmaps) { backdropBytes }
}
