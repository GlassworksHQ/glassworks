/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.view.PixelCopy
import android.view.View
import android.view.Window

/**
 * A copy of what a window shows, from the screen's own surface: video, blur and hardware pictures included, which a
 * drawing of its views leaves out. A SurfaceView's place in it is see-through (its picture is a surface of its own).
 * Android 8 and newer; before that [copy] says no.
 */
object WindowPicture {
    /** Fills [into], scaled to it, with [view]'s place in [window], and calls [done] on [on]'s thread: false when Android has no picture now. */
    fun copy(window: Window, view: View, into: Bitmap, on: Handler, done: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return done(false)
        // Thrown for a window with no surface yet, or one just gone.
        try {
            // Not the whole window: a status bar over it would push the picture down, and a touch on it to the wrong place.
            val at = IntArray(2).also(view::getLocationInWindow)
            PixelCopy.request(window, Rect(at[0], at[1], at[0] + view.width, at[1] + view.height), into, { done(it == PixelCopy.SUCCESS) }, on)
        } catch (_: IllegalArgumentException) {
            done(false)
        }
    }
}
