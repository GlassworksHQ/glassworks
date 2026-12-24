/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

/**
 * What the panel does with a notification when it arrives (#118).
 *
 * | Priority | Shows | Sound | Wakes the screen | Over night dimming | Card folds into the list |
 * |---|---|---|---|---|---|
 * | low | when the screen is next on | no | no | no | after 10 s on screen |
 * | normal | when the screen is next on | yes | no | no | after 15 s on screen |
 * | high | at once | yes | yes | yes | no: stays until answered |
 * | critical | at once | yes | yes | yes | no: stays until answered |
 *
 * Do not disturb holds everything but critical: it goes to the list, silent, and the screen stays
 * as it is.
 */
data class Delivery(
    val held: Boolean,
    val sound: Boolean,
    val wake: Boolean,
    val overNight: Boolean,
    /**
     * Seconds the card stays over the dashboard while the screen is on, before it folds into the list.
     * Null: it stays until it is answered, dismissed, cleared or times out. A held one (Do not
     * disturb) has none: it has no card until the person opens it from the list, and then it stays
     * until they close it.
     */
    val foldAfterS: Int? = null,
) {
    companion object {
        const val FOLD_LOW_S = 10
        const val FOLD_NORMAL_S = 15

        /**
         * A live activity: the priority makes no difference. It never wakes or holds the screen, and Do not disturb
         * hides it and mutes its sound (it comes back by itself when that goes off).
         */
        fun live(doNotDisturb: Boolean) = Delivery(held = doNotDisturb, sound = !doNotDisturb, wake = false, overNight = false)

        fun of(n: Notification, doNotDisturb: Boolean) = if (n.live != null) live(doNotDisturb) else of(n.priority, doNotDisturb)

        fun of(priority: Priority, doNotDisturb: Boolean): Delivery = when {
            priority == Priority.CRITICAL -> Delivery(held = false, sound = true, wake = true, overNight = true)
            doNotDisturb -> Delivery(held = true, sound = false, wake = false, overNight = false)
            priority == Priority.HIGH -> Delivery(held = false, sound = true, wake = true, overNight = true)
            priority == Priority.NORMAL -> Delivery(held = false, sound = true, wake = false, overNight = false, foldAfterS = FOLD_NORMAL_S)
            else -> Delivery(held = false, sound = false, wake = false, overNight = false, foldAfterS = FOLD_LOW_S)
        }
    }
}

/**
 * The notifications on the panel, newest first. In memory only: a restart starts empty, because Home
 * Assistant holds the facts and can send again (#118's open question).
 *
 * - A notification with a tag replaces the one with the same tag.
 * - [clear] closes by tag, [dismiss] by id, [expire] the ones whose timeout has passed.
 * - A *held* entry is in the list but has no card: Do not disturb held it. Tapping it in the list shows it.
 * - Views ([Notification.url]) take the screen one at a time, in the order of a [ViewQueue] (#230): the
 *   open one keeps it, later ones wait, and closing the open one opens the next. A critical one is never
 *   a view: it is a card (the alert stage), whose view opens from there ([openView]).
 * - One with [ViewSize.CARD] isn't in that line: it is a card, with its view in it, until the page says it can't draw that
 *   ([enlarge]).
 * - A live activity ([Live]) has no card and no page: it is a badge ([Entry.badge]), and [post] updates it in place, in
 *   the same spot of the list. Only Home Assistant ([clear], a same-tag post) or its timeout ends it. A person only
 *   hides it ([dismiss]), and it stays in the list, hidden through later updates, until [show] brings it back, first in the row. Do
 *   not disturb holds it back like any other, and [releaseDoNotDisturb] gives it back; one opened from the list
 *   meanwhile stays.
 * - At most [max] live activities and [max] others; past that the oldest of its kind goes, critical ones last. Counted
 *   apart, so neither pushes out the other: opening a view must not end an activity.
 *
 * Thread-safe. [now] is in milliseconds (`SystemClock.elapsedRealtime` on the panel).
 */
class NotificationStore(private val now: () -> Long, val max: Int = 20) {
    /**
     * Tests only: runs after each of [cards], [page] and [list] returns, never inside [snapshot]. A test
     * changes the store from it, to prove a render reads one snapshot and not three separate lists.
     */
    internal var afterRead: ((String) -> Unit)? = null


    data class Entry(
        val id: Long,
        val notification: Notification,
        val postedAt: Long,
        val delivery: Delivery,
        val held: Boolean = delivery.held,
        /** A live activity a person swiped away: it stays in the list and hidden through updates, until they open it there. */
        val hidden: Boolean = false,
        /** A live activity opened from the list while Do not disturb is on: it stays shown across updates until that goes off. */
        val opened: Boolean = false,
        /** Which activity it is: its first entry's id. An update keeps it; one that starts after it ended, with the same tag, has its own. */
        val activity: Long = id,
        /** Its view had to leave the card and open as half the screen ([enlarge]); so do its updates ([asOpened]). */
        val enlarged: Boolean = false,
    ) {
        /** The request's `timeout`; a live activity without one ends by [Live.defaultTimeoutMs]. */
        val expiresAt: Long? get() = notification.timeoutS?.let { postedAt + it * 1000L }
            ?: notification.live?.let { postedAt + it.defaultTimeoutMs }

        val isLive: Boolean get() = notification.live != null

        /** A live activity on the screen now, as a badge. */
        val badge: Boolean get() = isLive && !held && !hidden

        /** A view that takes the screen in its turn: one with a `url`, not in a card, not held, not critical, and not a live activity (its `url` opens on a tap). */
        val queued: Boolean get() = notification.url != null && notification.size != ViewSize.CARD && !held && !isLive && notification.priority != Priority.CRITICAL
    }

    /** What [post] did: the new entry, the one it replaced (same tag), and any dropped to stay under [max]. */
    data class Posted(val entry: Entry, val replaced: Entry?, val dropped: List<Entry>)

    private val entries = ArrayList<Entry>()
    private var nextId = 1L
    private var views = ViewQueue()

    /**
     * Adds [n]. A view joins the line behind the open one, or takes the place of the one it replaces (same
     * tag); [jump]: the person asked for it, so it opens at once, in front.
     */
    @Synchronized
    fun post(n: Notification, doNotDisturb: Boolean, jump: Boolean = false): Posted {
        val replaced = n.tag?.let { t -> entries.firstOrNull { it.notification.tag == t } }
        // Overdue entries are gone already: they must not take a place from the new one.
        val t = now()
        removeWhere { e -> e !== replaced && e.expiresAt?.let { it <= t } == true }
        // A live activity's update keeps its place in the list: it must not jump to the front.
        // One whose timeout has passed was over: this is a new one, with nothing to inherit.
        val before = replaced?.takeIf { it.isLive && n.live != null && (it.expiresAt ?: Long.MAX_VALUE) > t }
        val place = if (before != null) entries.indexOf(before) else 0
        if (replaced != null) entries.remove(replaced)
        // The person asked for it: a card stays until they close it.
        val delivery = Delivery.of(n, doNotDisturb).let { if (jump) it.copy(foldAfterS = null) else it }
        val id = nextId++
        val e = Entry(
            id, n, t, delivery,
            held = delivery.held && before?.opened != true,
            hidden = before?.hidden == true,
            opened = before?.opened == true,
            activity = before?.activity ?: id,
            enlarged = replaced?.enlarged == true && replaced.notification.url == n.url && n.size == ViewSize.HALF,
        )
        entries.add(place, e)
        if (e.queued) {
            views = when {
                jump -> views.remove(replaced?.id ?: -1).jump(e.id)
                replaced != null -> views.replace(replaced.id, e.id)
                else -> views.arrive(e.id)
            }
        } else if (replaced != null) {
            views = views.remove(replaced.id)
        }
        val dropped = ArrayList<Entry>()
        while (entries.count { it.isLive == e.isLive } > max) {
            // By age, not by place: one opened from the list is first in the row, and no younger.
            val kind = entries.filter { it.isLive == e.isLive }.sortedByDescending { it.activity }
            val victim = kind.lastOrNull { it !== e && it.notification.priority != Priority.CRITICAL }
                ?: kind.lastOrNull { it.notification.priority != Priority.CRITICAL } ?: kind.last()
            remove(victim)
            dropped += victim
        }
        return Posted(e, replaced, dropped)
    }

    @Synchronized
    fun clear(tag: String): Entry? = entries.firstOrNull { it.notification.tag == tag }?.also { remove(it) }

    /** Closes entry [id]. A live activity is only hidden: Home Assistant ends it. Null when there is nothing to change. */
    @Synchronized
    fun dismiss(id: Long): Entry? {
        val i = entries.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
        val e = entries[i]
        if (!e.isLive) return e.also { remove(it) }
        if (e.hidden) return null
        return e.copy(hidden = true).also { entries[i] = it }
    }

    /**
     * The view of critical entry [id], from its alert stage (#230): the alert closes, and its `url` opens at
     * once, in front, until it is closed. Null when there is no such entry or it has no view.
     */
    @Synchronized
    fun openView(id: Long): Entry? {
        val e = entries.firstOrNull { it.id == id } ?: return null
        val url = e.notification.url ?: return null
        remove(e)
        // The same tag: clear_notification closes the view, and a same-tag post replaces it.
        val n = Notification(e.notification.title.ifEmpty { e.notification.message }, "", tag = e.notification.tag, url = url, sound = Sound.NONE)
        return post(n, doNotDisturb = false, jump = true).entry
    }

    /**
     * The page can't draw the view of entry [id] in its card: it opens as half the screen, in its turn. [timeoutS]: what
     * closes it from now on, when it has no timeout of its own. Null when there is no such card.
     */
    @Synchronized
    fun enlarge(id: Long, timeoutS: Int?): Entry? {
        val i = entries.indexOfFirst { it.id == id && it.notification.size == ViewSize.CARD && it.notification.url != null }.takeIf { it >= 0 } ?: return null
        val old = entries[i]
        val n = old.notification
        val e = if (n.timeoutS == null && timeoutS != null) old.copy(postedAt = now(), notification = n.copy(size = ViewSize.HALF, timeoutS = timeoutS), enlarged = true)
        else old.copy(notification = n.copy(size = ViewSize.HALF), enlarged = true)
        entries[i] = e
        if (e.queued) views = views.arrive(id)
        return e
    }

    /**
     * [n], as half the screen when it updates a view that had to open that way ([enlarge]): tried in a card again, the open
     * view would close under the person who uses it, and come back at the end of the line.
     */
    @Synchronized
    fun asOpened(n: Notification): Notification =
        if (n.size == ViewSize.CARD && n.tag != null && entries.any { it.enlarged && it.notification.tag == n.tag && it.notification.url == n.url }) n.copy(size = ViewSize.HALF) else n

    private fun remove(e: Entry) {
        entries.remove(e)
        views = views.remove(e.id)
    }

    private fun removeWhere(gone: (Entry) -> Boolean) {
        entries.filter(gone).forEach(::remove)
    }

    /**
     * Do not disturb turned on: every entry it would have held now is held too, so its card and its
     * page go to the list. Critical ones stay. True when something changed. (Turning it off holds
     * nothing back out: the list keeps them, #118.)
     */
    @Synchronized
    fun holdForDoNotDisturb(): Boolean {
        var changed = false
        for (i in entries.indices) {
            val e = entries[i]
            if (!e.held && !e.opened && Delivery.of(e.notification, doNotDisturb = true).held) {
                entries[i] = e.copy(held = true)
                views = views.remove(e.id)
                changed = true
            }
        }
        return changed
    }

    /**
     * Do not disturb turned off: the live activities it hid come back, and the ones opened from the list during it are
     * ordinary again. The others stay in the list (#118). True when something changed.
     */
    @Synchronized
    fun releaseDoNotDisturb(): Boolean {
        var changed = false
        for (i in entries.indices) {
            val e = entries[i]
            if (e.isLive && (e.held || e.opened)) {
                entries[i] = e.copy(held = false, opened = false)
                changed = true
            }
        }
        return changed
    }

    /**
     * Shows an entry tapped in the list: a held one gets its card back, and a view opens at once, in front. A live
     * activity comes first of all, because only the first few badges fit, and so does a card with a view in it, which only
     * the front card shows.
     */
    @Synchronized
    fun show(id: Long): Entry? {
        val i = entries.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
        val old = entries[i]
        val e = old.copy(held = false, hidden = false, opened = old.isLive && (old.held || old.opened))
        if (e.isLive || e.notification.url != null && e.notification.size == ViewSize.CARD) {
            entries.removeAt(i)
            entries.add(0, e)
        } else {
            entries[i] = e
        }
        if (e.queued) views = views.jump(e.id)
        return e
    }

    /** What [act] did: the action tapped, the notification's tag, and whether it closed. */
    data class Acted(val action: NotificationAction, val tag: String?, val closed: Boolean)

    /**
     * A tap on [actionId] of entry [id], in one step: the entry can't be replaced or cleared between
     * finding it and reading its tag. It closes unless [Notification.sticky]; a live activity never does (only
     * Home Assistant ends it). Null when there is no such entry or action.
     */
    @Synchronized
    fun act(id: Long, actionId: String): Acted? {
        val e = entries.firstOrNull { it.id == id } ?: return null
        val a = e.notification.actions.firstOrNull { it.id == actionId } ?: return null
        val closes = !e.notification.sticky && !e.isLive
        if (closes) remove(e)
        return Acted(a, e.notification.tag, closes)
    }

    /** Removes and returns every entry whose timeout has passed. */
    @Synchronized
    fun expire(): List<Entry> {
        val t = now()
        val gone = entries.filter { e -> e.expiresAt?.let { it <= t } == true }
        gone.forEach(::remove)
        return gone
    }

    /** When the next timeout falls, or null for none. */
    @Synchronized
    fun nextExpiry(): Long? = entries.mapNotNull { it.expiresAt }.minOrNull()

    /** What the panel shows, read in one step: the cards, the open page and the whole list. */
    data class Snapshot(val cards: List<Entry>, val page: Entry?, val list: List<Entry>) {
        /** The live activities to draw as badges, in the list's order. */
        val live: List<Entry> get() = list.filter { it.badge }
    }

    @Synchronized
    fun snapshot(): Snapshot = Snapshot(cardsNow(), pageNow(), entries.toList())

    /** Every entry, newest first. */
    fun list(): List<Entry> = synchronized(this) { entries.toList() }.also { afterRead?.invoke("list") }

    /** The view that is open, if any: the first in the [ViewQueue]. */
    fun page(): Entry? = synchronized(this) { pageNow() }.also { afterRead?.invoke("page") }

    /** The cards over the dashboard: entries that aren't held, a view or a live activity (a critical one is always a card), newest first. */
    fun cards(): List<Entry> = synchronized(this) { cardsNow() }.also { afterRead?.invoke("cards") }

    private fun pageNow() = views.open?.let { id -> entries.firstOrNull { it.id == id } }
    private fun cardsNow() = entries.filter { !it.held && !it.queued && !it.isLive }
}
