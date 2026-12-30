/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock
import android.view.View
import dev.glassworks.engine.vitro.ui.LateScriptCard
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * An island's wait for a late script: HA's error card for good after [WebIslandCardView.SCRIPT_WAIT_MS], and the dashboard's
 * script files its page couldn't load, which the session asks for again ([dev.glassworks.engine.vitro.ui.LateScripts], #5450).
 * Main thread.
 */
internal class IslandLateScripts(
    private val card: WebIslandCardView,
    private val ctx: VitroCardContext,
    /** The page left the card ([WebIslandCardView.release], [WebIslandCardView.handOff]). */
    private val gone: () -> Boolean,
    private val tellPage: (JSONObject) -> Unit,
) : LateScriptCard {
    override val view: View get() = card
    override val viewIndex: Int get() = ctx.scope.build.viewIndex
    override val key: String get() = card.islandConfig.raw.toString()

    /** What the page said is missing while it waits, for the error it becomes if the script never comes. */
    private var message = ""
    private var files: Set<String> = emptySet()

    /** The files the page was given again, and the ones it failed on after that. */
    private val given = HashSet<String>()
    private var lost: Set<String> = emptySet()
    private var shown = true

    /** When the wait began, and when it ends ([SystemClock.uptimeMillis]). */
    private var since = 0L
    private var end = 0L

    /** The wait ends: the card is HA's error card for good and its page closes. Its missing files are still asked for. */
    private val giveUp = Runnable {
        if (!card.waitingForScript || gone()) return@Runnable
        val missing = files
        card.fail("island", IslandCardError(message))
        // After the error card took the page's place, which ends the page's own wait ([end]). A card gone by then stays gone.
        if (missing.isNotEmpty()) ctx.main.post { if (card.isAttachedToWindow) ctx.session.lateScripts.wait(this, missing, again = missing) }
    }

    /** The page waits for the script that defines its card, and says [message] meanwhile. */
    fun waitFor(message: String) {
        this.message = message
        since = SystemClock.uptimeMillis()
        waitUntil(since + WebIslandCardView.SCRIPT_WAIT_MS)
        renewIfLost()
    }

    private fun waitUntil(time: Long) {
        came()
        end = time
        ctx.main.postDelayed(giveUp, maxOf(0L, time - SystemClock.uptimeMillis()))
    }

    /** The script came. */
    fun came() = ctx.main.removeCallbacks(giveUp)

    /**
     * The page's `scriptsMissing`: [said], and the ones of them it failed on [again] after it added them. Only files the dashboard
     * names as its resources count, whatever a page says.
     */
    fun missing(said: JSONArray?, again: JSONArray?) {
        val named = ctx.resources.mapTo(HashSet()) { it.url }
        fun ours(list: JSONArray?) = (0 until (list?.length() ?: 0)).mapNotNullTo(LinkedHashSet()) { i -> (list?.opt(i) as? String)?.takeIf { it in named && fetchable(it) } }
        files = ours(said)
        lost = files.filterTo(LinkedHashSet()) { it in given }
        ctx.session.lateScripts.wait(this, files, again = lost + ours(again))
        renewIfLost()
    }

    /** The page failed on a file it was given: a page of the legacy engine won't ask for it again, so the card gets a new one. */
    private fun renewIfLost() {
        if (lost.isEmpty() || !card.waitingForScript) return
        ctx.session.lateScripts.renew(this)
        given -= lost
        lost = emptySet()
    }

    /** The card's page left it, or the card left the dashboard. */
    fun end() {
        came()
        ctx.session.lateScripts.leave(this)
    }

    /** Whether the card shows ([IslandCard.setShown]). */
    fun setShown(now: Boolean) {
        val opened = now && !shown
        shown = now
        if (opened && files.isNotEmpty()) ctx.session.lateScripts.shown(this)
    }

    override fun addScript(file: String): Boolean {
        if (gone()) return false
        files = files - file
        given += file
        // A little longer, as the file was there only now. Never past the latest end, however often one comes.
        if (card.waitingForScript) waitUntil(minOf(maxOf(end, SystemClock.uptimeMillis() + GRACE_MS), since + LATEST_MS))
        tellPage(JSONObject().put("type", "addScript").put("file", file))
        return true
    }

    private fun fetchable(url: String) =
        url.startsWith("/") && !url.startsWith("//") || url.startsWith("http://") || url.startsWith("https://")

    companion object {
        /** What a page gets for a script it's given near the end of its wait, and how long it waits in all at most. */
        const val GRACE_MS = 30_000L
        const val LATEST_MS = WebIslandCardView.SCRIPT_WAIT_MS + 60_000L
    }
}
