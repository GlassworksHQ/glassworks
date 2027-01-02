/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.FrameLayout
import dev.glassworks.platform.Platform
import dev.glassworks.shard.FullScreen
import dev.glassworks.shard.FullScreenHost

/**
 * The one shard screen over the dashboard ([FullScreenHost]). It sits above the screensaver and below the shards' overlays
 * and every layer of the panel's own, so nothing that matters more can end up behind it. Main thread.
 */
class FullScreens(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var root: FrameLayout? = null
    private var changed: () -> Unit = {}
    private var owner: Host? = null
    private var screen: FullScreen? = null
    private var frame: FrameLayout? = null
    private val limits = HashMap<String, PerMinute>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** A shard's screen covers the page now. */
    val showing: Boolean get() = frame != null

    /** The activity's [root]. A screen a shard still wants comes back in it. [changed] runs when [showing] does. */
    fun attach(root: FrameLayout, changed: () -> Unit) {
        this.root?.let(::detach)
        this.root = root
        this.changed = changed
        if (screen != null) place()
    }

    /** The activity is going: its views with it, but not what the shard wants to show. */
    fun detach(root: FrameLayout) {
        if (this.root !== root) return
        remove()
        this.root = null
        changed = {}
    }

    /** Back closes it, as a person would. */
    fun back(): Boolean {
        if (!showing) return false
        val by = owner ?: return false
        val gone = screen ?: return false
        end()
        by.guard { gone.onDismissed() }
        return true
    }

    /** Puts [screen]'s view up, if there's an activity for it. False when the shard failed to make one. */
    private fun place(): Boolean {
        val root = root ?: return true
        val by = owner ?: return false
        val wanted = screen ?: return false
        val layer = FrameLayout(root.context).apply {
            elevation = ELEVATION_DP * resources.displayMetrics.density
            setBackgroundColor(Color.BLACK)
            isClickable = true // what the shard's view leaves alone never reaches the dashboard under it
            isFocusable = true // Android 6 and 7 don't conclude that from the line above
        }
        var made = false
        by.guard {
            layer.addView(wanted.create(root.context), -1, -1)
            made = true
        }
        if (!made) {
            end()
            return false
        }
        // The shard may have closed it, or shown another, while it made the view.
        if (screen !== wanted || frame != null) return screen != null
        frame = layer
        // Another screen now, for a screen reader: it says whose, and finds nothing of the dashboard ([ShardExtensions]).
        Platform.paneTitle(layer, by.name)
        root.addView(layer, -1, -1)
        if (!root.isInTouchMode) layer.requestFocus()
        changed()
        return true
    }

    /** Takes the view down. The shard's wish stays, unless [forGood]: then its host already says it's gone when it hears. */
    private fun remove(forGood: Boolean = false) {
        val by = owner
        val gone = screen
        if (forGood) {
            screen = null
            owner = null
        }
        val layer = frame ?: return
        frame = null
        (layer.parent as? FrameLayout)?.removeView(layer)
        layer.removeAllViews()
        changed()
        if (by != null && gone != null) by.guard { gone.onHidden() }
    }

    private fun end() = remove(forGood = true)

    /** One shard's run. A late stop can't close a newer run's screen. */
    inner class Host(private val id: String, val name: String = id, val guard: (() -> Unit) -> Unit) : FullScreenHost {
        @Volatile private var stopped = false
        override val isShowing: Boolean get() = owner === this

        override fun show(screen: FullScreen): Boolean {
            if (Looper.myLooper() != main.looper) throw IllegalStateException("FullScreenHost.show is for the main thread")
            if (stopped || (owner != null && owner !== this)) return false
            if (!limits.getOrPut(id) { PerMinute(MAX_SHOWS, now) }.admit()) return false
            end()
            owner = this
            this@FullScreens.screen = screen
            return place()
        }

        override fun close() {
            if (Looper.myLooper() != main.looper) throw IllegalStateException("FullScreenHost.close is for the main thread")
            if (owner === this) end()
        }

        fun stop() {
            stopped = true
            if (Looper.myLooper() == main.looper) close() else main.post { close() }
        }
    }

    companion object {
        /** Over the screensaver (6 dp), under the shards' overlays (8 dp) and the panel's layers (12 dp and up). */
        const val ELEVATION_DP = 7f
        const val MAX_SHOWS = 6
    }
}
