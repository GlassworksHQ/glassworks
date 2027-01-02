/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.EnergyGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import org.junit.Rule

/** What Home Assistant 2027.1 says after a view is drawn: its version, and the Energy settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h800dp-mdpi")
class JanuaryLateAnswersTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val main = shadowOf(Looper.getMainLooper())
    private val item = """{"type":"markdown","content":"One","card_size":1}"""
    private val graph = """{"type":"history-graph","title":"Past","entities":["sensor.one","sensor.two"]}"""
    private val filter = """{"type":"entity-filter","show_empty":true,"entities":["sensor.a","sensor.b","sensor.c","sensor.d","sensor.e"],
        "conditions":[{"condition":"numeric_state","below":1}]}"""

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private inner class Drawn(type: String?, cards: String, var version: String?) {
        val store = EntityStore().apply {
            putLocal(EntityState("climate.hall", "heat_cool", mapOf("supported_features" to 2, "min_temp" to 10.0, "max_temp" to 30.0,
                "target_temp_low" to 20.0, "target_temp_high" to 24.0)))
            for (id in "abcde") putLocal(EntityState("sensor.$id", " ", emptyMap()))
        }
        val view = VitroView(activity, store, Color.BLACK).apply {
            useTestSession(haConfig = { config() })
            holdFirstBuildForStatesMs = 0
        }

        fun config() = JSONObject().put("version", version)

        init {
            // A page of its own: the last one's release set the duration format for the process.
            HaLocale.reset()
            HaLocale.applyConfig(version?.let { config() })
            activity.setContentView(view)
            val config = JSONObject(if (cards.startsWith("{\"views\"")) cards else """{"views":[{"cards":[$cards]}]}""")
            type?.let { config.getJSONArray("views").getJSONObject(0).put("type", it) }
            view.setDashboard(LovelaceParser.parseDashboard(config), null)
        }

        fun cards(): List<CardSurface> {
            main.idle()
            view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 800)
            return all(view).filterIsInstance<CardSurface>()
        }

        /** Each card with the column it's in. */
        fun columns() = cards().map { card -> card.cardType to generateSequence(card as View) { it.parent as? View }.takeWhile { it !== view }.sumOf { it.left } }

        /** As the engine tells it: the formats first, then the config. How many times the view was built for it. */
        fun says(next: String) = builds({
            version = next
            HaLocale.applyConfig(config())
            view.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
            view.applyThemeConfig(config())
        })

        /** How many times the view was built for [answers], each on its own turn of the main thread. */
        fun builds(vararg answers: () -> Unit): Int {
            var built = 0
            val pages = view.viewCache[0]!!.parent as ViewGroup
            pages.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View, child: View) { if (view.viewCache.values.any { it === child }) built++ }
                override fun onChildViewRemoved(parent: View, child: View) = Unit
            })
            for (answer in answers) {
                answer()
                main.idle()
            }
            pages.setOnHierarchyChangeListener(null)
            return built
        }

        /** Every card's place and height. */
        fun shape() = cards().map { card ->
            val up = generateSequence(card as View) { it.parent as? View }.takeWhile { it !== view }.toList()
            listOf(card.cardType, up.sumOf { it.left }, up.sumOf { it.top }, card.height, (card as? AlertCardView)?.cardBoxHeight)
        }
    }

    @After fun reset() = HaLocale.reset()

    /** Each of these cards decides by the release as it's made. One check rebuilds them all together, once. */
    @Test fun oneRebuildCorrectsEveryCardThatWasDrawnForTheNewestRelease() {
        val cards = """{"type":"tile","entity":"climate.hall","features":[{"type":"target-temperature","style":"slider"}],"name":"Old","primary":"New"},
            {"type":"empty-state","icon":"mdi:book","title":"Nothing here","placeholder":true},
            {"type":"alert","entity":"sensor.a","vertical":true},
            {"type":"grid","columns":3,"cards":[$item,$item,$item,$item]},$graph"""
        val sections = """{"views":[{"type":"sections","max_columns":2,"sections":[{"cards":[$cards]}],"sidebar":{"sections":[{"cards":[$item,$graph]}]}}]}"""
        val plain = """{"views":[{"type":"sidebar","cards":[$cards,$item,$item]}]}"""
        for (dashboard in listOf(sections, plain)) {
            for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0")) {
                val late = Drawn(null, dashboard, null)
                val newest = late.shape()
                val tile = late.cards().first { it.cardType == "tile" }
                assertEquals(version, 1, late.says(version))
                val right = Drawn(null, dashboard, version).shape()
                assertEquals(version, right, late.shape())
                assertNotEquals("the version changes the view", newest, right)
                assertNotSame(tile, late.cards().first { it.cardType == "tile" })
                assertEquals("the same release again", 0, late.says(version.dropLast(1) + "9"))
            }
            val late = Drawn(null, dashboard, null)
            val before = late.shape()
            val cardsBefore = late.cards()
            assertEquals("drawn for it already", 0, late.says("2027.1.0"))
            assertEquals(before, late.shape())
            assertEquals(cardsBefore, late.cards())
            assertEquals(before, Drawn(null, dashboard, "2027.1.0").shape())
        }
    }

    /** Nothing is drawn again for 2027.1, yet only now is it known that the view has a card Vitro doesn't. */
    @Test fun aViewWithANewerCardLeavesOnceTheReleaseIsKnown() {
        for ((version, leaves) in listOf("2027.1.0" to 1, "2026.12.0" to 0)) {
            val page = Drawn(null, """{"type":"energy-tomorrow-graph"}""", null)
            var left = 0
            page.view.onWebView = { _, _ -> left++ }
            page.version = version
            repeat(2) {
                page.view.applyThemeConfig(page.config())
                main.idle()
                assertEquals(version, leaves, left)
            }
        }
    }

    /** The chart picks its resource as it's made, for the newest release while it's unknown: an older one must make the card again. */
    @Test fun aMeterChartReadsItsResourceOnceTheReleaseIsKnown() {
        fun kind(page: Drawn): Any? = page.cards().filterIsInstance<EnergyGraphCardView>().single().let { card ->
            EnergyGraphCardView::class.java.getDeclaredField("kind").apply { isAccessible = true }.get(card)
        }
        val card = """{"type":"energy-gas-graph","resource":"water"}"""
        val late = Drawn(null, card, null)
        val unknown = kind(late)
        assertEquals("2026.12 reads no resource", 1, late.says("2026.12.0"))
        assertNotEquals(unknown, kind(late))
        assertEquals(kind(Drawn(null, card, "2026.12.0")), kind(late))
    }

    /** `withStates` (the energy badges, the Logbook's details) waits three seconds for a state that's only late. */
    @Test fun aReadThatFailedEndsTheWaitForStatesAtOnce() {
        val store = EntityStore()
        val session = testSession(store)
        val owner = Any()
        store.resetSnapshot(owner)
        store.markSnapshot(setOf("sensor.other"), owner)
        var done = 0
        session.withStates(setOf("sensor.one"), then = { done++ }, late = { done += 10 })
        main.idle()
        assertEquals(0, done)
        store.recordFailure(setOf("sensor.one"), owner)!!.invoke()
        main.idle()
        assertEquals(1, done)
        main.idleFor(Duration.ofSeconds(5))
        assertEquals(1, done)
    }

    @Test fun aViewDrawnBeforeTheVersionEndsUpLikeOneDrawnAfterIt() {
        for (type in listOf(null, "sidebar")) for (cards in listOf("$graph,$item,$item,$item,$item", "$filter,$item,$item,$item")) {
            val unknown = Drawn(type, cards, null).columns()
            for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0", "2027.1.0")) {
                val late = Drawn(type, cards, null)
                assertEquals(unknown, late.columns())
                late.says(version)
                val right = Drawn(type, cards, version).columns()
                assertEquals("$type $version", right, late.columns())
                if (type == null && version < "2027") assertNotEquals("the version moves a card", unknown, right)
            }
        }
    }

    /** Not only the columns: a card that reads the version as it's made is made again, once. */
    @Test fun theViewIsBuiltAgainOnlyWhenTheVersionChangesWhatIsDrawn() {
        val page = Drawn(null, item, null)
        val first = page.cards().single()
        page.says("2026.12.0")
        val second = page.cards().single()
        assertNotSame("built for the newest release until then", first, second)
        for (same in listOf("2026.12.0", "2026.12.4")) {
            page.says(same)
            assertSame(same, second, page.cards().single())
        }
        // Home Assistant was updated while the panel ran.
        page.says("2027.1.0")
        val third = page.cards().single()
        assertNotSame(second, third)
        page.says("2027.1.2")
        assertSame(third, page.cards().single())
    }

    /** Home Assistant's config and its themes are two answers, and both say the release. */
    @Test fun anUpdateOfTheServerBuildsTheViewOnceWhicheverAnswerComesFirst() {
        fun themes(version: String) = ThemeCatalog.parse(JSONObject(), version)
        for (configFirst in listOf(true, false)) {
            val page = Drawn(null, """{"type":"tile","entity":"climate.hall","name":"Old","primary":"New"}""", "2026.12.4")
            page.view.setThemes(themes("2026.12.4"))
            page.cards()
            fun update(next: String): Int {
                page.version = next
                val config = { page.view.applyThemeConfig(page.config()) }
                val catalog = { page.view.setThemes(themes(next)) }
                return if (configFirst) page.builds(config, catalog) else page.builds(catalog, config)
            }
            fun name() = all(page.view).filterIsInstance<TextView>().map { it.text.toString() }.single { it in listOf("Old", "New") }
            assertEquals("Old", name())
            assertEquals("a patch draws nothing new", 0, update("2026.12.5"))
            assertEquals("config first: $configFirst", 1, update("2027.1.0"))
            assertEquals("New", name())
            assertEquals("2027.1.0", page.view.themeCatalog.haVersion)
            assertEquals("back to an older release", 1, update("2026.12.4"))
            assertEquals("Old", name())
        }
    }

    private val prefs = ArrayDeque<(JSONObject?) -> Unit>()
    private fun energySession(store: EntityStore = EntityStore()) = testSession(store,
        haConfig = { JSONObject().put("version", "2027.1.0") },
        callWs = { msg, done ->
            if (msg.optString("type") == "energy/get_prefs") {
                prefs += { answer -> if (answer != null) done(true, answer, null) else done(false, null, JSONObject().put("code", "not_found")) }
            } else done(false, null, JSONObject().put("code", "unknown_command"))
        })

    private fun answer(settings: JSONObject?) {
        main.idle()
        prefs.removeFirst()(settings)
        main.idle()
    }

    @Test fun theEnergySettingsStayKnownAfterTheLastCardThatReadThemIsGone() {
        val session = energySession()
        val collection = session.energyCollection("energy_one")
        val off = collection.subscribe {}
        answer(januaryWithAnUnknownSource())
        assertNotNull(session.energyResources)
        off()
        main.idleFor(Duration.ofMillis(EnergyCollection.UNSUB_GRACE_MS + 1_000))
        assertNull(collection.prefs)
        assertNotNull("a table opened now still needs Home Assistant", session.energyResources)
        // Another card reads them again: what it's told counts from then on.
        session.energyCollection("energy_two").subscribe {}
        answer(januaryEnergy())
        assertNull(session.energyResources)
        session.energyCollection("energy_three").subscribe {}
        answer(januaryWithAnUnknownSource())
        assertNotNull(session.energyResources)
        session.updateEnergyPrefs(januaryPrefs(januaryEnergy())) {}
        assertNull("the panel's own read", session.energyResources)
        session.energyCollection("energy_four").subscribe {}
        answer(januaryWithAnUnknownSource())
        session.energyCollection("energy_five").subscribe {}
        answer(null)
        assertNull("no Energy set up", session.energyResources)
    }

    @Test fun aViewBesideThePageNeitherTakesNorEndsThePagesEnergyCheck() {
        for (closed in listOf(false, true)) {
            prefs.clear()
            val store = EntityStore()
            val session = energySession(store)
            var left = 0
            val page = VitroView(activity, store, Color.BLACK).apply {
                this.session = session
                holdFirstBuildForStatesMs = 0
                onWebView = { _, _ -> left++ }
            }
            activity.setContentView(page)
            page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"energy-sources-table"}]}]}""")), null)
            main.idle()
            assertEquals(0, left)
            val beside = VitroView(activity, store, Color.TRANSPARENT)
            beside.session = session
            if (closed) beside.session = null
            if (prefs.isEmpty()) session.energyCollection("energy_dashboard").subscribe {}
            answer(januaryWithAnUnknownSource())
            assertEquals("closed $closed", 1, left)
            page.session = null
        }
    }

    @Test fun unitSystemArrivalRebindsThermostatCardAndOpenMoreInfoWithoutRebuilding() {
        val store = EntityStore().apply {
            putLocal(EntityState("climate.hall", "heat", mapOf(
                "supported_features" to 1, "hvac_modes" to listOf("off", "heat"),
                "min_temp" to 50.0, "max_temp" to 90.0, "temperature" to 70.0, "current_temperature" to 68.0,
            )))
        }
        var config: JSONObject = dev.glassworks.engine.vitro.data.HaRelease.KnownRelease("2027.1.0", JSONObject())
        val view = VitroView(activity, store, Color.BLACK).apply {
            useTestSession(haConfig = { config })
            holdFirstBuildForStatesMs = 0
        }
        HaLocale.reset()
        activity.setContentView(view)
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"thermostat","entity":"climate.hall"}]}]}""")), null)
        main.idle()
        val cardBefore = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.ThermostatCardView>().single()
        val cardDial = all(cardBefore).filterIsInstance<dev.glassworks.engine.vitro.cards.ThermostatDialView>().single()
        assertTrue("card before config: ${cardDial.contentDescription}", cardDial.contentDescription.toString().contains("°C"))

        view.openMoreInfo("climate.hall")
        main.idle()
        val moreInfo = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.MoreInfoClimateView>().single()
        val moreInfoDial = all(moreInfo).filterIsInstance<dev.glassworks.engine.vitro.cards.ThermostatDialView>().single { it.isShown }
        assertTrue("more info before config: ${moreInfoDial.contentDescription}", moreInfoDial.contentDescription.toString().contains("°C"))
        assertTrue("more info current before config", all(moreInfo).filterIsInstance<TextView>().any { it.text.toString().contains("°C") })

        config = JSONObject().put("version", "2027.1.0").put("unit_system", JSONObject().put("temperature", "°F"))
        view.applyThemeConfig(config)
        main.idle()

        val cardAfter = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.ThermostatCardView>().single()
        assertSame("unit_system arrival rebinds without rebuilding the view", cardBefore, cardAfter)
        assertTrue("card after config: ${cardDial.contentDescription}", cardDial.contentDescription.toString().contains("°F"))
        assertTrue("card must not keep °C: ${cardDial.contentDescription}", !cardDial.contentDescription.toString().contains("°C"))
        assertTrue("more info after config: ${moreInfoDial.contentDescription}", moreInfoDial.contentDescription.toString().contains("°F"))
        assertTrue("more info current after config", all(moreInfo).filterIsInstance<TextView>().any { it.text.toString().contains("°F") })
    }

    @Test fun metricWarmStartSkipsExtraCardRebindWhileFahrenheitRebindsOnce() {
        fun metricUnits() = JSONObject()
            .put("temperature", "°C").put("length", "km").put("wind_speed", "m/s")
            .put("accumulated_precipitation", "mm").put("pressure", "Pa")
            .put("area", "m²").put("mass", "g").put("volume", "L")
        fun usUnits() = JSONObject()
            .put("temperature", "°F").put("length", "mi").put("wind_speed", "mph")
            .put("accumulated_precipitation", "in").put("pressure", "psi")
            .put("area", "ft²").put("mass", "lb").put("volume", "gal")

        // Metric home: warm start already drew °C, so get_config triggers zero extra store notifications.
        run {
            val store = EntityStore().apply {
                putLocal(EntityState("climate.hall", "heat", mapOf(
                    "supported_features" to 1, "hvac_modes" to listOf("off", "heat"),
                    "min_temp" to 10.0, "max_temp" to 30.0, "temperature" to 21.0, "current_temperature" to 20.0,
                )))
            }
            var binds = 0
            val unsub = store.subscribe("climate.hall") { binds++ }
            var config: JSONObject = dev.glassworks.engine.vitro.data.HaRelease.KnownRelease("2027.1.0", JSONObject())
            val view = VitroView(activity, store, Color.BLACK).apply {
                useTestSession(haConfig = { config })
                holdFirstBuildForStatesMs = 0
            }
            HaLocale.reset()
            activity.setContentView(view)
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[
                {"type":"thermostat","entity":"climate.hall"},
                {"type":"custom:bubble-card","card_type":"button","button_type":"slider","entity":"climate.hall"}
            ]}]}""")), null)
            main.idle()
            val bindsBefore = binds
            config = JSONObject().put("version", "2027.1.0").put("unit_system", metricUnits())
            view.applyThemeConfig(config)
            main.idle()
            unsub()
            assertEquals("metric warm start must not trigger extra card rebinds", bindsBefore, binds)
            val dial = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.ThermostatDialView>().single()
            assertTrue("metric dial stays °C: ${dial.contentDescription}", dial.contentDescription.toString().contains("°C"))
        }

        // Fahrenheit home: gets one extra bind round, switching card and open More Info to °F; duplicate config does not rebind again.
        run {
            val store = EntityStore().apply {
                putLocal(EntityState("climate.hall", "heat", mapOf(
                    "supported_features" to 1, "hvac_modes" to listOf("off", "heat"),
                    "min_temp" to 50.0, "max_temp" to 90.0, "temperature" to 70.0, "current_temperature" to 68.0,
                )))
            }
            var binds = 0
            val unsub = store.subscribe("climate.hall") { binds++ }
            var config: JSONObject = dev.glassworks.engine.vitro.data.HaRelease.KnownRelease("2027.1.0", JSONObject())
            val view = VitroView(activity, store, Color.BLACK).apply {
                useTestSession(haConfig = { config })
                holdFirstBuildForStatesMs = 0
            }
            HaLocale.reset()
            activity.setContentView(view)
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[
                {"type":"thermostat","entity":"climate.hall"},
                {"type":"custom:bubble-card","card_type":"button","button_type":"slider","entity":"climate.hall"}
            ]}]}""")), null)
            main.idle()
            view.openMoreInfo("climate.hall")
            main.idle()
            val bindsBefore = binds
            config = JSONObject().put("version", "2027.1.0").put("unit_system", usUnits())
            view.applyThemeConfig(config)
            main.idle()
            assertEquals("fahrenheit warm start triggers exactly one extra rebind", bindsBefore + 1, binds)
            val cardDial = all(all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.ThermostatCardView>().single())
                .filterIsInstance<dev.glassworks.engine.vitro.cards.ThermostatDialView>().single()
            assertTrue("card dial switches to °F: ${cardDial.contentDescription}", cardDial.contentDescription.toString().contains("°F"))
            val moreInfo = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.MoreInfoClimateView>().single()
            val moreInfoDial = all(moreInfo).filterIsInstance<dev.glassworks.engine.vitro.cards.ThermostatDialView>().single { it.isShown }
            assertTrue("open more info switches to °F: ${moreInfoDial.contentDescription}", moreInfoDial.contentDescription.toString().contains("°F"))

            view.applyThemeConfig(JSONObject(config.toString()))
            main.idle()
            unsub()
            assertEquals("duplicate config does not rebind again", bindsBefore + 1, binds)
        }
    }
}
