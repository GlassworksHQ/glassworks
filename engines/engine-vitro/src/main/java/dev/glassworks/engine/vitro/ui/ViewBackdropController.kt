/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup
import android.widget.ScrollView
import dev.glassworks.engine.vitro.compat.DataImages
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import dev.glassworks.platform.Platform
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Owns the active view's backdrop for [VitroView] (#3360, #4153, #4423, #4424):
 * - Solid colors stay on [VitroView]'s root with [VitroView.backdrop] hidden and unlayered (#1549).
 * - `attachment: fixed` layers paint onto [VitroView.backdrop] with a hardware layer so scrolling the view's
 *   [ScrollView] never redraws the backdrop bitmap.
 * - `attachment: scroll` gradients, images, and mixed stacks paint onto the shown view's scrollable content container
 *   so they size to full content height and scroll with the cards, matching `hui-view-background`. When scrolling
 *   layers sit above fixed layers, fixed layers stay on [VitroView.backdrop] and scrolling layers paint on the scroll
 *   content with zero per-scroll shader rebuilds.
 * - Decoded bitmaps reuse [VitroImageCache] (bounded by [VitroImageCache.maxBackdropBytes]) and Core's [backdropTarget]
 *   sizing, capping additional image layers in one background at half size once the budget is reached.
 */
internal class ViewBackdropController(private val host: VitroView) {
    private var generation = 0
    private var imageRequest = 0L
    private var lastPaintedRequest = 0L
    private val lastLayerPaintedRequest = HashMap<String, Long>()
    private var activeScrollTarget: View? = null
    private var surfaceListenerView: View? = null
    private val watchers = ArrayList<() -> Unit>()
    private var lastTheme: ResolvedTheme? = null
    private var lastViewRoot: View? = null
    private var releasedOnDetach = false
    private var shownKey: VitroImageCache.BackdropKey? = null
    private var shownDecoded: MediaSourceResolver.DecodedBitmap? = null
    private var shownEntityStamp: Int? = null
    private var shownCacheGen: Int = -1
    private val shownLayerDecoded = LinkedHashMap<String, MediaSourceResolver.DecodedBitmap>()
    private val shownLayerStamps = HashMap<String, Int?>()
    private var shownLayerCacheGen: Int = -1

    private val main = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable {
        val theme = lastTheme ?: return@Runnable
        if (!releasedOnDetach) apply(theme, lastViewRoot)
    }
    private val onSurfaceLayout = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (r - l != or - ol || b - t != ob - ot) scheduleRefresh()
    }

    /** The last [ViewBackgroundDrawable] currently painted (either fixed or scrolling). Tests. */
    internal var activeImageDrawableForTests: ViewBackgroundDrawable? = null
        private set

    fun clear() {
        lastTheme = null
        lastViewRoot = null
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

    private fun scheduleRefresh() {
        main.removeCallbacks(refreshRunnable)
        main.postDelayed(refreshRunnable, RESIZE_DEBOUNCE_MS)
    }

    private fun watchSurface(view: View?) {
        if (surfaceListenerView === view) return
        surfaceListenerView?.removeOnLayoutChangeListener(onSurfaceLayout)
        surfaceListenerView = view
        view?.addOnLayoutChangeListener(onSurfaceLayout)
    }

    private fun clearShown() {
        shownKey = null
        shownDecoded = null
        shownEntityStamp = null
        shownCacheGen = -1
        shownLayerDecoded.clear()
        shownLayerStamps.clear()
        shownLayerCacheGen = -1
        lastLayerPaintedRequest.clear()
    }

    private fun releaseResources() {
        generation++
        main.removeCallbacks(refreshRunnable)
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

    private fun setScrollDrawable(
        theme: ResolvedTheme,
        scrollTarget: View,
        drawable: Drawable,
        key: Any,
        underColor: Int,
        copy: () -> Drawable,
        fixedCopy: (() -> Drawable)? = null,
        keepBackdrop: Boolean = false,
    ) {
        if (activeScrollTarget !== scrollTarget) {
            clearScrollTarget()
            activeScrollTarget = scrollTarget
        }
        if (!glass.follow(theme, key, underColor, scrollTarget, drawable, fixed = fixedCopy, fresh = copy) && scrollTarget.groundBackground !== drawable) {
            scrollTarget.groundBackground = drawable
        }
        if (!keepBackdrop) {
            host.backdrop.background = null
            host.backdrop.visibility = GONE
            host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
            host.setBackgroundColor(underColor)
        }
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
        val underColor = style.color?.let { ThemeResolver.over(it, style.fallbackColor) ?: style.fallbackColor } ?: style.fallbackColor
        if (style.fixed || scrollTarget == null) {
            clearScrollTarget()
            setFixedPicture(drawable)
            glass.follow(theme, Triple(decoded.bitmap, style, dp), underColor, fresh = ::copy)
        } else {
            setScrollDrawable(theme, scrollTarget, drawable, Triple(decoded.bitmap, style, dp), underColor, ::copy)
        }
    }

    /** Applies a density change to the shown drawable immediately and debounces a normal [apply] after resize/rotation (#4153). */
    internal fun onViewportChanged() {
        val theme = lastTheme ?: return
        when (val bg = theme.background) {
            is ThemeBackground.ImageUrl -> {
                val decoded = shownDecoded?.takeIf { !it.bitmap.isRecycled }
                if (decoded != null && activeImageDrawableForTests?.dp != currentDp()) {
                    paintImage(theme, decoded, bg.style, activeScrollTarget)
                }
                scheduleRefresh()
            }
            is ThemeBackground.Layers -> if (bg.css.hasImages) scheduleRefresh()
            else -> Unit
        }
    }

    /**
     * Applies [theme]'s backdrop for the shown view [viewRoot] (null during initial state waits or theme-only preview).
     * Reuses already-decoded bitmaps synchronously on same-image switches, rebuilds, theme reloads, and cached view
     * switches without flashing a flat background frame.
     */
    fun apply(theme: ResolvedTheme, viewRoot: View? = null) {
        val gen = ++generation
        main.removeCallbacks(refreshRunnable)
        lastTheme = theme
        lastViewRoot = viewRoot
        releasedOnDetach = false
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
                activeImageDrawableForTests = null
                val css = CssBackground(listOf(CssBackground.Linear(bg.angleDeg, bg.stops ?: bg.colors.map { CssBackground.Stop(it, null, null) }, fixed = bg.fixed)), null)
                val scrollTarget = if (bg.fixed) null else scrollTargetOf(viewRoot)
                if (scrollTarget == null) {
                    clearScrollTarget()
                    setFixedPicture(CssBackgroundDrawable(css, dp, emptyMap(), ditherPage = ditherPage(theme, css)))
                    glass.follow(theme, bg to dp, page) { CssBackgroundDrawable(css, dp) }
                } else {
                    val d = CssBackgroundDrawable(css, dp, emptyMap(), ditherPage = ditherPage(theme, css))
                    setScrollDrawable(theme, scrollTarget, d, bg to dp, page, { CssBackgroundDrawable(css, dp, emptyMap(), 0) })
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
                    setScrollDrawable(theme, scrollTarget, d, bg, page, { RadialBackdrop(bg.colors) })
                }
            }
            is ThemeBackground.Layers -> applyLayers(theme, bg, viewRoot, page, dp, gen)
            is ThemeBackground.ImageUrl -> applySingleImage(theme, bg, viewRoot, gen)
        }
    }

    private fun applySingleImage(theme: ResolvedTheme, bg: ThemeBackground.ImageUrl, viewRoot: View?, gen: Int) {
        val style = bg.style
        val loadingColor = style.color?.let { ThemeResolver.over(it, bg.fallbackColor) ?: bg.fallbackColor } ?: bg.fallbackColor
        val scrollTarget = if (style.fixed) null else scrollTargetOf(viewRoot)
        val ctx = host.cardContext(theme, viewIndex = -1) ?: run {
            clearShown()
            clearScrollTarget()
            activeImageDrawableForTests = null
            setFlatColor(loadingColor)
            return
        }
        // Populate ImageBody.largestRead from device RAM so backdrop budget/limits apply on backdrop-only dashboards too.
        ctx.session.bigPictures(ctx.context)
        watchSurface(scrollTarget ?: host)

        val target = backdropTarget(style, scrollTarget)
        val eid = MediaSourceResolver.imageEntityId(style.image)
        val entityUrl = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it]) }
        val entityStamp = entityUrl?.hashCode()
        val cacheGen = VitroImageCache.generation
        val sameShown = shownDecoded?.takeIf {
            shownCacheGen == cacheGen && shownKey?.haBase == ctx.haBase && shownKey?.rawImage == style.image &&
                shownEntityStamp == entityStamp && !it.bitmap.isRecycled
        }
        val key = VitroImageCache.BackdropKey(ctx.haBase, style.image, target.maxDim, sameShown?.let { if (target.box.width > 0) wantedLong(it, target) else 0 } ?: 0)
        val cached = sameShown?.takeIf { alreadySharpEnough(it, target) }
            ?: VitroImageCache.getBackdrop(key, entityStamp) { alreadySharpEnough(it, target) }
        val onDecoded: (MediaSourceResolver.DecodedBitmap, VitroImageCache.BackdropKey, Int?, Int) -> Unit = { decoded, storedKey, stamp, cg ->
            shownKey = storedKey
            shownDecoded = decoded
            shownEntityStamp = stamp
            shownCacheGen = cg
            paintImage(theme, decoded, style, scrollTarget)
        }

        if (cached != null) {
            shownKey = if (cached === sameShown) shownKey else key
            shownDecoded = cached
            shownEntityStamp = entityStamp
            shownCacheGen = cacheGen
            paintImage(theme, cached, style, scrollTarget)
            if (eid != null) {
                watchEntity(ctx, eid, entityUrl, style, target, key, gen, { lastPaintedRequest }, { lastPaintedRequest = it }, onDecoded) {}
            }
            return
        }

        if (sameShown != null) {
            // Same picture on a larger surface: keep it visible until the sharper copy arrives.
            paintImage(theme, sameShown, style, scrollTarget)
        } else {
            clearShown()
            clearScrollTarget()
            activeImageDrawableForTests = null
            setFlatColor(loadingColor)
        }
        loadImage(ctx, style, target, key, eid, entityUrl, gen, { lastPaintedRequest }, { lastPaintedRequest = it }, onDecoded)
    }

    private fun ditherPage(theme: ResolvedTheme, css: CssBackground): Boolean =
        Platform.needsPageGradientDither(host.context) && CardGlass.valueOf(theme) == null &&
            (css.allFixed || css.layers.none { it.fixed })

    private fun applyLayers(theme: ResolvedTheme, bg: ThemeBackground.Layers, viewRoot: View?, page: Int, dp: Float, gen: Int) {
        activeImageDrawableForTests = null
        val scrollTarget = scrollTargetOf(viewRoot)
        val (fixedBg, scrollBg) = bg.css.splitByAttachment()

        fun paintLayers(decoded: Map<String, MediaSourceResolver.DecodedBitmap>) {
            val snap = if (decoded.isEmpty()) emptyMap() else LinkedHashMap(decoded)
            val glassKey: Any = if (snap.isEmpty()) bg to dp else Triple(bg, snap.mapValues { it.value.bitmap }, dp)
            when {
                scrollTarget == null -> {
                    clearScrollTarget()
                    setFixedPicture(CssBackgroundDrawable(bg.css, dp, snap, bg.fallbackColor, ditherPage = ditherPage(theme, bg.css)))
                    glass.follow(theme, glassKey, page) { CssBackgroundDrawable(bg.css, dp, snap, bg.fallbackColor) }
                }
                scrollBg == null -> {
                    clearScrollTarget()
                    val target = fixedBg ?: bg.css
                    setFixedPicture(CssBackgroundDrawable(target, dp, snap, bg.fallbackColor, ditherPage = ditherPage(theme, target)))
                    glass.follow(theme, glassKey, page) { CssBackgroundDrawable(target, dp, snap, bg.fallbackColor) }
                }
                fixedBg == null -> {
                    val d = CssBackgroundDrawable(scrollBg, dp, snap, ditherPage = ditherPage(theme, scrollBg))
                    setScrollDrawable(theme, scrollTarget, d, glassKey, bg.fallbackColor, { CssBackgroundDrawable(scrollBg, dp, snap, 0) })
                }
                else -> {
                    // Scrolling top layers over fixed bottom layers: hardware backdrop + scrolling content, zero per-scroll matrix.
                    setFixedPicture(CssBackgroundDrawable(fixedBg, dp, snap, bg.fallbackColor))
                    val scrollDrawable = CssBackgroundDrawable(scrollBg, dp, snap, 0)
                    setScrollDrawable(
                        theme, scrollTarget, scrollDrawable, glassKey, bg.fallbackColor,
                        copy = { CssBackgroundDrawable(scrollBg, dp, snap, 0) },
                        fixedCopy = { CssBackgroundDrawable(fixedBg, dp, snap, bg.fallbackColor) },
                        keepBackdrop = true,
                    )
                }
            }
        }

        val uniqueImages = bg.css.layers.filterIsInstance<CssBackground.Image>().distinctBy { it.style.image }
        if (uniqueImages.isEmpty()) {
            clearShown()
            paintLayers(emptyMap())
            return
        }
        val ctx = host.cardContext(theme, viewIndex = -1) ?: run {
            clearShown()
            paintLayers(emptyMap())
            return
        }

        ctx.session.bigPictures(ctx.context)
        watchSurface(if (scrollBg != null && scrollTarget != null) scrollTarget else host)

        val cacheGen = VitroImageCache.generation
        val prev = if (shownLayerCacheGen == cacheGen) LinkedHashMap(shownLayerDecoded) else emptyMap()
        val prevStamps = if (shownLayerCacheGen == cacheGen) HashMap(shownLayerStamps) else emptyMap()
        clearShown()
        shownLayerCacheGen = cacheGen

        val layerSpecs = uniqueImages.map { layer ->
            val (sw, sh) = surfaceSize(layer.style, if (scrollBg != null) scrollTarget else null)
            Triple(layer.style.size, sw, sh)
        }
        val targets = layerTargets(layerSpecs, dp, targetDecodeDim(), VitroImageCache.maxBackdropBytes())
        val ready = LinkedHashMap<String, MediaSourceResolver.DecodedBitmap>()
        val missing = ArrayList<Triple<ViewImageBackground, BackdropTarget, VitroImageCache.BackdropKey>>()

        for ((i, layer) in uniqueImages.withIndex()) {
            val style = layer.style
            val target = targets[i]
            val eid = MediaSourceResolver.imageEntityId(style.image)
            val entityUrl = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it]) }
            val entityStamp = entityUrl?.hashCode()
            val prevDecoded = prev[style.image]?.takeIf { !it.bitmap.isRecycled && prevStamps[style.image] == entityStamp }
            val key = VitroImageCache.BackdropKey(ctx.haBase, style.image, target.maxDim, prevDecoded?.let { if (target.box.width > 0) wantedLong(it, target) else 0 } ?: 0)
            val cached = prevDecoded?.takeIf { alreadySharpEnough(it, target) }
                ?: VitroImageCache.getBackdrop(key, entityStamp) { alreadySharpEnough(it, target) }
            val onDecoded: (MediaSourceResolver.DecodedBitmap, VitroImageCache.BackdropKey, Int?, Int) -> Unit = { decoded, _, stamp, cg ->
                shownLayerCacheGen = cg
                shownLayerDecoded[style.image] = decoded
                shownLayerStamps[style.image] = stamp
                ready[style.image] = decoded
                paintLayers(ready)
            }
            if (cached != null) {
                ready[style.image] = cached
                shownLayerDecoded[style.image] = cached
                shownLayerStamps[style.image] = entityStamp
                if (eid != null) {
                    watchEntity(ctx, eid, entityUrl, style, target, key, gen, { lastLayerPaintedRequest[style.image] ?: 0L }, { lastLayerPaintedRequest[style.image] = it }, onDecoded) {}
                }
            } else {
                if (prevDecoded != null) {
                    ready[style.image] = prevDecoded
                    shownLayerDecoded[style.image] = prevDecoded
                    shownLayerStamps[style.image] = entityStamp
                }
                missing += Triple(style, target, key)
            }
        }

        // Paint gradients + cached layers immediately so there is no blank flash while remaining pictures decode.
        paintLayers(ready)
        for ((style, target, key) in missing) {
            val eid = MediaSourceResolver.imageEntityId(style.image)
            val entityUrl = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it]) }
            loadImage(
                ctx, style, target, key, eid, entityUrl, gen,
                { lastLayerPaintedRequest[style.image] ?: 0L },
                { lastLayerPaintedRequest[style.image] = it },
            ) { decoded, _, stamp, cg ->
                shownLayerCacheGen = cg
                shownLayerDecoded[style.image] = decoded
                shownLayerStamps[style.image] = stamp
                ready[style.image] = decoded
                paintLayers(ready)
            }
        }
    }

    private fun watchEntity(
        ctx: VitroCardContext,
        eid: String,
        initialEntityUrl: String?,
        style: ViewImageBackground,
        target: BackdropTarget,
        key: VitroImageCache.BackdropKey,
        gen: Int,
        getLastPainted: () -> Long,
        setLastPainted: (Long) -> Unit,
        onDecoded: (MediaSourceResolver.DecodedBitmap, VitroImageCache.BackdropKey, Int?, Int) -> Unit,
        onLoaded: () -> Unit,
    ) {
        var lastUrl = initialEntityUrl
        watchers += ctx.store.subscribe(eid) { s ->
            ctx.main.post {
                if (gen != generation) return@post
                val nextUrl = MediaSourceResolver.imageEntityUrl(eid, s)
                if (nextUrl != null && nextUrl != lastUrl) {
                    lastUrl = nextUrl
                    VitroImageCache.removeBackdrop(key)
                    fetchImage(ctx, style, target, key, nextUrl.hashCode(), gen, getLastPainted, setLastPainted, onDecoded, onLoaded)
                }
            }
        }
    }

    private fun fetchImage(
        ctx: VitroCardContext,
        style: ViewImageBackground,
        target: BackdropTarget,
        key: VitroImageCache.BackdropKey,
        expectedStamp: Int?,
        gen: Int,
        getLastPainted: () -> Long,
        setLastPainted: (Long) -> Unit,
        onDecoded: (MediaSourceResolver.DecodedBitmap, VitroImageCache.BackdropKey, Int?, Int) -> Unit,
        onLoaded: () -> Unit,
    ) {
        if (gen != generation) return
        val request = ++imageRequest
        val cacheGen = VitroImageCache.generation
        val trimEpoch = VitroImageCache.trimEpoch
        MediaSourceResolver.loadDirect(ctx, style.image, maxDim = target.maxDim, fullColor = true, box = target.box) { decoded ->
            // A reconnect can retry the same image. Only a successful retry supersedes the original.
            if (gen != generation || request < getLastPainted() || decoded == null) return@loadDirect
            val eid = MediaSourceResolver.imageEntityId(style.image)
            if (eid != null && MediaSourceResolver.imageEntityUrl(eid, ctx.store[eid])?.hashCode() != expectedStamp) return@loadDirect
            setLastPainted(request)
            if (!alreadySharpEnough(decoded, target)) VitroImageCache.recordFallbackTarget(decoded.bitmap, target)
            val storedKey = key.copy(decodeLong = if (target.box.width > 0) max(decoded.bitmap.width, decoded.bitmap.height) else 0)
            VitroImageCache.putBackdrop(storedKey, decoded, expectedStamp, cacheGen, trimEpoch)
            onLoaded()
            onDecoded(decoded, storedKey, expectedStamp, cacheGen)
        }
    }

    private fun loadImage(
        ctx: VitroCardContext,
        style: ViewImageBackground,
        target: BackdropTarget,
        key: VitroImageCache.BackdropKey,
        eid: String?,
        initialEntityUrl: String?,
        gen: Int,
        getLastPainted: () -> Long,
        setLastPainted: (Long) -> Unit,
        onDecoded: (MediaSourceResolver.DecodedBitmap, VitroImageCache.BackdropKey, Int?, Int) -> Unit,
    ) {
        var loaded = false
        var connStop: (() -> Unit)? = null
        val onLoaded = {
            loaded = true
            connStop?.invoke()
            connStop = null
        }
        // HA's hui-view-background observes `image.*` entity updates for `media-source://image/image.<id>`.
        if (eid != null) watchEntity(ctx, eid, initialEntityUrl, style, target, key, gen, getLastPainted, setLastPainted, onDecoded, onLoaded)
        // Retry any network-backed image (/local/, http(s), media-source://, image.*) after reconnect until it has
        // loaded once (e.g. panel booted from warm cache before Wi-Fi came up). Skip inline data: URIs.
        if (!DataImages.isDataUri(style.image.trim())) {
            val stop = ctx.watchConnection { connected ->
                ctx.main.post {
                    if (gen != generation || !connected || loaded) return@post
                    if (eid == null && MediaSourceResolver.isMediaSource(style.image)) MediaSourceResolver.invalidate(ctx, style.image)
                    val stamp = eid?.let { MediaSourceResolver.imageEntityUrl(it, ctx.store[it])?.hashCode() }
                    fetchImage(ctx, style, target, key, stamp, gen, getLastPainted, setLastPainted, onDecoded, onLoaded)
                }
            }
            connStop = stop
            watchers += stop
        }
        fetchImage(ctx, style, target, key, initialEntityUrl?.hashCode(), gen, getLastPainted, setLastPainted, onDecoded, onLoaded)
    }

    /** Decode target dimension in device px: display long edge, bounded to [MIN_DECODE_DIM]..[MAX_DECODE_DIM]. */
    internal fun targetDecodeDim(): Int {
        val display = host.resources
        return max(display.displayWidthPx, display.displayHeightPx).coerceIn(MIN_DECODE_DIM, MAX_DECODE_DIM)
    }

    private fun surfaceSize(style: ViewImageBackground, scrollTarget: View?): Pair<Int, Int> {
        if (!style.fixed && scrollTarget != null) return scrollTarget.width to scrollTarget.height
        if (host.width > 0 && host.height > 0) return host.width to host.height
        val display = host.resources
        return display.displayWidthPx to display.displayHeightPx
    }

    private fun backdropTarget(style: ViewImageBackground, scrollTarget: View?): BackdropTarget {
        val (w, h) = surfaceSize(style, scrollTarget)
        return backdropTarget(style.size, w, h, currentDp(), targetDecodeDim())
    }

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

    /** Single check asked at every cache/shown lookup: is [decoded] already as sharp as a fresh decode for [target]? */
    private fun alreadySharpEnough(decoded: MediaSourceResolver.DecodedBitmap, target: BackdropTarget): Boolean {
        val bmp = decoded.bitmap
        if (bmp.isRecycled) return false
        if (VitroImageCache.fallbackTarget(bmp) == target) return true
        return max(bmp.width, bmp.height) + ROUNDING_TOLERANCE_PX >= wantedLong(decoded, target)
    }

    private fun scrollTargetOf(viewRoot: View?): View? = when (viewRoot) {
        null -> null
        is SubviewFrame -> scrollChild(viewRoot.scroll)
        is ScrollView -> scrollChild(viewRoot)
        is ViewGroup -> (viewRoot.getChildAt(1) as? ScrollView)?.let(::scrollChild) ?: viewRoot
        else -> viewRoot
    }

    /**
     * Returns the scrollable content container when [scroll] fills the viewport and its child does not own its own
     * card background (so a single card in [PanelScrollView] keeps its [HaCardDrawable] and the page background paints
     * behind it on [host.backdrop], #4423).
     */
    private fun scrollChild(scroll: ScrollView): View? {
        if (!scroll.isFillViewport) return null
        val child = scroll.getChildAt(0) ?: return scroll
        if (child is CardSurface || (child !== activeScrollTarget && child.groundBackground != null)) return null
        return child
    }

    private fun clearScrollTarget() {
        activeScrollTarget?.groundBackground = null
        activeScrollTarget = null
    }

    private fun dropWatchers() {
        for (stop in watchers) stop()
        watchers.clear()
    }

    companion object {
        private const val MIN_DECODE_DIM = VitroCardContext.MAX_IMAGE_DIM
        private const val MAX_DECODE_DIM = 2048
        private const val ROUNDING_TOLERANCE_PX = 2
        internal const val RESIZE_DEBOUNCE_MS = 250L

        /** Area cap for one decoded backdrop bitmap: half of [VitroImageCache.MAX_BACKDROP_BYTES] at 4 B/px (6.0 MiB, #4153). */
        internal const val MAX_BACKDROP_PIXELS = VitroImageCache.MAX_BACKDROP_BYTES / 2 / 4

        /** Decode cap and area-bounded [PictureBox] for one background image layer (#4153). */
        internal data class BackdropTarget(val maxDim: Int, val box: PictureBox)

        /**
         * Sizes one background image layer of [size] for its painting surface [surfaceW] x [surfaceH] px at density [dp],
         * capped by [maxDim] and [MAX_BACKDROP_PIXELS] (#4153). Shared so multi-layer backgrounds (#4424) size each
         * image layer the same way.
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

        /** Estimated worst-case ARGB_8888 footprint in bytes for [target] on a [surfaceW] x [surfaceH] surface. */
        internal fun estimateTargetBytes(target: BackdropTarget, surfaceW: Int, surfaceH: Int): Int {
            val w = if (target.box.width > 0) target.box.width else if (surfaceW > 0) surfaceW.coerceAtMost(target.maxDim) else target.maxDim
            val h = if (target.box.height > 0) target.box.height else if (surfaceH > 0) surfaceH.coerceAtMost(target.maxDim) else target.maxDim
            val pixels = (w.toLong() * h.toLong()).coerceAtMost(target.box.maxPixels.toLong())
            return (pixels * 4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

        /** Half-dimension (quarter-pixel) fallback target for extra image layers past [VitroImageCache.maxBackdropBytes]. */
        internal fun halfTarget(size: ViewImageBackground.Size, surfaceW: Int, surfaceH: Int, dp: Float, maxDim: Int): BackdropTarget {
            val halfDim = (maxDim / 2).coerceAtLeast(1)
            val base = backdropTarget(size, surfaceW / 2, surfaceH / 2, dp, halfDim)
            val halfPixels = (MAX_BACKDROP_PIXELS / 4).coerceAtLeast(1)
            return BackdropTarget(halfDim, base.box.copy(most = base.box.most.coerceAtMost(halfDim), maxPixels = halfPixels))
        }

        /**
         * Sizes each distinct image layer in order: first layers take full [backdropTarget] while reserving room for
         * remaining layers at [halfTarget] so active bitmaps stay within [budgetBytes].
         */
        internal fun layerTargets(
            layers: List<Triple<ViewImageBackground.Size, Int, Int>>,
            dp: Float,
            maxDim: Int,
            budgetBytes: Int,
        ): List<BackdropTarget> {
            val fulls = layers.map { (size, sw, sh) -> backdropTarget(size, sw, sh, dp, maxDim) }
            val halfs = layers.map { (size, sw, sh) -> halfTarget(size, sw, sh, dp, maxDim) }
            val estFull = layers.indices.map { estimateTargetBytes(fulls[it], layers[it].second, layers[it].third) }
            val estHalf = layers.indices.map { estimateTargetBytes(halfs[it], layers[it].second / 2, layers[it].third / 2) }
            var budgetLeft = budgetBytes
            var fullCount = 0
            return layers.indices.map { i ->
                val remainingHalf = (i + 1 until layers.size).sumOf { estHalf[it] }
                if (fullCount == 0 || estFull[i] + remainingHalf <= budgetLeft) {
                    fullCount++
                    budgetLeft = (budgetLeft - estFull[i]).coerceAtLeast(0)
                    fulls[i]
                } else {
                    budgetLeft = (budgetLeft - estHalf[i]).coerceAtLeast(0)
                    halfs[i]
                }
            }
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
