/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import java.time.Duration
import org.json.JSONArray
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoWaterHeaterTest {
    private val id = "water_heater.tank"
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val answers = mutableListOf<(Boolean) -> Unit>()
    private val main get() = shadowOf(Looper.getMainLooper())
    private lateinit var sheet: MoreInfoSheet
    private val dial get() = visible().filterIsInstance<ThermostatDialView>().single()
    private val menus get() = visible().filterIsInstance<HaControlSelectMenu>()
    private val target get() = dial.createAccessibilityNodeInfo().rangeInfo?.current

    private fun visible(v: View = sheet): List<View> = when {
        !v.isShown -> emptyList()
        v is ViewGroup -> listOf(v) + (0 until v.childCount).flatMap { visible(v.getChildAt(it)) }
        else -> listOf(v)
    }

    private var liveUnit: String? = null

    private fun deliver(state: String, attrs: Map<String, Any?>) {
        val a = JSONObject()
        for ((k, v) in attrs) a.put(k, when (v) { is List<*> -> JSONArray(v); else -> v })
        store.applyCompressedEvent(JSONObject().put("a", JSONObject().put(id, JSONObject().put("s", state).put("a", a))))
    }

    private fun remove() {
        store.applyCompressedEvent(JSONObject().put("r", JSONArray().put(id)))
    }

    private fun open(state: String, attrs: Map<String, Any?>, version: String = "2026.12.1", unit: String = "°C") {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val session = testSession(store, haConfig = {
            JSONObject().put("version", version).put("unit_system", JSONObject().put("temperature", liveUnit ?: unit))
        },
            callService = { d, s, data, _ -> calls += "$d.$s $data" },
            callServiceThen = { d, s, data, _, done -> calls += "$d.$s $data"; answers += done })
        deliver(state, attrs)
        sheet = MoreInfoSheet(testContext(activity, session = session)) {}
        activity.setContentView(sheet)
        sheet.show(id)
        main.idle()
    }

    private val tank = mapOf("min_temp" to 35, "max_temp" to 65, "temperature" to 50, "current_temperature" to 48,
        "supported_features" to 15, "operation_list" to listOf("off", "eco", "gas"), "away_mode" to "off")

    @Test fun theTargetAndBothMenusSendTheDomainsOwnCommands() {
        open("eco", tank)
        assertTrue(dial.waterHeater)
        assertEquals(50f, target)
        assertTrue(visible().filterIsInstance<TextView>().any { "48" in it.text })
        assertEquals(2, menus.size)
        menus[0].onPick!!("eco")
        menus[1].onPick!!("off")
        assertTrue(calls.isEmpty())
        menus[0].onPick!!("gas")
        menus[1].onPick!!("on")
        assertEquals(listOf("""water_heater.set_operation_mode {"entity_id":"$id","operation_mode":"gas"}""",
            """water_heater.set_away_mode {"entity_id":"$id","away_mode":true}"""), calls)
    }

    @Test fun operationUsesHasOrderAndAwayUsesItsOwnIcons() {
        open("eco", tank)
        fun options(menu: HaControlSelectMenu): List<View> {
            menu.performClick()
            main.idle()
            val popup = shadowOf((sheet.context as Activity).application).latestPopupWindow
            return visible(popup.contentView).also { popup.dismiss() }
        }
        val operations = options(menus.first()).filterIsInstance<TextView>().map { it.text.toString().lowercase() }
        assertEquals(listOf("gas", "eco", "off"), operations)
        val away = options(menus.last()).filterIsInstance<MdiIconView>().map { it.icon }
        assertEquals(listOf("mdi:account-arrow-right", "mdi:account"), away)
    }

    @Test fun aStaleTemperatureWithoutItsFeatureIsReadOnlyAndPowerAddsNoMenu() {
        open("gas", tank + ("supported_features" to 8))
        assertEquals(null, target)
        assertTrue(menus.isEmpty())
        assertFalse(visible().any { it.tag == 1 || it.tag == -1 })
        dial.nudge(1)
        main.idleFor(Duration.ofSeconds(1))
        assertTrue(calls.isEmpty())
    }

    @Test fun noTemperatureOrOperationListLeavesJustAwayMode() {
        open("unknown", tank - "temperature" - "operation_list" - "current_temperature" + ("away_mode" to "on"))
        assertEquals(null, target)
        menus.single().onPick!!("off")
        assertEquals(listOf("""water_heater.set_away_mode {"entity_id":"$id","away_mode":false}"""), calls)
    }

    @Test fun unavailableDisablesBothMenusAndTheDial() {
        open("unavailable", tank)
        assertEquals(null, target)
        assertEquals(2, menus.size)
        assertFalse(menus.any { it.isEnabled })
        assertFalse(visible().any { it.tag == 1 || it.tag == -1 })
    }

    @Test fun novemberLabelsTheTargetAndProtectsAHalfDegreeUntilAnswered() {
        open("off", tank, "2026.11.1")
        val label = HaText.ui("ui.card.water_heater.target_temperature")
        assertTrue(dial.createAccessibilityNodeInfo().contentDescription.toString().startsWith(label))
        visible().single { it.contentDescription == HaText.ui("ui.components.climate-control.temperature_up") }.performClick()
        assertEquals(50.5f, target)
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("""water_heater.set_temperature {"entity_id":"$id","temperature":50.5}"""), calls)
        deliver("off", tank + ("temperature" to 45))
        main.idle()
        assertEquals(50.5f, target)
        answers.single()(false)
        main.idle()
        assertEquals(45f, target)
    }

    @Test fun octoberImmediatelyTakesReportsAndFahrenheitStepsByOne() {
        open("gas", tank, "2026.10.1", "°F")
        dial.nudge(-1)
        assertEquals(49f, target)
        main.idleFor(Duration.ofSeconds(1))
        deliver("gas", tank + ("temperature" to 47))
        main.idle()
        assertEquals(47f, target)
    }

    @Test fun customStepsAreClampedAndLosingTheFeatureCancelsTheWrite() {
        open("unknown", tank + mapOf("temperature" to 64, "target_temp_step" to 2))
        dial.nudge(1)
        assertEquals(65f, target)
        deliver("unknown", tank + ("supported_features" to 6))
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(null, target)
        assertTrue(calls.isEmpty())
    }

    private fun report(value: Int) {
        deliver("eco", tank + ("temperature" to value))
        main.idle()
    }

    @Test fun aReportDuringTheDebounceAndOneAfterSuccess() {
        open("eco", tank)
        dial.nudge(1)
        report(42)
        assertEquals(50.5f, target)
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("""water_heater.set_temperature {"entity_id":"$id","temperature":50.5}"""), calls)
        answers.single()(true)
        main.idle()
        assertEquals(50.5f, target)
        report(46)
        assertEquals(46f, target)
    }

    @Test fun aKeyCanReturnToTheLastReportedValueBeforeTheFirstCallAnswers() {
        open("eco", tank)
        for (key in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT)) {
            assertTrue(dial.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)))
            assertTrue(dial.onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key)))
        }
        assertEquals(listOf(50.5, 50.0), calls.map { JSONObject(it.substringAfter(' ')).getDouble("temperature") })
    }

    private fun touch(action: Int, value: Double) {
        val d = dial
        val r = d.height * 145f / 320f
        val a = Math.toRadians(135 + 270 * (value - 35) / 30)
        val now = android.os.SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action,
            d.width / 2f + r * kotlin.math.cos(a).toFloat(), d.height / 2f + r * kotlin.math.sin(a).toFloat(), 0)
        try { assertTrue(d.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    @Test fun cancelingTheNextDragRestoresTheFirstCommitEvenAcrossAReport() {
        open("eco", tank)
        touch(MotionEvent.ACTION_DOWN, 50.0)
        touch(MotionEvent.ACTION_MOVE, 55.0)
        report(43)
        touch(MotionEvent.ACTION_UP, 55.0)
        assertEquals(55f, target)
        touch(MotionEvent.ACTION_DOWN, 55.0)
        touch(MotionEvent.ACTION_MOVE, 60.0)
        touch(MotionEvent.ACTION_CANCEL, 60.0)
        assertEquals(55f, target)
        assertEquals(55.0, JSONObject(calls.single().substringAfter(' ')).getDouble("temperature"), 0.0)
    }

    @Test fun operationAndAwayCanBothBeUndoneBeforeTheReport() {
        open("eco", tank)
        menus.first().onPick!!("gas")
        menus.first().onPick!!("eco")
        menus.last().onPick!!("on")
        menus.last().onPick!!("off")
        assertEquals(listOf("""water_heater.set_operation_mode {"entity_id":"$id","operation_mode":"gas"}""",
            """water_heater.set_operation_mode {"entity_id":"$id","operation_mode":"eco"}""",
            """water_heater.set_away_mode {"entity_id":"$id","away_mode":true}""",
            """water_heater.set_away_mode {"entity_id":"$id","away_mode":false}"""), calls)
    }

    @Test fun missingAwayHasNoSelectionButCountsAsOffWhenChoosing() {
        open("eco", tank - "away_mode")
        menus.last().onPick!!("off")
        assertTrue(calls.isEmpty())
        menus.last().onPick!!("on")
        assertEquals(listOf("""water_heater.set_away_mode {"entity_id":"$id","away_mode":true}"""), calls)
    }

    @Test fun octoberCancelReturnsToTheLastKeyAndUndoSendsThePreviousTemperature() {
        open("eco", tank, "2026.10.1")
        fun key(code: Int) {
            dial.onKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code))
            dial.onKeyUp(code, KeyEvent(KeyEvent.ACTION_UP, code))
        }
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        touch(MotionEvent.ACTION_DOWN, 55.0)
        touch(MotionEvent.ACTION_CANCEL, 55.0)
        assertEquals(50.5f, target)
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(listOf(50.5, 50.0), calls.map { JSONObject(it.substringAfter(' ')).getDouble("temperature") })
    }

    @Test fun removalDropsThePendingTargetEvenWhenAReplacementArrivesBeforeTheAnswer() {
        open("eco", tank)
        dial.onCommit(55.0)
        val column = visible().filterIsInstance<dev.glassworks.engine.vitro.cards.MoreInfoDialColumn>().single()
        remove()
        main.idle()
        assertFalse(column.isShown)
        report(40)
        assertEquals(40f, target)
        answers.single()(false)
        main.idle()
        assertEquals(40f, target)
    }

    @Test fun offDropsWaitingStepsWhileOtherPicksSendStepsFirstWithoutFlicker() {
        // + then Off: drops waiting step immediately, sends only set_operation_mode(off).
        open("eco", tank)
        dial.nudge(1)
        assertEquals(50.5f, target)
        menus.first().onPick!!("off")
        assertEquals(50f, target)
        sheet.dismiss()
        main.idleFor(Duration.ofSeconds(2))
        assertEquals(listOf("""water_heater.set_operation_mode {"entity_id":"$id","operation_mode":"off"}"""), calls)

        // + then operation eco: sends set_temperature first, then set_operation_mode(eco), without flicker or third call.
        calls.clear()
        answers.clear()
        open("gas", tank)
        dial.nudge(1)
        assertEquals(50.5f, target)
        menus.first().onPick!!("eco")
        assertEquals(50.5f, target)
        assertEquals(listOf(
            """water_heater.set_temperature {"entity_id":"$id","temperature":50.5}""",
            """water_heater.set_operation_mode {"entity_id":"$id","operation_mode":"eco"}""",
        ), calls)
        main.idleFor(Duration.ofSeconds(2))
        sheet.dismiss()
        main.idleFor(Duration.ofSeconds(2))
        assertEquals(2, calls.size)

        // + then away on: sends set_temperature first, then set_away_mode(true), without flicker or third call.
        calls.clear()
        answers.clear()
        open("eco", tank)
        dial.nudge(1)
        assertEquals(50.5f, target)
        menus.last().onPick!!("on")
        assertEquals(50.5f, target)
        assertEquals(listOf(
            """water_heater.set_temperature {"entity_id":"$id","temperature":50.5}""",
            """water_heater.set_away_mode {"entity_id":"$id","away_mode":true}""",
        ), calls)
        main.idleFor(Duration.ofSeconds(2))
        sheet.dismiss()
        main.idleFor(Duration.ofSeconds(2))
        assertEquals(2, calls.size)

        // An active drag ends without sending when picking a mode.
        calls.clear()
        answers.clear()
        open("gas", tank)
        touch(MotionEvent.ACTION_DOWN, 50.0)
        touch(MotionEvent.ACTION_MOVE, 58.0)
        menus.first().onPick!!("eco")
        val now = android.os.SystemClock.uptimeMillis()
        val up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, dial.width / 2f, dial.height / 2f, 0)
        try { dial.dispatchTouchEvent(up) } finally { up.recycle() }
        assertEquals(listOf("""water_heater.set_operation_mode {"entity_id":"$id","operation_mode":"eco"}"""), calls)
    }

    @Test fun aDragDoesNotSurviveUnavailableOrSupersededRemovalThroughTheStore() {
        open("eco", tank)
        touch(MotionEvent.ACTION_DOWN, 50.0)
        touch(MotionEvent.ACTION_MOVE, 55.0)
        deliver("unavailable", tank)
        main.idle()
        deliver("eco", tank + ("temperature" to 45))
        main.idle()
        val now = android.os.SystemClock.uptimeMillis()
        val up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, dial.width / 2f, dial.height / 2f, 0)
        try { dial.dispatchTouchEvent(up) } finally { up.recycle() }
        assertTrue(calls.isEmpty())

        // Superseded removal -> replacement before main runs must also cancel the drag.
        touch(MotionEvent.ACTION_DOWN, 45.0)
        touch(MotionEvent.ACTION_MOVE, 58.0)
        remove()
        deliver("eco", tank + ("temperature" to 42))
        main.idle()
        val up2 = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, dial.width / 2f, dial.height / 2f, 0)
        try { dial.dispatchTouchEvent(up2) } finally { up2.recycle() }
        assertTrue(calls.isEmpty())
    }

    @Test fun missingLimitsWithAWritableFahrenheitTargetHandsOffAndNeverClampsTo100() {
        open("eco", tank + mapOf("min_temp" to 90, "max_temp" to 140, "temperature" to 120), unit = "°F")
        val opened = mutableListOf<String>()
        sheet.inFrontend = { entity, _, _ -> opened += entity }
        deliver("eco", tank - "max_temp" + ("temperature" to 120))
        main.idle()
        assertEquals(listOf(id), opened)
        assertTrue(calls.isEmpty())
    }

    @Test fun octoberStillSendsWhatTheUserPressedAfterAReconnectSnapshot() {
        open("eco", tank, "2026.10.1")
        dial.nudge(1)
        assertEquals(50.5f, target)
        deliver("eco", tank)
        main.idle()
        assertEquals(50.5f, target)
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("""water_heater.set_temperature {"entity_id":"$id","temperature":50.5}"""), calls)
    }

    @Test fun arrowKeysStepByOneWithoutSnappingAcrossAllReleases() {
        for (version in listOf("2026.10.1", "2026.11.1", "2026.12.1")) {
            calls.clear()
            answers.clear()
            open("eco", tank + mapOf("min_temp" to 30, "max_temp" to 80, "temperature" to 45, "target_temp_step" to 2), version)
            dial.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            dial.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
            assertEquals("$version", 47.0, JSONObject(calls.single().substringAfter(' ')).getDouble("temperature"), 0.0)
        }
    }

    @Test fun anEqualSnapshotClearsSettledTargetAndSupersededOffCancelsStepWhileIgnoringOlderAnswer() {
        open("eco", tank)
        dial.onCommit(55.0)
        answers.first()(true)
        main.idle()
        assertEquals(55f, target)
        // Equal snapshot after reconnect clears settled target without extra dashboard redraws.
        deliver("eco", tank)
        main.idle()
        assertEquals(50f, target)
        // New commit ignores an older superseded failure after unavailable -> eco.
        dial.onCommit(56.0)
        deliver("unavailable", tank)
        deliver("eco", tank)
        main.idle()
        assertEquals(50f, target)
        dial.onCommit(57.0)
        answers[1](false)
        main.idle()
        assertEquals(57f, target)
        // Superseded off -> eco before main runs cancels queued step.
        dial.nudge(1)
        deliver("off", tank)
        deliver("eco", tank)
        main.idle()
        main.idleFor(Duration.ofSeconds(2))
        assertEquals(3, calls.size)
    }

    @Test fun aNewTemperatureUnitDropsThePreviousTargetAndChangesTheStep() {
        open("eco", tank)
        dial.onCommit(55.0)
        liveUnit = "°F"
        report(49)
        assertEquals(49f, target)
        assertTrue("°F" in dial.contentDescription)
        dial.nudge(1)
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(50.0, JSONObject(calls.last().substringAfter(' ')).getDouble("temperature"), 0.0)
    }
}
