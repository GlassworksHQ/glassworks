/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.VitroView

/**
 * The native dashboard as it was when a page went to HA's frontend (#1905): what the page's capture answers until the
 * fallback paints.
 *
 * The core asks for a picture as a page change starts (MainActivity.holdPage) and holds it on screen, with its loading
 * bar, until the new page is ready. The fallback is put in front empty, so without this picture the core covered the
 * panel with its full "Connecting to Home Assistant" screen for as long as HA's frontend took to load in a fresh
 * session: a doorbell notification's view, ~15 s on a panel.
 *
 * Taken ([take]) before a new fallback page covers the dashboard (its view starts shown), handed over once
 * ([handOver]), and dropped when the fallback paints or the native view comes back ([drop]). None while an island
 * shows: `View.draw` leaves its GeckoView surface out, and the picture would have blank holes where its cards are
 * (#1913 review), so the core shows its connecting screen there, as before. Main thread.
 */
internal class HandoffPicture(
    private val container: View,
    private val native: VitroView,
    private val log: (String) -> Unit,
) {
    private var held: Bitmap? = null

    /** Takes the picture of the dashboard on screen, or none when it isn't on screen or shows an island. */
    fun take() {
        held = when {
            native.visibility != View.VISIBLE -> null
            showsIslandSurface(native) -> null.also { log("No picture of the dashboard to hold: it shows an island, which a picture leaves out") }
            else -> draw()
        }
    }

    /** The picture taken, once: the core holds it, and a later capture before the paint gets none. */
    fun handOver(): Bitmap? = held.also { held = null }

    fun drop() {
        held = null
    }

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

    companion object {
        /** An island's GeckoView surface is on screen under [root]. */
        fun showsIslandSurface(root: View): Boolean = when (root) {
            is SurfaceView -> root.isShown
            is ViewGroup -> (0 until root.childCount).any { showsIslandSurface(root.getChildAt(it)) }
            else -> false
        }
    }
}
