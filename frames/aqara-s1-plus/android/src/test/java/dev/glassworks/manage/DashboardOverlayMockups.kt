/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.halo.HaloMockups
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.setup.LoadingBar
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draw the same four service and page surfaces against the same dashboard on both revisions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = Mockup.LANDSCAPE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardOverlayMockups {
    @Before fun prepare() {
        assumeTrue(Mockup.dir != null)
        Mockup.interFromSources()
    }

    @Test fun wide() = homes(1440, 720)
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun square() = homes(480, 480)
    @Test @Config(qualifiers = "w480dp-h900dp-port-mdpi") fun upright() = homes(480, 900)

    private fun homes(w: Int, h: Int) {
        val a = Mockup.activity()
        val prefs = KioskPrefs(a)
        val lake = Themes.Palette(0xfff5ae5c.toInt(), 0xff8ccfec.toInt(), 0xff08161e.toInt())
        prefs.customTheme = Themes.custom(lake, lake)
        for (home in listOf("dark", "light", "lake")) {
            val german = home == "light" && w == h
            Language.setProfile(if (german) "de" else "en")
            prefs.overlayTheme = if (home == "lake") "custom/dark" else "glassworks/$home"
            fun shot(label: String, view: View, params: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -1)) {
                val root = FrameLayout(a)
                root.addView(HaloMockups.Dashboard(a, home != "light", home == "lake"))
                root.addView(view, params)
                Mockup.layout(root, w, h)
                if (view is LoadingBar) view.previewAt(.55f)
                Mockup.save("$label-${w}x$h-$home", root, w, h)
            }
            val shown = PanelCode.Shown("482913", "signin", Catalog("manage")("manage.code.purpose"), 0)
            shot("code", CodeOverlay.build(a, shown, {}))
            shot("identify", IdentifyOverlay.build(a, if (w == h) "Upstairs hallway by the window" else "Kitchen panel", "192.0.2.41") {})
            shot("remote", RemoteBanner.build(a, if (w == h) "Alexandra Montgomery-Fitzgerald" else "Alex", {}),
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            shot("loading", LoadingBar(a), FrameLayout.LayoutParams(-1, (LoadingBar.HEIGHT_DP * a.resources.displayMetrics.density).toInt()))
        }
    }
}
