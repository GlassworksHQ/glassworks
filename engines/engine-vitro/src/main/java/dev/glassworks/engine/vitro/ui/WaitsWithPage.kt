/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.R
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A heading, a badge or Mushroom's chips: outside [CardSurface], and following states and the clock as cards do. While
 * nobody sees its page (another one is shown, the screensaver covers it, the screen is off) it does nothing, and it's
 * current again before the page draws. Main thread, but [waits] is read on the store's too.
 */
internal interface WaitsWithPage {
    val waits: Boolean

    fun setPageHidden(hidden: Boolean)
}

/**
 * Everything in [view] waits, or goes on: cards ([CardSurface.setViewHidden]), headings, badges and chips, and what follows
 * states for one of them ([pageStates]). Those come last: conditions open a card's gate only once the cards in it go on.
 */
internal fun setWaiting(view: View, hidden: Boolean) {
    if (view is CardSurface) view.setViewHidden(hidden)
    if (view is WaitsWithPage) view.setPageHidden(hidden)
    if (view is ViewGroup) for (i in 0 until view.childCount) view.getChildAt(i)?.let { setWaiting(it, hidden) }
    (view.getTag(R.id.vitro_page_states) as? PageStates)?.let { if (hidden) it.hide() else it.show() }
}

/** [view] was made for the view being built, on a frame of its own: when that page already waits, [view] does too. */
internal fun VitroView.waitAsPageDoes(view: View) {
    if (viewCache.cardsHidden[viewCache[scheduler.buildingIndex] ?: return] == true) setWaiting(view, true)
}

/** What follows states for [this] from outside it, such as its conditions, and waits with its page ([setWaiting]). */
internal fun View.pageStates(ctx: VitroCardContext): PageStates =
    getTag(R.id.vitro_page_states) as? PageStates ?: PageStates(this, ctx).also { setTag(R.id.vitro_page_states, it) }

/**
 * The states a heading or a badge follows. While its page waits ([waits]) a change only leaves a note, with nothing
 * posted, and [show] draws what changed. One that comes just then is either seen by [show] or posted, never lost.
 *
 * Whatever throws goes to the card [owner] is or is in ([runGuarded]): that one shows HA's error card, and the page and the
 * other cards go on.
 */
internal class PageStates(private val owner: View, private val ctx: VitroCardContext) {
    private class Followed(val guard: () -> View, val draw: () -> Unit, val catchUp: () -> Unit) {
        @Volatile var late = false
        val posted = AtomicBoolean()
    }

    @Volatile var waits = false
        private set
    private val followed = ArrayList<Followed>()

    fun follow(id: String, draw: () -> Unit): () -> Unit = follow(listOf(id), draw)

    /**
     * Runs [draw] on the main thread as one of [ids] changes, or once the page shows, until the handle this returns is
     * called. Changes that come together are drawn once. [catchUp]: what runs as the page shows instead, with no fade.
     * [guard]: whose card it is that fails when they throw, asked each time.
     */
    fun follow(ids: Collection<String>, draw: () -> Unit, catchUp: () -> Unit = draw, guard: () -> View = { owner }): () -> Unit =
        followIn({ changed -> ids.map { id -> ctx.store.subscribe(id) { changed() } } }, draw, catchUp, guard)

    /** [follow] for listeners of another kind: [listen] adds them and returns what ends each. */
    fun followIn(
        listen: (changed: () -> Unit) -> List<() -> Unit>, draw: () -> Unit, catchUp: () -> Unit = draw, guard: () -> View = { owner },
    ): () -> Unit {
        val mine = Followed(guard, draw, catchUp)
        followed += mine
        val changed = {
            if (waits) mine.late = true
            // Not waiting, or no longer: [show] may have looked already.
            if (!waits && mine.posted.compareAndSet(false, true)) ctx.main.post {
                mine.posted.set(false)
                mine.guard().runGuarded("update", mine.draw)
            }
        }
        val ends = listen(changed)
        return {
            ends.forEach { it() }
            followed -= mine
        }
    }

    fun hide() {
        waits = true
    }

    fun show() {
        waits = false
        for (one in followed.toList()) if (one.late && one in followed) {
            one.late = false
            one.guard().runGuarded("update", one.catchUp)
        }
    }
}
