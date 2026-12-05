/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoTimerView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** More Info of a timer (`more-info-timer`): the time left, the actions for its state, the duration field and the presets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoTimerTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<Pair<String, JSONObject?>>()
    private val frontend = ArrayList<String>()
    private val store = EntityStore()
    private val now = 1_800_000_000_000L

    private fun ctx(entry: JSONObject? = JSONObject().put("entity_id", ID).put("options", JSONObject()), admin: Boolean = false) =
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> calls += "$d.$s" to data },
            callWs = { _, done -> if (entry != null) done(true, entry, null) else done(false, null, JSONObject().put("code", "not_found")) },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("is_admin", admin) }, now = { now },
        )

    private fun timer(state: String, vararg attrs: Pair<String, Any?>) =
        EntityState(ID, state, mapOf("duration" to "0:05:00", "remaining" to "0:05:00", "friendly_name" to "Pasta") + attrs)

    private fun sheet(s: EntityState, context: VitroCardContext = ctx()): MoreInfoSheet {
        store.putLocal(s)
        val sheet = MoreInfoSheet(context) {}
        sheet.inFrontend = { id, view, reason -> frontend += "$id $view $reason" }
        activity.setContentView(sheet)
        sheet.show(ID)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.view() = all(this).filterIsInstance<MoreInfoTimerView>().single()
    private fun MoreInfoSheet.texts() = all(this).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun MoreInfoSheet.button(label: String) = all(this).filterIsInstance<HaButton>().single { it.contentDescription == label }

    @Test
    fun anIdleTimerStartsForTheDurationInTheField() {
        val s = sheet(timer("idle"))
        val v = s.view()
        assertTrue("Idle" in s.texts())
        assertEquals(listOf("Start"), v.actionLabels())
        assertEquals(listOf("0", "05", "00"), v.durationField.values())
        s.button("Start").performClick()
        assertEquals("timer.start", calls.single().first)
        val d = calls.single().second!!.getJSONObject("duration")
        assertEquals(listOf(0, 5, 0), listOf(d.getInt("hours"), d.getInt("minutes"), d.getInt("seconds")))
        // A registry entry without presets: none shown.
        assertNull(v.presetLabels())
    }

    @Test
    fun aRunningTimerCountsDownAndOffersItsActions() {
        val finishes = dev.glassworks.engine.vitro.data.EntityStore.formatHaIso((now + 754_000L) / 1000.0)
        val s = sheet(timer("active", "duration" to "0:30:00", "finishes_at" to finishes))
        assertTrue("12:34" in s.texts())
        assertEquals(listOf("Set", "Pause", "Cancel", "Finish"), s.view().actionLabels())
        // The field keeps the configured duration, not the time left.
        assertEquals(listOf("0", "30", "00"), s.view().durationField.values())
        s.button("Pause").performClick()
        s.button("Cancel").performClick()
        s.button("Finish").performClick()
        assertEquals(listOf("timer.pause", "timer.cancel", "timer.finish"), calls.map { it.first })
    }

    @Test
    fun aPausedTimerShowsItsTimeAndResumes() {
        val s = sheet(timer("paused", "remaining" to "0:02:30"))
        assertTrue("2:30 (Paused)" in s.texts())
        assertEquals(listOf("Set", "Start", "Cancel", "Finish"), s.view().actionLabels())
        s.button("Start").performClick()
        assertEquals("timer.start", calls.single().first)
        assertFalse("a resume sends no duration", calls.single().second!!.has("duration"))
    }

    @Test
    fun aTypedDurationIsNormalizedAndSet() {
        val s = sheet(timer("idle"))
        s.view().durationField.type(2, "90")
        assertEquals(listOf("0", "06", "30"), s.view().durationField.values())
        s.button("Start").performClick()
        val d = calls.single().second!!.getJSONObject("duration")
        assertEquals(listOf(0, 6, 30), listOf(d.getInt("hours"), d.getInt("minutes"), d.getInt("seconds")))
    }

    @Test
    fun presetsStartTheTimerForThatLong() {
        val entry = JSONObject().put("options", JSONObject().put("timer", JSONObject().put("presets", JSONArray(listOf(45, 60, 300, 3600, 60, -5, "x")))))
        val s = sheet(timer("idle"), ctx(entry))
        assertEquals(listOf("45 seconds", "1:00", "5:00", "1:00:00"), s.view().presetLabels())
        all(s).filterIsInstance<TextView>().single { it.text.toString() == "5:00" }.performClick()
        assertEquals("timer.start", calls.single().first)
        assertEquals(300, calls.single().second!!.getInt("duration"))
    }

    @Test
    fun holdingAPresetIsHasEditModeForAnAdmin() {
        val entry = JSONObject().put("options", JSONObject().put("timer", JSONObject().put("presets", JSONArray(listOf(60)))))
        sheet(timer("idle"), ctx(entry, admin = true)).let { s ->
            all(s).filterIsInstance<TextView>().single { it.text.toString() == "1:00" }.performLongClick()
        }
        assertEquals(1, frontend.size)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun anUnavailableTimerHasNoActions() {
        val s = sheet(timer("unavailable"))
        // HA's computeDisplayTimer shows the time left of any state but idle, an unavailable one's too.
        assertTrue("5:00" in s.texts())
        assertTrue(s.view().actionLabels().isEmpty())
    }

    @Test
    fun durationsAndPresetLabelsAreHas() {
        assertEquals("{\"hours\":1,\"minutes\":2,\"seconds\":3,\"milliseconds\":500}", MoreInfoTimerView.durationData("1:02:03.5").toString())
        assertEquals("{\"seconds\":90}", MoreInfoTimerView.durationData("90").toString())
        assertNull(MoreInfoTimerView.durationData("1:2:3:4"))
        assertEquals("45 seconds", MoreInfoTimerView.presetLabel(45))
        assertEquals("1:05", MoreInfoTimerView.presetLabel(65))
        assertEquals("2:00:05", MoreInfoTimerView.presetLabel(7205))
        assertEquals(listOf(5, 2), MoreInfoTimerView.presetsOf(JSONArray(listOf(5.9, 0, 2, 5, "2"))))
        // Finished: it ran out or was finished, not cancelled.
        assertTrue(MoreInfoTimerView.justFinished(timer("active"), timer("idle", "last_transition" to "finished")))
        assertFalse(MoreInfoTimerView.justFinished(timer("active"), timer("idle", "last_transition" to "cancelled")))
    }

    private companion object {
        const val ID = "timer.pasta"
    }
}
