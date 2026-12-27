package dev.glassworks.setup

import android.app.Application
import android.view.ViewGroup
import dev.glassworks.i18n.Language
import dev.glassworks.improv.ImprovState
import dev.glassworks.platform.HotspotFailure
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.Rule

/**
 * The first Wi-Fi step on a small screen (#2130): when its words need more room than it has, it scrolls; nothing in it is
 * squeezed below its own height. In every language, and with big letters.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measurement
class WifiCardSqueezeTest {
    @get:Rule val lightInPlace = LightInPlace()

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

    private fun screen(spot: HotspotStep.Card, improv: ImprovFacts = btOn): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.tablet(a))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(SetupOverlay.Model(
            step = SetupFlow.WIFI, done = emptySet(), wifi = offline, haUrl = null, haSource = "", panelIp = null,
            signedIn = false, improv = WifiStep.improv(improv), hotspot = spot,
        ))
        Mockup.idle()
        Mockup.layout(s, 720, 1200)
        return s
    }

    @Test fun everyLanguageKeepsItsWordsWhole() {
        for (l in listOf("de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
            Language.setProfile(l)
            SetupEyes.assertWhole("$l, Bluetooth on", screen(offer()), 720, 1200)
            SetupEyes.assertWhole("$l, Wi-Fi off", screen(wifiOff()), 720, 1200)
            SetupEyes.assertWhole("$l, a phone asks", screen(offer(), btOn.copy(clients = 1)), 720, 1200)
        }
    }

    @Test fun biggerLettersScrollItToo() {
        for (k in listOf(1.3f, 2f)) {
            RuntimeEnvironment.setFontScale(k)
            SetupEyes.assertWhole("en at $k, Bluetooth on", screen(offer()), 720, 1200)
            SetupEyes.assertWhole("en at $k, Wi-Fi off", screen(wifiOff()), 720, 1200)
        }
    }
}
