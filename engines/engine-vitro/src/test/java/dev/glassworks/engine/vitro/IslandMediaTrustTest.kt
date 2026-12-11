/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #1923: a custom card in an island that asks for the microphone (scrypted-camera-card's talk button,
 * `getUserMedia({audio: true})`). The engine grants media to a page its host trusts (GeckoEngine's permission
 * delegate asks the page's host about the top page and the document that asks; #847). An island's page is on the
 * island server's loopback origin, which isn't Home Assistant's, so its card got no microphone where HA's own page
 * would. An island document of this app's own island server (its capability path) is trusted as the Home Assistant
 * origin it draws for is: when the panel trusts that origin, and only then. Any other loopback page, another path of
 * the server, and a frame of another site inside the island stay untrusted. Android's own permission prompt
 * (`onAndroidPermissions`) is the activity's, as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandMediaTrustTest {
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val wall = "$base/wall-test/wall"
    private val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = wall)

    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val server = FakeHaServer()
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.islandServer.stop() } }
        opened.forEach { page ->
            runCatching {
                val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
                (f.get(page) as? HaDashboardClient)?.close()
            }
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    /** The wall view's island card's page host, and the island document it loaded. */
    private fun island(): Pair<dev.glassworks.engine.PageHost, String> {
        val fb = RecordingEngine()
        val engine = VitroEngine(
            fallback = fb, settings = { settings }, enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; activity.setContentView(it.view); idle() }
        page.load(wall)
        awaitMain("an island page") { fb.opens.any { it.background == Color.TRANSPARENT } && fb.pages.any { it.loads.isNotEmpty() } }
        val i = fb.opens.indexOfFirst { it.background == Color.TRANSPARENT }
        awaitMain("its document") { fb.pages[i].loads.isNotEmpty() }
        return fb.opens[i].host to fb.pages[i].loads.last()
    }

    @Test
    fun anIslandDocumentIsTrustedAsTheHomeAssistantItDrawsFor() {
        host.trust = { it.startsWith(base) }
        val (islandHost, url) = island()
        assertTrue("the island server's own document: $url", "/__vitro/island/" in url)
        assertTrue("trusted as Home Assistant's own page would be", islandHost.trusts(url))
    }

    @Test
    fun notWhenThePanelDoesntTrustThatHomeAssistant() {
        host.trust = { false }
        val (islandHost, url) = island()
        assertFalse(islandHost.trusts(url))
    }

    @Test
    fun noOtherLoopbackPageOrPathOrFrameIsTrusted() {
        host.trust = { it.startsWith(base) }
        val (islandHost, url) = island()
        val serverRoot = url.substringBefore("/__vitro/island/")
        val origin = url.substring(0, url.indexOf('/', "http://".length))
        // Another path of the island server (its icons, its proxy of HA), and its islands without the capability.
        assertFalse(islandHost.trusts("$serverRoot/__vitro/icon/mdi:home"))
        assertFalse(islandHost.trusts("$serverRoot/api/states"))
        assertFalse(islandHost.trusts("$origin/__vitro/island/${url.substringAfterLast('/')}"))
        // Another loopback port: another app's server.
        assertFalse(islandHost.trusts("http://127.0.0.1:1/__vitro/island/x"))
        // A frame of another site inside the island (a camera's own page).
        assertFalse(islandHost.trusts("http://cams.example:1984/webrtc.html"))
    }

    /**
     * Android's own permission (RECORD_AUDIO, which Gecko asks for before it grants a page the microphone) is the
     * activity's to ask: the island's host passes the request on, and the activity's answer back, whatever it is. An
     * island never answers for the activity.
     */
    @Test
    fun androidsPermissionPromptIsTheActivitys() {
        host.trust = { it.startsWith(base) }
        val (islandHost, _) = island()
        val asked = listOf("android.permission.RECORD_AUDIO")
        for (answer in listOf(true, false)) {
            host.androidPermissions.clear()
            host.androidAnswer = answer
            var got: Boolean? = null
            islandHost.onAndroidPermissions(asked) { got = it }
            assertEquals("asked of the activity", listOf(asked), host.androidPermissions.toList())
            assertEquals("the activity's answer", answer, got)
        }
    }
}
