package dev.glassworks.setup

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import dev.glassworks.s1.KioskApp
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import org.junit.Assert.assertEquals

/**
 * #621's Mirror run: after the app's own restart in setup, Sign in says it connects until the page answers. Android
 * recreating the activity in those 20 s (Kiln's `set_locale`) keeps the screen up and the check going. A process
 * Android killed and restored later isn't the app's own restart: its saved state starts no check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class SetupRestartRecreateTest {
    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun GeckoPinHarness.setupTexts(): List<String> = setupTexts(activity)

    /** Past "There it is", which asks no sign-in and takes one tap. */
    private fun GeckoPinHarness.thatsMyHome() {
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        val b = views(root).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "That's my home" }
        b.performClick()
        advance(500)
    }

    /** What the setup screen says, nothing while it is hidden. It has to be there. */
    private fun setupTexts(a: android.app.Activity): List<String> {
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        val s = (0 until root.childCount).map { root.getChildAt(it) }.filterIsInstance<SetupOverlay>().singleOrNull()
            ?: throw AssertionError("no setup screen in the activity")
        return if (!s.isShowing) emptyList() else views(s).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    }

    /** Robolectric's active network, with the internet: Wi-Fi is done. */
    private fun online() {
        val cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    /**
     * The app starts again once it has found a home, before anybody could say whose it is. The tap may come sooner than the
     * service that looks for homes: it's taken all the same, and nobody is asked twice.
     */
    @Test fun aHomePickedRightAfterTheRestartIsKept() = GeckoPinHarness(prefs = {
        online()
        it.setHaUrl("http://192.0.2.10:8123", "mdns", "id-home")
        it.markSetupUpAtRestart(true)
    }).use { h ->
        h.advance(2_000)
        assertTrue(h.setupTexts().toString(), "There it is" in h.setupTexts())
        h.thatsMyHome()
        assertTrue("on to the sign-in: ${h.setupTexts()}", "Connecting to Home Assistant" in h.setupTexts())
        assertTrue(dev.glassworks.KioskPrefs(h.app).haUrlChosen)
        h.controller.recreate()
        h.advance(2_000)
        assertFalse("not again: ${h.setupTexts()}", "There it is" in h.setupTexts())
    }

    private fun GeckoPinHarness.setup() = (activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).let { r -> (0 until r.childCount).map(r::getChildAt) }.filterIsInstance<SetupOverlay>().single()

    /** Nothing answers where the home should be, however the panel came by that address: there's a way on without a restart. */
    private fun leadsOutOf(waits: Boolean = false, set: (dev.glassworks.KioskPrefs) -> Unit) = GeckoPinHarness(prefs = { online(); set(it); it.markSetupUpAtRestart(true) }).use { h ->
        val http = object : dev.glassworks.auth.HttpPoster {
            override fun postForm(url: String, body: String) = -1 to ""
            override fun get(url: String, maxBytes: Int) = if (url.startsWith(THERE)) 200 to """{"name":"Home Assistant"}""" else -1 to ""
            override fun getOrThrow(url: String, maxBytes: Int) = if (url.startsWith(UNTRUSTED)) throw javax.net.ssl.SSLHandshakeException("no").apply { initCause(java.security.cert.CertificateException("no trust anchor")) }
                else super.getOrThrow(url, maxBytes)
        }
        val d = dev.glassworks.discovery.HaDiscovery(h.app, http, againMs = 0) { _, _ -> }
        h.app.glassworks.discovery = d
        try {
            h.advance(2_000)
            assertFalse("not asked again: ${h.setupTexts()}", "There it is" in h.setupTexts())
            h.progress.onPageStop(h.session, false)
            h.advance(2_000)
            assertTrue("still at it: ${h.setupTexts()}", "Connecting to Home Assistant" in h.setupTexts())
            if (waits) {
                h.advance(25_000)
                assertTrue("the code says how it stands: ${h.setupTexts()}", "Scan to sign in" in h.setupTexts() && h.setupTexts().any { "Tap the arrow" in it })
            }
            SetupEyes.button(h.setup(), "Back").performClick()
            h.advance(500)
            assertTrue(h.setupTexts().toString(), h.setupTexts().any { it.startsWith("Home Assistant didn't answer there.") })
            fun address() = SetupEyes.views(h.setup()).filterIsInstance<android.widget.EditText>().first { it.isShown }
            address().setText(UNTRUSTED)
            SetupEyes.button(h.setup(), "Connect").performClick()
            val why = dev.glassworks.discovery.NoHome.UNTRUSTED.text
            val soon = System.nanoTime() + 10_000_000_000L
            while (why !in h.setupTexts() && System.nanoTime() < soon) { Thread.sleep(10); h.advance(100) }
            assertTrue("it says why: ${h.setupTexts()}", why in h.setupTexts())
            assertEquals("and what was typed is there to correct", UNTRUSTED, address().text.toString())
            address().setText(THERE) // an example address is none of a home, so its http:// has to be typed
            SetupEyes.button(h.setup(), "Connect").performClick()
            // Discovery saves the address on its own thread before posting the result to the screen.
            fun signingIn() = h.setupTexts().any { it == "Connecting to Home Assistant" || it == "Scan to sign in" }
            val end = System.nanoTime() + 10_000_000_000L
            while (!signingIn() && System.nanoTime() < end) { Thread.sleep(10); h.advance(100) }
            val now = dev.glassworks.KioskPrefs(h.app)
            assertEquals("the panel means that one now: ${h.setupTexts()}", THERE, now.haBase)
            h.advance(2_000)
            assertEquals("and its code leads there: ${h.setupTexts()}", THERE, h.setup().model?.haUrl)
            assertTrue(h.setupTexts().toString(), signingIn())
        } finally { d.stop(); h.app.glassworks.discovery = null }
    }

    @Test fun anAddressSetInSettingsOrKilnThatDoesntAnswerIsNoDeadEnd() = leadsOutOf { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }
    @Test fun aHomePickedBeforeTheRestartThatDoesntAnswerIsNoDeadEnd() = leadsOutOf(waits = true) { it.setHaUrl("http://192.0.2.10:8123", "mdns", "id-home", chosen = true) }

    /** The app keeps the Wi-Fi setup locked, so the page gets no list of networks, and says none. */
    private fun GeckoPinHarness.showsNoNetworks() = org.robolectric.util.ReflectionHelpers.callInstanceMethod<Boolean>(dev.glassworks.MainActivity::class.java, activity, "wifiSetupLocked") &&
        setup().model?.networks == null && "Which Wi-Fi is yours?" !in setupTexts()

    /** Behind a settings PIN an address that was set stays as it is, and so does the Wi-Fi: the arrow's page asks for the PIN before it shows a network. */
    @Test fun anAddressBehindThePinStays() = GeckoPinHarness(prefs = {
        online()
        it.urlSetting = "http://homeassistant.local:8123/lovelace/0" // a PIN needs a home on this network: the way back in without it
        it.markSetupUpAtRestart(true)
        assertEquals(null, RuntimeEnvironment.getApplication().run { glassworks.pinLock(this).set("2580") })
    }).use { h ->
        try {
            h.advance(2_000)
            h.progress.onPageStop(h.session, false)
            h.advance(25_000)
            assertTrue("nothing of an arrow: ${h.setupTexts()}", "Home Assistant hasn't answered yet." in h.setupTexts())
            SetupEyes.button(h.setup(), "Back").performClick()
            h.advance(500)
            assertTrue("only that it's online: ${h.setupTexts()}", "You're online" in h.setupTexts() && h.showsNoNetworks())
            SetupEyes.button(h.setup(), "Use another network").performClick()
            h.advance(500)
            val menu = h.rootChildren().filterIsInstance<dev.glassworks.settings.KioskSettingsOverlay>().single()
            assertTrue("it asks for the PIN", menu.isShowing)
            assertTrue("and shows no network: ${h.setupTexts()}", h.showsNoNetworks())
            menu.hide()
            h.advance(3_000)
            assertTrue("nor without it: ${h.setupTexts()}", h.showsNoNetworks())
        } finally { h.app.glassworks.pinLock(h.app).clear() }
    }

    /** Android's own Back, a key or a swipe, is the arrow: with its limits, and nothing where there is none. The page under setup never hears of it. */
    @Test fun androidsBackIsTheArrow() {
        fun GeckoPinHarness.key(): List<String> { val events = eventsDuring { @Suppress("DEPRECATION") activity.onBackPressed(); advance(500) }; assertEquals("the page under it: $events", emptyList<String>(), events.filter { "goBack" in it }); return setupTexts() }
        GeckoPinHarness(prefs = { online(); it.setHaUrl("http://192.0.2.10:8123", "mdns", "id-home", chosen = true); it.markSetupUpAtRestart(true) }).use { h ->
            h.advance(2_000)
            assertTrue(h.setupTexts().toString(), "Connecting to Home Assistant" in h.setupTexts())
            assertTrue("the homes: ${h.setupTexts()}", "There it is" in h.key())
            assertTrue("then the Wi-Fi", "You're online" in h.key())
            val first = h.setupTexts()
            assertEquals("no arrow, no way back", first, h.key())
        }
        GeckoPinHarness(prefs = {
            online()
            it.urlSetting = "http://homeassistant.local:8123/lovelace/0"
            it.markSetupUpAtRestart(true)
            assertEquals(null, RuntimeEnvironment.getApplication().run { glassworks.pinLock(this).set("2580") })
        }).use { h ->
            try {
                h.advance(2_000)
                repeat(3) { assertTrue("behind the PIN no homes and no networks: ${h.setupTexts()}", "You're online" in h.key() && h.showsNoNetworks()) }
            } finally { h.app.glassworks.pinLock(h.app).clear() }
        }
    }

    /** Android makes the activity anew (Kiln's `set_locale`): "There it is" may come again while nobody has said whose home it is, and an address that's half typed stays. */
    @Test fun aHalfTypedAddressIsThereAgain() = GeckoPinHarness(prefs = {
        online()
        it.setHaUrl("http://192.0.2.10:8123", "mdns", "id-home")
        it.markSetupUpAtRestart(true)
    }).use { h ->
        h.advance(2_000)
        assertTrue(h.setupTexts().toString(), "There it is" in h.setupTexts())
        h.controller.recreate()
        h.advance(2_000)
        assertTrue("nobody answered yet: ${h.setupTexts()}", "There it is" in h.setupTexts())
        fun field() = SetupEyes.views(h.setup()).filterIsInstance<android.widget.EditText>().firstOrNull { it.isShown }
        SetupEyes.button(h.setup(), "Use a different one").performClick()
        h.advance(500)
        field()!!.setText("192.0.2.4")
        h.controller.recreate()
        h.advance(2_000)
        assertEquals("${h.setupTexts()}", "192.0.2.4", field()?.text?.toString())
    }

    @Test fun theSignInCheckCarriesOnWhenTheActivityIsRecreated() = GeckoPinHarness(prefs = {
        online()
        it.urlSetting = "http://192.0.2.10:8123/lovelace/0"
        it.markSetupUpAtRestart(true)
    }).use { h ->
        h.advance(2_000)
        assertTrue("after the restart: ${h.setupTexts()}", "Connecting to Home Assistant" in h.setupTexts())
        h.controller.recreate()
        h.advance(2_000)
        assertTrue("recreated: ${h.setupTexts()}", "Connecting to Home Assistant" in h.setupTexts())
    }

    @Test fun aRestoredProcessStartsNoCheck() = GeckoPinHarness(prefs = {
        online()
        it.urlSetting = "http://192.0.2.10:8123/lovelace/0"
        it.markSetupUpAtRestart(true)
    }).use { h ->
        h.advance(2_000)
        assertTrue("after the restart: ${h.setupTexts()}", "Connecting to Home Assistant" in h.setupTexts())
        val saved = Bundle()
        h.controller.pause().saveInstanceState(saved)
        saved.putInt("dev.glassworks.pid", android.os.Process.myPid() + 1)
        val restored = Robolectric.buildActivity(h.activity.javaClass).setup(saved)
        try {
            // Set up as far as it knows: nothing to ask, until Home Assistant has had its time to say hello.
            h.advance(125_000)
            val texts = setupTexts(restored.get())
            assertTrue("it asks for what is missing: $texts", texts.isNotEmpty())
            assertFalse("restored in another process: $texts", "Connecting to Home Assistant" in texts)
        } finally {
            restored.pause().stop().destroy()
            h.controller.resume()
        }
    }

    /** A Wi-Fi change on its way when the activity goes: it arrives after onDestroy, and there's no screen left to set anything up on. */
    @Test fun aWifiChangePostedBeforeTheActivityGoesBuildsNoSetupAfterIt() {
        val h = GeckoPinHarness(prefs = { online(); it.urlSetting = "http://192.0.2.10:8123/lovelace/0"; it.haSeen = true; it.haSetupSkipped = true })
        val field = dev.glassworks.MainActivity::class.java.getDeclaredField("setupOverlay").apply { isAccessible = true }
        val activity = h.activity
        val cm = h.app.getSystemService(ConnectivityManager::class.java)
        var open = true
        try {
            // Signed in, or Sign in would ask at once.
            h.signIn("http://192.0.2.10:8123")
            h.advance(100)
            assertEquals("set up: no setup screen", null, field.get(activity))
            dev.glassworks.KioskPrefs(h.app).urlSetting = "" // from here every look at setup wants the screen
            shadowOf(cm).networkCallbacks.toList().forEach { it.onAvailable(checkNotNull(cm.activeNetwork)) }
            open = false
            h.controller.pause().stop().destroy()
            h.idle()
            assertEquals("none on a destroyed activity", null, field.get(activity))
        } finally {
            if (open) h.close() else GeckoPinHarness.haAuthPrefs()?.auth = null
        }
    }

    private companion object {
        const val THERE = "http://192.0.2.40:8123"
        const val UNTRUSTED = "https://192.0.2.50:8123"
    }
}
