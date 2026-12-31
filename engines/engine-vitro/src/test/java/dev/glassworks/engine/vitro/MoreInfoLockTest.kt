/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.animation.ObjectAnimator
import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaControlButton
import dev.glassworks.engine.vitro.cards.HaControlSwitchView
import dev.glassworks.engine.vitro.cards.MoreInfoLockView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.TextControlButton
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The sheet's lock dialog as HA's `more-info-lock` draws it (#1908, frontend 20261125.1): `ha-state-control-lock-toggle`
 * (only HA can confirm the locked position), `callProtectedLockService` (a `code_format` asks for the code unless
 * the registry has a default one), the Open button's confirm and done states, and the jammed and unknown states.
 * Codes here are made up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoLockTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    /** The services the sheet called, each with the callback that answers it. */
    private val calls = ArrayList<Pair<String, (Boolean) -> Unit>>()
    private val deferred = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
    private var delayRegistry = false
    private var entry: JSONObject? = JSONObject().put("entity_id", LOCK).put("options", JSONObject())

    @After fun tearDown() {
        HaDisplay.reset()
        HaCodeDialog.lastView = null
        HaCodeDialog.lastShown = null
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        callServiceThen = { domain, service, data, _, done -> calls += "$domain.$service ${data?.toString()}" to done },
        callWs = { msg, done ->
            if (msg.optString("type") == "config/entity_registry/get") {
                if (delayRegistry) deferred += done else done(entry != null, entry, null)
            }
        },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun idle() = ShadowLooper.idleMainLooper()
    private fun sent() = calls.map { it.first }

    private fun open(state: String, vararg attrs: Pair<String, Any?>): MoreInfoSheet {
        store.putLocal(EntityState(LOCK, state, mapOf("friendly_name" to "Front door") + attrs))
        val sheet = MoreInfoSheet(ctx()) {}
        activity.setContentView(sheet)
        sheet.show(LOCK)
        idle()
        return sheet
    }

    private fun MoreInfoSheet.switch() = all(this).filterIsInstance<HaControlSwitchView>().single { it.isShown }
    private fun HaControlSwitchView.onTop() = getChildAt(0).top == paddingTop

    @Test
    fun acceptingLockWithoutAStateCannotOfferUnlockEvenAfterRefresh() {
        val sheet = open("unlocked")
        val switch = sheet.switch()
        switch.performClick()
        calls.single().second(true)
        idle()
        assertFalse(switch.onTop())
        assertFalse(switch.createAccessibilityNodeInfo().isChecked)
        assertEquals("mdi:progress-clock", switch.icon.icon)
        assertEquals("Lock", switch.contentDescription)
        ShadowLooper.idleMainLooper(31, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("mdi:lock-open-variant", switch.icon.icon)
        assertFalse(switch.createAccessibilityNodeInfo().isChecked)
        switch.performClick()
        val lock = """lock.lock {"entity_id":"$LOCK"}"""
        assertEquals(listOf(lock, lock), sent())
    }

    @Test
    fun aNewLockRequestOwnsItsTimeoutAndOnlyLockedChecksTheSwitch() {
        val switch = open("unlocked").switch()
        switch.performClick()
        ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS)
        switch.performClick()
        calls.first().second(false)
        ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("mdi:progress-clock", switch.icon.icon)
        assertEquals(listOf("lock.lock", "lock.lock"), sent().map { it.substringBefore(' ') })
        store.putLocal(EntityState(LOCK, "locking", emptyMap()))
        idle()
        assertTrue("HA reports locking at the top", switch.onTop())
        assertFalse(switch.createAccessibilityNodeInfo().isChecked)
        assertEquals("mdi:lock-clock", switch.icon.icon)
        store.putLocal(EntityState(LOCK, "locked", emptyMap()))
        ShadowLooper.idleMainLooper(11, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(switch.onTop())
        assertTrue(switch.createAccessibilityNodeInfo().isChecked)
        assertEquals("Unlock", switch.contentDescription)
    }

    @Test
    fun refusingUnlockWhileLockingRestoresTheMovingClock() {
        val switch = open("locking").switch()
        assertTrue(switch.onTop())
        assertEquals("Unlock", switch.contentDescription)
        switch.performClick()
        idle()
        assertEquals(listOf("""lock.unlock {"entity_id":"$LOCK"}"""), sent())
        assertFalse(switch.onTop())
        calls.single().second(false)
        idle()
        assertTrue(switch.onTop())
        assertFalse(switch.createAccessibilityNodeInfo().isChecked)
        assertEquals("mdi:lock-clock", switch.icon.icon)
    }

    @Test
    fun aRefusedLockClearsItsWaitImmediately() {
        val switch = open("unlocked").switch()
        switch.performClick()
        assertEquals("mdi:progress-clock", switch.icon.icon)
        calls.single().second(false)
        idle()
        assertEquals("mdi:lock-open-variant", switch.icon.icon)
        assertFalse(switch.onTop())
    }

    @Test
    fun unlockOffersLockAtOnceAndARefusalRestoresTheReportedState() {
        val sheet = open("locked")
        val switch = sheet.switch()
        assertEquals("Unlock", switch.contentDescription)
        assertTrue("locked: the button on top", switch.onTop())
        switch.performClick()
        idle()
        assertEquals(listOf("""lock.unlock {"entity_id":"$LOCK"}"""), sent())
        // `_isOn` moved; the lock's state is HA's to change.
        assertFalse(switch.onTop())
        assertEquals("Lock", switch.contentDescription)
        assertEquals("locked", store[LOCK]!!.state)
        // The call failed: the switch goes back (the try/catch `_turnOff` means to have).
        calls.last().second(false)
        idle()
        assertTrue(switch.onTop())
        // A new state from HA decides it again.
        store.putLocal(EntityState(LOCK, "unlocked", mapOf("friendly_name" to "Front door")))
        idle()
        assertFalse(sheet.switch().onTop())
    }

    @Test
    fun twoRefusalsRestoreHaStateInEitherReplyOrder() {
        for (order in listOf(listOf(0, 1), listOf(1, 0))) {
            calls.clear()
            val sheet = open("locked")
            sheet.switch().performClick()
            sheet.switch().performClick()
            assertEquals(listOf("lock.unlock", "lock.lock"), sent().map { it.substringBefore(' ') })
            for (index in order) {
                calls[index].second(false)
                idle()
                assertEquals("Unlock", sheet.switch().contentDescription)
            }
        }
    }

    @Test
    fun anOlderRegistryAnswerCannotDispatchAfterANewerAction() {
        delayRegistry = true
        val sheet = open("locked", "code_format" to "^\\d{4}$")
        sheet.switch().performClick()
        sheet.switch().performClick()
        val reply = JSONObject("""{"options":{"lock":{"default_code":"4321"}}}""")
        deferred.reversed().forEach { it(true, reply, null) }
        idle()
        assertEquals(listOf("""lock.lock {"entity_id":"$LOCK"}"""), sent())
    }

    @Test
    fun aLateFontKeepsTheCodePromptConnectedToTheLock() {
        val sheet = open("locked", "code_format" to "^\\d{4}$")
        sheet.switch().performClick()
        idle()
        val prompt = HaCodeDialog.lastView!!
        prompt.codeInput.setText("1234")
        sheet.rebuildForFonts()
        ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(calls.isEmpty())
        prompt.submitButton!!.performClick()
        idle()
        assertEquals(listOf("""lock.unlock {"entity_id":"$LOCK","code":"1234"}"""), sent())
    }

    @Test
    fun aCodePromptFromAReplacedSheetCannotSendItsAction() {
        val sheet = open("locked", "code_format" to "^\\d{4}$")
        sheet.switch().performClick()
        idle()
        val prompt = HaCodeDialog.lastView!!
        val replacement = open("unlocked")
        replacement.switch().performClick()
        prompt.codeInput.setText("1234")
        prompt.submitButton!!.performClick()
        idle()
        assertEquals(listOf("""lock.lock {"entity_id":"$LOCK"}"""), sent())
    }

    @Test
    fun unavailableLocksRejectEvenRetainedJammedAndUnknownButtons() = checkRetainedButtons {
        store.putLocal(EntityState(LOCK, "unavailable", mapOf("friendly_name" to "Front door")))
    }

    @Test
    fun dismissedSheetsDisableJammedAndUnknownButtons() = checkRetainedButtons { it.dismiss() }

    private fun checkRetainedButtons(deactivate: (MoreInfoSheet) -> Unit) {
        for (state in listOf("jammed", "unknown")) {
            val sheet = open(state)
            val buttons = all(sheet).filter { it.isShown && (it is TextControlButton || it is HaControlButton) }
            assertEquals(2, buttons.size)
            deactivate(sheet)
            idle()
            buttons.forEach { it.performClick() }
            idle()
            assertTrue("$state sent a service", calls.isEmpty())
            assertTrue("$state left a button enabled", buttons.none { it.isEnabled })
        }
    }

    @Test
    fun anUnchangedReconnectSnapshotStillResetsTheLocalSwitch() {
        val sheet = open("locked")
        sheet.switch().performClick()
        idle()
        assertEquals("Lock", sheet.switch().contentDescription)
        val snapshot = JSONObject("""{"a":{"$LOCK":{"s":"locked","a":{"friendly_name":"Front door"}}}}""")
        assertTrue(store.applyCompressedEvent(snapshot, snapshotScope = setOf(LOCK)).isEmpty())
        assertTrue(store.markSnapshot(setOf(LOCK)))
        idle()
        assertEquals("Unlock", sheet.switch().contentDescription)
    }

    @Test
    fun aLateFailureDoesNotUndoANewerStateFromHomeAssistant() {
        val sheet = open("locked")
        sheet.switch().performClick()
        store.putLocal(EntityState(LOCK, "unlocked", mapOf("friendly_name" to "Front door")))
        idle()
        calls.single().second(false)
        idle()
        assertEquals("Lock", sheet.switch().contentDescription)
    }

    @Test
    fun anEmptyCodeFormatNeedsNoPrompt() {
        val sheet = open("unlocked", "code_format" to "")
        sheet.switch().performClick()
        idle()
        assertNull(HaCodeDialog.lastView)
        assertEquals(listOf("""lock.lock {"entity_id":"$LOCK"}"""), sent())
    }

    @Test
    fun aLockWithACodeFormatAsksForItsCodeUnlessItHasADefaultOne() {
        val sheet = open("locked", "code_format" to "^\\d{4}$")
        sheet.switch().performClick()
        idle()
        // HA's text code dialog, titled and confirmed with the service's name.
        val dialog = HaCodeDialog.lastView!!
        assertFalse(dialog.numeric)
        assertEquals("Unlock", dialog.submitButton!!.contentDescription)
        assertTrue("nothing sent before the code", calls.isEmpty())
        dialog.codeInput.setText("1234")
        dialog.submitButton!!.performClick()
        idle()
        assertEquals(listOf("""lock.unlock {"entity_id":"$LOCK","code":"1234"}"""), sent())
        // Cancelled: nothing is sent, and the switch goes back.
        calls.clear()
        store.putLocal(EntityState(LOCK, "locked", mapOf("friendly_name" to "Front door", "code_format" to "^\\d{4}$")))
        idle()
        val switch = sheet.switch()
        switch.performClick()
        idle()
        HaCodeDialog.lastShown!!.cancel()
        idle()
        assertTrue(calls.isEmpty())
        assertTrue(switch.onTop())
        // A default code in the registry entry: no dialog, and no code sent (the integration uses its own).
        entry = JSONObject("""{"entity_id": "$LOCK", "options": {"lock": {"default_code": "4321"}}}""")
        HaCodeDialog.lastView = null
        switch.performClick()
        idle()
        assertNull(HaCodeDialog.lastView)
        assertEquals(listOf("""lock.unlock {"entity_id":"$LOCK"}"""), sent())
    }

    @Test
    fun theOpenButtonAsksOnceThenSaysDone() {
        val sheet = open("locked", "supported_features" to 1)
        val button = all(sheet).filterIsInstance<TextControlButton>().single { it.isShown }
        assertEquals("Open door", button.contentDescription)
        button.performClick()
        idle()
        assertEquals("Really open?", button.contentDescription)
        assertTrue("the first tap only arms it", calls.isEmpty())
        // Unconfirmed for 5 s: back to normal.
        ShadowLooper.idleMainLooper(5_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("Open door", button.contentDescription)
        button.performClick()
        button.performClick()
        idle()
        assertTrue("a fast double tap: nobody has read the question yet", calls.isEmpty())
        assertEquals("Really open?", button.contentDescription)
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        button.performClick()
        idle()
        assertEquals(listOf("""lock.open {"entity_id":"$LOCK"}"""), sent())
        assertTrue("Done" in texts(sheet))
        assertFalse(button.isShown)
        ShadowLooper.idleMainLooper(2_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(button.isShown)
        assertEquals("Open door", button.contentDescription)
        // `canOpen`: not while open or opening, unlocking or locking (unless the state is assumed).
        store.putLocal(EntityState(LOCK, "unlocking", mapOf("friendly_name" to "Front door", "supported_features" to 1)))
        idle()
        assertFalse(all(sheet).filterIsInstance<TextControlButton>().single { it.isShown }.isEnabled)
        store.putLocal(EntityState(LOCK, "unlocking", mapOf("friendly_name" to "Front door", "supported_features" to 1, "assumed_state" to true)))
        idle()
        assertTrue(all(sheet).filterIsInstance<TextControlButton>().single { it.isShown }.isEnabled)
        // Without OPEN: no button.
        val plain = open("locked")
        assertTrue(all(plain).filterIsInstance<TextControlButton>().none { it.isShown })
    }

    @Test
    fun theOpenButtonIsDoneOnlyOnceTheCallWentOut() {
        val sheet = open("locked", "supported_features" to 1, "code_format" to "^\\d{4}$")
        val button = all(sheet).filterIsInstance<TextControlButton>().single { it.isShown }
        fun toTheCode() {
            button.performClick()
            ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            button.performClick()
            idle()
            assertFalse("not done while it asks for the code", "Done" in texts(sheet))
        }
        toTheCode()
        HaCodeDialog.lastShown!!.cancel()
        idle()
        assertTrue(calls.isEmpty())
        assertFalse("Done" in texts(sheet))
        assertEquals("Open door", button.contentDescription)
        toTheCode()
        HaCodeDialog.lastView!!.codeInput.setText("1234")
        HaCodeDialog.lastView!!.submitButton!!.performClick()
        idle()
        assertEquals(listOf("""lock.open {"entity_id":"$LOCK","code":"1234"}"""), sent())
        assertTrue("Done" in texts(sheet))
    }

    @Test
    fun movingAndJammedLocksPulseUntilTheStateSettles() {
        val sheet = open("locking")
        // Robolectric caps infinite repeats and can finish the animation while the sheet opens.
        // Seek the real animator to HA's halfway keyframe before checking which view faded.
        fun halfway() {
            val view = all(sheet).filterIsInstance<MoreInfoLockView>().single()
            val pulse = MoreInfoLockView::class.java.getDeclaredField("pulse").apply { isAccessible = true }.get(view) as? ObjectAnimator
            checkNotNull(pulse) { "no status pulse" }
            assertEquals(1_000L, pulse.duration)
            if (!pulse.isStarted) pulse.start()
            pulse.currentPlayTime = 500L
        }
        fun change(state: String) {
            store.putLocal(EntityState(LOCK, state, mapOf("friendly_name" to "Front door")))
            idle()
        }
        for (state in listOf("locking", "unlocking")) {
            change(state)
            assertEquals("$state position", state == "locking", sheet.switch().onTop())
            halfway()
            val icon = all(sheet.switch()).filterIsInstance<MdiIconView>().single()
            assertEquals("$state pulses", 0f, icon.alpha, 0.01f)
            change("locked")
            assertEquals(1f, icon.alpha, 0f)
        }
        change("jammed")
        halfway()
        val status = all(sheet).filterIsInstance<MdiIconView>().single { it.isShown && it.width > sheet.resources.displayMetrics.density * 70 }
        assertEquals("the whole jammed circle pulses", 0f, (status.parent as View).alpha, 0.01f)
        change("locked")
        assertEquals(1f, (status.parent as View).alpha, 0f)
    }

    @Test
    fun aJammedLockShowsItsStateAndOffersUnlockAndLock() {
        val sheet = open("jammed")
        assertTrue("no switch", all(sheet).filterIsInstance<HaControlSwitchView>().none { it.isShown })
        val buttons = all(sheet).filterIsInstance<TextControlButton>().filter { it.isShown }
        assertEquals(listOf("Unlock", "Lock"), buttons.map { it.contentDescription })
        buttons[0].performClick()
        buttons[1].performClick()
        idle()
        assertEquals(listOf("""lock.unlock {"entity_id":"$LOCK"}""", """lock.lock {"entity_id":"$LOCK"}"""), sent())
    }

    @Test
    fun anUnknownLockGetsLockAndUnlockButtons() {
        val sheet = open("unknown")
        assertTrue(all(sheet).filterIsInstance<HaControlSwitchView>().none { it.isShown })
        val buttons = all(sheet).filterIsInstance<HaControlButton>().filter { it.isShown }
        assertEquals(listOf("Lock", "Unlock"), buttons.map { it.contentDescription })
        buttons[1].performClick()
        idle()
        assertEquals(listOf("""lock.unlock {"entity_id":"$LOCK"}"""), sent())
    }

    @Test
    fun eitherUnknownStateActionCancelsOpenConfirmation() {
        val sheet = open("unknown", "supported_features" to 1)
        val openDoor = all(sheet).filterIsInstance<TextControlButton>().single { it.isShown }
        val actions = all(sheet).filterIsInstance<HaControlButton>().filter { it.isShown }
        assertEquals(2, actions.size)
        for (action in actions) {
            openDoor.performClick()
            assertEquals("Really open?", openDoor.contentDescription)
            action.performClick()
            idle()
            assertEquals("Open door", openDoor.contentDescription)
        }
        assertEquals(listOf("""lock.lock {"entity_id":"$LOCK"}""", """lock.unlock {"entity_id":"$LOCK"}"""), sent())
    }

    @Test
    fun anUnavailableLocksSwitchTakesNoTap() {
        val sheet = open("unavailable", "supported_features" to 1)
        val switch = sheet.switch()
        assertFalse(switch.isEnabled)
        switch.performClick()
        all(sheet).filterIsInstance<TextControlButton>().single { it.isShown }.performClick()
        idle()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aCoverOffersOnlyWhatItSupports() {
        // HA 2026.11's cover dialog (2026.12's is MoreInfoCoverTest's). Open and close only (no STOP, no SET_POSITION),
        // though it reports a position: ha-state-control-cover-toggle's switch, no slider.
        store.putLocal(EntityState("cover.garage", "open", mapOf("supported_features" to 3, "current_position" to 100)))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", "2026.11.3") }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val sheet = MoreInfoSheet(ctx) {}.also { it.show("cover.garage") }
        val described = all(sheet).mapNotNull { it.contentDescription?.toString() }
        assertEquals(View.VISIBLE, all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.HaControlSwitchView>().single().visibility)
        assertEquals("an open cover's switch closes it", true, "Close cover" in described)
        assertEquals(false, "Stop cover" in described)
        assertEquals(false, all(sheet).any { it is dev.glassworks.engine.vitro.cards.VerticalCoverSliderView })
    }

    private companion object {
        const val LOCK = "lock.front_door"
    }
}
