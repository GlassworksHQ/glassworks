/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.ActionConfirmation
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/**
 * The confirmation HA's `handleAction` asks before an action with a `confirmation` (`showConfirmationDialog`, its
 * `dialog-box`, frontend 20261125.1). Its words, each the action's own when it sets them:
 *
 * | Part | HA's own |
 * |---|---|
 * | Title (`title`) | "Are you sure?" (`ui.dialogs.generic.default_confirmation_title`) |
 * | Text (`text`) | "Are you sure you want to run action 'Toggle'?" (`ui.panel.lovelace.cards.actions.action_confirmation`), the action named by the editor's word for it, or for a `perform-action` HA knows by the integration's and the action's own names ("Light: Turn on") |
 * | Cancel (`dismiss_text`) | "Cancel" (`ui.common.cancel`) |
 * | OK (`confirm_text`) | "OK" (`ui.common.ok`) |
 *
 * It is an alert `ha-dialog` ([ConfirmView]) at every window size, and only its buttons close it: not the scrim, Back
 * or Escape (`preventScrimClose`). [onConfirm] runs once, on OK; Cancel runs nothing.
 */
internal object HaConfirmDialog {
    /** The last dialog shown, for tests. */
    @Volatile internal var lastShown: Dialog? = null

    /** The last dialog's content, for tests. */
    @Volatile internal var lastView: ConfirmView? = null

    /** Asks [confirmation] for [action] and runs [onConfirm] on OK. Main thread. */
    fun ask(ctx: VitroCardContext, action: ActionConfig, confirmation: ActionConfirmation, onConfirm: () -> Unit) {
        val words = { name: String ->
            Words(
                title = confirmation.title ?: HaText.ui("ui.dialogs.generic.default_confirmation_title"),
                text = confirmation.text ?: HaText.ui("ui.panel.lovelace.cards.actions.action_confirmation", "action" to name),
                dismiss = confirmation.dismissText ?: HaText.ui("ui.common.cancel"),
                confirm = confirmation.confirmText ?: HaText.ui("ui.common.ok"),
            )
        }
        if (confirmation.text != null) {
            show(ctx, words(""), onConfirm)
            return
        }
        actionName(ctx, action) { name -> show(ctx, words(name), onConfirm) }
    }

    /** What the dialog says. */
    internal data class Words(val title: String, val text: String, val dismiss: String, val confirm: String)

    /**
     * How HA's text names [action]: a `call-service` or `perform-action` of a service Home Assistant has
     * (`get_services`) by its integration's title and the service's name in the user's language ("Light: Turn on"),
     * which HA's frontend loads before it asks; anything else by the action editor's word for it ("Toggle"), else the
     * action as written. [done] runs on the main thread.
     */
    internal fun actionName(ctx: VitroCardContext, action: ActionConfig, done: (String) -> Unit) {
        val plain = HaText.ui("ui.panel.lovelace.editor.action-editor.actions.${action.action}").ifEmpty { action.action }
        // JS's `split(".", 2)`: the first two pieces, whatever follows.
        val parts = action.service?.split('.')
        val domain = parts?.getOrNull(0).orEmpty()
        val service = parts?.getOrNull(1).orEmpty()
        if ((action.action != "call-service" && action.action != "perform-action") || parts == null) {
            done(plain)
            return
        }
        fun finish(name: String) = ctx.main.post { done(name) }
        ctx.callWs(JSONObject().put("type", "get_services")) { ok, result, _ ->
            val info = (result as? JSONObject)?.takeIf { ok }?.optJSONObject(domain)?.opt(service) as? JSONObject
            if (info == null) {
                finish(plain)
                return@callWs
            }
            fun translations(category: String, then: (JSONObject) -> Unit) {
                val msg = JSONObject().put("type", "frontend/get_translations").put("category", category)
                    .put("integration", JSONArray().put(domain)).put("language", HaLocale.current.language)
                ctx.callWs(msg) { found, res, _ ->
                    then((res as? JSONObject)?.takeIf { found }?.optJSONObject("resources") ?: JSONObject())
                }
            }
            translations("title") { titles ->
                translations("services") { services ->
                    val integration = titles.optString("component.$domain.title").ifEmpty { domain }
                    val placeholders = info.optJSONObject("description_placeholders")
                    val translated = services.optString("component.$domain.services.$service.name").let { raw ->
                        if (raw.isEmpty()) raw
                        else HaText.format(raw, placeholders?.let { p -> p.keys().asSequence().associateWith { p.opt(it) } }.orEmpty())
                    }
                    val name = translated.ifEmpty { (info.opt("name") as? String).orEmpty() }.ifEmpty { service }
                    finish("$integration: $name")
                }
            }
        }
    }

    private fun show(ctx: VitroCardContext, words: Words, onConfirm: () -> Unit) {
        var settled = false
        lateinit var dialog: Dialog
        lateinit var view: ConfirmView
        fun settle(confirmed: Boolean) {
            if (settled) return
            settled = true
            if (confirmed) onConfirm()
            view.playExit { runCatching { if (dialog.isShowing) dialog.dismiss() } }
        }
        runCatching {
            dialog = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar)
            view = ConfirmView(ctx, words, onDismiss = { settle(false) }, onConfirm = { settle(true) })
            dialog.setContentView(view)
            // `preventScrimClose`: Back (Escape's equal) and the scrim leave it open.
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            dialog.window?.let { w ->
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            dialog.show()
            view.playEnter()
            lastShown = dialog
            lastView = view
        }
    }
}

/**
 * [HaConfirmDialog]'s content: the scrim (`--mdc-dialog-scrim-color`, else 25 % black) and on it the alert
 * `ha-dialog`, centred: `min(580px, 95vw)` wide (its `medium` width) and at most the window less 80 px tall, on the
 * dialog surface with `--ha-border-radius-3xl` corners. Its `ha-dialog-header` holds the title alone, 20 px / 500 on a
 * 24 px line, 24 px in from either side and centred in its 48 px; the text (`p`, 14 px on a 1.6 line, the primary text
 * color) under it in `0 24px 24px`, scrolling when it's long; the footer (`12px 16px 16px`, the buttons at its end 12 px
 * apart) Cancel as a plain `ha-button`, then OK filled, which takes focus (HA's `autofocus`).
 */
@SuppressLint("ViewConstructor")
internal class ConfirmView(
    private val ctx: VitroCardContext,
    words: HaConfirmDialog.Words,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) : FrameLayout(ctx.context) {
    private val theme = ctx.theme

    val titleView: TextView = cssText(ctx, 20f, theme.primaryTextColor, Inter.MEDIUM).apply {
        text = words.title
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    val textView: TextView = cssText(ctx, 14f, theme.primaryTextColor).apply {
        text = words.text
        cssWrap()
    }
    val dismissButton = HaButton(ctx, accent = false).apply { setLabel(words.dismiss) }
    val confirmButton = HaButton(ctx, accent = true).apply { setLabel(words.confirm) }

    /** The dialog, without the scrim. */
    val panel: LinearLayout = object : LinearLayout(ctx.context) {
        // `max-height: calc(var(--safe-height) - var(--ha-space-20))`.
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val offered = MeasureSpec.getSize(heightMeasureSpec)
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED || offered <= 0) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }
            val cap = (offered - ctx.px(80f)).coerceAtLeast(0)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
        }
    }

    init {
        background = ColorDrawable(ThemeResolver.parseColor(theme.vars["mdc-dialog-scrim-color"]) ?: SCRIM)
        // The scrim takes its touches and does nothing with them (`preventScrimClose`).
        isClickable = true
        VitroAccess.notAControl(this)

        panel.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            VitroAccess.notAControl(this)
            background = GradientDrawable().apply {
                setColor(dialogSurface(theme))
                cornerRadius = RADIUS * ctx.dp
            }
            clipToOutline = true
        }
        lineBox(ctx, titleView, 20f, 1.2f)
        lineBox(ctx, textView, 14f, 1.6f, cumulative = true)

        // ha-dialog-header: `.header-bar` (4 px sides, 8 on a window at least 450 × 500), the empty navigation slot and
        // action items (8 px each), `.header-content` (10 px × 4 px, at least 48 px tall) and the alert title's own
        // sides (8 px, 4 on that window): 24 px either side at both sizes.
        val header = FrameLayout(ctx.context).apply {
            minimumHeight = ctx.px(48f)
            setPadding(ctx.px(24f), ctx.px(10f), ctx.px(24f), ctx.px(10f))
            addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        }
        panel.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val body = FrameLayout(ctx.context).apply {
            setPadding(ctx.px(24f), 0, ctx.px(24f), ctx.px(24f))
            addView(textView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val scroll = ScrollView(ctx.context).apply {
            isVerticalScrollBarEnabled = false
            addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))

        val footer = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(ctx.px(16f), ctx.px(12f), ctx.px(16f), ctx.px(16f))
        }
        dismissButton.setOnClickListener { onDismiss() }
        confirmButton.setOnClickListener { onConfirm() }
        footer.addView(dismissButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(40f)))
        footer.addView(confirmButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(40f)).apply { marginStart = ctx.px(12f) })
        panel.addView(footer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val screenW = ctx.context.resources.displayMetrics.widthPixels
        addView(panel, LayoutParams(min(ctx.px(WIDTH), (screenW * 0.95f).toInt()), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        // The dialog is named by its title, as HA's `accessibleLabel`.
        panel.contentDescription = words.title
        confirmButton.requestFocus()
    }

    /** Back and Escape leave it open, as HA's `preventScrimClose` does. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) return true
        return super.dispatchKeyEvent(event)
    }

    /** `ha-dialog`'s entrance, as the centred More Info dialog's: 0.94 → 1 and faded in over 200 ms. */
    fun playEnter() {
        panel.alpha = 0f
        panel.scaleX = ENTER_SCALE
        panel.scaleY = ENTER_SCALE
        background?.alpha = 0
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(ENTER_MS).setInterpolator(HaMotion.decelerate()).start()
        animateScrim(255, ENTER_MS)
    }

    /** Its exit, the entrance backwards over 180 ms, then [end]. */
    fun playExit(end: () -> Unit) {
        panel.animate().cancel()
        panel.animate().alpha(0f).scaleX(ENTER_SCALE).scaleY(ENTER_SCALE).setDuration(EXIT_MS)
            .setInterpolator(HaMotion.accelerate()).withEndAction(end).start()
        animateScrim(0, EXIT_MS)
    }

    private fun animateScrim(to: Int, duration: Long) {
        val scrim = background ?: return
        android.animation.ValueAnimator.ofInt(scrim.alpha, to).apply {
            this.duration = duration
            addUpdateListener { scrim.alpha = it.animatedValue as Int }
            start()
        }
    }

    private companion object {
        const val SCRIM = 0x40000000
        const val WIDTH = 580f
        const val RADIUS = 24f
        const val ENTER_SCALE = 0.94f
        const val ENTER_MS = 200L
        const val EXIT_MS = 180L
    }
}
