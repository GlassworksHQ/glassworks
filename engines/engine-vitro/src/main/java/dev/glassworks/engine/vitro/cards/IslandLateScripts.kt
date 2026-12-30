/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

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

    /** What the page said is missing while it waits, for the error it becomes if the script never comes. */
    private var message = ""
    private var files: Set<String> = emptySet()
    private var shown = true

    /** The wait ends: the card is HA's error card for good and its page closes. Its missing files are still asked for. */
    private val giveUp = Runnable {
        if (!card.waitingForScript || gone()) return@Runnable
        val missing = files
        card.fail("island", IslandCardError(message))
        // After the error card took the page's place, which ends the page's own wait ([end]). A card gone by then stays gone.
        if (missing.isNotEmpty()) ctx.main.post { if (card.isAttachedToWindow) ctx.session.lateScripts.wait(this, missing, again = true) }
    }

    /** The page waits for the script that defines its card, and says [message] meanwhile. */
    fun waitFor(message: String) {
        this.message = message
        ctx.main.postDelayed(giveUp, WebIslandCardView.SCRIPT_WAIT_MS)
    }

    /** The script came. */
    fun came() = ctx.main.removeCallbacks(giveUp)

    /** The page's `scriptsMissing`: only files the dashboard names as its resources, whatever a page says. */
    fun missing(said: JSONArray?, again: Boolean) {
        val named = ctx.resources.mapTo(HashSet()) { it.url }
        files = (0 until (said?.length() ?: 0)).mapNotNullTo(LinkedHashSet()) { i -> (said?.opt(i) as? String)?.takeIf { it in named && fetchable(it) } }
        ctx.session.lateScripts.wait(this, files, again)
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
        if (opened && files.isNotEmpty()) ctx.session.lateScripts.shown()
    }

    override fun addScript(file: String): Boolean {
        if (gone()) return false
        files = files - file
        // As long again: the file was there only now.
        if (card.waitingForScript) { came(); ctx.main.postDelayed(giveUp, WebIslandCardView.SCRIPT_WAIT_MS) }
        tellPage(JSONObject().put("type", "addScript").put("file", file))
        return true
    }

    private fun fetchable(url: String) =
        url.startsWith("/") && !url.startsWith("//") || url.startsWith("http://") || url.startsWith("https://")
}
