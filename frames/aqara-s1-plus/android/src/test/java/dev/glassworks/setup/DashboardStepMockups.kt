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

    private fun render(prefix: String, w: Int, h: Int) = with(DashboardFixture()) {
        val tablet = prefix == "tablet"
        show(tablet)
        fun save(suffix: String) = Mockup.save("$prefix-$suffix", screen, w, h)
        if (!tablet) {
            save("mode")
            tap(Catalog("onboarding")("onboarding.dashboard.choose"))
        }
        save("dashboard")
        tap("Tablet")
        save("island")
        tap("Energy")
        save("frontend")
        grid.scrollTo(0, grid.getChildAt(0).height)
        tap("Music")
        save("second")
    }
}
