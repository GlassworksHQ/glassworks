/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import java.time.Duration
import org.json.JSONObject
import org.junit.After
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
class MoreInfoHumidifierTest {
    private val id = "humidifier.bedroom"
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val answers = mutableListOf<(Boolean) -> Unit>()
    private val main get() = shadowOf(Looper.getMainLooper())
    private lateinit var sheet: MoreInfoSheet
    private val dial get() = visible().filterIsInstance<ThermostatDialView>().single()
    private val menus get() = visible().filterIsInstance<HaControlSelectMenu>()
    private val target get() = dial.createAccessibilityNodeInfo().rangeInfo?.current

    @After fun reset() = HaDisplay.reset()

    private fun visible(v: View = sheet): List<View> = when {
        !v.isShown -> emptyList()
        v is ViewGroup -> listOf(v) + (0 until v.childCount).flatMap { visible(v.getChildAt(it)) }
        else -> listOf(v)
    }

    private fun deliver(state: String, attrs: Map<String, Any?>) {
        val a = JSONObject()
        for ((k, v) in attrs) a.put(k, when (v) { is List<*> -> org.json.JSONArray(v); else -> v })
        store.applyCompressedEvent(JSONObject().put("a", JSONObject().put(id, JSONObject().put("s", state).put("a", a))))
    }

    private fun open(state: String, attrs: Map<String, Any?>, version: String = "2026.12.1") {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val session = testSession(store, haConfig = { JSONObject().put("version", version) },
            callService = { d, s, data, _ -> calls += "$d.$s $data" },
            callServiceThen = { d, s, data, _, done -> calls += "$d.$s $data"; answers += done })
        deliver(state, attrs)
        sheet = MoreInfoSheet(testContext(activity, session = session)) {}
        activity.setContentView(sheet)
        sheet.show(id)
        main.idle()
    }

    private fun update(humidity: Int) {
        val s = store[id]!!
        deliver(s.state, s.attributes + ("humidity" to humidity))
        main.idle()
    }

    @Test fun aDryerHasItsCurrentReadingAndTwoMenusWithTheDomainsOwnServices() {
        open("on", mapOf("device_class" to "dehumidifier", "action" to "drying", "humidity" to 45,
            "current_humidity" to 64, "supported_features" to 1, "available_modes" to listOf("sleep", "auto"), "mode" to "auto"))
        assertEquals("dehumidifier", dial.deviceClass)
        assertTrue(visible().filterIsInstance<TextView>().any { "64" in it.text })
        assertEquals(2, menus.size)
        menus[0].onPick!!("on")
        menus[1].onPick!!("auto")
        assertTrue(calls.isEmpty())
        menus[0].onPick!!("off")
        menus[1].onPick!!("sleep")
        assertEquals(listOf("""humidifier.turn_off {"entity_id":"$id"}""",
            """humidifier.set_mode {"entity_id":"$id","mode":"sleep"}"""), calls)
    }

    @Test fun theOpenModeMenuKeepsDeviceOrderAndUsesEachModesOwnIcon() {
        val icons = JSONObject().put("state", JSONObject().put("sleep", "mdi:sleep").put("normal", "mdi:water"))
        val attrs = JSONObject().put("state_attributes", JSONObject().put("mode", icons))
        HaDisplay.applyIcons(JSONObject().put("resources", JSONObject().put("humidifier", JSONObject().put("_", attrs))), true, listOf("humidifier"))
        open("on", mapOf("supported_features" to 1, "available_modes" to listOf("sleep", "normal"), "mode" to "normal"))
        menus.last().performClick()
        main.idle()
        val popup = shadowOf((sheet.context as Activity).application).latestPopupWindow
        val options = visible(popup.contentView)
        assertEquals(listOf("sleep", "normal"), options.filterIsInstance<TextView>().map { it.text.toString().lowercase() })
        assertEquals(listOf("mdi:sleep", "mdi:water"), options.filterIsInstance<MdiIconView>().map { it.icon })
        popup.dismiss()
    }

    @Test fun aPickResyncsTwoSecondsAfterSuccessUnlessThereWasANewerReport() {
        open("on", mapOf("supported_features" to 1, "available_modes" to listOf("sleep", "normal"), "mode" to "normal"))
        fun selected() = visible(menus.last()).filterIsInstance<TextView>().last().text.toString()
        val before = selected()
        menus.last().onPick!!("sleep")
        val after = selected()
        assertTrue(before != after)
        main.idleFor(Duration.ofSeconds(3))
        assertEquals(after, selected())
        answers.single()(true)
        main.idleFor(Duration.ofMillis(1999))
        assertEquals(after, selected())
        main.idleFor(Duration.ofMillis(1))
        assertEquals(before, selected())
        val pick = menus.last().onPick!!
        deliver("on", mapOf("supported_features" to 0))
        main.idle()
        pick("sleep")
        assertEquals(1, calls.size)
    }

    @Test fun unknownStillTakesPressesWithoutModesOrACurrentReading() {
        open("unknown", mapOf("humidity" to 48, "min_humidity" to 42, "max_humidity" to 52, "target_humidity_step" to 3))
        assertEquals(1, menus.size)
        val up = visible().single { it.contentDescription == HaText.ui("ui.components.climate-control.humidity_up") }
        up.performClick()
        assertEquals(51f, target)
        up.performClick()
        assertEquals(52f, target)
        main.idleFor(Duration.ofMillis(999))
        assertTrue(calls.isEmpty())
        main.idleFor(Duration.ofMillis(1))
        assertEquals(listOf("""humidifier.set_humidity {"entity_id":"$id","humidity":52}"""), calls)
    }

    @Test fun unavailableHasNoStepsAndDisablesBothMenus() {
        open("unavailable", mapOf("supported_features" to 1, "humidity" to 50))
        assertEquals(2, menus.size)
        assertFalse(menus.any { it.isEnabled })
        assertFalse(visible().any { it.tag == 1 || it.tag == -1 })
        assertEquals(null, target)
    }

    @Test fun withoutATargetAnActionStillLabelsTheState() {
        open("on", mapOf("action" to "idle"))
        assertEquals(null, target)
        assertTrue(dial.contentDescription.toString().lowercase().contains("idle"))
        assertTrue(dial.contentDescription.toString().lowercase().contains("on"))
    }

    @Test fun withoutATargetOnlyPowerRemains() {
        open("off", emptyMap())
        assertEquals(null, target)
        assertFalse(visible().any { it.tag == 1 || it.tag == -1 })
        menus.single().onPick!!("on")
        assertEquals(listOf("""humidifier.turn_on {"entity_id":"$id"}"""), calls)
    }

    @Test fun novemberAndDecemberKeepTheLatestPressAcrossReportsUntilAnswered() {
        for (version in listOf("2026.11.1", "2026.12.1")) {
            open("on", mapOf("humidity" to 50), version)
            dial.nudge(1)
            update(46)
            assertEquals(51f, target)
            main.idleFor(Duration.ofSeconds(1))
            update(47)
            assertEquals(51f, target)
            dial.nudge(1)
            main.idleFor(Duration.ofSeconds(1))
            answers.removeAt(0)(false)
            main.idle()
            assertEquals(52f, target)
            answers.removeAt(0)(false)
            main.idle()
            assertEquals(47f, target)
        }
    }

    @Test fun aModeListThatBecomesUnsupportedHandsOffEvenWithoutAFeatureChange() {
        open("on", mapOf("humidity" to 45, "supported_features" to 1, "available_modes" to listOf("auto")))
        val opened = mutableListOf<String>()
        sheet.inFrontend = { entity, _, _ -> opened += entity }
        val s = store[id]!!
        deliver(s.state, s.attributes + ("available_modes" to listOf("auto", 4)))
        main.idle()
        assertEquals(listOf(id), opened)
    }

    @Test fun novemberLabelsTheSliderAndKeepsItsValueUntilTheNextReportAfterSuccess() {
        open("on", mapOf("humidity" to 50), "2026.11.1")
        val name = HaDisplay.attributeName(store[id]!!, "humidity")
        assertTrue(dial.createAccessibilityNodeInfo().contentDescription.toString().startsWith(name))
        dial.nudge(-1)
        main.idleFor(Duration.ofSeconds(1))
        answers.single()(true)
        main.idle()
        menus.single().onPick!!("off")
        assertEquals(49f, target)
        update(48)
        assertEquals(48f, target)
    }

    @Test fun octoberUsesAReportThatArrivesBeforeTheTimerFires() {
        open("on", mapOf("humidity" to 50), "2026.10.1")
        assertTrue(visible().any { it.contentDescription == HaText.ui("ui.components.number-buttons.increment") })
        dial.nudge(1)
        update(47)
        assertEquals(47f, target)
        main.idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("""humidifier.set_humidity {"entity_id":"$id","humidity":47}"""), calls)
    }

    @Test fun octoberTakesAReportWhileTheServiceIsPending() {
        open("on", mapOf("humidity" to 50), "2026.10.1")
        dial.nudge(1)
        main.idleFor(Duration.ofSeconds(1))
        update(46)
        assertEquals(46f, target)
    }

    @Test fun aPendingPowerOrModeCanBeReversed() {
        open("on", mapOf("supported_features" to 1, "available_modes" to listOf("sleep", "auto"), "mode" to "auto"))
        menus.last().onPick!!("sleep")
        menus.last().onPick!!("auto")
        menus.first().onPick!!("off")
        menus.first().onPick!!("on")
        assertEquals(listOf("humidifier.set_mode", "humidifier.set_mode", "humidifier.turn_off", "humidifier.turn_on"),
            calls.map { it.substringBefore(' ') })
    }

    @Test fun aNarrowerLimitAlreadyInTheStoreRejectsTheOldDrag() {
        open("on", mapOf("humidity" to 50, "max_humidity" to 80))
        deliver("on", mapOf("humidity" to 50, "max_humidity" to 70))
        dial.onCommit(78.0)
        assertTrue(calls.isEmpty())
    }

    @Test fun invalidLimitsOnHandoffCannotTurnAPressIntoADifferentCommand() {
        open("on", mapOf("humidity" to 50))
        dial.nudge(1)
        deliver("on", mapOf("humidity" to 50, "min_humidity" to 80, "max_humidity" to 20))
        main.idleFor(Duration.ofSeconds(2))
        assertTrue(calls.isEmpty())
    }

    @Test fun aReplacementEntityDoesNotInheritTheOldPendingTarget() {
        open("on", mapOf("humidity" to 50))
        dial.nudge(1)
        main.idleFor(Duration.ofSeconds(1))
        val column = visible().filterIsInstance<dev.glassworks.engine.vitro.cards.MoreInfoDialColumn>().single()
        column.bind(null)
        assertFalse(column.isShown)
        update(40)
        assertEquals(40f, target)
        answers.single()(false)
        main.idle()
        assertEquals(40f, target)
    }

    @Test fun closingDoesNotFlushAReplacementReadingAsAPressInOctober() {
        open("on", mapOf("humidity" to 50), "2026.10.1")
        dial.nudge(1)
        update(47)
        assertEquals(47f, target)
        (sheet.parent as ViewGroup).removeView(sheet)
        main.idleFor(Duration.ofSeconds(2))
        assertTrue(calls.isEmpty())
    }

    @Test fun octoberCanUndoAKeyBeforeTheServiceAnswers() {
        open("on", mapOf("humidity" to 50), "2026.10.1")
        for (key in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT)) {
            dial.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key))
            dial.onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key))
        }
        assertEquals(listOf(51, 50), calls.map { JSONObject(it.substringAfter(' ')).getInt("humidity") })
    }

    @Test fun anEqualSnapshotClearsASettledTargetWhileALocalCopyDoesNotAndSupersededOffCancelsSteps() {
        open("on", mapOf("humidity" to 50))
        dial.onCommit(55.0)
        answers.single()(true)
        main.idle()
        assertEquals(55f, target)
        // A dashboard card's optimistic local copy must not clear the dialog's pending target.
        store.putLocal(store[id]!!.copy(attributes = store[id]!!.attributes + ("humidity" to 49)))
        main.idle()
        assertEquals(55f, target)
        // An unchanged snapshot from Home Assistant after reconnect clears the settled target.
        deliver("on", mapOf("humidity" to 50))
        main.idle()
        assertEquals(50f, target)
        // A quick off -> on delivered before the main thread runs cancels a queued press via onSuperseded.
        dial.nudge(1)
        assertEquals(51f, target)
        deliver("off", mapOf("humidity" to 50))
        deliver("on", mapOf("humidity" to 50))
        main.idle()
        assertEquals(50f, target)
        main.idleFor(Duration.ofSeconds(2))
        assertEquals(1, calls.size)
    }

    @Test fun refreshOnHandoffDropsAnOtherwiseValidPress() {
        open("on", mapOf("humidity" to 50))
        val control = dial
        control.nudge(1)
        deliver("on", mapOf("humidity" to 50, "supported_features" to 256))
        control.refresh()
        assertEquals(null, control.createAccessibilityNodeInfo().rangeInfo)
        main.idleFor(Duration.ofSeconds(1))
        assertTrue(calls.isEmpty())
    }

    @Test fun aDialRefreshClearsAnOldModeBeforeThePostedBind() {
        open("on", mapOf("humidity" to 50, "mode" to "auto", "supported_features" to 1, "available_modes" to listOf("auto", "sleep")))
        val menu = menus.last()
        val original = visible(menu).filterIsInstance<TextView>().last().text.toString()
        menu.onPick!!("sleep")
        val s = store[id]!!
        deliver(s.state, s.attributes + ("humidity" to 51))
        dial.refresh()
        assertEquals(original, visible(menu).filterIsInstance<TextView>().last().text.toString())
    }
}
