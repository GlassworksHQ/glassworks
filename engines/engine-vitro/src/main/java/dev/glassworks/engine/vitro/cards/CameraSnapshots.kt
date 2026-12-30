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

/** Only the current request can deliver a still or end the wait for it. All callbacks run on the main thread. */
internal class CameraSnapshots(
    private val ctx: VitroCardContext,
    private val currentPicture: () -> String?,
    private val streamFrames: () -> Int,
    private val target: View?,
    private val fills: Boolean,
    private val onBitmap: (Bitmap) -> Unit,
    private val onError: () -> Unit,
) {
    private class Request(val frame: Int, val picture: String) {
        val fetch = SnapshotFetch()
        val session = VitroImageCache.generation
        val startedAt = SystemClock.uptimeMillis()
    }

    private var pending: Request? = null

    private var box: PictureBox? = null
    private var posterFrame: Int? = null
    private val resize = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        if (posterFrame != streamFrames()) invalidate()
        else if (view.snapshotBox() != box) currentPicture()?.let(::load)
    }

    // hui-image uses CSS pixels times devicePixelRatio. Android already laid the image out in physical pixels.
    private fun View.snapshotBox(): PictureBox? {
        if (width <= 0 || height <= 0) return null
        fun bucket(px: Int) = ((px - 1) / PictureBox.STEP + 1) * PictureBox.STEP
        return PictureBox(bucket(width), bucket(height), fills, resources.displayLongerPx)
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
        box = null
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

    fun load(picture: String) {
        val uri = Uri.parse(picture)
        val proxy = uri.encodedPath?.startsWith("/api/camera_proxy/") == true &&
            VitroCardContext.sameOrigin(ctx.absoluteUrl(picture), ctx.haBase)
        val size = if (proxy) target?.snapshotBox() else null
        if (size != box || (!proxy && posterFrame != null)) invalidate()
        if (pending != null) return
        if (proxy) {
            if (posterFrame == null) target?.addOnLayoutChangeListener(resize)
            posterFrame = streamFrames()
            box = size ?: return
        }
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
            } else if (bitmap != null) onBitmap(bitmap) else onError()
        }
    }
}
