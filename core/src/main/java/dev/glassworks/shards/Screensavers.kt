/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import dev.glassworks.shard.MediaPhotos
import dev.glassworks.shard.ScreensaverHost
import java.io.OutputStream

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

    override fun register(create: (Context, MediaPhotos) -> View, onHidden: () -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper() && starting() && !registered)
        factory = create
        hidden = onHidden
    }

    fun show(root: FrameLayout) {
        if (frame != null) return
        val reader = object : MediaPhotos {
            override fun copy(folder: String, index: Int, destination: OutputStream): Boolean {
                if (!network || Looper.myLooper() == Looper.getMainLooper()) return false
                return HaPhotos.copy(folder, index, destination) { access === this }
            }
        }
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

    /** A zero resets the countdown, including for an overlay that doesn't wake the panel. */
    fun idle(elapsed: Long) {
        if (elapsed < delayMs || covered()) {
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
        if (covered() || active !== selected()) dismiss()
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
