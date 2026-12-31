/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.EnergyDevicesGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Frontend 20261223.0, `.axis-legend` (ha-chart-base.ts): the names beside the bars hide and show them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EnergyDeviceBarsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val opened = ArrayList<String>()
    private val now = 1_800_000_000_000L
    private val used = mapOf("sensor.bath" to 8.0, "sensor.garden" to 20.0, "meter:pool" to 5.0, "sensor.sink" to 3.0)
    private var prefs = JSONObject("""{"sources":[],"fixed_costs":[],"devices":[
        {"resource":"water","stat_consumption":"sensor.bath","name":"Bath"},
        {"resource":"water","stat_consumption":"sensor.garden","name":"The sprinklers in the garden behind the house"},
        {"resource":"water","stat_consumption":"meter:pool","name":"Pool"}
    ]}""")

    private var metadata = JSONArray()

    /** The units each request for statistics names. */
    private val asked = ArrayList<JSONObject>()

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) = when (msg.getString("type")) {
        "energy/get_prefs" -> done(true, prefs, null)
        "energy/info" -> done(true, JSONObject(), null)
        "recorder/get_statistics_metadata" -> done(true, metadata, null)
        "recorder/statistics_during_period" -> done(true, JSONObject().apply {
            asked += msg.optJSONObject("units") ?: JSONObject()
            // In the period that's asked for: the day before for a comparison.
            val at = java.time.Instant.parse(msg.getString("start_time")).toEpochMilli() + 3_600_000L
            for ((id, change) in used) put(id, JSONArray().put(JSONObject().put("start", at).put("end", at + 3_600_000L).put("change", change)))
        }, null)
        else -> done(false, null, JSONObject().put("code", "unknown_command"))
    }

    private val ctx by lazy {
        val store = EntityStore().apply { for (id in used.keys) if (':' !in id) putLocal(EntityState(id, "1", mapOf("unit_of_measurement" to "L"))) }
        val session = testSession(store, haConfig = { JSONObject().put("version", "2027.1.0").put("time_zone", "UTC").put("unit_system", JSONObject().put("length", "km")) }, callWs = ::answer, now = { now }, openMoreInfo = { opened += it })
        testContext(activity, store, session = session)
    }

    @After fun language() {
        HaLocale.set(FrontendLocale(), notify = false)
        RuntimeEnvironment.getApplication().getSharedPreferences("vitro_energy", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun idle() = repeat(4) { shadowOf(Looper.getMainLooper()).idle() }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private fun draw(card: View) = card.draw(Canvas(Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)))

    private fun show(widthCss: Float = 480f, resource: String = "water", modes: String = """["bar"]"""): EnergyDevicesGraphCardView {
        val card = EnergyDevicesGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"$resource-devices-graph","modes":$modes}""")), resource = resource)
        activity.setContentView(LinearLayout(activity).apply { addView(card, ctx.px(widthCss), ViewGroup.LayoutParams.WRAP_CONTENT) })
        idle()
        draw(card)
        return card
    }

    private fun names(card: View) = all(card).filterIsInstance<ChartLegendView>().single { it.isShown }
    private fun chart(card: View) = all(card).filterIsInstance<ChartView>().single()
    private fun rows(card: View) = names(card).let { l -> (0 until l.childCount).map(l::getChildAt).filter { it.visibility == View.VISIBLE } }
    private fun label(row: View) = all(row).filterIsInstance<TextView>().single().text.toString()

    @Test @Config(qualifiers = "w1000dp-h900dp-mdpi") fun theNamesStandBesideTheirBarsAt1() = theNamesStandBesideTheirBars(1f)
    @Test @Config(qualifiers = "w1000dp-h900dp-tvdpi") fun theNamesStandBesideTheirBarsAt133() = theNamesStandBesideTheirBars(1.33f)
    @Test fun theNamesStandBesideTheirBarsAt150() = theNamesStandBesideTheirBars(1.5f)
    @Test @Config(qualifiers = "w1000dp-h900dp-xhdpi") fun theNamesStandBesideTheirBarsAt2() = theNamesStandBesideTheirBars(2f)
    @Test @Config(qualifiers = "w1000dp-h900dp-420dpi") fun theNamesStandBesideTheirBarsAt2625() = theNamesStandBesideTheirBars(2.625f)

    private fun theNamesStandBesideTheirBars(density: Float) {
        assertEquals(density, ctx.dp, 0.01f)
        val card = show()
        assertEquals(listOf("The sprinklers in the garden behind the house", "Bath", "Pool"), rows(card).map(::label))
        assertEquals("two fifths of 446 px", 0.4f * 446f, names(card).width / ctx.dp, 1f)
        assertEquals("the chart starts where they end", names(card).right, chart(card).left)
        // 3 × 28 + 50 is 134 px, and the grid ends 24 px over the end.
        assertEquals(134f, chart(card).height / ctx.dp, 1f)
        val numbers = chart(card).builtScene!!.texts.map { it.text }
        assertTrue("$numbers", "L" in numbers && "0" in numbers && "Bath" !in numbers)
        level(card, bars = 1)
        card.collection!!.run { setCompare(CompareMode.PREVIOUS); refresh() }
        idle()
        draw(card)
        level(card, bars = 2)
        assertEquals("200 px at most", 200f, names(show(900f)).width / ctx.dp, 1f)
    }

    /** Each name's and its icon's middle is within a device pixel of the middle of its device's [bars]. */
    private fun level(card: View, bars: Int) {
        val drawn = chart(card).builtScene!!.fills.map { f -> RectF().also { f.path.computeBounds(it, true) } }
        val rows = rows(card)
        assertEquals("$bars a device", rows.size * bars, drawn.size)
        fun top(v: View): Float = generateSequence(v) { it.parent as? View }.takeWhile { it !== card }.sumOf { (it.top + it.translationY).toDouble() }.toFloat()
        rows.forEachIndexed { i, row ->
            // The compared period's bars come after all of this one's.
            val own = (0 until bars).map { drawn[i + it * rows.size] }
            val middle = top(chart(card)) + (own.minOf { it.top } + own.maxOf { it.bottom }) / 2 * ctx.dp
            for (part in all(row).filter { it !is ViewGroup }) assertEquals("${label(row)}, $bars a device, ${part.javaClass.simpleName}", middle, top(part) + part.height / 2f, 1f)
        }
    }

    @Test fun aHiddenDeviceKeepsItsNameAtTheEndWithoutABar() {
        val card = show()
        val before = chart(card).height
        assertEquals("20", chart(card).builtScene!!.texts.mapNotNull { it.text.toIntOrNull() }.max().toString())
        rows(card)[0].performClick()
        idle()
        assertEquals(listOf("Bath", "Pool", "The sprinklers in the garden behind the house"), rows(card).map(::label))
        card.draw(Canvas(Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)))
        assertEquals("the axis is the other devices'", "8", chart(card).builtScene!!.texts.mapNotNull { it.text.toIntOrNull() }.max().toString())
        assertEquals(before, chart(card).height)
        assertFalse(chart(card).contentDescription.toString().contains("sprinklers"))
        // Remembered under water's own name, and electricity's stays as it is.
        assertEquals(setOf("sensor.garden"), dev.glassworks.engine.vitro.cards.EnergyChoices(ctx, "water").hiddenInPie)
        assertEquals(emptySet<String>(), dev.glassworks.engine.vitro.cards.EnergyChoices(ctx).hiddenInPie)
    }

    @Test fun aNameOpensOnlyWhatHomeAssistantHasAStateFor() {
        val card = show()
        fun name(i: Int) = all(rows(card)[i]).filterIsInstance<TextView>().single()
        name(1).performClick()
        assertEquals(listOf("sensor.bath"), opened)
        assertFalse("an external statistic's name hides it instead", name(2).hasOnClickListeners())
    }

    @Test fun aRightToLeftPageKeepsTheNamesOnTheLeft() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val card = show()
        assertEquals(0, names(card).left)
        assertEquals(names(card).right, chart(card).left)
    }

    /** The colors of the chart along the middle of its first bar, and where its numbers start. */
    private fun barsDrawn(card: View): Pair<List<Int>, List<Float>> {
        val chart = chart(card)
        val bar = RectF().also { chart.builtScene!!.fills.first().path.computeBounds(it, true) }
        val picture = Bitmap.createBitmap(chart.width, chart.height, Bitmap.Config.ARGB_8888).also { chart.draw(Canvas(it)) }
        val y = (bar.centerY() * ctx.dp).toInt()
        return (0 until chart.width).map { picture.getPixel(it, y) } to chart.labels().filter { it.text.toIntOrNull() != null }.map { it.left }
    }

    @Test fun aRightToLeftPageDrawsTheBarsFromTheSamePixelAsAnyOther() {
        // The canvas is whole CSS px wide: at 1.5x two of these three charts are a fraction wider or narrower.
        for (px in 720..722) {
            HaLocale.set(FrontendLocale(), notify = false)
            val (row, numbers) = barsDrawn(show(px / 1.5f))
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            val card = show(px / 1.5f)
            val (rtlRow, rtlNumbers) = barsDrawn(card)
            assertTrue(row.toSet().size > 1)
            assertEquals("$px px", numbers, rtlNumbers)
            assertEquals("$px px", row, rtlRow)
        }
    }

    @Test fun theDonutsCanvasStillStartsAtTheRightInARightToLeftPage() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        assertFalse(chart(show(modes = """["pie"]""")).fromLeft)
        assertTrue(chart(show()).fromLeft)
    }

    private fun talkBack() = shadowOf(activity.getSystemService(AccessibilityManager::class.java)).apply { setEnabled(true); setTouchExplorationEnabled(true) }
    private fun focus(v: View) = assertTrue(v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))

    @Test fun talkBackStaysOnTheDeviceItHides() {
        talkBack()
        for (modes in listOf("""["bar"]""", """["pie"]""")) {
            val card = show(modes = modes)
            val first = rows(card)[0]
            val said = first.contentDescription.toString()
            focus(first)
            first.performClick()
            idle()
            draw(card)
            val on = rows(card).filter { it.isAccessibilityFocused }
            assertEquals(modes, listOf(said.substringBefore(',')), on.map { it.contentDescription.toString().substringBefore(',') })
            assertFalse(modes, on.single() === first)
            on.single().performClick()
            idle()
            assertTrue("$modes and back", rows(card)[0].isAccessibilityFocused)
        }
    }

    @Test fun talkBackStaysOnTheNameItWasOn() {
        talkBack()
        val card = show()
        fun name(row: View) = all(row).filterIsInstance<TextView>().single()
        val bath = name(rows(card).single { label(it) == "Bath" })
        focus(bath)
        rows(card)[0].performClick()
        idle()
        val now = rows(card).single { label(it) == "Bath" }
        assertTrue(name(now).isAccessibilityFocused)
        assertFalse(now.isAccessibilityFocused)
    }

    @Test fun noDevicesLeaveAnEmptyChartWithNothingToTap() {
        prefs = JSONObject("""{"sources":[{"resource":"water","type":"meter","stat_energy_from":"sensor.bath"}],"fixed_costs":[],"devices":[]}""")
        val card = show()
        assertEquals(emptyList<View>(), rows(card))
        assertEquals(100f, chart(card).height / ctx.dp, 1f)
        assertEquals(ctx.px(446f).toFloat(), chart(card).width.toFloat(), 2f)
        assertTrue(chart(card).builtScene!!.fills.isEmpty())
        assertFalse(chart(card).isClickable)
    }

    @Test fun moreAndFewerDevicesGetTheirRowsAndTheHeightForThem() {
        val card = show()
        val three = prefs
        fun read(devices: JSONObject) {
            prefs = devices
            card.collection!!.run { clearPrefs(); refresh() }
            idle()
            draw(card)
        }
        read(JSONObject(three.toString()).apply {
            getJSONArray("devices").put(JSONObject("""{"resource":"water","stat_consumption":"sensor.sink","name":"Sink"}"""))
        })
        assertEquals(listOf("The sprinklers in the garden behind the house", "Bath", "Pool", "Sink"), rows(card).map(::label))
        assertEquals(4 * 28f + 50f, chart(card).height / ctx.dp, 1f)
        level(card, bars = 1)
        read(JSONObject(three.toString()).apply { getJSONArray("devices").remove(1) })
        assertEquals(listOf("Bath", "Pool"), rows(card).map(::label))
        assertEquals(2 * 28f + 50f, chart(card).height / ctx.dp, 1f)
        level(card, bars = 1)
    }

    @Test fun whatIsChosenIsRememberedForEachResourceAlone() {
        val resources = listOf("electricity", "gas", "water", "heat")
        fun of(resource: String) = dev.glassworks.engine.vitro.cards.EnergyChoices(ctx, resource)
        for (resource in resources) of(resource).run {
            shape = if (resource == "gas" || resource == "heat") "pie" else "bar"
            hiddenInPie = setOf("sensor.${resource}_pie")
            hiddenByHour = setOf("sensor.${resource}_hour")
        }
        for (resource in resources) of(resource).run {
            assertEquals(resource, if (resource == "gas" || resource == "heat") "pie" else "bar", shape)
            assertEquals(setOf("sensor.${resource}_pie"), hiddenInPie)
            assertEquals(setOf("sensor.${resource}_hour"), hiddenByHour)
        }
    }

    @Test fun gasMeteredAsEnergyIsReadAndShownInItsOwnUnit() {
        for (id in listOf("sensor.bath", "sensor.garden")) ctx.store.putLocal(EntityState(id, "1", mapOf("unit_of_measurement" to "MJ")))
        metadata = JSONArray().apply {
            for (id in listOf("sensor.bath", "sensor.garden")) put(JSONObject().put("statistic_id", id).put("unit_class", "energy").put("statistics_unit_of_measurement", "MJ"))
        }
        prefs = JSONObject("""{"sources":[],"fixed_costs":[],"devices":[
            {"resource":"gas","stat_consumption":"sensor.bath","name":"Boiler"},{"resource":"gas","stat_consumption":"sensor.garden","name":"Stove"}
        ]}""")
        val card = show(resource = "gas")
        assertEquals(listOf("Stove", "Boiler"), rows(card).map(::label))
        assertTrue("$asked", asked.any { it.optString("energy") == "MJ" })
        assertTrue("MJ" in chart(card).builtScene!!.texts.map { it.text })
        assertTrue(chart(card).contentDescription.toString(), "20 MJ" in chart(card).contentDescription.toString().replace('\u00A0', ' '))
    }

    @Test fun theDonutKeepsItsLegendBelow() {
        val donut = EnergyDevicesGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"water-devices-graph","modes":["pie"]}""")), resource = "water")
        activity.setContentView(LinearLayout(activity).apply { addView(donut, ctx.px(480f), ViewGroup.LayoutParams.WRAP_CONTENT) })
        idle()
        assertNull(names(donut).beside)
        assertEquals(ctx.px(446f).toFloat(), chart(donut).width.toFloat(), 2f)
    }
}
