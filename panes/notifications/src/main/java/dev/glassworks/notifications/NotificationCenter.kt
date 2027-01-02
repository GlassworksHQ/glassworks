/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import java.util.concurrent.Future

/**
 * What the notifications pane asks of the panel. The overlay and the chime player implement it.
 *
 * Who does what: [NotificationCenter] and [NotificationStore] decide *what* is on the panel (which
 * entries exist, which are held, which page is open, when they time out) and whether to wake the
 * screen and play a sound. The overlay decides *how long a card stays in view*, from each entry's
 * [Delivery]: it shows cards only while the screen is on (so low and normal ones wait for the screen
 * to wake), folds a card into the list [Delivery.foldAfterS] seconds after it was first on screen, and
 * keeps one with no fold time until it is answered. Folding only changes the view; the entry stays.
 */
interface NotificationOutputs {
    /**
     * The notifications changed. [cards] go over the dashboard, newest first; [page] is the dashboard
     * view open full screen, if any; [list] is every notification, held ones included.
     *
     * Called in the order the changes happened, one call at a time, on whichever thread changed them.
     * It must not block or call back into the center: hand the lists to the main thread and return.
     */
    fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>)

    /** Turn the screen on. [overNight]: at full brightness, past night dimming. */
    fun wake(overNight: Boolean)

    /**
     * Play [sound]. The player claims the speaker (`PanelEvent.SpeakerClaimed`) while it plays.
     * [critical]: it belongs to a critical notification, so it repeats while one is up; otherwise once.
     */
    fun play(sound: Sound, critical: Boolean)
}

/**
 * A tapped button, for Home Assistant: the bus event `esphome.notification_action` with the
 * button's `action` and the notification's `tag`, the shape of the Companion app's
 * `mobile_app_notification_action`. Home Assistant adds the panel's `device_id`.
 */
data class ActionReport(val action: String, val tag: String?) {
    val data: Map<String, String> get() = buildMap {
        put("action", action)
        if (tag != null) put("tag", tag)
    }

    companion object {
        const val EVENT = "esphome.notification_action"
    }
}

/**
 * The notifications pane's engine (#118): a `notify` call goes in, the rules in [Delivery] apply,
 * and [out] shows it. Taps come back from the overlay as [tapAction], [dismiss] and [show]. Timeouts
 * run on [schedule]. [close] when the pane stops.
 *
 * Thread-safe. [doNotDisturb] and [haBase] are read on each call. If [report] or an output throws,
 * the store has still changed, so the panel is rendered anyway and the exception goes to the caller.
 */
class NotificationCenter(
    private val store: NotificationStore,
    private val out: NotificationOutputs,
    private val report: (ActionReport) -> Unit,
    private val doNotDisturb: () -> Boolean,
    private val haBase: () -> String?,
    private val now: () -> Long,
    private val schedule: (delayMs: Long, action: () -> Unit) -> Future<*>,
    /** Whether the screen takes a tap. Without, what nothing else would close gets a timeout ([noTouchTimeout]). */
    private val touch: () -> Boolean = { true },
    /** The wall clock in milliseconds, for a live activity's `when` ([NotifyRequest.parse]). */
    private val wall: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var timer: Future<*>? = null
    private var closed = false

    companion object {
        /** What a call gets while the pane is off or stopping. */
        const val OFF = "Notifications are off on this panel"
    }

    /**
     * One call of the `notify` action. Throws [IllegalArgumentException] for Home Assistant to show, and
     * [IllegalStateException] once [close]d. Runs under the center's lock, so [close] waits for a call
     * in flight, and no screen or sound effect starts after it.
     */
    fun handle(message: String, title: String, data: String): Unit = synchronized(lock) {
        check(!closed) { OFF }
        when (val c = NotifyRequest.parse(message, title, data, haBase(), wall())) {
            is NotifyCommand.Clear -> if (store.clear(c.tag) != null) changed()
            is NotifyCommand.Post -> {
                val n = store.asOpened(c.notification)
                val p = store.post(if (!touch() && noTouchTimeout(n)) n.copy(timeoutS = ViewQueue.NO_TOUCH_VIEW_S) else n, doNotDisturb())
                val d = p.entry.delivery
                // Dropped at once to stay under the store's limit: it isn't on the panel, so it makes no noise.
                val kept = p.entry !in p.dropped
                try {
                    if (kept && d.wake) out.wake(d.overNight)
                    if (kept && d.sound && c.notification.sound != Sound.NONE) {
                        out.play(c.notification.sound, c.notification.priority == Priority.CRITICAL)
                    }
                } finally {
                    changed()
                }
            }
        }
    }

    /**
     * Whether [n], on a screen that takes no tap, gets [ViewQueue.NO_TOUCH_VIEW_S] because nothing else would close
     * it: a view with no `timeout` (#230), and a high or critical card with neither a `timeout` nor a `tag` (they
     * don't fold away, and without a tag Home Assistant can't clear them). A tagged one stays until Home Assistant
     * clears it, so an alarm doesn't go quiet on a timer of ours. Low and normal cards fold by themselves.
     */
    private fun noTouchTimeout(n: Notification): Boolean {
        // A live activity is a badge: it ends by its own timeout, and its `url` opens only on a tap.
        if (n.timeoutS != null || n.live != null) return false
        // In a card, it goes as a card does; [openLarger] gives it a timeout when it has to open instead.
        val view = n.url != null && n.size != ViewSize.CARD && n.priority != Priority.CRITICAL
        return view || (n.tag == null && (n.priority == Priority.HIGH || n.priority == Priority.CRITICAL))
    }

    /** A button on a card or the page. Reports it to Home Assistant, and closes it unless it is sticky. */
    fun tapAction(id: Long, actionId: String) {
        val acted = store.act(id, actionId) ?: return
        try {
            report(ActionReport(acted.action.id, acted.tag))
        } finally {
            if (acted.closed) changed()
        }
    }

    /**
     * A button's `uri` was tapped: [url] (already checked by [HaUrls]) opens at once, in front, at [size],
     * with the same way back as a `url` notification. Silent; the person asked for it, so Do not disturb
     * doesn't hold it.
     */
    fun openPage(title: String, url: String, size: ViewSize = ViewSize.FULL) {
        store.post(Notification(title, "", url = url, sound = Sound.NONE, size = size), doNotDisturb = false, jump = true)
        changed()
    }

    /** "Open the view" on a critical alert's stage: the alert closes and its view opens full screen (#230). */
    fun openView(id: Long) {
        if (store.openView(id) != null) changed()
    }

    /** The page can't draw the view in card [id]: it opens as half the screen ([NotificationStore.enlarge]). */
    fun openLarger(id: Long): Unit = synchronized(lock) { // not between an update's look at how the view is open and its post
        if (store.enlarge(id, ViewQueue.NO_TOUCH_VIEW_S.takeIf { !touch() }) != null) changed()
    }

    /**
     * Do not disturb changed. Turned on, it holds what is up now as it would have held it arriving: a
     * high one's card goes to the list and lets its hold on the screen go (it darkens at the idle
     * timeout); a critical one stays. Turned off, the live activities it hid come back; the rest wait in the list.
     */
    fun doNotDisturbChanged(on: Boolean): Unit = synchronized(lock) {
        if (closed) return
        if (if (on) store.holdForDoNotDisturb() else store.releaseDoNotDisturb()) changed()
    }

    /** Closed by hand: the card's close, a swipe, or Back on a page. A live activity is only hidden: Home Assistant ends it. */
    fun dismiss(id: Long) {
        if (store.dismiss(id) != null) changed()
    }

    /** A held notification tapped in the list; a hidden live activity gets its badge back. */
    fun show(id: Long) {
        if (store.show(id) != null) changed()
    }

    /** Whoever they were for has gone ([dev.glassworks.pane.PanelEvent.PersonLeft]). */
    fun clearAll() {
        if (store.clearAll()) changed()
    }

    /** [close] was called: the pane stopped. */
    val isClosed: Boolean get() = synchronized(lock) { closed }

    /**
     * Stops the timeout timer. Nothing is scheduled after this, and a timeout already firing does
     * nothing; the store keeps its entries.
     */
    fun close(): Unit = synchronized(lock) {
        closed = true
        timer?.cancel(false)
        timer = null
    }

    /** Takes the snapshot and renders it under one lock, so an older snapshot never lands after a newer one. */
    private fun changed(): Unit = synchronized(lock) {
        // Closed: the pane stopped and cleared the screen. A call that got the center just before
        // must not put its cards back.
        if (closed) return
        store.expire()
        val s = store.snapshot()
        try {
            out.render(s.cards, s.page, s.list)
        } finally {
            reschedule()
        }
    }

    /** A timeout fell. Under the lock, so it can't run past [close], and does nothing after it. */
    private fun timedOut(): Unit = synchronized(lock) {
        if (closed) return
        if (store.expire().isNotEmpty()) changed() else reschedule()
    }

    private fun reschedule(): Unit = synchronized(lock) {
        timer?.cancel(false)
        timer = if (closed) null else store.nextExpiry()?.let { at ->
            schedule((at - now()).coerceAtLeast(0)) { timedOut() }
        }
    }
}
