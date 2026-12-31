/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.TargetApi
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.View
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cardMoves
import dev.glassworks.platform.Platform
import kotlin.math.ceil
import kotlin.math.floor

/** Cooldown before releasing transient dial drag layers so repeated drags avoid FBO churn. */
internal const val DIAL_DRAG_COOLDOWN_MS = 2500L

/**
 * Bounded LRU pool for transient dial drag [RenderNode] caches. Caps total GPU memory across all active dial caches
 * and releases them immediately on Android memory trim notifications.
 */
internal object DialCachePool {
    internal interface Releasable {
        fun releaseFromPool()
    }

    internal const val MAX_TOTAL_BYTES = 4L * 1024 * 1024
    internal const val MAX_LAYER_SIDE = 1024

    private val entries = LinkedHashMap<Releasable, Long>(8, 0.75f, true)
    internal var usedBytes: Long = 0L
        private set

    fun claim(entry: Releasable, bytes: Long): Boolean {
        // A rejected expansion (e.g. adding the glow) leaves the recorded base live and trimmable.
        if (bytes <= 0L || bytes > MAX_TOTAL_BYTES) return false
        val prev = entries.remove(entry) ?: 0L
        usedBytes -= prev
        val it = entries.entries.iterator()
        while (usedBytes + bytes > MAX_TOTAL_BYTES && it.hasNext()) {
            val eldest = it.next()
            it.remove()
            usedBytes -= eldest.value
            eldest.key.releaseFromPool()
        }
        if (usedBytes + bytes > MAX_TOTAL_BYTES) return false
        entries[entry] = bytes
        usedBytes += bytes
        return true
    }

    fun release(entry: Releasable) {
        entries.remove(entry)?.let { usedBytes -= it }
    }

    fun trim() {
        if (entries.isEmpty()) return
        val all = entries.keys.toList()
        entries.clear()
        usedBytes = 0L
        for (entry in all) entry.releaseFromPool()
    }
}

/**
 * Reusable API 29+ hardware [RenderNode] compositing layer wrapper used by dial drag caches.
 * Kept non-inline inside a `@TargetApi(Q)` class so API 23–28 callers never reference [RenderNode].
 */
@TargetApi(Build.VERSION_CODES.Q)
internal class CachedLayer(name: String) {
    private val node = RenderNode(name).apply { setUseCompositingLayer(true, null) }

    val hasDisplayList: Boolean get() = node.hasDisplayList()

    fun record(l: Int, t: Int, r: Int, b: Int, draw: (Canvas) -> Unit): Boolean {
        val w = r - l
        val h = b - t
        if (w !in 1..DialCachePool.MAX_LAYER_SIDE || h !in 1..DialCachePool.MAX_LAYER_SIDE) return false
        node.setPosition(l, t, r, b)
        val c = node.beginRecording()
        try {
            if (l != 0 || t != 0) c.translate(-l.toFloat(), -t.toFloat())
            draw(c)
        } finally {
            node.endRecording()
        }
        return true
    }

    fun draw(canvas: Canvas) = canvas.drawRenderNode(node)

    fun release() {
        node.setUseCompositingLayer(false, null)
        node.discardDisplayList()
    }
}

/**
 * Caches a [ThermostatDialView]'s drag-invariant layers (base track + current dot, and radial glow + static info lines)
 * in API 29+ hardware [RenderNode] compositing layers while dragging, so each drag step only rasterizes the moving arc,
 * thumb, and target number instead of the full 270° track and dithered radial glow. Bounded by [DialCachePool] and
 * released after the drag cooldown, on hide/detach, or on memory trim.
 */
@TargetApi(Build.VERSION_CODES.Q)
internal class DialDragCache(private val onEvicted: () -> Unit) : DialCachePool.Releasable {
    private val baseLayer = CachedLayer("dial-base")
    private val overlayLayer = CachedLayer("dial-overlay")
    private var baseBytes = 0L
    private var overlayBytes = 0L

    private var bCx = Float.NaN
    private var bCy = Float.NaN
    private var bRad = Float.NaN
    private var bStroke = Float.NaN
    private var bTrack = 0
    private var bText = 0
    private var bCur = Double.NaN
    private var bMin = Double.NaN
    private var bMax = Double.NaN

    private var oW = -1
    private var oH = -1
    private var oCx = Float.NaN
    private var oCy = Float.NaN
    private var oSize = Float.NaN
    private var oTopOff = Float.NaN
    private var oTint: Int? = null
    private var oLabel: String? = null
    private var oLabelColor = 0
    private var oPrimary: DialInfo.Primary? = null
    private var oSmall: DialInfo.Small? = null
    private var oCur = Double.NaN
    private var oCurColor = 0
    private var oUnit: String? = null
    private var oState: String? = null
    private var oFlags = -1

    fun drawBase(
        canvas: Canvas, cx: Float, cy: Float, radius: Float, strokeW: Float,
        trackColor: Int, textColor: Int, cur: Double?, min: Double, max: Double,
        record: (Canvas) -> Unit,
    ) {
        val curVal = cur ?: Double.NaN
        val same = cx == bCx && cy == bCy && radius == bRad && strokeW == bStroke &&
            trackColor == bTrack && textColor == bText &&
            curVal.toBits() == bCur.toBits() && min == bMin && max == bMax
        if (!same || !baseLayer.hasDisplayList) {
            val pad = ceil(radius + strokeW / 2f).toInt() + 2
            val l = floor(cx - pad).toInt()
            val t = floor(cy - pad).toInt()
            val r = ceil(cx + pad).toInt()
            val b = ceil(cy + pad).toInt()
            val nextBytes = LayerPool.layerBytes(r - l, b - t)
            if (!DialCachePool.claim(this, nextBytes + overlayBytes) || !baseLayer.record(l, t, r, b, record)) {
                record(canvas)
                return
            }
            baseBytes = nextBytes
            bCx = cx
            bCy = cy
            bRad = radius
            bStroke = strokeW
            bTrack = trackColor
            bText = textColor
            bCur = curVal
            bMin = min
            bMax = max
        }
        baseLayer.draw(canvas)
    }

    fun drawOverlay(
        canvas: Canvas, width: Int, height: Int, cx: Float, cy: Float, boxSize: Float, topOffset: Float,
        tint: Int?, label: String, labelColor: Int, primary: DialInfo.Primary?, cur: Double?, curColor: Int,
        small: DialInfo.Small, unit: String, stateLabel: String, flags: Int,
        record: (Canvas) -> Unit,
    ) {
        val curVal = cur ?: Double.NaN
        val same = width == oW && height == oH && cx == oCx && cy == oCy && boxSize == oSize &&
            topOffset == oTopOff && tint == oTint && label == oLabel && labelColor == oLabelColor &&
            primary == oPrimary && small == oSmall && curVal.toBits() == oCur.toBits() && curColor == oCurColor &&
            unit == oUnit && stateLabel == oState && flags == oFlags
        if (!same || !overlayLayer.hasDisplayList) {
            val gr = if (tint != null) 0.6f * boxSize else 0f
            val l = if (gr > 0f) minOf(0, floor(cx - gr).toInt() - 1) else 0
            val t = if (gr > 0f) minOf(0, floor(cy - gr).toInt() - 1) else 0
            val r = if (gr > 0f) maxOf(width, ceil(cx + gr).toInt() + 1) else width
            val b = if (gr > 0f) maxOf(height, ceil(cy + gr).toInt() + 1) else height
            val nextBytes = LayerPool.layerBytes(r - l, b - t)
            if (!DialCachePool.claim(this, baseBytes + nextBytes) || !overlayLayer.record(l, t, r, b, record)) {
                record(canvas)
                return
            }
            overlayBytes = nextBytes
            oW = width
            oH = height
            oCx = cx
            oCy = cy
            oSize = boxSize
            oTopOff = topOffset
            oTint = tint
            oLabel = label
            oLabelColor = labelColor
            oPrimary = primary
            oSmall = small
            oCur = curVal
            oCurColor = curColor
            oUnit = unit
            oState = stateLabel
            oFlags = flags
        }
        overlayLayer.draw(canvas)
    }

    fun release() {
        DialCachePool.release(this)
        clearLayers()
    }

    override fun releaseFromPool() {
        clearLayers()
        onEvicted()
    }

    private fun clearLayers() {
        baseLayer.release()
        overlayLayer.release()
        baseBytes = 0L
        overlayBytes = 0L
        bCx = Float.NaN
        oCx = Float.NaN
    }
}

/**
 * Caches a [BrightnessDialView]'s static track and center icon on an API 29+ hardware [RenderNode] while dragging.
 * Keys on both the icon [Path] reference and [dev.glassworks.engine.vitro.ui.MdiIcons.pathRevision] so late-arriving
 * custom icons that populate an existing [Path] in place invalidate the cache immediately.
 */
@TargetApi(Build.VERSION_CODES.Q)
internal class LightDialStaticCache(private val onEvicted: () -> Unit) : DialCachePool.Releasable {
    private val layer = CachedLayer("light-dial-static")
    private var w = -1
    private var h = -1
    private var dims = false
    private var trackColor = 0
    private var iconColor = 0
    private var iconPath: Path? = null
    private var iconRevision = -1

    fun draw(
        canvas: Canvas, width: Int, height: Int, dims: Boolean, trackColor: Int, iconColor: Int,
        iconPath: Path, iconRevision: Int, record: (Canvas) -> Unit,
    ) {
        val same = width == w && height == h && dims == this.dims && trackColor == this.trackColor &&
            iconColor == this.iconColor && iconPath === this.iconPath && iconRevision == this.iconRevision
        if (!same || !layer.hasDisplayList) {
            val bytes = LayerPool.layerBytes(width, height)
            if (!DialCachePool.claim(this, bytes) || !layer.record(0, 0, width, height, record)) {
                record(canvas)
                return
            }
            w = width
            h = height
            this.dims = dims
            this.trackColor = trackColor
            this.iconColor = iconColor
            this.iconPath = iconPath
            this.iconRevision = iconRevision
        }
        layer.draw(canvas)
    }

    fun release() {
        DialCachePool.release(this)
        clearLayer()
    }

    override fun releaseFromPool() {
        clearLayer()
        onEvicted()
    }

    private fun clearLayer() {
        layer.release()
        w = -1
        iconPath = null
        iconRevision = -1
    }
}

/**
 * Coordinates drag-state lifecycle, cooldown release, hide/detach cleanup, and API-gated [DialDragCache] access for
 * [ThermostatDialView] so the dial view itself never references [RenderNode] on Android 6–9.
 */
internal class ThermostatDialCacheHost(private val view: View) {
    private var dragging = false
    private var cache: Any? = null
    private val releaseTask = Runnable { releaseCache() }

    fun setDragging(active: Boolean) {
        dragging = active
        view.removeCallbacks(releaseTask)
        if (!active) view.postDelayed(releaseTask, DIAL_DRAG_COOLDOWN_MS)
        cardMoves(view, active)
    }

    fun releaseCache() {
        val c = cache ?: return
        cache = null
        if (Platform.hasRenderNode) (c as DialDragCache).release()
        if (view.isAttachedToWindow) view.invalidate()
    }

    fun releaseAll() {
        dragging = false
        view.removeCallbacks(releaseTask)
        releaseCache()
        cardMoves(view, false)
    }

    fun isActive(canvas: Canvas): Boolean =
        (dragging || cache != null) && canvas.isHardwareAccelerated && Platform.hasRenderNode

    private fun acquire(): DialDragCache {
        val existing = cache as DialDragCache?
        if (existing != null) return existing
        val created = DialDragCache {
            cache = null
            if (view.isAttachedToWindow) view.invalidate()
        }
        cache = created
        return created
    }

    fun drawBase(
        canvas: Canvas, cx: Float, cy: Float, radius: Float, strokeW: Float,
        trackColor: Int, textColor: Int, cur: Double?, min: Double, max: Double,
        record: (Canvas) -> Unit,
    ) {
        if (!isActive(canvas)) {
            record(canvas)
            return
        }
        acquire().drawBase(canvas, cx, cy, radius, strokeW, trackColor, textColor, cur, min, max, record)
    }

    fun drawGlowAndInfo(
        canvas: Canvas, width: Int, height: Int, cx: Float, cy: Float, boxSize: Float,
        info: DialInfo, stateLabel: String, flags: Int,
        actionTint: Int?, label: String, labelColor: Int,
        primary: DialInfo.Primary?, cur: Double?, curColor: Int, small: DialInfo.Small,
    ) {
        if (!isActive(canvas)) {
            glow.draw(canvas, cx, cy, boxSize, actionTint)
            info.draw(canvas, label, labelColor, primary, cur, curColor, small)
            return
        }
        acquire().drawOverlay(
            canvas, width, height, cx, cy, boxSize, info.numberTopOffset,
            actionTint, label, labelColor, primary, cur, curColor, small, info.unit, stateLabel, flags,
        ) { c ->
            glow.draw(c, cx, cy, boxSize, actionTint)
            info.draw(c, label, labelColor, primary, cur, curColor, small, drawDynamic = false)
        }
        info.draw(canvas, label, labelColor, primary, cur, curColor, small, drawStatic = false)
    }

    private val glow = DialGlow()

    fun invalidateGlow() = glow.reset()
}

/** Cached radial glow behind a [ThermostatDialView]'s center text (`::after`, 120 % of the dial at 0.15 alpha). */
internal class DialGlow {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { style = Paint.Style.FILL }
    private var key = 0

    fun reset() {
        key = 0
    }

    fun draw(canvas: Canvas, cx: Float, cy: Float, boxSize: Float, tint: Int?) {
        val r = 0.6f * boxSize
        if (tint == null || Color.alpha(tint) == 0 || !(r > 0f)) return
        if (key != tint) {
            key = tint
            paint.shader = RadialGradient(cx, cy, r, inkOpacity(tint, 0.15f), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, r, paint)
    }
}

/** Per-domain/device-class cache for [HaStateColor.of] lookups on [ThermostatDialView], avoiding string allocations per draw. */
internal class DialModeColorCache {
    private val map = HashMap<String, Int?>()
    private var lastDomain: String? = null
    private var lastDeviceClass: String? = null

    fun clear() = map.clear()

    fun get(ctx: VitroCardContext, domain: String, deviceClass: String?, mode: String, active: Boolean): Int? {
        if (domain !== lastDomain || deviceClass != lastDeviceClass) {
            map.clear()
            lastDomain = domain
            lastDeviceClass = deviceClass
        }
        return map.getOrPut(mode) { HaStateColor.of(ctx, domain, deviceClass, mode, active) }
    }
}

/**
 * Coordinates drag-state lifecycle, cooldown release, hide/detach cleanup, transformed icon caching, and API-gated
 * [LightDialStaticCache] access for [BrightnessDialView] without referencing [RenderNode] on Android 6–9.
 */
internal class LightDialCacheHost(private val view: View) {
    private var moving = false
    private var cache: Any? = null
    private val releaseTask = Runnable { releaseCache() }
    private val iconMatrix = Matrix()
    private val iconPath = Path()
    private val iconBounds = RectF()
    private var iconSrc: Path? = null
    private var iconRev = -1
    private var iconW = -1
    private var iconH = -1

    fun setMoving(active: Boolean) {
        if (moving == active) return
        moving = active
        view.removeCallbacks(releaseTask)
        if (!active) view.postDelayed(releaseTask, DIAL_DRAG_COOLDOWN_MS)
        cardMoves(view, active)
    }

    fun releaseCache() {
        val c = cache ?: return
        cache = null
        if (Platform.hasRenderNode) (c as LightDialStaticCache).release()
        if (view.isAttachedToWindow) view.invalidate()
    }

    fun releaseAll() {
        setMoving(false)
        view.removeCallbacks(releaseTask)
        releaseCache()
    }

    /** Returns [basePath] scaled and centered in the dial box, refreshing when path, revision, or size changes. */
    fun placedIcon(basePath: Path, revision: Int, width: Int, height: Int, size: Float, cx: Float, cy: Float): Path {
        if (basePath !== iconSrc || revision != iconRev || width != iconW || height != iconH) {
            val scale = (118f / 200f) * size / 24f
            iconMatrix.reset()
            iconMatrix.setScale(scale, scale)
            iconMatrix.postTranslate(cx - 12f * scale, cy - 12f * scale)
            iconPath.set(basePath)
            iconPath.transform(iconMatrix)
            iconPath.computeBounds(iconBounds, true)
            iconSrc = basePath
            iconRev = revision
            iconW = width
            iconH = height
        }
        return iconPath
    }

    // Only merge the icon into the track when it cannot overlap the moving arc or thumb.
    fun canComposite(canvas: Canvas, cx: Float, cy: Float, innerRadius: Float): Boolean {
        if (!(moving || cache != null) || !canvas.isHardwareAccelerated || !Platform.hasRenderNode) return false
        val dx = maxOf(cx - iconBounds.left, iconBounds.right - cx)
        val dy = maxOf(cy - iconBounds.top, iconBounds.bottom - cy)
        return dx * dx + dy * dy < innerRadius * innerRadius
    }

    fun drawStatic(
        canvas: Canvas, width: Int, height: Int, dims: Boolean, trackColor: Int, iconColor: Int,
        iconPath: Path, iconRevision: Int, record: (Canvas) -> Unit,
    ) {
        val layer = (cache as LightDialStaticCache?) ?: LightDialStaticCache {
            cache = null
            if (view.isAttachedToWindow) view.invalidate()
        }.also { cache = it }
        layer.draw(canvas, width, height, dims, trackColor, iconColor, iconPath, iconRevision, record)
    }
}
