/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaRelativeTime
import dev.glassworks.engine.vitro.cards.MushroomAppearance
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.mushroomRgbColor
import dev.glassworks.engine.vitro.cards.templateCardConfigVariable
import dev.glassworks.engine.vitro.cards.withTemplateCardVariables
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridSize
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Mushroom's select and template cards draw natively in every configuration their upstream source (Mushroom 5.3.0)
 * reads: an island page has none of HA's own elements they're built from (`ha-control-select-menu`, `ha-tile-icon`,
 * `hui-card-features`), so an island would send their whole view to HA's frontend. The routing half checks every
 * branch arm the sweep generated from the source (the parity corpus's `s-*` cases) and a cross product of the
 * appearance options; the rest checks what each new branch draws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
// Real fonts: the card places its lines by the letters' own heights.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomSelectTemplateNativeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private val now = 1_794_499_680_000L

    /** Templates the card subscribed to, by the text it sent. */
    private val templates = LinkedHashMap<String, (String) -> Unit>()

    private fun context(store: EntityStore, user: String = "Robin") = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { tpl, onRendered -> templates[tpl] = onRendered; {} },
        haUser = { JSONObject().put("name", user) },
        now = { now },
    )

    private fun card(json: String): CardConfig = LovelaceParser.parseCard(JSONObject(json))

    private fun select(state: String = "Eco", vararg attrs: Pair<String, Any?>) = EntityStore().apply {
        putLocal(
            EntityState(
                "select.heat_pump", state,
                mapOf("friendly_name" to "Heat Pump Mode", "options" to listOf("Comfort", "Eco", "Away")) + attrs,
                lastChanged = (now - 3_600_000L) / 1000.0, lastUpdated = (now - 120_000L) / 1000.0,
            ),
        )
    }

    private fun <V : View> laidOut(v: V, widthDp: Int = 262): V {
        ShadowLooper.idleMainLooper()
        val dp = activity.resources.displayMetrics.density
        v.measure(View.MeasureSpec.makeMeasureSpec((widthDp * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    private fun View.all(): List<View> {
        val out = ArrayList<View>()
        out += this
        if (this is ViewGroup) for (i in 0 until childCount) out += getChildAt(i).all()
        return out
    }

    private fun View.shownIn(root: View): Boolean {
        var cur: View = this
        while (cur !== root) {
            if (cur.visibility != View.VISIBLE) return false
            cur = cur.parent as? View ?: return false
        }
        return true
    }

    private fun View.shownTexts(): List<String> =
        all().filterIsInstance<TextView>().filter { it.shownIn(this) && it.text.isNotEmpty() }.map { it.text.toString() }

    /** [v]'s top edge in [root], in px. */
    private fun topIn(root: View, v: View): Int {
        var y = 0
        var cur: View = v
        while (cur !== root) { y += cur.top; cur = cur.parent as View }
        return y
    }

    // ---- Routing ----

    private fun assertDrawnNatively(json: JSONObject, what: String) {
        val c = LovelaceParser.parseCard(json)
        assertEquals("$what: ${c.unsupportedOptions}", emptyList<String>(), c.unsupportedOptions)
        assertEquals("$what routes native", CardRoute.NATIVE, c.compat.route)
        assertFalse("$what goes to an island", c.inIsland())
        assertNull("$what goes to HA's frontend", WebFallback.cardReason(c))
    }

    /**
     * The parity corpus's [type] cards that should draw natively: the sweep's case per upstream branch arm, the
     * transitions and the hand-written cases. A case that declares another `route` (a census case whose card_mod
     * reaches inside the card, which only an island can style) is left out, but only after checking that it isn't a
     * sweep case and that the compat rule really sends it where it says: the harness checks that route for every frame.
     */
    private fun corpusCards(type: String): List<Pair<String, JSONObject>> =
        File("src/test/parity/corpus").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }.mapNotNull { f ->
            val case = JSONObject(f.readText())
            val card = case.optJSONObject("card") ?: return@mapNotNull null
            if (card.optString("type") != type) return@mapNotNull null
            when (val route = case.optString("route", "native")) {
                "native" -> f.name to card
                else -> {
                    assertFalse("${f.name}: a sweep case covers a source branch, so it routes native", f.name.startsWith("s-") || case.has("branches"))
                    val c = LovelaceParser.parseCard(card)
                    when (route) {
                        "island" -> assertTrue("${f.name} says it routes to an island", c.inIsland())
                        "frontend" -> assertNotNull("${f.name} says it routes to HA's frontend", WebFallback.cardReason(c))
                        else -> throw AssertionError("${f.name}: unknown route $route")
                    }
                    null
                }
            }
        }

    @Test
    fun aDoubleTapKeepsBothCardsNative() {
        // Double tap is native on every card (ActionGestures, DoubleTapRoutingTest): the select card's, the template
        // card's, and the template icon's hold and double tap.
        assertDrawnNatively(JSONObject("""{"type": "custom:mushroom-select-card", "entity": "select.mode",
            "double_tap_action": {"action": "more-info"}}"""), "a select card with a double tap")
        assertDrawnNatively(JSONObject("""{"type": "custom:mushroom-template-card", "entity": "light.desk", "primary": "Desk",
            "double_tap_action": {"action": "toggle"}, "icon_hold_action": {"action": "more-info"},
            "icon_double_tap_action": {"action": "toggle"}}"""), "a template card with double taps")
    }

    @Test
    fun everySelectCaseTheSourceBranchesOnIsNative() {
        val cases = corpusCards("custom:mushroom-select-card")
        // The sweep writes one per arm of each field select-card.ts and its base card read (branches.json).
        assertTrue("found ${cases.size}", cases.count { it.first.startsWith("s-") } >= 25)
        for ((name, json) in cases) assertDrawnNatively(json, name)
    }

    @Test
    fun everyTemplateCaseTheSourceBranchesOnIsNative() {
        val cases = corpusCards("custom:mushroom-template-card")
        assertTrue("found ${cases.size}", cases.count { it.first.startsWith("s-") } >= 30)
        for ((name, json) in cases) assertDrawnNatively(json, name)
    }

    @Test
    fun everySelectAppearanceIsNative() {
        val infos = listOf(null, "name", "state", "last-changed", "last-updated", "none")
        for (layout in listOf(null, "default", "horizontal", "vertical")) for (primary in infos) for (secondary in infos)
            for (iconType in listOf(null, "icon", "entity-picture", "none")) for (fill in listOf(null, true, false)) {
                val json = JSONObject().put("type", "custom:mushroom-select-card").put("entity", "input_select.mode")
                    .put("icon_color", "deep-purple").put("name", JSONArray().put(JSONObject().put("type", "device")))
                layout?.let { json.put("layout", it) }
                primary?.let { json.put("primary_info", it) }
                secondary?.let { json.put("secondary_info", it) }
                iconType?.let { json.put("icon_type", it) }
                fill?.let { json.put("fill_container", it) }
                json.put("tap_action", JSONObject().put("action", "toggle")).put("hold_action", JSONObject().put("action", "more-info"))
                assertDrawnNatively(json, json.toString())
            }
    }

    @Test
    fun everyTemplateShapeIsNative() {
        val templated = listOf(
            "Hello, {{ user }}", "{{ area }} lights", "{{ config.entity }}", "{{ states(entity) }}", "plain", "",
        )
        for (text in templated) for (vertical in listOf(null, true, false)) for (position in listOf(null, "bottom", "inline")) {
            val json = JSONObject().put("type", "custom:mushroom-template-card").put("entity", "light.desk").put("area", "kitchen")
                .put("primary", text).put("secondary", text).put("icon", "{{ 'weather-sunny' }}").put("picture", text)
                .put("color", "{% if is_state(entity, 'on') %}amber{% endif %}").put("badge_icon", "mdi:alert")
                .put("badge_text", "{{ 3 }}").put("badge_color", "rgb(255, 0, 0)").put("layout", "Lounge")
                .put("multiline_secondary", true).put("fill_container", true).put("entity_id", JSONArray().put("sensor.a"))
                .put("features", JSONArray().put(JSONObject().put("type", "toggle")).put(JSONObject().put("type", "light-brightness")))
                .put("icon_hold_action", JSONObject().put("action", "more-info"))
            vertical?.let { json.put("vertical", it) }
            position?.let { json.put("features_position", it) }
            assertDrawnNatively(json, json.toString())
        }
        // No entity at all, or an empty one: still native.
        assertDrawnNatively(JSONObject("""{"type": "custom:mushroom-template-card", "entity": "", "color": "", "badge_color": ""}"""), "empty")
    }

    // ---- Appearance ----

    @Test
    fun appearanceFollowsComputeAppearance() {
        assertEquals(MushroomAppearance("default", false, "name", "state", "icon"), MushroomAppearance.of(JSONObject()))
        assertEquals(
            MushroomAppearance("vertical", false, "none", "none", "none"),
            MushroomAppearance.of(JSONObject("""{"vertical": true, "hide_name": true, "hide_state": true, "hide_icon": true}""")),
        )
        // `layout ?? …`: set wins over `vertical`; the infos `||` their defaults, so "" is the default.
        val a = MushroomAppearance.of(JSONObject("""{"layout": "horizontal", "vertical": true, "primary_info": "", "hide_name": true, "use_entity_picture": true}"""))
        assertEquals("horizontal", a.layout)
        assertEquals("none", a.primaryInfo)
        assertEquals("entity-picture", a.iconType)
        assertTrue(MushroomAppearance.of(JSONObject("""{"primary_info": "none", "secondary_info": "none", "icon_type": "none"}""")).noContent)
    }

    @Test
    fun rgbColorsReadAsComputeRgbColor() {
        val ctx = context(EntityStore())
        assertEquals(Color.rgb(244, 67, 54), mushroomRgbColor(ctx, "red"))
        assertEquals(Color.rgb(96, 96, 96), mushroomRgbColor(ctx, "dark-grey"))
        assertEquals(Color.rgb(255, 0, 0), mushroomRgbColor(ctx, "#f00"))
        assertEquals(Color.rgb(1, 2, 3), mushroomRgbColor(ctx, "1, 2, 3"))
        // `rgb(tomato)` and `rgb()` aren't CSS: the browser drops them.
        assertNull(mushroomRgbColor(ctx, "tomato"))
        assertNull(mushroomRgbColor(ctx, "#zz0000"))
    }

    // ---- Select ----

    private fun selectCard(extra: String, store: EntityStore = select()): MushroomSelectCardView =
        laidOut(MushroomSelectCardView(context(store), card("""{"type": "custom:mushroom-select-card", "entity": "select.heat_pump"$extra}""")), 400)

    private fun dropdown(card: View): View = card.all().first { it.contentDescription == "Choose option" }

    @Test
    fun horizontalDropdownTakesTheRowsOtherHalf() {
        val card = selectCard(""", "layout": "horizontal"""")
        val dp = activity.resources.displayMetrics.density
        // Not a 36 px button square: the select fills what the info leaves (#1054).
        assertTrue("dropdown ${dropdown(card).width / dp} px", dropdown(card).width / dp > 150)
        assertTrue("Eco" in dropdown(card).shownTexts())
    }

    @Test
    fun verticalStacksTheIconOverCenteredInfo() {
        val card = selectCard(""", "layout": "vertical"""")
        val name = card.all().filterIsInstance<TextView>().first { it.text.toString() == "Heat Pump Mode" }
        assertTrue(topIn(card, card.iconView) + card.iconView.height <= topIn(card, name))
        assertEquals(android.view.Gravity.CENTER_HORIZONTAL, name.gravity and android.view.Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    @Test
    fun infosShowWhatTheConfigAsksFor() {
        val changed = HaRelativeTime.format(now - 3_600_000L, now, capitalize = true)
        val updated = HaRelativeTime.format(now - 120_000L, now, capitalize = true)
        val a = selectCard(""", "primary_info": "last-changed", "secondary_info": "name"""")
        assertEquals(listOf(changed, "Heat Pump Mode"), a.shownTexts().take(2))
        val b = selectCard(""", "primary_info": "state", "secondary_info": "last-updated"""")
        assertEquals(listOf("Eco", updated), b.shownTexts().take(2))
        val c = selectCard(""", "primary_info": "none", "secondary_info": "none"""")
        // Only the dropdown's option is left.
        assertEquals(listOf("Eco"), c.shownTexts())
    }

    @Test
    fun aTimestampStateIsRelativeAsMushroomsOtherCardsDrawIt() {
        // computeInfoDisplay's "state": a timestamp sensor's state as a capitalized relative time (TimestampText.MUSHROOM).
        val st = EntityStore().apply {
            putLocal(EntityState("sensor.next_alarm", "2026-11-12T08:28:00+00:00", mapOf("friendly_name" to "Next alarm", "device_class" to "timestamp")))
        }
        val card = laidOut(MushroomSelectCardView(context(st), card("""{"type": "custom:mushroom-select-card", "entity": "sensor.next_alarm", "primary_info": "state", "secondary_info": "none"}""")), 400)
        val expected = HaRelativeTime.format(1_794_472_080_000L, now, capitalize = true)
        assertEquals(listOf(expected), card.shownTexts())
    }

    @Test
    fun noIconAndNoInfoLeavesTheSelectAlone() {
        val none = selectCard(""", "icon_type": "none"""")
        assertFalse(none.iconView.shownIn(none))
        val bare = selectCard(""", "icon_type": "none", "primary_info": "none", "secondary_info": "none"""")
        assertFalse(bare.iconView.shownIn(bare))
        val dp = activity.resources.displayMetrics.density
        // `no-content`: the actions alone, --spacing (10 px) in on every side, at the icon's 36 px height.
        assertEquals(36f, dropdown(bare).height / dp, 1f)
        assertEquals(56f, bare.height / dp, 1.5f)
    }

    @Test
    fun iconColorTintsTheShape() {
        val red = selectCard(""", "icon_color": "red"""")
        val icon = red.iconView.all().filterIsInstance<MdiIconView>().first()
        assertEquals(Color.rgb(244, 67, 54), icon.tintColor)
        // A color CSS can't read: the text color and no disc.
        val bad = selectCard(""", "icon_color": "tomato"""")
        val badIcon = bad.iconView.all().filterIsInstance<MdiIconView>().first()
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        assertEquals(theme.primaryTextColor, badIcon.tintColor)
        assertEquals(Color.TRANSPARENT, ((bad.iconView.background as GradientDrawable).color?.defaultColor))
    }

    @Test
    fun aMissingOptionLeavesTheBoxEmptyAndTheMenuReadsLabels() {
        val card = selectCard("", select("unavailable"))
        assertFalse("Eco" in dropdown(card).shownTexts())
        assertEquals(listOf("Comfort", "Eco", "Away"), card.options())
    }

    @Test
    fun anEntitylessMushroomCardHoldsItsSlot() {
        assertEquals(HaGridSize(6, 2), HaGridSize.defaults(card("""{"type": "custom:mushroom-select-card", "entity": ""}""")))
        assertEquals(HaGridSize(6, 3), HaGridSize.defaults(card("""{"type": "custom:mushroom-select-card", "entity": "select.a", "layout": "vertical"}""")))
    }

    // ---- Template ----

    private fun templateCard(json: String, store: EntityStore = EntityStore()): TileCardView =
        laidOut(TileCardView(context(store), card(json)))

    @Test
    fun templatesGetMushroomsVariables() {
        // Unchanged when it uses none of them, so a plain template is the same subscription as before.
        assertEquals("{{ 1 }}", withTemplateCardVariables("{{ 1 }}", "light.desk", "kitchen", "Robin", JSONObject()))
        assertEquals(
            "{% set user = \"Robin \\\"R\\\"\" %}Hi {{ user }}",
            withTemplateCardVariables("Hi {{ user }}", null, null, "Robin \"R\"", JSONObject()),
        )
        assertEquals("{% set area = \"kitchen\" %}{{ area_name(area) }}", withTemplateCardVariables("{{ area_name(area) }}", null, "kitchen", "Robin", null))
        // No `area` in the config: not defined.
        assertEquals("{{ area }}", withTemplateCardVariables("{{ area }}", null, null, "Robin", null))
        val cfg = templateCardConfigVariable(JSONObject("""{"type": "custom:mushroom-template-card", "entity": "light.desk", "icon_color": "red", "layout": "vertical", "fill_container": true}"""))
        assertEquals("red", cfg.getString("color"))
        assertTrue(cfg.getBoolean("vertical"))
        assertFalse(cfg.has("fill_container") || cfg.has("icon_color") || cfg.has("layout"))
        assertEquals("more-info", cfg.getJSONObject("tap_action").getString("action"))
        assertEquals("toggle", cfg.getJSONObject("icon_tap_action").getString("action"))
        // A template it runs may name config.
        for (t in listOf("{% include 'a.jinja' %}", "{%- include 'a.jinja' %}", "{%extends 'a.jinja'%}", "{% import 'a.jinja' as a with\n  context %}", "{% from 'a.jinja' import b with context -%}")) {
            assertTrue(t, withTemplateCardVariables(t, null, null, null, cfg).startsWith("{% set config = "))
        }
        // A macro gets no context unless it's asked for, whatever its file is called.
        for (t in listOf("{% import 'a.jinja' as a %}", "{% import 'include.jinja' as a %}", "{% from 'extends.jinja' import b %}", "{% import 'with context.jinja' as a %}", "Please include 'milk'")) {
            assertEquals(t, withTemplateCardVariables(t, null, null, null, cfg))
        }
        val sent = withTemplateCardVariables("{{ config.entity }}", "light.desk", null, null, cfg)
        assertTrue(sent, sent.startsWith("{% set config = \"{") && sent.endsWith(" | from_json %}{% set entity = 'light.desk' %}{{ config.entity }}"))

        // The card sends them.
        templateCard("""{"type": "custom:mushroom-template-card", "primary": "Hello, {{ user }}", "area": "kitchen", "secondary": "{{ area }}"}""")
        assertTrue(templates.keys.toString(), "{% set user = \"Robin\" %}Hello, {{ user }}" in templates.keys)
        assertTrue(templates.keys.toString(), "{% set area = \"kitchen\" %}{{ area }}" in templates.keys)
    }

    @Test
    fun badgeTextTakesTheBadgesPlace() {
        val card = templateCard("""{"type": "custom:mushroom-template-card", "primary": "Mail", "icon": "mdi:mailbox", "badge_icon": "mdi:email", "badge_text": "3"}""")
        assertTrue("3" in card.shownTexts())
        val m = card.mushroom!!
        assertTrue(m.badge.shownIn(card))
        assertFalse(m.badgeIcon.shownIn(card))
        // Without an icon or picture there's no ha-tile-icon, so no badge.
        val bare = templateCard("""{"type": "custom:mushroom-template-card", "primary": "Mail", "badge_text": "3"}""")
        assertFalse("3" in bare.shownTexts())
    }

    @Test
    fun aBareIconNameDrawsNothing() {
        val card = templateCard("""{"type": "custom:mushroom-template-card", "primary": "Out", "icon": "weather-foggy-night"}""")
        assertFalse(card.mushroom!!.icon.shownIn(card))
        val sunny = templateCard("""{"type": "custom:mushroom-template-card", "primary": "Out", "icon": "weather-sunny"}""")
        assertNotNull(sunny.mushroom!!.icon.picture)
    }

    @Test
    fun aFeatureOnlyCardKeepsItsTopInset() {
        // `.container.feature-only`: no icon or text, the features with --ha-space-3 all around, also after the
        // entity's state is drawn (bindFeatures) and after it changes.
        val st = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("brightness"), "brightness" to 128)))
        }
        val card = templateCard("""{"type": "custom:mushroom-template-card", "entity": "light.desk", "features": [{"type": "toggle"}]}""", st)
        val dp = activity.resources.displayMetrics.density
        val column = card.mushroom!!.row.parent as View
        assertEquals(12f, column.paddingTop / dp, 0.5f)
        st.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("brightness"))))
        ShadowLooper.idleMainLooper()
        assertEquals(12f, column.paddingTop / dp, 0.5f)
        // With text the inset goes.
        val withText = templateCard("""{"type": "custom:mushroom-template-card", "entity": "light.desk", "primary": "Desk", "features": [{"type": "toggle"}]}""", st)
        assertEquals(0, (withText.mushroom!!.row.parent as View).paddingTop)
    }

    @Test
    fun featuresSitUnderTheContentInTheCardsColor() {
        val st = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("brightness"), "brightness" to 128)))
        }
        val card = templateCard(
            """{"type": "custom:mushroom-template-card", "entity": "light.desk", "primary": "Desk", "features": [{"type": "toggle"}]}""", st,
        )
        val toggle = card.all().single { it.tag == "tile-feature:toggle" } as ViewGroup
        val sw = toggle.getChildAt(0)
        assertEquals("Toggle", sw.contentDescription)
        val dp = activity.resources.displayMetrics.density
        // The content's 56 px, then the 42 px feature 12 px in.
        assertTrue("card ${card.height / dp}", card.height / dp >= 56 + 42 + 12 - 1)
        val name = card.all().filterIsInstance<TextView>().first { it.text.toString() == "Desk" }
        assertTrue(topIn(card, name) < topIn(card, sw))
        assertEquals(HaGridSize(6, 2), HaGridSize.defaults(card("""{"type": "custom:mushroom-template-card", "primary": "Desk", "features": [{"type": "toggle"}]}""")))
        assertEquals(
            HaGridSize(12, 1),
            HaGridSize.defaults(card("""{"type": "custom:mushroom-template-card", "primary": "Desk", "features_position": "inline", "features": [{"type": "toggle"}]}""")),
        )
        // Inline: the feature beside the content, in a row.
        val inline = templateCard(
            """{"type": "custom:mushroom-template-card", "entity": "light.desk", "primary": "Desk", "features_position": "inline", "features": [{"type": "toggle"}]}""", st,
        )
        val inlineSw = (inline.all().single { it.tag == "tile-feature:toggle" } as ViewGroup).getChildAt(0)
        val desk = inline.all().filterIsInstance<TextView>().first { it.text.toString() == "Desk" }
        assertTrue(topIn(inline, inlineSw) < topIn(inline, desk) + desk.height)
        assertTrue(inline.mushroom!!.row.all().contains(inlineSw))
        assertEquals(LinearLayout.HORIZONTAL, (inline.mushroom!!.row as LinearLayout).orientation)
    }
}
