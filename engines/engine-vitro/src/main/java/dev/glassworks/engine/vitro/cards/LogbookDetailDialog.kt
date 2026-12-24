/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.WindowManager
import dev.glassworks.engine.vitro.data.HaLocale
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
    private val ctx: VitroCardContext,
    private val entry: LogbookEntry,
    private val users: HaLogbook.Users,
    private val leaving: () -> Unit = {},
) {
    private var dialog: Dialog? = null
    private var snapshot: (() -> Unit)? = null
    private val load = LogbookDetailLoad(ctx, entry, users) { render() }
    private val names = HaConfirmDialog.ServiceNames.of(ctx.haBase)
    private val words = LogbookDetailWords(entry, { ctx.store[it] }, ::action)

    /** The dialog's content, for tests. */
    internal var view: LogbookDetailView? = null
        private set

    val isOpen: Boolean get() = dialog != null

    /** The dialog's own window while it's open (parity captures). */
    internal val window: Window? get() = dialog?.window

    /** Whether something it shows is still read (parity captures wait for it). */
    internal val isReading: Boolean get() = load.chain == null || !load.stateSettled

    fun show() {
        val shown = runCatching {
            val d = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar)
            val v = LogbookDetailView(ctx, entry, users = { users }, onClose = ::close, onEntity = ::openEntity, onTrace = ::openTrace)
            d.setContentView(v)
            d.setOnCancelListener { close() }
            d.window?.let { w ->
                w.keepPanelFullscreen(ctx.context)
                w.setLayout(MATCH_PARENT, MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            view = v
            dialog = d
            shown = WeakReference(this)
            load.start()
            render()
            d.show()
            v.playEnter()
        }
        if (shown.isFailure) end()
    }

    /** Closes it as HA's closes. Nothing is read or drawn for it from here on. */
    fun close() {
        val d = dialog ?: return
        val v = view
        end()
        if (v == null) d.dismiss() else v.playExit { runCatching { if (d.isShowing) d.dismiss() } }
    }

    private fun end() {
        load.stop()
        snapshot?.invoke()
        snapshot = null
        view?.stop()
        dialog = null
        view = null
    }

    /** Closed first: the sheet under it goes as the other entity's comes, and would leave the dialog's window behind. */
    private fun openEntity(id: String) {
        close()
        ctx.replaceMoreInfo(id)
    }

    private fun openTrace(path: String) {
        close()
        leaving()
        ctx.navigate(path)
    }

    private fun render() {
        val v = view ?: return
        val steps = load.chain?.let { words.steps(it, load.traces) }
        v.show(words.facts(load.previousState), load.stateSettled, steps, load.failed || load.slow, waiting = load.chain == null && !load.slow)
        follow(listOfNotNull(entry.entityId) + load.chain?.visibleRows(entry).orEmpty().mapNotNull { it.entityId } + steps.orEmpty().mapNotNull { it.cause?.entityId })
    }

    /** HA's page has every entity's state and name; one that isn't here yet is asked for, and the rows are drawn again with it. */
    private fun follow(ids: List<String>) {
        ids.forEach(ctx.watchEntity)
        if (snapshot != null || ids.all(ctx.store::isAnswered)) return
        snapshot = ctx.store.subscribeSnapshot {
            ctx.main.post {
                snapshot?.invoke() ?: return@post
                snapshot = null
                view?.redraw()
                render()
            }
        }
    }

    /** `computeServiceLabel`, the action's plain name until HA's words for it are here. */
    private fun action(domain: String, service: String): String {
        val language = HaLocale.current.language
        names.name(domain, service, language)?.let { return it.ifEmpty { service } }
        if (asked.add(domain)) names.load(ctx, domain, language) { ctx.main.post { render() } }
        return service
    }

    private val asked = HashSet<String>()

    companion object {
        private var shown: WeakReference<LogbookDetailDialog>? = null

        /** The detail that is open now (parity captures). */
        internal val open: LogbookDetailDialog? get() = shown?.get()?.takeIf { it.isOpen }
    }
}

/** The one detail a list of logbook rows has open. Whoever draws the rows [close]s it when they go. */
internal class LogbookDetails(private val ctx: VitroCardContext, private val leaving: () -> Unit = {}) {
    /** The one on screen, or the last one (tests). */
    internal var shown: LogbookDetailDialog? = null
        private set

    fun show(entry: LogbookEntry, users: HaLogbook.Users) {
        close()
        shown = LogbookDetailDialog(ctx, entry, users, leaving).also { it.show() }
    }

    fun close() {
        shown?.close()
    }
}
