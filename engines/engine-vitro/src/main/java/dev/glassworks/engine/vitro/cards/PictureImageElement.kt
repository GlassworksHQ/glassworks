/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.runGuarded
import org.json.JSONObject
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
) : FrameLayout(ctx.context) {
    private val entity: String? = raw.text("entity")
    private val imageEntity: String? = raw.text("image_entity")
    private val cameraImage: String? = raw.text("camera_image")
    private val stream: Boolean = cameraImage != null && raw.text("camera_view") == "live"
    private val staticImage: String? = MediaSourceResolver.extractImageUrl(raw.opt("image"))
    private val darkModeImage: String? = MediaSourceResolver.extractImageUrl(raw.opt("dark_mode_image"))
    private val stateImage: JSONObject? = raw.optJSONObject("state_image")
    private val filterCss: String? = raw.text("filter")
    private val darkModeFilterCss: String? = raw.text("dark_mode_filter")
    private val stateFilter: JSONObject? = raw.optJSONObject("state_filter")
    private val aspectRatio: Float? = PictureCardView.parseAspectRatioOrNull(raw.opt("aspect_ratio"))

    private val clickable: Boolean = if (raw.has("tap_action") && raw.isNull("tap_action")) {
        false
    } else {
        (raw.optJSONObject("tap_action")?.text("action") ?: "more-info") != "none"
    }

    private val imageView = ImageView(ctx.context).apply {
        scaleType = if (aspectRatio != null) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_XY
    }
    private val streamHost: FrameLayout? = if (stream) FrameLayout(ctx.context) else null
    private val placeholder: FrameLayout? = cameraImage?.let { cameraPlaceholder(ctx) }
    private var latestCameraPicture: String? = null
    private var cameraUnavailable = false
    private val feed: LiveCameraFeed? = cameraImage?.let { camId ->
        LiveCameraFeed(
            ctx, camId, { latestCameraPicture },
            stream = stream,
            host = streamHost,
            fitMode = null,
            onVideoSize = { w, h -> takeNaturalSize(w, h) },
            cardType = "picture-elements",
            still = imageView,
        ) { bmp -> showBitmap(bmp) }
    }

    private var entityStateObj: EntityState? = null
    private var imageEntityStateObj: EntityState? = null
    private var shownUrl: String? = null
    private var loadingUrl: String? = null
    private var imageRequest = 0
    private var rawBitmap: Bitmap? = null
    private var filteredBitmap: Bitmap? = null
    private var appliedFilterCss: String? = null
    private var renderedSource: Bitmap? = null
    private var renderedFilterCss: String? = null
    private var activeFilterSteps: List<ColorMatrix> = emptyList()
    private var natWidth = 0
    private var natHeight = 0
    private var windowVisible = false
    private val visibleRect = Rect()
    private val onScrolled = ViewTreeObserver.OnScrollChangedListener { followOnScreen() }
    private val onLaidOut = ViewTreeObserver.OnGlobalLayoutListener { followOnScreen() }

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
                latestCameraPicture = s?.entityPicture
                if (placeholder != null) {
                    // HA's hui-image shows ha-camera-placeholder for unavailable (snapshot & live) and for a missing
                    // camera on snapshots only; missing live cameras still render ha-camera-stream, and unloaded stores
                    // (!isMissing) don't flash the placeholder before the first snapshot arrives.
                    val unavailable = s?.state == "unavailable" || (!stream && s == null && ctx.store.isMissing(cam))
                    setCameraUnavailable(unavailable, s?.entityPicture)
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
        stateImage?.let { map ->
            val keys = map.keys()
            while (keys.hasNext()) {
                MediaSourceResolver.imageEntityId(MediaSourceResolver.extractImageUrl(map.opt(keys.next())))?.let { mediaEntities += it }
            }
        }
        mediaEntities.remove(entity)
        mediaEntities.remove(imageEntity)
        for (eid in mediaEntities) observe(eid) { updateVisuals() }
        updateVisuals()
    }

    internal fun stopFeed() {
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
            stateImage != null -> {
                val matched = MediaSourceResolver.extractImageUrl(stateImage.opt(entityState))
                if (matched != null) {
                    imageFallback = false
                    matched
                } else {
                    imageFallback = true
                    resolvedImage
                }
            }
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
                clearShownImage()
            }
        }
        applyFilter(stateObj, entityState, imageFallback)
    }

    private fun clearShownImage() {
        shownUrl = null
        rawBitmap = null
        renderedSource = null
        renderedFilterCss = null
        filteredBitmap?.recycle()
        filteredBitmap = null
        imageView.colorFilter = null
        imageView.setImageDrawable(null)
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
        val filterChanged = css != appliedFilterCss
        if (!filterChanged && rawBitmap === renderedSource) return
        if (filterChanged) {
            appliedFilterCss = css
            activeFilterSteps = CssFilter.steps(css)
            streamHost?.let { host ->
                val colorFilter = CssFilter.matrix(css)?.let { ColorMatrixColorFilter(it) }
                if (colorFilter != null) {
                    host.setLayerType(LAYER_TYPE_HARDWARE, Paint().apply { this.colorFilter = colorFilter })
                } else if (host.layerType != LAYER_TYPE_NONE) {
                    host.setLayerType(LAYER_TYPE_NONE, null)
                }
            }
        }
        renderBitmap()
    }

    private fun renderBitmap() {
        val src = rawBitmap
        if (src === renderedSource && appliedFilterCss == renderedFilterCss) return
        renderedSource = src
        renderedFilterCss = appliedFilterCss
        if (src == null) {
            filteredBitmap?.recycle()
            filteredBitmap = null
            imageView.colorFilter = null
            imageView.setImageDrawable(null)
            return
        }
        if (activeFilterSteps.size <= 1) {
            filteredBitmap?.recycle()
            filteredBitmap = null
            imageView.colorFilter = activeFilterSteps.singleOrNull()?.let { ColorMatrixColorFilter(it) }
            imageView.setImageBitmap(src)
        } else {
            val prev = filteredBitmap
            val out = CssFilter.applySteps(src, activeFilterSteps, reuse = prev)
            if (prev != null && prev !== out) prev.recycle()
            filteredBitmap = out
            imageView.colorFilter = null
            imageView.setImageBitmap(out)
        }
    }

    private fun loadImage(url: String) {
        if (url == loadingUrl) return
        val request = ++imageRequest
        if (url == shownUrl) {
            loadingUrl = null
            return
        }
        loadingUrl = url
        ctx.loadImage(url, this, dropped = { if (loadingUrl == url) loadingUrl = null }) { bmp ->
            if (request != imageRequest) return@loadImage
            loadingUrl = null
            if (bmp == null) {
                clearShownImage()
                return@loadImage
            }
            shownUrl = url
            showBitmap(bmp)
        }
    }

    private fun showBitmap(bmp: Bitmap) {
        if (!cameraUnavailable) placeholder?.visibility = GONE
        rawBitmap = bmp
        renderBitmap()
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
        val hostW = when {
            wMode == MeasureSpec.EXACTLY -> wSize
            // Without an explicit width, HA's `.ratio` div has position:absolute img -> 0 intrinsic width.
            aspectRatio != null -> 0
            natWidth > 0 -> {
                val natural = (natWidth * ctx.dp).roundToInt()
                if (wMode == MeasureSpec.AT_MOST) minOf(natural, wSize) else natural
            }
            else -> 0
        }
        val contentH = when {
            hostW <= 0 -> 0
            aspectRatio != null -> (hostW / aspectRatio).roundToInt().coerceAtLeast(1)
            natWidth > 0 && natHeight > 0 -> (hostW.toFloat() * natHeight / natWidth).roundToInt().coerceAtLeast(1)
            else -> (hostW * 9f / 16f).roundToInt().coerceAtLeast(1)
        }
        val cw = MeasureSpec.makeMeasureSpec(hostW, MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec(contentH, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
        val hostH = if (hMode == MeasureSpec.EXACTLY) hSize else contentH
        setMeasuredDimension(hostW, hostH)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        }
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowVisible = windowVisibility == VISIBLE
        followShown()
        if (feed != null) {
            viewTreeObserver.addOnScrollChangedListener(onScrolled)
            viewTreeObserver.addOnGlobalLayoutListener(onLaidOut)
            followOnScreen()
        } else if (shownUrl == null && loadingUrl == null) {
            updateVisuals()
        }
    }

    override fun onDetachedFromWindow() {
        if (feed != null) {
            viewTreeObserver.removeOnScrollChangedListener(onScrolled)
            viewTreeObserver.removeOnGlobalLayoutListener(onLaidOut)
        }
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

    private fun followOnScreen() {
        val f = feed ?: return
        if (!isAttachedToWindow) return
        val on = !isShown || width == 0 || height == 0 || getGlobalVisibleRect(visibleRect)
        runGuarded("camera") { f.setOnScreen(on) }
    }

    private fun followShown() {
        val f = feed ?: return
        if (cameraUnavailable) return
        runGuarded("camera") {
            if (isShown && windowVisible) {
                f.start()
                f.setActive(true)
            } else {
                f.setActive(false)
            }
        }
    }
}
