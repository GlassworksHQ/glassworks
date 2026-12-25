/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.lang.ref.WeakReference

/**
 * "Create backup?", which Home Assistant asks before an update when a card says `backup: ask` (`dialog-update-backup`, the same
 * in 20260930.5, 20261028.8 and 20261125.5). Two of its three ends install the update, so nobody's answer is taken for one:
 *
 * | | |
 * |---|---|
 * | Create | [Answer.BACKUP] |
 * | No | [Answer.NO_BACKUP] |
 * | The close button, the scrim, Back; the page, the view or the connection gone, the panel asleep; it couldn't open, or is open already | [Answer.NONE] |
 */
internal object UpdateBackupDialog {
    enum class Answer { BACKUP, NO_BACKUP, NONE }

    private var shown: WeakReference<Dialog>? = null
    private var shownView: WeakReference<Question>? = null

    /** The one on screen, or the last one while anything holds it (tests). */
    internal val lastShown: Dialog? get() = shown?.get()
    internal val lastView: Question? get() = shownView?.get()

    /** Asks, over everything. [onAnswer] runs once. Main thread. */
    fun ask(ctx: VitroCardContext, onAnswer: (Answer) -> Unit) {
        val leaving = OpenWindows.activityOf(ctx.context)?.let { it.isFinishing || it.isDestroyed } == true
        if (leaving || lastShown?.isShowing == true || !OpenWindows.canOpen(ctx.context)) return onAnswer(Answer.NONE)
        var answered = false
        var dialog: Dialog? = null
        var view: Question? = null
        var unwatch: () -> Unit = {}
        fun settle(answer: Answer, now: Boolean = false) {
            if (answered) return
            answered = true
            unwatch()
            onAnswer(answer)
            val gone = { runCatching { dialog?.takeIf { it.isShowing }?.dismiss() }; Unit }
            if (now) gone() else view?.playExit(gone) ?: gone()
        }
        val opened = runCatching {
            val d = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar).also { dialog = it }
            val v = Question(ctx.forDialog(), ::settle).also { view = it }
            d.setContentView(v)
            d.setOnCancelListener { settle(Answer.NONE, now = true) }
            d.setOnDismissListener { settle(Answer.NONE, now = true) }
            d.window?.let { w ->
                w.keepPanelFullscreen(ctx.context)
                w.setLayout(MATCH_PARENT, MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            d.show()
            v.playEnter()
            shown = WeakReference(d)
            shownView = WeakReference(v)
            OpenWindows.add(OpenWindows.Window(ctx.context, dialog = d) { settle(Answer.NONE, now = true) })
            unwatch = ctx.watchConnection { up -> if (!up) ctx.main.post { settle(Answer.NONE, now = true) } }
        }
        if (opened.isFailure) settle(Answer.NONE, now = true)
    }

    /** `width="small"`: 320 px. The footer is `ha-dialog-footer`'s: `12px 16px 16px`, No plain and Create filled at its end, 12 px apart. */
    @SuppressLint("ViewConstructor")
    internal class Question(ctx: VitroCardContext, answer: (Answer) -> Unit) : HaDialogView(ctx, HaText.ui("ui.dialogs.update_backup.title"), 320f, { answer(Answer.NONE) }) {
        val no = HaButton(ctx, accent = false).apply { setFooterLabel(HaText.ui("ui.common.no")) }
        val create = HaButton(ctx, accent = true).apply { setFooterLabel(HaText.ui("ui.dialogs.update_backup.create")) }

        init {
            // Both install: neither takes the second tap of the one that opened it.
            no.ignoresEarlyTouches()
            create.ignoresEarlyTouches()
            no.setOnClickListener { answer(Answer.NO_BACKUP) }
            create.setOnClickListener { answer(Answer.BACKUP) }
            val footer = object : Row() {
                override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                    super.onLayout(changed, l, t, r, b)
                    no.alignFooterLabel(create.alignFooterLabel(0f))
                }
            }.apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding(ctx.px(16f), ctx.px(12f), ctx.px(16f), ctx.px(16f))
                addView(no, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(40f)))
                addView(create, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(40f)).apply { leftMargin = ctx.px(12f) })
            }
            fill(footer) { addView(line(HaText.ui("ui.dialogs.update_backup.text")), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
        }
    }
}
