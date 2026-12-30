/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.AlarmModesSelect
import dev.glassworks.engine.vitro.cards.CameraViewport
import dev.glassworks.engine.vitro.cards.CoverActionButton
import dev.glassworks.engine.vitro.cards.CoverControlView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.LightModeButton
import dev.glassworks.engine.vitro.cards.MoreInfoCoverView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoStateHeader
import dev.glassworks.engine.vitro.cards.MoreInfoVacuumView
import dev.glassworks.engine.vitro.cards.RgbColorWheelView
import dev.glassworks.engine.vitro.cards.VacuumStatusView
import dev.glassworks.engine.vitro.cards.HaControlSwitchView
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * HA's `.controls { flex: 1 }` on the More Info sheet (#1012): on the Mirror's tall bottom sheet a dialog's controls
 * sit in the middle of what the state header and the rows under them leave, as HA centres them; on the S1's full
 * sheet and the tablet's centred dialog, which leave nothing, they stay right under the header.
 *
 * Every check measures the sheet at the frame's window size (the parity harness's frames.json) and compares the room
 * over the controls with the room under them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoTallSheetTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp: Float get() = activity.resources.displayMetrics.density

    private fun sheet(state: EntityState, vararg more: EntityState, version: String? = null): MoreInfoSheet {
        store.putLocal(state)
        more.forEach { store.putLocal(it) }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, haConfig = { org.json.JSONObject().put("version", version) },
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val sheet = MoreInfoSheet(ctx) {}.also { it.show(state.entityId) }
        // The window the frame gives the sheet.
        val dm = activity.resources.displayMetrics
        sheet.measure(
            MeasureSpec.makeMeasureSpec(dm.widthPixels, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dm.heightPixels, MeasureSpec.EXACTLY),
        )
        sheet.layout(0, 0, dm.widthPixels, dm.heightPixels)
        return sheet
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private inline fun <reified T : View> MoreInfoSheet.one(): T = all(this).filterIsInstance<T>().single { it.visibility == View.VISIBLE }
    private fun MoreInfoSheet.body(): LinearLayout = all(this).filterIsInstance<ScrollView>().single().getChildAt(0) as LinearLayout

    private fun MoreInfoSheet.resize(w: Int, h: Int) {
        measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    private fun MoreInfoSheet.tapHeading(): Boolean {
        val title = all(headerChromeView).filterIsInstance<android.widget.TextView>().single { it.text.toString() == "Ceiling" }
        return (title.parent as View).performClick()
    }

    @Test @Config(qualifiers = "w1200dp-h800dp-land-mdpi")
    fun theHeadingWidensTheDialogAcrossHistoryAndResizeAndRestoresItsWidth() {
        val light = EntityState("light.ceiling", "on", mapOf("friendly_name" to "Ceiling"))
        val dialog = sheet(light, version = "2026.12.0")
        assertEquals(580, dialog.surface.width)
        assertTrue(dialog.tapHeading())
        dialog.resize(1200, 800)
        assertEquals(1140, dialog.surface.width)
        assertEquals(30, dialog.surface.left)
        dialog.historyTabButton.performClick()
        assertTrue(dialog.isShowingHistory)
        dialog.resize(1000, 700)
        assertEquals(950, dialog.surface.width)
        assertTrue(dialog.tapHeading())
        dialog.resize(1000, 700)
        assertEquals(580, dialog.surface.width)
        dialog.tapHeading()
        dialog.show(light.entityId)
        dialog.resize(1000, 700)
        assertEquals(580, dialog.surface.width)
    }

    @Test @Config(qualifiers = "w480dp-h700dp-port-mdpi")
    fun theHeadingLeavesABottomSheetAlone() {
        val dialog = sheet(EntityState("light.ceiling", "on", mapOf("friendly_name" to "Ceiling")))
        assertTrue(!dialog.tapHeading())
        dialog.resize(480, 700)
        assertEquals(480, dialog.surface.width)
    }

    private fun resizedLight(width: Int, height: Int): MoreInfoSheet {
        val s = sheet(EntityState("light.ceiling", "on", mapOf(
            "friendly_name" to "Ceiling", "supported_color_modes" to listOf("brightness"), "brightness" to 153,
        )))
        val slider = s.one<VerticalSliderPillView>()
        s.resize(width, height)
        assertTrue(slider === s.one<VerticalSliderPillView>())
        return s
    }

    // Device pixels from GeckoView at 1.5×. A resize keeps the opening mode and the mounted light.
    private fun MoreInfoSheet.checkLightPositions(top: Int, bottom: Int, powerTop: Int) {
        val slider = one<VerticalSliderPillView>()
        val y = GeckoSnap.topIn(slider, this)
        val power = all(this).filterIsInstance<MdiIconView>().single { it.icon == "mdi:power" }.parent as View
        assertEquals(listOf(top, bottom, powerTop), listOf(y, y + slider.height, GeckoSnap.topIn(power, this)))
    }

    @Test @Config(qualifiers = "w480dp-h700dp-port-hdpi")
    fun aGrowingLightSheetRoundsTheHalfPixelAboveTheControls() {
        resizedLight(1620, 1080).checkLightPositions(388, 868, 904)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun aShrinkingLightDialogRoundsThe45vhBottomEdge() {
        resizedLight(720, 1050).checkLightPositions(343, 816, 852)
    }

    @Test @Config(qualifiers = "w480dp-h700dp-port-hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theTimestampRoundsItsBaselineDownThePageAtHalfAPixel() {
        val s = resizedLight(1620, 1080)
        val header = s.one<MoreInfoStateHeader>()
        val time = all(header).filterIsInstance<android.widget.TextView>().single { it.isClickable }
        // 43.2 px state and half the 33.6 px time row put the center at y=300.
        // Inter at 24 device px has 23 px ascent and 6 px descent, so the baseline is 308.5.
        assertEquals(309, GeckoSnap.topIn(time, s) + time.baseline)
    }

    @Test @Config(qualifiers = "w480dp-h700dp-port-hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun growingTheSheetKeepsTheSixtyPercentFillAtItsOwnPixel() {
        val s = resizedLight(1620, 1080)
        val slider = s.one<VerticalSliderPillView>()
        val bitmap = android.graphics.Bitmap.createBitmap(slider.width, slider.height, android.graphics.Bitmap.Config.ARGB_8888)
        slider.draw(android.graphics.Canvas(bitmap))
        // Sample 50 device pixels off center, clear of the handle. HA's first solid row stays at 559.
        val x = slider.width / 2 + 50
        val firstSolid = (0 until bitmap.height).first { android.graphics.Color.alpha(bitmap.getPixel(x, it)) == 255 }
        assertEquals(559, GeckoSnap.topIn(slider, s) + firstSolid)
    }

    private fun MoreInfoSheet.leftOf(view: View): Int =
        android.graphics.Rect().also { offsetDescendantRectToMyCoords(view, it) }.left

    private fun MoreInfoSheet.checkLightEdges(track: IntRange, handle: IntRange) {
        val slider = one<VerticalSliderPillView>()
        val x = leftOf(slider)
        val bitmap = android.graphics.Bitmap.createBitmap(slider.width, slider.height, android.graphics.Bitmap.Config.ARGB_8888)
        slider.draw(android.graphics.Canvas(bitmap))
        // Sample a middle row of the white handle inside the amber fill.
        fun white(i: Int, j: Int) = android.graphics.Color.blue(bitmap.getPixel(i, j)) > 127
        val center = slider.width / 2
        val y = (slider.height - 1 downTo 0).first { white(center, it) } - 2
        val start = (0 until center).first { white(it, y) }
        val end = (slider.width - 1 downTo center).first { white(it, y) }
        assertEquals(listOf(track, handle), listOf(x until x + slider.width, x + start..x + end))
    }

    @Test @Config(qualifiers = "w480dp-h700dp-port-hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun lightEdgesInTheGrownSheetSnapIndependently() {
        val sheet = resizedLight(1620, 1080)
        sheet.checkLightEdges(713..907, 761..858)
        sheet.resize(1619, 1080)
        sheet.checkLightEdges(712..906, 761..857)
        sheet.resize(1620, 1080)
        sheet.checkLightEdges(713..907, 761..858)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun lightEdgesInTheShrunkenDialogSnapIndependently() {
        resizedLight(720, 1050).checkLightEdges(263..457, 311..408)
    }

    @Test @Config(qualifiers = "w480dp-h700dp-port-xhdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun lightEdgesStayCenteredAtDoubleDensity() {
        resizedLight(2160, 1440).checkLightEdges(950..1209, 1015..1144)
    }

    @Test @Config(qualifiers = "w480dp-h700dp-port-hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun lightTimestampCentersItsOwnBoxAfterResize() {
        val sheet = resizedLight(1620, 1080)
        val header = sheet.one<MoreInfoStateHeader>()
        val time = all(header).filterIsInstance<android.widget.TextView>().single { it.isClickable }
        time.text = "25 minutes ago"
        sheet.resize(1620, 1080)
        // The 168.625 device px text box begins at 725.675 in the GeckoView capture.
        assertEquals(169, time.width)
        assertEquals(726, sheet.leftOf(time))
        sheet.resize(720, 1050)
        assertEquals(276, sheet.leftOf(time))
    }

    private fun MoreInfoSheet.checkCrispHandle(firstRow: Int) {
        val slider = one<VerticalSliderPillView>()
        val bitmap = android.graphics.Bitmap.createBitmap(slider.width, slider.height, android.graphics.Bitmap.Config.ARGB_8888)
        slider.draw(android.graphics.Canvas(bitmap))
        // At the center, GeckoView paints exactly six white rows surrounded by solid amber.
        val y = firstRow - GeckoSnap.topIn(slider, this)
        val blue = (-1..6).map { android.graphics.Color.blue(bitmap.getPixel(slider.width / 2, y + it)) }
        assertEquals(listOf(7, 255, 255, 255, 255, 255, 255, 7), blue)
    }

    @Test @Config(qualifiers = "w480dp-h700dp-port-hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theLightHandleStaysCrispInTheGrownSheet() {
        resizedLight(1620, 1080).checkCrispHandle(584)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theLightHandleStaysCrispInTheShrunkenDialog() {
        resizedLight(720, 1050).checkCrispHandle(536)
    }

    @Test @Config(qualifiers = "w480dp-h700dp-port-hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aTallAfterTimeViewKeepsTheTimestampCenteredInItsRow() {
        val sheet = resizedLight(1620, 1080)
        val header = sheet.one<MoreInfoStateHeader>()
        val time = all(header).filterIsInstance<android.widget.TextView>().single { it.isClickable }
        val slot = android.widget.Space(activity).apply { minimumHeight = 81 }
        header.setAfterTime(slot)
        sheet.resize(1620, 1080)
        assertEquals(81, slot.height)
        // State 64.8 px, row center 40.5 px, Inter baseline 8.5 px below center. Snap 113.8 once.
        assertEquals(114, GeckoSnap.topIn(time, header) + time.baseline)
    }

    private fun setDecorSize(width: Int, height: Int) {
        val decor = activity.window.decorView
        decor.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        decor.layout(0, 0, width, height)
    }

    private fun splitCamera(width: Int, height: Int): MoreInfoSheet {
        setDecorSize(width, height)
        return sheet(EntityState("camera.porch", "streaming", mapOf("supported_features" to 2)))
    }

    @Test @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    fun aLightFitsASmallerFirstMeasureWithoutASecondPass() {
        setDecorSize(1280, 800)
        val s = sheet(EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("brightness"))))
        // ha-adaptive-dialog keeps the open-time dialog. Its small-window CSS fills the available area.
        assertEquals(400, s.surface.width)
        assertEquals(0, s.surface.left)
        assertEquals(0, s.surface.top)
        assertEquals(800, s.surface.height)
        assertEquals(4, s.headerChromeView.paddingLeft)
    }

    @Test @Config(qualifiers = "w400dp-h480dp-port-mdpi")
    fun aSmallerFirstMeasureDoesNotCancelTheLightSheetEntrance() {
        setDecorSize(600, 800)
        val s = sheet(EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("brightness"))))
        assertEquals(4, s.headerChromeView.paddingLeft)
        assertTrue(s.surface.translationY > 0f)
        assertNotNull((s.surface as dev.glassworks.engine.vitro.cards.DialogSurface).handleBounds())
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun firstDisplayMeasureKeepsTheCameraDialogInsideTheSplitWindow() {
        val s = splitCamera(1000, 700)
        val frame = all(s).single { it is CameraViewport }
        assertEquals(950, frame.width)
        s.resize(1000, 700)
        assertEquals(950, frame.width)
        assertEquals(25, s.surface.left)
    }

    @Test @Config(qualifiers = "w1000dp-h700dp-land-mdpi")
    fun aSmallerFirstMeasureFitsTheCameraWithoutASecondPass() {
        // The decor still has the old size. The host only ever offers the new 1000 x 700.
        val s = splitCamera(1280, 800)
        val frame = all(s).single { it is CameraViewport }
        assertEquals(950, frame.width)
        assertEquals(25, s.surface.left)
        assertTrue(s.surface.right <= s.width && s.surface.bottom <= s.height)
    }

    @Test @Config(qualifiers = "w1280dp-h600dp-land-mdpi")
    fun aShorterFirstCameraMeasureCapsHeightEvenWhenWidthIsLarger() {
        val s = splitCamera(1000, 800)
        val frame = all(s).single { it is CameraViewport }
        assertEquals(452, frame.height) // 600 minus 80 margin and 68 header.
        // 452 x 16/9 = 803.56 px, centered: HA's dialog spans 98.22..901.78 in 1000 (238.22..1041.78 in 1280), so 804
        // pixels once Chrome snaps its edges (#2880). The height cap above stays.
        assertEquals(804, frame.width)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun firstDisplayMeasureDoesNotCancelTheCameraSheetEntrance() {
        val s = splitCamera(600, 480)
        assertTrue("still entering after the full-display measure", s.surface.translationY > 0f)
        s.resize(600, 480)
        assertTrue("the window itself never changed", s.surface.translationY > 0f)
        assertEquals(600, s.surface.width)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun controlsFollowTheRealWindowAfterAnInitialDisplayMeasure() {
        val decor = activity.window.decorView
        decor.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        decor.layout(0, 0, 600, 480)
        // The decor knows the window. The first measure still offers the entire 1280 x 800 display.
        val s = sheet(EntityState("light.ceiling", "on", mapOf("supported_color_modes" to listOf("brightness"))))
        val slider = s.one<VerticalSliderPillView>()
        assertEquals(320, slider.height)
        s.resize(600, 480)
        assertEquals(216, slider.height)
        val params = slider.layoutParams
        repeat(2) {
            s.requestLayout()
            s.resize(600, 480)
            assertTrue(slider === s.one<VerticalSliderPillView>())
            assertTrue(params === slider.layoutParams)
            assertEquals(216, slider.height)
        }
        s.resize(0, 0)
        assertEquals("a transient zero measure leaves the last valid height intact", 216, slider.layoutParams.height)
        s.resize(640, 600)
        assertEquals(270, slider.height)
    }

    @Test @Config(qualifiers = "w300dp-h800dp-port-mdpi")
    fun lightColorWheelFitsThePaddedWidthAtOpenAndOnResize() {
        val s = sheet(EntityState("light.ceiling", "on", mapOf(
            "supported_color_modes" to listOf("hs"), "color_mode" to "hs", "brightness" to 180,
        )))
        all(s).filterIsInstance<LightModeButton>().single { it.contentDescription.toString().startsWith("Color") }.performClick()
        val wheel = s.one<RgbColorWheelView>()
        fun check(w: Int, h: Int, diameter: Int, row: Int) {
            s.resize(w, h)
            val rect = android.graphics.Rect()
            wheel.getDrawingRect(rect)
            s.offsetDescendantRectToMyCoords(wheel, rect)
            assertEquals(diameter, rect.width())
            assertEquals(row, rect.height())
            assertEquals((w - diameter) / 2, rect.left)
            assertTrue(rect.left >= 24 && rect.right <= w - 24)
        }
        check(300, 800, 252, 320)
        check(480, 800, 320, 320)
        check(240, 600, 192, 270)
    }

    @Test @Config(qualifiers = "w1000dp-h700dp-land-mdpi")
    fun aLightOpenedAsADialogKeepsItsModeButFollowsCssViewportLimits() {
        val s = sheet(EntityState("light.ceiling", "on", mapOf(
            "friendly_name" to "Ceiling", "supported_color_modes" to listOf("hs"), "brightness" to 180,
        )))
        val panel = s.surface as dev.glassworks.engine.vitro.cards.DialogSurface
        val slider = s.one<VerticalSliderPillView>()
        // ha-adaptive-dialog keeps its opening mode. ha-dialog clamps to 95vw or fills a short window.
        fun check(w: Int, h: Int, panelWidth: Int, top: Int, sliderHeight: Int) {
            s.resize(w, h)
            assertEquals("panel width at ${w}x$h", panelWidth, panel.width)
            assertEquals((w - panel.width) / 2, panel.left)
            assertEquals(top, panel.top)
            if (top == 0) assertEquals(h, panel.height)
            assertTrue(panel.handleBounds() == null)
            assertEquals(if (w >= 450 && h >= 500) 8 else 4, s.headerChromeView.paddingLeft)
            assertTrue("both header buttons stay on screen", panel.left >= 0 && panel.right <= w)
            assertTrue("keep the mounted control", slider === s.one<VerticalSliderPillView>())
            assertEquals("45vh of the resized window", sliderHeight, slider.height)
        }
        check(1000, 700, 580, 40, 315)
        check(480, 700, 456, 40, 315)
        check(870, 700, 580, 40, 315)
        check(1000, 501, 580, 40, 225)
        check(1000, 500, 1000, 0, 225)
        check(450, 700, 450, 0, 315)
        check(1000, 480, 1000, 0, 216)
        check(1000, 700, 580, 40, 315)
    }

    @Test @Config(qualifiers = "w480dp-h800dp-port-mdpi")
    fun aLightOpenedAsASheetStaysASheetWhenTheWindowGrows() {
        val s = sheet(EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("brightness"))))
        val panel = s.surface as dev.glassworks.engine.vitro.cards.DialogSurface
        s.resize(1080, 720)
        assertEquals(1080, panel.width)
        assertEquals(48, panel.top)
        assertEquals(720, panel.bottom)
        assertNotNull(panel.handleBounds())
    }

    @Test @Config(qualifiers = "w480dp-h800dp-port-mdpi")
    fun aCompactResizeRefitsTheLegacyCoverAt45vhWithoutChangingSheetMode() {
        val s = sheet(EntityState("cover.office", "open", mapOf("current_position" to 35)), version = "2026.11.1")
        fun check(w: Int, h: Int, height: Int) {
            s.resize(w, h)
            val panel = s.surface as dev.glassworks.engine.vitro.cards.DialogSurface
            assertEquals(w, panel.width)
            assertEquals(48, panel.top)
            assertNotNull(panel.handleBounds())
            val pill = s.one<dev.glassworks.engine.vitro.cards.VerticalCoverSliderView>()
            assertEquals(130, pill.width)
            assertEquals(height, pill.height)
            val modes = s.one<dev.glassworks.engine.vitro.cards.HaIconToggleGroup<*>>()
            assertEquals(24, modes.top - (pill.parent as View).bottom)
        }
        check(480, 800, 320)
        check(900, 480, 216)
        check(480, 800, 320)
    }

    @Test @Config(qualifiers = "w1000dp-h700dp-land-mdpi")
    fun resizingTheWindowRefitsTheMountedCoverAndItsButtons() {
        val s = sheet(EntityState("cover.shade", "open", mapOf(
            "supported_features" to 15, "current_position" to 50, "device_class" to "shade",
        )))
        val control = s.one<CoverControlView>()
        val buttons = all(s).filterIsInstance<CoverActionButton>().first().parent as View
        fun check(w: Int, h: Int, size: Int, row: Int) {
            s.resize(w, h)
            assertEquals(size, control.drawingSize)
            assertEquals(size, control.height - 2 * control.inset)
            assertEquals(row, buttons.width)
        }
        check(1000, 700, 300, 360)
        check(360, 480, 216, 312)
        check(300, 800, 252, 252)
        check(1000, 700, 300, 360)
    }

    @Test @Config(qualifiers = "w1000dp-h700dp-land-mdpi")
    fun controlsUsing45vhFollowTheWindowEvenWithinTheSameLayout() {
        val alarm = sheet(EntityState("alarm_control_panel.home", "disarmed", mapOf("supported_features" to 1)))
        val lock = sheet(EntityState("lock.front", "locked", emptyMap()))
        val toggle = sheet(EntityState("switch.fan", "on", emptyMap()))
        val fan = sheet(EntityState("fan.office", "on", mapOf(
            "supported_features" to 1, "percentage_step" to 1, "percentage" to 40,
        )))
        for ((h, expected) in listOf(700 to 315, 600 to 270, 480 to 216, 800 to 320)) {
            for (s in listOf(alarm, lock, toggle, fan)) s.resize(1000, h)
            assertEquals(expected, alarm.one<AlarmModesSelect>().height)
            assertEquals(expected, lock.one<HaControlSwitchView>().height)
            assertEquals(expected, toggle.one<HaControlSwitchView>().height)
            assertEquals(expected, fan.one<VerticalSliderPillView>().height)
        }
    }

    /** [v]'s top in [ancestor]'s coordinates. */
    private fun topIn(v: View, ancestor: View): Int {
        var y = 0
        var at: View = v
        while (at !== ancestor) {
            y += at.top
            at = at.parent as View
        }
        return y
    }

    /** The room over and under [top]..[bottom] (body coordinates) within [from]..[to]. */
    private fun room(from: Int, top: Int, bottom: Int, to: Int) = (top - from) to (to - bottom)

    private fun alarmRoom(): Pair<Int, Int> {
        val s = sheet(EntityState("alarm_control_panel.house", "disarmed", mapOf(
            "supported_features" to 3, "code_format" to "number", "code_arm_required" to true, "friendly_name" to "House alarm",
        )))
        val body = s.body()
        val header = s.one<MoreInfoStateHeader>()
        val select = s.one<AlarmModesSelect>()
        // `.controls:not(:last-child)`: 24 px under the select, then the empty Disarm row (0 tall), then `.content`'s 24.
        return room(header.bottom, select.top, select.bottom + Math.round(24 * dp), body.height - body.paddingBottom)
    }

    @Test
    @Config(qualifiers = MIRROR)
    fun theAlarmsModesAreCentredOnTheMirror() {
        val (over, under) = alarmRoom()
        assertTrue("the Mirror's sheet leaves room around the select ($over px over it)", over > 100 * dp)
        assertEquals("as much room over the select as under it", over.toFloat(), under.toFloat(), 1f)
    }

    @Test
    @Config(qualifiers = S1)
    fun theAlarmsModesStayUnderTheHeaderOnTheS1() {
        assertEquals("the S1's sheet is full: the select right under the header", 0, alarmRoom().first)
    }

    @Test
    @Config(qualifiers = TABLET)
    fun theAlarmsModesStayUnderTheHeaderInTheTabletsDialog() {
        val (over, under) = alarmRoom()
        assertEquals(0, over)
        assertEquals("the centred dialog is as tall as its content", 0, under)
    }

    private fun vacuum(state: String, fanSpeed: Boolean): MoreInfoSheet {
        // more-info-vacuum-cleaning / -docked: start, pause, stop, return home, locate, state and status.
        val features = 12444 or (if (fanSpeed) 32 else 0)
        val attrs = mutableMapOf<String, Any?>("supported_features" to features, "status" to "Cleaning the kitchen", "friendly_name" to "Robot")
        if (fanSpeed) attrs += mapOf("fan_speed" to "standard", "fan_speed_list" to listOf("quiet", "standard", "max"))
        return sheet(EntityState("vacuum.robot", state, attrs))
    }

    /** The robot and its buttons (`.buttons`' 12 px under them) in what the header and the fan speed leave. */
    private fun vacuumRoom(s: MoreInfoSheet, fanSpeed: Boolean): Pair<Int, Int> {
        val view = s.one<MoreInfoVacuumView>()
        val header = s.one<MoreInfoStateHeader>()
        val robot = s.one<VacuumStatusView>()
        val buttons = robot.let { view.getChildAt(view.indexOfChild(it) + 1) }
        // `.controls:not(:last-child)`: 24 px between the controls and the fan speed under them.
        val end = if (fanSpeed) {
            val menu = s.one<HaControlSelectMenu>()
            topIn(menu, view) - Math.round(24 * dp)
        } else {
            view.height
        }
        assertEquals("the buttons move with the robot", Math.round(24 * dp), buttons.top - robot.bottom)
        return room(header.bottom, robot.top, buttons.bottom + Math.round(12 * dp), end)
    }

    @Test
    @Config(qualifiers = MIRROR)
    fun theVacuumsRobotAndButtonsAreCentredOnTheMirror() {
        val (over, under) = vacuumRoom(vacuum("cleaning", fanSpeed = false), fanSpeed = false)
        assertTrue("room over the robot ($over px)", over > 100 * dp)
        assertEquals("Gecko rounds the controls' top to the nearest pixel", (over + under + 1) / 2, over)
    }

    @Test
    @Config(qualifiers = MIRROR)
    fun theVacuumSplitsAnEvenNumberOfPixelsEqually() {
        val s = vacuum("cleaning", fanSpeed = false)
        // One device pixel shorter than the Mirror, so neither gap needs the extra pixel.
        s.measure(MeasureSpec.makeMeasureSpec(s.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(s.height - 1, MeasureSpec.EXACTLY))
        s.layout(0, 0, s.measuredWidth, s.measuredHeight)
        val (over, under) = vacuumRoom(s, fanSpeed = false)
        assertEquals(over, under)
    }

    @Test
    @Config(qualifiers = MIRROR)
    fun theVacuumsFanSpeedEndsTheMirrorsSheet() {
        val s = vacuum("docked", fanSpeed = true)
        val (over, under) = vacuumRoom(s, fanSpeed = true)
        assertTrue("room over the robot ($over px)", over > 100 * dp)
        assertEquals("Gecko rounds the controls' top to the nearest pixel", (over + under + 1) / 2, over)
        // The fan speed at the bottom of `.content`, as HA's 'Fan speed' sits at the sheet's foot.
        val body = s.body()
        val menu = s.one<HaControlSelectMenu>()
        val container = menu.parent.parent as View
        assertEquals(body.height - body.paddingBottom, topIn(container, body) + container.height)
    }

    @Test
    @Config(qualifiers = S1)
    fun theVacuumsRobotStaysUnderTheHeaderOnTheS1() {
        assertEquals(0, vacuumRoom(vacuum("docked", fanSpeed = true), fanSpeed = true).first)
    }

    @Test
    @Config(qualifiers = TABLET)
    fun theVacuumsRobotStaysUnderTheHeaderInTheTabletsDialog() {
        assertEquals(0, vacuumRoom(vacuum("docked", fanSpeed = true), fanSpeed = true).first)
    }

    /** [v] is visible all the way up to [root] and has a size: it is drawn. */
    private fun drawnIn(v: View, root: View): Boolean {
        var at: View = v
        while (true) {
            if (at.visibility != View.VISIBLE) return false
            if (at === root) return v.width > 0 && v.height > 0
            at = at.parent as? View ?: return false
        }
    }

    /**
     * The room over and under the 2026.12 cover's `.controls`, once they're shown to hold what HA's do: the cover's
     * drawing and its Open, Stop and Close, each drawn.
     */
    private fun coverRoom(): Pair<Int, Int> {
        val s = sheet(EntityState("cover.shade", "open", mapOf(
            "supported_features" to 15, "current_position" to 100, "device_class" to "shade", "friendly_name" to "Shade",
        )))
        val view = s.one<MoreInfoCoverView>()
        val header = s.one<MoreInfoStateHeader>()
        val drawing = all(view).filterIsInstance<CoverControlView>().singleOrNull()
        assertNotNull("the cover's drawing is in the dialog", drawing)
        // `.controls`: the dialog's child that holds the drawing.
        var controls: View = drawing!!
        while (controls.parent !== view) controls = controls.parent as View
        assertTrue("the cover's drawing is drawn in .controls (${drawing.width}×${drawing.height})", drawnIn(drawing, view))
        val buttons = all(controls).filterIsInstance<CoverActionButton>().filter { drawnIn(it, view) }
        assertEquals("Open, Stop and Close are drawn in .controls", 3, buttons.size)
        return room(header.bottom, controls.top, controls.bottom, view.height)
    }

    @Test
    @Config(qualifiers = MIRROR)
    fun aCoversControlsAreCentredOnTheMirror() {
        val (over, under) = coverRoom()
        assertTrue("room over the cover's controls ($over px)", over > 50 * dp)
        assertEquals(over.toFloat(), under.toFloat(), 1f)
    }

    /**
     * HA's `.controls` grows in any bottom sheet with room to spare (`full-height` is the domain's, not the window's), so
     * the HA dialogs Vitro ports keep their gaps on a compact panel too. The S1's sheet has none to spare: they stay put.
     */
    @Test
    @Config(qualifiers = S1)
    fun aCoverAndAVacuumWithoutFanSpeedStayUnderTheHeaderOnTheS1() {
        assertEquals("the cover's controls", 0, coverRoom().first)
        assertEquals("the robot", 0, vacuumRoom(vacuum("cleaning", fanSpeed = false), fanSpeed = false).first)
    }

    /** The switch sits between the state header and the bottom of the content. */
    private fun switchRoom(): Pair<Int, Int> {
        val s = sheet(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        val body = s.body()
        val pill = s.one<HaControlSwitchView>()
        val header = s.one<MoreInfoStateHeader>()
        val top = topIn(pill, body)
        return room(topIn(header, body) + header.height, top, top + pill.height, body.height - body.paddingBottom)
    }

    @Test
    @Config(qualifiers = MIRROR)
    fun aSwitchsToggleIsCentredOnTheMirror() {
        val (over, under) = switchRoom()
        assertTrue("room over the toggle ($over px)", over > 100 * dp)
        assertEquals(over.toFloat(), under.toFloat(), 1f)
    }

    @Test
    @Config(qualifiers = S1)
    fun aSwitchsToggleSharesTheSmallGapOnTheS1() {
        // 432 px sheet less 68 header, 48 padding, 96.8 state header and 216 switch leaves 3.2 CSS px.
        val (over, under) = switchRoom()
        assertEquals(1.6f * dp, over.toFloat(), 1f)
        assertEquals(1.6f * dp, under.toFloat(), 1f)
    }

    @Test
    @Config(qualifiers = MIRROR)
    fun tallPortraitSheetHeaderUsesEightPxSidePadding() {
        val s = sheet(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        val want = Math.round(8f * dp)
        assertEquals("ha-dialog-header uses 8 px sides at >=450x500", want, s.headerChromeView.paddingLeft)
        assertEquals(want, s.headerChromeView.paddingRight)
    }

    @Test
    @Config(qualifiers = S1)
    fun compactLandscapeSheetHeaderUsesFourPxSidePadding() {
        val s = sheet(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        val want = Math.round(4f * dp)
        assertEquals("ha-dialog-header uses 4 px sides under 500 px height", want, s.headerChromeView.paddingLeft)
        assertEquals(want, s.headerChromeView.paddingRight)
    }

    @Test
    @Config(qualifiers = "w960dp-h456dp-land-hdpi")
    fun compactLightLockAndToggleHeightsUseFullViewportWhenStatusBarShrinksConfigHeight() {
        val metrics = activity.resources.displayMetrics
        val oldHeight = metrics.heightPixels
        try {
            metrics.heightPixels = 720 // 480 CSS px at 1.5x, while screenHeightDp is 456
            val want = 324 // 480 * 0.45 * 1.5
            val light = sheet(EntityState("light.ceiling", "on", mapOf(
                "friendly_name" to "Ceiling", "supported_color_modes" to listOf("hs"), "brightness" to 180,
            )))
            assertEquals("light slider uses 45vh of full display", want, light.one<VerticalSliderPillView>().height)
            val lock = sheet(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front")))
            assertEquals("lock toggle uses 45vh of full display", want, lock.one<HaControlSwitchView>().height)
            val sw = sheet(EntityState("switch.outlet", "on", mapOf("friendly_name" to "Outlet")))
            assertEquals("switch toggle uses 45vh of full display", want, sw.one<HaControlSwitchView>().height)
        } finally {
            metrics.heightPixels = oldHeight
        }
    }

    @Test
    @Config(qualifiers = TABLET)
    fun wideHeaderAndAlarmUseWindowViewportNotDisplayMetrics() {
        // Multi-window / non-fullscreen frame: displayMetrics is 1280x800 dp, while the actual window is 600x480 dp.
        val winW = Math.round(600f * dp)
        val winH = Math.round(480f * dp)
        activity.window.decorView.measure(
            MeasureSpec.makeMeasureSpec(winW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(winH, MeasureSpec.EXACTLY),
        )
        activity.window.decorView.layout(0, 0, winW, winH)
        val s = sheet(EntityState("alarm_control_panel.home", "disarmed", mapOf(
            "friendly_name" to "Home",
            "supported_features" to 1, // 2 modes -> n*80 = 160 < 200, so 45vh of 480 dp = 216 dp (not clamped)
        )))
        // 600x480 dp is <= 870 wide and < 500 tall: bottom sheet (not centered dialog) and 4 px header side padding.
        assertEquals("ha-dialog-header uses window height (480 < 500 -> 4 px), not displayMetrics (800)",
            Math.round(4f * dp), s.headerChromeView.paddingLeft)
        // Alarm 45vh of 480 dp window = 216 dp (clamped to [200, 320]), not 320 dp from 800 dp displayMetrics.
        val select = s.one<dev.glassworks.engine.vitro.cards.AlarmModesSelect>()
        assertEquals("45vh alarm control uses window height (480 dp -> 216 dp)",
            Math.round(216f * dp), select.layoutParams.height)
    }

    @Test
    @Config(qualifiers = MIRROR)
    fun dialogSurfaceHandleBoundsMatchesDispatchedBounds() {
        val s = sheet(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        val surface = s.surface as dev.glassworks.engine.vitro.cards.DialogSurface
        val expected = surface.handleBounds()!!
        val w = Math.round(40f * dp)
        assertEquals((surface.width - w) / 2, expected.left)
        assertEquals(Math.round(6f * dp), expected.top)
        assertEquals(expected.left + w, expected.right)
        assertEquals(expected.top + Math.round(4f * dp), expected.bottom)
        val bmp = android.graphics.Bitmap.createBitmap(surface.width.coerceAtLeast(1), surface.height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
        surface.draw(android.graphics.Canvas(bmp))
        assertEquals(expected, surface.handle!!.bounds)
    }

    private companion object {
        // tools/vitro-parity's frames.json.
        const val MIRROR = "w720dp-h1280dp-port-hdpi"
        const val S1 = "w960dp-h480dp-land-hdpi"
        const val TABLET = "w1280dp-h800dp-land-xhdpi"
    }
}
