/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Which panel is this?" on the panel's screen ([IdentifyOverlay]), made-up names. Skipped unless asked, as [CodeOverlayMockups]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IdentifyOverlayMockups {
    @Before fun interFromSources() = Mockup.interFromSources()

    @Test fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val a = Mockup.activity()
        Mockup.save("identify", Mockup.show(IdentifyOverlay.build(a, "Kitchen panel", "192.0.2.41") {}))
    }

    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi") fun narrow() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val a = Mockup.activity()
        Mockup.save("identify-narrow", Mockup.show(IdentifyOverlay.build(a, "Upstairs hallway by the window", "192.0.2.42") {}), 720, 1280)
    }
}
