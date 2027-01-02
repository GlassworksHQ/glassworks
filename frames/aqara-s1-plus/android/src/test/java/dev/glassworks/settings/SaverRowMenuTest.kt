/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.Glassworks
import dev.glassworks.KioskPrefs
import dev.glassworks.PanelExtensions
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.platform.AppBuild
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/** The panel's settings with a screensaver shard on: its page leads to the Screen page, and says at once what was chosen there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SaverRowMenuTest {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = KioskPrefs(app)
    private val real = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
    private val runtime: Glassworks = object : Glassworks by real {
        override val extensions: PanelExtensions = object : PanelExtensions by real.extensions!! {
            override fun screensavers() = listOf("photos" to "Photos")
            override fun settings() = listOf(SettingsSection("shard_photos", "Photos", listOf(SettingsItem.Note { "Its own" })))
        }
    }

    private fun model() = S1Settings.model(runtime, prefs, emptyList(), deviceSettings = false, fullScreen = {}, context = app)

    private fun row() = model().sections.single { it.id == "shard_photos" }.items.first() as SettingsItem.Link

    @Test fun thePageSaysWhetherTheScreensaverIsInUse() {
        assertEquals("screen" to "Not in use. Choose it on the Screen page.", row().section to row().detail)
        prefs.screensaver = "photos"
        assertEquals("When it starts and more, on the Screen page", row().detail)
    }

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun KioskSettingsOverlay.tap(text: String) {
        var v: View? = texts(this).first { it.text.toString() == text }
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        assertTrue(text, v!!.performClick())
    }

    @Test fun backFromTheScreenPageItSaysWhatWasChosenThere() {
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.reload = ::model
        o.show(model())
        o.tap("Photos")
        assertTrue(texts(o).any { it.text.toString() == "Not in use. Choose it on the Screen page." })
        o.tap("Not in use. Choose it on the Screen page.")
        assertTrue("the Screen page", texts(o).any { it.text.toString() == "Sleep mode" })
        prefs.screensaver = "photos"
        o.tap("Photos")
        assertTrue("at once, before the menu's next refresh", texts(o).any { it.text.toString() == "When it starts and more, on the Screen page" })
    }
}
