/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.util.Log
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import java.io.ByteArrayInputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * An SVG picture by URL (a picture card's `image`, an entities card's picture header), drawn with AndroidSVG
 * (Apache-2.0) as HA's `img` shows it (#1804). [SvgCheck] decides, from the same bytes AndroidSVG gets, whether it draws
 * it as a browser does and in bounded time; one it doesn't is recorded ([SvgFallback]) and its view goes to HA's
 * frontend. The draw itself runs on a thread of its own with a watchdog: a picture that takes more than
 * [DRAW_TIMEOUT_MS] (or twice fails) goes to HA's frontend too, and after [MAX_ABANDONED] draws that never finished,
 * every SVG does. No outcome leaves a picture blank: each is drawn, tried once more, or sent to HA's frontend.
 */
internal object SvgPicture {
    private const val TAG = "VitroSvg"

    /** The largest SVG drawn natively: a 1.2 MB floor plan took about a second to parse and draw on the emulator. */
    const val MAX_SVG_BYTES = 2 shl 20

    /** CSS's default object size, the img's size for an SVG with neither a width, a height nor a viewBox. */
    private const val DEFAULT_WIDTH = 300f
    private const val DEFAULT_HEIGHT = 150f

    /** How many elements an SVG's `<use>`s may draw ([SvgCheck]): a floor plan's furniture is a few thousand. */
    const val MAX_USE_REACH = 20_000L

    /** How many SVG pictures may wait for the SVG thread. Past it, one waits its turn ([QUEUE_RETRY_MS]). */
    const val MAX_SVG_QUEUE = 16

    /** How long a picture past the queue's room waits before it asks again. */
    private const val QUEUE_RETRY_MS = 500L

    /** How many times it asks. Past them, the SVG thread is [BUSY] and the picture goes to HA's frontend. */
    const val QUEUE_RETRIES = 40

    /** Tests: [QUEUE_RETRIES]. */
    @Volatile internal var queueRetries = QUEUE_RETRIES

    /** Why a picture goes to HA's frontend when the SVG thread never had room for it. */
    const val BUSY = "an SVG thread too busy to draw it"

    /** How long a draw that failed (out of memory) waits before its second try. */
    private const val FAILED_RETRY_MS = 1_000L

    /** A [Job] settled: its picture has its bitmap or its fallback. */
    private const val DONE = 0

    /**
     * How long one SVG may take to draw, in all. A 1.2 MB floor plan took about a second on the parity emulator; the S1
     * wasn't measured, and is slower (a 1.5 to 2 MB plan may need 6 to 10 s), so one draw is waited for this long, its
     * bitmap delivered whenever it comes within it, and never a second draw started beside it (#1811 review).
     */
    const val DRAW_TIMEOUT_MS = 15_000L

    /** How many draws the watchdog may leave running (AndroidSVG can't be stopped) before SVGs stop being drawn here. */
    const val MAX_ABANDONED = 2

    /** Why an SVG goes to HA's frontend once [MAX_ABANDONED] draws are left running. */
    const val TURNED_OFF = "SVG drawing turned off after $MAX_ABANDONED draws that didn't finish"

    /** Tests: the watchdog's time. */
    @Volatile internal var drawTimeoutMs = DRAW_TIMEOUT_MS

    /** Tests: run as each SVG is drawn, on the SVG thread. */
    @Volatile internal var beforeRenderForTests: (() -> Unit)? = null

    /** Draws the watchdog left running that haven't finished yet. */
    private val abandoned = AtomicInteger()

    /** Whether SVGs go to HA's frontend for the rest of the session ([TURNED_OFF]). */
    @Volatile private var off = false

    /** Tests: a new session's watchdog state. */
    internal fun resetForTests(turnedOff: Boolean = false) {
        abandoned.set(0)
        off = turnedOff
        queueRetries = QUEUE_RETRIES
    }

    /** Tests: draws the watchdog left running that haven't finished yet. */
    internal fun abandonedCountForTests(): Int = abandoned.get()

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

    /** Why [svg] (as UTF-8) goes to HA's frontend ([SvgCheck]), or null: AndroidSVG draws it. */
    fun unsupported(svg: String): String? = svg.toByteArray().let { SvgCheck.check(it, it.size, MAX_USE_REACH).reason }

    /**
     * The picture at [url] whose body (its first [length] bytes of [total]) the bitmap decoder couldn't read, looked at
     * on the loader's thread: when it's an SVG [SvgCheck] passes, the job that draws it, for [draw]. When it's one it
     * doesn't (or one past [MAX_SVG_BYTES], or one [declared] an SVG that isn't seen as one, or any once SVG drawing is
     * [TURNED_OFF]), recorded ([SvgFallback]) and [needsFrontend] told once, so its view goes to HA's frontend, and
     * null; the job does the same for one AndroidSVG fails to parse. Null too when it's no SVG at all.
     */
    fun prepare(
        url: String, bytes: ByteArray, length: Int, total: Long, maxDim: Int, declared: Boolean, box: PictureBox? = null,
        needsFrontend: (String, String) -> Unit,
    ): (() -> Bitmap?)? {
        val seen = looksLikeSvg(bytes, length)
        if (!seen && !declared) return null
        val checked = if (total > MAX_SVG_BYTES || !seen || off) null else SvgCheck.check(bytes, length, MAX_USE_REACH)
        val why = when {
            total > MAX_SVG_BYTES -> "more than ${MAX_SVG_BYTES shr 20} MB of markup"
            !seen -> "markup Vitro doesn't read as an SVG"
            off -> TURNED_OFF
            else -> checked?.reason
        }
        if (why != null || checked == null) {
            fallBack(url, why ?: "markup AndroidSVG can't read", needsFrontend)
            return null
        }
        val markup = bytes.copyOf(length)
        return {
            // No memory for it at its card's size: at the usual one, as a photo.
            val sized = box?.let { try { render(markup, markup.size, maxDim, checked.width, checked.height, it) } catch (_: OutOfMemoryError) { null } }
            sized ?: render(markup, markup.size, maxDim, checked.width, checked.height)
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

    /**
     * One picture's draw, tried at most twice: [attempt] is 1, then 2, and [DONE] once the picture has its bitmap or its
     * fallback. The draw and the watchdog move it on by compare-and-set, whichever comes first, so a draw the watchdog
     * gave up on that finishes late delivers nothing.
     */
    private class Job(
        val draw: () -> Bitmap?, val finish: (Bitmap?) -> Unit, val refused: (String) -> Unit,
    ) : Runnable {
        val attempt = AtomicInteger(1)

        /** Settles it now, on whatever attempt: false when it was already settled. */
        fun settle(): Boolean {
            while (true) {
                val at = attempt.get()
                if (at == DONE) return false
                if (attempt.compareAndSet(at, DONE)) return true
            }
        }

        /** Settles it with no picture, its view to HA's frontend for [reason]. */
        fun fallBackNow(reason: String) {
            if (!settle()) return
            refused(reason)
            finish(null)
        }

        // Anything thrown mid-draw (out of memory, mostly) must still settle the picture and leave the SVG thread running.
        @Suppress("TooGenericExceptionCaught")
        override fun run() {
            val token = attempt.get()
            if (token == DONE) return
            if (off) {
                // Turned off while it waited.
                fallBackNow(TURNED_OFF)
                return
            }
            val runningOn = svgThread
            val timeout = drawTimeoutMs
            val watchdog = watch.schedule({ stuck(this, token, runningOn, timeout) }, timeout, TimeUnit.MILLISECONDS)
            var drawn: Bitmap? = null
            var failed: Throwable? = null
            try {
                drawn = draw()
            } catch (e: Throwable) {
                failed = e
            } finally {
                watchdog.cancel(false)
            }
            // A stack overflow is the file's: AndroidSVG recursing without end does so every time. Anything else (out of
            // memory) may be the moment's: tried once more.
            val again = failed != null && failed !is StackOverflowError && token == 1
            if (!attempt.compareAndSet(token, if (again) 2 else DONE)) {
                // The watchdog gave up on this draw before it finished.
                abandoned.decrementAndGet()
                return
            }
            when {
                failed == null -> finish(drawn)
                again -> {
                    Log.w(TAG, "An SVG draw failed ($failed): it's tried once more")
                    watch.schedule({ submit(this, 0) }, FAILED_RETRY_MS, TimeUnit.MILLISECONDS)
                }
                else -> {
                    val reason = if (failed is StackOverflowError) "a draw that overflowed AndroidSVG's stack" else "a draw that failed twice"
                    refused(reason)
                    finish(null)
                }
            }
        }
    }

    /**
     * [draw] (the job [prepare] gave for the picture at [url]) on the SVG thread, its bitmap to [finish]. With the queue
     * full it asks again every [QUEUE_RETRY_MS] (a busy moment isn't the picture's fault), and after [queueRetries] its
     * view goes to HA's frontend ([BUSY]) rather than leaving it blank.
     */
    fun draw(url: String, draw: () -> Bitmap?, finish: (Bitmap?) -> Unit, needsFrontend: (String, String) -> Unit) =
        submit(Job(draw, finish) { reason -> fallBack(url, reason, needsFrontend) }, 0)

    /** An inline draw uses the same watchdog. Its caller knows the picture's short key and sign-in generation. */
    fun drawInline(draw: () -> Bitmap?, refused: (String) -> Unit, finish: (Bitmap?) -> Unit) =
        submit(Job({ beforeRenderForTests?.invoke(); draw() }, finish, refused), 0)

    private fun submit(job: Job, attempt: Int) {
        try {
            svgThread.execute(job)
        } catch (_: RejectedExecutionException) {
            if (attempt < queueRetries) {
                watch.schedule({ submit(job, attempt + 1) }, QUEUE_RETRY_MS, TimeUnit.MILLISECONDS)
            } else {
                job.fallBackNow(BUSY)
            }
        }
    }

    /**
     * The watchdog: [job]'s try [token] passed its whole budget, [timeout] ms, on [runningOn]. The picture is recorded
     * and its view goes to HA's frontend. AndroidSVG can't be stopped, so the SVG thread is replaced by a fresh one that
     * takes the pictures waiting behind it, and the stuck thread is left to finish or not, a daemon. Once
     * [MAX_ABANDONED] draws are left running, SVGs aren't drawn here for the session: each goes to HA's frontend.
     */
    private fun stuck(job: Job, token: Int, runningOn: ThreadPoolExecutor, timeout: Long) {
        if (!job.attempt.compareAndSet(token, DONE)) return
        val left = abandoned.incrementAndGet()
        if (left >= MAX_ABANDONED && !off) {
            off = true
            Log.w(TAG, "$left SVG draws haven't finished: SVG pictures go to HA's frontend for the rest of the session")
        }
        job.refused("a draw that took more than $timeout ms")
        job.finish(null)
        synchronized(replacing) {
            if (svgThread === runningOn) {
                // The old executor takes nothing more (a picture sent now is turned away and asks again), then what
                // waits on it moves to the fresh one.
                runningOn.shutdown()
                val waiting = ArrayList<Runnable>()
                runningOn.queue.drainTo(waiting)
                svgThread = newSvgThread()
                Log.w(TAG, "An SVG draw passed $timeout ms: its thread is left to it, ${waiting.size} waiting SVG(s) move to a fresh one")
                for (r in waiting) if (r is Job) submit(r, 0)
            }
        }
    }

    private fun fallBack(url: String, reason: String, needsFrontend: (String, String) -> Unit) {
        if (SvgFallback.record(url, reason)) needsFrontend(url, reason)
    }

    /** Pixel dimensions [render] rasterizes an SVG of aspect [ratio] at for [maxDim] and [box] (honoring [PictureBox.maxPixels]). */
    internal fun targetSize(ratio: Float, maxDim: Int, box: PictureBox?): Pair<Int, Int> {
        box?.drawn(ratio)?.let { return it }
        var bw = if (ratio >= 1f) maxDim else (maxDim * ratio).toInt().coerceAtLeast(1)
        var bh = if (ratio >= 1f) (maxDim / ratio).toInt().coerceAtLeast(1) else maxDim
        val maxPx = box?.maxPixels ?: 0
        if (maxPx > 0 && bw.toLong() * bh > maxPx) {
            val fit = kotlin.math.sqrt(maxPx.toDouble() / (bw.toLong() * bh))
            bw = (bw * fit).toInt().coerceAtLeast(1)
            bh = (bh * fit).toInt().coerceAtLeast(1)
        }
        return bw to bh
    }

    /** [render] with the root's own size read from the markup ([SvgCheck]): tests. */
    fun render(bytes: ByteArray, length: Int, maxDim: Int): Bitmap? {
        val checked = SvgCheck.check(bytes, length, Long.MAX_VALUE)
        return render(bytes, length, maxDim, checked.width, checked.height)
    }

    /**
     * [bytes] (its first [length], the same bytes [SvgCheck] read) drawn as HA's `img` shows it at full width: at its own
     * shape (its width and height, where the root gives them: [rootWidth], [rootHeight]; else its viewBox's; else CSS's
     * default object size, 300 x 150), [maxDim] px on its long edge, scaled to that size whatever size the root names.
     * With a [box], at the size it's shown at there ([PictureBox.drawn]) instead, its px stretched as the browser stretches them.
     * Null when AndroidSVG can't parse it (an Exception); an Error is the caller's ([Job]).
     */
    // AndroidSVG throws assorted runtime exceptions on markup it can't parse or draw; each means "can't read it".
    @Suppress("TooGenericExceptionCaught")
    fun render(bytes: ByteArray, length: Int, maxDim: Int, rootWidth: Boolean, rootHeight: Boolean, box: PictureBox? = null): Bitmap? = try {
        beforeRenderForTests?.invoke()
        // Never expanded (an entity declaration goes to HA's frontend before this; this is the second lock).
        SVG.setInternalEntitiesEnabled(false)
        val svg = SVG.getFromInputStream(ByteArrayInputStream(bytes, 0, length))
        // What the root gives itself: AndroidSVG returns -1 for both dimensions whenever `width` is omitted (even if
        // `height` is set) or when `height` is omitted without a viewBox; probing with a 1 px peer recovers the set axis.
        var w = if (rootWidth) svg.documentWidth else -1f
        var h = if (rootHeight) svg.documentHeight else -1f
        if (rootHeight && !rootWidth && h <= 0f) {
            svg.setDocumentWidth(1f)
            h = svg.documentHeight
        } else if (rootWidth && !rootHeight && w <= 0f) {
            svg.setDocumentHeight(1f)
            w = svg.documentWidth
        }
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
        val (bw, bh) = targetSize(ratio, maxDim, box)
        val port = if (box?.drawn(ratio) == null) bh.toFloat() else bw / ratio
        val natW = when {
            w > 0f -> w
            h > 0f -> h * ratio
            else -> DEFAULT_WIDTH
        }
        val natH = when {
            h > 0f -> h
            w > 0f -> w / ratio
            vb != null -> DEFAULT_WIDTH / ratio
            else -> DEFAULT_HEIGHT
        }
        Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also {
            svg.renderToCanvas(SvgTextCanvas(it, SvgTextCanvas.starts(String(bytes, 0, length, Charsets.UTF_8))).apply { scale(1f, bh / port) }, RenderOptions.create().viewPort(0f, 0f, bw.toFloat(), port))
            PictureColors.lookThrough(it)
            VitroImageCache.recordDrawn(it, ratio)
            VitroImageCache.recordNaturalSize(it, Math.round(natW).coerceAtLeast(1), Math.round(natH).coerceAtLeast(1))
        }
    } catch (e: Exception) {
        null
    }
}
