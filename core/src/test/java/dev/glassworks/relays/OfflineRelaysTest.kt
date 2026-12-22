package dev.glassworks.relays

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import dev.glassworks.pane.Pane
import dev.glassworks.ui.Glass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket
import kotlin.concurrent.thread

/** The panel's relays on screen while Home Assistant is unreachable (#3524). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OfflineRelaysTest {
    private var now = 1_000_000L
    private var up = true
    private var base: String? = "http://homeassistant.local:8123"
    private var checks = 0
    private val states = arrayOf<Boolean?>(true, false)

    private inner class RelayPane(n: Int) : Pane, LocalRelays {
        override val id = "relay"
        override val localRelays = (1..n).map { i -> LocalRelay(i, { states[i - 1] }, { states[i - 1] = it }) }
    }

    private var panes: List<Pane> = listOf(RelayPane(2))
    private val root = FrameLayout(Robolectric.buildActivity(Activity::class.java).setup().get())
    private val relays = OfflineRelays(root, { panes }, { base }, { checks++; up }, { now }, { it.run() }, { it.run() })

    private fun run(seconds: Int, network: Boolean = true, screenOn: Boolean = true) = repeat(seconds / 2) {
        now += 2_000
        relays.tick(network, screenOn)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun views(v: View = root): List<View> =
        if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun texts() = views().filterIsInstance<TextView>().map { it.text.toString() }
    private fun tap(text: String) = views().first { it is TextView && it.text.toString() == text && it.isClickable }.performClick()
    private fun toggles() = views().filterIsInstance<Glass.Toggle>()

    @Test fun theButtonComesAfterTheGraceAndGoesWhenHomeAssistantAnswers() {
        run(20)
        assertEquals("nothing is added while Home Assistant answers", 0, root.childCount)
        up = false
        run(10)
        assertTrue("a short restart shows nothing", texts().isEmpty())
        run(14)
        assertEquals(listOf("Relays"), texts())
        up = true
        run(4)
        assertTrue(texts().isEmpty())
    }

    @Test fun aLostNetworkCountsWithoutAsking() {
        run(4)
        val asked = checks
        run(24, network = false)
        assertEquals(listOf("Relays"), texts())
        assertEquals(asked, checks)
    }

    @Test fun aToggleSwitchesItsOwnRelayAndFollowsIt() {
        up = false
        run(30)
        tap("Relays")
        assertEquals(listOf(true, false), toggles().map { it.checked })
        assertEquals("the card takes the button's place", 0, views().count { it is TextView && it.isClickable && it.text.toString() == "Relays" })
        toggles()[1].performClick()
        assertEquals(listOf(true, true), states.toList())
        states[1] = false // a base that refused it: the tap holds for a moment, then the toggle says what the relay says
        run(2)
        assertTrue(toggles()[1].checked)
        run(4)
        assertFalse(toggles()[1].checked)
        states[0] = null
        run(2)
        assertFalse("an unreadable relay takes no tap", toggles()[0].isEnabled)
    }

    @Test fun anOpenCardStaysWhenHomeAssistantComesBackUntilClosed() {
        up = false
        run(30)
        tap("Relays")
        up = true
        run(4)
        assertEquals(2, toggles().size)
        assertTrue(relays.back())
        assertTrue(texts().isEmpty())
        assertFalse(relays.back())
    }

    @Test fun theCardClosesWithTheScreenAndTheButtonStays() {
        up = false
        run(30)
        tap("Relays")
        run(2, screenOn = false)
        assertEquals(listOf("Relays"), texts())
    }

    @Test fun onlyAPanelWithRelaysAndAHomeAssistantChecks() {
        up = false
        panes = listOf(RelayPane(0))
        run(40)
        panes = listOf(RelayPane(1))
        base = null
        run(40)
        assertEquals(0, checks)
        assertEquals(0, root.childCount)
        base = "http://homeassistant.local:8123"
        run(30)
        assertEquals("one relay", listOf("Relay"), texts())
    }

    @Test fun checksAreRareWhileHomeAssistantAnswers() {
        run(60)
        assertEquals(6, checks)
        checks = 0
        run(120, screenOn = false)
        assertEquals(2, checks)
    }

    @Test fun aProxyWhoseHomeAssistantIsDownIsNoAnswer() {
        fun answering(status: String): Boolean = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { s ->
            thread(isDaemon = true) {
                s.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    while (r.readLine()?.isNotEmpty() == true) Unit
                    c.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }
            HomeAssistantReach.answers("http://127.0.0.1:${s.localPort}/")
        }
        assertTrue(answering("200 OK"))
        assertTrue(answering("404 Not Found"))
        assertFalse(answering("502 Bad Gateway"))
        val closed = ServerSocket(0).use { it.localPort }
        assertFalse(HomeAssistantReach.answers("http://127.0.0.1:$closed"))
    }
}
