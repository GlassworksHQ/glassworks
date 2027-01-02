/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.AutoEntitiesFilter
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.DateCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.GraphFooterView
import dev.glassworks.engine.vitro.cards.HaErrorCardView
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.cards.ShoppingListCardView
import dev.glassworks.engine.vitro.cards.ShortcutCardView
import dev.glassworks.engine.vitro.cards.SmallCardConfigs
import dev.glassworks.engine.vitro.cards.StatisticCardView
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.ToggleCommands
import dev.glassworks.engine.vitro.cards.ToggleGroupCardView
import dev.glassworks.engine.vitro.cards.featureCssColor
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.HaMasonry
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.SidebarColumnsLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.cards.LayoutCardView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Date
import java.util.TimeZone
import org.junit.Rule

/**
 * The built-in cards and `entities` rows Vitro draws natively since they stopped sending their view to HA's frontend
 * (#861): HA 2026.11's aliases, its small cards, the iframe island, the special rows, and HA's view layouts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NativeCardsAndRowsTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    /** The picture loads a test starts are all back before the next test: one in flight lands in its looper (D28). */
    private val pendingImagesBefore = dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads.get()

    @After fun imageLoadsSettle() = awaitImageLoads(pendingImagesBefore)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<Triple<String, String, JSONObject?>>()
    private val navigations = ArrayList<String>()
    private val notices = ArrayList<String>()
    private val moreInfo = ArrayList<String>()
    private val ws = ArrayList<JSONObject>()
    private var wsAnswer: (JSONObject) -> Triple<Boolean, Any?, JSONObject?> = { Triple(true, null, null) }
    private var user = JSONObject().put("id", "u1").put("is_admin", true)

    @After fun forget() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> calls += Triple(d, s, data) },
        callWs = { msg, done -> ws += msg; val (ok, r, e) = wsAnswer(msg); done(ok, r, e) },
        navigate = { navigations += it }, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haUser = { user },
        now = { NOW },
        pageUrl = { pageUrl },
        showToast = { notices += it.message },
    )

    private var pageUrl: String? = null

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun View.isShownIn(root: View): Boolean {
        var v: View? = this
        while (v != null) {
            if (v.visibility != View.VISIBLE) return false
            if (v === root) return true
            v = v.parent as? View
        }
        return true
    }
    private fun texts(v: View) = all(v).filter { it.isShownIn(v) }.flatMap(::drawnWords).filter { it.isNotEmpty() }
    private fun icons(v: View) = all(v).filterIsInstance<MdiIconView>().filter { it.isShownIn(v) }.map { it.icon }
    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf(*attrs), lastChanged = (NOW - 5 * 60_000) / 1000.0))
    private fun layout(v: View, wDp: Int, hDp: Int = 0) {
        val dp = activity.resources.displayMetrics.density
        v.measure(View.MeasureSpec.makeMeasureSpec((wDp * dp).toInt(), View.MeasureSpec.EXACTLY),
            if (hDp == 0) View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED) else View.MeasureSpec.makeMeasureSpec((hDp * dp).toInt(), View.MeasureSpec.EXACTLY))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    // ---- entities rows ----

    private fun entities(vararg rows: String) = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": [${rows.joinToString(",")}]}"""))

    /** `text-align: end` moves only a text that fits: a cut one begins at its box's own start (`entities-special-rows`, #4482). */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aCutTextOfATextRowBeginsWhereItsBoxDoes() {
        val row = entities("""{"type": "text", "name": "Guest Wi-Fi", "text": "Garden", "icon": "mdi:wifi"}""")
        val value = all(row).filterIsInstance<TextView>().single { it.text.toString() == "Garden" }
        fun left(wDp: Int): Float { layout(row, wDp); return value.layout.getLineLeft(0) }
        assertTrue("it fits: at the end", left(400) > 10f)
        assertEquals("cut", 0f, left(130), 1f)
        assertTrue("and back", left(400) > 10f)
    }

    @Test fun aButtonRowRunsItsActionFromItsButtonOnly() {
        put("light.desk", "off", "friendly_name" to "Desk")
        val c = entities("""{"type": "button", "entity": "light.desk"}""", """{"type": "button", "name": "Bed time", "action_name": "Go", "icon": "mdi:bed", "tap_action": {"action": "navigate", "navigation_path": "/lovelace/night"}}""")
        assertEquals(listOf("Desk", "Run", "Bed time", "Go"), texts(c))
        // The light toggles (HA's toggle domain default); the row itself doesn't act.
        all(c).filterIsInstance<TextView>().first { it.text == "Run" }.performClick()
        idle()
        assertEquals(listOf("light" to "turn_on"), calls.map { it.first to it.second })
        all(c).filterIsInstance<TextView>().first { it.text == "Go" }.performClick()
        assertEquals(listOf("/lovelace/night"), navigations)
        assertTrue(icons(c).contains("mdi:bed"))
    }

    @Test fun aScriptToggleStartsItWhenOffAndStopsItWhileRunning() {
        // HA's toggleEntity: turn_on unless the state is off ("closed", "locked", "off"), so a running script stops.
        put("script.wake_up", "off", "friendly_name" to "Wake up")
        val c = ButtonCardView(ctx(), card("""{"type": "button", "entity": "script.wake_up", "tap_action": {"action": "toggle"}}"""))
        c.performClick()
        idle()
        put("script.wake_up", "on", "friendly_name" to "Wake up")
        c.performClick()
        idle()
        assertEquals(listOf("script" to "turn_on", "script" to "turn_off"), calls.map { it.first to it.second })
    }

    @Test fun aCallServiceRowIsAButtonRowThatPerformsItsAction() {
        val c = entities("""{"type": "call-service", "name": "Ring", "action": "script.ring", "data": {"times": 2}}""", """{"type": "perform-action", "name": "Chime", "service": "script.chime"}""")
        assertEquals(listOf("Ring", "Run", "Chime", "Run"), texts(c))
        all(c).filterIsInstance<TextView>().filter { it.text == "Run" }.forEach { it.performClick() }
        assertEquals(listOf("script" to "ring", "script" to "chime"), calls.map { it.first to it.second })
        assertEquals(2, calls[0].third!!.optInt("times"))
    }

    @Test fun webLinksKeepNavigationInThePanelAndDownloadsOnlyShowANotice() {
        val c = entities(
            """{"type":"weblink","name":"Another view","url":"/lovelace/room","new_tab":true}""",
            """{"type":"weblink","name":"Current view","url":"/config","new_tab":false,"download":false}""",
            """{"type":"weblink","name":"Save","url":"/local/guide.pdf","download":true}""",
            """{"type":"weblink","name":"Save as","url":"https://homeassistant.local/file","new_tab":true,"download":true}""",
        )
        val links = all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoUnderlineText>()
        assertEquals(listOf("Another view", "Current view", "Save", "Save as"), links.map { it.text.toString() })
        links.forEach {
            assertTrue(it.underlineAll)
            (it.parent as View).performClick()
        }
        assertEquals(listOf("/lovelace/room", "/config"), navigations)
        assertEquals(List(2) { HaToast.unsupported().message }, notices)
        assertTrue(ws.isEmpty() && calls.isEmpty())
    }

    @Test fun aTextRowShowsItsNameAndTextAndAWeblinkNavigates() {
        val c = entities(
            """{"type": "text", "name": "Wi-Fi", "text": "Guest", "icon": "mdi:wifi"}""",
            """{"type": "weblink", "url": "/config/integrations"}""",
            """{"type": "weblink", "name": "Docs", "url": "https://www.home-assistant.io/"}""",
            // HA refuses a script URL: hui-weblink-row throws "Invalid URL", and HA's error card is the row.
            """{"type": "weblink", "url": "javascript:alert(1)"}""",
        )
        assertEquals(listOf("Wi-Fi", "Guest", "/config/integrations", "Docs", "Configuration error"), texts(c))
        assertEquals(1, all(c).count { it is dev.glassworks.engine.vitro.cards.HaErrorCardView })
        assertEquals(listOf("mdi:wifi", "mdi:link", "mdi:link", "mdi:alert-circle-outline"), icons(c))
        val docs = all(c).filterIsInstance<TextView>().first { it.text == "Docs" }
        // Underlined as GeckoView draws a link (GeckoUnderline), not by Android's own underline.
        assertTrue("a link's text is underlined", (docs as dev.glassworks.engine.vitro.ui.GeckoUnderlineText).underlineAll)
        assertTrue(docs.paintFlags and Paint.UNDERLINE_TEXT_FLAG == 0)
        (docs.parent as View).performClick()
        assertEquals(listOf("https://www.home-assistant.io/"), navigations)
    }

    // Native graphics: the line breaks need real text widths.
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun aButtonCardsLongNameWrapsAndTheCardGrowsWithIt() {
        // hui-button-card's name is a plain span: a long one wraps ("Kitchen Island / Pendant"), never "…", and the card
        // (no fixed height in masonry or a stack) is one 19.2 px line taller for each line it adds.
        put("light.short", "on", "friendly_name" to "Hall")
        put("light.long", "on", "friendly_name" to "Kitchen Island Pendant")
        val short = ButtonCardView(ctx(), card("""{"type": "button", "entity": "light.short"}"""))
        val long = ButtonCardView(ctx(), card("""{"type": "button", "entity": "light.long"}"""))
        layout(short, 110)
        layout(long, 110)
        val name = all(long).filterIsInstance<TextView>().first { it.text.toString() == "Kitchen Island Pendant" }
        assertTrue("the name wraps: ${name.lineCount} line(s)", name.lineCount >= 2)
        assertNull("no ellipsis", name.ellipsize)
        assertEquals("the whole name shows", 0, name.layout.getEllipsisCount(name.lineCount - 1))
        val dp = activity.resources.displayMetrics.density
        val extra = (long.measuredHeight - short.measuredHeight) / dp
        assertEquals("one 19.2 px line per extra line", 19.2f * (name.lineCount - 1), extra, 1f)
    }

    @Test fun aButtonsRowHasOneChipPerEntity() {
        put("light.a", "on", "friendly_name" to "Lamp A")
        put("switch.b", "off", "friendly_name" to "Fan B")
        val c = entities("""{"type": "buttons", "entities": ["light.a", {"entity": "switch.b", "name": "Fan", "show_name": true}, {"entity": "light.a", "show_icon": false, "name": "Only name"}]}""")
        // A chip without `name` and `show_name` shows its icon alone.
        assertEquals(listOf("Fan", "Only name"), texts(c))
        assertEquals(2, icons(c).size)
        val chips = all(c).filter { it.isClickable && it !is EntitiesCardView }
        chips.first().performClick()
        assertEquals(listOf("light" to "turn_off"), calls.map { it.first to it.second })
    }

    @Test fun anEntitiesCardsButtonsHeaderAndFooterSitAroundItsRows() {
        // hui-buttons-header-footer (frontend 20261125.1): a header's chips over a divider (`margin: 0 0 16px`), above
        // the card's title; a footer's under a divider (`margin: 16px 0`) below the rows. Each chip toggles on a tap
        // (always, not only HA's toggle domains as the buttons row does), a scene's turns it on, a hold opens more-info.
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        put("switch.heater", "off", "friendly_name" to "Patio Heater")
        put("scene.movie", "2026-12-08T19:00:00+00:00", "friendly_name" to "Movie Night")
        put("sensor.temp", "21.4", "friendly_name" to "Living Temperature", "unit_of_measurement" to "°C")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "title": "Living room",
            "header": {"type": "buttons", "entities": ["light.lamp", {"entity": "scene.movie", "tap_action": {"action": "more-info"}}]},
            "entities": ["light.lamp", "switch.heater"],
            "footer": {"type": "buttons", "entities": ["light.lamp", "switch.heater", {"entity": "sensor.temp", "name": "Temperature"}]}}"""))
        layout(c, 400)
        fun topIn(v: View): Int { var y = 0; var x: View? = v; while (x != null && x !== c) { y += x.top; x = x.parent as? View }; return y }
        val title = all(c).first { v -> drawnWords(v).any { it.contains("Living room") } }
        val lastRow = all(c).first { "Patio Heater" in drawnWords(it) }
        val temperature = all(c).first { "Temperature" in drawnWords(it) }
        val chips = all(c).filter { it.isClickable && it.isShownIn(c) && it !is EntitiesCardView && topIn(it) < topIn(title) }
        assertEquals("the header's two chips above the title", 2, chips.size)
        assertTrue("the footer's chips below the rows", topIn(temperature) > topIn(lastRow) + lastRow.height)
        // `.footer { margin-top: -16px }` takes back `#states`' bottom padding: the divider's 16 px, its 1 px line,
        // 16 px more and buttons-base's 8 px lie between the last row and the chips (the device run's 41 px).
        val chip = temperature.parent as View
        val density = activity.resources.displayMetrics.density
        assertEquals("16 + 1 + 16 + 8 px from the last row to the footer's chips", 41f * density,
            (topIn(chip) - (topIn(lastRow) + lastRow.height)).toFloat(), density)
        chips[0].performClick()
        chips[1].performClick()
        chip.performClick()
        // A scene's tap is `scene.turn_on` over the one it was given; a sensor's toggles too (the buttons row opens it),
        // as HA's toggleEntity does it: `turnOnOffEntity`, its own domain's `turn_off` for a state not in STATES_OFF.
        assertEquals("a light that is on turns off, a scene turns on, a sensor turns off",
            listOf("light" to "turn_off", "scene" to "turn_on", "sensor" to "turn_off"), calls.map { it.first to it.second })
    }

    @Test fun aButtonsHeaderAndFootersEntitiesAreSubscribed() {
        // Entities named only by the header or footer (and their actions' entities) are in the dashboard's
        // `subscribe_entities`: on a real HA a chip has no state, and no updates, without it.
        val json = """{"type": "entities", "entities": ["light.lamp"],
            "header": {"type": "buttons", "entities": ["scene.movie", {"entity": "light.porch", "hold_action": {"action": "more-info", "entity": "sensor.humidity"}}]},
            "footer": {"type": "buttons", "entities": [{"entity": "sensor.temp", "name": "Temperature"}]}}"""
        val refs = CardRouter.referencedEntities(LovelaceParser.parseView(0, JSONObject().put("cards", org.json.JSONArray().put(JSONObject(json)))))
        assertTrue(refs.toString(), refs.containsAll(listOf("light.lamp", "scene.movie", "light.porch", "sensor.humidity", "sensor.temp")))
    }

    @Test fun aButtonsFootersChipsHoldReRenderAndTakeANullTapAsMoreInfo() {
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        put("switch.heater", "off", "friendly_name" to "Patio Heater")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["light.lamp"],
            "footer": {"type": "buttons", "entities": ["light.lamp", {"entity": "switch.heater", "tap_action": null}]}}"""))
        layout(c, 400)
        // The footer's chips, after the row (which reads as "Reading Lamp" too).
        val chips = all(c).filter { it.isClickable && it.isShownIn(c) && (it.contentDescription == "Reading Lamp" || it.contentDescription == "Patio Heater") }.takeLast(2)
        assertEquals(listOf("Reading Lamp", "Patio Heater"), chips.map { it.contentDescription })
        // `tap_action: null` replaces the toggle HA's setConfig gives, and handleAction opens More Info for no action.
        chips[1].performClick()
        assertTrue(calls.isEmpty())
        assertEquals(listOf("switch.heater"), moreInfo)
        // A hold opens More Info.
        chips[0].performLongClick()
        idle()
        assertEquals(listOf("switch.heater", "light.lamp"), moreInfo)
        // A state change draws the chip again.
        put("light.lamp", "on", "friendly_name" to "Desk Lamp")
        idle()
        assertEquals("Desk Lamp", chips[0].contentDescription)
    }

    @Test fun anUntitledEntitiesCardsButtonsHeaderKeepsItsRowsTopPadding() {
        // With no `.card-header`, `#states` is the card's first `.card-content` and keeps its 16 px top padding (ha-card's
        // `:nth-child(1 of .card-content, .card-header)`): buttons-base's 8 px, the 1 px divider, its 16 px margin, then 16.
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["light.lamp"],
            "header": {"type": "buttons", "entities": ["light.lamp"]}}"""))
        layout(c, 400)
        fun topIn(v: View): Int { var y = 0; var x: View? = v; while (x != null && x !== c) { y += x.top; x = x.parent as? View }; return y }
        val chip = all(c).first { it.isClickable && it.contentDescription == "Reading Lamp" }
        val row = all(c).first { "Reading Lamp" in drawnWords(it) && it !== chip && it.parent !== chip }
        val density = activity.resources.displayMetrics.density
        assertEquals("the chip 16 px from the card's top", 16f * density, topIn(chip).toFloat(), density)
        assertEquals("8 + 1 + 16 + 16 px from the chip to the first row", 41f * density, (topIn(row) - (topIn(chip) + chip.height)).toFloat(), density)
    }

    @Test fun anEntitiesCardsGraphFooterSitsOverItsRowsBottomPaddingAndOpensMoreInfo() {
        // hui-graph-header-footer (frontend 20261125.1): `hui-graph-base` with no divider, a fifth of the card's width
        // tall, its top where `#states`' 16 px bottom padding starts (`.footer { margin-top: -16px }`). A tap opens the
        // graphed entity's More Info.
        put("sensor.temp", "21.4", "friendly_name" to "Living Temperature", "unit_of_measurement" to "°C")
        put("sensor.humidity", "48", "friendly_name" to "Living Humidity", "unit_of_measurement" to "%")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "title": "Climate", "entities": ["sensor.temp", "sensor.humidity"],
            "footer": {"type": "graph", "entity": "sensor.temp"}}"""))
        layout(c, 400)
        fun topIn(v: View): Int { var y = 0; var x: View? = v; while (x != null && x !== c) { y += x.top; x = x.parent as? View }; return y }
        val graph = all(c).filterIsInstance<GraphFooterView>().single()
        val lastRow = all(c).first { "Living Humidity" in drawnWords(it) }
        val density = activity.resources.displayMetrics.density
        assertEquals("the graph starts where the rows' bottom padding does", (topIn(lastRow) + lastRow.height).toFloat(), topIn(graph).toFloat(), density)
        // Inside `ha-card`'s 1 px border, as HA's is.
        val inner = c.width - c.paddingLeft - c.paddingRight
        assertEquals("as wide as the card inside its border", inner, graph.width)
        assertEquals("a fifth of that high", inner / 5f, graph.height.toFloat(), 1f)
        assertEquals("the card ends with it", c.height - c.paddingBottom, topIn(graph) + graph.height)
        graph.performClick()
        assertEquals(listOf("sensor.temp"), moreInfo)
    }

    @Test fun anUntitledEntitiesCardsGraphHeaderKeeps16pxAboveItsRowsTopPadding() {
        // `.header:not(:has(> hui-buttons-header-footer)) { margin-bottom: 16px }`, then `#states`' own 16 px top padding.
        put("sensor.humidity", "48", "friendly_name" to "Living Humidity", "unit_of_measurement" to "%")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["sensor.humidity"],
            "header": {"type": "graph", "entity": "sensor.humidity", "hours_to_show": 12, "detail": 2, "limits": {"min": 30, "max": 70}}}"""))
        layout(c, 400)
        fun topIn(v: View): Int { var y = 0; var x: View? = v; while (x != null && x !== c) { y += x.top; x = x.parent as? View }; return y }
        val graph = all(c).filterIsInstance<GraphFooterView>().single()
        val row = all(c).first { "Living Humidity" in drawnWords(it) }
        val density = activity.resources.displayMetrics.density
        assertEquals("the graph at the card's top, inside its border", c.paddingTop, topIn(graph))
        assertEquals("16 + 16 px from the graph to the first row", 32f * density, (topIn(row) - (topIn(graph) + graph.height)).toFloat(), density)
    }

    @Test fun aTitledEntitiesCardsGraphHeaderSitsAboveTheTitleAndALeadingSectionKeepsItsDivider() {
        // The graph at the card's top, 16 px over the title's `.card-header`; a leading section row under a drawn header
        // keeps its divider (`#states` isn't ha-card's first child).
        put("sensor.humidity", "48", "friendly_name" to "Living Humidity", "unit_of_measurement" to "%")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "title": "Climate",
            "header": {"type": "graph", "entity": "sensor.humidity"},
            "entities": [{"type": "section", "label": "Air"}, "sensor.humidity"]}"""))
        layout(c, 400)
        fun topIn(v: View): Int { var y = 0; var x: View? = v; while (x != null && x !== c) { y += x.top; x = x.parent as? View }; return y }
        val graph = all(c).filterIsInstance<GraphFooterView>().single()
        val title = all(c).first { v -> drawnWords(v).any { it.contains("Climate") } }
        val density = activity.resources.displayMetrics.density
        assertEquals("the graph at the card's top, inside its border", c.paddingTop, topIn(graph))
        // The same card without the header: its title sits as far under the card's top as it does here under the
        // graph's 16 px margin.
        val bare = EntitiesCardView(ctx(), card("""{"type": "entities", "title": "Climate", "entities": [{"type": "section", "label": "Air"}, "sensor.humidity"]}"""))
        layout(bare, 400)
        fun bareTopIn(v: View): Int { var y = 0; var x: View? = v; while (x != null && x !== bare) { y += x.top; x = x.parent as? View }; return y }
        val bareTitle = all(bare).first { v -> drawnWords(v).any { it.contains("Climate") } }
        assertEquals("16 px under it, then the title's header", bareTopIn(bareTitle) - bare.paddingTop + (16 * density).toInt(),
            topIn(title) - (topIn(graph) + graph.height))
        val section = all(c).filterIsInstance<TextView>().first { it.text == "Air" }.parent as ViewGroup
        assertEquals(View.VISIBLE, section.getChildAt(0).visibility)
    }

    @Test fun anUntitledGraphHeaderKeepsALeadingSectionsDivider() {
        put("sensor.humidity", "48", "friendly_name" to "Living Humidity", "unit_of_measurement" to "%")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "header": {"type": "graph", "entity": "sensor.humidity"},
            "entities": [{"type": "section", "label": "Air"}, "sensor.humidity"]}"""))
        layout(c, 400)
        val section = all(c).filterIsInstance<TextView>().first { it.text == "Air" }.parent as ViewGroup
        assertEquals(View.VISIBLE, section.getChildAt(0).visibility)
    }

    @Test fun aGraphFootersEntityIsSubscribed() {
        val json = """{"type": "entities", "entities": ["light.lamp"], "footer": {"type": "graph", "entity": "sensor.temp"},
            "header": {"type": "graph", "entity": "number.level"}}"""
        val refs = CardRouter.referencedEntities(LovelaceParser.parseView(0, JSONObject().put("cards", org.json.JSONArray().put(JSONObject(json)))))
        assertTrue(refs.toString(), refs.containsAll(listOf("light.lamp", "sensor.temp", "number.level")))
    }

    @Test fun aLeadingSectionRowUnderAButtonsHeaderKeepsItsDivider() {
        // HA hides the first section row's divider and its label's top margin only while `#states` is ha-card's first
        // child (`#states:first-child > div:first-child > hui-section-row::part(...)`): a header's `.header-footer` before
        // it keeps both, as a title's `.card-header` does.
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "header": {"type": "buttons", "entities": ["light.lamp"]},
            "entities": [{"type": "section", "label": "Lights"}, "light.lamp"]}"""))
        layout(c, 400)
        val section = all(c).filterIsInstance<TextView>().first { it.text == "Lights" }.parent as ViewGroup
        assertEquals("the section's divider shows under a header", View.VISIBLE, section.getChildAt(0).visibility)
    }

    @Test fun anEmptyTapOrHoldActionOnAButtonsChipRunsNothing() {
        // HA's handleAction with `{}`: an action config with no `action` is no case, so nothing runs; and `hasAction({})`
        // binds a hold, so a long press doesn't fall back to the tap either.
        put("light.lamp", "on", "friendly_name" to "Reading Lamp")
        put("switch.heater", "off", "friendly_name" to "Patio Heater")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": ["light.lamp"],
            "footer": {"type": "buttons", "entities": [{"entity": "light.lamp", "tap_action": {}}, {"entity": "switch.heater", "hold_action": {}}]}}"""))
        layout(c, 400)
        val chips = all(c).filter { it.isClickable && it.isShownIn(c) && (it.contentDescription == "Reading Lamp" || it.contentDescription == "Patio Heater") }.takeLast(2)
        assertEquals(listOf("Reading Lamp", "Patio Heater"), chips.map { it.contentDescription })
        chips[0].performClick()
        assertTrue("an empty tap runs nothing: $calls $moreInfo", calls.isEmpty() && moreInfo.isEmpty())
        assertTrue("an empty hold is a hold", chips[1].performLongClick())
        idle()
        assertTrue("an empty hold runs nothing: $calls $moreInfo", calls.isEmpty() && moreInfo.isEmpty())
    }

    @Test fun aConditionalRowShowsWhileItsConditionsHoldAndLeavesNoGap() {
        put("light.a", "off", "friendly_name" to "Lamp")
        put("sensor.t", "21", "friendly_name" to "Temp", "unit_of_measurement" to "°C")
        val c = entities(
            """{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.a", "state": "on"}], "row": {"entity": "sensor.t"}}""",
            """{"type": "text", "name": "Note", "text": "Hi"}""",
        )
        layout(c, 400)
        assertEquals(listOf("Note", "Hi"), texts(c))
        val note = all(c).filterIsInstance<TextView>().first { it.text == "Note" }.parent as View
        assertEquals("the first shown row has no gap above it", 0, (note.layoutParams as ViewGroup.MarginLayoutParams).topMargin)
        put("light.a", "on", "friendly_name" to "Lamp")
        idle()
        assertTrue(texts(c).containsAll(listOf("Temp", "Note")))
        assertEquals(Math.round(8 * activity.resources.displayMetrics.density).toInt(), (note.layoutParams as ViewGroup.MarginLayoutParams).topMargin)
    }

    // ---- aliases ----

    @Test fun entityButtonIsTheButtonCardAndSectionIsHasErrorCard() {
        assertEquals(HaCardSize.of(card("""{"type": "button", "entity": "light.a"}""")), HaCardSize.of(card("""{"type": "entity-button", "entity": "light.a"}""")), 0.0)
        assertEquals(HaGridSize(6, 2), HaGridSize.of(card("""{"type": "entity-button", "entity": "light.a"}""")))
        assertEquals("Configuration error", dev.glassworks.engine.vitro.cards.SmallCardConfigs.SECTION_CARD_ERROR)
        val err = HaErrorCardView(ctx(), dev.glassworks.engine.vitro.cards.SmallCardConfigs.SECTION_CARD_ERROR)
        assertEquals(listOf("Configuration error"), texts(err))
        assertEquals(listOf("mdi:alert-circle-outline"), icons(err))
        user = JSONObject().put("id", "u2").put("is_admin", false)
        assertTrue("other users see the icon alone", texts(HaErrorCardView(ctx(), "x")).isEmpty())
    }

    @Test fun aShoppingListCardShowsTheShoppingListOrTheFirstListByName() {
        put("todo.zeta", "2", "friendly_name" to "Zeta")
        put("todo.alpha", "1", "friendly_name" to "Alpha")
        assertEquals("todo.alpha", ShoppingListCardView.pick(store.all().values))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "todo.zeta").put("pl", "shopping_list"))
            .put(JSONObject().put("ei", "todo.alpha").put("pl", "local_todo"))))
        assertEquals("the Shopping list integration's list among several", "todo.zeta", ShoppingListCardView.pick(store.all().values))
        val v = ShoppingListCardView(ctx(), card("""{"type": "shopping-list"}"""))
        assertEquals(1, v.childCount)
    }

    // ---- small cards ----

    @Test fun aBlankLayoutTypeIsNone() {
        // `layout_type:` with nothing after it is a null: layout-card then uses HA's own masonry view, as without the key.
        val view = VitroView(activity, store, Color.BLACK).apply { useTestSession() }
        fun drawn(type: String) = view.buildCard(card("""{"type": "custom:layout-card", $type "cards": [{"type": "tile", "entity": "light.a"}]}"""), ctx(), false)
        for (none in listOf("", """"layout_type": null,""")) assertTrue(none, all(drawn(none)).any { it is dev.glassworks.engine.vitro.cards.MasonryLayoutCard })
        assertTrue(all(drawn(""""layout_type": "masonry",""")).any { it is LayoutCardView })
    }

    // hui-statistic-card.ts:155–157,268–273. A type is required, but the unit defaults to the entity's.
    @Test fun blankStatisticTypeIsRejected() {
        val c = card("""{"type":"statistic","entity":"sensor.energy","period":{"calendar":{"period":"month"}},"stat_type":null}""")
        val view = VitroView(activity, store, Color.BLACK).apply { useTestSession() }
        val rendered = view.buildCard(c, ctx(), false)
        idle()
        assertFalse(ws.any { it.optString("type") == "recorder/statistic_during_period" })
        assertTrue(all(rendered).any { it is HaErrorCardView })
        assertEquals("Statistic type must be specified", SmallCardConfigs.statisticError(c))
    }

    @Test fun blankStatisticUnitUsesTheEntityUnit() {
        put("sensor.energy", "10", "friendly_name" to "Energy", "unit_of_measurement" to "kWh", "state_class" to "total_increasing")
        wsAnswer = { m ->
            if (m.optString("type") == "recorder/statistic_during_period") Triple(true, JSONObject().put("change", 12.5), null)
            else Triple(true, JSONArray(), null)
        }
        val v = StatisticCardView(ctx(), card("""{"type":"statistic","entity":"sensor.energy","stat_type":"change",
            "period":{"calendar":{"period":"month"}},"unit":null}"""))
        idle()
        assertEquals(listOf("Energy", "12.5", "kWh"), texts(v))
    }

    // hui-iframe-card.ts:55,71–84,125. Only allow uses ?? instead of a truthiness check.
    @Test fun blankIframeUrlShowsTheConfigErrorWithoutOpeningAPage() {
        val raw = """{"type":"iframe","url":null}"""
        assertEquals("URL required", SmallCardConfigs.iframeError(card(raw)))
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards":[$raw]}"""))
        assertNull(WebFallback.viewReason(view))
        assertNull(WebFallback.haIframeReason(view, FakeHaServer.BASE))
    }

    @Test fun blankIframeRatioAndPermissionsUseTheDefaults() {
        fun frame(allow: String) = IframeCardView(ctx(), card(
            """{"type":"iframe","url":"https://example.com/","aspect_ratio":null,"allow":$allow}"""))
        val v = frame("null")
        assertEquals(0.5f, v.ratio)
        assertTrue(v.html.contains("allow=\"fullscreen\""))
        assertTrue(frame("\"\"").html.contains("allow=\"\""))
    }

    // auto-entities v1.16.1 main.ts:169 writes the matches to "entities" for a blank card_param.
    @Test fun blankAutoEntitiesParamUsesEntitiesInBothRoutingAndRendering() {
        put("light.desk", "on")
        val c = card("""{"type":"custom:auto-entities","card_param":null,
            "card":{"type":"entities"},"filter":{"include":[{"entity_id":"light.desk"}]}}""")
        val matches = AutoEntitiesFilter.evaluate(c.raw, store.ordered(), store::get)
        val matched = AutoEntitiesFilter.innerCard(c.raw, matches)
        assertEquals("light.desk", matched.raw.optJSONArray("entities")?.optJSONObject(0)?.optString("entity"))
        assertNull(WebFallback.cardReason(c))
        c.raw.put("entities", JSONArray().put("cover.new"))
        assertNull(WebFallback.cardReason(c))
        c.raw.put("entities", JSONArray().put(JSONObject().put("type", "custom:banner-row")))
        assertTrue(WebFallback.cardReason(c).orEmpty().contains("custom:banner-row"))
        // Unlike built-ins, custom cards keep arbitrary keys. Only the generated field may be dropped.
        val custom = card("""{"type":"custom:auto-entities","card_param":null,"entities":["light.desk"],
            "card":{"type":"custom:row-list","null":"kept"}}""")
        assertEquals("kept", CardRouter.producedCards(custom).single().value.raw.opt("null"))
    }

    /** A theme with a color under the word a blank option could be read as, and its own `red`, which is a name of HA's. */
    private fun nullColorContext(): VitroCardContext {
        val base = ctx()
        val theme = base.theme.copy(vars = base.theme.vars + ("null-color" to "#ff0000") + ("red-color" to "#00ff00"))
        return VitroCardContext(base.session, base.scope.withTheme(theme))
    }

    /** `color: "null"` as a word isn't blank: HA's computeCssColor hands it to the browser as it is, so HA's page draws the card. */
    private fun assertTheWordNullIsTheBrowsers(json: (String) -> String) {
        assertNull("blank", WebFallback.cardReason(card(json("null"))))
        assertTrue(WebFallback.cardReason(card(json("\"null\""))).orEmpty().contains("color"))
    }

    // hui-area-card.ts:662–664, hui-gauge-card.ts:295–297,343–345 and hui-cover-position-card-feature.ts:121–123.
    @Test fun blankAreaColorDoesNotResolveTheThemeColorNamedNull() {
        val context = nullColorContext()
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "kitchen").put("name", "Kitchen").put("icon", "mdi:stove")))
        fun json(color: String) = """{"type":"area","area":"kitchen","color":$color}"""
        fun tint(color: String): Int {
            val v = AreaCardView(context, card(json(color)))
            return all(v).filterIsInstance<MdiIconView>().first { it.icon == "mdi:stove" }.tintColor
        }
        assertEquals(context.theme.stateIconColor, tint("null"))
        assertEquals("a name of HA's is the theme's", Color.GREEN, tint("\"red\""))
        assertTheWordNullIsTheBrowsers(::json)
    }

    @Test fun blankGaugeColorUsesInfoForTheArcAndNeedle() {
        val context = nullColorContext()
        fun json(color: String) = """{"type":"gauge","entity":"sensor.power","color":$color}"""
        fun gauge(color: String) = GaugeCardView(context, card(json(color)))
        val blank = gauge("null")
        val info = gauge("\"\"").severityOf(10.0)
        assertEquals(info, blank.severityOf(10.0))
        assertEquals(info, blank.levels().single().color)
        assertEquals("a name of HA's is the theme's", Color.GREEN, gauge("\"red\"").severityOf(10.0))
        assertTheWordNullIsTheBrowsers(::json)
    }

    @Test fun blankTileColorLeavesTheCoverPositionColorToTheState() {
        val context = nullColorContext()
        fun json(value: String) = """{"type":"tile","entity":"cover.office",
            "features":[{"type":"cover-position"}],"color":$value}"""
        fun color(value: String) = TileCardView(context, card(json(value))).featureCssColor()
        assertNull(color("null"))
        assertEquals("a name of HA's is the theme's", Color.GREEN, color("\"red\""))
        assertTheWordNullIsTheBrowsers(::json)
    }

    @Test fun aStatisticCardAsksTheRecorderForItsPeriodAndShowsTheValue() {
        put("sensor.energy", "10", "friendly_name" to "Energy", "unit_of_measurement" to "kWh", "state_class" to "total_increasing")
        wsAnswer = { m ->
            if (m.optString("type") == "recorder/statistic_during_period") Triple(true, JSONObject().put("change", 12.5), null)
            else Triple(true, JSONArray(), null)
        }
        val v = StatisticCardView(ctx(), card("""{"type": "statistic", "entity": "sensor.energy", "stat_type": "change", "period": {"calendar": {"period": "month"}}}"""))
        idle()
        val call = ws.first { it.optString("type") == "recorder/statistic_during_period" }
        assertEquals("sensor.energy", call.optString("statistic_id"))
        assertEquals("month", call.optJSONObject("calendar")!!.optString("period"))
        assertEquals(listOf("Energy", "12.5", "kWh"), texts(v))
        v.performClick()
        assertEquals(listOf("sensor.energy"), moreInfo)
        // No value for the period: `?`.
        wsAnswer = { m -> if (m.optString("type") == "recorder/statistic_during_period") Triple(true, JSONObject().put("change", JSONObject.NULL), null) else Triple(true, JSONArray(), null) }
        val empty = StatisticCardView(ctx(), card("""{"type": "statistic", "entity": "sensor.energy", "stat_type": "change", "period": {"rolling_window": {"duration": {"days": 1}}}}"""))
        idle()
        assertTrue(texts(empty).contains("?"))
        assertNotNull(ws.last { it.optString("type") == "recorder/statistic_during_period" }.optJSONObject("rolling_window"))
        // ha-state-icon renders nothing without a state or an icon, and its box takes no width: the name has the header.
        val icon = all(v).filterIsInstance<MdiIconView>().single()
        assertEquals(View.VISIBLE, icon.visibility)
        store.applyCompressedEvent(JSONObject().put("r", JSONArray().put("sensor.energy")))
        idle()
        assertEquals(View.GONE, icon.visibility)
        // An external statistic opens nothing.
        assertFalse(StatisticCardView(ctx(), card("""{"type": "statistic", "entity": "sensor:energy", "stat_type": "max", "period": {}}""")).isClickable)
        assertEquals(HaGridSize(6, 2), HaGridSize.of(card("""{"type": "statistic", "entity": "sensor.energy", "stat_type": "mean", "period": {"calendar": {"period": "day"}}}""")))
        assertEquals(HaGridSize(6, 1), HaGridSize.of(card("""{"type": "statistic", "entity": "sensor.energy"}""")))
    }

    @Test fun aDateCardWritesTodayInTheServersZone() {
        // The expected text is English: pin the locale, whatever the host's is.
        val saved = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.US)
        try { dateCardText() } finally { java.util.Locale.setDefault(saved) }
    }

    private fun dateCardText() {
        val v = DateCardView(ctx(), card("""{"type": "date", "time_zone": "America/Chicago", "title": "Today"}"""))
        assertEquals(TimeZone.getTimeZone("America/Chicago"), v.zone())
        // 2026-11-12 10:08 in Chicago, HA's `weekday: long, day: numeric, month: long`.
        assertEquals("Thursday, November 12", v.textAt(Date(NOW)))
        assertTrue(texts(v).containsAll(listOf("Today", "Thursday, November 12")))
        val parts = DateCardView(ctx(), card("""{"type": "date", "time_zone": "America/Chicago", "date_format": ["day-2-digit", "separator-slash", "month-2-digit", "separator-new-line", "year-numeric"]}"""))
        assertEquals("12/11\n2026", parts.textAt(Date(NOW)))
        val large = card("""{"type": "date", "date_size": "large"}""")
        for ((version, size) in listOf("2026.12.4" to HaGridSize(6, 2), "2027.1.0b0" to HaGridSize(12, 3)))
            assertEquals(version, size, HaGridSize.of(large, haConfig = JSONObject().put("version", version)))
        assertEquals(1.0, HaCardSize.of(card("""{"type": "date"}""")), 0.0)
    }

    @Test fun aPlantStatusCardShowsItsReadingsAndTheProblemsInRed() {
        put("sensor.fern_moisture", "41", "friendly_name" to "Moisture", "unit_of_measurement" to "%")
        put("plant.fern", "problem", "friendly_name" to "Fern", "moisture" to 41, "temperature" to 19.5, "battery" to 80,
            "problem" to "temperature low", "unit_of_measurement_dict" to mapOf("moisture" to "%", "temperature" to "°C", "battery" to "%"),
            "sensors" to mapOf("moisture" to "sensor.fern_moisture"))
        val v = PlantStatusCardView(ctx(), card("""{"type": "plant-status", "entity": "plant.fern"}"""))
        assertEquals(listOf("Fern", "41", "%", "19.5", "°C", "80", "%"), texts(v))
        assertEquals(listOf("mdi:water-percent", "mdi:thermometer", "mdi:battery-80"), icons(v))
        val temp = all(v).filterIsInstance<TextView>().first { it.text.toString() == "19.5" }
        assertEquals(0xFFDB4437.toInt(), temp.currentTextColor)
        // A reading opens its sensor.
        (all(v).filterIsInstance<TextView>().first { it.text.toString() == "41" }.parent as View).performClick()
        assertEquals(listOf("sensor.fern_moisture"), moreInfo)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aNarrowPlantStatusCardRunsItsReadingsIntoThePaddingAndWrapsTheUnit() {
        // hui-plant-status-card at 150 px: the readings are flex items that can't shrink under their content, so they
        // sit side by side from the start and the last runs into the right padding; "µS/cm" wraps in its column, and
        // the name wraps too. Nothing is cut.
        put("plant.fern", "ok", "friendly_name" to "Window Fern", "moisture" to 12, "temperature" to 21.5, "brightness" to 1830,
            "conductivity" to 410, "problem" to "none",
            "unit_of_measurement_dict" to mapOf("moisture" to "%", "temperature" to "°C", "brightness" to "lx", "conductivity" to "µS/cm"))
        val v = PlantStatusCardView(ctx(), card("""{"type": "plant-status", "entity": "plant.fern"}"""))
        val dp = v.resources.displayMetrics.density
        v.measure(View.MeasureSpec.makeMeasureSpec((150 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val tvs = all(v).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }
        for (tv in tvs) assertEquals(tv.text.toString(), 0, tv.layout.getEllipsisCount(tv.layout.lineCount - 1))
        assertEquals(2, tvs.single { it.text.toString() == "Window Fern" }.lineCount)
        val unit = tvs.single { it.text.toString() == "µS/cm" }
        assertEquals(2, unit.lineCount)
        // Side by side, none over another, and the last one inside the card.
        val cells = listOf("12", "21.5", "1830", "410").map { t -> tvs.single { it.text.toString() == t }.parent as View }
        cells.zipWithNext().forEach { (a, b) -> assertTrue("${a.right} > ${b.left}", a.right <= b.left) }
        val row = cells.last().parent as View
        assertTrue(cells.last().right > row.width - row.paddingRight)
        assertTrue(cells.last().right <= row.width)
        // At 500 px every reading fits: one line each, spread apart.
        v.measure(View.MeasureSpec.makeMeasureSpec((500 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        for (tv in tvs.filter { it.text.toString() != "Window Fern" }) {
            assertEquals("${tv.text} in ${tv.width} of ${(tv.parent as View).width}, desired ${android.text.Layout.getDesiredWidth(tv.text, tv.paint)}", 1, tv.lineCount)
        }
    }

    @Test fun aPlantStatusRowShrinksAsCssFlexDoes() {
        // Under their content (min) the readings overflow; above it each gives up the overflow in proportion to its
        // width, and one held at its min leaves the rest to the others.
        fun shrink(basis: List<Float>, min: List<Float>, avail: Float) =
            dev.glassworks.engine.vitro.cards.PlantReadingsRow.flexShrink(basis.toFloatArray(), min.toFloatArray(), avail).toList()
        assertEquals(listOf(24f, 27f, 35f, 24f), shrink(listOf(24f, 27f, 35f, 40f), listOf(24f, 27f, 35f, 24f), 84f))
        assertEquals(listOf(5f, 10f), shrink(listOf(10f, 20f), listOf(0f, 0f), 15f))
        assertEquals(listOf(9f, 11f), shrink(listOf(10f, 30f), listOf(9f, 0f), 20f))
        assertEquals(listOf(10f, 30f), shrink(listOf(10f, 30f), listOf(0f, 0f), 50f))
    }

    @Test fun aNullToggleGroupTitleLeavesTheStateAsTheOnlyLine() {
        put("light.a", "off")
        val v = ToggleGroupCardView(ctx(), card("""{"type":"toggle-group","entities":["light.a"],"title":null}"""))
        assertEquals(listOf("All off"), texts(v))
        assertTrue(all(v).any { it.contentDescription == "Turn all on" })
        put("light.a", "on")
        idle()
        assertEquals(listOf("All on"), texts(v))
        assertTrue(all(v).any { it.contentDescription == "Turn all off" })
    }

    @Test fun aNullToggleGroupMemberNeverBecomesAnEntityNamedNull() {
        put("light.a", "on")
        val config = card("""{"type":"toggle-group","entities":[{"entity":null},{"entity":"light.a"}]}""")
        val view = ToggleGroupCardView(ctx(), config)
        assertEquals(listOf("All on"), texts(view))
        all(view).single { it.contentDescription == "Turn all off" }.performClick()
        assertEquals("""["light.a"]""", calls.single().third!!.getJSONArray("entity_id").toString())
    }

    private fun graphRequest(period: Any? = null, unit: Any? = null): JSONObject {
        ws.clear()
        val raw = JSONObject("""{"type":"statistics-graph","entities":["sensor.temperature","sensor.other"]}""")
            .put("period", period).put("unit", unit)
        activity.setContentView(StatisticsGraphCardView(ctx(), LovelaceParser.parseCard(raw)))
        idle()
        return ws.single { it.getString("type") == "recorder/statistics_during_period" }
    }

    // Core rejects null and "", which HA's card sent until home-assistant/frontend#57214 (#2440, #2441).
    @Test fun aBlankStatisticsGraphPeriodIsAskedByTheHour() {
        assertEquals("hour", graphRequest(period = JSONObject.NULL).get("period"))
        assertEquals("hour", graphRequest().get("period"))
        assertEquals("hour", graphRequest(period = "auto").get("period"))
        assertEquals("day", graphRequest(period = "day").get("period"))
        assertEquals("hour", graphRequest(period = "").get("period"))
    }

    @Test fun aNullStatisticsGraphUnitDoesNotSelectTheLiteralStringNull() {
        val metadata = JSONArray("""[
            {"statistic_id":"sensor.temperature","unit_class":"temperature","display_unit_of_measurement":"°C"},
            {"statistic_id":"sensor.other","unit_class":"length","display_unit_of_measurement":"null"}
        ]""")
        put("sensor.other", "1", "unit_of_measurement" to "null")
        wsAnswer = { Triple(true, metadata, null) }
        val units = graphRequest(unit = JSONObject.NULL).getJSONObject("units")
        assertEquals("°C", units.getString("temperature"))
        assertFalse(units.has("length"))
    }

    @Test fun aToggleGroupTurnsItsEntitiesOnOrOffTogether() {
        put("light.a", "off"); put("light.b", "off")
        val v = ToggleGroupCardView(ctx(), card("""{"type": "toggle-group", "title": "Lights", "entities": ["light.a", "light.b"]}"""))
        assertEquals(listOf("Lights", "All off"), texts(v))
        all(v).first { it.contentDescription == "Turn Lights on" }.performClick()
        assertEquals(Triple("light", "turn_on", "[\"light.a\",\"light.b\"]"), calls.single().let { Triple(it.first, it.second, it.third!!.optJSONArray("entity_id").toString()) })
        put("light.a", "on")
        idle()
        assertEquals(listOf("Lights", "1 of 2 on"), texts(v))
        assertNotNull(all(v).firstOrNull { it.contentDescription == "Turn Lights off" })
        assertEquals("press", ToggleCommands.toggleAction("button", false))
        assertEquals("close_cover", ToggleCommands.toggleAction("cover", false))
    }

    @Test fun aShortcutShowsItsLabelOrItsActionsDefault() {
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "kitchen").put("name", "Kitchen").put("icon", "mdi:stove")))
        val nav = ShortcutCardView(ctx(), card("""{"type": "shortcut", "description": "Lights and blinds", "tap_action": {"action": "navigate", "navigation_path": "/config/areas/area/kitchen"}}"""))
        assertEquals(listOf("Kitchen", "Lights and blinds"), texts(nav))
        assertEquals(listOf("mdi:stove"), icons(nav))
        nav.performClick()
        assertEquals(listOf("/config/areas/area/kitchen"), navigations)
        val plain = ShortcutCardView(ctx(), card("""{"type": "shortcut", "label": "Nothing"}"""))
        assertFalse("no action: not a button", plain.isClickable)
        assertEquals(listOf("mdi:link"), icons(plain))
        assertEquals(listOf("Assist"), texts(ShortcutCardView(ctx(), card("""{"type": "shortcut", "tap_action": {"action": "assist"}}"""))))
    }

    @Test fun aBlankShortcutLabelKeepsTheActionsNameForSightAndSpeech() {
        val shortcut = ShortcutCardView(ctx(), card("""{"type":"shortcut","tap_action":{"action":"assist"},"label":null}"""))
        assertEquals(listOf("Assist"), texts(shortcut))
        assertEquals("Assist", shortcut.contentDescription)
    }

    @Test fun aBlankShortcutIconKeepsTheActionsIcon() {
        val shortcut = ShortcutCardView(ctx(), card("""{"type":"shortcut","tap_action":{"action":"assist"},"icon":null}"""))
        assertEquals(listOf("mdi:microphone"), icons(shortcut))
    }

    @Test fun aBlankShortcutDescriptionAddsNoSecondLine() {
        for (description in listOf("null", "\"\"")) {
            val shortcut = ShortcutCardView(ctx(), card("""{"type":"shortcut","label":"Kitchen","description":$description}"""))
            assertEquals(listOf("Kitchen"), texts(shortcut))
            assertEquals(1, all(shortcut).filterIsInstance<TextView>().count { it.isShownIn(shortcut) })
        }
    }

    @Test fun aBlankShortcutColorCannotSelectAThemeColorNamedNull() {
        val base = ctx()
        val theme = base.theme.copy(vars = base.theme.vars + ("null-color" to "#ff0000"))
        val themed = VitroCardContext(base.session, base.scope.withTheme(theme))
        val shortcut = ShortcutCardView(themed, card("""{"type":"shortcut","color":null}"""))
        assertEquals(theme.primaryColor, all(shortcut).filterIsInstance<MdiIconView>().single().tintColor)
    }

    @Test fun anAlertCardWashesTheCardWhileItsEntityAlerts() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "binary_sensor.door").put("ai", "hall"))))
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "hall").put("name", "Hall")))
        put("binary_sensor.door", "off", "friendly_name" to "Door", "device_class" to "door")
        val v = AlertCardView(ctx(), card("""{"type": "alert", "entity": "binary_sensor.door"}"""))
        assertEquals("Door", texts(v).first())
        assertTrue(texts(v)[1], texts(v)[1].endsWith(" · 5 min. ago · Hall"))
        put("binary_sensor.door", "on", "friendly_name" to "Door", "device_class" to "door")
        idle()
        assertTrue(AlertCardView.isAlertActive(store["binary_sensor.door"]!!))
        assertEquals("now", AlertCardView.shortRelative(NOW, NOW))
        assertEquals("2 hr. ago", AlertCardView.shortRelative(NOW - 2 * 3_600_000, NOW))
        assertEquals("yesterday", AlertCardView.shortRelative(NOW - 26 * 3_600_000, NOW))
        v.performClick()
        assertEquals(listOf("binary_sensor.door"), moreInfo)
    }

    /**
     * hui-alert-card renders `nothing` without a state object, and its hui-card stays: a sections cell keeps its place
     * (HA's capture of t-alert-added-to-removed: one 246 × 56 slot, empty), a masonry column gets no height from it.
     */
    @Test fun anAlertCardWithoutItsEntityKeepsItsCellEmpty() {
        put("binary_sensor.door", "on", "friendly_name" to "Door", "device_class" to "door")
        val v = AlertCardView(ctx(), card("""{"type": "alert", "entity": "binary_sensor.door"}"""))
        idle()
        store.applyCompressedEvent(JSONObject().put("r", JSONArray().put("binary_sensor.door")))
        idle()
        assertEquals("its place stays", View.VISIBLE, v.visibility)
        val dp = activity.resources.displayMetrics.density
        layout(v, 300, 56)
        assertEquals((56 * dp).toInt(), v.measuredHeight)
        val bmp = android.graphics.Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        assertTrue("nothing drawn", (0 until bmp.width step 8).all { x -> (0 until bmp.height step 8).all { y -> bmp.getPixel(x, y) == Color.TRANSPARENT } })
        assertFalse("no ha-card to tap", v.performClick())
        assertTrue(moreInfo.isEmpty())
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, v.importantForAccessibility)
        assertFalse("no control for keys", v.isFocusable)
        layout(v, 300)
        assertEquals("no height outside a grid cell", 0, v.measuredHeight)
        // Back: the card fills its place again, as a fresh one does.
        put("binary_sensor.door", "on", "friendly_name" to "Door", "device_class" to "door")
        idle()
        layout(v, 300, 56)
        assertEquals("Door", texts(v).first())
        assertTrue("a control again", v.isFocusable && v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_AUTO)
        assertEquals("Door", v.contentDescription)
        v.performClick()
        assertEquals(listOf("binary_sensor.door"), moreInfo)
    }

    // ---- iframe ----

    @Test fun anIframePageHoldsOnlyTheFrameWithHasSandboxAndAllow() {
        val v = IframeCardView(ctx(), card("""{"type": "iframe", "url": "/local/plan.html", "aspect_ratio": "16:9", "allow": "fullscreen; camera"}"""))
        assertEquals("${FakeHaServer.BASE}/local/plan.html", v.url)
        assertEquals(9f / 16f, v.ratio!!, 0.0001f)
        assertTrue(v.html, v.html.contains("""<iframe src="${FakeHaServer.BASE}/local/plan.html" sandbox=" ${IframeCardView.SANDBOX}" allow="fullscreen; camera">"""))
        val open = IframeCardView(ctx(), card("""{"type": "iframe", "url": "https://example.com/", "disable_sandbox": true, "allow_open_top_navigation": true}"""))
        assertFalse(open.html.contains("sandbox="))
        assertTrue(IframeCardView.sandboxOf(JSONObject().put("allow_open_top_navigation", true))!!.startsWith("allow-top-navigation-by-user-activation "))
        assertEquals(0.5f, IframeCardView.aspect(null)!!, 0f)
        assertEquals(0.75f, IframeCardView.aspect("75%")!!, 0f)
        assertEquals(HaGridSize(null, 4), HaGridSize.of(card("""{"type": "iframe", "url": "x"}""")))
        assertEquals(4.0, HaCardSize.of(card("""{"type": "iframe", "url": "x", "aspect_ratio": "75%"}""")), 0.0)
    }

    // ---- view layouts ----

    @Test fun masonryColumnsAndPlacementFollowHomeAssistant() {
        assertEquals(1, HaMasonry.columns(299))
        assertEquals(1, HaMasonry.columns(599))
        assertEquals(2, HaMasonry.columns(720))
        assertEquals(3, HaMasonry.columns(960))
        assertEquals(4, HaMasonry.columns(1280))
        // Five 1-unit tiles fill the first column up to 5; the next goes to the smallest (the second).
        val tiles = List(6) { card("""{"type": "tile", "entity": "light.t$it"}""") }
        val (cols, n) = HaMasonry.place(tiles, 960)
        assertEquals(listOf(0, 0, 0, 0, 0, 1), cols.toList())
        assertEquals("the third column is left empty and dropped", 2, n)
        // A tall card first: the next ones go to the columns still under 5.
        val mixed = listOf(card("""{"type": "thermostat", "entity": "climate.a"}"""), card("""{"type": "gauge", "entity": "sensor.a"}"""), card("""{"type": "tile", "entity": "light.a"}"""), card("""{"type": "tile", "entity": "light.b"}"""))
        assertEquals(listOf(0, 1, 1, 2), HaMasonry.place(mixed, 960).first.toList())
        // Never more columns than cards; `max_columns` is the sections view's, not masonry's.
        assertEquals(1, HaMasonry.place(listOf(tiles[0]), 1280).second)
        val view = LovelaceParser.parseView(0, JSONObject("""{"max_columns": 1, "cards": []}"""))
        assertEquals("masonry", view.type)
    }

    @Test fun sidebarWidthsAreCssFlexbox() {
        val dp = 1
        // Content wider than the room: the sidebar keeps 380, the main column takes the rest.
        assertEquals(572.0 to 380.0, SidebarColumnsLayout.widths(952.0, 2000.0, 2000.0, 1620.0 * dp, 380.0 * dp))
        // Room to spare: shared 2 : 1, the sidebar capped at 380 and the main column taking what's over.
        assertEquals(572.0 to 380.0, SidebarColumnsLayout.widths(952.0, 300.0, 300.0, 1620.0, 380.0))
        SidebarColumnsLayout.widths(952.0, 300.0, 200.0, 1620.0, 380.0).let { (main, side) ->
            assertEquals(601.333, main, 0.001)
            assertEquals(350.667, side, 0.001)
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp")
    fun aSidebarViewPutsItsSidebarCardsBesideTheMainOnes() {
        val vv = VitroView(activity, store, Color.BLACK)
        vv.useTestSession()
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "sidebar", "cards": [
            {"type": "markdown", "content": "The main column's first card, with a line far wider than either column"},
            {"type": "markdown", "content": "The sidebar's card, with a line far wider than its 380 px", "view_layout": {"position": "sidebar"}},
            {"type": "markdown", "content": "Main two"}]}]}""")), null)
        activity.setContentView(vv)
        idle()
        val layout = all(vv).filterIsInstance<SidebarColumnsLayout>().single()
        val (main, side) = (layout.getChildAt(0) as ViewGroup) to (layout.getChildAt(1) as ViewGroup)
        assertEquals(2, main.childCount)
        assertEquals(1, side.childCount)
        val dp = activity.resources.displayMetrics.density
        // Side by side in 960 less the 8 px margins, the sidebar at most 380 px and the main column the wider one.
        assertTrue(side.width / dp <= 380.5f)
        assertTrue(main.width > side.width)
        assertTrue((main.width + side.width) / dp <= 952.5f)
        assertEquals(main.right, side.left)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w1080dp-h800dp-hdpi")
    fun aSidebarViewWithEmptySideSharesWidthWithTileAndButtonStack() {
        // #4360: at 1080 CSS px (1.5x), a vertical-stack with a tile and a button in a sidebar view with an empty side
        // column measures 810 CSS px in HA (#main = 818, #sidebar = 254), not 1,064 CSS px.
        put("light.hall_lamp", "on", "friendly_name" to "Hall lamp", "brightness" to 180)
        val vv = VitroView(activity, store, Color.BLACK)
        vv.useTestSession()
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "sidebar", "cards": [
            {"type": "vertical-stack", "cards": [
                {"type": "tile", "entity": "light.hall_lamp"},
                {"type": "button", "entity": "light.hall_lamp", "icon": "mdi:circle-outline", "show_state": true}
            ]}]}]}""")), null)
        activity.setContentView(vv)
        idle()
        val dp = activity.resources.displayMetrics.density
        val layout = all(vv).filterIsInstance<SidebarColumnsLayout>().single()
        val main = layout.getChildAt(0) as ViewGroup
        val side = layout.getChildAt(1) as ViewGroup
        val stack = main.getChildAt(0)
        assertEquals("stack width in CSS px", 810f, stack.width / dp, 1f)
        assertEquals("empty sidebar share in CSS px", 254f, side.width / dp, 1f)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w1080dp-h800dp-hdpi")
    fun tileAndButtonReportPreferredWidthUnderAtMost() {
        put("light.hall_lamp", "on", "friendly_name" to "Hall lamp", "brightness" to 180)
        val dp = activity.resources.displayMetrics.density
        fun sidebarCardWidthDp(cardJson: String): Float {
            val vv = VitroView(activity, store, Color.BLACK)
            vv.useTestSession()
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "sidebar", "cards": [$cardJson]}]}""")), null)
            activity.setContentView(vv)
            idle()
            val layout = all(vv).filterIsInstance<SidebarColumnsLayout>().single()
            return (layout.getChildAt(0) as ViewGroup).getChildAt(0).width / dp
        }
        // Every expected width below was measured on HA's real page (frontend 20261125.6 + lovelace-mushroom 5.3.0)
        // at 1080 CSS px (1.5x) in an empty-sidebar view, asserted within 1 CSS px:
        // Tile alone (HA: 751.97 px), not stretched to 1064 or shrunk to 733.
        val tileW = sidebarCardWidthDp("""{"type": "tile", "entity": "light.hall_lamp"}""")
        assertEquals("tile alone", 751.97f, tileW, 1f)
        // Tile with long name widens its max-content share (HA Roboto-Medium: 832.23 px; Robolectric SDK 34 lacks
        // Roboto-Medium so weight 500 falls back to Roboto-Regular, ~6.7 px narrower over 47 chars -> 830.00 px).
        val longTileW = sidebarCardWidthDp("""{"type": "tile", "entity": "light.hall_lamp", "name": "Hall lamp with a rather long friendly name here"}""")
        assertEquals("long-named tile", 832.23f, longTileW, 2.5f)
        // Vertical tile (HA: 735.30 px) and inline-feature tile (HA: 755.97 px, +4.00 px over tile alone).
        val vertTileW = sidebarCardWidthDp("""{"type": "tile", "entity": "light.hall_lamp", "vertical": true}""")
        assertEquals("vertical tile", 735.30f, vertTileW, 1f)
        val inlineTileW = sidebarCardWidthDp("""{"type": "tile", "entity": "light.hall_lamp", "features_position": "inline", "features": [{"type": "light-brightness"}]}""")
        assertEquals("inline-feature tile", 755.97f, inlineTileW, 1f)
        // Tile with below feature keeps the same width as tile alone (HA: 751.97 px).
        val featW = sidebarCardWidthDp("""{"type": "tile", "entity": "light.hall_lamp", "features": [{"type": "light-brightness"}]}""")
        assertEquals("tile with below feature", 751.97f, featW, 1f)
        // Real Mushroom 5.3.0 entity & template cards rendered by TileCardView (HA: 751.97 px each).
        val mushW = sidebarCardWidthDp("""{"type": "custom:mushroom-entity-card", "entity": "light.hall_lamp"}""")
        assertEquals("mushroom entity", 751.97f, mushW, 1f)
        val mushTplW = sidebarCardWidthDp("""{"type": "custom:mushroom-template-card", "primary": "Hall lamp", "secondary": "On", "icon": "mdi:lightbulb"}""")
        assertEquals("mushroom template", 751.97f, mushTplW, 1f)
        // Button with default icon: 300 px SVG default object width + 2 px border -> card 810.00 CSS px (HA: 810.00).
        assertEquals(810.00f, sidebarCardWidthDp("""{"type": "button", "entity": "light.hall_lamp", "icon": "mdi:circle-outline", "show_state": true}"""), 1f)
        // Button with icon_height: 150px -> 150 px icon -> mainBasis 160 -> card 760.00 CSS px (HA: 760.00).
        assertEquals(760.00f, sidebarCardWidthDp("""{"type": "button", "entity": "light.hall_lamp", "icon": "mdi:circle-outline", "icon_height": "150px", "show_state": true}"""), 1f)
        // Button with icon_height: 50% (indefinite) -> falls back to 300 px -> card 810.00 CSS px (HA: 810.00).
        assertEquals(810.00f, sidebarCardWidthDp("""{"type": "button", "entity": "light.hall_lamp", "icon": "mdi:circle-outline", "icon_height": "50%", "show_state": true}"""), 1f)
        // Button without icon (HA: 732.67 px) and with empty icon (no entity, no icon; HA: 727.67 px).
        assertEquals("button without icon", 732.67f, sidebarCardWidthDp("""{"type": "button", "entity": "light.hall_lamp", "show_icon": false, "show_state": true}"""), 1f)
        assertEquals("button with empty icon", 727.67f, sidebarCardWidthDp("""{"type": "button", "name": "Tap me"}"""), 1f)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w1080dp-h800dp-hdpi")
    fun aCutOffTileNameInASidebarViewKeepsItsExactCutAcrossUpdates() {
        // #4360: tilePreferredWidthPx must not disturb GeckoCutText's cut state in either sidebar column, including
        // when the entity's name or state updates while the view stays open.
        val longMain1 = "Upstairs Guest Bedroom Ceiling Light Fixture Switch Near The South Window Overlooking The Garden Patio And Conservatory Terrace"
        val longSide1 = "Upstairs Guest Bedroom Ceiling Light Fixture Switch Near The South Window"
        val longMain2 = "Downstairs Dining Room Chandelier Dimmer Controller Mounted Beside The Main Staircase Entrance Leading To The Hallway Corridor"
        val longSide2 = "Downstairs Dining Room Chandelier Dimmer Controller Beside The Hallway"
        put("light.main_long", "on", "friendly_name" to longMain1, "brightness" to 180)
        put("light.side_long", "on", "friendly_name" to longSide1, "brightness" to 180)

        val vv = VitroView(activity, store, Color.BLACK)
        vv.useTestSession()
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "sidebar", "cards": [
            {"type": "tile", "entity": "light.main_long"},
            {"type": "tile", "entity": "light.side_long", "view_layout": {"position": "sidebar"}}
        ]}]}""")), null)
        activity.setContentView(vv)
        idle()

        val dp = activity.resources.displayMetrics.density
        val layout = all(vv).filterIsInstance<SidebarColumnsLayout>().single()
        val mainCol = layout.getChildAt(0) as ViewGroup
        val sideCol = layout.getChildAt(1) as ViewGroup
        val mainTile = all(mainCol).filterIsInstance<TileCardView>().single()
        val sideTile = all(sideCol).filterIsInstance<TileCardView>().single()
        // HA 20261125.6 at 1080 CSS px: main card 684 px (col 692), side card 372 px (col 380).
        assertEquals(684f, mainTile.width / dp, 1f)
        assertEquals(372f, sideTile.width / dp, 1f)

        fun shownCut(t: TextView): String {
            val l = t.layout
            val text = l.text.toString()
            return if (l.getEllipsisCount(0) > 0) text.take(l.getEllipsisStart(0)) + "…" else text.trimEnd()
        }

        fun standaloneCut(entity: String, widthPx: Int): String {
            val stand = TileCardView(ctx(), card("""{"type": "tile", "entity": "$entity"}"""))
            stand.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            stand.layout(0, 0, stand.measuredWidth, stand.measuredHeight)
            return shownCut(stand.titleView)
        }

        val mainCut1 = shownCut(mainTile.titleView)
        val sideCut1 = shownCut(sideTile.titleView)
        assertTrue("main tile title should be cut ($mainCut1)", mainCut1.endsWith("…"))
        assertTrue("side tile title should be cut ($sideCut1)", sideCut1.endsWith("…"))
        assertEquals("main column cut matches standalone EXACTLY measure", standaloneCut("light.main_long", mainTile.width), mainCut1)
        assertEquals("side column cut matches standalone EXACTLY measure", standaloneCut("light.side_long", sideTile.width), sideCut1)

        // Live name + state updates while the sidebar view stays open must keep the exact cut and widths.
        put("light.main_long", "off", "friendly_name" to longMain2)
        put("light.side_long", "on", "friendly_name" to longSide2, "brightness" to 90)
        idle()
        vv.measure(View.MeasureSpec.makeMeasureSpec(vv.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(vv.height, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, vv.width, vv.height)

        val mainCut2 = shownCut(mainTile.titleView)
        val sideCut2 = shownCut(sideTile.titleView)
        assertTrue("updated main title should be cut ($mainCut2)", mainCut2.endsWith("…"))
        assertTrue("updated side title should be cut ($sideCut2)", sideCut2.endsWith("…"))
        assertEquals("updated main cut matches standalone EXACTLY measure", standaloneCut("light.main_long", mainTile.width), mainCut2)
        assertEquals("updated side cut matches standalone EXACTLY measure", standaloneCut("light.side_long", sideTile.width), sideCut2)
    }

    /**
     * HA's own 480 px wide views, captured from 2026.12.2: every card at x 8, 464 wide. The rule that would take the
     * side margins off at 500 px loses to the margin's own selector, in both views (#3567).
     */
    @Test @Config(qualifiers = "w480dp-h900dp-mdpi")
    fun aNarrowViewKeepsItsCardsSideMargins() {
        for (type in listOf("masonry", "sidebar")) {
            val vv = VitroView(activity, store, Color.BLACK)
            vv.useTestSession()
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "$type", "cards": [
                {"type": "markdown", "content": "One"}, {"type": "markdown", "content": "Two"}]}]}""")), null)
            activity.setContentView(vv)
            idle()
            val cards = all(vv).filterIsInstance<CardColumn>().flatMap { c -> (0 until c.childCount).map(c::getChildAt) }
            assertEquals(type, listOf(8 to 464, 8 to 464), cards.map { v -> IntArray(2).also(v::getLocationInWindow)[0] to v.width })
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp")
    fun aLayoutCardViewIsLaidOutByLayoutCard() {
        val vv = VitroView(activity, store, Color.BLACK)
        vv.useTestSession()
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "custom:grid-layout",
            "layout": {"grid-template-columns": "1fr 1fr", "grid-gap": "8px"},
            "badges": [{"entity": "light.a"}],
            "cards": [{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}, {"type": "tile", "entity": "light.c", "view_layout": {"grid-column": "span 2"}}]}]}""")), null)
        activity.setContentView(vv)
        idle()
        val grid = all(vv).filterIsInstance<LayoutCardView>().single()
        assertEquals("two rows: two cards, then one spanning both columns", 2, grid.tracks.size)
        assertEquals(listOf(2, 1), grid.tracks.map { r -> (0 until r.childCount).count { r.getChildAt(it) !is android.widget.Space } })
        assertTrue("layout-card views draw no badges: the layout is the scroller's only content", grid.parent is android.widget.ScrollView)
    }

    // ---- CodeRabbit's findings on #876 ----

    @Test fun anIframeRatioHaCantUseLeavesTheFrameWithNoHeightOfItsOwn() {
        for (bad in listOf("NaN", "Infinity", "0:9", "-1", "x")) {
            val r = IframeCardView.aspect(bad)
            assertTrue(bad, r == null || (r.isFinite() && r == 0f))
        }
        val v = IframeCardView(ctx(), card("""{"type": "iframe", "url": "/x", "aspect_ratio": "NaN"}"""))
        layout(v, 400) // measuring doesn't throw
    }

    @Test fun anIframeLinkResolvesAgainstTheDashboardsUrl() {
        pageUrl = "${FakeHaServer.BASE}/wall-test/living"
        assertEquals("${FakeHaServer.BASE}/wall-test/camera.html", IframeCardView(ctx(), card("""{"type": "iframe", "url": "camera.html"}""")).url)
        assertEquals("${FakeHaServer.BASE}/local/cam.html", IframeCardView(ctx(), card("""{"type": "iframe", "url": "/local/cam.html"}""")).url)
        assertEquals("https://example.com/", IframeCardView(ctx(), card("""{"type": "iframe", "url": "https://example.com/"}""")).url)
    }

    @Test fun aShoppingListWaitsForTheRegistryBeforeShowingAnEditableList() {
        put("todo.zeta", "2", "friendly_name" to "Zeta")
        put("todo.alpha", "1", "friendly_name" to "Alpha")
        val v = ShoppingListCardView(ctx(), card("""{"type": "shopping-list"}"""))
        // Before the registry the pick could still move: no editable list yet, so nothing is added to a provisional one.
        assertNull(v.shown)
        assertEquals(0, v.childCount)
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "todo.zeta").put("pl", "shopping_list"))
            .put(JSONObject().put("ei", "todo.alpha").put("pl", "local_todo"))))
        store.renotifyAll()
        idle()
        assertEquals("the Shopping list integration's list", "todo.zeta", v.shown)
        val built = all(v).filterIsInstance<dev.glassworks.engine.vitro.cards.TodoListCardView>().single()
        // Settled: a later change doesn't build it again.
        put("todo.alpha", "3", "friendly_name" to "Alpha")
        idle()
        assertTrue(built === all(v).filterIsInstance<dev.glassworks.engine.vitro.cards.TodoListCardView>().single())
        // An explicit entity is editable at once.
        HaDisplay.reset()
        assertEquals("todo.alpha", ShoppingListCardView(ctx(), card("""{"type": "shopping-list", "entity": "todo.alpha"}""")).shown)
    }

    // The picture is on a refused address, so no image load outlives the test (the parity harness waits for none).
    @Test fun aPlantWhosePictureCardIsRebuiltDoesntCrash() {
        put("plant.fern", "ok", "friendly_name" to "Fern", "moisture" to 40, "problem" to "none", "entity_picture" to "http://127.0.0.1:9/fern.png")
        val v = PlantStatusCardView(ctx(), card("""{"type": "plant-status", "entity": "plant.fern"}"""))
        put("plant.fern", "problem", "friendly_name" to "Fern", "moisture" to 10, "problem" to "moisture low", "entity_picture" to "http://127.0.0.1:9/fern.png")
        idle()
        assertTrue(texts(v).contains("10"))
    }

    @Test fun anInvertedLayoutCardWidthPairStillLaysOut() {
        val cfg = card("""{"type": "custom:layout-card", "layout_type": "custom:vertical-layout", "layout": {"width": 400, "max_width": 350},
            "cards": [{"type": "markdown", "content": "a"}]}""")
        val v = LayoutCardView(ctx(), cfg, { c -> dev.glassworks.engine.vitro.cards.MarkdownCardView(ctx(), c) }, 960)
        layout(v, 960)
    }

    @Test fun aMasonryColumnWithNoShownCardTakesNoRoom() {
        val row = dev.glassworks.engine.vitro.ui.MasonryColumnsLayout(activity) { 10_000 }
        val cols = List(2) { android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL } }
        cols.forEach { row.addView(it, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val a = View(activity).also { cols[0].addView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 10)) }
        View(activity).also { cols[1].addView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 10)) }
        layout(row, 800)
        assertEquals(cols[0].width, cols[1].width)
        a.visibility = View.GONE
        layout(row, 800)
        assertEquals(0, cols[0].width)
        assertEquals(Math.round(800 * activity.resources.displayMetrics.density), cols[1].width)
    }

    @Test fun aMasonryColumnNeverStretchesACardToTheRoomLeft() {
        // The view's ScrollView fills the screen, so a short view hands the row an exact height. HA's column never
        // limits a card's height: a card whose background matches its parent (media control's) stays its own height
        // instead of taking the room left, and the card under it shows right below it.
        val row = dev.glassworks.engine.vitro.ui.MasonryColumnsLayout(activity) { 10_000 }
        val col = dev.glassworks.engine.vitro.ui.CardColumn(activity, 0, 0)
        row.addView(col, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT))
        val card = android.widget.FrameLayout(activity).apply {
            addView(View(activity), android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(View(activity), android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 100))
        }
        col.addView(card, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val after = View(activity).also { col.addView(it, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50)) }
        row.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY))
        row.layout(0, 0, 800, 2000)
        assertEquals(100, card.height)
        assertEquals(100, after.top)
        assertEquals(150, col.height)
    }

    @Test fun theHeaderSwitchFollowsAButtonRowsLight() {
        put("light.a", "on", "friendly_name" to "A")
        put("light.b", "on", "friendly_name" to "B")
        val c = EntitiesCardView(ctx(), card("""{"type": "entities", "title": "T", "entities": [{"type": "button", "entity": "light.a"}, {"type": "button", "entity": "light.b"}]}"""))
        val sw = all(c).filterIsInstance<dev.glassworks.engine.vitro.cards.HaSwitchView>().single()
        assertTrue("lights on: the header switch is on", sw.isOn)
    }

    @Test fun aConditionalRowCanHoldASectionHeading() {
        put("light.a", "on")
        val c = entities("""{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.a", "state": "on"}], "row": {"type": "section", "label": "Lights"}}""")
        assertEquals(listOf("Lights"), texts(c))
    }

    private companion object {
        /** 2026-11-12 10:08 in America/Chicago (16:08 UTC). */
        const val NOW = 1_794_499_680_000L
    }
}
