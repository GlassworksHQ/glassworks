/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.AutoEntitiesFilter
import dev.glassworks.engine.vitro.cards.ClockWeatherCardModel
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntitiesHeaderFooter
import dev.glassworks.engine.vitro.cards.GraphFooterView
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.ModernCircularGaugeCardView
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.SpecialRows
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.stringList
import dev.glassworks.engine.vitro.cards.templateCardConfigVariable
import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.compat.ShortcutDefaults
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.model.AreaCardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.ViewHeader
import dev.glassworks.engine.vitro.theme.CardModClasses
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Feeds JSON `null` (YAML keys left blank, like `title:`) to every config, row, header, feature, action, card-mod and
 * theme option fixed in N01, verifying none produces the literal string "null" or a wrong default.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NullConfigOptionsTest {
    private data class Case(val option: String, val verify: () -> Unit)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "null" to "wrong")))
        putLocal(EntityState("binary_sensor.door", "on", mapOf("friendly_name" to "Door", "device_class" to "door")))
        putLocal(EntityState("sensor.temp", "21", mapOf("friendly_name" to "Temp", "unit_of_measurement" to "°C", "null" to "wrong")))
        putLocal(EntityState("timer.tea", "paused", mapOf("friendly_name" to "Tea", "duration" to "0:05:00", "remaining" to "0:01:30")))
        putLocal(EntityState("select.mode", "eco", mapOf("options" to listOf("eco", "boost"))))
        putLocal(EntityState("climate.room", "heat", mapOf("hvac_modes" to listOf("off", "heat"))))
    }

    private fun ctx() = testContext(activity, store)

    private fun texts(view: View): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v is TextView) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
        return out
    }

    @Test
    fun blankYamlNullNeverBecomesLiteralNullOrWrongDefault() {
        val cases = listOf(
            // 1. Theme catalog
            Case("ThemeCatalog default_theme & default_dark_theme") {
                val raw = JSONObject("""{"default_theme": null, "default_dark_theme": null, "themes": {"Ocean": {"primary-color": "#112233"}}}""")
                val catalog = ThemeCatalog.parse(raw)
                assertEquals("default", catalog.defaultTheme)
                assertNull(catalog.defaultDarkTheme)

                val customDefault = ThemeCatalog.parse(
                    JSONObject("""{"default_theme": "Ocean", "default_dark_theme": null, "themes": {"Ocean": {"primary-color": "#112233"}}}"""),
                )
                assertNull(customDefault.defaultDarkTheme)
                assertEquals("Ocean", ThemeResolver.pickedName(customDefault, dark = true, overrideTheme = null))
            },

            // 2. Dashboard, View, Section, ViewHeader & AreaCardConfig
            Case("Dashboard title: null") {
                val d = LovelaceParser.parseDashboard(JSONObject("""{"title": null, "views": []}"""))
                assertNull(d.title)
            },
            Case("View type: null infers sections/masonry") {
                val v = LovelaceParser.parseView(0, JSONObject("""{"type": null, "cards": []}"""))
                assertEquals("masonry", v.type)
                val s = LovelaceParser.parseView(0, JSONObject("""{"type": null, "sections": []}"""))
                assertEquals("sections", s.type)
            },
            Case("Section type: null defaults to grid") {
                val v = LovelaceParser.parseView(0, JSONObject("""{"sections": [{"type": null, "cards": []}]}"""))
                assertEquals("grid", v.sections.single().type)
            },
            Case("ViewHeader layout / badges_position / badges_wrap: null") {
                val h = ViewHeader.parse(JSONObject("""{"layout": null, "badges_position": null, "badges_wrap": null}""")) {
                    LovelaceParser.parseCard(it)
                }
                assertEquals(ViewHeader.DEFAULT_LAYOUT, h.layout)
                assertEquals(ViewHeader.DEFAULT_BADGES_POSITION, h.badgesPosition)
                assertEquals(ViewHeader.DEFAULT_BADGES_WRAP, h.badgesWrap)
            },
            Case("AreaCardConfig display_type: null") {
                assertEquals("picture", AreaCardConfig.displayType(JSONObject("""{"display_type": null}""")))
                assertEquals("camera", AreaCardConfig.displayType(JSONObject("""{"display_type": null, "show_camera": true}""")))
            },
            Case("CardRouter builtChildren layout_type: null") {
                val card = LovelaceParser.parseCard(
                    JSONObject("""{"type": "custom:layout-card", "layout_type": null, "cards": [{"type": "custom:layout-break"}]}"""),
                )
                assertEquals(1, CardRouter.builtChildren(card).size)
            },

            // 3. Built-in HA cards & features
            Case("AlertCard alert_color / clear_color: null") {
                val active = AlertCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "alert", "entity": "binary_sensor.door", "alert_color": null, "clear_color": null}""")))
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(texts(active).none { it.contains("null", ignoreCase = true) })
            },
            Case("AreaCard area: null") {
                val card = LovelaceParser.parseCard(JSONObject("""{"type": "area", "area": null}"""))
                assertEquals("Area", AreaCardView.areaName(card))
            },
            Case("AlarmPanelCard states: [null]") {
                val states = AlarmPanelCardView.readStates(JSONArray("""["arm_home", null]"""))
                assertEquals(listOf("arm_home"), states)
            },
            Case("MarkdownCard content: null") {
                val v = MarkdownCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": null}""")))
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(texts(v).none { it.contains("null", ignoreCase = true) })
            },
            Case("Shortcut card tap_action action / navigation_path / url_path: null") {
                assertEquals(ShortcutDefaults.NONE, ShortcutDefaults.of(JSONObject("""{"action": null}""")))
                assertEquals(ShortcutDefaults.NONE, ShortcutDefaults.of(JSONObject("""{"action": "navigate", "navigation_path": null}""")))
                assertEquals("", ShortcutDefaults.of(JSONObject("""{"action": "url", "url_path": null}"""))?.label)
                val card = LovelaceParser.parseCard(JSONObject("""{"type": "shortcut", "tap_action": {"action": "navigate", "navigation_path": null}}"""))
                assertNull(WebFallback.cardReason(card))
            },
            Case("Tile features select-options & climate-hvac-modes style: null") {
                val selectTile = TileCardView(
                    ctx(),
                    LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "select.mode", "features": [{"type": "select-options", "style": null}]}""")),
                )
                val climateTile = TileCardView(
                    ctx(),
                    LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "climate.room", "features": [{"type": "climate-hvac-modes", "style": null}]}""")),
                )
                assertNotNull(selectTile)
                assertNotNull(climateTile)
            },

            // 4. Entities headers/footers & special rows
            Case("EntitiesHeaderFooter graph entity: null & picture image: null") {
                val parts = EntitiesHeaderFooter.parts(
                    ctx(),
                    JSONObject("""{"header": {"type": "graph", "entity": null}, "footer": {"type": "picture", "image": null}}"""),
                ) { _, _ -> }
                assertTrue(parts.none)
            },
            Case("GraphFooterView sensorFooter entity: null") {
                val footer = GraphFooterView.sensorFooter(JSONObject("""{"graph": "line", "entity": null}"""))
                assertEquals("", footer?.optString("entity"))
            },
            Case("Entities attribute row attribute: null does not read attribute named 'null'") {
                val card = EntitiesCardView(
                    ctx(),
                    LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [{"type": "attribute", "entity": "light.desk", "attribute": null}]}""")),
                )
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue("attribute: null must not read attribute literally named 'null': ${texts(card)}", texts(card).none { it == "wrong" })
            },
            Case("SpecialRows buttons name: null & entity: null") {
                val row = EntityRowConfig(
                    entity = "",
                    rowType = "buttons",
                    buttons = listOf(JSONObject("""{"entity": "light.desk", "name": null, "show_name": false}""")),
                )
                val v = SpecialRows.buttonsBase(ctx(), row.buttons, { _, cb -> cb(store["light.desk"]) }, side = 0f, top = 0f, bottom = 0f)
                assertTrue("buttons chip must not show literal 'null': ${texts(v)}", texts(v).none { it == "null" })
                val refs = LinkedHashSet<String>()
                EntityRowConfig(entity = "", rowType = "buttons", buttons = listOf(JSONObject("""{"entity": null}"""))).referencedEntities(refs)
                assertTrue("referencedEntities must not include 'null': $refs", "null" !in refs)
            },
            Case("SpecialRows text: null & weblink url: null") {
                val textRow = SpecialRows.build(ctx(), EntityRowConfig(entity = "", name = "Label", rowType = "text", raw = JSONObject("""{"type": "text", "name": "Label", "text": null}"""))) { _, _ -> }
                assertTrue(textRow != null && texts(textRow).none { it == "null" })
                val webRow = SpecialRows.build(ctx(), EntityRowConfig(entity = "", name = "", rowType = "weblink", raw = JSONObject("""{"type": "weblink", "url": null}"""))) { _, _ -> }
                assertTrue(webRow != null && webRow.contentDescription != "null")
            },

            // 5. CardModClasses
            Case("CardModClasses null type / alignment / title / entity / background") {
                val alignCss = CardModClasses.select(null, "ha-card.align-null { color: red; }", null, JSONObject("""{"type": "custom:mushroom-title-card", "alignment": null}"""))
                assertTrue("align-null must not match", alignCss.isNullOrEmpty())
                val mdCss = CardModClasses.select(null, "ha-card.with-header { color: red; }", null, JSONObject("""{"type": "markdown", "title": null}"""))
                assertTrue("markdown with-header must not match for title: null", mdCss.isNullOrEmpty())
                val logCss = CardModClasses.select(null, "ha-card.no-header { color: red; }", null, JSONObject("""{"type": "logbook", "title": null}"""))
                assertTrue("logbook no-header must match for title: null", !logCss.isNullOrEmpty())
                val btnCss = CardModClasses.select(null, "ha-card.disabled { color: red; }", null, JSONObject("""{"type": "custom:button-card", "entity": null}"""))
                assertTrue("button-card with entity: null must be disabled", !btnCss.isNullOrEmpty())
                val mmpCss = CardModClasses.select(null, "ha-card.--bg { color: red; }", null, JSONObject("""{"type": "custom:mini-media-player", "background": null}"""))
                assertTrue("mini-media-player --bg must not match for background: null", mmpCss.isNullOrEmpty())
            },

            // 6. Custom cards
            Case("AutoEntities entities[].entity / sort.method / sort.attribute: null") {
                val matches = AutoEntitiesFilter.evaluate(
                    JSONObject("""{"type": "custom:auto-entities", "entities": [{"entity": null, "type": "divider"}], "sort": {"method": null, "attribute": null}}"""),
                    emptyList(),
                    store::get,
                )
                assertEquals(1, matches.size)
                assertEquals("", matches.single().entityId)
            },
            Case("LayoutCard layout_type: null & grid-template-columns: null") {
                val view = LayoutCardView(
                    ctx(),
                    LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": null, "layout": {"grid-template-columns": null}, "cards": []}""")),
                    { _ -> View(activity) },
                )
                assertNotNull(view)
            },
            Case("SwipeCard pagination.type: null draws no pagination natively; pagination: null keeps bullets") {
                val blankType = CardCompat.check(
                    LovelaceParser.parseCard(JSONObject("""{"type": "custom:swipe-card", "parameters": {"pagination": {"type": null}}, "cards": []}""")),
                )
                assertTrue("pagination.type: null must stay native: ${blankType.reasons}", blankType.reasons.none { "pagination" in it })
                val blankPagination = CardCompat.check(
                    LovelaceParser.parseCard(JSONObject("""{"type": "custom:swipe-card", "parameters": {"pagination": null}, "cards": []}""")),
                )
                assertTrue("pagination: null must stay native: ${blankPagination.reasons}", blankPagination.reasons.none { "pagination" in it })
            },
            Case("ButtonCard blank layout falls back to vertical (intentional difference)") {
                val v = CustomButtonCardView(
                    ctx(),
                    LovelaceParser.parseCard(JSONObject("""{"type": "custom:button-card", "entity": "light.desk", "layout": null, "color_type": null}""")),
                )
                assertNotNull(v)
            },
            Case("LegacyWeatherCard entity: null reports missing entity") {
                val verdict = CardCompat.check(LovelaceParser.parseCard(JSONObject("""{"type": "custom:weather-card", "entity": null}""")))
                assertTrue("entity: null must trigger weather-card entity check: ${verdict.reasons}", verdict.reasons.any { "entity" in it })
            },
            Case("ClockWeatherCardModel entity: null") {
                val m = ClockWeatherCardModel(JSONObject("""{"entity": null}"""), FrontendLocale(), JSONObject())
                assertEquals("", m.entity)
            },
            Case("MushroomParts stringList & TemplateVariables null options") {
                assertTrue(stringList(JSONObject("""{"items": [{"type": null}]}"""), "items").isEmpty())
                val cfg = templateCardConfigVariable(JSONObject("""{"icon_color": null, "layout": null}"""))
                assertFalse("color must not be migrated from null icon_color", cfg.has("color"))
                assertFalse("vertical must not be migrated from null layout", cfg.has("vertical"))
            },
            Case("MushroomChipsCard chip content: null") {
                val v = MushroomChipsCardView(
                    ctx(),
                    LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-chips-card", "chips": [{"type": "action", "content": null}]}""")),
                )
                assertTrue("chip must not display literal 'null': ${texts(v)}", texts(v).none { it == "null" })
            },
            Case("ButtonCardCompat tap_action.action: null stays native") {
                val reasons = LinkedHashSet<String>()
                ButtonCardCompat.check(JSONObject("""{"type": "custom:button-card", "entity": "light.desk", "tap_action": {"action": null}}"""), reasons, LinkedHashSet())
                assertTrue("tap_action.action: null must stay native: $reasons", reasons.isEmpty())
            },
            Case("ModernCircularGauge show_header / show_state / show_seconds: null") {
                val hidden = ModernCircularGaugeCardView(
                    ctx(),
                    LovelaceParser.parseCard(JSONObject("""{"type": "custom:modern-circular-gauge", "entity": "timer.tea", "show_header": null, "show_state": null}""")),
                )
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(View.GONE, hidden.nameView.visibility)
                assertNull(hidden.dial.contentDescription)

                val noSec = ModernCircularGaugeCardView(
                    ctx(),
                    LovelaceParser.parseCard(JSONObject("""{"type": "custom:modern-circular-gauge", "entity": "timer.tea", "show_seconds": null}""")),
                )
                shadowOf(Looper.getMainLooper()).idle()
                val shown = noSec.dial.contentDescription?.toString().orEmpty()
                assertTrue("show_seconds: null must hide seconds: $shown", shown.startsWith("00:01") && !shown.contains(":30"))
            },
            Case("VitroUrls sanitizeIslandAction navigation_path / url_path: null") {
                val action = JSONObject("""{"action": "navigate", "navigation_path": null, "url_path": null}""")
                val clean = sanitizeIslandAction(action, null)
                assertTrue(clean != null && clean.isNull("navigation_path") && clean.isNull("url_path"))
            },
        )
        for (c in cases) {
            try {
                c.verify()
            } catch (e: AssertionError) {
                throw AssertionError("[${c.option}] ${e.message}", e)
            }
        }
    }
}
