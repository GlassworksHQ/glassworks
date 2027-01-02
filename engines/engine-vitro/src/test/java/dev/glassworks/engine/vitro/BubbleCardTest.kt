/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleColors
import dev.glassworks.engine.vitro.cards.BubbleStateLine
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.compat.BUBBLE_MODULES_REASON
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Bubble Card 3.4.3's separator and switch, state and name buttons, drawn natively ([BubbleCardView]): which configs
 * Vitro claims, the island on a Home Assistant with Bubble modules, the actions and services each part runs, Bubble's
 * colors and its state line.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BubbleCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    data class Call(val service: String, val data: JSONObject, val target: JSONObject? = null) {
        val entityId: String get() = data.optString("entity_id").ifEmpty { target?.optString("entity_id").orEmpty() }
    }

    private val calls = ArrayList<Call>()
    private val actions = ArrayList<String>()

    private fun context(
        store: EntityStore,
        haBase: String = FakeHaServer.BASE,
        theme: dev.glassworks.engine.vitro.theme.ResolvedTheme = ThemeResolver.resolve(ThemeCatalog(), true),
    ) = VitroCardContext(
        context = activity,
        haBase = haBase,
        store = store,
        theme = theme,
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, target -> calls += Call("$domain.$service", data ?: JSONObject(), target) },
        navigate = { actions += "navigate:$it" },
        openMoreInfo = { actions += "more-info:$it" },
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun entity(id: String, state: String, vararg attrs: Pair<String, Any?>, changedSecondsAgo: Long = 0) =
        EntityState(id, state, mapOf("friendly_name" to "Desk Lamp") + attrs, lastChanged = (NOW - changedSecondsAgo * 1000) / 1000.0)

    private fun store(vararg states: EntityState) = EntityStore().apply { states.forEach(::putLocal) }

    private fun bubble(st: EntityStore, json: String) = BubbleCardView(context(st), card(json)).also { ShadowLooper.idleMainLooper() }

    @Test
    @Config(qualifiers = "hdpi")
    fun inASectionsGridABubbleCardsExactHeightReachesTheCardUnderIt() {
        // #3321 review, 1.5x in a sections view (large by default): a separator of its 0.8 rows is 56 * 0.8 + 8 * -0.2 =
        // 43.2 CSS px, 64.8 device px; a button of 1.3 rows 75.2, 112.8. In a sections grid the block under each starts
        // at that exact height, drawn at 65 and 113 with the -0.2 it rounds from.
        val st = store(entity("light.lamp", "on"))
        val ctx = context(st).apply { viewType = "sections" }
        fun View.exact() = (this as? dev.glassworks.engine.vitro.ui.ExactHeight)?.exactHeightPx ?: Float.NaN
        fun under(json: String): Triple<Float, Int, Float> {
            val bubble = BubbleCardView(ctx, card(json)).also { ShadowLooper.idleMainLooper() }
            val below = View(activity)
            val grid = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 1, 0, 0, true).apply {
                addView(bubble, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(1))
                addView(below, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(1))
            }
            grid.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            return Triple(bubble.exact(), below.top, dev.glassworks.engine.vitro.ui.ExactOrigin.ofY(below))
        }
        val (separator, separatorBelow, separatorF) = under("""{"type": "custom:bubble-card", "card_type": "separator", "name": "Lights"}""")
        assertEquals(64.8f, separator, 1e-3f)
        assertEquals(65, separatorBelow)
        assertEquals(-0.2f, separatorF, 1e-3f)
        val (button, buttonBelow, buttonF) = under("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lamp", "rows": 1.3}""")
        assertEquals(112.8f, button, 1e-3f)
        assertEquals(113, buttonBelow)
        assertEquals(-0.2f, buttonF, 1e-3f)
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun inASectionsGridTheThemesRowHeightAndGapSizeALargeCard() {
        // #3325: Bubble Card 3.4.3's large card is `calc(var(--row-height,56px) * var(--row-size,1) + var(--row-gap,8px) *
        // (var(--row-size,1) - 1))` (src/components/base-card/styles.css:306), its corners half of --row-height (:307),
        // and a separator's `var(--row-height,44px) * var(--row-size,0.8)` with the same gap (src/cards/separator/styles.css:46).
        // A sections grid sets both from the theme (hui-grid-section.ts:227-229, frontend 20261125.5). At 64 and 12:
        // a button of 1.3 rows is 64 * 1.3 + 12 * 0.3 = 86.8 CSS px, 130.2 device px; a separator of 0.8 rows
        // 64 * 0.8 + 12 * -0.2 = 48.8, 73.2; the corners 32. A masonry view's cards keep Bubble Card's own fallbacks.
        val st = store(entity("light.lamp", "on"))
        val rows = ThemeResolver.resolve(ThemeCatalog(), true).let { t ->
            t.copy(vars = t.vars + mapOf("ha-section-grid-row-height" to "64px", "ha-section-grid-row-gap" to "12px"))
        }
        fun View.exact() = (this as? dev.glassworks.engine.vitro.ui.ExactHeight)?.exactHeightPx ?: Float.NaN
        fun laid(view: String, json: String): BubbleCardView {
            val ctx = context(st, theme = rows).apply { viewType = view }
            return BubbleCardView(ctx, card(json)).also {
                ShadowLooper.idleMainLooper()
                it.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                it.layout(0, 0, it.measuredWidth, it.measuredHeight)
            }
        }
        val button = """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lamp", "card_layout": "large", "rows": 1.3}"""
        val separator = """{"type": "custom:bubble-card", "card_type": "separator", "name": "Lights", "card_layout": "large"}"""
        val dp = activity.resources.displayMetrics.density
        assertEquals(86.8f * dp, laid("sections", button).exact(), 1e-2f)
        assertEquals(48.8f * dp, laid("sections", separator).exact(), 1e-2f)
        val corners = (laid("sections", button).getChildAt(0).background as android.graphics.drawable.GradientDrawable).cornerRadius
        assertEquals(32f * dp, corners, 1e-2f)
        // Masonry: no grid sets them, so Bubble Card's fallbacks: 56 * 1.3 + 8 * 0.3 = 75.2, and 44 * 0.8 + 8 * -0.2 = 33.6.
        assertEquals(75.2f * dp, laid("masonry", button).exact(), 1e-2f)
        assertEquals(33.6f * dp, laid("masonry", separator).exact(), 1e-2f)
        // A panel view isn't a grid either: the fallbacks.
        assertEquals(75.2f * dp, laid("panel", button).exact(), 1e-2f)
        // A whole number of rows has no gap of its own to add: 2 rows are 64 * 2 + 12 = 140.
        assertEquals(140f * dp, laid("sections", button.replace("1.3", "2")).exact(), 1e-2f)
        // Its sub-buttons' grid shares what its rows leave: ((64 - 36) * 2 + 12) / 3 = 22.67.
        val grid = laid("sections", button.replace("\"large\", \"rows\": 1.3", "\"large-sub-buttons-grid\", \"rows\": 2, \"sub_button\": [{\"icon\": \"mdi:eye\"}, {\"icon\": \"mdi:cog\"}]"))
        assertEquals(listOf(34, 122), grid.subLayer!!.views.values.map { it.top })
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun aThemeThatSetsOnlyTheRowHeightKeepsTheGridsGap() {
        // #3437 review: `--ha-section-grid-row-height: 64px` alone: the gap is the grid's 8 px, 64 * 1.3 + 8 * 0.3 = 85.6.
        val st = store(entity("light.lamp", "on"))
        val rows = ThemeResolver.resolve(ThemeCatalog(), true).let { t -> t.copy(vars = t.vars + ("ha-section-grid-row-height" to "64px")) }
        val ctx = context(st, theme = rows).apply { viewType = "sections" }
        val b = BubbleCardView(ctx, card("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lamp", "card_layout": "large", "rows": 1.3}"""))
        ShadowLooper.idleMainLooper()
        b.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        b.layout(0, 0, b.measuredWidth, b.measuredHeight)
        assertEquals(85.6f * activity.resources.displayMetrics.density, b.exactHeightPx, 1e-2f)
    }

    @Test
    fun aBubbleCardReportsItsBlocksExactHeight() {
        // #3308: a large card of 1.3 rows is 56 * 1.3 + 8 * 0.3 = 75.2 px, drawn 75 tall. Reporting none, it left every
        // card under it in a section at a whole px (#3298's device run, batch b706b).
        val st = store(entity("light.lamp", "on"))
        // Through the interface: on main the card isn't an ExactHeight, and reads NaN.
        fun View.exact() = (this as? dev.glassworks.engine.vitro.ui.ExactHeight)?.exactHeightPx ?: Float.NaN
        fun laid(json: String) = bubble(st, json).apply {
            measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            layout(0, 0, measuredWidth, measuredHeight)
        }
        val large = laid("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lamp", "card_layout": "large", "rows": 1.3}""")
        assertEquals(large.measuredHeight + 0.2f, large.exact(), 1e-3f)
        // The usual 50 px button and a 40 px separator are whole: what they measure.
        val normal = laid("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lamp", "card_layout": "normal"}""")
        assertEquals(normal.measuredHeight.toFloat(), normal.exact(), 1e-3f)
        val separator = laid("""{"type": "custom:bubble-card", "card_type": "separator", "name": "Lights", "card_layout": "normal"}""")
        assertEquals(separator.measuredHeight.toFloat(), separator.exact(), 1e-3f)
        // Stretched to a taller row, it reports its own height, which the row stretches it from.
        val own = large.exact()
        large.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        assertEquals(200, large.measuredHeight)
        assertEquals(own, large.exact(), 1e-3f)
    }

    private fun View.texts(): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(this)
        return out
    }

    // ---- Which configs Vitro draws

    private fun route(json: String) = card(json).compat

    @Test
    fun onlyTheUnsupportedItemSendsTheStateLineToTheIsland() {
        fun check(type: String, id: String, unsupported: String) {
            fun with(items: String) = route("""{"type":"custom:bubble-card","card_type":"$type","entity":"$id","state_content":$items}""")
            assertEquals(CardRoute.NATIVE, with("""["state"]""").route)
            val rejected = with("""["state","$unsupported"]""")
            assertEquals(CardRoute.ISLAND, rejected.route)
            assertTrue(rejected.reasons.any { "state_content" in it })
        }
        check("button", "light.desk", "days[bad]")
        check("media-player", "media_player.tv", "days.constructor")
        assertEquals(CardRoute.NATIVE, route("""{"type":"custom:bubble-card","card_type":"button","entity":"light.desk","state_content":["state","nested.value"]}""").route)
        assertEquals(CardRoute.NATIVE, route("""{"type":"custom:bubble-card","card_type":"media-player","entity":"media_player.tv","state_content":["state","forecast"]}""").route)
    }

    @Test
    fun fanModesAreOrdinaryStateItemsOnTheCardAndItsSubButton() {
        val json = """{"type":"custom:bubble-card","card_type":"button","button_type":"state","entity":"climate.hall",
            "show_name":false,"state_content":"fan_modes","sub_button":[{"state_content":["fan_modes"]}]}"""
        val state = entity("climate.hall", "cool", "fan_modes" to listOf("auto", "low"))
        val view = bubble(store(state), json)
        assertEquals(listOf("auto, low", "Auto, low"), view.texts())
        assertEquals(CardRoute.NATIVE, route(json).route)
    }

    @Test
    fun theSeparatorAndThePlainButtonsAreNativeAndEverythingElseGoesToTheIsland() {
        for (json in listOf(
            """{"type": "custom:bubble-card", "card_type": "separator", "name": "Lights", "icon": "mdi:lightbulb-group"}""",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "name": "{{ states('sensor.x') }}"}""",
            """{"type": "custom:bubble-card", "card_type": "separator", "name": "House", "icon": "", "card_layout": "large", "modules": ["default"]}""",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk"}""",
            """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "sensor.t", "show_last_changed": true,
                "show_attribute": true, "attribute": "brightness", "scrolling_effect": false, "grid_options": {"columns": 6}}""",
            """{"type": "custom:bubble-card", "card_type": "button", "button_type": "name", "name": "Scenes", "icon": "mdi:palette",
                "tap_action": {"action": "navigate", "navigation_path": "/home/scenes"}}""",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "use_accent_color": true,
                "button_action": {"tap_action": {"action": "more-info"}, "hold_action": {"action": "toggle"}}}""",
            """{"type": "custom:bubble-card", "card_type": "button", "button_type": "slider", "entity": "light.desk", "min_value": 10, "max_value": "80", "step": 5,
                "tap_to_slide": true, "slider_live_update": true, "slider_fill_orientation": "top", "slider_value_position": "hidden", "light_slider_type": "hue"}""",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "card_layout": "large-2-rows", "rows": 0.8}""",
            """{"type": "custom:bubble-card", "card_type": "button", "button_type": "slider", "entity": "climate.hall", "state_color": true}""",
            """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "timer.tea"}""",
            // A double tap, on the icon or the button, timed as Bubble's own handler times it.
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "double_tap_action": {"action": "toggle"},
                "button_action": {"double_tap_action": {"action": "more-info"}}}""",
            """{"type": "custom:bubble-card", "card_type": "separator", "name": "Lights", "sub_button": [{"entity": "alarm_control_panel.home", "select_attribute": "alarm_modes"}]}""",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "slider_live_update": true}""",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "sub_button": [{"entity": "switch.fan", "sub_button_type": "slider"}]}""",
        )) assertEquals(json, CardRoute.NATIVE, route(json).route)

        for ((json, why) in listOf(
            """{"type": "custom:bubble-card", "card_type": "button", "button_type": "slider", "entity": "light.desk", "max_value": "{{ 80 }}"}""" to "max_value",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "tap_to_slide": true}""" to "tap_to_slide",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "styles": ".bubble-icon { margin: 0; }"}""" to "styles",
            """{"type": "custom:bubble-card", "card_type": "separator", "entity": "light.desk", "styles": ".bubble-name { display: none }"}""" to "styles",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "card_layout": "large-3-rows"}""" to "card_layout",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "weather.home", "show_attribute": true, "attribute": "days[bad]"}""" to "attribute",
            """{"type": "custom:bubble-card", "card_type": "separator", "name": "Lights", "sub_button": [{"entity": "light.desk", "select_attribute": "alarm_modes"}]}""" to "sub_button",
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "conversation.home"}""" to "entity",
            """{"type": "custom:bubble-card", "card_type": "cover", "entity": "cover.blind"}""" to "card_type",
            """{"type": "custom:bubble-card", "card_type": "media-player", "entity": "light.desk"}""" to "entity",
            """{"type": "custom:bubble-card", "card_type": "media-player", "entity": "media_player.tv", "main_buttons_position": "bottom"}""" to "main_buttons_position",
        )) {
            val v = route(json)
            assertEquals(json, CardRoute.ISLAND, v.route)
            assertTrue("$json: ${v.reasons}", v.reasons.any { why in it })
        }
    }

    @Test
    fun bubbleModulesInHomeAssistantSendEveryBubbleCardToTheIsland() {
        val c = card("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk"}""")
        val bubble = listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js?hacstag=343", "module"))
        // No modules: native.
        assertFalse(c.inIsland(IslandScripts.of(LovelaceResourceList(bubble, bubbleModules = false))))
        // Modules: the island, which runs Bubble with them.
        val withModules = IslandScripts.of(LovelaceResourceList(bubble, bubbleModules = true))
        assertTrue(c.inIsland(withModules))
        assertEquals(listOf(BUBBLE_MODULES_REASON), c.compat.effective(withModules).reasons)
        // Without Bubble's script the island couldn't draw it: it stays native.
        assertFalse(c.inIsland(IslandScripts.of(LovelaceResourceList(emptyList(), bubbleModules = true))))
        // A config the island takes anyway still goes there.
        val styled = card("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "styles": ".bubble-icon { margin: 0; }"}""")
        assertTrue(styled.inIsland(IslandScripts.of(LovelaceResourceList(bubble, bubbleModules = false))))
        // Other cards don't care about Bubble's modules.
        assertFalse(card("""{"type": "tile", "entity": "light.desk"}""").inIsland(withModules))
    }

    @Test
    fun aSeparatorFollowsItsEntityAndOnlyItsSubButtonActs() {
        val id = "switch.fan"
        val st = store()
        val config = """{"type":"custom:bubble-card","card_type":"separator","entity":"$id","sub_button":[{"icon":"mdi:eye"}]}"""
        val b = bubble(st, config)
        activity.setContentView(b)
        fun glyph() = all(b).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first()
        assertEquals("mdi:blank", glyph().icon)
        assertTrue(b.texts().none { it.isNotEmpty() })
        st.putLocal(entity(id, "on", "friendly_name" to "Fan", "icon" to "mdi:fan"))
        ShadowLooper.idleMainLooper()
        assertEquals("mdi:fan", glyph().icon)
        assertTrue("Fan" in b.texts())
        assertFalse(glyph().isClickable)
        assertNull(b.buttonTarget)
        val sub = b.subLayer!!.views.values.single()
        assertTrue(sub.performClick())
        assertEquals(listOf("more-info:$id"), actions)
        assertTrue(calls.isEmpty())
        st.putLocal(entity(id, "off", "friendly_name" to "Vent", "icon" to "mdi:fan-off"))
        ShadowLooper.idleMainLooper()
        assertTrue("Vent" in b.texts())
        assertEquals("mdi:fan-off", glyph().icon)
    }

    @Test
    fun separatorNameModeSkipsTheFriendlyNameButStillResolvesItsIcon() {
        val st = store(entity("light.desk", "on", "icon" to "mdi:lamp"))
        fun separator(options: String) = bubble(st, """{"type":"custom:bubble-card","card_type":"separator","entity":"light.desk",$options}""")
        fun glyph(b: BubbleCardView) = all(b).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single().icon
        try {
            HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"light.desk","ic":"mdi:desk"}]}"""))
            val blank = separator(""""button_type":"name"""")
            assertEquals("mdi:desk", glyph(blank))
            assertTrue(blank.texts().none { it.isNotEmpty() })
            val own = separator(""""name":"Office","icon":"mdi:chair-rolling"""")
            assertEquals(listOf("Office"), own.texts())
            assertEquals("mdi:chair-rolling", glyph(own))
            val pending = separator(""""name":"{{ user }}","icon":"{{ user }}"""")
            assertTrue(pending.texts().none { it.isNotEmpty() })
            assertEquals("mdi:desk", glyph(pending))
        } finally {
            HaDisplay.reset()
        }
    }

    @Test
    fun shortSeparatorCentersItsFullIconAndLineAtEveryPanelDensity() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                val b = bubble(store(), """{"type":"custom:bubble-card","card_type":"separator","name":"Den","icon":"mdi:sofa","card_layout":"large","rows":"0.5"}""")
                b.measure(View.MeasureSpec.makeMeasureSpec(Math.round(324 * dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                b.layout(0, 0, b.measuredWidth, b.measuredHeight)
                // 44 * .5 - 8 * .5 outside sections. The separator allows overflow.
                assertEquals(18 * dp, b.exactHeightPx, 0.01f)
                val icon = all(b).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
                val name = all(b).filterIsInstance<TextView>().single()
                assertEquals(24 * dp, icon.height.toFloat(), 1f)
                assertEquals(25.6f * dp, name.height.toFloat(), 1f)
                for (child in listOf(icon, name)) assertEquals(9 * dp, (child.top + child.bottom) / 2f, 1f)
                assertFalse((icon.parent as ViewGroup).clipChildren)
            }
        } finally {
            metrics.density = saved
        }
    }

    @Test
    fun rowSizesThatWouldEraseTheCardGoToTheIslandAndNeverBreakTheBuild() {
        fun json(extra: String) = """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "card_layout": "large", $extra}"""
        for (extra in listOf(""""rows": 0.125""", """"grid_options": {"rows": "NaN"}""", """"grid_options": {"rows": 0.5}""", """"rows": -1""")) {
            assertEquals(extra, CardRoute.ISLAND, route(json(extra)).route)
        }
        for (extra in listOf(""""rows": 2""", """"grid_options": {"rows": "auto", "columns": 6}""", """"grid_options": {"rows": 1}""")) {
            assertEquals(extra, CardRoute.NATIVE, route(json(extra)).route)
        }
        assertEquals(CardRoute.ISLAND, route("""{"type": "custom:bubble-card", "card_type": "separator", "rows": 0.4}""").route)
        assertEquals(CardRoute.NATIVE, route("""{"type": "custom:bubble-card", "card_type": "separator", "grid_options": {"rows": 0.8}}""").route)
        // Drawn anyway (a fallback with no island): the default row, not a crash or a card with no height.
        val ctx = context(store(entity("light.desk", "on"))).also { it.viewType = "sections" }
        val b = BubbleCardView(ctx, card(json(""""grid_options": {"rows": "NaN"}""")))
        ShadowLooper.idleMainLooper()
        assertEquals(Math.round(56 * ctx.dp), b.getChildAt(0).layoutParams.height)
    }

    @Test
    fun supportedForecastAndNestedAttributesAreNativeWhileUnsupportedPathsGoToTheIsland() {
        fun to(attribute: String) = route("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "sun.sun",
            "show_state": false, "show_attribute": true, "attribute": ${JSONObject.quote(attribute)}}""").route
        for (attribute in listOf("forecast", "forecast[0].temperature", "days.monday", "days[0]['temp-zone']", "elevation", "next_rising", "start_time", "timestamp")) {
            assertEquals(attribute, CardRoute.NATIVE, to(attribute))
        }
        for (attribute in listOf("days[bad]", "days['foo bar']", "days.constructor")) assertEquals(attribute, CardRoute.ISLAND, to(attribute))
    }

    @Test
    fun anIconOnlyButtonIsNamedAfterWhatItsTapDoes() {
        val n = bubble(store(), """{"type": "custom:bubble-card", "card_type": "button", "button_type": "name", "icon": "mdi:palette",
            "tap_action": {"action": "navigate", "navigation_path": "/home/scenes"}}""")
        val info = n.iconTarget!!.createAccessibilityNodeInfo()
        assertEquals("Navigate", info.contentDescription?.toString())
        // A card with an entity is named after it.
        val b = bubble(store(entity("light.desk", "on")), """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "show_name": false}""")
        assertEquals("Desk Lamp", b.buttonTarget!!.createAccessibilityNodeInfo().contentDescription?.toString())
    }

    @Test
    fun theIconStaysUntilThePictureLoadsAndAFailedPictureIsAskedForAgainLater() {
        val hits = java.util.concurrent.atomic.AtomicInteger()
        val png = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                // The first answer fails; the server recovers after.
                val ok = hits.incrementAndGet() > 1
                if (ok) { ex.sendResponseHeaders(200, png.size.toLong()); ex.responseBody.use { it.write(png) } }
                else { ex.sendResponseHeaders(500, -1); ex.close() }
            }
            start()
        }
        try {
            val st = store(entity("person.robin", "home", "entity_picture" to "/local/robin-${System.nanoTime()}.png"))
            val ctx = context(st, "http://127.0.0.1:${server.address.port}")
            val pendingBefore = VitroCardContext.pendingImageLoads.get()
            val b = BubbleCardView(ctx, card("""{"type": "custom:bubble-card", "card_type": "button", "entity": "person.robin"}"""))
            // On screen: HA loads no picture for a card that isn't shown, and neither does Vitro.
            activity.setContentView(b)
            ShadowLooper.idleMainLooper()
            fun views(): Pair<View, View> {
                val container = (b.iconTarget as ViewGroup)
                return container.getChildAt(0) to container.getChildAt(1)
            }
            // While it loads: the icon.
            assertEquals(View.VISIBLE, views().first.visibility)
            assertEquals(View.GONE, views().second.visibility)
            awaitCondition("the failed load", tick = { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }) { hits.get() == 1 && VitroCardContext.pendingImageLoads.get() == pendingBefore }
            ShadowLooper.idleMainLooper()
            assertEquals(View.VISIBLE, views().first.visibility)
            assertEquals(View.GONE, views().second.visibility)
            // An update soon after doesn't ask again.
            st.putLocal(st["person.robin"]!!.copy(lastUpdated = 1.0))
            ShadowLooper.idleMainLooper()
            assertEquals(1, hits.get())
            // Later, an update does, and the picture replaces the icon.
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(31))
            st.putLocal(st["person.robin"]!!.copy(lastUpdated = 2.0))
            awaitCondition("the picture", tick = { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }) { views().second.visibility == View.VISIBLE }
            assertEquals(2, hits.get())
            assertEquals(View.GONE, views().first.visibility)
        } finally {
            server.stop(0)
        }
    }

    // ---- Actions and services

    @Test
    fun aSwitchTogglesFromItsBackgroundOpensMoreInfoFromItsIconAndHolds() {
        val st = store(entity("light.desk", "on", "brightness" to 166))
        val b = bubble(st, """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk"}""")
        assertTrue(b.buttonTarget!!.performClick())
        assertEquals("light.desk", calls.single().entityId)
        assertEquals("light.turn_off", calls.single().service)
        assertTrue(b.iconTarget!!.performClick())
        assertEquals(listOf("more-info:light.desk"), actions)
        // The background's hold opens More Info (Bubble's default for a switch).
        assertTrue(b.buttonTarget!!.isLongClickable)
        assertTrue(b.buttonTarget!!.performLongClick())
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("more-info:light.desk", "more-info:light.desk"), actions)
        assertEquals(1, calls.size)
    }

    @Test
    fun aStateButtonOpensMoreInfoFromBothPartsAndANameButtonDoesNothing() {
        val st = store(entity("sensor.temp", "21.4", "unit_of_measurement" to "°C"))
        val s = bubble(st, """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "sensor.temp"}""")
        assertTrue(s.buttonTarget!!.performClick())
        assertTrue(s.iconTarget!!.performClick())
        assertEquals(listOf("more-info:sensor.temp", "more-info:sensor.temp"), actions)
        assertTrue(calls.isEmpty())

        val n = bubble(st, """{"type": "custom:bubble-card", "card_type": "button", "button_type": "name", "name": "Scenes", "icon": "mdi:palette"}""")
        assertNull(n.buttonTarget)
        assertNull(n.iconTarget)
        assertEquals(listOf("Scenes"), n.texts())
    }

    @Test
    fun aBubbleBackgroundCanNameItsOwnEntity() {
        for (options in listOf(
            """"card_type":"button", "entity":"light.desk"""",
            """"card_type":"button", "button_type":"slider", "entity":"light.desk"""",
            """"card_type":"media-player", "entity":"media_player.room"""",
            """"card_type":"pop-up", "hash":"#room", "entity":"light.desk"""",
        )) {
            val json = """{"type":"custom:bubble-card", $options, "button_action":{"entity":"light.side", "tap_action":{"action":"toggle"}}}"""
            assertEquals(json, CardRoute.NATIVE, route(json).route)
        }
    }

    @Test
    fun bubbleButtonEntityOverridesTheCardOnlyOnTheBackground() {
        val st = store(entity("lock.front", "locked"), entity("lock.side", "locked"))
        val b = bubble(
            st,
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "lock.front",
               "button_action": {"entity": "lock.side", "tap_action": {"action": "perform-action",
               "perform_action": "lock.unlock", "target": {"entity_id": "entity"}},
               "hold_action": {"action": "toggle"}}}""",
        )
        assertTrue(b.buttonTarget!!.performClick())
        assertEquals("lock.side", calls.single().target!!.getString("entity_id"))
        assertTrue(b.buttonTarget!!.performLongClick())
        assertEquals("lock.side", calls.last().entityId)
        assertTrue(b.iconTarget!!.performClick())
        assertEquals(listOf("more-info:lock.front"), actions)
        assertEquals(2, calls.size)
    }

    @Test
    fun aDoubleTapOnTheMediaBackgroundOpensItsOwnEntity() {
        val st = store(entity("media_player.room", "idle"), entity("light.side", "on"))
        val b = bubble(st, """{"type":"custom:bubble-card", "card_type":"media-player", "entity":"media_player.room",
            "button_action":{"entity":"light.side", "double_tap_action":{"action":"more-info"}}}""")
        val target = b.buttonTarget!!
        repeat(2) {
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val now = android.os.SystemClock.uptimeMillis()
                MotionEvent.obtain(now, now, action, 8f, 8f, 0).let { target.dispatchTouchEvent(it); it.recycle() }
            }
            ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        assertEquals(listOf("more-info:light.side"), actions)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun theCardsOwnActionsAndButtonActionCallTheirServices() {
        val st = store(entity("light.desk", "off"))
        val b = bubble(
            st,
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk",
                "tap_action": {"action": "perform-action", "perform_action": "scene.turn_on", "target": {"entity_id": "scene.evening"}},
                "button_action": {"tap_action": {"action": "perform-action", "perform_action": "script.turn_on",
                                                 "data": {"entity_id": "script.night"}},
                                  "hold_action": {"action": "none"}}}""",
        )
        assertTrue(b.buttonTarget!!.performClick())
        assertEquals("script.turn_on", calls.last().service)
        assertEquals("script.night", calls.last().entityId)
        assertTrue(b.iconTarget!!.performClick())
        assertEquals("scene.turn_on", calls.last().service)
        assertFalse(b.buttonTarget!!.isLongClickable)
        assertEquals(2, calls.size)
    }

    @Test
    fun aServiceTargetNamedEntityActsOnTheCardsEntityAndMoreInfoOpensTheActionsOwn() {
        val st = store(entity("light.desk", "on"))
        val b = bubble(
            st,
            """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk",
                "tap_action": {"action": "more-info", "entity": "sensor.power"},
                "button_action": {"tap_action": {"action": "perform-action", "perform_action": "light.turn_on",
                                                 "target": {"entity_id": "entity"}, "data": {"brightness_pct": 40}}}}""",
        )
        assertTrue(b.buttonTarget!!.performClick())
        assertEquals("light.turn_on", calls.single().service)
        assertEquals("light.desk", calls.single().target!!.getString("entity_id"))
        assertEquals(40, calls.single().data.getInt("brightness_pct"))
        assertTrue(b.iconTarget!!.performClick())
        assertEquals(listOf("more-info:sensor.power"), actions)
    }

    // ---- Colors

    @Test
    fun aSwitchThatIsOnTakesBubblesColorsAndAnOffOneNone() {
        val ctx = context(store())
        val colors = BubbleColors(ctx)
        val plain = JSONObject()
        // A light without a color: Bubble's warm white (225, 225, 210), a step darker under light text, at 70%.
        val (lamp, lampAlpha) = colors.buttonBackground("switch", entity("light.desk", "on", "brightness" to 166), plain)
        assertEquals(BubbleColors.rgb(189, 189, 176), lamp)
        assertEquals(0.7f, lampAlpha, 0f)
        assertEquals(BubbleColors.rgb(225, 225, 210), colors.iconColor(entity("light.desk", "on"), plain))
        // A colored light: its own color, then the same step.
        val (orange, _) = colors.buttonBackground("switch", entity("light.desk", "on", "rgb_color" to listOf(255, 129, 40)), plain)
        assertEquals(BubbleColors.adjust(BubbleColors.rgb(255, 129, 40), 0.84), orange)
        // Anything else: Bubble's blue mixed with the dark background (#111111), fully opaque.
        val (accent, accentAlpha) = colors.buttonBackground("switch", entity("switch.heater", "on"), plain)
        assertEquals(BubbleColors.rgb(5, 107, 184), accent)
        assertEquals(1f, accentAlpha, 0f)
        // use_accent_color on a light: the accent too.
        assertEquals(accent, colors.buttonBackground("switch", entity("light.desk", "on"), JSONObject("""{"use_accent_color": true}""")).first)
        // An unlocked lock asks for attention: red.
        assertEquals(0xFFF44336.toInt(), colors.buttonBackground("switch", entity("lock.door", "unlocked"), plain).first)
        // Off, or a state button: transparent at 50%.
        assertEquals(0 to 0.5f, colors.buttonBackground("switch", entity("light.desk", "off"), plain))
        assertEquals(0 to 0.5f, colors.buttonBackground("state", entity("switch.heater", "on"), plain))
        // A number in the state or a degree unit: the icon keeps the text color.
        assertEquals(ctx.theme.primaryTextColor, colors.iconColor(entity("sensor.power", "1234.5"), plain))
    }

    @Test
    fun aPopUpsHeaderColorsItsIconOnlyWithAButtonType() {
        val st = store(entity("switch.fan", "on"))
        fun icon(more: String) = all(bubble(st, """{"type": "custom:bubble-card", "card_type": $more, "entity": "switch.fan", "icon": "mdi:fan"}"""))
            .filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first().tintColor
        val theme = context(st).theme
        assertEquals("the text color, though it's on", theme.primaryTextColor, icon(""" "pop-up" """))
        val button = icon(""" "button" """)
        assertTrue("a button's is colored", button != theme.primaryTextColor)
        assertEquals("as a button's", button, icon(""" "pop-up", "button_type": "switch" """))
    }

    @Test
    fun bubblesOwnListOfOnStates() {
        val colors = BubbleColors(context(store()))
        for (s in listOf("on", "open", "playing", "home", "locked", "unlocked", "heat", "error", "12", "-3")) {
            assertTrue(s, colors.isStateOn(entity("sensor.x", s)))
        }
        for (s in listOf("off", "closed", "idle", "unavailable", "unknown", "0", "", "not_home")) {
            assertFalse(s, colors.isStateOn(entity("sensor.x", s)))
        }
        assertTrue(colors.isStateOn(entity("sensor.t", "cold", "unit_of_measurement" to "°C")))
    }

    /** `getClimateColor` on Home Assistant's page: by what it does, and with `state_color` by its mode. */
    @Test
    fun aClimatesIconFollowsWhatItDoes() {
        val ctx = context(store())
        val colors = BubbleColors(ctx)
        fun of(state: String, action: String?, asked: Boolean = false) = colors.iconColor(entity("climate.hall", state, "hvac_action" to action), JSONObject().put("state_color", asked))
        fun ha(name: String) = HaStateColor.property(ctx, name)
        val text = ctx.theme.primaryTextColor
        assertEquals(ha("state-climate-heat-color"), of("heat", "heating"))
        assertEquals("it heats in auto", ha("state-climate-heat-color"), of("auto", "heating"))
        assertEquals(ha("state-climate-cool-color"), of("heat_cool", "cooling"))
        assertEquals("nothing to do", text, of("heat", "idle"))
        assertEquals("asked for its mode", ha("state-climate-heat-color"), of("heat", "idle", asked = true))
        assertEquals(ha("state-climate-auto-color"), of("auto", "idle", asked = true))
        assertEquals(ha("state-climate-heat-cool-color"), of("heat_cool", null, asked = true))
        assertEquals(ha("state-climate-dry-color"), of("dry", null))
        assertEquals("Home Assistant writes `fan_only`, Bubble reads `fan-only`", ha("state-active-color"), of("fan_only", "fan"))
        // Only Bubble's climate card has a humidifier's own color.
        val accent = colors.iconColor(entity("switch.x", "on"), JSONObject())
        assertEquals(accent, colors.iconColor(entity("humidifier.x", "on", "action" to "humidifying"), JSONObject()))
        assertEquals(accent, colors.iconColor(entity("water_heater.x", "eco"), JSONObject()))
    }

    // ---- The state line

    /** `computeDisplayTimer` with Bubble's own `secondsToDuration`: Home Assistant says "32", Bubble "0:32". */
    @Test
    fun aTimerCountsDownAsBubbleWritesIt() {
        fun ends(seconds: Int) = java.time.Instant.ofEpochMilli(NOW + seconds * 1000L).toString()
        fun of(state: String, remaining: Any?, finishes: String? = null) =
            BubbleStateLine.render(entity("timer.tea", state, "duration" to "0:05:00", "remaining" to remaining, "finishes_at" to finishes), listOf("remaining_time"), NOW, JSONObject())
        assertEquals("0:32", of("active", "0:05:00", ends(32)))
        assertEquals("4:05", of("active", "0:05:00", ends(245)))
        assertEquals("1:02:03", of("active", "2:00:00", ends(3723)))
        assertEquals("over, and Home Assistant hasn't said so yet", "Active", of("active", "0:05:00", ends(-2)))
        assertEquals("2:30 (Paused)", of("paused", "0:02:30"))
        assertEquals("1:00 (Paused)", of("paused", "PT1M"))
        assertEquals("Idle", of("idle", null))
        assertEquals("0:00", of("active", null, ends(60)))
    }

    @Test
    fun aRunningTimerTicksAndAStoppedOneDoesNot() {
        var now = NOW
        fun timer(state: String) = entity("timer.tea", state, "remaining" to "0:05:00", "finishes_at" to java.time.Instant.ofEpochMilli(NOW + 65_000).toString().takeIf { state == "active" })
        val st = store(timer("active"))
        val v = BubbleCardView(context(st).let { VitroCardContext(activity, FakeHaServer.BASE, st, it.theme, emptyList(), { FakeHaServer.TOKEN }, now = { now },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }) },
            card("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "timer.tea", "sub_button": [{"show_state": true}]}"""))
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        fun says() = dev.glassworks.engine.vitro.parity.ParityViews.all(v).filterIsInstance<BubbleTextLine>().map { it.wholeText.toString() }.filter { ':' in it || it == "Idle" }.toList()
        assertEquals(listOf("1:05", "1:05"), says())
        now += 6_000
        ShadowLooper.idleMainLooper(1_100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("the card and its sub-button", listOf("0:59", "0:59"), says())
        st.putLocal(timer("idle"))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Idle", "Idle"), says())
        assertTrue("nothing ticks any more", dev.glassworks.engine.vitro.parity.ParityViews.all(v).none(dev.glassworks.engine.vitro.ui.TimestampText::isTicking))
    }

    /**
     * Bubble's own beat (`showsTimer`, and a sub-button's `timerShown`) goes by the content asked for: where that gives
     * nothing and the state stands in for it, the countdown is written once and stands still.
     */
    @Test
    fun aCountdownThatOnlyStandsInDoesNotTick() {
        val s = entity("timer.tea", "active", "remaining" to "0:05:00", "finishes_at" to java.time.Instant.ofEpochMilli(NOW + 65_000).toString())
        val raw = JSONObject("""{"show_state": false, "show_attribute": true, "attribute": "nope"}""")
        for (content in listOf(BubbleStateLine.content(raw, "state", "timer.tea")!!, BubbleStateLine.subContent(raw)!!)) {
            assertEquals("1:05", BubbleStateLine.render(s, content, NOW, JSONObject()))
            assertFalse(BubbleStateLine.ages(s, content))
        }
    }

    /** Without Bubble's script a card is drawn here whatever its options: one of a billion rows is as tall as the most Vitro lays out. */
    @Test
    fun aCardHasNoMoreRowsThanItCanLayOut() {
        fun laid(layout: String, rows: String): BubbleCardView =
            bubble(store(entity("light.a", "on")), """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.a", "card_layout": "$layout", "rows": $rows, "sub_button": [{"icon": "mdi:eye"}, {"icon": "mdi:cog"}]}""").apply {
                measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                layout(0, 0, measuredWidth, measuredHeight)
            }
        for (layout in listOf("large", "large-2-rows", "large-sub-buttons-grid")) {
            val most = laid(layout, "24")
            assertEquals(56 * 24 + 8 * 23, most.measuredHeight)
            for (rows in listOf("25", "1000000000", "\"1e30\"")) {
                val v = laid(layout, rows)
                assertEquals("$layout, $rows rows", most.measuredHeight, v.measuredHeight)
                assertEquals("$layout, $rows rows", most.subLayer!!.views.values.map { it.left to it.top }, v.subLayer!!.views.values.map { it.left to it.top })
            }
        }
    }

    /** `TIMESTAMP_DOMAIN_CONTENTS`: a calendar's, an input_datetime's and the sun's times, as times ago or ahead. */
    @Test
    fun someAttributesAreMoments() {
        fun iso(minutes: Int) = java.time.Instant.ofEpochMilli(NOW + minutes * 60_000L).toString()
        fun of(id: String, attribute: String, value: Any) = BubbleStateLine.render(entity(id, "on", attribute to value), listOf(attribute), NOW, JSONObject())
        assertEquals("In 3 hours", of("sun.sun", "next_rising", iso(180)))
        assertEquals("20 minutes ago", of("calendar.home", "start_time", iso(-20)))
        assertEquals("In 2 days", of("input_datetime.trip", "timestamp", (NOW + 2 * 86_400_000L) / 1000))
        // `formatDateTime` takes 0 for none: a time alone, set to midnight, says its state.
        assertEquals("on", of("input_datetime.wake", "timestamp", 0))
        assertFalse(BubbleStateLine.ages(entity("sensor.x", "x", "next_rising" to iso(180)), listOf("next_rising")))
    }

    private fun timeArrives(id: String, item: String) {
        val empty = entity(id, "on")
        val st = store(empty)
        val v = bubble(st, """{"type":"custom:bubble-card","card_type":"button","entity":"$id",
            "state_content":"$item","sub_button":[{"state_content":["$item"]}]}""")
        activity.setContentView(v)
        fun ticks(): Int {
            ShadowLooper.idleMainLooper()
            return dev.glassworks.engine.vitro.parity.ParityViews.all(v).count(dev.glassworks.engine.vitro.ui.TimestampText::isTicking)
        }
        assertEquals("no $item yet", 0, ticks())
        st.putLocal(entity(id, "on", item to java.time.Instant.ofEpochMilli(NOW).toString()))
        assertEquals("card and sub-button now show $item", 2, ticks())
        for (absent in listOf(null, JSONObject.NULL, "", "unknown", "unavailable")) {
            st.putLocal(entity(id, "on", item to absent))
            assertEquals("no $item after update", 0, ticks())
        }
    }

    @Test fun automationTicksOnlyAfterItsFirstRun() = timeArrives("automation.test", "last_triggered")
    @Test fun calendarTicksOnlyWithEventTimes() {
        timeArrives("calendar.test", "start_time")
        timeArrives("calendar.test", "end_time")
    }
    @Test fun sunTicksOnlyWithTheNextRising() = timeArrives("sun.sun", "next_rising")

    @Test fun absentEntityTimesNeedNoClock() {
        val empty = EntityState("light.desk", "on", emptyMap())
        val items = listOf("last_changed", "last_updated")
        assertFalse(BubbleStateLine.ages(empty, items))
        assertTrue(BubbleStateLine.ages(empty.copy(lastChanged = 1.0), items))
        assertTrue(BubbleStateLine.ages(empty.copy(lastUpdated = 1.0), items))
    }

    @Test
    fun theStateLineFollowsBubblesContent() {
        val lamp = entity("light.desk", "on", "brightness" to 166)
        // A state button shows the domain's default: a light's brightness.
        assertEquals(listOf("brightness"), BubbleStateLine.content(JSONObject(), "state", "light.desk"))
        assertEquals("65%", BubbleStateLine.render(lamp, listOf("brightness"), NOW, JSONObject()))
        // A switch shows nothing unless asked.
        assertNull(BubbleStateLine.content(JSONObject(), "switch", "light.desk"))
        // The legacy keys, in Bubble's order, joined by " • ".
        val content = BubbleStateLine.content(JSONObject("""{"show_state": true, "show_last_changed": true}"""), "switch", "light.desk")
        assertEquals(listOf("state", "last_changed"), content)
        val changed = entity("light.desk", "on", changedSecondsAgo = 35 * 60)
        assertEquals("On • 35 minutes ago", BubbleStateLine.render(changed, content!!, NOW, JSONObject()))
        // A brightness of 0 is left out; with nothing left the state shows.
        assertEquals("Off", BubbleStateLine.render(entity("light.desk", "off", "brightness" to 0), listOf("brightness"), NOW, JSONObject()))
        // show_state false on a state button leaves the attribute alone.
        assertEquals(listOf("current_temperature"), BubbleStateLine.content(JSONObject("""{"show_state": false, "attribute": "current_temperature"}"""), "state", "climate.hall"))
    }

    @Test
    fun relativeTimesAreBubblesOwn() {
        // Bubble counts one second more than elapsed, then rounds minutes, hours, days, weeks, 30-day months.
        assertEquals("31 seconds ago", BubbleStateLine.relativeTime(NOW - 30_000, NOW))
        assertEquals("35 minutes ago", BubbleStateLine.relativeTime(NOW - 35 * 60_000, NOW))
        assertEquals("3 hours ago", BubbleStateLine.relativeTime(NOW - (2 * 3_600_000 + 31 * 60_000), NOW))
        assertEquals("yesterday", BubbleStateLine.relativeTime(NOW - 30 * 3_600_000L, NOW))
        assertEquals("2 weeks ago", BubbleStateLine.relativeTime(NOW - 12 * 86_400_000L, NOW))
        assertEquals("in 5 minutes", BubbleStateLine.relativeTime(NOW + 5 * 60_000, NOW))
    }

    @Test
    fun explicitItemsReplaceLegacyFlagsAndDomainDefaults() {
        val st = store(entity("light.desk", "on", "brightness" to 166))
        fun line(items: String) = bubble(st, """{"type":"custom:bubble-card","card_type":"button","button_type":"state",
            "entity":"light.desk","show_name":false,"show_state":false,"attribute":"brightness","state_content":$items}""").texts()
        assertEquals(listOf("On • light.desk • 65%"), line("""[" state ", "missing", "entity-id", "brightness"]"""))
        assertEquals(listOf("On"), line(""""missing""""))
        assertEquals(listOf("On"), line(""""name""""))
        assertEquals(listOf("65%"), line("null"))
        assertTrue(line("[]").isEmpty())
        assertTrue(line(""""  """").isEmpty())
        st.putLocal(entity("light.desk", "unavailable"))
        assertEquals(listOf("Unavailable • light.desk"), line("""["state","entity-id"]"""))
        val missing = bubble(store(), """{"type":"custom:bubble-card","card_type":"button","entity":"light.missing",
            "state_content":["state","entity-id","unknown_item","entity-id"]}""")
        assertEquals(listOf("light.missing • light.missing"), missing.texts())
    }

    @Test
    fun explicitAgesUseTheSameClockAndAliasesAsLegacyFlags() {
        val lamp = entity("light.desk", "on", changedSecondsAgo = 35 * 60)
        val raw = JSONObject("""{"state_content":["last-changed","last-updated","last-triggered"],"show_state":true}""")
        val items = requireNotNull(BubbleStateLine.content(raw, "switch", lamp.entityId))
        assertEquals(listOf("last_changed", "last_updated", "last_triggered"), items)
        assertTrue(BubbleStateLine.ages(lamp, items))
        assertEquals("35 minutes ago", BubbleStateLine.render(lamp, items.take(1), NOW, JSONObject()))
        assertEquals("36 minutes ago", BubbleStateLine.render(lamp, items.take(1), NOW + 60_000, JSONObject()))
    }

    @Test
    fun registryRenamesReachTheSameCardWithoutAnEntityChange() {
        fun names(device: String, area: String, floor: String) {
            HaDisplay.applyDevices(JSONArray("""[{"id":"lamp","name":"$device","area_id":"room"}]"""))
            HaDisplay.applyAreas(JSONArray("""[{"area_id":"room","name":"$area","floor_id":"level"}]"""))
            HaDisplay.applyFloors(JSONArray("""[{"floor_id":"level","name":"$floor","level":0}]"""))
        }
        try {
            HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"light.desk","di":"lamp"}]}"""))
            names("Lamp", "Den", "Ground")
            val st = store(entity("light.desk", "on"))
            val b = bubble(st, """{"type":"custom:bubble-card","card_type":"button","entity":"light.desk",
                "show_name":false,"state_content":["device_name","area_name","floor_name"]}""")
            activity.setContentView(b)
            assertEquals(listOf("Lamp • Den • Ground"), b.texts())
            names("Desk", "Office", "Upstairs")
            st.renotifyAll()
            ShadowLooper.idleMainLooper()
            assertEquals(listOf("Desk • Office • Upstairs"), b.texts())
        } finally {
            HaDisplay.reset()
        }
    }

    @Test
    fun mediaPlayerAndPopUpHeaderUseTheirOwnList() {
        val st = store(entity("media_player.tv", "idle", "media_title" to "Episode"))
        for (kind in listOf("pop-up", "media-player")) {
            val b = bubble(st, """{"type":"custom:bubble-card","card_type":"$kind","entity":"media_player.tv",
                "state_content":"entity-id","show_state":false}""")
            assertTrue(kind, "media_player.tv" in b.texts())
            if (kind == "media-player") {
                // changeDisplayedInfo: a playing title replaces the whole name and state column.
                st.putLocal(entity("media_player.tv", "playing", "media_title" to "Episode"))
                ShadowLooper.idleMainLooper()
                assertTrue("Episode" in b.texts())
                assertFalse("media_player.tv" in b.texts())
            }
        }
    }

    @Test
    fun theButtonShowsItsNameAndState() {
        val st = store(entity("light.desk", "on", "brightness" to 166))
        val b = bubble(st, """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "light.desk"}""")
        assertEquals(listOf("Desk Lamp", "65%"), b.texts())
        st.putLocal(entity("light.desk", "unavailable"))
        ShadowLooper.idleMainLooper()
        assertEquals(0.5f, b.alpha, 0f)
        assertEquals(listOf("Desk Lamp", "Unavailable"), b.texts())
        val named = bubble(st, """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk", "name": "Reading", "show_name": false, "show_state": true}""")
        assertEquals(listOf("Unavailable"), named.texts())
        assertNotNull(named.buttonTarget)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aSeparatorsLongNameIsClippedWithNoEllipsisInWhatTheLineLeavesIt() {
        // `.bubble-name` is a flex container (the base card's styles), so GeckoView clips its line with no "…"; flex
        // shrinks it to the card less the spacer (16), its own margin (30) and the line's end margin (14): 90 of 150 px.
        val b = bubble(store(), """{"type": "custom:bubble-card", "card_type": "separator", "name": "Today and tomorrow"}""")
        val dp = activity.resources.displayMetrics.density
        b.measure(View.MeasureSpec.makeMeasureSpec((150 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        b.layout(0, 0, b.measuredWidth, b.measuredHeight)
        val name = all(b).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().single()
        assertTrue(name.clip)
        assertNull(name.ellipsize)
        assertEquals("Today and tomorrow", name.text.toString())
        assertEquals(90 * dp, name.width.toFloat(), 1f)
        // The line keeps its 14 px from the end, whatever the name takes.
        val line = (name.parent as ViewGroup).let { it.getChildAt(it.childCount - 1) }
        assertEquals(b.width - (14 * dp), line.right.toFloat(), 1f)
        // A short name keeps its own width, and the line takes the rest.
        val short = bubble(store(), """{"type": "custom:bubble-card", "card_type": "separator", "name": "Lights"}""")
        short.measure(View.MeasureSpec.makeMeasureSpec((498 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        short.layout(0, 0, short.measuredWidth, short.measuredHeight)
        val shortName = all(short).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().single()
        val shortLine = (shortName.parent as ViewGroup).let { it.getChildAt(it.childCount - 1) }
        assertEquals(shortName.right + (30 * dp), shortLine.left.toFloat(), 1f)
        assertEquals(short.width - (14 * dp), shortLine.right.toFloat(), 1f)
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private companion object {
        const val NOW = 1_794_499_680_000L
    }

    // ---- the audit of the merged cards (#3791 to #3796)

    private fun laid(json: String, view: String? = "sections", width: Int = 300): BubbleCardView {
        val st = store(entity("switch.fan", "on", "friendly_name" to "Fan", "power" to 5), entity("light.hall", "on", "friendly_name" to "Tom &amp; <i>Jerry</i>", "brightness" to 128), entity("sensor.long", "Waiting for the washing machine to finish its last rinse", "friendly_name" to "Philips Hue white and color ambiance downlight in the upstairs hallway"))
        return BubbleCardView(context(st).apply { viewType = view }, card("""{"type": "custom:bubble-card", $json}""")).also {
            ShadowLooper.idleMainLooper()
            it.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            it.layout(0, 0, it.measuredWidth, it.measuredHeight)
        }
    }
    private fun BubbleCardView.lines() = dev.glassworks.engine.vitro.parity.ParityViews.all(this).filterIsInstance<dev.glassworks.engine.vitro.cards.BubbleTextLine>().filter { it.visibility == View.VISIBLE }.toList()
    private fun BubbleCardView.says() = lines().map { it.wholeText.toString() }
    private fun BubbleCardView.rect(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { offsetDescendantRectToMyCoords(v, it) }

    /** A blank option is one that isn't there (`config.show_state ?? stateButton`). */
    @Test
    fun aBlankOptionIsNotSet() {
        val button = """"card_type": "button", "entity": "switch.fan""""
        assertEquals(listOf("Fan", "On"), laid("""$button, "button_type": "state", "show_state": null""").says())
        assertEquals(listOf("Fan", "On"), laid("""$button, "button_type": "state", "show_attribute": null""").says())
        assertEquals(listOf("Fan", "On • 5"), laid("""$button, "button_type": "state", "show_attribute": null, "attribute": "power"""").says())
        assertEquals(listOf("Fan"), laid("""$button, "show_state": null""").says())
        laid("""$button, "button_type": null""").buttonTarget!!.performClick()
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("a blank button_type is a switch", 1, calls.size)
    }

    /** `getIcon` has nothing for a button without an entity and an icon. */
    @Test
    fun aNameButtonWithoutAnIconHasAnEmptyCircle() {
        fun icon(more: String) = (laid(""""card_type": "button", "button_type": "name", "name": "Hello"$more""").iconTargetOrCircle() as android.view.ViewGroup).getChildAt(0)
        assertEquals(View.INVISIBLE, icon("").visibility)
        assertEquals(View.VISIBLE, icon(""", "icon": "mdi:sofa"""").visibility)
        assertEquals(View.VISIBLE, icon(""", "entity": "switch.fan"""").visibility)
    }
    private fun BubbleCardView.iconTargetOrCircle(): View = (lines().first().parent.parent as android.view.ViewGroup).getChildAt(0)

    /** `setLayout`: sub-buttons along the bottom make a card large, but for a `card_layout` that is one of the others. */
    @Test
    @Config(qualifiers = "mdpi")
    fun subButtonsAlongTheBottomMakeACardLarge() {
        val bottom = """, "sub_button": {"bottom": [{"icon": "mdi:cog"}]}"""
        for ((view, layout, high) in listOf(
            Triple("masonry", "", 56), Triple(null, "", 56), Triple("masonry", """, "card_layout": "normal"""", 56), Triple("sections", """, "card_layout": "normal"""", 56),
        )) {
            assertEquals("$view $layout", high, laid(""""card_type": "button", "entity": "switch.fan"$layout$bottom""", view).height)
        }
        assertEquals("without any", 50, laid(""""card_type": "button", "entity": "switch.fan"""", "masonry").height)
        assertEquals(50, laid(""""card_type": "button", "entity": "switch.fan", "card_layout": "normal", "sub_button": [{"icon": "mdi:cog"}]""").height)
    }

    /** `.fixed-top .bubble-content-container { overflow: hidden }`: the icon gives way to the sub-buttons, never the other way round. */
    @Test
    @Config(qualifiers = "mdpi")
    fun onANarrowCardWithSubButtonsAlongTheBottomTheIconGivesWay() {
        val one = """{"icon": "mdi:fan"}"""
        val v = laid(""""card_type": "button", "entity": "switch.fan", "rows": 2, "sub_button": {"main": [$one, $one, $one], "bottom": [$one]}""", width = 156)
        assertEquals(listOf(24, 68, 112), v.subLayer!!.atEnd.map { v.rect(it).left })
        assertTrue("and is cut", (v.iconTargetOrCircle().parent as android.view.ViewGroup).clipToPadding)
        val plain = laid(""""card_type": "button", "entity": "switch.fan", "sub_button": [$one, $one, $one]""", width = 156)
        assertEquals("without any there, the icon stays", listOf(68, 112, 156), plain.subLayer!!.atEnd.map { plain.rect(it).left })
        assertFalse((plain.iconTargetOrCircle().parent as android.view.ViewGroup).clipToPadding)
    }

    /** `.bubble-name-container { justify-content: center }`: what doesn't fit is cut at both ends alike. */
    @Test
    @Config(qualifiers = "mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aNameAndAStateThatWrapStayInTheMiddle() {
        val long = """"card_type": "button", "button_type": "state", "entity": "sensor.long", "scrolling_effect": false"""
        for ((more, height) in listOf("" to 56, """, "card_layout": "normal"""" to 50)) {
            val v = laid(long + more, width = 217)
            val (name, state) = v.lines().map { v.rect(it) }
            assertEquals("two lines of 18 px each", 36 to 36, name.height() to state.height())
            assertEquals(height / 2 - 36, name.top)
            assertEquals(height / 2 + 36, state.bottom)
        }
        // With sub-buttons along the bottom the row grows from the top, and the icon stays in its middle.
        val pinned = laid("""$long, "rows": 2, "sub_button": {"bottom": [{"icon": "mdi:cog"}]}""", width = 217)
        assertEquals(1, pinned.rect(pinned.lines().first()).top)
        assertEquals(1 + 36, pinned.rect(pinned.iconTargetOrCircle()).centerY())
    }

    /** Bubble writes a name as HTML: what a character stands for shows as it, and a tag is a web card's (#3796). */
    @Test
    fun aNameSaysWhatItsCharactersStandFor() {
        fun name(json: String) = laid(json).says().first()
        assertEquals("Tom & Jerry <3", name(""""card_type": "button", "entity": "switch.fan", "name": "Tom &amp; Jerry &lt;3""""))
        assertEquals("Tom & Jerry", name(""""card_type": "button", "entity": "switch.fan", "name": "Tom & Jerry""""))
        assertEquals("A code no character has", "A\uFFFD\uFFFD\uFFFDB", name(""""card_type": "button", "entity": "switch.fan", "name": "A&#99999999;&#99999999999;&#xD800;B""""))
        assertEquals("one a browser reads as Windows' own", "It\u2019s A", name(""""card_type": "button", "entity": "switch.fan", "name": "It&#146;s &#X41;""""))
        assertEquals("Home Assistant's own is plain text", "Tom &amp; <i>Jerry</i>", name(""""card_type": "button", "entity": "light.hall""""))
        assertEquals("A & B", (laid(""""card_type": "button", "entity": "switch.fan", "sub_button": [{"name": "A &amp; B", "show_name": true}]""").says()).last())
    }

    // ---- the second reading

    /** `setConfig`: `grid_options.rows` takes the place of the card's own `rows`, `auto` too. */
    @Test
    @Config(qualifiers = "mdpi")
    fun theGridsRowsWinOverTheCards() {
        fun high(more: String) = laid(""""card_type": "button", "entity": "switch.fan", $more""").height
        assertEquals(56, high(""""rows": 2, "grid_options": {"rows": 1}"""))
        assertEquals(120, high(""""rows": 1, "grid_options": {"rows": 2}"""))
        assertEquals(56, high(""""rows": 2, "grid_options": {"rows": "auto"}"""))
        assertEquals(120, high(""""rows": 2, "grid_options": {"columns": 6}"""))
    }

    /** `getGridOptions`: a card's own `rows` ask the sections grid for as many, so what stands beside it fits them. */
    @Test
    fun itsOwnRowsAskTheGridForAsMany() {
        fun size(more: String) = dev.glassworks.engine.vitro.ui.HaGridSize.of(card("""{"type": "custom:bubble-card", $more}""")).let { it.rows to it.rowSize }
        assertEquals(2 to 2.0, size(""""card_type": "button", "entity": "switch.fan", "rows": 2"""))
        assertEquals(2 to 2.0, size(""""card_type": "media-player", "entity": "media_player.tv", "rows": 2"""))
        assertEquals(1 to 1.5, size(""""card_type": "button", "entity": "switch.fan", "rows": 1.5"""))
        assertEquals(null to null, size(""""card_type": "button", "entity": "switch.fan""""))
        assertEquals(null to null, size(""""card_type":"separator","rows":"auto""""))
        assertEquals(null to null, size(""""card_type":"separator","rows":"0.5""""))
        fun columns(extra: String) = dev.glassworks.engine.vitro.ui.HaGridSize.of(card("""{"type":"custom:bubble-card","card_type":"button","entity":"switch.fan",$extra}""")).columns
        assertEquals(6, columns(""""columns":"2""""))
        assertEquals(9, columns(""""columns":3"""))
        assertEquals(5, columns(""""columns":3,"grid_options":{"columns":5}"""))
        assertEquals(1 to 0.8, size(""""card_type": "separator", "name": "Lights""""))
        assertEquals("a separator's own leave it to its height", null to null, size(""""card_type": "separator", "name": "Lights", "rows": 2"""))
        assertEquals(1 to 1.0, size(""""card_type": "separator", "name": "Lights", "grid_options": {"rows": 1}"""))
    }

    /** `validate-condition.js`, where it isn't Home Assistant's: an entity that's gone, `not`, `view_columns` and an unfinished condition. */
    @Test
    fun aSubButtonShowsByBubblesOwnRules() {
        fun shows(condition: String, columns: Int? = null): Boolean {
            val ctx = context(store(entity("switch.fan", "on"), entity("switch.off", "off"))).apply { viewType = "sections"; scope.viewColumns = columns }
            val v = BubbleCardView(ctx, card("""{"type": "custom:bubble-card", "card_type": "button", "entity": "switch.fan", "sub_button": [{"icon": "mdi:fan", "visibility": [$condition]}]}"""))
            ShadowLooper.idleMainLooper()
            return v.subLayer!!.atEnd.single().visibility == View.VISIBLE
        }
        fun state(e: String, v: String, k: String = "state") = """{"condition": "state", "entity": "$e", "$k": "$v"}"""
        assertFalse("gone is unavailable", shows(state("switch.gone", "unavailable", "state_not")))
        assertTrue(shows(state("switch.gone", "unavailable")))
        assertFalse(shows(state("switch.gone", "unknown")))
        assertFalse("not: none of them", shows("""{"condition": "not", "conditions": [${state("switch.fan", "on")}, ${state("switch.off", "on")}]}"""))
        assertTrue(shows("""{"condition": "not", "conditions": [${state("switch.fan", "off")}, ${state("switch.off", "on")}]}"""))
        assertTrue("columns are never counted", shows("""{"condition": "view_columns", "min": 3}""", columns = 1))
        assertTrue("an unfinished one leaves it", shows("""{"condition": "state", "entity": "switch.fan"}"""))
        assertFalse("but not inside another", shows("""{"condition": "and", "conditions": [{"condition": "state", "entity": "switch.fan"}]}"""))
        assertTrue(shows(state("switch.fan", "on")))
        assertFalse(shows(state("switch.fan", "off")))
    }

    /** `cards/sub-buttons/index.js` clears `main`, and `.sub-buttons-grid` targets only `.bubble-sub-button-container`, so `large-sub-buttons-grid` matches `large` at every panel density. */
    @Test
    fun standaloneSubButtonsLargeGridMatchesLargeAtEveryPanelDensity() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                fun build(layout: String): BubbleCardView {
                    val b = bubble(
                        store(entity("light.desk", "on"), entity("switch.fan", "off")),
                        """{"type":"custom:bubble-card","card_type":"sub-buttons","card_layout":"$layout","rows":2,"sub_button":{"bottom":[{"entity":"light.desk","show_name":true},{"entity":"switch.fan","show_name":true}]}}""",
                    )
                    b.measure(View.MeasureSpec.makeMeasureSpec(Math.round(324 * dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    b.layout(0, 0, b.measuredWidth, b.measuredHeight)
                    return b
                }
                val large = build("large")
                val grid = build("large-sub-buttons-grid")
                assertEquals("dp=$dp exact height", large.exactHeightPx, grid.exactHeightPx, 0.01f)
                assertEquals("dp=$dp measured height", large.measuredHeight, grid.measuredHeight)
                val lViews = large.subLayer!!.views.values.toList()
                val gViews = grid.subLayer!!.views.values.toList()
                assertEquals(lViews.size, gViews.size)
                for (i in lViews.indices) {
                    assertEquals("dp=$dp btn $i left", lViews[i].left, gViews[i].left)
                    assertEquals("dp=$dp btn $i top", lViews[i].top, gViews[i].top)
                    assertEquals("dp=$dp btn $i width", lViews[i].width, gViews[i].width)
                    assertEquals("dp=$dp btn $i height", lViews[i].height, gViews[i].height)
                }
            }
        } finally {
            metrics.density = saved
        }
    }

    /** Plain Bubble buttons follow `rows`, `grid_options.rows`, and (in sections) `layout_options.grid_rows` across row heights and grid layouts. */
    @Test
    fun plainButtonGridLayoutsRespectRowsAndLayoutOptionsAtEveryPanelDensity() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        val st = store(entity("light.desk", "on"), entity("switch.fan", "on"), entity("switch.pump", "off"), entity("sensor.temp", "21"))
        val four = """[{"entity":"light.desk","icon":"mdi:lamp"},{"entity":"switch.fan","icon":"mdi:fan"},{"entity":"switch.pump","icon":"mdi:water-pump"},{"entity":"sensor.temp","show_state":true}]"""
        val three = """[{"entity":"light.desk","icon":"mdi:lamp"},{"entity":"switch.fan","icon":"mdi:fan"},{"entity":"switch.pump","icon":"mdi:water-pump"}]"""
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                fun build(json: String, viewType: String, rowH: Int = 64, inGrid: Boolean = viewType == "sections", cardLayout: String? = if (inGrid) "grid" else null): BubbleCardView {
                    val theme = ThemeResolver.resolve(ThemeCatalog(), true).let { t ->
                        t.copy(vars = t.vars + mapOf("ha-section-grid-row-height" to "${rowH}px", "ha-section-grid-row-gap" to "8px"))
                    }
                    val base = context(st, theme = theme).apply { this.viewType = viewType; this.cardLayout = cardLayout }
                    val themed = if (inGrid) VitroCardContext(base.session, base.scope.inGridSection()) else base
                    val b = BubbleCardView(themed, card(json))
                    ShadowLooper.idleMainLooper()
                    b.measure(View.MeasureSpec.makeMeasureSpec(Math.round(450 * dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    b.layout(0, 0, b.measuredWidth, b.measuredHeight)
                    return b
                }

                // 1. Sections 64 px rows: rows: 2 and layout_options.grid_rows: 2 both give 136 dp and 4x1 in large-2-rows.
                for (opt in listOf(""""rows":2""", """"layout_options":{"grid_rows":2}""")) {
                    val b = build("""{"type":"custom:bubble-card","card_type":"button","entity":"light.desk","card_layout":"large-2-rows",$opt,"sub_button":$four}""", "sections", 64)
                    assertEquals("dp=$dp $opt height 136 dp", Math.round(136 * dp), b.measuredHeight)
                    val subs = b.subLayer!!.views.values.toList()
                    assertEquals("dp=$dp $opt 4 rows", 4, subs.map { it.top }.distinct().size)
                    assertEquals("dp=$dp $opt 1 col", 1, subs.map { it.left }.distinct().size)
                }

                // 2. Separator without own rows keeps Bubble's 0.8 even with layout_options.grid_rows: 1 (tools/utils.js:1153).
                val sep = build("""{"type":"custom:bubble-card","card_type":"separator","name":"Lights","layout_options":{"grid_rows":1}}""", "sections", 56)
                assertEquals("dp=$dp separator keeps 0.8 rows (43.2 dp)", Math.round(43.2f * dp), sep.measuredHeight)

                // 3. Nested button in a stack inside a section (inGridSection=true, cardLayout=null) ignores layout_options.grid_rows.
                val nested = build("""{"type":"custom:bubble-card","card_type":"button","entity":"light.desk","card_layout":"large","layout_options":{"grid_rows":2}}""", "sections", 56, inGrid = true, cardLayout = null)
                assertEquals("dp=$dp nested stack button ignores grid_rows (56 dp)", Math.round(56 * dp), nested.measuredHeight)

                // 4. Sections 48 px rows: large-sub-buttons-grid + rows: 2 -> 104 dp and 2 rows x 2 columns.
                val g = build("""{"type":"custom:bubble-card","card_type":"button","entity":"light.desk","card_layout":"large-sub-buttons-grid","rows":2,"sub_button":$three}""", "sections", 48)
                assertEquals("dp=$dp 48px grid height 104 dp", Math.round(104 * dp), g.measuredHeight)
                val gSubs = g.subLayer!!.views.values.toList()
                assertEquals("dp=$dp 48px grid 2 rows", 2, gSubs.map { it.top }.distinct().size)
                assertEquals("dp=$dp 48px grid 2 cols", 2, gSubs.map { it.left }.distinct().size)

                // 5. Masonry: layout_options.grid_rows: 2 does nothing (not in a grid) -> 56 dp and 2x2.
                val m = build("""{"type":"custom:bubble-card","card_type":"button","entity":"light.desk","card_layout":"large-2-rows","layout_options":{"grid_rows":2},"sub_button":$four}""", "masonry", 64, inGrid = false)
                assertEquals("dp=$dp masonry layout_options ignored (56 dp)", Math.round(56 * dp), m.measuredHeight)
                val mSubs = m.subLayer!!.views.values.toList()
                assertEquals("dp=$dp masonry 2 rows", 2, mSubs.map { it.top }.distinct().size)
                assertEquals("dp=$dp masonry 2 cols", 2, mSubs.map { it.left }.distinct().size)
            }
        } finally {
            metrics.density = saved
        }
    }

    /** Standalone `sub-buttons` cards support `scrolling_effect` and `card_layout: large-2-rows` (20 px height, start-aligned), and Bubble buttons accept `plant` entities (`mdi:flower`, off in `ok`/`problem`). */
    @Test
    fun standaloneSubButtonsTwoRowsScrollingEffectAndPlantEntityAtEveryPanelDensity() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        val st = store(
            entity("light.desk", "on", "friendly_name" to "Desk"),
            entity("plant.fern", "problem", "friendly_name" to "Fern"),
        )
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                val subJson = """{
                    "type":"custom:bubble-card","card_type":"sub-buttons","card_layout":"large-2-rows",
                    "scrolling_effect":false,
                    "sub_button":{"bottom":[{"entity":"light.desk","show_name":true,"custom_height":44}]}
                }"""
                val subCard = card(subJson)
                assertTrue("dp=$dp sub-buttons large-2-rows + scrolling_effect should be native: ${subCard.unsupportedOptions}", subCard.unsupportedOptions.isEmpty())
                val subView = BubbleCardView(context(st), subCard)
                ShadowLooper.idleMainLooper()
                subView.measure(View.MeasureSpec.makeMeasureSpec(Math.round(324 * dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                subView.layout(0, 0, subView.measuredWidth, subView.measuredHeight)
                val btn = subView.subLayer!!.views.values.single()
                // .rows-2 .bubble-sub-button { height: 20px; justify-content: start } overrides custom_height (--bubble-sub-button-height).
                assertEquals("dp=$dp standalone large-2-rows sub-button height 20 dp", 20f * dp, btn.height.toFloat(), 1f)
                val icon = ParityViews.all(btn).filterIsInstance<MdiIconView>().single()
                // Start-aligned: icon starts at padding (8 dp), not centered (~140 dp).
                assertEquals("dp=$dp standalone large-2-rows icon starts at 8 dp", Math.round(8 * dp).toFloat(), icon.left.toFloat(), 1.5f)

                val plantJson = """{"type":"custom:bubble-card","card_type":"button","entity":"plant.fern","show_state":true}"""
                val plantCard = card(plantJson)
                assertTrue("dp=$dp plant button should be native: ${plantCard.unsupportedOptions}", plantCard.unsupportedOptions.isEmpty())
                val plantView = BubbleCardView(context(st), plantCard)
                ShadowLooper.idleMainLooper()
                plantView.measure(View.MeasureSpec.makeMeasureSpec(Math.round(324 * dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                plantView.layout(0, 0, plantView.measuredWidth, plantView.measuredHeight)
                val plantIcon = ParityViews.all(plantView).filterIsInstance<MdiIconView>().single()
                assertEquals("dp=$dp plant icon is mdi:flower", "mdi:flower", plantIcon.icon)
                // Bubble 3.4.3 tools/utils.js:471-517: neither "problem" nor "ok" is in activeStringStates, so icon alpha is 0.6 (.is-off).
                assertEquals("dp=$dp plant problem is off in Bubble", 0.6f, plantIcon.alpha, 0.01f)
            }
        } finally {
            metrics.density = saved
        }
    }

    @Test
    fun bubbleMasonryAndSectionGridDefaultsMatchUpstream() {
        fun grid(json: String) = dev.glassworks.engine.vitro.ui.HaGridSize.of(card(json), element = null)
        fun masonry(json: String) = dev.glassworks.engine.vitro.model.HaCardSize.of(card(json))

        // src/index.js:547-561: cover reports getCardSize() == 2; other non-pop-up card types report 1.
        assertEquals(2.0, masonry("""{"type":"custom:bubble-card","card_type":"cover","entity":"cover.blinds"}"""), 1e-6)
        assertEquals(1.0, masonry("""{"type":"custom:bubble-card","card_type":"button","entity":"light.lamp"}"""), 1e-6)
        assertEquals(1.0, masonry("""{"type":"custom:bubble-card","card_type":"media-player","entity":"media_player.tv"}"""), 1e-6)
        assertEquals(1.0, masonry("""{"type":"custom:bubble-card","card_type":"climate","entity":"climate.room"}"""), 1e-6)

        // src/index.js:569: horizontal-buttons-stack always defaults to 1.3 rows in sections.
        val hbs = grid("""{"type":"custom:bubble-card","card_type":"horizontal-buttons-stack","1_link":"#living"}""")
        assertEquals(12, hbs.columns)
        assertEquals(1.3, hbs.rowSize ?: Double.NaN, 1e-6)

        // src/index.js:571-573: separator uses 0.8 rows whenever rows is falsy (absent, null, 0, ""), auto for positive rows, and respects grid_options.rows.
        for (extra in listOf("", ""","rows":null""", ""","rows":0""", ""","rows":"" """)) {
            val sep = grid("""{"type":"custom:bubble-card","card_type":"separator","name":"Lights"$extra}""")
            assertEquals("separator with $extra -> 0.8 rows", 0.8, sep.rowSize ?: Double.NaN, 1e-6)
        }
        assertNull(grid("""{"type":"custom:bubble-card","card_type":"separator","name":"Lights","rows":2}""").rowSize)
        assertEquals(2.0, grid("""{"type":"custom:bubble-card","card_type":"separator","name":"Lights","grid_options":{"rows":2}}""").rowSize ?: Double.NaN, 1e-6)
    }
}
