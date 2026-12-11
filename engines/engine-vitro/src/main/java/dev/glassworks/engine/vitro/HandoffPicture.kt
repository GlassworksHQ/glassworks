/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.ui.VitroView

/**
 * The native dashboard's picture, what the page's capture answers while the native view is on screen (#1905).
 *
 * The core asks for a picture as a page change starts (MainActivity.holdPage) and holds it on screen until the new page
 * is ready. Handing a page to HA's frontend, the native view stays on screen over it until it paints ([HandoffCurtain],
 * #1892), so the picture is the native view drawn as it is: never null for an empty fallback, which had the core cover
 * the panel with its full "Connecting to Home Assistant" screen (a doorbell notification's view, ~15 s on a panel).
 * An island's GeckoView surface isn't in it (`View.draw` leaves it out). Main thread.
 */
internal class HandoffPicture(
    private val container: View,
    private val native: VitroView,
    private val log: (String) -> Unit,
) {
    /** The native dashboard as it is drawn now, or null with no size yet (or no memory for one). */
    fun draw(): Bitmap? {
        val w = container.width
        val h = container.height
        if (w <= 0 || h <= 0) return null
        return runCatching {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
                // With the screen off the cards wait: they're brought up to date for this picture alone.
                native.drawCurrent { container.draw(Canvas(b)) }
            }
        }.onFailure { log("No picture of the native dashboard: $it") }.getOrNull()
    }
}
