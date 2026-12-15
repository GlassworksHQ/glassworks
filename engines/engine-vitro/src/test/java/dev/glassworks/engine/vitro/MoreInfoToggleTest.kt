/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.FanSpeedSelect
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaControlButton
import dev.glassworks.engine.vitro.cards.HaControlSwitchView
import dev.glassworks.engine.vitro.cards.HaStateControlToggle
import dev.glassworks.engine.vitro.cards.MoreInfoHost
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoStateHeader
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoToggleTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val services = ArrayList<String>()

    @After fun tearDown() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> services += "$domain.$service ${data?.toString()}" }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private val web = mutableListOf<String>()
    private lateinit var sheet: MoreInfoSheet
    private lateinit var id: String

    private fun update(state: String, vararg attrs: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Study") + attrs))
        ShadowLooper.idleMainLooper()
    }

    private fun open(domain: String, state: String, vararg attrs: Pair<String, Any?>) {
        id = "$domain.study"
        update(state, *attrs)
        sheet = MoreInfoSheet(ctx()) {}
        sheet.inFrontend = { entity, view, why -> web += "$entity/$view/$why" }
        activity.setContentView(sheet)
        sheet.show(id)
        ShadowLooper.idleMainLooper()
    }

    private inline fun <reified T : View> visible() = all(sheet).filterIsInstance<T>().filter { it.isShown }
    private fun toggle() = visible<HaControlSwitchView>().single()
    private fun buttons() = visible<HaControlButton>()
    private fun more() = visible<TextView>().singleOrNull { it.text.toString() == "More controls" }

    private fun layoutFan(commands: Boolean) {
        open("fan", "on", "supported_features" to 48, "assumed_state" to commands)
        layoutDialog()
    }

    private fun layoutDialog() {
        val dm = activity.resources.displayMetrics
        sheet.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        sheet.layout(0, 0, dm.widthPixels, dm.heightPixels)
    }

    private fun box(view: View) = Rect(0, 0, view.width, view.height).also {
        (sheet.surface as ViewGroup).offsetDescendantRectToMyCoords(view, it)
    }

    @Test @Config(qualifiers = "w1080dp-h900dp-land-hdpi")
    fun fanAndOnOffLightLetTheToggleCenterItsTrackAcrossTheFullRow() {
        fun checkRow(domain: String) {
            layoutDialog()
            val control = visible<HaStateControlToggle>().single()
            val row = control.parent as View
            assertTrue(domain, row.width > toggle().width)
            assertEquals(domain, box(row), box(control))
            assertEquals(domain, 195, toggle().width)
            assertEquals(domain, 338, box(toggle()).left)
        }
        open("fan", "on", "supported_features" to 48)
        checkRow("fan")
        open("light", "on", "supported_color_modes" to listOf("onoff"))
        checkRow("light")
    }

    // GeckoView at 1.5× (#2228), relative to the 870 px wide dialog.
    @Test @Config(qualifiers = "w1080dp-h900dp-land-hdpi")
    fun fanToggleTrackRoundsTheHalfPixelToTheRight() {
        layoutFan(false)
        assertEquals(Rect(338, 283, 533, 763), box(toggle()))
    }

    @Test @Config(qualifiers = "w1080dp-h900dp-land-hdpi")
    fun fanToggleIconSnapsIndependentlyOfTheTrack() {
        layoutFan(false)
        assertEquals(390, box(toggle().icon).top)
        assertEquals(417, box(toggle().icon).left)
        update("off", "supported_features" to 48)
        layoutDialog()
        assertEquals(Rect(417, 621, 453, 657), box(toggle().icon))
    }

    @Test @Config(qualifiers = "w1080dp-h900dp-land-hdpi")
    fun fanCommandsGiveTheUpperButtonTheOddPixel() {
        layoutFan(true)
        val (on, off) = buttons()
        assertEquals(227, on.height)
        assertEquals(Rect(347, 292, 524, 519), box(on))
        assertEquals(Rect(347, 528, 524, 754), box(off))
        assertEquals(Rect(417, 387, 453, 423), box(on.getChildAt(0)))
        assertEquals(Rect(417, 623, 453, 659), box(off.getChildAt(0)))
    }

    @Test @Config(qualifiers = "w1080dp-h900dp-land-hdpi")
    fun fanCommandEdgesRespondButTheGapAndMarginsDoNot() {
        layoutFan(true)
        val control = visible<HaStateControlToggle>().single()
        val bounds = box(control)
        fun tap(x: Int, y: Int) {
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 0, action, x - bounds.left + 0.5f, y - bounds.top + 0.5f, 0)
                control.dispatchTouchEvent(event)
                event.recycle()
            }
            ShadowLooper.idleMainLooper()
        }
        tap(346, 400)
        tap(435, 519)
        tap(435, 527)
        tap(524, 630)
        assertTrue(services.isEmpty())
        tap(435, 518)
        tap(435, 528)
        assertEquals(listOf("fan.turn_on", "fan.turn_off"), services.map { it.substringBefore(' ') })
    }

    @Test @Config(qualifiers = "w1080dp-h900dp-land-mdpi")
    fun fanCommandsAtOneX() = checkEvenColumn(1)

    @Test @Config(qualifiers = "w1080dp-h900dp-land-xhdpi")
    fun fanCommandsAtTwoX() = checkEvenColumn(2)

    private fun checkEvenColumn(scale: Int) {
        layoutFan(true)
        val (on, off) = buttons()
        assertEquals(231 * scale, box(on).left)
        assertEquals(118 * scale, on.width)
        assertEquals(151 * scale, on.height)
        assertEquals(on.height, off.height)
        assertEquals(6 * scale, box(off).top - box(on).bottom)
        assertEquals(if (scale == 1) 64 else 127, on.getChildAt(0).top)
        update("on", "supported_features" to 48)
        layoutDialog()
        assertEquals(225 * scale, box(toggle()).left)
        assertEquals(130 * scale, toggle().width)
        assertEquals(320 * scale, toggle().height)
    }

    @Test fun aMissingMeasurementCannotStandInForAnEmptyToggleList() {
        open("switch", "off")
        for (domain in listOf("light", "fan", "switch", "input_boolean", "siren", "group")) {
            val failure = runCatching {
                ParityViews.checkToggleButtons("$domain.sample", JSONObject(), sheet.surface)
            }.exceptionOrNull()
            assertTrue("$domain needs a measured list", failure?.message?.contains("toggleButtons") == true)
        }
        ParityViews.checkToggleButtons("vacuum.sample", JSONObject(), sheet.surface)
    }

    @Test fun anExplicitEmptyListRejectsAnUnexpectedPair() {
        open("switch", "unknown")
        sheet.surface.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        sheet.surface.layout(0, 0, 600, 800)
        val slot = JSONObject("""{"toggleButtons":[]}""")
        val failure = runCatching { ParityViews.checkToggleButtons(id, slot, sheet.surface) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), failure?.message?.contains("Turn on") == true)
        update("off")
        ParityViews.checkToggleButtons(id, slot, sheet.surface)
    }

    @Test fun dimmableLightsKeepTheirBrightnessSliderForUnknownAndAssumedStates() {
        val modes = "supported_color_modes" to listOf("brightness")
        open("light", "unknown", modes)
        assertSpeedOrBrightness<VerticalSliderPillView>()
        update("on", modes, "assumed_state" to true, "brightness" to 160)
        assertSpeedOrBrightness<VerticalSliderPillView>()
    }

    @Test fun speedFansKeepTheirSpeedControlForUnknownAndAssumedStates() {
        val speed = "supported_features" to 49
        open("fan", "unknown", speed, "percentage_step" to 25)
        assertSpeedOrBrightness<FanSpeedSelect>()
        update("on", speed, "assumed_state" to true, "percentage_step" to 5)
        assertSpeedOrBrightness<VerticalSliderPillView>()
    }

    private inline fun <reified T : View> assertSpeedOrBrightness() {
        assertEquals(1, visible<T>().size)
        assertTrue(visible<HaStateControlToggle>().isEmpty())
        assertTrue(buttons().isEmpty())
    }

    @Test fun groupsUseHomeAssistantForBothTheSwitchAndExplicitCommands() {
        // Groups still route to HA. Mount the shared control on the sheet host without changing that route.
        open("switch", "off")
        val host = ReflectionHelpers.getField<MoreInfoHost>(sheet, "host")
        id = "group.study"
        update("off")
        val group = HaStateControlToggle(host, id, "mdi:power", "mdi:power-off")
        sheet.addView(group)
        group.bind(store[id])
        all(group).filterIsInstance<HaControlSwitchView>().single().performClick()
        update("on", "assumed_state" to true)
        group.bind(store[id])
        all(group).filterIsInstance<HaControlButton>().forEach { it.performClick() }
        val on = """homeassistant.turn_on {"entity_id":"group.study"}"""
        val off = """homeassistant.turn_off {"entity_id":"group.study"}"""
        assertEquals(listOf(on, on, off), services)
    }

    @Test fun explicitCommandsExposeNamedButtonsWithoutASelectedState() {
        open("switch", "on", "assumed_state" to true)
        val nodes = buttons().map { it.createAccessibilityNodeInfo() }
        assertEquals(listOf("Turn on", "Turn off"), nodes.map { it.contentDescription.toString() })
        nodes.forEach {
            assertEquals("android.widget.Button", it.className)
            assertFalse(it.isSelected)
            assertFalse(it.isCheckable)
        }
    }

    private fun activeFills() = buttons().map {
        val drawable = it.background as GradientDrawable
        android.graphics.Color.alpha(drawable.color!!.defaultColor) == 255
    }

    @Test fun switchUsesTheStateHeaderAndSendsTheDomainService() {
        open("switch", "off")
        assertEquals(1, visible<MoreInfoStateHeader>().size)
        val control = toggle()
        assertEquals("Toggle", control.contentDescription)
        assertEquals("android.widget.Switch", control.createAccessibilityNodeInfo().className)
        assertFalse(control.createAccessibilityNodeInfo().isChecked)
        control.performClick()
        assertEquals(listOf("""switch.turn_on {"entity_id":"switch.study"}"""), services)
        update("on")
        assertTrue(toggle().createAccessibilityNodeInfo().isChecked)
        toggle().performClick()
        assertEquals("""switch.turn_off {"entity_id":"switch.study"}""", services.last())
    }

    @Test fun aLightWithoutBrightnessUsesTheSameExplicitCommands() =
        explicitCommands("light", "supported_color_modes" to listOf("onoff"))

    @Test fun aFanWithoutSpeedsUsesTheSameExplicitCommands() =
        explicitCommands("fan", "supported_features" to 48)

    @Test fun aSwitchAlsoAcceptsUnknownWithoutTheAssumedFlag() = explicitCommands("switch")

    private fun explicitCommands(domain: String, vararg attrs: Pair<String, Any?>) {
        open(domain, "unknown", *attrs)
        assertEquals(listOf("Turn on", "Turn off"), buttons().map { it.contentDescription })
        assertTrue(visible<HaControlSwitchView>().isEmpty())
        buttons().forEach { it.performClick() }
        val on = """$domain.turn_on {"entity_id":"$id"}"""
        val off = """$domain.turn_off {"entity_id":"$id"}"""
        assertEquals(listOf(on, off), services)
        update("on", "assumed_state" to true, *attrs)
        assertEquals(listOf(true, false), activeFills())
        buttons().first().performClick()
        val previous = buttons()
        update("unavailable", "assumed_state" to true, *attrs)
        assertEquals(listOf(false, false), buttons().map { it.isEnabled })
        previous.forEach { it.performClick() }
        update("off", *attrs)
        assertTrue(buttons().isEmpty())
        previous.forEach { it.performClick() }
        assertEquals(listOf(on, off, on), services)
        val control = toggle()
        assertEquals("android.widget.Switch", control.createAccessibilityNodeInfo().className)
        control.performClick()
        assertEquals(listOf(on, off, on, on), services)
        update("unknown", *attrs)
        control.performClick()
        assertEquals(4, services.size)
    }

    @Test fun gainingSpeedControlRetiresBothTheSwitchAndItsCommands() {
        open("fan", "off", "supported_features" to 48)
        val old = toggle()
        update("off", "supported_features" to 49)
        assertTrue(visible<HaControlSwitchView>().isEmpty())
        old.performClick()
        update("unknown", "supported_features" to 48)
        val commands = buttons()
        assertEquals(2, commands.size)
        update("unknown", "supported_features" to 49)
        assertTrue(buttons().isEmpty())
        commands.forEach { it.performClick() }
        assertTrue(services.isEmpty())
    }

    @Test fun unknownHelperGetsIndependentCommandsAndBecomesASwitchOnUpdate() {
        open("input_boolean", "unknown")
        assertEquals(listOf("Turn on", "Turn off"), buttons().map { it.contentDescription })
        assertTrue(activeFills().none { it })
        buttons().forEach { it.performClick() }
        assertEquals(listOf("input_boolean.turn_on", "input_boolean.turn_off"), services.map { it.substringBefore(' ') })
        update("on")
        assertTrue(buttons().isEmpty())
        assertTrue(toggle().isEnabled)
        update("on", "assumed_state" to true)
        assertEquals(listOf(true, false), activeFills())
        buttons().first().performClick()
        assertEquals("input_boolean.turn_on", services.last().substringBefore(' '))
        update("off", "assumed_state" to true)
        assertEquals(listOf(false, true), activeFills())
    }

    @Test fun unavailableDisablesBothKindsOfControl() {
        open("switch", "unavailable")
        assertFalse(toggle().isEnabled)
        toggle().performClick()
        update("unavailable", "assumed_state" to true)
        assertEquals(2, buttons().size)
        buttons().forEach {
            assertFalse(it.isEnabled)
            it.performClick()
        }
        assertTrue(services.isEmpty())
    }

    @Test fun sirenAdvancedSettingsDependOnTheFeatureAndLiveTones() {
        open("siren", "on", "supported_features" to 7)
        assertEquals(null, more())
        update("on", "supported_features" to 7, "available_tones" to emptyList<String>())
        assertTrue(more() != null)
        update("on", "supported_features" to 7, "available_tones" to null)
        assertEquals(null, more())
        update("on", "supported_features" to 3, "available_tones" to listOf("Chime"))
        assertEquals(null, more())
        for (feature in listOf(4, 8, 16)) {
            val tones = if (feature == 4) listOf("Chime") else null
            update("off", "supported_features" to feature, "available_tones" to tones)
            assertTrue("feature $feature", more() != null)
        }
        assertTrue(web.isEmpty())
        (more()!!.parent as HaButton).performClick()
        assertTrue(web.single().startsWith("$id/info/") && web.single().contains("siren", ignoreCase = true))
        assertTrue(services.isEmpty())
    }

    @Test fun assumedSirenUsesExplicitServicesEvenForItsCurrentState() {
        open("siren", "off", "assumed_state" to true, "supported_features" to 16)
        buttons().last().performClick()
        assertEquals(listOf("""siren.turn_off {"entity_id":"siren.study"}"""), services)
        update("unavailable", "assumed_state" to true, "supported_features" to 16)
        assertTrue(more() != null)
        assertTrue(buttons().none { it.isEnabled })
    }

    @Test fun arrowKeysSetTheStateAndOnlySendChanges() {
        open("switch", "off")
        assertTrue(toggle().requestFocus())
        fun key(code: Int) = toggle().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(services.isEmpty())
        key(KeyEvent.KEYCODE_DPAD_UP)
        update("on")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(listOf("switch.turn_on", "switch.turn_off"), services.map { it.substringBefore(' ') })
    }

    private fun touch(action: Int, y: Float, t: Long) {
        val event = MotionEvent.obtain(0, t, action, 30f, y, 0)
        toggle().dispatchTouchEvent(event)
        event.recycle()
    }

    @Test fun aPressTogglesOnReleaseAndSpaceTogglesFromTheKeyboard() {
        open("siren", "off")
        touch(MotionEvent.ACTION_DOWN, 30f, 0)
        assertTrue(services.isEmpty())
        touch(MotionEvent.ACTION_UP, 30f, 550)
        assertEquals(listOf("""siren.turn_on {"entity_id":"siren.study"}"""), services)
        update("on")
        assertTrue(toggle().requestFocus())
        toggle().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE))
        assertEquals("""siren.turn_off {"entity_id":"siren.study"}""", services.last())
    }

    @Test fun aSwipeSetsItsDirectionEvenWhenAlreadyOn() {
        open("input_boolean", "on")
        touch(MotionEvent.ACTION_DOWN, 180f, 0)
        touch(MotionEvent.ACTION_MOVE, 90f, 30)
        touch(MotionEvent.ACTION_UP, 10f, 60)
        assertEquals(listOf("""input_boolean.turn_on {"entity_id":"input_boolean.study"}"""), services)
    }
}
