/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup
import android.widget.ScrollView
import dev.glassworks.engine.vitro.compat.DataImages
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import kotlin.math.hypot
import kotlin.math.max

/**
 * Owns the active view's backdrop for [VitroView] (#3360):
 * - Solid colors stay on [VitroView]'s root with [VitroView.backdrop] hidden and unlayered (#1549).
 * - Gradients and `attachment: fixed` image backgrounds paint onto [VitroView.backdrop] with a hardware layer so
 *   scrolling the view's [ScrollView] never redraws the backdrop bitmap.
 * - `attachment: scroll` image backgrounds (HA's default for object-form and CSS `url()` backgrounds) paint onto the
 *   shown view's scrollable content container so the image scrolls with the cards, matching `hui-view-background`.
 * - The active decoded bitmap stays resident when the next view asks for the same image at the same size (moving only
 *   the drawable, with no flat-color flash), and up to [VitroImageCache.MAX_BACKDROPS] recent view backgrounds within
 *   [VitroImageCache.MAX_BACKDROP_BYTES] stay cached in [VitroImageCache] keyed by raw id (never signed URL), dropped
 *   on memory trim, server reset, and sign-in change.
 */
internal class ViewBackdropController(private val host: VitroView) {
    private var generation = 0
    private var imageRequest = 0L
    private var lastPaintedRequest = 0L
    private var activeScrollTarget: View? = null
    private var entityUnsub: (() -> Unit)? = null
    private var connUnsub: (() -> Unit)? = null
    private val layerWatchers = ArrayList<() -> Unit>()
    private var lastTheme: ResolvedTheme? = null
    private var releasedOnDetach = false
    private var shownKey: VitroImageCache.BackdropKey? = null
    private var shownDecoded: MediaSourceResolver.DecodedBitmap? = null
    private var shownEntityStamp: Int? = null
    private var shownCacheGen: Int = -1
    private val shownLayerDecoded = LinkedHashMap<String, MediaSourceResolver.DecodedBitmap>()
    private var shownLayerCacheGen: Int = -1

    /** The last [ViewBackgroundDrawable] currently painted (either fixed or scrolling). Tests. */
    internal var activeImageDrawableForTests: ViewBackgroundDrawable? = null
        private set

    fun clear() {
        lastTheme = null
        releasedOnDetach = false
        VitroImageCache.clearBackdrops()
        releaseResources()
    }

    /** Drops decoded bitmap and watchers when [host] detaches from its window, while remembering [lastTheme] for [reattach]. */
    fun releaseForDetach() {
        releasedOnDetach = lastTheme != null
        releaseResources()
    }

    /** Restores the backdrop if [host] was detached and later reattached to a window. */
    fun reattach() {
        if (!releasedOnDetach) return
        val theme = lastTheme ?: return
        releasedOnDetach = false
        apply(theme, host.viewCache[host.currentViewIndex])
    }

    /** The cards' glass, for a theme that has it. */
    internal val glass = CardGlass(host)

    private fun clearShown() {
        shownKey = null
        shownDecoded = null
        shownEntityStamp = null
        shownCacheGen = -1
        shownLayerDecoded.clear()
        shownLayerCacheGen = -1
    }

    private fun releaseResources() {
        generation++
        dropWatchers()
        clearShown()
        clearScrollTarget()
        activeImageDrawableForTests = null
        glass.stop()
        host.backdrop.background = null
        host.backdrop.visibility = GONE
        host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
    }

    /**
     * Applies [theme]'s backdrop for the shown view [viewRoot] (null during initial state waits or theme-only preview).
     * Reuses the already-decoded bitmap synchronously on same-image switches, rebuilds, theme reloads, and cached view
     * switches without flashing a flat background frame.
     */
    fun apply(theme: ResolvedTheme, viewRoot: View? = null) {
        val gen = ++generation
        lastTheme = theme
        releasedOnDetach = false
        dropWatchers()

        fun setFixedPicture(d: Drawable) {
            host.background = null
            if (host.backdrop.background !== d) host.backdrop.background = d
            host.backdrop.visibility = VISIBLE
            host.backdrop.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }

        fun setFlatColor(c: Int) {
            glass.stop()
            host.backdrop.background = null
            host.backdrop.visibility = GONE
            host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
            host.setBackgroundColor(c)
        }

        fun paintImage(decoded: MediaSourceResolver.DecodedBitmap, style: ViewImageBackground, scrollTarget: View?) {
            val reuse = activeImageDrawableForTests?.takeIf {
                it.bitmap === decoded.bitmap && it.style == style && it.dp == host.dp
            }
            val drawable = reuse ?: ViewBackgroundDrawable(decoded.bitmap, style, host.dp, decoded.naturalWidth, decoded.naturalHeight)
            activeImageDrawableForTests = drawable
            fun copy() = ViewBackgroundDrawable(decoded.bitmap, style, host.dp, decoded.naturalWidth, decoded.naturalHeight)
            if (style.fixed || scrollTarget == null) {
                clearScrollTarget()
                setFixedPicture(drawable)
                glass.follow(theme, decoded.bitmap to style, style.fallbackColor, fresh = ::copy)
            } else {
                if (activeScrollTarget !== scrollTarget) {
                    clearScrollTarget()
                    activeScrollTarget = scrollTarget
                }
                if (!glass.follow(theme, decoded.bitmap to style, style.fallbackColor, scrollTarget, drawable, ::copy) && scrollTarget.groundBackground !== drawable) scrollTarget.groundBackground = drawable
                host.backdrop.background = null
                host.backdrop.visibility = GONE
                host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
                host.setBackgroundColor(style.fallbackColor)
            }
        }

        fun setScrollDrawable(scrollTarget: View, drawable: Drawable, key: Any, underColor: Int, copy: () -> Drawable, keepBackdrop: Boolean = false) {
            if (activeScrollTarget !== scrollTarget) {
                clearScrollTarget()
                activeScrollTarget = scrollTarget
            }
            if (!glass.follow(theme, key, underColor, scrollTarget, drawable, copy) && scrollTarget.groundBackground !== drawable) {
                scrollTarget.groundBackground = drawable
            }
            if (!keepBackdrop) {
                host.backdrop.background = null
                host.backdrop.visibility = GONE
                host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
                host.setBackgroundColor(underColor)
            }
        }

        // What a gradient that lets something through lies on.
        val page = theme.vars["primary-background-color"]?.let { theme.color("primary-background-color") } ?: host.neutralBackground
        when (val bg = theme.background) {
            is ThemeBackground.Solid -> {
                clearShown()
                clearScrollTarget()
                activeImageDrawableForTests = null
                setFlatColor(bg.color)
            }
            is ThemeBackground.LinearGradient -> {
                clearShown()
                activeImageDrawableForTests = null
                val css = CssBackground(listOf(CssBackground.Linear(bg.angleDeg, bg.stops ?: bg.colors.map { CssBackground.Stop(it, null, null) }, fixed = bg.fixed)), null)
                val scrollTarget = if (bg.fixed) null else scrollTargetOf(viewRoot)
                if (scrollTarget == null) {
                    clearScrollTarget()
                    setFixedPicture(CssBackgroundDrawable(css, host.dp))
                    glass.follow(theme, bg, page) { CssBackgroundDrawable(css, host.dp) }
                } else {
                    val d = CssBackgroundDrawable(css, host.dp, emptyMap(), page)
                    setScrollDrawable(scrollTarget, d, bg, page, { CssBackgroundDrawable(css, host.dp, emptyMap(), page) })
                }
            }
            is ThemeBackground.RadialGradient -> {
                clearShown()
                activeImageDrawableForTests = null
                val scrollTarget = if (bg.fixed) null else scrollTargetOf(viewRoot)
                if (scrollTarget == null) {
                    clearScrollTarget()
                    setFixedPicture(RadialBackdrop(bg.colors))
                    glass.follow(theme, bg, page) { RadialBackdrop(bg.colors) }
                } else {
                    val d = RadialBackdrop(bg.colors)
                    setScrollDrawable(scrollTarget, d, bg, page, { RadialBackdrop(bg.colors) })
                }
            }
            is ThemeBackground.Layers -> {
                activeImageDrawableForTests = null
                val scrollTarget = scrollTargetOf(viewRoot)
                val (fixedBg, scrollBg) = bg.css.splitByAttachment()

                fun paintLayers(decoded: Map<String, MediaSourceResolver.DecodedBitmap>) {
                    val snap = if (decoded.isEmpty()) emptyMap() else LinkedHashMap(decoded)
                    val glassKey: Any = if (snap.isEmpty()) bg else bg to snap.mapValues { it.value.bitmap }
                    when {
                        scrollTarget == null -> {
                            clearScrollTarget()
                            setFixedPicture(CssBackgroundDrawable(bg.css, host.dp, snap, bg.fallbackColor))
                            glass.follow(theme, glassKey, page) { CssBackgroundDrawable(bg.css, host.dp, snap, bg.fallbackColor) }
                        }
                        scrollBg == null -> {
                            clearScrollTarget()
                            val target = fixedBg ?: bg.css
                            setFixedPicture(CssBackgroundDrawable(target, host.dp, snap, bg.fallbackColor))
                            glass.follow(theme, glassKey, page) { CssBackgroundDrawable(target, host.dp, snap, bg.fallbackColor) }
                        }
                        fixedBg == null -> {
                            val d = CssBackgroundDrawable(scrollBg, host.dp, snap, bg.fallbackColor)
                            setScrollDrawable(scrollTarget, d, glassKey, bg.fallbackColor, { CssBackgroundDrawable(scrollBg, host.dp, snap, bg.fallbackColor) })
                        }
                        else -> {
                            // Scrolling top layers over fixed bottom layers: hardware backdrop + scrolling content, zero per-scroll matrix.
                            setFixedPicture(CssBackgroundDrawable(fixedBg, host.dp, snap, bg.fallbackColor))
                            val scrollDrawable = CssBackgroundDrawable(scrollBg, host.dp, snap, 0)
                            setScrollDrawable(
                                scrollTarget,
                                scrollDrawable,
                                glassKey,
                                bg.fallbackColor,
                                { CssBackgroundDrawable(bg.css, host.dp, snap, bg.fallbackColor) },
                                keepBackdrop = true,
                            )
                        }
                    }
                }

                val imageLayers = bg.css.layers.filterIsInstance<CssBackground.Image>()
                if (imageLayers.isEmpty()) {
                    clearShown()
                    paintLayers(emptyMap())
                    return
                }

                val ctx = host.cardContext(theme, viewIndex = -1)
                if (ctx == null) {
                    clearShown()
                    paintLayers(emptyMap())
                    return
                }

                val cacheGen = VitroImageCache.generation
                val prev = if (shownLayerCacheGen == cacheGen) LinkedHashMap(shownLayerDecoded) else emptyMap()
                clearShown()
                shownLayerCacheGen = cacheGen
                val ready = LinkedHashMap<String, MediaSourceResolver.DecodedBitmap>()
                val missing = ArrayList<Pair<ViewImageBackground, VitroImageCache.BackdropKey>>()
                val seenUrls = HashSet<String>()
                val decodeDim = targetDecodeDim()

                for (layer in imageLayers) {
                    val style = layer.style
                    if (!seenUrls.add(style.image)) continue
                    val key = VitroImageCache.BackdropKey(ctx.haBase, style.image, decodeDim)
                    val eid = MediaSourceResolver.imageEntityId(style.image)
                    val entityUrl = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it]) }
                    val entityStamp = entityUrl?.hashCode()
                    val cached = prev[style.image]?.takeIf { !it.bitmap.isRecycled && eid == null }
                        ?: VitroImageCache.getBackdrop(key, entityStamp)
                    if (cached != null) {
                        ready[style.image] = cached
                        shownLayerDecoded[style.image] = cached
                        if (eid != null) watchLayerEntity(ctx, eid, entityUrl, style, key, gen, ready, ::paintLayers)
                    } else {
                        missing += style to key
                    }
                }

                // Paint gradients + cached layers immediately so there is no blank flash while remaining pictures decode.
                paintLayers(ready)
                for ((style, key) in missing) {
                    loadLayerImage(ctx, style, key, gen, ready, ::paintLayers)
                }
            }
            is ThemeBackground.ImageUrl -> {
                val style = bg.style
                val scrollTarget = if (style.fixed) null else scrollTargetOf(viewRoot)
                val ctx = host.cardContext(theme, viewIndex = -1) ?: run {
                    clearShown()
                    clearScrollTarget()
                    activeImageDrawableForTests = null
                    setFlatColor(bg.fallbackColor)
                    return
                }
                val key = VitroImageCache.BackdropKey(ctx.haBase, style.image, targetDecodeDim())
                val eid = MediaSourceResolver.imageEntityId(style.image)
                val entityUrl = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it]) }
                val entityStamp = entityUrl?.hashCode()
                val cacheGen = VitroImageCache.generation
                val cached = shownDecoded?.takeIf {
                    shownCacheGen == cacheGen &&
                        shownKey == key &&
                        shownEntityStamp == entityStamp &&
                        !it.bitmap.isRecycled
                } ?: VitroImageCache.getBackdrop(key, entityStamp)

                if (cached != null) {
                    shownKey = key
                    shownDecoded = cached
                    shownEntityStamp = entityStamp
                    shownCacheGen = cacheGen
                    paintImage(cached, style, scrollTarget)
                    if (eid != null) {
                        watchImageEntity(ctx, eid, entityUrl, style, key, gen, scrollTarget, ::paintImage) {}
                    }
                    return
                }

                clearShown()
                clearScrollTarget()
                activeImageDrawableForTests = null
                setFlatColor(bg.fallbackColor)
                loadAndPaint(ctx, style, key, eid, entityUrl, gen, scrollTarget, ::paintImage)
            }
        }
    }

    private fun watchImageEntity(
        ctx: VitroCardContext,
        eid: String,
        initialEntityUrl: String?,
        style: ViewImageBackground,
        key: VitroImageCache.BackdropKey,
        gen: Int,
        scrollTarget: View?,
        paintImage: (MediaSourceResolver.DecodedBitmap, ViewImageBackground, View?) -> Unit,
        onLoaded: () -> Unit,
    ) {
        var lastEntityUrl = initialEntityUrl
        entityUnsub = ctx.store.subscribe(eid) { s ->
            ctx.main.post {
                if (gen != generation) return@post
                val nextUrl = MediaSourceResolver.imageEntityUrl(eid, s)
                if (nextUrl != null && nextUrl != lastEntityUrl) {
                    lastEntityUrl = nextUrl
                    VitroImageCache.removeBackdrop(key)
                    fetchAndPaint(ctx, style, key, nextUrl.hashCode(), gen, scrollTarget, paintImage, onLoaded)
                }
            }
        }
    }

    private fun fetchAndPaint(
        ctx: VitroCardContext,
        style: ViewImageBackground,
        key: VitroImageCache.BackdropKey,
        expectedStamp: Int?,
        gen: Int,
        scrollTarget: View?,
        paintImage: (MediaSourceResolver.DecodedBitmap, ViewImageBackground, View?) -> Unit,
        onLoaded: () -> Unit,
    ) {
        if (gen != generation) return
        val request = ++imageRequest
        val cacheGen = VitroImageCache.generation
        val trimEpoch = VitroImageCache.trimEpoch
        MediaSourceResolver.loadDirect(ctx, style.image, maxDim = key.maxDim, fullColor = true) { decoded ->
            // A reconnect can retry the same image. Only a successful retry supersedes the original.
            if (gen != generation || request < lastPaintedRequest || decoded == null) return@loadDirect
            val eid = MediaSourceResolver.imageEntityId(style.image)
            if (eid != null && MediaSourceResolver.imageEntityUrl(eid, ctx.store[eid])?.hashCode() != expectedStamp) return@loadDirect
            lastPaintedRequest = request
            VitroImageCache.putBackdrop(key, decoded, expectedStamp, cacheGen, trimEpoch)
            shownKey = key
            shownDecoded = decoded
            shownEntityStamp = expectedStamp
            shownCacheGen = cacheGen
            onLoaded()
            paintImage(decoded, style, scrollTarget)
        }
    }

    private fun loadAndPaint(
        ctx: VitroCardContext,
        style: ViewImageBackground,
        key: VitroImageCache.BackdropKey,
        eid: String?,
        initialEntityUrl: String?,
        gen: Int,
        scrollTarget: View?,
        paintImage: (MediaSourceResolver.DecodedBitmap, ViewImageBackground, View?) -> Unit,
    ) {
        var loaded = false
        val onLoaded = {
            loaded = true
            connUnsub?.invoke()
            connUnsub = null
        }

        // HA's hui-view-background observes `image.*` entity updates for `media-source://image/image.<id>`.
        if (eid != null) {
            watchImageEntity(ctx, eid, initialEntityUrl, style, key, gen, scrollTarget, paintImage, onLoaded)
        }
        // Retry any network-backed image (/local/, http(s), media-source://, image.*) after reconnect until it has
        // loaded once (e.g. panel booted from warm cache before Wi-Fi came up). Skip inline data: URIs.
        if (!DataImages.isDataUri(style.image.trim())) {
            connUnsub = ctx.watchConnection { connected ->
                ctx.main.post {
                    if (gen != generation) return@post
                    if (connected && !loaded) {
                        if (eid == null && MediaSourceResolver.isMediaSource(style.image)) {
                            MediaSourceResolver.invalidate(ctx, style.image)
                        }
                        val stamp = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it])?.hashCode() }
                        fetchAndPaint(ctx, style, key, stamp, gen, scrollTarget, paintImage, onLoaded)
                    }
                }
            }
        }
        fetchAndPaint(ctx, style, key, initialEntityUrl?.hashCode(), gen, scrollTarget, paintImage, onLoaded)
    }

    /**
     * Decode target dimension in device px: display long edge, bounded to [MIN_DECODE_DIM]..[MAX_DECODE_DIM].
     * Always uses the display rather than `host.width`/`host.height` so a dashboard arriving before the first
     * layout (e.g. warm cache) decodes at the real display resolution and keeps the exact same cache key after layout
     * (including on devices where system bars make `host` slightly smaller than the display).
     */
    internal fun targetDecodeDim(): Int {
        val display = host.resources
        return max(display.displayWidthPx, display.displayHeightPx).coerceIn(MIN_DECODE_DIM, MAX_DECODE_DIM)
    }

    private fun scrollTargetOf(viewRoot: View?): View? = when (viewRoot) {
        null -> null
        is SubviewFrame -> scrollChild(viewRoot.scroll)
        is ScrollView -> scrollChild(viewRoot)
        is ViewGroup -> (viewRoot.getChildAt(1) as? ScrollView)?.let(::scrollChild) ?: viewRoot
        else -> viewRoot
    }

    /**
     * Returns the scrollable content container when [scroll] fills the viewport (so its background covers the full
     * screen and scrolls with content); returns null for non-fill-viewport panel scrollers so [host.backdrop] covers
     * the full viewport instead of stopping under a short panel card.
     */
    private fun scrollChild(scroll: ScrollView): View? =
        if (scroll.isFillViewport) scroll.getChildAt(0) ?: scroll else null

    private fun clearScrollTarget() {
        activeScrollTarget?.groundBackground = null
        activeScrollTarget = null
    }

    private fun watchLayerEntity(
        ctx: VitroCardContext,
        eid: String,
        initialEntityUrl: String?,
        style: ViewImageBackground,
        key: VitroImageCache.BackdropKey,
        gen: Int,
        ready: MutableMap<String, MediaSourceResolver.DecodedBitmap>,
        repaint: (Map<String, MediaSourceResolver.DecodedBitmap>) -> Unit,
    ) {
        var lastUrl = initialEntityUrl
        layerWatchers += ctx.store.subscribe(eid) { s ->
            ctx.main.post {
                if (gen != generation) return@post
                val nextUrl = MediaSourceResolver.imageEntityUrl(eid, s)
                if (nextUrl != null && nextUrl != lastUrl) {
                    lastUrl = nextUrl
                    VitroImageCache.removeBackdrop(key)
                    fetchLayerImage(ctx, style, key, nextUrl.hashCode(), gen, ready, repaint) {}
                }
            }
        }
    }

    private fun fetchLayerImage(
        ctx: VitroCardContext,
        style: ViewImageBackground,
        key: VitroImageCache.BackdropKey,
        expectedStamp: Int?,
        gen: Int,
        ready: MutableMap<String, MediaSourceResolver.DecodedBitmap>,
        repaint: (Map<String, MediaSourceResolver.DecodedBitmap>) -> Unit,
        onLoaded: () -> Unit,
    ) {
        if (gen != generation) return
        val cacheGen = VitroImageCache.generation
        val trimEpoch = VitroImageCache.trimEpoch
        MediaSourceResolver.loadDirect(ctx, style.image, maxDim = key.maxDim, fullColor = true) { decoded ->
            if (gen != generation || decoded == null) return@loadDirect
            val eid = MediaSourceResolver.imageEntityId(style.image)
            if (eid != null && MediaSourceResolver.imageEntityUrl(eid, ctx.store[eid])?.hashCode() != expectedStamp) return@loadDirect
            VitroImageCache.putBackdrop(key, decoded, expectedStamp, cacheGen, trimEpoch)
            shownLayerCacheGen = cacheGen
            shownLayerDecoded[style.image] = decoded
            ready[style.image] = decoded
            onLoaded()
            repaint(ready)
        }
    }

    private fun loadLayerImage(
        ctx: VitroCardContext,
        style: ViewImageBackground,
        key: VitroImageCache.BackdropKey,
        gen: Int,
        ready: MutableMap<String, MediaSourceResolver.DecodedBitmap>,
        repaint: (Map<String, MediaSourceResolver.DecodedBitmap>) -> Unit,
    ) {
        val eid = MediaSourceResolver.imageEntityId(style.image)
        val initialEntityUrl = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it]) }
        var loaded = false
        var connStop: (() -> Unit)? = null
        val onLoaded = {
            loaded = true
            connStop?.invoke()
            connStop = null
        }
        if (eid != null) watchLayerEntity(ctx, eid, initialEntityUrl, style, key, gen, ready, repaint)
        if (!DataImages.isDataUri(style.image.trim())) {
            val stop = ctx.watchConnection { connected ->
                ctx.main.post {
                    if (gen != generation || !connected || loaded) return@post
                    if (eid == null && MediaSourceResolver.isMediaSource(style.image)) {
                        MediaSourceResolver.invalidate(ctx, style.image)
                    }
                    val stamp = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it])?.hashCode() }
                    fetchLayerImage(ctx, style, key, stamp, gen, ready, repaint, onLoaded)
                }
            }
            connStop = stop
            layerWatchers += stop
        }
        fetchLayerImage(ctx, style, key, initialEntityUrl?.hashCode(), gen, ready, repaint, onLoaded)
    }

    private fun dropWatchers() {
        entityUnsub?.invoke()
        entityUnsub = null
        connUnsub?.invoke()
        connUnsub = null
        for (stop in layerWatchers) stop()
        layerWatchers.clear()
    }

    companion object {
        private const val MIN_DECODE_DIM = VitroCardContext.MAX_IMAGE_DIM
        private const val MAX_DECODE_DIM = 2048
    }
}

/** Radial backdrop whose radius follows its bounds, reaching the farthest corner like CSS `radial-gradient`. */
private class RadialBackdrop(colors: IntArray) : GradientDrawable(Orientation.TOP_BOTTOM, colors) {
    init {
        gradientType = RADIAL_GRADIENT
        setGradientCenter(0.5f, 0.5f)
    }

    override fun onBoundsChange(r: Rect) {
        gradientRadius = (hypot(r.width().toFloat(), r.height().toFloat()) / 2f).coerceAtLeast(1f)
        super.onBoundsChange(r)
    }
}
