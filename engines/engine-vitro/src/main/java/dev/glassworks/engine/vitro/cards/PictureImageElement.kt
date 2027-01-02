/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.stateImages
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.AnimatedWebp
import dev.glassworks.engine.vitro.ui.DashboardCamera
import dev.glassworks.engine.vitro.ui.DashboardCover
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.displayLongerPx
import dev.glassworks.engine.vitro.ui.findVitroView
import dev.glassworks.engine.vitro.ui.isCoveredByOverlay
import dev.glassworks.engine.vitro.ui.runGuarded
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * HA's `picture-elements` `image` element (`hui-image-element` + `hui-image`, frontend 20261125.6, #3333):
 *
 * - Source precedence (`hui-image-element.ts:48-55`, `hui-image.ts:231-251`): `image_entity` (overrides `image`),
 *   `camera_image` (live stream when `camera_view: live`, else refreshed snapshot + unavailable placeholder),
 *   `state_image[state]` (falling back to `image` with `imageFallback = true`), `dark_mode_image` in dark mode,
 *   `entity` of domain `image`, else `image`.
 * - Filter precedence (`hui-image.ts:258-271`): `filter` + `dark_mode_filter` (dark mode) + `state_filter[state]`;
 *   when empty and `entity` is off/missing on a fallback image, applies default `grayscale(100%)`.
 * - Sizing & clipping (`hui-image-element.ts:86-91`, `hui-image.ts`): `aspect_ratio` uses `.ratio` (`CENTER_CROP`);
 *   without `aspect_ratio`, `<hui-image>` keeps natural aspect (`FIT_XY`). Because the inner wrapper `<div>` has no
 *   `height: 100%`, an explicit `style.height` clips `<hui-image>` from the TOP when `:host(.clickable)`
 *   (`tap_action.action != "none"`, default `"more-info"`), and overflows unclipped when `tap_action: none`.
 */
@SuppressLint("ViewConstructor")
internal class PictureImageElement(
    private val ctx: VitroCardContext,
    private val raw: JSONObject,
    observe: (String, (EntityState?) -> Unit) -> Unit,
    bindActions: (View) -> Unit,
) : FrameLayout(ctx.context), ContentBoxInsets, DashboardCamera {
    private val entity: String? = raw.text("entity")
    private val imageEntity: String? = raw.text("image_entity")
    private val cameraImage: String? = raw.text("camera_image")
    private val stream: Boolean = !ctx.scope.lookOnly && cameraImage != null && raw.text("camera_view") == "live"
    internal val hasLiveCamera: Boolean get() = stream
    internal val cameraForTests: String? get() = cameraImage
    internal val feedForTests: LiveCameraFeed? get() = feed
    private val staticImage: String? = MediaSourceResolver.extractImageUrl(raw.opt("image"))
    private val darkModeImage: String? = MediaSourceResolver.extractImageUrl(raw.opt("dark_mode_image"))
    private val stateImage: JSONObject? = raw.optJSONObject("state_image")
    private val filterCss: String? = raw.text("filter")
    private val darkModeFilterCss: String? = raw.text("dark_mode_filter")
    private val stateFilter: JSONObject? = raw.optJSONObject("state_filter")
    private val aspectRatio: Float? = PictureAspect.parseOrNull(raw.opt("aspect_ratio"))
    private val elementPadding: ElementPadding = ElementPadding.parse(raw.optJSONObject("style"))
    private var containingWidth: Int = 0

    internal fun setContainingWidth(w: Int) {
        containingWidth = w
    }

    override fun horizontalInsetPx(parentW: Int, dp: Float): Int = elementPadding.horizontalPx(parentW, dp)
    override fun verticalInsetPx(parentW: Int, dp: Float): Int = elementPadding.verticalPx(parentW, dp)

    private val clickable: Boolean = if (raw.has("tap_action") && raw.isNull("tap_action")) {
        false
    } else {
        (raw.actionOf("tap_action")?.text("action") ?: "more-info") != "none"
    }

    private var frameFilters = emptyList<Paint>()
    private val imageView: ImageView = object : PhotoView(ctx.context) {
        override fun onDraw(canvas: Canvas) {
            if (frameFilters.isEmpty() || drawable !is Animatable) {
                super.onDraw(canvas)
                return
            }
            // A layer applies its filter when restored. Unwind in CSS order to clamp after
            // each step, just like the static image, without copying each animated frame.
            val saved = canvas.saveCount
            for (paint in frameFilters) canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), paint)
            super.onDraw(canvas)
            canvas.restoreToCount(saved)
        }
    }.apply {
        scaleType = if (aspectRatio != null) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_XY
    }
    private val sized = SizedPicture(ctx, imageView) { pictureBox() }
    private val streamHost: FrameLayout? = if (stream) FrameLayout(ctx.context) else null
    private val placeholder: FrameLayout? = cameraImage?.let { cameraPlaceholder(ctx) }
    private var latestCameraPicture: String? = null
    private var cameraUnavailable = false
    private val feed: LiveCameraFeed? = cameraImage?.let { camId ->
        LiveCameraFeed(
            ctx, camId, { latestCameraPicture },
            stream = stream,
            host = streamHost,
            fit = CameraFit { aspectRatio == null },
            onVideoSize = { w, h -> takeNaturalSize(w, h) },
            cardType = "picture-elements",
            still = imageView,
            initialAspect = aspectRatio,
        ) { bmp -> showBitmap(bmp) }
    }

    private var entityStateObj: EntityState? = null
    private var imageEntityStateObj: EntityState? = null
    private var shownUrl: String? = null
    private var loadingUrl: String? = null
    private var askedUrl: String? = null
    private var imageRequest = 0
    private val filtered = CssFilteredImage(imageView).apply {
        val rendering = raw.optJSONObject("style")?.text("image-rendering")?.trim()?.lowercase(java.util.Locale.ROOT)
        nearestNeighbor = rendering == "pixelated" || rendering == "crisp-edges"
    }
    private val broken = BrokenPicture(ctx, this) { imageView }
    private var appliedFilterCss: String? = null
    private var natWidth = 0
    private var natHeight = 0

    /** How tall the last picture was drawn (`_lastImageHeight`), px: as tall is the box of one that isn't there. */
    private var lastHeight = 0
    private var windowVisible = false
    private var playback: AnimatedWebp? = null
    private var playbackPaused = false
    private var covered = false
    private val visibleRect = Rect()
    private val onScrolled = ViewTreeObserver.OnScrollChangedListener { followOnScreen(scrolled = true) }
    private val onLaidOut = ViewTreeObserver.OnGlobalLayoutListener { followOnScreen(scrolled = false) }

    private var unwatchGate: (() -> Unit)? = null

    init {
        clipChildren = clickable
        clipToPadding = clickable
        addView(imageView)
        streamHost?.let { addView(it) }
        placeholder?.let { err ->
            addView(err)
            if (!stream) feed?.onSnapshotError = { err.visibility = VISIBLE }
        }
        bindActions(this)

        cameraImage?.let { cam ->
            observe(cam) { s ->
                val had = !latestCameraPicture.isNullOrBlank()
                val wasUnavailable = cameraUnavailable
                latestCameraPicture = s?.entityPicture
                if (placeholder != null) {
                    // HA's hui-image shows ha-camera-placeholder for unavailable (snapshot & live) and for a missing
                    // camera on snapshots only; missing live cameras still render ha-camera-stream, and unloaded stores
                    // (!isMissing) don't flash the placeholder before the first snapshot arrives.
                    val unavailable = s?.state == "unavailable" || (!stream && s == null && ctx.store.isMissing(cam))
                    setCameraUnavailable(unavailable, s?.entityPicture)
                }
                if (!cameraUnavailable && !wasUnavailable && !had && !latestCameraPicture.isNullOrBlank()) {
                    runGuarded("camera") { feed?.pictureAvailable() }
                }
            }
        }
        imageEntity?.let { ie ->
            observe(ie) { s ->
                imageEntityStateObj = s
                updateVisuals()
            }
        }
        entity?.let { eid ->
            observe(eid) { s ->
                entityStateObj = s
                updateVisuals()
            }
        }
        val mediaEntities = LinkedHashSet<String>()
        MediaSourceResolver.imageEntityId(staticImage)?.let { mediaEntities += it }
        MediaSourceResolver.imageEntityId(darkModeImage)?.let { mediaEntities += it }
        for (image in raw.stateImages()) MediaSourceResolver.imageEntityId(MediaSourceResolver.extractImageUrl(image))?.let { mediaEntities += it }
        mediaEntities.remove(entity)
        mediaEntities.remove(imageEntity)
        for (eid in mediaEntities) observe(eid) { updateVisuals() }
        updateVisuals()
    }

    internal fun pausePlayback(paused: Boolean) {
        playbackPaused = paused
        if (playback != null && isAttachedToWindow) followShown()
    }

    internal fun stopMedia() {
        pausePlayback(true)
        runGuarded("camera") { feed?.stop() }
    }

    private fun imageEntityUrl(id: String, s: EntityState?): String? = PictureCardView.imageEntityProxyUrl(id, s)

    private fun setCameraUnavailable(unavailable: Boolean, picture: String?) {
        if (unavailable == cameraUnavailable) return
        cameraUnavailable = unavailable
        placeholder?.visibility = if (unavailable) VISIBLE else GONE
        imageView.visibility = if (unavailable) INVISIBLE else VISIBLE
        streamHost?.visibility = if (unavailable) INVISIBLE else VISIBLE
        if (!unavailable) latestCameraPicture = picture
        if (unavailable) runGuarded("camera") { feed?.stop() } else followShown()
    }

    private fun updateVisuals() {
        val stateObj = entityStateObj
        val entityState = stateObj?.state ?: "unavailable"
        val resolvedImage = if (imageEntity != null && imageEntityStateObj != null) {
            imageEntityUrl(imageEntity, imageEntityStateObj)
        } else {
            staticImage
        }
        var imageFallback = stateImage == null
        val source: String? = when {
            cameraImage != null -> null
            stateImage != null -> stateImage(stateImage, stateObj, resolvedImage).also { imageFallback = !it.listed }.url
            darkModeImage != null && ctx.theme.dark -> darkModeImage
            stateObj != null && stateObj.domain == "image" -> imageEntityUrl(stateObj.entityId, stateObj)
            else -> resolvedImage
        }
        if (cameraImage == null) {
            val resolvedSource = source?.let { src ->
                val eid = MediaSourceResolver.imageEntityId(src)
                if (eid != null) {
                    val s = ctx.store[eid]
                    when {
                        s != null -> MediaSourceResolver.imageEntityUrl(eid, s)
                        ctx.store.isMissing(eid) -> null
                        else -> src
                    }
                } else {
                    src
                }
            }
            if (resolvedSource != null) loadImage(resolvedSource) else {
                ++imageRequest
                loadingUrl = null
                askedUrl = null
                sized.clear()
                broken.asked(null)
                clearShownImage()
            }
        }
        applyFilter(stateObj, entityState, imageFallback)
    }

    private fun clearShownImage() {
        shownUrl = null
        filtered.show(null)
        updatePlayback()
        if (natWidth != 0 || natHeight != 0) {
            natWidth = 0
            natHeight = 0
            requestLayout()
        }
    }

    private fun applyFilter(stateObj: EntityState?, entityState: String, imageFallback: Boolean) {
        val parts = ArrayList<String>(3)
        filterCss?.let { parts += it }
        if (ctx.theme.dark) darkModeFilterCss?.let { parts += it }
        stateFilter?.text(entityState)?.let { parts += it }
        val css: String? = when {
            parts.isEmpty() && entity != null -> {
                val isOff = stateObj == null || entityState in PictureCardView.STATES_OFF
                if (isOff && imageFallback) "grayscale(100%)" else null
            }
            parts.size > 1 && parts.any { it.equals("none", ignoreCase = true) } -> null
            parts.isNotEmpty() -> parts.joinToString("\u0020")
            else -> null
        }
        if (css == appliedFilterCss) return
        appliedFilterCss = css
        filtered.steps = CssFilter.steps(css)
        updatePlayback()
        streamHost?.let { host ->
            val colorFilter = CssFilter.matrix(css)?.let { ColorMatrixColorFilter(it) }
            if (colorFilter != null) {
                host.setLayerType(LAYER_TYPE_HARDWARE, Paint().apply { this.colorFilter = colorFilter })
            } else if (host.layerType != LAYER_TYPE_NONE) {
                host.setLayerType(LAYER_TYPE_NONE, null)
            }
        }
    }

    /** The box this element draws its picture in (including any `transform: scale`), or null before layout (#4500). */
    private fun pictureBox(): PictureBox? {
        val w = imageView.width
        if (w <= 0) return null
        val sx = abs(scaleX).takeIf { it > 0f } ?: 1f
        val sy = abs(scaleY).takeIf { it > 0f } ?: 1f
        return if (aspectRatio != null) {
            PictureBox((w * sx).roundToInt(), (imageView.height * sy).roundToInt(), fills = true, most = resources.displayLongerPx, filterPng = true)
        } else {
            // Without aspect_ratio, each picture's own shape makes the height (height = 0), so a wide state_image
            // after a tall one isn't read by the tall one's height.
            PictureBox((w * maxOf(sx, sy)).roundToInt(), 0, fills = true, most = resources.displayLongerPx, filterPng = true)
        }
    }

    private fun loadImage(url: String) {
        if (url == loadingUrl) return
        val request = ++imageRequest
        broken.asked(url)
        // Asked for again after another state was requested in between: ask `sized` again so it cancels the other
        // load and resumes sharpening this one (#4500).
        if (url == shownUrl && url == askedUrl) {
            loadingUrl = null
            return
        }
        loadingUrl = url
        askedUrl = url
        // An animation on screen that's read again for its bytes: if that fails now, it stands still meanwhile.
        val again = url == shownUrl && playback != null
        val refused = {
            if (request == imageRequest && !again) {
                clearShownImage()
                broken.show(url)
            }
        }
        sized.load(url, refused = refused) { bmp ->
            if (request != imageRequest) return@load
            loadingUrl = null
            if (bmp == null) {
                if (!again) clearShownImage()
                return@load
            }
            shownUrl = url
            showBitmap(bmp)
        }
    }

    private fun showBitmap(bmp: Bitmap) {
        if (!cameraUnavailable) placeholder?.visibility = GONE
        broken.hide()
        filtered.show(bmp)
        updatePlayback()
        val (natW, natH) = VitroImageCache.naturalSize(bmp) ?: (bmp.width to bmp.height)
        takeNaturalSize(natW, natH)
    }

    private fun takeNaturalSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (natWidth != w || natHeight != h) {
            natWidth = w
            natHeight = h
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val wSize = MeasureSpec.getSize(widthMeasureSpec)
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)
        val insetH = elementPadding.horizontalPx(containingWidth, ctx.dp)
        val insetV = elementPadding.verticalPx(containingWidth, ctx.dp)
        val contentW = when {
            wMode == MeasureSpec.EXACTLY -> (wSize - insetH).coerceAtLeast(0)
            // Without an explicit width, HA's `.ratio` div has position:absolute img -> 0 intrinsic width.
            aspectRatio != null -> 0
            natWidth > 0 -> {
                val natural = (natWidth * ctx.dp).roundToInt()
                if (wMode == MeasureSpec.AT_MOST) minOf(natural, (wSize - insetH).coerceAtLeast(0)) else natural
            }
            else -> 0
        }
        val contentH = when {
            contentW <= 0 -> 0
            aspectRatio != null -> (contentW / aspectRatio).roundToInt().coerceAtLeast(1)
            natWidth > 0 && natHeight > 0 -> (contentW.toFloat() * natHeight / natWidth).roundToInt().coerceAtLeast(1).also { lastHeight = it }
            broken.shown && lastHeight > 0 -> lastHeight
            else -> (contentW * 9f / 16f).roundToInt().coerceAtLeast(1)
        }
        val cw = MeasureSpec.makeMeasureSpec(contentW, MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec(contentH, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
        val hostW = if (wMode == MeasureSpec.EXACTLY) wSize else contentW + insetH
        val hostH = if (hMode == MeasureSpec.EXACTLY) hSize else contentH + insetV
        setMeasuredDimension(hostW, hostH)
    }

    private var media = feed?.let { DashboardCover.Media(::followShown) }
    private val windowAwake get() = windowVisible && media?.asleep != true && ctx.whileShown.now

    private fun updatePlayback() {
        if (feed != null || ctx.scope.lookOnly) return
        // Equivalent CSS filters leave the running drawable in place.
        if (imageView.drawable is Animatable) return
        val next = filtered.source?.let {
            AnimatedWebp.forImage(imageView, it, ctx.main) {
                // One on its way already brings them.
                if (loadingUrl == null) {
                    askedUrl = null
                    updateVisuals()
                }
            }
        }
        if (playback == null && next == null) return
        playback?.show(false)
        if (playback != null && isAttachedToWindow) unlinkMedia()
        playback = next
        // A single filter is already on the ImageView. The still bitmap has the entire chain baked in.
        frameFilters = if (next != null && filtered.steps.size > 1) {
            filtered.steps.asReversed().map { step -> Paint().apply { colorFilter = ColorMatrixColorFilter(step) } }
        } else emptyList()
        media = next?.let { DashboardCover.Media(::followShown) }
        if (next != null && isAttachedToWindow) {
            linkMedia()
            followShown()
        }
    }

    override fun setCoveredBySheet(covered: Boolean) {
        this.covered = covered
        if (playback != null) followShown()
        feed?.setCovered(covered)
    }

    override fun recheckVisibility() = followOnScreen(scrolled = false)

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val padL = elementPadding.leftPx(containingWidth, ctx.dp)
        val padT = elementPadding.topPx(containingWidth, ctx.dp)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            c.layout(padL, padT, padL + c.measuredWidth, padT + c.measuredHeight)
        }
        if (media != null && isAttachedToWindow) followOnScreen(scrolled = false)
    }

    override fun dispatchDraw(canvas: Canvas) {
        // FloorplanLayout sets clipChildren=false, and ViewGroup.clipChildren only clips children to their own bounds;
        // clip to this element's bounds when clickable so `:host(.clickable) { overflow: hidden }` crops tall images.
        if (!clickable) {
            super.dispatchDraw(canvas)
            return
        }
        val saved = canvas.save()
        canvas.clipRect(0, 0, width, height)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(saved)
    }

    private fun linkMedia() {
        val owner = findVitroView()
        media?.attach(owner)
        covered = owner?.isCoveredByOverlay(this) == true
        feed?.setCovered(covered)
        viewTreeObserver.addOnScrollChangedListener(onScrolled)
        viewTreeObserver.addOnGlobalLayoutListener(onLaidOut)
    }

    private fun unlinkMedia() {
        media?.detach()
        viewTreeObserver.removeOnScrollChangedListener(onScrolled)
        viewTreeObserver.removeOnGlobalLayoutListener(onLaidOut)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowVisible = windowVisibility == VISIBLE
        if (media != null) linkMedia()
        else if (shownUrl == null && loadingUrl == null) updateVisuals()
        var gateRan = false
        if (feed != null) {
            unwatchGate?.invoke()
            unwatchGate = ctx.whileShown.eachTime {
                gateRan = true
                if (isAttachedToWindow) followShown()
            }
        }
        if (!gateRan) followShown()
    }

    override fun onDetachedFromWindow() {
        playback?.show(false)
        if (media != null) unlinkMedia()
        unwatchGate?.invoke()
        unwatchGate = null
        earlyStarted = false
        runGuarded("camera") { feed?.stop() }
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) followShown()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        if (isAttachedToWindow) followShown()
    }

    private var earlyStarted = false

    private fun followOnScreen(scrolled: Boolean) {
        playback?.show(!playbackPaused && windowAwake && !covered && isShown && getGlobalVisibleRect(visibleRect))
        val f = feed ?: return
        runGuarded("camera") {
            CameraRest.followView(
                this, f, stream, cameraUnavailable, windowAwake, visibleRect, scrolled,
                earlyStarted, clearEarly = { earlyStarted = false }, markEarly = { earlyStarted = true },
            )
        }
    }

    private fun followShown() {
        if (playback != null) followOnScreen(scrolled = false)
        val f = feed ?: return
        if (!cameraUnavailable && isShown && windowAwake) runGuarded("camera") { f.prefetchOnOpen() }
        runGuarded("camera") { CameraRest.followShown(this, f, stream, cameraUnavailable, windowAwake) { followOnScreen(scrolled = false) } }
    }
}
