/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup

/**
 * Android keeps asking the whole window for its transparent region after a SurfaceView leaves.
 * The opaque decor usually hands Vitro an empty region. Ordinary views can only subtract from it,
 * but a SurfaceView below the window (for example an island) can add its bounds back with UNION.
 *
 * A request arrives with the direct child on its path. Find surfaces in that branch on request,
 * not on each layout. SurfaceView requests again on every attach, including a cached page's return.
 */
internal class DashboardSurfaces : View.OnAttachStateChangeListener {
    private val attached = mutableSetOf<SurfaceView>()

    fun requested(child: View?) {
        when (child) {
            is SurfaceView -> if (child.isAttachedToWindow && attached.add(child)) child.addOnAttachStateChangeListener(this)
            is ViewGroup -> for (i in 0 until child.childCount) requested(child.getChildAt(i))
        }
    }

    fun hasSurface(): Boolean = attached.isNotEmpty()

    override fun onViewAttachedToWindow(v: View) = Unit

    override fun onViewDetachedFromWindow(v: View) {
        v.removeOnAttachStateChangeListener(this)
        if (v is SurfaceView) attached.remove(v)
    }
}
