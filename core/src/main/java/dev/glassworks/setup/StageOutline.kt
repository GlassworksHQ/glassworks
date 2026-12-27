/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import dev.glassworks.setup.StagePaint.Pose
import kotlin.math.sqrt

/** A face and its underside, with the light placed in the coordinates used to draw them. */
internal interface StageFace {
    val p: Pose
    fun draw(c: Canvas, ink: Paint, depth: Float)
    fun depth(pixels: Float) = pixels
    fun vertical(m: Matrix, top: Float, bottom: Float) {
        m.setScale(1f, (bottom - top).coerceAtLeast(1f))
        m.postTranslate(0f, top)
    }
}

/** A lying piece that changes size. Android 8 can draw a tilted square without uploading a mask. */
internal class StageSquare : StageFace {
    override val p = Pose()

    override fun draw(c: Canvas, ink: Paint, depth: Float) {
        val side = p.v[0]
        val r = side * p.v[6]
        c.drawRoundRect(depth, depth, side + depth, side + depth, r, r, ink)
    }

    // Down the screen is along the square's diagonal. One unit along each axis moves
    // the tilted square down by 1 / cos(30°) pixels.
    override fun depth(pixels: Float) = pixels * StagePaint.COS30
    override fun vertical(m: Matrix, top: Float, bottom: Float) {
        m.setRotate(-45f)
        m.preScale(1f, (bottom - top).coerceAtLeast(1f) * sqrt(2f))
        m.postTranslate(top, top)
    }
}

/**
 * Android 8 can reuse a path's mask until the path changes. Keep the face and, when needed, the
 * underside of one piece of glass at drawing size. Scaling a smaller mask would soften the edges.
 */
internal class StageOutline(at: Pose) : StageFace {
    override val p = Pose().set(at)
    val path = Path()
    private var back: Path? = null
    private var depth = Float.NaN

    init { trace(path, 0f) }

    /** The two edge vectors and the corner radii give the shape. Check the pixel grid on Skia, too. */
    fun fit(at: Pose, subpixels: Boolean) {
        val a = p.v
        val b = at.v
        if (a[0] == b[0] && a[1] == b[1] && a[2] == b[2] && a[3] == b[3] && a[6] == b[6] && a[7] == b[7]) {
            if (subpixels || (a[4] - b[4]) % 1f == 0f && (a[5] - b[5]) % 1f == 0f) return
        }
        p.set(at)
        trace(path, 0f)
        depth = Float.NaN
    }

    override fun draw(c: Canvas, ink: Paint, depth: Float) {
        c.drawPath(if (depth == 0f) path else under(depth), ink)
    }

    private fun under(dy: Float): Path {
        val side = back ?: Path().also { back = it }
        if (depth != dy) {
            trace(side, dy)
            depth = dy
        }
        return side
    }

    private fun trace(path: Path, dy: Float) {
        val v = p.v
        val rx = v[6]; val ry = v[7]
        val kx = rx * ROUND; val ky = ry * ROUND
        fun x(s: Float, t: Float) = v[4] + s * v[0] + t * v[2]
        fun y(s: Float, t: Float) = v[5] + dy + s * v[1] + t * v[3]
        fun to(s: Float, t: Float) = path.lineTo(x(s, t), y(s, t))
        fun curve(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) = path.cubicTo(x(a, b), y(a, b), x(c, d), y(c, d), x(e, f), y(e, f))
        path.rewind()
        path.moveTo(x(rx, 0f), y(rx, 0f))
        to(1 - rx, 0f); curve(1 - kx, 0f, 1f, ky, 1f, ry)
        to(1f, 1 - ry); curve(1f, 1 - ky, 1 - kx, 1f, 1 - rx, 1f)
        to(rx, 1f); curve(kx, 1f, 0f, 1 - ky, 0f, 1 - ry)
        to(0f, ry); curve(0f, ky, kx, 0f, rx, 0f)
        path.close()
    }

    private companion object {
        const val ROUND = .4477f
    }
}
