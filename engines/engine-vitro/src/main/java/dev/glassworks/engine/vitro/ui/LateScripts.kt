/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.util.Log
import android.view.View
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** A web card whose page couldn't load some of the dashboard's script files ([LateScripts]). Main thread. */
internal interface LateScriptCard {
    val view: View

    /** The view it's on, and what it is there: the same for the card that's built in its place. */
    val viewIndex: Int
    val key: String

    /** The card's page adds [file] again. False without a page (the card gave up its wait): it needs a new one. */
    fun addScript(file: String): Boolean
}

/**
 * The dashboard's script files (`/hacsfiles/…`, `/local/…`) that web cards of this session couldn't load, and the cards that miss
 * them (#5450). After a power cut Home Assistant answers before HACS serves its files, and a page asks for each only once, so
 * its card stayed the error card until somebody reloaded the dashboard.
 *
 * Each missing file has its own count of tries, however many cards miss it: after each of [GAPS_MS], then again from the start
 * when Home Assistant has started (or the connection is a new one). When they're used up, only two things ask once more: a
 * dashboard that comes back on screen ([shown]), and a card that misses the file for the first time. That's once for a card and
 * a file, whatever its page says after it and however often it's built again, so a file that's there and never loads ends
 * like one that's never there.
 *
 * A file that's there now goes back to the cards: their pages add it again, and a card that gave up its wait is built again in its
 * place. So is one whose page fails on it once more ([renew]). A page never lists a script that ran, or ran half and threw, so
 * none runs twice (island-shims.js).
 *
 * Listens, and has a timer, only while a card waits. Main thread.
 */
internal class LateScripts(private val session: VitroSession) {
    /** One file, for as long as the connection lasts: its count stays when no card misses it any more. */
    private class Missing {
        val cards = LinkedHashSet<LateScriptCard>()
        var left = GAPS_MS.size
        /** When it's asked for next ([SystemClock.uptimeMillis]), or [NEVER]. */
        var due = NEVER
        /** Every card that missed it so far ([id]). */
        val known = HashSet<String>()
    }

    private val missing = LinkedHashMap<String, Missing>()

    /** The files asked for now, or waiting for their turn on [PROBE]. */
    private val asking = HashMap<String, Runnable>()
    private var timer: Runnable? = null
    private var unwatch: (() -> Unit)? = null
    private var epoch = 0L
    private var running = false

    /** Cards that wait to be built again together ([renew]). */
    private val renewing = LinkedHashSet<LateScriptCard>()
    private val buildRenewed = Runnable { buildAgain(renewing.toList()).also { renewing.clear() } }

    /** The views built again, and the time up to which that shows their cards, which is no opening. */
    private val quietUntil = HashMap<Int, Long>()

    private val now get() = SystemClock.uptimeMillis()

    /** Whether Home Assistant (or the host it names) serves [the file][isThere] now. Off the main thread; tests set it. */
    internal var there: (String) -> Boolean = ::isThere

    /**
     * [card]'s page misses [files], all of them (none: it misses nothing any more). [again]: the ones among them it was given
     * already.
     */
    fun wait(card: LateScriptCard, files: Set<String>, again: Set<String>) {
        VitroThreads.assertMain("LateScripts.wait")
        for ((file, m) in missing) if (file !in files) m.cards -= card
        if (session.haConnectionEpoch() != epoch) {
            epoch = session.haConnectionEpoch()
            missing.values.forEach(::startOver)
        }
        for (file in files) {
            val m = missing.getOrPut(file, ::Missing)
            m.cards += card
            val first = m.known.add(id(card)) && file !in again
            if (first && m.left == 0 && m.due == NEVER && file !in asking) m.due = now + GAPS_MS[0]
        }
        // Also the ones other cards wait for: a new connection has them start over as well.
        for ((file, m) in missing) if (m.cards.isNotEmpty() && m.left > 0 && m.due == NEVER && file !in asking) plan(m)
        follow()
    }

    /** [card] left the page, or its session ended: nothing is asked for on its account. */
    fun leave(card: LateScriptCard) {
        VitroThreads.assertMain("LateScripts.leave")
        renewing -= card
        missing.values.forEach { it.cards -= card }
        follow()
    }

    /** [card] is on screen again (its dashboard or its view was opened): one try now for each file, ahead of the ones to come. */
    fun shown(card: LateScriptCard) {
        if (now < (quietUntil[card.viewIndex] ?: 0L)) return
        for ((file, m) in missing) {
            if (m.cards.isEmpty() || file in asking || m.due <= now) continue
            if (m.due != NEVER) m.left++ // it still comes, after this one
            m.due = now
        }
        follow()
    }

    /**
     * [card]'s page added [files] again and fails on them once more, though they were there: the card is built again with a new
     * page. GeckoView 144 (the legacy build) keeps a module that failed, or whose import did, for as long as its document lasts,
     * and never asks for it again. Cards that say so together are built together.
     */
    fun renew(card: LateScriptCard) {
        if (renewing.isEmpty()) session.main.postDelayed(buildRenewed, TOGETHER_MS)
        renewing += card
    }

    private fun startOver(m: Missing) {
        m.left = GAPS_MS.size
        m.due = NEVER
        m.known.clear()
    }

    private fun id(card: LateScriptCard) = "${card.viewIndex} ${card.key}"

    private fun plan(m: Missing) {
        m.due = now + GAPS_MS[GAPS_MS.size - m.left]
        m.left--
    }

    /** Nobody waits for these any more, and their turn hasn't come: they're not asked for, and hold up nobody else. */
    private fun dropUnneeded() {
        for ((file, probe) in asking.toList()) {
            val m = missing.getValue(file)
            if (m.cards.isNotEmpty() || !PROBE.remove(probe)) continue
            asking -= file
            m.left = minOf(m.left + 1, GAPS_MS.size) // it wasn't asked for
        }
    }

    /** Listens while a card waits, and has the timer on the next try. */
    private fun follow() {
        dropUnneeded()
        timer?.let(session.main::removeCallbacks)
        timer = null
        val waiting = missing.values.filter { it.cards.isNotEmpty() }
        if (waiting.isEmpty()) {
            unwatch?.invoke()
            unwatch = null
            return
        }
        if (unwatch == null) {
            running = isRunning(session.haConfig())
            unwatch = session.watchConfig { config -> session.main.post { heard(config) } }
        }
        val next = waiting.minOf { it.due }
        if (next != NEVER) timer = Runnable { timer = null; ask() }.also { session.main.postDelayed(it, maxOf(0L, next - now)) }
    }

    private fun isRunning(haConfig: JSONObject) = haConfig.optString("state", "RUNNING") == "RUNNING"

    private fun heard(config: JSONObject) {
        if (unwatch == null) return
        val was = running
        running = isRunning(config)
        val connection = session.haConnectionEpoch()
        if (!running || was && connection == epoch) return
        epoch = connection
        missing.forEach { (file, m) -> startOver(m); if (file !in asking) m.due = now }
        follow()
    }

    private fun ask() {
        for ((file, m) in missing) {
            if (m.cards.isEmpty() || m.due > now) continue
            m.due = NEVER
            val probe = Runnable {
                val found = runCatching { there(file) }.getOrDefault(false)
                session.main.post { answered(file, found) }
            }
            asking[file] = probe
            PROBE.execute(probe)
        }
        follow()
    }

    private fun answered(file: String, found: Boolean) {
        asking -= file
        val m = missing[file] ?: return
        if (found) arrived(file, m)
        if (m.cards.isNotEmpty() && m.due == NEVER && m.left > 0) plan(m)
        follow()
    }

    private fun arrived(file: String, m: Missing) {
        val cards = m.cards.toList()
        if (cards.isEmpty()) return
        Log.i(TAG, "A script file that didn't load is there now: ${cards.size} web cards get it again")
        m.cards.clear()
        val closed = cards.filterNot { it.addScript(file) }
        val built = buildAgain(closed)
        // Not on a page now (a view prepared ahead): built again when it's shown and the file asked for once more.
        m.cards += closed - built
    }

    /** Builds the views that hold [cards] again. The ones that are on a page. */
    private fun buildAgain(cards: List<LateScriptCard>): Set<LateScriptCard> {
        val done = HashSet<LateScriptCard>()
        for ((page, theirs) in cards.groupBy { c -> generateSequence(c.view.parent) { it.parent }.firstOrNull { it is VitroView } as VitroView? }) {
            if (page == null) continue
            theirs.forEach { card -> missing.values.forEach { it.cards -= card } }
            theirs.forEach { quietUntil[it.viewIndex] = now + QUIET_MS }
            page.buildAgainWith(theirs.map { it.view })
            done += theirs
        }
        return done
    }

    /**
     * Asks for [file] as the page does (HA's own through the island server's proxy), so what counts is a script: a proxy in front of
     * a Home Assistant that isn't up may answer 200 with a page of its own.
     */
    private fun isThere(file: String): Boolean {
        val url = if (file.startsWith("/")) session.haBase.trimEnd('/') + file else file
        val conn = session.http.open(url, withToken = true) { useCaches = false } ?: return false
        return try {
            conn.responseCode in 200..299 && conn.contentType?.startsWith("text/html", ignoreCase = true) != true
        } finally {
            conn.disconnect()
        }
    }

    internal companion object {
        private const val TAG = "VitroIsland"
        private const val NEVER = Long.MAX_VALUE

        /** From one try to the next: 2, 10 and 60 seconds after Home Assistant has started, or after the first miss. */
        val GAPS_MS = longArrayOf(2_000L, 8_000L, 50_000L)

        /** The pages of one dashboard say what they miss within a moment of each other. */
        const val TOGETHER_MS = 300L

        /** How long a rebuild of its own may take to show its cards. */
        private const val QUIET_MS = 5_000L

        /** One file at a time, on a thread of its own: a host that doesn't answer takes 13 s, and no picture waits for it. */
        private val PROBE = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
            Thread(r, "vitro-late-scripts").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
    }
}
