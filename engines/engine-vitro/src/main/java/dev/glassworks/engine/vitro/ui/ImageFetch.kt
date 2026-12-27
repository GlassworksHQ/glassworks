/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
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
    drawSvg: (() -> Bitmap?) -> Unit,
): Bitmap? =
    runCatching {
        // Another size can have rejected this SVG since the caller checked, even before we joined the load.
        if (SvgFallback.reason(diagnosticUrl) != null) return@runCatching null
        val conn = session.http.open(fullUrl, withToken = !public) { snapshot?.track(this) } ?: return@runCatching null
        try {
            val code = conn.responseCode
            onHttpStatus?.invoke(code)
            // A proxy's word that Home Assistant isn't there (a restart), not an answer of its own; nor is its 401, while the token is renewed.
            if (code in 502..504 || code == 401 && VitroCardContext.sameOrigin(conn.url.toString(), haBase)) noAnswer()
            // Bounded before decoding: a picture past [ImageBody.MAX_IMAGE_BYTES] is spooled to a file and decoded
            // from it, never held whole on the heap. `contentLength` (an Int, -1 past Int.MAX_VALUE, which the
            // spool's cap bounds): `contentLengthLong` is API 24, and the Mirror runs Android 6.
            if (code in 200..299) {
                val declared = SvgPicture.declaredSvg(diagnosticUrl, conn.contentType)
                val length = conn.contentLength.toLong()
                val body = CountedInput(conn.inputStream, length)
                body.use {
                    try {
                        ImageBody.decode(
                            snapshot?.cancellable(it) ?: it,
                            length,
                            context.cacheDir,
                            fullColor = fullColor,
                            maxDim = maxDim,
                            naturalSizeOut = naturalSizeOut,
                            box = box,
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
            snapshot?.release()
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
