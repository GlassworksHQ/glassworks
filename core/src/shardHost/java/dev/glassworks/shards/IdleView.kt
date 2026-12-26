/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.PanelExtensions
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import dev.glassworks.screen.SaverView

/**
 * The dashboard view over a screensaver (#3923), whichever shard draws that. The shard isn't told and gets none of it:
 * the page makes the cards, and Core puts them in its own layer above the shard's view. When they can't be made, the
 * screensaver stays as it is and the Screen page says why ([SaverView.problem]). Main thread.
 */
internal class IdleView(private val prefs: KioskPrefs, private val page: PanelExtensions.Page) {
    /** The view on screen now. */
    private var target: ViewBlock.TapTarget? = null

    /** Whether a button of the view is here, in the window's px: that tap is its own, and the screensaver stays. */
    fun takesTap(x: Float, y: Float): Boolean = target?.takesTap(x, y) == true

    /** Opens the view over what's in [layer], until what this returns is closed; null when none is set. */
    fun open(layer: FrameLayout): AutoCloseable? {
        val dp = layer.resources.displayMetrics.density
        val screen = (layer.rootView.width.takeIf { it > 0 } ?: layer.resources.displayMetrics.widthPixels) / dp
        val block = SaverView.block(prefs, screen.toInt())?.copy(taps = ViewBlock.Taps { layer.performClick() }) ?: return null
        val at = prefs.saverViewAt
        return object : AutoCloseable {
            private var closed = false

            /** Its own: a view's [View.removeCallbacks] reaches nothing once the view is off the screen, as [layer] is by the time this closes. */
            private val later = Handler(Looper.getMainLooper())
            private var opened: AutoCloseable? = null
            private var shown: View? = null
            private val retry = Runnable { ask() }
            private var step = 0
            private val drift = Runnable { move() }

            /** Bright text in one place all night can stay on some screens as a shadow, so the view never stands long in one. */
            private fun move() {
                if (closed) return
                val (x, y) = DRIFT[step++ % DRIFT.size]
                shown?.apply { translationX = x * dp; translationY = y * dp }
                later.postDelayed(drift, DRIFT_MS)
            }

            fun ask() {
                if (closed) return
                later.removeCallbacks(retry)
                opened?.close()
                opened = page.openBlock(block) { view, problem ->
                    if (closed) return@openBlock
                    if (problem != SaverView.problem) Log.i(TAG, "The view over the screensaver: ${problem ?: "shown"}")
                    SaverView.problem = problem
                    later.removeCallbacks(retry)
                    later.removeCallbacks(drift)
                    shown?.let(layer::removeView)
                    shown = null
                    target = view as? ViewBlock.TapTarget
                    if (view != null) {
                        shown = view
                        // TalkBack stops at the view too, and its double tap closes the screensaver there as anywhere.
                        view.setOnClickListener { layer.performClick() }
                        // The block has room of its own round the cards.
                        val width = if (at == SaverView.At.FULL) -1 else ((block.widthDp + 2 * INSET_DP) * dp).toInt()
                        layer.addView(view, FrameLayout.LayoutParams(width, WRAP_CONTENT, at.gravity))
                        move()
                    } else if (problem == ViewProblem.OFFLINE) {
                        // Home Assistant may be starting again.
                        later.postDelayed(retry, RETRY_MS)
                    }
                }
            }

            override fun close() {
                closed = true
                later.removeCallbacks(retry)
                later.removeCallbacks(drift)
                shown?.let(layer::removeView)
                target = null
                opened?.close()
            }
        }.also { it.ask() }
    }

    companion object {
        private const val TAG = "Glassworks.IdleView"
        const val RETRY_MS = 30_000L

        /** How long the view stands in one place, and its places round its own, in dp: well inside the room it keeps ([INSET_DP]). */
        const val DRIFT_MS = 60_000L
        private val DRIFT = listOf(0f to 0f, 4f to 0f, 4f to 4f, 0f to 4f, -4f to 4f, -4f to 0f, -4f to -4f, 0f to -4f, 4f to -4f)

        const val INSET_DP = SaverView.INSET_DP
    }
}
