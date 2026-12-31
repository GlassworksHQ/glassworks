/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.ActionConfirmation
import dev.glassworks.engine.vitro.ui.followPageParagraph
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.displayWidthPx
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
    /** The actions the action editor names (`ui.panel.lovelace.editor.action-editor.actions.*`). */
    private val ACTION_NAMES = listOf("perform-action", "more-info", "toggle", "navigate", "assist", "url", "none")

    /**
     * The HA strings the dialog reads. [HaText] carries HA's English for each ([HaText.builtIn]), so a first start
     * that hasn't read HA's translation files yet still asks in words, as it does for a failed call's toast.
     */
    internal val STRING_KEYS = listOf(
        "ui.dialogs.generic.default_confirmation_title",
        "ui.panel.lovelace.cards.actions.action_confirmation",
        "ui.common.cancel",
        "ui.common.ok",
    ) + ACTION_NAMES.map { "ui.panel.lovelace.editor.action-editor.actions.$it" }

    /** The dialog on screen, or the last one (tests). Weak: a closed dialog and its activity aren't kept. */
    private var shown: java.lang.ref.WeakReference<Dialog>? = null
    private var shownView: java.lang.ref.WeakReference<ConfirmView>? = null

    /** The context whose confirmation is being asked (looked up or on screen), weakly; null when none is. */
    private var asking: java.lang.ref.WeakReference<android.content.Context>? = null

    /** Counts asks and [closeFor]s: a lookup that answers after either shows nothing. Main thread. */
    private var generation = 0

    /** When the ask in progress began looking its words up ([SystemClock.elapsedRealtime]); -1 once it shows or ends. */
    private var lookupSince = -1L

    /** Where it was asked ([OpenWindows.spot]). */
    private var lookupOver: Any? = null

    /**
     * Whether a confirmation is being asked: its dialog is on screen, or its words are being looked up (for at most
     * [LOOKUP_GRACE_MS], so a lookup that never answers can't keep every later confirmation away). One whose view or dashboard
     * is gone since opens nothing any more, and holds nothing up.
     */
    private fun busy(): Boolean {
        val owner = asking?.get() ?: return false
        // A page that went without closing its confirmation holds nothing up.
        if (OpenWindows.activityOf(owner)?.let { it.isFinishing || it.isDestroyed } == true) return false
        if (shown?.get()?.isShowing == true && shownGeneration == generation) return true
        return lookupSince >= 0 && lookupOver == OpenWindows.spot(owner) && android.os.SystemClock.elapsedRealtime() - lookupSince < LOOKUP_GRACE_MS
    }

    /** The ask [shown] belongs to. */
    private var shownGeneration = -1

    /** How long an ask waits for its words before another may start. */
    private const val LOOKUP_GRACE_MS = 10_000L

    /** The dialog shown last, while anything still holds it (tests). */
    internal val lastShown: Dialog? get() = shown?.get()

    /** Its content, while anything still holds it (tests). */
    internal val lastView: ConfirmView? get() = shownView?.get()

    /** Forgets the last dialog and any ask in progress (tests). */
    internal fun forget() {
        shown = null
        shownView = null
        asking = null
        lookupSince = -1L
        generation++
        ServiceNames.reset()
    }

    /**
     * Asks [confirmation] for [action] and runs [onConfirm] on OK. Main thread. While a confirmation is being asked
     * (its words looked up, or its dialog on screen) another ask does nothing: HA's dialog covers the dashboard, so a
     * second tap can't reach a card, and a second dialog would run the action twice.
     */
    fun ask(ctx: VitroCardContext, action: ActionConfig, confirmation: ActionConfirmation, onConfirm: () -> Unit) {
        if (confirmation.text != null) return ask(ctx, words(confirmation, ""), onConfirm)
        if (busy()) return
        asking = java.lang.ref.WeakReference(ctx.context)
        val gen = ++generation
        lookupSince = android.os.SystemClock.elapsedRealtime()
        val over = OpenWindows.spot(ctx.context)
        lookupOver = over
        actionName(ctx, action) { name -> show(ctx, gen, words(confirmation, name), onConfirm, over = over) }
    }

    /** What [confirmation] says for an action named [action], HA's own words where it has none. */
    fun words(confirmation: ActionConfirmation, action: String) = Words(
        title = confirmation.title ?: HaText.ui("ui.dialogs.generic.default_confirmation_title"),
        text = confirmation.text ?: HaText.ui("ui.panel.lovelace.cards.actions.action_confirmation", "action" to action),
        dismiss = confirmation.dismissText ?: HaText.ui("ui.common.cancel"),
        confirm = confirmation.confirmText ?: HaText.ui("ui.common.ok"),
    )

    /**
     * Asks [words] directly (such as a destructive delete confirmation) and runs [onConfirm] on confirm or [onDismiss]
     * on cancel. Main thread.
     */
    fun ask(ctx: VitroCardContext, words: Words, onConfirm: () -> Unit, onDismiss: () -> Unit = {}) {
        if (busy()) {
            onDismiss()
            return
        }
        asking = java.lang.ref.WeakReference(ctx.context)
        val gen = ++generation
        lookupSince = android.os.SystemClock.elapsedRealtime()
        show(ctx, gen, words, onConfirm, onDismiss)
    }

    /**
     * Closes the confirmation [context] is asking, without running its action, and drops a lookup still out for it:
     * the page that asked is going away (`close`). Main thread.
     */
    fun closeFor(context: android.content.Context) {
        // The card's context may wrap the page's (a card's own fonts): any context in its chain is the page's.
        var c: android.content.Context? = asking?.get() ?: return
        while (c != null && c !== context) c = (c as? android.content.ContextWrapper)?.baseContext
        if (c == null) return
        asking = null
        lookupSince = -1L
        generation++
        shown?.get()?.let { d -> runCatching { if (d.isShowing) d.dismiss() } }
    }

    /** Counts [forgetServer]s: what was pressed under one sign-in never goes to the next. Main thread. */
    internal var home = 0
        private set

    /**
     * [page] leaves the Home Assistant at [haBase], or its sign-in: a confirmation or a code still asked goes unanswered
     * (its OK would act on the next one, a lock's too), and so do the names read there.
     */
    fun forgetServer(page: android.content.Context, haBase: String) {
        home++
        closeFor(page)
        HaCodeDialog.closeFor(page)
        ServiceNames.forget(haBase)
    }

    /** What the dialog says. [destructive] styles the confirm button as danger and focuses Cancel instead (`dialog-box`). */
    internal data class Words(val title: String, val text: String, val dismiss: String, val confirm: String, val destructive: Boolean = false)

    /**
     * How HA's text names [action]: a `call-service` or `perform-action` of a service Home Assistant has by its
     * integration's title and the service's name in the user's language ("Light: Turn on"); anything else by the
     * action editor's word for it ("Toggle"), else the action as written. HA's frontend has the services
     * (`hass.services`) and keeps the translations it loaded, so its dialog opens at once: Vitro keeps what it read
     * ([ServiceNames]) and answers from it at once, offline too, and asks Home Assistant only for what it hasn't read
     * yet. [done] runs on the main thread, at once when nothing had to be asked.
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
        val names = ServiceNames.of(ctx.haBase)
        val language = HaLocale.current.language
        names.name(domain, service, language)?.let { known ->
            done(known.ifEmpty { plain })
            names.refresh(ctx)
            return
        }
        names.load(ctx, domain, language) { ctx.main.post { done(names.name(domain, service, language)?.ifEmpty { plain } ?: plain) } }
    }

    /** [over]: the view it was asked on. */
    private fun show(ctx: VitroCardContext, gen: Int, words: Words, onConfirm: () -> Unit, onDismiss: () -> Unit = {}, over: Any? = OpenWindows.spot(ctx.context)) {
        // A close (the page went) or another ask since this one began: nothing to show.
        if (gen != generation || asking?.get() !== ctx.context) return
        lookupSince = -1L
        val activity = OpenWindows.activityOf(ctx.context)
        val gone = activity != null && (activity.isFinishing || activity.isDestroyed)
        if (gone || over != OpenWindows.spot(ctx.context) || !OpenWindows.canOpen(ctx.context)) {
            asking = null
            onDismiss()
            return
        }
        var settled = false
        lateinit var dialog: Dialog
        lateinit var view: ConfirmView
        var unwatch: () -> Unit = {}
        fun settle(confirmed: Boolean, now: Boolean = false) {
            if (settled) return
            settled = true
            unwatch()
            // Closed for its page meanwhile ([closeFor]): its OK runs nothing.
            val current = gen == generation
            if (current) asking = null
            if (confirmed && current) onConfirm() else if (!confirmed && current) onDismiss()
            val dismiss = { runCatching { if (dialog.isShowing) dialog.dismiss() }; Unit }
            if (now) dismiss() else view.playExit(dismiss)
        }
        val opened = runCatching {
            dialog = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar)
            view = ConfirmView(ctx.forDialog(), words, onDismiss = { settle(false) }, onConfirm = { settle(true) })
            dialog.setContentView(view)
            // `preventScrimClose`: Back (Escape's equal) and the scrim leave it open.
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            dialog.window?.let { w ->
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            dialog.showPanelDialog(ctx.context)
            view.playEnter()
            shown = java.lang.ref.WeakReference(dialog)
            shownView = java.lang.ref.WeakReference(view)
            shownGeneration = gen
            dialog.setOnDismissListener { unwatch() }
            OpenWindows.add(OpenWindows.Window(ctx.context, dialog = dialog) { settle(false, now = true) })
            // What it asked may not hold any more once Home Assistant is back.
            unwatch = ctx.watchConnection { up -> if (!up) ctx.main.post { settle(false, now = true) } }
        }
        if (opened.isFailure) {
            asking = null
            onDismiss()
        }
    }

    /**
     * What Vitro has read of one Home Assistant's services and their names, as HA's frontend holds `hass.services`
     * and the translations it loaded: per service its own `name` and `description_placeholders` (`get_services`), and
     * per language and integration its title and services' names (`frontend/get_translations`, `title` and
     * `services`). Services are read again in the background once they are [SERVICES_TTL_MS] old, as HA follows
     * services that come and go; a language's names stay. Main thread, but for the lookups' answers.
     */
    internal class ServiceNames {
        private class Service(val name: String?, val placeholders: Map<String, Any?>)

        @Volatile private var services: Map<String, Map<String, Service>>? = null
        @Volatile private var servicesAt = 0L
        @Volatile private var servicesLoading = false
        private val titles = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val serviceTitles = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()

        /**
         * The name HA's dialog gives [domain].[service] in [language] from what's been read: null when something it
         * needs hasn't been read, empty when HA has no such service (the action's plain word names it then).
         */
        fun name(domain: String, service: String, language: String): String? {
            val all = services ?: return null
            val info = all[domain]?.get(service) ?: return ""
            val title = titles["$language|$domain"] ?: return null
            val resources = serviceTitles["$language|$domain"] ?: return null
            return "${title.ifEmpty { domain }}: ${plain(resources, domain, service, info).ifEmpty { service }}"
        }

        /** `computeServiceLabel`: the action's name alone, "domain.service" for one without; null while something isn't read. */
        fun label(domain: String, service: String, language: String): String? {
            val all = services ?: return null
            val resources = serviceTitles["$language|$domain"] ?: return null
            return plain(resources, domain, service, all[domain]?.get(service)).ifEmpty { "$domain.$service" }
        }

        private fun plain(resources: JSONObject, domain: String, service: String, info: Service?): String {
            val raw = resources.optString("component.$domain.services.$service.name")
            return if (raw.isEmpty()) info?.name.orEmpty() else HaText.format(raw, info?.placeholders.orEmpty())
        }

        /** Reads what [name] lacks for [domain] in [language], then calls [done] (any thread), read or not. */
        fun load(ctx: VitroCardContext, domain: String, language: String, done: () -> Unit) {
            val left = java.util.concurrent.atomic.AtomicInteger(1)
            fun step() { if (left.decrementAndGet() == 0) done() }
            if (services == null) {
                left.incrementAndGet()
                loadServices(ctx) { step() }
            }
            if (!titles.containsKey("$language|$domain") || !serviceTitles.containsKey("$language|$domain")) {
                left.incrementAndGet()
                loadNames(ctx, domain, language) { step() }
            }
            step()
        }

        /** Reads the services again in the background when they're [SERVICES_TTL_MS] old. */
        fun refresh(ctx: VitroCardContext) {
            if (android.os.SystemClock.elapsedRealtime() - servicesAt >= SERVICES_TTL_MS) loadServices(ctx) {}
        }

        private fun loadServices(ctx: VitroCardContext, done: () -> Unit) {
            if (servicesLoading) {
                done()
                return
            }
            servicesLoading = true
            ctx.callWs(JSONObject().put("type", "get_services")) { ok, result, _ ->
                val all = (result as? JSONObject)?.takeIf { ok }
                if (all != null) {
                    val read = HashMap<String, Map<String, Service>>(all.length() * 2)
                    for (d in all.keys()) {
                        val list = all.optJSONObject(d) ?: continue
                        val byName = HashMap<String, Service>(list.length() * 2)
                        for (s in list.keys()) {
                            val info = list.optJSONObject(s) ?: JSONObject()
                            val p = info.optJSONObject("description_placeholders")
                            byName[s] = Service(info.opt("name") as? String, p?.keys()?.asSequence()?.associateWith { p.opt(it) }.orEmpty())
                        }
                        read[d] = byName
                    }
                    services = read
                    servicesAt = android.os.SystemClock.elapsedRealtime()
                }
                servicesLoading = false
                done()
            }
        }

        private fun loadNames(ctx: VitroCardContext, domain: String, language: String, done: () -> Unit) {
            fun ask(category: String, then: (JSONObject?) -> Unit) {
                val msg = JSONObject().put("type", "frontend/get_translations").put("category", category)
                    .put("integration", JSONArray().put(domain)).put("language", language)
                ctx.callWs(msg) { found, res, _ -> then((res as? JSONObject)?.takeIf { found }?.optJSONObject("resources")) }
            }
            ask("title") { titleRes ->
                ask("services") { serviceRes ->
                    // Kept only when both came back: a lookup that failed (offline) is asked again next time.
                    if (titleRes != null && serviceRes != null) {
                        titles["$language|$domain"] = titleRes.optString("component.$domain.title")
                        serviceTitles["$language|$domain"] = serviceRes
                    }
                    done()
                }
            }
        }

        companion object {
            /** How long the services read stand before a confirmation reads them again in the background. */
            const val SERVICES_TTL_MS = 5 * 60_000L

            private val byServer = java.util.concurrent.ConcurrentHashMap<String, ServiceNames>()

            /** The Home Assistant version each server's names were read under ([noteVersion]). */
            private val versions = java.util.concurrent.ConcurrentHashMap<String, String>()

            /** Two homes in Pocket may be at one address. On a wall panel the space is always "". */
            private fun key(haBase: String) = dev.glassworks.web.HaPageData.space + haBase

            fun of(haBase: String): ServiceNames = byServer.getOrPut(key(haBase)) { ServiceNames() }

            /** Forgets what [haBase]'s confirmations read: signed out, or the panel moved to another Home Assistant. */
            fun forget(haBase: String) {
                byServer.remove(key(haBase))
                versions.remove(key(haBase))
            }

            /**
             * A connection to [haBase] reports Home Assistant [version] (any thread): names read under another version
             * (an upgrade, or another Home Assistant at the same address) are forgotten, and read again when asked.
             */
            fun noteVersion(haBase: String, version: String) {
                val before = versions.put(key(haBase), version)
                if (before != null && before != version) byServer.remove(key(haBase))
            }

            /** Forgets every server's (tests). */
            internal fun reset() {
                byServer.clear()
                versions.clear()
            }
        }
    }
}

/**
 * [HaConfirmDialog]'s content: the dialog backdrop and on it the alert
 * `ha-dialog`, centred: `min(580px, 95vw)` wide (its `medium` width) and at most the window less 80 px tall, on the
 * dialog surface with `--ha-border-radius-3xl` corners. Its `ha-dialog-header` holds the title alone, 20 px / 500 on a
 * 24 px line, 24 px in from either side and centred in its 68 px; the text (`p`, 14 px on a normal line, the primary text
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
    private val scrim = MoreInfoScrim(theme.vars, wide = true)
    private val shadow = DialogShadow(theme.dark, ctx.dp, DialogCorners.dialog(theme) * ctx.dp)
    private var fade: android.animation.ValueAnimator? = null

    val titleView: TextView = cssText(ctx, ctx.pageSize(PageSize.XL), theme.primaryTextColor, Inter.MEDIUM).apply {
        followPageParagraph()
        text = words.title
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    val textView: TextView = cssText(ctx, ctx.pageSize(PageSize.M), theme.primaryTextColor).apply {
        followPageParagraph()
        // The plain confirmation is one HTML paragraph with normal whitespace.
        text = GeckoWrap.collapse(words.text, preLine = false)
        cssWrap()
    }
    val dismissButton = HaButton(ctx, accent = false).apply { setFooterLabel(words.dismiss) }
    val confirmButton = HaButton(
        ctx,
        accent = true,
        variant = if (words.destructive) HaButton.Variant.DANGER else HaButton.Variant.BRAND,
    ).apply { setFooterLabel(words.confirm); ignoresEarlyTouches() }

    /** The dialog's header bar (`ha-dialog-header`), for device-parity chrome checks (#2212). */
    internal val headerChromeView: android.view.View

    /** The dialog's footer bar (`ha-dialog-footer`), for device-parity chrome checks (#2212). */
    internal val footerChromeView: android.view.View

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
        background = scrim
        // The scrim takes its touches and does nothing with them (`preventScrimClose`).
        isClickable = true
        VitroAccess.notAControl(this)

        panel.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            VitroAccess.notAControl(this)
            background = GradientDrawable().apply {
                setColor(dialogSurface(theme, wide = true))
                cornerRadius = DialogCorners.dialog(theme) * ctx.dp
            }
            clipToOutline = true
        }
        lineBox(ctx, titleView, ctx.pageSize(PageSize.XL), 1.2f, gecko = true)
        // dialog-box.ts sets only margin and color on <p>. Use the browser's normal line height.
        val fm = textView.paint.fontMetrics
        val normal = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, textView.textSize)[0]
        lineBox(ctx, textView, ctx.pageSize(PageSize.M), normal / textView.textSize, gecko = true)

        // ha-dialog-header: `.header-bar` (4 px sides, 8 on a window at least 450 × 500), the empty navigation slot and
        // action items (8 px each), `.header-content` (10 px × 4 px, at least 48 px tall) and the alert title's own
        // sides (8 px, 4 on that window): 24 px either side at both sizes.
        val header = FrameLayout(ctx.context).apply {
            dialogHeader(ctx, ctx.span(0f, 24f))
            addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                topMargin = ctx.dialogTitleInset(titleView)
            })
        }
        headerChromeView = header
        panel.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val body = FrameLayout(ctx.context).apply {
            setPadding(ctx.span(0f, 24f), 0, ctx.span(0f, 24f), ctx.span(68f, 92f))
            addView(textView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val scroll = DialogBodyScroll(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))

        val footer = object : DialogFooter(ctx, dismissButton, confirmButton, 92f) {
            // Web Awesome .button:focus-visible. Draw in the footer so the pill cannot clip its outline.
            private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * ctx.dp
                color = theme.color("ha-color-focus")
            }

            override fun dispatchDraw(canvas: Canvas) {
                super.dispatchDraw(canvas)
                val button = focusedChild ?: return
                val offset = 2f * ctx.dp + outline.strokeWidth / 2
                val radius = button.height / 2f + offset
                canvas.drawRoundRect(button.left - offset, button.top - offset, button.right + offset,
                    button.bottom + offset, radius, radius, outline)
            }
        }
        footerChromeView = footer
        outlineOnlyFocus(dismissButton)
        outlineOnlyFocus(confirmButton)
        dismissButton.setOnFocusChangeListener { button, focused ->
            if (!focused) button.isFocusableInTouchMode = false
            footer.invalidate()
        }
        confirmButton.setOnFocusChangeListener { button, focused ->
            if (!focused) button.isFocusableInTouchMode = false
            footer.invalidate()
        }
        dismissButton.setOnClickListener { onDismiss() }
        confirmButton.setOnClickListener { onConfirm() }
        panel.addView(footer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val screenW = ctx.context.resources.displayWidthPx
        addView(panel, LayoutParams(min(ctx.span(0f, WIDTH), Math.round(screenW * 0.95f)), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        // The dialog is named by its title, as HA's `accessibleLabel`.
        panel.contentDescription = words.title
        val initialFocus = if (words.destructive) dismissButton else confirmButton
        initialFocus.isFocusableInTouchMode = true
        initialFocus.requestFocus()
    }

    // HA draws focus outside the button. Keep the ripple for press and hover without tinting the fill.
    private fun outlineOnlyFocus(button: HaButton) {
        if (android.os.Build.VERSION.SDK_INT >= 26) button.defaultFocusHighlightEnabled = false
        val ripple = button.foreground ?: return
        button.foreground = null // Detach the old callback before the wrapper takes it over.
        button.foreground = object : DrawableWrapper(ripple) {
            override fun onStateChange(state: IntArray): Boolean {
                if (android.R.attr.state_focused !in state) return super.onStateChange(state)
                return super.onStateChange(state.filterNot { it == android.R.attr.state_focused }.toIntArray())
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Like ha-dialog, round a half pixel of spare space down and to the right.
        panel.offsetTopAndBottom((height - panel.height) and 1)
        panel.offsetLeftAndRight((width - panel.width) and 1)
    }

    override fun dispatchDraw(canvas: Canvas) {
        shadow.draw(canvas, panel)
        super.dispatchDraw(canvas)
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
        scrim.progress = 0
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
        fade?.cancel()
        fade = android.animation.ValueAnimator.ofInt(scrim.progress, to).apply {
            this.duration = duration
            interpolator = if (to == 0) scrim.exit else scrim.enter
            addUpdateListener { scrim.progress = it.animatedValue as Int }
            start()
        }
    }

    private companion object {
        const val WIDTH = 580f
        const val ENTER_SCALE = 0.94f
        const val ENTER_MS = 200L
        const val EXIT_MS = 180L
    }
}
