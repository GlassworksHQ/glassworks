package dev.glassworks.speaker

import android.content.SharedPreferences
import android.widget.FrameLayout
import dev.glassworks.Glassworks
import dev.glassworks.OverlayHost
import dev.glassworks.PaneOverlay
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Artwork

/**
 * The music pane's card over the dashboard as an app builds it. The S1 app, the generic app and the Shelly XL app all
 * build it here; each keeps one [MusicHub], which its [SendspinPane] fills.
 */
object MusicWiring {

    /** The Now playing card's layer: [MusicLayer.covered] hides it while the video pane shows anything. */
    class MusicLayer internal constructor(override val view: MusicOverlay, private val hub: MusicHub, private val listener: () -> Unit) : PaneOverlay {
        override val layoutParams = FrameLayout.LayoutParams(-1, -1)

        /** Main thread. */
        fun covered(on: Boolean) = view.covered(on)

        override fun screenChanged() = view.refresh()

        override fun destroy() {
            hub.removeListener(listener)
            view.release()
        }
    }

    /**
     * The card over the dashboard. Put it at the bottom, under the video overlay: the timers and notifications show over
     * it. [theme] is the overlays' theme picked on the Appearance page.
     */
    fun overlay(glassworks: Glassworks, host: OverlayHost, hub: MusicHub, file: SharedPreferences, theme: () -> Themes.Pick): MusicLayer {
        val prefs = SendspinPrefs(file)
        val view = MusicOverlay(host.activity, hub).apply {
            input = glassworks.frame.input
            this.theme = theme
            enabled = { prefs.card }
            fetch = Artwork::fetch
            decode = Artwork::decode
        }
        val listener: () -> Unit = { host.post { view.refresh() } }
        hub.addListener(listener)
        view.refresh()
        return MusicLayer(view, hub, listener)
    }
}
