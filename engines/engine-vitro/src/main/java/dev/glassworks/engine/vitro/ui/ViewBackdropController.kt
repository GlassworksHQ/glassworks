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
import kotlin.math.roundToInt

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
    private class ActiveImage(
        val theme: ResolvedTheme,
        val style: ViewImageBackground,
        val scrollTarget: View?,
        val gen: Int,
    )

    private var generation = 0
    private var imageRequest = 0L
    private var lastPaintedRequest = 0L
    private var loadingRequest = 0L
    private var activeScrollTarget: View? = null
    private var activeImage: ActiveImage? = null
    private var surfaceListenerView: View? = null
    private var entityUnsub: (() -> Unit)? = null
    private var connUnsub: (() -> Unit)? = null
    private var lastTheme: ResolvedTheme? = null
    private var releasedOnDetach = false
    private var shownKey: VitroImageCache.BackdropKey? = null
    private var shownDecoded: MediaSourceResolver.DecodedBitmap? = null
    private var shownEntityStamp: Int? = null
    private var shownCacheGen: Int = -1

    private val onSurfaceLayout = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (r - l != or - ol || b - t != ob - ot) refreshForSurface()
    }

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

    private fun currentDp(): Float = host.resources.displayMetrics.density

    private fun clearShown() {
        shownKey = null
        loadingRequest = 0L
        shownDecoded = null
        shownEntityStamp = null
        shownCacheGen = -1
    }

    private fun watchSurface(view: View?) {
        if (surfaceListenerView === view) return
        surfaceListenerView?.removeOnLayoutChangeListener(onSurfaceLayout)
        surfaceListenerView = view
        view?.addOnLayoutChangeListener(onSurfaceLayout)
    }

    private fun releaseResources() {
        generation++
        activeImage = null
        watchSurface(null)
        dropWatchers()
        clearShown()
        clearScrollTarget()
        activeImageDrawableForTests = null
        glass.stop()
        host.backdrop.background = null
        host.backdrop.visibility = GONE
        host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
    }

    private fun setFixedPicture(d: Drawable) {
        host.background = null
        if (host.backdrop.background !== d) host.backdrop.background = d
        host.backdrop.visibility = VISIBLE
        host.backdrop.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }

    private fun setFlatColor(c: Int) {
        glass.stop()
        host.backdrop.background = null
        host.backdrop.visibility = GONE
        host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
        host.setBackgroundColor(c)
    }

    private fun paintImage(
        theme: ResolvedTheme,
        decoded: MediaSourceResolver.DecodedBitmap,
        style: ViewImageBackground,
        scrollTarget: View?,
    ) {
        val dp = currentDp()
        val reuse = activeImageDrawableForTests?.takeIf {
            it.bitmap === decoded.bitmap && it.style == style && it.dp == dp
        }
        val drawable = reuse ?: ViewBackgroundDrawable(decoded.bitmap, style, dp, decoded.naturalWidth, decoded.naturalHeight)
        activeImageDrawableForTests = drawable
        fun copy() = ViewBackgroundDrawable(decoded.bitmap, style, dp, decoded.naturalWidth, decoded.naturalHeight)
        if (style.fixed || scrollTarget == null) {
            clearScrollTarget()
            setFixedPicture(drawable)
            glass.follow(theme, decoded.bitmap to style, style.fallbackColor, fresh = ::copy)
        } else {
            if (activeScrollTarget !== scrollTarget) {
                clearScrollTarget()
                activeScrollTarget = scrollTarget
            }
            if (!glass.follow(theme, decoded.bitmap to style, style.fallbackColor, scrollTarget, drawable, ::copy) && scrollTarget.groundBackground !== drawable) {
                scrollTarget.groundBackground = drawable
            }
            host.backdrop.background = null
            host.backdrop.visibility = GONE
            host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
            host.setBackgroundColor(style.fallbackColor)
        }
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
        activeImage = null
        loadingRequest = 0L
        watchSurface(null)
        dropWatchers()

        // What a gradient that lets something through lies on.
        val page = theme.vars["primary-background-color"]?.let { theme.color("primary-background-color") } ?: host.neutralBackground
        val dp = currentDp()
        when (val bg = theme.background) {
            is ThemeBackground.Solid -> {
                clearShown()
                clearScrollTarget()
                activeImageDrawableForTests = null
                setFlatColor(bg.color)
            }
            is ThemeBackground.LinearGradient -> {
                clearShown()
                clearScrollTarget()
                activeImageDrawableForTests = null
                val css = CssBackground(listOf(CssBackground.Linear(bg.angleDeg, bg.stops ?: bg.colors.map { CssBackground.Stop(it, null, null) })), null)
                setFixedPicture(CssBackgroundDrawable(css, dp))
                glass.follow(theme, bg, page) { CssBackgroundDrawable(css, dp) }
            }
            is ThemeBackground.RadialGradient -> {
                clearShown()
                clearScrollTarget()
                activeImageDrawableForTests = null
                setFixedPicture(RadialBackdrop(bg.colors))
                glass.follow(theme, bg, page) { RadialBackdrop(bg.colors) }
            }
            is ThemeBackground.Layers -> {
                clearShown()
                clearScrollTarget()
                activeImageDrawableForTests = null
                setFixedPicture(CssBackgroundDrawable(bg.css, dp))
                glass.follow(theme, bg, page) { CssBackgroundDrawable(bg.css, dp) }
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
                // Populate ImageBody.largestRead from device RAM so backdrop budget/limits apply on backdrop-only dashboards too.
                ctx.session.bigPictures(ctx.context)
                activeImage = ActiveImage(theme, style, scrollTarget, gen)
                watchSurface(scrollTarget ?: host)

                val target = backdropTarget(style, scrollTarget)
                val eid = MediaSourceResolver.imageEntityId(style.image)
                val entityUrl = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it]) }
                val entityStamp = entityUrl?.hashCode()
                val cacheGen = VitroImageCache.generation
                val sameShown = shownDecoded?.takeIf {
                    shownCacheGen == cacheGen &&
                        shownKey?.haBase == ctx.haBase &&
                        shownKey?.rawImage == style.image &&
                        shownEntityStamp == entityStamp &&
                        !it.bitmap.isRecycled
                }
                val key = VitroImageCache.BackdropKey(ctx.haBase, style.image, target.maxDim, sameShown?.let { if (target.box.width > 0) wantedLong(it, target) else 0 } ?: 0)
                val cached = sameShown?.takeIf { alreadySharpEnough(it, target) }
                    ?: VitroImageCache.getBackdrop(key, entityStamp) { alreadySharpEnough(it, target) }

                if (cached != null) {
                    shownKey = if (cached === sameShown) shownKey else key
                    shownDecoded = cached
                    shownEntityStamp = entityStamp
                    shownCacheGen = cacheGen
                    paintImage(theme, cached, style, scrollTarget)
                    if (eid != null) {
                        watchImageEntity(ctx, theme, eid, entityUrl, style, key, gen, scrollTarget) {}
                    }
                    return
                }

                val prevDrawable = activeImageDrawableForTests?.takeIf {
                    shownCacheGen == cacheGen && shownKey?.haBase == ctx.haBase && !it.bitmap.isRecycled
                }
                if (sameShown != null) {
                    // Keep the existing image on screen while a sharper size for the new surface loads.
                    paintImage(theme, sameShown, style, scrollTarget)
                } else if (prevDrawable != null) {
                    // Keep showing the outgoing view's picture while the new view's image loads so switches don't flash flat color.
                    if (activeScrollTarget != null) glass.stop()
                    clearShown()
                    clearScrollTarget()
                    activeImageDrawableForTests = null
                    setFixedPicture(prevDrawable)
                } else {
                    clearShown()
                    clearScrollTarget()
                    activeImageDrawableForTests = null
                    setFlatColor(bg.fallbackColor)
                }
                loadAndPaint(ctx, theme, style, target, key, eid, entityUrl, gen, scrollTarget)
            }
        }
    }

    /**
     * Re-evaluates the decode target after a rotation, window resize, density change, or scrolling surface layout (#4153).
     * Keeps the current picture on screen until a sharper replacement lands, and does nothing when the current picture
     * already satisfies the new target.
     */
    internal fun refreshForSurface() {
        val active = activeImage ?: return
        if (active.gen != generation) return
        val ctx = host.cardContext(active.theme, viewIndex = -1) ?: return
        val eid = MediaSourceResolver.imageEntityId(active.style.image)
        val entityUrl = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it]) }
        val entityStamp = entityUrl?.hashCode()
        val cacheGen = VitroImageCache.generation
        val current = shownDecoded?.takeIf {
            shownCacheGen == cacheGen &&
                shownKey?.haBase == ctx.haBase &&
                shownKey?.rawImage == active.style.image &&
                shownEntityStamp == entityStamp &&
                !it.bitmap.isRecycled
        }
        // Apply a density change to the shown drawable immediately; any sharper replacement loads afterwards.
        if (current != null && activeImageDrawableForTests?.dp != currentDp()) {
            paintImage(active.theme, current, active.style, active.scrollTarget)
        }
        // At most one load running per backdrop; fetchAndPaint re-checks once when it finishes.
        if (loadingRequest != 0L) return
        val target = backdropTarget(active.style, active.scrollTarget)
        if (current != null && alreadySharpEnough(current, target)) return
        val key = VitroImageCache.BackdropKey(ctx.haBase, active.style.image, target.maxDim, current?.let { if (target.box.width > 0) wantedLong(it, target) else 0 } ?: 0)
        val cached = VitroImageCache.getBackdrop(key, entityStamp) { alreadySharpEnough(it, target) }
        if (cached != null) {
            shownKey = key
            shownDecoded = cached
            shownEntityStamp = entityStamp
            shownCacheGen = cacheGen
            paintImage(active.theme, cached, active.style, active.scrollTarget)
            return
        }
        if (current != null && shownKey != key) {
            fetchAndPaint(ctx, active.theme, active.style, target, key, entityStamp, active.gen, active.scrollTarget) {}
        }
    }

    private fun watchImageEntity(
        ctx: VitroCardContext,
        theme: ResolvedTheme,
        eid: String,
        initialEntityUrl: String?,
        style: ViewImageBackground,
        key: VitroImageCache.BackdropKey,
        gen: Int,
        scrollTarget: View?,
        onLoaded: () -> Unit,
    ) {
        var lastEntityUrl = initialEntityUrl
        entityUnsub = ctx.store.subscribe(eid) { s ->
            ctx.main.post {
                if (gen != generation) return@post
                val nextUrl = MediaSourceResolver.imageEntityUrl(eid, s)
                if (nextUrl != null && nextUrl != lastEntityUrl) {
                    lastEntityUrl = nextUrl
                    val t = activeImage?.takeIf { it.gen == gen }?.let { backdropTarget(it.style, it.scrollTarget) }
                        ?: backdropTarget(style, scrollTarget)
                    val currentKey = VitroImageCache.BackdropKey(ctx.haBase, style.image, t.maxDim)
                    VitroImageCache.removeBackdrop(key)
                    VitroImageCache.removeBackdrop(currentKey)
                    fetchAndPaint(ctx, theme, style, t, currentKey, nextUrl.hashCode(), gen, scrollTarget, onLoaded)
                }
            }
        }
    }

    private fun fetchAndPaint(
        ctx: VitroCardContext,
        theme: ResolvedTheme,
        style: ViewImageBackground,
        target: BackdropTarget,
        key: VitroImageCache.BackdropKey,
        expectedStamp: Int?,
        gen: Int,
        scrollTarget: View?,
        onLoaded: () -> Unit,
    ) {
        if (gen != generation) return
        val request = ++imageRequest
        loadingRequest = request
        val cacheGen = VitroImageCache.generation
        val trimEpoch = VitroImageCache.trimEpoch
        MediaSourceResolver.loadDirect(ctx, style.image, maxDim = target.maxDim, fullColor = true, box = target.box) { decoded ->
            if (loadingRequest == request) loadingRequest = 0L
            if (decoded == null) {
                if (gen == generation && shownDecoded == null && request >= lastPaintedRequest) {
                    setFlatColor(style.fallbackColor)
                }
                return@loadDirect
            }
            // A reconnect can retry the same image. Only a successful retry supersedes the original.
            if (gen != generation || request < lastPaintedRequest) return@loadDirect
            val eid = MediaSourceResolver.imageEntityId(style.image)
            if (eid != null && MediaSourceResolver.imageEntityUrl(eid, ctx.store[eid])?.hashCode() != expectedStamp) return@loadDirect
            lastPaintedRequest = request
            val storedKey = key.copy(decodeLong = if (target.box.width > 0) max(decoded.bitmap.width, decoded.bitmap.height) else 0)
            VitroImageCache.putBackdrop(storedKey, decoded, expectedStamp, cacheGen, trimEpoch)
            shownKey = storedKey
            shownDecoded = decoded
            shownEntityStamp = expectedStamp
            shownCacheGen = cacheGen
            onLoaded()
            paintImage(theme, decoded, style, scrollTarget)
            refreshForSurface()
        }
    }

    private fun loadAndPaint(
        ctx: VitroCardContext,
        theme: ResolvedTheme,
        style: ViewImageBackground,
        target: BackdropTarget,
        key: VitroImageCache.BackdropKey,
        eid: String?,
        initialEntityUrl: String?,
        gen: Int,
        scrollTarget: View?,
    ) {
        var loaded = false
        val onLoaded = {
            loaded = true
            connUnsub?.invoke()
            connUnsub = null
        }

        // HA's hui-view-background observes `image.*` entity updates for `media-source://image/image.<id>`.
        if (eid != null) {
            watchImageEntity(ctx, theme, eid, initialEntityUrl, style, key, gen, scrollTarget, onLoaded)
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
                        val t = activeImage?.takeIf { it.gen == gen }?.let { backdropTarget(it.style, it.scrollTarget) } ?: target
                        val currentKey = VitroImageCache.BackdropKey(ctx.haBase, style.image, t.maxDim)
                        fetchAndPaint(ctx, theme, style, t, currentKey, stamp, gen, scrollTarget, onLoaded)
                    }
                }
            }
        }
        fetchAndPaint(ctx, theme, style, target, key, initialEntityUrl?.hashCode(), gen, scrollTarget, onLoaded)
    }

    /**
     * Decode target dimension in device px: display long edge, bounded to [MIN_DECODE_DIM]..[MAX_DECODE_DIM].
     */
    internal fun targetDecodeDim(): Int {
        val display = host.resources
        return max(display.displayWidthPx, display.displayHeightPx).coerceIn(MIN_DECODE_DIM, MAX_DECODE_DIM)
    }

    /** The actual painting surface for [style], or `0 to 0` when a scrolling target is not laid out yet. */
    private fun surfaceSize(style: ViewImageBackground, scrollTarget: View?): Pair<Int, Int> {
        if (!style.fixed && scrollTarget != null) return scrollTarget.width to scrollTarget.height
        if (host.width > 0 && host.height > 0) return host.width to host.height
        val display = host.resources
        return display.displayWidthPx to display.displayHeightPx
    }

    /** The decode target for one background image layer on its active painting surface (#4153). */
    internal fun backdropTarget(style: ViewImageBackground, scrollTarget: View? = activeScrollTarget): BackdropTarget {
        val (w, h) = surfaceSize(style, scrollTarget)
        return backdropTarget(style.size, w, h, currentDp(), targetDecodeDim())
    }

    /** Stepped decode long side expected for [decoded] at [target], matching a fresh load (#4153). */
    private fun wantedLong(decoded: MediaSourceResolver.DecodedBitmap, target: BackdropTarget): Int {
        val svgRatio = VitroImageCache.drawnRatio(decoded.bitmap)
        if (svgRatio != null) {
            val (bw, bh) = SvgPicture.targetSize(svgRatio, target.maxDim, target.box)
            return max(bw, bh)
        }
        val natW = decoded.naturalWidth.takeIf { it > 0 } ?: decoded.bitmap.width
        val natH = decoded.naturalHeight.takeIf { it > 0 } ?: decoded.bitmap.height
        return ImageBody.decodedLongSide(natW, natH, target.maxDim, target.box, rawBpp = 4)
    }

    private fun alreadySharpEnough(decoded: MediaSourceResolver.DecodedBitmap, target: BackdropTarget): Boolean {
        val bmp = decoded.bitmap
        if (bmp.isRecycled) return false
        return max(bmp.width, bmp.height) >= wantedLong(decoded, target)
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

    private fun dropWatchers() {
        entityUnsub?.invoke()
        entityUnsub = null
        connUnsub?.invoke()
        connUnsub = null
    }

    companion object {
        private const val MIN_DECODE_DIM = VitroCardContext.MAX_IMAGE_DIM
        private const val MAX_DECODE_DIM = 2048

        /**
         * Area cap for one decoded backdrop bitmap: half of [VitroImageCache.MAX_BACKDROP_BYTES] at 4 bytes/px
         * (6.0 MiB / 1,572,864 px), so tall or square backgrounds never exceed half the cache budget while 16:9 / 16:10
         * wallpapers up to 1664x936 still decode at 1:1 (#4153).
         */
        internal const val MAX_BACKDROP_PIXELS = VitroImageCache.MAX_BACKDROP_BYTES / 2 / 4

        /** Decode cap and area-bounded [PictureBox] for one background image layer (#4153). */
        internal data class BackdropTarget(val maxDim: Int, val box: PictureBox)

        /**
         * Sizes one background image layer of [size] for its painting surface [surfaceW] x [surfaceH] px at density [dp],
         * capped by [maxDim] and [MAX_BACKDROP_PIXELS] (#4153). Shared so multi-layer backgrounds (#4424) size each
         * image layer the same way.
         *
         * Always carries [MAX_BACKDROP_PIXELS] so every decode path obeys the area cap. When the painting surface isn't
         * laid out yet (`surfaceW <= 0 || surfaceH <= 0`) or an explicit size fits within half of [maxDim], returns a
         * zero-width area-capped box so small tiles/SVGs keep their ordinary decode without exceeding the area limit.
         */
        internal fun backdropTarget(
            size: ViewImageBackground.Size,
            surfaceW: Int,
            surfaceH: Int,
            dp: Float,
            maxDim: Int,
        ): BackdropTarget {
            val cap = maxDim.coerceAtLeast(1)
            val areaOnly = PictureBox(0, 0, fills = false, most = cap, maxPixels = MAX_BACKDROP_PIXELS)
            if (surfaceW <= 0 || surfaceH <= 0) return BackdropTarget(cap, areaOnly)
            val coverCap = (max(surfaceW, surfaceH) * 2).coerceIn(MIN_DECODE_DIM, MAX_DECODE_DIM)
            fun lenPx(len: ViewImageBackground.Length?, total: Int): Int = when (len) {
                is ViewImageBackground.Length.Px -> (len.cssPx * dp).roundToInt().coerceAtLeast(1)
                is ViewImageBackground.Length.Percent -> (total * len.fraction).roundToInt().coerceAtLeast(1)
                null -> 0
            }
            val box = when (size) {
                ViewImageBackground.Size.Cover -> PictureBox(surfaceW, surfaceH, fills = true, most = coverCap, maxPixels = MAX_BACKDROP_PIXELS)
                ViewImageBackground.Size.Contain -> PictureBox(surfaceW, surfaceH, fills = false, most = cap, maxPixels = MAX_BACKDROP_PIXELS)
                ViewImageBackground.Size.Auto -> PictureBox(cap, cap, fills = true, most = cap, maxPixels = MAX_BACKDROP_PIXELS)
                is ViewImageBackground.Size.Explicit -> {
                    val ew = lenPx(size.width, surfaceW)
                    val eh = lenPx(size.height, surfaceH)
                    when {
                        ew == 0 && eh == 0 -> PictureBox(cap, cap, fills = true, most = cap, maxPixels = MAX_BACKDROP_PIXELS)
                        max(ew, eh) <= cap / 2 -> areaOnly
                        ew > 0 && eh > 0 -> PictureBox(ew.coerceAtMost(cap), eh.coerceAtMost(cap), fills = true, most = coverCap, maxPixels = MAX_BACKDROP_PIXELS)
                        ew > 0 -> PictureBox(ew.coerceAtMost(cap), 0, fills = false, most = cap, maxPixels = MAX_BACKDROP_PIXELS)
                        else -> PictureBox(cap, eh.coerceAtMost(cap), fills = false, most = cap, maxPixels = MAX_BACKDROP_PIXELS)
                    }
                }
            }
            return BackdropTarget(cap, box)
        }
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
