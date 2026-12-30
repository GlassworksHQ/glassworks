/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.View
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SnapshotFetch
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.displayLongerPx
import kotlin.math.ceil

/** Only the current request can deliver a still or end the wait for it. All callbacks run on the main thread. */
internal class CameraSnapshots(
    private val ctx: VitroCardContext,
    private val currentPicture: () -> String?,
    private val streamFrames: () -> Int,
    private val target: View?,
    private val fills: Boolean,
    private val initialAspect: Float?,
    private val onBitmap: (Bitmap) -> Unit,
    private val onError: () -> Unit,
) {
    private class Request(val frame: Int, val picture: String) {
        val fetch = SnapshotFetch()
        val session = VitroImageCache.generation
        val startedAt = SystemClock.uptimeMillis()
    }

    private var pending: Request? = null

    private var posterFrame: Int? = null
    private var requestedWidth = -1
    private var requestedHeight = -1
    private var received = false
    private var intrinsicPoster: String? = null
    private val resize = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        when {
            posterFrame != streamFrames() -> invalidate()
            // The first picture can give a widthless element its width, and a natural card its height.
            requestedWidth == 0 && received -> remember(view)
            requestedWidth < 0 || view.width - requestedWidth > PictureBox.STEP ||
                (initialAspect != null && view.height - requestedHeight > PictureBox.STEP) ->
                currentPicture()?.let { load(it, fromLayout = true) }
        }
    }

    private fun remember(view: View) {
        requestedWidth = view.width
        requestedHeight = view.height
    }

    // hui-image uses CSS pixels times devicePixelRatio. Android already laid out the image in physical pixels.
    // Only the fallback width is in CSS pixels. PictureBox.longSide rounds the decode, never the proxy URL.
    private fun View.snapshotBox(): PictureBox {
        val across = width.takeIf { it > 0 } ?: ceil(640 * ctx.dp).toInt()
        val unknown = initialAspect == null && (!received || height == 0)
        val w = if (unknown) across * 2 else across
        val h = when {
            unknown -> ceil(w * 9.0 / 16).toInt()
            height > 0 -> height
            else -> ceil(w / (initialAspect ?: PictureAspect.DEFAULT)).toInt()
        }
        return PictureBox(w, h, fills, resources.displayLongerPx)
    }

    // Keep signed parameters byte for byte. A repeated width or height could make HA use the old size.
    private fun Uri.sized(size: PictureBox): String {
        val query = encodedQuery.orEmpty().split('&').filterNot {
            it.isEmpty() || it.substringBefore('=') in listOf("width", "height", "t")
        }
        return buildUpon().encodedQuery(query.joinToString("&"))
            .appendQueryParameter("width", size.width.toString())
            .appendQueryParameter("height", size.height.toString())
            .build().toString()
    }

    private fun Request.current() = session == VitroImageCache.generation && frame == streamFrames()

    fun invalidate() {
        target?.removeOnLayoutChangeListener(resize)
        posterFrame = null
        requestedWidth = -1
        intrinsicPoster = null
        pending?.fetch?.cancel()
        pending = null
    }

    /** Time left on the current GET, on the same clock as the handler. Report its timeout before replacing it. */
    fun expireIfDue(timeoutMs: Long): Long {
        val request = pending ?: return 0L
        val remaining = request.startedAt + timeoutMs - SystemClock.uptimeMillis()
        if (remaining > 0) return remaining
        invalidate()
        if (request.current()) onError()
        return 0L
    }

    /** An intrinsic live element can wake as soon as its own poster gives it a width. */
    fun hasIntrinsicPoster() = intrinsicPoster != null && intrinsicPoster == currentPicture()

    fun load(picture: String, fromLayout: Boolean = false) {
        val uri = Uri.parse(picture)
        val proxy = uri.encodedPath?.startsWith("/api/camera_proxy/") == true &&
            VitroCardContext.sameOrigin(ctx.absoluteUrl(picture), ctx.haBase)
        if (fromLayout || (!proxy && posterFrame != null)) invalidate()
        if (pending != null) return
        val size = if (proxy && target != null) {
            if (posterFrame == null) target.addOnLayoutChangeListener(resize)
            posterFrame = streamFrames()
            // OnLayoutChange runs before isLaidOut becomes true on the first pass, even for a 0 x 0 child.
            if (!fromLayout && !target.isLaidOut) return
            remember(target)
            target.snapshotBox()
        } else null
        val request = Request(streamFrames(), picture)
        pending = request
        val url = if (size == null) picture else uri.sized(size)
        val sep = if ('?' in url) '&' else '?'
        ctx.loadSnapshot("$url${sep}t=${System.currentTimeMillis()}", request.fetch, size) { bitmap ->
            // These stills are never shared or cached. Only the accepted frame belongs to the view.
            if (pending !== request) {
                bitmap?.recycle()
                return@loadSnapshot
            }
            pending = null
            if (!request.current()) {
                bitmap?.recycle()
                return@loadSnapshot
            }
            val latest = currentPicture()
            if (latest != request.picture) {
                bitmap?.recycle()
                if (latest != null) load(latest)
            } else if (bitmap == null) {
                onError()
            } else {
                received = true
                intrinsicPoster = picture.takeIf { requestedWidth == 0 }
                onBitmap(bitmap)
            }
        }
    }
}
