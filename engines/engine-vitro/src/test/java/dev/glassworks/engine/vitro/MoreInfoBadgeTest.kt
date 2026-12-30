/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.MoreInfoBadge
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.json.JSONArray
import dev.glassworks.engine.vitro.data.HaDisplay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import com.sun.net.httpserver.HttpServer

/** The picture in a More Info row's badge (`state-badge.ts` in `state-info.ts`, frontend 20261125.5, #3699). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h1280dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoBadgeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    /** Pictures come once it's at zero. */
    @Volatile private var answers = java.util.concurrent.CountDownLatch(0)
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val server = HttpServer.create(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)

    /** A red picture for any path but `/missing`. */
    @Before fun start() {
        val red = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        server.createContext("/") { x ->
            asked += x.requestURI.toString()
            answers.await(10, TimeUnit.SECONDS)
            if (x.requestURI.path == "/missing") x.sendResponseHeaders(404, -1) else { x.sendResponseHeaders(200, red.size.toLong()); x.responseBody.write(red) }
            x.close()
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun badge(id: String, version: String = "2026.12.0", vararg attrs: Pair<String, Any?>): MoreInfoBadge {
        val store = EntityStore().apply { putLocal(EntityState(id, "20", mapOf("friendly_name" to "It") + attrs)) }
        val ctx = VitroCardContext(
            context = activity, haBase = "http://127.0.0.1:${server.address.port}", store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { "t" }, haConfig = { JSONObject().put("version", version) }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(id)
        ShadowLooper.idleMainLooper()
        return all(sheet).filterIsInstance<MoreInfoBadge>().single()
    }

    private fun until(done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done() && System.nanoTime() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
    }

    /** Waits for [path] to be asked for, and until the badge shows it: a busy machine takes its time (#4450). */
    private fun MoreInfoBadge.settle(path: String) {
        asks(path)
        until { !icon() }
        assertTrue("$path is shown", !icon())
    }

    private fun asks(path: String) {
        until { asked.any { it.startsWith(path) } }
        assertTrue("$path in $asked", asked.any { it.startsWith(path) })
    }

    private fun View.pixel(x: Int, y: Int): Int = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }.getPixel(x, y)
    private fun MoreInfoBadge.icon() = all(this).filterIsInstance<MdiIconView>().single().visibility == View.VISIBLE

    @Test fun januaryUpdateUsesTheRegistryIconAheadOfItsPictureOnlyWhenSet() {
        val entry = JSONObject().put("ei", "update.radio").put("ic", "mdi:antenna")
        try {
            HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(entry)))
            badge("update.radio", "2026.12.0", "entity_picture" to "/dec.png").apply {
                settle("/dec.png")
                moreInfoPicture("update-december")
            }
            val jan = badge("update.radio", "2027.1.0", "icon" to "mdi:home", "entity_picture" to "/jan.png")
            assertEquals("mdi:antenna", all(jan).filterIsInstance<MdiIconView>().single().icon)
            assertTrue(jan.icon())
            jan.moreInfoPicture("update-january")
            badge("update.other", "2027.1.0", "entity_picture" to "/plain.png").settle("/plain.png")
            assertTrue(asked.none { it.startsWith("/jan.png") })
        } finally {
            HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()))
        }
    }

    @Test fun thePictureTakesTheIconsPlaceInTheThemesCorners() {
        answers = java.util.concurrent.CountDownLatch(1)
        val b = badge("sensor.a", "2026.12.0", "entity_picture" to "/a.png", "entity_picture_local" to "/local-a.png")
        assertTrue("the icon until it comes", b.icon())
        answers.countDown()
        b.settle("/local-a.png")
        assertTrue("the local one first", asked.none { it.startsWith("/a.png") })
        assertEquals(Color.RED, b.pixel(20, 20))
        // 12 px corners: (1, 1) is outside, (6, 6) inside.
        assertEquals(0, b.pixel(1, 1))
        assertEquals(Color.RED, b.pixel(6, 6))
    }

    @Test fun aWarmBadgeFollowsTheReleaseWhenConfigArrivesWithoutAnotherStateChange() {
        val config = JSONObject()
        val watchers = mutableSetOf<(JSONObject) -> Unit>()
        var reads = 0
        val ctx = VitroCardContext(
            context = activity, haBase = "http://127.0.0.1:${server.address.port}", store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { "t" },
            haConfig = { reads++; config }, watchConfig = { callback -> watchers += callback; { watchers -= callback } },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
        val state = EntityState("person.robin", "home", mapOf("entity_picture" to "/warm.png"))
        val badge = MoreInfoBadge(ctx, "person.robin")
        badge.bind(state)
        val root = android.widget.FrameLayout(activity)
        root.addView(badge, 40, 40)
        activity.setContentView(root)
        badge.settle("/warm.png")
        assertEquals("unknown release", Color.RED, badge.pixel(4, 4))
        config.put("version", "2026.10.4")
        watchers.toList().forEach { it(config) }
        ShadowLooper.idleMainLooper()
        assertEquals("an older HA draws a circle", 0, badge.pixel(4, 4))
        val before = reads
        repeat(5) { badge.bind(state) }
        assertEquals("state updates reuse the corners", before, reads)
        root.removeView(badge)
        assertTrue(watchers.isEmpty())
        config.put("version", "2026.12.0")
        root.addView(badge)
        ShadowLooper.idleMainLooper()
        assertEquals("the release changed while detached", Color.RED, badge.pixel(4, 4))
        assertEquals(1, asked.count { it == "/warm.png" })
        assertEquals(1, watchers.size)
        badge.bind(null)
        assertTrue(watchers.isEmpty())
    }

    @Test fun itsShapeIsTheDomainsAndTheReleases() {
        val update = badge("update.b", "2026.12.0", "entity_picture" to "/b.png", "supported_features" to 0)
        update.settle("/b.png")
        assertEquals("square", Color.RED, update.pixel(0, 0))
        val old = badge("sensor.c", "2026.10.4", "entity_picture" to "/c.png")
        old.settle("/c.png")
        assertEquals("a circle", 0, old.pixel(4, 4))
        assertEquals(Color.RED, old.pixel(8, 8))
    }

    @Test fun aNumbersRowHasItToo() {
        val b = badge("number.d", "2026.12.0", "entity_picture" to "/d.png", "min" to 0, "max" to 100, "mode" to "slider")
        b.settle("/d.png")
        assertEquals(Color.RED, b.pixel(20, 20))
    }

    @Test fun aPictureThatDoesntComeLeavesTheIcon() {
        val b = badge("sensor.e", "2026.12.0", "entity_picture" to "/missing")
        asks("/missing")
        // Nothing tells when it won't come: a moment more, and the icon is still there.
        repeat(30) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        assertTrue(b.icon())
        assertEquals(0, b.pixel(2, 20))
    }
}
