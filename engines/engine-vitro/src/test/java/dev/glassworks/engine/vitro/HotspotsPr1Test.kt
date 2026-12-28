/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EnergySourcesTableCardView
import dev.glassworks.engine.vitro.compat.AttributeValues
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.StatisticValue
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.CssColorFrom
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackDecision
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/** Proof and equivalence tests for #4869 PR 1 (cold dashboard build & routing CPU hotspots). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HotspotsPr1Test {
    @Test fun cssColorFromSkipsRegexOnPlainThemeValuesAndMatchesEdgeCases() {
        val plain = listOf(
            "#ffffff", "#12345678", "12px", "400", "Roboto", "rgba(255, 255, 255, 0.5)",
            "linear-gradient(90deg, #000, #fff)", "calc(100% - 16px)", "var(--primary-color)",
            "from #fff", "from (red)", "rgb(/*c*/from red r g b)", "rgb(\\66rom red r g b)",
        )
        val before = CssColorFrom.fillInRegexCalls
        for (v in plain) assertEquals(v, CssColorFrom.fillIn(v))
        // Only "rgb(/*c*/from red r g b)" contains both '(' and "from" after it.
        assertEquals(1, CssColorFrom.fillInRegexCalls - before)

        // Full default HA theme resolution runs 0 FROM regexes across all ~300 variables.
        val beforeTheme = CssColorFrom.fillInRegexCalls
        ThemeResolver.resolve(ThemeCatalog(), dark = true)
        ThemeResolver.resolve(ThemeCatalog(), dark = false)
        assertEquals("0 FROM regexes on default themes", 0, CssColorFrom.fillInRegexCalls - beforeTheme)

        // Real relative colors (including uppercase/newlines/tabs) still resolve identically.
        assertEquals("#ff0000ff", CssColorFrom.fillIn("RGB(\n\tFROM red r g b)"))
        assertEquals("#3c2f5fff", CssColorFrom.fillIn("hsl(from #6750a4 h s calc(l - 20))"))
    }

    @Test fun attributeValuesIsLinkSkipsRegexForNonHttpAndMatchesExactCase() {
        val before = AttributeValues.linkRegexCalls
        val nonLinks = listOf(
            "", "on", "21.5", "Living Room", "http", "httpd is up", "HTTP://example.org",
            "Http://example.org", "HTTPS://example.org", "ftp://example.org",
            "see http://example.org", "line1\nhttp://example.org", " http://example.org", 42, null,
        )
        for (v in nonLinks) assertFalse("$v", AttributeValues.isLink(v))
        assertEquals("0 LINK regexes on non-http(s): values", 0, AttributeValues.linkRegexCalls - before)

        assertTrue(AttributeValues.isLink("http://example.org"))
        assertTrue(AttributeValues.isLink("https://example.org/a?b=c"))
        assertTrue(AttributeValues.isLink("https:example.org"))
        assertFalse(AttributeValues.isLink("https://"))
        assertFalse(AttributeValues.isLink("http:   "))
        assertEquals(5, AttributeValues.linkRegexCalls - before)
    }

    @Test fun fallbackDecisionSkipsStoreOrderedWhenViewHasNoAutoEntities() {
        val store = EntityStore()
        for (i in 0 until 200) store.putLocal(EntityState("light.l$i", "on", mapOf("friendly_name" to "L$i")))
        val cachedOrderField = EntityStore::class.java.getDeclaredField("cachedOrder").apply { isAccessible = true }
        assertNull("cachedOrder starts cold", cachedOrderField.get(store))

        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val vv = VitroView(controller.get(), store, 0).apply { useTestSession() }
            val plainView = LovelaceParser.parseView(0, JSONObject("""{"cards":[{"type":"tile","entity":"light.l0"}]}"""))
            assertFalse(plainView.hasAutoEntities)
            assertNull(vv.fallbackDecision(plainView))
            assertNull("store.ordered() was not called for non-auto-entities view", cachedOrderField.get(store))

            val autoView = LovelaceParser.parseView(0, JSONObject("""{"cards":[{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"light"}]}}]}"""))
            assertTrue(autoView.hasAutoEntities)
            vv.fallbackDecision(autoView)
            assertTrue("store.ordered() ran for auto-entities view", (cachedOrderField.get(store) as? List<*>)?.size == 200)
        }
    }

    @Test fun nativeOptionsCachesSchemaPatternsAcrossRepeatedChecks() {
        val card = JSONObject("""{"type":"tile","entity":"light.kitchen","color":"primary","icon":"mdi:lamp","name":"Kitchen"}""")
        // Warm pass compiles only schema patterns used by tile.
        assertEquals(emptyList<String>(), NativeOptions.cardReasons("tile", card))
        val afterWarm = NativeOptions.compiledPatterns
        assertTrue("at least one schema pattern compiled", afterWarm > 0)
        // 100 more checks compile 0 additional patterns.
        repeat(100) {
            assertEquals(emptyList<String>(), NativeOptions.cardReasons("tile", card))
        }
        assertEquals("0 new regex compilations on repeated checks", afterWarm, NativeOptions.compiledPatterns)
    }

    @Test fun haStringCompareCachesFrozenIcuByAllKeyAxesAndSkipsJavaCollatorsOnApi24Plus() {
        // Warm all 4 combinations for Locale.US plus Locale("sv").
        val sample = listOf("Room 10", "Room 2", "alpha", "Alpha", "äpple", "z")
        val c1 = HaStringCompare(Locale.US, caseInsensitive = false, numeric = true)
        val c2 = HaStringCompare(Locale.US, caseInsensitive = true, numeric = true)
        val c3 = HaStringCompare(Locale.US, caseInsensitive = false, numeric = false)
        val c4 = HaStringCompare(Locale.forLanguageTag("sv"), caseInsensitive = false, numeric = true)
        // Verify all key axes produce distinct ordering where expected.
        assertEquals(listOf("Room 2", "Room 10"), listOf("Room 10", "Room 2").sortedWith(c1))
        assertEquals(listOf("Room 10", "Room 2"), listOf("Room 10", "Room 2").sortedWith(c3))
        assertEquals(0, c2.compare("alpha", "Alpha"))
        assertTrue(c1.compare("alpha", "Alpha") != 0)
        assertTrue("Swedish orders z before ä", c4.compare("z", "äpple") < 0)
        assertTrue("English orders ä before z", c1.compare("äpple", "z") < 0)
        sample.sortedWith(c1)

        val icuBefore = HaStringCompare.icuBuilt
        val javaBefore = HaStringCompare.javaCollatorsBuilt
        repeat(50) {
            val cmp = HaStringCompare(Locale.US, caseInsensitive = false, numeric = true)
            assertEquals(listOf("Room 2", "Room 10"), listOf("Room 10", "Room 2").sortedWith(cmp))
        }
        assertEquals("0 new ICU collators on 50 cached calls", icuBefore, HaStringCompare.icuBuilt)
        assertEquals("0 java.text.Collators built on API 34", javaBefore, HaStringCompare.javaCollatorsBuilt)
    }

    @Config(sdk = [23])
    @Test fun haStringCompareApi23FallbackStillUsesApproximatePath() {
        val javaBefore = HaStringCompare.javaCollatorsBuilt
        val cmp = HaStringCompare(Locale.US, caseInsensitive = false, numeric = true)
        // Lazy: not built until first compare.
        assertEquals(javaBefore, HaStringCompare.javaCollatorsBuilt)
        assertEquals(listOf("Room 2", "Room 10"), listOf("Room 10", "Room 2").sortedWith(cmp))
        assertTrue("Java collator built lazily on API 23 compare", HaStringCompare.javaCollatorsBuilt > javaBefore)
    }

    @Test fun energySourcesTableReusesProbeViewsWithExactWidths() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val ctx = VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
                theme = ThemeResolver.resolve(ThemeCatalog(), dark = true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
                openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            )
            val card = EnergySourcesTableCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"energy-sources-table"}""")))
            val sources = JSONArray()
            val stats = HashMap<String, List<StatisticValue>>()
            val compared = HashMap<String, List<StatisticValue>>()
            for (i in 1..20) {
                sources.put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.grid_$i").put("stat_cost", "sensor.cost_$i"))
                stats["sensor.grid_$i"] = listOf(StatisticValue(0L, 3600_000L, i * 12.34))
                compared["sensor.grid_$i"] = listOf(StatisticValue(0L, 3600_000L, i * 10.12))
                stats["sensor.cost_$i"] = listOf(StatisticValue(0L, 3600_000L, i * 3.45))
                compared["sensor.cost_$i"] = listOf(StatisticValue(0L, 3600_000L, i * 2.98))
            }
            val prefs = EnergyPrefs.parse(JSONObject().put("energy_sources", sources))
            val data = EnergyData(
                start = 0L, end = 3600_000L, prefs = prefs, info = EnergyInfo(JSONObject()),
                stats = stats, statsMetadata = emptyMap(), compareMode = CompareMode.PREVIOUS, statsCompare = compared,
            )
            card.show(data)
            val probesCreated = card.probeViewsCreated
            assertTrue("expected <= 6 probe TextViews for 20-row comparing table, got $probesCreated", probesCreated in 1..6)

            // Prove reused probes never carry bold or letter spacing over from the last text:
            // compare mixed-order measureWidth() calls against fresh text(...).measure().
            val rowsField = EnergySourcesTableCardView::class.java.getDeclaredField("rows").apply { isAccessible = true }
            val rows = rowsField.get(card)!!
            val measureWidth = rows.javaClass.getDeclaredMethod("measureWidth", String::class.java, Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Float::class.javaPrimitiveType).apply { isAccessible = true }
            val textMethod = EnergySourcesTableCardView::class.java.getDeclaredMethod("text", String::class.java, Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Float::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
            val measureMethod = EnergySourcesTableCardView::class.java.getDeclaredMethod("measure", TextView::class.java).apply { isAccessible = true }
            val cases = listOf(
                Triple("12.34 kWh", 14f, true) to 0.0071428571f,
                Triple("12.34 kWh", 14f, false) to 0.0178571429f,
                Triple("Previous", 12f, false) to 0f,
                Triple("5.67 €", 12f, true) to 0.0178571429f,
                Triple("\u200E99.9 kWh", 14f, false) to 0.0178571429f,
                Triple("fixed flow", 14f, true) to 0.0071428571f,
                Triple("12.34 kWh", 12f, false) to 0f,
            )
            for ((tri, spacing) in cases) {
                val (words, size, bold) = tri
                val reused = measureWidth.invoke(rows, words, size, bold, spacing) as Float
                val freshView = textMethod.invoke(card, words, size, bold, spacing, ctx.theme.primaryTextColor) as TextView
                val fresh = measureMethod.invoke(card, freshView) as Float
                assertEquals("exact width for ($words, $size, bold=$bold, spacing=$spacing)", fresh, reused, 0f)
            }
        }
    }
}
