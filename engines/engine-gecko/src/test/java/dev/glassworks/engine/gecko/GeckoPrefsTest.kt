/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import dev.glassworks.engine.EngineSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The prefs Gecko starts with: the app's, the page guard's, then a test's own (Vitro's device parity run). */
class GeckoPrefsTest {
    private val settings = EngineSettings(secureHosts = listOf("homeassistant.local", "192.0.2.10"), zoom = 0f, remoteDebugging = false)

    /** nsStandardURL::Host leaves the brackets out, and the list is compared with that. */
    @Test fun anIpv6HostIsInTheListWithoutItsBrackets() =
        assertEquals("nas,2001:db8::1", SecureHosts.listOf(settings.copy(secureHosts = listOf("nas", "[2001:db8::1]"))))

    @Test
    fun theAppsOwnPrefsWithoutExtras() {
        val p = geckoPrefs(settings, null, emptyMap())
        assertEquals("homeassistant.local,192.0.2.10", p["dom.securecontext.allowlist"])
        assertEquals(0, p["media.autoplay.default"])
        assertFalse(p.containsKey("layout.css.devPixelsPerPx"))
        // The apps leave GeckoView's canvas as it comes: only a test turns its acceleration off.
        assertFalse(p.containsKey("gfx.canvas.accelerated"))
        assertEquals("a page is laid out above the keyboard (#4204)", false, p["dom.interactive_widget_default_resizes_visual"])
    }

    @Test
    fun aTestsPrefsGoInLastAndWinOverTheGuardsAndTheApps() {
        val p = geckoPrefs(
            settings.copy(zoom = 1.25f),
            guardPrefs = mapOf("media.autoplay.default" to 1, "network.proxy.type" to 1),
            extraPrefs = mapOf("gfx.canvas.accelerated" to false, "media.autoplay.default" to 5),
        )
        assertEquals(false, p["gfx.canvas.accelerated"])
        assertEquals(5, p["media.autoplay.default"])
        assertEquals(1, p["network.proxy.type"])
        assertEquals("1.25", p["layout.css.devPixelsPerPx"])
        // Written in that order to the YAML: a new key of the test's after the guard's.
        val keys = p.keys.toList()
        assertEquals(true, keys.indexOf("gfx.canvas.accelerated") > keys.indexOf("network.proxy.type"))
    }

    /** Vitro draws beside these pages at an Android density, whole 160ths (#4239). */
    @Test
    fun aZoomBetweenTwoDensitiesIsTheNearest() {
        assertEquals("1.33125", geckoPrefs(settings.copy(zoom = 1.33f), null, emptyMap())["layout.css.devPixelsPerPx"])
        assertFalse(geckoPrefs(settings.copy(zoom = 0.001f), null, emptyMap()).containsKey("layout.css.devPixelsPerPx"))
    }

    @Test
    fun lowRamLimitsProcessesAndDisablesGpuProcess() {
        val p = geckoPrefs(settings, null, emptyMap(), lowRam = true)
        assertEquals(1, p["dom.ipc.processCount"])
        assertEquals(false, p["dom.ipc.processPrelaunch.enabled"])
        assertEquals(false, p["fission.autostart"])
        assertEquals(false, p["layers.gpu-process.enabled"])
        val normal = geckoPrefs(settings, null, emptyMap(), lowRam = false)
        assertFalse(normal.containsKey("dom.ipc.processCount"))
        assertFalse(normal.containsKey("layers.gpu-process.enabled"))
    }
}
