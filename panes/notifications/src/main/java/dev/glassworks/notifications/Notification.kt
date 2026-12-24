/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

/**
 * How much a notification may interrupt (#118). What each one does is [Delivery.of].
 *
 * The names are the panel's own. [parse] also takes the HA Companion app's words, so a script
 * written for a phone keeps its meaning: Android's `priority` (`high`, `normal`) and iOS's
 * `interruption-level` (`passive`, `active`, `time-sensitive`, `critical`).
 */
enum class Priority(val id: String) {
    LOW("low"), NORMAL("normal"), HIGH("high"), CRITICAL("critical");

    companion object {
        fun parse(s: String): Priority? = when (s.trim().lowercase()) {
            "low", "passive", "min" -> LOW
            "normal", "default", "active" -> NORMAL
            "high", "time-sensitive", "max" -> HIGH
            "critical" -> CRITICAL
            else -> null
        }
    }
}

/** The sounds the panel has built in. [NONE] is silence. */
enum class Sound(val id: String) {
    NONE("none"), CHIME("chime"), DOORBELL("doorbell"), ALERT("alert");

    companion object {
        fun parse(s: String): Sound? = entries.firstOrNull { it.id == s.trim().lowercase() }

        /** The sound a notification gets when it names none. */
        fun default(p: Priority) = when (p) {
            Priority.LOW -> NONE
            Priority.NORMAL, Priority.HIGH -> CHIME
            Priority.CRITICAL -> ALERT
        }
    }
}

/**
 * How much of the screen a notification's view takes (#230): [FULL], as since #118, or [HALF], a dialog
 * over part of the dashboard. With [CARD] the notification is a card like any other, with the view's cards in it, live,
 * and the dashboard beside it goes on. Where the page can't draw that, it opens as [HALF].
 */
enum class ViewSize(val id: String) {
    FULL("full"), HALF("half"), CARD("card");

    companion object {
        fun parse(s: String): ViewSize? = entries.firstOrNull { it.id == s.trim().lowercase() }
    }
}

/**
 * One button on a notification. Tapping it reports [id] to Home Assistant (Companion's `action`).
 * [uri], if set, is a page on the panel's own Home Assistant that the tap also opens, already checked
 * by [HaUrls].
 */
data class NotificationAction(val id: String, val title: String, val uri: String? = null)

/**
 * A notification as the panel keeps it. Every URL in it ([image], [url], an action's `uri`) is an
 * absolute URL on the panel's own Home Assistant: [NotifyRequest] checked it.
 */
data class Notification(
    val title: String,
    val message: String,
    /** Companion's `tag`: a new notification with the same tag replaces this one, and `clear_notification` closes it. */
    val tag: String? = null,
    val priority: Priority = Priority.NORMAL,
    /** A picture to show, fetched with the panel's sign-in (a `camera_proxy` URL, `/local/…`, `/media/…`). */
    val image: String? = null,
    val actions: List<NotificationAction> = emptyList(),
    val sound: Sound = Sound.default(priority),
    /** Seconds until it closes by itself. Null: it stays until it is dismissed or cleared. */
    val timeoutS: Int? = null,
    /** A dashboard view to open instead of a card, or in it ([ViewSize.CARD]), e.g. `/dashboard-door/0`. */
    val url: String? = null,
    /** Companion's `sticky`: tapping an action does not close it. */
    val sticky: Boolean = false,
    /** How much of the screen [url] and the buttons' views take (#230). */
    val size: ViewSize = ViewSize.FULL,
    /** Set for a live activity: it has no card, but a badge. */
    val live: Live? = null,
)

/**
 * The Companion app's live activity (`live_update: true`): an ongoing thing the panel keeps as a small badge over the
 * dashboard and the screensaver, which expands on a tap. It is not a card and not a view: [Notification.url] opens only
 * when the expanded activity is tapped.
 */
data class Live(
    /** How far along it is, 0..1: the badge's ring and the expanded bar. Null: no bar. */
    val progress: Float? = null,
    val clock: LiveClock? = null,
    /** Companion's `critical_text`: a short chip, shown when there is no [clock]. */
    val text: String? = null,
    /** The entity a hold on the badge, or a tap on the expanded activity, opens in More Info. */
    val entityId: String? = null,
) {
    /** What ends it when the request has no `timeout`: a countdown 10 minutes after it ran out, anything else 8 hours after its last update. */
    val defaultTimeoutMs: Long get() = if (clock != null && clock.countsDown) clock.zeroAtMs + COUNTDOWN_GRACE_MS else IDLE_MS

    companion object {
        const val COUNTDOWN_GRACE_MS = 10 * 60_000L
        const val IDLE_MS = 8 * 3_600_000L
        const val MAX_TEXT = 20
    }
}

/**
 * Companion's `chronometer`: a clock that reads 0:00 [zeroAtMs] after the update arrived, on the store's own time. A
 * positive offset counts down and stops at 0:00; zero or negative counts up from it.
 */
data class LiveClock(val zeroAtMs: Long) {
    val countsDown: Boolean get() = zeroAtMs > 0

    /** What the clock reads [sinceMs] after the update arrived. */
    fun readingMs(sinceMs: Long): Long = if (countsDown) (zeroAtMs - sinceMs).coerceAtLeast(0) else (sinceMs - zeroAtMs).coerceAtLeast(0)

    companion object {
        /** A year: a clock further off than that is a mistake. */
        const val MAX_OFFSET_MS = 365L * 86_400_000
    }
}

/** What one call of the `notify` action asks for. */
sealed interface NotifyCommand {
    data class Post(val notification: Notification) : NotifyCommand

    /** Companion's `message: clear_notification`: close the notification with [tag], on this panel. */
    data class Clear(val tag: String) : NotifyCommand
}
