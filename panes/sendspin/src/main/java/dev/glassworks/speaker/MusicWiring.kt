/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import android.content.SharedPreferences
import android.widget.FrameLayout
import dev.glassworks.Glassworks
import dev.glassworks.OverlayHost
import dev.glassworks.PaneOverlay
import dev.glassworks.edge.EdgeLights
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Artwork
import dev.glassworks.ui.halo.AudioHalo

/**
 * The music pane's audio halo over the dashboard as an app builds it. The S1 app, the generic app and the Shelly XL app all
 * build it here; each keeps one [MusicHub], which its [SendspinPane] fills.
 */
object MusicWiring {

    /** The audio halo's layer: [MusicLayer.covered] hides it while the video pane shows anything. */
    class MusicLayer internal constructor(override val view: MusicOverlay, private val hub: MusicHub, private val listener: () -> Unit) : PaneOverlay {
        override val layoutParams = FrameLayout.LayoutParams(-1, -1)

        /** Main thread. */
        fun covered(on: Boolean) = view.covered(on)

        override fun screenChanged() = view.refresh()

        override fun back() = view.back()

        override fun destroy() {
            hub.removeListener(listener)
            view.release()
        }
    }

    /**
     * The halo over the dashboard. Put it at the bottom: it sits at 11.5 dp by elevation, over the edge light and under
     * the timers and notifications. [theme] is the overlays' theme picked on the Appearance page; [lights] the shared
     * edge layer that reports timers and Assist.
     */
    fun overlay(glassworks: Glassworks, host: OverlayHost, hub: MusicHub, file: SharedPreferences, lights: EdgeLights?, theme: () -> Themes.Pick): MusicLayer {
        val prefs = SendspinPrefs(file)
        val master = glassworks.volume(host.activity)
        val view = MusicOverlay(host.activity, hub).apply {
            input = glassworks.frame.input
            this.theme = theme
            enabled = { prefs.card }
            fetch = Artwork::fetch
            decode = Artwork::decode
            this.lights = lights
            panelVolume = object : AudioHalo.Volume {
                override val level get() = master.level
                override val muted get() = master.muted
                override fun set(level: Float) = master.set(level)
                override fun mute(on: Boolean) = master.mute(on)
            }
        }
        val listener: () -> Unit = { host.post { view.refresh() } }
        hub.addListener(listener)
        view.refresh()
        return MusicLayer(view, hub, listener)
    }
}
