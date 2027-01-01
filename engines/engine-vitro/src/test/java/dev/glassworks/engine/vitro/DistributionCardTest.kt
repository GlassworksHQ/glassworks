/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.DistributionCardView
import dev.glassworks.engine.vitro.cards.DistributionLegend
import dev.glassworks.engine.vitro.cards.SegmentedBar
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.PanelScrollView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.viewport
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

/** hui-distribution-card (#5712): what's in the bar and the legend, what a tap does, and its sizes at every density. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-land-mdpi")
class DistributionCardTest {
    private val store = EntityStore()
    private val opened = ArrayList<String>()

    private fun put(id: String, state: String, name: String, unit: String? = "W", deviceClass: String? = "power") = store.putLocal(
        EntityState(id, state, listOfNotNull("friendly_name" to name, unit?.let { "unit_of_measurement" to it }, deviceClass?.let { "device_class" to it }).toMap()),
    )

    private fun home() {
        put("sensor.oven", "1.5", "Oven", unit = "kW")
        put("sensor.pump", "400", "Heat pump")
        put("sensor.office", "100", "Office")
        put("sensor.dryer", "0", "Dryer")
    }

    private val all = """["sensor.oven", "sensor.pump", "sensor.office", "sensor.dryer"]"""

    private fun card(
        json: String, context: Context = RuntimeEnvironment.getApplication(), version: String = "2026.12.4", border: Int? = null, admin: Boolean = true,
    ): DistributionCardView {
        val theme = if (border == null) testTheme() else
            testTheme(catalog = ThemeCatalog(themes = mapOf("b" to ThemeCatalog.ThemeDefinition(base = mapOf("ha-card-border-width" to "${border}px")))), name = "b")
        val session = testSession(
            store = store, openMoreInfo = { opened += it }, haConfig = { JSONObject().put("version", version) },
            haUser = { JSONObject().put("is_admin", admin) },
        )
        return DistributionCardView(testContext(context, store, theme, session = session), LovelaceParser.parseCard(JSONObject(json).put("type", "distribution")))
            .apply { applyTheme(theme) }
    }

    private fun View.size(width: Int) {
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun View.each(): List<View> = listOf(this) + if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).each() } else emptyList()
    private inline fun <reified T : View> View.only(): T = each().filterIsInstance<T>().single()
    private val View.legend get() = only<DistributionLegend>()
    private val View.bar get() = only<SegmentedBar>()
    private fun View.words() = each().filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
    private fun DistributionCardView.shares() = bar.edges().map { (from, to) -> ((to - from) * 100f / bar.width).roundToInt() }

    @Test fun kilowattsAndWattsShareOneScaleAndZeroStaysInTheLegend() {
        home()
        val card = card("""{"entities": $all}""").apply { size(600) }
        assertEquals(listOf(75, 20, 5), card.shares())
        assertEquals(4, card.legend.entryViews.size)
        assertEquals(listOf(true, true, true, false), card.legend.entryViews.map { it.isEnabled })
        assertEquals("Oven, 1.5\u00A0kW, 75%", card.bar.getChildAt(0).contentDescription)
        assertEquals("the bar starts and ends where the content does", 0 to card.bar.width, card.bar.edges().first().first to card.bar.edges().last().second)
    }

    @Test fun aTapOnTheBarOpensMoreInfoAndOneOnTheLegendTakesTheEntityOut() {
        home()
        val card = card("""{"entities": $all}""").apply { size(600) }
        card.bar.getChildAt(1).performClick()
        assertEquals(listOf("sensor.pump"), opened)
        val oven = card.legend.entryViews[0]
        oven.performClick()
        assertEquals(listOf(80, 20), card.shares())
        val name = oven.each().filterIsInstance<TextView>().first()
        assertTrue(name.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG != 0)
        // The bar's parts are others now: each still opens its own entity.
        card.bar.getChildAt(0).performClick()
        assertEquals("sensor.pump", opened.last())
        oven.performClick()
        assertEquals(listOf(75, 20, 5), card.shares())
        assertEquals(0, name.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG)
        card.legend.entryViews[3].performClick()
        assertEquals("one at zero takes no tap", listOf(75, 20, 5), card.shares())
        for (i in 0..2) card.legend.entryViews[i].performClick()
        assertEquals("with all of them out the bar stays, empty", View.VISIBLE, card.bar.visibility)
        assertEquals(0, card.bar.childCount)
        assertEquals(testTheme().color("secondary-background-color"), card.bar.trackColor)
        assertEquals(2, opened.size)
    }

    @Test fun aNewStateMovesTheBar() {
        home()
        val card = card("""{"entities": $all}""").apply { size(600) }
        put("sensor.dryer", "2", "Dryer", unit = "kW")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertEquals("37.5, 10, 2.5 and 50 %, in whole px", listOf(37, 10, 2, 50), card.shares())
        assertTrue(card.legend.entryViews[3].isEnabled)
    }

    @Test fun nothingToShowSaysSo() {
        put("sensor.a", "0", "A")
        put("sensor.b", "unavailable", "B")
        val card = card("""{"entities": ["sensor.a", "sensor.b"]}""").apply { size(600) }
        assertEquals(View.GONE, card.bar.visibility)
        assertTrue("No data to display. All entities are hidden or have zero values." in card.words())
        val empty = card("{}").apply { size(600) }
        assertTrue("Add entities to display in the distribution chart" in empty.words())
        assertEquals("chart-box", empty.only<MdiIconView>().icon.removePrefix("mdi:"))
    }

    @Test fun mixedDomainsAndDeviceClassesWarn() {
        home()
        put("sensor.energy", "3", "Energy", unit = "kWh", deviceClass = "energy")
        put("number.limit", "3", "Limit")
        fun said(json: String, admin: Boolean = true) = card(json, admin = admin).apply { size(300) }
        val classes = said("""{"entities": ["sensor.oven", "sensor.energy"]}""")
        assertEquals("All entities must have the same device class. Found: power, energy", classes.entityNotFoundView?.contentDescription)
        assertTrue("its text wraps, where Home Assistant cuts it", classes.height > 100)
        assertEquals("All entities must be from the same domain. Found: sensor, number", said("""{"entities": ["sensor.oven", "number.limit"]}""").entityNotFoundView?.contentDescription)
        assertNull("an entity that's gone mixes up nothing", said("""{"entities": ["sensor.oven", "number.gone"]}""").entityNotFoundView)
        // The energy sensor becomes one of power: the card is back.
        put("sensor.energy", "3", "Energy")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertNull(classes.entityNotFoundView)
        assertFalse("who isn't an administrator sees the icon alone", said("""{"entities": ["sensor.oven", "number.limit"]}""", admin = false).words().any { "domain" in it })
    }

    @Test fun setConfigRefusesWhatHomeAssistantDoes() {
        fun error(entities: String) = HaConfigErrors.of(LovelaceParser.parseCard(JSONObject("""{"type": "distribution", "entities": $entities}""")))
        assertNull(error("[]"))
        assertNull(error("null"))
        assertEquals("Entities need to be an array", error("\"sensor.a\""))
        assertNotNull(error("""[{"name": "No entity"}]"""))
        assertNotNull(error("""["oven"]"""))
    }

    private fun many(n: Int): String {
        for (i in 1..n) put("sensor.s$i", "$i", "Appliance number $i")
        return (1..n).joinToString(", ", "[", "]") { "\"sensor.s$it\"" }
    }

    private fun DistributionCardView.shown() = legend.entryViews.count { it.visibility == View.VISIBLE }

    @Test fun theLegendCollapsesAsEachReleaseDoes() {
        val ids = many(12)
        val december = card("""{"entities": $ids}""").apply { size(500) }
        assertTrue("${december.shown()} entries in two rows", december.shown() in 2..6)
        assertEquals(2, december.legend.entryViews.filter { it.visibility == View.VISIBLE }.map { it.top }.distinct().size)
        december.legend.chipView.performClick()
        december.size(500)
        assertEquals(12, december.shown())
        assertEquals("the chip stays, to collapse it again", View.VISIBLE, december.legend.chipView.visibility)

        val expanded = """{"entities": $ids, "expand_legend": true}"""
        assertEquals(12, card(expanded).apply { size(500) }.shown())
        assertTrue("November has no expand_legend", card(expanded, version = "2026.11.3").apply { size(500) }.shown() < 12)
        assertEquals("October shows ten", 10, card(expanded, version = "2026.10.2").apply { size(500) }.shown())
        assertEquals(View.INVISIBLE, card("""{"entities": ["sensor.s1", "sensor.s2"]}""").apply { size(500) }.legend.chipView.visibility)
    }

    @Test fun theLegendsChipDoesNotFlickerAsValuesGetShorter() {
        val ids = many(12)
        val card = card("""{"entities": $ids}""").apply { size(500) }
        val before = card.shown()
        for (i in 1..12) put("sensor.s$i", "$i", "A$i")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        card.size(500)
        assertEquals(before, card.shown())
        card.size(520)
        assertTrue("another width measures them again", card.shown() > before)
    }

    @Test fun inARightToLeftPageTheBarAndTheLegendStartOnTheRight() {
        val original = HaLocale.current
        try {
            HaLocale.set(original.copy(language = "he"), notify = false)
            home()
            val card = card("""{"entities": $all}""").apply { size(600) }
            assertEquals("the first share ends at the right", card.bar.width, card.bar.edges().first().second)
            val entries = card.legend.entryViews
            assertEquals(card.legend.width.toFloat(), entries[0].right.toFloat(), 1f)
            assertTrue(entries[1].right < entries[0].left)
        } finally {
            HaLocale.set(original, notify = false)
        }
    }

    @Config(qualifiers = "w480dp-h800dp-port-mdpi")
    @Test fun aNarrowWindowHalvesThePadding() {
        home()
        val card = card("""{"entities": $all}""").apply { size(460) }
        assertEquals(card.paddingTop + card.paddingBottom + 2 * 8 + 2 + 12 + 12 + card.legend.exactHeightPx, card.exactHeightPx, 0.05f)
        assertEquals(460 - card.paddingLeft - card.paddingRight - 2 * 8, card.bar.width)
    }

    @Test fun aReportThatChangesNothingLaysNothingOut() {
        home()
        val card = card("""{"entities": $all}""").apply { size(600) }
        put("sensor.pump", "400", "Heat pump")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertFalse(card.isLayoutRequested)
        put("sensor.pump", "500", "Heat pump")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertTrue(card.isLayoutRequested)
    }

    private fun settle() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))

    @Test fun entitiesThatReportTogetherDrawTheCardOnce() {
        val card = card("""{"entities": ${many(12)}}""").apply { size(500) }
        val before = card.draws
        for (i in 1..12) put("sensor.s$i", "${i + 1}", "Appliance number $i")
        settle()
        assertEquals(1, card.draws - before)
        store.renotifyAll()
        settle()
        assertEquals("new names and words, once", 2, card.draws - before)
        card.legend.entryViews[0].performClick()
        assertEquals("a tap always draws", 3, card.draws - before)
    }

    @Test fun theBarStaysAsItIsWhenItsPartsDo() {
        home()
        val card = card("""{"entities": $all}""").apply { size(600) }
        val before = card.bar.changes
        put("sensor.dryer", "-1", "Dryer")
        settle()
        assertEquals("one that isn't in the bar", before, card.bar.changes)
        put("sensor.pump", "500", "Heat pump")
        settle()
        assertEquals(before + 1, card.bar.changes)
    }

    @Test fun aValueInTheFoldedPartOfTheLegendWaitsUntilItIsSeen() {
        val card = card("""{"entities": ${many(12)}}""").apply { size(500) }
        fun last() = card.legend.entryViews[11].contentDescription.toString()
        val before = last()
        put("sensor.s12", "99", "Appliance number 12")
        settle()
        assertFalse("nothing is laid out for it", card.isLayoutRequested)
        assertEquals(before, last())
        put("sensor.s1", "9", "Appliance number 1")
        settle()
        assertTrue("one that's seen is", card.isLayoutRequested)
        card.size(500)
        assertEquals(before, last())
        card.legend.chipView.performClick()
        assertTrue(last(), last().contains("99"))
        card.size(500)
        card.legend.chipView.performClick()
        card.size(500)
        put("sensor.s12", "77", "Appliance number 12")
        settle()
        card.size(520)
        assertTrue("at another width too: ${last()}", last().contains("77"))
    }

    /** `ha-card` clips nothing: a name that can't get narrower runs past its card, in a stack on a page too. */
    @Test fun aNameTooLongForItsCardRunsPastTheEdge() {
        put("sensor.oven", "1.5", "The oven downstairs", unit = "kW")
        val activity = org.robolectric.Robolectric.setupActivity(android.app.Activity::class.java)
        val view = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(haConfig = { JSONObject().put("version", "2026.12.4") })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "panel", "cards": [{"type": "horizontal-stack", "cards": [
                {"type": "distribution", "entities": ["sensor.oven"]}, {"type": "distribution", "entities": ["sensor.oven"]}]}]}]}""")), null)
        }
        activity.setContentView(view)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        view.size(150)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        view.size(150)
        val card = view.each().filterIsInstance<DistributionCardView>().first()
        assertTrue("the legend runs over", card.legend.overflows)
        val chain = generateSequence<View>(card.legend) { it.parent as? View }.takeWhile { it !is PanelScrollView }.toList()
        val clipping = chain.filterIsInstance<ViewGroup>().filter { it.clipChildren || it.clipToOutline || it.layerType == View.LAYER_TYPE_HARDWARE }
        assertEquals("what still clips", emptyList<String>(), clipping.map { "${it.javaClass.simpleName} children=${it.clipChildren} outline=${it.clipToOutline} layer=${it.layerType}" })
    }

    private fun at(dp: Float): Context {
        val config = Configuration().apply { densityDpi = (dp * 160).roundToInt() }
        return RuntimeEnvironment.getApplication().createConfigurationContext(config).apply { resources.displayMetrics.density = dp }
    }

    /** Every density and border: the sizes add up before they're rounded, and nothing leaves the card or runs into its neighbor. */
    @Test fun theCardIsAsHighAsItsCssSizesAtEveryDensityAndBorder() {
        home()
        put("sensor.long", "20", "The freezer and the fridge down in the cellar")
        for (dp in listOf(1f, 4f / 3, 1.5f, 2f, 2.625f)) for (border in listOf(0, 1, 4)) for (title in listOf(null, "Power")) for (css in listOf(150, 320, 560)) {
            val label = "density $dp, border $border, title $title, $css px"
            val json = JSONObject("""{"entities": ["sensor.oven", "sensor.pump", "sensor.office", "sensor.long"]}""").put("title", title ?: "")
            val card = card(json.toString(), at(dp), border = border)
            card.size((css * dp).roundToInt())
            val pad = if (testContext(at(dp)).viewport.widthCss <= 600f) 8f else 16f
            val header = if (title == null) 0f else 20 + 1.2f * 24 + 24 - 8
            val expected = card.paddingTop + card.paddingBottom + (header + 2 * pad + 2 + 12 + 12) * dp + card.legend.exactHeightPx
            assertEquals(label, expected, card.exactHeightPx, 0.05f)
            assertEquals(label, expected, card.height.toFloat(), 0.51f)

            val legend = card.legend
            val shown = legend.entryViews.filter { it.visibility == View.VISIBLE }
            val lines = shown.map { (it as ViewGroup).each().filterIsInstance<TextView>().first().lineCount }
            if (legend.chipView.visibility != View.VISIBLE) {
                val rows = shown.indices.groupBy { shown[it].let { v -> (v.top + v.height / 2f) / dp }.roundToInt() / 8 }.values
                val own = rows.sumOf { r -> r.maxOf { lines[it] } * 19.2 }.toFloat() + (rows.size - 1) * 12
                assertEquals("$label: its rows of ${lines.joinToString()} lines", own * dp, legend.exactHeightPx, 0.1f)
            }
            for ((i, v) in shown.withIndex()) {
                val parts = v.each().drop(1)
                // Only a name's longest word takes an entry past the edge.
                val name = parts.filterIsInstance<TextView>().first()
                val words = name.text.split(' ').maxOf { name.paint.measureText(it) } + (12 + 4) * dp
                assertTrue("$label: entry $i in the legend", v.left >= 0 && v.top >= 0 && v.bottom <= legend.height + 1)
                assertTrue("$label: entry $i ends at the edge, or its longest word is all it has", v.right <= legend.width + 1 || css == 150 && name.width <= words)
                assertTrue("$label: the name of entry $i apart from its value", parts.filterIsInstance<TextView>()[1].left >= name.right - 1)
                for (other in shown.drop(i + 1)) {
                    val apart = v.right <= other.left || other.right <= v.left || v.bottom <= other.top || other.bottom <= v.top
                    assertTrue("$label: entry $i apart from the others", apart)
                }
            }
            val edges = card.bar.edges()
            assertTrue("$label: no gap in the bar", edges.zipWithNext().all { (a, b) -> a.second == b.first })
            assertTrue(label, abs(card.bar.height - 24 * dp) <= 1.5f)
        }
    }
}
