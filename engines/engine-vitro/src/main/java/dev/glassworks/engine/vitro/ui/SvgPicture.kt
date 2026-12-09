/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG

/**
 * An SVG picture by URL (a picture card's `image`, an entities card's picture header), drawn with AndroidSVG
 * (Apache-2.0) as HA's `img` shows it, when it uses only what AndroidSVG draws as a browser does (#1804). [unsupported]
 * names what it doesn't: such a picture's view goes to HA's frontend ([dev.glassworks.engine.vitro.compat.SvgFallback]).
 *
 * The scan's list is the #1804 spike's: AndroidSVG draws no filter, no foreignObject, no animation (its first frame
 * only) and no script, fetches nothing, drops a `<style>` rule whose selector qualifies an element type (`g.bars rect`;
 * `.bars rect` and `.room.on` apply), ignores geometry set in CSS (SVG 2's `height:`), and draws no letter or word
 * spacing. On the spike's 13 SVGs it flagged exactly the 5 that differed from HA's.
 */
internal object SvgPicture {
    /** The largest SVG drawn natively: a 1.2 MB floor plan took about a second to parse and draw on the emulator. */
    const val MAX_SVG_BYTES = 2 shl 20

    /** Whether [bytes] (its first [length]) starts as an SVG document, after an XML prolog, comments or a doctype. */
    fun looksLikeSvg(bytes: ByteArray, length: Int = bytes.size): Boolean {
        val head = String(bytes, 0, minOf(length, 4096), Charsets.ISO_8859_1)
        return Regex("""<svg[\s>/]""", RegexOption.IGNORE_CASE).containsMatchIn(head)
    }

    private val STYLE_SHEET = Regex("""<style\b[^>]*>(.*?)</style>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val CSS_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
    private val SELECTORS = Regex("""([^{}]+)\{""")
    private val TYPE_QUALIFIED = Regex("""(?:^|[\s,>+~])[a-zA-Z][\w-]*[.#:\[]""")
    private val CSS_GEOMETRY = Regex("""(?:^|[;{\s])(?:x|y|width|height|r|rx|ry|cx|cy|d)\s*:""")

    private val MARKUP = listOf(
        "a filter" to Regex("""<filter\b|\bfilter\s*=\s*["']\s*url|\bfilter\s*:(?!\s*none\b)"""),
        "a foreignObject" to Regex("""<foreignObject\b""", RegexOption.IGNORE_CASE),
        "animation" to Regex("""<(?:animate|animateTransform|animateMotion|animateColor|set)\b|@keyframes|\banimation(?:-name)?\s*:"""),
        "a script" to Regex("""<script\b|\son[a-z]+\s*="""),
        "an external reference" to Regex("""(?:xlink:)?href\s*=\s*["']\s*(?!#|data:)|url\(\s*["']?\s*(?!#|data:)|@import\b"""),
        "letter or word spacing" to Regex("""\b(?:letter|word)-spacing\b"""),
    )

    /** What in [svg] AndroidSVG doesn't draw as a browser does, worded for the fallback's reason, or null: draw it. */
    fun unsupported(svg: String): String? {
        MARKUP.firstOrNull { (_, re) -> re.containsMatchIn(svg) }?.let { return it.first }
        val sheets = STYLE_SHEET.findAll(svg).joinToString("\n") { it.groupValues[1] }
            .replace("<![CDATA[", " ").replace("]]>", " ").replace(CSS_COMMENT, " ")
        if (sheets.isBlank()) return null
        if (SELECTORS.findAll(sheets).any { TYPE_QUALIFIED.containsMatchIn(it.groupValues[1].trim()) }) {
            return "a style rule on an element type with a class or state (`g.bars rect`)"
        }
        if (CSS_GEOMETRY.containsMatchIn(sheets)) return "geometry set in CSS"
        return null
    }

    /**
     * The picture at [url] whose body (its first [length] bytes of [total]) the bitmap decoder couldn't read: drawn when
     * it's an SVG AndroidSVG draws as a browser does; when it's one it doesn't (or one past [MAX_SVG_BYTES], or one it
     * can't read), recorded ([dev.glassworks.engine.vitro.compat.SvgFallback]) and [needsFrontend] told once, so its
     * view goes to HA's frontend, and null. Null too when it isn't an SVG. The loader's pool thread.
     */
    fun picture(url: String, bytes: ByteArray, length: Int, total: Long, maxDim: Int, needsFrontend: (String, String) -> Unit): Bitmap? {
        if (!looksLikeSvg(bytes, length)) return null
        val why = when {
            total > MAX_SVG_BYTES -> "more than ${MAX_SVG_BYTES shr 20} MB of markup"
            else -> unsupported(String(bytes, 0, length, Charsets.UTF_8))
        }
        val drawn = if (why == null) render(bytes, length, maxDim) else null
        if (drawn != null) return drawn
        val reason = why ?: "markup AndroidSVG can't read"
        if (dev.glassworks.engine.vitro.compat.SvgFallback.record(url, reason)) needsFrontend(url, reason)
        return null
    }

    /**
     * [bytes] (its first [length]) drawn as HA's `img` shows it at full width: at its own shape (its width and height,
     * else its viewBox's, else the replaced element's 2:1), [maxDim] px on its long edge, scaled to that size whatever
     * size the root names. Null when AndroidSVG can't parse it.
     */
    fun render(bytes: ByteArray, length: Int, maxDim: Int): Bitmap? = runCatching {
        val svg = SVG.getFromString(String(bytes, 0, length, Charsets.UTF_8))
        val w = svg.documentWidth
        val h = svg.documentHeight
        val vb = svg.documentViewBox
        val ratio = when {
            w > 0 && h > 0 -> w / h
            vb != null && vb.width() > 0 && vb.height() > 0 -> vb.width() / vb.height()
            else -> 2f
        }
        // Without a viewBox, its own width and height are what scales; with neither, its user units as they are.
        if (vb == null && w > 0 && h > 0) svg.setDocumentViewBox(0f, 0f, w, h)
        svg.setDocumentWidth("100%")
        svg.setDocumentHeight("100%")
        val bw = if (ratio >= 1f) maxDim else (maxDim * ratio).toInt().coerceAtLeast(1)
        val bh = if (ratio >= 1f) (maxDim / ratio).toInt().coerceAtLeast(1) else maxDim
        Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also {
            svg.renderToCanvas(Canvas(it), RenderOptions.create().viewPort(0f, 0f, bw.toFloat(), bh.toFloat()))
        }
    }.getOrNull()
}
