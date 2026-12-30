/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.BadgePill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.useTestSession
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** A view's badges are compared as its cards are, each as a slot after them (#2225): what Vitro lists, and what the report says of a difference. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceBadgesReportTest {
    private val store = EntityStore()

    private fun view(config: String, setup: (VitroView) -> Unit = {}): VitroView {
        for (id in listOf("light.a", "light.b", "light.c")) store.putLocal(EntityState(id, "on", mapOf("friendly_name" to id)))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val vv = VitroView(activity, store, Color.BLACK).apply { holdFirstBuildForStatesMs = 0; useTestSession() }.also(setup)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$config]}""")), null)
        activity.setContentView(vv)
        repeat(2) {
            ShadowLooper.idleMainLooper()
            vv.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 960, 480)
        }
        return vv
    }

    private val tiles = """{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}"""
    private val views = mapOf(
        "sections" to """"type": "sections", "sections": [{"type": "grid", "cards": [$tiles]}]""",
        "masonry" to """"cards": [$tiles]""",
    )

    private fun kinds(vv: VitroView) = VitroDump.slots(vv).map { (v, _) -> if (v is BadgePill) "badge" else "card" }

    @Test
    fun aViewsBadgesComeAfterItsCardsWhichKeepTheirNumbers() {
        for ((type, view) in views) {
            assertEquals(type, listOf("card", "card"), kinds(view("{$view}")))
            assertEquals(type, listOf("card", "card", "badge", "badge"), kinds(view("""{$view, "badges": ["light.a", "light.c"]}""")))
        }
    }

    @Test
    fun aBadgeItsConditionsHideIsNotListed() {
        val hidden = """{"type": "entity", "entity": "light.c", "visibility": [{"condition": "state", "entity": "light.a", "state": "off"}]}"""
        for ((type, view) in views) assertEquals(type, listOf("card", "card", "badge"), kinds(view("""{$view, "badges": [$hidden, "light.b"]}""")))
    }

    private fun assertCorners(themed: String?, want: Double) {
        val theme = ThemeCatalog.ThemeDefinition(themed?.let { mapOf("ha-badge-border-radius" to it) }.orEmpty())
        val vv = view("""{${views["sections"]}, "badges": ["light.a"]}""") { it.setThemes(ThemeCatalog("mine", themes = mapOf("mine" to theme))) }
        val slots = VitroDump.dump(vv, density = vv.resources.displayMetrics.density).getJSONArray("slots")
        assertEquals("a card says none", null, slots.getJSONObject(0).opt("corners"))
        val got = slots.getJSONObject(slots.length() - 1).getJSONArray("corners")
        // A badge is a whole number of px high: half of it is off 18 by less than one of them.
        assertEquals("$themed: four", 4, got.length())
        for (i in 0 until 4) assertEquals("$themed at ${vv.resources.displayMetrics.density}", want, got.getDouble(i), 0.4)
    }

    private fun assertCorners() {
        for (pill in listOf(null, "999px", "1px 2px 3px 4px")) assertCorners(pill, 18.0)
        assertCorners("6px", 6.0)
    }

    /** In CSS px whatever the panel's density, and cut down to the badge as CSS does. Four different ones Vitro draws as a pill. */
    @Test fun aBadgeSaysTheCornersItDraws() = assertCorners()
    @Test @Config(qualifiers = "w640dp-h360dp-land-hdpi") fun alsoAtOneAndAHalf() = assertCorners()
    @Test @Config(qualifiers = "w600dp-h960dp-port-tvdpi") fun alsoAtOneAndAThird() = assertCorners()
    @Test @Config(qualifiers = "w411dp-h891dp-port-420dpi") fun alsoAtAPhones() = assertCorners()

    // Like a badge, a panel stack needs its corners measured even when the pictures alone would pass (#4541).
    private fun panelStack() {
        store.putLocal(EntityState("climate.a", "heat", mapOf("temperature" to 20, "current_temperature" to 19,
            "min_temp" to 7, "max_temp" to 35, "hvac_modes" to listOf("heat", "off"), "supported_features" to 1)))
        val two = """{"type":"entities","entities":["light.a"]},{"type":"thermostat","entity":"climate.a"}"""
        val vv = view("""{"type":"panel","cards":[{"type":"horizontal-stack","cards":[$two]}]}""")
        val bitmap = Bitmap.createBitmap(vv.width, vv.height, Bitmap.Config.ARGB_8888)
        fun corners(): List<Double> {
            vv.draw(Canvas(bitmap))
            val slots = VitroDump.dump(vv, vv.resources.displayMetrics.density).getJSONArray("slots")
            assertEquals(1, slots.length())
            return requireNotNull(CssRect.cornersOf(slots.getJSONObject(0))) { "Missing panel corners in $slots" }
        }
        val round = corners()
        assertEquals(8, round.size)
        round.forEach { assertEquals(12.0, it, 0.01) }
        val second = VitroDump.all(vv).filterIsInstance<CardSurface>().toList()[1]
        (second.background as android.graphics.drawable.GradientDrawable).cornerRadius = 0f
        val square = corners()
        bitmap.recycle()
        assertEquals(round.take(4) + List(4) { 0.0 }, square)
        assertEquals("match", report(emptyList(), emptyList(), round to round).first)
        assertEquals("regression" to """["size Δ12.0 px"]""", report(emptyList(), emptyList(), round to square))
        assertTrue("one child missing", CssRect.cornersOnOneSide(listOf(round), listOf(round.take(4))) != null)
    }

    @Test fun aSquareSecondCardFails() = panelStack()
    @Test @Config(qualifiers = "tvdpi") fun stackAtOneAndAThird() = panelStack()
    @Test @Config(qualifiers = "hdpi") fun stackAtOneAndAHalf() = panelStack()
    @Test @Config(qualifiers = "xhdpi") fun stackAtTwo() = panelStack()
    @Test @Config(qualifiers = "420dpi") fun stackAt420dpi() = panelStack()

    private data class Badge(val x: Int, val corners: List<Double>, val says: Boolean = true)
    private fun badge(x: Int, corner: Double = 18.0) = Badge(x, List(4) { corner })

    /** One side of a made-up screen: a card, and badges as (left, corners). */
    private fun side(dir: File, name: String, badges: List<Badge>, stack: List<Double>?) {
        val bmp = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        // A card's color on the page's, in Home Assistant's dark theme: the picture alone doesn't show a corner.
        val canvas = Canvas(bmp).apply { drawColor(0xff111111.toInt()) }
        val paint = Paint().apply { color = 0xff1c1c1c.toInt() }
        canvas.drawRect(20f, 100f, 260f, 156f, paint)
        val slots = JSONArray()
        fun slot(x: Int, y: Int, w: Int, h: Int, type: String, section: Int) = JSONObject().put("x", x).put("y", y).put("w", w).put("h", h)
            .put("type", type).put("section", section).put("island", false).put("islandIds", JSONArray())
        slots.put(if (stack == null) slot(20, 100, 240, 56, "card", 0)
            else slot(20, 100, 240, 56, "hui-horizontal-stack-card", -1).put("corners", JSONArray(stack)))
        for ((x, corners, says) in badges) {
            canvas.drawPath(Path().apply { addRoundRect(x.toFloat(), 20f, x + 80f, 56f, FloatArray(8) { corners[it / 2].toFloat() }, Path.Direction.CW) }, paint)
            slots.put(slot(x, 20, 80, 36, "badge", -1).put("badge", true).apply { if (says) put("corners", JSONArray(corners)) })
        }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val dump = JSONObject().put("dpr", 1f).put("slots", slots).put("texts", JSONArray()).put("described", JSONArray()).put("regions", JSONArray())
        File(dir, "$name.json").writeText(JSONObject().put("ready", true).put("stable", true).put("framed", true).put("ms", 100)
            .put("screen", JSONObject().put("w", 400).put("h", 200).put("density", 1f)).put("dump", dump).toString())
    }

    /** What the report says of a view with [ha]'s badges on one side and [vitro]'s on the other: its status and reasons. */
    private fun report(ha: List<Badge>, vitro: List<Badge>, stack: Pair<List<Double>, List<Double>>? = null): Pair<String, String> {
        val tmp = Files.createTempDirectory("vitro-badges-report").toFile()
        val screen = File(tmp, "b000").apply { mkdirs() }
        val case = if (stack == null) "view-badges-domains" else "panel-horizontal-stack"
        File(screen, "batch.json").writeText(JSONObject().put("id", "b000").put("cases", JSONArray().put(case)).toString())
        side(screen, "web", ha, stack?.first)
        side(screen, "vitro", vitro, stack?.second)
        File(tmp, "run-0-of-1.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 200)).toString())
        val set = mapOf("vitro.device.dir" to tmp.path, "vitro.device.report" to File(tmp, "report").path,
            "vitro.device.known" to File(tmp, "device-known.json").apply { writeText("{}") }.path)
        val before = set.keys.associateWith { System.getProperty(it) }
        try {
            set.forEach { (k, v) -> System.setProperty(k, v) }
            // It writes its answers before it fails for a regression.
            try { DeviceParityReportTest().report() } catch (_: AssertionError) { }
            val row = JSONObject(File(tmp, "report/report.json").readText()).getJSONArray("results").getJSONObject(0)
            return row.getString("status") to row.optJSONArray("reasons").toString()
        } finally {
            before.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
            tmp.deleteRecursively()
        }
    }

    @Test
    fun aBadgeWithOtherCornersIsRed() {
        val pills = listOf(badge(20), badge(110))
        assertEquals("match", report(pills, pills).first)
        assertEquals("regression" to """["size Δ12.0 px"]""", report(pills, listOf(badge(20), badge(110, corner = 6.0))))
        val four = Badge(110, listOf(4.0, 8.0, 12.0, 16.0))
        assertEquals("match", report(listOf(badge(20), four), listOf(badge(20), four)).first)
        assertEquals("four different ones, a pill in Vitro", "regression" to """["size Δ14.0 px"]""", report(listOf(badge(20), four), pills))
        assertEquals("the last of them alone", "regression" to """["size Δ3.0 px"]""", report(listOf(badge(20), four), listOf(badge(20), Badge(110, listOf(4.0, 8.0, 12.0, 13.0)))))
    }

    /** A reader that no longer finds a badge's corners (a release of HA with other names) mustn't make the check go quiet. */
    @Test
    fun cornersOnOneSideOnlyAreRed() {
        val pills = listOf(badge(20), badge(110))
        val silent = pills.map { it.copy(says = false) }
        assertEquals("nobody says any, as for cards", "match", report(silent, silent).first)
        assertEquals("regression" to """["only Vitro says the corners of 2 slot(s): the page's reader didn't find HA's"]""", report(silent, pills))
        assertEquals("regression" to """["only HA says the corners of 1 slot(s)"]""", report(pills, listOf(silent[0], pills[1])))
    }

    @Test
    fun aBadgeOnOneSideOnlyIsRed() {
        val two = listOf(badge(20), badge(110))
        for ((what, sides) in mapOf("Vitro hides one" to (two to two.take(1)), "Home Assistant hides one" to (two.take(1) to two), "Vitro hides them all" to (two to emptyList()))) {
            val (status, reasons) = report(sides.first, sides.second)
            assertEquals(what, "regression", status)
            assertTrue("$what: $reasons", "card slot(s)" in reasons)
        }
    }
}
