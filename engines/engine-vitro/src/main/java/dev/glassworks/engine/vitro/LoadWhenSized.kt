/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup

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
 * A newer load for the same view replaces a waiting one, and [cancel] drops one (the native view back first). A page torn
 * down while it waits (its view off the window by the next turn: VitroEngine's dispose) lets go of it and never loads;
 * one moved between parents in a pass keeps waiting. The waiting load lives on its view (a tag), so nothing outlives it.
 * There's no timeout: a page that's never laid out never loads, just as HA's page waits in a hidden tab. Main thread only.
 */
internal object LoadWhenSized {
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /** Runs [load] for [view] now if it can show it at its size, else once it can, in place of any load still waiting. */
    fun replace(view: View, load: () -> Unit) {
        cancel(view)
        val surface = surfaceIn(view)
        if (surface?.let(::showing) ?: sized(view)) return load()
        lateinit var cancel: () -> Unit
        // Only into a page on screen (`isShown`: visible all the way up to a window, so false once detached too). One
        // handed back (hidden) or torn down since is dropped, and the next hand-off replaces it.
        val run = Runnable { cancel(); if (view.isShown) load() }
        val disarm: () -> Unit = if (surface != null) {
            val callback = object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) = Unit
                override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    if (width > 0 && height > 0) { holder.removeCallback(this); view.post(run) }
                }
            }
            surface.holder.addCallback(callback)
            ({ surface.holder.removeCallback(callback) })
        } else {
            val listener = object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    if (r > l && b > t) { v.removeOnLayoutChangeListener(this); v.post(run) }
                }
            }
            view.addOnLayoutChangeListener(listener)
            ({ view.removeOnLayoutChangeListener(listener) })
        }
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) { main.post { if (!v.isAttachedToWindow) cancel() } }
        }
        view.addOnAttachStateChangeListener(detach)
        cancel = {
            disarm()
            view.removeOnAttachStateChangeListener(detach)
            view.removeCallbacks(run)
            if (view.getTag(R.id.vitro_load_when_sized) === cancel) view.setTag(R.id.vitro_load_when_sized, null)
        }
        view.setTag(R.id.vitro_load_when_sized, cancel)
    }

    /** Drops [view]'s waiting load, if any: it never runs. */
    @Suppress("UNCHECKED_CAST")
    fun cancel(view: View) = (view.getTag(R.id.vitro_load_when_sized) as? () -> Unit)?.invoke()

    /** Its size from its last layout, kept as it's moved between parents (detaching clears `isLaidOut`, not this). */
    private fun sized(view: View) = view.width > 0 && view.height > 0

    private fun showing(surface: SurfaceView) = surface.holder.surface?.isValid == true && !surface.holder.surfaceFrame.isEmpty

    private fun surfaceIn(view: View): SurfaceView? = when (view) {
        is SurfaceView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { surfaceIn(view.getChildAt(it)) }
        else -> null
    }
}
