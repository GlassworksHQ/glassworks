/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CoverActionButton
import dev.glassworks.engine.vitro.cards.CoverLogic
import dev.glassworks.engine.vitro.cards.CoverMode
import dev.glassworks.engine.vitro.cards.CoverShapes
import dev.glassworks.engine.vitro.cards.MoreInfoCoverView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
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

/**
 * More Info of a cover on HA 2026.12 (`more-info-cover`): which buttons, mode toggle and favorites it shows for what the
 * cover supports, the services they call, the state header's value and hints, and what HA's older release gets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoCoverTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<Pair<String, JSONObject?>>()
    private val ws = ArrayList<JSONObject>()
    private val frontend = ArrayList<String>()
    private val store = EntityStore()

    private fun ctx(version: String = "2026.12.0", entry: JSONObject? = JSONObject().put("entity_id", ID).put("options", JSONObject()), admin: Boolean = true) =
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) },
            callService = { d, s, data, _ -> calls += "$d.$s" to data },
            callWs = { msg, done ->
                ws += msg
                if (entry != null) done(true, entry, null) else done(false, null, JSONObject().put("code", "not_found"))
            },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("is_admin", admin) },
        )

    private fun cover(state: String, features: Int, vararg attrs: Pair<String, Any?>) =
        EntityState(ID, state, mapOf("supported_features" to features, "friendly_name" to "Shade") + attrs)

    private fun sheet(s: EntityState, context: VitroCardContext = ctx()): MoreInfoSheet {
        store.putLocal(s)
        val sheet = MoreInfoSheet(context) {}
        // HA's dialog in its frontend: VitroView sets this on a panel.
        sheet.inFrontend = { id, view, reason -> frontend += "$id $view $reason" }
        activity.setContentView(sheet)
        sheet.show(ID)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.view(): MoreInfoCoverView? = all(this).filterIsInstance<MoreInfoCoverView>().singleOrNull()
    private fun MoreInfoSheet.texts() = all(this).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun MoreInfoSheet.button(label: String) = all(this).filterIsInstance<CoverActionButton>().single { it.label == label }

    @Test
    fun aShadeShowsItsValueItsButtonsAndTheDefaultFavorites() {
        val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to 60))
        val v = s.view()!!
        assertTrue("the state with the position", "Open · 60%" in s.texts())
        assertEquals(listOf("Open cover" to true, "Stop cover" to true, "Close cover" to true), v.buttons())
        assertEquals("the entry was read", "config/entity_registry/get", ws.single().getString("type"))
        assertEquals(listOf(0, 25, 75, 100), v.favoriteValues)
        assertEquals("no mode toggle without tilt", View.GONE, v.modeGroup.visibility)
        s.button("Open cover").performClick()
        s.button("Stop cover").performClick()
        s.button("Close cover").performClick()
        assertEquals(listOf("cover.open_cover", "cover.stop_cover", "cover.close_cover"), calls.map { it.first })
        assertTrue(calls.all { it.second?.getString("entity_id") == ID })
    }

    @Test
    fun aFavoriteSetsThePositionAndTheHeaderSaysWhatWasRequested() {
        val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to 60))
        all(s).filterIsInstance<TextView>().single { it.text.toString() == "25%" }.performClick()
        assertEquals("cover.set_cover_position", calls.single().first)
        assertEquals(25, calls.single().second!!.getInt("position"))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("the request hint", "Requested 25%" in s.texts())
        // HA reports it got there: the hint goes, the time is back.
        store.putLocal(cover("open", 15, "device_class" to "shade", "current_position" to 25))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("Requested 25%" in s.texts())
        assertTrue("Open · 25%" in s.texts())
    }

    @Test
    fun aClosedCoverShowsTheStateAloneAndCantClose() {
        val s = sheet(cover("closed", 15, "current_position" to 0))
        assertTrue("Closed" in s.texts())
        assertEquals(listOf("Open cover" to true, "Stop cover" to true, "Close cover" to false), s.view()!!.buttons())
    }

    @Test
    fun aCoverWithoutARegistryEntryHasNoFavorites() {
        val s = sheet(cover("open", 15, "current_position" to 40), ctx(entry = null))
        assertNull(s.view()!!.favoriteValues)
    }

    @Test
    fun theEntrysFavoritesAreNormalizedAsHasAre() {
        val entry = JSONObject().put("options", JSONObject().put("cover", JSONObject()
            .put("favorite_positions", JSONArray(listOf(10, "50", 120, 10, "x", -5)))
            .put("favorite_tilt_positions", JSONArray(listOf(30)))))
        assertEquals(listOf(10, 50, 100, 0), MoreInfoCoverView.favoritesOf(entry, CoverMode.POSITION))
        assertEquals(listOf(30), MoreInfoCoverView.favoritesOf(entry, CoverMode.TILT))
        assertEquals(listOf(0, 25, 75, 100), MoreInfoCoverView.favoritesOf(JSONObject(), CoverMode.TILT))
    }

    @Test
    fun anOpenCloseOnlyCoverHasNoStopAndNoFavorites() {
        val s = sheet(cover("closed", 3, "device_class" to "garage"))
        val v = s.view()!!
        assertEquals(listOf("Open cover" to true, "Close cover" to false), v.buttons())
        assertNull("no position to set", v.favoriteValues)
        // The value comes from the state: the drawing shows it closed, with a handle to swipe.
        assertEquals(0.0, CoverLogic.currentValue(store[ID], CoverMode.POSITION)!!, 0.0)
    }

    @Test
    fun aBlindWithTiltSwitchesModes() {
        val s = sheet(cover("open", 255, "device_class" to "blind", "current_position" to 100, "current_tilt_position" to 50))
        val v = s.view()!!
        assertEquals(View.VISIBLE, v.modeGroup.visibility)
        assertTrue("Open · 100%" in s.texts())
        // Fully open: Open is disabled.
        assertEquals(false, v.buttons().first().second)
        all(v.modeGroup).single { it.contentDescription == "Tilt position" }.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("the tilt in the header", "Open · 50%" in s.texts())
        assertEquals(listOf("Open cover tilt" to true, "Stop cover" to true, "Close cover tilt" to true), v.buttons())
        s.button("Open cover tilt").performClick()
        s.button("Close cover tilt").performClick()
        s.button("Stop cover").performClick()
        assertEquals(listOf("cover.open_cover_tilt", "cover.close_cover_tilt", "cover.stop_cover_tilt"), calls.map { it.first })
    }

    @Test
    fun aTiltOnlyCoverStartsInTiltMode() {
        val s = sheet(cover("open", 240, "current_tilt_position" to 30))
        val v = s.view()!!
        assertEquals(View.GONE, v.modeGroup.visibility)
        assertEquals(listOf("Open cover tilt" to true, "Stop cover" to true, "Close cover tilt" to true), v.buttons())
        all(s).filterIsInstance<TextView>().single { it.text.toString() == "75%" }.performClick()
        assertEquals("cover.set_cover_tilt_position", calls.single().first)
        assertEquals(75, calls.single().second!!.getInt("tilt_position"))
    }

    @Test
    fun keysMoveTheValueAndSendItAfterHalfASecond() {
        val s = sheet(cover("open", 15, "current_position" to 60))
        val control = s.view()!!.controlView
        control.requestFocus()
        control.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
        control.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
        assertTrue("what the drag sets", "62%" in s.texts())
        assertTrue("where it is now", "Currently 60%" in s.texts())
        assertTrue(calls.isEmpty())
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        assertEquals("cover.set_cover_position", calls.single().first)
        assertEquals(62, calls.single().second!!.getInt("position"))
    }

    @Test
    fun anUnavailableCoverDisablesEverything() {
        val s = sheet(cover("unavailable", 15, "device_class" to "awning"))
        val v = s.view()!!
        assertTrue(v.buttons().none { it.second })
        assertEquals(0.4f, v.controlView.alpha, 0f)
        assertFalse(v.controlView.isFocusable)
    }

    @Test
    fun holdingAFavoriteOpensHasDialogForAnAdmin() {
        val s = sheet(cover("open", 15, "current_position" to 60))
        all(s).filterIsInstance<TextView>().single { it.text.toString() == "75%" }.performLongClick()
        assertEquals(1, frontend.size)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun holdingAFavoriteIsATapForEveryoneElse() {
        val s = sheet(cover("open", 15, "current_position" to 60), ctx(admin = false))
        all(s).filterIsInstance<TextView>().single { it.text.toString() == "75%" }.performLongClick()
        assertTrue(frontend.isEmpty())
        assertEquals(75, calls.single().second!!.getInt("position"))
    }

    @Test
    fun beforeHa202612TheSheetDrawsTheOlderDialog() {
        val s = sheet(cover("open", 15, "current_position" to 60), ctx(version = "2026.11.3"))
        assertNull(s.view())
        assertTrue(ws.isEmpty())
    }

    @Test
    fun theTiltAngleFollowsHasRules() {
        val s = cover("open", 240)
        assertEquals(-63.0, CoverLogic.tiltAngle(s, 30.0), 1e-9)
        assertEquals(30.0, CoverLogic.tiltOpenness(s, 30.0), 1e-9)
        val angles = cover("open", 240, "tilt_start_angle" to -90, "tilt_end_angle" to 90)
        assertEquals(0.0, CoverLogic.tiltAngle(angles, 50.0), 1e-9)
        assertEquals(100.0, CoverLogic.tiltOpenness(angles, 50.0), 1e-9)
    }

    @Test
    fun eachDeviceClassHasItsShape() {
        assertEquals(CoverShapes.roller, CoverShapes.of("shade", CoverMode.POSITION))
        assertEquals(CoverShapes.venetian, CoverShapes.of("blind", CoverMode.POSITION))
        assertEquals(CoverShapes.slide, CoverShapes.of("gate", CoverMode.POSITION))
        assertEquals(CoverShapes.panel, CoverShapes.of("door", CoverMode.POSITION))
        assertEquals(CoverShapes.slats, CoverShapes.of("shade", CoverMode.TILT))
        // A value read back from where the handle is drawn.
        for (shape in listOf(CoverShapes.roller, CoverShapes.awning, CoverShapes.curtain, CoverShapes.slide, CoverShapes.slats)) {
            val (x, y) = shape.handleAt(40.0)
            assertEquals(40.0, shape.valueAt(x, y), 1e-9)
        }
    }

    private companion object {
        const val ID = "cover.shade"
    }
}
