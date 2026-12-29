/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.PopupWindow
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.HaDropdownPopup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class BubbleAlarmMenuTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val before = HaLocale.current

    @After fun restore() {
        menu()?.dismiss()
        HaLocale.set(before, notify = false)
    }
    private val id = "alarm_control_panel.entry"
    private var connection: Any? = Any()
    private var epoch = 1L
    private var reconnectAtSend = false
    private var listener: ((Boolean) -> Unit)? = null
    private val lookups = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
    private val outcomes = mutableListOf<(ServiceCallOutcome) -> Unit>()
    private val notices = mutableListOf<String>()
    private val actions = mutableListOf<String>()
    private var expectedLength = 0
    private lateinit var anchor: View
    private val ctx by lazy {
        testContext(activity, store, session = testSession(
            // ClientRequests.connection() returns a fresh, equal handle on every read.
            store, connection = { connection?.let { store to it } }, haConnected = { connection != null }, haConnectionEpoch = { epoch },
            watchConnection = { callback -> listener = callback; { listener = null } },
            callWs = { msg, done ->
                assertEquals("config/entity_registry/get", msg.getString("type"))
                assertEquals(id, msg.getString("entity_id"))
                lookups.add(done)
            },
            showToast = { notices.add(it.message) },
            openMoreInfo = { actions.add("info $it") },
            callService = { _, _, _, _ -> fail("Unexpected card action") },
            callServiceWithOutcome = send@{ domain, service, data, target, expectedConnection, done ->
                if (reconnectAtSend) {
                    reconnectAtSend = false
                    connection = Any()
                }
                if (expectedConnection != null && expectedConnection != (store to connection)) {
                    return@send done(ServiceCallOutcome.UNKNOWN)
                }
                assertNull(target)
                assertEquals("alarm_control_panel", domain)
                assertEquals(id, data?.getString("entity_id"))
                assertEquals(if (expectedLength == 0) 1 else 2, data?.length())
                if (expectedLength > 0) {
                    val code = data!!.getString("code")
                    assertTrue(code.length == expectedLength && code.first() == '0')
                }
                actions.add(service)
                outcomes.add(done)
            },
        ))
    }

    private fun panel(state: String = "disarmed", format: String? = "number", required: Boolean = true, features: Int = 55) {
        store.putLocal(EntityState(id, state, mapOf("code_format" to format, "code_arm_required" to required, "supported_features" to features)))
    }

    @Before fun setup() {
        MdiIcons.init(activity)
        panel()
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        showAlarmButton()
    }

    private fun showAlarmButton(stacked: Boolean = false) {
        val layout = if (stacked) """, "content_layout":"icon-top", "show_name":true""" else ""
        val card = BubbleCardView(ctx, LovelaceParser.parseCard(JSONObject("""
            {"type":"custom:bubble-card","card_type":"button","entity":"light.desk",
             "sub_button":[{"entity":"$id","select_attribute":"alarm_modes"$layout}]}
        """)))
        activity.setContentView(card)
        showWindow(activity.window.decorView)
        anchor = card.subLayer!!.views.values.single()
        idle()
    }

    private fun idle() = ShadowLooper.idleMainLooper()
    private fun menu() = shadowOf(activity.application).latestPopupWindow?.takeIf { it.isShowing }
    private fun open(): PopupWindow {
        anchor.performClick()
        idle()
        return activity.shownDropdown()
    }
    private fun pick(position: Int = 1) = open().also { it.dropdownRows()[position].performClick(); idle() }
    private fun reply(index: Int = 0, stored: Boolean = false) {
        val panel = JSONObject().put("default_code", if (stored) "fixture" else "")
        lookups[index](true, JSONObject().put("options", JSONObject().put("alarm_control_panel", panel)), null)
        idle()
    }
    private fun dispatch(key: Int, window: PopupWindow) {
        window.contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        window.contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }
    private fun key(key: Int, window: PopupWindow = activity.shownDropdown()) {
        dispatch(key, window)
        idle()
    }
    private fun enter() {
        reply()
        key(KeyEvent.KEYCODE_0)
        expectedLength = 1
    }

    @Test fun stackedMenuStillAsksForTheAlarmsCode() {
        showAlarmButton(stacked = true)
        pick()
        enter()
        assertTrue(actions.isEmpty())
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("alarm_arm_away"), actions)
    }

    @Test fun aDismissedRowNeverCallsItsPickHandler() {
        val popup = HaDropdownPopup()
        fun show() {
            popup.options(anchor, ctx.theme, listOf("home" to "Home"), null, keepOpen = true) { actions.add(it) }
            idle()
        }
        show()
        val stale = activity.shownDropdown().dropdownRows().single()
        popup.dismiss()
        show()
        stale.performClick()
        assertTrue(actions.isEmpty())
        activity.shownDropdown().dropdownRows().single().performClick()
        assertEquals(listOf("home"), actions)
        popup.dismiss()
    }

    @Test fun aDismissedSelectionsLookupCannotActInAnotherOpening() {
        val old = pick()
        val stale = old.dropdownRows()[0]
        old.dismiss()
        val fresh = open()
        stale.performClick()
        reply(stored = true)
        assertEquals(1, lookups.size)
        assertSame(fresh, menu())
        assertTrue(actions.isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test fun onlyTheLastSelectionMayUseTheAnswer() {
        val window = pick()
        window.dropdownRows()[0].performClick()
        reply(stored = true)
        assertTrue(actions.isEmpty())
        reply(1, stored = true)
        assertEquals(listOf("alarm_arm_home"), actions)
    }

    @Test fun aNewPanelCannotUseAnotherPanelsPendingChoice() {
        pick()
        store.forget(setOf(id))
        store.putLocal(EntityState("alarm_control_panel.other", "disarmed", mapOf("supported_features" to 55)))
        reply(stored = true)
        assertTrue(actions.isEmpty())
        assertNull(menu())
    }

    @Test fun replacedSocketDuringLookupCannotSend() {
        pick()
        connection = Any()
        reply(stored = true)
        assertTrue(actions.isEmpty())
        assertNull(menu())
    }

    @Test fun disconnectNotificationImmediatelyInvalidatesTheSelection() {
        val window = pick()
        enter()
        checkNotNull(listener)(false)
        key(KeyEvent.KEYCODE_ENTER, window)
        assertTrue(notices.single().contains("alarm_control_panel/alarm_arm_away"))
        assertTrue(actions.isEmpty())
        assertNull(menu())
    }

    @Test fun reconnectBeforeTheListenerRunsCannotSubmit() {
        panel("pending")
        val window = pick(5)
        enter()
        epoch++
        key(KeyEvent.KEYCODE_ENTER, window)
        assertTrue(actions.isEmpty())
        assertNull(menu())
        assertTrue(notices.single().contains("alarm_control_panel/alarm_disarm"))
        // The connection changed. Only a fresh choice and fresh entry may use it.
        pick(5)
        reply(1)
        key(KeyEvent.KEYCODE_ENTER)
        assertTrue(actions.isEmpty())
        key(KeyEvent.KEYCODE_0)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("alarm_disarm"), actions)
        assertEquals(1, notices.size)
    }

    @Test fun reconnectBetweenValidationAndEnqueueDropsTheCallAndClosesThePad() {
        val window = pick()
        enter()
        reconnectAtSend = true
        key(KeyEvent.KEYCODE_ENTER, window)
        assertTrue(!reconnectAtSend)
        assertNull(menu())
        assertTrue(actions.isEmpty())
        assertTrue(outcomes.isEmpty())
    }

    @Test fun disappearingPanelCannotArm() {
        pick()
        store.forget(setOf(id))
        reply(stored = true)
        assertTrue(actions.isEmpty())
        assertNull(menu())
    }

    @Test fun changedProtectionOrStateInvalidatesALookup() {
        val changes = listOf({ panel(required = false) }, { panel(format = "text") }, { panel("pending") }, { panel(features = 1) })
        for ((i, change) in changes.withIndex()) {
            panel()
            idle()
            pick()
            change()
            reply(i, stored = true)
            assertNull(menu())
            assertTrue(actions.isEmpty())
        }
    }

    @Test fun invalidatedKeypadClosesWithoutWaitingForSubmit() {
        pick()
        enter()
        panel("triggered")
        idle()
        assertNull(menu())
        assertTrue(actions.isEmpty())
    }

    @Test fun disarmSurvivesTheEndOfTheEntryDelay() {
        panel("pending", required = false)
        pick(5)
        enter()
        panel("triggered", required = false)
        idle()
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("alarm_disarm"), actions)
        assertEquals("triggered", store[id]?.state)
        assertTrue(notices.isEmpty())
        // The alarm has not yet reported disarmed. A new disarm is a new request.
        outcomes.single()(ServiceCallOutcome.ACCEPTED)
        idle()
        pick(5)
        reply(1)
        key(KeyEvent.KEYCODE_0)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("alarm_disarm", "alarm_disarm"), actions)
    }

    @Test fun disarmCanFinishLookingUpADefaultAfterTheAlarmStarts() {
        panel("pending")
        pick(5)
        panel("triggered")
        reply(stored = true)
        assertEquals(listOf("alarm_disarm"), actions)
    }

    @Test fun aBubbleDisarmCannotUseAnAlarmThatJustBecameUnavailable() {
        panel("unknown")
        val window = pick(5)
        enter()
        panel("unavailable")
        key(KeyEvent.KEYCODE_ENTER, window)
        assertTrue(actions.isEmpty())
        assertNull(menu())
        assertTrue(notices.single().contains("alarm_control_panel/alarm_disarm"))
    }

    @Test fun unknownOffersDisarmAndUnavailableCannotOpenAMenu() {
        panel("unknown")
        pick(5)
        enter()
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("alarm_disarm"), actions)
        panel("unavailable")
        idle()
        anchor.performClick()
        idle()
        assertNull(menu())
        assertEquals(1, actions.size)
    }

    @Test fun unknownStopsTakingAKeypadCodeWhenTheAlarmDisarmsOrGoesOffline() {
        for (state in listOf("disarmed", "unavailable")) {
            panel("unknown")
            pick(5)
            reply(lookups.lastIndex)
            key(KeyEvent.KEYCODE_0)
            panel(state)
            idle()
            assertNull(menu())
            assertTrue(actions.isEmpty())
            assertEquals(if (state == "unavailable") 1 else 0, notices.size)
        }
    }

    @Test fun unavailabilityClosesEvenTheDisarmKeypad() {
        panel("pending")
        pick(5)
        enter()
        panel("unavailable")
        idle()
        assertNull(menu())
        assertTrue(actions.isEmpty())
    }

    @Test fun disarmedClosesEvenTheDisarmKeypad() {
        panel("pending")
        pick(5)
        enter()
        panel()
        idle()
        assertNull(menu())
        assertTrue(actions.isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test fun formatChangesBeforeSubmitCannotSlipThrough() {
        val window = pick()
        enter()
        panel(format = "text")
        key(KeyEvent.KEYCODE_ENTER, window)
        assertTrue(notices.single().contains("alarm_control_panel/alarm_arm_away"))
        assertNull(menu())
        assertTrue(actions.isEmpty())
    }

    @Test fun unsupportedOrCurrentSelectionsNeverSend() {
        panel(features = 2)
        idle()
        val menu = open()
        assertEquals(2, menu.dropdownRows().size)
        menu.dropdownRows().last().performClick()
        assertTrue(actions.isEmpty())
        assertTrue(lookups.isEmpty())
        assertNull(menu())
    }

    @Test fun eachChoiceUsesItsOwnServiceAndNeverOptimisticallySelectsIt() {
        val expected = listOf("alarm_arm_home", "alarm_arm_away", "alarm_arm_night", "alarm_arm_vacation", "alarm_arm_custom_bypass", "alarm_disarm")
        for (i in expected.indices) {
            val from = if (i == 5) "armed_away" else "disarmed"
            panel(from, format = null)
            idle()
            val window = pick(i)
            assertEquals(from, store[id]?.state)
            assertEquals(expected.take(i + 1), actions)
            assertTrue(window.dropdownRows()[if (i == 5) 1 else 5].isSelected)
            outcomes[i](ServiceCallOutcome.ACCEPTED)
            idle()
            assertNull(menu())
        }
        assertTrue(lookups.isEmpty())
    }

    @Test fun emptyCodeFormatSkipsThePromptForArmAndDisarm() {
        panel(format = "")
        pick()
        assertEquals(listOf("alarm_arm_away"), actions)
        outcomes.single()(ServiceCallOutcome.ACCEPTED)
        idle()
        panel("armed_away", format = "")
        pick(5)
        assertEquals(listOf("alarm_arm_away", "alarm_disarm"), actions)
        assertTrue(lookups.isEmpty())
    }

    @Test fun textCodeOpensOnlyMoreInfo() {
        panel(format = "text")
        pick()
        assertEquals(listOf("info $id"), actions)
        assertTrue(lookups.isEmpty())
        assertNull(menu())
    }

    @Test fun aSecondDisarmDoesNotWaitForTheFirstServiceReply() {
        panel("armed_home", format = null)
        val window = pick(5)
        window.dropdownRows()[5].performClick()
        assertEquals(listOf("alarm_disarm", "alarm_disarm"), actions)
        outcomes.first()(ServiceCallOutcome.ACCEPTED)
        idle()
        assertSame(window, menu())
        outcomes.last()(ServiceCallOutcome.ACCEPTED)
        idle()
        assertNull(menu())
    }

    @Test fun aRepeatedDisarmWithADefaultStillChecksForTheCodeAgain() {
        panel("triggered")
        val window = pick(5)
        reply(stored = true)
        window.dropdownRows()[5].performClick()
        assertEquals(2, lookups.size)
        outcomes.single()(ServiceCallOutcome.ACCEPTED)
        idle()
        assertSame(window, menu())
        reply(1)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("alarm_disarm"), actions)
        key(KeyEvent.KEYCODE_0)
        expectedLength = 1
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("alarm_disarm", "alarm_disarm"), actions)
    }

    @Test fun unprotectedArmSendsOnceAndWaitsForConfirmation() {
        panel(required = false)
        val window = pick()
        window.dropdownRows()[1].performClick()
        assertTrue(lookups.isEmpty())
        assertEquals(listOf("alarm_arm_away"), actions)
        assertEquals("disarmed", store[id]?.state)
        assertSame(window, menu())
        outcomes.single()(ServiceCallOutcome.ACCEPTED)
        idle()
        assertNull(menu())
    }

    @Test fun timeoutIgnoresLateDefaultAndAllowsManualEntry() {
        pick()
        ShadowLooper.idleMainLooper(1600, TimeUnit.MILLISECONDS)
        reply(stored = true)
        assertTrue(actions.isEmpty())
        key(KeyEvent.KEYCODE_0)
        expectedLength = 1
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("alarm_arm_away"), actions)
    }

    @Test fun deniedLookupBackAndEmptySubmit() {
        val window = pick()
        lookups.single()(false, null, JSONObject().put("code", "unauthorized"))
        idle()
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_0)
        key(KeyEvent.KEYCODE_DEL)
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_DEL)
        assertSame(window, menu())
        assertEquals(6, window.dropdownRows().size)
        assertTrue(actions.isEmpty())
    }

    @Test fun lostConnectionAndLateCallbacksDoNotAffectNextOpening() {
        val old = pick()
        enter()
        val down = checkNotNull(listener)
        connection = null
        down(false)
        idle()
        assertNull(menu())
        assertNull(listener)
        connection = Any()
        val fresh = open()
        down(false)
        key(KeyEvent.KEYCODE_ENTER, old)
        assertSame(fresh, menu())
        assertEquals(1, notices.size)
        assertTrue(actions.isEmpty())
    }

    @Test fun detachedAnchorEndsTheOpening() {
        pick()
        activity.setContentView(View(activity))
        reply(stored = true)
        assertNull(menu())
        assertNull(listener)
        assertTrue(actions.isEmpty())
    }

    @Test fun noRetryOnUnknownOrAfterReopening() {
        pick()
        enter()
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_ENTER)
        outcomes.single()(ServiceCallOutcome.UNKNOWN)
        idle()
        assertNull(menu())
        assertEquals(listOf("alarm_arm_away"), actions)
        pick().dismiss()
        reply(1, stored = true)
        assertEquals(1, actions.size)
    }

    @Test fun oldResultCannotCloseNewKeypad() {
        val first = pick()
        enter()
        key(KeyEvent.KEYCODE_ENTER)
        first.dismiss()
        val second = pick(0)
        reply(1)
        outcomes.single()(ServiceCallOutcome.ACCEPTED)
        idle()
        assertSame(second, menu())
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(1, actions.size)
    }

    @Test fun refusalForgetsDigitsAndNeedsFreshEntry() {
        pick()
        enter()
        repeat(18) { key(KeyEvent.KEYCODE_1) }
        expectedLength = 16
        key(KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.KEYCODE_ENTER)
        val window = activity.shownDropdown()
        outcomes.single()(ServiceCallOutcome.REFUSED)
        // Queue the presses immediately behind the reply. Draining the animation frames first can
        // advance Robolectric's clock through the whole shake.
        var attempted = false
        ctx.main.post {
            dispatch(KeyEvent.KEYCODE_0, window)
            dispatch(KeyEvent.KEYCODE_ENTER, window)
            attempted = true
        }
        ShadowLooper.idleMainLooper(410, TimeUnit.MILLISECONDS)
        assertTrue(attempted)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(1, actions.size)
        expectedLength = 1
        key(KeyEvent.KEYCODE_0)
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(2, actions.size)
    }

    @Test fun theKeypadStillFitsAboveABottomTriggerAndReadsLeftToRightOnARightToLeftPage() {
        HaLocale.set(before.copy(language = "he"), notify = false)
        fun top(v: View) = IntArray(2).also(v::getLocationOnScreen)[1]
        val host = activity.window.decorView
        anchor.translationY += top(host) + host.height - 5 - top(anchor) - anchor.height
        val window = pick()
        val surface = (window.contentView as HaDropdown).surface
        assertTrue(top(surface) + surface.height <= top(anchor) + 2)
        reply()
        assertSame(window, menu())
        assertTrue(top(surface) + surface.height <= top(anchor) + 2)
        val pad = surface.getChildAt(0) as ViewGroup
        assertEquals(View.LAYOUT_DIRECTION_LTR, pad.layoutDirection)
        assertTrue(pad.getChildAt(2).left < pad.getChildAt(3).left)
        assertEquals(pad.height, surface.height)
    }

    @Test fun theEnteredDigitsNeverBecomeAValueOnTheView() {
        val window = pick()
        reply()
        val pad = (window.contentView as HaDropdown).surface.getChildAt(0) as ViewGroup
        assertTrue(!pad.isSaveEnabled)
        val display = (0 until pad.childCount).map { pad.getChildAt(it) }.single {
            it.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val empty = display.contentDescription
        assertTrue(!empty.isNullOrBlank())
        assertEquals(empty, pad.contentDescription)
        assertTrue(pad.isFocusableInTouchMode && !pad.isClickable)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val tap = MotionEvent.obtain(0, 0, action, 1f, 1f, 0)
            assertTrue(pad.dispatchTouchEvent(tap))
            tap.recycle()
        }
        assertSame(window, menu())
        assertEquals(empty, display.contentDescription)
        assertTrue(actions.isEmpty())
        val digits = (2..10).map { pad.getChildAt(it) as ViewGroup } + (pad.getChildAt(12) as ViewGroup)
        assertEquals("1234567890".map { it.toString() }, digits.map { it.contentDescription })
        for (button in digits) {
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, button.getChildAt(0).importantForAccessibility)
        }
        val manager = shadowOf(activity.getSystemService(AccessibilityManager::class.java))
        manager.setEnabled(true)
        val before = manager.sentAccessibilityEvents.size
        // The printed keys stay in the tree. Only the masked display's count may change.
        fun labels() = dev.glassworks.engine.vitro.parity.ParityViews.all(window.contentView).map {
            (it as? TextView)?.text?.toString() to if (it === display) null else it.contentDescription?.toString()
        }.toList()
        val original = labels()
        fun checkCount(count: Int) {
            idle()
            assertEquals(View.INVISIBLE, pad.getChildAt(0).visibility)
            assertTrue(original == labels())
            assertTrue(display.contentDescription == "$empty $count")
            assertTrue(manager.sentAccessibilityEvents.drop(before).none { event ->
                event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT &&
                    ('0' in event.text.joinToString("") || '0' in (event.contentDescription ?: ""))
            })
        }
        val zero = digits.last()
        zero.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun sendAccessibilityEvent(host: View, eventType: Int) {
                if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) fail("A click would repeat the key name")
                super.sendAccessibilityEvent(host, eventType)
            }
        }
        zero.performClick()
        checkCount(1)
        key(KeyEvent.KEYCODE_0)
        checkCount(2)
        key(KeyEvent.KEYCODE_DEL)
        checkCount(1)
        window.dismiss()
        idle()
        assertEquals(empty, display.contentDescription)
        manager.setEnabled(false)
        assertTrue(actions.isEmpty())
    }

    @Test fun escapeAndOutsideTapWipeTheEntry() {
        for (i in 0..1) {
            val window = pick()
            reply(i)
            key(KeyEvent.KEYCODE_0)
            if (i == 0) key(KeyEvent.KEYCODE_ESCAPE, window) else window.contentView.performClick()
            idle()
            assertNull(menu())
            assertNull(listener)
            key(KeyEvent.KEYCODE_ENTER, window)
            assertTrue(actions.isEmpty())
        }
    }

    @Test @Config(qualifiers = "mdpi") fun keysAtMdpi() = bounds()
    @Test @Config(qualifiers = "tvdpi") fun keysAtTvdpi() = bounds()
    @Test @Config(qualifiers = "hdpi") fun keysAtHdpi() = bounds()
    @Test @Config(qualifiers = "xhdpi") fun keysAtXhdpi() = bounds()
    @Test @Config(qualifiers = "420dpi") fun keysAt420dpi() = bounds()

    private fun bounds() {
        val window = pick()
        reply()
        val dropdown = window.contentView as HaDropdown
        val pad = dropdown.surface.getChildAt(0) as ViewGroup
        val keys = (0 until pad.childCount).map { pad.getChildAt(it) }.filter { it.isClickable }
        assertEquals(12, keys.size)
        for ((i, key) in keys.withIndex()) {
            assertEquals(52f * ctx.dp, key.width.toFloat(), 1f)
            assertEquals(52f * ctx.dp, key.height.toFloat(), 1f)
            assertEquals((i % 3 - 1) * 62 * ctx.dp, key.left + key.width / 2f - pad.width / 2f, 2f)
            assertEquals((i / 3 + 1) * 62 * ctx.dp, key.top.toFloat(), 1f)
        }
        keys.last().performClick()
        assertTrue(actions.isEmpty())
        keys[10].performClick()
        expectedLength = 1
        keys.last().performClick()
        assertEquals(listOf("alarm_arm_away"), actions)
    }
}
