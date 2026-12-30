/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.util.Log
import android.view.View

/** A web card whose page couldn't load some of the dashboard's script files ([LateScripts]). Main thread. */
internal interface LateScriptCard {
    val view: View

    /** The card's page adds [file] again. False without a page (the card gave up its wait): it needs a new one. */
    fun addScript(file: String): Boolean
}

/**
 * The dashboard's script files (`/hacsfiles/…`, `/local/…`) that web cards of this session couldn't load, and the cards that miss
 * them (#5450). After a power cut Home Assistant answers before HACS serves its files, and a page asks for each only once, so
 * its card stayed the error card until somebody reloaded the dashboard.
 *
 * Each missing file is asked for once per try, however many cards miss it: [GAPS_MS] after the first miss, then again from the
 * start when Home Assistant has started (or the connection is a new one). When those tries are over, only a dashboard that
 * comes back on screen asks once more ([shown]). A file that's there now goes back to the cards: their pages add it
 * again, and a card that gave up its wait is built again in its place. A page never lists a script that ran, or ran half and
 * threw, so none runs twice (island-shims.js).
 *
 * Listens, and has a timer, only while a card waits. Main thread.
 */
internal class LateScripts(private val session: VitroSession) {
    private val waiting = LinkedHashMap<String, LinkedHashSet<LateScriptCard>>()
    private val asking = HashSet<String>()
    private var timer: Runnable? = null
    private var due = 0L
    private var unwatch: (() -> Unit)? = null

    /** The next of [GAPS_MS], and the connection it counts for: a new connection starts them again. */
    private var step = 0
    private var epoch = 0L
    private var running = false

    /** Whether Home Assistant (or the host it names) serves [the file][isThere] now. Off the main thread; tests set it. */
    internal var there: (String) -> Boolean = ::isThere

    /**
     * [card]'s page misses [files], all of them (none: it misses nothing any more). [again]: it had them back already and
     * they failed once more, which starts no tries of its own, so a file that's there and never loads can't keep the panel asking.
     */
    fun wait(card: LateScriptCard, files: Set<String>, again: Boolean) {
        VitroThreads.assertMain("LateScripts.wait")
        if (waiting.isEmpty() && !again) step = 0
        drop(card)
        files.forEach { waiting.getOrPut(it) { LinkedHashSet() } += card }
        if (waiting.isEmpty()) return stop()
        if (unwatch == null) {
            running = isRunning(session.haConfig())
            unwatch = session.watchConfig { config -> session.main.post { heard(config) } }
        }
        val now = session.haConnectionEpoch()
        if (now != epoch) { epoch = now; step = 0 }
        if (!next() && !again) schedule(GAPS_MS[0])
    }

    /** [card] left the page, or its session ended: nothing is asked for on its account. */
    fun leave(card: LateScriptCard) {
        VitroThreads.assertMain("LateScripts.leave")
        drop(card)
        if (waiting.isEmpty()) stop()
    }

    /**
     * A card is on screen again (its dashboard or its view was opened): one try now, for all of them. It takes the place of a
     * wait for a later one, which starts over after it: the round loses no try.
     */
    fun shown() {
        if (waiting.isEmpty() || asking.isNotEmpty()) return
        if (timer != null) {
            if (due <= SystemClock.uptimeMillis()) return
            stopTimer()
            step = maxOf(0, step - 1)
        }
        schedule(0L)
    }

    private fun drop(card: LateScriptCard) {
        waiting.values.removeAll { it -= card; it.isEmpty() }
    }

    private fun stop() {
        unwatch?.invoke()
        unwatch = null
        stopTimer()
    }

    private fun stopTimer() {
        timer?.let(session.main::removeCallbacks)
        timer = null
    }

    private fun isRunning(haConfig: org.json.JSONObject) = haConfig.optString("state", "RUNNING") == "RUNNING"

    private fun heard(config: org.json.JSONObject) {
        if (unwatch == null) return
        val was = running
        running = isRunning(config)
        val now = session.haConnectionEpoch()
        if (!running || was && now == epoch) return
        epoch = now
        step = 0
        stopTimer()
        schedule(0L)
    }

    /** The next try of the round; false once they're over. */
    private fun next(): Boolean {
        if (timer != null || asking.isNotEmpty()) return true
        if (step == GAPS_MS.size) return false
        schedule(GAPS_MS[step++])
        return true
    }

    private fun schedule(afterMs: Long) {
        if (timer != null || asking.isNotEmpty()) return
        due = SystemClock.uptimeMillis() + afterMs
        timer = Runnable { timer = null; ask() }.also { session.main.postDelayed(it, afterMs) }
    }

    private fun ask() {
        asking += waiting.keys
        for (file in asking.toList()) ImagePool.executor.execute {
            val found = runCatching { there(file) }.getOrDefault(false)
            session.main.post { answered(file, found) }
        }
    }

    private fun answered(file: String, found: Boolean) {
        asking -= file
        if (found) arrived(file)
        if (waiting.isNotEmpty()) next()
    }

    private fun arrived(file: String) {
        val cards = waiting.remove(file) ?: return
        Log.i(TAG, "A script file that didn't load is there now: ${cards.size} web cards get it again")
        val closed = cards.filterNot { it.addScript(file) }
        for ((page, theirs) in closed.groupBy { c -> generateSequence(c.view.parent) { it.parent }.firstOrNull { it is VitroView } as VitroView? }) {
            // Not on a page now (a view prepared ahead): built again when it's shown and the file asked for once more.
            if (page == null) { waiting.getOrPut(file) { LinkedHashSet() } += theirs; continue }
            theirs.forEach(::drop)
            page.buildAgainWith(theirs.map { it.view })
        }
        if (waiting.isEmpty()) stop()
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

        /** From one try to the next: 2, 10 and 60 seconds after Home Assistant has started, or after the first miss. */
        val GAPS_MS = longArrayOf(2_000L, 8_000L, 50_000L)
    }
}
