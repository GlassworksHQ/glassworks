/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.DateRangePicker
import dev.glassworks.engine.vitro.cards.EnergyCompareCardView
import dev.glassworks.engine.vitro.cards.EnergyDateSelectionCardView
import dev.glassworks.engine.vitro.cards.EnergyChoices
import dev.glassworks.engine.vitro.cards.StatisticCardView
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyRanges
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.mayHideItself
import dev.glassworks.engine.vitro.ui.wrapVisibility
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.concurrent.TimeUnit

/** HA's energy date picker and the card that says what its period is compared with, tapped as a person taps them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EnergyDateSelectionTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val now = Instant.parse("2026-11-12T16:08:00Z").toEpochMilli()

    /** The periods asked for, as their first and last local minutes, and whether Home Assistant answers. */
    private val asked = ArrayList<String>()
    private var answers = true

    /** The home's meters, whether its preferences can't be read, and the requests of a statistics graph. */
    private var grids = listOf("sensor.in")
    private var prefsRefused = false
    private val graphs = ArrayList<JSONObject>()
    private var graphAnswer: JSONObject? = JSONObject()

    /** Refuses the next request for metadata, as before Home Assistant is connected. */
    private var refused = false

    /** The periods the statistic card asked for. */
    private val read = ArrayList<String>()

    private fun local(iso: String) = Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString().take(16)

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        when (msg.getString("type")) {
            "energy/get_prefs" -> if (prefsRefused) done(false, null, JSONObject().put("code", "unknown_error")) else done(true, JSONObject().put("energy_sources", JSONArray(grids.map { JSONObject().put("type", "grid").put("stat_energy_from", it) }))
                .put("device_consumption", JSONArray()).put("device_consumption_water", JSONArray()).put("device_consumption_gas", JSONArray()), null)
            "energy/info" -> done(true, JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", JSONArray()), null)
            "recorder/get_statistics_metadata" -> if (refused) { refused = false; done(false, null, null) } else done(true, JSONArray().put(JSONObject().put("statistic_id", "energy:meter").put("name", "Tariff meter").put("statistics_unit_of_measurement", "kWh")), null)
            "recorder/statistics_during_period" -> if (msg.getJSONArray("types").length() > 1) { graphs += msg; done(graphAnswer != null, graphAnswer, null) } else {
                asked += local(msg.getString("start_time")) + " " + local(msg.getString("end_time"))
                if (answers) done(true, JSONObject(), null)
            }
            "recorder/statistic_during_period" -> {
                read += msg.optJSONObject("fixed_period")?.let { it.getString("start_time") + " " + it.getString("end_time") } ?: msg.getJSONObject("calendar").toString()
                done(true, JSONObject().put("change", read.size), null)
            }
            else -> done(false, null, JSONObject().put("code", "unknown_command"))
        }
    }

    /** While true no window opens, as while the page is leaving. */
    private var broken = false
    private val panel: Context by lazy {
        object : android.content.ContextWrapper(activity) {
            override fun getSystemService(name: String): Any? =
                if (broken && name == Context.WINDOW_SERVICE) throw android.view.WindowManager.BadTokenException("gone") else super.getSystemService(name)
        }
    }

    private val ctx: VitroCardContext by lazy {
        VitroCardContext(
            context = panel, haBase = FakeHaServer.BASE, store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) },
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            haConfig = { JSONObject().put("time_zone", "America/Chicago").put("location_name", "Home") },
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = ::answer, now = { now }, pageStorage = { webStorage },
        )
    }

    private val zone = java.util.TimeZone.getDefault()

    /** What Home Assistant's web UI holds on the panel. */
    private var webStorage: JSONObject? = null

    @Before
    fun anotherPanel() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
        prefs().edit().clear().commit()
    }

    @After
    fun home() {
        java.util.TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    private fun prefs() = RuntimeEnvironment.getApplication().getSharedPreferences("vitro_energy", Context.MODE_PRIVATE)

    /** What's kept, without the times beside it. */
    private fun keptChoices() = prefs().all.filterKeys { !it.startsWith("at:") }
    private fun idle() = repeat(4) { shadowOf(Looper.getMainLooper()).idle() }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun named(v: View, name: String) = all(v).first { it.isShown && it.contentDescription?.toString() == name }
    private fun tap(v: View, name: String) { assertTrue(name, named(v, name).performClick()); idle() }

    private fun picker(config: String = "") = EnergyDateSelectionCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'energy-date-selection'$config}")))
    private val compare by lazy { EnergyCompareCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'energy-compare'}"))) }

    /** Shows [cards] one over the other, [width] CSS px wide. */
    private fun show(vararg cards: View, width: Float = 500f) {
        activity.setContentView(FrameLayout(activity).apply {
            addView(LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; cards.forEach { addView(it, LinearLayout.LayoutParams(px(width), LinearLayout.LayoutParams.WRAP_CONTENT)) } })
        })
        idle()
    }

    private fun px(css: Float) = Math.round(css * ctx.dp)
    private fun css(px: Int) = Math.round(px / ctx.dp)

    private fun menu(card: EnergyDateSelectionCardView): View {
        tap(card, "Overflow menu")
        return shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow.contentView
    }

    private fun open(card: EnergyDateSelectionCardView): DateRangePicker.Layer {
        tap(card, "Select time period")
        return card.openedPicker!!.view!!
    }

    @Test
    fun theArrowsMoveThePeriodAndItsNameAtOnce() {
        val card = picker()
        show(card)
        assertEquals(listOf("Thu, Nov 12", "Now"), texts(card))
        answers = false
        tap(card, "Previous")
        assertEquals(listOf("Wed, Nov 11", "Now"), texts(card))
        assertEquals("2026-11-11T00:00 2026-11-11T23:59", asked.last())
        tap(card, "Next")
        tap(card, "Next")
        assertEquals("2026-11-13T00:00 2026-11-13T23:59", asked.last())
        tap(card, "Now")
        assertEquals(listOf("Thu, Nov 12", "Now"), texts(card))
    }

    @Test
    fun aPresetIsForEveryCardOfTheCollectionAndForTheNextTime() {
        val card = picker()
        val other = picker()
        show(card, other)
        for ((preset, said) in listOf(
            "This month" to listOf("November"), "This quarter" to listOf("Oct–Dec"), "This year" to listOf("2026"),
            "Last 7 days" to listOf("Nov 5–Nov 12"), "Last 12 months" to listOf("Dec–Nov", "2025–2026"), "Yesterday" to listOf("Wed, Nov 11"),
        )) {
            tap(open(card), preset)
            assertEquals(said + "Now", texts(card))
            assertEquals(said + "Now", texts(other))
        }
        val base = dev.glassworks.auth.OAuth.origin(FakeHaServer.BASE)
        assertEquals(mapOf("$base/period/energy_lovelace" to "yesterday"), keptChoices())
        // Yesterday never has today in it: Now forgets it.
        tap(card, "Now")
        assertEquals(mapOf("$base/period/energy_lovelace" to "today"), keptChoices())
    }

    @Test
    fun daysAreThePeriodOnceSelectTakesThem() {
        val card = picker()
        show(card)
        val before = asked.size
        val layer = open(card)
        assertFalse(layer.sheet)
        tap(layer, "Monday, November 9")
        tap(layer, "Thursday, November 5")
        assertEquals(before, asked.size)
        tap(layer, "Select")
        assertNull(card.openedPicker)
        assertEquals("2026-11-05T00:00 2026-11-09T23:59", asked.last())
        assertEquals("Nov 5–Nov 9", texts(card).first())
        assertTrue("days aren't remembered, only presets", prefs().all.isEmpty())
        // Cancel, the page behind it and Back change nothing.
        val asks = asked.size
        for (leave in listOf<(DateRangePicker.Layer) -> Unit>(
            { tap(it, "Cancel") }, { it.performClick() },
            { for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) it.dispatchKeyEvent(KeyEvent(a, KeyEvent.KEYCODE_BACK)) },
        )) {
            open(card).also { tap(it, "Tuesday, November 3"); leave(it) }
            idle()
            assertNull(card.openedPicker)
        }
        assertEquals(asks, asked.size)
    }

    @Test
    fun theRowKeepsItsHeightInASlotShorterThanItsPadding() {
        // A section's one row is 56 px, less than the row's 48 and 16 over and under it: HA's stays 48 px, in the middle.
        val card = picker()
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(px(500f), px(56f))) })
        idle()
        val previous = named(card, "Previous")
        var top = 0
        var v: View = previous
        while (v !== card) { top += v.top; v = v.parent as View }
        assertEquals(listOf(48, 4), listOf(css(previous.height), css(top)))
        assertEquals(32, css(named(card, "Now").height))
    }

    /** HA's own popover in Firefox: 466 by 538 px under the button, the first week 126 px and the footer 480 under its top. */
    @Test
    fun thePopoverIsAsBigAsHAs() {
        val card = picker()
        show(card, width = 324f)
        val layer = open(card)
        val surface = layer.getChildAt(0)
        assertEquals(listOf(466, 538), listOf(css(surface.width), css(surface.height)))
        fun at(v: View): IntArray = IntArray(2).also { v.getLocationInWindow(it) }
        val top = at(surface)
        val first = named(layer, "Sunday, November 1")
        assertEquals(listOf(163, 107), listOf(css(at(first)[0] - top[0]), css(at(first)[1] - top[1])))
        assertEquals(listOf(385, 489), named(layer, "Select").let { listOf(css(at(it)[0] - top[0]), css(at(it)[1] - top[1])) })
        assertEquals(48, css(named(layer, "Today").height))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-hdpi")
    fun aShortScreenGetsASheetWithThePresetsInARow() {
        val card = picker()
        show(card)
        val layer = open(card)
        assertTrue(layer.sheet)
        val surface = layer.getChildAt(0)
        assertEquals(listOf(960, 432), listOf(css(surface.width), css(surface.height)))
        assertEquals(css(all(layer).first { it.contentDescription == "Today" }.top), css(all(layer).first { it.contentDescription == "This year" }.top))
        tap(layer, "Yesterday")
        assertEquals("Wed, Nov 11", texts(card).first())
    }

    /** HA's sheet in Firefox at 800 by 1280: 537 px high, the presets 240 px wide beside a month in the middle of the rest. */
    @Test
    @Config(qualifiers = "w800dp-h1280dp-hdpi")
    fun aSheetWithTheRoomHasThePresetsInAListBesideTheMonth() {
        val card = picker()
        show(card)
        val layer = open(card)
        assertTrue(layer.sheet)
        val surface = layer.getChildAt(0)
        assertEquals(listOf(800, 537), listOf(css(surface.width), css(surface.height)))
        fun box(name: String): List<Int> = named(layer, name).let { v ->
            val at = IntArray(2).also { v.getLocationInWindow(it) }
            val top = IntArray(2).also { surface.getLocationInWindow(it) }
            listOf(css(at[0] - top[0]), css(at[1] - top[1]), css(v.width), css(v.height))
        }
        // "Today" is the calendar's button too, which comes after the list's.
        assertEquals(listOf(0, 0, 240, 48), box("Today"))
        assertEquals(listOf(0, 432, 240, 48), box("Last 12 months"))
        assertEquals(listOf(253, 12, 48, 48), box("Previous"))
        assertEquals(listOf(740, 12, 48, 48), box("Next"))
        assertEquals(380, box("Sunday, November 1")[0])
        tap(layer, "Yesterday")
        assertEquals("Wed, Nov 11", texts(card).first())
    }

    @Test
    fun aPickerThatCouldntOpenOpensTheNextTime() {
        val card = picker()
        show(card)
        val dialogs = org.robolectric.shadows.ShadowDialog.getShownDialogs().size
        broken = true
        tap(card, "Select time period")
        assertNull(card.openedPicker)
        assertEquals(dialogs, org.robolectric.shadows.ShadowDialog.getShownDialogs().size)
        broken = false
        assertNotNull(open(card))
    }

    @Test
    fun aNarrowerCardPutsItsButtonsInTheMenu() {
        val card = picker()
        fun shown(name: String) = all(card).any { it.isShown && it.contentDescription?.toString() == name }
        fun items(width: Float): List<String> {
            show(card, width = width)
            val m = menu(card)
            return texts(m).also { shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow.dismiss(); idle(); (card.parent as ViewGroup).removeView(card) }
        }
        assertEquals(listOf("Compare data", "Download data"), items(500f))
        assertEquals(listOf("Now", "Compare data", "Download data"), items(400f))
        assertEquals(listOf("Previous", "Next", "Now", "Compare data", "Download data"), items(300f))
        show(card, width = 300f)
        assertFalse(shown("Previous") || shown("Now"))
        assertTrue(shown("Select time period"))
    }

    @Test
    fun aComparisonBringsItsCardAndItsLinkAndButtonChangeIt() {
        val card = picker()
        show(card, compare)
        assertEquals("not there without a comparison", listOf(View.GONE, 0), listOf(compare.visibility, compare.height))
        tap(menu(card), "Compare data")
        assertTrue(compare.isShown && compare.height > 0)
        fun said() = texts(compare).single().replace('\u00A0', ' ')
        assertEquals("You are comparing the period November 12, 2026 with the period November 11, 2026 (Compare previous year)", said())
        val words = all(compare).filterIsInstance<TextView>().first { it.text.isNotEmpty() }
        fun link() {
            val text = words.text as android.text.Spanned
            text.getSpans(0, text.length, android.text.style.ClickableSpan::class.java).single().onClick(words)
            idle()
        }
        link()
        assertEquals("You are comparing the period November 12, 2026 with the period November 12, 2025 (Compare previous period)", said())
        link()
        assertTrue(said().endsWith("(Compare previous year)"))
        tap(open(card), "This week")
        assertEquals("You are comparing the period November 8, 2026 - November 14, 2026 with the period November 1, 2026 - November 7, 2026 (Compare previous year)", said())
        tap(compare, "Dismiss alert")
        assertEquals(View.GONE, compare.visibility)
        tap(menu(card), "Compare data")
        assertTrue("it still followed the collection", compare.isShown)
    }

    @Test
    fun withoutAComparisonTheCardAndItsCardModTakeNoRoom() {
        val owner = VitroView(activity, ctx.store, android.graphics.Color.BLACK)
        val config = LovelaceParser.parseCard(JSONObject().put("type", "energy-compare").put("card_mod", JSONObject().put("style", "ha-card { margin: 20px; opacity: 0.5 }")))
        assertTrue("a section of only this card isn't there", mayHideItself(config))
        for (layout in listOf("grid", null)) {
            ctx.cardLayout = layout
            val it = owner.buildCard(config, ctx, false)
            val card = picker()
            show(card, it)
            assertEquals(listOf(View.GONE, 0), listOf(it.visibility, it.height))
            tap(menu(card), "Compare data")
            // HA's has no `ha-card`: its `card_mod` matches nothing.
            assertTrue("$layout", it is EnergyCompareCardView && it.isShown && it.height > 0 && it.alpha == 1f)
            tap(it, "Dismiss alert")
            assertEquals(View.GONE, it.visibility)
        }
    }

    /** A section of only the compare card is hidden with it, and the card still follows its collection (`connectedWhileHidden`). */
    @Test
    fun theComparisonComesBackInASectionOfItsOwnThatItHides() {
        fun section(vararg cards: String) = JSONObject().put("type", "grid").put("cards", JSONArray().also { a -> cards.forEach { a.put(JSONObject(it)) } })
        val own = section("{type:'energy-compare'}")
        // The other card there is hidden by its condition, and the comparison's own view is one of two.
        val besideAHiddenCard = section("{type:'tile',entity:'light.a',visibility:[{condition:'state',entity:'light.a',state:'off'}]}", "{type:'energy-compare'}")
        for (lone in listOf(own, besideAHiddenCard)) {
            val owner = VitroView(activity, ctx.store, android.graphics.Color.BLACK)
            owner.useTestSession(haConfig = { JSONObject().put("time_zone", "America/Chicago") }, callWs = ::answer, now = { now })
            val view = JSONObject().put("type", "sections").put("title", "Energy").put("path", "energy").put("sections", JSONArray().put(section("{type:'energy-date-selection'}")).put(lone))
            val other = JSONObject().put("type", "sections").put("title", "Other").put("path", "other").put("sections", JSONArray().put(section("{type:'tile',entity:'light.a'}")))
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view).put(other))), null)
            activity.setContentView(owner)
            idle()
            val picker = all(owner).filterIsInstance<EnergyDateSelectionCardView>().single()
            val card = all(owner).filterIsInstance<EnergyCompareCardView>().single()
            val cell = generateSequence(card.parent) { it.parent }.filterIsInstance<HaGridLayout>().first()
            assertEquals("the section isn't there without a comparison", View.GONE, cell.visibility)
            for (time in 1..2) {
                tap(menu(picker), "Compare data")
                assertTrue("$time: the card and its section are there", card.isShown && cell.isShown && card.height > 0)
                tap(card, "Dismiss alert")
                assertEquals("$time: both are gone", listOf(View.GONE, View.GONE), listOf(card.visibility, cell.visibility))
            }
            // Behind another view it lets the collection go, like every energy card.
            owner.navigateToView("other")
            idle()
            assertEquals(null, card.collection)
            owner.navigateToView("energy")
            idle()
            tap(menu(picker), "Compare data")
            assertTrue("after another view", card.isShown)
            tap(card, "Dismiss alert")
        }
    }

    /** HA's `hui-card` hides a card when either says so: the card, which has no comparison, or its conditions. */
    @Test
    fun theComparisonShowsOnlyWhileItsConditionsLetItToo() {
        val owner = VitroView(activity, ctx.store, android.graphics.Color.BLACK)
        val config = LovelaceParser.parseCard(JSONObject("{type:'energy-compare',visibility:[{condition:'state',entity:'light.a',state:'on'}]}"))
        fun light(state: String) {
            ctx.store.putLocal(EntityState("light.a", state, emptyMap()))
            idle()
            shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
        }
        for (met in listOf(true, false)) {
            light(if (met) "on" else "off")
            val it = EnergyCompareCardView(ctx, config)
            val card = picker()
            show(card, owner.wrapVisibility(config, it, ctx))
            fun shown() = it.isShown && it.alpha == 1f && it.height > 0
            val at = "condition first $met"
            assertEquals("$at: nothing to say yet", View.GONE, it.visibility)
            light("on")
            assertFalse("$at: the condition alone doesn't show it", it.isShown)
            light("off")
            tap(menu(card), "Compare data")
            assertFalse("$at: the comparison alone doesn't either", it.isShown)
            light("on")
            assertTrue("$at: both do", shown())
            light("off")
            assertFalse(at, it.isShown)
            light("on")
            tap(it, "Dismiss alert")
            assertEquals("$at: dismissed", View.GONE, it.visibility)
            light("off")
            light("on")
            assertFalse("$at: and stays so", it.isShown)
            tap(menu(card), "Compare data")
            assertTrue("$at: at once with its condition met", shown())
            tap(it, "Dismiss alert")
        }
    }

    @Test
    fun aStatisticWithoutAStateOverThePickedPeriodHasItsNameAndUnit() {
        // The page can be built before Home Assistant answers: the name is asked for again with the period's data.
        // An external statistic, and an entity that's gone, which is asked about for the first time then.
        for (id in listOf("energy:meter", "sensor.gone")) {
            refused = id == "energy:meter"
            val follows = StatisticCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'statistic',entity:'$id',stat_type:'change',energy_date_selection:true}")))
            show(follows)
            assertEquals(listOf("Tariff meter", read.size.toString(), "kWh"), texts(follows))
        }
    }

    /** Energy choices have preferences of their own, and take over what an earlier version kept beside the page's storage, once (#3678). */
    @Test
    fun aChoiceFromAnEarlierVersionStays() {
        val base = dev.glassworks.auth.OAuth.origin(FakeHaServer.BASE)
        val old = RuntimeEnvironment.getApplication().getSharedPreferences("ha_page_storage", Context.MODE_PRIVATE)
        old.edit().clear().putString("kept:$base/energy-default-period-_energy_a", "this_week").putString("kept:$base/energy-combine-sources-_energy_a", "true")
            .putString("kept:$base/energy-devices-graph-chart-type", "\"pie\"").putString("kept:$base/energy-default-period-_energy_b", "next_week").commit()
        webStorage = JSONObject().put("energy-default-period-_energy_a", "today")
        repeat(2) {
            val choices = EnergyChoices(ctx)
            assertEquals("this_week", choices.period("energy_a"))
            assertEquals(true, choices.combine("energy_a"))
            assertEquals("pie", choices.shape)
            assertEquals("not a period", null, choices.period("energy_b"))
        }
        assertTrue("moved: ${old.all}", old.all.isEmpty())
        assertEquals(setOf("$base/period/energy_a", "$base/combine/energy_a", "$base/shape"), keptChoices().keys)
        // The app went after the new one was written and before the old one was removed: what's been chosen since stays.
        EnergyChoices(ctx).setPeriod("energy_a", EnergyRanges.Preset.TODAY)
        old.edit().putString("kept:$base/energy-default-period-_energy_a", "this_week").commit()
        assertEquals("today", EnergyChoices(ctx).period("energy_a"))
    }

    /** A panel that moves to another Home Assistant starts without the old one's choices, and finds them again if it goes back. */
    @Test
    fun anotherHomeAssistantHasItsOwnChoices() {
        fun at(base: String) = EnergyChoices(VitroCardContext(
            context = ctx.context, haBase = base, store = ctx.store, theme = ctx.theme, resources = emptyList(), accessToken = { null },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        ))
        val old = RuntimeEnvironment.getApplication().getSharedPreferences("ha_page_storage", Context.MODE_PRIVATE)
        old.edit().clear().putString("kept:http://192.0.2.10:8123/energy-combine-sources-_energy_a", "true").commit()
        at("http://192.0.2.10:8123").run { setPeriod("energy_a", EnergyRanges.Preset.THIS_YEAR); shape = "pie"; hiddenInPie = setOf("sensor.car"); hiddenByHour = setOf("sensor.tv") }
        at("http://192.0.2.20:8123").run {
            assertEquals(null, period("energy_a"))
            assertEquals("nor what an earlier version kept", null, combine("energy_a"))
            assertEquals(null, shape)
            assertEquals(emptySet<String>(), hiddenInPie + hiddenByHour)
        }
        at("http://192.0.2.10:8123").run {
            assertEquals(listOf<Any?>("this_year", true, "pie", setOf("sensor.car"), setOf("sensor.tv")), listOf(period("energy_a"), combine("energy_a"), shape, hiddenInPie, hiddenByHour))
        }
    }

    @Test
    fun onlyWhatTheEnergyCardsChooseIsKept() {
        val choices = EnergyChoices(ctx)
        choices.shape = "table"
        assertTrue(prefs().all.isEmpty())
        choices.hiddenInPie = setOf("sensor.car", "x".repeat(300))
        assertEquals(setOf("sensor.car"), choices.hiddenInPie)
        assertEquals("the two legends hide their own", emptySet<String>(), choices.hiddenByHour)
        prefs().edit().putString(keptChoices().keys.single(), "{}").commit()
        assertEquals("and it's checked as it's read", emptySet<String>(), choices.hiddenInPie)
        dev.glassworks.web.HaPageStorage.closed = true
        try { choices.setCombine("energy_a", true) } finally { dev.glassworks.web.HaPageStorage.closed = false }
        assertEquals("nothing after a reset", null, choices.combine("energy_a"))
    }

    @Test
    fun thePeriodStartsFromTheOneHAsWebUiHeldUntilOneIsPickedHere() {
        webStorage = JSONObject().put("energy-default-period-_energy_lovelace", "this_month").put("energy-default-period-_energy_other", "this_year")
        val card = picker()
        show(card)
        assertEquals("November", texts(card).first())
        assertTrue("it's read, never copied", prefs().all.isEmpty())
        assertEquals("this_month", EnergyChoices(ctx).period("energy_lovelace"))
        assertEquals("this_year", EnergyChoices(ctx).period("energy_other"))
        assertNull(EnergyChoices(ctx).period("energy_none"))
        tap(open(card), "Yesterday")
        assertEquals("yesterday", EnergyChoices(ctx).period("energy_lovelace"))
    }

    /** The session outlives a visit to HA's own page, where another period was picked: the way back shows it (#3595). */
    @Test
    fun aPickInHomeAssistantsPageReachesTheCardsThatAreAlreadyThere() {
        val storage = dev.glassworks.web.HaPageStorage.of(RuntimeEnvironment.getApplication())
        fun web(period: String, combine: String = "false") {
            webStorage = JSONObject().put("energy-default-period-_energy_lovelace", period).put("energy-combine-sources-_energy_lovelace", combine)
            Thread.sleep(2) // the clock's next millisecond: two picks aren't made in one
            storage.put(FakeHaServer.BASE, webStorage.toString())
        }
        web("today")
        val card = picker()
        show(card)
        val page = card.parent as View
        fun away(during: () -> Unit) { page.visibility = View.GONE; idle(); during(); page.visibility = View.VISIBLE; idle() }
        assertEquals("Thu, Nov 12", texts(card).first())
        away { web("this_year", combine = "true") }
        assertEquals("2026", texts(card).first())
        assertEquals(true, card.collection!!.combineSources)
        tap(open(card), "This month")
        away { }
        assertEquals("November", texts(card).first())
        // Days picked here aren't kept: the way back leaves them while nothing was picked there.
        val layer = open(card)
        tap(layer, "Monday, November 9"); tap(layer, "Thursday, November 5"); tap(layer, "Select")
        away { }
        assertEquals("Nov 5–Nov 9", texts(card).first())
        away { web("this_year", combine = "false") }
        assertEquals("its sources too, and the same period again is no pick", listOf<Any?>("Nov 5–Nov 9", false), listOf(texts(card).first(), card.collection!!.combineSources))
        // The page's last report comes a moment after the card is back.
        away { }
        web("yesterday")
        idle()
        assertEquals("Wed, Nov 11", texts(card).first())
    }

    /** A choice's time is kept beside it, under a name no collection's key can make. */
    @Test
    fun aCollectionWhoseKeyEndsLikeAnothersNoteKeepsItsOwnChoice() {
        val choices = EnergyChoices(ctx)
        for (key in listOf("energy_a/at", "energy_a", "energy_at:a")) choices.setPeriod(key, EnergyRanges.Preset.THIS_YEAR)
        choices.setPeriod("energy_a", EnergyRanges.Preset.THIS_WEEK)
        assertEquals(listOf("this_year", "this_week", "this_year"), listOf("energy_a/at", "energy_a", "energy_at:a").map(choices::period))
    }

    /** Home Assistant has one storage, so its last pick is the only one: here the last of the two places wins (#3595). */
    @Test
    fun thePickMadeLastWinsWhereverItWasMade() {
        var time = 1_000L
        val storage = dev.glassworks.web.HaPageStorage.of(RuntimeEnvironment.getApplication())
        fun web(vararg items: Pair<String, String>, at: Long = ++time) {
            webStorage = JSONObject(items.toMap())
            storage.put(FakeHaServer.BASE, webStorage.toString(), at)
        }
        val choices = EnergyChoices(ctx) { ++time }
        fun period() = EnergyChoices(ctx).period("energy_a")
        val key = "energy-default-period-_energy_a"
        web(key to "today")
        choices.setPeriod("energy_a", EnergyRanges.Preset.THIS_WEEK)
        repeat(2) { assertEquals("picked here after", "this_week", period()) }
        web(key to "this_year")
        repeat(2) { assertEquals("then there", "this_year", period()) }
        web(key to "today")
        assertEquals("and there again, back to what it was", "today", period())
        choices.setPeriod("energy_a", EnergyRanges.Preset.YESTERDAY)
        assertEquals("then here", "yesterday", period())
        // Storage that's gone, or that can't be read, or holds no period, isn't a pick.
        web(); assertEquals("yesterday", period())
        web(key to "today"); assertEquals("cleared and picked again", "today", period())
        choices.setPeriod("energy_a", EnergyRanges.Preset.THIS_MONTH)
        webStorage = null; assertEquals("this_month", period())
        web(key to "never"); assertEquals("this_month", period())
        // The others follow the same rule.
        choices.setCombine("energy_a", true); choices.shape = "pie"; choices.hiddenInPie = setOf("sensor.car")
        web("energy-combine-sources-_energy_a" to "false", "energy-devices-graph-chart-type" to "\"bar\"", "energy-devices-pie-hidden-stats" to "[\"sensor.tv\"]")
        assertEquals(listOf<Any?>(false, "bar", setOf("sensor.tv")), listOf(choices.combine("energy_a"), choices.shape, choices.hiddenInPie))
    }

    /** #4057, #3833: the ways a pick used to get lost. */
    @Test
    fun aPickIsJudgedByItsTimeNotByWhenTheCopyWasWritten() {
        val key = "energy-default-period-_energy_a"
        val storage = dev.glassworks.web.HaPageStorage.of(RuntimeEnvironment.getApplication())
        RuntimeEnvironment.getApplication().getSharedPreferences("ha_page_storage", Context.MODE_PRIVATE).edit().clear().commit()
        fun web(period: String?, at: Long) {
            webStorage = JSONObject().apply { if (period != null) put(key, period) }
            storage.put(FakeHaServer.BASE, webStorage.toString(), at)
        }
        fun period() = EnergyChoices(ctx).period("energy_a")
        // Picked here before the panel had any copy; then the page is opened, and a period is picked there.
        webStorage = null
        EnergyChoices(ctx) { 100 }.setPeriod("energy_a", EnergyRanges.Preset.THIS_WEEK)
        web(null, at = 200)
        assertEquals("this_week", period())
        web("this_year", at = 300)
        assertEquals("this_year", period())
        // One the first copy already had may be from before.
        webStorage = null
        RuntimeEnvironment.getApplication().getSharedPreferences("ha_page_storage", Context.MODE_PRIVATE).edit().clear().commit()
        web("today", at = 400)
        assertEquals("this_week", period())
        // Left the page at 500, picked here at 510, and the page's last report is written after that.
        EnergyChoices(ctx) { 510 }.setPeriod("energy_a", EnergyRanges.Preset.THIS_MONTH)
        web("yesterday", at = 500)
        assertEquals("this_month", period())
    }

    @Test
    fun aStatisticCardIsOverThePickedPeriodOnlyWhenItSaysSo() {
        val card = picker()
        fun statistic(more: String) = StatisticCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'statistic',entity:'sensor.in',stat_type:'change',period:{calendar:{period:'day'}}$more}")))
        val follows = statistic(",energy_date_selection:true")
        show(card, follows, statistic(""))
        // The collection's period alone, whole days up to midnight (HA's 23:59:59.999, a millisecond on).
        assertEquals(listOf("{\"period\":\"day\"}", "2026-11-12T06:00:00.000Z 2026-11-13T06:00:00.000Z"), read)
        tap(card, "Previous")
        assertEquals("2026-11-11T06:00:00.000Z 2026-11-12T06:00:00.000Z", read.last())
        assertEquals(3, read.size)
        assertTrue("3" in texts(follows))
        // No timer of its own: the collection's updates are its updates.
        assertFalse(follows.refetchPosted)
        (card.parent as View).visibility = View.INVISIBLE
        idle()
        (card.parent as View).visibility = View.VISIBLE
        idle()
        assertEquals("2026-11-11T06:00:00.000Z 2026-11-12T06:00:00.000Z", read.last())
    }

    @Test
    fun aFirstVisitShowsSeparateMetersOnceToCardsOnBothSidesOfThePicker() {
        grids = listOf("sensor.in", "sensor.night")
        val first = mutableListOf<Boolean?>()
        val last = mutableListOf<Boolean?>()
        val key = "energy_dashboard"
        val collection = ctx.session.energyCollection(key)
        fun observer(values: MutableList<Boolean?>) = object : dev.glassworks.engine.vitro.cards.EnergyCardView(
            ctx, LovelaceParser.parseCard(JSONObject("{type:'energy-sankey',collection_key:'$key'}")),
        ) {
            override fun show(d: dev.glassworks.engine.vitro.energy.EnergyData) { values.add(d.combineSources) }
        }
        show(observer(first), picker(",show_combine_sources:true,collection_key:'$key'"), observer(last))
        assertEquals(listOf(false), first)
        assertEquals(listOf(false), last)
        assertEquals(false, collection.combineSources)
        assertEquals(null, EnergyChoices(ctx).combine(key))
    }

    @Test
    fun combiningSourcesIsForTheWholeCollectionAndTheNextTime() {
        val word = "Combine sources"
        fun items(card: EnergyDateSelectionCardView) = texts(menu(card))
        val plain = picker(",collection_key:'energy_a'")
        show(plain)
        assertTrue("only when the card says so", word !in items(plain))
        val single = picker(",show_combine_sources:true,collection_key:'energy_b'")
        show(single)
        assertTrue("one meter: nothing to combine", word !in items(single))
        grids = listOf("sensor.in", "sensor.night")
        val card = picker(",show_combine_sources:true,collection_key:'energy_c'")
        val got = ArrayList<Boolean?>()
        ctx.session.energyCollection("energy_c").subscribe { got += it.combineSources }
        show(card)
        // Its sources are apart once a picker offers to combine them (the power chart's would be one).
        assertEquals(false, got.last())
        tap(menu(card), word)
        assertEquals(true, got.last())
        assertEquals("true", keptChoices().entries.single { it.key.endsWith("/combine/energy_c") }.value)
        assertEquals(true, EnergyChoices(ctx).combine("energy_c"))
        assertEquals("nobody has chosen", null, EnergyChoices(ctx).combine("energy_d"))
        // Names the filter on the page's storage takes for a credential's (#3678).
        for (key in listOf("energy_auth", "energy_session", "energy_token-room")) {
            assertEquals(null, EnergyChoices(ctx).combine(key))
            EnergyChoices(ctx).setCombine(key, true)
            assertEquals(key, true, EnergyChoices(ctx).combine(key))
            EnergyChoices(ctx).setCombine(key, false)
            assertEquals(key, false, EnergyChoices(ctx).combine(key))
        }
        // HA's web UI has chosen on this panel.
        webStorage = JSONObject().put("energy-combine-sources-_energy_d", "false")
        assertEquals(false, EnergyChoices(ctx).combine("energy_d"))
    }

    /** HA 2026.11 has no `combine_sources` option or translation (`HaChange.ENERGY_PANEL_COMBINE`). */
    @Test
    fun combineSourcesMenuIsHiddenBefore2026_12() {
        grids = listOf("sensor.in", "sensor.night")
        val oldCtx = VitroCardContext(
            context = panel, haBase = FakeHaServer.BASE, store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) },
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            haConfig = { JSONObject().put("version", "2026.11.3").put("time_zone", "America/Chicago").put("location_name", "Home") },
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = ::answer, now = { now }, pageStorage = { webStorage },
        )
        val raw = JSONObject(javaClass.getResource("locale/strings-en.json")!!.readText())
        val map = HashMap<String, String>()
        for (k in raw.keys()) if (k != "ui.panel.lovelace.components.energy_period_selector.combine_sources") map[k] = raw.getString(k)
        try {
            HaText.useClasspathEnglish = false
            HaText.install("en", map)
            val card = EnergyDateSelectionCardView(oldCtx, LovelaceParser.parseCard(JSONObject("{type:'energy-date-selection',show_combine_sources:true,collection_key:'energy_old'}")))
            show(card)
            val items = texts(menu(card))
            assertTrue("no Combine sources on 2026.11: $items", "Combine sources" !in items)
            assertTrue("no empty menu label on 2026.11: $items", items.isNotEmpty() && items.all { it.isNotBlank() })
        } finally {
            HaText.useClasspathEnglish = true
            HaText.reset()
        }
    }

    /** The home summary makes the energy collection first and knows of no choice: a picker's saved one counts all the same (#3625 review). */
    @Test
    fun aSavedChoiceCountsForACollectionMadeWithoutIt() {
        grids = listOf("sensor.in", "sensor.night")
        EnergyChoices(ctx).setCombine("energy_c", true)
        EnergyChoices(ctx).setCombine("energy_d", true)
        val got = ArrayList<Boolean?>()
        ctx.session.energyCollection("energy_c").subscribe { got += it.combineSources }
        idle()
        show(picker(",show_combine_sources:true,collection_key:'energy_c'"))
        assertEquals(true, got.last())
        // One that was chosen since on this page stays.
        val chosen = ctx.session.energyCollection("energy_d")
        chosen.setCombineSources(false)
        chosen.subscribe { got += it.combineSources }
        show(picker(",show_combine_sources:true,collection_key:'energy_d'"))
        assertEquals(false, got.last())
    }

    /**
     * Shown again with no energy data to be had, a graph asks for the period it had, as Home Assistant's does: its card keeps
     * `_energyStart` and `_energyEnd` and asks with them as it's connected (hui-statistics-graph-card.ts:140-147 and 424-431).
     */
    @Test
    fun aGraphShownAgainWithoutEnergyDataKeepsThePeriodItHad() = withGraphWork {
        val card = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'statistics-graph',entities:['sensor.in'],energy_date_selection:true}")))
        show(card)
        val had = graphs.last().toString()
        val parent = card.parent as View
        parent.visibility = View.INVISIBLE
        idle()
        prefsRefused = true
        ctx.session.energyCollection("energy_lovelace").refresh()
        idle()
        parent.visibility = View.VISIBLE
        shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
        assertEquals(had, graphs.last().toString())
    }

    @Test
    fun aStatisticsGraphIsOverThePickedPeriodByWhatSuitsIt() = withGraphWork {
        fun graph(more: String) = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'statistics-graph',entities:['sensor.in']$more}")))
        fun last() = graphs.last().let { Triple(it.getString("period"), local(it.getString("start_time")), it.optString("end_time").ifEmpty { null }?.let(::local)) }
        val card = picker()
        val following = graph(",energy_date_selection:true")
        show(card, following)
        assertEquals(Triple("hour", "2026-11-12T00:00", "2026-11-12T23:59"), last())
        assertEquals("not over its own days first", 1, graphs.size)
        val c = ctx.session.energyCollection("energy_lovelace")
        fun pick(from: String, to: String) {
            c.setPeriod(Instant.parse(from).toEpochMilli(), Instant.parse(to).toEpochMilli())
            c.refresh()
            idle()
        }
        pick("2026-11-01T05:00:00Z", "2026-12-01T05:59:59.999Z")
        assertEquals("day", last().first)
        pick("2026-01-01T06:00:00Z", "2027-01-01T05:59:59.999Z")
        assertEquals(Triple("month", "2026-01-01T00:00", "2026-12-31T23:59"), last())
        // One of its own stays; and without the option the days before now.
        show(graph(",energy_date_selection:true,period:'week'"))
        assertEquals("week", last().first)
        show(graph(""))
        assertEquals(Triple("hour", "2026-10-13T10:08", null), last())
    }

    @Test
    fun aPeriodWhoseStatisticsDontComeNeverShowsAnothers() = withGraphWork {
        fun row(start: String) = JSONObject().put("start", Instant.parse(start).toEpochMilli()).put("end", Instant.parse(start).toEpochMilli() + 3_600_000).put("mean", 20.0)
        graphAnswer = JSONObject().put("sensor.in", JSONArray().put(row("2026-11-12T12:00:00Z")).put(row("2026-11-12T13:00:00Z")))
        val card = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'statistics-graph',entities:['sensor.in'],energy_date_selection:true}")))
        // The chart is worked out on a thread of its own.
        fun settle() { idle(); awaitGraphWork(graphWork.before); idle() }
        show(card)
        settle()
        // A new one after the words: with the old one goes its zoom.
        fun chart() = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.ChartView>().single()
        assertTrue("today's", chart().isShown)
        graphAnswer = null
        val c = ctx.session.energyCollection("energy_lovelace")
        c.setPeriod(Instant.parse("2026-10-01T05:00:00Z").toEpochMilli(), Instant.parse("2026-11-01T04:59:59.999Z").toEpochMilli())
        c.refresh()
        settle()
        assertFalse(chart().isShown)
        assertEquals(listOf("Loading statistics…"), texts(card))
        // Asked again by itself, and drawn once it's there.
        graphAnswer = JSONObject().put("sensor.in", JSONArray().put(row("2026-10-05T05:00:00Z")).put(row("2026-10-06T05:00:00Z")))
        val before = graphs.size
        shadowOf(Looper.getMainLooper()).idleFor(61, TimeUnit.SECONDS)
        settle()
        assertEquals(before + 1, graphs.size)
        assertTrue(chart().isShown)
    }

    @Test
    fun aStatisticsGraphWithoutEnergyDataDrawsItsLastDays() = withGraphWork {
        prefsRefused = true
        val card = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'statistics-graph',entities:['sensor.in'],energy_date_selection:true}")))
        show(card)
        assertEquals(0, graphs.size)
        shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
        assertEquals("2026-10-13T10:08", local(graphs.single().getString("start_time")))
    }

    @Test
    fun aCardThatMayNotCompareSaysSoInItsMenu() {
        val card = picker(",disable_compare:true")
        show(card, compare)
        val m = menu(card)
        val item = named(m, "Compare data")
        assertFalse(item.isEnabled)
        item.performClick()
        idle()
        assertEquals(View.GONE, compare.visibility)
    }

    @Test
    fun aSlowPeriodSpinsAndAHiddenCardClosesItsPicker() {
        val card = picker()
        show(card)
        val spinner = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaSpinner>().first { it.layoutParams.width == ctx.px(28f) }
        answers = false
        tap(card, "Previous")
        assertFalse(spinner.isShown)
        shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
        assertTrue(spinner.isShown)
        assertNotNull(open(card))
        (card.parent as View).visibility = View.INVISIBLE
        idle()
        assertNull(card.openedPicker)
        assertEquals(View.GONE, spinner.visibility)
    }

    @Test
    fun onlyNowOnTheEnergyPanelStartsTodayBeforeOneAm() {
        val afterMidnight = Instant.parse("2026-11-12T06:30:00Z").toEpochMilli() // 00:30 in America/Chicago
        fun session(url: String) = VitroCardContext(
            context = panel, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            haConfig = { JSONObject().put("time_zone", "America/Chicago").put("location_name", "Home") },
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = ::answer,
            now = { afterMidnight }, pageUrl = { url },
        ).session
        val energy = session("${FakeHaServer.BASE}/energy/now?historyBack=1&backPath=/home")
        val other = session("${FakeHaServer.BASE}/lovelace/0")
        assertEquals("2026-11-12T00:00", local(Instant.ofEpochMilli(energy.energyCollection("energy_dashboard_now").start).toString()))
        assertEquals("2026-11-11T00:00", local(Instant.ofEpochMilli(energy.energyCollection("energy_dashboard").start).toString()))
        assertEquals("2026-11-11T00:00", local(Instant.ofEpochMilli(other.energyCollection("energy_dashboard_now").start).toString()))
    }
}
