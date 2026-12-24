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

/** What the panel says on its screen for All panels and remote control ([IdentifyOverlay], [RemoteBanner]), made-up names. Skipped unless asked, as [CodeOverlayMockups]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelScreenMockups {
    @Before fun interFromSources() = Mockup.interFromSources()

    @Test fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val a = Mockup.activity()
        Mockup.save("identify", Mockup.show(IdentifyOverlay.build(a, "Kitchen panel", "192.0.2.41") {}))
        // Remote control's banner, over a stand-in for the dashboard; without touch there's no Stop.
        for ((name, stop) in listOf("remote-banner" to {}, "remote-banner-no-touch" to null)) {
            Mockup.save(name, Mockup.show(android.widget.FrameLayout(a).apply {
                setBackgroundColor(0xFF2B3040.toInt())
                addView(RemoteBanner.build(a, "Alex", stop), android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL))
            }))
        }
    }

    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi") fun narrow() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val a = Mockup.activity()
        Mockup.save("identify-narrow", Mockup.show(IdentifyOverlay.build(a, "Upstairs hallway by the window", "192.0.2.42") {}), 720, 1280)
    }
}
