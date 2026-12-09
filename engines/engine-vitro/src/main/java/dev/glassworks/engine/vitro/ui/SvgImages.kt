/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG

/**
 * SPIKE (#1804): an SVG picture drawn with AndroidSVG (Apache-2.0), and the scan a runtime fallback would use: what
 * AndroidSVG can't draw (filters, foreignObject, SMIL animation, scripts, external references), found in the text.
 */
internal object SvgImages {
    /** Whether [bytes] starts as an SVG document (after an XML prolog, comments or a doctype). */
    fun looksLikeSvg(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1).lowercase()
        return "<svg" in head
    }

    private val UNSUPPORTED = listOf(
        "filter" to Regex("""<filter\b|\bfilter\s*=\s*["']url|\bfilter\s*:\s*(?!none)"""),
        "foreignObject" to Regex("""<foreignObject\b""", RegexOption.IGNORE_CASE),
        "animation" to Regex("""<(animate|animateTransform|animateMotion|animateColor|set)\b|@keyframes|\banimation\s*:"""),
        "script" to Regex("""<script\b|\bon(load|click|mouseover)\s*="""),
        "external reference" to Regex("""(?:xlink:)?href\s*=\s*["'](?!#|data:)|url\(\s*["']?(?!#|data:)|@import"""),
    )

    /** What in [svg] AndroidSVG doesn't draw as a browser does: the runtime fallback's reasons. Empty: draw it. */
    fun unsupported(svg: String): List<String> = UNSUPPORTED.filter { (_, re) -> re.containsMatchIn(svg) }.map { it.first }

    /**
     * [bytes] drawn as the browser's `img` would show it at full width: its intrinsic shape (width and height, else its
     * viewBox, else the replaced element's 300 x 150), [maxDim] px on its long edge. Null when it isn't an SVG.
     */
    /** The last [render]'s cost, for the spike's measurements: parse and draw time, and the heap the parse took. */
    @Volatile var lastCost: String = ""

    fun render(bytes: ByteArray, maxDim: Int): Bitmap? = runCatching {
        val rt = Runtime.getRuntime()
        System.gc()
        val heap0 = rt.totalMemory() - rt.freeMemory()
        val t0 = android.os.SystemClock.elapsedRealtimeNanos()
        val svg = SVG.getFromString(String(bytes, Charsets.UTF_8))
        val t1 = android.os.SystemClock.elapsedRealtimeNanos()
        val heapParsed = rt.totalMemory() - rt.freeMemory() - heap0
        val w = svg.documentWidth
        val h = svg.documentHeight
        val vb = svg.documentViewBox
        val ratio = when {
            w > 0 && h > 0 -> w / h
            vb != null && vb.width() > 0 && vb.height() > 0 -> vb.width() / vb.height()
            else -> 2f
        }
        if (vb == null && w > 0 && h > 0) svg.setDocumentViewBox(0f, 0f, w, h)
        // Drawn to the bitmap's size, as the img scales it: the root's own width and height would pin it at that size.
        svg.setDocumentWidth("100%")
        svg.setDocumentHeight("100%")
        val bw = if (ratio >= 1f) maxDim else (maxDim * ratio).toInt().coerceAtLeast(1)
        val bh = if (ratio >= 1f) (maxDim / ratio).toInt().coerceAtLeast(1) else maxDim
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        svg.renderToCanvas(Canvas(bmp), RenderOptions.create().viewPort(0f, 0f, bw.toFloat(), bh.toFloat()))
        val t2 = android.os.SystemClock.elapsedRealtimeNanos()
        lastCost = "parse ${(t1 - t0) / 1_000_000} ms, draw ${(t2 - t1) / 1_000_000} ms, parsed heap ${heapParsed / 1024} KiB, bitmap ${bmp.byteCount / 1024} KiB"
        bmp
    }.getOrNull()
}
