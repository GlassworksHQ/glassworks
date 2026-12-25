package dev.glassworks.s1

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.KioskPrefs
import dev.glassworks.glassworks

/**
 * The `url` extra never restarts the app on GeckoView (#1878): not for another path, nor another port, scheme or host. On
 * the legacy engine, which holds every page to the origin it started with (#198), LegacyEngineTest. RFC 5737 hosts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowPreferences::class,
    ],
)
class UrlExtraEngineStartTest {
    private val dash = "http://192.0.2.10:8123/lovelace/0"

    private fun restarts(next: String): Boolean = GeckoPinHarness(prefs = { it.urlSetting = dash }).use { h ->
        h.newIntent(Intent().putExtra("url", next))
        assertEquals(next, KioskPrefs(h.app).urlSetting)
        assertEquals("s1.load $next", h.events.last())
        assertEquals(next, h.app.glassworks.engine.started!!.dashboard)
        h.logs("Glassworks").any { it.startsWith("restart deferred") }
    }

    @Test fun noAddressRestartsIt() {
        for (next in listOf("http://192.0.2.10:8124/lovelace/0", "https://192.0.2.10:8123/lovelace/0", "http://192.0.2.11:8123/lovelace/0", "http://192.0.2.10:8123/lovelace/1"))
            assertFalse(next, restarts(next))
    }
}
