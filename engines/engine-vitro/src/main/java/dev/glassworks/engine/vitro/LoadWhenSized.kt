/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import java.util.WeakHashMap

/**
 * Holds HA's page back from the fallback until the fallback can show it at its size (#2884).
 *
 * **Why.** HA's frontend reads the window's size as it boots. `ha-adaptive-dialog` takes a bottom sheet for a window
 * under 870×500 CSS px when it connects, and a `?more-info-entity-id=` deep link connects it during HA's boot.
 * GeckoView's window takes its size from its surface (`surfaceChanged`). That callback comes on the first traversal
 * after the view is laid out. The first hand-off creates the view in the same pass that loads the page, so on a busy
 * main thread HA could boot in a 0×0 window and open the dialog as a full-window sheet.
 *
 * **When a load runs:**
 * - A view holding a [SurfaceView] (GeckoView's) loads once that surface has a size, a turn after the surface's own
 *   callbacks.
 * - A view without one (a TextureView, the legacy engine's WebView) loads once it's laid out at a size.
 * - A view already showing loads at once.
 *
 * A newer load for the same view replaces a waiting one. There's no timeout: a page that's never laid out never loads,
 * just as HA's page waits in a hidden tab. Main thread only.
 */
internal object LoadWhenSized {
    /** Each view's waiting load, as the call that cancels it. */
    private val waiting = WeakHashMap<View, () -> Unit>()

    /** Runs [load] for [view] now if it can show it at its size, else once it can, in place of any load still waiting. */
    fun replace(view: View, load: () -> Unit) {
        waiting.remove(view)?.invoke()
        val surface = surfaceIn(view)
        if (surface?.let(::showing) ?: sized(view)) return load()
        lateinit var cancel: () -> Unit
        val run = Runnable { cancel(); load() }
        cancel = if (surface != null) {
            val callback = object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) = Unit
                override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    if (width > 0 && height > 0) { holder.removeCallback(this); view.post(run) }
                }
            }
            surface.holder.addCallback(callback)
            ({ surface.holder.removeCallback(callback); done(view, run, cancel) })
        } else {
            val listener = object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    if (r > l && b > t) { v.removeOnLayoutChangeListener(this); v.post(run) }
                }
            }
            view.addOnLayoutChangeListener(listener)
            ({ view.removeOnLayoutChangeListener(listener); done(view, run, cancel) })
        }
        waiting[view] = cancel
    }

    private fun done(view: View, run: Runnable, cancel: () -> Unit) {
        view.removeCallbacks(run)
        if (waiting[view] === cancel) waiting.remove(view)
    }

    /** Its size from its last layout, kept as it's moved between parents (detaching clears `isLaidOut`, not this). */
    private fun sized(view: View) = view.width > 0 && view.height > 0

    private fun showing(surface: SurfaceView) = surface.holder.surface?.isValid == true && !surface.holder.surfaceFrame.isEmpty

    private fun surfaceIn(view: View): SurfaceView? = when (view) {
        is SurfaceView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { surfaceIn(view.getChildAt(it)) }
        else -> null
    }
}
