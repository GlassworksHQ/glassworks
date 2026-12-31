/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import dev.glassworks.dashboard.DashboardHome
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardStepMockups {
    @Before fun prepare() {
        assumeTrue(Mockup.dir != null)
        Mockup.interFromSources()
    }

    @Test fun panel() = render("panel", Mockup.W, Mockup.H)
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tablet() = render("tablet", 1280, 800)

    // The same made-up home as Pocket's SetupScreensTest.madeUp, on the same screens, dark and light.
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun madeUpOnASquare() = madeUp("480x480", 480, 480)
    @Test fun madeUpOnAPanel() = madeUp("1440x720", 1440, 720)
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun madeUpOnATablet() = madeUp("1280x800", 1280, 800)
    @Test @Config(qualifiers = "w375dp-h667dp-xhdpi") fun madeUpOnAPhone() = madeUp("750x1334", 750, 1334)

    private fun madeUp(kind: String, w: Int, h: Int) {
        for (night in listOf(true, false)) with(DashboardFixture()) {
            options = initial.copy(outlines = mapOf("Default" to MadeUp.ROOMS, "Tablet" to MadeUp.TABLET, "Energy" to MadeUp.ENERGY), home = DashboardHome(MadeUp.look(night), "", "home"))
            show(tablet = kind != "1440x720", w = w, h = h)
            SetupEyes.stage(screen).inPlace = true // the light up to the picture, which else comes a moment later
            fun save(name: String) { Mockup.idle(); Mockup.save("wall-$kind-${if (night) "dark" else "light"}-$name", screen, w, h) }
            tap(Catalog("onboarding")("onboarding.continue"))
            save("default")
            choose("Tablet")
            save("tablet")
            if (night) {
                val sketch = DashboardSketch(Mockup.activity())
                for ((name, o) in listOf("default" to MadeUp.ROOMS, "tablet" to MadeUp.TABLET, "energy" to MadeUp.ENERGY, "blank" to DashboardOutline.STAND_IN)) for (side in listOf(false, true)) {
                    val b = sketch.of("Tablet", o, MadeUp.look(night), side)
                    java.io.File(Mockup.dir!!, "sketch-$kind-$name${if (side) "-sidebar" else ""}.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
        }
    }

    /** The panel is turned upright while the stack holds the dashboard's sketch (#4936). */
    @Test fun turned() = with(DashboardFixture()) {
        show()
        RuntimeEnvironment.setQualifiers("w480dp-h960dp-port-hdpi")
        Mockup.layout(screen, Mockup.H, Mockup.W)
        Mockup.idle()
        Mockup.save("panel-turned", screen, Mockup.H, Mockup.W)
    }

    private fun render(prefix: String, w: Int, h: Int) = with(DashboardFixture()) {
        val tablet = prefix == "tablet"
        show(tablet)
        SetupEyes.stage(screen).inPlace = true
        fun save(suffix: String) = Mockup.save("$prefix-$suffix", screen, w, h)
        save("mode")
        tap(Catalog("onboarding")("onboarding.continue"))
        save("dashboard")
        choose("Tablet")
        save("island")
        options = initial.copy(outlines = mapOf("Default" to MadeUp.TABLET, "Tablet" to MadeUp.TABLET, "Energy" to MadeUp.ENERGY, "Music" to MadeUp.MUSIC),
            home = DashboardHome(MadeUp.SUNSET, "Tablet"))
        screen.tick()
        Mockup.idle()
        save("island-outline")
        choose("Energy")
        save("frontend")
        choose("Music")
        save("far")
        choose("Default")
        save("default")
    }
}
