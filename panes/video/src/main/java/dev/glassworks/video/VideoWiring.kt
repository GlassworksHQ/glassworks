/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.app.Activity
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.Glassworks
import dev.glassworks.OverlayHost
import dev.glassworks.PaneOverlay
import dev.glassworks.device.DeviceHost
import dev.glassworks.edge.EdgeLights
import dev.glassworks.screen.ScreenReason
import dev.glassworks.ui.Artwork

/**
 * The video pane as an app builds it: its definition, the pane for the device, and its overlay. The S1 app, the generic
 * app and the Shelly XL app all build it here, so they can't drift apart. Each app keeps one [VideoHub].
 */
object VideoWiring {

    fun definition(file: SharedPreferences, hub: VideoHub, nodeName: () -> String?) = VideoDefinition(file, hub, nodeName)

    fun pane(glassworks: Glassworks, host: DeviceHost, hub: VideoHub, haBase: () -> String?): VideoPane {
        val ctx = host.paneContext
        val main = Handler(Looper.getMainLooper())
        val engine = ExoVideoEngine(ctx.context, "Glassworks/${ctx.build.versionName}")
        val screen = glassworks.screen
        return VideoPane(
            ctx, hub, engine,
            // The controller calls these on the main thread, as the screen policy wants.
            screen = object : VideoScreen {
                override fun wake() = screen.wake(ScreenReason.VIDEO)
                override fun keepOn(on: Boolean) = screen.stayOn(ScreenReason.VIDEO, on)
            },
            haBase = haBase,
            // Always posted, never run inline: the pane's start and stop then keep their order on the main thread.
            main = { block -> main.post(block) },
            schedule = { ms, block ->
                val r = Runnable(block)
                main.postDelayed(r, ms)
                val cancel: () -> Unit = { main.removeCallbacks(r) }
                cancel
            },
            release = engine::release,
            // Senders see the panel under its Home Assistant name, and the app's version in their device info.
            newFcast = { cast, changed -> FcastSource(ctx.context, { ctx.device.friendlyName }, ctx.build.versionName, cast, changed) },
        )
    }

    /**
     * The player over the dashboard. Put it under the notifications and the voice orb: a doorbell still shows.
     * [onShown] tells the music halo whether to hide and whether to skip the fade for a quiet picture.
     * [lights] is where the controls hear about timers and Assist.
     *
     * Built on demand on the first non-idle [VideoState], so a cold start with nothing playing pays none of
     * [VideoOverlay], [AudioHalo], or [Glassworks.volume].
     */
    fun overlay(
        glassworks: Glassworks, host: OverlayHost, hub: VideoHub, file: SharedPreferences,
        lights: EdgeLights? = null, onShown: (shown: Boolean, immediate: Boolean) -> Unit = { _, _ -> },
    ): PaneOverlay {
        val activity: Activity = host.activity
        val prefs = VideoPrefs(file)
        var real: VideoOverlay? = null
        var mount: ((View, FrameLayout.LayoutParams) -> Unit)? = null
        var destroyed = false
        var aside = false
        val layoutParams = FrameLayout.LayoutParams(-1, -1)
        val shapeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == VideoPrefs.KEY_FIT || key == null) real?.requestLayout()
        }

        fun buildView(): VideoOverlay {
            val master = glassworks.volume(activity)
            file.registerOnSharedPreferenceChangeListener(shapeChanged)
            return VideoOverlay(activity, hub).apply {
                input = glassworks.frame.input
                fit = { prefs.fit }
                volume = object : VideoVolume {
                    override val level get() = master.level
                    override val muted get() = master.muted
                    override fun set(level: Float) = master.set(level)
                    override fun mute(on: Boolean) = master.mute(on)
                }
                artwork = Artwork::fetch
                attachSurface = hub::surface
                detachSurface = hub::detachSurface
                onCoverageChanged = { shown, immediate -> onShown(shown, immediate); host.layersChanged() }
                this.lights = lights
                this.aside = aside
            }
        }

        fun applyState(s: VideoState) {
            if (destroyed) return
            val existing = real
            if (existing != null) {
                existing.update(s)
                return
            }
            if (!s.phase.shown) {
                onShown(false, false)
                return
            }
            val created = buildView().also { real = it }
            mount?.invoke(created, layoutParams)
            created.update(s)
        }

        val listener: (VideoState) -> Unit = { s -> host.post { applyState(s) } }
        hub.addListener(listener)
        applyState(hub.state)

        return object : PaneOverlay {
            override val view: View? get() = real
            override val layoutParams = layoutParams
            override fun attach(mountFn: (View, FrameLayout.LayoutParams) -> Unit) {
                if (destroyed) return
                mount = mountFn
                val existing = real
                if (existing != null && existing.parent == null) mountFn(existing, layoutParams)
            }
            override fun screenChanged() {
                if (!glassworks.screen.screenOn) {
                    real?.screenOff() ?: hub.controls?.pausePicture()
                }
                real?.refresh()
            }
            override fun makeRoom(card: Boolean, view: Boolean) {
                val on = card || view
                if (on == aside) return
                aside = on
                hub.stepAside(on)
                real?.aside = on
            }
            override fun back() = real?.back() == true
            override fun destroy() {
                destroyed = true
                mount = null
                if (aside) hub.stepAside(false) // what it made room for goes with this activity
                hub.removeListener(listener)
                file.unregisterOnSharedPreferenceChangeListener(shapeChanged)
                real?.release()
            }
        }
    }

}
