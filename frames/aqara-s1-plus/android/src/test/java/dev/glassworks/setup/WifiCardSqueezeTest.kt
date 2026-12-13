package dev.glassworks.setup

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.improv.ImprovState
import dev.glassworks.platform.HotspotFailure
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.Mockup

/**
 * The first-boot Wi-Fi card on a small screen (#2130): when its words need more room than the card has, the card
 * scrolls; nothing in it is squeezed below its own height. Before, a longer line (Dutch's "Andere manieren om te
 * verbinden ›", which took a row of its own beside "Niet nu") shrank the Bluetooth card's Allow to a bar, and the
 * Wi-Fi-off hint under it to nothing. That line is now shorter in the catalog; here it's set on the view, as a stress.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measurement
class WifiCardSqueezeTest {
    @Before fun interFromSources() = Mockup.interFromSources()

    @After fun reset() {
        RuntimeEnvironment.setFontScale(1f)
        Language.setProfile(null)
    }

    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
    private val ready = HotspotPermission.Step.Ready
    private val btOn = ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZATION_REQUIRED)

    // Made after the language is set, so their words are in it.
    private fun offer() = HotspotStep.card(SetupHotspot.View.Off(null, null), ready, null)
    private fun wifiOff() = HotspotStep.card(SetupHotspot.View.Off(null, HotspotFailure.WIFI_OFF), ready, null)

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun shown(s: View) = views(s).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotBlank() }

    /** The small phone's screen with the card for [spot]; [link], when given, replaces the other-ways line as drawn. */
    private fun screen(spot: HotspotStep.Card, link: String? = null): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.tablet(a))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(SetupOverlay.Model(
            step = SetupFlow.WIFI, done = emptySet(), wifi = offline, haUrl = null, haSource = "", panelIp = null,
            signedIn = false, improv = WifiStep.improv(btOn), hotspot = spot,
        ))
        Mockup.idle()
        if (link != null) {
            // Only where the card has the link: with Wi-Fi off, "Turn on Wi-Fi" stands in its place.
            val drawn = dev.glassworks.i18n.Catalog("onboarding")("onboarding.wifi.other_ways")
            shown(s).firstOrNull { it.text.toString() == drawn }?.text = link
        }
        Mockup.idle()
        Mockup.layout(s, 720, 1200)
        return s
    }

    /** No text on [s] is shorter than its own lines and padding: a button keeps its height, a line isn't cut. */
    private fun nothingSqueezed(at: String, s: SetupOverlay) {
        val texts = shown(s).toList()
        assertTrue("$at: the card shows its texts", texts.size > 5)
        for (t in texts) {
            val layout = t.layout ?: continue
            val need = layout.height + t.totalPaddingTop + t.totalPaddingBottom
            assertTrue("$at: '${t.text}' is ${t.height} px high, its text needs $need", t.height + 1 >= need)
        }
    }

    @Test fun aLongerLinkScrollsTheCardAndKeepsAllowWhole() {
        Language.setProfile("nl")
        val long = "Andere manieren om te verbinden ›"
        val withLink = screen(offer(), long)
        assertTrue("the long link is drawn", shown(withLink).any { it.text.toString() == long })
        nothingSqueezed("nl, Bluetooth on, long link", withLink)
        nothingSqueezed("nl, Wi-Fi off, long link", screen(wifiOff(), long))
    }

    @Test fun aBiggerFontScrollsTheCardToo() {
        RuntimeEnvironment.setFontScale(1.3f)
        nothingSqueezed("en at 1.3, Bluetooth on", screen(offer()))
        nothingSqueezed("en at 1.3, Wi-Fi off", screen(wifiOff()))
    }
}
