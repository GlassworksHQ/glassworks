/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookDetailDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.io.File
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * An opened logbook entry in a wide window (a dialog) and a narrow one (a sheet), for a PR's screenshots: a light an
 * automation turned on, which a motion sensor set off. Only with `-PvitroMockupDir=<dir>`
 * (`./gradlew :engine-vitro:testDebugUnitTest --tests '*LogbookDetailMockups*' -PvitroMockupDir=<dir>`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogbookDetailMockups {
    private val dir: String? = System.getProperty("vitro.mockupDir")
    private val store = EntityStore()

    private val motion = JSONObject().put("when", NOW_S - 4860).put("entity_id", "binary_sensor.motion").put("state", "on")
    private val run = JSONObject().put("when", NOW_S - 4800).put("entity_id", "automation.good_night").put("domain", "automation")
        .put("name", "Good night").put("message", "triggered by state of binary_sensor.motion").put("source", "state of binary_sensor.motion").put("context_id", "ctx1")
    private val light = JSONObject().put("when", NOW_S - 4800).put("entity_id", "light.lounge").put("state", "on").put("context_id", "ctx1")
        .put("context_event_type", "automation_triggered").put("context_domain", "automation").put("context_name", "Good night")
        .put("context_entity_id", "automation.good_night").put("context_source", "state of binary_sensor.motion")

    private val zone = TimeZone.getDefault()

    @Before fun setUp() = TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))

    @After fun tearDown() {
        TimeZone.setDefault(zone)
        HaDisplay.reset()
    }

    private fun ws(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) = when (msg.getString("type")) {
        "logbook/get_events" -> done(true, if (msg.has("context_id")) JSONArray().put(run).put(light) else JSONArray().put(motion), null)
        "history/history_during_period" -> done(true, JSONObject().put("light.lounge", JSONArray().put(JSONObject().put("s", "off").put("lu", 1.0))), null)
        "trace/contexts" -> done(true, JSONObject().put("ctx1", JSONObject().put("domain", "automation").put("item_id", "17").put("run_id", "r1")), null)
        else -> Unit
    }

    private fun draw(name: String, dark: Boolean, width: Int, height: Int) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        MdiIcons.init(activity)
        MdiIcons.catalogSize()
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"hall","name":"Hall"},{"area_id":"lounge","name":"Lounge"}]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"binary_sensor.motion","ai":"hall","en":"Hall motion"},{"ei":"light.lounge","ai":"lounge","en":"Ceiling"}]}"""))
        listOf(
            EntityState("automation.good_night", "on", mapOf("friendly_name" to "Good night")),
            EntityState("binary_sensor.motion", "on", mapOf("friendly_name" to "Hall motion", "device_class" to "motion")),
            EntityState("light.lounge", "on", mapOf("friendly_name" to "Ceiling", "supported_color_modes" to JSONArray().put("onoff"), "color_mode" to "onoff")),
        ).forEach(store::putLocal)
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), dark),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, haUser = { JSONObject().put("is_admin", true) },
            callWs = ::ws, now = { NOW_S * 1000L },
        )
        val entry = LogbookCardView.parseInOrder(JSONArray().put(light)).single()
        val dialog = LogbookDetailDialog(ctx, entry, HaLogbook.Users.NONE)
        dialog.show()
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        val view = dialog.view!!
        repeat(2) {
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            ShadowLooper.idleMainLooper()
        }
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(if (dark) 0xFF111111.toInt() else 0xFFFAFAFA.toInt())
        view.draw(canvas)
        File(dir!!).mkdirs()
        File(dir, "$name-${if (dark) "dark" else "light"}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        dialog.close()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun wide() {
        assumeTrue("only with -PvitroMockupDir", dir != null)
        draw("logbook-detail-wide", dark = true, width = 1280, height = 800)
        draw("logbook-detail-wide", dark = false, width = 1280, height = 800)
    }

    @Test
    @Config(qualifiers = "w480dp-h800dp-port-mdpi")
    fun narrow() {
        assumeTrue("only with -PvitroMockupDir", dir != null)
        draw("logbook-detail-narrow", dark = true, width = 480, height = 800)
        draw("logbook-detail-narrow", dark = false, width = 480, height = 800)
    }

    private companion object {
        /** The parity harness's fixed instant. */
        const val NOW_S = 1_794_499_680L
    }
}
