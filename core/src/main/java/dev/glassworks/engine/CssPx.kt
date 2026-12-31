/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import kotlin.math.max
import kotlin.math.roundToInt

/** The dashboard's CSS px on this screen. Its pages, web and Vitro's own, all have GeckoView's (#4880). */
object CssPx {
    /**
     * Device px in a CSS px where Android's scale is [density], or the app's [zoom] when it's set. Gecko counts in app units, 60 to a CSS px,
     * and has a whole number of them in a device px: at 420 dpi 23, so its CSS px is 60/23 device px, 2.609, where Android's dp is
     * 2.625. The same at 160, 240, 320 and 480 dpi.
     */
    fun scale(density: Float, zoom: Float = 0f): Float = 60f / max(1, (60f / (if (zoom > 0f) (zoom * 160f).roundToInt() / 160f else density)).roundToInt())
}
