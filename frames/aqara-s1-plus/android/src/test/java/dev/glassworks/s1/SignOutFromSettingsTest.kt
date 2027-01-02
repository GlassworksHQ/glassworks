/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.auth.HaAuth
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.settings.KioskSettingsOverlay
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** *Sign out* in the settings over the real dashboard: the menu goes, and what shows is the panel's sign-in. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = KioskApp::class, qualifiers = "w960dp-h480dp-land-hdpi", instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class, GeckoShadows.ShadowSessionController::class,
        GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class, GeckoShadows.ShadowStorageController::class, GeckoShadows.ShadowPreferences::class,
    ],
)
class SignOutFromSettingsTest {
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }

    private fun signOut(answers: Boolean, then: (GeckoPinHarness, KioskSettingsOverlay, String) -> Unit) {
        val ha = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        ha.createContext("/") { x -> x.sendResponseHeaders(if (answers) 200 else 503, -1); x.close() }
        ha.start()
        val base = "http://127.0.0.1:${ha.address.port}"
        try {
            GeckoPinHarness(prefs = { it.urlSetting = "$base/lovelace/0"; it.haSeen = true }).use { h ->
                h.signIn(base)
                h.newIntent(Intent().putExtra("kiosk_settings", true))
                val menu = views(h.activity.window.decorView).filterIsInstance<KioskSettingsOverlay>().single()
                assertTrue(menu.isShowing)
                menu.previewSection("dashboard")
                h.idle()
                fun press(inside: View) = views(inside).filterIsInstance<TextView>().single { it.isShown && it.isClickable && it.text.toString() == "Sign out" }.performClick()
                press(menu)
                h.idle()
                press(menu.previewSheet()!!)
                val end = System.nanoTime() + 10_000_000_000
                while (HaAuth.signedIn) { assertTrue("signed out", System.nanoTime() < end); h.advance(16); Thread.sleep(5) }
                repeat(40) { h.advance(16); Thread.sleep(2) }
                then(h, menu, "$base/lovelace/0")
            }
        } finally {
            ha.stop(0)
        }
    }

    @Test fun theMenuGoesAndThePanelAsksForASignIn() = signOut(answers = true) { h, menu, dashboard ->
        assertFalse(menu.isShowing)
        assertEquals("the page that asks, in a session of its own", "s${GeckoShadows.sessions.size}.load $dashboard", h.events.last { ".load " in it })
        assertTrue(h.logs("Glassworks").any { it.startsWith("Signed out; showing the sign-in screen") })
    }

    /** What's left to do in Home Assistant is on the page, which stays until the person closes it. */
    @Test fun withSomethingLeftToDoItStaysOpen() = signOut(answers = false) { _, menu, _ ->
        assertTrue(menu.isShowing)
        assertTrue(views(menu).filterIsInstance<TextView>().any { it.isShown && "Refresh tokens" in it.text })
    }
}
