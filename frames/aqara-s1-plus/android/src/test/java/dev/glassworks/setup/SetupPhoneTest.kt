package dev.glassworks.setup

import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.pane.PaneChoice
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Setup on a phone (the generic app on a 360x640 dp screen, the smallest common one), either way up, and on a square
 * panel: every step keeps its heading, its words and its buttons, and what doesn't fit over the buttons scrolls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text sizes: what fits is what the fonts leave
class SetupPhoneTest {
    @Before fun interFromSources() = Mockup.interFromSources()

    private val names = listOf(
        "Voice" to "Assist and timers", "Music" to "A Sendspin speaker", "Notifications" to "On-screen alerts",
        "Bluetooth proxy" to "For BLE sensors", "Camera" to "The panel's camera in HA", "Matter" to "Join Matter devices",
    )
    private val online = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi")
    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)

    private fun model(step: String, wifi: WifiSetupStatus.Snapshot = online, done: Set<String> = SetupFlow.ids(true, emptyList()).takeWhile { it != step }.toSet()) =
        SetupOverlay.Model(
            step = step, done = done, wifi = wifi, haUrl = "http://homeassistant.local:8123", haSource = "mdns",
            panelIp = "192.0.2.10", signedIn = false,
        )

    private fun screen(m: SetupOverlay.Model, w: Int, h: Int, phone: Boolean = true): SetupOverlay {
        val a = Mockup.activity()
        val frame = if (phone) TestFrames.phone(a) else TestFrames.s1()
        val s = SetupOverlay(a, frame, names.map { (t, d) -> SetupPane(PaneChoice(t, d, on = { false }, apply = { null }), emptyList()) })
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(m)
        // Laid out by the activity's window at the screen's size, less its bars: twice, for what the first pass moved
        // (the rail's strip, the card's scroll).
        Mockup.idle()
        s.requestLayout()
        Mockup.idle()
        assertTrue("laid out ${s.width}x${s.height} for a ${w}x$h screen", s.width in w - 200..w && s.height in h - 200..h)
        return s
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }
    private fun rect(v: View) = Rect().also { v.getGlobalVisibleRect(it) }
    private fun whole(v: View) = Rect().let { r -> v.getGlobalVisibleRect(r) && r.height() == v.height && r.width() == v.width }
    private fun cut(t: TextView) = t.layout?.let { l -> (0 until l.lineCount).any { l.getEllipsisCount(it) > 0 } } ?: true
    private fun buttons(s: View) = views(s).filterIsInstance<TextView>().filter { it.isShown && it.isClickable && it.text.isNotEmpty() }.toList()
    private fun heading(s: View, text: String) = Mockup.label(s, text)

    /** The steps a phone shows most, each with its heading. */
    private val steps = listOf(
        model(SetupFlow.WIFI, done = setOf(SetupFlow.WIFI)) to "Connected to Example-WiFi",
        model(SetupFlow.HA) to "Say yes on your phone",
        model(SetupFlow.HA).copy(haUrl = null) to "Find Home Assistant",
        model(SetupFlow.SIGNIN) to "There it is",
        model(SetupFlow.PANES) to "What should it do?",
    )

    @Test fun uprightEveryHeadingIsWhole() = headingsWhole(720, 1280, "upright")

    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun onItsSideEveryHeadingIsWhole() = headingsWhole(1280, 720, "on its side")

    @Test fun uprightEveryButtonIsOnScreenAndNoneOverlap() = buttonsOnScreen(720, 1280, "upright")

    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun onItsSideEveryButtonIsOnScreenAndNoneOverlap() = buttonsOnScreen(1280, 720, "on its side")

    private fun headingsWhole(w: Int, h: Int, way: String) {
        for ((m, title) in steps) assertFalse("$way: \"$title\" cut short", cut(heading(screen(m, w, h), title)))
    }

    private fun buttonsOnScreen(w: Int, h: Int, way: String) {
        for ((m, title) in steps) {
            val s = screen(m, w, h)
            val screen = rect(s)
            for (b in buttons(s)) assertTrue("$way, $title: \"${b.text}\" off screen at ${rect(b)}", screen.contains(rect(b)) && whole(b))
            SetupEyes.assertWhole("$way, $title", s, s.width, s.height)
        }
    }

    @Test @Config(qualifiers = Mockup.PORTRAIT)
    fun keyboardResizeKeepsTheAddressFieldInPortrait() {
        val s = screen(model(SetupFlow.HA).copy(haUrl = null), 750, 1334)
        val address = views(s).filterIsInstance<android.widget.EditText>().single { it.isShown }
        address.requestFocus()
        val width = address.width
        // adjustResize leaves a shorter window with the same screen configuration.
        for (h in listOf(600, 1334)) {
            Mockup.layout(s, 750, h)
            assertEquals(width, address.width)
            assertTrue(address.isFocused)
        }
    }

    /** Upright, the panes scroll to the last one, and Continue stays whole under them. */
    @Test fun uprightPanesScrollToTheLast() {
        val s = screen(model(SetupFlow.PANES), 720, 1280)
        for ((t, d) in names) {
            assertFalse("\"$t\" cut short", cut(Mockup.label(s, t)))
            assertFalse("\"$d\" cut short", cut(Mockup.label(s, d)))
        }
        val scroll = SetupEyes.scroll(s)
        assertTrue("six panes scroll", scroll.canScrollVertically(1))
        scroll.scrollTo(0, scroll.getChildAt(0).height)
        Mockup.idle()
        assertTrue("the last one in full", whole(SetupEyes.tile(s, "Matter")))
        val go = Mockup.label(s, "Continue")
        assertTrue("Continue in full: ${rect(go)}, ${go.width}x${go.height}", whole(go))
    }

    /**
     * A 720x720 square touch panel (Shelly Wall Display X1i at 240 dpi -> w480dp h408dp after Android's system bars) has
     * the stack over the words, and the whole code beside them without a scroll.
     */
    @Test
    @Config(qualifiers = "w480dp-h408dp-land-hdpi")
    fun aSquarePanelShowsTheWholeCode() {
        val s = screen(steps[3].first, 720, 720) // Scan to sign in (with QR code)
        SetupEyes.tap(s, "That's my home")
        Mockup.idle()
        assertFalse("title cut short", cut(heading(s, "Scan to sign in")))
        val qr = views(s).filterIsInstance<android.widget.ImageView>().single { it.isShown && it.drawable is android.graphics.drawable.BitmapDrawable }
        assertTrue("the code is all there without scrolling: ${rect(qr)}", whole(qr) && rect(s).contains(rect(qr)))
    }

    /** The S1's own size: the words beside the stack, and nothing to scroll. */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun theS1HasItsWordsBesideTheStack() {
        val s = screen(steps[1].first, Mockup.W, Mockup.H, phone = false)
        val title = heading(s, steps[1].second)
        assertTrue("beside", rect(title).left >= s.width / 2)
        val scroll = SetupEyes.scroll(s)
        assertFalse("it fits the S1 without scrolling", scroll.canScrollVertically(1) || scroll.canScrollVertically(-1))
    }
}
