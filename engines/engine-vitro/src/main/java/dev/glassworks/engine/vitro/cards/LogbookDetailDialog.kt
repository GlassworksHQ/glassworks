/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.WindowManager
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.lang.ref.WeakReference

/**
 * What HA shows when a logbook entry is tapped (`dialog-logbook-detail`, frontend 20261125.5, the same in 2026.10 and
 * 2026.11): what the entry says, and under "What happened" each step that led to it. Its facts are there at once, and the
 * steps once [LogbookDetailLoad] has them.
 *
 * [leaving] runs before the page goes elsewhere (a trace), for whoever stands over the page: the More Info sheet. Whoever
 * opened the detail closes it when they go ([close]): nothing is read for it after that.
 */
internal class LogbookDetailDialog(
    ctx: VitroCardContext,
    private val entry: LogbookEntry,
    private val users: HaLogbook.Users,
    private val leaving: () -> Unit = {},
) {
    private val ctx = ctx.forDialog()
    private var dialog: Dialog? = null
    private var snapshot: (() -> Unit)? = null
    private val load = LogbookDetailLoad(ctx, entry, users) { render() }
    private val names = HaConfirmDialog.ServiceNames.of(ctx.haBase)
    private val words = LogbookDetailWords(entry, { ctx.store[it] }, ::action, HaRelease.has(HaChange.LOGBOOK_LOGGED_NAME, ctx.haConfig()))

    /** The dialog's content, for tests. */
    internal var view: LogbookDetailView? = null
        private set

    /** On its way out: its window is still there for the exit's 180 ms, and nothing in it does anything. */
    private var leavingScreen = false

    val isOpen: Boolean get() = dialog != null && !leavingScreen

    /** The dialog's own window while it's open (parity captures). */
    internal val window: Window? get() = dialog?.window?.takeIf { isOpen }

    /** Whether something it shows is still read (parity captures wait for it). */
    internal val isReading: Boolean get() = load.chain == null || !load.stateSettled

    fun show() {
        if (!OpenWindows.canOpen(ctx.context)) return
        val shown = runCatching {
            val d = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar)
            val v = LogbookDetailView(ctx, entry, users = { users }, onClose = ::close, onEntity = ::openEntity, onTrace = ::openTrace, picture = ::picture)
            d.setContentView(v)
            d.setOnCancelListener { close() }
            d.window?.let { w ->
                w.setLayout(MATCH_PARENT, MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            view = v
            dialog = d
            shown = WeakReference(this)
            load.start()
            // The action's name is asked for with the rest, so its line seldom reads "light.turn_on" first.
            if (entry.contextEventType == "call_service") entry.contextDomain?.let(::nameActions)
            render()
            d.showPanelDialog(ctx.context)
            OpenWindows.add(OpenWindows.Window(ctx.context, dialog = d, close = ::gone))
            v.playEnter()
        }
        shown.exceptionOrNull()?.let { e ->
            VitroFailures.report("logbook-detail", null, e)
            gone()
        }
    }

    /** Closes it as HA's closes. Nothing is read or drawn for it from here on. */
    fun close() {
        if (!isOpen) return
        leavingScreen = true
        end()
        view?.playExit(::gone) ?: gone()
    }

    private fun end() {
        load.stop()
        snapshot?.invoke()
        snapshot = null
        view?.stop()
        brands?.close()
        brands = null
    }

    private var brands: HaBrandPictures? = null

    private fun picture(domain: String): View? = (brands ?: HaBrandPictures(ctx) {
        view?.redraw()
        render()
    }.also { brands = it; it.start() }).icon(domain)

    /** Its window goes now, whatever still moves in it. */
    private fun gone() {
        end()
        val d = dialog
        dialog = null
        view = null
        runCatching { if (d?.isShowing == true) d.dismiss() }
    }

    /** Closed first: the sheet under it goes as the other entity's comes, and would leave the dialog's window behind. */
    private fun openEntity(id: String) {
        if (!isOpen) return
        close()
        ctx.replaceMoreInfo(id)
    }

    private fun openTrace(path: String) {
        if (!isOpen) return
        close()
        leaving()
        ctx.navigate(path)
    }

    private fun render() {
        val v = view?.takeIf { !leavingScreen } ?: return
        val steps = load.chain?.let { words.steps(it, load.traces) }
        v.show(words.facts(load.previousState), load.stateSettled, steps, load.failed || load.slow, waiting = load.chain == null && !load.slow)
        follow(listOfNotNull(entry.entityId) + load.chain?.visibleRows(entry).orEmpty().mapNotNull { it.entityId } + steps.orEmpty().mapNotNull { it.cause?.entityId })
    }

    /** HA's page has every entity's state and name; one that isn't here yet is asked for, and the rows are drawn again with it. */
    private fun follow(ids: List<String>) {
        ids.forEach(ctx::watchEntity)
        if (snapshot != null || ids.all(ctx.store::isSettled)) return
        snapshot = ctx.store.subscribeSnapshot {
            ctx.main.post {
                snapshot?.invoke() ?: return@post
                snapshot = null
                view?.redraw()
                render()
            }
        }
    }

    /** `computeServiceLabel`: the action's name, `light.turn_on` until HA's words for it are here, and without any. */
    private fun action(domain: String, service: String): String {
        names.label(domain, service, HaLocale.current.language)?.let { return it }
        nameActions(domain)
        return "$domain.$service"
    }

    /** `loadBackendTranslation("services", domain)`. */
    private fun nameActions(domain: String) {
        if (asked.add(domain)) names.load(ctx, domain, HaLocale.current.language) { ctx.main.post { render() } }
    }

    private val asked = HashSet<String>()

    companion object {
        private var shown: WeakReference<LogbookDetailDialog>? = null

        /** The detail that is open now (parity captures). */
        internal val open: LogbookDetailDialog? get() = shown?.get()?.takeIf { it.isOpen }

        /** The page of [context] is going away (`close`): its detail goes at once, one on its way out too. Main thread. */
        fun closeFor(context: Context) {
            val d = shown?.get() ?: return
            var c: Context? = d.ctx.context
            while (c != null && c !== context) c = (c as? ContextWrapper)?.baseContext
            if (c != null) d.gone()
        }
    }
}

/** The one detail a list of logbook rows has open. Whoever draws the rows [close]s it when they go. */
internal class LogbookDetails(private val ctx: VitroCardContext, private val leaving: () -> Unit = {}) {
    /** The one on screen, or the last one (tests). */
    internal var shown: LogbookDetailDialog? = null
        private set

    fun show(entry: LogbookEntry, users: HaLogbook.Users) {
        if (ctx.scope.lookOnly) return // its own window, over the screensaver
        close()
        shown = LogbookDetailDialog(ctx, entry, users, leaving).also { it.show() }
    }

    fun close() {
        shown?.close()
    }
}
