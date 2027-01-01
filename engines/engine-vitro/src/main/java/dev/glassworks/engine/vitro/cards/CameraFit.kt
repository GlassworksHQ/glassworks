/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.camera.CameraFitFrame
import dev.glassworks.engine.vitro.camera.CameraStreamKind

/** How a live camera's picture goes into its card. */
internal class CameraFit(
    /** The card's `fit_mode` (null: CSS's default for the element). */
    val mode: String? = null,
    /** A hui-image without an `aspect_ratio`: MJPEG keeps its own shape in it ([CameraFitFrame.NATURAL]). */
    private val mjpegOwnShape: () -> Boolean = { false },
) {
    /** The fit of a picture shown as [kind]'s. */
    fun of(kind: CameraStreamKind): String = CameraFitFrame.fitFor(mode, kind, mjpegOwnShape())
}
