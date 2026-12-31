package dev.glassworks.radio.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.pane.SettingsItem
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.HelperFacts
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ZigbeeStack
import dev.glassworks.radio.radioDefinition
import dev.glassworks.radio.ui.RadioFollowUp.Request
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The settings menu's radio card around a role switch: the tapped role stays lit while it asks (#2827), a confirmed
 * switch shows as starting until the agent reports it (#2823), and the backup the agent waits for is asked for by
 * itself, once, with Cancel going back (#2821). The Manage page's twin offers the backup only while the agent waits.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class RadioSwitchFlowTest {

    private fun facts(mode: RadioMode, status: String = "ok ${mode.label}: listening", from: RadioMode? = null) =
        RadioFollowUp.Facts(mode, status, HelperFacts(true, 4), ZigbeeStack.AQARA, null, null, "http://homeassistant.local:8123", "192.0.2.10", switchedFrom = from)

    private val coordinator = facts(RadioMode.ZIGBEE_TCP)
    private val waiting = facts(RadioMode.ZIGBEE_ROUTER, "applying ${RadioMode.ZIGBEE_ROUTER.label}: confirm ZHA/Z2M backup in Settings", from = RadioMode.ZIGBEE_TCP)

    private class Host {
        val asks = ArrayList<Pair<RadioFollowUp.Ask, (Boolean?) -> Unit>>()
        val sent = ArrayList<Request>()
        val dialog = RadioDialog(Mockup.activity())
        val view = RadioSectionView(dialog.context).apply {
            onAsk = { a, answer ->
                asks += a to answer
                dialog.show(a, onDismiss = { answer(null) }) { answer(it) }
            }
            onDismissAsk = dialog::dismiss
            onRun = { r, done -> sent += r; done(null) }
        }
        val root = LinearLayout(view.panel.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(view.tiles); addView(view.panel)
            (view.panel.context as android.app.Activity).setContentView(this)
        }

        fun tap(description: String) {
            val v = all(view.tiles).first { it.contentDescription == description }
            assertTrue(v.performClick())
        }

        fun press(text: String) {
            assertTrue(all(root).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == text }.performClick())
        }

        fun texts(): List<String> = all(root).filter { it.isShown }.filterIsInstance<TextView>().map { it.text.toString() }

        private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    }

    @Test fun theTappedRoleStaysLitWhileItAsksAndGoesBackOnCancel() {
        val h = Host()
        h.view.bind(coordinator)
        h.tap("Zigbee Repeater")
        assertEquals(1, h.asks.size)
        assertEquals(RadioMode.ZIGBEE_ROUTER, h.view.tiles.chosen)
        // The page's refresh while the question is open: the tapped role stays lit behind it.
        h.view.bind(coordinator)
        h.view.bind(coordinator)
        assertEquals(RadioMode.ZIGBEE_ROUTER, h.view.tiles.chosen)
        h.asks.single().second(false)
        assertEquals(RadioMode.ZIGBEE_TCP, h.view.tiles.chosen)
        assertTrue("Cancel sends nothing", h.sent.isEmpty())
    }

    @Test fun aConfirmedSwitchShowsAsStartingUntilTheAgentReportsTheNewMode() {
        val h = Host()
        h.view.bind(coordinator)
        h.tap("Zigbee Repeater")
        h.asks.single().second(true)
        assertEquals(listOf<Request>(Request.Mode(RadioMode.ZIGBEE_ROUTER)), h.sent)
        // The radio took it; its agent still reports the old mode for a moment. Never the old role's card in between.
        h.view.bind(facts(RadioMode.ZIGBEE_ROUTER, "ok ${RadioMode.ZIGBEE_TCP.label}: listening (wanted ${RadioMode.ZIGBEE_ROUTER.label})"))
        assertEquals(RadioMode.ZIGBEE_ROUTER, h.view.tiles.chosen)
        assertTrue(h.texts().toString(), h.texts().any { it.startsWith("Starting ") } && "Starting" in h.texts())
        assertFalse(h.texts().toString(), RadioFollowUp.Health.WAITING.label in h.texts() || RadioFollowUp.Health.RUNNING.label in h.texts())
        h.view.bind(facts(RadioMode.ZIGBEE_ROUTER, "applying ${RadioMode.ZIGBEE_ROUTER.label}: checking radio firmware"))
        assertTrue(h.texts().toString(), "Checking radio firmware" in h.texts())
        h.view.bind(facts(RadioMode.ZIGBEE_ROUTER, "ok ${RadioMode.ZIGBEE_ROUTER.label}: not in a network"))
        assertEquals(null, h.view.flow.switching)
        assertFalse(h.texts().toString(), h.texts().any { it.startsWith("Starting ") })
    }

    @Test fun anErrorForThePreviousRoleEndsStartingAndShowsTheReason() {
        val h = Host()
        h.view.bind(coordinator)
        h.tap("Zigbee Repeater")
        h.asks.single().second(true)
        val error = "error ${coordinator.mode.label}: UART busy (wanted ${waiting.mode.label})"
        h.view.bind(waiting.copy(status = error))
        assertEquals(null, h.view.flow.switching)
        assertTrue("Wait a moment and try again. The radio is busy." in h.texts())
        assertFalse(error in h.texts())
        h.press(h.texts().single { it.startsWith("How does this work?") })
        assertTrue(error in h.texts())
        h.view.bind(waiting.copy(status = "ok ${waiting.mode.label}: not in a network"))
        assertFalse(error in h.texts())
        assertFalse(h.texts().any { it.startsWith("Starting") })
    }

    @Test fun aRefusedSwitchNeverStarts() {
        val h = Host()
        h.view.bind(coordinator)
        h.view.onRun = { _, done -> done("Role unavailable") }
        h.tap("Zigbee Repeater")
        h.asks.single().second(true)
        assertEquals(null, h.view.flow.switching)
        assertTrue(h.texts().toString(), "Role unavailable" in h.texts())
        assertFalse(h.texts().any { it.startsWith("Starting") })
        h.press("Dismiss")
        assertFalse("Role unavailable" in h.texts())
    }

    @Test fun confirmationElsewhereClosesTheQuestionAndALateCancelDoesNothing() {
        val h = Host()
        h.view.bind(waiting)
        assertTrue(h.dialog.isOpen)
        val answer = h.asks.single().second
        h.view.bind(waiting.copy(status = "applying ${waiting.mode.label}: uploading router"))
        assertFalse(h.dialog.isOpen)
        assertEquals(null, h.view.flow.asking)
        answer(false)
        assertTrue(h.sent.isEmpty())
    }

    @Test fun anOldAnswerCannotCancelANewWait() {
        val h = Host()
        h.view.bind(waiting)
        val old = h.asks.single().second
        h.view.bind(facts(RadioMode.THREAD, "applying ${RadioMode.THREAD.label}: confirm ZHA/Z2M backup in Settings", RadioMode.OFF))
        old(false)
        assertTrue(h.sent.isEmpty())
        assertEquals(Request.Backup(RadioMode.THREAD, RadioMode.OFF), h.view.flow.asking?.request)
    }

    @Test fun cancelAfterRestartLeavesTheSwitchWaiting() {
        val h = Host()
        h.view.bind(waiting.copy(switchedFrom = null))
        h.asks.single().second(false)
        assertTrue(h.sent.isEmpty())
        assertTrue(h.texts().toString(), "Continue…" in h.texts())
    }

    @Test fun theBackupIsAskedForByItselfOnceAndCancelGoesBack() {
        val h = Host()
        h.view.bind(waiting)
        val (a, answer) = h.asks.single()
        assertEquals(Request.Backup(RadioMode.ZIGBEE_ROUTER, RadioMode.ZIGBEE_TCP), a.request)
        h.view.bind(waiting)
        assertEquals("one question per wait", 1, h.asks.size)
        answer(false)
        assertEquals(listOf<Request>(Request.Mode(RadioMode.ZIGBEE_TCP, cancelBackupFor = waiting.mode)), h.sent)
        // The agent's status lags the switch back: no new question, and the way back shows as starting.
        h.view.bind(waiting.copy(mode = RadioMode.ZIGBEE_TCP))
        h.view.bind(waiting.copy(mode = RadioMode.ZIGBEE_TCP))
        assertEquals(1, h.asks.size)
        assertEquals(RadioMode.ZIGBEE_TCP, h.view.flow.switching)
        assertTrue(h.texts().toString(), h.texts().any { it.startsWith("Starting ") })
    }

    @Test fun backLeavesTheSwitchWaitingAndTheCardAsksAgain() {
        val h = Host()
        h.view.bind(waiting)
        h.asks.single().second(null) // Back, or the menu closed
        assertTrue("closing answers nothing", h.sent.isEmpty())
        h.view.bind(waiting)
        assertEquals("not asked again by itself", 1, h.asks.size)
        assertTrue(h.texts().toString(), "Waiting" in h.texts())
        h.press("Continue…")
        assertEquals(2, h.asks.size)
        h.asks.last().second(true)
        assertEquals(listOf<Request>(Request.Backup(RadioMode.ZIGBEE_ROUTER, RadioMode.ZIGBEE_TCP)), h.sent)
        // A confirm on its way: no question while the agent's status still says it waits.
        h.view.bind(waiting)
        assertEquals(2, h.asks.size)
    }

    @Test fun theManagePageOffersTheBackupOnlyWhileTheAgentWaits() {
        val app = RuntimeEnvironment.getApplication()
        fun backup(f: RadioFollowUp.Facts) = RadioTwin.items(radioDefinition(app, FixedReadout(f, running = true)))
            .filterIsInstance<SettingsItem.Action>().filter { it.title == RadioTwin.BACKUP_TITLE }
        assertTrue(backup(coordinator).isEmpty())
        assertTrue(backup(facts(RadioMode.ZIGBEE_ROUTER, "applying ${RadioMode.ZIGBEE_ROUTER.label}: checking radio firmware")).isEmpty())
        val sent = ArrayList<Request>()
        val def = radioDefinition(app, FixedReadout(waiting, running = true))
        val item = RadioTwin.items(def) { r, done -> sent += r; done(null) }.filterIsInstance<SettingsItem.Action>().single { it.title == RadioTwin.BACKUP_TITLE }
        assertEquals(RadioTwin.BACKUP_BUTTON, item.label)
        assertTrue(item.needsCode)
        assertEquals(RadioFollowUp.ask(RadioFollowUp.backupRequest(waiting), waiting)!!.title, item.confirm!!.title)
        assertFalse(item.confirm!!.detail.contains("Cancel goes back"))
        var answer: String? = "unanswered"
        item.run { answer = it }
        assertEquals(null, answer)
        assertEquals(listOf<Request>(Request.Backup(RadioMode.ZIGBEE_ROUTER, null)), sent)
    }
}
