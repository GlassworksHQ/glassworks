/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import dev.glassworks.engine.vitro.cards.HaBrandPictures
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SnapshotFetch
import dev.glassworks.engine.vitro.ui.SvgFallback
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.net.URI

/**
 * ha-media-browser-thumbnail's pictures for the rows on screen, [AT_ONCE] at a time as its queue has them: a camera's or a
 * photo folder's can take Home Assistant long to make. Its queue has four, but a dashboard's own pictures share these threads. A
 * row that scrolls away gives up its place, and the page takes those on their way with it. They're read at the size
 * they're drawn and shared with every other card's through the 12 MiB image cache.
 */
internal class MediaPictures(private val ctx: VitroCardContext, private val brandsChanged: () -> Unit) {
    private val waiting = LinkedHashSet<MediaPicture>()
    private val loading = LinkedHashSet<SnapshotFetch>()
    private var brands: HaBrandPictures? = null

    fun ask(view: MediaPicture) {
        waiting.add(view)
        next()
    }

    fun drop(view: MediaPicture) {
        waiting.remove(view)
    }

    private fun next() {
        while (loading.size < AT_ONCE) {
            val view = waiting.firstOrNull() ?: return
            waiting.remove(view)
            val url = view.url ?: continue
            val brand = brandOf(url)
            val address = if (brand == null) url else brands().address(brand) ?: continue
            val load = SnapshotFetch().also(loading::add)
            val box = PictureBox(view.width, view.height, view.fills, VitroCardContext.MAX_IMAGE_DIM, small = true)
            ctx.loadThumbnail(address, public = brand != null, box, load) { bitmap ->
                loading.remove(load)
                if (bitmap == null && ctx.absoluteUrl(address)?.let(SvgFallback::reason) != null) view.undrawn(url) else view.show(url, bitmap)
                next()
            }
        }
    }

    /** Its addresses need a token of their own. Until it's here, a picture waits for [brandsChanged]. */
    private fun brands() = brands ?: HaBrandPictures(ctx, brandsChanged).also {
        brands = it
        it.start()
    }

    fun close() {
        waiting.clear()
        loading.forEach { it.cancel() }
        brands?.close()
        brands = null
    }

    companion object {
        const val AT_ONCE = 2

        /** `isBrandUrl` and `extractDomainFromBrandUrl`: HA asks for the integration's icon in the page's own colors instead. */
        fun brandOf(url: String): String? = runCatching {
            val old = url.startsWith("https://brands.home-assistant.io/")
            val path = URI(url).path.orEmpty()
            if (old || path.startsWith("/api/brands/")) path.split('/').getOrNull(if (old) 2 else 4).orEmpty() else null
        }.getOrNull()
    }
}

/** One thumbnail. It has no name of its own: the row it's in says the title. */
internal class MediaPicture(private val ctx: VitroCardContext, private val pictures: MediaPictures) : View(ctx.context) {
    var url: String? = null
        private set

    /** `background-size: cover`; an app's or a folder's picture is shown whole (`contain`), an integration's at 40 %. */
    var fills = true
        private set
    private var brand = false

    /** Its own corners, CSS px. */
    var corners = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    private var bitmap: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val to = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(url: String?, fills: Boolean) {
        visibility = if (url == null) GONE else VISIBLE
        if (this.url == url && this.fills == fills) return ask()
        pictures.drop(this)
        this.url = url
        this.fills = fills
        brand = url != null && MediaPictures.brandOf(url) != null
        bitmap = null
        shader = null
        shaderOf = null
        invalidate()
        ask()
    }

    /** Shows what stands in for an SVG only a browser draws. */
    var standIn: () -> Unit = {}

    fun undrawn(url: String) {
        if (this.url == url) standIn()
    }

    fun show(url: String, bitmap: Bitmap?) {
        if (this.url != url || bitmap == null) return
        this.bitmap = bitmap
        // `image-rendering: pixelated` for one of at most 16 px.
        paint.isFilterBitmap = brand || bitmap.width > SMALL
        invalidate()
    }

    private fun ask() {
        if (url != null && bitmap == null && width > 0 && isAttachedToWindow) pictures.ask(this)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        ask()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ask()
    }

    override fun onDetachedFromWindow() {
        pictures.drop(this)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val shown = bitmap?.takeUnless { it.isRecycled } ?: return
        val across = width.toFloat() / shown.width
        val down = height.toFloat() / shown.height
        val scale = if (brand) across * BRAND else if (fills) maxOf(across, down) else minOf(across, down)
        val w = shown.width * scale / 2
        val h = shown.height * scale / 2
        to.set(width / 2f - w, height / 2f - h, width / 2f + w, height / 2f + h)
        canvas.save()
        canvas.clipRect(0, 0, width, height)
        if (corners == 0f) canvas.drawBitmap(shown, null, to, paint) else drawRounded(canvas, shown)
        canvas.restore()
    }

    /** Filled with the picture: a rounded clip for every row would make a list slow to scroll on a panel. */
    private fun drawRounded(canvas: Canvas, shown: Bitmap) {
        val fill = shader?.takeIf { shaderOf === shown } ?: BitmapShader(shown, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
            shader = it
            shaderOf = shown
        }
        place.setScale(to.width() / shown.width, to.height() / shown.height)
        place.postTranslate(to.left, to.top)
        fill.setLocalMatrix(place)
        paint.shader = fill
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        box.intersect(to)
        // A picture that leaves room at its sides has none of the box's corners to round.
        val r = if (box.width() < width || box.height() < height) 0f else corners * ctx.dp
        canvas.drawRoundRect(box, r, r, paint)
        paint.shader = null
    }

    private var shader: BitmapShader? = null
    private var shaderOf: Bitmap? = null
    private val place = Matrix()
    private val box = RectF()

    private companion object {
        const val SMALL = 16
        const val BRAND = .4f
    }
}
