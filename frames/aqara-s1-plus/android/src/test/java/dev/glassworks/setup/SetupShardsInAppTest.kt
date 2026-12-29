package dev.glassworks.setup

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import dev.glassworks.PanelExtensions
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.s1.KioskApp
import dev.glassworks.ui.Uplight
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** The shards picked in setup, in the app itself (#1878): the one restart at the end, and what the dashboard tells after it. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class SetupShardsInAppTest {
    private val base = "http://192.0.2.10:8123"
    private val app get() = RuntimeEnvironment.getApplication()

    private fun online() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    private fun GeckoPinHarness.overlay() = rootChildren().filterIsInstance<SetupOverlay>().single()
    private fun GeckoPinHarness.note() = rootChildren().filterIsInstance<ShardsNote>().singleOrNull()?.takeIf { it.isShowing }
    private fun GeckoPinHarness.count(line: String) = logs("Glassworks").count { line in it }
    private fun GeckoPinHarness.until(what: String, seconds: Int = 20, met: () -> Boolean) {
        repeat(seconds * 10) { if (met()) return; advance(100) }
        assertTrue("$what: ${logs("Glassworks").takeLast(12)}", met())
    }
    private fun GeckoPinHarness.tap(text: String) { SetupEyes.button(overlay(), text).performClick(); advance(700) }

    private fun setUpPanel(opening: Boolean, stuckLamp: Boolean = false) = GeckoPinHarness(prefs = { p ->
        if (stuckLamp) Uplight.bakeOn = {}
        online()
        p.urlSetting = "$base/lovelace/0"
        p.haSeen = true
        p.silentUpdatesAnswered = true
        SetupPrefs(app).apply {
            thisDeviceAnswered = true
            thisDeviceMigrated = true
            dashboardAnswered = true
            extrasAnswered = true
            if (opening) markOpening(dev.glassworks.ui.SetupLight.BRAND, 0)
        }
    })

    @Test fun theFirstFrameAfterSetupHasOnlyTheLastPlate() = setUpPanel(true).use { h ->
        assertTrue(h.overlay().isShowing)
        assertEquals(SetupFlow.DONE, h.overlay().model?.step)
        assertTrue(SetupEyes.sees(h.overlay(), "You're all set"))
        assertEquals(1f, SetupEyes.stage(h.overlay()).alpha)
        assertFalse("no boot behind the plate", h.loading.isShowing)
        assertEquals(null, SetupPrefs(app).takeOpening())
        h.progress.onPageStart(h.session, "$base/lovelace/0")
        assertFalse("nor while the page loads", h.loading.isShowing)
        h.dashboard()
        assertFalse(h.loading.isShowing)
        assertEquals(0, h.count("restart deferred"))
    }

    @Test fun thePlateTimesOutOntoConnectingUntilThePageIsReady() = setUpPanel(true).use { h ->
        h.progress.onPageStart(h.session, "$base/lovelace/0")
        h.advance(29_000)
        assertTrue(h.overlay().isShowing)
        assertFalse(h.loading.isShowing)
        h.advance(2_000)
        assertFalse(h.overlay().isShowing)
        assertTrue(h.loading.isShowing)
        assertTrue((h.loading.state as LoadingOverlay.State.Connecting).host)
        h.dashboard()
        assertFalse(h.loading.isShowing)
    }

    @Test fun wifiComingBackReplacesThePageStartBehindThePlate() = setUpPanel(true).use { h ->
        h.progress.onPageStart(h.session, "$base/lovelace/0")
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).apply {
            clearAllNetworks()
            setActiveNetworkInfo(null)
        }
        shadowOf(app.getSystemService(WifiManager::class.java)).setWifiState(WifiManager.WIFI_STATE_ENABLED)
        h.progress.onPageStop(h.session, false)
        assertFalse(h.loading.isShowing)
        h.overlay().hide()
        assertTrue(h.loading.isShowing)
        assertEquals(LoadingOverlay.State.Connecting(OfflineText.CONNECTING_TITLE, OfflineText.CONNECTING_DETAIL, host = false),
            h.loading.state)
    }

    @Test fun theNormalFallbackAlsoClearsCoverAfterThePlateLeaves() = setUpPanel(true).use { h ->
        h.progress.onPageStart(h.session, "$base/lovelace/0")
        h.overlay().hideNow()
        assertTrue(h.loading.isShowing)
        h.progress.onPageStop(h.session, true)
        h.advance(15_100)
        assertFalse(h.loading.isShowing)
    }

    @Test fun leavingBeforePageStartHasTheInitialConnectingScreen() = setUpPanel(true).use { h ->
        h.overlay().hideNow()
        assertTrue(h.loading.isShowing)
    }

    @Test fun aLampThatNeverBakesCannotHoldTheFirstFrameForever() = setUpPanel(true, stuckLamp = true).use { h ->
        val observer = h.activity.window.decorView.viewTreeObserver
        assertTrue("the handoff picture stays up", observer.dispatchOnPreDraw())
        h.advance(4_100)
        assertFalse("the plate draws even without its lamp", observer.dispatchOnPreDraw())
        assertTrue(h.overlay().isShowing)
    }

    @Test fun anOrdinaryStartStillShowsTheBootScreen() = setUpPanel(false).use { h ->
        assertTrue(h.loading.isShowing)
        assertTrue(h.rootChildren().none { it is SetupOverlay })
    }

    @Test fun aNamedDashboardComesBackByTheSameNameAfterOneRestart() = atTheShards { h, _ ->
        dev.glassworks.KioskPrefs(app).dashboardsJson = """[{"url_path":"kitchen","title":"Kitchen 2"}]"""
        SetupPrefs(app).extrasAnswered = true
        h.until("the dashboard") { h.overlay().model?.step == "dashboard" }
        h.tap("Faster")
        h.tap("Continue")
        h.tap("Kitchen 2")
        h.tap("Open Kitchen 2")
        h.until("the restart", 5) { h.count("restart deferred") == 1 }
        assertTrue(SetupEyes.sees(h.overlay(), "Opening Kitchen 2."))
        h.controller.recreate()
        h.idle()
        assertTrue(SetupEyes.sees(h.overlay(), "Opening Kitchen 2."))
        h.advance(3_000)
        assertEquals(1, h.count("restart deferred"))
        assertEquals(null, SetupPrefs(app).takeOpening())
    }

    /** A new panel at the shards' step, with only the dashboard's after it. */
    private fun atTheShards(test: (GeckoPinHarness, TestShards) -> Unit) {
        lateinit var shards: TestShards
        GeckoPinHarness(prefs = { p ->
            online()
            shards = TestShards(app).put()
            p.urlSetting = "$base/lovelace/0"
            p.haSeen = true
            p.silentUpdatesAnswered = true
            SetupPrefs(app).apply { thisDeviceAnswered = true; thisDeviceMigrated = true; dashboardAnswered = false; extrasAnswered = false }
        }).use { h ->
            try {
                h.signIn(base)
                h.until("the shards") { h.overlay().isShowing && h.overlay().model?.step == ShardsStep.ID && SetupEyes.sees(h.overlay(), "Photos") }
                test(h, shards)
            } finally { h.app.glassworks.restartAfterSetup = false }
        }
    }

    /** Past the dashboard's step, to the end. */
    private fun GeckoPinHarness.end() {
        until("the dashboard's step") { overlay().model?.step == "dashboard" }
        SetupPrefs(app).dashboardAnswered = true
        until("the end") { count("Setup complete") == 1 }
    }

    /** The page behind says it's drawn, and the last plate becomes it. */
    private fun GeckoPinHarness.dashboard() {
        send(connect("$base/lovelace/0"), JSONObject("""{"type":"ready","why":"frontend/loaded"}"""), replies = 0)
        until("the dashboard") { !overlay().isShowing }
    }

    /** Continue, and the 12 seconds it waits. */
    private fun GeckoPinHarness.pickAndGoOn(vararg names: String) {
        names.forEach { tap(it) }
        tap("Continue")
        assertFalse("no way back while it adds", SetupEyes.views(overlay()).any { it.isShown && it.contentDescription == "Back" })
    }

    @Test fun oneThatCameGetsItsRestartBehindTheLastPlate() = atTheShards { h, s ->
        h.pickAndGoOn("Photos")
        s.installs.single().second(null)
        h.end()
        h.until("the restart", 5) { h.count("restart deferred") == 1 }
        assertEquals("the next start opens with its tile", 1, SetupPrefs(app).takeOpening()!!.shards)
        assertEquals("nothing to tell", null, h.note())
    }

    /** One is in, the other still comes: a restart now would cut it off, and it would need one of its own. */
    @Test fun aRestartForAShardWaitsForTheOther() = atTheShards { h, s ->
        h.pickAndGoOn("Photos", "Intercom")
        s.installs[0].second(null)
        h.end()
        h.dashboard()
        assertEquals("no restart of its own accord", 0, h.count("restart deferred"))
        s.installs[1].second(null)
        h.until("told") { h.note() != null }
        assertTrue(SetupEyes.sees(h.note()!!, "Photos, Intercom are ready"))
        assertFalse("the corner hint waits for it", h.rootChildren().filterIsInstance<dev.glassworks.settings.CornerHint>().any { it.isShowing })
        SetupEyes.button(h.note()!!, "Restart now").performClick()
        h.advance(200)
        assertEquals(1, h.count("restart deferred"))
        assertEquals("told", null, SetupPrefs(app).extrasOutcome)
    }

    /** Vitro was picked too: its restart doesn't wait for a download, which the next start takes up again. */
    @Test fun aRestartForVitroDoesntWaitForADownload() = atTheShards { h, s ->
        h.app.glassworks.restartAfterSetup = true
        h.pickAndGoOn("Intercom")
        h.end()
        h.until("the restart", 5) { h.count("restart deferred") == 1 }
        val next = TestShards(app)
        next.shards.start()
        assertEquals(listOf("intercom"), next.installs.map { it.first })
        assertEquals(1, s.installs.size)
    }

    /** The network drops everything: the failure comes after the step, and the dashboard tells it until it's read. */
    @Test fun aLateFailureIsToldOnTheDashboard() = atTheShards { h, s ->
        h.pickAndGoOn("Photos")
        h.end()
        h.dashboard()
        assertEquals(null, h.note())
        s.installs.single().second("Couldn't download it.")
        h.until("told") { h.note() != null }
        assertTrue(SetupEyes.sees(h.note()!!, "Photos isn't here yet"))
        assertFalse("nothing to restart for", SetupEyes.sees(h.note()!!, "Restart now"))
        h.advance(20_000)
        assertTrue("it stays", h.note() != null)
        SetupEyes.button(h.note()!!, "Got it").performClick()
        h.advance(5_000)
        assertEquals("once", null, h.note())
        assertEquals(0, h.count("restart deferred"))
    }

    /** Kiln's own screen asked already: over USB, whether some were picked or none. The network's setup page didn't. */
    @Test fun kilnsAnswerCounts() = atTheShards { h, _ ->
        val runtime = h.app.glassworks
        fun ask(c: SetupChannel, line: String) = JSONObject(c.handle(line).first)
        val prefs = SetupPrefs(app)
        val on = runtime.panesStep(app).panes.map { it.id }.joinToString(",")
        val lan = java.io.ByteArrayOutputStream()
        SetupChannelServer.lan(app, runtime)("""{"id":1,"op":"panes.set","on":"$on"}""".plus("\n").byteInputStream(), lan) { true }
        assertTrue(lan.toString(), JSONObject(lan.toString().lines().first { it.isNotBlank() }).getBoolean("ok"))
        assertFalse("the page never offered them", prefs.extrasAnswered)
        assertTrue(ask(SetupChannelServer.usb(app, runtime), """{"id":2,"op":"panes.set","on":"$on"}""").getBoolean("ok"))
        assertTrue("Kiln did, just before", prefs.extrasAnswered)
    }

    @Test fun kilnsOwnInstallCounts() = atTheShards { h, _ ->
        val runtime = h.app.glassworks
        val field = dev.glassworks.GlassworksRuntime::class.java.getDeclaredField("extensions").apply { isAccessible = true }
        val real = field.get(runtime) as PanelExtensions
        var answer: String? = "no network"
        field.set(runtime, object : PanelExtensions by real {
            override fun offers(context: android.content.Context) = TestShards.BOTH
            override fun installAndEnable(context: android.content.Context, ids: List<String>, done: (String?) -> Unit) = done(answer)
        })
        try {
            val kiln = SetupChannelServer.usb(app, runtime)
            assertFalse(JSONObject(kiln.handle("""{"id":1,"op":"shards.install","ids":["photos"]}""").first).getBoolean("ok"))
            assertFalse("it failed: still open", SetupPrefs(app).extrasAnswered)
            answer = null
            assertTrue(JSONObject(kiln.handle("""{"id":2,"op":"shards.install","ids":["photos"]}""").first).getBoolean("ok"))
            assertTrue(SetupPrefs(app).extrasAnswered)
        } finally { field.set(runtime, real) }
    }
}
