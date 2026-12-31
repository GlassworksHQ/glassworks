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
 * parsed there and drawn by MdSvg on the SVG worker. The main thread chooses the fonts and receives the bitmap.
 */
internal object DataImageLoader {
    /** The longest `data:` image read, the strict rule's `dataImage.maxChars` (DataImagesTest). */
    const val MAX_DATA_IMAGE_CHARS = 2 shl 20

    /** Rasterization entrypoint, swappable in tests to simulate a sized-draw failure falling back to [maxDim]. */
    internal var rasterizer: (MdSvg, Context, Int, IntArray?, PictureBox?) -> Bitmap? = ::rasterize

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
        needsFrontend: (String, String) -> Unit,
        done: (Bitmap?) -> Unit,
    ) {
        pool.execute {
            val decoded = runCatching { decode(uri, fullColor, maxDim, naturalSizeOut, box) }.getOrNull()
            if (decoded !is MdSvg) {
                main.post { done(decoded as? Bitmap) }
                return@execute
            }
            // Keep the URI out of the job, including one abandoned by the watchdog.
            val key = SvgFallback.inlineKey(uri)
            SvgFallback.reason(key)?.let { reason ->
                main.post { needsFrontend(key, reason); done(null) }
                return@execute
            }
            val fonts = runCatching { decoded.prepareFonts() }
            main.post {
                if (fonts.mapCatching { it(context) }.isFailure) {
                    done(null)
                    return@post
                }
                SvgPicture.drawInline({
                    val fallbackBox = box?.takeIf { it.maxPixels > 0 }?.copy(width = 0, height = 0)
                    val sized = box?.takeIf { it.width > 0 }?.let { runCatching { rasterizer(decoded, context, maxDim, null, it) }.getOrNull() }
                    sized ?: rasterizer(decoded, context, maxDim, null, fallbackBox)
                }, refused = { reason ->
                    main.post { needsFrontend(key, reason) }
                }) { bitmap ->
                    main.post {
                        if (bitmap != null && naturalSizeOut != null && naturalSizeOut.size >= 2) {
                            VitroImageCache.naturalSize(bitmap)?.let { (w, h) ->
                                naturalSizeOut[0] = w
                                naturalSizeOut[1] = h
                            }
                        }
                        done(bitmap)
                    }
                }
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
        val ratio = w0 / h0
        val (w, h) = SvgPicture.targetSize(ratio, maxDim, box)
        val port = if (box?.drawn(ratio) == null) h.toFloat() else w / ratio
        val bmp = svg.renderBitmap(context, w, h, port)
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

/** An SVG at the requested pixel size, without the natural-size metadata of a data image. */
internal fun MdSvg.renderBitmap(context: Context, width: Int, height: Int, viewportHeight: Float = height.toFloat()): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    if (viewportHeight != height.toFloat()) canvas.scale(1f, height / viewportHeight)
    this.draw(canvas, width.toFloat(), viewportHeight, context)
    return bitmap
}

/** A `data:` picture ([DataImageLoader]), counted and dropped across a sign-in change as a fetched one is. */
internal fun VitroCardContext.fetchDataImage(
    uri: String, fullColor: Boolean, maxDim: Int, box: PictureBox?,
    naturalSizeOut: IntArray? = null, kind: String = "data image", diagnosticLabel: String = uri,
    done: (LoadedPicture) -> Unit,
) {
    val load = ImageLoads.start(kind, diagnosticLabel)
    val generation = VitroImageCache.generation
    var requestedFrontend = false
    fun finish(bmp: Bitmap?) {
        try {
            val current = generation == VitroImageCache.generation
            val handedOff = requestedFrontend && scope.build.onFrontend()
            done(LoadedPicture(bmp?.takeIf { current }, refused = current && bmp == null && !handedOff))
        } finally {
            ImageLoads.end(load)
        }
    }
    DataImageLoader.load(uri, fullColor, ImagePool.forBox(box), main, context, maxDim, naturalSizeOut, box, needsFrontend = { key, reason ->
        requestedFrontend = true
        if (generation == VitroImageCache.generation && SvgFallback.record(key, reason)) session.svgNeedsFrontend(key, reason)
    }) { bmp ->
        // The session posts its routing decision. An entity picture can be absent from the config, leaving
        // the view native. In that case the card still needs its broken-picture indicator.
        if (requestedFrontend) main.post { finish(bmp) } else finish(bmp)
    }
}
