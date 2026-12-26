package dev.glassworks.setup

import android.app.Application
import android.view.ViewGroup
import dev.glassworks.pane.PaneChoice
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.SetupEyes.button
import dev.glassworks.setup.SetupEyes.scroll
import dev.glassworks.setup.SetupEyes.tile
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Setup's Panes step with many panes (#121, the maintainer's review): the tiles sit two to a row and scroll over Continue,
 * which stays on the screen. No pane's name or line is ever cut short.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text sizes: what fits is what the fonts leave
class SetupPanesGridTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun interFromSources() = Mockup.interFromSources()
    @After fun reset() = RuntimeEnvironment.setFontScale(1f)

    /** The panes once #118 and #121 are in, then two made up for a longer list. Longest name included. */
    private val names = listOf(
        "Voice" to "Assist and timers", "Music" to "A Sendspin speaker", "Notifications" to "On-screen alerts",
        "Zigbee / Thread radio" to "For your devices", "Bluetooth proxy" to "For BLE sensors", "Wall base" to "The S1's wired base",
        "Camera" to "The panel's camera in HA", "Matter" to "Join Matter devices",
    )

    private fun step(n: Int, h: Int = Mockup.H): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1(), names.take(n).map { (t, d) -> SetupPane(PaneChoice(t, d, on = { false }, apply = { null }), emptyList()) })
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(SetupOverlay.Model(
            step = SetupFlow.PANES, done = setOf(SetupFlow.WIFI, SetupFlow.HA),
            wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
            haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10", signedIn = true,
        ))
        Mockup.idle()
        Mockup.layout(s, Mockup.W, h)
        return s
    }


    @Test fun nothingIsCutAndContinueStaysWhateverTheNumberOfPanes() {
        for (n in 1..8) {
            val s = step(n)
            assertTrue("$n panes: Continue cut off", SetupEyes.whole(s, button(s, "Continue")))
            SetupEyes.assertWhole("$n panes", s, Mockup.W, Mockup.H)
        }
    }

    /** #2130: a short window or bigger letters never leave the tiles with no room. */
    @Test fun aShortWindowOrBigLettersKeepTheTilesInReach() {
        for ((what, h, scale) in listOf(Triple("a short window", 360, 1f), Triple("letters at 1.3", Mockup.H, 1.3f), Triple("letters at 2", Mockup.H, 2f))) {
            RuntimeEnvironment.setFontScale(scale)
            val s = step(8, h)
            assertTrue("$what: room for them: ${scroll(s).height}", scroll(s).height >= 140 * s.resources.displayMetrics.density)
            assertTrue("$what: they scroll", scroll(s).canScrollVertically(1))
            SetupEyes.assertWhole(what, s, Mockup.W, h)
        }
    }

    @Test fun twoToARowEachAsTallAsItsRow() {
        val s = step(8)
        for (r in names.chunked(2)) assertEquals(r.toString(), tile(s, r[0].first).height, tile(s, r[1].first).height)
        assertEquals("two to a row", tile(s, "Voice").top, tile(s, "Music").top)
    }

    @Test fun eightPanesScrollToTheLastOne() {
        RuntimeEnvironment.setFontScale(1.3f) // at the usual size all eight are there at once
        val s = step(8)
        assertFalse("the last one starts out of view", SetupEyes.whole(s, tile(s, "Matter")))
        scroll(s).scrollTo(0, scroll(s).getChildAt(0).height)
        Mockup.layout(s)
        assertTrue("the last one in full", SetupEyes.whole(s, tile(s, "Matter")))
        assertTrue("Continue still in full", SetupEyes.whole(s, button(s, "Continue")))
    }

    @Test fun fourPanesNeedNoScroll() {
        val s = step(4)
        assertFalse(scroll(s).canScrollVertically(1))
        for ((t, _) in names.take(4)) assertTrue("$t in full", SetupEyes.whole(s, tile(s, t)))
    }
}
