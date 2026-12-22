package dev.glassworks.relays

import android.app.Activity
import android.app.Application
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.runningRelayPanes
import dev.glassworks.ui.Glass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.time.Duration
import kotlin.concurrent.thread

/** The panel's relays on screen while Home Assistant is unreachable (#3524). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OfflineRelaysTest {
    private var now = 1_000_000L
    private var up = true
    private var base: String? = "http://homeassistant.local:8123"
    private var checks = 0
    private var stuck = false
    private var overSetup = false
    private val heard = ArrayList<Boolean>()
    private val states = arrayOf<Boolean?>(true, false)

    private inner class RelayPane(n: Int) : Pane, LocalRelays {
        override val id = "relay"
        override fun homeAssistantAway(away: Boolean) { heard += away }
        override val localRelays = (1..n).map { i -> LocalRelay(i, { states[i - 1] }, { states[i - 1] = it }) }
    }

    private var panes: List<Pane> = listOf(RelayPane(2))
    private val definitions = listOf(object : PaneDefinition {
        override val id = "relay"
        override val switch = PaneSwitch(
            RuntimeEnvironment.getApplication().getSharedPreferences("offline-relays-test", 0), "relay_enabled", default = true,
            title = "Relays", detail = "", objectId = "relay_pane", entityName = "Relay pane", icon = "", inSetup = false, offNote = "",
        )
    })
    /** In a window: a view outside one holds its delayed work and its taps. */
    private val root = Robolectric.buildActivity(Activity::class.java).setup().get().let { a -> FrameLayout(a).also(a::setContentView) }
    private val relays = OfflineRelays(root, { panes.runningRelayPanes(definitions) }, { base }, { overSetup }, { checks++; up }, { now }, { if (!stuck) it.run() }, { it.run() })

    private fun run(seconds: Int, network: Boolean = true, screenOn: Boolean = true) = repeat(seconds / 2) {
        now += 2_000
        relays.tick(network, screenOn)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        layout()
    }

    private fun layout() {
        root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 960, 480)
    }

    private fun overlay() = views().filterIsInstance<RelaysOverlay>().single()
    private fun tab() = views().first { it.isClickable && it.contentDescription?.toString()?.startsWith("Relay") == true }
    private fun pull() { tab().performClick(); run(2) }

    /** A finger from ([x], 240) to [to], in steps, on a 960x480 screen at mdpi. */
    private fun drag(x: Float, to: Float) {
        val at = SystemClock.uptimeMillis()
        fun send(action: Int, px: Float, t: Long) = MotionEvent.obtain(at, at + t, action, px, 240f, 0).let { root.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, x, 0)
        for (i in 1..10) send(MotionEvent.ACTION_MOVE, x + (to - x) * i / 10, i * 100L)
        send(MotionEvent.ACTION_UP, to, 1_100)
        run(2)
    }

    private fun views(v: View = root): List<View> =
        if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun texts() = views().filterIsInstance<TextView>().map { it.text.toString() }
    private fun toggles() = views().filterIsInstance<Glass.Toggle>()

    @Test fun theTabComesAfterTheGraceAndGoesWhenHomeAssistantAnswers() {
        run(20)
        assertEquals("nothing is added while Home Assistant answers", 0, root.childCount)
        up = false
        run(10)
        assertTrue("a short restart shows nothing", texts().isEmpty())
        run(14)
        assertTrue(tab().isClickable)
        up = true
        run(4)
        assertTrue(views().filterIsInstance<RelaysOverlay>().isEmpty())
    }

    @Test fun aLostNetworkCountsWithoutAsking() {
        run(4)
        val asked = checks
        run(24, network = false)
        assertEquals("Relays", tab().contentDescription)
        assertEquals(asked, checks)
    }

    @Test fun aCheckThatNeverEndsDoesntHideALostNetwork() {
        stuck = true
        run(4)
        run(24, network = false)
        assertEquals("Relays", tab().contentDescription)
    }

    @Test fun aToggleSwitchesItsOwnRelayAndFollowsIt() {
        up = false
        run(30)
        pull()
        assertEquals(listOf(true, false), toggles().map { it.checked })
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

    @Test fun anOpenPanelStaysWhenHomeAssistantComesBackUntilClosed() {
        up = false
        run(30)
        pull()
        up = true
        run(4)
        assertEquals(2, toggles().size)
        assertTrue(relays.back())
        run(2)
        assertTrue(texts().isEmpty())
        assertFalse(relays.back())
    }

    @Test fun thePanelClosesWithTheScreenAndTheTabStays() {
        up = false
        run(30)
        pull()
        run(2, screenOn = false)
        assertTrue(toggles().isEmpty())
        assertTrue(tab().isClickable)
    }

    @Test fun theTabSaysItsNameThenRests() {
        up = false
        while (texts().isEmpty()) run(2)
        assertEquals(listOf("Relays"), texts())
        run(10)
        assertTrue(texts().isEmpty())
        assertEquals("Relays", tab().contentDescription)
    }

    @Test fun theTabComesWithoutItsNameOverSetupsWifiStep() {
        overSetup = true
        run(40, network = false)
        assertTrue(texts().isEmpty())
        assertTrue(tab().isClickable)
        pull()
        assertEquals(2, toggles().size)
    }

    @Test fun setupCuttingInDropsTheName() {
        up = false
        while (texts().isEmpty()) run(2)
        overSetup = true
        run(2)
        assertTrue(texts().isEmpty())
        assertTrue(tab().isClickable)
    }

    @Test fun theTabGoesWhenSetupStarts() {
        up = false
        run(40)
        assertTrue(tab().isClickable)
        base = null // MainActivity's, while the panel is being set up
        run(2)
        assertTrue(views().filterIsInstance<RelaysOverlay>().isEmpty())
    }

    @Test fun aDragPullsThePanelOutAndPushesItBack() {
        up = false
        run(40)
        drag(950f, 900f)
        assertFalse("a short pull falls back", overlay().isOpen)
        assertEquals(0f, overlay().out)
        drag(950f, 650f)
        assertTrue(overlay().isOpen)
        assertEquals(1f, overlay().out)
        assertEquals(2, toggles().size)
        drag(700f, 940f)
        assertFalse(overlay().isOpen)
        assertTrue(toggles().isEmpty())
        assertEquals("a drag switches nothing", listOf<Boolean?>(true, false), states.toList())
    }

    @Test fun touchesBesideTheTabGoThrough() {
        up = false
        var under = 0
        root.addView(View(root.context).apply { setOnClickListener { under++ } }, 0, FrameLayout.LayoutParams(-1, -1))
        run(40)
        drag(400f, 400f)
        assertEquals(1, under)
        drag(300f, 100f)
        assertFalse(overlay().isOpen)
    }

    @Test fun theTabKeepsClearOfTheTimers() {
        fun top(dock: RectF?) = RelaysOverlay.tabTop(480, 108, 76, dock, 16) + 16 // where the visible tab starts
        assertEquals(202, top(null))
        assertEquals("timers lower down don't move it", 202, top(RectF(700f, 300f, 950f, 460f)))
        assertEquals("timers mid-edge: above", 108, top(RectF(700f, 200f, 950f, 300f)))
        assertEquals("more room below", 246, top(RectF(700f, 100f, 950f, 230f)))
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
        assertEquals("one relay", "Relay", tab().contentDescription)
    }

    @Test fun aRelayPaneThatIsOffHasNoTab() {
        up = false
        definitions.single().switch.on = false
        run(40)
        assertEquals(0, checks)
        assertEquals(0, root.childCount)
        definitions.single().switch.on = true
        run(40)
        pull()
        assertEquals(2, toggles().size)
        definitions.single().switch.on = false // while the panel is open: its relays are no longer read
        run(2)
        assertTrue(views().filterIsInstance<RelaysOverlay>().isEmpty())
    }

    @Test fun anOpenPanelFollowsTheRelaysOfARestartedPane() {
        up = false
        run(40)
        pull()
        val after = arrayOf(false, false)
        panes = listOf(object : Pane, LocalRelays {
            override val id = "relay"
            override val localRelays = (1..2).map { i -> LocalRelay(i, { after[i - 1] }, { after[i - 1] = it }) }
        })
        run(2)
        assertEquals(listOf(false, false), toggles().map { it.checked })
        toggles()[1].performClick()
        assertEquals(listOf(false, true), after.toList())
        assertEquals("the old pane's relays are left alone", listOf<Boolean?>(true, false), states.toList())
    }

    @Test fun aRelayPaneHearsWhenHomeAssistantGoesAndComesBack() {
        run(20)
        assertEquals("once while it is there", listOf(false), heard)
        up = false
        run(40)
        assertEquals(listOf(false, true), changes())
        heard.clear()
        run(4)
        assertEquals("on every tick while it lasts: the pane may have restarted", listOf(true, true), heard)
        heard.clear()
        panes = listOf(RelayPane(2)) // the device restarted: a new pane has to hear it too
        run(2)
        assertEquals(listOf(true), heard)
        up = true
        run(10)
        assertEquals(listOf(true, false), changes())
        assertEquals("once again", 1, heard.count { !it })
        relays.destroy()
        assertEquals(1, heard.count { !it })
    }

    @Test fun nothingStaysBorrowedWhenTheScreenIsTornDown() {
        up = false
        run(40)
        relays.destroy()
        assertEquals(listOf(false, true, false), changes())
    }

    /** What the pane heard, without the repeats. */
    private fun changes() = heard.filterIndexed { i, away -> i == 0 || away != heard[i - 1] }

    @Test fun checksAreRareWhileHomeAssistantAnswers() {
        run(60)
        assertEquals(6, checks)
        checks = 0
        run(120, screenOn = false)
        assertEquals(2, checks)
    }

    @Test fun aProxyWhoseHomeAssistantIsDownIsNoAnswer() {
        fun answering(status: String): Boolean = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { s -> // nosemgrep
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
        val closed = ServerSocket(0).use { it.localPort } // nosemgrep
        assertFalse(HomeAssistantReach.answers("http://127.0.0.1:$closed"))
    }
}
