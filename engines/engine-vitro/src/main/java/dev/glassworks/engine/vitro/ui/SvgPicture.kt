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
 * names what it doesn't: such a picture's view goes to HA's frontend ([SvgFallback]).
 *
 * The scan's list is the #1804 spike's: AndroidSVG draws no filter, no foreignObject, no animation (its first frame
 * only) and no script, fetches nothing, drops a `<style>` rule whose selector qualifies an element type (`g.bars rect`;
 * `.bars rect` and `.room.on` apply), ignores geometry set in CSS (SVG 2's `height:`), and draws no letter or word
 * spacing. On the spike's 13 SVGs it flagged exactly the 5 that differed from HA's. An entity declaration goes too
 * (#1811 review): AndroidSVG expands it with the platform's parser, whose Expat has no expansion limit on Android 6 and
 * 10, and its text could hide markup from the scan.
 */
internal object SvgPicture {
    /** The largest SVG drawn natively: a 1.2 MB floor plan took about a second to parse and draw on the emulator. */
    const val MAX_SVG_BYTES = 2 shl 20

    /** CSS's default object size, the img's size for an SVG with neither a width, a height nor a viewBox. */
    private const val DEFAULT_WIDTH = 300f
    private const val DEFAULT_HEIGHT = 150f

    /** An XML declaration's encoding, read from the start of the markup (after a UTF-8 byte order mark). */
    private val DECLARED_ENCODING = Regex("""^(?:\u00EF\u00BB\u00BF)?\s*<\?xml[^>]{0,200}?encoding\s*=\s*["']([^"']{1,40})["']""")

    /** How many elements an SVG's `<use>`s may draw ([SvgScan.useReach]): a floor plan's furniture is a few thousand. */
    const val MAX_USE_REACH = 20_000L

    /** How many SVG pictures may wait to be drawn on the SVG thread; past it, one goes to HA's frontend (#1811 review). */
    const val MAX_SVG_QUEUE = 16

    /** Whether [bytes] (its first [length]) starts as an SVG document, after an XML prolog, comments or a doctype. */
    fun looksLikeSvg(bytes: ByteArray, length: Int = bytes.size): Boolean =
        SvgScan.rootTag(String(bytes, 0, minOf(length, 4096), Charsets.ISO_8859_1)) != null

    /**
     * The encoding [bytes] declares when it isn't UTF-8 (or ASCII, its subset) and the markup holds a character that
     * reads differently in it (a byte of 0x80 or more): Vitro reads the markup as UTF-8, so such text would draw wrong
     * (CodeRabbit on #1811). A plain-ASCII file declared ISO-8859-1 (SVG Repo's icons, Illustrator 19's exports) reads
     * the same either way and stays native (#1811 review). A UTF-16 byte order mark counts as one.
     */
    private fun otherEncoding(bytes: ByteArray, length: Int): String? {
        if (length >= 2 && ((bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) || (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()))) return "UTF-16"
        val head = String(bytes, 0, minOf(length, 256), Charsets.ISO_8859_1)
        val declared = DECLARED_ENCODING.find(head)?.groupValues?.get(1) ?: return null
        if (declared.lowercase() in setOf("utf-8", "utf8", "us-ascii", "ascii")) return null
        // A UTF-8 byte order mark (EF BB BF) is the only high byte that may lead an ASCII file.
        val from = if (length >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        for (k in from until length) if (bytes[k].toInt() and 0x80 != 0) return declared
        return null
    }

    /**
     * Whether the picture at [url] was served as an SVG ([contentType] `image/svg+xml`, or a path ending `.svg` or
     * `.svgz`): one that [looksLikeSvg] or AndroidSVG then rejects goes to HA's frontend, never a blank picture.
     */
    fun declaredSvg(url: String, contentType: String?): Boolean {
        if (contentType?.contains("svg", ignoreCase = true) == true) return true
        val path = ImageBody.browserUrl(url).substringBefore('#').substringBefore('?').lowercase()
        return path.endsWith(".svg") || path.endsWith(".svgz")
    }

    private val TYPE_QUALIFIED = Regex("""(?:^|[\s,>+~])[a-zA-Z][\w-]*[.#:\[]""")
    private val CSS_GEOMETRY = Regex("""(?:^|[;{\s])(?:x|y|width|height|r|rx|ry|cx|cy|d)\s*:""")

    private val MARKUP = listOf(
        "an entity declaration" to Regex("""<!ENTITY\b"""),
        "a filter" to Regex("""<filter\b|\bfilter\s*=\s*["']\s*url|\bfilter\s*:(?!\s*none\b)"""),
        "a foreignObject" to Regex("""<foreignObject\b""", RegexOption.IGNORE_CASE),
        "animation" to Regex("""<(?:animate|animateTransform|animateMotion|animateColor|set)\b|@keyframes|\banimation(?:-name)?\s*:"""),
        "a script" to Regex("""<script\b|\son[a-z]+\s*="""),
        "an external reference" to Regex("""(?:xlink:)?href\s*=\s*["'](?!\s*(?:#|data:))|url\((?!\s*["']?\s*(?:#|data:))|@import\b"""),
        "letter or word spacing" to Regex("""\b(?:letter|word)-spacing\b"""),
    )

    /**
     * The selectors of [sheet]: the text before each `{` back to the last `{`, `}` or `;`, in one pass over it (#1811
     * review: a regex over the rules went quadratic inside a long body, a 300 KB font in a data: URL took minutes).
     */
    private fun selectors(sheet: String): Sequence<String> = sequence {
        var start = 0
        for (i in sheet.indices) {
            when (sheet[i]) {
                '{' -> {
                    yield(sheet.substring(start, i).trim())
                    start = i + 1
                }
                '}', ';' -> start = i + 1
            }
        }
    }

    /** What in [svg] AndroidSVG doesn't draw as a browser does, worded for the fallback's reason, or null: draw it. */
    fun unsupported(svg: String): String? {
        MARKUP.firstOrNull { (_, re) -> re.containsMatchIn(svg) }?.let { return it.first }
        // `<use>`s that draw past the cap (a fan-out, a loop) would hold the SVG thread for good (#1811 review).
        if (SvgScan.useReach(svg, MAX_USE_REACH) >= MAX_USE_REACH) return "more than $MAX_USE_REACH elements drawn by <use>"
        // Inline styles: geometry there is CSS geometry as in a sheet (CodeRabbit on #1811). One pass over the attributes.
        val root = SvgScan.rootTag(svg)
        if (SvgScan.styleAttributes(svg).any { (at, value) -> (root == null || at !in root) && CSS_GEOMETRY.containsMatchIn(value) }) {
            return "geometry set in CSS"
        }
        val sheets = SvgScan.withoutComments(SvgScan.sheets(svg).replace("<![CDATA[", " ").replace("]]>", " "))
        if (sheets.isBlank()) return null
        if (selectors(sheets).any { TYPE_QUALIFIED.containsMatchIn(it) }) {
            return "a style rule on an element type with a class or state (`g.bars rect`)"
        }
        if (CSS_GEOMETRY.containsMatchIn(sheets)) return "geometry set in CSS"
        return null
    }

    const val DRAW_TIMEOUT_MS = 5_000L
    @Volatile internal var drawTimeoutMs = DRAW_TIMEOUT_MS

    /** Tests: run as each SVG is drawn, on the SVG thread. */
    @Volatile internal var beforeRenderForTests: (() -> Unit)? = null

    /**
     * The picture at [url] whose body (its first [length] bytes of [total]) the bitmap decoder couldn't read, looked at
     * on the loader's thread: when it's an SVG AndroidSVG draws as a browser does, the job that draws it, for the SVG
     * thread (#1811: drawing a big plan takes a second or more, and the loader's threads keep fetching bitmaps
     * meanwhile). When it's one it doesn't (or one past [MAX_SVG_BYTES], or one [declared] an SVG that isn't seen as
     * one), recorded ([SvgFallback]) and [needsFrontend] told once, so its view goes to HA's frontend, and null; the
     * job does the same for one AndroidSVG can't read. Null too when it's no SVG at all.
     */
    fun prepare(
        url: String, bytes: ByteArray, length: Int, total: Long, maxDim: Int, declared: Boolean,
        needsFrontend: (String, String) -> Unit,
    ): (() -> Bitmap?)? {
        val seen = looksLikeSvg(bytes, length)
        if (!seen && !declared) return null
        val encoding = otherEncoding(bytes, length)
        val why = when {
            total > MAX_SVG_BYTES -> "more than ${MAX_SVG_BYTES shr 20} MB of markup"
            !seen -> "markup Vitro doesn't read as an SVG"
            encoding != null -> "a text encoding other than UTF-8 ($encoding)"
            else -> unsupported(String(bytes, 0, length, Charsets.UTF_8))
        }
        if (why != null) {
            fallBack(url, why, needsFrontend)
            return null
        }
        val markup = bytes.copyOf(length)
        return {
            render(markup, markup.size, maxDim) ?: null.also { fallBack(url, "markup AndroidSVG can't read", needsFrontend) }
        }
    }

    /**
     * SVG pictures are drawn here, one at a time (#1811), so a big plan never takes one of the loader's threads; at most
     * [MAX_SVG_QUEUE] wait (#1811 review: one drawing for good mustn't hold every later one, each with its markup).
     */
    private val SVG_THREAD = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS, java.util.concurrent.ArrayBlockingQueue(MAX_SVG_QUEUE),
    ) { r -> Thread(r, "vitro-svg").apply { isDaemon = true } }

    /**
     * [draw] (the job [prepare] gave) on the SVG thread, its bitmap to [finish]. With the queue full, [finish] gets null
     * and nothing is recorded: a busy moment isn't the picture's fault, so it's drawn again the next time its card is
     * built (null isn't cached), never sent to HA's frontend for the session (#1811 review).
     */
    fun draw(draw: () -> Bitmap?, finish: (Bitmap?) -> Unit) {
        try {
            SVG_THREAD.execute {
                var drawn: Bitmap? = null
                try { drawn = draw() } finally { finish(drawn) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            finish(null)
        }
    }

    private fun fallBack(url: String, reason: String, needsFrontend: (String, String) -> Unit) {
        if (SvgFallback.record(url, reason)) needsFrontend(url, reason)
    }

    /**
     * [bytes] (its first [length]) drawn as HA's `img` shows it at full width: at its own shape (its width and height;
     * else its viewBox's; else CSS's default object size, 300 x 150, for a width or a height it doesn't give), [maxDim]
     * px on its long edge, scaled to that size whatever size the root names. Null when AndroidSVG can't parse it.
     */
    fun render(bytes: ByteArray, length: Int, maxDim: Int): Bitmap? = runCatching {
        beforeRenderForTests?.invoke()
        // Never expanded (an entity declaration goes to HA's frontend before this; this is the second lock).
        SVG.setInternalEntitiesEnabled(false)
        val text = String(bytes, 0, length, Charsets.UTF_8)
        val svg = SVG.getFromString(text)
        // What the root gives itself: AndroidSVG fills in a width or height it doesn't give, which the img doesn't.
        val root = SvgScan.rootTag(text)?.let { text.substring(it.first, it.last + 1) }.orEmpty()
        val w = if (Regex("""\swidth\s*=""").containsMatchIn(root)) svg.documentWidth else -1f
        val h = if (Regex("""\sheight\s*=""").containsMatchIn(root)) svg.documentHeight else -1f
        val vb = svg.documentViewBox
        val ratio: Float
        if (vb == null) {
            // No viewBox: the img's object size, its own width and height where it gives them, and its user units
            // drawn in it at that scale.
            val iw = if (w > 0) w else DEFAULT_WIDTH
            val ih = if (h > 0) h else DEFAULT_HEIGHT
            svg.setDocumentViewBox(0f, 0f, iw, ih)
            ratio = iw / ih
        } else {
            ratio = if (w > 0 && h > 0) w / h else if (vb.width() > 0 && vb.height() > 0) vb.width() / vb.height() else DEFAULT_WIDTH / DEFAULT_HEIGHT
        }
        svg.setDocumentWidth("100%")
        svg.setDocumentHeight("100%")
        val bw = if (ratio >= 1f) maxDim else (maxDim * ratio).toInt().coerceAtLeast(1)
        val bh = if (ratio >= 1f) (maxDim / ratio).toInt().coerceAtLeast(1) else maxDim
        Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also {
            svg.renderToCanvas(Canvas(it), RenderOptions.create().viewPort(0f, 0f, bw.toFloat(), bh.toFloat()))
        }
    }.getOrNull()
}
