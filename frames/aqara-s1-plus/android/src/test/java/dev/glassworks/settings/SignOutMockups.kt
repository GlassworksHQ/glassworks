/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.manage.ManageFixture
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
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

/**
 * Who the panel is signed in as, with the way out, on the panel and on Manage. Illustrative values only. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*SignOutMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignOutMockups {
    @Before fun setUp() { Mockup.interFromSources(); FakeAndroidKeyStore.install() }

    @After fun tearDown() { FakeAndroidKeyStore.uninstall(); Language.reset() }

    @Test fun mockups() = mockups("", "Sign out")
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun square() = mockups("480-en-", "Sign out")
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun squareInGerman() { Language.setProfile("de"); mockups("480-de-", "Abmelden") }

    private fun mockups(prefix: String, out: String) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val app = RuntimeEnvironment.getApplication()
        KioskPrefs(app).setHaUrl("http://192.0.2.10:8123", "mdns", "id-home")
        var signedIn = true
        fun model() = MenuFixture.model(app, radioDefinition(app, FixedReadout(null, running = false)), account = Catalog("auth")("auth.account.signed_in_as", "name" to "Alex").takeIf { signedIn },
            live = CoreSettings.Live(factoryReset = { it(null) }, signOut = { it(null) }, signInLeft = { Catalog("auth")("auth.sign_out.left") }))
        fun panel(name: String, then: (KioskSettingsOverlay) -> Unit = {}) {
            val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
            o.show(model())
            o.previewSection("dashboard")
            Mockup.idle()
            val m = app.resources.displayMetrics
            Mockup.layout(o, m.widthPixels, m.heightPixels)
            then(o)
            Mockup.idle()
            Mockup.save(prefix + name, o, m.widthPixels, m.heightPixels)
        }
        panel("signout-01-row")
        panel("signout-02-question") { o -> button(o, out)!!.performClick() }
        signedIn = false
        panel("signout-03-left-to-do")
        signedIn = true
        if (prefix.isNotEmpty()) return
        val f = ManageFixture().also { f -> f.statusFn = { f.status.copy(sections = model().sections) } }
        val dir = File(Mockup.dir!!, "manage").apply { mkdirs() }
        File(dir, "signout-01-row.html").writeBytes(f.Browser().also { it.signInWithHa() }.get("/dashboard").body)
    }

    private fun button(v: android.view.View, text: String): android.view.View? =
        if (v is android.view.ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { button(v.getChildAt(it), text) }
        else v.takeIf { (it as? android.widget.TextView)?.text?.toString() == text && it.isShown }
}
