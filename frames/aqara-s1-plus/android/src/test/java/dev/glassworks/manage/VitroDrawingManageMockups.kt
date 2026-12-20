/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.settingsOrder
import dev.glassworks.settings.MenuFixture
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.VitroDrawingMockup
import dev.glassworks.ui.Mockup
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The dashboard switch, live Vitro details and Overview tile. Illustrative values only.
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*VitroDrawingManageMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroDrawingManageMockups {
    @Test fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val f = ManageFixture()
        val drawing = VitroDrawingMockup.drawing
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication()).apply {
            urlSetting = "http://homeassistant.local:8123/lovelace/panel"
            vitroEnabled = true
        }
        val core = CoreSettings(
            prefs, "1.2", status = { "" }, deviceSettings = null, licences = SettingsItem.Link("", "") {},
            hardware = MenuFixture.S1_HARDWARE, drawing = { drawing },
        )
        f.status = f.status.copy(
            tiles = f.status.tiles.map { if (it.label == "Engine") AppManage.engineTile("Vitro 0.0.1 (Beta)", drawing = drawing) else it },
            sections = settingsOrder(core.sections(), f.status.sections.filter { it.id == "radio" }),
        )
        val b = f.Browser()
        b.signInWithHa()
        val out = File(Mockup.dir!!, "manage").apply { mkdirs() }
        for ((file, path) in mapOf("dashboard" to "/dashboard", "details" to "/vitro", "overview" to "/")) {
            File(out, "vitro-$file.html").writeBytes(b.get(path).body)
        }
    }
}
