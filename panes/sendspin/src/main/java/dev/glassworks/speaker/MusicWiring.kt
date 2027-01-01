/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import android.content.SharedPreferences
import android.view.View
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

    /**
     * The audio halo's layer: [MusicLayer.covered] hides it while the video pane shows anything.
     *
     * Built on demand when something actually plays with "Show what's playing" enabled, so a cold start with nothing
     * playing pays none of [MusicOverlay], [AudioHalo], or [Glassworks.volume].
     */
    class MusicLayer internal constructor(
        private val hub: MusicHub,
        private val prefs: SendspinPrefs,
        private val buildView: () -> MusicOverlay,
    ) : PaneOverlay {
        override val layoutParams = FrameLayout.LayoutParams(-1, -1)

        private var real: MusicOverlay? = null
        override val view: MusicOverlay? get() = real

        private var mount: ((View, FrameLayout.LayoutParams) -> Unit)? = null
        private var covered = false
        private var destroyed = false
        internal lateinit var listener: () -> Unit

        override fun attach(mount: (View, FrameLayout.LayoutParams) -> Unit) {
            if (destroyed) return
            this.mount = mount
            val existing = real
            if (existing != null && existing.parent == null) mount(existing, layoutParams)
        }

        /** Even under video, follow playback so a pause starts the six-second linger on time. */
        internal fun shouldBuild(): Boolean {
            if (destroyed) return false
            val now = hub.now()
            return now.playing && now.key != null && prefs.card
        }

        /** Main thread. */
        internal fun onHubChanged() {
            if (destroyed) return
            val existing = real
            if (existing != null) {
                existing.refresh()
                return
            }
            if (!shouldBuild()) return
            val created = buildView().also { real = it }
            created.covered(covered) // Mounting can attach the view and refresh it immediately.
            mount?.invoke(created, layoutParams)
            created.refresh()
        }

        /** Main thread. */
        fun covered(on: Boolean, immediate: Boolean) {
            if (on == covered) return
            covered = on
            val existing = real
            if (existing != null) {
                existing.covered(on)
                // The music layer sits above video. A quiet clip needs its very first frame clear.
                if (on && immediate) existing.halo.finishExitNow()
            } else if (!on) {
                onHubChanged()
            }
        }

        override fun screenChanged() {
            onHubChanged()
        }

        override fun back(): Boolean = real?.back() == true

        override fun destroy() {
            destroyed = true
            mount = null
            hub.removeListener(listener)
            real?.release()
        }
    }

    /**
     * The halo over the dashboard. Put it at the bottom: it sits at 11.5 dp by elevation, over the edge light and under
     * the timers and notifications. [theme] is the overlays' theme picked on the Appearance page; [lights] the shared
     * edge layer that reports timers and Assist.
     */
    fun overlay(glassworks: Glassworks, host: OverlayHost, hub: MusicHub, file: SharedPreferences, lights: EdgeLights?, theme: () -> Themes.Pick): MusicLayer {
        val prefs = SendspinPrefs(file)
        val layer = MusicLayer(hub, prefs) {
            val master = glassworks.volume(host.activity)
            MusicOverlay(host.activity, hub).apply {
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
        }
        val listener: () -> Unit = { host.post { layer.onHubChanged() } }
        layer.listener = listener
        hub.addListener(listener)
        if (layer.shouldBuild()) layer.onHubChanged()
        return layer
    }
}
