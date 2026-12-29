/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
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
        fun save(suffix: String) = Mockup.save("$prefix-$suffix", screen, w, h)
        save("mode")
        tap(Catalog("onboarding")("onboarding.continue"))
        save("dashboard")
        choose("Tablet")
        save("island")
        options = initial.copy(outlines = mapOf("Tablet" to listOf("w2g", "2oo", "do"), "Energy" to listOf("gg", "d2"), "Music" to listOf("mm", "2e")))
        screen.tick()
        Mockup.idle()
        save("island-outline")
        choose("Energy")
        save("frontend")
        choose("Music")
        save("far")
    }
}
