/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.MoreInfoAutomationView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoStateCard
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** More Info of an automation (`more-info-automation` under its `state-card-toggle` row). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoAutomationTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<Pair<String, JSONObject?>>()
    private val store = EntityStore()
    private var now = 1_800_000_000_000L

    /** [attachFirst] false: VitroView's order, show() and then the sheet is added. */
    private fun sheet(state: String, vararg attrs: Pair<String, Any?>, attachFirst: Boolean = true): MoreInfoSheet {
        store.putLocal(EntityState(ID, state, mapOf("friendly_name" to "Porch lights") + attrs))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> calls += "$d.$s" to data },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { now },
        )
        val sheet = MoreInfoSheet(ctx) {}
        if (attachFirst) activity.setContentView(sheet)
        sheet.show(ID)
        if (!attachFirst) activity.setContentView(sheet)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    private val frontend = ArrayList<String>()

    /** A sheet opened before [id]'s state is in the store (an entity outside the dashboard's), with [trace] or none. */
    private fun sheetWithoutState(id: String = ID, trace: MoreInfoSheet.Trace? = null): MoreInfoSheet {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> calls += "$d.$s" to data },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { now },
        )
        val sheet = MoreInfoSheet(ctx) {}
        sheet.inFrontend = { id, view, reason -> frontend += "$id $view $reason" }
        sheet.trace = trace
        activity.setContentView(sheet)
        sheet.show(id)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    private fun arrive(id: String, state: String, vararg attrs: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Porch lights") + attrs))
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.view() = all(this).filterIsInstance<MoreInfoAutomationView>().single()

    @Test
    fun lastTriggeredFollowsThePageEvenWithEnglishFallbackText() {
        val previous = HaLocale.current
        try {
            for (language in listOf("he", "en")) {
                HaLocale.set(previous.copy(language = language), notify = false)
                val sheet = sheet("on", "last_triggered" to null)
                val texts = all(sheet.view()).filterIsInstance<TextView>()
                val label = texts.single { it.text.toString() == "Last triggered:" }
                val value = texts.single { it.text.toString() == "Never" }
                val rtl = language == "he"
                for (width in listOf(480, 720)) {
                    sheet.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                    sheet.layout(0, 0, width, 800)
                    val row = label.parent as ViewGroup
                    assertTrue(row.width > label.width + value.width)
                    assertEquals("label at inline start", if (rtl) row.width - label.width else 0, label.left)
                    assertEquals("time at inline end", if (rtl) 0 else row.width - value.width, value.left)
                    val direction = if (rtl) Layout.DIR_RIGHT_TO_LEFT else Layout.DIR_LEFT_TO_RIGHT
                    assertEquals(direction, label.layout.getParagraphDirection(0))
                    assertEquals(direction, value.layout.getParagraphDirection(0))
                }
            }
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun runActionsSkipsTheConditionsAndTheToggleTurnsItOff() {
        val two = EntityStore.formatHaIso((now - 7_200_000L) / 1000.0)
        val s = sheet("on", "last_triggered" to two)
        assertEquals("2 hours ago", s.view().lastTriggered)
        assertTrue(all(s).filterIsInstance<TextView>().any { it.text.toString() == "Last triggered:" })
        s.view().runButton.performClick()
        all(s).filterIsInstance<HaSwitchView>().single().performClick()
        assertEquals(listOf("automation.trigger", "automation.turn_off"), calls.map { it.first })
        assertEquals(true, calls[0].second!!.getBoolean("skip_condition"))
    }

    @Test fun hiddenControlKeepsRunActionsAndFollowsAttributeChanges() {
        val s = sheet("on", "control" to "hidden")
        assertTrue(all(s).none { it is HaSwitchView })
        s.view().runButton.performClick()
        assertEquals("automation.trigger", calls.single().first)
        assertEquals(ID, calls.single().second!!.getString("entity_id"))
        assertTrue(calls.single().second!!.getBoolean("skip_condition"))
        store.putLocal(EntityState(ID, "on", emptyMap()))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, all(s).filterIsInstance<HaSwitchView>().size)
        store.putLocal(EntityState(ID, "on", mapOf("control" to "hidden")))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(all(s).none { it is HaSwitchView })
    }

    @Test
    fun neverTriggeredAndUnavailable() {
        assertEquals("Never", sheet("on", "last_triggered" to null).view().lastTriggered)
        val s = sheet("unavailable")
        assertFalse(s.view().runButton.isEnabled)
        assertTrue("the row reads the state", all(s).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "Unavailable" })
    }

    @Test
    fun aDisabledAutomationStillShowsItsToggleWhichTurnsItOn() {
        // state-card-toggle: ha-entity-toggle whatever the state (the alert's row hides it while inactive).
        val s = sheet("off", "last_triggered" to EntityStore.formatHaIso((now - 93_600_000L) / 1000.0))
        val toggle = all(s).filterIsInstance<HaSwitchView>().single()
        assertTrue(toggle.isShown)
        assertFalse("Off" in all(s).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() })
        toggle.performClick()
        assertEquals(listOf("automation.turn_on"), calls.map { it.first })
    }

    @Test
    fun lastTriggeredKeepsUpWhileTheSheetIsOpen() {
        // `ha-relative-time` updates every minute; the sheet binds every 30 s, shown before it is on screen or not.
        val s = sheet("on", "last_triggered" to EntityStore.formatHaIso((now - 300_000L) / 1000.0), attachFirst = false)
        assertEquals("5 minutes ago", s.view().lastTriggered)
        now += 60_000L
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(1))
        assertEquals("6 minutes ago", s.view().lastTriggered)
    }

    @Test
    fun theRelativeTimeIsCapitalized() {
        // `ha-relative-time capitalize`: a time a little ahead of the panel's clock reads "In 5 minutes".
        assertEquals("In 5 minutes", sheet("on", "last_triggered" to EntityStore.formatHaIso((now + 300_000L) / 1000.0)).view().lastTriggered)
    }

    @Test
    fun aStateThatComesAfterTheSheetOpenedDecidesItsDialog() {
        // Opened before its state (an entity outside the dashboard's): HA's dialog once the state asks for one.
        sheetWithoutState()
        assertEquals(emptyList<String>(), frontend)
        arrive(ID, "on", "custom_ui_more_info" to "my-more-info")
        assertEquals(listOf("$ID info More Info: a custom more-info element (custom_ui_more_info)"), frontend)
        // Every presenter's domain: a light group's members are the sheet's own (#1894), so it stays.
        frontend.clear()
        sheetWithoutState("light.downstairs")
        arrive("light.downstairs", "on", "entity_id" to listOf("light.a", "light.b"))
        assertEquals(emptyList<String>(), frontend)
    }

    @Test
    fun aPlainLateStateStaysInTheSheetUntilACustomDialogAppears() {
        val s = sheetWithoutState()
        arrive(ID, "on", "last_triggered" to null)
        assertEquals(emptyList<String>(), frontend)
        assertEquals("Never", s.view().lastTriggered)
        // more-info-content selects the custom element on each render, even with unchanged features.
        arrive(ID, "on", "last_triggered" to null, "custom_ui_more_info" to "my-more-info")
        assertEquals(listOf("$ID info More Info: a custom more-info element (custom_ui_more_info)"), frontend)
    }

    @Test
    fun clarityTimesTheSheetWhateverTheRoute() {
        val trace = object : MoreInfoSheet.Trace {
            override fun entered(wide: Boolean, durationMs: Long) {}
            override fun shown() {}
            override fun graph(chart: View) {}
            override fun closed() {}
        }
        sheetWithoutState(trace = trace)
        arrive(ID, "on", "custom_ui_more_info" to "my-more-info")
        assertEquals(emptyList<String>(), frontend)
    }

    @Test
    fun anUnavailableAutomationsIconIsInTheUnavailableColor() {
        // state-badge (`color: "state"`): `stateColorCss` gives `--state-unavailable-color` (HA's default: the disabled
        // text color), where an active one has its state's color and an inactive one the icon color. Device parity run,
        // more-info-automation-unavailable: HA's robot grey, Vitro's blue.
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        fun iconOf(s: MoreInfoSheet) =
            all(all(s.view()).filterIsInstance<MoreInfoStateCard>().single()).filterIsInstance<MdiIconView>().single().tintColor
        assertEquals(theme.disabledTextColor, iconOf(sheet("unavailable")))
        assertEquals(theme.stateIconColor, iconOf(sheet("off", "last_triggered" to null)))
    }

    private companion object {
        const val ID = "automation.porch"
    }
}
