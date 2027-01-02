/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.view.View
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Where the video pane and the panel's screens meet, one per process. The running pane [attach]es its
 * [VideoControls] and [publish]es what to show; the overlay reads [state] and sends its buttons back through
 * [controls]. While the pane is off, [controls] is null and the state is idle.
 *
 * Thread-safe. The controller publishes on the main thread, so listeners hear it there.
 */
class VideoHub {
    @Volatile var state = VideoState()
        private set
    @Volatile var controls: VideoControls? = null
        private set
    private val listeners = CopyOnWriteArrayList<(VideoState) -> Unit>()

    /** The player stands aside now ([VideoControls.stepAside]): a pane that starts meanwhile knows it too. */
    @Volatile var aside = false
        private set

    /** Main thread. */
    fun stepAside(on: Boolean) {
        aside = on
        controls?.stepAside(on)
    }

    /** Where the picture goes: the overlay's surface while the activity shows it. Main thread. */
    var surface: View? = null
        private set

    /** The running pane's engine takes the surface (main thread). */
    @Volatile var onSurface: ((View?) -> Unit)? = null

    /** The overlay's surface, or null when it goes. Main thread. */
    fun surface(v: View?) {
        surface = v
        onSurface?.invoke(v)
    }

    /**
     * The overlay that showed [v] went away. Only if it is still the one in use: a recreated activity's new overlay
     * can attach its surface before the old one's goes, and the picture must stay on the new one.
     */
    fun detachSurface(v: View) { if (surface === v) surface(null) }

    fun addListener(l: (VideoState) -> Unit) { listeners += l }
    fun removeListener(l: (VideoState) -> Unit) { listeners -= l }

    fun attach(c: VideoControls) { controls = c }

    /** The pane stopped. Its controller publishes the idle state itself, on the main thread. */
    fun detach(c: VideoControls) {
        if (controls === c) controls = null
    }

    @Synchronized
    fun publish(s: VideoState) {
        state = s
        for (l in listeners) runCatching { l(s) }
    }
}
