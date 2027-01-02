/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.app.Application
import android.content.Context
import android.os.Looper
import dev.glassworks.frame.SleepMode
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.screen.ScreenReason
import dev.glassworks.screen.ScreenSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.HomeAssistantEvent
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.SwitchEntity
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotificationsPaneTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = NotificationsPrefs(app.getSharedPreferences("notifications-test", Context.MODE_PRIVATE))
    private val hub = NotificationsHub()
    private val fired = mutableListOf<HomeAssistantEvent>()
    private val events = java.util.Collections.synchronizedList(mutableListOf<PanelEvent>())
    /** Runs before an event is recorded, on the emitting thread: a test forces an interleaving with it. */
    private var onEmit: ((PanelEvent) -> Unit)? = null
    private var published = 0
    private val screen = mutableListOf<String>()
    private val readable = mutableListOf<Boolean>()
    private val played = mutableListOf<Sound>()
    private var silenced = 0
    private var playFails = false
    /** Hold the play callbacks instead of calling them, as a sound still playing (or cut, never calling back). */
    private var holdDone = false
    private val pending = mutableListOf<() -> Unit>()
    private var t = 0L
    private val timers = mutableListOf<Triple<Long, () -> Unit, CompletableFuture<Unit>>>()
    /** Each raise to full volume, by its longest time, and how many are still up (MasterVolume.full ends once). */
    private val raised = mutableListOf<Long>()
    private var up = 0

    private val pane = NotificationsPane(
        PaneContext(
            app, { error("no prefs") },
            DeviceIdentity("test", "Test", "02:00:00:00:00:01", "x", "x", "x", "x", 0),
            publishStates = { published++ }, emit = { e -> onEmit?.invoke(e); events += e }, entitiesChanged = {}, sendEvent = { _, _ -> },
            fireEvent = { fired += it },
            build = AppBuild("1.0.0", 10000, debug = false),
        ),
        prefs, hub,
        screen = object : NotificationScreen {
            override fun wake() { screen += "wake" }
            override fun hold() { screen += "hold" }
            override fun release() { screen += "release" }
            override fun stayReadable(on: Boolean) { readable += on }
        },
        play = { s, done -> if (playFails) error("speaker failed"); played += s; if (holdDone) pending += done else done() },
        silence = { silenced++ },
        schedule = { ms, action -> CompletableFuture<Unit>().also { timers += Triple(ms, action, it) } as Future<*> },
        haBase = { "http://homeassistant.local:8123" },
        now = { t },
        fullVolume = { ms ->
            raised += ms
            up++
            var ended = false
            { if (!ended) { ended = true; up-- } }
        },
    )

    /** Calls the `notify` action as Home Assistant would, through the entity's own handler. */
    private fun notify(message: String, title: String = "", data: String = "") {
        val action = pane.entities().first { it.objectId == "notify" } as ApiAction
        val run = ApiAction::class.java.getDeclaredField("run").apply { isAccessible = true }.get(action)
        @Suppress("UNCHECKED_CAST")
        (run as (ActionCall) -> String?)(ActionCall(action, mapOf("message" to message, "title" to title, "data" to data), false))
    }

    private fun live(f: Triple<Long, () -> Unit, CompletableFuture<Unit>>) = !f.third.isCancelled

    @Test
    fun offItAnswersThatItIsOff() {
        val e = assertThrows(IllegalStateException::class.java) { notify("hi") }
        assertEquals("Notifications are off on this panel", e.message)
    }

    @Test
    fun onItShowsAndATapGoesToHomeAssistant() {
        pane.start()
        notify("Someone is at the door", "Doorbell", """{"tag":"doorbell","actions":[{"action":"open_gate","title":"Open"}]}""")
        val card = hub.state.cards.single()
        assertEquals("Doorbell", card.notification.title)
        assertEquals(listOf(Sound.CHIME), played)
        assertEquals(
            "music goes quiet, then comes back",
            listOf(PanelEvent.SpeakerClaimed(true, NotificationsPane.OWNER), PanelEvent.SpeakerClaimed(false, NotificationsPane.OWNER)),
            events,
        )
        hub.tapAction(card.id, "open_gate")
        assertEquals("esphome.notification_action", fired.single().event)
        assertEquals(mapOf("action" to "open_gate", "tag" to "doorbell"), fired.single().data)
        assertTrue(hub.state.cards.isEmpty())
    }

    /** Cards, an open page, a live activity, one put away in the list, and an alert that rings. */
    @Test
    fun theyGoWithWhoeverTheyWereFor() {
        pane.start()
        notify("The laundry is done", "Laundry")
        hub.dismiss(hub.state.cards.single().id)
        notify("Someone is at the door", "Doorbell", """{"tag":"doorbell","priority":"high"}""")
        notify("The front camera", data = """{"url":"/lovelace/0"}""")
        notify("Washing", data = """{"tag":"wash","live_update":true,"progress":30,"progress_max":100}""")
        notify("Water in the basement", data = """{"priority":"critical"}""")
        assertTrue(hub.state.list.size >= 4)
        pane.onEvent(PanelEvent.PersonLeft)
        assertTrue(hub.state.cards.isEmpty() && hub.state.list.isEmpty())
        assertEquals(null, hub.state.page)
        assertEquals("the alert is quiet", 1, silenced)
        notify("Hello", "New")
        assertEquals("what comes next is shown", "New", hub.state.list.single().notification.title)
    }

    @Test
    fun highHoldsTheScreenUntilItIsGone() {
        pane.start()
        notify("Garage door open", data = """{"priority":"high"}""")
        assertEquals(listOf("hold"), screen)
        assertTrue("at most 10 minutes", timers.any { it.first == NotificationsPane.HOLD_MAX_MS && live(it) })
        hub.dismiss(hub.state.cards.single().id)
        assertEquals(listOf("hold", "release"), screen)
    }

    /** CodeRabbit on #429: a high view that waits behind a normal one holds the screen when its turn comes. */
    @Test
    fun aQueuedHighViewHoldsTheScreenWhenItOpens() {
        pane.start()
        notify("Door", data = """{"tag":"door","url":"/door/0"}""")
        notify("Garage open", data = """{"priority":"high","url":"/garage/0"}""")
        assertEquals("the normal view keeps the screen; the waiting high one doesn't hold it", listOf("hold", "release"), screen)
        notify("clear_notification", data = """{"tag":"door"}""")
        assertEquals("/garage/0", hub.state.page?.notification?.url?.substringAfter("8123"))
        assertEquals(listOf("hold", "release", "hold"), screen)
        hub.dismiss(hub.state.page!!.id)
        assertEquals(listOf("hold", "release", "hold", "release"), screen)
    }

    @Test
    fun aHoldNobodyAnswersEndsAfterTenMinutes() {
        pane.start()
        notify("Garage door open", data = """{"priority":"high"}""")
        timers.first { it.first == NotificationsPane.HOLD_MAX_MS }.second()
        assertEquals(listOf("hold", "release"), screen)
        assertEquals("the card is still there", 1, hub.state.cards.size)
    }

    @Test
    fun aCriticalAlertWakesAgainDuringAnOlderHold() {
        pane.start()
        notify("Garage open", data = """{"priority":"high"}""")
        // Home Assistant can switch the display off while this card still holds it.
        holdDone = true
        notify("Water leak", data = """{"priority":"critical"}""")
        assertEquals(listOf("hold", "hold"), screen)
        assertEquals(Sound.ALERT, played.last())
        assertEquals(1, up)
        hub.dismiss(hub.state.cards.single { it.notification.priority == Priority.CRITICAL }.id)
        assertEquals(1, silenced)
        assertEquals(0, up)
        assertEquals("the garage card still holds the screen", listOf("hold", "hold"), screen)
        hub.clearAll()
        assertEquals(listOf("hold", "hold", "release"), screen)
        assertFalse(timers.any(::live))
    }

    @Test
    fun anOldHoldTimeoutCannotReleaseANewerAlert() {
        pane.start()
        notify("Garage open", data = """{"priority":"high","tag":"garage"}""")
        val old = timers.single { it.first == NotificationsPane.HOLD_MAX_MS }
        t = NotificationsPane.HOLD_MAX_MS - 1
        holdDone = true
        notify("Smoke", data = """{"priority":"critical","tag":"garage","timeout":10}""")
        t++
        old.second() // already waiting for the lock when the new hold canceled it
        assertFalse("the alert still holds the screen", "release" in screen)
        t += 10_000
        timers.single { it.first == 10_000L && live(it) }.second()
        assertTrue(hub.state.cards.isEmpty())
        assertEquals(1, screen.count { it == "release" })
        assertEquals(1, silenced)
        assertEquals(0, up)
        assertEquals(listOf(true, false, true, false), claims)
    }

    @Test
    fun theCriticalAlertRepeatsUntilAnswered() {
        pane.start()
        notify("Water leak", data = """{"priority":"critical"}""")
        assertEquals(listOf(Sound.ALERT), played)
        timers.last { it.first == NotificationsPane.ALERT_REPEAT_MS }.second()
        assertEquals(listOf(Sound.ALERT, Sound.ALERT), played)
        hub.dismiss(hub.state.cards.single().id)
        assertEquals(1, silenced)
        assertFalse("the next repeat is cancelled", live(timers.last { it.first == NotificationsPane.ALERT_REPEAT_MS }))
    }

    @Test
    fun theCriticalAlertPlaysAtFullVolumeOneSoundAtATime() {
        pane.start()
        notify("Washer done")
        assertTrue("a normal one plays at the panel's volume", raised.isEmpty())
        holdDone = true
        notify("Water leak", data = """{"priority":"critical"}""")
        val longest = (NotificationSounds.seconds(Sound.ALERT) * 1000).toLong() + NotificationsPane.RELEASE_SLACK_MS
        assertEquals("at most until its claim would go anyway", listOf(longest), raised)
        assertEquals(1, up)
        pending.removeAt(0)()
        assertEquals("the sound ended: the volume comes back", 0, up)
        timers.last { it.first == NotificationsPane.ALERT_REPEAT_MS }.second()
        assertEquals("the repeat raises it again", 2, raised.size)
        assertEquals(1, up)
        hub.dismiss(hub.state.cards.first { it.notification.priority == Priority.CRITICAL }.id)
        assertEquals("silenced mid-sound, it never calls back: the volume comes back now", 0, up)
    }

    @Test
    fun aSpeakerThatFailsPutsTheVolumeBack() {
        pane.start()
        playFails = true
        runCatching { notify("Water leak", data = """{"priority":"critical"}""") }
        assertEquals(1, raised.size)
        assertEquals(0, up)
    }

    @Test
    fun aSecondCriticalAlertSoundsEvenAtTheEndOfTheFirst() {
        pane.start()
        notify("Water leak", data = """{"priority":"critical","tag":"water"}""")
        val interval = NotificationsPane.ALERT_REPEAT_MS
        while (t + interval < NotificationsPane.ALERT_MAX_MS) {
            t += interval
            timers.last { it.first == interval }.second()
        }
        val stale = timers.last { it.first == interval }.second
        t = NotificationsPane.ALERT_MAX_MS - 1
        played.clear()
        notify("Smoke", data = """{"priority":"critical","tag":"smoke"}""")
        t++
        stale()
        assertEquals(listOf(Sound.ALERT), played)
        t += interval - 1
        timers.last { it.first == interval }.second()
        assertEquals(listOf(Sound.ALERT, Sound.ALERT), played)
        hub.dismiss(hub.state.cards.first().id)
        assertFalse("the old alert's two minutes are over", live(timers.last { it.first == interval }))
    }

    @Test
    fun aSilentReplacementStopsThePreviousCriticalSound() {
        pane.start()
        holdDone = true
        notify("Water leak", data = """{"priority":"critical","tag":"water"}""")
        val repeat = timers.single { it.first == NotificationsPane.ALERT_REPEAT_MS }
        notify("Acknowledged", data = """{"priority":"critical","tag":"water","sound":"none"}""")
        assertEquals(1, hub.state.cards.size)
        assertFalse(live(repeat))
        repeat.second()
        assertEquals(listOf(Sound.ALERT), played)
        assertEquals(1, silenced)
        assertEquals(0, up)
        assertEquals(listOf(true, false), claims)
    }

    @Test
    fun anAlertThatExpiresHandsBackOnlyTheOlderAlertsRemainingTime() {
        pane.start()
        notify("Water leak", data = """{"priority":"critical","sound":"doorbell"}""")
        t = NotificationsPane.ALERT_MAX_MS - 3_000
        notify("Smoke", data = """{"priority":"critical","timeout":2}""")
        t += 2_000
        timers.single { it.first == 2_000L && live(it) }.second()
        assertEquals(listOf(Sound.DOORBELL, Sound.ALERT, Sound.DOORBELL), played)
        t += NotificationsPane.ALERT_REPEAT_MS
        timers.last { it.first == NotificationsPane.ALERT_REPEAT_MS }.second()
        assertEquals(3, played.size)
    }

    @Test
    fun anOrdinaryChimeCannotInterruptAnAlertButCanReplaceIt() {
        pane.start()
        holdDone = true
        notify("Smoke", data = """{"priority":"critical","tag":"smoke"}""")
        notify("Washer done")
        assertEquals(listOf(Sound.ALERT), played)
        notify("All clear", data = """{"tag":"smoke"}""")
        assertEquals(listOf(Sound.ALERT, Sound.CHIME), played)
        assertEquals(0, up)
        pending.first()()
        assertEquals("a late alert callback leaves the chime alone", true, claims.last())
        pending.last()()
        assertFalse(claims.last())
    }

    @Test
    fun aRepeatDueAtExpiryDoesNotRingEvenBeforeTheCardIsRemoved() {
        pane.start()
        notify("Water leak", data = """{"priority":"critical","timeout":4}""")
        t = NotificationsPane.ALERT_REPEAT_MS
        timers.first { it.first == t }.second()
        assertEquals(listOf(Sound.ALERT), played)
    }

    @Test
    fun theCriticalAlertStopsAfterTwoMinutes() {
        pane.start()
        notify("Water leak", data = """{"priority":"critical"}""")
        t = NotificationsPane.ALERT_MAX_MS
        timers.last { it.first == NotificationsPane.ALERT_REPEAT_MS }.second()
        assertEquals(listOf(Sound.ALERT), played)
    }

    @Test
    fun doNotDisturbFromHomeAssistant() {
        pane.start()
        val dnd = pane.entities().first { it.objectId == "do_not_disturb" } as SwitchEntity
        dnd.command(ProtoMessage(ProtoWriter().bool(2, true).toByteArray()))
        assertTrue(prefs.doNotDisturb)
        assertTrue(hub.state.doNotDisturb)
        assertEquals(1, published)
        notify("Washer done")
        assertTrue("held", hub.state.cards.isEmpty())
        assertTrue(played.isEmpty())
        assertEquals(1, hub.state.list.size)
        dnd.command(ProtoMessage(ProtoWriter().bool(2, false).toByteArray()))
    }

    @Test
    fun stoppedItShowsNothingAndLetsGo() {
        pane.start()
        notify("Garage door open", data = """{"priority":"high","timeout":60}""")
        pane.stop()
        assertTrue(hub.state.cards.isEmpty())
        assertFalse(hub.running)
        assertEquals(listOf("hold", "release"), screen)
        assertFalse("no timer left running", timers.any(::live))
        assertThrows(IllegalStateException::class.java) { notify("hi") }
    }

    @Test
    fun theTestNotification() {
        assertFalse("off: nothing to send to", hub.sendTest())
        pane.start()
        assertTrue(hub.sendTest())
        assertEquals(NotificationsHub.TEST_TITLE, hub.state.cards.single().notification.title)
    }

    /** #518: the page's test is a button (the Manage page runs it too), and the list it shows is the link's twin. */
    @Test
    fun theTestFromTheSettingsPageAndTheListItShowsIn() {
        val d = NotificationsDefinition(app.getSharedPreferences("notifications-test", Context.MODE_PRIVATE), hub, { null }, now = { t })
        d.switch.on = true
        fun groups() = d.settings().single().items.filterIsInstance<SettingsItem.Group>()
        val send = groups().first { it.title == "Try it" }.items.single() as SettingsItem.Action
        assertEquals("Send" to "", send.label to send.detail())
        val said = mutableListOf<String?>()
        send.run { said += it }
        assertEquals("on, not running yet: says so", listOf<String?>(NotificationsDefinition.NOT_RUNNING), said)
        pane.start()
        send.run { said += it }
        assertEquals(null, said.last())
        assertEquals(NotificationsHub.TEST_TITLE, hub.state.cards.single().notification.title)

        val link = groups().first { it.title == "Interruptions" }.items.filterIsInstance<SettingsItem.Link>().single()
        val listed = SettingsChange.twinOf(link).filterIsInstance<SettingsItem.Info>().map { it.title() to it.detail() }
        assertEquals(listOf(NotificationsHub.TEST_TITLE to "${NotificationsHub.TEST_MESSAGE} · now"), listed)
        assertTrue("nothing to change in it", SettingsChange.changeable(d.settings().single()).none { it.first.startsWith("Interruptions/${link.title}/") })
    }

    /** CodeRabbit on #228: "alert" on a normal one plays once and isn't cut off. */
    @Test
    fun theAlertSoundOnANormalOnePlaysOnce() {
        pane.start()
        notify("Oven", data = """{"sound":"alert"}""")
        assertEquals(listOf(Sound.ALERT), played)
        assertEquals("not silenced by the next render", 0, silenced)
        assertFalse("no repeat", timers.any { it.first == NotificationsPane.ALERT_REPEAT_MS })
    }

    /** CodeRabbit on #228: a repeat already due when the pane stops doesn't ring again. */
    @Test
    fun aRepeatDueAtStopDoesNotRing() {
        pane.start()
        notify("Water leak", data = """{"priority":"critical"}""")
        val repeat = timers.last { it.first == NotificationsPane.ALERT_REPEAT_MS }.second
        pane.stop()
        repeat()
        assertEquals(listOf(Sound.ALERT), played)
    }

    /** CodeRabbit on #228: a call that got the center just before stop() doesn't put cards back. */
    @Test
    fun aLateCallAfterStopShowsNothing() {
        pane.start()
        val center = NotificationsPane::class.java.getDeclaredField("center").apply { isAccessible = true }.get(pane) as NotificationCenter
        pane.stop()
        val e = assertThrows(IllegalStateException::class.java) { center.handle("late", "Late", """{"priority":"critical"}""") }
        assertEquals("Notifications are off on this panel", e.message)
        assertTrue(hub.state.cards.isEmpty())
        assertTrue("no sound started after stop", played.isEmpty())
        assertEquals("no screen hold after stop", emptyList<String>(), screen)
    }

    /** CodeRabbit on #228: a test sent while the pane stops answers false instead of throwing on the UI thread. */
    @Test
    fun aTestWhileThePaneStopsIsFalse() {
        pane.start()
        val center = NotificationsPane::class.java.getDeclaredField("center").apply { isAccessible = true }.get(pane) as NotificationCenter
        center.close() // the switch's thread got there first
        assertFalse(hub.sendTest())
        assertTrue(hub.state.cards.isEmpty())
    }

    /** CodeRabbit on #228: only the center being closed means "off"; a failing output still gets through. */
    @Test
    fun aFailingOutputDuringATestIsNotOff() {
        var revealed = false
        hub.onReveal = { revealed = true }
        pane.start()
        playFails = true
        val e = assertThrows(IllegalStateException::class.java) { hub.sendTest() }
        assertEquals("speaker failed", e.message)
        assertFalse("nothing revealed for a test that failed", revealed)
    }

    private val claims get() = events.filterIsInstance<PanelEvent.SpeakerClaimed>().map { it.claimed }

    /** Verifier L1: dismissing a ringing critical alert lets the music back, once; the cut sound's late end changes nothing. */
    @Test
    fun dismissingTheAlertReleasesTheSpeaker() {
        holdDone = true
        pane.start()
        notify("Water leak", data = """{"priority":"critical"}""")
        assertEquals(listOf(true), claims)
        hub.dismiss(hub.state.cards.single().id)
        assertEquals(1, silenced)
        assertEquals(listOf(true, false), claims)
        pending.forEach { it() }
        assertEquals("a late end of the cut sound doesn't release twice", listOf(true, false), claims)
    }

    /** Verifier L1: stopping the pane mid-sound lets the music back. */
    @Test
    fun stoppingMidSoundReleasesTheSpeaker() {
        holdDone = true
        pane.start()
        notify("Washer done")
        pane.stop()
        assertEquals(listOf(true, false), claims)
    }

    /** Verifier L1: with two sounds overlapping, the older one's end doesn't bring the music back under the newer one. */
    @Test
    fun anOlderSoundsEndDoesNotReleaseANewerOne() {
        holdDone = true
        pane.start()
        notify("Washer done", data = """{"tag":"washer"}""")
        notify("Dryer done", data = """{"tag":"dryer"}""")
        assertEquals("one claim for both", listOf(true), claims)
        pending[0]()
        assertEquals(listOf(true), claims)
        pending[1]()
        assertEquals(listOf(true, false), claims)
    }

    /** Verifier L1: a sound cut short somewhere else (the shared player's cancel) never calls back; the fallback lets go. */
    @Test
    fun aSoundThatNeverEndsIsReleasedAfterItsLength() {
        holdDone = true
        pane.start()
        notify("Washer done")
        val fallback = timers.single { it.first == 1_000L + NotificationsPane.RELEASE_SLACK_MS }
        fallback.second()
        assertEquals(listOf(true, false), claims)
    }

    /** Verifier: with Do not disturb on, a pane turned off shows no pill; and DND changed while off doesn't bring it back. */
    @Test
    fun offShowsNoDoNotDisturbPill() {
        pane.start()
        val dnd = pane.entities().first { it.objectId == "do_not_disturb" } as SwitchEntity
        dnd.command(ProtoMessage(ProtoWriter().bool(2, true).toByteArray()))
        assertTrue(hub.state.doNotDisturb)
        pane.stop()
        assertFalse(hub.state.doNotDisturb)
        dnd.command(ProtoMessage(ProtoWriter().bool(2, false).toByteArray()))
        dnd.command(ProtoMessage(ProtoWriter().bool(2, true).toByteArray()))
        assertFalse("still nothing while off", hub.state.doNotDisturb)
        pane.start()
        assertTrue("back on: the pill comes back", hub.state.doNotDisturb)
    }

    /**
     * Verifier N1: a release on another thread that lands while a sound claims the speaker (render's
     * silenced path, via a dismiss or a timeout) must come after the claim's emit, never before it: the
     * music must not end up ducked with nothing left to let it go.
     */
    @Test
    fun aReleaseDuringTheClaimComesAfterIt() {
        holdDone = true
        pane.start()
        val release = NotificationsPane::class.java.getDeclaredMethod("releaseSpeaker", Integer::class.java).apply { isAccessible = true }
        var other: Thread? = null
        onEmit = { e ->
            if (e == PanelEvent.SpeakerClaimed(true, NotificationsPane.OWNER) && other == null) {
                other = Thread { release.invoke(pane, null) }.apply { start(); join(300) }
            }
        }
        notify("Washer done")
        other!!.join(5_000)
        assertEquals("claimed, then let go: the music comes back", listOf(true, false), claims)
        pending.forEach { it() }
        assertEquals("the sound's own end changes nothing after", listOf(true, false), claims)
    }

    /** Verifier N3: a wake that doesn't ask to pass night dimming is a plain wake, not a hold. */
    @Test
    fun aPlainWakeIsNotAHold() {
        pane.start()
        val outputs = NotificationsPane::class.java.getDeclaredField("outputs").apply { isAccessible = true }.get(pane) as NotificationOutputs
        outputs.wake(overNight = false)
        assertEquals(listOf("wake"), screen)
        outputs.wake(overNight = true)
        assertEquals(listOf("wake", "hold"), screen)
    }

    /** Root decision on #228: DND turned on with a high one up lets its hold on the screen go; a critical one keeps it. */
    @Test
    fun doNotDisturbOnReleasesAHighOnesHoldButNotACriticalOnes() {
        pane.start()
        val dnd = pane.entities().first { it.objectId == "do_not_disturb" } as SwitchEntity
        notify("Garage door open", data = """{"priority":"high"}""")
        assertEquals(listOf("hold"), screen)
        dnd.command(ProtoMessage(ProtoWriter().bool(2, true).toByteArray()))
        assertEquals("the high one is held now: the screen goes", listOf("hold", "release"), screen)
        assertTrue(hub.state.cards.isEmpty())
        assertEquals(1, hub.state.list.size)

        dnd.command(ProtoMessage(ProtoWriter().bool(2, false).toByteArray()))
        notify("Water leak", data = """{"priority":"critical","tag":"leak"}""")
        assertEquals(listOf("hold", "release", "hold"), screen)
        dnd.command(ProtoMessage(ProtoWriter().bool(2, true).toByteArray()))
        assertEquals("critical keeps the screen", listOf("hold", "release", "hold"), screen)
        assertEquals(listOf("Water leak"), hub.state.cards.map { it.notification.message })
        dnd.command(ProtoMessage(ProtoWriter().bool(2, false).toByteArray()))
    }

    @Test
    fun anAlertPastTenMinutesStaysReadableOnADimMirrorUntilItEnds() {
        val settings = object : ScreenSettings {
            override var autoBrightness = false
            override var manualBrightness = 0.05f
            override var screenMode = "presence"
            override val wakeOnApproach = true
            override var idleOffSec = 30
            override val presenceRangeM = 0f
            override val minBrightness = 0.1f
            override var maxBrightness = 1f
            override var screenOffByRequest = false
        }
        val policy = ScreenPolicy(
            null, null, admin = Application::class.java, settings = { settings },
            logTag = "Test.Screen", wakeLockTag = "test:wake", sleepMode = SleepMode.BACKLIGHT_OFF,
        )
        policy.start(app)
        var window = -1f
        policy.onBrightness = { window = it }
        val localHub = NotificationsHub()
        val localTimers = mutableListOf<Triple<Long, () -> Unit, CompletableFuture<Unit>>>()
        val mirrorPane = NotificationsPane(
            PaneContext(
                app, { error("no prefs") },
                DeviceIdentity("test", "Test", "02:00:00:00:00:01", "x", "x", "x", "x", 0),
                publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
                fireEvent = {},
                build = AppBuild("1.0.0", 10000, debug = false),
            ),
            prefs, localHub,
            screen = object : NotificationScreen {
                override fun wake() = policy.wake(ScreenReason.NOTIFICATION)
                override fun hold() = policy.hold(ScreenReason.NOTIFICATION)
                override fun release() = policy.release(ScreenReason.NOTIFICATION)
                override fun stayReadable(on: Boolean) = policy.stayReadable(ScreenReason.NOTIFICATION, on, keepOn = false)
            },
            play = { _, done -> done() },
            silence = {},
            schedule = { ms, action -> CompletableFuture<Unit>().also { localTimers += Triple(ms, action, it) } as Future<*> },
            haBase = { "http://homeassistant.local:8123" },
            now = { t },
        )
        fun send(message: String, data: String = "") {
            val action = mirrorPane.entities().first { it.objectId == "notify" } as ApiAction
            val run = ApiAction::class.java.getDeclaredField("run").apply { isAccessible = true }.get(action)
            @Suppress("UNCHECKED_CAST")
            (run as (ActionCall) -> String?)(ActionCall(action, mapOf("message" to message, "title" to "", "data" to data), false))
        }
        try {
            assertEquals(0.05f, window, 0f)
            mirrorPane.start()

            // Past the 10-minute hold while still awake: stays at 10%, then returns to 5% on dismiss.
            send("Garage door open", """{"priority":"high"}""")
            assertEquals(0.1f, window, 0f)
            assertTrue(policy.held)
            localTimers.last { it.first == NotificationsPane.HOLD_MAX_MS && live(it) }.second()
            assertFalse("ten-minute hold ended", policy.held)
            assertTrue("panel is still awake", policy.screenOn)
            assertEquals("alert still visible stays readable", 0.1f, window, 0f)

            // The ten-minute keep-awake cap still lets idle sleep turn a Mirror black.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(35))
            assertTrue("Mirror went to blackout sleep", policy.blackout)
            assertEquals("black Mirror stays black", 0f, window, 0f)
            policy.wake(ScreenReason.shard("presence"))
            assertEquals("waking while alert is still up keeps 10%", 0.1f, window, 0f)
            localHub.dismiss(localHub.state.cards.single().id)
            assertEquals("alert dismissed: back to 5%", 0.05f, window, 0f)

            // Timed out: returns to 5%.
            send("Door open", """{"priority":"high","timeout":30}""")
            assertEquals(0.1f, window, 0f)
            t += 30_000
            localTimers.last { it.first == 30_000L && live(it) }.second()
            assertEquals("alert timed out: back to 5%", 0.05f, window, 0f)

            // Replaced by a non-urgent notification with the same tag: returns to 5%.
            send("Garage open", """{"priority":"high","tag":"garage"}""")
            assertEquals(0.1f, window, 0f)
            send("Garage closed", """{"priority":"normal","tag":"garage"}""")
            assertEquals("alert replaced by normal: back to 5%", 0.05f, window, 0f)

            // Cleared while sleeping: black Mirror stays black, and wakes back at 5%.
            send("Leak", """{"priority":"critical","tag":"leak"}""")
            assertEquals(0.1f, window, 0f)
            policy.sleep(ScreenReason.HOME_ASSISTANT)
            assertEquals(0f, window, 0f)
            send("clear_notification", """{"tag":"leak"}""")
            assertEquals("clearing while asleep keeps blackout", 0f, window, 0f)
            policy.wake(ScreenReason.HOME_ASSISTANT)
            assertEquals("wakes back at 5%", 0.05f, window, 0f)

            // Second alert arriving while the first is up keeps 10% until the last urgent alert leaves.
            send("Leak 1", """{"priority":"critical","tag":"leak1"}""")
            send("Leak 2", """{"priority":"critical","tag":"leak2"}""")
            assertEquals(0.1f, window, 0f)
            localHub.dismiss(localHub.state.cards.first { it.notification.message == "Leak 1" }.id)
            assertEquals("second alert still up keeps 10%", 0.1f, window, 0f)
            localTimers.last { it.first == NotificationsPane.HOLD_MAX_MS && live(it) }.second()
            assertFalse("second alert ten-minute hold ended", policy.held)
            assertEquals("second alert past ten minutes still stays at 10%", 0.1f, window, 0f)
            localHub.dismiss(localHub.state.cards.first { it.notification.message == "Leak 2" }.id)
            assertEquals("last alert dismissed: back to 5%", 0.05f, window, 0f)

            // Pane stopped/removed while alert is visible: returns to 5%.
            send("Alarm", """{"priority":"critical"}""")
            assertEquals(0.1f, window, 0f)
            mirrorPane.stop()
            assertEquals("pane stopped: back to 5%", 0.05f, window, 0f)
        } finally {
            mirrorPane.stop()
            policy.stop()
        }
    }
}
