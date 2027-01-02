/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.view.ViewGroup
import dev.glassworks.pane.Pane
import dev.glassworks.pane.SettingsItem
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.radioDefinition
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

/** Rows that say what they do: who the radio lets in, and the voice sliders. Pictures only with -Ps1MockupDir=<dir>. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsWordsTest {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val panes = PaneFixtures(app)

    @Before fun font() = Mockup.interFromSources()
    @After fun shutdown() = panes.shutdown()

    private fun access(mode: RadioMode, allowed: String?, lacksFirewall: Boolean = false) =
        radioDefinition(app, FixedReadout(null, running = true, allowedNow = allowed, mode = mode, lacksFirewall = lacksFirewall))
            .settings().single().items.filterIsInstance<SettingsItem.Group>().single().items

    @Test fun whoTheRadioLetsInShowsOnlyWhileItRuns() {
        for (m in listOf(RadioMode.OFF, RadioMode.ZIGBEE_ROUTER, RadioMode.THREAD_ROUTER)) assertEquals("$m: nobody can connect", 1, access(m, null).size)
        assertEquals("Allowed now: 192.0.2.20", (access(RadioMode.ZIGBEE_TCP, "192.0.2.20")[1] as SettingsItem.Note).text())
        assertEquals("Allowed now: not reported yet", (access(RadioMode.ZIGBEE_TCP, null)[1] as SettingsItem.Note).text())
    }

    @Test fun aRunningRadioWithoutAFirewallWarns() {
        val row = access(RadioMode.ZIGBEE_TCP, null, lacksFirewall = true)[1] as SettingsItem.Info
        assertEquals("No firewall", row.title())
        assertTrue("amber", row.fixable())
    }

    @Test fun theVoiceSlidersSayWhenToMoveThem() {
        val groups = panes.model(listOf(panes.voice()))().sections.first { it.id == "assist" }.items.filterIsInstance<SettingsItem.Group>()
        val sliders = groups.flatMap { it.items }.filterIsInstance<SettingsItem.Slider>()
        assertEquals(listOf("Wake word threshold", "Mic gain"), sliders.map { it.title })
        assertTrue(sliders.all { it.detail.startsWith("Raise it if") })
        assertTrue("When it hears you" in groups.map { it.title })
    }

    /** A label in the pictures' language (-Ps1MockupLang). */
    private fun word(catalog: String, key: String) = dev.glassworks.i18n.Catalog(catalog)("$catalog.$key")
    private val allowed get() = word("radio", "addresses")

    private fun shots(size: String, w: Int, h: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        java.io.File(Mockup.dir!!, "words").mkdirs()
        fun open(model: () -> KioskSettingsOverlay.Model): KioskSettingsOverlay {
            val a = Mockup.activity()
            return KioskSettingsOverlay(a).also { a.setContentView(it, ViewGroup.LayoutParams(-1, -1)); it.show(model()); Mockup.idle() }
        }
        fun shot(o: KioskSettingsOverlay, name: String) { Mockup.idle(); Mockup.layout(o, w, h); Mockup.save("words/$size-$name", o, w, h) }
        val all: List<Pane> = panes.all()
        val o = open(panes.model(all))
        for ((page, end) in listOf("assist" to word("assist", "sound"), "radio" to allowed, "notifications" to word("notifications", "test"), "dashboard" to word("settings", "dashboard.hosts"))) {
            o.previewSection(page)
            shot(o, page)
            o.previewScrollTo(Mockup.label(o, end), alignBottom = true)
            shot(o, "$page-end")
        }
        fun radio(name: String, mode: RadioMode, lacks: Boolean) {
            val a = Mockup.activity()
            val m = MenuFixture.model(a, radioDefinition(a, FixedReadout(panes.coordinator.copy(mode = mode), running = true, lacksFirewall = lacks)))
            val r = open { m }
            r.previewSection("radio"); Mockup.idle()
            r.previewScrollTo(Mockup.label(r, if (lacks) word("radio", "noFirewall") else allowed), alignBottom = true)
            shot(r, name)
            if (lacks) return
            generateSequence(Mockup.label(r, allowed) as android.view.View) { it.parent as? android.view.View }.first { it.isClickable }.performClick()
            shot(r, "$name-edit")
        }
        radio("radio-off", RadioMode.OFF, false)
        radio("radio-no-firewall", RadioMode.ZIGBEE_TCP, true)
    }

    @Test fun s1() = shots("s1", Mockup.W, Mockup.H)

    @Test @Config(qualifiers = "w500dp-h889dp-port-hdpi")
    fun portrait() = shots("portrait", 750, 1334)
}
