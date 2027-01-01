/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import dev.glassworks.engine.drawsBehindKeyboard
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * "Add timer" (`dialog-timer-list-create.ts`), a small `ha-dialog`: how long, five minutes at first, and a name if one is wanted. Start
 * is off without a duration, and while Home Assistant answers; what it refuses stays open with its reason.
 */
internal object TimerListCreateDialog {
    private var shown: WeakReference<Dialog>? = null
    private var shownView: WeakReference<Content>? = null

    /** The one on screen, or the last one while anything holds it (tests). */
    internal val lastShown: Dialog? get() = shown?.get()
    internal val lastView: Content? get() = shownView?.get()

    /** Opens it for [entityId], over everything. Main thread. */
    fun show(ctx: VitroCardContext, entityId: String) {
        if (lastShown?.isShowing == true || !OpenWindows.canOpen(ctx.context)) return
        var dialog: Dialog? = null
        var view: Content? = null
        var closed = false
        fun close(now: Boolean = false) {
            if (closed) return
            closed = true
            view?.gone = true
            val gone = { runCatching { dialog?.takeIf { it.isShowing }?.dismiss() }; Unit }
            if (now) gone() else view?.playExit(gone) ?: gone()
        }
        val opened = runCatching {
            val d = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar).also { dialog = it }
            val v = Content(ctx.forDialog(), entityId, ::close).also { view = it }
            d.setContentView(v)
            d.setTitle(HaText.ui("ui.components.timer-list.add_timer"))
            d.setOnCancelListener { close(now = true) }
            d.setOnDismissListener { close(now = true) }
            d.window?.let { w ->
                if (w.drawsBehindKeyboard(ctx.context)) v.avoidKeyboard()
                w.setLayout(MATCH_PARENT, MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
            d.showPanelDialog(ctx.context)
            v.playEnter()
            shown = WeakReference(d)
            shownView = WeakReference(v)
            OpenWindows.add(OpenWindows.Window(ctx.context, input = true, unsaved = { v.changed }, dialog = d) { close(now = true) })
        }
        if (opened.isFailure) close(now = true)
    }

    @SuppressLint("ViewConstructor")
    internal class Content(ctx: VitroCardContext, private val entityId: String, private val close: () -> Unit) :
        HaDialogView(ctx, HaText.ui("ui.components.timer-list.add_timer"), 320f, close) {
        /** HA's `_duration`, as its service takes it. */
        private var duration = JSONObject().put("minutes", 5)
        private var submitting = false

        /** Something was typed: a dialog nobody touched may go without a word. */
        internal var changed = false
            private set

        /** It's closing: a tap sends nothing any more, and an answer that comes now has nothing to change. */
        internal var gone = false

        internal val field = TimerDurationField(ctx)
        internal val name = HaInputField(ctx, rejectUnknown = false, draft = true)
        internal val error = HaAlert(ctx).apply { visibility = GONE }
        internal val cancel = HaButton(ctx, accent = false).apply { setFooterLabel(HaText.ui("ui.common.cancel")) }
        internal val start = HaButton(ctx, accent = true).apply { setFooterLabel(HaText.ui("ui.components.timer-list.start")) }

        init {
            val nameLabel = HaText.ui("ui.components.timer-list.name")
            field.bind(duration)
            field.onChange = {
                duration = it
                changed = true
                refresh()
            }
            name.bind(value = "", label = nameLabel, name = nameLabel, disabled = false)
            name.onInput = { changed = true }
            cancel.setGuardedClickListener { close() }
            start.setGuardedClickListener { submit() }
            fill(footer(cancel, start)) {
                addView(error, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(durationLabel(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(field, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(56f)).apply {
                    bottomMargin = ctx.px(16f)
                    // `.time-input-wrap { padding-right: 3px }`, on the right in every language.
                    rightMargin = ctx.px(3f)
                })
                addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            refresh()
        }

        /** `ha-base-time-input`'s `<label>`, with the star of a required field. */
        private fun durationLabel(): View = cssText(ctx, ctx.pageSize(PageSize.S), theme.primaryTextColor).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            text = "${HaText.ui("ui.components.timer-list.duration")} *"
            setCssLetterSpacing(0.0178571429f)
            // Inline in a line of the dialog's 14 px text, `line-height: normal`: 16.4 px, its baseline 2 px under where its own line has it.
            setPaddingRelative(ctx.px(4f), ctx.px(2f), 0, 0)
            lineBox(ctx, this, ctx.pageSize(PageSize.S), 1.2f, gecko = true)
        }

        private fun seconds() = duration.optLong("hours") * 3600 + duration.optLong("minutes") * 60 + duration.optLong("seconds")

        private fun refresh() = start.setState(enabled = !submitting && seconds() > 0, loading = false)

        /** `createTimerListTimer`: one timer, as typed. */
        private fun submit() {
            if (gone || submitting) return
            // HA's field says what was typed as the tap takes its focus. A tap here takes none.
            field.commit()
            if (seconds() <= 0) return
            submitting = true
            error.visibility = GONE
            refresh()
            val data = JSONObject().put("duration", duration)
            name.text.trim().takeIf { it.isNotEmpty() }?.let { data.put("name", it) }
            val message = JSONObject().put("type", "call_service").put("domain", "timer_list").put("service", "create_timer")
                .put("service_data", data).put("target", JSONObject().put("entity_id", entityId))
            ctx.callWs(message) { ok, _, refusal ->
                ctx.main.post {
                    if (gone) return@post
                    submitting = false
                    if (ok) return@post close()
                    error.bind(refusal?.text("message") ?: HaText.ui("ui.notification_toast.action_failed", "service" to "timer_list.create_timer"))
                    error.visibility = VISIBLE
                    refresh()
                }
            }
        }
    }
}
