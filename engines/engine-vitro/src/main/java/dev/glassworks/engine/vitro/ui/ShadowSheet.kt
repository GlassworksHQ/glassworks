/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.TargetApi
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import dev.glassworks.platform.Platform

/** A recording of what's drawn ([CardShadows.Sheet]), where [Platform.hasRenderNode]. */
@TargetApi(Build.VERSION_CODES.Q)
internal class Kept {
    private val node = RenderNode("card-shadows").apply { clipToBounds = false }

    fun draw(canvas: Canvas, bounds: Rect, stale: Boolean, shadows: (Canvas) -> Unit) {
        node.setPosition(0, 0, bounds.right, bounds.bottom)
        // Android can have thrown it away, short of memory.
        if (stale || !node.hasDisplayList()) {
            try { shadows(node.beginRecording()) } finally { node.endRecording() }
        }
        canvas.drawRenderNode(node)
    }
}

/**
 * Whether the shadow of a card at [box], moved as [matrix] says, shows outside a view of [w] x [h] px that it's drawn in: in the middle of
 * the first px there, on any side. One too faint to see doesn't count, nor does a card that isn't straight get its faint part left out.
 */
internal fun BoxShadows.showsPast(box: RectF, matrix: Matrix?, w: Int, h: Int): Boolean {
    val by = reach.toFloat()
    if (matrix != null) return !RectF(0f, 0f, w.toFloat(), h.toFloat()).contains(RectF(-by, -by, box.width() + by, box.height() + by).also(matrix::mapRect))
    // Most cards are nowhere near an edge.
    if (box.left >= by && box.top >= by && box.right + by <= w && box.bottom + by <= h) return false
    fun shows(l: Float, t: Float, r: Float, b: Float) = strength(box, RectF(l, t, r, b)) >= CardShadows.FAINTEST
    return shows(-FAR, -FAR, -0.5f, FAR) || shows(w + 0.5f, -FAR, FAR, FAR) || shows(-FAR, -FAR, FAR, -0.5f) || shows(-FAR, h + 0.5f, FAR, FAR)
}

/** Past any page. */
private const val FAR = 1e6f
