/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.PictureFallback
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.json.JSONObject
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
import org.robolectric.annotation.GraphicsMode
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * #1828's Lows ([PictureFallback]): a load a sign-in change cut off isn't a failure, so it isn't backed off, and one
 * that failed before the change isn't held against the new sign-in; a row whose
 * load never ran (hidden, then taken off screen) asks again when it's back; the Mushroom template card skips a picture
 * that failed as the row, the tile and the area card do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureFallbackLowsTest {
    /**
     * The picture loads on their way as this test starts: none of another class's, which [forget] lets end first. The
     * count is the whole JVM's, so one of theirs ending during this test would read as this test's own (#1916).
     */
    private var pendingBefore = 0
    private val requests = CopyOnWriteArrayList<String>()
    private val store = EntityStore()
    private val templates = HashMap<String, (String) -> Unit>()

    private val png: ByteArray by lazy {
        java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** The server's first answer waits for this ([holdFirstAnswer]), when a test holds it. */
    @Volatile private var heldFirst: java.util.concurrent.CountDownLatch? = null

    /**
     * The server holds its first answer until the latch is counted down: the load is still on its way when the test
     * changes the sign-in, as "a load a sign-in change cut off" means. Without it, a fast answer is drawn before the
     * change, nothing is cut off, and the picture is rightly not asked for again (#1916).
     */
    private fun holdFirstAnswer() = java.util.concurrent.CountDownLatch(1).also { heldFirst = it }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            requests += ex.requestURI.path
            // Until the test releases it (or its @After does): a timeout could let the answer land before the change.
            if (requests.size == 1) heldFirst?.await()
            ex.responseHeaders.add("Content-Type", "image/png")
            ex.sendResponseHeaders(200, png.size.toLong())
            ex.responseBody.use { it.write(png) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"

    @Before fun forget() {
        val until = System.currentTimeMillis() + 10_000
        while (VitroCardContext.pendingImageLoads.get() != 0 && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        pendingBefore = VitroCardContext.pendingImageLoads.get()
        PictureFallback.forgetForTests()
    }

    @After fun stop() {
        heldFirst?.countDown()
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        server.stop(0)
        PictureFallback.forgetForTests()
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = base, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, showToast = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { tpl, cb -> templates[tpl] = cb; { templates.remove(tpl) } },
    )

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * Until the server has had [n] requests for [path]: the load is on its way, its answer not yet delivered. A test
     * that checks a request was made waits on the request itself, not on [settle] (#1916).
     */
    private fun awaitRequests(path: String, n: Int, message: String? = null) {
        val until = System.currentTimeMillis() + 10_000
        while (requests.count { it == path } < n && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(message, n, requests.count { it == path })
    }

    private val canvas = Canvas(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))

    @Test fun aRowWhoseLoadASignInChangeCutOffAsksAgainAtOnce() {
        // VitroImageCache.clear (another sign-in) makes the load in flight deliver nothing: no failure, so no backoff.
        val owner = View(activity)
        activity.setContentView(owner)
        val badge = EntityRowSupport.RowBadgePicture(owner)
        val answer = holdFirstAnswer()
        badge.bind(ctx(), "/local/people/robin.png", isSquare = false)
        awaitRequests("/local/people/robin.png", 1)
        VitroImageCache.clear()
        answer.countDown()
        settle()
        badge.bind(ctx(), "/local/people/robin.png", isSquare = false)
        awaitRequests("/local/people/robin.png", 2, "asked again at once")
        settle()
        assertTrue("and drawn", badge.draw(canvas, 0, 0, 40))
    }

    @Test fun aTileWhoseLoadASignInChangeCutOffAsksAgainOnItsNextRender() {
        fun state(v: String) = EntityState("person.robin", v, mapOf("friendly_name" to "Robin", "entity_picture" to "/local/people/robin.png"))
        store.putLocal(state("home"))
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "person.robin", "show_entity_picture": true}""")))
        val answer = holdFirstAnswer()
        activity.setContentView(tile)
        shadowOf(Looper.getMainLooper()).idle()
        awaitRequests("/local/people/robin.png", 1)
        VitroImageCache.clear()
        answer.countDown()
        settle()
        store.putLocal(state("not_home"))
        shadowOf(Looper.getMainLooper()).idle()
        awaitRequests("/local/people/robin.png", 2, "asked again on the next render")
    }

    @Test fun aPictureThatFailedBeforeASignInChangeIsAskedForAgainAtOnce() {
        // #1838's review: a failure under the old sign-in (a 401 the new credentials answer) isn't held against the new
        // one, so the picture is fetched with them at once, not after the backoff.
        PictureFallback.failed("/local/people/robin.png")
        assertTrue("backed off under the sign-in it failed with", PictureFallback.skip("/local/people/robin.png"))
        VitroImageCache.clear()
        assertFalse("not under the next one", PictureFallback.skip("/local/people/robin.png"))
        val owner = View(activity)
        activity.setContentView(owner)
        val badge = EntityRowSupport.RowBadgePicture(owner)
        badge.bind(ctx(), "/local/people/robin.png", isSquare = false)
        settle()
        assertEquals("fetched with the new sign-in", 1, requests.count { it == "/local/people/robin.png" })
        // And a failure under the new sign-in is backed off as before.
        PictureFallback.failed("/local/people/robin.png")
        assertTrue(PictureFallback.skip("/local/people/robin.png"))
    }

    @Test fun aHiddenRowTakenOffScreenBeforeItShowedLoadsItsPictureWhenItsBack() {
        // HA's page loads no hidden card's images: the load waits for the row to show, and a row taken off screen first
        // never reports back. Shown again, it asks for its picture.
        val host = FrameLayout(activity)
        activity.setContentView(host)
        val owner = View(activity).apply { visibility = View.GONE }
        host.addView(owner)
        val badge = EntityRowSupport.RowBadgePicture(owner)
        badge.bind(ctx(), "/local/people/robin.png", isSquare = false)
        settle()
        host.removeView(owner)
        settle()
        assertEquals("never asked while hidden", 0, requests.size)
        owner.visibility = View.VISIBLE
        host.addView(owner)
        settle()
        assertEquals("asked once it's back", 1, requests.count { it == "/local/people/robin.png" })
        assertTrue("and drawn", badge.draw(canvas, 0, 0, 40))
    }

    @Test fun aTemplateCardSkipsAPictureThatFailedAsTheOtherCardsDo() {
        // Within the minute after a failure, the template card leaves the picture unfetched, as the row, tile and area do.
        PictureFallback.failed("/local/people/robin.png")
        val tile = TileCardView(ctx(), JSONObject(
            """{"type": "custom:mushroom-template-card", "icon": "mdi:account", "picture": "{{ states('sensor.who') }}"}""",
        ).let { CardConfig(it.getString("type"), it) })
        activity.setContentView(tile)
        settle()
        val push = templates.entries.single { "sensor.who" in it.key }.value
        repeat(3) {
            push("/local/people/robin.png")
            settle()
        }
        assertEquals("never fetched", 0, requests.size)
    }
}
