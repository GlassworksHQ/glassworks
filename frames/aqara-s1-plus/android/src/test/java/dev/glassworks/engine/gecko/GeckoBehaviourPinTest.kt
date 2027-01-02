package dev.glassworks.engine.gecko

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.NavigationDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource
import org.mozilla.geckoview.GeckoSessionSettings
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import dev.glassworks.s1.KioskApp
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.auth.HaAuth
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.frame.Input
import dev.glassworks.web.WebContexts
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.glassworks
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.setup.SetupEyes
import dev.glassworks.setup.SetupOverlay
import java.io.File
import java.time.Duration
import dev.glassworks.s1.BuildConfig

/**
 * What the kiosk asks of GeckoView and does with what GeckoView reports, pinned on the code before
 * GeckoView moved behind `Engine` (#19). The test drives the real MainActivity; only
 * [GeckoPinHarness] may change with the refactor.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowStorageController::class, GeckoShadows.ShadowPreferences::class,
    ],
)
class GeckoBehaviourPinTest {
    private val base = "http://192.0.2.10:8123"
    private val dash = "$base/lovelace/0"
    private fun configured(p: KioskPrefs) { p.urlSetting = dash }
    private fun harness(start: Intent? = null, prefs: (KioskPrefs) -> Unit = ::configured) = GeckoPinHarness(start, prefs)

    @Test fun repeatedPanelSignOutAfterExpiryLoadsAgainEachTime() = harness().use { h ->
        h.signIn(base)
        val http = HaAuth::class.java.getDeclaredField("http").apply { isAccessible = true }
        val real = http.get(null)
        http.set(null, object : dev.glassworks.auth.HttpPoster {
            override fun postForm(url: String, body: String) = 400 to """{"error":"invalid_grant"}"""
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        try {
            val answers = LinkedBlockingQueue<HaAuth.Access>()
            HaAuth.accessToken(force = true) { answers += it }
            val expired = answers.poll(10, TimeUnit.SECONDS) as HaAuth.Access.Failed
            assertTrue(expired.signedOut)
            h.idle()
        } finally {
            http.set(null, real)
        }
        assertNull(KioskPrefs(h.app).auth)
        repeat(2) {
            val before = h.session
            val done = LinkedBlockingQueue<Boolean>()
            HaAuth.signOut("test") { done += it }
            assertEquals(true, done.poll(10, TimeUnit.SECONDS))
            h.idle()
            assertTrue(h.session !== before)
            assertEquals(WebContexts.current(h.app, ""), h.session.settings.contextId)
            val closed = h.events.indexOf("s${GeckoShadows.sessions.indexOf(before) + 1}.close")
            val loaded = h.events.indexOf("s${GeckoShadows.sessions.size}.load $dash")
            assertTrue("release before the next login load", closed in 0 until loaded)
        }
    }

    @Test fun aSignOutUnderATestsDashboardLoadsItAgainInTheNewContext() = harness().use { h ->
        h.signIn("https://homeassistant.local") // moved, no revoke request
        val test = "http://127.0.0.1:8089/clarity-ref/start"
        val screen = h.app.glassworks.screen
        screen.testHold(h.app, 1_800)
        try {
            screen.setTestDashboard(h.app, test)
            h.idle()
            val before = h.session
            val same = h.eventsDuring { HaAuth.signInStored("the same page") }
            assertTrue("a sign-in alone leaves it: $same", same.none { ".load " in it })
            val done = LinkedBlockingQueue<Boolean>()
            HaAuth.signOut("test") { done += it }
            assertEquals(true, done.poll(10, TimeUnit.SECONDS))
            val loads = h.eventsDuring {}.filter { ".load " in it }
            assertTrue(h.session !== before)
            assertEquals(WebContexts.current(h.app, ""), h.session.settings.contextId)
            assertEquals(listOf("s${GeckoShadows.sessions.size}.load $test"), loads)
        } finally {
            screen.testHold(h.app, 0)
        }
    }

    @Test fun loginBeforePostedReleaseKeepsItsNewSession() = loginAtSignOut(releaseFirst = false)

    @Test fun loginAfterPostedReleaseKeepsItsNewSession() = loginAtSignOut(releaseFirst = true)

    private fun loginAtSignOut(releaseFirst: Boolean) = harness().use { h ->
        h.signIn("https://homeassistant.local") // moved, no revoke request
        val page = h.openAnotherPage()
        try {
            val view = page.view as GeckoView
            val old = checkNotNull(view.session)
            val done = LinkedBlockingQueue<Boolean>()
            HaAuth.signOut("test") { done += it }
            assertEquals(true, done.poll(10, TimeUnit.SECONDS))
            // The auth worker committed. The paused main looper still has the release queued.
            assertTrue(view.session === old)
            if (releaseFirst) {
                h.idle()
                assertNull(view.session)
            }
            val url = "$base/auth/authorize?test=login"
            page.load(url)
            val login = checkNotNull(view.session)
            assertTrue(login !== old)
            assertEquals(WebContexts.current(h.app, ""), login.settings.contextId)
            h.idle()
            assertTrue("the release must leave this login attached", view.session === login)
            val number = GeckoShadows.sessions.indexOf(login) + 1
            assertEquals(listOf("s$number.load $url"), h.events.filter { it.endsWith(".load $url") })
        } finally {
            page.close()
        }
    }

    // ---- startup: the process-wide engine, the prefs it starts with, the first session

    @Test
    fun `startup creates the runtime, opens one session, adds the helper and loads the dashboard`() = harness(prefs = {
        assertNull(GeckoPinHarness.haAuthPrefs())
        configured(it)
    }).use { h ->
        assertEquals(dash, GeckoPinHarness.haAuthPrefs()?.urlSetting)
        assertEquals(
            listOf(
                "runtime.create",
                "s1.open",
                "permissions.read", // saved grants for pages it doesn't trust go, before the first load (#847)
                "extension resource://android/assets/extension/ helper@s1kiosk.edm.sh",
                "s1.active false",
                "view.setSession s1",
                "view.cover #ff0a0b0f",
                "s1.load $dash",
                "messageDelegate glassworks",
            ),
            h.events,
        )
    }

    @Test
    fun `the session is a mobile, non-private page with JavaScript and every delegate`() = harness().use { h ->
        val s = h.session.settings
        assertFalse(s.usePrivateMode)
        assertFalse(s.useTrackingProtection)
        assertEquals(GeckoSessionSettings.USER_AGENT_MODE_MOBILE, s.userAgentMode)
        assertEquals(GeckoSessionSettings.VIEWPORT_MODE_MOBILE, s.viewportMode)
        assertTrue(s.allowJavascript)
        listOf(h.session.permissionDelegate, h.session.contentDelegate, h.session.navigationDelegate, h.session.progressDelegate)
            .forEach { assertTrue(it != null) }
    }

    @Test
    fun `the page view is the bottom layer under the overlays and fills the window`() = harness().use { h ->
        val views = h.rootChildren()
        assertEquals(
            listOf("TypingGeckoView", "PageHold", "LoadingOverlay", "LoadingBar", "ShardLayer", "EdgeLights", "TimerOverlay", "NotificationOverlay", "VoiceOverlay", "ThreadJoinOverlay", "CameraDot"),
            views.map { it.javaClass.simpleName },
        )
        val layers = views.associateBy { it.javaClass.simpleName }
        val shards = layers.getValue("ShardLayer")
        for (name in listOf("TimerOverlay", "VoiceOverlay")) {
            assertTrue(name, shards.elevation < layers.getValue(name).elevation)
        }
        assertEquals(-1, views[0].layoutParams.width)
        assertEquals(-1, views[0].layoutParams.height)
    }

    @Test
    fun `the startup prefs file holds the secure-context host and the kiosk media prefs`() = harness().use { h ->
        val f = File(h.app.filesDir, "geckoview-config.yaml")
        assertEquals(
            """
            # Generated by Glassworks at startup; edits are overwritten.
            prefs:
              dom.securecontext.allowlist: "192.0.2.10"
              media.devices.insecure.enabled: true
              media.getusermedia.insecure.enabled: true
              media.autoplay.default: 0
              media.autoplay.blocking_policy: 0
              media.autoplay.block-webaudio: false
              browser.tabs.warnOnClose: false
              dom.disable_beforeunload: true
              dom.interactive_widget_default_resizes_visual: false

            """.trimIndent(),
            f.readText(),
        )
        val rs = GeckoShadows.runtimeSettings!!
        assertEquals(f.absolutePath, rs.configFilePath)
        assertTrue(rs.consoleOutputEnabled)
        assertTrue(rs.aboutConfigEnabled)
        assertEquals(dev.glassworks.s1.BuildConfig.DEBUG, rs.remoteDebuggingEnabled) // the default follows the build type
    }

    @Test
    fun `zoom, extra secure hosts and remote debugging reach the startup prefs`() = harness(prefs = { p ->
        configured(p)
        p.zoom = 1.25f
        p.extraSecureHosts = "192.0.2.20, panel.example"
        p.setRemoteDebugging(true)
    }).use { h ->
        val lines = File(h.app.filesDir, "geckoview-config.yaml").readLines()
        assertEquals("  dom.securecontext.allowlist: \"192.0.2.10,192.0.2.20,panel.example\"", lines[2])
        assertEquals("  layout.css.devPixelsPerPx: \"1.25\"", lines.last())
        assertTrue(GeckoShadows.runtimeSettings!!.remoteDebuggingEnabled)
    }

    @Test
    fun `with no dashboard URL yet the secure-context list is empty and nothing loads`() = harness(prefs = {}).use { h ->
        assertTrue(File(h.app.filesDir, "geckoview-config.yaml").readLines().contains("  dom.securecontext.allowlist: \"\""))
        assertFalse(h.events.any { ".load " in it })
    }

    // ---- intent extras

    @Test
    fun `url on the same host is saved and loaded without a restart`() = harness().use { h ->
        val next = "$base/lovelace/1"
        assertEquals(listOf("s1.load $next"), h.eventsDuring { h.newIntent(Intent().putExtra("url", next)) })
        assertEquals(next, KioskPrefs(h.app).urlSetting)
        assertFalse(h.logs("Glassworks").any { "restart deferred" in it })
    }

    @Test
    fun `url on a new host is saved, and loads once Gecko treats that host as a secure context`() = harness().use { h ->
        val other = "http://192.0.2.30:8123/lovelace/0"
        val ev = h.eventsDuring { h.newIntent(Intent().putExtra("url", other)) }
        assertEquals(listOf("pref dom.securecontext.allowlist=192.0.2.30", "s2.load $other"), ev.filter { it.startsWith("pref ") || ".load " in it })
        assertEquals(other, KioskPrefs(h.app).urlSetting)
        assertTrue("the next start's list is the same", "  dom.securecontext.allowlist: \"192.0.2.30\"" in File(h.app.filesDir, "geckoview-config.yaml").readLines())
        assertFalse(h.logs("Glassworks").any { "restart deferred" in it })
        assertEquals("known by now", listOf("s2.load $other/1"), h.eventsDuring { h.newIntent(Intent().putExtra("url", "$other/1")) })
    }

    @Test
    fun `leaving an address a page was shown from starts a new session, so nothing leads back to it`() = harness().use { h ->
        h.at("$dash?external_auth=1")
        val ev = h.eventsDuring { h.newIntent(Intent().putExtra("url", "http://192.0.2.30:8123/lovelace/0")) }
        assertEquals("pref dom.securecontext.allowlist=192.0.2.30", ev.first())
        assertEquals(ev.toString(), "s2.load http://192.0.2.30:8123/lovelace/0", ev.last { ".load " in it })
        assertTrue(ev.toString(), "s1.close" in ev)
        assertTrue("what the old address's page was allowed is looked at again: $ev", "permissions.read" in ev)
    }

    /**
     * The second address was taken on and its page asked for, but isn't there yet, and the first one comes back: on GeckoView
     * the second one's page came through in the end, off the list, while both were loads of one session.
     */
    @Test
    fun `back at the first address before the second one's page has come starts a session of its own`() = harness().use { h ->
        h.at("$dash?external_auth=1")
        h.newIntent(Intent().putExtra("url", "http://192.0.2.30:8123/"))
        val ev = h.eventsDuring { h.newIntent(Intent().putExtra("url", dash)) }
        assertTrue(ev.toString(), "s2.close" in ev)
        assertEquals(listOf("s3.load $dash"), ev.filter { ".load " in it })
    }

    /** On a page of the next one already, by `open`: the last one's dashboard is still a step back. */
    @Test
    fun `an address whose page is on screen before it's set starts a new session too`() = harness().use { h ->
        val other = "http://192.0.2.30:8123"
        h.newIntent(Intent().putExtra("open", "$other/map"))
        h.at("$other/map")
        val ev = h.eventsDuring { h.newIntent(Intent().putExtra("url", "$other/lovelace/0")) }
        assertTrue(ev.toString(), "s1.close" in ev)
        assertEquals(listOf("s2.load $other/lovelace/0"), ev.filter { ".load " in it })
        h.at("$other/lovelace/0")
        assertEquals("another path stays in it", listOf("s2.load $other/lovelace/1"), h.eventsDuring { h.newIntent(Intent().putExtra("url", "$other/lovelace/1")) })
    }

    /** Kiln sends one address and, before the panel has gone there, another of the same home: the last one stays. */
    @Test
    fun `two addresses in a row over the setup channel end at the second`() = harness().use { h ->
        val other = "http://192.0.2.30:8123"
        val sent = listOf("one", "two").mapIndexed { i, path -> """{"id":$i,"op":"ha.set_url","url":"$other/$path"}""" }.joinToString("\n", postfix = "\n")
        val said = java.io.ByteArrayOutputStream()
        dev.glassworks.setup.SetupChannelServer.lan(h.app, h.app.glassworks)(sent.byteInputStream(), said) { true }
        assertEquals(said.toString(), 2, said.toString().lines().count { "\"ok\":true" in it })
        h.advance(1_000)
        assertEquals("$other/two", KioskPrefs(h.app).urlSetting)
        assertEquals("$other/two", h.events.last { ".load " in it }.substringAfter(".load "))
    }

    /** Away and back before Gecko has answered: neither the page nor the list stays with the one in between. */
    @Test
    fun `back at the first address before Gecko answered the second, only the first is on the list`() = harness().use { h ->
        h.at("$dash?external_auth=1")
        GeckoShadows.prefAnswer = "never"
        assertEquals("nothing loads yet", emptyList<String>(), h.eventsDuring { h.newIntent(Intent().putExtra("url", "http://192.0.2.30:8123/")) }.filter { ".load " in it })
        GeckoShadows.prefAnswer = "ok"
        val ev = h.eventsDuring { h.newIntent(Intent().putExtra("url", dash)) }
        assertEquals("said again, though it had it", listOf("pref dom.securecontext.allowlist=192.0.2.10", "s1.load $dash"), ev)
        assertEquals("192.0.2.10", GeckoShadows.secureHosts)
        assertEquals(listOf("192.0.2.10"), h.app.glassworks.engine.started!!.secureHosts)
        h.advance(3_000)
        assertFalse(h.logs("Glassworks").any { "restart deferred" in it })
        assertEquals("settled: a path needs nothing", listOf("s1.load $base/lovelace/1"), h.eventsDuring { h.newIntent(Intent().putExtra("url", "$base/lovelace/1")) })
    }

    /** The settings changed without a page (the address typed in Settings): the next activity in this process sees to it. */
    @Test
    fun `an activity that starts in a running engine loads once the engine has the address`() = harness().use { h ->
        val other = "http://192.0.2.30:8123/lovelace/0"
        KioskPrefs(h.app).urlSetting = other
        val ev = h.eventsDuring { h.controller.recreate() }
        assertTrue(ev.toString(), ev.indexOf("pref dom.securecontext.allowlist=192.0.2.30") in 0 until ev.indexOfLast { it.endsWith(".load $other") })
        assertEquals("one load", 1, ev.count { ".load " in it })
    }

    /** What the list always is: the hosts a start would write, the extra ones too, and none that went. */
    @Test
    fun `the running list is the one a restart would write`() = harness(prefs = { configured(it); it.extraSecureHosts = "panel.example, 192.0.2.20" }).use { h ->
        fun file() = File(h.app.filesDir, "geckoview-config.yaml").readLines().single { "dom.securecontext.allowlist" in it }
        for (url in listOf("http://192.0.2.30:8123/", "https://ha.example/", "http://192.0.2.20:8123/")) {
            h.newIntent(Intent().putExtra("url", url))
            assertEquals("  dom.securecontext.allowlist: \"${GeckoShadows.secureHosts}\"", file())
            assertEquals("what the engine says it has", GeckoShadows.secureHosts, h.app.glassworks.engine.started!!.secureHosts.joinToString(","))
        }
        assertEquals("the last one is on it once", "192.0.2.20,panel.example", GeckoShadows.secureHosts)
        h.newIntent(Intent().putExtra("url", KioskPrefs.AUTO))
        assertEquals("no Home Assistant yet: only the extra ones", "panel.example,192.0.2.20", GeckoShadows.secureHosts)
    }

    @Test
    fun `a Gecko that refuses the new host, or never answers, restarts the process and loads nothing before`() {
        val other = "http://192.0.2.30:8123/lovelace/0"
        for (answer in listOf("fail", "never")) harness().use { h ->
            GeckoShadows.prefAnswer = answer
            val ev = h.eventsDuring { h.newIntent(Intent().putExtra("url", other)); h.advance(1_500) }
            fun restarts() = h.logs("Glassworks").contains("restart deferred: Wi-Fi setup in progress")
            assertEquals(answer, answer == "fail", restarts())
            h.advance(1_000)
            assertTrue(answer, restarts())
            assertEquals(answer, listOf("pref dom.securecontext.allowlist=192.0.2.30"), ev)
        }
    }

    @Test
    fun `only the newest of two addresses in a row is loaded`() = harness().use { h ->
        GeckoShadows.prefAnswer = "never"
        h.newIntent(Intent().putExtra("url", "http://192.0.2.30:8123/"))
        GeckoShadows.prefAnswer = "ok"
        val ev = h.eventsDuring { h.newIntent(Intent().putExtra("url", "http://192.0.2.31:8123/")) }
        assertEquals(listOf("s2.load http://192.0.2.31:8123/"), ev.filter { ".load " in it })
        assertEquals("the first one's deadline is nobody's any more", emptyList<String>(), h.eventsDuring { h.advance(3_000) })
        assertFalse(h.logs("Glassworks").any { "restart deferred" in it })
    }

    /** Somebody's own, from about:config: it would count for more than the app's at every start. */
    @Test
    fun `secure hosts saved in Gecko's profile are cleared, at the start and with a new address`() =
        GeckoPinHarness(null, ::configured) { GeckoShadows.secureHostsInProfile = "192.0.2.99" }.use { h ->
            assertTrue(h.events.toString(), "pref.clear dom.securecontext.allowlist" in h.events)
            assertEquals(null, GeckoShadows.secureHostsInProfile)
            GeckoShadows.secureHostsInProfile = "192.0.2.30" // the very host that comes: it would stay for good
            val ev = h.eventsDuring { h.newIntent(Intent().putExtra("url", "http://192.0.2.30:8123/")) }
            assertEquals(listOf("pref dom.securecontext.allowlist=192.0.2.30", "pref.clear dom.securecontext.allowlist", "s2.load http://192.0.2.30:8123/"), ev.filter { it.startsWith("pref") || ".load " in it })
        }

    @Test
    fun `open navigates once and keeps the saved URL`() = harness().use { h ->
        val map = "$base/map"
        assertEquals(listOf("s1.load $map"), h.eventsDuring { h.newIntent(Intent().putExtra("open", map)) })
        assertEquals(dash, KioskPrefs(h.app).urlSetting)
        assertEquals(emptyList<String>(), h.eventsDuring { h.newIntent(Intent().putExtra("open", "  ")) })
    }

    /**
     * A path opens on Home Assistant's origin, its query and fragment kept: the engine never gets the bare path, which
     * GeckoView can't load and the legacy engine's lockdown refuses for its missing origin (the Mirror, Vitro's fallback).
     */
    @Test
    fun `open with a path loads it on the dashboard's origin`() = harness().use { h ->
        assertEquals(listOf("s1.load $base/history"), h.eventsDuring { h.newIntent(Intent().putExtra("open", "/history")) })
        assertEquals(
            listOf("s1.load $base/logbook?entity_id=light.kitchen#top"),
            h.eventsDuring { h.newIntent(Intent().putExtra("open", "/logbook?entity_id=light.kitchen#top")) },
        )
        assertEquals(listOf("s1.load $base/config/dashboard"), h.eventsDuring { h.newIntent(Intent().putExtra("open", "config/dashboard")) })
        assertEquals("a scheme-relative URL names a host", emptyList<String>(), h.eventsDuring { h.newIntent(Intent().putExtra("open", "//192.0.2.30/history")) })
        assertEquals(dash, KioskPrefs(h.app).urlSetting)
    }

    @Test
    fun `open with a path drops the default port as the panel writes Home Assistant's address`() =
        harness(prefs = { it.urlSetting = "http://192.0.2.10:80/lovelace/0" }).use { h ->
            assertEquals(listOf("s1.load http://192.0.2.10/history"), h.eventsDuring { h.newIntent(Intent().putExtra("open", "/history")) })
        }

    /**
     * Home (the panel is the home app) goes back to the dashboard from any page HA's frontend shows: on the Mirror, a page
     * HA's router had sent to its own Home panel stayed there until the app restarted. On the dashboard, nothing reloads.
     */
    @Test
    fun `home goes back to the dashboard from another page, and does nothing on it`() = harness().use { h ->
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        h.newIntent(Intent().putExtra("open", "/history"))
        h.at("$base/home?external_auth=1")
        assertEquals(listOf("s1.load $dash"), h.eventsDuring { h.newIntent(home) })
        h.at("$dash?external_auth=1")
        assertEquals("already there", emptyList<String>(), h.eventsDuring { h.newIntent(home) })
        assertEquals(dash, KioskPrefs(h.app).urlSetting)
    }

    /**
     * On the dashboard, Home reloads nothing: a dashboard set without a view is on any of its views (FrontendUrlsResolveTest
     * pins the hosts java.net.URI reads none from, and HA's root).
     */
    @Test
    fun `home on a view of a dashboard set without one does nothing`() =
        harness(prefs = { it.urlSetting = "$base/dashboard-wall" }).use { h ->
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            h.at("$base/dashboard-wall/kitchen")
            assertEquals("a view of it", emptyList<String>(), h.eventsDuring { h.newIntent(home) })
            h.at("$base/history")
            assertEquals("not vacuous", listOf("s1.load $base/dashboard-wall"), h.eventsDuring { h.newIntent(home) })
        }

    private fun idlePanel(
        start: String,
        landing: String = start,
        returnOnIdle: Boolean? = null,
        beforeReady: GeckoPinHarness.() -> Unit = {},
    ): GeckoPinHarness =
        harness(prefs = {
            it.urlSetting = start
            it.screenMode = "presence"
            it.idleOffSec = 5
            if (returnOnIdle != null) it.returnToDashboardOnIdle = returnOnIdle
        }).apply {
            beforeReady()
            at(landing)
            send(connect(start), org.json.JSONObject("""{"type":"ready","why":"frontend/loaded"}"""), replies = 0)
            advance(3_000)
            activity.glassworks.screen.userActivity()
        }

    @Test
    fun `idle returns from a subview to the saved dashboard even without an explicit view`() {
        val wall = "$base/dashboard-wall"
        idlePanel(wall).use { h ->
            h.at("$wall/kitchen?external_auth=1")
            assertEquals(emptyList<String>(), h.eventsDuring { h.advance(4_000) })
            assertEquals(listOf("s1.load $wall"), h.eventsDuring { h.advance(2_000) })
            assertEquals(wall, KioskPrefs(h.app).urlSetting)
        }
    }

    @Test
    fun `idle leaves the starting view alone and returns to it after the next interaction`() {
        val start = "$base/dashboard-wall/main"
        idlePanel(start).use { h ->
            h.at("$start/?external_auth=1")
            assertEquals(emptyList<String>(), h.eventsDuring { h.advance(6_000) })
            h.activity.glassworks.screen.userActivity()
            h.at("$base/dashboard-wall/lights")
            assertEquals(listOf("s1.load $start"), h.eventsDuring { h.advance(6_000) })
        }
    }

    @Test
    fun `idle keeps the named first view Home Assistant chose but leaves a later subview`() {
        val wall = "$base/dashboard-wall"
        idlePanel(wall, landing = "$wall/main").use { h ->
            assertEquals(emptyList<String>(), h.eventsDuring { h.advance(6_000) })
            h.activity.glassworks.screen.userActivity()
            h.at("$wall/kitchen")
            h.send(h.connect("$wall/kitchen"), org.json.JSONObject("""{"type":"ready"}"""), replies = 0)
            assertEquals(listOf("s1.load $wall"), h.eventsDuring { h.advance(6_000) })
            h.touchPage()
            h.at("$wall/main")
            h.send(h.connect(wall), org.json.JSONObject("""{"type":"ready"}"""), replies = 0)
            assertEquals(emptyList<String>(), h.eventsDuring { h.advance(6_000) })
        }
    }

    private fun GeckoPinHarness.touchPage() {
        val tap = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 200f, 200f, 0)
        activity.dispatchTouchEvent(tap)
        tap.recycle()
    }

    @Test
    fun `a tap on the loading screen does not lose the named first view`() {
        val wall = "$base/dashboard-wall"
        idlePanel(wall, landing = "$wall/main") {
            assertTrue(loading.isShowing)
            touchPage()
        }.use { h ->
            assertEquals(emptyList<String>(), h.eventsDuring { h.advance(6_000) })
        }
    }

    @Test
    fun `the first dashboard view can arrive after a sign-in page`() {
        val wall = "$base/dashboard-wall"
        idlePanel(wall, landing = "$wall/main") {
            val login = "$base/auth/authorize"
            at(login)
            send(connect(login), org.json.JSONObject("""{"type":"ready"}"""), replies = 0)
        }.use { h ->
            assertEquals(emptyList<String>(), h.eventsDuring { h.advance(6_000) })
            h.activity.glassworks.screen.userActivity()
            h.at("$wall/kitchen")
            assertEquals(listOf("s1.load $wall"), h.eventsDuring { h.advance(6_000) })
        }
    }

    @Test
    fun `turning off idle return preserves the last subview without changing Home`() {
        idlePanel(dash, returnOnIdle = false).use { h ->
            h.at("$base/lovelace/kitchen")
            assertEquals(emptyList<String>(), h.eventsDuring { h.advance(6_000) })
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            assertEquals(listOf("s1.load $dash"), h.eventsDuring { h.newIntent(home) })
        }
    }

    @Test
    fun `reload reloads, and comes before a one-off open in the same intent`() = harness().use { h ->
        assertEquals(listOf("s1.reload"), h.eventsDuring { h.newIntent(Intent().putExtra("reload", true)) })
        assertEquals(
            listOf("s1.reload", "s1.load $base/map"),
            h.eventsDuring { h.newIntent(Intent().putExtra("reload", true).putExtra("open", "$base/map")) },
        )
    }

    @Test
    fun `restart restarts the process and skips reload and open`() = harness().use { h ->
        val ev = h.eventsDuring { h.newIntent(Intent().putExtra("restart", true).putExtra("reload", true).putExtra("open", "$base/map")) }
        assertEquals(emptyList<String>(), ev)
        assertTrue(h.logs("Glassworks").contains("restart deferred: Wi-Fi setup in progress"))
    }

    @Test
    fun `screen on and off go to the screen policy, not the page`() = harness().use { h ->
        assertEquals(emptyList<String>(), h.eventsDuring { h.newIntent(Intent().putExtra("screen", "off")) })
        assertTrue(h.logs("Glassworks.Screen").any { it.startsWith("sleep (intent)") })
        assertEquals(emptyList<String>(), h.eventsDuring { h.newIntent(Intent().putExtra("screen", "on")) })
        assertTrue(h.logs("Glassworks.Screen").contains("wake (intent)"))
    }

    @Test
    fun `on a cold start url is used for the first load and open, reload and restart are ignored`() {
        val next = "$base/lovelace/2"
        val start = Intent().putExtra("url", next).putExtra("open", "$base/map").putExtra("reload", true).putExtra("restart", true)
        harness(start).use { h ->
            assertEquals(listOf("s1.load $next"), h.events.filter { ".load " in it || ".reload" in it })
            assertFalse(h.logs("Glassworks").any { "restart deferred" in it })
        }
    }

    @Test
    fun `a newly discovered Home Assistant loads without a restart, once Gecko treats its host as a secure context`() = harness(prefs = {}).use { h ->
        KioskPrefs(h.app).setHaUrl(base, "mdns")
        assertEquals(listOf("pref dom.securecontext.allowlist=192.0.2.10", "s1.load $base/"), h.eventsDuring { h.newIntent(Intent().putExtra("ha_discovered", base)) })
        assertFalse(h.logs("Glassworks").any { "restart deferred" in it })
    }

    @Test
    fun `where Gecko won't take the new address, the restart waits until the welcome is over`() = harness(prefs = {}).use { h ->
        val setup = h.rootChildren().filterIsInstance<dev.glassworks.setup.SetupOverlay>().single()
        assertTrue("the welcome is up", setup.welcoming)
        GeckoShadows.prefAnswer = "fail"
        KioskPrefs(h.app).setHaUrl(base, "mdns")
        h.newIntent(Intent().putExtra("ha_discovered", base))
        fun restarts() = h.logs("Glassworks").any { "restart deferred" in it }
        assertFalse("in the middle of the welcome", restarts())
        assertTrue(setup.welcoming)
        h.advance(60_000)
        assertFalse(setup.welcoming)
        assertTrue("once it's over", restarts())
    }

    @Test
    fun `Settings keeps its keyboard when setup leaves behind it`() = harness(prefs = {}).use { h ->
        val setup = h.rootChildren().filterIsInstance<SetupOverlay>().single()
        h.newIntent(Intent().putExtra(dev.glassworks.settings.SettingsMenu.EXTRA, true))
        h.idle()
        val menu = h.rootChildren().filterIsInstance<KioskSettingsOverlay>().single()
        menu.overview = null
        menu.reload = null
        menu.hide()
        h.advance(300)
        val name = SettingsItem.Text("Panel name", "", SettingsItem.TextKind.PLAIN, { "" }) { _, done -> done(null) }
        menu.show(KioskSettingsOverlay.Model(listOf(SettingsSection("panel", "Panel", listOf(name))), "1.0.0", setOf("panel")))
        h.advance(300)
        if (!menu.pageShown) SetupEyes.tap(menu, "Panel")
        SetupEyes.tap(menu, "Panel name")
        val field = SetupEyes.views(menu).filterIsInstance<EditText>().first { it.isShown }
        val keyboard = h.activity.getSystemService(InputMethodManager::class.java)
        assertTrue(field.requestFocus())
        keyboard.showSoftInput(field, 0)
        field.append("Reading")
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
        assertTrue(setup.isShowing)
        setup.hideNow()
        assertTrue(field.isFocused)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test
    fun `the welcome stands still while the panel's screen is off, and goes on with it`() = welcomeInTheDark(startOff = false)

    @Test
    fun `the welcome waits when the activity starts with the screen already off`() = welcomeInTheDark(startOff = true)

    private fun welcomeInTheDark(startOff: Boolean) {
        // Otherwise Robolectric can finish the whole animation as the activity starts.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val power = shadowOf(RuntimeEnvironment.getApplication().getSystemService(PowerManager::class.java))
        try {
            power.setIsInteractive(!startOff)
            harness(prefs = {}).use { h ->
                val setup = h.rootChildren().filterIsInstance<SetupOverlay>().single()
                // Advance one vsync at a time. Welcome caps how far it can move in a single frame.
                repeat(18) { h.advance(16) }
                assertTrue("the welcome is up", setup.welcoming)
                assertFalse("before the button comes", SetupEyes.sees(setup, "Get started"))
                if (!startOff) {
                    power.setIsInteractive(false)
                    h.app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
                }
                repeat(250) { h.advance(16) }
                assertFalse("screen off", h.app.glassworks.screen.screenOn)
                assertFalse("in the dark", SetupEyes.sees(setup, "Get started"))
                power.setIsInteractive(true)
                h.app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
                repeat(250) { h.advance(16) }
                assertTrue("screen on", h.app.glassworks.screen.screenOn)
                assertTrue("after wake: ${SetupEyes.texts(setup)}, ${h.logs("Glassworks.Welcome")}", SetupEyes.sees(setup, "Get started"))
            }
        } finally {
            power.setIsInteractive(true)
            ShadowChoreographer.setPaused(false)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
        }
    }

    /** The restart this used to take held the Sign in step until the page said whether one is needed: it still does. */
    @Test
    fun `setup holds the sign-in step while Home Assistant's first page loads`() = harness(prefs = { online() }).use { h ->
        h.advance(60_000) // looking for a while already
        KioskPrefs(h.app).setHaUrl(base, "mdns")
        h.newIntent(Intent().putExtra("ha_discovered", base))
        fun checks() = h.logs("Glassworks").count { "(checking the sign-in)" in it }
        h.advance(2_500)
        assertEquals(h.logs("Glassworks").toString(), 1, checks())
        h.controller.recreate()
        h.advance(2_500)
        assertEquals("also in an activity made anew: ${h.logs("Glassworks")}", 2, checks())
    }

    /** Wi-Fi with a way out: setup goes on to finding Home Assistant. */
    private fun online() {
        val cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    @Test
    fun `a Home Assistant host already in the startup list is loaded without a restart`() = harness(prefs = { it.setHaUrl(base, "mdns") }).use { h ->
        assertEquals(listOf("s1.load $base/"), h.eventsDuring { h.newIntent(Intent().putExtra("ha_discovered", base)) })
        assertFalse(h.logs("Glassworks").any { "restart deferred" in it })
    }

    // ---- navigation

    @Test
    fun `back goes back in the page only when the page says it can`() = harness().use { h ->
        @Suppress("DEPRECATION")
        assertEquals(emptyList<String>(), h.eventsDuring { h.activity.onBackPressed() })
        h.navigation.onCanGoBack(h.session, true)
        @Suppress("DEPRECATION")
        assertEquals(listOf("s1.goBack"), h.eventsDuring { h.activity.onBackPressed() })
        h.navigation.onCanGoBack(h.session, false)
        @Suppress("DEPRECATION")
        assertEquals(emptyList<String>(), h.eventsDuring { h.activity.onBackPressed() })
    }

    @Test
    fun `a new window opens in the kiosk session`() = harness().use { h ->
        var r: Any? = "unset"
        assertEquals(listOf("s1.load $base/popup"), h.eventsDuring { r = h.navigation.onNewSession(h.session, "$base/popup") })
        assertNull(r)
    }

    @Test
    fun `signed out, page loads go through untouched`() = harness().use { h ->
        val ev = h.eventsDuring { assertNull(h.navigation.onLoadRequest(h.session, h.loadRequest(dash))) }
        assertEquals(emptyList<String>(), ev)
    }

    @Test
    fun `signed in, Home Assistant pages get external_auth and the login page goes to the dashboard`() = harness().use { h ->
        h.signIn(base)
        val flagged = "$dash?external_auth=1"
        var r: AllowOrDeny? = null
        assertEquals(listOf("s1.load $flagged"), h.eventsDuring { r = h.value(h.navigation.onLoadRequest(h.session, h.loadRequest(dash))) })
        assertEquals(AllowOrDeny.DENY, r)
        assertEquals(
            listOf("s1.load $flagged"),
            h.eventsDuring { r = h.value(h.navigation.onLoadRequest(h.session, h.loadRequest("$base/auth/authorize?client_id=x"))) },
        )
        assertEquals(AllowOrDeny.DENY, r)
        val untouched = listOf(
            h.loadRequest(flagged),
            h.loadRequest("$base/api/hassio/x"),
            h.loadRequest("http://198.51.100.7/"),
            h.loadRequest(dash, NavigationDelegate.TARGET_WINDOW_NEW),
        )
        for (req in untouched) {
            assertEquals(req.uri, emptyList<String>(), h.eventsDuring { assertNull(req.uri, h.navigation.onLoadRequest(h.session, req)) })
        }
    }

    @Test
    fun `the panel login loads Home Assistant's login page for the panel's own sign-in wherever the page is`() = harness().use { h ->
        // #633: from the dashboard (a session the page had) it loaded the dashboard, and nothing was stored.
        h.newIntent(Intent().putExtra("show_signin", true))
        h.newIntent(Intent().putExtra("show_setup", false))
        val setup = h.rootChildren().filterIsInstance<dev.glassworks.setup.SetupOverlay>().single()
        val login = "s1.load $base/auth/authorize?response_type=code&client_id=" + java.net.URLEncoder.encode("$base/glassworks/", "UTF-8")
        for (at in listOf("$base/auth/authorize?client_id=x", dash)) {
            h.navigation.onLocationChange(h.session, at, mutableListOf(), false)
            val loads = h.eventsDuring { setup.onUsePanel!!.invoke() }
            assertEquals(at, 1, loads.size)
            assertTrue(loads.single(), loads.single().startsWith(login))
        }
    }

    // ---- page start/stop, first paint

    @Test
    fun `page start shows the connecting screen with the host`() = harness().use { h ->
        h.progress.onPageStart(h.session, dash)
        assertEquals(listOf("Glassworks", "Connecting to Home Assistant · 192.0.2.10"), h.loadingTexts())
        h.send(h.connect(dash), org.json.JSONObject("""{"type":"ready","why":"frontend"}"""), replies = 0)
        h.advance(1_000)
        assertFalse(h.loading.isShowing)
        // A new session's empty page is no page change: neither the screen nor the bar.
        h.progress.onPageStart(h.session, "about:blank")
        h.advance(1_000)
        assertFalse(h.loading.isShowing)
        assertFalse(h.loadingBar.isShowing)
        // A page change once a page is on screen keeps it (LoadingBarTest): the connecting screen is for the first load.
        h.progress.onPageStart(h.session, dash)
        assertFalse(h.loading.isShowing)
    }

    @Test
    fun `first contentful paint keeps the connecting screen up`() = harness().use { h ->
        // #63 round 2: Home Assistant's first paint is its own white launch screen; hiding then flashed it.
        assertTrue(h.loading.isShowing)
        h.content.onFirstContentfulPaint(h.session)
        h.advance(5_000)
        assertTrue(h.loading.isShowing)
    }

    @Test
    fun `the page saying it's drawn hides the connecting screen, a frame doesn't`() = harness().use { h ->
        h.progress.onPageStart(h.session, dash)
        h.progress.onPageStop(h.session, true)
        h.send(h.connect("$dash/frame", topLevel = false), org.json.JSONObject("""{"type":"ready","why":"page"}"""), replies = 0)
        h.advance(500)
        assertTrue(h.loading.isShowing)
        h.send(h.connect(dash), org.json.JSONObject("""{"type":"ready","why":"frontend/loaded"}"""), replies = 0)
        h.advance(500)
        assertFalse(h.loading.isShowing)
        // Round 4 panel run: the log says why the screen went, one line per reason.
        assertTrue(h.logs("Glassworks").toString(), h.logs("Glassworks").any { it.startsWith("Connecting screen hidden: ready, frontend/loaded") })
        assertTrue(h.logs("Glassworks").any { it.startsWith("A frame said ready (page): ignored") })
    }

    @Test
    fun `while Home Assistant's frontend is still loading the connecting screen waits up to 45 s`() = harness().use { h ->
        // Verifier 6d0f2cd7: a cold load on the S1 can outlast 15 s; showing the page then flashes HA's white launch screen.
        h.progress.onPageStart(h.session, dash)
        h.send(h.connect(dash), org.json.JSONObject("""{"type":"launch"}"""), replies = 0)
        h.progress.onPageStop(h.session, true)
        h.advance(dev.glassworks.MainActivity.READY_FALLBACK_MS + 1_000)
        assertTrue(h.loading.isShowing)
        h.advance(dev.glassworks.MainActivity.LAUNCH_FALLBACK_MS - dev.glassworks.MainActivity.READY_FALLBACK_MS - 1_000)
        assertFalse(h.loading.isShowing)
        assertTrue(h.logs("Glassworks").any { it.startsWith("Home Assistant's launch screen is up") })
        assertTrue(h.logs("Glassworks").any { it.startsWith("Connecting screen hidden: fallback 45 s, the frontend still loading") })
    }

    @Test
    fun `a frame's launch word doesn't hold the connecting screen`() = harness().use { h ->
        h.progress.onPageStart(h.session, dash)
        h.send(h.connect("$dash/frame", topLevel = false), org.json.JSONObject("""{"type":"launch"}"""), replies = 0)
        h.progress.onPageStop(h.session, true)
        h.advance(dev.glassworks.MainActivity.READY_FALLBACK_MS)
        assertFalse(h.loading.isShowing)
    }

    @Test
    fun `a page that never says it's drawn hides the connecting screen after 15 s`() = harness().use { h ->
        h.progress.onPageStart(h.session, dash)
        h.progress.onPageStop(h.session, true)
        h.advance(dev.glassworks.MainActivity.READY_FALLBACK_MS - 1)
        assertTrue(h.loading.isShowing)
        h.advance(1)
        assertFalse(h.loading.isShowing)
        assertTrue(h.logs("Glassworks").any { it.startsWith("Connecting screen hidden: fallback 15 s, no word from the page") })
    }

    @Test
    fun `a failed load says so and retries the dashboard after 10 s`() = harness().use { h ->
        h.progress.onPageStart(h.session, dash)
        h.progress.onPageStop(h.session, false)
        val stopped = android.os.SystemClock.uptimeMillis()
        assertEquals(listOf("Glassworks", "Can't reach Home Assistant · Trying again in 10 s · 192.0.2.10"), h.loadingTexts())
        // 10 s after the failed load (the connecting screen's animations can carry the clock a frame or two).
        val left = 10_000 - (android.os.SystemClock.uptimeMillis() - stopped)
        assertEquals(emptyList<String>(), h.eventsDuring { h.advance(left - 1) })
        assertEquals(listOf("s1.load $dash"), h.eventsDuring { h.advance(1) })
    }

    @Test
    fun `a new page start cancels the pending retry`() = harness().use { h ->
        h.progress.onPageStop(h.session, false)
        h.progress.onPageStart(h.session, dash)
        assertEquals(emptyList<String>(), h.eventsDuring { h.advance(11_000) })
    }

    // ---- content process crash

    @Test
    fun `a crashed content process gets a new session that loads the dashboard`() = harness().use { h ->
        val ev = h.eventsDuring { h.content.onCrash(h.session) }
        assertEquals(
            listOf("view.releaseSession", "s1.close", "s2.open", "s2.active false", "view.setSession s2", "view.cover #ff0a0b0f", "s2.load $dash", "messageDelegate glassworks"),
            ev,
        )
        assertTrue(h.errors("Glassworks").contains("Content process crashed; restarting session"))
        assertEquals(listOf("s2.load $base/popup"), h.eventsDuring { h.navigation.onNewSession(h.session, "$base/popup") })
    }

    @Test
    fun `a killed content process gets a new session too`() = harness().use { h ->
        val ev = h.eventsDuring { h.content.onKill(h.session) }
        assertEquals("s2.load $dash", ev.single { ".load " in it })
        assertTrue(h.errors("Glassworks").contains("Content process killed; restarting session"))
    }

    @Test
    fun `a session opened behind another app starts hidden, and only the view's surface shows it`() = harness().use { h ->
        // Android's low-memory killer takes the content process while another app is in front: the new session
        // must not count as shown (no surface makes GeckoView show it), or the page draws for nobody and Home
        // Assistant never sees it hidden (the S1, 2026-11-24: the tab grew to 1.4 GB behind another app).
        h.controller.pause().stop()
        val ev = h.eventsDuring { h.content.onKill(h.session) }
        assertTrue(ev.indexOf("s2.active false") in 0 until ev.indexOf("view.setSession s2"))
        assertTrue("s2.active true" !in ev)
    }

    // ---- the activity goes: its session goes with it

    @Test
    fun `a recreated activity closes the old session before the new one opens`() = harness().use { h ->
        // Kiln's set_locale and a font scale change recreate the activity: the old session must not stay open, holding
        // the destroyed activity and its view.
        val ev = h.eventsDuring { h.controller.recreate() }
        val closed = ev.indexOf("s1.close")
        assertTrue("$ev", ev.indexOf("view.releaseSession") in 0 until closed)
        assertTrue("$ev", closed < ev.indexOf("s2.open"))
        assertEquals("$ev", 1, ev.count { it == "s1.close" })
    }

    @Test
    fun `a destroyed activity leaves no session open, and a late crash report opens none`() {
        val original = HaAuth.dashboardClient
        harness().use { h ->
            assertTrue(HaAuth.dashboardClient !== original)
            val s1 = h.session
            val crash = h.content
            val ev = h.eventsDuring { h.controller.pause().stop().destroy() }
            assertEquals(listOf("view.releaseSession", "s1.close"), ev.filter { it == "view.releaseSession" || it.startsWith("s1.") })
            assertFalse(s1.isOpen)
            assertEquals("no new session after close", emptyList<String>(), h.eventsDuring { crash.onCrash(s1) }.filter { ".open" in it })
        }
        assertTrue(HaAuth.dashboardClient === original)
    }

    private fun authWorker() = HaAuth::class.java.getDeclaredField("exec").apply { isAccessible = true }
        .get(null) as java.util.concurrent.ExecutorService

    @Test fun authWorkFinishesBeforeTheClientsAreRestored() {
        val h = harness()
        val worker = authWorker()
        val client = HaAuth.dashboardClient
        val observed = worker.submit<Boolean> { HaAuth.dashboardClient === client }
        h.close()
        assertTrue(worker.isTerminated)
        assertTrue(observed.get())
    }

    @Test fun failedStartupRestoresTheAuthClients() {
        val original = HaAuth.dashboardClient
        val failure = IllegalStateException("before activity startup")
        lateinit var worker: java.util.concurrent.ExecutorService
        val thrown = runCatching { harness(prefs = { worker = authWorker(); throw failure }) }.exceptionOrNull()
        assertTrue(thrown === failure)
        assertTrue(worker.isTerminated)
        assertTrue(HaAuth.dashboardClient === original)
    }

    // ---- permissions: Home Assistant and the secure hosts get them with no prompt, any other page none (#847)

    /** The top-level page is at [url], as GeckoView reports a committed load. */
    private fun GeckoPinHarness.at(url: String) = navigation.onLocationChange(session, url, mutableListOf(), false)

    private fun GeckoPinHarness.content(uri: String) =
        value(permission.onContentPermissionRequest(session, contentPermission(uri, PermissionDelegate.PERMISSION_PERSISTENT_STORAGE)))

    @Test
    fun `every content permission Home Assistant asks for is allowed`() = harness().use { h ->
        h.at(dash)
        assertEquals(ContentPermission.VALUE_ALLOW, h.content(dash))
        // The log names the origin only, never a path or a query (#847).
        assertTrue(h.logs("Glassworks").contains("Granting content permission ${PermissionDelegate.PERMISSION_PERSISTENT_STORAGE} for $base"))
    }

    @Test
    fun `a page off Home Assistant gets no content permission`() = harness().use { h ->
        val away = "http://192.0.2.66/page?token=not-for-the-log"
        h.at(away)
        // PROMPT, not DENY: nothing is granted, and nothing is saved that would answer for the page later.
        assertEquals(ContentPermission.VALUE_PROMPT, h.content(away))
        assertTrue(h.logs("Glassworks").contains(
            "Refusing content permission ${PermissionDelegate.PERMISSION_PERSISTENT_STORAGE} for http://192.0.2.66 on http://192.0.2.66: not Home Assistant or a secure host",
        ))
        assertFalse(h.logs("Glassworks").any { "not-for-the-log" in it })
    }

    /** Gecko sends the top-level page as uri and the frame that asks as thirdPartyOrigin (GeckoViewPermission.sys.mjs). */
    private fun GeckoPinHarness.contentFrom(frame: String?): Int? {
        val p = contentPermission(dash, PermissionDelegate.PERMISSION_GEOLOCATION)
        GeckoShadows.setField(p, ContentPermission::class.java, "thirdPartyOrigin", frame)
        return value(permission.onContentPermissionRequest(session, p))
    }

    @Test
    fun `a frame of another site inside the dashboard gets no content permission`() = harness().use { h ->
        h.at(dash)
        assertEquals(ContentPermission.VALUE_PROMPT, h.contentFrom("http://192.0.2.66"))
        assertTrue(h.logs("Glassworks").contains(
            "Refusing content permission ${PermissionDelegate.PERMISSION_GEOLOCATION} for http://192.0.2.66 on $base: not Home Assistant or a secure host",
        ))
        // Home Assistant's own document asks: its origin, with or without Gecko's ^attributes, or none sent.
        assertEquals(ContentPermission.VALUE_ALLOW, h.contentFrom(base))
        assertEquals(ContentPermission.VALUE_ALLOW, h.contentFrom("$base^geckoViewSessionContextId=x"))
        assertEquals(ContentPermission.VALUE_ALLOW, h.contentFrom(null))
        assertEquals(ContentPermission.VALUE_ALLOW, h.contentFrom(""))
        assertEquals(ContentPermission.VALUE_PROMPT, h.contentFrom("moz-nullprincipal:{00000000-0000-0000-0000-000000000000}"))
    }

    @Test
    fun `before a page is shown nothing gets a permission`() = harness().use { h ->
        assertEquals(ContentPermission.VALUE_PROMPT, h.content(dash))
        // A new session after a crash starts with no page again.
        h.at(dash)
        h.eventsDuring { h.content.onCrash(h.session) }
        assertEquals(ContentPermission.VALUE_PROMPT, h.content(dash))
    }

    @Test
    fun `at startup, permissions saved for a page off Home Assistant are forgotten`() {
        fun saved(uri: String, permission: Int, value: Int) = GeckoShadows.allocate(ContentPermission::class.java).also {
            GeckoShadows.setField(it, ContentPermission::class.java, "uri", uri)
            GeckoShadows.setField(it, ContentPermission::class.java, "permission", permission)
            GeckoShadows.setField(it, ContentPermission::class.java, "value", value)
        }
        val away = "http://192.0.2.66/?token=not-for-the-log"
        harness(prefs = { p ->
            configured(p)
            GeckoShadows.savedPermissions += listOf(
                saved(dash, PermissionDelegate.PERMISSION_PERSISTENT_STORAGE, ContentPermission.VALUE_ALLOW), // kept
                saved(away, PermissionDelegate.PERMISSION_GEOLOCATION, ContentPermission.VALUE_ALLOW), // an earlier build's grant
                saved(away, PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION, ContentPermission.VALUE_DENY), // already no
            )
        }).use { h ->
            assertEquals(
                listOf("$away ${PermissionDelegate.PERMISSION_GEOLOCATION} ${ContentPermission.VALUE_PROMPT}"),
                GeckoShadows.permissionsSet,
            )
            assertTrue(h.logs("Glassworks").contains(
                "Forgetting content permission ${PermissionDelegate.PERMISSION_GEOLOCATION} for http://192.0.2.66: not Home Assistant or a secure host",
            ))
            assertFalse(h.logs("Glassworks").any { "not-for-the-log" in it })
            // Once per process: a new session after a crash doesn't read them again.
            GeckoShadows.permissionsSet.clear()
            h.eventsDuring { h.content.onCrash(h.session) }
            assertEquals(emptyList<String>(), GeckoShadows.permissionsSet)
        }
    }

    @Test
    fun `at startup, a storage grant saved on Home Assistant for a frame of another site is forgotten`() {
        // How Gecko hands a storage-access grant back: the top-level page as uri, the frame (from the type's
        // 3rdPartyStorage^<origin>) as thirdPartyOrigin. Gecko answers it itself, so the delegate never sees it again.
        fun saved(frame: String) = GeckoShadows.allocate(ContentPermission::class.java).also {
            GeckoShadows.setField(it, ContentPermission::class.java, "uri", dash)
            GeckoShadows.setField(it, ContentPermission::class.java, "thirdPartyOrigin", frame)
            GeckoShadows.setField(it, ContentPermission::class.java, "permission", PermissionDelegate.PERMISSION_STORAGE_ACCESS)
            GeckoShadows.setField(it, ContentPermission::class.java, "value", ContentPermission.VALUE_ALLOW)
        }
        val away = "http://192.0.2.66"
        harness(prefs = { p ->
            configured(p)
            GeckoShadows.savedPermissions += listOf(
                saved("$away^firstPartyDomain=x"), // another site's frame: forgotten
                saved(base), // Home Assistant's own frame: kept
                saved("$base^geckoViewSessionContextId=x"), // the same, with Gecko's ^attributes: kept
            )
        }).use { h ->
            assertEquals(
                listOf("$dash ${PermissionDelegate.PERMISSION_STORAGE_ACCESS} ${ContentPermission.VALUE_PROMPT}"),
                GeckoShadows.permissionsSet,
            )
            assertTrue(h.logs("Glassworks").contains(
                "Forgetting content permission ${PermissionDelegate.PERMISSION_STORAGE_ACCESS} for $away: not Home Assistant or a secure host",
            ))
        }
    }

    @Test
    fun `a failed read of the saved permissions is tried again with the next page`() {
        val away = "http://192.0.2.66/"
        harness(prefs = { p ->
            configured(p)
            GeckoShadows.permissionReadsFailing = 1
            GeckoShadows.savedPermissions += GeckoShadows.allocate(ContentPermission::class.java).also {
                GeckoShadows.setField(it, ContentPermission::class.java, "uri", away)
                GeckoShadows.setField(it, ContentPermission::class.java, "permission", PermissionDelegate.PERMISSION_GEOLOCATION)
                GeckoShadows.setField(it, ContentPermission::class.java, "value", ContentPermission.VALUE_ALLOW)
            }
        }).use { h ->
            h.idle()
            assertTrue(h.events.contains("permissions.read failed"))
            assertEquals(emptyList<String>(), GeckoShadows.permissionsSet)
            assertTrue(h.logs("Glassworks").contains("Couldn't read saved content permissions; trying again with the next page"))
            h.eventsDuring { h.content.onCrash(h.session) }
            assertEquals(listOf("$away ${PermissionDelegate.PERMISSION_GEOLOCATION} ${ContentPermission.VALUE_PROMPT}"), GeckoShadows.permissionsSet)
        }
    }

    private fun GeckoPinHarness.page() =
        MainActivity::class.java.getDeclaredField("page").apply { isAccessible = true }.get(activity) as Page

    private fun GeckoPinHarness.openAnotherPage(): Page {
        val host = MainActivity::class.java.getDeclaredField("pageHost").apply { isAccessible = true }.get(activity) as PageHost
        return app.glassworks.engine.open(activity, host, 0)
    }

    private fun micHarness() = harness().also { shadowOf(it.app).grantPermissions(Manifest.permission.RECORD_AUDIO) }

    private fun GeckoPinHarness.askForMic(url: String = dash, from: GeckoSession = session): String {
        val media = Media()
        val mic = mediaSource(MediaSource.SOURCE_MICROPHONE, "Mic")
        from.permissionDelegate!!.onMediaPermissionRequest(from, url, null, arrayOf(mic), media)
        return media.calls.single()
    }

    @Test fun aPageWithoutItsHelperGetsNoCaptureItCannotEnd() = micHarness().use { h ->
        h.at(dash)
        val mic = h.mediaSource(MediaSource.SOURCE_MICROPHONE, "Mic")
        val media = Media()
        h.permission.onMediaPermissionRequest(h.session, dash, null, arrayOf(mic), media)
        h.connect(dash, topLevel = false)
        h.permission.onMediaPermissionRequest(h.session, dash, null, arrayOf(mic), media)
        assertEquals(listOf("reject", "reject"), media.calls)
    }

    @Test fun lockEndsCaptureAtPauseButAnAndroidPromptDoesNot() = micHarness().use { h ->
        val power = shadowOf(h.app.getSystemService(PowerManager::class.java))
        h.at(dash)
        val port = h.connect(dash)
        val mic = h.mediaSource(MediaSource.SOURCE_MICROPHONE, "Mic")
        h.permission.onMediaPermissionRequest(h.session, dash, null, arrayOf(mic), Media())
        try {
            power.setIsInteractive(true)
            h.controller.pause().resume()
            assertFalse(port.posted.any { it.optString("type") == "stopCapture" })
            power.setIsInteractive(false)
            h.controller.pause()
            assertEquals(1, port.posted.count { it.optString("type") == "stopCapture" })
        } finally {
            power.setIsInteractive(true)
            h.controller.resume()
        }
    }

    @Test fun everyCoverAndTheStopMustClearBeforeAnotherRequest() = micHarness().use { h ->
        val page = h.page()
        val port = h.coverRecording()
        page.setActive(false)
        page.setCovered(false)
        assertEquals("reject", h.askForMic())
        h.answerStop(port, ok = true)
        assertEquals("reject", h.askForMic())
        page.setActive(true)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        assertEquals(1, port.posted.count { it.optString("type") == "stopCapture" })
    }

    @Test fun aCardCanAskOnWakeBeforeFingerUp() = micHarness().use { h ->
        val page = h.page()
        h.at(dash)
        val port = h.connect(dash)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        page.setDark(true)
        page.setCovered(true)
        h.answerStop(port, ok = true)
        assertEquals("reject", h.askForMic())
        page.setCovered(false)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        page.setDark(false)
    }

    @Test fun wakingWithoutATouchscreenOrWithKeysOrTalkBackAllowsANewRequest() = micHarness().use { h ->
        val input = MainActivity::class.java.getDeclaredField("input").apply { isAccessible = true }
        val talkBack = shadowOf(h.activity.getSystemService(AccessibilityManager::class.java))
        h.at(dash)
        val port = h.connect(dash)
        val page = h.page()
        fun wake() {
            page.setCovered(true)
            h.answerStop(port, ok = true)
            page.setCovered(false)
        }
        input.set(h.activity, Input.NONE)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        wake()
        assertEquals("grant video=null audio=Mic", h.askForMic())
        input.set(h.activity, Input.TOUCH)
        wake()
        page.view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        page.view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        assertEquals("grant video=null audio=Mic", h.askForMic())
        talkBack.setEnabled(true)
        talkBack.setTouchExplorationEnabled(true)
        try {
            wake()
            assertEquals("grant video=null audio=Mic", h.askForMic())
        } finally {
            talkBack.setTouchExplorationEnabled(false)
            talkBack.setEnabled(false)
        }
    }

    @Test fun aWarmedCardNeedsNoStopAndCanAskAsSoonAsItIsShown() = micHarness().use { h ->
        h.at(dash)
        val port = h.connect(dash)
        h.page().setActive(false)
        assertEquals("reject", h.askForMic())
        h.page().setActive(true)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        assertFalse(port.posted.any { it.optString("type") == "stopCapture" })
        assertFalse("s1.reload" in h.events)
    }

    @Test fun switchingTabsEndsTheConversationEvenIfTheTabReturnsBeforeTheReply() = micHarness().use { h ->
        h.at(dash)
        val port = h.connect(dash)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        h.page().setActive(false)
        h.page().setActive(true)
        assertEquals("reject", h.askForMic())
        h.answerStop(port, ok = true)
        assertEquals("grant video=null audio=Mic", h.askForMic())
    }

    @Test fun aDoorbellViewOpenedOnWakeCanAskOnLoad() = micHarness().use { h ->
        h.page().setDark(true)
        h.page().setDark(false)
        val door = "$base/lovelace/door"
        h.page().load(door)
        h.at(door)
        h.connect(door)
        assertEquals("grant video=null audio=Mic", h.askForMic(door))
    }

    @Test fun anIslandDetachedDuringWakeReadsTheDisplayWhenItReturns() = micHarness().use { h ->
        h.at(dash)
        h.connect(dash)
        val view = h.page().view
        val parent = view.parent as ViewGroup
        view.onScreenStateChanged(View.SCREEN_STATE_OFF)
        parent.removeView(view)
        assertEquals("reject", h.askForMic())
        parent.addView(view)
        assertEquals("grant video=null audio=Mic", h.askForMic())
    }

    @Test fun restartingWhileStoppedAndResumingDuringReleaseBothFollowTheActivity() = micHarness().use { h ->
        val page = h.page()
        h.controller.pause().stop()
        page.restart()
        h.idle()
        h.at(dash)
        h.connect(dash)
        assertEquals("reject", h.askForMic())
        // Retiring a home releases the session without closing its page handle.
        page.javaClass.getDeclaredMethod("release").apply { isAccessible = true }.invoke(page)
        h.controller.restart().start().resume()
        page.load(dash)
        h.idle()
        h.at(dash)
        h.connect(dash)
        assertEquals("grant video=null audio=Mic", h.askForMic())
    }

    private fun GeckoPinHarness.answerStop(port: GeckoShadows.FakePort, ok: Boolean) {
        val request = port.posted.last { it.optString("type") == "stopCapture" }.getLong("request")
        send(port, org.json.JSONObject().put("type", "captureStopped").put("request", request).put("ok", ok), replies = 0)
    }

    private fun GeckoPinHarness.coverRecording(): GeckoShadows.FakePort {
        at(dash)
        val port = connect(dash)
        assertEquals("grant video=null audio=Mic", askForMic())
        page().setCovered(true)
        return port
    }

    @Test fun aFrameFailureRetriesAndSuccessCancelsTheTimeout() = micHarness().use { h ->
        val port = h.coverRecording()
        h.answerStop(port, ok = false)
        assertEquals(2, port.posted.count { it.optString("type") == "stopCapture" })
        h.answerStop(port, ok = true)
        h.advance(6_000)
        assertFalse("s1.reload" in h.events)
    }

    @Test fun theFirstAttemptCanStillSucceedWhileTheEventPageStartsSlowly() = micHarness().use { h ->
        val port = h.coverRecording()
        val first = port.posted.last { it.optString("type") == "stopCapture" }.getLong("request")
        h.page().setCovered(false)
        h.advance(4_000)
        assertEquals(2, port.posted.count { it.optString("type") == "stopCapture" })
        assertEquals("reject", h.askForMic())
        h.answerStop(port, ok = false)
        h.send(port, org.json.JSONObject().put("type", "captureStopped").put("request", first).put("ok", true), replies = 0)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        h.advance(3_000)
        assertFalse("s1.reload" in h.events)
    }

    @Test fun aCachedPortCanBeLastAndTheRestoredDocumentCanStillAnswer() = micHarness().use { h ->
        val restored = h.connect(dash)
        val cached = h.connect("$base/map")
        val child = h.connect(dash, topLevel = false)
        h.at(dash)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        h.page().setCovered(true)
        assertFalse(child.posted.any { it.optString("type") == "stopCapture" })
        h.answerStop(cached, ok = false)
        h.answerStop(restored, ok = true)
        h.advance(6_000)
        assertEquals(1, restored.posted.count { it.optString("type") == "stopCapture" })
        assertFalse("s1.reload" in h.events)
    }

    @Test fun aMissingReplyRetriesOnceThenReloadsOnlyThisSession() = micHarness().use { h ->
        val port = h.coverRecording()
        h.advance(800)
        assertEquals(2, port.posted.count { it.optString("type") == "stopCapture" })
        assertFalse("s1.reload" in h.events)
        h.advance(4_800)
        assertFalse("s1.reload" in h.events)
        h.advance(200)
        assertEquals(1, h.events.count { it == "s1.reload" })
        assertTrue(h.errors("Glassworks").any { "capture stopped" in it })
    }

    @Test fun aLateStopFailureCannotReloadANewDocument() = micHarness().use { h ->
        val old = h.coverRecording()
        h.connect("$base/map")
        h.answerStop(old, ok = false)
        h.advance(6_000)
        assertEquals(1, old.posted.count { it.optString("type") == "stopCapture" })
        assertFalse("s1.reload" in h.events)
    }

    @Test fun losingTheHelperWhileRecordingStillReloadsOnCover() = micHarness().use { h ->
        h.at(dash)
        val port = h.connect(dash)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        port.delegate!!.onDisconnect(port)
        h.page().setCovered(true)
        h.advance(6_000)
        assertEquals(1, h.events.count { it == "s1.reload" })
    }

    @Test fun aRefusalInAWarmedWindowDoesNotBlockACachedMicrophoneGrant() = micHarness().use { h ->
        h.at(dash)
        val port = h.connect(dash)
        val shown = h.session
        val page = h.page()
        val mic = arrayOf(Manifest.permission.RECORD_AUDIO)
        val first = Grant()
        h.permission.onAndroidPermissionsRequest(shown, mic, first)
        assertEquals(listOf("grant"), first.calls)
        assertEquals("grant video=null audio=Mic", h.askForMic())
        page.setCovered(true)
        h.answerStop(port, ok = true)
        val warm = h.openAnotherPage()
        try {
            warm.setActive(false)
            assertTrue(shown !== h.session)
            val covered = Grant()
            h.permission.onAndroidPermissionsRequest(h.session, mic, covered)
            assertEquals(listOf("reject"), covered.calls)
        } finally {
            warm.close()
        }
        page.setCovered(false)
        // Gecko remembers the Android grant in the first window and goes straight to MediaPermission.
        assertEquals("grant video=null audio=Mic", h.askForMic(from = shown))
    }

    @Test fun denyingTheCameraDoesNotDenyTheMicrophoneInTheSamePrompt() = harness().use { h ->
        h.at(dash)
        h.connect(dash)
        val devices = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        shadowOf(h.app).denyPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        h.permissionDialogAnswered()
        val grant = Grant()
        h.permission.onAndroidPermissionsRequest(h.session, devices, grant)
        shadowOf(h.app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        h.activity.onRequestPermissionsResult(2, devices, intArrayOf(PackageManager.PERMISSION_DENIED, PackageManager.PERMISSION_GRANTED))
        assertEquals(listOf("reject"), grant.calls)
        val camera = h.mediaSource(MediaSource.SOURCE_CAMERA, "Camera")
        val media = Media()
        h.permission.onMediaPermissionRequest(h.session, dash, arrayOf(camera), null, media)
        assertEquals(listOf("reject"), media.calls)
        assertEquals("grant video=null audio=Mic", h.askForMic())
    }

    @Test fun androidCanAskThroughAnInactiveWindowForTheVisiblePage() = harness().use { h ->
        h.at(dash)
        h.connect(dash)
        val shown = h.session
        val warm = h.openAnotherPage()
        try {
            warm.setActive(false)
            assertTrue(shown !== h.session)
            shadowOf(h.app).denyPermissions(Manifest.permission.RECORD_AUDIO)
            h.permissionDialogAnswered()
            val grant = Grant()
            val mic = arrayOf(Manifest.permission.RECORD_AUDIO)
            h.permission.onAndroidPermissionsRequest(h.session, mic, grant)
            assertEquals(2, shadowOf(h.activity).lastRequestedPermission.requestCode)
            shadowOf(h.app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            h.activity.onRequestPermissionsResult(2, mic, intArrayOf(PackageManager.PERMISSION_GRANTED))
            assertEquals(listOf("grant"), grant.calls)
            assertEquals("grant video=null audio=Mic", h.askForMic(from = shown))
            assertEquals("reject", h.askForMic())
        } finally {
            warm.close()
        }
    }

    @Test fun coveringAPromptWithoutATopLevelPortDoesNotReloadThePage() = harness().use { h ->
        shadowOf(h.app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        h.permissionDialogAnswered()
        val frame = h.connect(dash, topLevel = false)
        h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.RECORD_AUDIO), Grant())
        h.page().setCovered(true)
        h.advance(6_000)
        assertFalse(frame.posted.any { it.optString("type") == "stopCapture" })
        assertFalse("s1.reload" in h.events)
    }

    @Test fun coverInvalidatesEvenAnAndroidGrantDeliveredAfterWake() = harness().use { h ->
        val page = h.page()
        h.at(dash)
        val port = h.connect(dash)
        shadowOf(h.app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        h.permissionDialogAnswered()
        val grant = Grant()
        h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.RECORD_AUDIO), grant)
        page.setCovered(true)
        val covered = Grant()
        h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.RECORD_AUDIO), covered)
        assertEquals(listOf("reject"), covered.calls)
        h.answerStop(port, ok = true)
        page.setCovered(false)
        shadowOf(h.app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        h.activity.onRequestPermissionsResult(2, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertEquals(listOf("reject"), grant.calls)
        // The revoke aborts the old request in Gecko. A new one can use Android's grant.
        val fresh = Grant()
        h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.RECORD_AUDIO), fresh)
        assertEquals(listOf("grant"), fresh.calls)
        assertEquals("grant video=null audio=Mic", h.askForMic())
    }

    @Test fun geckoCanStillAskForMediaAfterAndroidSaidNo() = harness().use { h ->
        h.at(dash)
        h.connect(dash)
        shadowOf(h.app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        h.permissionDialogAnswered()
        val grant = Grant()
        val mic = arrayOf(Manifest.permission.RECORD_AUDIO)
        h.permission.onAndroidPermissionsRequest(h.session, mic, grant)
        h.activity.onRequestPermissionsResult(2, mic, intArrayOf(PackageManager.PERMISSION_DENIED))
        assertEquals(listOf("reject"), grant.calls)
        assertEquals("reject", h.askForMic())
    }

    private class Media : PermissionDelegate.MediaCallback {
        val calls = mutableListOf<String>()
        override fun grant(video: MediaSource?, audio: MediaSource?) { calls += "grant video=${video?.name} audio=${audio?.name}" }
        override fun grant(video: String?, audio: String?) { calls += "grant ids video=$video audio=$audio" }
        override fun reject() { calls += "reject" }
    }

    @Test
    fun `getUserMedia gets the microphone and the camera, else the first of each`() = harness().use { h ->
        shadowOf(h.app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        h.at(dash)
        h.connect(dash)
        val screen = h.mediaSource(MediaSource.SOURCE_SCREEN, "Screen")
        val camera = h.mediaSource(MediaSource.SOURCE_CAMERA, "Back camera")
        val other = h.mediaSource(MediaSource.SOURCE_OTHER, "Line in")
        val mic = h.mediaSource(MediaSource.SOURCE_MICROPHONE, "Mic")
        val m = Media()
        h.permission.onMediaPermissionRequest(h.session, dash, arrayOf(screen, camera), arrayOf(other, mic), m)
        h.permission.onMediaPermissionRequest(h.session, dash, arrayOf(screen), arrayOf(other), m)
        h.permission.onMediaPermissionRequest(h.session, dash, null, null, m)
        assertEquals(
            listOf("grant video=Back camera audio=Mic", "grant video=Screen audio=Line in", "grant video=null audio=null"),
            m.calls,
        )
        assertTrue(h.logs("Glassworks").contains("Granting media for $base: audio=Mic video=Back camera"))
    }

    @Test
    fun `a page off Home Assistant gets no microphone and no camera`() = harness().use { h ->
        shadowOf(h.app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        val mic = h.mediaSource(MediaSource.SOURCE_MICROPHONE, "Mic")
        val camera = h.mediaSource(MediaSource.SOURCE_CAMERA, "Back camera")
        val away = "http://192.0.2.66/listen"
        val m = Media()
        h.at(away) // a link tapped on the dashboard, or a dashboard URL set to another site
        h.permission.onMediaPermissionRequest(h.session, away, arrayOf(camera), arrayOf(mic), m)
        h.at(dash) // a frame of another site inside the dashboard
        h.permission.onMediaPermissionRequest(h.session, away, arrayOf(camera), arrayOf(mic), m)
        h.at(away) // a Home Assistant frame inside another site
        h.permission.onMediaPermissionRequest(h.session, dash, arrayOf(camera), arrayOf(mic), m)
        assertEquals(listOf("reject", "reject", "reject"), m.calls)
        assertTrue(h.logs("Glassworks").contains("Refusing media for http://192.0.2.66 on http://192.0.2.66: not Home Assistant or a secure host"))
        assertTrue(h.logs("Glassworks").contains("Refusing media for http://192.0.2.66 on $base: not Home Assistant or a secure host"))
        assertFalse(h.logs("Glassworks").any { it.startsWith("Granting media") })
    }

    @Test
    fun `the signed-in Home Assistant and the extra secure hosts get the microphone`() = harness(prefs = { p ->
        configured(p)
        p.extraSecureHosts = "cams.example"
    }).use { h ->
        shadowOf(h.app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val signedIn = "https://ha.example"
        h.signIn(signedIn)
        val mic = h.mediaSource(MediaSource.SOURCE_MICROPHONE, "Mic")
        val m = Media()
        h.at("$signedIn/lovelace/0")
        h.connect("$signedIn/lovelace/0")
        h.permission.onMediaPermissionRequest(h.session, "$signedIn/lovelace/0", null, arrayOf(mic), m)
        h.at("$dash?external_auth=1")
        h.permission.onMediaPermissionRequest(h.session, "http://cams.example:1984/webrtc.html", null, arrayOf(mic), m)
        assertEquals(listOf("grant video=null audio=Mic", "grant video=null audio=Mic"), m.calls)
    }

    private class Grant : PermissionDelegate.Callback {
        val calls = mutableListOf<String>()
        override fun grant() { calls += "grant" }
        override fun reject() { calls += "reject" }
    }

    @Test
    fun `Android permissions the app already has are granted at once`() = harness().use { h ->
        shadowOf(h.app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val g = Grant()
        h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.RECORD_AUDIO), g)
        h.permission.onAndroidPermissionsRequest(h.session, null, g)
        assertEquals(listOf("grant", "grant"), g.calls)
    }

    @Test
    fun `while the startup permission dialog is open, Android cancels a page's request and Gecko hears no`() {
        // The startup dialog asks for what an enabled pane needs (#461): voice, on a device with a microphone and a speaker.
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        listOf(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT).forEach { shadowOf(app.packageManager).setSystemFeature(it, true) }
        // What the S1 app's own manifest declares, read from its source: this module's tests run without the merged
        // manifest. A manifest without the microphone would leave the S1 with no prompt, and fails here.
        val manifest = java.io.File(dev.glassworks.testing.RepoFiles.s1App, "src/main/AndroidManifest.xml").readText()
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).requestedPermissions =
            Regex("""<uses-permission\s+android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toList().toTypedArray()
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        // The S1 runs Android 8.1, where notifications need no grant (#1930); this runs at 34.
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        harness().use { h ->
            val startup = shadowOf(h.activity).lastRequestedPermission
            assertEquals("the startup dialog", 1, startup.requestCode)
            assertEquals("the S1 asks for the microphone, never its camera (it has none)", listOf(Manifest.permission.RECORD_AUDIO), startup.requestedPermissions.toList())
            val g = Grant()
            h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.CAMERA), g)
            assertEquals(2, shadowOf(h.activity).lastRequestedPermission.requestCode)
            assertEquals(listOf("reject"), g.calls)
        }
    }

    @Test
    fun `missing Android permissions are asked for, and the answer goes back to Gecko`() = harness().use { h ->
        shadowOf(h.app).denyPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        h.permissionDialogAnswered()
        val granted = Grant()
        h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.CAMERA), granted)
        val asked = shadowOf(h.activity).lastRequestedPermission
        assertEquals(2, asked.requestCode)
        assertEquals(listOf(Manifest.permission.CAMERA), asked.requestedPermissions.toList())
        h.activity.onRequestPermissionsResult(1, arrayOf(Manifest.permission.CAMERA), intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertEquals(emptyList<String>(), granted.calls)
        h.activity.onRequestPermissionsResult(2, arrayOf(Manifest.permission.CAMERA), intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertEquals(listOf("grant"), granted.calls)

        for (results in listOf(intArrayOf(PackageManager.PERMISSION_DENIED), intArrayOf(PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_DENIED), intArrayOf())) {
            h.permissionDialogAnswered()
            val g = Grant()
            h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.CAMERA), g)
            h.activity.onRequestPermissionsResult(2, arrayOf(), results)
            assertEquals(results.toList().toString(), listOf("reject"), g.calls)
        }
    }

    @Test
    fun `a newer page request replaces one still waiting for its answer`() = harness().use { h ->
        shadowOf(h.app).denyPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        h.permissionDialogAnswered()
        val first = Grant()
        h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.CAMERA), first)
        h.permissionDialogAnswered()
        val second = Grant()
        h.permission.onAndroidPermissionsRequest(h.session, arrayOf(Manifest.permission.RECORD_AUDIO), second)
        assertEquals(listOf("reject"), first.calls)
        h.activity.onRequestPermissionsResult(2, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertEquals(listOf("grant"), second.calls)
        h.activity.onRequestPermissionsResult(2, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertEquals(listOf("grant"), second.calls)
    }

    // ---- page <-> app messages (content.js's native port)

    @Test
    fun `a port gets the panel state and the app's settings as soon as it connects`() = harness().use { h ->
        val port = h.connect(dash)
        assertEquals(listOf("state", "config"), port.posted.map { it.getString("type") })
        val state = port.posted[0].getJSONObject("state")
        assertEquals(setOf("presence", "proximityRaw", "lux", "screenOn", "voice"), state.keys().asSequence().toSet())
        assertEquals("off", state.getString("voice"))
        assertEquals("""{"hideHeader":true,"hideSidebar":true,"pageStorage":false,"watchConnection":true}""", port.posted[1].getJSONObject("config").toString())
    }

    @Test
    fun `a port that connects after a restart with Full screen off gets that setting at once (#3383)`() =
        harness(prefs = { p -> configured(p); p.hideHeader = false; p.hideSidebar = false }).use { h ->
            // The app sends a config otherwise only when a setting changes: nothing has since this start.
            val port = h.connect(dash)
            val config = port.posted.single { it.getString("type") == "config" }.getJSONObject("config")
            assertEquals(false, config.getBoolean("hideHeader"))
            assertEquals(false, config.getBoolean("hideSidebar"))
        }

    @Test
    fun `config, state and unknown requests are answered on the port with their id`() = harness().use { h ->
        val port = h.connect(dash)
        assertEquals(
            listOf("""{"config":{"hideHeader":true,"hideSidebar":true,"pageStorage":false,"watchConnection":true},"type":"reply","id":1}"""),
            h.send(port, org.json.JSONObject().put("type", "config").put("id", 1)).map { it.toString() },
        )
        val state = h.send(port, org.json.JSONObject().put("type", "state").put("id", 2)).single()
        assertEquals(listOf("state", "type", "id"), state.keys().asSequence().toList())
        assertEquals(2, state.getInt("id"))
        assertEquals(
            listOf("""{"success":false,"type":"reply","id":3}"""),
            h.send(port, org.json.JSONObject().put("type", "bogus").put("id", 3)).map { it.toString() },
        )
    }

    @Test
    fun `requests without an id and messages that are not JSON objects get no answer`() = harness().use { h ->
        val port = h.connect(dash)
        assertEquals(emptyList<org.json.JSONObject>(), h.send(port, org.json.JSONObject().put("type", "config"), replies = 0))
        assertEquals(emptyList<org.json.JSONObject>(), h.send(port, "config", replies = 0))
    }

    @Test
    fun `getExternalAuth is refused while signed out`() = harness().use { h ->
        val port = h.connect(dash)
        assertEquals(
            listOf("""{"success":false,"type":"reply","id":4}"""),
            h.send(port, org.json.JSONObject().put("type", "getExternalAuth").put("id", 4)).map { it.toString() },
        )
        val refused = h.logs("Glassworks").single { it.startsWith("getExternalAuth from") }
        assertEquals("getExternalAuth from $base refused (not the signed-in Home Assistant)", refused)
        assertTrue("the page's path isn't in the log", dash.removePrefix(base).let { it.length > 1 && it !in refused })
        assertEquals(
            listOf("""{"success":false,"type":"reply","id":5}"""),
            h.send(port, org.json.JSONObject().put("type", "revokeExternalAuth").put("id", 5)).map { it.toString() },
        )
    }

    @Test
    fun `getExternalAuth answers the signed-in Home Assistant's top-level page with a token`() = harness().use { h ->
        h.signIn(base)
        val port = h.connect(dash)
        val r = h.send(port, org.json.JSONObject().put("type", "getExternalAuth").put("id", 6)).single()
        assertEquals(listOf("success", "access_token", "expires_in", "type", "id"), r.keys().asSequence().toList())
        assertTrue(r.getBoolean("success"))
        assertEquals("test-access-token", r.getString("access_token"))
        assertTrue(r.get("expires_in") is Int)
        assertTrue(r.getInt("expires_in") in 1700..1800)
        assertEquals(6, r.getInt("id"))
        assertFalse(h.logs("Glassworks").any { "test-access-token" in it })
    }

    @Test
    fun `getExternalAuth is refused to frames and to other origins`() = harness().use { h ->
        h.signIn(base)
        for ((i, port) in listOf(h.connect(dash, topLevel = false), h.connect("http://198.51.100.7/")).withIndex()) {
            assertEquals(
                listOf("""{"success":false,"type":"reply","id":$i}"""),
                h.send(port, org.json.JSONObject().put("type", "getExternalAuth").put("id", i)).map { it.toString() },
            )
        }
    }

    @Test
    fun `the dashboard list is believed only from the top-level Home Assistant page`() = harness().use { h ->
        val json = """[{"url_path":"lovelace-x","title":"X"}]"""
        val frame = h.connect(dash, topLevel = false)
        h.send(frame, org.json.JSONObject().put("type", "dashboards").put("json", json), replies = 0)
        assertNull(Dashboards.latest)
        assertTrue(h.logs("Glassworks").contains("dashboard list from $base ignored (not the Home Assistant in use)"))
        val top = h.connect(dash)
        assertEquals(emptyList<org.json.JSONObject>(), h.send(top, org.json.JSONObject().put("type", "dashboards").put("json", json), replies = 0))
        assertEquals(listOf(Dashboard("lovelace-x", "X")), Dashboards.latest)
    }

    @Test
    fun `with Vitro off the app keeps no copy of Home Assistant's localStorage`() = harness().use { h ->
        // GeckoView alone (Vitro off): the helper is told not to read the page's storage, and a copy sent anyway is
        // dropped, even from the top-level Home Assistant page that Vitro would believe.
        val top = h.connect(dash)
        val config = h.send(top, org.json.JSONObject().put("type", "config").put("id", 7)).single().getJSONObject("config")
        assertFalse(config.getBoolean("pageStorage"))
        h.send(top, org.json.JSONObject().put("type", "pageStorage").put("json", """{"thc_snooze":"1"}"""), replies = 0)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        Thread.sleep(300) // a copy that is kept is written off the main thread: give it the time
        val stored = h.activity.getSharedPreferences("ha_page_storage", android.content.Context.MODE_PRIVATE)
        assertTrue(stored.all.isEmpty())
        assertNull(dev.glassworks.web.HaPageStorage.of(h.activity).items(dash))
    }

    @Test
    fun `Home Assistant's dark mode is believed only from the top-level Home Assistant page`() = harness().use { h ->
        val prefs = dev.glassworks.KioskPrefs(h.activity)
        val frame = h.connect(dash, topLevel = false)
        h.send(frame, org.json.JSONObject().put("type", "haTheme").put("dark", true), replies = 0)
        assertNull(prefs.haDark)
        assertTrue(h.logs("Glassworks").contains("theme from $base ignored (not the Home Assistant in use)"))
        val top = h.connect(dash)
        assertEquals(emptyList<org.json.JSONObject>(), h.send(top, org.json.JSONObject().put("type", "haTheme").put("dark", true), replies = 0))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(true, prefs.haDark)
        // Home Assistant's colors, as #rrggbb: saved as its theme's palette.
        h.send(top, org.json.JSONObject().put("type", "haTheme").put("dark", true).put("primary", "#03a9f4").put("accent", "#ff9800").put("background", "#111111"), replies = 0)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(dev.glassworks.theme.Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt()), prefs.haColors)
        // Colors that aren't plain, or without a background, leave them as they were.
        h.send(top, org.json.JSONObject().put("type", "haTheme").put("primary", "red").put("background", "#ffffff"), replies = 0)
        h.send(top, org.json.JSONObject().put("type", "haTheme").put("primary", "#ffffff"), replies = 0)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0xff111111.toInt(), prefs.haColors!!.ground)
        // Something that isn't a yes or no changes nothing.
        h.send(top, org.json.JSONObject().put("type", "haTheme").put("dark", "maybe"), replies = 0)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(true, prefs.haDark)
    }

    @Test
    fun `state and config changes are pushed to every connected port until it disconnects`() = harness().use { h ->
        val a = h.connect(dash)
        val b = h.connect(dash)
        h.activity.glassworks.screen.onStateChanged!!.invoke()
        // The greeting (its state and the settings), then the state that changed.
        assertEquals(listOf("state", "config", "state"), a.posted.map { it.getString("type") })
        h.newIntent(Intent().putExtra("hide_header", false))
        assertEquals("""{"type":"config","config":{"hideHeader":false,"hideSidebar":true,"pageStorage":false,"watchConnection":true}}""", b.posted.last().toString())
        b.delegate!!.onDisconnect(b)
        h.activity.glassworks.screen.onStateChanged!!.invoke()
        assertEquals(5, a.posted.size)
        assertEquals(4, b.posted.size)
    }
}
