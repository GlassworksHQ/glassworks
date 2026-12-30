/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.HomeSummaryCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * HA's `home-summary` card drawn natively: the summary's label over what it says of the home, kept up as states and
 * HA's registries change, the alerts summary washed in red, and HA's grid size (`getGridOptions`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-land-mdpi")
class HomeSummaryCardTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun tearDown() = HaDisplay.reset()

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) = store.putLocal(EntityState(id, state, mapOf(*attrs)))

    private fun render(
        vararg cards: JSONObject, version: String = "2026.12.0", navigate: (String) -> Unit = {},
        prefs: JSONObject? = null,
    ): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val config = JSONObject().put("version", version)
        if (prefs != null) config.put("components", JSONArray().put("energy"))
        vv.useTestSession(haConfig = { config }, navigate = navigate, callWs = { msg, answer ->
            if (msg.optString("type") == "energy/get_prefs") answer(true, prefs, null) else answer(false, null, null)
        })
        val section = JSONObject().put("type", "grid").put("cards", JSONArray().also { a -> cards.forEach(a::put) })
        val view = JSONObject().put("type", "sections").put("sections", JSONArray().put(section))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        activity.setContentView(vv)
        draw(vv)
        return vv
    }

    private fun draw(v: View) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 800, 600)
        val bmp = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun cards(vv: VitroView) = all(vv).filterIsInstance<HomeSummaryCardView>()
    private fun lines(card: View) = all(card).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    private fun summary(kind: String) = JSONObject().put("type", "home-summary").put("summary", kind)

    @Test fun januaryCountsZeroAndLeavesOutHiddenSensors() {
        HaDisplay.applyAreas(JSONArray("""[
            {"area_id":"porch","name":"Porch","temperature_entity_id":"sensor.cold"},
            {"area_id":"den","name":"Den","temperature_entity_id":"sensor.warm"}
        ]"""))
        put("sensor.cold", "0")
        put("sensor.warm", "20")
        val climate = summary("climate")
        val hidden = summary("climate").put("hidden_entities", JSONArray().put("sensor.warm"))
        val old = render(climate, hidden)
        assertEquals(listOf("20.0°", "20.0°"), cards(old).map { lines(it).last() })
        val now = render(climate, hidden, version = "2027.1.0b1")
        assertEquals(listOf("0.0 - 20.0°", "0.0°"), cards(now).map { lines(it).last() })
    }

    @Test fun januaryHiddenAlertsStaySubscribedAndTheNextTapHitsTheVisibleCard() {
        fun link(key: String) = summary(key).put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/$key"))
        val alerts = link("alerts").put("hide_empty", true)
            .put("alert_entities", JSONArray("""[{"entity":"binary_sensor.smoke"},{"entity":"binary_sensor.door","severity":"warning"}]"""))
        put("binary_sensor.door", "on")
        val taps = mutableListOf<String>()
        val vv = render(alerts, link("light"), version = "2027.1.0", navigate = { taps += it })
        val (alarm, light) = cards(vv)
        assertEquals(View.GONE, alarm.visibility)
        fun position(view: View) = IntArray(2).also(view::getLocationInWindow)
        val slot = position(light)
        val origin = position(vv)
        fun tapFirst() {
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, slot[0] - origin[0] + 24f, slot[1] - origin[1] + 24f, 0)
                vv.dispatchTouchEvent(event)
                event.recycle()
            }
            ShadowLooper.idleMainLooper()
        }
        put("binary_sensor.smoke", "on", "device_class" to "smoke")
        draw(vv)
        assertEquals(View.VISIBLE, alarm.visibility)
        assertEquals("1 active alert", lines(alarm).last())
        assertEquals(slot.toList(), position(alarm).toList())
        tapFirst()
        put("binary_sensor.smoke", "off", "device_class" to "smoke")
        draw(vv)
        assertEquals(View.GONE, alarm.visibility)
        assertEquals(slot.toList(), position(light).toList())
        tapFirst()
        assertEquals(listOf("alerts", "light"), taps.map { it.substringAfterLast('/') })
    }

    @Test fun januaryMaintenanceDoesNotCountMobileAppHomeStorageOrHiddenBatteries() {
        val ids = listOf("sensor.phone", "sensor.home", "sensor.hidden", "sensor.remote")
        ids.forEach { put(it, "10", "device_class" to "battery") }
        HaDisplay.applyRegistry(JSONObject("""{"entity_categories":{},"entities":[{"ei":"sensor.phone","pl":"mobile_app"}]}"""))
        val card = summary("maintenance").put("hidden_entities", JSONArray().put("sensor.hidden"))
        val prefs = JSONObject("""{"sources":[{"type":"storage","stat_soc":"sensor.home"}]}""")
        val vv = render(card, version = "2027.1.0", prefs = prefs)
        assertEquals("1 low battery", lines(cards(vv).single()).last())
    }

    @Test fun theLightsSummarySaysHowManyAreOnAndFollowsThem() {
        put("light.kitchen", "on"); put("light.hall", "off")
        val vv = render(summary("light"))
        val card = cards(vv).single()
        assertEquals(listOf("Lights", "1 on"), lines(card))
        put("light.kitchen", "off")
        draw(vv)
        assertEquals(listOf("Lights", "All off"), lines(card))
        put("light.hall", "on"); put("light.kitchen", "on")
        draw(vv)
        assertEquals(listOf("Lights", "2 on"), lines(card))
    }

    @Test fun aChangeJustAfterTheFirstReadIsntMissed() {
        // The card subscribes before it first reads the store: a light turned on between the read and the
        // subscription still renders, instead of the card showing the count from before it until the next change.
        // A light turns on just after each of the card's first reads (it reads as it's built, and again as it starts
        // following HA's registries): the last one too still renders.
        put("light.kitchen", "on"); put("light.hall", "off"); put("light.porch", "off")
        val changes = ArrayDeque(listOf("light.hall", "light.porch"))
        HomeSummaryCardView.afterRead = { changes.removeFirstOrNull()?.let { put(it, "on") } }
        try {
            val vv = render(summary("light"))
            assertEquals(listOf("Lights", "3 on"), lines(cards(vv).single()))
        } finally {
            HomeSummaryCardView.afterRead = null
        }
    }

    @Test fun aSummaryIsReadOutWithWhatItSaysAndKeptUp() {
        put("light.kitchen", "on"); put("light.hall", "off")
        val vv = render(summary("light"))
        val card = cards(vv).single()
        assertEquals("Lights, 1 on", card.contentDescription)
        put("light.hall", "on")
        draw(vv)
        assertEquals("Lights, 2 on", card.contentDescription)
    }

    @Test fun aHiddenSummaryWaitsAndCatchesUpOnceAsItShows() {
        put("light.kitchen", "on"); put("light.hall", "off")
        val vv = render(summary("light"))
        val card = cards(vv).single()
        card.setViewHidden(true)
        val before = card.rendersRun
        put("light.hall", "on"); ShadowLooper.idleMainLooper()
        put("light.porch", "on"); ShadowLooper.idleMainLooper()
        assertEquals("hidden: no render", before, card.rendersRun)
        assertEquals("what it showed as it hid", listOf("Lights", "1 on"), lines(card))
        card.setViewHidden(false)
        assertEquals("shown: one render for everything it missed", before + 1, card.rendersRun)
        assertEquals(listOf("Lights", "3 on"), lines(card))
        put("light.kitchen", "off"); draw(vv)
        assertEquals(listOf("Lights", "2 on"), lines(card))
    }

    @Test fun aBurstOfChangesRendersTheSummaryOnce() {
        put("light.kitchen", "off"); put("light.hall", "off")
        val vv = render(summary("light"))
        val card = cards(vv).single()
        val before = card.rendersRun
        // Changes that come together (one of HA's batches, told on the socket's thread): one render for them all.
        put("light.kitchen", "on"); put("light.hall", "on"); put("light.porch", "on")
        ShadowLooper.idleMainLooper()
        assertEquals(before + 1, card.rendersRun)
        assertEquals(listOf("Lights", "3 on"), lines(card))
        // One that doesn't concern it (not a light) renders nothing.
        put("switch.fan", "on"); ShadowLooper.idleMainLooper()
        assertEquals(before + 1, card.rendersRun)
    }

    @Test fun theRegistriesArrivingChangeWhatIsCounted() {
        // HA's registries land after the states: a light hidden in HA no longer counts once they're in.
        put("light.kitchen", "on"); put("light.spot", "on")
        val vv = render(summary("light"))
        val card = cards(vv).single()
        assertEquals(listOf("Lights", "2 on"), lines(card))
        HaDisplay.applyRegistry(JSONObject().put("entity_categories", JSONObject().put("0", "config").put("1", "diagnostic"))
            .put("entities", JSONArray().put(JSONObject().put("ei", "light.spot").put("hb", true))))
        store.renotifyAll()
        draw(vv)
        assertEquals(listOf("Lights", "1 on"), lines(card))
    }

    @Test fun aSummaryWithNothingToSayDrawsItsLabelAlone() {
        val vv = render(summary("climate"))
        assertEquals("no area has a temperature sensor", listOf("Climate"), lines(cards(vv).single()))
    }

    @Test fun theAlertsSummaryIsWashedInRedAndCountsActiveAlerts() {
        put("binary_sensor.smoke", "on", "device_class" to "smoke")
        val vv = render(summary("alerts").put("alert_entities", JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke"))))
        val card = cards(vv).single()
        assertEquals(listOf("Alerts", "1 active alert"), lines(card))
        val wash = card.getChildAt(0)
        assertEquals("`--ha-alert-pulse-opacity`", 0.3f, wash.alpha, 0f)
        assertTrue(wash.width > 0 && wash.height > 0)
    }

    @Test fun aSummaryWithoutAnActionIsNoButtonAndOneWithOneIs() {
        val vv = render(summary("persons"), summary("media_players").put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "media-players")))
        val (persons, media) = cards(vv)
        assertFalse(persons.isClickable)
        assertTrue(media.isClickable)
    }

    @Test fun aVerticalSummaryCentersItsLinesAtAFractionOfAPxAsGeckoViewDoes() {
        // ha-tile-info's `text-align: center`: GeckoView puts "Lights" at the fraction half the leftover width makes
        // (the device run: x 346.32 CSS px), not at the whole px a view of its own width would land on.
        put("light.kitchen", "on")
        val vv = render(summary("light").put("vertical", true))
        val card = cards(vv).single()
        val label = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Lights" }
        val layout = label.layout
        assertTrue("as wide as the info, not the text: ${label.width}", label.width > layout.getLineWidth(0) + 1)
        assertEquals("centered in its box", (label.width - label.totalPaddingLeft - label.totalPaddingRight - layout.getLineWidth(0)) / 2f, layout.getLineLeft(0), 0.01f)
    }

    /**
     * A vertical summary's column is centered in the card, so its height places the icon and both lines. GeckoView
     * snaps each line box's edges where they fall: 22.4 px and 14.4 px lines at 1.5 end at 33.6 and 55.2 device px,
     * 34 and 55, so the second line is 21 px. Rounded one at a time (34 + 22) the column was 0.8 px taller, and the
     * icon and "Lights" a device px higher than GeckoView's (device run, `w324/s-home-summary-vertical-true`).
     */
    @Config(qualifiers = "w800dp-h600dp-land-hdpi")
    @Test fun aVerticalSummarysLinesEndWhereGeckoViewSnapsThem() {
        put("light.kitchen", "on")
        val vv = render(summary("light").put("vertical", true))
        val card = cards(vv).single()
        val texts = all(card).filterIsInstance<TextView>().associateBy { it.text.toString() }
        assertEquals("22.4 px at 1.5: 33.6, its end snapped to 34", 34, texts.getValue("Lights").height)
        assertEquals("ends at 55.2, snapped to 55", 21, texts.getValue("1 on").height)
    }

    @Test fun aSummaryHaDoesNotKnowDrawsNoIconAndNoText() {
        // No `summary`: HA's card has no icon (`HOME_SUMMARIES_ICONS[undefined]`), no label and no line: an empty tile.
        val vv = render(JSONObject().put("type", "home-summary"))
        val card = cards(vv).single()
        val icon = all(card).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
        assertEquals("no icon, its place kept", View.INVISIBLE, icon.visibility)
        assertEquals(emptyList<String>(), lines(card))
    }

    /** A card's context of its own, as a view build makes one ([HomeAdminCardsTest]'s), at [fontScale]. */
    private fun cardContext(fontScale: Float = 1f) = dev.glassworks.engine.vitro.ui.VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true).copy(fontScale = fontScale),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        callWs = { _, done -> done(false, null, null) },
        navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        subscribeWs = { _, _, _ -> {} },
        haUser = { JSONObject() },
    )

    @Test fun itsGridSizeHasHaMinimums() {
        // `getGridOptions`' `min_columns` 6 (3 vertical) and `min_rows`: a config asking for fewer is held to them.
        fun size(raw: JSONObject) = dev.glassworks.engine.vitro.ui.HaGridSize.of(LovelaceParser.parseCard(raw))
        val narrow = JSONObject().put("columns", 3).put("rows", 1)
        assertEquals(6, size(summary("light").put("grid_options", narrow)).columns)
        val vertical = size(summary("light").put("vertical", true).put("grid_options", JSONObject().put("columns", 2).put("rows", 1)))
        assertEquals(3, vertical.columns)
        assertEquals(2, vertical.rows)
    }

    @Test fun aSummaryWakesOnlyForTheStatesItReads() {
        put("lock.front", "locked"); put("sensor.power", "1"); put("light.kitchen", "off")
        // No `summary`: HA says nothing of the states (energy's reads its statistics instead).
        val vv = render(summary("security"), summary("climate"), JSONObject().put("type", "home-summary"))
        val (security, climate, energy) = cards(vv)
        val before = listOf(security, climate, energy).map { it.rendersRun }
        put("sensor.power", "2"); put("light.kitchen", "on")
        ShadowLooper.idleMainLooper()
        assertEquals("not a lock, an alarm, an area's temperature or an alert", before, listOf(security, climate, energy).map { it.rendersRun })
        put("lock.front", "unlocked")
        ShadowLooper.idleMainLooper()
        assertEquals(before[0] + 1, security.rendersRun)
        assertEquals("a lock isn't climate's or an unset summary's", before.drop(1), listOf(climate, energy).map { it.rendersRun })
    }

    /** #4654: the maintenance summary follows its batteries, problems and charging sensors, also as one joins or leaves them, and no other sensor of the home. */
    @Test fun theMaintenanceSummaryWakesOnlyForWhatItCanShow() {
        HaDisplay.applyRegistry(JSONObject().put("entity_categories", JSONObject().put("1", "diagnostic")).put("entities", JSONArray()
            .put(JSONObject().put("ei", "sensor.battery").put("di", "phone"))
            .put(JSONObject().put("ei", "binary_sensor.charging").put("di", "phone").put("ec", 1))))
        put("sensor.battery", "50", "device_class" to "battery"); put("binary_sensor.charging", "off", "device_class" to "battery_charging")
        put("sensor.power", "1", "device_class" to "power"); put("binary_sensor.motion", "off", "device_class" to "motion"); put("sensor.plain", "1")
        val vv = render(summary("maintenance"))
        val card = cards(vv).single()
        fun after(what: String, renders: Int, line: String, change: () -> Unit) {
            val before = card.rendersRun
            change()
            ShadowLooper.idleMainLooper()
            assertEquals(what, renders, card.rendersRun - before)
            assertEquals(what, listOf("Maintenance", line), lines(card))
        }
        after("none of them can show", 0, "All good") {
            for (i in 1..50) { put("sensor.power", "$i", "device_class" to "power"); put("sensor.plain", "$i"); ShadowLooper.idleMainLooper() }
            put("binary_sensor.motion", "on", "device_class" to "motion")
        }
        after("a battery", 1, "1 low battery") { put("sensor.battery", "5", "device_class" to "battery") }
        after("its device charges", 1, "All good") { put("binary_sensor.charging", "on", "device_class" to "battery_charging") }
        after("the charging sensor is gone", 1, "1 low battery") { store.applyCompressedEvent(JSONObject().put("r", JSONArray().put("binary_sensor.charging"))) }
        after("a new problem", 1, "1 low battery, 1 problem") { put("binary_sensor.leak", "on", "device_class" to "problem") }
        after("one that becomes a battery", 1, "2 low batteries, 1 problem") { put("sensor.plain", "3", "device_class" to "battery") }
        after("and is none any more", 1, "1 low battery, 1 problem") { put("sensor.plain", "3") }
        after("then nothing of it counts", 0, "1 low battery, 1 problem") { put("sensor.plain", "4") }
        after("the battery is gone", 1, "1 problem") { store.applyCompressedEvent(JSONObject().put("r", JSONArray().put("sensor.battery"))) }
    }

    @Test fun itsLinesGrowWithTheFontScale() {
        // 14 px on 1.6 and 12 px on 1.2, at the dashboard's font scale: at 1.5 the text isn't cut by a 1x line.
        put("light.kitchen", "on")
        val ctx = cardContext(fontScale = 1.5f)
        val card = HomeSummaryCardView(ctx, LovelaceParser.parseCard(summary("light")))
        activity.setContentView(card)
        draw(card)
        val texts = all(card).filterIsInstance<TextView>().associateBy { it.text.toString() }
        assertEquals("22.4 x 1.5 = 33.6", 34, texts.getValue("Lights").height)
        assertEquals("14.4 x 1.5 = 21.6", 22, texts.getValue("1 on").height)
    }

    @Test fun aSummaryWithNothingToSayIsReadOutAsItsLabel() {
        val vv = render(summary("climate"))
        assertEquals("no area temperature: no line", "Climate", cards(vv).single().contentDescription)
    }

    @Test fun aSummarysTapRunsItsActionAndItsAlertWashIsHaRed() {
        val navigated = ArrayList<String>()
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(fetchHistory = { _, _, done -> done(emptyMap()) }, navigate = { navigated += it })
        val section = JSONObject().put("type", "grid").put("cards", JSONArray()
            .put(summary("persons").put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/home/people")))
            .put(summary("alerts")))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject().put("type", "sections").put("sections", JSONArray().put(section))))), null)
        activity.setContentView(vv)
        draw(vv)
        val (persons, alerts) = cards(vv)
        persons.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("/home/people"), navigated)
        val wash = (alerts.getChildAt(0).background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        val red = dev.glassworks.engine.vitro.cards.HaStateColor.cssColor(cardContext(), "red")
        assertEquals("HOME_SUMMARIES_COLORS.alerts: red", red, wash)
    }

    @Test fun itTakesHaGridSize() {
        val defaults = CardSpecs["home-summary"]!!.gridDefaults!!
        fun size(raw: JSONObject) = defaults.invoke(dev.glassworks.engine.vitro.ui.HaGridSize.GridProbe(LovelaceParser.parseCard(raw), null))
        assertEquals("6 columns", 6, size(summary("light")).columns)
        assertEquals("a row", 1, size(summary("light")).rows)
        assertEquals("two rows vertical", 2, size(summary("light").put("vertical", true)).rows)
    }

    /** HA's energy collection's answers (made up): a grid meter that took 1.25 and 0.5 kWh today. Held while [hold]. */
    private class EnergyHa {
        val calls = ArrayList<JSONObject>()
        val held = ArrayList<Pair<JSONObject, (Boolean, Any?, JSONObject?) -> Unit>>()
        var hold = false
        fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) = when (msg.getString("type")) {
            "energy/get_prefs" -> done(true, JSONObject().put("energy_sources", JSONArray().put(JSONObject().put("type", "grid")
                .put("stat_energy_from", "sensor.grid_in").put("stat_energy_to", JSONObject.NULL)))
                .put("device_consumption", JSONArray()).put("device_consumption_water", JSONArray()).put("device_consumption_gas", JSONArray()), null)
            "energy/info" -> done(true, JSONObject().put("cost_sensors", JSONObject()), null)
            "recorder/get_statistics_metadata" -> done(true, JSONArray(), null)
            "recorder/statistics_during_period" -> done(true, JSONObject().put("sensor.grid_in", JSONArray()
                .put(JSONObject().put("start", 0).put("end", 3_600_000).put("change", 1.25))
                .put(JSONObject().put("start", 3_600_000).put("end", 7_200_000).put("change", 0.5))), null)
            else -> done(false, null, JSONObject().put("code", "unknown_command"))
        }
        val callWs: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit = { msg, done ->
            calls += msg
            if (hold) held += msg to done else answer(msg, done)
        }
        fun release() { hold = false; held.toList().also { held.clear() }.forEach { (m, d) -> answer(m, d) } }
    }

    private fun renderWith(ha: EnergyHa, vararg cards: JSONObject): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(
            fetchHistory = { _, _, done -> done(emptyMap()) },
            callWs = ha.callWs,
            haConfig = { JSONObject().put("time_zone", "UTC").put("unit_system", JSONObject().put("length", "km")) },
            now = { java.time.Instant.parse("2026-11-12T15:08:00Z").toEpochMilli() },
        )
        val section = JSONObject().put("type", "grid").put("cards", JSONArray().also { a -> cards.forEach(a::put) })
        val view = JSONObject().put("type", "sections").put("sections", JSONArray().put(section))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        activity.setContentView(vv)
        draw(vv)
        return vv
    }

    @Test fun theEnergySummarySaysTodaysUseOnceItsCollectionHasIt() {
        val ha = EnergyHa().apply { hold = true }
        val vv = renderWith(ha, summary("energy"))
        val card = cards(vv).single()
        assertTrue("HA's skeleton of a line while the data is on its way", card.secondaryLoading)
        assertTrue("drawn on the secondary line", all(card).filterIsInstance<TextView>().any { it.foreground is dev.glassworks.engine.vitro.cards.HaSkeletonTextDrawable })
        ha.release()
        draw(vv)
        // Repeated as answers come: each one asked for posts the next.
        repeat(4) { ha.release(); draw(vv) }
        val used = dev.glassworks.engine.vitro.energy.EnergySums.formatConsumptionShort(dev.glassworks.engine.vitro.data.HaLocale.current, 1.75, "kWh")
        assertEquals(listOf(lines(card).first(), used), lines(card))
        assertFalse("the skeleton goes with the data", card.secondaryLoading)
        assertTrue(all(card).filterIsInstance<TextView>().none { it.foreground is dev.glassworks.engine.vitro.cards.HaSkeletonTextDrawable })
        assertEquals(listOf("energy/get_prefs", "energy/info", "recorder/get_statistics_metadata", "recorder/statistics_during_period"),
            ha.calls.map { it.getString("type") })
    }

    @Test fun theEnergySummaryWaitsForHomeAssistantsConfigBeforeItAsks() {
        // HA's EnergyCollectionController subscribes only once it has `hass.config`: the day's bounds depend on its zone.
        val ha = EnergyHa()
        var config = JSONObject()
        var onConfig: ((JSONObject) -> Unit)? = null
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { config },
            callWs = ha.callWs,
            watchConfig = { f -> onConfig = f; { onConfig = null } },
            now = { java.time.Instant.parse("2026-11-12T15:08:00Z").toEpochMilli() },
            fetchHistory = { _, _, done -> done(emptyMap()) },
        ))
        val section = JSONObject().put("type", "grid").put("cards", JSONArray().put(summary("energy")))
        val view = JSONObject().put("type", "sections").put("sections", JSONArray().put(section))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        activity.setContentView(vv)
        draw(vv)
        assertTrue("nothing asked before the config: ${ha.calls}", ha.calls.isEmpty())
        config = JSONObject().put("time_zone", "UTC").put("unit_system", JSONObject().put("length", "km"))
        onConfig!!(config)
        draw(vv)
        assertEquals(1, ha.calls.count { it.getString("type") == "recorder/statistics_during_period" })
    }

    @Test fun aConfigLandingAsTheSummaryChecksForItIsntMissed() {
        // HaBootstrapMetadata sets the config, then calls the watchers: one that lands between the card's check and its
        // watcher's registration must still start it.
        val ha = EnergyHa()
        val full = JSONObject().put("time_zone", "UTC").put("unit_system", JSONObject().put("length", "km"))
        var config = JSONObject()
        var onConfig: ((JSONObject) -> Unit)? = null
        var landed = false
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = {
                val read = config
                if (!landed && Throwable().stackTrace.any { it.className.endsWith("HomeSummaryCardView") && it.methodName == "onAttachedToWindow" }) {
                    landed = true
                    config = full
                    onConfig?.invoke(full)
                }
                read
            },
            callWs = ha.callWs,
            watchConfig = { f -> onConfig = f; { onConfig = null } },
            now = { java.time.Instant.parse("2026-11-12T15:08:00Z").toEpochMilli() },
            fetchHistory = { _, _, done -> done(emptyMap()) },
        ))
        val section = JSONObject().put("type", "grid").put("cards", JSONArray().put(summary("energy")))
        val view = JSONObject().put("type", "sections").put("sections", JSONArray().put(section))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        activity.setContentView(vv)
        draw(vv)
        assertTrue("the config landed during the check", landed)
        assertEquals(1, ha.calls.count { it.getString("type") == "recorder/statistics_during_period" })
    }

    @Test fun aHomeWithoutAnEnergySummaryAsksForNoEnergyData() {
        val ha = EnergyHa()
        renderWith(ha, summary("light"), summary("persons"))
        assertTrue(ha.calls.map { it.getString("type") }.toString(), ha.calls.none { it.getString("type").startsWith("energy/") || it.getString("type").startsWith("recorder/") })
    }

    /** #4057: an energy card can name HA's collection for the summary, and pick another period on it. */
    @Test fun aPeriodPickedOnTheHomeDashboardsCollectionIsNotToday() {
        val ha = EnergyHa()
        val vv = renderWith(ha, summary("energy"))
        val own = vv.session!!.energyCollection(HomeSummaryCardView.ENERGY_COLLECTION_KEY)
        val today = own.start to own.end
        vv.session!!.energyCollection("energy_home_dashboard", { "this_year" }).refresh()
        draw(vv)
        assertEquals(today, own.start to own.end)
        assertEquals(today, own.state!!.let { it.start to it.end })
    }

    @Test fun theEnergySummaryReadsItsCollectionOnlyWhileAttached() {
        val ha = EnergyHa()
        val vv = renderWith(ha, summary("energy"), summary("energy"))
        val collection = vv.session!!.energyCollection(HomeSummaryCardView.ENERGY_COLLECTION_KEY)
        assertTrue(collection.isActive)
        assertEquals("two summaries, one fetch", 1, ha.calls.count { it.getString("type") == "recorder/statistics_during_period" })
        activity.setContentView(android.widget.FrameLayout(activity))
        draw(vv)
        assertFalse("detached: no one subscribes", collection.isActive)
    }
}
