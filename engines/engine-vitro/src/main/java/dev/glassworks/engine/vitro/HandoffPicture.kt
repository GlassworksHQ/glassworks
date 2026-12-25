/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.view.View
import dev.glassworks.engine.Page
import dev.glassworks.engine.ShowsPrivate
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
    /**
     * What the panel shows now, for the core to hold on screen: [frontend]'s own picture (HA's page, null while the native
     * view has the panel) once it has painted and nothing covers it, else the native view's.
     */
    fun capture(frontend: Page?, trip: HandoffTrip, main: Handler, done: (Bitmap?) -> Unit) {
        when {
            // HA's page is on screen only while the native view doesn't cover it. Before its first paint it's empty.
            frontend != null && !trip.curtain.covering -> if (trip.painted) frontend.capture(done) else main.post { done(null) }
            // Coming back, the native view fades in over HA's page: a drawing leaves the page's surface out.
            trip.curtain.step == HandoffCurtain.Step.RETURNING -> main.post { done(null) }
            else -> main.post { done(draw()) }
        }
    }

    /** The native dashboard as it is drawn now, or null with no size yet (or no memory for one), or while something [ShowsPrivate] is on it. */
    fun draw(): Bitmap? {
        val w = container.width
        val h = container.height
        if (w <= 0 || h <= 0 || ShowsPrivate.on(container)) return null
        return runCatching {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
                // With the screen off the cards wait: they're brought up to date for this picture alone.
                native.drawCurrent { container.draw(Canvas(b)) }
            }
        }.onFailure { log("No picture of the native dashboard: $it") }.getOrNull()
    }
}
