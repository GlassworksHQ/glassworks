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

/**
 * What follows states for [this] from outside it, such as its conditions, and waits with its page ([setWaiting]). One that
 * follows nothing yet starts as the page is now: an answer can come while the page waits, and [setWaiting] has been here.
 */
internal fun View.pageStates(ctx: VitroCardContext): PageStates {
    val states = getTag(R.id.vitro_page_states) as? PageStates ?: PageStates(this, ctx).also { setTag(R.id.vitro_page_states, it) }
    states.startAs { waitsNow() }
    return states
}

/** Whether [this] waits now, as the nearest that was told knows: itself, a view it's in, or its page. Null while it's in none. */
private fun View.waitsNow(): Boolean? {
    val within = generateSequence(this) { it.parent as? View }
    for (view in within) when {
        view is CardSurface -> return view.hiddenByView
        view is WaitsWithPage -> return view.waits
        view is VitroView -> return within.takeWhile { it !== view }.firstNotNullOfOrNull { view.viewCache.cardsHidden[it] }
        view !== this -> (view.getTag(R.id.vitro_page_states) as? PageStates)?.let { return it.waits }
    }
    return null
}

/**
 * The states a heading or a badge follows. Every change leaves a note first, on the store's thread. While the page waits
 * ([waits]) that's all, and [show] draws what changed. Else a draw is posted. The main thread takes the note back before it
 * draws, so a change that comes as the page hides or shows is drawn once: posted, or by [show].
 *
 * Whatever throws goes to the card [owner] is or is in ([runGuarded]): that one shows HA's error card, and the page and the
 * other cards go on.
 */
internal class PageStates(private val owner: View, private val ctx: VitroCardContext) {
    private class Followed(val guard: () -> View, val draw: () -> Unit, val catchUp: () -> Unit) {
        @Volatile var late = false
        @Volatile var ended = false
        val posted = AtomicBoolean()
    }

    /** After a change left its note, before it looks whether the page waits (tests). */
    internal var onNoteForTests: (() -> Unit)? = null

    @Volatile var waits = false
        private set
    private val followed = ArrayList<Followed>()

    /** While nothing is followed there's nothing to catch up with: it waits or not as [now] says, null: as it did. */
    fun startAs(now: () -> Boolean?) {
        if (followed.isEmpty()) now()?.let { waits = it }
    }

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
            mine.late = true
            onNoteForTests?.invoke()
            if (!waits && mine.posted.compareAndSet(false, true)) ctx.main.post {
                mine.posted.set(false)
                // Hidden since: the note stays for [show].
                if (!waits) drawLate(mine, mine.draw)
            }
        }
        val ends = listen(changed)
        return {
            mine.ended = true
            ends.forEach { it() }
            followed -= mine
        }
    }

    private fun drawLate(one: Followed, draw: () -> Unit) {
        if (!one.late || one.ended) return
        one.late = false
        one.guard().runGuarded("update", draw)
    }

    fun hide() {
        waits = true
    }

    fun show() {
        waits = false
        for (one in followed.toList()) drawLate(one, one.catchUp)
    }
}
