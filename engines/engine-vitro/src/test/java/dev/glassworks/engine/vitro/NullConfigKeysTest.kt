/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A YAML key left empty (`color:`) arrives as JSON `null`, which Android's org.json reads as the text "null" (#1659).
 * Where HA's check is truthy (`config.x ?`, `config.x || d`) or nullish (`config.x ?? d`), null is the key left out:
 * each card here draws a null key exactly as it draws the key absent. The configs read nulls as a panel does
 * ([android]: every object, nested ones too), since the host JVM's org.json hides the bug.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-land-mdpi")
class NullConfigKeysTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    /** Where the cards navigated to (`navigate` and `url` actions alike). */
    private val navigated = ArrayList<String>()

    @After fun forget() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = { navigated += it }, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** [json] with every object, at every depth, reading a JSON null as Android's org.json does. */
    private fun android(json: String): JSONObject = deep(JSONObject(json)) as JSONObject

    private fun deep(v: Any?): Any? = when (v) {
        is JSONObject -> AndroidJson().also { o -> v.keys().forEach { k -> o.put(k, deep(v.get(k))) } }
        is JSONArray -> JSONArray().also { a -> for (i in 0 until v.length()) a.put(deep(v.get(i))) }
        else -> v
    }

    private fun card(json: String) = CardConfig(JSONObject(json).getString("type"), android(json))

    private fun lay(v: View, w: Int = 400): View {
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
        return v
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** What a card shows: its texts, and its icons with their colors. */
    private fun drawn(v: View): List<String> = all(v).mapNotNull {
        when {
            it.visibility != View.VISIBLE -> null
            it is TextView -> "text ${it.text}"
            it is MdiIconView -> "icon ${it.icon} ${Integer.toHexString(it.tintColor)}"
            else -> null
        }
    }

    @Test fun aCardsThemeEntityAndTitleLeftEmptyAreNone() {
        val c = card("""{"type": "tile", "theme": null, "entity": null, "title": null}""")
        assertNull("theme", c.theme)
        assertNull("entity", c.entity)
        assertNull("title", c.title)
    }

    @Test fun aViewsTitlePathIconThemeAndBackgroundLeftEmptyAreNone() {
        val v = LovelaceParser.parseView(0, android("""{"title": null, "path": null, "icon": null, "theme": null, "background": null, "cards": []}"""))
        assertEquals("HA's default title", "View 1", v.title)
        assertNull("path", v.path)
        assertNull("icon", v.icon)
        assertNull("theme", v.theme)
        assertNull("background", v.background)
    }

    @Test fun anEntitiesCardsEmptyTitleIsNoHeaderInItsSize() {
        // getCardSize: `this._config.title ? 2 : 0`.
        assertEquals(HaCardSize.of(card("""{"type": "entities", "entities": ["light.a"]}""")),
            HaCardSize.of(card("""{"type": "entities", "title": null, "entities": ["light.a"]}""")), 0.0)
    }

    @Test fun anEntitiesCardsEmptyHeaderToggleIsNoToggle() {
        // hui-entities-card's computeShowHeaderToggle: `show_header_toggle === undefined` counts the rows; a null is
        // defined, so it's `!!config.show_header_toggle`, false: no switch, drawn or sized, as with false.
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        store.putLocal(EntityState("light.b", "on", mapOf("friendly_name" to "B")))
        fun entities(toggle: String) = card("""{"type": "entities", "title": "Lights"$toggle, "entities": ["light.a", "light.b"]}""")
        fun switches(c: CardConfig) = all(lay(EntitiesCardView(ctx(), c))).count { it is dev.glassworks.engine.vitro.cards.HaSwitchView && it.visibility == View.VISIBLE }
        val off = entities(""", "show_header_toggle": false""")
        val empty = entities(""", "show_header_toggle": null""")
        assertEquals("drawn as false", switches(off), switches(empty))
        assertEquals("sized as false", HaCardSize.of(off), HaCardSize.of(empty), 0.0)
        assertTrue("two lights and a title: a header switch by default", switches(entities("")) > switches(off))
    }

    @Test fun aGaugeSegmentsEmptyColorAndLabelAreNone() {
        // hui-gauge-card: `segment.label ?` replaces the value. An empty color draws as a missing one: --info-color in
        // Vitro, where HA gives a segment without a color no stroke at all (hui-gauge-card.ts:331), a known difference.
        store.putLocal(EntityState("sensor.ink", "74", mapOf("friendly_name" to "Ink", "unit_of_measurement" to "%")))
        fun gauge(seg: String) = lay(GaugeCardView(ctx(), card("""{"type": "gauge", "entity": "sensor.ink", "needle": true, "segments": [{"from": 0$seg}]}""")))
        val absent = gauge("")
        val empty = gauge(""", "color": null, "label": null""")
        assertEquals(drawn(absent), drawn(empty))
        assertEquals(all(absent).mapNotNull { it.contentDescription?.toString() }, all(empty).mapNotNull { it.contentDescription?.toString() })
        assertEquals((absent as GaugeCardView).severityOf(74.0), (empty as GaugeCardView).severityOf(74.0))
    }

    @Test fun aHeadingAndItsEntitiesLeftEmptyDrawAsLeftOut() {
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen")))
        fun heading(extra: String, badge: String) = lay(HeadingCardView(ctx(),
            card("""{"type": "heading"$extra, "badges": [{"type": "entity", "entity": "light.kitchen", "state_content": ["name", "state"]$badge}]}""")))
        // The badge shows its name (state_content has it), so an empty `name` must be the entity's, not "null".
        val absent = heading(""", "heading": "Kitchen"""", "")
        val empty = heading(""", "heading": "Kitchen", "subtitle": null""", """, "icon": null, "color": null, "name": null""")
        assertEquals(drawn(absent), drawn(empty))
        // hui-entity-heading-badge: `{...DEFAULT_CONFIG, ...config}`, then `config.show_icon ?` and `config.show_state ?`:
        // a null there replaces the default and hides the icon and the state, as false does.
        val hidden = heading(""", "heading": "Kitchen"""", """, "show_icon": false, "show_state": false""")
        val nulls = heading(""", "heading": "Kitchen"""", """, "show_icon": null, "show_state": null""")
        assertEquals(drawn(hidden), drawn(nulls))
        assertTrue("the icon and state hidden: ${drawn(nulls)}", drawn(nulls) != drawn(absent))
        // `this._config.heading ?`: no heading at all, never the text "null".
        val none = heading(""", "heading": null""", "")
        assertTrue(drawn(none).toString(), drawn(none).none { "null" in it })
    }

    @Test fun aTilesEmptyColorIsTheStatesColor() {
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen")))
        val absent = lay(TileCardView(ctx(), card("""{"type": "tile", "entity": "light.kitchen"}""")))
        val empty = lay(TileCardView(ctx(), card("""{"type": "tile", "entity": "light.kitchen", "color": null}""")))
        assertEquals(drawn(absent), drawn(empty))
    }

    @Test fun anEntityCardsEmptyColorAndStateColorAreTheDefaults() {
        // hui-entity-card: `Boolean(config.color) || (config.state_color ?? domain === "light")`: a light is colored.
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen")))
        val absent = lay(EntityCardView(ctx(), card("""{"type": "entity", "entity": "light.kitchen"}""")))
        val empty = lay(EntityCardView(ctx(), card("""{"type": "entity", "entity": "light.kitchen", "color": null, "state_color": null}""")))
        assertEquals(drawn(absent), drawn(empty))
        // Anything but a light isn't colored by default: an empty color doesn't color it either. (This is the case
        // that tells `colored` reading "null" as a color apart: on a light both are colored.)
        store.putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        val plain = lay(EntityCardView(ctx(), card("""{"type": "entity", "entity": "switch.fan"}""")))
        val emptyColor = lay(EntityCardView(ctx(), card("""{"type": "entity", "entity": "switch.fan", "color": null}""")))
        assertEquals(drawn(plain), drawn(emptyColor))
    }

    @Test fun anActionsPathUrlAndPerformActionLeftEmptyAreNone() {
        // HA's handleAction: `if (actionConfig.navigation_path)`, `if (actionConfig.url_path)` and
        // `actionConfig.perform_action || actionConfig.service` (handle-action.ts, frontend 20261125.1): a null is none,
        // so HA tells "no navigation path" in a toast where Vitro navigated to "null" (#1659).
        fun parse(json: String) = ActionConfig.parse(android(json))
        assertNull("navigation_path", parse("""{"action": "navigate", "navigation_path": null}""").navigationPath)
        assertNull("url_path", parse("""{"action": "url", "url_path": null}""").urlPath)
        assertEquals("perform_action falls back to service", "light.toggle",
            parse("""{"action": "perform-action", "perform_action": null, "service": "light.toggle"}""").service)
        assertNull("neither", parse("""{"action": "perform-action", "perform_action": null, "service": null}""").service)
    }

    @Test fun aTapThatNavigatesNowhereNavigatesNowhere() {
        store.putLocal(EntityState("sensor.t", "21.4", mapOf("friendly_name" to "Temp", "unit_of_measurement" to "°C")))
        val tile = lay(TileCardView(ctx(), card("""{"type": "tile", "entity": "sensor.t", "tap_action": {"action": "navigate", "navigation_path": null}}""")))
        all(tile).filter { it.hasOnClickListeners() }.forEach { it.performClick() }
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), navigated)
    }

    @Test fun anAreaCardsNavigationPathLeftEmptyIsNoTapAction() {
        // hui-area-card: `navigation_path` makes the tap navigate only when it's set (truthy); HA's tap_action is none.
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "kitchen").put("name", "Kitchen").put("icon", "mdi:stove").put("picture", JSONObject.NULL)))
        val area = AreaCardView(ctx(), card("""{"type": "area", "area": "kitchen", "navigation_path": null}"""))
        assertFalse("not clickable, as with no navigation_path", area.isClickable)
    }

    @Test fun aMiniGraphsTapLeftWithoutItsPathOrUrlDoesNothing() {
        // mini-graph-card 0.13.0's handleClick: `navigation_path` and `url` are used only when set.
        store.putLocal(EntityState("sensor.t", "21.4", mapOf("friendly_name" to "Temp", "unit_of_measurement" to "°C")))
        for (tap in listOf("""{"action": "navigate", "navigation_path": null}""", """{"action": "url", "url": null}""")) {
            navigated.clear()
            val graph = MiniGraphCardView(ctx(), card("""{"type": "custom:mini-graph-card", "entities": ["sensor.t"], "tap_action": $tap}"""))
            lay(graph).performClick()
            ShadowLooper.idleMainLooper()
            assertEquals(tap, emptyList<String>(), navigated)
        }
    }
}
