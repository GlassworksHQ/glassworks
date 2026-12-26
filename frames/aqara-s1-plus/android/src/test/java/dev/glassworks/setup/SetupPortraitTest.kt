package dev.glassworks.setup

import dev.glassworks.s1.frame.TestFrames
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.ui.LightInPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.ui.Mockup
import org.junit.Rule

/**
 * The setup screen on a screen that stands portrait and takes no tap: the lululemon Mirror's 1080×1920 (#412). The
 * words are under the stack, so the QR code shows whole and the title wraps between words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w540dp-h960dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measurement, so the title wraps as on a device
class SetupPortraitTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun interFromSources() = Mockup.interFromSources()

    private val ip = "192.0.2.10"
    private val online = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi")
    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)

    private fun screen(step: String, wifi: WifiSetupStatus.Snapshot = online, panelIp: String? = ip): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.mirror(a))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(SetupOverlay.Model(step = step, done = emptySet(), wifi = wifi, haUrl = "http://homeassistant.local:8123",
            haSource = "mdns", panelIp = panelIp, signedIn = false))
        Mockup.idle()
        Mockup.layout(s, 1080, 1920)
        return s
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    @Test fun theQrCodeShowsWholeAndFullSizeOnEveryStepThatHasOne() {
        for (step in listOf(SetupFlow.WIFI, SetupFlow.HA, SetupFlow.SIGNIN, SetupFlow.PANES)) {
            val s = screen(step, wifi = if (step == SetupFlow.WIFI) offline else online)
            assertTrue("$step: there's a code", SetupEyes.code(s) != null)
            val code = SetupEyes.held(s)!!
            assertTrue("$step: the code $code is on the screen", code.left >= 0 && code.top >= 0 && code.right <= 1080 && code.bottom <= 1920)
            assertTrue("$step: the code keeps its size, ${code.width()} px", code.width() >= 180 * s.resources.displayMetrics.density)
            assertEquals(code.width().toFloat(), code.height().toFloat(), 1f)
            SetupEyes.assertWhole(step, s, 1080, 1920)
        }
    }

    @Test fun theTitleWrapsBetweenWords() {
        val s = screen(SetupFlow.WIFI, wifi = offline, panelIp = null)
        val title = Mockup.label(s, "Let's get you online")
        val text = title.text.toString()
        val layout = title.layout
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            assertTrue("broke inside a word: ${text.substring(0, end)}|${text.substring(end)}", text[end - 1] == ' ')
        }
        assertTrue("never ellipsized", (0 until layout.lineCount).none { layout.getEllipsisCount(it) > 0 })
    }

    @Test fun theTextColumnHasTheCardsWidth() {
        val s = screen(SetupFlow.HA)
        val body = views(s).filterIsInstance<TextView>().first { it.isShown && it.text.contains("http://$ip:8099/setup") }
        assertTrue("body ${body.width}px wide", body.width > 1080 / 2)
    }

    /** A tablet that turns: the same screen restacks on its next layout, both ways. */
    @Test fun aLiveRotationRestacksTheCard() {
        val s = screen(SetupFlow.HA)
        val body = views(s).filterIsInstance<TextView>().first { it.isShown && it.text.contains("http://$ip:8099/setup") }
        fun at(v: View) = IntArray(2).also(v::getLocationInWindow)
        fun under() = at(body)[1] >= SetupEyes.held(s)!!.bottom
        assertTrue("portrait: the words under the code", under())
        Mockup.layout(s, 1920, 1080)
        assertTrue("landscape: the words beside it", at(body)[0] >= SetupEyes.held(s)!!.right)
        SetupEyes.assertWhole("landscape", s, 1920, 1080)
        Mockup.layout(s, 1080, 1920)
        assertTrue("portrait again: the words under the code", under())
        SetupEyes.assertWhole("portrait again", s, 1080, 1920)
    }
}
