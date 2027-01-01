/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko.legacy

import dev.glassworks.i18n.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The legacy engine's guard (#198): its Gecko prefs, and what the page shows when the lockdown is slow to start. */
class LockdownTest {
    @After fun english() = Language.reset()

    /** The extension starts with the same English the app has, until the app sends its words in the panel's language. */
    @Test fun `the extension's own words are the catalog's English`() {
        Language.setProfile("en")
        val script = java.io.File("src/main/assets/lockdown/background.js").readText()
        for ((name, text) in Lockdown.words()) assertTrue(name, script.contains("  $name: \"$text\","))
    }

    @Test fun `the note and the screen speak the panel's language`() {
        Language.setProfile("de")
        assertEquals("Inhalte von {host} blockiert.", Lockdown.words()["blocked"])
        val none = Lockdown("test").also { it.start(null) }
        assertTrue(none.refusedAppLoad("http://192.0.2.10:8123/").startsWith("Home Assistant kann nicht laden"))
    }

    /**
     * Every pref the lockdown sets, pinned: dropping one (WebRTC, an early connection, Early Hints) is a hole that no
     * other test sees. A change here is a change to what a frozen engine may reach; update it on purpose.
     */
    @Test fun `the lockdown's prefs, all of them`() {
        assertEquals(
            mapOf(
                "dom.ipc.processCount" to 1,
                "dom.ipc.processPrelaunch.enabled" to false,
                "fission.autostart" to false,
                "layers.gpu-process.enabled" to false,
                "media.peerconnection.enabled" to false,
                "media.peerconnection.ice.default_address_only" to true,
                "media.peerconnection.ice.no_host" to true,
                "network.dns.disablePrefetch" to true,
                "network.dns.disablePrefetchFromHTTPS" to true,
                "network.predictor.enabled" to false,
                "network.predictor.enable-prefetch" to false,
                "network.prefetch-next" to false,
                "network.http.speculative-parallel-limit" to 0,
                "network.early-hints.enabled" to false,
                "network.early-hints.preconnect.enabled" to false,
                "security.mixed_content.upgrade_display_content" to false,
            ),
            Lockdown("test").prefs,
        )
    }

    /** The app's own load refused, with nothing on screen: the words say why (#198 part 2). RFC 5737 hosts. */
    @Test fun `a refused app load says whether there's no dashboard or it's another address`() {
        val none = Lockdown("test").also { it.start(null) }
        assertEquals(Lockdown.NO_DASHBOARD, none.refusedAppLoad("http://192.0.2.10:8123/"))

        val started = Lockdown("test").also { it.start("http://192.0.2.10:8123/lovelace/0") }
        started.start("http://192.0.2.11:8123/") // ignored: the origin is set once
        assertFalse(started.allows(dev.glassworks.engine.gecko.PageGuard.Load.PAGE, "http://192.0.2.11:8123/"))
        val why = started.refusedAppLoad("http://192.0.2.11:8123/")
        assertTrue(why, why.startsWith("192.0.2.11:8123 isn't the Home Assistant address the panel started with"))
        assertTrue(why, why.contains("restart the app"))
        // Home Assistant's host and port on https: named with its scheme, so it doesn't read as HA's own address (#455).
        val https = started.refusedAppLoad("https://192.0.2.10:8123/")
        assertTrue(https, https.startsWith("https://192.0.2.10:8123 isn't the Home Assistant address the panel started with"))
    }

    /** A language's listeners run on the thread that changed it, and GeckoView's port takes messages on the main thread only. */
    @Test fun `a new language reaches the extension on the main thread`() {
        val main = mutableListOf<Long>()
        val lockdown = Lockdown("test") { ms, _ -> main += ms }
        lockdown.languageChanged()
        assertEquals(listOf(0L), main)
    }

    /** The extension never connects: after [Lockdown.READY_TIMEOUT_MS] the page says so, and the load still waits. */
    @Test fun `a lockdown that doesn't start says so after the timeout, and nothing loads`() {
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val lockdown = Lockdown("test") { ms, task -> timers += ms to task }
        var loaded = 0
        val shown = mutableListOf<String>()

        lockdown.whenReady({ loaded++ }, { shown += it })
        lockdown.whenReady({ loaded++ }, { shown += it })
        assertEquals("one timer, however many loads wait", listOf(Lockdown.READY_TIMEOUT_MS), timers.map { it.first })
        assertTrue("nothing to say before the timeout", shown.isEmpty())

        timers.single().second()
        assertEquals(listOf(Lockdown.SLOW, Lockdown.SLOW), shown)
        assertEquals("the loads still wait for the lockdown", 0, loaded)

        var late = ""
        lockdown.whenReady({ loaded++ }, { late = it })
        assertEquals("a load after the timeout hears it at once", Lockdown.SLOW, late)
        assertEquals(0, loaded)
    }
}
