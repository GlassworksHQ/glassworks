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
import dev.glassworks.engine.vitro.cards.CoverControlView
import dev.glassworks.engine.vitro.cards.CoverFavoritesView
import dev.glassworks.engine.vitro.cards.CoverLogic
import dev.glassworks.engine.vitro.cards.CoverMode
import dev.glassworks.engine.vitro.cards.CoverShapes
import dev.glassworks.engine.vitro.cards.LegacyCoverDialog
import dev.glassworks.engine.vitro.cards.MoreInfoCoverView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.PercentSpring
import dev.glassworks.engine.vitro.cards.VerticalCoverSliderView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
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
    private val replies = ArrayList<(Boolean) -> Unit>()
    private val ws = ArrayList<JSONObject>()
    private val frontend = ArrayList<String>()
    private val store = EntityStore()

    private fun ctx(version: String = "2026.12.0", entry: JSONObject? = JSONObject().put("entity_id", ID).put("options", JSONObject()), admin: Boolean = true) =
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) },
            callService = { d, s, data, _ -> calls += "$d.$s" to data },
            callServiceThen = { d, s, data, _, done -> calls += "$d.$s" to data; replies += done },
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

    /**
     * A closed curtain's or gate's knob sits on the frame's edge, its outer part past the 200-unit drawing. HA's
     * `svg { overflow: visible }` (ha-state-control-cover) draws it whole, so nothing clips it at the control's edge,
     * left to right or right to left (CodeRabbit r4981119131).
     */
    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi") @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aClosedHorizontalCoversKnobIsDrawnWhole() {
        for (rtl in listOf(false, true)) for (deviceClass in listOf("curtain", "gate")) {
            if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            val s = sheet(cover("closed", 15, "device_class" to deviceClass, "current_position" to 0))
            val v = s.view()!!
            if (rtl) v.layoutDirection = View.LAYOUT_DIRECTION_RTL
            fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            s.measure(exact(960), exact(480))
            s.layout(0, 0, 960, 480)
            val control = all(v).filterIsInstance<CoverControlView>().single()
            val what = "$deviceClass ${if (rtl) "rtl" else "ltr"}"
            assertEquals(what, if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, control.layoutDirection)
            var left = 0
            var top = 0
            var at: View = control
            while (at !== v) { left += at.left - at.scrollX; top += at.top - at.scrollY; at = at.parent as View }
            // The drawing's own box: the view keeps room around it (CoverControlView.inset).
            left += control.inset
            top += control.inset
            val size = control.drawingSize
            val shape = dev.glassworks.engine.vitro.cards.CoverShapes.of(deviceClass, dev.glassworks.engine.vitro.cards.CoverMode.POSITION)
            val y = top + Math.round(shape.handleAt(0.0)[1] / dev.glassworks.engine.vitro.cards.CoverShapes.VIEWBOX * size).toInt()
            // The first column outside the drawing, where the knob's outer cap is.
            val x = if (rtl) left - 1 else left + size
            val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(bmp))
            // The knob's fill inside the control, 9 units in from its centre (past the chevrons): the drawing itself shows.
            val inward = Math.round(9 / dev.glassworks.engine.vitro.cards.CoverShapes.VIEWBOX * size).toInt()
            val cx = Math.round(shape.handleAt(0.0)[0] / dev.glassworks.engine.vitro.cards.CoverShapes.VIEWBOX * size).toInt()
            val inside = bmp.getPixel(if (rtl) left + size - cx + inward else left + cx - inward, y)
            assertTrue("$what: the knob's fill draws: #${Integer.toHexString(inside)}", android.graphics.Color.red(inside) > 200)
            val px = bmp.getPixel(x, y)
            assertTrue("$what: the knob at ($x, $y), not the sheet: #${Integer.toHexString(px)}",
                android.graphics.Color.red(px) > 200 && android.graphics.Color.green(px) > 200 && android.graphics.Color.blue(px) > 200)
        }
    }

    @Test
    fun aShadeShowsItsValueItsButtonsAndTheDefaultFavorites() {
        val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to 60))
        val v = s.view()!!
        assertTrue("the state with the position", "Open · 60%" in s.texts())
        assertEquals(listOf("Open cover" to true, "Stop cover" to true, "Close cover" to true), v.buttons())
        assertEquals("the entry was read", "config/entity_registry/get", ws.single().getString("type"))
        assertEquals(listOf(0.0, 25.0, 75.0, 100.0), v.favoriteValues)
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
        assertEquals(listOf(10.0, 50.0, 100.0, 0.0), MoreInfoCoverView.favoritesOf(entry, CoverMode.POSITION))
        assertEquals(listOf(30.0), MoreInfoCoverView.favoritesOf(entry, CoverMode.TILT))
        assertEquals(listOf(0.0, 25.0, 75.0, 100.0), MoreInfoCoverView.favoritesOf(JSONObject(), CoverMode.TILT))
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
    fun anOpenGarageDoorWithoutStopCantOpenFurtherFrom202701() {
        for ((version, can) in listOf("2026.12.4" to true, "2027.1.0" to false)) {
            val v = sheet(cover("open", 3, "device_class" to "garage"), ctx(version)).view()!!
            assertEquals(version, listOf("Open cover" to can, "Close cover" to true), v.buttons())
        }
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
    fun anOpenCoverSaysItsTiltIsZeroFrom202701() {
        for ((version, state, text) in listOf(
            Triple("2026.12.4", "open", "Open"), Triple("2027.1.0", "open", "Open · 0%"), Triple("2027.1.0", "closed", "Closed"),
        )) {
            val s = sheet(cover(state, 240, "current_tilt_position" to 0), ctx(version))
            assertTrue("$version $state: ${s.texts()}", text in s.texts())
        }
        // The position never adds 0, and an unknown tilt adds nothing.
        assertTrue("Open" in sheet(cover("open", 15, "current_position" to 0), ctx("2027.1.0")).texts())
        assertTrue("Open" in sheet(cover("open", 240), ctx("2027.1.0")).texts())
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
        assertEquals(listOf("$ID edit_positions favorites (edit mode)"), frontend)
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
    fun beforeHa202612TheSheetDrawsTheOlderDialogWithTheRegistryDefaults() {
        val s = sheet(cover("open", 15, "current_position" to 60), ctx(version = "2026.11.3"))
        assertNull(s.view())
        assertEquals("config/entity_registry/get", ws.single().getString("type"))
        assertEquals(listOf(0.0, 25.0, 75.0, 100.0), all(s).filterIsInstance<CoverFavoritesView>().single().values)
    }

    private fun dashboard(version: String): VitroView {
        val owner = VitroView(activity, store, 0xFF000000.toInt())
        owner.useTestSession(ctx(version).session)
        owner.onMoreInfoInFrontend = { _, id, _, _ -> frontend += id }
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[]}]}""")), null)
        activity.setContentView(owner)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return owner
    }

    @Test fun legacyTiltButtonsSlidersAndCombinedCoversOpenInHomeAssistant() {
        val owner = dashboard("2026.11.9")
        for (features in listOf(16, 32, 64, 128, 240, 255)) {
            store.putLocal(cover("open", features, "current_tilt_position" to 20))
            owner.openMoreInfo(ID)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("features $features", listOf(ID), frontend)
            assertNull(owner.openSheet)
            frontend.clear()
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun legacyTiltLearnedWhileTheDialogIsOpenHandsOffToo() {
        val owner = dashboard("2026.11.0")
        store.putLocal(cover("open", 3))
        owner.openMoreInfo(ID)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(owner.openSheet != null)
        assertTrue(ws.isEmpty())
        store.putLocal(cover("open", 131, "current_tilt_position" to 20))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf(ID), frontend)
    }

    private fun returnFromHistoryAfterGainingTilt(version: String): VitroView {
        val owner = dashboard(version)
        store.putLocal(cover("open", 15, "current_position" to 60))
        owner.openMoreInfo(ID)
        val clock = shadowOf(android.os.Looper.getMainLooper())
        clock.idle()
        val sheet = requireNotNull(owner.openSheet)
        sheet.historyTabButton.performClick()
        clock.idle()
        store.putLocal(cover("open", 143, "current_position" to 60, "current_tilt_position" to 20))
        clock.idle()
        assertTrue(sheet.isShowingHistory)
        assertTrue(frontend.isEmpty())
        all(sheet).single { it.contentDescription == "Back to info" }.performClick()
        clock.idle()
        return owner
    }

    @Test fun modernTiltLearnedInHistoryReturnsToNativeControls() {
        val owner = returnFromHistoryAfterGainingTilt("2026.12.0")
        assertTrue(frontend.isEmpty())
        assertTrue(owner.openSheet?.view() != null)
    }

    @Test fun legacyTiltLearnedInHistoryHandsOffWhenReturningToControls() {
        val owner = returnFromHistoryAfterGainingTilt("2026.11.3")
        assertEquals(listOf(ID), frontend)
        assertNull(owner.openSheet)
    }

    @Test fun legacyTiltInTheFirstUnknownStateOpensHaImmediately() {
        val owner = dashboard("2026.11.3")
        assertNull(store[ID])
        owner.openMoreInfo(ID)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(owner.openSheet != null)
        store.putLocal(cover("unknown", 128))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf(ID), frontend)
        assertNull(owner.openSheet)
    }

    @Test fun legacyTiltLearnedWhileUnavailableStillOpensHa() {
        val owner = dashboard("2026.11.3")
        store.putLocal(cover("open", 15, "current_position" to 60))
        owner.openMoreInfo(ID)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val slider = all(requireNotNull(owner.openSheet)).filterIsInstance<VerticalCoverSliderView>().single()
        store.putLocal(cover("unavailable", 15))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("keep controls mounted while unavailable", slider.isAttachedToWindow)
        assertTrue(frontend.isEmpty())
        store.putLocal(cover("unavailable", 31))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf(ID), frontend)
        assertNull(owner.openSheet)
    }

    @Test fun theRedesignedDialogStillHandlesBothModesNatively() {
        val owner = dashboard("2026.12.0b2")
        store.putLocal(cover("open", 255, "current_position" to 50, "current_tilt_position" to 10))
        owner.openMoreInfo(ID)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(frontend.isEmpty())
        assertTrue(owner.openSheet?.view() != null)
    }

    private fun favorites(vararg values: Number) = JSONObject().put("entity_id", ID).put("options",
        JSONObject().put("cover", JSONObject().put("favorite_positions", JSONArray(values.toList()))
            .put("favorite_tilt_positions", JSONArray(listOf(90)))))

    @Test fun aLegacyLiftAppliesItsSavedPositionsWithoutRoundingOrUsingTheTiltList() {
        val s = sheet(cover("open", 15, "current_position" to 60), ctx("2026.11.3", favorites(15, 62.5)))
        val row = all(s).filterIsInstance<CoverFavoritesView>().single()
        assertEquals(listOf(15.0, 62.5), row.values)
        row.getChildAt(1).performClick()
        val (service, data) = calls.single()
        assertEquals("cover.set_cover_position", service)
        assertEquals(ID, data!!.getString("entity_id"))
        assertEquals(62.5, data.getDouble("position"), 0.0)
    }

    @Test fun legacyFavoriteRoundsOnlyTheDisplayedPosition() {
        val s = sheet(cover("open", 15, "current_position" to 60), ctx("2026.11.3", favorites(62.5, 0.5, 62.25, 99.5, 0.25)))
        val row = all(s).filterIsInstance<CoverFavoritesView>().single()
        val slider = all(s).filterIsInstance<VerticalCoverSliderView>().single()
        // HA checks for the endpoints before rounding the displayed number (computeCoverPositionStateDisplay).
        listOf(63, 1, 62, 100, 0).forEachIndexed { index, rounded ->
            row.getChildAt(index).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(row.values[index], calls.last().second!!.getDouble("position"), 0.0)
            assertTrue("header after ${row.values[index]}%: ${s.texts()}", "Open · $rounded%" in s.texts())
            assertEquals(rounded.toFloat(), slider.createAccessibilityNodeInfo().rangeInfo.current, 0f)
        }
    }

    @Test fun legacyMissingRegistryAndExplicitEmptyFavoritesShowNoPresets() {
        for (entry in listOf(null, favorites())) {
            val s = sheet(cover("open", 15, "current_position" to 60), ctx("2026.11.3", entry))
            assertFalse("no preset for $entry", "25%" in s.texts())
            assertFalse(all(s).filterIsInstance<CoverFavoritesView>().any { it.isShown })
        }
    }

    @Test fun legacyFavoritesFollowAvailabilityAndLeaveAdminEditingToHa() {
        val s = sheet(cover("open", 15, "current_position" to 60), ctx("2026.11.3", favorites(60)))
        val pill = all(s).filterIsInstance<CoverFavoritesView>().single().getChildAt(0)
        assertTrue(pill.isEnabled)
        pill.performLongClick()
        assertEquals(listOf("$ID edit_positions favorites (edit mode)"), frontend)
        assertTrue(calls.isEmpty())
        store.putLocal(cover("unavailable", 15))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(pill.isEnabled)
        pill.performClick()
        assertTrue(calls.isEmpty())
    }

    private fun MoreInfoSheet.legacyButton(icon: String): View =
        all(this).single { it.isShown && it is MdiIconView && it.icon == icon }.parent as View

    /** The calls the older dialog's three buttons send when each is tapped, for [s] (#3651). */
    private fun legacyTaps(s: EntityState, version: String = "2026.11.3"): List<String> {
        val sheet = sheet(s, ctx(version))
        // The buttons' mode, where the slider shows first.
        all(sheet).firstOrNull { it.contentDescription == "Switch to button mode" }?.performClick()
        calls.clear()
        for (icon in listOf("mdi:arrow-up", "mdi:stop", "mdi:arrow-down")) {
            val button = sheet.legacyButton(icon)
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val e = android.view.MotionEvent.obtain(now, now, action, button.width / 2f, button.height / 2f, 0)
                button.dispatchTouchEvent(e)
                e.recycle()
            }
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        }
        return calls.map { it.first }
    }

    @Test fun legacyButtonsAreDisabledWhenTheCoverCantGoThatWay() {
        val open = "cover.open_cover"
        val stop = "cover.stop_cover"
        val close = "cover.close_cover"
        // `isFullyOpen` before 2026.12: without a position, the state `open` is fully open.
        assertEquals(listOf(stop, close), legacyTaps(cover("open", 11)))
        assertEquals(listOf(open, stop), legacyTaps(cover("closed", 11)))
        assertEquals(listOf(stop, close), legacyTaps(cover("opening", 11)))
        assertEquals(listOf(open, stop), legacyTaps(cover("closing", 11)))
        assertEquals(listOf(open, stop, close), legacyTaps(cover("unknown", 11), "2026.10.4"))
        assertEquals(emptyList<String>(), legacyTaps(cover("unavailable", 11)))
        assertEquals(listOf(open, stop, close), legacyTaps(cover("open", 11, "assumed_state" to true)))
        // With a position, that alone says fully open or closed.
        assertEquals(listOf(open, stop, close), legacyTaps(cover("open", 15, "current_position" to 60)))
        assertEquals(listOf(stop, close), legacyTaps(cover("open", 15, "current_position" to 100)))
        assertEquals(listOf(open, stop), legacyTaps(cover("closed", 15, "current_position" to 0)))
        assertEquals(listOf(open, stop, close), legacyTaps(cover("opening", 15, "current_position" to 100, "assumed_state" to true)))
        assertEquals(emptyList<String>(), legacyTaps(cover("unavailable", 15, "current_position" to 60)))
    }

    @Test fun legacyButtonsFollowTheCoverWhileTheDialogIsOpen() {
        val s = sheet(cover("closed", 11), ctx("2026.11.3"))
        fun on(icon: String) = s.legacyButton(icon).isEnabled
        assertTrue(on("mdi:arrow-up"))
        assertFalse(on("mdi:arrow-down"))
        store.putLocal(cover("open", 11))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(on("mdi:arrow-up"))
        assertTrue(on("mdi:arrow-down"))
    }

    @Test fun legacyButtonsWithoutPositionNeverOfferOrFetchFavorites() {
        val s = sheet(cover("open", 11), ctx("2026.11.3", favorites(50)))
        assertTrue(ws.isEmpty())
        assertTrue(all(s).none { it is CoverFavoritesView })
    }

    @Test fun legacyOpenCloseOnlyUsesACoverSwitchAndOffersBothCommandsWhenUncertain() {
        val s = sheet(cover("closed", 3), ctx("2026.10.4"))
        val toggle = all(s).filterIsInstance<dev.glassworks.engine.vitro.cards.HaControlSwitchView>().single()
        assertTrue(toggle.isShown)
        toggle.performClick()
        store.putLocal(cover("opening", 3))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        toggle.performClick()
        store.putLocal(cover("unknown", 3))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(toggle.isShown)
        val buttons = all(s).filterIsInstance<dev.glassworks.engine.vitro.cards.HaControlButton>().filter { it.isShown }
        assertEquals(listOf("Open cover", "Close cover"), buttons.map { it.contentDescription })
        buttons.forEach { it.performClick() }
        assertEquals(listOf("cover.open_cover", "cover.close_cover", "cover.open_cover", "cover.close_cover"), calls.map { it.first })
        assertTrue(ws.isEmpty())
    }

    private class CoverSwitch(val view: dev.glassworks.engine.vitro.cards.HaControlSwitchView) {
        /** Where the switch is drawn: its button in the upper half. */
        val up: Boolean get() {
            view.measure(View.MeasureSpec.makeMeasureSpec(130, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 130, 320)
            return view.getChildAt(0).top < 100
        }
        /** What TalkBack reads. */
        val spoken: Pair<Boolean, String> get() = view.createAccessibilityNodeInfo().isChecked to view.contentDescription.toString()
    }

    private fun coverSwitch(state: String) =
        CoverSwitch(all(sheet(cover(state, 3), ctx("2026.11.3"))).filterIsInstance<dev.glassworks.engine.vitro.cards.HaControlSwitchView>().single())

    private fun report(state: String) {
        store.putLocal(cover(state, 3))
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun swipe(v: View, from: Float, to: Float) {
        for ((i, step) in listOf(android.view.MotionEvent.ACTION_DOWN to from, android.view.MotionEvent.ACTION_MOVE to to, android.view.MotionEvent.ACTION_UP to to).withIndex()) {
            val e = android.view.MotionEvent.obtain(0L, 20L * i, step.first, 60f, step.second, 0)
            v.dispatchTouchEvent(e)
            e.recycle()
        }
    }

    private fun key(v: View, code: Int) {
        // Keys go to what has the focus.
        v.isFocusableInTouchMode = true
        assertTrue(v.requestFocus())
        v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    @Test fun legacySwitchFollowsTheFingerAndTheNextOneTurnsItAround() {
        val ways = listOf<Triple<String, (View) -> Unit, (View) -> Unit>>(
            Triple("tap", { v -> v.performClick() }, { v -> v.performClick() }),
            Triple("swipe", { v -> swipe(v, 60f, 200f) }, { v -> swipe(v, 200f, 60f) }),
            Triple("arrow key", { v -> key(v, KeyEvent.KEYCODE_DPAD_DOWN) }, { v -> key(v, KeyEvent.KEYCODE_DPAD_UP) }),
            Triple("Enter", { v -> key(v, KeyEvent.KEYCODE_ENTER) }, { v -> key(v, KeyEvent.KEYCODE_ENTER) }),
        )
        for ((way, down, up) in ways) {
            calls.clear()
            val s = coverSwitch("open")
            assertTrue(way, s.up)
            assertEquals(way, true to "Close cover", s.spoken)
            down(s.view)
            assertFalse("$way: down at once", s.up)
            assertEquals(way, false to "Open cover", s.spoken)
            report("closing")
            assertFalse("$way: still down while it closes", s.up)
            up(s.view)
            assertTrue("$way: up again", s.up)
            assertEquals(way, listOf("cover.close_cover", "cover.open_cover"), calls.map { it.first })
            report("opening")
            report("open")
            assertTrue("$way: open", s.up)
        }
    }

    @Test fun legacySwitchGivesWayToWhatHaReports() {
        val s = coverSwitch("open")
        s.view.performClick()
        report("closing")
        report("closed")
        assertFalse(s.up)
        // Someone else opens it: the old request is over.
        report("opening")
        assertTrue(s.up)
        report("closing")
        assertTrue("nobody asked here, so HA's own rule: up until it's closed", s.up)
        report("closed")
        assertFalse(s.up)
        s.view.performClick()
        assertTrue("up at once", s.up)
        report("opening")
        report("open")
        assertTrue(s.up)
        assertEquals(true to "Close cover", s.spoken)
    }

    @Test fun legacySwitchShowsACoverThatTurnsAroundByItself() {
        val open = true to "Close cover"
        val s = coverSwitch("open")
        s.view.performClick()
        report("closing")
        assertFalse(s.up)
        report("opening")
        assertTrue("it hit something and opens again", s.up)
        assertEquals(open, s.spoken)
        report("open")
        assertTrue(s.up)
        assertEquals(open, s.spoken)
        s.view.performClick()
        report("closing")
        report("open")
        assertTrue("stopped halfway", s.up)
        assertEquals(open, s.spoken)
        s.view.performClick()
        assertEquals("the next tap closes", List(3) { "cover.close_cover" }, calls.map { it.first })
    }

    @Test fun legacySwitchKeepsTheRequestThroughUpdatesFromBeforeIt() {
        val s = coverSwitch("open")
        s.view.performClick()
        for (position in listOf(100, 80, 60)) {
            store.putLocal(cover(if (position == 100) "open" else "closing", 3, "current_position" to position))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse("at $position", s.up)
        }
        report("closed")
        s.view.performClick()
        report("opening")
        s.view.performClick()
        assertFalse(s.up)
        store.putLocal(cover("opening", 3, "current_position" to 20))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("a late opening after the tap", s.up)
        report("closing")
        assertFalse(s.up)
        // Turned around while it closes, and once more: the opening in between belongs to the tap before.
        s.view.performClick()
        assertTrue(s.up)
        s.view.performClick()
        assertFalse(s.up)
        report("opening")
        assertFalse("the opening asked for before", s.up)
        report("closing")
        report("closed")
        assertFalse(s.up)
    }

    @Test fun legacySwitchGoesBackWhenItsCommandIsRefused() {
        replies.clear()
        val s = coverSwitch("open")
        s.view.performClick()
        assertFalse(s.up)
        replies.single()(false)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("back up", s.up)
        assertEquals(true to "Close cover", s.spoken)
        // An older refusal must not undo a newer request, and an accepted one stays.
        replies.clear()
        s.view.performClick()
        s.view.performClick()
        s.view.performClick()
        replies.first()(false)
        replies.last()(true)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(s.up)
    }

    @Test fun legacyPositionOnlyHasFavoritesAndNoModeSwitcher() {
        val s = sheet(cover("open", 4, "current_position" to 30), ctx("2026.11.3", favorites(15)))
        assertTrue(all(s).filterIsInstance<VerticalCoverSliderView>().single().isShown)
        assertTrue(all(s).none { it is dev.glassworks.engine.vitro.cards.HaIconToggleGroup<*> })
        assertTrue("15%" in s.texts())
    }

    /** `computeCoverPositionStateDisplay`: an active cover adds its position, never 0 or 100. */
    @Test fun legacyHeaderAddsThePositionAsHaDoes() {
        fun text(state: String, position: Number? = null) = LegacyCoverDialog.stateText(cover(state, 15, "current_position" to position))
        assertEquals("Open · 60%", text("open", 60))
        assertEquals("Opening · 60%", text("opening", 60))
        assertEquals("Opening", text("opening", 100))
        assertEquals("Closing", text("closing", 0))
        assertEquals("Open", text("open", 0))
        assertEquals("Open", text("open"))
        assertEquals("Open · 100%", text("open", 99.6))
        assertEquals("Closed", text("closed", 30))
        assertEquals("Unavailable", text("unavailable", 30))
        assertEquals("Unknown", text("unknown", 30))
    }

    @Test fun legacyDragShowsItsValueInTheBubbleAndLeavesTheHeader() {
        val s = sheet(cover("open", 15, "current_position" to 60), ctx("2026.11.3"))
        val slider = all(s).filterIsInstance<VerticalCoverSliderView>().single()
        fun finger(action: Int, y: Float) {
            val e = android.view.MotionEvent.obtain(0, 0, action, slider.width / 2f, slider.height * y, 0)
            slider.dispatchTouchEvent(e)
            e.recycle()
        }
        finger(android.view.MotionEvent.ACTION_DOWN, 0.4f)
        finger(android.view.MotionEvent.ACTION_MOVE, 0.8f)
        assertEquals("20%", slider.bubble!!.showing)
        assertTrue("the header while dragging: ${s.texts()}", "Open · 60%" in s.texts())
        finger(android.view.MotionEvent.ACTION_UP, 0.8f)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(20, calls.single().second!!.getInt("position"))
        assertTrue("the header after it: ${s.texts()}", "Open · 20%" in s.texts())
    }

    /** No FLAG_SUPPORTS_RTL here: a panel has none either, so the order must not lean on Android's mirroring. */
    @Test fun rightToLeftFavoritesAndModesStartOnTheRight() {
        val before = HaLocale.current
        try {
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            for ((version, features) in listOf("2026.11.3" to 15, "2026.12.4" to 255)) {
                val s = sheet(cover("open", features, "current_position" to 60, "current_tilt_position" to 50), ctx(version, favorites(15, 62.5)))
                fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
                s.measure(exact(960), exact(1280))
                s.layout(0, 0, 960, 1280)
                val row = all(s).filterIsInstance<CoverFavoritesView>().single()
                assertEquals("$version favorites, 72 wide and 16 apart", 88, row.getChildAt(0).left - row.getChildAt(1).left)
                val modes = all(s).filterIsInstance<dev.glassworks.engine.vitro.cards.HaIconToggleGroup<*>>().single()
                assertEquals(version, 48, modes.toggleLeft(0) - modes.toggleLeft(1))
                assertEquals("$version: the thumb is under the first toggle", modes.toggleLeft(0) + 4f, modes.thumbLeft, 0.01f)
            }
        } finally { HaLocale.set(before, notify = false) }
    }

    @Test fun legacyHorizontalCoversKeepTheSidewaysArrowsUntilDecember() {
        for (kind in listOf("awning", "door", "gate", "curtain")) {
            val s = sheet(cover("open", 11, "device_class" to kind), ctx("2026.11.3"))
            assertTrue(s.legacyButton("mdi:arrow-expand-horizontal").isShown)
            assertTrue(s.legacyButton("mdi:arrow-collapse-horizontal").isShown)
        }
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

    // ---- touch: the drawing as HA's pointer handlers read it ----

    /** A touch on the control at [units] of its 200-unit height (the drawing's box, inside the room it keeps). */
    private fun touch(v: View, action: Int, units: Double, at: Long = 0L): Boolean {
        val c = v as CoverControlView
        val y = (c.inset + units / 200.0 * c.drawingSize).toFloat()
        val e = android.view.MotionEvent.obtain(0L, at, action, v.width / 2f, y, 0)
        return v.dispatchTouchEvent(e).also { e.recycle() }
    }

    /** Where the roller's handle is for [value] (coverBottom, 2 units over the edge). */
    private fun rollerUnits(value: Double) = 190 - 1.7 * value - 2

    @Test
    fun draggingTheShadeSetsWhereItWasDropped() {
        val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to 60))
        val c = s.view()!!.controlView
        assertTrue(c.height > 0)
        touch(c, android.view.MotionEvent.ACTION_DOWN, rollerUnits(60.0))
        touch(c, android.view.MotionEvent.ACTION_MOVE, rollerUnits(45.0), 10)
        touch(c, android.view.MotionEvent.ACTION_MOVE, rollerUnits(30.0), 20)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("the header shows what the drop sets", "30%" in s.texts())
        assertTrue(calls.isEmpty())
        touch(c, android.view.MotionEvent.ACTION_UP, rollerUnits(30.0), 30)
        assertEquals("cover.set_cover_position", calls.single().first)
        assertEquals(30, calls.single().second!!.getInt("position"))
    }

    // ---- 20261125.5's drawing: the knob, the arrows by the handle, the drag preview (#2223) ----

    private fun drawn(c: View): Double {
        val f = CoverControlView::class.java.getDeclaredField("drawnPosition").apply { isAccessible = true }
        return (f.get(c) as PercentSpring).value
    }

    /**
     * HA #56433: the cover is drawn where a position drag holds it. Once the drag ends with nothing sent, it springs
     * back to the cover's position on RETURN_SPRING (stiffness 30). The frames are stepped here 15 ms apart, as the
     * device draws them: Robolectric would run the whole loop inside one idle. After one frame the drawing is about a
     * fifth of the way back (the default spring, 7, would barely have moved), and after ten frames past 80 %.
     */
    @Test
    fun aPositionDragPreviewsTheCoverAndASpringBringsItBack() {
        // The springs run only with animations on (with them off, HA's reduced motion, everything jumps).
        val scale = dev.glassworks.engine.vitro.cards.AnimatorScale
        val original = scale.reader
        scale.reader = { 1f }
        try {
            val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to 60))
            val c = s.view()!!.controlView
            val looper = shadowOf(android.os.Looper.getMainLooper())
            looper.idleFor(java.time.Duration.ofSeconds(1))
            assertEquals("at rest on the cover", 60.0, drawn(c), 0.0)
            touch(c, android.view.MotionEvent.ACTION_DOWN, rollerUnits(60.0))
            touch(c, android.view.MotionEvent.ACTION_MOVE, rollerUnits(45.0), 10)
            touch(c, android.view.MotionEvent.ACTION_MOVE, rollerUnits(30.0), 20)
            looper.idleFor(java.time.Duration.ofMillis(50))
            assertEquals("the drawing follows the drag", 30.0, drawn(c), 0.5)
            touch(c, android.view.MotionEvent.ACTION_CANCEL, rollerUnits(30.0), 30)
            val step = CoverControlView::class.java.getDeclaredMethod("step", Long::class.javaPrimitiveType).apply { isAccessible = true }
            val last = CoverControlView::class.java.getDeclaredField("lastFrameMs").apply { isAccessible = true }
            fun frame() = step.invoke(c, last.getLong(c) + 15)
            frame()
            assertTrue("a spring, not a jump: ${drawn(c)} after one 15 ms frame", drawn(c) in 34.0..40.0)
            repeat(9) { frame() }
            val back = (drawn(c) - 30.0) / 30.0
            assertTrue("springs back on stiffness 30: $back of the way after ten frames", back > 0.8 && back < 1.0)
            looper.idleFor(java.time.Duration.ofSeconds(2))
            assertEquals(60.0, drawn(c), 0.0)
            assertTrue("a cancelled drag sends nothing", calls.isEmpty())
        } finally {
            scale.reader = original
        }
    }

    /** HA #56435: the moving arrows sit halfway across the open part, measured from the cover's edge or the value asked for. */
    @Test
    fun theMovingArrowsSitHalfwayAcrossTheOpenPart() {
        assertEquals(30.0, CoverShapes.movingHintValue(60.0), 0.0)
        assertEquals(25.0, CoverShapes.movingHintValue(50.0), 0.0)
        assertEquals(74.5, CoverShapes.movingHintValue(49.0), 0.0)
        assertEquals(50.0, CoverShapes.movingHintValue(0.0), 0.0)
        assertEquals(50.0, CoverShapes.movingHintValue(100.0), 0.0)
    }

    /** HA #56420: a knob of radius 12 with two chevrons, turned a quarter for a cover that opens up or down. */
    @Test
    fun theHandleIsAKnobTurnedToTheWayTheCoverMoves() {
        assertEquals(12.0, CoverShapes.KNOB_RADIUS, 0.0)
        assertEquals(0f, CoverShapes.knobRotation(CoverShapes.curtain))
        assertEquals(0f, CoverShapes.knobRotation(CoverShapes.slide))
        assertEquals(90f, CoverShapes.knobRotation(CoverShapes.of("shade", CoverMode.POSITION)))
        assertEquals(90f, CoverShapes.knobRotation(CoverShapes.awning))
        // "M-2.5 -3.5 L-6 0 L-2.5 3.5 M2.5 -3.5 L6 0 L2.5 3.5"
        assertEquals(listOf(-2.5, -3.5, -6.0, 0.0, -2.5, 3.5), CoverShapes.KNOB_CHEVRONS[0].toList())
        assertEquals(listOf(2.5, -3.5, 6.0, 0.0, 2.5, 3.5), CoverShapes.KNOB_CHEVRONS[1].toList())
    }

    @Test
    fun aLateFailureOnlyClearsItsOwnCoverRequest() {
        val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to 60))
        val c = s.view()!!.controlView
        val main = shadowOf(android.os.Looper.getMainLooper())
        fun tap(percent: Double) {
            touch(c, android.view.MotionEvent.ACTION_DOWN, rollerUnits(percent))
            touch(c, android.view.MotionEvent.ACTION_UP, rollerUnits(percent), 5)
            main.idle()
        }
        tap(30.0)
        tap(70.0)
        assertEquals(listOf(30, 70), calls.map { it.second!!.getInt("position") })
        replies.first()(false)
        main.idle()
        assertTrue("the older failure must leave the second request visible", "Requested 70%" in s.texts())
        replies.last()(false)
        main.idle()
        assertFalse("the current failure clears the request", "Requested 70%" in s.texts())
        assertTrue("Open · 60%" in s.texts())
    }

    @Test
    fun aTapSetsTheValueUnderIt() {
        val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to 60))
        val c = s.view()!!.controlView
        touch(c, android.view.MotionEvent.ACTION_DOWN, rollerUnits(25.0))
        touch(c, android.view.MotionEvent.ACTION_UP, rollerUnits(25.0), 5)
        assertEquals(25, calls.single().second!!.getInt("position"))
    }

    @Test
    fun anOpenCloseOnlyCoverOpensOnASwipePastHalfway() {
        val s = sheet(cover("closed", 3, "device_class" to "garage"))
        val c = s.view()!!.controlView
        // Closed (0): a swipe opens it; short of halfway, nothing is sent.
        touch(c, android.view.MotionEvent.ACTION_DOWN, rollerUnits(5.0))
        touch(c, android.view.MotionEvent.ACTION_MOVE, rollerUnits(30.0), 10)
        touch(c, android.view.MotionEvent.ACTION_UP, rollerUnits(30.0), 20)
        assertTrue(calls.isEmpty())
        touch(c, android.view.MotionEvent.ACTION_DOWN, rollerUnits(5.0), 100)
        touch(c, android.view.MotionEvent.ACTION_MOVE, rollerUnits(40.0), 110)
        touch(c, android.view.MotionEvent.ACTION_MOVE, rollerUnits(80.0), 120)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("past halfway: it says so", "Opens on release" in s.texts())
        touch(c, android.view.MotionEvent.ACTION_UP, rollerUnits(80.0), 130)
        assertEquals("cover.open_cover", calls.single().first)
    }

    private fun CoverControlView.drawn(): Double =
        (CoverControlView::class.java.getDeclaredField("drawnPosition").apply { isAccessible = true }.get(this) as PercentSpring).value

    /** A closed garage door in [version], swiped open, [ms] after the release. */
    private fun swipedOpen(version: String, ms: Long, then: () -> Unit = {}): CoverControlView {
        replies.clear()
        val c = sheet(cover("closed", 3, "device_class" to "garage"), ctx(version)).view()!!.controlView
        // idleFor jumps the clock at once, which is one frame. This runs every frame on the way.
        fun run(millis: Long) = repeat((millis / 16).toInt()) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
        }
        run(500)
        touch(c, android.view.MotionEvent.ACTION_DOWN, rollerUnits(5.0))
        touch(c, android.view.MotionEvent.ACTION_MOVE, rollerUnits(95.0), 10)
        run(900)
        touch(c, android.view.MotionEvent.ACTION_UP, rollerUnits(95.0), 910)
        assertEquals("the swipe sent its command", 1, replies.size)
        then()
        run(ms)
        return c
    }

    @Test
    fun aSwipedCoverWaitsForItsAnswerFrom202701() {
        val before = dev.glassworks.engine.vitro.cards.AnimatorScale.reader
        try {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = { 1f }
            // Real frames: unpaused, Robolectric's choreographer moves the clock itself and runs past the second.
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
            val old = swipedOpen("2026.12.4", 800).drawn()
            val new = swipedOpen("2027.1.0", 800).drawn()
            assertTrue("held where the swipe left it: $new, December's springs back: $old", new > 90 && old < 60)
            val late = swipedOpen("2027.1.0", 4000).drawn()
            assertTrue("without an answer it goes back: $late", late < 5)
            val failed = swipedOpen("2027.1.0", 800) { replies.single()(false) }.drawn()
            assertTrue("a failed command ends the wait: $failed", failed < 60)
            val answered = swipedOpen("2027.1.0", 800) { store.putLocal(cover("closed", 3, "device_class" to "garage", "changed" to 1)) }.drawn()
            assertTrue("so does a new state: $answered", answered < 60)
        } finally {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = before
            org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        }
    }

    @Test
    fun stopClearsTheRequest() {
        val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to 60))
        all(s).filterIsInstance<TextView>().single { it.text.toString() == "25%" }.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("Requested 25%" in s.texts())
        s.button("Stop cover").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("Requested 25%" in s.texts())
        assertEquals(listOf("cover.set_cover_position", "cover.stop_cover"), calls.map { it.first })
    }

    @Test
    fun aRequestStaysWhileTheCoverMovesAndGoesWhenItStopsElsewhere() {
        val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to 60))
        all(s).filterIsInstance<TextView>().single { it.text.toString() == "25%" }.performClick()
        store.putLocal(cover("closing", 15, "device_class" to "shade", "current_position" to 50))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("moving toward it", "Requested 25%" in s.texts())
        store.putLocal(cover("open", 15, "device_class" to "shade", "current_position" to 40))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("stopped short: the request is over", "Requested 25%" in s.texts())
    }

    @Test
    fun aFractionalFavoriteIsShownAndSentAsHas() {
        val entry = JSONObject().put("options", JSONObject().put("cover", JSONObject().put("favorite_positions", JSONArray(listOf(33.5, 50)))))
        val s = sheet(cover("open", 15, "current_position" to 33.5), ctx(entry = entry))
        val pill = all(s).filterIsInstance<TextView>().single { it.text.toString() == "33.5%" }
        pill.performClick()
        assertEquals(33.5, calls.single().second!!.getDouble("position"), 0.0)
        assertEquals(listOf(33.5, 50.0), s.view()!!.favoriteValues)
    }

    @Test
    fun aPositionThatIsntAFiniteNumberSettlesInsteadOfAnimatingForever() {
        // HA's JSON can't carry NaN, but a number attribute can be one: no position, and the drawing at rest.
        assertNull(CoverLogic.number(cover("open", 15, "current_position" to Double.NaN), "current_position"))
        assertNull(CoverLogic.number(cover("open", 15, "current_position" to Double.POSITIVE_INFINITY), "current_position"))
        val spring = PercentSpring()
        spring.jumpTo(40.0)
        assertFalse("no goal: the spring stays where it is, at rest", spring.moveTo(Double.NaN, 0.016))
        assertEquals(40.0, spring.value, 0.0)
        assertFalse(spring.jumpTo(Double.NaN))
        assertEquals(40.0, spring.value, 0.0)
        // A real goal after that still settles: within a few seconds of 16 ms steps, it says it's at rest.
        assertTrue((0 until 600).any { !spring.moveTo(70.0, 0.016) })
        assertEquals(70.0, spring.value, 0.0)
        // The sheet for such a cover: its frame loop ends.
        val s = sheet(cover("open", 15, "device_class" to "shade", "current_position" to Double.NaN))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        val looping = CoverControlView::class.java.getDeclaredField("looping").apply { isAccessible = true }
            .getBoolean(all(s).filterIsInstance<CoverControlView>().single())
        assertFalse("the cover's springs came to rest", looping)
    }

    @Test
    fun anEmptyListOfClosedTiltsClosesTheTiltToZero() {
        // `closed_tilt_positions: []`: no closed tilt of its own, so closing the slats asks for 0, as HA's `[0]` default.
        for (closed in listOf<Any>(emptyList<Double>(), JSONArray())) {
            val state = cover("open", 240, "current_tilt_position" to 30, "closed_tilt_positions" to closed)
            val requests = dev.glassworks.engine.vitro.cards.CoverRequests {}
            requests.commandSent(dev.glassworks.engine.vitro.cards.CoverCommand(CoverMode.TILT, "close"), state)
            assertEquals(dev.glassworks.engine.vitro.cards.CoverRequest(CoverMode.TILT, 0.0), requests.request)
        }
        calls.clear()
        val s = sheet(cover("open", 240, "current_tilt_position" to 30, "closed_tilt_positions" to emptyList<Double>()))
        s.button("Close cover tilt").performClick()
        assertEquals(listOf("cover.close_cover_tilt"), calls.map { it.first })
        assertFalse("the sheet stays open", s.isDismissed)
    }

    private companion object {
        const val ID = "cover.shade"
    }
}
