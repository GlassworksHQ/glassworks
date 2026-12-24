/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.camera

/**
 * ha-camera-player's zoom-pan.ts at 20261125.1. Transform the viewport from its top left, but
 * constrain dragging to the actual picture (which can have black bars along either axis).
 */
internal class CameraZoom {
    var scale = 1f
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    private var width = 0f
    private var height = 0f
    var pictureWidth = 0f
        private set
    var pictureHeight = 0f
        private set

    fun fit(width: Float, height: Float, pictureWidth: Float, pictureHeight: Float) {
        // Relative to the centre of the old picture, preserve the point at the viewport centre.
        val cx = center(x, this.width, this.pictureWidth)
        val cy = center(y, this.height, this.pictureHeight)
        this.width = width
        this.height = height
        val fit = if (pictureWidth > 0 && pictureHeight > 0) minOf(width / pictureWidth, height / pictureHeight) else 0f
        this.pictureWidth = if (fit > 0) fit * pictureWidth else width
        this.pictureHeight = if (fit > 0) fit * pictureHeight else height
        move(width / 2 - (width / 2 + cx * this.pictureWidth) * scale,
            height / 2 - (height / 2 + cy * this.pictureHeight) * scale)
    }

    private fun center(offset: Float, span: Float, picture: Float): Float =
        if (picture > 0) ((span / 2 - offset) / scale - span / 2) / picture else 0f

    fun zoomAt(target: Float, px: Float, py: Float) {
        val next = target.coerceIn(1f, 5f)
        val ratio = next / scale
        scale = next
        move(px - (px - x) * ratio, py - (py - y) * ratio)
    }

    fun pan(dx: Float, dy: Float) = move(x + dx, y + dy)

    private fun move(left: Float, top: Float) {
        x = clamp(left, width, pictureWidth)
        y = clamp(top, height, pictureHeight)
    }

    private fun clamp(offset: Float, span: Float, picture: Float): Float {
        if (scale == 1f) return 0f
        val middle = span * (1f - scale) / 2
        val travel = ((picture * scale - span) / 2).coerceAtLeast(0f)
        return offset.coerceIn(middle - travel, middle + travel)
    }

    /** Left, top, width, height as fractions of the picture for the minimap. */
    fun visiblePart(): FloatArray {
        if (pictureWidth <= 0 || pictureHeight <= 0) return floatArrayOf(0f, 0f, 1f, 1f)
        val w = (width / (pictureWidth * scale)).coerceAtMost(1f)
        val h = (height / (pictureHeight * scale)).coerceAtMost(1f)
        val left = center(x, width, pictureWidth) + (1f - w) / 2
        val top = center(y, height, pictureHeight) + (1f - h) / 2
        return floatArrayOf(left.coerceIn(0f, 1f - w), top.coerceIn(0f, 1f - h), w, h)
    }
}
