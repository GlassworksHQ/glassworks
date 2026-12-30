/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Handler
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityStore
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

/** Everything in [view] waits, or goes on: cards ([CardSurface.setViewHidden]), headings, badges and chips. */
internal fun setWaiting(view: View, hidden: Boolean) {
    if (view is CardSurface) view.setViewHidden(hidden)
    if (view is WaitsWithPage) view.setPageHidden(hidden)
    if (view is ViewGroup) for (i in 0 until view.childCount) view.getChildAt(i)?.let { setWaiting(it, hidden) }
}

/**
 * The states a heading or a badge follows. While its page waits ([waits]) a change only leaves a note, with nothing
 * posted, and [show] draws what changed. One that comes just then is either seen by [show] or posted, never lost.
 */
internal class PageStates(private val store: EntityStore, private val main: Handler) {
    private class Followed(val draw: () -> Unit) {
        @Volatile var late = false
        val posted = AtomicBoolean()
    }

    @Volatile var waits = false
        private set
    private val followed = ArrayList<Followed>()

    fun follow(id: String, draw: () -> Unit): () -> Unit = follow(listOf(id), draw)

    /**
     * Runs [draw] on the main thread as one of [ids] changes, or once the page shows, until the handle this returns is
     * called. Changes that come together are drawn once.
     */
    fun follow(ids: Collection<String>, draw: () -> Unit): () -> Unit {
        val mine = Followed(draw)
        followed += mine
        val changed = {
            if (waits) mine.late = true
            // Not waiting, or no longer: [show] may have looked already.
            if (!waits && mine.posted.compareAndSet(false, true)) main.post {
                mine.posted.set(false)
                mine.draw()
            }
        }
        val ends = ids.map { id -> store.subscribe(id) { changed() } }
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
        for (one in followed.toList()) if (one.late) {
            one.late = false
            one.draw()
        }
    }
}
