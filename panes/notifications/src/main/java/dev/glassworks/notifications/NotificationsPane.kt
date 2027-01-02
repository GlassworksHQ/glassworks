/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.HomeAssistantEvent
import java.util.concurrent.Future

/** What the pane asks of the screen. The app runs these on the main thread ([dev.glassworks.screen.ScreenPolicy.hold]). */
interface NotificationScreen {
    /** Turn the screen on, as for any other reason; night dimming and the idle timeout apply. */
    fun wake()

    /** Wake the screen and keep it on at the day's brightness, past night dimming. */
    fun hold()
    fun release()

    /** Lift a dim screen while an alert is visible, without keeping it awake ([dev.glassworks.screen.ScreenPolicy.stayReadable]). */
    fun stayReadable(on: Boolean)
}

/**
 * The notifications pane (#118): Home Assistant calls `esphome.<panel>_notify`, the panel shows it over
 * the dashboard (the overlay reads [hub]), plays its sound, and reports a tapped button as the bus
 * event `esphome.notification_action`.
 *
 * - Its entities stay while it is off (#67), so the action answers "Notifications are off on this
 *   panel" instead of disappearing from Home Assistant.
 * - A high or critical notification holds the screen ([NotificationScreen.hold]) until no urgent one
 *   is up, and at most [HOLD_MAX_MS]: a notification nobody answers doesn't keep a bedroom lit all night.
 * - The newest audible critical alert repeats every [ALERT_REPEAT_MS]. Each one gets at most
 *   [ALERT_MAX_MS] from its own arrival in which to start a sound, even if it comes back into view.
 * - Sounds claim the speaker ([PanelEvent.SpeakerClaimed]), so music goes quiet meanwhile. The claim
 *   and its release are emitted under the pane's lock, in the order they happen. One claim
 *   covers overlapping sounds, and it is let go when the newest sound ends, when the alert is
 *   silenced or the pane stops, or at the latest [RELEASE_SLACK_MS] after the sound should have
 *   ended: a sound cut short (`TtsPlayer.cancel`) never calls back. [stop] lets the speaker go and
 *   silences the alert, but a chime or doorbell already playing ends by itself (at most 3 s).
 *
 * - The critical alert plays at full volume, even muted ([fullVolume]), one sound at a time: the volume comes back
 *   when the sound ends or is silenced, and at the latest when its claim would be let go anyway.
 *
 * [play] plays one sound and calls back when it ended; [silence] cuts it.
 */
class NotificationsPane(
    private val ctx: PaneContext,
    private val prefs: NotificationsPrefs,
    private val hub: NotificationsHub,
    private val screen: NotificationScreen,
    private val play: (Sound, onDone: () -> Unit) -> Unit,
    private val silence: () -> Unit,
    private val schedule: (delayMs: Long, action: () -> Unit) -> Future<*>,
    private val haBase: () -> String?,
    private val now: () -> Long,
    /** Whether the panel's screen takes a tap (the frame's input). */
    private val touch: () -> Boolean = { true },
    /**
     * Raises the panel's volume to full for at most the given time; the call it returns puts it back
     * ([dev.glassworks.audio.MasterVolume.full]). None: the alert plays at the panel's volume.
     */
    private val fullVolume: (maxMs: Long) -> () -> Unit = { {} },
) : Pane, dev.glassworks.pane.DoNotDisturb {
    override val doNotDisturb: Boolean get() = prefs.doNotDisturb

    override val id = "notifications" // ID; tools/size reads this literal

    private val lock = Any()
    private var center: NotificationCenter? = null
    private var readable = false
    /** The open view that holds the screen, so a view that waited in the queue takes the hold when it opens. */
    private var heldView: Long? = null
    private var holdTimer: Future<*>? = null
    private var holdGen = 0
    private var alertTimer: Future<*>? = null
    private var alertId: Long? = null
    /** Bumped by [stopAlert], so a repeat already waiting for the lock knows it is stale. */
    private var alertGen = 0
    /** The speaker claim ([sound]): held now, its generation, and the fallback that lets it go. */
    private var claimed = false
    private var claimGen = 0
    private var claimTimer: Future<*>? = null
    /** Puts the volume back after the alert's sound now playing at full; null while none does. */
    private var lowerVolume: (() -> Unit)? = null

    private val entities = NotificationEntities(
        onNotify = { m, t, d ->
            val c = synchronized(lock) { center } ?: throw IllegalStateException(NotificationCenter.OFF)
            c.handle(m, t, d)
        },
        getDoNotDisturb = { prefs.doNotDisturb },
        setDoNotDisturb = { on ->
            prefs.doNotDisturb = on
            // Off, the pane shows nothing, not even Do not disturb's pill; start() publishes it again.
            synchronized(lock) { if (center != null) hub.update { it.copy(doNotDisturb = on) } }
            // Outside the pane's lock: the center renders under its own, then takes the pane's.
            synchronized(lock) { center }?.doNotDisturbChanged(on)
            ctx.publishStates()
        },
    )

    override fun entities(): List<ApiEntity> = entities.all

    private val outputs = object : NotificationOutputs {
        // The center always renders the result of a post under the same lock. Wait for that
        // snapshot to tell whether a one-off chime replaces an alert or would interrupt it.
        private var chime: Sound? = null

        override fun play(sound: Sound, critical: Boolean) {
            if (!critical) chime = sound
        }

        override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) {
            val once = chime
            chime = null
            val urgent = (cards + listOfNotNull(page)).any { it.delivery.overNight }
            val urgentView = page?.takeIf { it.delivery.overNight }?.id
            val audible = cards.firstOrNull { it.notification.priority == Priority.CRITICAL && it.notification.sound != Sound.NONE }
            synchronized(lock) {
                // Under the pane's lock, as Do not disturb's publish: neither overwrites the other with an older state.
                hub.publish(NotificationsHub.State(cards, page, list, prefs.doNotDisturb))
                // A high view that waited behind another opens now: it holds the screen, as it would have on arrival.
                if (urgentView != null && urgentView != heldView) holdScreen()
                heldView = urgentView
                if (!urgent) releaseScreen()
                setReadable(urgent)
                if (audible?.id != alertId) {
                    stopAlert()
                    alertId = audible?.id
                    if (audible != null) ring(audible, alertGen)
                }
                if (once != null && alertTimer == null) sound(once)
            }
        }

        override fun wake(overNight: Boolean) {
            // Past night dimming only for one that asks for it; otherwise a plain wake.
            if (overNight) synchronized(lock) { holdScreen(arrival = true) } else screen.wake()
        }
    }

    private fun sound(s: Sound, loud: Boolean = false) {
        // Claim, emit and arm the fallback in one step under the lock, and release the same way: the
        // emits then reach the other panes in the order the claim changed, so a release can't land
        // between a claim and its emit and leave the music ducked with nothing to let it go (#228, N1).
        val gen = synchronized(lock) {
            claimTimer?.cancel(false)
            if (!claimed) {
                claimed = true
                ctx.emit(PanelEvent.SpeakerClaimed(true, OWNER))
            }
            val g = ++claimGen
            val ms = (NotificationSounds.seconds(s) * 1000).toLong() + RELEASE_SLACK_MS
            claimTimer = schedule(ms) { releaseSpeaker(g) }
            if (loud) { lowerVolume?.invoke(); lowerVolume = fullVolume(ms) }
            g
        }
        val lower = if (loud) synchronized(lock) { lowerVolume } else null
        // Released already before it starts (dismissed meanwhile): it plays unducked, and its end is ignored.
        try {
            play(s) { lower?.invoke(); releaseSpeaker(gen) }
        } catch (e: Throwable) {
            lower?.invoke()
            releaseSpeaker(gen)
            throw e
        }
    }

    /**
     * Lets go of the speaker: for [gen], only if no newer sound took the claim since (an older sound's
     * end, delivered while a newer one plays, must not bring the music back under it); null: now.
     */
    private fun releaseSpeaker(gen: Int? = null) = synchronized(lock) {
        if (!claimed || (gen != null && gen != claimGen)) return@synchronized
        claimed = false
        claimGen++
        claimTimer?.cancel(false)
        claimTimer = null
        ctx.emit(PanelEvent.SpeakerClaimed(false, OWNER))
    }

    override fun start() {
        val c = NotificationCenter(
            NotificationStore(now), outputs,
            report = { r -> ctx.fireEvent(HomeAssistantEvent(ActionReport.EVENT, r.data)) },
            doNotDisturb = { prefs.doNotDisturb }, haBase = haBase, now = now, schedule = schedule, touch = touch,
        )
        synchronized(lock) { center = c }
        hub.attach(c)
        hub.publish(NotificationsHub.State(doNotDisturb = prefs.doNotDisturb))
    }

    override fun stop() {
        val c = synchronized(lock) { center.also { center = null } } ?: return
        // Close first, without the pane's lock: it waits for a notify call in flight (which may take the
        // pane's lock for its sound or screen), and nothing starts after it. Then undo what it started.
        c.close()
        synchronized(lock) {
            stopAlert()
            releaseScreen()
            setReadable(false)
            heldView = null // ids restart with the next center: a stale one must not skip a hold (#429 verifier)
        }
        releaseSpeaker()
        hub.detach(c)
    }

    override fun onEvent(event: PanelEvent) {
        if (event is PanelEvent.PersonLeft) synchronized(lock) { center }?.clearAll()
        if (event is PanelEvent.SettingChanged && event.key == NotificationsPrefs.KEY_DND) {
            synchronized(lock) { if (center != null) hub.update { it.copy(doNotDisturb = prefs.doNotDisturb) } }
            synchronized(lock) { center }?.doNotDisturbChanged(prefs.doNotDisturb)
        }
    }

    // --- under lock

    private fun holdScreen(arrival: Boolean = false) {
        val previous = holdTimer
        val gen = holdGen + 1
        holdTimer = schedule(HOLD_MAX_MS) {
            // A canceled timeout may already be waiting for this lock.
            synchronized(lock) { if (gen == holdGen) releaseScreen() }
        }
        holdGen = gen
        previous?.cancel(false)
        // An explicit off can darken the display between arrivals without ending the hold.
        if (arrival || previous == null) screen.hold()
    }

    private fun releaseScreen() {
        val timer = holdTimer ?: return
        holdTimer = null
        timer.cancel(false)
        screen.release()
    }

    private fun setReadable(on: Boolean) {
        if (readable == on) return
        readable = on
        screen.stayReadable(on)
    }

    private fun ring(entry: NotificationStore.Entry, gen: Int) {
        val until = minOf(entry.postedAt + ALERT_MAX_MS, entry.expiresAt ?: Long.MAX_VALUE)
        if (now() >= until) return EspHomeLog.i("notifications: alert stopped")
        sound(entry.notification.sound, loud = true)
        alertTimer = schedule(ALERT_REPEAT_MS) {
            synchronized(lock) {
                // A repeat that started waiting before stopAlert() or stop() finds a newer generation and ends.
                if (gen != alertGen) return@synchronized
                alertTimer = null
                ring(entry, gen)
            }
        }
    }

    private fun stopAlert() {
        alertGen++
        alertId = null
        alertTimer?.let {
            it.cancel(false)
            alertTimer = null
            silence()
            releaseSpeaker()
        }
        // A sound cut short never calls back: the volume comes back now.
        lowerVolume?.invoke()
        lowerVolume = null
    }

    companion object {
        const val ID = "notifications"
        /** Owner name on [PanelEvent.SpeakerClaimed] while a notification sound plays. */
        const val OWNER = "notifications"
        const val HOLD_MAX_MS = 10 * 60_000L
        const val ALERT_REPEAT_MS = 4_000L
        const val ALERT_MAX_MS = 2 * 60_000L
        /** How long after a sound should have ended the claim is let go anyway. */
        const val RELEASE_SLACK_MS = 1_500L
    }
}
