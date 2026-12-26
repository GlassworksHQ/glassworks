/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import dev.glassworks.engine.vitro.cards.MdSvg
import dev.glassworks.engine.vitro.compat.DataImages
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.max

/**
 * A `data:` picture (#1603), as a browser loads one, for [VitroCardContext.loadImage]: a raster decoded off the main
 * thread and capped as a fetched picture is ([MAX_DATA_IMAGE_CHARS], [VitroCardContext.MAX_IMAGE_DIM]), or an SVG
 * parsed there and drawn by MdSvg on the main thread (its fonts are the main thread's), [VitroCardContext.MAX_IMAGE_DIM]
 * px on its long side. No request is made.
 */
internal object DataImageLoader {
    /** The longest `data:` image read, the strict rule's `dataImage.maxChars` (DataImagesTest). */
    const val MAX_DATA_IMAGE_CHARS = 2 shl 20

    /** Decodes [uri] on [pool] and delivers the bitmap on [main], or null when it doesn't decode. */
    fun load(
        uri: String,
        fullColor: Boolean,
        pool: Executor,
        main: Handler,
        context: Context,
        maxDim: Int = VitroCardContext.MAX_IMAGE_DIM,
        naturalSizeOut: IntArray? = null,
        box: PictureBox? = null,
        done: (Bitmap?) -> Unit,
    ) {
        pool.execute {
            val decoded = runCatching { decode(uri, fullColor, maxDim, naturalSizeOut, box) }.getOrNull()
            main.post {
                val bmp = when (decoded) {
                    is Bitmap -> decoded
                    is MdSvg -> runCatching { rasterize(decoded, context, maxDim, naturalSizeOut, box) }.getOrNull()
                        ?: box?.let { runCatching { rasterize(decoded, context, maxDim, naturalSizeOut) }.getOrNull() }
                    else -> null
                }
                done(bmp)
            }
        }
    }

    /** A `data:` image's raster [Bitmap] or parsed SVG; null when it's too long or doesn't decode. */
    fun decode(
        rawUri: String,
        fullColor: Boolean,
        maxDim: Int = VitroCardContext.MAX_IMAGE_DIM,
        naturalSizeOut: IntArray? = null,
        box: PictureBox? = null,
    ): Any? {
        if (rawUri.length > MAX_DATA_IMAGE_CHARS) return null
        val uri = DataImages.urlOf(rawUri)
        val head = uri.substringBefore(',', "").lowercase(Locale.ROOT)
        if (head.startsWith("data:image/svg+xml")) return MdSvg.fromDataUri(uri)
        if (!head.endsWith(";base64")) return null
        val bytes = DataImages.decodeBase64(uri.substringAfter(',')) ?: return null
        return ImageBody.decodeBytes(bytes, fullColor, maxDim = maxDim, naturalSizeOut = naturalSizeOut, box = box)
    }

    /** [svg] drawn into a bitmap of its own shape, [maxDim] px on its long side (as vectors), or at the size [box] shows it at. */
    fun rasterize(
        svg: MdSvg,
        context: Context,
        maxDim: Int = VitroCardContext.MAX_IMAGE_DIM,
        naturalSizeOut: IntArray? = null,
        box: PictureBox? = null,
    ): Bitmap? {
        val iw = svg.intrinsicWidth
        val ih = svg.intrinsicHeight
        val w0 = iw ?: ih?.let { it * svg.ratio } ?: svg.viewBox.width()
        val h0 = ih ?: iw?.let { it / svg.ratio } ?: svg.viewBox.height()
        if (!(w0 > 0f && h0 > 0f && w0.isFinite() && h0.isFinite())) return null
        val scale = maxDim / max(w0, h0)
        val at = box?.drawn(w0 / h0)
        val w = at?.first ?: Math.round(w0 * scale).coerceIn(1, maxDim)
        val h = at?.second ?: Math.round(h0 * scale).coerceIn(1, maxDim)
        val port = if (at == null) h.toFloat() else w * h0 / w0
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        svg.draw(Canvas(bmp).apply { scale(1f, h / port) }, w.toFloat(), port, context)
        // CSS Images 3 §5.3.1: explicit width/height attributes give the intrinsic size; viewBox-only defaults to 300px wide.
        val natW = Math.round(iw ?: ih?.let { it * svg.ratio } ?: 300f).coerceAtLeast(1)
        val natH = Math.round(ih ?: iw?.let { it / svg.ratio } ?: (300f / svg.ratio)).coerceAtLeast(1)
        if (naturalSizeOut != null && naturalSizeOut.size >= 2) {
            naturalSizeOut[0] = natW
            naturalSizeOut[1] = natH
        }
        PictureColors.lookThrough(bmp)
        VitroImageCache.recordDrawn(bmp, w0 / h0)
        VitroImageCache.recordNaturalSize(bmp, natW, natH)
        return bmp
    }
}

/** A `data:` picture ([DataImageLoader]), counted and dropped across a sign-in change as a fetched one is. */
internal fun VitroCardContext.fetchDataImage(uri: String, fullColor: Boolean, maxDim: Int, box: PictureBox?, done: (LoadedPicture) -> Unit) {
    val load = ImageLoads.start("data image", uri)
    val generation = VitroImageCache.generation
    DataImageLoader.load(uri, fullColor, ImagePool.forBox(box), main, context, maxDim, box = box) { bmp ->
        try { (generation == VitroImageCache.generation).let { done(LoadedPicture(bmp?.takeIf { _ -> it }, refused = it && bmp == null)) } } finally { ImageLoads.end(load) }
    }
}
