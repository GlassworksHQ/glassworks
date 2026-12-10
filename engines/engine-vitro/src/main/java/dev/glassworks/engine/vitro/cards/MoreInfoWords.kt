/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * How long a sheet waits for its entity's state words before it draws the state as Vitro has it (#1744): HA's dialog
 * never shows the raw state, and the words come in a round trip; one that never answers mustn't leave the sheet
 * without its text.
 */
internal const val MORE_INFO_WORDS_WAIT_MS = 1_000L

/**
 * A More Info sheet's wait for its entity's state words (not its icons, #1749). HA's frontend holds them from the start.
 * Vitro loads every loaded component's at connect too (`DisplayRequests`), but not an integration's (`translation_key`
 * words, which HA's frontend also loads at connect), nor a component loaded since, nor any before that request is
 * answered: such an entity outside the dashboard's has none yet when its sheet opens, and its row would read a raw state.
 *
 * [open] asks for them at once ([VitroCardContext.loadDisplay]), and while they're on their way the sheet's body and
 * footer are held back ([setShown] with [View.INVISIBLE]; its header shows). The hold lifts after a bind that drew the
 * words ([beforeBind], [afterBind]: they were in when it started; words landing mid-bind bring a re-render that does),
 * or once [MORE_INFO_WORDS_WAIT_MS] is over, or when the sheet is released (detached). Main thread.
 */
internal class MoreInfoWords(private val ctx: VitroCardContext, private val setShown: (visibility: Int) -> Unit) {
    private var entityId: String? = null

    /** [open] asked for the entity's words and they're on their way. */
    private var asked = false

    /** A bind since drew them: the sheet shows HA's words, not the raw state. */
    private var drawn = false

    /** True while the body is held back for the words, up to [MORE_INFO_WORDS_WAIT_MS] ([wait]). */
    private var holding = false
    private val wait = Runnable { giveUp() }

    /** The words were in when the bind under way started: what it draws is theirs. */
    private var inAtBind = false

    /**
     * Whether the sheet still waits for its entity's words: asked for as it opened, and not drawn yet. Only words on
     * their way count: with no connection, or for an id with no domain, nothing will come. It clears once a bind has
     * drawn them, not when they land (their re-render follows), and when the sheet stops waiting (its wait over,
     * released). The device parity run waits for it, as for a spinner (DialogPending, #1723).
     */
    val pending: Boolean get() = asked && !drawn

    /** The store tells the sheet as its words land, ahead of the other display data ([EntityStore.wordsWaiters]). */
    private var unwait: (() -> Unit)? = null

    /** The sheet opens for [id]: its words are asked for now, in the tap's own frame, before its body is built. */
    fun open(id: String) {
        ctx.main.removeCallbacks(wait)
        unwait?.invoke()
        entityId = id
        // Waited for before they're asked: an answer landing as [VitroCardContext.loadDisplay] returns is told too.
        unwait = ctx.store.wordsWaiters.waitFor(id)
        asked = ctx.loadDisplay(listOf(id)) && missing()
        drawn = false
        holding = asked
        if (holding) ctx.main.postDelayed(wait, MORE_INFO_WORDS_WAIT_MS) else stopWaiting()
    }

    private fun stopWaiting() {
        unwait?.invoke()
        unwait = null
    }

    /** The sheet is about to bind a state. */
    fun beforeBind() {
        inAtBind = !missing()
    }

    /** The sheet bound a state: drawn with the words if they were in as it started, and shown unless it still waits. */
    fun afterBind() {
        if (asked && !drawn && inAtBind) {
            drawn = true
            holding = false
            ctx.main.removeCallbacks(wait)
            stopWaiting()
        }
        setShown(if (holding) View.INVISIBLE else View.VISIBLE)
    }

    /** The sheet is released (dismissed, or detached, after which no bind comes): it waits no more, and shows. */
    fun release() {
        ctx.main.removeCallbacks(wait)
        stopWaiting()
        if (holding) giveUp()
    }

    /** Waits no more: the body shows what it has, and nothing counts as on its way. */
    private fun giveUp() {
        ctx.main.removeCallbacks(wait)
        stopWaiting()
        holding = false
        asked = false
        setShown(View.VISIBLE)
    }

    /**
     * Whether HA hasn't given Vitro the entity's state words yet (its domain's, or its integration's). Not its icons:
     * HA's dialog doesn't wait for one (#1749), and Vitro's draws its default until it comes.
     */
    private fun missing(): Boolean = entityId?.let { HaDisplay.wordsMissing(listOf(it)) } == true
}
