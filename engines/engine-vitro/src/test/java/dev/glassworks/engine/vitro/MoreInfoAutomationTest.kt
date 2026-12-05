/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.MoreInfoAutomationView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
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

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.view() = all(this).filterIsInstance<MoreInfoAutomationView>().single()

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

    private companion object {
        const val ID = "automation.porch"
    }
}
