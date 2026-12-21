/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.os.SystemClock
import dev.glassworks.engine.vitro.ui.SnapshotFetch
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache

/** Only the current request can deliver a still or end the wait for it. All callbacks run on the main thread. */
internal class CameraSnapshots(
    private val ctx: VitroCardContext,
    private val currentPicture: () -> String?,
    private val streamFrames: () -> Int,
    private val onBitmap: (Bitmap) -> Unit,
    private val onError: () -> Unit,
) {
    private class Request(val frame: Int, val picture: String) {
        val fetch = SnapshotFetch()
        val session = VitroImageCache.generation
        val startedAt = SystemClock.uptimeMillis()
    }

    private var pending: Request? = null

    private fun Request.current() = session == VitroImageCache.generation && frame == streamFrames()

    fun invalidate() {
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
        if (pending != null) return
        val request = Request(streamFrames(), picture)
        pending = request
        val sep = if ('?' in picture) '&' else '?'
        ctx.loadSnapshot("$picture${sep}t=${System.currentTimeMillis()}", request.fetch) { bitmap ->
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
