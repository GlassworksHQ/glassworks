/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.ManageFixture
import dev.glassworks.net.WifiChange
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.ui.Mockup
import dev.glassworks.web.HttpResponse
import java.io.File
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
 * The Network page's Wi-Fi row (#660) on the panel at 1440x720, and as the Manage page's HTML (render it at desktop and
 * phone width): the network now, the sheet, a change under way, back on the old network after a wrong password, and a
 * device that can't change Wi-Fi from the app. Illustrative network names only. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*WifiChangeMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiChangeMockups {
    @get:Rule val light = LightInPlace()
    @Before fun interFromSources() = Mockup.interFromSources()

    private val app = RuntimeEnvironment.getApplication()
    private val home = WifiChange.Network("Brightside Home", 3)

    private class Radio(val home: WifiChange.Network) : WifiChange.Radio {
        var block: WifiChange.Block? = null
        var joined: ((WifiChange.Joined) -> Unit)? = null
        override fun block() = block
        override fun current() = home
        override fun on() = true
        override fun inRange(name: String) = true
        override fun boot(): String? = null
        override fun useSaved(to: WifiChange.Network, done: (WifiChange.Joined) -> Unit) {}
        override fun before(name: String) = WifiChange.Before()
        override fun settle(p: WifiChange.Pending, stays: Boolean) = true
        override fun nearby() = listOf("Garden Shed", "Brightside Guest", "Studio 5G", "Neighbor's Wi-Fi")
        override fun join(name: String, password: String, done: (WifiChange.Joined) -> Unit) { joined = done }
        override fun cancel() {}
        var others = listOf("Brightside Guest", "Studio 5G")
        override fun saved() = others
        override fun forget(name: String) = WifiChange.Forgot.REFUSED
        override fun goBack(p: WifiChange.Pending, done: (Boolean) -> Unit) = done(true)
        override fun reaches(done: (Boolean) -> Unit) = done(false)
        override fun armHotspot() {}
    }

    private val radio = Radio(home)
    private val timers = ArrayList<Pair<Long, () -> Unit>>()
    private val change = WifiChange(radio, object : WifiChange.Store {
        override fun load(): WifiChange.Pending? = null
        override fun choice(): WifiChange.Choice? = null
        override fun choose(c: WifiChange.Choice?) = true
        override fun save(p: WifiChange.Pending?) = true
    }, clock = { 0L }, schedule = { ms, run -> val t = ms to run; timers += t; { timers.remove(t) } })

    private fun model() = MenuFixture.model(app, radioDefinition(app, FixedReadout(null, running = false)), wifi = WifiSettings.items(change) { true })

    private fun panel(name: String, then: (KioskSettingsOverlay) -> Unit = {}) {
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.reload = ::model
        o.show(model())
        o.previewSection(CoreSettings.NETWORK)
        then(o)
        Mockup.idle()
        Mockup.layout(o)
        Mockup.save(name, o)
    }

    private val manage = ManageFixture().also { f -> f.statusFn = { f.status.copy(sections = model().sections) } }
    private val browser = manage.Browser().also { it.signInWithHa() }

    /** The buttons that say [text], in page order: the open sheet's last. */
    private fun clicks(v: android.view.View, text: String): List<android.view.View> =
        if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { clicks(v.getChildAt(it), text) }
        else listOfNotNull(v.takeIf { (it as? android.widget.TextView)?.text?.toString() == text && it.isShown && it.hasOnClickListeners() })

    private fun html(name: String, r: HttpResponse) {
        val out = File(Mockup.dir!!, "manage").apply { mkdirs() }
        File(out, "$name.html").writeBytes(r.body)
    }

    private fun both(name: String, then: (KioskSettingsOverlay) -> Unit = {}) {
        panel(name, then)
        html(name, browser.get("/network"))
    }

    @Test fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        KioskPrefs(app).urlSetting = "http://homeassistant.local:8123/lovelace/panel"
        both("wifi-01-network")
        panel("wifi-02-sheet") { it.previewEdit(WifiSettings.TITLE) }
        panel("wifi-10-sheet-above-the-keyboard") { it.previewEdit(WifiSettings.TITLE, "Garden Shed"); Mockup.layout(it); it.previewKeyboard(400) }
        val csrf = browser.csrf()
        html("wifi-02-sheet", browser.post("/settings", mapOf("csrf" to csrf, "section" to CoreSettings.NETWORK, "key" to "Wi-Fi")))

        val studio = dev.glassworks.pane.SettingsChange.keyed(model().sections.first { it.id == CoreSettings.NETWORK }).first { it.path.endsWith("Studio 5G") }.key
        val forget = mapOf("csrf" to csrf, "section" to CoreSettings.NETWORK, "key" to studio, "value" to "run")
        html("wifi-11-forget", browser.post("/settings", forget))
        panel("wifi-11-forget") { Mockup.layout(it); clicks(it, "Forget").last().performClick() }
        radio.others = listOf("Studio 5G")
        panel("wifi-13-forget-the-last") { Mockup.layout(it); clicks(it, "Forget").last().performClick() }
        radio.others = listOf("Brightside Guest", "Studio 5G")
        panel("wifi-12-kept-by-android") { o ->
            Mockup.layout(o); clicks(o, "Forget").last().performClick()
            Mockup.idle(); clicks(o, "Forget").last().performClick()
        }

        change.start("Garden Shed", "illustrative")
        timers.filter { it.first < 60_000 }.forEach { timers.remove(it); it.second() }
        panel("wifi-03-joining")
        html("wifi-03-joining", browser.get("/network?done=wifi"))

        radio.joined!!(WifiChange.Joined.Failed(WifiChange.Why.PASSWORD))
        both("wifi-04-back-on-old-network")

        change.start("Garden Shed", "illustrative")
        timers.filter { it.first < 60_000 }.forEach { timers.remove(it); it.second() }
        radio.joined!!(WifiChange.Joined.Failed(WifiChange.Why.MAYBE_PASSWORD))
        both("wifi-08-maybe-the-password")
        panel("wifi-09-aqara-settings") { it.previewSection(dev.glassworks.frame.GenericAndroid.DEVICE) }

        radio.block = WifiChange.Block.SUGGESTIONS_ONLY
        both("wifi-05-cant-change-here")

        radio.block = WifiChange.Block.NO_OVERLAY
        both("wifi-06-needs-draw-over-other-apps")

        radio.block = WifiChange.Block.NO_LOCATION
        both("wifi-07-needs-location")
    }
}
