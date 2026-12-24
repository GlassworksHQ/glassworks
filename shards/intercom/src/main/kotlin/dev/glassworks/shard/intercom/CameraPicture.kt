/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import dev.glassworks.shard.CameraFrame
import dev.glassworks.shard.CameraPlane

/** How the camera's picture goes out: [width] x [height] once it's upright and shrunk [shrink] times each way. */
data class SendSize(val width: Int, val height: Int, val shrink: Int, val left: Int, val top: Int) {
    companion object {
        private const val BLOCK = 16
        private const val MOST = 4

        /**
         * For a [width] x [height] frame turned [degrees], at most [maxPixels]. Both sides come out in whole
         * macroblocks, cut evenly from the edges: some encoders refuse anything else. Null when nothing fits.
         */
        fun of(width: Int, height: Int, degrees: Int, maxPixels: Int): SendSize? {
            var shrink = 1
            while ((width / shrink) * (height / shrink) > maxPixels) {
                shrink *= 2
                if (shrink > MOST) return null
            }
            val sideways = degrees % 180 != 0
            val w = (if (sideways) height else width) / shrink
            val h = (if (sideways) width else height) / shrink
            val outW = w / BLOCK * BLOCK
            val outH = h / BLOCK * BLOCK
            if (outW == 0 || outH == 0) return null
            // Even, so the chroma planes, at half the size, are cut at the same place.
            return SendSize(outW, outH, shrink, (w - outW) / 4 * 2, (h - outH) / 4 * 2)
        }
    }
}

/** A camera frame's bytes, kept past the frame. One is used again for every frame of a call. */
internal class CameraPicture {
    var width = 0; private set
    var height = 0; private set
    var degrees = 0; private set
    val y = Plane()
    val u = Plane()
    val v = Plane()

    class Plane {
        var bytes = ByteArray(0); private set
        var stride = 0; private set
        var pixel = 1; private set

        fun copy(from: CameraPlane) {
            val src = from.buffer
            val n = src.remaining()
            if (bytes.size != n) bytes = ByteArray(n)
            src.get(bytes)
            stride = from.rowStride
            pixel = from.pixelStride
        }

        fun at(x: Int, y: Int) = bytes[y * stride + x * pixel].toInt() and 0xFF
    }

    fun copy(frame: CameraFrame) {
        width = frame.width
        height = frame.height
        degrees = frame.rotationDegrees
        listOf(y, u, v).zip(frame.planes).forEach { (to, from) -> to.copy(from) }
    }

    /** Small, upright and mirrored, as people expect to see themselves: at most [side] pixels on its longer side. */
    fun selfView(side: Int): SelfView {
        val sideways = degrees % 180 != 0
        val w = if (sideways) height else width
        val h = if (sideways) width else height
        val step = maxOf(1, (maxOf(w, h) + side - 1) / side)
        val outW = w / step
        val outH = h / step
        val argb = IntArray(outW * outH)
        var at = 0
        for (row in 0 until outH) {
            val uy = row * step
            for (column in 0 until outW) {
                val ux = w - 1 - column * step
                // Where that upright sample is in the frame as the camera took it.
                val sx = when (degrees) { 90 -> uy; 180 -> width - 1 - ux; 270 -> width - 1 - uy; else -> ux }
                val sy = when (degrees) { 90 -> height - 1 - ux; 180 -> height - 1 - uy; 270 -> ux; else -> uy }
                argb[at++] = rgb(y.at(sx, sy), u.at(sx / 2, sy / 2) - 128, v.at(sx / 2, sy / 2) - 128)
            }
        }
        return SelfView(outW, outH, argb)
    }

    /** BT.601, limited range, in 8-bit fixed point. */
    private fun rgb(luma: Int, cb: Int, cr: Int): Int {
        val l = 298 * (luma - 16) + 128
        fun c(value: Int) = (value shr 8).coerceIn(0, 255)
        return (0xFF shl 24) or (c(l + 409 * cr) shl 16) or (c(l - 100 * cb - 208 * cr) shl 8) or c(l + 516 * cb)
    }
}
