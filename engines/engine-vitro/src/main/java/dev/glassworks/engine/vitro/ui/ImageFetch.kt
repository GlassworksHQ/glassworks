/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import dev.glassworks.engine.vitro.cards.MdSvg
import dev.glassworks.engine.vitro.island.VitroIslandServer
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/** Cancellation for a single uncached camera GET, including each redirect and spool retry. */
internal class SnapshotFetch {
    @Volatile var cancelled = false
        private set
    @Volatile private var connection: HttpURLConnection? = null

    // Enqueued and cancelled on the main thread. Once a worker takes the task, only that worker finishes it.
    private var dropQueued: (() -> Unit)? = null

    fun enqueue(onDrop: () -> Unit, fetch: () -> Unit) {
        val task = Runnable { fetch() }
        dropQueued = { if (ImagePool.remove(task)) onDrop() }
        ImagePool.executor.execute(task)
    }

    fun track(conn: HttpURLConnection) {
        synchronized(this) {
            if (!cancelled) {
                connection = conn
                return
            }
        }
        // HaFetch is still configuring this hop. Nobody else owns it if cancellation won the race.
        conn.disconnect()
        throw InterruptedIOException("Snapshot cancelled")
    }

    fun release() {
        connection = null
    }

    fun cancel() {
        val conn = synchronized(this) {
            cancelled = true
            connection.also { connection = null }
        }
        dropQueued?.invoke()
        dropQueued = null
        ImageBody.cancelSpoolWait(this)
        if (conn == null) return
        // Disconnect can block on a read. Never queue it on the main thread or behind the GETs it must free.
        disconnects.execute { runCatching { conn.disconnect() } }
    }

    private fun checkActive() {
        if (cancelled) throw InterruptedIOException("Snapshot cancelled")
    }

    /** Some connections wait for a read before disconnecting. A trickle of bytes must not keep the worker. */
    fun cancellable(input: InputStream): InputStream = object : FilterInputStream(input) {
        override fun read(): Int {
            checkActive()
            return super.read()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            checkActive()
            return super.read(buffer, offset, length)
        }
    }

    private companion object {
        val disconnects = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-snapshot-close").apply { isDaemon = true } }
    }
}

/** The largest SVG [VitroCardContext.loadSvg] reads. */
private const val MAX_SVG_BYTES = 512 shl 10

/** [VitroCardContext.loadSvg]'s request and parse, on the pool: the image, or null on any failure. */
internal fun VitroCardContext.fetchSvg(fullUrl: String): MdSvg? =
    runCatching {
        val conn = session.http.open(fullUrl, withToken = true) ?: return@runCatching null
        try {
            if (conn.responseCode in 200..299) {
                MdSvg.parse(String(conn.inputStream.use { VitroIslandServer.readCapped(it, MAX_SVG_BYTES) }, Charsets.UTF_8))
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

/** One HTTP card load. Only the image worker waits for the main thread's budget decision, before taking any decoder lock. */
internal class CardRead(var full: Boolean, private val choose: ((Int, Int) -> Boolean)?) {
    var bytes: ByteArray? = null
    var expires = 0L
    var received = false

    fun response(conn: HttpURLConnection) {
        // A busy spool can send this load back for a different response.
        expires = 0L
        bytes = null
        received = true
        val headers = conn.headerFields
        for ((name, values) in headers) {
            if (name.equals("vary", true) && values.any { value -> value.split(',').any { it.trim() == "*" } }) return
        }
        val policy = headers.filterKeys { it.equals("Cache-Control", true) }.values.flatten().joinToString(",")
        val rules = policy.lowercase().split(',').map { it.trim() }
        if (rules.any { it.startsWith("no-store") || it.startsWith("no-cache") }) return
        val life = rules.singleOrNull { it.startsWith("max-age=") }?.substringAfter('=')?.toLongOrNull() ?: return
        val age = conn.getHeaderField("age")?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
        if (life > age) expires = android.os.SystemClock.elapsedRealtime() + minOf(life - age, 2678400L) * 1000
    }

    fun header(bounds: android.graphics.BitmapFactory.Options, quarter: Boolean, data: ByteArray? = null, length: Int = 0): Boolean {
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return full
        // A single body may take at most 1/12 of the existing thumbnail cache. Never retain a spool.
        if (data != null && length in 1..(1 shl 20)) bytes = if (data.size == length) data else data.copyOf(length)
        val decide = choose ?: return full
        val task = java.util.concurrent.FutureTask { if (quarter) decide(h, w) else decide(w, h) }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (android.os.Looper.myLooper() == main.looper) task.run() else main.post(task)
        full = try { task.get(2, java.util.concurrent.TimeUnit.SECONDS) }
        catch (_: java.util.concurrent.TimeoutException) { task.cancel(false); false }
        return full
    }
}

/** [VitroCardContext.loadImage]'s request and decode, on the pool: the bitmap, or null on any failure but [ImageBody.SpoolBusy]. */
internal fun VitroCardContext.fetchBitmap(
    fullUrl: String,
    public: Boolean,
    fullColor: Boolean,
    snapshot: SnapshotFetch?,
    maxDim: Int = VitroCardContext.MAX_IMAGE_DIM,
    naturalSizeOut: IntArray? = null,
    diagnosticUrl: String = fullUrl,
    onHttpStatus: ((Int) -> Unit)? = null,
    noAnswer: () -> Unit = {},
    box: PictureBox? = null,
    card: CardRead? = null,
    stop: SnapshotFetch? = snapshot,
    drawSvg: (() -> Bitmap?) -> Unit,
): Bitmap? =
    runCatching {
        // Another size can have rejected this SVG since the caller checked, even before we joined the load.
        if (SvgFallback.reason(diagnosticUrl) != null) return@runCatching null
        val conn = session.http.open(fullUrl, withToken = !public) { stop?.track(this) } ?: return@runCatching null
        try {
            val code = conn.responseCode
            onHttpStatus?.invoke(code)
            // A proxy's word that Home Assistant isn't there (a restart), not an answer of its own; nor is its 401, while the token is renewed.
            if (code in 502..504 || code == 401 && VitroCardContext.sameOrigin(conn.url.toString(), haBase)) noAnswer()
            // Bounded before decoding: a picture past [ImageBody.MAX_IMAGE_BYTES] is spooled to a file and decoded
            // from it, never held whole on the heap. `contentLength` (an Int, -1 past Int.MAX_VALUE, which the
            // spool's cap bounds): `contentLengthLong` is API 24, and the Mirror runs Android 6.
            if (code in 200..299) {
                card?.response(conn)
                val declared = SvgPicture.declaredSvg(diagnosticUrl, conn.contentType)
                val length = conn.contentLength.toLong()
                val body = CountedInput(conn.inputStream, length)
                body.use {
                    try {
                        ImageBody.decode(
                            stop?.cancellable(it) ?: it,
                            length,
                            context.cacheDir,
                            fullColor = fullColor,
                            maxDim = maxDim,
                            naturalSizeOut = naturalSizeOut,
                            box = box, card = card,
                            still = snapshot == null && !VitroCardContext.isLive(fullUrl) && "/api/camera_proxy" !in fullUrl,
                        ) { bytes, length, total ->
                            // Looked at here; drawn, if it's an SVG Vitro draws, on the SVG thread ([drawSvg]).
                            SvgPicture.prepare(diagnosticUrl, bytes, length, total, maxDim, declared, box) { url, why -> main.post { session.svgNeedsFrontend(url, why) } }
                                ?.let(drawSvg)
                            null
                        }
                    } finally {
                        if (body.cutShort) noAnswer()
                    }
                }.takeUnless { body.cutShort } // Half a picture is none, and never one to keep.
            } else {
                null
            }
        } finally {
            stop?.release()
            conn.disconnect()
        }
    }.getOrElse {
        if (it is ImageBody.SpoolBusy) throw it
        if (it is java.io.IOException) noAnswer()
        null
    }

/** A body of [length] bytes (-1: unknown), counted. */
private class CountedInput(input: InputStream, private val length: Long) : FilterInputStream(input) {
    private var count = 0L
    private var ended = false

    /** It ended, or failed, before all of it came. */
    val cutShort: Boolean get() = ended && count < length

    override fun read(): Int = guarded { super.read().also { if (it < 0) ended = true else count++ } }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        guarded { `in`.read(buffer, offset, length).also { if (it < 0) ended = true else count += it } }

    override fun skip(n: Long): Long = super.skip(n).also { count += it }

    private inline fun guarded(read: () -> Int): Int = try { read() } catch (e: java.io.IOException) { ended = true; throw e }
}
