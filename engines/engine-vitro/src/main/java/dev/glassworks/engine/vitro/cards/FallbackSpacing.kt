/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.text.Layout
import android.text.StaticLayout
import dev.glassworks.platform.Platform

/** This builder with fallback line spacing where Android has it, as a TextView lays text out (API 28). */
internal fun StaticLayout.Builder.withFallbackSpacing(): StaticLayout.Builder =
    Platform.withFallbackSpacing(this)

/**
 * A single elegant line can draw beyond its primary font metrics, notably Thai vowels on API 29.
 * Keep the row's vertical space, but never expose a second line of a squeezed name.
 */
internal val Layout.usesRowClip: Boolean get() = lineCount == 1 && paint.isElegantTextHeight

/** The horizontal clip stays at the CSS box, even when a squeezed RTL name starts elsewhere. */
internal fun Layout.drawRowLine(canvas: Canvas, left: Int, top: Int, width: Int, height: Int, rowHeight: Int, clipLeft: Int = left) {
    canvas.save()
    if (usesRowClip) canvas.clipRect(clipLeft, 0, clipLeft + width, rowHeight)
    else canvas.clipRect(clipLeft, top, clipLeft + width, top + height)
    canvas.translate(left.toFloat(), top.toFloat())
    draw(canvas)
    canvas.restore()
}
