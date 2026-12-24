/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.HaBrandPictures
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.panels.TargetPickerItems
import dev.glassworks.engine.vitro.panels.TargetPickerView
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TargetPickerBrandTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val main = shadowOf(Looper.getMainLooper())
    private val replies = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
    private val connections = mutableListOf<(Boolean) -> Unit>()
    private val requests = CopyOnWriteArrayList<String>()
    private val pending = VitroCardContext.pendingImageLoads.get()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            requests += if ("Authorization" in ex.requestHeaders) "unexpected authorization" else ex.requestURI.toString()
            slow?.await()
            if (ex.requestURI.path.contains("/absent/")) {
                ex.sendResponseHeaders(404, -1)
                ex.close()
                return@createContext
            }
            val png = android.util.Base64.decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==", 0,
            )
            ex.sendResponseHeaders(200, png.size.toLong())
            ex.responseBody.use { it.write(png) }
        }
        executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        start()
    }

    /** Home Assistant's pictures wait for this one. */
    @Volatile private var slow: CountDownLatch? = null

    @After
    fun stop() {
        slow?.countDown()
        activity.setContentView(View(activity))
        server.stop(0)
    }

    private fun context(dark: Boolean = false) = VitroCardContext(
        activity, "http://127.0.0.1:${server.address.port}", EntityStore(), ThemeResolver.resolve(ThemeCatalog(), dark),
        emptyList(), { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        watchConnection = { listener -> connections += listener; { connections -= listener } },
        callWs = { msg, done ->
            assertEquals("brands/access_token", msg.getString("type"))
            replies += done
        },
    )

    private fun open(
        dark: Boolean = false,
        domains: Map<String, String> = mapOf("sky" to "daylight", "other" to "unused"),
        extraDevice: Boolean = false,
    ): TargetPickerView {
        val ctx = context(dark)
        val devices = JSONObject("""{
            "a":{"id":"a","name":"Porch","primary_config_entry":"sky"},
            "b":{"id":"b","name":"Kitchen","primary_config_entry":"sky"},
            "c":{"id":"c","name":"Relay","config_entries":["other"]}
        }""")
        if (extraDevice) devices.getJSONObject("c").put("primary_config_entry", "other")
        val inputs = TargetPickerItems.Inputs(
            emptyMap(), JSONObject(), devices, JSONObject(), JSONObject(), JSONArray(),
            domains, { _, _ -> "Translated" },
        )
        val view = TargetPickerView(ctx, true, null, { inputs }, { _, _ -> }, {})
        activity.setContentView(view)
        main.idle()
        return view
    }

    private fun images(view: View): List<ImageView> = when (view) {
        is ImageView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { images(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun answer(view: View, expected: Int = 2) {
        replies.last()(true, JSONObject().put("token", "sun & sky"), null)
        main.idleFor(Duration.ofMillis(50))
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline && VitroCardContext.pendingImageLoads.get() > pending) {
            Thread.sleep(10)
            main.idle()
        }
        main.idle()
        assertEquals(expected, images(view).count { it.drawable != null })
    }

    /** Until [done], or five seconds. */
    private fun wait(done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline && !done()) {
            Thread.sleep(10)
            main.idle()
        }
    }

    /** #4163: many integrations' pictures stood before the next screen's in the image loader, also once they were closed. */
    @Test
    fun picturesWaitWithTheirListAndGoWithIt() {
        val many = (1..8).map { "made_up_$it" }
        fun pictures() = HaBrandPictures(context()) {}.also {
            it.start()
            replies.last()(true, JSONObject().put("token", "sky"), null)
            main.idle()
        }
        val gate = CountDownLatch(1).also { slow = it }
        val closed = pictures()
        many.forEach { closed.icon(it) }
        wait { requests.size == 2 }
        closed.close()
        gate.countDown()
        wait { VitroCardContext.pendingImageLoads.get() <= pending }
        assertEquals("the other six are never asked for", 2, requests.size)
        val kept = pictures()
        val images = many.map { kept.icon(it)!! }
        val again = kept.icon(many[7])!!
        wait { images.all { it.drawable != null } }
        assertTrue("each has its picture", images.all { it.drawable != null } && again.drawable != null)
        assertEquals("each asked for once", 8, requests.size)
        kept.close()
    }

    @Test
    fun onlyPrimaryIntegrationsLoadAndShareAnAnonymousThemeImage() {
        val light = open()
        assertEquals(1, replies.size)
        assertTrue(requests.isEmpty())
        answer(light)
        answer(open())
        answer(open(dark = true))
        assertEquals(listOf(
            "/api/brands/integration/daylight/icon.png?token=sun%20%26%20sky",
            "/api/brands/integration/daylight/dark_icon.png?token=sun%20%26%20sky",
        ), requests.toList())
    }

    @Test
    fun anOlderBackendGetsOnlyTheBoundedStartupRetries() {
        open()
        for ((i, delay) in listOf(500L, 1000L, 2000L, 5000L, 10000L, 15000L).withIndex()) {
            replies.last()(false, null, null)
            main.idleFor(Duration.ofMillis(delay - 1))
            assertEquals(i + 1, replies.size)
            main.idleFor(Duration.ofMillis(1))
            assertEquals(i + 2, replies.size)
        }
        replies.last()(false, null, null)
        main.idleFor(Duration.ofMinutes(31))
        assertEquals(7, replies.size)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun refreshStopsWhenThePickerClosesEvenWithAnAnswerInFlight() {
        val picker = open()
        answer(picker)
        main.idleFor(Duration.ofMinutes(30))
        assertEquals(2, replies.size)
        activity.setContentView(View(activity))
        replies.last()(true, JSONObject().put("token", "late"), null)
        main.idleFor(Duration.ofMinutes(31))
        assertEquals(2, replies.size)
        assertEquals(1, requests.size)
    }

    @Test
    fun missingIconsLeaveTheDeviceNamesInTheList() {
        val picker = open(domains = mapOf("sky" to "absent"))
        answer(picker, expected = 0)
        assertTrue(requests.isNotEmpty())
        assertEquals(setOf("Porch", "Kitchen", "Relay"),
            picker.shownRows.filterIsInstance<TargetPickerItems.Row.Item>().map { it.primary }.toSet())
    }

    @Test
    fun anInvalidDomainIsNeverUsedAsAPath() {
        val picker = open(domains = mapOf("sky" to "../other", "other" to "daylight"), extraDevice = true)
        answer(picker, expected = 1)
        assertEquals(listOf("/api/brands/integration/daylight/icon.png?token=sun%20%26%20sky"), requests.toList())
    }

    @Test
    fun aRefreshCanIntroduceTheFirstBrandWithoutStartingTwoLoaders() {
        val domains = mutableMapOf<String, String>()
        val picker = open(domains = domains)
        assertTrue(replies.isEmpty())
        domains["sky"] = "daylight"
        picker.type("Porch")
        picker.type("")
        assertEquals(1, replies.size)
        answer(picker)
    }

    @Test
    fun anEmptySuccessfulResultStartsTheHalfHourRefresh() {
        val picker = open()
        replies.single()(true, JSONObject().put("token", ""), null)
        main.idleFor(Duration.ofMinutes(29))
        assertEquals(1, replies.size)
        assertTrue(requests.isEmpty())
        main.idleFor(Duration.ofMinutes(1))
        assertEquals(2, replies.size)
        answer(picker)
    }

    @Test
    fun reconnectRestartsTheFetchAndDropsStaleAnswersAndTimers() {
        val picker = open()
        val old = replies.single()
        val connection = connections.single()
        connection(false)
        connection(true)
        main.idle()
        assertEquals(2, replies.size)
        old(true, JSONObject().put("token", "late"), null)
        replies.last()(false, null, null)
        main.idleFor(Duration.ofMillis(500))
        assertTrue(requests.isEmpty())
        assertEquals(3, replies.size)
        answer(picker)
        connection(false)
        main.idleFor(Duration.ofMinutes(31))
        assertEquals(3, replies.size)
        activity.setContentView(View(activity))
        assertTrue(connections.isEmpty())
        connection(true)
        main.idle()
        assertEquals(3, replies.size)
    }
}
