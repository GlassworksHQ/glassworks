/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import android.os.Looper
import android.provider.Settings
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.platform.BootCount
import dev.glassworks.pocket.setup.SetupFlowApp
import dev.glassworks.testing.FakeAndroidKeyStore
import dev.glassworks.web.HttpRequest
import org.json.JSONArray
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** An app restart ends its process: what the Manage page keeps in Home Assistant ends first, and it waits a moment for that at most. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SetupFlowApp::class)
class ManageBeforeRestartTest {
    private val app = RuntimeEnvironment.getApplication() as Application
    private val main get() = shadowOf(Looper.getMainLooper())
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    private val revoked = CountDownLatch(1)
    private val answer = CountDownLatch(1)
    private val tokens = HaTokenClient(object : HttpPoster {
        override fun postForm(url: String, body: String): Pair<Int, String> {
            asked += "$url $body"
            revoked.countDown()
            answer.await(20, TimeUnit.SECONDS)
            return 200 to ""
        }
        override fun get(url: String, maxBytes: Int): Pair<Int, String> = error("not used")
    })
    private val prefs by lazy { KioskPrefs(app) }
    private val cookie = "example-cookie-0123456789abcdefghijklmnopq"

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        prefs.setHaUrl("http://192.0.2.10:8123", "manual")
    }

    @After fun tearDown() {
        answer.countDown()
        FakeAndroidKeyStore.uninstall()
    }

    private fun page(): AppManage = AppManage(app, (app as SetupFlowApp).glassworks, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, prefs)

    /** A page that keeps a sign-in: the quickest way to one is a copy 1.3.0-beta.2 left, with its browser back. */
    private fun keeping(): AppManage {
        val now = System.currentTimeMillis()
        File(app.filesDir, "manage").mkdirs()
        File(app.filesDir, "manage/sessions.json").writeText(JSONArray().put(JSONObject().put("key", SessionStore.hash(cookie)).put("id", "SESSION1")
            .put("user", "Alex").put("with", "HOME_ASSISTANT").put("browser", "Safari on Mac").put("created", now).put("used", now).put("expires", now + 86_400_000)
            .put("remember", true).put("csrf", "CSRF").put("ha", "http://192.0.2.10:8123").put("sealed", KEPT)).toString())
        return page().also {
            it.server.handle(HttpRequest("GET", "/about", emptyMap(), mapOf("host" to "localhost:8099", "cookie" to "gw_session=$cookie")))
            assertTrue(it.server.keepsAnySignIn())
        }
    }

    @Test fun withNothingKeptItGoesAtOnce() {
        var went = false
        page().beforeRestart { went = true }
        assertTrue(went)
        went = false
        HaAuth.beforeRestart { went = true }
        assertTrue("with no page too", went)
    }

    @Test fun whatsKeptEndsInHomeAssistantFirst() {
        var went = 0
        keeping().beforeRestart { went++ }
        assertTrue(revoked.await(10, TimeUnit.SECONDS))
        main.idle()
        assertEquals("waits for it", 0, went)
        answer.countDown()
        for (i in 0 until 100) { if (went > 0) break; Thread.sleep(20); main.idle() }
        assertEquals(1, went)
        assertEquals(listOf("http://192.0.2.10:8123/auth/revoke token=REFRESH"), asked)
        main.idleFor(Duration.ofSeconds(5))
        assertEquals("once", 1, went)
    }

    @Test fun aHomeAssistantThatDoesntAnswerHoldsItUpForTwoSeconds() {
        var went = false
        keeping().beforeRestart { went = true }
        main.idleFor(Duration.ofMillis(1_900))
        assertFalse(went)
        main.idleFor(Duration.ofMillis(200))
        assertTrue(went)
    }

    /** Robolectric's reboot() comes back, as one Android refuses does: the app still runs, and so must its page. */
    @Test fun aRebootThatDidntHappenLeavesThePageWorking() {
        shadowOf(app).grantPermissions(android.Manifest.permission.REBOOT)
        answer.countDown()
        val page = keeping()
        assertNull(page.actions.reboot())
        main.idleFor(Duration.ofSeconds(1))
        assertTrue(revoked.await(10, TimeUnit.SECONDS))
        for (i in 0 until 100) { if (!page.server.keepsAnySignIn()) break; Thread.sleep(20); main.idle() }
        main.idleFor(Duration.ofSeconds(3))
        for (flag in listOf("stopping", "leaving")) {
            val f = ManageServer::class.java.getDeclaredField(flag).apply { isAccessible = true }
            for (i in 0 until 100) { if (!f.getBoolean(page.server)) break; Thread.sleep(20) }
            assertFalse(flag, f.getBoolean(page.server))
        }
        assertEquals("signed in to Manage as before", 200, page.server.handle(HttpRequest("GET", "/about", emptyMap(), mapOf("host" to "localhost:8099", "cookie" to "gw_session=$cookie"))).status)
    }

    @Test fun thePanelsStartsAreCountedWhereAndroidDoes() {
        assertNull(BootCount.of(app))
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 12)
        assertEquals(12, BootCount.of(app))
    }

    private companion object {
        /** [KeptSealTest]'s, for the same cookie and session. */
        const val KEPT = "000102030405060708090a0b55b6174c6f312086bb5d015f62fb93e62f542589720597a239df13f4d86225d03b6efb6344c8c416" +
            "53e84e058f659f44fba017db9157df21941b6b43a470966609a1af3846a9cc01698d4dba31e8bab33ca2d1692d27a3c8853d8a2d7acfa47c9dc09e680d6e"
    }
}
