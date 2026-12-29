/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.page

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.PanelSignIn
import dev.glassworks.auth.StoredAuth
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.engine.PagePort
import dev.glassworks.testing.FakeAndroidKeyStore
import dev.glassworks.web.HaPageStorage
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Who gets the app's Home Assistant token, and which pages load with it ([PageAuth], [PageMessages]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PageAuthTest {
    private class Port(override val url: String?, override val topLevel: Boolean = true) : PagePort {
        val posted = LinkedBlockingQueue<JSONObject>()
        override fun post(message: JSONObject) { posted += message }
        fun next(): JSONObject = requireNotNull(posted.poll(10, TimeUnit.SECONDS)) { "no reply" }
    }

    private class Around : PageAuth.Host, PageMessages.Host {
        val said = CopyOnWriteArrayList<String>()
        override fun post(block: () -> Unit) = block()
        override val alive = true
        override fun stopWaiting(reason: String) { said += "stop: $reason" }
        override fun signInFinishing(url: String) { said += "finishing" }
        override fun signInFailed(loginPage: String?) { said += "failed" }
        override fun state() = JSONObject().put("presence", true)
        override fun config() = JSONObject().put("hideHeader", false)
        override var keepsPageStorage = false
        override fun launching() { said += "launching" }
        override fun ready(why: String, settleMs: Long, signInPage: Boolean) { said += "ready $why $settleMs signIn=$signInPage" }
    }

    /** Home Assistant's token endpoint, on this computer: it counts what it's asked for. */
    private val asked = CopyOnWriteArrayList<String>()
    private lateinit var server: HttpServer
    private lateinit var base: String
    private lateinit var prefs: KioskPrefs
    private val around = Around()
    private val auth by lazy { PageAuth(prefs, around) }
    private val messages by lazy { PageMessages(RuntimeEnvironment.getApplication(), prefs, auth, around) }

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        // A sign-in with no dashboard list fetches one in the background, and would ask for a token at any time.
        Dashboards.report(emptyList())
        server = HttpServer(0, { req ->
            asked += req.path
            HttpResponse.text(200, """{"access_token":"made-up-access","expires_in":1800,"token_type":"Bearer"}""")
        }, InetAddress.getLoopbackAddress()).also { it.start() }
        base = "http://127.0.0.1:${server.localPort}"
        val app = RuntimeEnvironment.getApplication()
        prefs = KioskPrefs(app)
        prefs.urlSetting = "$base/lovelace/0"
        // HaAuth keeps the first test's prefs for the process.
        HaAuth.init(app)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
    }

    @After fun tearDown() {
        HaAuth.clearSignIn("test over") // drops the cached token: HaAuth lives as long as the process
        server.stop()
        Dashboards.clear()
        FakeAndroidKeyStore.uninstall()
    }

    /** #4057: the later of two choices wins, so the page's own time has to come with what it reports. */
    @Test fun thePagesStorageIsKeptWithTheTimeThePageReadIt() {
        val app = RuntimeEnvironment.getApplication()
        around.keepsPageStorage = true
        fun report(n: String, at: Long, port: Port = Port("$base/energy")) =
            messages.onMessage(JSONObject().put("type", "pageStorage").put("json", """{"n":"$n"}""").put("at", at), port)
        fun waitFor(n: String) {
            val deadline = System.currentTimeMillis() + 10_000
            while (HaPageStorage.of(app).items(base)?.optString("n") != n && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals(n, HaPageStorage.of(app).items(base)?.optString("n"))
        }
        report("one", 1_000)
        waitFor("one")
        report("another page's", 2_000, Port("http://192.0.2.10:8123/energy"))
        report("a frame's", 3_000, Port("$base/energy", topLevel = false))
        report("two", 4_000)
        waitFor("two")
        assertEquals(4_000L, HaPageStorage.of(app).changedAt(base, "n"))
    }

    private fun signIn() {
        HaAuth.storeSignIn(StoredAuth(base, "$base/glassworks/", "made-up-refresh"), "test", notify = false)
    }

    private fun askToken(port: Port): JSONObject {
        messages.onMessage(JSONObject().put("type", "getExternalAuth").put("id", 7).put("force", true), port)
        return port.next()
    }

    @Test fun homeAssistantsOwnPageGetsTheToken() {
        signIn()
        val reply = askToken(Port("$base/lovelace/0?external_auth=1"))
        assertEquals("reply", reply.getString("type"))
        assertEquals(7, reply.getInt("id"))
        assertTrue(reply.getBoolean("success"))
        assertEquals("made-up-access", reply.getString("access_token"))
        assertTrue("GeckoBundle has no Long", reply.get("expires_in") is Int)
        assertEquals(emptyList<String>(), around.said)
    }

    @Test fun aTokenWaitingForTheMainThreadCannotOutliveThePagesSignIn() {
        signIn()
        val waiting = LinkedBlockingQueue<() -> Unit>()
        val host = object : PageMessages.Host by around {
            override fun post(block: () -> Unit) { waiting += block }
        }
        val port = Port("$base/lovelace/0")
        val page = PageMessages(RuntimeEnvironment.getApplication(), prefs, auth, host)
        page.onMessage(JSONObject().put("type", "getExternalAuth").put("id", 4), port)
        val deliver = requireNotNull(waiting.poll(10, TimeUnit.SECONDS))
        HaAuth.storeSignIn(StoredAuth(base, "$base/glassworks/", "made-up-second"), "next", notify = false)
        auth.pageLoaded()
        deliver()
        val reply = port.next()
        assertEquals(4, reply.getInt("id"))
        assertFalse(reply.getBoolean("success"))
        assertFalse(reply.has("access_token"))
        assertTrue(askToken(port).getBoolean("success"))
    }

    @Test fun anotherOriginAndAFrameGetNoToken() {
        signIn()
        asked.clear()
        for (port in listOf(Port("http://192.0.2.66:8123/lovelace/0?authSig=not-to-be-seen"), Port("https://127.0.0.1/"), Port(null), Port("$base/lovelace/0", topLevel = false))) {
            val reply = askToken(port)
            assertFalse("${port.url}", reply.getBoolean("success"))
            assertFalse("${port.url}", reply.has("access_token"))
        }
        // Only a page of its own stops the waiting screen: a frame's refusal says nothing about the page.
        assertEquals(List(3) { "stop: external auth refused" }, around.said)
        assertFalse("no refusal asks Home Assistant for a token", "/auth/token" in asked)
        // The page can be one an address in an attribute led to, with its signature.
        val lines = ShadowLog.getLogs().mapNotNull { it.msg }.filter { "refused" in it }
        assertTrue("$lines", lines.any { "http://192.0.2.66:8123 " in it } && lines.none { "not-to-be-seen" in it })
    }

    @Test fun anotherOriginCantSignTheAppOut() {
        signIn()
        val port = Port("http://192.0.2.66:8123/")
        messages.onMessage(JSONObject().put("type", "revokeExternalAuth").put("id", 1), port)
        assertFalse(port.next().getBoolean("success"))
        assertTrue(HaAuth.signedIn)
    }

    @Test fun onlyTheSignedInHomeAssistantsPagesLoadWithExternalAuth() {
        assertNull("signed out", auth.redirect("$base/lovelace/0"))
        assertEquals("$base/lovelace/0", auth.externalize("$base/lovelace/0"))
        signIn()
        assertEquals("$base/history?external_auth=1", auth.redirect("$base/history"))
        assertNull("it has it", auth.redirect("$base/history?external_auth=1"))
        assertNull("elsewhere", auth.redirect("http://192.0.2.66:8123/lovelace/0"))
        assertEquals("http://192.0.2.66:8123/a", auth.externalize("http://192.0.2.66:8123/a"))
    }

    @Test fun aLoginPageThatKeepsComingBackIsLetThrough() {
        signIn()
        val login = "$base/auth/authorize?client_id=x"
        repeat(2) { assertEquals("$base/lovelace/0?external_auth=1", auth.redirect(login)) }
        assertNull(auth.redirect(login))
        assertEquals(listOf("stop: auth redirect loop"), around.said)
        messages.onMessage(JSONObject().put("type", "ready").put("why", "drawn").put("settleMs", 150), Port("$base/lovelace/0"))
        assertEquals("a dashboard that drew ends the count", "$base/lovelace/0?external_auth=1", auth.redirect(login))
    }

    @Test fun theSignInsWayBackNeverLoads() {
        val login = requireNotNull(auth.loginPage())
        assertTrue(login.startsWith("$base/auth/authorize?"))
        // A code nobody here asked for: Home Assistant is never asked to trade it.
        assertEquals("about:blank", auth.redirect("$base${PanelSignIn.CALLBACK}?code=made-up&state=not-ours"))
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while ("failed" !in around.said && System.nanoTime() < end) Thread.sleep(10)
        assertEquals(listOf("finishing", "failed"), around.said)
        assertFalse(HaAuth.signedIn)
        assertFalse("/auth/token" in asked)
    }

    @Test fun onlyTheTopPageSaysItsReadyOrLaunching() {
        val ready = JSONObject().put("type", "ready").put("why", "drawn").put("settleMs", 150)
        messages.onMessage(ready, Port("$base/lovelace/0", topLevel = false))
        messages.onMessage(JSONObject().put("type", "launch"), Port("$base/lovelace/0", topLevel = false))
        assertEquals(emptyList<String>(), around.said)
        messages.onMessage(JSONObject().put("type", "launch"), Port("$base/lovelace/0"))
        messages.onMessage(ready, Port("$base/lovelace/0"))
        messages.onMessage(ready, Port("$base/auth/authorize?client_id=x"))
        assertEquals(listOf("launching", "ready drawn 150 signIn=false", "ready drawn 150 signIn=true"), around.said)
    }

    @Test fun aRequestNobodyKnowsIsAnswered() {
        val port = Port("$base/lovelace/0")
        messages.onMessage(JSONObject().put("type", "somethingNew").put("id", 3), port)
        assertFalse(port.next().getBoolean("success"))
        messages.onMessage(JSONObject().put("type", "config").put("id", 4), port)
        assertFalse(port.next().getJSONObject("config").getBoolean("hideHeader"))
    }
}
