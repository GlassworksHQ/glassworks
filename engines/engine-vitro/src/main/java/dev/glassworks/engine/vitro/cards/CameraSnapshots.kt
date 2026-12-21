/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.os.SystemClock
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache

/** Only the current request can deliver a still or end the wait for it. All callbacks run on the main thread. */
internal class CameraSnapshots(
    private val ctx: VitroCardContext,
    private val streamFrames: () -> Int,
    private val onBitmap: (Bitmap) -> Unit,
    private val onError: () -> Unit,
) {
    private class Request(val frame: Int) {
        val session = VitroImageCache.generation
        val startedAt = SystemClock.uptimeMillis()
    }

    private var pending: Request? = null

    private fun Request.current() = session == VitroImageCache.generation && frame == streamFrames()

    fun invalidate() {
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
        val request = Request(streamFrames())
        pending = request
        val sep = if ('?' in picture) '&' else '?'
        ctx.loadImage("$picture${sep}t=${System.currentTimeMillis()}") { bitmap ->
            if (pending !== request) return@loadImage
            invalidate()
            // A newer stream frame wins. A session clear delivers null even on success.
            if (!request.current()) return@loadImage
            if (bitmap != null) onBitmap(bitmap) else onError()
        }
    }
}
