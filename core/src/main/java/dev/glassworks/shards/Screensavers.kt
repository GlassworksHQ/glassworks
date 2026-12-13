/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import dev.glassworks.shard.MediaPhotos
import dev.glassworks.shard.ScreensaverHost

/** Implemented by pane layers whose container can stay visible even when it has nothing to show. */
interface IdleInterruption {
    val interruptsIdle: Boolean
}

/** One registration per shard session. A retained media reader expires with its view. */
internal class IdleHost(
    val id: String,
    val name: String,
    private val network: Boolean,
    private val starting: () -> Boolean,
    private val guard: (() -> Unit) -> Unit,
) : ScreensaverHost {
    private lateinit var factory: (Context, MediaPhotos) -> View
    private lateinit var hidden: () -> Unit
    val registered get() = ::factory.isInitialized
    private var frame: FrameLayout? = null
    val showing: Boolean get() = frame != null
    @Volatile private var access: MediaPhotos? = null
    private val rate = PhotoRate()

    override fun register(create: (Context, MediaPhotos) -> View, onHidden: () -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper() && starting() && !registered)
        factory = create
        hidden = onHidden
    }

    fun show(root: FrameLayout) {
        if (frame != null) return
        val reader = HaPhotos(rate) { reader -> network && access === reader }
        // Keep even an elevated child below the other overlays by nesting it inside Core's layer.
        val layer = FrameLayout(root.context).apply {
            elevation = 6f * resources.displayMetrics.density
            setBackgroundColor(android.graphics.Color.BLACK)
        }
        frame = layer
        access = reader
        guard {
            val view = factory(root.context, reader)
            if (frame === layer) {
                layer.addView(view, -1, -1)
                root.addView(layer, -1, -1)
            }
        }
        if (layer.parent == null) hide()
    }

    fun hide() {
        val layer = frame ?: return
        frame = null
        access = null
        (layer.parent as? FrameLayout)?.removeView(layer)
        guard(hidden)
    }
}

/** Main thread. The screen policy owns time and power. This never wakes a display or extends its deadline. */
internal class IdleDisplay(
    private val root: FrameLayout,
    private val selected: () -> IdleHost?,
    private val delayMs: Long,
    private val covered: () -> Boolean,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : ViewTreeObserver.OnPreDrawListener {
    private var active: IdleHost? = null
    private var earliest = 0L

    private var interrupted = false

    // A long call or notification can cover the entire delay without ever waking the display.
    // Count from the first uncovered tick, even if there wasn't a view to dismiss.
    private fun interrupted(): Boolean {
        val blocked = covered()
        if (interrupted && !blocked) earliest = now() + delayMs
        interrupted = blocked
        return blocked
    }

    fun idle(elapsed: Long) {
        if (interrupted() || elapsed < delayMs) {
            dismiss()
            return
        }
        val provider = selected()
        if (active === provider) return
        dismiss()
        if (provider == null || now() < earliest) return
        active = provider
        root.viewTreeObserver.addOnPreDrawListener(this)
        provider.show(root)
        if (!provider.showing) dismiss()
    }

    /** Stop hidden work before the covering overlay draws, even between policy ticks. */
    override fun onPreDraw(): Boolean {
        if (interrupted() || active !== selected()) dismiss()
        return true
    }

    fun dismiss(): Boolean {
        val provider = active ?: return false
        active = null
        earliest = now() + delayMs
        root.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        provider.hide()
        return true
    }
}

/** Swallow the whole gesture that revealed the dashboard, even if preferences change before UP. */
internal class WakeTouch {
    private var consuming = false

    inline fun consume(action: Int, dismiss: () -> Boolean): Boolean {
        if (action == MotionEvent.ACTION_DOWN) consuming = dismiss()
        val handled = consuming
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) consuming = false
        return handled
    }
}
