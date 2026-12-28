/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.os.Handler
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.text
import java.util.WeakHashMap
import org.json.JSONObject

/**
 * Resolves `media-source://` image identifiers via Home Assistant's `media_source/resolve_media` WebSocket command (or
 * directly from `EntityStore` for `media-source://image/image.<id>`, matching HA's `hui-view-background`, #3360 / #3353).
 *
 * Security & freshness:
 * - Resolved URLs carry short-lived signatures (`authSig`). They are NEVER logged, NEVER stored in `VitroImageCache` or
 *   filenames, and NEVER passed as diagnostic labels to [ImageLoads] (the `media-source://` id is used instead).
 * - Entries are scoped to the current [VitroSession] and connection epoch (`haConnectionEpoch`): reconnecting drops all
 *   cached resolved URLs, and an HTTP 401/403 on fetch invalidates that entry and re-resolves once.
 */
internal object MediaSourceResolver {
    private const val MEDIA_SOURCE_PREFIX = "media-source://"
    private const val IMAGE_ENTITY_PREFIX = "media-source://image/image."
    private const val IMAGE_PROXY_PREFIX = "/api/image_proxy/"

    /** Decoded bitmap paired with its intrinsic (pre-downsample) dimensions in px. */
    data class DecodedBitmap(val bitmap: Bitmap, val naturalWidth: Int, val naturalHeight: Int)

    private class Waiter(val main: Handler, val done: (String?) -> Unit)

    private class SessionCache {
        var epoch: Long = Long.MIN_VALUE
        val urls = HashMap<String, String>()
        val inFlight = HashMap<String, MutableList<Waiter>>()

        fun drainInFlight(): List<Waiter> {
            if (inFlight.isEmpty()) return emptyList()
            val out = ArrayList<Waiter>()
            inFlight.values.forEach { out.addAll(it) }
            inFlight.clear()
            return out
        }
    }

    private val caches = WeakHashMap<VitroSession, SessionCache>()

    /** Extracts a raw URL or `media-source://` id from a string or `{ media_content_id }` object. */
    fun extractImageUrl(raw: Any?): String? = when (raw) {
        is String -> raw.trim().takeIf { it.isNotEmpty() }
        is JSONObject -> raw.text("media_content_id")?.trim()?.takeIf { it.isNotEmpty() }
        else -> null
    }

    fun isMediaSource(url: String?): Boolean = url != null && url.startsWith(MEDIA_SOURCE_PREFIX)

    /** Matches HA's `resolveImageEntityId`: `media-source://image/image.<id>` -> `image.<id>`. */
    fun imageEntityId(url: String?): String? =
        url?.takeIf { it.startsWith(IMAGE_ENTITY_PREFIX) }?.substring(21)?.takeIf { it.isNotEmpty() }

    /** Computes an `image.*` entity's URL (`computeImageUrl`), or null when unavailable / unsigned. */
    fun imageEntityUrl(entityId: String, state: EntityState?): String? {
        if (state == null) return null
        state.entityPicture?.takeIf { it.isNotBlank() }?.let { return it }
        val token = state.attributes["access_token"]?.toString()?.takeIf { it.isNotEmpty() } ?: return null
        return buildString {
            append(IMAGE_PROXY_PREFIX)
            append(entityId)
            append("?token=")
            append(token)
            append("&state=")
            append(state.state)
        }
    }

    /** Drops a cached signed URL (e.g. after HTTP 401/403) so the next [resolve] asks Home Assistant for a fresh one. */
    fun invalidate(ctx: VitroCardContext, mediaContentId: String) {
        synchronized(caches) {
            caches[ctx.session]?.urls?.remove(mediaContentId)
        }
    }

    /** Clears all cached signed URLs for [session] (e.g. on sign-in or server reset), answering any queued waiters with null. */
    fun clear(session: VitroSession) {
        val dropped = synchronized(caches) {
            caches.remove(session)?.drainInFlight().orEmpty()
        }
        dropped.forEach { w -> w.main.post { w.done(null) } }
    }

    /**
     * Resolves [mediaContentId] to an HTTP path/URL and invokes [done] on [VitroCardContext.main].
     * Reuses a cached URL only within the same [VitroSession] and [VitroCardContext.haConnectionEpoch] unless
     * [forceRefresh] is true. Every waiter is guaranteed an answer (resolved URL or null on epoch change/clear).
     */
    fun resolve(
        ctx: VitroCardContext,
        mediaContentId: String,
        forceRefresh: Boolean = false,
        done: (String?) -> Unit,
    ) {
        val eid = imageEntityId(mediaContentId)
        if (eid != null) {
            val state = ctx.store[eid]
            if (state != null) {
                ctx.main.post { done(imageEntityUrl(eid, state)) }
                return
            }
            // Fall through to media_source/resolve_media WS if the image entity isn't in EntityStore yet.
        }
        val epoch = ctx.haConnectionEpoch()
        var cachedUrl: String? = null
        var joinedExisting = false
        var staleWaiters: List<Waiter> = emptyList()
        synchronized(caches) {
            val cache = caches.getOrPut(ctx.session) { SessionCache() }
            if (cache.epoch != epoch) {
                cache.epoch = epoch
                cache.urls.clear()
                staleWaiters = cache.drainInFlight()
            }
            if (forceRefresh) cache.urls.remove(mediaContentId)
            cachedUrl = cache.urls[mediaContentId]
            if (cachedUrl == null) {
                val waiter = Waiter(ctx.main, done)
                val waiters = cache.inFlight[mediaContentId]
                if (waiters != null) {
                    waiters += waiter
                    joinedExisting = true
                } else {
                    cache.inFlight[mediaContentId] = mutableListOf(waiter)
                }
            }
        }
        staleWaiters.forEach { w -> w.main.post { w.done(null) } }
        if (cachedUrl != null) {
            ctx.main.post { done(cachedUrl) }
            return
        }
        if (joinedExisting) return

        val load = ImageLoads.start("media-source", mediaContentId)
        val msg = JSONObject()
            .put("type", "media_source/resolve_media")
            .put("media_content_id", mediaContentId)
        ctx.callWs(msg) { ok, result, _ ->
            val resolved = if (ok && result is JSONObject) result.text("url") else null
            val currentEpoch = ctx.haConnectionEpoch()
            var evictedWaiters: List<Waiter> = emptyList()
            val waiters = synchronized(caches) {
                val cache = caches[ctx.session]
                when {
                    cache == null || cache.epoch != epoch -> emptyList()
                    currentEpoch != epoch -> {
                        cache.epoch = currentEpoch
                        cache.urls.clear()
                        evictedWaiters = cache.drainInFlight()
                        emptyList()
                    }
                    else -> {
                        if (resolved != null) cache.urls[mediaContentId] = resolved
                        cache.inFlight.remove(mediaContentId).orEmpty()
                    }
                }
            }
            ctx.main.post {
                try {
                    waiters.forEach { it.done(resolved) }
                    evictedWaiters.forEach { it.done(null) }
                } finally {
                    ImageLoads.end(load)
                }
            }
        }
    }

    /**
     * Resolves and decodes a `media-source://` image for [VitroCardContext.loadImage], caching decoded bitmaps in
     * [VitroImageCache] and joining concurrent in-flight loads by the unsigned [mediaId], [VitroSession.id],
     * connection epoch, color depth and decode size so floorplan/card toggles don't re-resolve or re-decode and signed URLs never
     * enter cache keys or logs (#3353).
     */
    fun loadCached(
        ctx: VitroCardContext,
        mediaId: String,
        maxDim: Int,
        fullColor: Boolean = false,
        snapshot: SnapshotFetch? = null,
        box: PictureBox? = null,
        done: (LoadedPicture) -> Unit,
    ) {
        if (SvgFallback.reason(mediaId) != null) {
            ctx.main.post { done(LoadedPicture(null)) }
            return
        }
        val epoch = ctx.haConnectionEpoch()
        val cacheable = snapshot == null
        val plainKey = buildString {
            append(MEDIA_SOURCE_PREFIX)
            append(ctx.session.id)
            append(':')
            append(epoch)
            append(':')
            append(mediaId)
            if (fullColor) append("#argb8888")
        }
        fun cacheKey(loaded: Bitmap? = null) =
            plainKey + VitroImageCache.sizeKey(plainKey, maxDim, loaded) + VitroImageCache.boxKey(plainKey, box, loaded, fullColor = fullColor)
        val shape = if (box != null && cacheable) ShapeFirst(ctx, plainKey, plainKey, name = mediaId) else null
        if (shape?.waits(again = { loadCached(ctx, mediaId, maxDim, fullColor, box = box, done = done) }, none = done) == true) return
        val load = ImageLoads.start("image", mediaId)
        val generation = VitroImageCache.generation
        val trimEpoch = VitroImageCache.trimEpoch
        val deliver: (LoadedPicture?) -> Unit = { got ->
            ctx.main.post {
                try {
                    // Keep sizes sharing the first answer until delivery. A fast 404 leaves no cached
                    // bitmap for another card laid out in the same frame.
                    shape?.over(got ?: LoadedPicture(null))
                    if (got != null && generation == VitroImageCache.generation) done(got) else {
                        if (snapshot != null) got?.bitmap?.recycle()
                        done(LoadedPicture(null))
                    }
                } finally {
                    ImageLoads.end(load)
                }
            }
        }
        val lookup = cacheKey()
        val key = InFlight.Key(generation, lookup)
        if (cacheable) {
            val hit = synchronized(VitroCardContext.IMAGES_IN_FLIGHT) {
                VitroImageCache.getBitmap(lookup) ?: run {
                    if (!VitroCardContext.IMAGES_IN_FLIGHT.join(key, deliver)) return
                    null
                }
            }
            if (hit != null) {
                deliver(LoadedPicture(hit))
                return
            }
        }
        var answered = true
        var refused = false
        loadDirect(ctx, mediaId, maxDim = maxDim, fullColor = fullColor, kind = "image", noAnswer = { answered = false }, refused = { refused = true }, box = box) { decoded ->
            val got = decoded?.bitmap
            // Resolving its address takes the connection, so without one nothing answered.
            val end = LoadedPicture(got, answered = got != null || answered && ctx.haConnected(), refused = refused && answered)
            if (cacheable) {
                val waiters = synchronized(VitroCardContext.IMAGES_IN_FLIGHT) {
                    if (got != null && ctx.haConnectionEpoch() == epoch) {
                        VitroImageCache.putBitmap(cacheKey(got), got, generation, trimEpoch)
                    }
                    VitroCardContext.IMAGES_IN_FLIGHT.finish(key)
                }
                waiters.forEach { it(end) }
            } else {
                deliver(end)
            }
        }
    }

    /**
     * Resolves (if `media-source://`) and decodes an image directly to [maxDim] without storing it in [VitroImageCache]
     * (used for screen-sized view backgrounds so only one decoded wallpaper is retained per shown view, and signed URLs
     * never enter cache keys or logs). On HTTP 401/403 for a `media-source://` image, invalidates and retries once.
     */
    fun loadDirect(
        ctx: VitroCardContext,
        rawImage: String,
        maxDim: Int,
        fullColor: Boolean = true,
        kind: String = "backdrop",
        noAnswer: () -> Unit = {},
        refused: () -> Unit = {},
        box: PictureBox? = null,
        done: (DecodedBitmap?) -> Unit,
    ) {
        if (!isMediaSource(rawImage)) {
            fetchDirect(ctx, rawImage, diagnosticLabel = rawImage, maxDim = maxDim, fullColor = fullColor, kind = kind, onAuthFailure = null, noAnswer = noAnswer, refused = refused, box = box, done = done)
            return
        }
        val eid = imageEntityId(rawImage)
        fun attempt(forceRefresh: Boolean) {
            // This try's alone: after a 401 for an address that ran out, what the next one says is what counts.
            var silent = false
            val resolvedFromStore = eid != null && ctx.store[eid] != null
            resolve(ctx, rawImage, forceRefresh = forceRefresh) { resolvedUrl ->
                if (resolvedUrl == null) {
                    done(null)
                    return@resolve
                }
                val retryOnAuth: (() -> Unit)? = if (!forceRefresh && !resolvedFromStore) {
                    {
                        invalidate(ctx, rawImage)
                        attempt(forceRefresh = true)
                    }
                } else {
                    null
                }
                fetchDirect(
                    ctx = ctx,
                    rawUrl = resolvedUrl,
                    diagnosticLabel = rawImage,
                    maxDim = maxDim,
                    fullColor = fullColor,
                    kind = kind,
                    onAuthFailure = retryOnAuth,
                    noAnswer = { silent = true },
                    refused = refused,
                    box = box,
                    done = {
                        if (silent) noAnswer()
                        done(it)
                    },
                )
            }
        }
        attempt(forceRefresh = false)
    }

    private fun fetchDirect(
        ctx: VitroCardContext,
        rawUrl: String,
        diagnosticLabel: String,
        maxDim: Int,
        fullColor: Boolean,
        kind: String,
        onAuthFailure: (() -> Unit)?,
        noAnswer: () -> Unit,
        refused: () -> Unit,
        box: PictureBox?,
        done: (DecodedBitmap?) -> Unit,
    ) {
        val trimmed = rawUrl.trim { it <= ' ' }
        if (dev.glassworks.engine.vitro.compat.DataImages.isDataUri(trimmed)) {
            val natural = IntArray(2)
            ctx.fetchDataImage(trimmed, fullColor, maxDim, box, natural, kind, diagnosticLabel) { picture ->
                if (picture.refused) refused()
                val bmp = picture.bitmap
                if (bmp == null) {
                    done(null)
                } else {
                    val natW = if (natural[0] > 0) natural[0] else bmp.width
                    val natH = if (natural[1] > 0) natural[1] else bmp.height
                    done(DecodedBitmap(bmp, natW, natH))
                }
            }
            return
        }
        val fullUrl = ImageBody.resolve(rawUrl, ctx.haBase) ?: run {
            ctx.main.post { done(null) }
            return
        }
        if (SvgFallback.reason(diagnosticLabel) != null) {
            ctx.main.post { done(null) }
            return
        }
        val load = ImageLoads.start(kind, diagnosticLabel)
        val generation = VitroImageCache.generation
        fun deliver(result: DecodedBitmap?) {
            ctx.main.post {
                try {
                    done(result?.takeIf { generation == VitroImageCache.generation })
                } finally {
                    ImageLoads.end(load)
                }
            }
        }
        fun runFetch(deadline: Long?) {
            var bmp: Bitmap? = null
            var svg: (() -> Bitmap?)? = null
            var requeued = false
            var authFailed = false
            val natural = IntArray(2)
            try {
                bmp = ctx.fetchBitmap(
                    fullUrl = fullUrl,
                    public = false,
                    fullColor = fullColor,
                    snapshot = null,
                    maxDim = maxDim,
                    naturalSizeOut = natural,
                    diagnosticUrl = diagnosticLabel,
                    onHttpStatus = { code -> if (code == 401 || code == 403) authFailed = true },
                    noAnswer = noAnswer,
                    box = box,
                ) { svg = it }
            } catch (_: ImageBody.SpoolBusy) {
                requeued = true
                val until = deadline ?: (System.nanoTime() + ImageBody.SPOOL_WAIT_MS * 1_000_000L)
                ImageBody.whenSpoolFree(until, giveUp = { deliver(null) }) { runFetch(until) }
            } finally {
                if (deadline != null) ImageBody.endTurn()
                val draw = svg
                when {
                    requeued -> Unit
                    authFailed && onAuthFailure != null -> ctx.main.post {
                        ImageLoads.end(load)
                        if (generation == VitroImageCache.generation) onAuthFailure() else done(null)
                    }
                    bmp == null && draw != null -> SvgPicture.draw(
                        diagnosticLabel,
                        draw,
                        { got ->
                            deliver(got?.let {
                                val (natW, natH) = VitroImageCache.naturalSize(it) ?: (it.width to it.height)
                                DecodedBitmap(it, natW, natH)
                            })
                        },
                    ) { url, why -> ctx.main.post { ctx.session.svgNeedsFrontend(url, why) } }
                    else -> {
                        val got = bmp
                        if (got == null && SvgFallback.reason(diagnosticLabel) == null) refused()
                        val natW = if (natural[0] > 0) natural[0] else got?.width ?: 0
                        val natH = if (natural[1] > 0) natural[1] else got?.height ?: 0
                        deliver(got?.let { DecodedBitmap(it, natW, natH) })
                    }
                }
            }
        }
        ImagePool.forBox(box).execute { runFetch(null) }
    }
}
