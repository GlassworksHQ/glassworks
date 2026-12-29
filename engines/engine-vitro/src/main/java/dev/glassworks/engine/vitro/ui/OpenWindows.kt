/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import dev.glassworks.engine.hideKeyboard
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
 * To close is to cancel. None opens while its dashboard is out of sight ([canOpen]).
 *
 * A dashboard view beside the page ([IdleBlock]) has windows of its own when people use it, in a notification ([use]):
 * they close as it goes or is drawn anew ([letGo]), and whatever the page under it shows is nothing to them. The photos, the
 * black and the screen are as above. None opens from a view that's only looked at. Main thread.
 */
internal object OpenWindows {
    /**
     * [anchor]: what it belongs to on the page, if anything. [menu]: one somebody chooses from, not a tooltip ([holdsCards]).
     * [dialog]: itself, if it's one, else [showing] says whether it's there. [close] cancels it, at once: there's nobody to see it fade.
     */
    class Window(
        val context: Context, val anchor: View? = null, val menu: Boolean = false, val input: Boolean = false, val unsaved: () -> Boolean = { false },
        private val dialog: Dialog? = null, private val showing: () -> Boolean = { false }, private val close: () -> Unit,
    ) {
        internal var over: Any? = null
        private var hidden = false
        private var detached = false
        /**
         * Out of sight, with something nobody has sent yet: its card closes it as it goes. The panel's return to its start page
         * closes one on another view; on the start page it waits for somebody.
         */
        internal val keepsText: Boolean get() = hidden && unsaved()

        /** However it went. A dialog leaves the screen with its window, where a hidden one still is: `isShowing` is false for both. */
        internal val gone: Boolean get() = if (dialog != null) detached || dialog.window?.peekDecorView()?.parent == null else !showing()

        /** A visible modal dialog window (not a tooltip or dropdown popup) covering the dashboard. */
        internal val isModalDialog: Boolean get() = dialog != null && !hidden && !gone

        internal var ownerRef: WeakReference<VitroView>? = null

        internal fun attachModalWatcher() {
            val d = dialog ?: return
            val decor = d.window?.peekDecorView() ?: return
            decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    detached = false
                    ownerRef?.get()?.updateCamerasCovered()
                }
                override fun onViewDetachedFromWindow(v: View) {
                    detached = true
                    v.removeOnAttachStateChangeListener(this)
                    open.removeAll { it.gone }
                    ownerRef?.get()?.updateCamerasCovered()
                }
            })
            // If dismissed before the first traversal attaches the decor view, onViewDetachedFromWindow never fires.
            if (!decor.isAttachedToWindow) {
                ownerRef?.get()?.post {
                    open.removeAll { it.gone }
                    ownerRef?.get()?.updateCamerasCovered()
                }
            }
        }

        internal fun end() {
            close()
            if (dialog != null) detached = true
            dialog?.dismiss()
            ownerRef?.get()?.updateCamerasCovered()
        }

        internal fun hide(hide: Boolean) {
            if (hidden == hide || gone) return
            hidden = hide
            // Its keyboard is a window of its own, over the photos and the black.
            if (hide) dialog?.window?.decorView?.hideKeyboard()
            dialog?.run { if (hide) hide() else show() }
            ownerRef?.get()?.updateCamerasCovered()
        }
    }

    private val open = ArrayList<Window>(2)
    /** Each activity's page ([page]). */
    private val pages = WeakHashMap<Activity, WeakReference<VitroView>>()
    private val visits = WeakHashMap<VitroView, Int>()
    /** The views in use beside a page, with that page. */
    private val inUse = WeakHashMap<VitroView, WeakReference<VitroView>>()
    private val overSaver = WeakHashMap<VitroView, WeakReference<SaverTaps>>()

    fun add(window: Window) {
        open.removeAll { it.gone }
        window.over = spot(window.context, window.anchor)
        val owner = ownerOf(window.context, window.anchor)
        window.ownerRef = owner?.let(::WeakReference)
        open += window
        if (owner != null && window.isModalDialog) {
            window.attachModalWatcher()
            owner.updateCamerasCovered()
        }
    }

    /** True while any visible modal dialog registered for [owner] covers its dashboard. */
    fun hasModalDialog(owner: VitroView): Boolean = mine(owner).any { it.isModalDialog }

    /** [page]'s dashboard came into sight or went out of it, or shows another view. */
    fun follow(page: VitroView) {
        if (!isPage(page)) return
        for (owner in listOf(page) + beside(page)) for (w in mine(owner)) when {
            !inSight(owner) || w.over != spotOf(owner) || w.anchor?.let(::shows) == false -> w.end()
            page.cover.dark -> if (w.input) w.hide(true) else w.end()
            page.cover.covered -> if (w.input && w.unsaved()) w.hide(true) else w.end()
            !page.activityShown -> if (!w.input) w.end()
            else -> w.hide(false)
        }
        open.removeAll { it.gone }
    }

    /** [page] goes to another page, or goes: no window outlives it, nor one of a view beside it, and none asked for there opens later. */
    fun leave(page: VitroView) = (listOf(page) + beside(page)).forEach(::endAll)

    private fun endAll(owner: VitroView) {
        visits[owner] = (visits[owner] ?: 0) + 1
        val its = mine(owner)
        its.forEach { it.end() }
        open.removeAll(its) // nothing here holds on to an activity that goes
    }

    /** People use [view], beside [page] and made on a [BesideContext], until [letGo]. */
    fun use(view: VitroView, page: VitroView) { inUse[view] = WeakReference(page) }

    /** [view] is over the screensaver, until [letGo]: a card that wants to open a window there closes that instead. */
    fun tapped(view: VitroView, taps: SaverTaps) { overSaver[view] = WeakReference(taps) }

    /** [view], beside a page, goes: its windows do too, and one that was still looking something up never opens. */
    fun letGo(view: VitroView) {
        endAll(view)
        inUse.remove(view)
        overSaver.remove(view)
    }

    /** New cards now would take something of [owner]'s away from somebody: a menu that's open, or text that waits hidden. */
    fun holdsCards(owner: VitroView): Boolean = mine(owner).any { it.menu || it.keepsText }

    /** Whether somebody can see the dashboard one for [context] would open over, and [anchor] on it. */
    fun canOpen(context: Context, anchor: View? = null): Boolean {
        if (anchor != null && !shows(anchor)) return false
        val owner = ownerOf(context, anchor) ?: return true
        val page = if (isPage(owner)) owner else inUse[owner]?.get() ?: run {
            overSaver[owner]?.get()?.wake()
            return false
        }
        return inSight(owner) && page.activityShown && !page.cover.covered && !page.cover.dark
    }

    /** The page's dashboard can be behind Home Assistant's own page; a view beside it is there while it's on the screen. */
    private fun inSight(owner: VitroView): Boolean = if (isPage(owner)) owner.dashboardShown else shows(owner)

    /**
     * Whether [v] shows in its window. The activity's own window doesn't count: Android hides it as the screen goes off, and as
     * it's on again shows it only after everyone heard of the start, when [follow] looks. [VitroView.activityShown] says it.
     */
    private fun shows(v: View): Boolean {
        val window = activityOf(v.context)?.window?.peekDecorView()
        return v.isAttachedToWindow && generateSequence(v) { it.parent as? View }.all { it === window || it.visibility == View.VISIBLE }
    }

    private fun beside(page: VitroView): List<VitroView> = inUse.filterValues { it.get() === page }.keys.toList()

    /** The view on screen and the visit to its dashboard, for one that opens later: it doesn't, over another. */
    fun spot(context: Context, anchor: View? = null): Any? = ownerOf(context, anchor)?.let(::spotOf)
    private fun spotOf(owner: VitroView): Any = owner.currentViewIndex to (visits[owner] ?: 0)

    /**
     * [owner] is its activity's page: the engine has one at a time, and ends the one before first (`VitroEngine.open`).
     * Another dashboard view beside it opens windows only when people [use] it.
     */
    fun page(owner: VitroView) { activityOf(owner.context)?.let { pages[it] = WeakReference(owner) } }
    private fun isPage(owner: VitroView): Boolean = activityOf(owner.context)?.let { pages[it]?.get() }.let { it == null || it === owner }

    private fun mine(owner: VitroView): List<Window> {
        if (open.isEmpty()) return emptyList()
        open.removeAll { it.gone }
        return open.filter { ownerOf(it.context, it.anchor) === owner }
    }

    /** What's in a dialog of its own (a time's menu in the to-do editor) belongs to the view it was made for, by its [context]. */
    private fun ownerOf(context: Context, anchor: View?): VitroView? =
        anchor?.let { a -> generateSequence(a.parent) { it.parent }.firstOrNull { it is VitroView } as VitroView? }
            ?: beside(context) ?: activityOf(context)?.let { pages[it]?.get() }

    /** The view beside the page that [context] was made for ([BesideContext]); null for the page's own. */
    fun beside(context: Context): VitroView? = wraps(context).firstNotNullOfOrNull { (it as? BesideContext)?.view?.get() }

    /** The activity [context] is, or wraps (a card's font context wraps the page's). */
    fun activityOf(context: Context): Activity? = wraps(context).firstNotNullOfOrNull { it as? Activity }

    /** [context] and those it wraps. */
    private fun wraps(context: Context): Sequence<Context> = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
}

/** What a dashboard view beside the page is made on, so that a dialog one of its cards opens knows it isn't the page's ([OpenWindows]). */
internal class BesideContext(base: Context) : ContextWrapper(base) {
    var view: WeakReference<VitroView>? = null
}
