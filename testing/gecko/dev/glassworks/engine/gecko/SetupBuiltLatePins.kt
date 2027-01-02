package dev.glassworks.engine.gecko

import android.content.Intent
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.setup.SetupFlow
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.ui.SetupLight
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * The setup screen is built when it's first needed. Each way to it runs twice in the real MainActivity: with the screen
 * built and hidden in onCreate, where every start once built it, and without. For the first the panel still has its
 * welcome to come: onCreate builds the screen for it, then sees that the panel is set up and drops the welcome. Every view that shows has to have the same place, size and text, and
 * the layers the same order. The S1 and the generic app each run these on their own panels.
 */
abstract class SetupBuiltLatePins(private vararg val shapes: String, private val turns: Boolean = false) {
    private val app get() = RuntimeEnvironment.getApplication()
    private val cm get() = app.getSystemService(ConnectivityManager::class.java)

    @Suppress("DEPRECATION")
    protected fun network(on: Boolean) = shadowOf(cm).run {
        clearAllNetworks()
        setActiveNetworkInfo(null)
        if (!on) return@run
        val info = org.robolectric.shadows.ShadowNetworkInfo.newInstance(
            android.net.NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, android.net.NetworkInfo.State.CONNECTED)
        addNetwork(ShadowNetwork.newInstance(7), info)
        setActiveNetworkInfo(info)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        setNetworkCapabilities(checkNotNull(cm.activeNetwork), caps)
    }

    private fun settings() = File(app.dataDir, "shared_prefs").list().orEmpty().map { it.removeSuffix(".xml") }.map { app.getSharedPreferences(it, 0) }

    private fun forgetEverything() = settings().forEach { it.edit().clear().commit() }

    /**
     * What a panel that's set up keeps after a start, to go back to before each run. The app marks the steps such a panel
     * needn't answer once in a process, so runs that only cleared the settings would differ.
     */
    protected fun settledPanel(): () -> Unit {
        network(true)
        forgetEverything()
        GeckoPinHarness(prefs = ::setUp).close()
        val kept = settings().associateWith { it.all.toMap() }
        return {
            forgetEverything()
            for ((file, all) in kept) file.edit().apply {
                for ((k, v) in all) when (v) {
                    is Boolean -> putBoolean(k, v)
                    is Int -> putInt(k, v)
                    is Long -> putLong(k, v)
                    is Float -> putFloat(k, v)
                    is String -> putString(k, v)
                    is Set<*> -> putStringSet(k, v.map { it as String }.toSet())
                }
            }.commit()
        }
    }

    private fun setUp(p: KioskPrefs) {
        p.urlSetting = "$HOME/lovelace/0"
        p.haSeen = true
    }

    protected fun GeckoPinHarness.setupOrNull() = rootChildren().filterIsInstance<SetupOverlay>().singleOrNull()
    private val GeckoPinHarness.up get() = setupOrNull()?.isShowing == true

    private fun GeckoPinHarness.why() = "step ${setupOrNull()?.model?.step}, ${setupOrNull()?.let { s -> views(s).filterIsInstance<TextView>().filter { it.isShown }.map { it.text } .toList() }}, " +
        logs("Glassworks").filter { "etup" in it || "ign" in it }.takeLast(12)

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    /** What's on the panel: the layers in their order, and every view of the setup screen that shows, with its place and its text. */
    private fun GeckoPinHarness.looks(): List<String> {
        val setup = setupOrNull()
        val out = rootChildren().filterNot { it is SetupOverlay && !it.isShowing }.map { "layer ${it.javaClass.simpleName} ${it.elevation}" }.toMutableList()
        // Not loadingTexts(), which lets a second pass first.
        if (loading.isShowing) out += views(loading).filterIsInstance<TextView>().filter { it.isShown }.map { "loading ${it.text}" }
        if (setup == null || !setup.isShowing) return out
        val root = setup.parent as View
        assertEquals("it fills the panel", Rect(0, 0, root.width, root.height), Rect(setup.left, setup.top, setup.right, setup.bottom))
        out += "awake ${SetupOverlay::class.java.getDeclaredField("screenOn").apply { isAccessible = true }.get(setup)}"
        out += "light ${SetupLight.now}"
        assertTrue("laid out: root ${root.width}x${root.height}, window ${activity.window.decorView.width}x${activity.window.decorView.height}, ${why()}", setup.width > 0 && setup.height > 0)
        for (v in views(setup).filter { it.isShown }) {
            val at = IntArray(2).also(v::getLocationInWindow)
            out += "${v.javaClass.simpleName} ${at[0]},${at[1]} ${v.width}x${v.height} alpha ${v.alpha} enabled ${v.isEnabled} ${(v as? TextView)?.text ?: ""}"
        }
        return out
    }

    /** Runs [way] with the screen there from the start and without; each look it takes has to match. */
    private fun bothWays(way: GeckoPinHarness.(look: () -> Unit) -> Unit) {
        RuntimeEnvironment.setQualifiers(shapes.first())
        val settled = settledPanel()
        for (shape in shapes) {
            val runs = listOf(true, false).map { early ->
                RuntimeEnvironment.setQualifiers(shape)
                settled()
                if (early) app.getSharedPreferences("setup", 0).edit().putBoolean("welcomed", false).commit()
                network(true)
                SetupLight.now = SetupLight.BRAND
                val looks = mutableListOf<List<String>>()
                GeckoPinHarness().use { h ->
                    assertEquals("$shape: built in onCreate: ${h.why()}", early, h.setupOrNull() != null)
                    assertFalse("$shape, early $early: nothing to ask at the start: ${h.why()}", h.up || h.setupOrNull()?.welcoming == true)
                    // A welcome to come is a first setup, whose permissions a card explains once it's over. This panel is set up.
                    SetupPrefs(app).run {
                        assertEquals("$shape: explained after a first setup only", early, explainsPermissions)
                        explainsPermissions = false
                    }
                    h.way { looks += h.looks() }
                }
                looks
            }
            assertTrue("$shape: looked", runs[0].isNotEmpty())
            for ((i, early) in runs[0].withIndex()) assertEquals("$shape, look ${i + 1}", early.joinToString("\n"), runs[1][i].joinToString("\n"))
            assertEquals(runs[0].size, runs[1].size)
        }
    }

    protected fun GeckoPinHarness.signedIn(yes: Boolean) {
        if (yes) signIn(HOME) else GeckoPinHarness.haAuthPrefs()!!.auth = null
        @Suppress("UNCHECKED_CAST")
        val told = MainActivity::class.java.getDeclaredField("authListener").apply { isAccessible = true }.get(activity) as (Boolean) -> Unit
        told(yes)
        idle()
    }

    /** The dashboard, drawn: the page says so as content.js does. */
    private fun GeckoPinHarness.drawn() {
        navigation.onLocationChange(session, "$HOME/lovelace/0", mutableListOf(), false)
        progress.onPageStop(session, true)
        send(connect("$HOME/lovelace/0"), JSONObject().put("type", "ready").put("why", "test"), replies = 0)
    }

    protected fun GeckoPinHarness.dashboard() {
        signedIn(true)
        drawn()
        advance(3_000)
        assertFalse("the dashboard, no setup", up)
    }

    private fun GeckoPinHarness.turn(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        controller.configurationChange(app.resources.configuration)
        advance(500)
    }

    @Test fun firstSetupIsThereAtOnce() {
        for (shape in shapes) for (online in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(shape)
            network(online)
            forgetEverything()
            GeckoPinHarness().use { h ->
                assertTrue("$shape, online $online: up in the first pass", h.up)
                h.looks()
                h.advance(10_000)
                assertTrue("$shape, online $online: still up", h.up)
                assertTrue("$shape: it says something", h.looks().any { it.contains("TextView") || it.contains("Words") })
            }
        }
    }

    @Test fun signingInAfterTheLoginPageAsks() = bothWays { look ->
        navigation.onLocationChange(session, "$HOME/auth/authorize?client_id=x", mutableListOf(), false)
        advance(3_000)
        assertTrue(up)
        assertEquals(SetupFlow.SIGNIN, setupOrNull()!!.model?.step)
        look()
        signedIn(true)
        advance(300)
        look()
        drawn()
        advance(10_000)
        assertFalse("signed in: the dashboard: ${why()}", up)
        look()
    }

    /** Home Assistant no longer has this panel, and the sign-in is what brings the next step up: with "Hi", as on a screen that was up. */
    @Test fun signingInIsWhatBringsItUp() = bothWays { look ->
        drawn()
        advance(130_000) // past the time Home Assistant has to say hello
        assertFalse("nothing to ask: ${why()}", up)
        KioskPrefs(app).haSeen = false
        signedIn(true)
        assertTrue("the sign-in brought it up: ${why()}", up)
        look()
        // Home Assistant's answer comes after the screen: a name, and the colors of their theme.
        setupOrNull()!!.greet("Ada Example", SetupLight.of("#ff7a1a", "#ffb01a"))
        advance(300)
        looks().let { seen -> assertTrue("it greets: $seen", seen.any { "Ada" in it }) }
        look()
        advance(10_000)
        look()
    }

    @Test fun signedOutInTheDark() = bothWays { look ->
        dashboard()
        dark(true)
        signedIn(false)
        advance(3_000)
        look()
        dark(false)
        advance(3_000)
        look()
    }

    private fun GeckoPinHarness.dark(on: Boolean) {
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(!on)
        app.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_OFF else Intent.ACTION_SCREEN_ON))
        idle()
    }

    @Test fun signingOut() = bothWays { look ->
        dashboard()
        look()
        signedIn(false)
        advance(3_000)
        assertTrue(up)
        assertEquals(SetupFlow.SIGNIN, setupOrNull()!!.model?.step)
        look()
    }

    /** The first touch reaches a screen that wasn't there a moment ago. */
    @Test fun aFingerWorksOnItAfterSigningOut() = bothWays { look ->
        dashboard()
        signedIn(false)
        advance(3_000)
        val button = views(setupOrNull()!!).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "Sign in on this panel instead" }
        val seen = Rect()
        assertTrue(button.getGlobalVisibleRect(seen))
        val loads = events.count { "/auth/authorize" in it }
        val t = SystemClock.uptimeMillis()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 50)) {
            val e = MotionEvent.obtain(t, at, action, seen.exactCenterX(), seen.exactCenterY(), 0)
            activity.dispatchTouchEvent(e)
            e.recycle()
            advance(50)
        }
        advance(1_000)
        assertFalse("out of the way of the login page", up)
        assertTrue("which loads", events.count { "/auth/authorize" in it } > loads)
        look()
    }

    @Test fun aRestartDuringSetupComesBackToIt() {
        for (shape in shapes) {
            RuntimeEnvironment.setQualifiers(shape)
            network(true)
            forgetEverything()
            GeckoPinHarness(prefs = { it.urlSetting = "$HOME/lovelace/0"; it.markSetupUpAtRestart(true) }).use { h ->
                assertTrue("$shape: up in the first pass, so the dashboard never shows in between", h.up)
                h.advance(25_000) // past the check whether a sign-in is needed
                val before = h.looks()
                h.controller.recreate()
                assertTrue("$shape: and when Android makes the activity anew", h.up)
                h.advance(25_000)
                assertEquals(shape, before.joinToString("\n"), h.looks().joinToString("\n"))
            }
        }
    }

    @Test fun turnedBeforeItIsBuilt() {
        assumeTrue("held in one direction", turns)
        bothWays { look -> turnsAround(look) }
    }

    private fun GeckoPinHarness.turnsAround(look: () -> Unit) {
        dashboard()
        turn("+port")
        turn("+land")
        turn("+port")
        signedIn(false)
        advance(3_000)
        assertTrue(up)
        look()
        turn("+land")
        advance(2_000)
        look()
    }

    @Test fun theNetworkGoesBeforeTheFirstDashboard() = bothWays { look ->
        network(false)
        progress.onPageStop(session, false)
        advance(3_000)
        assertFalse("Wi-Fi gets its time first", up)
        look()
        advance(40_000)
        assertTrue("then its setup", up)
        assertEquals(SetupFlow.WIFI, setupOrNull()!!.model?.step)
        look()
        network(true)
        signedIn(true)
        drawn()
        advance(15_000)
        assertFalse("and it's gone once the network is back: ${why()}", up)
        look()
    }

    @Test fun offlineFromTheStart() {
        val settled = settledPanel()
        for (shape in shapes) {
            RuntimeEnvironment.setQualifiers(shape)
            settled()
            network(false)
            GeckoPinHarness().use { h ->
                h.progress.onPageStop(h.session, false)
                h.advance(3_000)
                assertFalse("$shape: Wi-Fi gets its time first", h.up)
                h.advance(40_000)
                assertTrue("$shape: then its setup", h.up)
                assertEquals(SetupFlow.WIFI, h.setupOrNull()!!.model?.step)
                h.looks()
            }
        }
    }

    protected companion object { const val HOME = "http://192.0.2.10:8123" }
}
