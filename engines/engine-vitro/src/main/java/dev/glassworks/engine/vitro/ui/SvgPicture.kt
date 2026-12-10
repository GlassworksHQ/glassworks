/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An SVG picture by URL (a picture card's `image`, an entities card's picture header), drawn with AndroidSVG
 * (Apache-2.0) as HA's `img` shows it (#1804). [SvgCheck] decides, from the parsed markup, whether AndroidSVG draws it
 * as a browser does and in bounded time; one it doesn't is recorded ([SvgFallback]) and its view goes to HA's frontend.
 * The draw itself runs on a thread of its own with a watchdog: one past [DRAW_TIMEOUT_MS] goes to HA's frontend too.
 */
internal object SvgPicture {
    private const val TAG = "VitroSvg"

    /** The largest SVG drawn natively: a 1.2 MB floor plan took about a second to parse and draw on the emulator. */
    const val MAX_SVG_BYTES = 2 shl 20

    /** CSS's default object size, the img's size for an SVG with neither a width, a height nor a viewBox. */
    private const val DEFAULT_WIDTH = 300f
    private const val DEFAULT_HEIGHT = 150f

    /** An XML declaration's encoding, read from the start of the markup (after a UTF-8 byte order mark). */
    private val DECLARED_ENCODING = Regex("""^(?:ï»¿)?\s*<\?xml[^>]{0,200}?encoding\s*=\s*["']([^"']{1,40})["']""")

    /** How many elements an SVG's `<use>`s may draw ([SvgCheck]): a floor plan's furniture is a few thousand. */
    const val MAX_USE_REACH = 20_000L

    /** How many SVG pictures may wait for the SVG thread. Past it, one waits its turn ([QUEUE_RETRY_MS]). */
    const val MAX_SVG_QUEUE = 16

    /** How long a picture past the queue's room waits before it asks again, and how many times it asks. */
    private const val QUEUE_RETRY_MS = 500L
    private const val QUEUE_RETRIES = 40

    /**
     * How long one SVG may take to draw. A 1.2 MB floor plan took about a second on the parity emulator; the S1 wasn't
     * measured, and is slower, so the watchdog leaves room for it. Past it the picture goes to HA's frontend.
     */
    const val DRAW_TIMEOUT_MS = 5_000L

    /** Tests: the watchdog's time. */
    @Volatile internal var drawTimeoutMs = DRAW_TIMEOUT_MS

    internal fun resetForTests() {}

    /** Tests: run as each SVG is drawn, on the SVG thread. */
    @Volatile internal var beforeRenderForTests: (() -> Unit)? = null

    /** Whether [bytes] (its first [length]) starts as an SVG document, after an XML prolog, comments or a doctype. */
    fun looksLikeSvg(bytes: ByteArray, length: Int = bytes.size): Boolean =
        SvgScan.rootTag(String(bytes, 0, minOf(length, 4096), Charsets.ISO_8859_1)) != null

    /**
     * Whether the picture at [url] was served as an SVG ([contentType] `image/svg+xml`, or a path ending `.svg` or
     * `.svgz`): one that [looksLikeSvg] or AndroidSVG then rejects goes to HA's frontend, never a blank picture.
     */
    fun declaredSvg(url: String, contentType: String?): Boolean {
        if (contentType?.contains("svg", ignoreCase = true) == true) return true
        val path = ImageBody.browserUrl(url).substringBefore('#').substringBefore('?').lowercase()
        return path.endsWith(".svg") || path.endsWith(".svgz")
    }

    /**
     * The encoding [bytes] declares when it isn't UTF-8 (or ASCII, its subset) and the markup holds a character that
     * reads differently in it (a byte of 0x80 or more): Vitro reads the markup as UTF-8, so such text would draw wrong.
     * A plain-ASCII file declared ISO-8859-1 (SVG Repo's icons, Illustrator 19's exports) reads the same either way and
     * stays native. A UTF-16 byte order mark counts as one.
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

    /** Why [svg] goes to HA's frontend ([SvgCheck]), or null: AndroidSVG draws it. */
    fun unsupported(svg: String): String? = SvgCheck.check(svg, MAX_USE_REACH).reason

    /**
     * The picture at [url] whose body (its first [length] bytes of [total]) the bitmap decoder couldn't read, looked at
     * on the loader's thread: when it's an SVG [SvgCheck] passes, the job that draws it, for [draw]. When it's one it
     * doesn't (or one past [MAX_SVG_BYTES], in another encoding, or one [declared] an SVG that isn't seen as one),
     * recorded ([SvgFallback]) and [needsFrontend] told once, so its view goes to HA's frontend, and null; the job does
     * the same for one AndroidSVG fails to parse. Null too when it's no SVG at all.
     */
    fun prepare(
        url: String, bytes: ByteArray, length: Int, total: Long, maxDim: Int, declared: Boolean,
        needsFrontend: (String, String) -> Unit,
    ): (() -> Bitmap?)? {
        val seen = looksLikeSvg(bytes, length)
        if (!seen && !declared) return null
        val encoding = otherEncoding(bytes, length)
        val checked = if (total > MAX_SVG_BYTES || !seen || encoding != null) null else SvgCheck.check(String(bytes, 0, length, Charsets.UTF_8), MAX_USE_REACH)
        val why = when {
            total > MAX_SVG_BYTES -> "more than ${MAX_SVG_BYTES shr 20} MB of markup"
            !seen -> "markup Vitro doesn't read as an SVG"
            encoding != null -> "a text encoding other than UTF-8 ($encoding)"
            else -> checked?.reason
        }
        if (why != null || checked == null) {
            fallBack(url, why ?: "markup AndroidSVG can't read", needsFrontend)
            return null
        }
        val markup = bytes.copyOf(length)
        return {
            render(markup, markup.size, maxDim, checked.width, checked.height)
                ?: null.also { fallBack(url, "markup AndroidSVG can't read", needsFrontend) }
        }
    }

    private fun newSvgThread() = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(MAX_SVG_QUEUE)) { r ->
        Thread(r, "vitro-svg").apply { isDaemon = true }
    }

    /** The SVG thread: one draw at a time, so a big plan never takes one of the loader's threads (#1811). */
    @Volatile private var svgThread = newSvgThread()
    private val replacing = Any()

    /** The watchdog, and the queue's retries. */
    private val watch = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "vitro-svg-watch").apply { isDaemon = true } }

    /** One picture's draw: settled once, by the draw or by the watchdog, whichever comes first. */
    private class Job(
        val url: String, val draw: () -> Bitmap?, val finish: (Bitmap?) -> Unit, val needsFrontend: (String, String) -> Unit,
    ) : Runnable {
        val settled = AtomicBoolean(false)

        override fun run() {
            if (settled.get()) return
            val runningOn = svgThread
            val timeout = drawTimeoutMs
            val watchdog = watch.schedule({ stuck(this, runningOn, timeout) }, timeout, TimeUnit.MILLISECONDS)
            var drawn: Bitmap? = null
            try {
                drawn = draw()
            } catch (e: Error) {
                // Out of memory mid-draw: the moment's, not the file's. Nothing is recorded, the picture gets null (it's
                // drawn again the next time its card is built), and the SVG thread lives on.
                Log.w(TAG, "An SVG draw failed: $e")
            } finally {
                watchdog.cancel(false)
                if (settled.compareAndSet(false, true)) finish(drawn)
            }
        }
    }

    /**
     * [draw] (the job [prepare] gave for the picture at [url]) on the SVG thread, its bitmap to [finish]. With the queue
     * full it asks again every [QUEUE_RETRY_MS] (a busy moment isn't the picture's fault: nothing is recorded), and
     * after [QUEUE_RETRIES] it gets null, to be drawn the next time its card is built.
     */
    fun draw(url: String, draw: () -> Bitmap?, finish: (Bitmap?) -> Unit, needsFrontend: (String, String) -> Unit) =
        submit(Job(url, draw, finish, needsFrontend), 0)

    private fun submit(job: Job, attempt: Int) {
        try {
            svgThread.execute(job)
        } catch (_: RejectedExecutionException) {
            if (attempt < QUEUE_RETRIES) {
                watch.schedule({ submit(job, attempt + 1) }, QUEUE_RETRY_MS, TimeUnit.MILLISECONDS)
            } else if (job.settled.compareAndSet(false, true)) {
                job.finish(null)
            }
        }
    }

    /**
     * The watchdog: [job]'s draw passed [timeout] ms on [runningOn]. AndroidSVG can't be stopped, so the picture is
     * recorded (its view goes to HA's frontend) and given null, and the SVG thread is replaced by a fresh one that takes
     * the pictures waiting behind it. The stuck thread is left to finish or not, a daemon: it costs a core until the
     * app restarts, never the other SVGs.
     */
    private fun stuck(job: Job, runningOn: ThreadPoolExecutor, timeout: Long) {
        if (!job.settled.compareAndSet(false, true)) return
        fallBack(job.url, "a draw that took more than $timeout ms", job.needsFrontend)
        job.finish(null)
        synchronized(replacing) {
            if (svgThread !== runningOn) return
            val fresh = newSvgThread()
            svgThread = fresh
            val waiting = ArrayList<Runnable>()
            runningOn.queue.drainTo(waiting)
            runningOn.shutdown()
            Log.w(TAG, "An SVG draw passed $timeout ms: its thread is left to it, ${waiting.size} waiting SVG(s) move to a fresh one")
            for (r in waiting) if (r is Job) submit(r, 0)
        }
    }

    private fun fallBack(url: String, reason: String, needsFrontend: (String, String) -> Unit) {
        if (SvgFallback.record(url, reason)) needsFrontend(url, reason)
    }

    /** [render] with the root's own size read from the markup ([SvgCheck]): tests. */
    fun render(bytes: ByteArray, length: Int, maxDim: Int): Bitmap? {
        val checked = SvgCheck.check(String(bytes, 0, length, Charsets.UTF_8), Long.MAX_VALUE)
        return render(bytes, length, maxDim, checked.width, checked.height)
    }

    /**
     * [bytes] (its first [length]) drawn as HA's `img` shows it at full width: at its own shape (its width and height,
     * where the root gives them: [rootWidth], [rootHeight]; else its viewBox's; else CSS's default object size, 300 x
     * 150), [maxDim] px on its long edge, scaled to that size whatever size the root names. Null when AndroidSVG can't
     * parse it (an Exception); an Error (out of memory) is the caller's, never recorded as the file's.
     */
    fun render(bytes: ByteArray, length: Int, maxDim: Int, rootWidth: Boolean, rootHeight: Boolean): Bitmap? = try {
        beforeRenderForTests?.invoke()
        // Never expanded (an entity declaration goes to HA's frontend before this; this is the second lock).
        SVG.setInternalEntitiesEnabled(false)
        val svg = SVG.getFromString(String(bytes, 0, length, Charsets.UTF_8))
        // What the root gives itself: AndroidSVG fills in a width or height it doesn't give, which the img doesn't.
        val w = if (rootWidth) svg.documentWidth else -1f
        val h = if (rootHeight) svg.documentHeight else -1f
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
    } catch (e: Exception) {
        null
    }
}
