/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.MoreInfoPadding
import dev.glassworks.engine.vitro.cards.MoreInfoPresenters
import dev.glassworks.engine.vitro.cards.MoreInfoRoute
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The More Info presenters ([MoreInfoPresenters]) against the four domain sets they replaced: the sheet's
 * CONTROL_DOMAINS, CONTENT_DOMAINS and HISTORY_TOGGLE_DOMAINS and the route's NATIVE_CONTROLS, copied here as they were,
 * with the route's decision as it was. Every domain any of them named pads, shows its History button and hands off as
 * before, reason and all, but for the changes since: a cover's HA 2026.12 dialog, a timer's, an automation's and a
 * weather entity's are the sheet's own ([MoreInfoCoverPresenter], [MoreInfoTimerPresenter],
 * [MoreInfoAutomationPresenter], [MoreInfoWeatherPresenter], in HA's `.content`), no longer HA's frontend.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoPresentersTest {
    @Test
    fun everyDomainHasOnePresenterAtMost() {
        val listed = MoreInfoPresenters.all.flatMap { it.domains }
        assertEquals("a domain in two presenters", listed.size, listed.toSet().size)
        assertEquals(listed.toSet(), MoreInfoPresenters.domains)
        assertTrue("the default dialog is no domain's presenter", MoreInfoPresenters.fallback.domains.isEmpty())
        assertFalse(MoreInfoPresenters.fallback in MoreInfoPresenters.all)
        // A domain with a presenter decides its own hand-off: none is left in the route's lists.
        assertTrue(MoreInfoPresenters.domains.intersect(MoreInfoRoute.HA_DIALOGS + MoreInfoRoute.HA_ROW_CONTROLS).isEmpty())
        for (p in MoreInfoPresenters.all) for (d in p.domains) assertTrue(d, MoreInfoPresenters[d] === p && MoreInfoPresenters.forDomain(d) === p)
        assertTrue(MoreInfoPresenters.forDomain("sensor") === MoreInfoPresenters.fallback)
    }

    @Test
    fun theRouteDecidesAsItDid() {
        for (domain in DOMAINS) for ((what, attrs) in STATES) {
            val id = "$domain.thing"
            val s = attrs?.let { EntityState(id, "on", it) }
            assertEquals("$id, $what", oldHandOff(id, s), MoreInfoRoute.handOff(id, s))
        }
    }

    @Test
    fun aDomainWithAPresenterGoesToHaOnlyWithAReason() {
        for (domain in MoreInfoPresenters.domains) {
            val id = "$domain.thing"
            for ((what, attrs) in STATES) {
                val reason = MoreInfoRoute.handOff(id, attrs?.let { EntityState(id, "on", it) })
                assertTrue("$id, $what: \"$reason\"", reason == null || reason.isNotBlank())
            }
            // A custom more-info element goes to HA's frontend whatever the presenter.
            assertNotNull(id, MoreInfoRoute.handOff(id, EntityState(id, "on", mapOf("custom_ui_more_info" to "x"))))
            // A plain entity is the sheet's, but for the dialogs HA always draws itself.
            val plain = MoreInfoRoute.handOff(id, EntityState(id, "on", emptyMap()))
            when (domain) {
                "camera" -> assertEquals("camera player controls", plain)
                else -> assertEquals(id, null, plain)
            }
        }
    }

    @Test
    fun theHistoryButtonAndThePaddingAreAsTheOldSetsSaid() {
        for (domain in DOMAINS) {
            val p = MoreInfoPresenters.forDomain(domain)
            assertEquals(domain, domain in OLD_HISTORY_TOGGLE, p.hasHistoryTab)
            assertEquals(domain, oldPadding(domain), p.padding)
        }
    }

    /** The sheet itself: its body's padding and its History button, for every domain the old sets named, and the tab's. */
    @Test
    fun theSheetPadsAndShowsHistoryAsBefore() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val compact = activity.resources.displayMetrics.heightPixels / ctx.dp < 580
        fun pad(l: Float, t: Float, r: Float, b: Float) = listOf(ctx.px(l), ctx.px(t), ctx.px(r), ctx.px(b))
        fun expected(domain: String) = when (oldPadding(domain)) {
            MoreInfoPadding.CAMERA -> pad(0f, 0f, 0f, 0f)
            MoreInfoPadding.UPDATE -> pad(0f, 24f, 0f, 0f)
            MoreInfoPadding.CONTENT -> pad(24f, 24f, 24f, 24f)
            MoreInfoPadding.SENSOR -> pad(0f, 24f, 0f, 24f)
            MoreInfoPadding.CONTROL -> pad(24f, if (compact) 4f else 8f, 24f, if (compact) 12f else 24f)
        }
        for (domain in OLD_SETS + listOf("sensor", "select", "weather")) {
            val id = "$domain.thing"
            store.putLocal(EntityState(id, if (domain == "update") "on" else "off", emptyMap()))
            val sheet = MoreInfoSheet(ctx) {}
            sheet.show(id)
            val body = (all(sheet.surface).filterIsInstance<ScrollView>().single().getChildAt(0))
            assertEquals(domain, expected(domain), listOf(body.paddingLeft, body.paddingTop, body.paddingRight, body.paddingBottom))
            val headerBar = (sheet.surface as ViewGroup).getChildAt(0) as ViewGroup
            val back = headerBar.getChildAt(0)
            val history = headerBar.getChildAt(2)
            assertEquals(domain, if (domain in OLD_HISTORY_TOGGLE) View.VISIBLE else View.GONE, history.visibility)
            if (history.visibility == View.VISIBLE) {
                history.performClick()
                assertEquals("$domain's History tab", pad(0f, 8f, 0f, 24f), listOf(body.paddingLeft, body.paddingTop, body.paddingRight, body.paddingBottom))
                back.performClick()
                assertEquals("$domain, back from History", expected(domain), listOf(body.paddingLeft, body.paddingTop, body.paddingRight, body.paddingBottom))
            }
            sheet.dismiss()
        }
    }

    /** more-info-climate's current temperature: `formatEntityAttributeValue(stateObj, "current_temperature")` (#1741). */
    @Test
    fun theClimateSheetsCurrentTemperatureIsTheAttributeAsHaFormatsIt() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            // HA's config: formatEntityAttributeValue takes the temperature's unit from its unit system.
            haConfig = { org.json.JSONObject().put("unit_system", org.json.JSONObject().put("temperature", "°C")) },
        )
        for ((current, shown) in listOf(19 to "19\u00A0°C", 18.25 to "18.25\u00A0°C")) {
            store.putLocal(EntityState("climate.hall", "heat", mapOf("current_temperature" to current, "temperature" to 21.0,
                "min_temp" to 7.0, "max_temp" to 35.0, "hvac_modes" to listOf("off", "heat"))))
            val sheet = MoreInfoSheet(ctx) {}
            sheet.show("climate.hall")
            val texts = all(sheet.surface).filterIsInstance<android.widget.TextView>().map { it.text.toString() }
            val caption = texts.indexOf("Current temperature")
            assertTrue("the caption: $texts", caption >= 0)
            assertEquals("$current", shown, texts[caption + 1])
            sheet.dismiss()
        }
    }

    @Test
    fun aClimatesDialogIsTheSheetsWithEveryControl() {
        // #1906: more-info-climate ported (MoreInfoClimateView): its fan, swing and horizontal swing menus and its
        // target humidity toggle are the sheet's, so no climate goes to HA's dialog but for a custom element.
        fun reason(vararg attrs: Pair<String, Any?>) = MoreInfoRoute.handOff("climate.ac", EntityState("climate.ac", "cool", mapOf(*attrs)))
        assertEquals(null, reason("supported_features" to 395, "fan_modes" to listOf("low", "medium", "high", "auto")))
        assertEquals(null, reason("supported_features" to (1 or 4)))
        assertEquals(null, reason("supported_features" to (1 or 32 or 512), "swing_modes" to listOf("off", "on"), "swing_horizontal_modes" to listOf("off", "on")))
        assertEquals("a custom more-info element (custom_ui_more_info)", reason("supported_features" to 4, "custom_ui_more_info" to "x"))
        assertEquals(null, MoreInfoRoute.handOff("climate.ac", null))
    }

    @Test
    fun aLightsDialogIsTheSheetsEffectsIncluded() {
        // #1908: more-info-light ported (MoreInfoLightView): its effect menu is the sheet's, so a light goes to HA's
        // dialog only for a custom element.
        fun reason(vararg attrs: Pair<String, Any?>) = MoreInfoRoute.handOff("light.strip", EntityState("light.strip", "on", mapOf(*attrs)))
        assertEquals(null, reason("supported_features" to (4 or 32), "effect_list" to listOf("rainbow", "none")))
        assertEquals(null, reason("supported_color_modes" to listOf("hs", "color_temp")))
        assertEquals("a custom more-info element (custom_ui_more_info)", reason("supported_features" to 4, "effect_list" to listOf("x"), "custom_ui_more_info" to "x"))
    }

    @Test
    fun locksWithOpenAndFansWithMenusStayInTheSheet() {
        fun reason(id: String, vararg attrs: Pair<String, Any?>) = MoreInfoRoute.handOff(id, EntityState(id, "on", mapOf(*attrs)))
        // Since #1908: more-info-lock, ported (MoreInfoLockPresenter), draws its Open button.
        assertEquals(null, reason("lock.door"))
        assertEquals(null, reason("lock.door", "supported_features" to 0))
        assertEquals("open", null, reason("lock.door", "supported_features" to 1))
        // Since #1908: more-info-fan, ported (MoreInfoFanPresenter), draws its preset, direction and oscillation menus.
        assertEquals("speed", null, reason("fan.ceiling", "supported_features" to (1 or 16 or 32), "percentage" to 50))
        assertEquals("oscillate", null, reason("fan.ceiling", "supported_features" to 2))
        assertEquals("direction", null, reason("fan.ceiling", "supported_features" to 4))
        assertEquals("preset modes", null, reason("fan.ceiling", "supported_features" to 8, "preset_modes" to listOf("auto", "sleep")))
        // What every dialog of the sheet's leaves to HA comes first, as for the siren.
        // A group's members are the sheet's own (#1894).
        assertEquals(null, reason("lock.door", "supported_features" to 1, "entity_id" to listOf("lock.a")))
        assertEquals(null, reason("lock.door", "entity_id" to listOf("lock.a")))
        assertEquals("a custom more-info element (custom_ui_more_info)", reason("fan.ceiling", "supported_features" to 2, "custom_ui_more_info" to "x"))
        // No state yet: nothing to decide on (the first state routes the sheet again).
        assertEquals(null, MoreInfoRoute.handOff("lock.door", null))
        assertEquals(null, MoreInfoRoute.handOff("fan.ceiling", null))
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private companion object {
        // The four sets as they were, before the presenters replaced them.
        val OLD_CONTROL = setOf(
            "light", "switch", "input_boolean", "automation", "siren", "humidifier", "fan", "camera", "climate", "cover",
            "lock", "media_player", "alarm_control_panel", "script", "scene",
        )
        val OLD_CONTENT = setOf("vacuum", "alarm_control_panel")
        val OLD_HISTORY_TOGGLE = setOf(
            "light", "switch", "fan", "input_boolean", "climate", "cover", "lock", "siren", "alarm_control_panel",
            "media_player", "script", "scene", "vacuum", "update",
            // Since: the timer's and the automation's dialogs (MoreInfoTimerPresenter, MoreInfoAutomationPresenter),
            // with HA's History button.
            "timer", "automation", "weather", "humidifier", "water_heater",
        )
        val OLD_NATIVE = setOf(
            "light", "switch", "input_boolean", "siren", "fan", "camera", "climate", "cover",
            "select", "input_select", "lock", "media_player", "alarm_control_panel", "button", "input_button", "script",
            "scene",
            // Since: the timer's and the automation's dialogs, which leave HA only a custom element or a group's members.
            "timer", "automation", "weather",
        )
        val OLD_HA_DIALOGS = setOf(
            // Since: an automation's dialog is the sheet's (MoreInfoAutomationPresenter).
            "calendar", "configurator", "conversation", "counter", "date", "datetime", "group", "image", "input_datetime",
            "lawn_mower", "person", "remote", "sun", "time", "timer_list", "valve",
        )
        val OLD_HA_ROW = setOf("input_text", "text")
        val OLD_SETS = OLD_CONTROL + OLD_CONTENT + OLD_HISTORY_TOGGLE + OLD_NATIVE + "update"

        /** Every domain any old set named, the route's own lists, and some the sheet draws HA's default dialog for. */
        val DOMAINS = OLD_SETS + OLD_HA_DIALOGS + OLD_HA_ROW + listOf("sensor", "binary_sensor", "number", "input_number", "event", "alert", "zone")

        /** The sheet's old body padding outside the History tab (buildBody). */
        fun oldPadding(domain: String): MoreInfoPadding = when {
            domain == "camera" -> MoreInfoPadding.CAMERA
            domain == "update" -> MoreInfoPadding.UPDATE
            // HA 2026.12's cover dialog sits in HA's `.content` (the older one keeps its control padding, set at mount).
            domain == "cover" -> MoreInfoPadding.CONTENT
            domain == "timer" || domain == "automation" || domain == "weather" -> MoreInfoPadding.CONTENT
            // Since #1906: more-info-climate, ported, sits in HA's `.content` (MoreInfoClimatePresenter).
            domain == "climate" || domain == "humidifier" || domain == "water_heater" -> MoreInfoPadding.CONTENT
            // Since #1908: more-info-light, ported, sits in HA's `.content` (MoreInfoLightPresenter).
            domain == "light" -> MoreInfoPadding.CONTENT
            domain in setOf("switch", "input_boolean", "siren", "media_player") -> MoreInfoPadding.CONTENT
            domain == "lock" -> MoreInfoPadding.CONTENT
            domain == "fan" -> MoreInfoPadding.CONTENT
            // Since #1894: a scene's state-card-scene row sits in HA's `.content` (MoreInfoScenePresenter).
            domain == "scene" -> MoreInfoPadding.CONTENT
            // more-info-script's state header, queue and button group sit inside the same 24 px content inset.
            domain == "script" -> MoreInfoPadding.CONTENT
            domain in OLD_CONTENT -> MoreInfoPadding.CONTENT
            domain !in OLD_CONTROL -> MoreInfoPadding.SENSOR
            else -> MoreInfoPadding.CONTROL
        }


        /** No state yet, then states that touch each of the old route's checks. */
        val STATES: List<Pair<String, Map<String, Any?>?>> = listOf(
            "no state" to null,
            "plain" to emptyMap(),
            "custom element" to mapOf("custom_ui_more_info" to "my-more-info"),
            "group" to mapOf("entity_id" to listOf("x.a", "x.b")),
            "group (JSON)" to mapOf("entity_id" to JSONArray().put("x.a")),
            "empty group" to mapOf("entity_id" to emptyList<String>()),
            "group with a custom element" to mapOf("entity_id" to listOf("x.a"), "custom_ui_more_info" to "x"),
            "siren tones" to mapOf("supported_features" to (3 or 4)),
            "siren duration" to mapOf("supported_features" to 16),
            "vacuum by area" to mapOf("supported_features" to (8192 or 16384)),
            "vacuum by area, group" to mapOf("supported_features" to 16384, "entity_id" to listOf("x.a")),
            "update backup" to mapOf("supported_features" to (1 or 8)),
            "update installs itself" to mapOf("auto_update" to true),
            "custom element with features" to mapOf("supported_features" to 0xFFFF, "custom_ui_more_info" to "x"),
        )

        /** MoreInfoRoute.handOff as it was, before the presenters (HaDisplay's registry empty: no Supervisor update). */
        fun oldHandOff(entityId: String, s: EntityState?): String? {
            val domain = entityId.substringBefore('.')
            if (s?.attributes?.containsKey("custom_ui_more_info") == true) return "a custom more-info element (custom_ui_more_info)"
            // Since #1894, a group's members (`entity_id`) are the sheet's own (MoreInfoMembers): no hand-off for them.
            val features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
            return when (domain) {
                // #2243: even without STREAM, the camera player has zoom and fullscreen.
                "camera" -> if (s != null && features and 2 == 0) "camera player controls" else null
                "siren" -> null // Only the advanced settings open HA, from More controls.
                // Since #1908: more-info-lock is the sheet's, Open button and all (MoreInfoLockPresenter).
                "lock" -> null
                // Since #1908: more-info-fan is the sheet's, menus and all (MoreInfoFanPresenter).
                "fan" -> null
                "humidifier" -> if (features and 1.inv() != 0) "humidifier's dialog" else null
                "water_heater" -> if (features and 15.inv() != 0) "water_heater's dialog" else null
                in OLD_NATIVE -> null
                // Since #1907: cleaning by area is the sheet's own child view, so a vacuum never hands off.
                "vacuum" -> null
                "update" -> when {
                    features and 8 != 0 -> "update's backup option"
                    s?.attributes?.get("auto_update") == true -> "an update that installs itself (Skip asks first)"
                    else -> null
                }
                in OLD_HA_DIALOGS, in OLD_HA_ROW -> "$domain's dialog"
                else -> null
            }
        }
    }
}
