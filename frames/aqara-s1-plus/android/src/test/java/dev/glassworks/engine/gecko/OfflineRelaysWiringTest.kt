package dev.glassworks.engine.gecko

import dev.glassworks.s1.KioskApp
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.glassworks
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import dev.glassworks.pane.Pane
import dev.glassworks.relays.OfflineRelayScreen
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** The relays' screen (#3524) in the real activity: what brings it, what its button does, and what Back does. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = KioskApp::class, qualifiers = "w960dp-h480dp-land-hdpi",
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowStorageController::class,
    ],
)
class OfflineRelaysWiringTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    /** Nothing listens here until [answer]. */
    private val port = ServerSocket(0, 1, loopback).use { it.localPort } // nosemgrep
    private val base = "http://127.0.0.1:$port"
    private val dash = "$base/lovelace/0"
    private val states = arrayOf(false, true, false)

    private val pane = object : Pane, LocalRelays {
        override val id = "test-relays"
        override val localRelays = (1..3).map { n -> LocalRelay(n, { states[n - 1] }, { states[n - 1] = it }) }
    }

    private fun harness() = GeckoPinHarness(prefs = { it.urlSetting = dash; it.haSetupSkipped = true }).also {
        it.app.glassworks.panes = listOf(pane)
        it.advance(2_100) // the first tick knows the relays
    }

    private fun GeckoPinHarness.screen() = rootChildren().filterIsInstance<OfflineRelayScreen>().singleOrNull()
    private fun GeckoPinHarness.covered() = screen()?.covers == true

    private fun views(v: View): List<View> =
        if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun GeckoPinHarness.texts() = views(screen()!!).filterIsInstance<TextView>().map { it.text.toString() }
    private fun GeckoPinHarness.press(text: String) = views(screen()!!).filterIsInstance<TextView>().single { it.text.toString() == text }.performClick()

    /**
     * The reach check runs on a thread of its own, in real time: up to 2 s where a closed port is slow to refuse (Windows).
     * [stepMs] is how far the activity's clock goes per 20 ms: 20 keeps the 10 s to the next retry from running out first.
     */
    private fun GeckoPinHarness.until(what: String, stepMs: Long = 100, ok: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000
        while (!ok()) {
            assertTrue("no $what", System.nanoTime() < end)
            Thread.sleep(20)
            advance(stepMs)
        }
    }

    private fun GeckoPinHarness.fail() {
        progress.onPageStart(session, dash)
        progress.onPageStop(session, false)
    }

    @Test
    fun `a dashboard that doesn't load brings the relays, and Try now loads it again`() = harness().use { h ->
        assertFalse(h.covered())
        h.fail()
        h.until("relays", stepMs = 20) { h.covered() }
        // The loading screen holds "Connecting" for a moment before it says it can try again.
        h.until("Try now", stepMs = 20) { "Try now" in h.texts() }
        assertTrue(h.texts().toString(), h.texts().any { it.startsWith("Offline since ") })
        views(h.screen()!!).first { it.contentDescription?.startsWith("Relay 1,") == true }.performClick()
        h.until("switched relay", stepMs = 20) { states[0] }
        assertEquals(listOf("s1.load $dash"), h.eventsDuring { h.press("Try now") })
        assertTrue("the relays stay through the retry", h.covered())
        assertEquals(listOf(true, true, false), states.toList())
    }

    @Test
    fun `over a dashboard the button and Back uncover it, and the relays go when Home Assistant answers`() = harness().use { h ->
        h.progress.onPageStart(h.session, dash)
        h.progress.onPageStop(h.session, true)
        h.send(h.connect(dash), JSONObject().put("type", "ready").put("why", "frontend/loaded"), replies = 0)
        h.advance(1_000)
        assertFalse(h.loading.isShowing)
        h.until("relays") { h.covered() }
        h.press("Dashboard")
        assertFalse(h.covered())
        views(h.screen()!!).single { it.contentDescription == "Relays" }.performClick()
        assertTrue(h.covered())
        @Suppress("DEPRECATION")
        assertEquals("Back stays off the page", emptyList<String>(), h.eventsDuring { h.activity.onBackPressed() })
        assertFalse(h.covered())
        ServerSocket(port, 5, loopback).use { s -> // nosemgrep
            thread(isDaemon = true) {
                runCatching {
                    while (true) s.accept().use { c ->
                        val r = c.getInputStream().bufferedReader()
                        while (r.readLine()?.isNotEmpty() == true) Unit
                        c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    }
                }
            }
            h.until("dashboard") { h.screen()!!.visibility == View.GONE }
        }
        assertEquals("reconnecting switches nothing", listOf(false, true, false), states.toList())
    }
}
