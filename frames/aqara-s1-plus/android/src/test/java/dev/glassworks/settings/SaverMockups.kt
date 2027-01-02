/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.settingsOrder
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * The Screen page of a panel that wakes when someone's near and has a screensaver. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*SaverMockups*' -Ps1MockupDir=<dir> [-Ps1MockupLang=de]
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SaverMockups {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()

    @Before fun font() = Mockup.interFromSources()

    @Test fun screenPage() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val prefs = KioskPrefs(app).apply { screenMode = "presence"; screensaver = "photos" }
        val core = CoreSettings(
            prefs, "1.2.0", status = { "" }, deviceSettings = null, screensavers = { listOf("photos" to "Photos") },
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, hardware = ScreenHardware.of(AqaraS1Plus(), emptyList(), app),
        )
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.show(KioskSettingsOverlay.Model(settingsOrder(core.sections(), emptyList()), "1.2.0", emptySet()))
        o.previewSection("screen")
        Mockup.idle()
        Mockup.save("screensaver-screen-${Mockup.lang ?: "en"}", o, h = 1900)
    }
}
