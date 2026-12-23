/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * The dialogs, menus and tooltips open now. Each is a window of its own, over everything, which hiding the dashboard under
 * it doesn't close: it would wait over another view, HA's frontend, the screensaver's photos or a panel that sleeps, and
 * a touch on it, the one that wakes the panel too, would still act (#3981). So here is what happens to each:
 *
 * | | Another view, HA's frontend | The photos | Asleep under black | The screen off |
 * |---|---|---|---|---|
 * | A question, a code, a menu, a tooltip | closes | closes | closes | closes |
 * | One somebody chooses or writes in ([Window.input]) | closes | closes | is hidden | stays |
 * | One with something [Window.unsaved] | closes | is hidden | is hidden | stays |
 *
 * To close is to cancel. None opens while its dashboard is out of sight ([canOpen]). Main thread.
 */
internal object OpenWindows {
    /**
     * [anchor]: what it belongs to on the page, if anything. [close] cancels it, at once: there's nobody to see it fade.
     * [showing]: false once it's gone, however it went.
     */
    class Window(
        val context: Context, val anchor: View? = null, val input: Boolean = false, val unsaved: () -> Boolean = { false },
        val dialog: () -> Dialog? = { null }, val showing: () -> Boolean, val close: () -> Unit,
    ) {
        internal var view = -1
        private var hidden = false

        /** Android says a hidden dialog isn't showing. */
        internal val gone: Boolean get() = !hidden && !showing()

        internal fun end() {
            val d = dialog()
            close()
            // Its owner takes a hidden one for closed already.
            if (hidden) d?.dismiss()
            hidden = false
        }

        internal fun hide(hide: Boolean) {
            if (hidden == hide) return
            hidden = hide
            dialog()?.run { if (hide) hide() else show() }
        }
    }

    private val open = ArrayList<Window>(2)
    private val pages = WeakHashMap<Activity, WeakReference<VitroView>>()

    fun add(window: Window) {
        open.removeAll { it.gone }
        window.view = viewOf(window.context, window.anchor)
        open += window
    }

    /** [owner]'s dashboard came into sight or went out of it, or shows another view. */
    fun follow(owner: VitroView) {
        activityOf(owner.context)?.let { if (pages[it]?.get() !== owner) pages[it] = WeakReference(owner) }
        for (w in mine(owner)) when {
            !owner.dashboardShown || w.view != owner.currentViewIndex || w.anchor?.isShown == false -> w.end()
            owner.cover.dark -> if (w.input) w.hide(true) else w.end()
            owner.cover.covered -> if (w.input && w.unsaved()) w.hide(true) else w.end()
            !owner.activityShown -> if (!w.input) w.end()
            else -> w.hide(false)
        }
    }

    /** [owner] goes to another page. */
    fun leave(owner: VitroView) = mine(owner).forEach { it.end() }

    /** Whether somebody can see the dashboard one for [context] would open over, and [anchor] on it. */
    fun canOpen(context: Context, anchor: View? = null): Boolean {
        if (anchor != null && !(anchor.isAttachedToWindow && anchor.isShown)) return false
        val owner = ownerOf(context, anchor) ?: return true
        return owner.dashboardShown && owner.activityShown && !owner.cover.covered && !owner.cover.dark
    }

    /** The view on screen, for one that opens later: it doesn't, over another. */
    fun viewOf(context: Context, anchor: View? = null): Int = ownerOf(context, anchor)?.currentViewIndex ?: -1

    private fun mine(owner: VitroView): List<Window> {
        if (open.isEmpty()) return emptyList()
        open.removeAll { it.gone }
        return open.filter { ownerOf(it.context, it.anchor) === owner }
    }

    /** What's in a dialog of its own (a time's menu in the to-do editor) belongs to the dashboard of its activity. */
    private fun ownerOf(context: Context, anchor: View?): VitroView? =
        anchor?.let { a -> generateSequence(a.parent) { it.parent }.firstOrNull { it is VitroView } as VitroView? } ?: activityOf(context)?.let { pages[it]?.get() }

    /** The activity [context] is, or wraps (a card's font context wraps the page's). */
    fun activityOf(context: Context): Activity? {
        var c: Context? = context
        while (c != null && c !is Activity) c = (c as? ContextWrapper)?.baseContext
        return c as? Activity
    }
}
