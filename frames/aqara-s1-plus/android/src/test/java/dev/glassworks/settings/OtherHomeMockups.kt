/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.StoredAuth
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.HaService
import dev.glassworks.manage.ManageFixture
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.HaOrderCases
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.setup.SetupFlow
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.testing.FakeAndroidKeyStore
import dev.glassworks.ui.Mockup
import java.io.File
import org.junit.After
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
 * Another Home Assistant on the network: its row on the panel and on Manage (render the HTML), the question, and the
 * *Can't reach Home Assistant* screen that mentions it. Illustrative values only. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*OtherHomeMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OtherHomeMockups {
    @get:Rule val light = LightInPlace()
    @Before fun setUp() { Mockup.interFromSources(); FakeAndroidKeyStore.install() }

    @After fun tearDown() = FakeAndroidKeyStore.uninstall()

    @Test fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val app = RuntimeEnvironment.getApplication()
        val prefs = KioskPrefs(app)
        prefs.setHaUrl("http://192.0.2.10:8123", HaDiscovery.SOURCE_MDNS, "id-home")
        prefs.auth = StoredAuth("http://192.0.2.10:8123", "http://192.0.2.41:8099/", "made-up-refresh-token")
        val d = HaDiscovery(app, object : HttpPoster {
            override fun postForm(url: String, body: String) = -1 to ""
            override fun get(url: String, maxBytes: Int) = 200 to """{"name":"Home Assistant"}"""
        }) { _, _ -> }
        prefs.haSeen = true
        d.onService(HaService("id-home", "Brightside", listOf("http://192.0.2.10:8123")))
        d.onService(HaService("id-test", "Test bench", listOf("http://192.0.2.66:8123")))
        fun model() = MenuFixture.model(app, radioDefinition(app, FixedReadout(null, running = false)), discovery = d)

        fun panel(name: String, then: (KioskSettingsOverlay) -> Unit = {}) {
            val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
            o.show(model())
            o.previewSection("dashboard")
            Mockup.idle()
            Mockup.layout(o)
            then(o)
            Mockup.idle()
            Mockup.layout(o)
            Mockup.save(name, o)
        }
        panel("other-01-row")
        panel("other-02-question") { o -> button(o, "Use it")!!.performClick() }

        val f = ManageFixture().also { f -> f.statusFn = { f.status.copy(sections = model().sections) } }
        val out = File(Mockup.dir!!, "manage").apply { mkdirs() }
        File(out, "other-01-row.html").writeBytes(f.Browser().also { it.signInWithHa() }.get("/dashboard").body)

        val a = Mockup.activity()
        val loading = LoadingOverlay(a)
        a.setContentView(loading)
        loading.show(LoadingOverlay.State.Unreachable("192.0.2.10", android.os.SystemClock.elapsedRealtime() + 4_000, other = true))
        loading.previewBoot(LoadingOverlay.BOOT_END_MS)
        Mockup.idle()
        Mockup.layout(loading)
        Mockup.save("other-03-cant-reach", loading)

        // Nobody knows whether the address the panel has now is another Home Assistant's: setup asks, and the settings.
        val setup = SetupOverlay(Mockup.activity(), TestFrames.s1())
        Mockup.show(setup)
        setup.render(SetupOverlay.Model(SetupFlow.HA, setOf(SetupFlow.WIFI, SetupFlow.SIGNIN), HaOrderCases.online, "http://192.0.2.99:8123", "", "192.0.2.41",
            signedIn = true, homeChosen = true, leftHome = dev.glassworks.discovery.LeftHome("http://192.0.2.10:8123", "Brightside")))
        Mockup.idle()
        Mockup.layout(setup)
        Mockup.save("other-04-setup-asks", setup)
        prefs.setUrlSetting("http://192.0.2.99:8123", d.moves.changed("http://192.0.2.99:8123"))
        panel("other-05-settings-ask")
        panel("other-06-another") { o -> button(o, "Remove access")!!.performClick() }
        File(out, "other-05-settings-ask.html").writeBytes(f.Browser().also { it.signInWithHa() }.get("/dashboard").body)
        d.stop()
    }

    private fun button(v: android.view.View, text: String): android.view.View? =
        if (v is android.view.ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { button(v.getChildAt(it), text) }
        else v.takeIf { (it as? android.widget.TextView)?.text?.toString() == text && it.isShown }
}
