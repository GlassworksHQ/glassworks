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
    private val used = mapOf("sensor.bath" to 8.0, "sensor.garden" to 20.0, "meter:pool" to 5.0)
    private val prefs = JSONObject("""{"sources":[],"fixed_costs":[],"devices":[
        {"resource":"water","stat_consumption":"sensor.bath","name":"Bath"},
        {"resource":"water","stat_consumption":"sensor.garden","name":"The sprinklers in the garden behind the house"},
        {"resource":"water","stat_consumption":"meter:pool","name":"Pool"}
    ]}""")

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) = when (msg.getString("type")) {
        "energy/get_prefs" -> done(true, prefs, null)
        "energy/info" -> done(true, JSONObject(), null)
        "recorder/get_statistics_metadata" -> done(true, JSONArray(), null)
        "recorder/statistics_during_period" -> done(true, JSONObject().apply {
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

    private fun show(widthCss: Float = 480f): EnergyDevicesGraphCardView {
        val card = EnergyDevicesGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"water-devices-graph","modes":["bar"]}""")), "water")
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

    @Test fun theDonutKeepsItsLegendBelow() {
        val donut = EnergyDevicesGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"water-devices-graph","modes":["pie"]}""")), "water")
        activity.setContentView(LinearLayout(activity).apply { addView(donut, ctx.px(480f), ViewGroup.LayoutParams.WRAP_CONTENT) })
        idle()
        assertNull(names(donut).beside)
        assertEquals(ctx.px(446f).toFloat(), chart(donut).width.toFloat(), 2f)
    }
}
