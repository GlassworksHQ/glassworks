/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.util.Log
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.PanelExtensions
import dev.glassworks.engine.ViewProblem
import dev.glassworks.screen.SaverView

/**
 * The dashboard view over a screensaver (#3923), whichever shard draws that. The shard isn't told and gets none of it:
 * the page makes the cards, and Core puts them in its own layer above the shard's view. When they can't be made, the
 * screensaver stays as it is and the Screen page says why ([SaverView.problem]). Main thread.
 */
internal class IdleView(private val prefs: KioskPrefs, private val page: PanelExtensions.Page) {
    /** Opens the view over what's in [layer], until what this returns is closed; null when none is set. */
    fun open(layer: FrameLayout): AutoCloseable? {
        val dp = layer.resources.displayMetrics.density
        val screen = (layer.rootView.width.takeIf { it > 0 } ?: layer.resources.displayMetrics.widthPixels) / dp
        val block = SaverView.block(prefs, screen.toInt()) ?: return null
        val at = prefs.saverViewAt
        return object : AutoCloseable {
            private var closed = false
            private var opened: AutoCloseable? = null
            private var shown: View? = null
            private val retry = Runnable { ask() }

            fun ask() {
                opened?.close()
                opened = page.openBlock(block) { view, problem ->
                    if (closed) return@openBlock
                    if (problem != SaverView.problem) Log.i(TAG, "The view over the screensaver: ${problem ?: "shown"}")
                    SaverView.problem = problem
                    if (view != null) {
                        shown = view
                        // The block has room of its own round the cards.
                        val width = if (at == SaverView.At.FULL) -1 else ((block.widthDp + 2 * INSET_DP) * dp).toInt()
                        layer.addView(view, FrameLayout.LayoutParams(width, WRAP_CONTENT, at.gravity))
                    } else if (problem == ViewProblem.OFFLINE) {
                        // Home Assistant may be starting again.
                        layer.postDelayed(retry, RETRY_MS)
                    }
                }
            }

            override fun close() {
                closed = true
                layer.removeCallbacks(retry)
                shown?.let(layer::removeView)
                opened?.close()
            }
        }.also { it.ask() }
    }

    companion object {
        private const val TAG = "Glassworks.IdleView"
        const val RETRY_MS = 30_000L

        /** The room a block keeps round its cards ([dev.glassworks.engine.Page.openBlock]'s view). */
        const val INSET_DP = 24
    }
}
