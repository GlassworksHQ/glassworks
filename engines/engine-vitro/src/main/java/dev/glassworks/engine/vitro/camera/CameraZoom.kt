/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.camera

internal class CameraZoom {
    var scale = 1f
    var x = 0f
    var y = 0f
    fun fit(width: Float, height: Float, pictureWidth: Float, pictureHeight: Float) {}
    fun zoomAt(target: Float, px: Float, py: Float) {}
    fun pan(dx: Float, dy: Float) {}
    fun visiblePart() = floatArrayOf(0f, 0f, 1f, 1f)
}
