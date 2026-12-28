/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import org.robolectric.util.ReflectionHelpers

/**
 * [activity]'s content, counting the frames its views ask for. Robolectric never draws a window and calls it hidden, so
 * this one says it is shown and draws itself at the next frame's time: only a view that was drawn asks again.
 */
class CountedWindow(activity: Activity) : FrameLayout(activity) {
    var frames = 0
    val invalidated = LinkedHashSet<View>()
    private var waiting = false
    private val canvas = Canvas(Bitmap.createBitmap(1_000, 1_000, Bitmap.Config.ARGB_8888))

    init {
        activity.setContentView(this)
        val window = ReflectionHelpers.getField<Any>(this, "mAttachInfo")
        ReflectionHelpers.setField(window, "mWindowVisibility", View.VISIBLE)
    }

    @Deprecated("Deprecated in Java")
    override fun invalidateChildInParent(location: IntArray?, dirty: android.graphics.Rect?): android.view.ViewParent? {
        scheduleDraw()
        @Suppress("DEPRECATION")
        return super.invalidateChildInParent(location, dirty)
    }

    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        invalidated += target
        scheduleDraw()
    }

    private fun scheduleDraw() {
        if (waiting) return
        waiting = true
        postDelayed({ waiting = false; frames++; draw(canvas) }, 16)
    }
}
