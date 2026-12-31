/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.HaToast
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/** The gear and the menu of More Info's header (#2473): who sees them, and where each row leads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1200dp-h800dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoActionsTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private var admin = true
    private var version = "2026.12.2"
    private var directions: ((Double, Double) -> Boolean)? = null
    private val notices = mutableListOf<String>()
    private val went = ArrayList<String>()
    private val registryAnswers = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
    private val userWatches = ArrayList<() -> Unit>()

    @Before fun home() {
        HaDisplay.applyDevices(JSONArray().put(JSONObject().put("id", "lamp").put("name", "Lamp")).put(JSONObject().put("id", "met").put("name", "Forecast").put("entry_type", "service")))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "light.desk").put("pl", "hue").put("di", "lamp"))
            .put(JSONObject().put("ei", "weather.home").put("pl", "met").put("di", "met"))
            .put(JSONObject().put("ei", "script.night").put("pl", "script"))))
        store.putLocal(EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("hs"), "color_mode" to "hs")))
        store.putLocal(EntityState("weather.home", "sunny", emptyMap()))
        store.putLocal(EntityState("script.night", "off", mapOf("friendly_name" to "Night")))
        store.putLocal(EntityState("automation.lights", "on", mapOf("id" to "17")))
        store.putLocal(EntityState("sensor.power", "5", emptyMap()))
    }

    @After fun forget() {
        HaDisplay.applyDevices(JSONArray())
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()))
    }

    private fun open(id: String, sidebar: Boolean = true, frontend: Boolean = true): MoreInfoSheet {
        val session = testSession(
            store = store, haUser = { JSONObject().put("is_admin", admin) }, haConfig = { JSONObject().put("version", version) },
            callWs = { m, done -> if (m.optString("type") == "config/entity_registry/get" && m.optString("entity_id").startsWith("script.")) registryAnswers += done else done(false, null, null) },
            showToast = { notices += it.message }, navigate = { went += it }, watchToken = { on -> userWatches += on; { userWatches -= on } },
        )
        session.page = dev.glassworks.engine.vitro.ui.PageControls({}, {}) { directions }
        return MoreInfoSheet(testContext(activity, store, session = session, viewIndex = -1)) { went += "closed" }.also {
            it.actions.sidebarInView = sidebar
            if (frontend) it.inFrontend = { e, view, _ -> went += "$e at $view" }
            activity.setContentView(it)
            showWindow(activity.window.decorView)
            it.show(id)
            idleMainLooper()
        }
    }

    private fun word(key: String) = HaText.ui("ui.dialogs.more_info_control.$key").also { assertTrue(key, it.isNotEmpty()) }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun button(sheet: MoreInfoSheet, label: String) = all(sheet.headerChromeView).singleOrNull { it.isShown && it.contentDescription == label }
    private fun menu(sheet: MoreInfoSheet): PopupWindow {
        button(sheet, HaText.ui("ui.common.menu"))!!.performClick()
        idleMainLooper()
        return shadowOf(activity.application).latestPopupWindow.also { assertTrue(it.isShowing) }
    }
    private fun rows(popup: PopupWindow) = all(popup.contentView).filter { it.isClickable && it.contentDescription != null }.map { it.contentDescription.toString() }

    /** Taps the row [label] of a fresh dialog's menu, and says where that led. */
    private fun tap(id: String, label: String, before: () -> Unit = {}): List<String> {
        val sheet = open(id)
        before()
        val popup = menu(sheet)
        went.clear()
        all(popup.contentView).single { it.contentDescription == label }.performClick()
        idleMainLooper()
        assertTrue("$label closes the menu", !popup.isShowing)
        return went.filter { it != "closed" }
    }

    @Test fun losingAdminWhileTheMenuIsOpenCannotRequestAnEditor() {
        val popup = menu(open("light.desk"))
        val edit = all(popup.contentView).single { it.contentDescription == word("light.edit_mode") }
        went.clear()
        admin = false
        edit.performClick()
        assertTrue(went.isEmpty())
    }

    private fun locate(lat: Any, lon: Any) {
        store.putLocal(EntityState("sensor.power", "5", mapOf("latitude" to lat, "longitude" to lon)))
        idleMainLooper()
    }

    @Test fun directionsReturnWhenPocketResumesWithoutAnEntityChange() {
        version = "2027.1.0"
        admin = false
        locate(12.5, -34)
        val sheet = open("sensor.power")
        assertTrue(button(sheet, HaText.ui("ui.common.menu")) == null)
        hideWindow(activity.window.decorView)
        directions = { _, _ -> true }
        showWindow(activity.window.decorView)
        idleMainLooper()
        assertTrue(button(sheet, HaText.ui("ui.common.menu")) != null)
        assertTrue("Directions" in rows(menu(sheet)))
    }

    @Test fun aRestoredScriptKeepsItsEditorLink() {
        version = "2027.1.0"
        store.putLocal(EntityState("script.night", "unavailable", mapOf("restored" to true)))
        val sheet = open("script.night")
        assertEquals(1, registryAnswers.size)
        registryAnswers.single()(true, JSONObject().put("entity_id", "script.night").put("unique_id", "goodnight")
            .put("platform", "script").put("disabled_by", JSONObject.NULL), null)
        idleMainLooper()
        assertTrue(word("edit_domain.script") in rows(menu(sheet)))
    }

    @Test fun directionsNeedJanuaryAHostAndAValidLocation() {
        admin = false
        fun noMenu() {
            val sheet = open("sensor.power")
            assertTrue(button(sheet, HaText.ui("ui.common.menu")) == null)
            sheet.dismiss()
        }
        locate(12.5, -34)
        version = "2027.1.0"
        noMenu()
        var calls = 0
        directions = { _, _ -> calls++; true }
        for (release in listOf("", "2026.10.0", "2026.11.0", "2026.12.0")) {
            version = release
            noMenu()
        }
        version = "2027.1.0"
        for ((lat, lon) in listOf("12" to 3, 91 to 0, 0 to -181, Double.NaN to 0, 0 to Double.POSITIVE_INFINITY)) {
            locate(lat, lon)
            noMenu()
        }
        assertEquals(0, calls)
    }

    @Test fun theSameAdminMenuOffersDirectionsOnlyWhileTheHostCanOpenThem() {
        version = "2027.1.0"
        locate(0, 0)
        val sheet = open("sensor.power")
        var calls = 0
        for (enabled in listOf(false, true)) {
            directions = if (enabled) ({ _, _ -> calls++; true }) else null
            val popup = menu(sheet)
            assertEquals(enabled, "Directions" in rows(popup))
            sheet.moreInfoPicture("directions-$enabled", popup.contentView)
            if (enabled) {
                directions = null
                all(popup.contentView).single { it.contentDescription == "Directions" }.performClick()
            } else popup.dismiss()
            idleMainLooper()
        }
        assertEquals(0, calls)
        assertTrue(went.isEmpty())
    }

    @Test fun directionsReadTheLocationOnlyOnTheExplicitTap() {
        version = "2027.1.0b1"
        admin = false
        var calls = 0
        directions = { lat, lon ->
            assertTrue(lat == -12.5 && lon == 34.0)
            calls++
            true
        }
        val sheet = open("sensor.power")
        assertTrue(button(sheet, HaText.ui("ui.common.menu")) == null)
        locate(0, 0)
        val popup = menu(sheet)
        assertEquals(listOf("Directions"), rows(popup))
        locate(-12.5, 34)
        assertEquals(0, calls)
        all(popup.contentView).single { it.contentDescription == "Directions" }.performClick()
        idleMainLooper()
        assertTrue(calls == 1 && went.isEmpty())
    }

    @Test fun anOpenMenuCannotLaunchDirectionsAfterChangingToAnOlderServer() {
        version = "2027.1.0"
        var calls = 0
        directions = { _, _ -> calls++; true }
        locate(0, 0)
        val sheet = open("sensor.power")
        val popup = menu(sheet)
        version = "2026.12.0"
        all(popup.contentView).single { it.contentDescription == "Directions" }.performClick()
        assertEquals(0, calls)
        assertTrue(sheet.failure == null && notices.isEmpty() && went.isEmpty())
    }

    @Test fun aLocationThatDisappearsWhileTheMenuIsOpenCannotLaunchDirections() {
        version = "2027.1.0"
        var calls = 0
        directions = { _, _ -> calls++; true }
        locate(90, -180)
        val popup = menu(open("sensor.power"))
        assertEquals("Directions", rows(popup).first())
        store.putLocal(EntityState("sensor.power", "5", emptyMap()))
        idleMainLooper()
        all(popup.contentView).single { it.contentDescription == "Directions" }.performClick()
        assertEquals(0, calls)
        assertTrue(went.isEmpty())
        assertEquals(listOf(HaToast.unsupported().message), notices)
    }

    @Test fun noMapAppLeavesTheSheetOpenWithOnlyTheUnsupportedNotice() {
        version = "2027.1.0"
        directions = { _, _ -> false }
        locate(0, 0)
        val popup = menu(open("sensor.power"))
        all(popup.contentView).single { it.contentDescription == "Directions" }.performClick()
        assertEquals(listOf(HaToast.unsupported().message), notices)
        assertTrue(went.isEmpty())
    }

    @Test fun onlyTheEarlierWideDialogEnlargesOnATitleTap() {
        for (release in listOf("2026.12.0", "2027.1.0")) {
            version = release
            val sheet = open("sensor.power")
            val title = all(sheet.headerChromeView).filterIsInstance<android.widget.TextView>().single { it.isShown && it.text.isNotEmpty() }
            val width = sheet.surface.width
            val earlier = release == "2026.12.0"
            assertEquals(earlier, (title.parent as View).performClick())
            idleMainLooper()
            assertEquals(earlier, sheet.surface.width > width)
            sheet.moreInfoPicture("title-$release")
            sheet.dismiss()
        }
    }

    @Test fun anAdministratorsGearAndMenuLeadWhereHomeAssistantsDo() {
        val sheet = open("light.desk")
        button(sheet, word("settings"))!!.performClick()
        assertEquals("light.desk at settings", went.last())
        assertEquals(listOf(word("add_to.item"), word("light.edit_mode"), word("device_info"), word("related"), word("details")), rows(menu(sheet)))
        assertEquals(listOf("light.desk at add_to"), tap("light.desk", word("add_to.item")))
        assertEquals(listOf("light.desk at edit_colors"), tap("light.desk", word("light.edit_mode")))
        assertEquals(listOf("/config/devices/device/lamp"), tap("light.desk", word("device_info")))
        assertEquals(listOf("light.desk at related"), tap("light.desk", word("related")))
        assertEquals("the details are Vitro's own", emptyList<String>(), tap("light.desk", word("details")))
        assertEquals("a service has its own word", listOf("/config/devices/device/met"), tap("weather.home", word("service_info")))
        assertEquals(listOf("/config/automation/edit/17"), tap("automation.lights", word("edit_domain.automation")))
    }

    @Test fun theBreadcrumbLeadsToRelatedOnlyWhereSettingsAreInReach() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject()
            .put("ei", "light.desk").put("di", "lamp").put("en", "Desk").put("np", "device"))))
        fun crumb(sheet: MoreInfoSheet) = all(sheet.headerChromeView).filterIsInstance<android.widget.TextView>()
            .single { it.text.toString() == "Lamp" }
        val sheet = open("light.desk")
        val button = crumb(sheet)
        val width = sheet.surface.width
        assertTrue(button.isFocusable && button.performClick())
        idleMainLooper()
        assertEquals(listOf("light.desk at related"), went)
        assertEquals(width, sheet.surface.width)
        admin = false
        userWatches.toList().forEach { it() }
        idleMainLooper()
        assertTrue(!button.isClickable && !button.isFocusable)
        admin = true
        assertTrue(!crumb(open("light.desk", sidebar = false)).isClickable)
        assertTrue(!crumb(open("light.desk", frontend = false)).isClickable)
    }

    @Test fun nobodyElseAndNoPanelWithoutASidebarHasThem() {
        fun none(why: String, sheet: MoreInfoSheet) {
            assertEquals(why, null, button(sheet, word("settings")))
            assertEquals(why, null, button(sheet, HaText.ui("ui.common.menu")))
        }
        for (sidebar in listOf(false, true)) {
            val sheet = open("light.desk", sidebar = sidebar, frontend = !sidebar)
            assertEquals("no way into Home Assistant's settings", null, button(sheet, word("settings")))
            val popup = menu(sheet)
            assertEquals("only what Vitro shows itself", listOf(word("details")), rows(popup))
            popup.dismiss()
        }
        admin = false
        none("not an administrator", open("light.desk"))
    }

    @Test fun aScriptIsEditedByItsRegistrysIdOnceThatIsKnown() {
        val sheet = open("script.night")
        val edit = word("edit_domain.script")
        val early = menu(sheet)
        assertTrue("not before its id is known", edit !in rows(early))
        early.dismiss()
        registryAnswers.removeAt(0)(true, JSONObject().put("unique_id", "goodnight"), null)
        idleMainLooper()
        assertTrue(edit in rows(menu(sheet)))
        assertEquals(listOf("/config/script/edit/goodnight"), tap("script.night", edit) { registryAnswers.removeAt(0)(true, JSONObject().put("unique_id", "goodnight"), null); idleMainLooper() })
    }

    @Test fun aLateAdministratorCanEditAScriptWithoutReopeningIt() {
        admin = false
        val sheet = open("script.night")
        assertTrue(registryAnswers.isEmpty())
        admin = true
        repeat(2) {
            userWatches.toList().forEach { it() }
            idleMainLooper()
        }
        assertEquals(1, registryAnswers.size)
        registryAnswers.single()(true, JSONObject().put("unique_id", "goodnight"), null)
        idleMainLooper()
        all(menu(sheet).contentView).single { it.contentDescription == word("edit_domain.script") }.performClick()
        idleMainLooper()
        assertTrue("/config/script/edit/goodnight" in went)
    }

    @Test fun anAnswerForTheEntityBeforeIsNobodys() {
        val sheet = open("script.night")
        sheet.show("sensor.power")
        idleMainLooper()
        registryAnswers.removeAt(0)(true, JSONObject().put("unique_id", "goodnight"), null)
        idleMainLooper()
        assertEquals(listOf(word("add_to.item"), word("related"), word("details")), rows(menu(sheet)))
    }

    @Test fun theyAreOnlyOnTheDialogsMainView() {
        val sheet = open("light.desk")
        sheet.historyTabButton.performClick()
        idleMainLooper()
        assertEquals(null, button(sheet, word("settings")))
        assertEquals(null, button(sheet, HaText.ui("ui.common.menu")))
        button(sheet, word("back_to_info"))!!.performClick()
        idleMainLooper()
        assertTrue(button(sheet, word("settings")) != null && button(sheet, HaText.ui("ui.common.menu")) != null)
    }

    @Test fun theUserCanArriveAfterTheDialogOpened() {
        admin = false
        val sheet = open("light.desk")
        assertEquals(null, button(sheet, word("settings")))
        admin = true
        userWatches.toList().forEach { it() }
        idleMainLooper()
        assertTrue(button(sheet, word("settings")) != null)
    }

    /** The lines between the groups are as wide as the rows, and don't make the menu wider. */
    @Test fun theMenuIsAsWideAsItsRows() {
        fun width(id: String): Pair<Int, List<View>> {
            val popup = menu(open(id))
            val views = all(popup.contentView)
            val row = views.first { it.contentDescription == word("related") }
            val list = row.parent as ViewGroup
            return (list.width to (0 until list.childCount).map { list.getChildAt(it) }).also { popup.dismiss(); idleMainLooper() }
        }
        val (wide, views) = width("light.desk")
        val rows = views.filter { it.contentDescription != null }
        assertEquals("a line after Add to, and one after the favorites", listOf(1, 3), views.indices.filter { views[it].contentDescription == null })
        assertTrue("$wide px", wide in 200..450)
        assertEquals("all as wide", setOf(rows.first().width), views.map { it.width }.toSet())
        val text = rows.maxOf { row -> all(row).filterIsInstance<android.widget.TextView>().maxOf { it.paint.measureText(it.text.toString()) } }
        assertTrue("its longest text and the icon's room, no more: ${rows.first().width} for $text", rows.first().width - text in 60f..120f)
        assertEquals(1, views[1].height)
    }

    @Test fun theyStandInHomeAssistantsOrder() {
        val sheet = open("light.desk")
        val bar = IntArray(2)
        fun x(v: View) = v.getLocationOnScreen(bar).let { bar[0] }
        val at = listOf(sheet.historyTabButton, button(sheet, word("settings"))!!, button(sheet, HaText.ui("ui.common.menu"))!!).map(::x)
        assertEquals("History, the gear, the menu, 48 px each", listOf(at[0], at[0] + 72, at[0] + 144), at)
    }
}
