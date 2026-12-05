/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.app.Activity
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import dev.glassworks.Glassworks
import dev.glassworks.OverlayHost
import dev.glassworks.PaneOverlay
import dev.glassworks.device.DeviceHost
import dev.glassworks.edge.EdgeLights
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
        hub.level = engine.loudness::take
        val screen = glassworks.screen
        return VideoPane(
            ctx, hub, engine,
            // The controller calls these on the main thread, as the screen policy wants.
            screen = object : VideoScreen {
                override fun wake() = screen.wake(REASON)
                override fun keepOn(on: Boolean) = screen.stayOn(REASON, on)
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
     * [onShown] hears whether it shows anything (main thread): the music pane's halo stays hidden meanwhile. [lights] is
     * the shared edge layer the audio halo's light goes in.
     */
    fun overlay(
        glassworks: Glassworks, host: OverlayHost, hub: VideoHub, file: SharedPreferences,
        lights: EdgeLights? = null, onShown: (Boolean) -> Unit = {},
    ): PaneOverlay {
        val activity: Activity = host.activity
        val prefs = VideoPrefs(file)
        val master = glassworks.volume(activity)
        val view = VideoOverlay(activity, hub).apply {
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
            this.lights = lights
        }
        val listener: (VideoState) -> Unit = { s -> host.post { view.update(s); onShown(s.phase.shown) } }
        hub.addListener(listener)
        view.update(hub.state)
        onShown(hub.state.phase.shown)
        return object : PaneOverlay {
            override val view = view
            override val layoutParams = FrameLayout.LayoutParams(-1, -1)
            override fun screenChanged() {
                if (!glassworks.screen.screenOn) view.screenOff()
                view.refresh()
            }
            override fun back() = view.back()
            override fun destroy() {
                hub.removeListener(listener)
                view.release()
            }
        }
    }

    private const val REASON = "video"
}
