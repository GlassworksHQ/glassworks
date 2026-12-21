/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AreaCameraTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val main = shadowOf(Looper.getMainLooper())
    private val store = EntityStore()
    private val requests = CopyOnWriteArrayList<String>()
    private val streams = mutableListOf<LiveCameraFeedTest.FakeStream>()
    private val server = HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
        val png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==", 0,
        )
        createContext("/") { ex ->
            requests += ex.requestURI.path
            ex.sendResponseHeaders(200, png.size.toLong())
            ex.responseBody.use { it.write(png) }
        }
        start()
    }
    private val pending = VitroCardContext.pendingImageLoads.get()

    @After
    fun close() {
        activity.setContentView(View(activity))
        server.stop(0)
        HaDisplay.reset()
    }

    private fun camera(state: String, path: String = "/porch") {
        store.putLocal(EntityState("camera.porch", state, mapOf("entity_picture" to path)))
        main.idle()
    }

    private fun show(options: String): AreaCardView {
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"garden","name":"Garden","icon":"mdi:flower"}]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"camera.porch","ai":"garden"}]}"""))
        camera("idle")
        val factory = object : CameraStreamFactory {
            override fun create(entityId: String, kind: CameraStreamKind) =
                LiveCameraFeedTest.FakeStream(kind, activity).also { streams += it }
        }
        val ctx = VitroCardContext(
            context = activity, haBase = "http://localhost:${server.address.port}", store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            cameraPlayers = CameraPlayers(mapOf(CameraStreamKind.MJPEG to factory)),
        )
        val card = AreaCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"area","area":"garden",$options}""")))
        activity.setContentView(card, FrameLayout.LayoutParams(300, 250))
        showWindow(activity.window.decorView)
        main.idle()
        settle()
        return card
    }

    private fun settle() {
        awaitCondition("camera snapshots delivered", tick = { main.idle() }) {
            VitroCardContext.pendingImageLoads.get() == pending
        }
    }

    private fun advance(ms: Long) {
        main.idleFor(Duration.ofMillis(ms))
        settle()
    }

    @Test
    fun snapshotsEveryTenSecondsReadTheCurrentPictureWithoutOpeningAStream() {
        show(""""display_type":"camera","camera_view":"auto"""")
        assertEquals(listOf("/porch"), requests.toList())
        // Initial layout consumes part of the first interval. Resume on a known looper tick.
        hideWindow(activity.window.decorView)
        requests.clear()
        showWindow(activity.window.decorView)
        settle()
        advance(9_999)
        assertEquals(1, requests.size)
        advance(1)
        assertEquals(listOf("/porch", "/porch"), requests.toList())
        camera("idle", "/replacement")
        advance(10_000)
        assertEquals("/replacement", requests.last())
        assertTrue(streams.isEmpty())
    }

    @Test
    fun legacyCameraPausesOffScreenAndWhileThePanelIsHidden() {
        val card = show(""""show_camera":true""")
        assertEquals(1, requests.size)
        card.setViewHidden(true)
        advance(20_000)
        assertEquals(1, requests.size)
        card.setViewHidden(false)
        settle()
        assertEquals(2, requests.size)
        card.translationY = -1000f
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(card.viewTreeObserver, "dispatchOnScrollChanged")
        advance(20_000)
        assertEquals(2, requests.size)
        card.translationY = 0f
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(card.viewTreeObserver, "dispatchOnScrollChanged")
        settle()
        assertEquals(3, requests.size)
        activity.setContentView(View(activity))
        advance(20_000)
        assertEquals(3, requests.size)
    }

    @Test
    fun anUnavailableCameraResumesWithItsNewPicture() {
        show(""""display_type":"camera"""")
        camera("unavailable")
        advance(20_000)
        assertEquals(1, requests.size)
        camera("idle", "/back")
        settle()
        assertEquals(listOf("/porch", "/back"), requests.toList())
    }

    @Test
    fun liveUsesTheCameraPlayerAndReleasesItOnDetach() {
        show(""""show_camera":true,"camera_view":"live"""")
        val stream = streams.single()
        assertTrue("start" in stream.calls)
        hideWindow(activity.window.decorView)
        assertTrue("active false" in stream.calls)
        activity.setContentView(View(activity))
        assertTrue(stream.closed)
    }
}
