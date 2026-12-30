/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.cardsAhead
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** A made-up tablet dashboard: a home that links to subviews in Home Assistant's default layout, each with a theme and a way back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreparedTabletTest {
    @After fun done() = VitroClock.reset()

    private fun tile(entity: String, extra: String = "") = """{"type":"tile","entity":"$entity"$extra}"""
    private fun inline(feature: String) = ""","features_position":"inline","features":[{"type":"$feature"}]"""
    private fun section(cards: List<String>) = """{"type":"grid","cards":[${cards.joinToString()}]}"""
    private fun heading(text: String, badges: String = "") = """{"type":"heading","heading":"$text","badges":[$badges],"grid_options":{"columns":"full"}}"""
    private val ifHome = ""","visibility":[{"condition":"state","entity":"input_boolean.guests","state":"on"}]"""

    private fun view(path: String, vararg sections: String) =
        """{"path":"$path","title":"$path","type":"sections","subview":true,"theme":"Evening","back_path":"/lovelace/home","max_columns":4,"sections":[${sections.joinToString()}]}"""

    private val controls = view(
        "controls",
        section(listOf(heading("Controls")) + (1..9).map { tile("light.lamp_$it", inline("light-brightness")) }),
        section(
            (1..5).map { tile("select.mode_$it", inline("select-options")) } + (1..4).map { tile("number.level_$it", inline("numeric-input")) } +
                (1..3).map { """{"type":"custom:mushroom-entity-card","entity":"sensor.reading_$it"}""" },
        ),
    )

    private val camera = view(
        "camera",
        section(listOf("""{"type":"picture-entity","entity":"camera.porch"$ifHome}""")),
        section(listOf(tile("lock.porch"), tile("light.porch"), tile("binary_sensor.porch"), """{"type":"alarm-panel","entity":"alarm_control_panel.house"}""")),
    )

    private val rooms = (1..5).map { room ->
        val badges = """{"type":"entity","entity":"sensor.temp_$room"},{"type":"entity","entity":"sensor.humidity_$room"}"""
        val tiles = listOf(
            tile("light.room_$room", ""","features":[{"type":"light-brightness"}]"""), tile("cover.room_$room", ""","features":[{"type":"cover-open-close"}]"""),
            tile("fan.room_$room", ""","features":[{"type":"fan-speed"}]"""), tile("switch.room_$room", ""","features":[{"type":"toggle"}]"""),
        )
        section(listOf(heading("Room $room", badges)) + tiles + if (room == 1) listOf(tile("light.extra", ifHome)) else emptyList())
    }.joinToString().let { view("rooms", it) }

    private val shopping = view("shopping", section(listOf(heading("Shopping"), """{"type":"todo-list","entity":"todo.groceries"}""")))

    private val media = view(
        "media",
        section(listOf(heading("Media")) + (1..3).map { n ->
            """{"type":"custom:stack-in-card","card_mod":{"style":"ha-card { border-radius: 24px; }"},"cards":[
                {"type":"custom:mushroom-template-card","primary":"Speaker $n","secondary":"{{ states('media_player.speaker_$n') }}","icon":"mdi:speaker","card_mod":{"style":"ha-card { background: none; }"}},
                {"type":"custom:mushroom-chips-card","chips":[{"type":"template","content":"{{ states('sensor.volume_$n') }}","icon":"mdi:volume-high"},{"type":"template","icon":"mdi:play"}]}]}"""
        }),
    )

    private fun store() = EntityStore().also { store ->
        fun put(id: String, state: String, attributes: Map<String, Any?> = emptyMap()) =
            store.putLocal(EntityState(id, state, attributes + ("friendly_name" to id.substringAfter('.').replace('_', ' ')), 1_800_000_000.0, 1_800_000_000.0))
        val dimmable = mapOf("supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 120)
        for (i in 1..9) put("light.lamp_$i", if (i % 2 == 0) "on" else "off", dimmable)
        for (i in 1..5) {
            put("select.mode_$i", "Auto", mapOf("options" to listOf("Auto", "Quiet", "Boost")))
            put("light.room_$i", "on", dimmable)
            put("cover.room_$i", "open", mapOf("supported_features" to 15, "current_position" to 60))
            put("fan.room_$i", "on", mapOf("supported_features" to 49, "percentage" to 66, "percentage_step" to 33.3))
            put("switch.room_$i", "off")
            put("sensor.temp_$i", "2$i.5", mapOf("unit_of_measurement" to "°C", "device_class" to "temperature"))
            put("sensor.humidity_$i", "4$i", mapOf("unit_of_measurement" to "%", "device_class" to "humidity"))
        }
        for (i in 1..4) put("number.level_$i", "$i", mapOf("min" to 0, "max" to 10, "step" to 1, "mode" to "slider"))
        for (i in 1..3) {
            put("sensor.reading_$i", "${i * 7}", mapOf("unit_of_measurement" to "W"))
            put("media_player.speaker_$i", "idle")
            put("sensor.volume_$i", "30")
        }
        put("input_boolean.guests", "on")
        put("light.extra", "off")
        put("light.porch", "off")
        put("lock.porch", "locked")
        put("binary_sensor.porch", "off", mapOf("device_class" to "door"))
        put("camera.porch", "idle", mapOf("supported_features" to 0))
        put("alarm_control_panel.house", "disarmed", mapOf("supported_features" to 3, "code_arm_required" to false))
        put("todo.groceries", "4", mapOf("supported_features" to 15))
    }

    private inner class Tablet(warm: Boolean, totalMb: Long = 4_096L) {
        private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val asked = ArrayList<String>()
        val store = store()
        val owner = VitroView(activity, store, Color.BLACK)

        private fun ask(what: String): () -> Unit {
            asked += what
            return {}
        }

        init {
            owner.haOrigin = { FakeHaServer.BASE }
            owner.resourcesList = emptyList()
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, totalMb shl 20, false) }
            owner.onWebView = { view, decision -> error("${view.path} goes to the web view: ${decision.reason}") }
            owner.useTestSession(VitroSession(
                haBase = "http://127.0.0.1:9", store = store, accessToken = { null }, haConfig = { JSONObject().put("version", "2026.12.3") },
                callService = { d, s, _, _ -> asked += "$d.$s" }, callWs = { m, _ -> asked += m.optString("type") }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> asked += "history" }, subscribeTemplate = { _, _ -> ask("template") }, subscribeWs = { m, _, _ -> ask(m.optString("type")) },
            ))
            owner.setThemes(ThemeCatalog(themes = mapOf("Evening" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#c05621", "ha-card-border-radius" to "18px")))))
            activity.setContentView(owner, FrameLayout.LayoutParams(1280, 800))
            layout()
            // Four links, and a fifth page nothing links to.
            val links = listOf("controls", "camera", "rooms", "media").map { tile("light.porch", ""","tap_action":{"action":"navigate","navigation_path":"/lovelace/$it"}""") }
            val home = """{"path":"home","type":"sections","sections":[${section(links)}]}"""
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$home,$controls,$camera,$rooms,$media,$shopping]}""")), "home")
            if (!warm) owner.idlePreparer.stop()
        }

        fun layout() {
            owner.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, 1280, 800)
        }

        fun index(path: String) = owner.dashboard!!.views.indexOfFirst { it.path == path }

        fun frame(): Bitmap {
            layout()
            owner.viewTreeObserver.dispatchOnPreDraw()
            return Bitmap.createBitmap(1280, 800, Bitmap.Config.ARGB_8888).also { owner.draw(Canvas(it)) }
        }

        fun look(path: String): List<String> {
            val out = ArrayList<String>()
            fun walk(v: View, x: Int, y: Int) {
                if (v.visibility != View.VISIBLE) return
                val at = Rect(x + v.left, y + v.top, x + v.right, y + v.bottom).toShortString()
                if (v is CardSurface) out += "card $at"
                if (v is TextView && !v.text.isNullOrEmpty()) out += "$at ${v.text}"
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), x + v.left - v.scrollX, y + v.top - v.scrollY)
            }
            walk(owner.viewCache.getValue(index(path)), 0, 0)
            return out
        }
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    /** The types that wait for [path] to open. */
    private fun Tablet.waiting(path: String): List<String> {
        val view = owner.dashboard!!.views[index(path)]
        val ahead = owner.cardsAhead(view)
        return view.sections.flatMap { it.cards }.filter { it !in ahead }.map { it.type }
    }

    private fun opensAsAFreshOne(path: String, waits: List<String>) {
        VitroClock.freeze(1_800_000_600_000L)
        val warm = Tablet(warm = true)
        warm.asked.clear()
        idle(20_000)
        if (warm.index(path) !in warm.owner.viewCache.preparedViews) {
            // The fifth page: its turn comes as one of the four has been opened.
            warm.owner.navigateToView("controls")
            idle(1_000)
            warm.owner.navigateToView("home")
            warm.asked.clear()
            idle(20_000)
        }
        assertEquals(waits, warm.waiting(path))
        assertTrue("$path is prepared", warm.index(path) in warm.owner.viewCache.preparedViews && warm.index(path) !in warm.owner.viewCache.unfinished)
        assertEquals("nothing is asked meanwhile", emptyList<String>(), warm.asked)
        val tree = warm.owner.viewCache[warm.index(path)]
        warm.owner.navigateToView(path)
        val first = warm.frame()
        val firstLook = warm.look(path)
        assertSame(tree, warm.owner.viewCache[warm.index(path)])

        val fresh = Tablet(warm = false)
        fresh.owner.navigateToView(path)
        val expected = fresh.frame()
        assertEquals(fresh.look(path), firstLook)
        assertTrue("$path: the first frame", expected.sameAs(first))
        idle(1_000)
        assertTrue("$path: once all is in", fresh.frame().sameAs(warm.frame()))
        assertEquals(fresh.look(path), warm.look(path))
        assertNull(warm.owner.viewCache.unfinished[warm.index(path)])
    }

    @Test fun controlsAreReadyWhole() = opensAsAFreshOne("controls", emptyList())
    @Test fun theCameraWaitsAndTheRestIsReady() = opensAsAFreshOne("camera", listOf("picture-entity"))
    @Test fun roomsAreReadyWhole() = opensAsAFreshOne("rooms", emptyList())
    @Test fun shoppingIsReadyWhole() = opensAsAFreshOne("shopping", emptyList())
    @Test fun mediaStacksAreReadyWhole() = opensAsAFreshOne("media", emptyList())

    /** What the limits leave of the four links today. */
    @Test fun howManyOfTheFourLinksAreReady() {
        for ((total, expected) in listOf(1_024L to 2, 2_048L to 3, 4_096L to 4)) {
            val tablet = Tablet(warm = true, totalMb = total)
            idle(20_000)
            val bytes = tablet.owner.viewCache.preparedViews.associate { tablet.owner.dashboard!!.views[it].path to tablet.owner.idlePreparer.estimateTreeBytes(it) / 1_048_576.0 }
            println("$total MB: $bytes")
            assertEquals("$total MB", expected, tablet.owner.viewCache.preparedViews.size)
        }
    }
}
