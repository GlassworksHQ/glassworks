/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import dev.glassworks.ui.QuietCard

internal class NotificationCard(owner: NotificationOverlay) : QuietCard(owner.context, owner.motion) {
    var block: ViewInCard? = null

    override fun keepsGesture(e: MotionEvent): Boolean {
        val view = block ?: return false
        // The scroller clips the dashboard block. Its offscreen part can extend behind the header.
        val bounds = Rect()
        if (!view.getLocalVisibleRect(bounds)) return false
        offsetDescendantRectToMyCoords(view, bounds)
        return bounds.contains(e.x.toInt(), e.y.toInt())
    }
}

internal class House(context: Context, ink: Int) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.STROKE
        strokeWidth = 1.3f
        strokeJoin = Paint.Join.ROUND
    }
    private val roof = Path().apply {
        moveTo(2f, 7f); lineTo(8f, 2f); lineTo(14f, 7f); lineTo(14f, 14f)
        lineTo(10f, 14f); lineTo(10f, 10f); lineTo(6f, 10f); lineTo(6f, 14f); lineTo(2f, 14f); close()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.scale(width / 16f, height / 16f)
        canvas.drawPath(roof, pen)
    }
}
