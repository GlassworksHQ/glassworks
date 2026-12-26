package dev.glassworks.setup

import android.app.Application
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.ImageView
import dev.glassworks.auth.SignInServer.Phone
import dev.glassworks.frame.Input
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.SetupEyes.sees
import dev.glassworks.setup.SetupEyes.tap
import dev.glassworks.setup.SetupEyes.texts
import dev.glassworks.ui.Mockup
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** The panel's screen follows the phone that scanned its code: it opened the page, took too long, or was refused. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SigninPhoneScreenTest {
    private fun screen(input: Input = Input.TOUCH): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, if (input == Input.NONE) TestFrames.mirror(a) else TestFrames.s1())
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(SetupOverlay.Model(step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI, SetupFlow.HA), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Harbour"),
            haUrl = "http://192.0.2.10:8123", haSource = "mdns", panelIp = "192.0.2.20", signedIn = false, homeChosen = true))
        return s
    }

    private fun SetupOverlay.hears(did: Phone?) = render(model!!.copy(phone = did?.let { SetupSignals.PhoneSignIn(it, SystemClock.elapsedRealtime()) }))
    private fun code(s: SetupOverlay) = SetupEyes.views(s).filterIsInstance<ImageView>().any { it.isShown && it.contentDescription == "QR code to scan with your phone" }

    @Test fun itTurnsToThePhoneThatOpenedTheCode() {
        val s = screen()
        assertTrue(texts(s).toString(), sees(s, "Scan to sign in") && code(s))
        s.hears(Phone.OPENED)
        assertTrue(texts(s).toString(), sees(s, "Now sign in on your phone") && !code(s))
        tap(s, "Show the code again")
        assertTrue(texts(s).toString(), sees(s, "Scan to sign in") && code(s))
        s.render(s.model!!)
        assertTrue("a redraw keeps it", code(s))
        s.hears(Phone.OPENED)
        assertTrue("a phone that opens it again is news", sees(s, "Now sign in on your phone"))
    }

    @Test fun aCodeThatRanOutAndASignInThatDidntWorkComeWithTheCode() {
        for ((did, title) in listOf(Phone.RAN_OUT to "Here's a new code", Phone.FAILED to "That didn't work")) {
            val s = screen()
            s.hears(did)
            assertTrue("$did: ${texts(s)}", sees(s, title) && code(s))
            s.hears(Phone.OPENED)
            assertTrue(texts(s).toString(), sees(s, "Now sign in on your phone"))
        }
    }

    /** Somebody opened the page and put the phone away. */
    @Test fun aPhoneThatNeverComesBackRunsOutByItself() {
        val s = screen()
        s.hears(Phone.OPENED)
        ShadowSystemClock.advanceBy(Duration.ofMillis(SetupTimes.PHONE_MS - 1))
        s.render(s.model!!)
        assertFalse(texts(s).toString(), sees(s, "Here's a new code"))
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        s.render(s.model!!)
        assertTrue(texts(s).toString(), sees(s, "Here's a new code") && code(s))
    }

    /** Nobody could ask for the code again there, so it stays. */
    @Test fun withoutTouchTheCodeStays() {
        val s = screen(Input.NONE)
        s.hears(Phone.OPENED)
        assertTrue(texts(s).toString(), sees(s, "Now sign in on your phone") && code(s))
        assertFalse(sees(s, "Show the code again"))
    }

    @Test fun theTenMinutesAreHomeAssistantsLinksOwn() {
        var now = 0L
        val states = dev.glassworks.auth.StateStore(clock = { now })
        val sign = states.create("http://192.0.2.20:8099/", "http://192.0.2.20:8099/callback", "http://192.0.2.10:8123")
        now = SetupTimes.PHONE_MS - 1
        assertEquals(1, states.size())
        now = SetupTimes.PHONE_MS
        assertEquals("the screen and the link run out together", null, states.consume(sign.state))
    }
}
