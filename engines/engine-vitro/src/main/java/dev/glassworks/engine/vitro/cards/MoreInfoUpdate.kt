/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextDirectionHeuristics
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallFailure
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.UnderlinedCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONArray
import org.json.JSONObject

/**
 * The update's dialog ([MoreInfoUpdateView]): its state row and notes in the body, Skip and Update in the sheet's
 * sticky footer.
 */
internal object MoreInfoUpdatePresenter : MoreInfoPresenter {
    override val domains = setOf("update")
    override val padding = MoreInfoPadding.UPDATE

    /**
     * `more-info-update`: everything but the backup switch (`BACKUP`, which reads the Supervisor's and the backup
     * integration's settings), what only the Supervisor's updates have (a backup running holds them back, their
     * failures link to its logs: `platform: hassio`), and Skip on an update that updates itself, which asks first.
     */
    override fun handOff(entityId: String, state: EntityState?): String? = MoreInfoRoute.customUi(state) ?: when {
        UpdateFeatures.has(state, UpdateFeatures.BACKUP) -> "update's backup option"
        HaDisplay.registry[entityId]?.platform == "hassio" -> "a Supervisor update"
        state?.attributes?.get("auto_update") == true -> "an update that installs itself (Skip asks first)"
        else -> null
    }

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoUpdateView(host.ctx, entityId, wide = !host.bottomSheet) { url ->
            // The release announcement: HA opens it in a new tab; the page goes there, as a `url` action does.
            host.dismiss()
            host.ctx.navigate(url)
        }
        host.body.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        host.setFooter(view.footer)
        return MoreInfoBinding(view::update)
    }
}

/**
 * `more-info-update` (HA 20261125.1) under the dialog's state row (`state-card-content`, as HA's dialog shows it for
 * a domain without its newer design): the update's title, its installed and latest versions, the release
 * announcement link, then its release notes (`update/release_notes`: from HA 2026.12 the entity's messages, each an
 * `ha-alert` of its severity, above the notes) or summary in `ha-markdown` (no `breaks`), and
 * a progress bar while it installs. [footer] is the dialog's sticky footer: Skip (or Clear skipped) and Update, which
 * shows its progress while installing, and why an install failed. An update with the backup option, one of the
 * Supervisor's, or one that updates itself (Skip then asks first) is HA's own dialog ([MoreInfoRoute]).
 */
internal class MoreInfoUpdateView(
    private val ctx: VitroCardContext,
    private val entityId: String,
    wide: Boolean,
    private val onLink: (String) -> Unit,
) : LinearLayout(ctx.context) {
    private val row = MoreInfoStateRow(ctx, entityId)
    private val progress = HaProgressBar(ctx)
    private val title = cssText(ctx, 16.38f * (ctx.pageSize(PageSize.M) / 14f), ctx.theme.primaryTextColor, 700)
    private val error = HaAlert(ctx)
    private val installedKey = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor)
    private val installedValue = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor)
    private val latestKey = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor)
    private val latestValue = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor)
    private val link = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryColor, view = UnderlinedCutText(ctx.context)).apply {
        isClickable = true
        isFocusable = true
    }
    private val rule = View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }
    private val notes = LinearLayout(ctx.context).apply { orientation = VERTICAL }
    /** HA 2026.12's release-note messages: an `ha-alert` each, 16 px apart, above the notes. */
    private val messages = LinearLayout(ctx.context).apply { orientation = VERTICAL }
    private val loader = FrameLayout(ctx.context).apply {
        addView(HaSpinner(ctx, 48f), FrameLayout.LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER))
    }
    private val renderer = MarkdownRenderer(ctx)

    /** The sticky footer: the dialog puts it under the scrolling content. */
    val footer = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = GradientDrawable().apply { setColor(dialogSurface(ctx.theme, wide)) }
    }
    private val installError = HaAlert(ctx)
    private val skip = HaButton(ctx, accent = false)
    private val install = HaButton(ctx, accent = true).apply { setLabel(HaText.ui("ui.dialogs.more_info_control.update.update")) }

    /** `_releaseNotes`: not fetched yet ([NOT_FETCHED]), none (null), or [ReleaseNotes]. */
    private var releaseNotes: Any? = NOT_FETCHED
    private var shownMessages: List<ReleaseNotes.Message>? = null
    private var notesError: String? = null
    private var installErrorText: String? = null
    private var shownMarkdown: String? = null
    private var fetched = false
    private var detached = false

    init {
        orientation = VERTICAL
        // The state row (its badge's 40 px or its two lines, its sides the dialog's 24 px), 16 px above the update's own content.
        addView(row, LayoutParams(MATCH_PARENT, row.lines.coerceAtLeast(ctx.px(40f))).apply { bottomMargin = ctx.px(16f) })
        val content = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            setPadding(ctx.px(24f), 0, ctx.px(24f), 0)
        }
        // .summary: the progress bar, the h3 (16.38 px bold, 1em above and below), the alert, the version rows.
        content.addView(progress, LayoutParams(MATCH_PARENT, ctx.px(12f)))
        content.addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            // The two together are rounded once, or all that follows stands a pixel low.
            topMargin = Math.round(16.38f * ctx.dp)
            bottomMargin = Math.round(2 * 16.38f * ctx.dp) - topMargin
        })
        content.addView(error, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        content.addView(keyValue(installedKey, installedValue), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        content.addView(keyValue(latestKey, latestValue), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        content.addView(link, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = if (pageRtl(link)) Gravity.RIGHT else Gravity.LEFT })
        link.text = HaText.ui("ui.dialogs.more_info_control.update.release_announcement")
        // The summary's 16 px, then the hr (1 px, 16 px below it), then the notes with their 16 px bottom padding.
        content.addView(rule, LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
            topMargin = ctx.px(16f)
            bottomMargin = ctx.px(16f)
        })
        content.addView(loader, LayoutParams(MATCH_PARENT, ctx.px(80f)).apply { bottomMargin = 0 })
        content.addView(messages, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        notes.setPadding(0, 0, 0, ctx.px(16f))
        content.addView(notes, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // The h3, the version rows and the link are on `line-height: normal` lines (the dialog sets none): GeckoView's
        // for the font, 28 px for 14 px Roboto at 1.5x, where the text's own line is 24 (device parity run
        // `more-info-update-notes`: each row 4 px short, the dialog 13 px).
        normalLines()
        // Without notes, the summary's own 16 px margin ends the content.
        content.addView(View(ctx.context), LayoutParams(MATCH_PARENT, 0))
        addView(content, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        error.visibility = GONE

        // .footer: a 1 px top border; the install error (8 px over, 16 px sides); the actions (16 px around, 8 px apart,
        // at the end).
        footer.addView(View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }, LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)))
        footer.addView(FrameLayout(ctx.context).apply {
            setPadding(ctx.px(16f), ctx.px(8f), ctx.px(16f), 0)
            addView(installError, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val actions = MirrorLinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
        }
        actions.addView(skip, LayoutParams(WRAP_CONTENT, ctx.px(40f)))
        actions.addView(install, LayoutParams(WRAP_CONTENT, ctx.px(40f)).apply { marginStart = ctx.px(8f) })
        footer.addView(actions, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        (installError.parent as View).visibility = GONE

        link.setOnGuardedClick { ctx.store[entityId]?.let(::releaseUrl)?.let(onLink) }
        skip.setOnGuardedClick { skipOrClear() }
        install.setOnGuardedClick { startInstall() }
    }

    override fun onDetachedFromWindow() {
        detached = true
        super.onDetachedFromWindow()
    }

    /** Again with each text: one with Hebrew in it stands on a taller line. */
    internal fun normalLines() = listOf(title, installedKey, installedValue, latestKey, latestValue, link).forEach(::normalLineBox)

    private fun keyValue(key: TextView, value: TextView) = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        // `.row` is a flex box: each at the row's top, however much taller the other's line is.
        isBaselineAligned = false
        addView(key, LayoutParams(0, WRAP_CONTENT, 1f))
        addView(value, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        value.gravity = Gravity.END
    }

    fun update(s: EntityState?) {
        row.bind(s, s?.let { updateStateText(it) } ?: HaText.ui("state.default.unknown"))
        // more-info-update draws nothing while the update is unknown or unavailable: the row alone.
        val shown = s != null && !s.isUnavailable
        (getChildAt(1) as View).visibility = if (shown) VISIBLE else GONE
        footer.visibility = if (shown) VISIBLE else GONE
        if (!shown) return
        s!!
        if (!fetched && s.supports(UpdateFeatures.RELEASE_NOTES)) {
            fetched = true
            fetchReleaseNotes()
        }
        val attrs = s.attributes
        val installing = attrs["in_progress"] == true
        progress.visibility = if (installing) VISIBLE else GONE
        val pct = (attrs["update_percentage"] as? Number)?.toFloat()
        progress.bind(if (s.supports(UpdateFeatures.PROGRESS) && pct != null) pct else null)
        title.text = attrs["title"]?.toString().orEmpty()
        (title.layoutParams as LayoutParams).topMargin = Math.round(16.38f * ctx.dp)
        error.visibility = if (notesError != null) VISIBLE else GONE
        notesError?.let { error.bind(it) }
        installedKey.text = HaDisplay.attributeName(s, "installed_version")
        installedValue.text = attrs["installed_version"]?.toString() ?: HaText.ui("state.default.unavailable")
        latestKey.text = HaDisplay.attributeName(s, "latest_version")
        latestValue.text = attrs["latest_version"]?.toString() ?: HaText.ui("state.default.unavailable")
        link.visibility = if (releaseUrl(s) != null) VISIBLE else GONE
        normalLines()
        bindNotes(s)
        bindFooter(s)
    }

    /** The hr and what follows it: the notes (or, until they come, the spinner), else the release summary. */
    private fun bindNotes(s: EntityState) {
        val markdown: String?
        var loading = false
        var alerts: List<ReleaseNotes.Message> = emptyList()
        if (s.supports(UpdateFeatures.RELEASE_NOTES) && notesError == null) {
            when (val n = releaseNotes) {
                NOT_FETCHED -> { markdown = null; loading = true }
                is ReleaseNotes -> { markdown = n.notes?.takeIf { it.isNotEmpty() }; alerts = n.messages }
                else -> markdown = null
            }
        } else {
            markdown = s.attributes["release_summary"]?.toString()?.takeIf { it.isNotEmpty() }
        }
        bindMessages(alerts)
        rule.visibility = if (loading || markdown != null || alerts.isNotEmpty()) VISIBLE else GONE
        loader.visibility = if (loading) VISIBLE else GONE
        notes.visibility = if (markdown != null) VISIBLE else GONE
        if (markdown != null && markdown != shownMarkdown) {
            shownMarkdown = markdown
            // ha-markdown, as the dialog uses it: no `breaks`, the dialog's 14 px text at a normal line height.
            val root = renderer.defaultRootStyle().apply {
                lineHeight = -1f
                lineHeightFactor = -1f
            }
            // `ha-markdown { direction: ltr }`: release notes are, on any page.
            renderer.ownRtl = false
            renderer.render(markdown, notes, root, MdSheet.EMPTY, breaks = false)
        }
        // The content's last margin: the summary's 16 px when nothing follows it.
        (getChildAt(1) as LinearLayout).let { c ->
            (c.getChildAt(c.childCount - 1).layoutParams as LayoutParams).height = if (rule.visibility == GONE) ctx.px(16f) else 0
        }
    }

    private fun bindFooter(s: EntityState) {
        val attrs = s.attributes
        val installing = attrs["in_progress"] == true
        val latest = attrs["latest_version"]?.toString()?.ifEmpty { null }
        val skipped = attrs["skipped_version"]?.toString()?.ifEmpty { null }
        val latestSkipped = latest != null && skipped == latest
        if (s.state == "off" && skipped != null) {
            skip.setLabel(HaText.ui("ui.dialogs.more_info_control.update.clear_skipped"))
            skip.setState(enabled = true, loading = false)
        } else {
            skip.setLabel(HaText.ui("ui.dialogs.more_info_control.update.skip"))
            skip.setState(enabled = !(latestSkipped || s.state == "off" || installing), loading = false)
        }
        install.visibility = if (s.supports(UpdateFeatures.INSTALL)) VISIBLE else GONE
        // `updateButtonIsDisabled`: off, unless it's the skipped latest version.
        install.setState(enabled = !(s.state == "off" && !latestSkipped), loading = installing)
        val failed = installErrorText
        (installError.parent as View).visibility = if (failed != null) VISIBLE else GONE
        if (failed != null) installError.bind(HaText.ui("ui.dialogs.more_info_control.update.install_failed", "error" to failed))
    }

    private fun skipOrClear() {
        val s = ctx.store[entityId] ?: return
        val service = if (s.state == "off" && !s.attributes["skipped_version"]?.toString().isNullOrEmpty()) "clear_skipped" else "skip"
        ctx.callService("update", service, JSONObject().put("entity_id", entityId), null)
    }

    /** `_handleInstall`: `update.install`, with the version when the update installs a given one. A failure shows. */
    private fun startInstall() {
        val s = ctx.store[entityId] ?: return
        val data = JSONObject().put("entity_id", entityId)
        val latest = s.attributes["latest_version"]?.toString()?.ifEmpty { null }
        if (s.supports(UpdateFeatures.SPECIFIC_VERSION) && latest != null) data.put("version", latest)
        installErrorText = null
        bindFooter(s)
        val msg = JSONObject().put("type", "call_service").put("domain", "update").put("service", "install").put("service_data", data)
        ctx.callWs(msg) { ok, _, err ->
            if (!ok) ctx.main.post { installFailed(err) }
        }
    }

    /** HA's _localizeInstallError uses the integration's exception before its raw message. */
    private fun installFailed(msg: JSONObject?) {
        val fallback = msg?.optString("message", "").orEmpty().ifEmpty { msg?.optString("code", "").orEmpty() }
        val integration = msg?.optString("translation_domain", "").orEmpty()
        val key = msg?.optString("translation_key", "").orEmpty()
        if (integration.isEmpty() || key.isEmpty()) return showInstallFailure(fallback)
        val request = JSONObject().put("type", "frontend/get_translations").put("category", "exceptions")
            .put("integration", JSONArray().put(integration)).put("language", HaLocale.current.language)
        ctx.callWs(request) { ok, result, _ ->
            ctx.main.post {
                val resources = (result as? JSONObject)?.takeIf { ok }?.optJSONObject("resources")
                val translated = resources?.optString(ServiceCallFailure.exceptionKey(integration, key), "")
                showInstallFailure(if (translated.isNullOrEmpty()) fallback else ServiceCallFailure.message("update", "install", msg, translated))
            }
        }
    }

    private fun showInstallFailure(message: String) {
        // The dialog can close or switch to History while the translation is loading.
        if (!shownInSheet()) {
            ctx.showToast(dev.glassworks.engine.vitro.ui.HaToast(
                HaText.ui("ui.dialogs.more_info_control.update.install_failed", "error" to message),
                durationMs = INSTALL_FAILED_TOAST_MS,
            ))
            return
        }
        installErrorText = message
        ctx.store[entityId]?.let(::bindFooter)
    }

    /** Each message as HA's `ha-alert` of its severity, with its Markdown. */
    private fun bindMessages(list: List<ReleaseNotes.Message>) {
        messages.visibility = if (list.isEmpty()) GONE else VISIBLE
        if (list == shownMessages) return
        shownMessages = list
        messages.removeAllViews()
        for (m in list) {
            val alert = HaAlert(ctx, m.severity)
            // A message's own first letter decides (`estimateDirection`).
            renderer.ownRtl = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(m.message, 0, m.message.length)
            alert.bindMarkdown(m.message, renderer)
            // `.release-notes-message`: 16 px under each.
            messages.addView(alert, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(16f) })
        }
    }

    private fun fetchReleaseNotes() {
        val msg = JSONObject().put("type", "update/release_notes").put("entity_id", entityId)
        // HA 2026.12 translates the messages into the user's language; an older HA refuses a key it doesn't know, so
        // it goes only to an HA known to be 2026.12 or later (not to one that hasn't said).
        if (HaRelease.hasReported(HaChange.RELEASE_NOTES_LANGUAGE, ctx.haConfig())) msg.put("language", HaLocale.current.language)
        ctx.callWs(msg) { ok, result, err ->
            ctx.main.post {
                if (detached) return@post
                if (ok) {
                    releaseNotes = ReleaseNotes.parse(result)
                } else {
                    notesError = err?.optString("message").orEmpty()
                    releaseNotes = null
                }
                ctx.store[entityId]?.let(::update)
            }
        }
    }

    /** HA's `_isShown()`: this view is in the sheet, and the sheet is open (not closing). */
    private fun shownInSheet(): Boolean {
        if (detached) return false
        var p = parent
        while (p != null) {
            if (p is MoreInfoSheet) return !p.isDismissed
            p = p.parent
        }
        return true
    }

    /** `update/release_notes`' answer: HA 2026.12's `{release_notes, messages}`, or an older HA's Markdown alone. */
    data class ReleaseNotes(val notes: String?, val messages: List<Message>) {
        data class Message(val severity: String, val message: String)

        companion object {
            private val SEVERITIES = setOf("info", "warning", "error")

            /** Null for HA's `null` (no notes, an older HA). */
            fun parse(result: Any?): ReleaseNotes? = when (result) {
                is String -> ReleaseNotes(result, emptyList())
                is JSONObject -> ReleaseNotes(
                    result.opt("release_notes")?.takeIf { it is String }?.toString(),
                    result.optJSONArray("messages")?.let { arr ->
                        (0 until arr.length()).mapNotNull { i ->
                            val o = arr.optJSONObject(i) ?: return@mapNotNull null
                            val text = o.opt("message") as? String ?: return@mapNotNull null
                            // `ha-alert`'s types; HA sends info, warning or error.
                            Message(o.optString("severity").takeIf { it in SEVERITIES } ?: "info", text)
                        }
                    }.orEmpty(),
                )
                else -> null
            }
        }
    }

    companion object {
        private val NOT_FETCHED = Any()

        /** How long HA's install-failed toast stays. */
        const val INSTALL_FAILED_TOAST_MS = 10_000L

        /** `sanitizeHttpUrl`: an http(s) URL, else none. */
        fun releaseUrl(s: EntityState): String? = s.attributes["release_url"]?.toString()?.trim()
            ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }

        /** `computeUpdateStateDisplay`: installing (with its progress), the skipped version, else HA's state. */
        fun updateStateText(s: EntityState): String {
            val attrs = s.attributes
            if (attrs["in_progress"] == true) {
                val pct = attrs["update_percentage"] as? Number
                if (s.supports(UpdateFeatures.PROGRESS) && pct == null) return HaText.ui("ui.card.update.preparing")
                if (s.supports(UpdateFeatures.PROGRESS) && pct != null) {
                    val digits = (attrs["display_precision"] as? Number)?.toInt() ?: 0
                    val opts = HaFormat.NumberOptions(minimumFractionDigits = digits, maximumFractionDigits = digits)
                    return HaText.ui("ui.card.update.installing_with_progress", "progress" to HaFormat.formatNumber(pct, options = opts))
                }
                return HaText.ui("ui.card.update.installing")
            }
            val latest = attrs["latest_version"]?.toString()?.ifEmpty { null }
            if (s.state == "off" && latest != null && attrs["skipped_version"]?.toString() == latest) return latest
            return s.formattedState()
        }
    }
}

/**
 * The dialog's `state-card-content` row for a plain entity (`state-info` and its state): the 40 px `state-badge` ([MoreInfoBadge]:
 * the entity's picture, else its icon in its state color), the name over when it last changed, and the state
 * at the end. Its sides are the dialog's 24 px.
 */
internal class MoreInfoStateRow(private val ctx: VitroCardContext, private val entityId: String) : MirrorLinearLayout(ctx.context) {
    private val badge = MoreInfoBadge(ctx, entityId)
    private val name = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }
    // state-info's `.time-ago`: `white-space: nowrap; overflow: hidden; text-overflow: ellipsis` (state-info.ts:121-128).
    private val time = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.secondaryTextColor).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }
    private val times = StateTimesTip(ctx, time)
    private val value = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor).apply {
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }

    private val nameLine = Math.round(16.8f * (ctx.pageCssPx(PageSize.M) / 14f) * ctx.dp)
    private val timeLine = Math.round(22.4f * (ctx.pageCssPx(PageSize.M) / 14f) * ctx.dp)

    /** The two lines' height, device px: over the badge's 40 px once the text is large enough. */
    val lines get() = nameLine + timeLine

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(24f), 0, ctx.px(24f), 0)
        for (line in listOf(name, time, value)) (line as? GeckoCutText)?.pageParagraph = true
        addView(badge, LayoutParams(ctx.px(40f), ctx.px(40f)))
        val labels = LinearLayout(ctx.context).apply { orientation = VERTICAL }
        labels.addView(name, LayoutParams(MATCH_PARENT, nameLine))
        labels.addView(time, LayoutParams(MATCH_PARENT, timeLine))
        addView(labels, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ctx.px(8f) })
        addView(value, LayoutParams(WRAP_CONTENT, ctx.px(40f)).apply { marginStart = ctx.px(8f) })
    }

    /** Shows [s] with [state] at the end. */
    fun bind(s: EntityState?, state: String) {
        badge.bind(s)
        val parts = HaDisplay.nameParts(entityId, s?.friendlyName ?: entityId)
        name.text = parts.entity ?: parts.device ?: s?.friendlyName ?: entityId
        time.text = s?.takeIf { it.lastChanged > 0.0 }?.let { HaFormat.capitalize(HaFormat.relativeTime((it.lastChanged * 1000).toLong(), ctx.now())) }.orEmpty()
        times.bind(s)
        value.text = state
    }
}

/**
 * `ha-progress-bar` (12 px, a pill): the track in `--ha-color-fill-neutral-normal-hover`, the indicator in
 * `--ha-color-on-primary-normal` to [bind]'s percentage with the loading highlight sweeping along it, or, without one,
 * the indeterminate run. Still where animations are off.
 */
internal class HaProgressBar(private val ctx: VitroCardContext) : View(ctx.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = ctx.theme.color("ha-color-fill-neutral-normal-hover")
    private val indicator = onPrimaryNormal(ctx)
    private var percent: Float? = null
    private val start = SystemClock.uptimeMillis()

    /** The pill the bar clips to, and the highlight's gradient from 0 to half the bar: made for each size, not each frame. */
    private val clip = android.graphics.Path()
    private val clipRect = RectF()
    private var sheen: LinearGradient? = null
    private val sheenAt = android.graphics.Matrix()

    /** True while the bar asks for its own next frame: the animator scale was read as the loop started ([AnimatorScale]). */
    private var looping = false

    fun bind(pct: Float?) {
        if (pct == percent) return
        percent = pct
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        clip.reset()
        clipRect.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.addRoundRect(clipRect, h / 2f, h / 2f, android.graphics.Path.Direction.CW)
        val hw = w / 2f
        sheen = LinearGradient(0f, 0f, hw, 0f, intArrayOf(Color.TRANSPARENT, highlight, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
    }

    override fun onDetachedFromWindow() {
        looping = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val save = canvas.save()
        canvas.clipPath(clip)
        paint.shader = null
        paint.color = track
        canvas.drawRect(0f, 0f, w, h, paint)
        val anim = looping || AnimatorScale.animating(context)
        val t = ((SystemClock.uptimeMillis() - start) % 2500L) / 2500f
        val pct = percent
        paint.color = indicator
        if (pct != null) {
            val end = w * pct.coerceIn(0f, 100f) / 100f
            canvas.drawRect(0f, 0f, end, h, paint)
            // The loading highlight (`.progress-bar::after`): half the bar wide, over the whole track (the bar's, not
            // the indicator's), a gradient through the indicator color at OKLCH lightness 85 % at half opacity, from
            // -200 % to 200 % of its width over 2.5 s. Without animations it stands where the keyframes leave it, at
            // the bar's start (translateX 0), as HA's page draws it once the animation is cancelled (the device
            // parity run's freeze, `more-info-update-installing`).
            val hw = w / 2f
            val x = if (anim) -2f * hw + 4f * hw * VacuumEase.inOut(t) else 0f
            // The size's gradient moved to x: the same as one made from x to x + hw.
            sheenAt.setTranslate(x, 0f)
            paint.shader = sheen?.apply { setLocalMatrix(sheenAt) }
            paint.alpha = 128
            canvas.drawRect(x, 0f, x + hw, h, paint)
            paint.alpha = 255
            paint.shader = null
        } else {
            // wa-progress-indeterminate: a half-width indicator from -50 % to 100 % over the first 75 %.
            val p = if (anim) (t / 0.75f).coerceAtMost(1f) else 0f
            val left = w * (-0.5f + 1.5f * VacuumEase.inOut(p))
            canvas.drawRect(left, 0f, left + w / 2f, h, paint)
        }
        canvas.restoreToCount(save)
        looping = anim && isAttachedToWindow && visibility == VISIBLE
        if (looping) postInvalidateOnAnimation()
    }

    /** `oklch(from var(--indicator-color) 85% c h)`. */
    private val highlight = dev.glassworks.engine.vitro.theme.HaPalette.withOklchLightness(indicator, 0.85)
}

/** `cubic-bezier(0.37, 0, 0.63, 1)`, the progress bar's timing. */
internal object VacuumEase {
    fun inOut(x: Float): Float {
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        var lo = 0f
        var hi = 1f
        var u = x
        repeat(24) {
            val bx = 3 * (1 - u) * (1 - u) * u * 0.37f + 3 * (1 - u) * u * u * 0.63f + u * u * u
            if (bx < x) lo = u else hi = u
            u = (lo + hi) / 2
        }
        return 3 * (1 - u) * u * u + u * u * u
    }
}

/**
 * `ha-spinner` / webawesome's spinner: a [sizeDp] ring, its track in `--divider-color` (a button's: its label color at
 * 10 %), the indicator arc in `--primary-color` (a button's: its label color) turning once every [periodMs].
 */
internal class HaSpinner(
    private val ctx: VitroCardContext, private val sizeDp: Float, private val small: Boolean = false, internal val strokeDp: Float = if (small) 2f else 4f,
) : View(ctx.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    var color: Int = ctx.theme.primaryColor
        set(v) { field = v; invalidate() }
    private val start = SystemClock.uptimeMillis()
    private val periodMs = if (small) 2000L else 3500L
    private val oval = RectF()

    /** Stands still once nobody is there ([Attention]) and turns again with the next touch: for one that may show all day. */
    var restsWhenAway = false

    /** True while the spinner asks for its own next frame: the animator scale was read as the loop started. */
    private var looping = false

    override fun onDetachedFromWindow() {
        looping = false
        Attention.forget(this)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val stroke = strokeDp * ctx.dp
        paint.strokeWidth = stroke
        val r = minOf(width, height) / 2f - stroke / 2f
        val cx = width / 2f
        val cy = height / 2f
        paint.color = if (small) CardSurface.withAlpha(color, 0.1f) else ctx.theme.dividerColor
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = color
        val anim = looping || AnimatorScale.animating(context)
        oval.set(cx - r, cy - r, cx + r, cy + r)
        if (anim) {
            val turn = ((SystemClock.uptimeMillis() - start) % periodMs) / periodMs.toFloat() * 360f
            canvas.drawArc(oval, -90f + turn, 270f, false, paint)
        } else {
            // Without animations, the arc webawesome's spinner draws at rest (its `.indicator` with no animation, as
            // under `prefers-reduced-motion` or once HA's page cancels it): `stroke-dasharray: 0.597C 0.796C` from
            // `stroke-dashoffset: -0.04C`, a circle's stroke starting at 3 o'clock, clockwise: 14.4° to 229.3°
            // (device parity run, `more-info-update-installing`'s Update button).
            canvas.drawArc(oval, REST_START_DEG, REST_SWEEP_DEG, false, paint)
        }
        val rests = restsWhenAway && anim && Attention.away()
        if (rests) Attention.onBack(this) { invalidate() }
        looping = anim && !rests && isAttachedToWindow && visibility == VISIBLE
        if (looping) postInvalidateOnAnimation()
    }

    internal companion object {
        /** Where the resting arc starts, degrees clockwise from 3 o'clock: the dash offset, 0.04 of the circle. */
        const val REST_START_DEG = 0.04f * 360f

        /** The resting arc's length in degrees: the dash, 0.597 of the circle. */
        const val REST_SWEEP_DEG = 0.597f * 360f
    }
}
