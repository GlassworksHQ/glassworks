/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.view.KeyEvent
import android.view.MotionEvent
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaControlButton
import dev.glassworks.engine.vitro.cards.HaControlSwitchView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoStateHeader
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
        assertEquals(listOf(true, false), buttons().map { it.isSelected })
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
        assertTrue(buttons().none { it.isSelected })
        buttons().forEach { it.performClick() }
        assertEquals(listOf("input_boolean.turn_on", "input_boolean.turn_off"), services.map { it.substringBefore(' ') })
        update("on")
        assertTrue(buttons().isEmpty())
        assertTrue(toggle().isEnabled)
        update("on", "assumed_state" to true)
        assertEquals(listOf(true, false), buttons().map { it.isSelected })
        buttons().first().performClick()
        assertEquals("input_boolean.turn_on", services.last().substringBefore(' '))
        update("off", "assumed_state" to true)
        assertEquals(listOf(false, true), buttons().map { it.isSelected })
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
