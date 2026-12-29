/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The way back from a dialog opened in another's, a group's member (`_parentEntityIds` in ha-more-info-dialog, #3703). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h1280dp-port-mdpi")
class MoreInfoBackTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val view by lazy { VitroView(activity, store, 0xFF000000.toInt()).also { it.useTestSession(testSession(store)); activity.setContentView(it) } }
    private val back get() = HaText.ui("ui.dialogs.more_info_control.back_to_info")
    private val close get() = HaText.ui("ui.common.close")

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun idle() = ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)

    private fun open(id: String) {
        if (store[id] == null) store.putLocal(EntityState(id, "on", mapOf("friendly_name" to id, "supported_color_modes" to listOf("brightness"), "brightness" to 128)))
        view.openMoreInfo(id)
        idle()
    }

    private val sheet: MoreInfoSheet get() = view.openSheet!!

    /** The entity the dialog shows, by its pane title. */
    private fun shows(id: String) = assertEquals(id, all(sheet).filterIsInstance<android.widget.TextView>().first { it.isShown && it.text.startsWith("light.") }.text.toString())
    private fun button(label: String) = all(sheet).single { it.isShown && it.isClickable && it.contentDescription == label }
    private fun has(label: String) = all(sheet).any { it.isShown && it.isClickable && it.contentDescription == label }

    @Test fun theArrowGoesBackOneLevelAtATime() {
        open("light.house")
        assertTrue(has(close))
        open("light.floor")
        open("light.lamp")
        shows("light.lamp")
        assertTrue(has(back) && !has(close))
        button(back).performClick()
        idle()
        shows("light.floor")
        button(back).performClick()
        idle()
        shows("light.house")
        assertTrue(has(close) && !has(back))
        button(close).performClick()
        idle()
        assertNull(view.openSheet)
        assertEquals("one at a time", 0, all(view).filterIsInstance<MoreInfoSheet>().size)
    }

    @Test fun aWebMemberKeepsItsSceneButAnOutsideRequestHasNoParent() {
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[]}]}""")), null)
        val visits = mutableListOf<FrontendVisit>()
        view.bindFrontend({}, { null }, { null }, {}) { visits += it }
        open("scene.evening")
        open("input_text.greeting")
        assertNull(view.openSheet)
        assertEquals(listOf("scene.evening"), visits.single().moreInfo?.parents)
        assertEquals("more-info-entity-id=input_text.greeting", visits.single().dialog)
        open("input_text.greeting")
        assertEquals(emptyList<String>(), visits.last().moreInfo?.parents)
    }

    @Test fun onlyTheActiveModernVisitGetsTheScriptFieldsAndTheyNeverEnterTheLink() {
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[]}]}""")), null)
        val forms = view.session!!.scriptForms
        val id = "script.ask"
        fun fields() = ScriptFields.capture(id, JSONObject().put("message", "Welcome"))!!
        for (legacy in listOf(false, true)) {
            val visits = mutableListOf<FrontendVisit>()
            view.bindFrontend({}, { null }, { null }, {}, legacy) { visits += it }
            var active = false
            forms.bind(view, { active }, { false }) { error("no page in front") }
            val stale = fields()
            forms.open!!.invoke(id, stale)
            assertTrue(visits.isEmpty() && stale.take() == null)
            active = true
            val current = fields()
            forms.open!!.invoke(id, current)
            val visit = visits.single()
            assertTrue(visit.dialog == "more-info-entity-id=$id" && !visit.toString().contains("Welcome"))
            if (legacy) assertTrue(visit.moreInfo == null && current.take() == null)
            else assertTrue(visit.moreInfo?.fields === current && current.take() != null)
        }
    }

    /** Home Assistant's own page is in front (a notification block over it): its ordinary dialog opens there, empty. */
    @Test fun aScriptFormUnderHomeAssistantsPageOpensTheOrdinaryDialogThere() {
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[]}]}""")), null)
        val visits = mutableListOf<FrontendVisit>()
        view.bindFrontend({}, { null }, { null }, {}) { visits += it }
        val forms = view.session!!.scriptForms
        val ordinary = mutableListOf<String>()
        var signedIn = true
        forms.bind(view, { signedIn }, { true }) { ordinary += it }
        fun press() = ScriptFields.capture("script.ask", JSONObject().put("message", "Welcome"))!!.also { forms.open!!("script.ask", it) }
        assertNull(press().take())
        assertEquals(listOf("script.ask"), ordinary)
        signedIn = false
        assertNull(press().take())
        assertEquals("another sign-in's tap opens nothing", 1, ordinary.size)
        assertTrue(visits.isEmpty())
    }

    @Test fun onlyModernGeckoContinuesToMappingAndOrdinaryTabsKeepTheirUrls() {
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[]}]}""")), null)
        for (legacy in listOf(false, true)) {
            val visits = mutableListOf<FrontendVisit>()
            view.bindFrontend({}, { null }, { null }, {}, legacy) { visits += it }
            val id = "vacuum.hall"
            val query = "more-info-entity-id=$id"
            open(id)
            sheet.inFrontend!!.invoke(id, "segment_mapping", "Configure")
            assertEquals(if (legacy) "$query&more-info-view=settings" else query, visits.single().dialog)
            if (legacy) assertNull(visits.single().moreInfo)
            else assertEquals(MoreInfoKind.SEGMENT_MAPPING, visits.single().moreInfo?.kind)
            open(id)
            sheet.inFrontend!!.invoke(id, "history", "History")
            assertEquals("$query&more-info-view=history", visits.last().dialog)
            assertNull(visits.last().moreInfo?.continuation("owner"))
        }
    }

    @Test fun theSameEntityAgainIsNoStep() {
        open("light.house")
        open("light.lamp")
        open("light.lamp")
        assertEquals(listOf("light.house"), sheet.parents)
    }

    @Test fun closingForgetsTheWayBack() {
        open("light.house")
        open("light.lamp")
        // The back key closes the dialog, as the browser's back does Home Assistant's.
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) sheet.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
        idle()
        assertNull(view.openSheet)
        open("light.lamp")
        assertEquals(emptyList<String>(), sheet.parents)
        assertTrue(has(close))
    }

    @Test fun historyIsLeftBeforeTheEntityIs() {
        open("light.house")
        open("light.lamp")
        button(HaText.ui("ui.dialogs.more_info_control.history")).performClick()
        idle()
        button(back).performClick()
        idle()
        shows("light.lamp")
        assertTrue("the arrow to the group", has(back))
        button(back).performClick()
        idle()
        shows("light.house")
    }

    /** From a logbook entry's detail, which HA hangs under its page: its More Info takes the entity on (#3989). */
    private fun replace(id: String) {
        if (store[id] == null) store.putLocal(EntityState(id, "on", mapOf("friendly_name" to id)))
        view.replaceMoreInfo(id)
        idle()
    }

    @Test fun anEntityFromADetailIsNoStepFromTheOneBefore() {
        open("light.house")
        replace("light.lamp")
        shows("light.lamp")
        assertEquals(emptyList<String>(), sheet.parents)
        assertTrue(has(close) && !has(back))
        assertEquals("one at a time", 1, all(view).filterIsInstance<MoreInfoSheet>().size)
    }

    @Test fun theStepsBackThatWereThereStay() {
        open("light.house")
        open("light.floor")
        replace("light.lamp")
        assertEquals(listOf("light.house"), sheet.parents)
        button(back).performClick()
        idle()
        shows("light.house")
    }

    @Test fun theSameEntityFromItsOwnDetailStartsOver() {
        open("light.house")
        open("light.lamp")
        button(HaText.ui("ui.dialogs.more_info_control.history")).performClick()
        idle()
        replace("light.lamp")
        shows("light.lamp")
        assertEquals(listOf("light.house"), sheet.parents)
        button(back).performClick()
        idle()
        shows("light.house")
    }

    @Test fun aDetailWithNoSheetUnderItOpensOneAndLeavesNothingForTheNext() {
        replace("light.lamp")
        assertEquals(emptyList<String>(), sheet.parents)
        // From a sheet with a step back, to one that opens on its own afterwards.
        open("light.house")
        replace("light.floor")
        val kept = sheet.parents
        assertEquals(listOf("light.lamp"), kept)
        view.closeMoreInfo()
        idle()
        open("light.house")
        assertEquals(emptyList<String>(), sheet.parents)
    }
}
