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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TargetPickerBrandTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val main = shadowOf(Looper.getMainLooper())
    private val replies = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
    private val requests = CopyOnWriteArrayList<String>()
    private val pending = VitroCardContext.pendingImageLoads.get()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            requests += if ("Authorization" in ex.requestHeaders) "unexpected authorization" else ex.requestURI.toString()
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
        start()
    }

    @After
    fun stop() {
        activity.setContentView(View(activity))
        server.stop(0)
    }

    private fun open(dark: Boolean = false, domain: String = "daylight"): TargetPickerView {
        val ctx = VitroCardContext(
            activity, "http://127.0.0.1:${server.address.port}", EntityStore(), ThemeResolver.resolve(ThemeCatalog(), dark),
            emptyList(), { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            callWs = { msg, done ->
                assertEquals("brands/access_token", msg.getString("type"))
                replies += done
            },
        )
        val devices = JSONObject("""{
            "a":{"id":"a","name":"Porch","primary_config_entry":"sky"},
            "b":{"id":"b","name":"Kitchen","primary_config_entry":"sky"},
            "c":{"id":"c","name":"Relay","config_entries":["other"]}
        }""")
        val inputs = TargetPickerItems.Inputs(
            emptyMap(), JSONObject(), devices, JSONObject(), JSONObject(), JSONArray(),
            mapOf("sky" to domain, "other" to "unused"), { _, _ -> "Translated" },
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
        main.idleFor(Duration.ofMinutes(1))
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
        val picker = open(domain = "absent")
        answer(picker, expected = 0)
        assertTrue(requests.isNotEmpty())
        assertEquals(setOf("Porch", "Kitchen", "Relay"),
            picker.shownRows.filterIsInstance<TargetPickerItems.Row.Item>().map { it.primary }.toSet())
    }

    @Test
    fun anInvalidDomainIsNeverUsedAsAPath() {
        open(domain = "../other")
        assertTrue(replies.isEmpty())
    }
}
