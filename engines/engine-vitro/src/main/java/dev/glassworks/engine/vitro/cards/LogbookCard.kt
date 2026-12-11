/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.HaGridSize

/**
 * One logbook row (`logbook/event_stream`). [whenSec] is epoch seconds; the `context*` fields are what HA tells its
 * cause from (the user and run ids aren't kept).
 */
data class LogbookEntry(
    val entityId: String?,
    val name: String?,
    val message: String?,
    val state: String?,
    val whenSec: Double,
    val domain: String? = null,
    val source: String? = null,
    val contextEventType: String? = null,
    val contextDomain: String? = null,
    val contextEntityId: String? = null,
    val contextEntityIdName: String? = null,
    val contextName: String? = null,
    val contextState: String? = null,
    val contextMessage: String? = null,
    /** Who made the change (`context_user_id`): HA's cause names the user from its users and persons. */
    val contextUserId: String? = null,
    /** The entry's own icon (`icon`), for the timeline's glyph. */
    val icon: String? = null,
    /** An event entity's `attributes.event_type`: what its row says (`localizeStateMessage`). */
    val eventType: String? = null,
)

/**
 * Native HA `logbook` card, as HA 2026's `hui-logbook-card` and `ha-logbook` draw it (`narrow`, `no-icon`): 6 grid
 * rows, the card's title if it has one, and its rows newest first under day headers ("Today · November 24, 2026"),
 * scrolling inside the card. One entity's rows are inline (`ha-logbook-entry` with no name: a state dot on a rail,
 * the value, what caused it and the time); several entities' rows name the entity. A row opens the entity's
 * More-Info.
 */
/**
 * hui-logbook-card's `_showMoreUrl`: the logbook panel from the start of yesterday (local time), back to the dashboard,
 * for [entityIds]: `/logbook?start_date=…&back=1&entity_id=a,b`, its parameters encoded as `URLSearchParams` does.
 */
internal fun logbookPath(entityIds: List<String>, nowMs: Long): String {
    fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
    val cal = java.util.Calendar.getInstance().apply {
        timeInMillis = nowMs
        add(java.util.Calendar.DAY_OF_MONTH, -1)
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }
    val entity = if (entityIds.isEmpty()) "" else "&entity_id=" + enc(entityIds.joinToString(","))
    return "/logbook?start_date=" + enc(HaGraph.isoString(cal.timeInMillis)) + "&back=1" + entity
}

/**
 * The entities a logbook card shows (hui-logbook-card's `validateTarget`, frontend 20261125.1): its `entities`, else its
 * `target`'s `entity_id` (one id or a list, each an id or `{entity}`), which 2026.12's editor writes instead. A target's
 * devices, areas, floors and labels aren't resolved here: native-options.json claims a target of entities only.
 */
internal fun logbookEntityIds(config: CardConfig): List<String> {
    val entities = config.raw.opt("entities")
    if (entities != null && entities != JSONObject.NULL && entities != false && entities != "") {
        return config.entities().filter { it.isEntity }.map { it.entity }
    }
    val ids = config.raw.optJSONObject("target")?.opt("entity_id") ?: return emptyList()
    val list = ids as? JSONArray ?: JSONArray().put(ids)
    return (0 until list.length()).mapNotNull { EntityRowConfig.parse(list.opt(it))?.takeIf { r -> r.isEntity }?.entity }
}

class LogbookCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val list = LogbookList(ctx.context)
    private val ids: List<String> = logbookEntityIds(config).ifEmpty { listOfNotNull(config.entity) }.distinct()
    private val hours = config.raw.optInt("hours_to_show", 24).coerceIn(1, 24 * 30)
    /** HA's `_getAutoNameDetail`: one entity needs no name. */
    private val inline = ids.size <= 1

    /** Re-renders the day headers ("Today", "Yesterday"); the rows themselves come live from the subscription. */
    private val refresh = Runnable { tick() }
    private var generation = 0
    private var unsub: (() -> Unit)? = null
    private var rows: List<LogbookEntry> = emptyList()
    private var startSec = 0.0

    /**
     * `.floating-date`: the day of the first row in view, pinned over the list's top on the card's color. Like `.date`
     * it wraps (ha-logbook-renderer.ts 247-262 sets no `white-space`): a narrow card's header takes two lines.
     */
    private val floating = extLabel(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
        setPadding(ctx.px(16f), ctx.px(8f), ctx.px(16f), ctx.px(8f))
        setBackgroundColor(ctx.theme.cardBackgroundColor)
        visibility = GONE
    }
    private val scroll = android.widget.ScrollView(ctx.context)

    /** The rendered rows, each with the entry it shows: what the floating header reads its day from. */
    private val rowViews = ArrayList<Pair<View, LogbookEntry>>()

    /** The users a row's cause names (`ha-logbook`'s `_updateUsers`): a change by a person shows their badge. */
    private val usersFeed = LogbookUsersFeed(ctx) { if (isAttachedToWindow) render(rows) }

    init {
        val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        config.title?.let { t ->
            // hui-logbook-card's `h1.card-header`: ha-card's header with no bottom padding, and a chevron that opens
            // the logbook panel for the card's entities from yesterday (`_showMoreUrl`): parity case
            // s-logbook-title-living-room, #1044.
            val header = cardHeader(ctx, t, dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.show_more"), centerLink = true) {
                ctx.navigate(logbookPath(ids, ctx.now()))
            }
            col.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            // The title's lines are 28.8 CSS px (`--ha-line-height-condensed` on 24 px) in Gecko, whole px here: the list
            // under them starts where the unrounded lines end ([LogbookList.originOffset]).
            list.originOffset = { (header as? CardHeaderRow)?.titleLinesRemainder(1.2f * 24f * ctx.dp * ctx.theme.fontScale) ?: 0f }
        }
        // `.content { padding: 16px 0 }` (no top padding under a title), the list scrolling in what's left.
        scroll.apply {
            isVerticalScrollBarEnabled = false
            addView(list, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            setOnScrollChangeListener { _, _, _, _, _ -> updateFloating() }
        }
        // The floating header comes first, as in HA's page (TalkBack reads it first), and draws over the list.
        floating.translationZ = 1f
        floating.outlineProvider = null
        val frame = FrameLayout(ctx.context).apply {
            addView(floating, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
            addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        col.addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
            topMargin = if (config.title == null) ctx.px(16f) else 0
            bottomMargin = ctx.px(16f)
        })
        addView(col, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        render(emptyList())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        fetch()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private fun stop() {
        ctx.main.removeCallbacks(refresh)
        generation++
        unsub?.let { runCatching { it() } }
        unsub = null
        usersFeed.stop()
        awaitAnswer?.let { runCatching { it() } }
        awaitAnswer = null
    }

    /**
     * Follows HA's answer while a row's entity has none yet ([EntityStore.isAnswered]: no state, and HA hasn't said it
     * has no such entity, as before the first `subscribe_entities` event or while the panel subscribes again). HA's
     * frontend never draws a row then: its `hass.states` is whole before any card renders. A row drawn before the
     * answer can't know whether HA has the entity (a dot and its state's words, or neither), so it's drawn again once
     * the answer lands, as HA would have drawn it. Null while every row's entity is answered.
     */
    private var awaitAnswer: (() -> Unit)? = null

    private fun unanswered(e: LogbookEntry): Boolean =
        e.entityId != null && ctx.store[e.entityId] == null && !ctx.store.isAnswered(e.entityId)

    private fun followAnswer(entries: List<LogbookEntry>) {
        val waiting = entries.any(::unanswered)
        if (!waiting) {
            awaitAnswer?.let { runCatching { it() } }
            awaitAnswer = null
            return
        }
        if (awaitAnswer != null) return
        val gen = generation
        awaitAnswer = ctx.store.subscribeSnapshot {
            ctx.main.post {
                if (gen != generation || !isAttachedToWindow || failure != null) return@post
                if (rows.none(::unanswered)) render(rows)
            }
        }
    }

    override fun onCardFailed() = stop()

    /**
     * A cached view another one hides stays attached: it drops its subscription, and opens it again when it shows.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isAttachedToWindow) return
        if (isShown) fetch() else stop()
    }

    /**
     * ha-logbook's stream, as HA's card opens it: `logbook/event_stream` from `hours_to_show` ago to a year ahead,
     * for the card's entities. The first messages are the history (in parts), later ones the new rows.
     */
    private fun fetch() {
        stop()
        if (ids.isEmpty() || failure != null) return
        val gen = generation
        val now = ctx.now()
        startSec = (now - hours * 3_600_000L) / 1000.0
        rows = emptyList()
        usersFeed.start()
        val msg = streamRequest(ids, hours, now)
        unsub = ctx.subscribeWs(msg, { ev ->
            val incoming = parseEntries(ev.optJSONArray("events"))
            ctx.main.post {
                if (gen != generation) return@post
                rows = (incoming + rows).distinct().filter { it.whenSec > startSec }.sortedByDescending { it.whenSec }.take(MAX_ROWS)
                render(rows)
                ctx.main.removeCallbacks(refresh)
                if (isAttachedToWindow && isShown) ctx.main.postDelayed(refresh, REFRESH_MS)
            }
        }, { _ -> })
    }

    private fun tick() {
        if (!isAttachedToWindow || !isShown || failure != null) return
        render(rows)
        ctx.main.postDelayed(refresh, REFRESH_MS)
    }

    private fun updateFloating() {
        val y = scroll.scrollY
        val first = rowViews.firstOrNull { (v, _) -> v.bottom > y }?.second ?: rows.firstOrNull()
        floating.visibility = if (first != null) VISIBLE else GONE
        if (first != null) setDate(floating, dateHeader((first.whenSec * 1000).toLong(), ctx.now(), HaLocale.timeZone()))
    }

    private fun render(entries: List<LogbookEntry>) {
        list.removeAllViews()
        rowViews.clear()
        updateFloating()
        followAnswer(entries)
        if (entries.isEmpty()) {
            list.addView(extLabel(ctx, 14f, ctx.theme.secondaryTextColor).apply {
                text = HaText.ui("ui.components.logbook.entries_not_found")
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        // One zone for the days, their words and their dates: the one HA's dates are written in.
        val tz = HaLocale.timeZone()
        val now = ctx.now()
        entries.forEachIndexed { i, e ->
            val firstOfDay = i == 0 || !sameDay(e, entries[i - 1], tz)
            val lastOfDay = i == entries.size - 1 || !sameDay(e, entries[i + 1], tz)
            if (firstOfDay) {
                // `.date`: 14 px / 500 on 22.4 px lines, 8 px margin and 8 px padding above: 38.4 px a line. It wraps
                // (no `white-space` in ha-logbook-renderer.ts 247-252). The floating copy covers the first one.
                list.addView(LogbookDate(ctx.context, DATE_LINE * ctx.dp * ctx.theme.fontScale).apply {
                    textSize = 14f
                    setTextColor(ctx.theme.primaryTextColor)
                    cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, 14f)
                    includeFontPadding = false
                    setDate(this, dateHeader((e.whenSec * 1000).toLong(), now, tz))
                    setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), 0)
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            val v = row(e, firstOfDay, lastOfDay)
            rowViews += v to e
            // An inline row grows with its value's lines (`grid-auto-rows: minmax(40px, auto)`).
            // A row grows with its lines (an inline row's value, a list row's two).
            list.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        updateFloating()
    }

    /**
     * A `.date` header's text on its 22.4 px lines (`--ha-line-height-normal`), wrapping as HA's does, its lines stacked
     * unrounded as GeckoView does ([lineBox]'s `cumulative`).
     */
    private fun setDate(tv: TextView, text: String) {
        tv.text = text
        lineBox(ctx, tv, 14f, 1.6f, cumulative = true)
    }

    /**
     * One `ha-logbook-entry`: 16 px in, the 28 px node column (its dot on the rail, the rail trimmed at the day's
     * ends), 8 px, then the body: the value (and, listed, the entity's name), the cause's 20 px icon and the time
     * (12 px, at least 6em, right-aligned), and a 24 px chevron. Rows of a day are split by a 1 px line under the body.
     */
    private fun row(e: LogbookEntry, firstOfDay: Boolean, lastOfDay: Boolean): View {
        val unavailable = e.state == "unavailable"
        // HA has no state object for the entity (`computeLogbookItem` reads `hass.states[entity_id]`).
        val missing = e.entityId != null && ctx.store[e.entityId] == null && ctx.store.isMissing(e.entityId)
        val color = when {
            unavailable -> Color.TRANSPARENT
            // `_renderNode` reads the glyph HA made with the entity's state object when it processed the entry: for an
            // entity HA doesn't have, there is none, and no dot is drawn (the rail keeps its gap). Like HA, the rows
            // keep the dots they were drawn with when the entity appears or goes later (t-logbook-removed-to-added):
            // HA's renderer draws its rows again only for new rows, its users or its locale, never for a state.
            missing -> Color.TRANSPARENT
            e.entityId != null && e.state != null -> HaTimelineChart.stateColor(ctx, e.entityId, e.state).takeIf { it != Color.TRANSPARENT }
                ?: ctx.theme.secondaryTextColor
            category(e) == "automation" -> ThemeResolver.parseColor(ctx.theme.vars["light-blue-color"]) ?: 0xFF03A9F4.toInt()
            else -> ThemeResolver.parseColor(ctx.theme.vars["teal-color"]) ?: 0xFF009688.toInt()
        }
        val row = LogbookRow(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            isClickable = true
            // HA opens its logbook detail dialog, which only its frontend has (HaLogbook.openEntryDetail).
            e.entityId?.let { eid -> setGuardedClickListener { HaLogbook.openEntryDetail(ctx, eid) } }
        }
        // A list row's dot sits on its first line (`--dot-pos: 20px`); an inline row's in its middle.
        row.addView(LogbookNode(ctx.context, color, ctx.theme.dividerColor, ThemeResolver.parseColor(ctx.theme.vars["disabled-color"]) ?: if (ctx.theme.dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt(), unavailable, firstOfDay, lastOfDay,
            dotTopDp = if (inline) null else 20f),
            LinearLayout.LayoutParams(ctx.px(28f), MATCH_PARENT).apply { marginEnd = ctx.px(8f) })

        val body = FrameLayout(ctx.context)
        // `.primary-text:first-letter { text-transform: capitalize }`: the value's first letter, whatever wrote it.
        val value = valueText(e, missing).replaceFirstChar { it.uppercaseChar() }
        if (inline) {
            val line = inlineLine(e, value, lastOfDay)
            row.line = line as? FractionalHeight
            body.addView(line, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            // The value's lines and the trailing block that runs on past a narrow row aren't clipped at the row:
            // the card's scroller clips them, as HA's card does. That includes the row's own 16 px end padding, which
            // a ViewGroup clips to unless told not to: the time chip's last letters ("9:03:00 A") ran to the card's
            // edge in HA and stopped 24 px short of it here (t-logbook-added-to-removed at 150).
            row.clipChildren = false
            row.clipToPadding = false
            body.clipChildren = false
            list.clipChildren = false
        }
        if (!inline) body.addView(listContent(e, value), FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (!lastOfDay) {
            body.addView(View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) },
                FrameLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1), Gravity.BOTTOM))
        }
        row.addView(body, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        row.contentDescription = listOfNotNull(entityName(e), value, timeText((e.whenSec * 1000).toLong())).joinToString(", ")
        return row
    }

    /**
     * A list row (`_renderList`, `.entry.layout-list .content`): 8 px above and below, 4 px between its lines. The first,
     * its subject (500, cut short with an ellipsis) and its value (end-aligned, at most 60 %); the second, at 12 px in the
     * secondary color, its context (`entityDisplay`'s secondary, cut short) and, at its end, the cause's 20 px badge and
     * the time chip. Then the 24 px chevron, 8 px on, in the middle.
     */
    private fun listContent(e: LogbookEntry, value: String): View {
        val id = e.entityId
        val s = id?.let { ctx.store[it] }
        // `computeLogbookItem`: `entityDisplay` with the entity's state, else the row's own name; `_entityName` then
        // falls back to the entity's formatted name, else its id.
        val display = if (id != null && s != null) HaLogbook.entityDisplay(id, s, HaLogbook.autoNameDetail(ids)) else null
        val subject = display?.first ?: e.name ?: id?.let { ctx.store[it]?.displayName ?: it }.orEmpty()
        fun label(size: Float, color: Int, weight: Int = Inter.REGULAR) = TextView(ctx.context).apply {
            textSize = size
            setTextColor(color)
            cssTypeface = VitroFonts.typeface(ctx.context, weight, size)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val subjectView = label(14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply { text = subject }
        val valueView = label(14f, ctx.theme.primaryTextColor).apply {
            text = value
            gravity = Gravity.END
            // `overflow-wrap: anywhere` within its 60 %: a long value wraps.
            maxLines = Int.MAX_VALUE
            ellipsize = null
        }
        lineBox(ctx, subjectView, 14f, 1.6f, cumulative = true)
        lineBox(ctx, valueView, 14f, 1.6f, cumulative = true)
        val context = label(12f, ctx.theme.secondaryTextColor).apply { text = display?.second.orEmpty() }
        lineBox(ctx, context, 12f, 1.6f, cumulative = true)
        val badge = HaLogbook.rowCause(e, usersFeed.users) { eid -> ctx.store[eid] }?.let { c ->
            logbookCauseBadge(ctx, c, usersFeed.users, fallbackIcon = c.brandDomain?.let(::domainIcon))
        }
        val time = label(12f, ctx.theme.secondaryTextColor).apply {
            text = timeText((e.whenSec * 1000).toLong())
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            // .time-chip: at least 4.5em (6em with AM/PM), tabular figures.
            minWidth = ctx.px(12f * if (HaFormat.useAmPm()) 6f else 4.5f)
            fontFeatureSettings = "tnum"
        }
        val second = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(context, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            badge?.let { addView(it, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginStart = ctx.px(8f) }) }
            addView(time, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(8f) })
        }
        val content = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, ctx.px(8f), 0, ctx.px(8f))
            addView(LogbookListPrimary(ctx.context, subjectView, valueView, ctx.px(8f)), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(second, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(4f) })
        }
        return LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(content, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(MdiIconView(ctx.context).apply { setIcon("mdi:chevron-right", ctx.theme.secondaryTextColor) },
                LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply { marginStart = ctx.px(8f) })
        }
    }

    /**
     * An inline row's value, cause badge, time chip and chevron ([LogbookInlineLine]). The cause is `computeRowCause`
     * with HA's users ([HaLogbook.rowCause]): an automation or script run, else the person who made the change (their
     * `ha-user-badge`), else the context.
     */
    private fun inlineLine(e: LogbookEntry, value: String, lastOfDay: Boolean): View {
        val primary = LogbookValueText(ctx.context).apply {
            textSize = 14f
            setTextColor(ctx.theme.primaryTextColor)
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
            includeFontPadding = false
            // `overflow-wrap: anywhere`: a word too long for the line breaks where it must.
            text = value
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        }
        lineBox(ctx, primary, 14f, 1.6f, cumulative = true)
        val badge = HaLogbook.rowCause(e, usersFeed.users) { id -> ctx.store[id] }?.let { c ->
            logbookCauseBadge(ctx, c, usersFeed.users, fallbackIcon = c.brandDomain?.let(::domainIcon))
        }
        val time = extLabel(ctx, 12f, ctx.theme.secondaryTextColor).apply {
            text = timeText((e.whenSec * 1000).toLong())
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            // .time-chip: at least 4.5em (6em with AM/PM), tabular figures, on one line.
            minWidth = ctx.px(12f * if (HaFormat.useAmPm()) 6f else 4.5f)
            maxLines = 1
            fontFeatureSettings = "tnum"
        }
        val chevron = MdiIconView(ctx.context).apply { setIcon("mdi:chevron-right", ctx.theme.secondaryTextColor) }
        // `.body { border-bottom: 1px }` but a day's last row: inside the track `grid-auto-rows` sizes, under the content.
        val border = if (lastOfDay) 0 else ctx.px(1f).coerceAtLeast(1)
        return LogbookInlineLine(ctx.context, ctx.dp, primary, badge, time, chevron, DATE_LINE * ctx.dp * ctx.theme.fontScale, border)
    }

    private fun entityName(e: LogbookEntry): String? =
        e.name ?: e.entityId?.let { ctx.store[it]?.displayName ?: it }

    /** HA's `_renderValue`: the state as HA shows it for a state change, else the row's message. */
    private fun valueText(e: LogbookEntry, missing: Boolean): String {
        val state = e.state
        val eid = e.entityId
        // `computeLogbookValue`: the state in the entity's words (`localizeStateMessage`) only with its state object;
        // without one, the state as HA core wrote it ("off", drawn "Off" by the first letter's capitalize).
        if (state != null && eid != null && missing) return state
        if (state != null && eid != null) {
            val live = ctx.store[eid] ?: EntityState(eid, state, emptyMap())
            return live.copy(state = state).plainState()
        }
        return e.message.orEmpty()
    }

    /** HA's `classifyLogbookEntry`. */
    private fun category(e: LogbookEntry): String = when {
        e.entityId != null && e.state != null -> "entity"
        e.domain in TRIGGER_DOMAINS -> "automation"
        else -> "integration"
    }

    /**
     * The cause's icon, from HA's `computeContextCause` (a user's cause needs the user list Vitro doesn't read):
     * a robot for an automation run, a script for a script, a state machine for a state change, a clock for a
     * schedule, HA's logo for its start or stop, else the integration's own icon or a puzzle piece.
     */
    private fun cause(e: LogbookEntry): String? {
        if (e.contextEventType == "automation_triggered" || e.contextEventType == "script_started") {
            val name = e.contextEntityId?.let { ctx.store[it]?.displayName } ?: e.contextName
            if (name != null) return if (e.contextEventType == "script_started") "mdi:script-text" else "mdi:robot"
        }
        if (e.contextEventType == "call_service" && e.contextDomain != null) return domainIcon(e.contextDomain)
        if (e.contextState != null && e.contextEntityId != null) {
            val name = ctx.store[e.contextEntityId]?.displayName ?: e.contextEntityIdName
            if (name != null) return "mdi:state-machine"
        }
        val hasContext = e.contextEventType != null || e.contextState != null || e.contextMessage != null
        if (e.domain in TRIGGER_DOMAINS && !hasContext && e.source != null) {
            val src = e.source
            return when {
                src.startsWith("state of ") || src.startsWith("numeric state of ") -> "mdi:state-machine"
                src.startsWith("time") -> "mdi:clock-outline"
                src.startsWith("Home Assistant") -> "mdi:home-assistant"
                else -> "mdi:puzzle"
            }
        }
        if (e.contextName != null) return e.contextDomain?.let(::domainIcon) ?: "mdi:puzzle"
        return null
    }

    /** `ha-domain-icon`: the domain's own icon. */
    private fun domainIcon(domain: String): String = MdiIcons.resolveIconName(null, EntityState("$domain.cause", "", emptyMap()))

    companion object {
        private const val MAX_ROWS = 200
        private const val REFRESH_MS = 60_000L

        /** `--ha-line-height-normal` at the logbook's 14 px: the line of a day header and of a row's value, in CSS px. */
        private const val DATE_LINE = 22.4f
        private val TRIGGER_DOMAINS = setOf("automation", "script")

        /** HA's `subscribeLogbook` request: its times as JavaScript's `toISOString()` writes them. */
        fun streamRequest(ids: List<String>, hours: Int, nowMs: Long): JSONObject = JSONObject()
            .put("type", "logbook/event_stream")
            .put("start_time", isoMillis(nowMs - hours * 3_600_000L))
            .put("end_time", isoMillis(nowMs + 86_400_000L * 365))
            .put("entity_ids", JSONArray(ids))

        /** `Date.toISOString()`: UTC with milliseconds. */
        fun isoMillis(ms: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        /** The stream's rows in the order HA sent them (oldest first). */
        fun parseInOrder(arr: JSONArray?): List<LogbookEntry> {
            if (arr == null) return emptyList()
            val out = ArrayList<LogbookEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                fun str(k: String) = if (o.has(k) && !o.isNull(k)) o.optString(k).ifEmpty { null } else null
                out += LogbookEntry(
                    entityId = str("entity_id"), name = str("name"), message = str("message"), state = str("state"),
                    whenSec = EntityStore.parseTimestamp(o.opt("when")), domain = str("domain"), source = str("source"),
                    contextEventType = str("context_event_type"), contextDomain = str("context_domain"),
                    contextEntityId = str("context_entity_id"), contextEntityIdName = str("context_entity_id_name"),
                    contextName = str("context_name"), contextState = str("context_state"), contextMessage = str("context_message"),
                    contextUserId = str("context_user_id"), icon = str("icon"),
                    eventType = o.optJSONObject("attributes")?.let { a -> if (a.has("event_type") && !a.isNull("event_type")) a.opt("event_type")?.toString() else null },
                )
            }
            return out
        }

        /** The stream's rows, newest first. */
        fun parseEntries(arr: JSONArray?): List<LogbookEntry> = parseInOrder(arr).sortedByDescending { it.whenSec }

        /** `formatTimeWithSeconds`: "12:06:51 AM". */
        fun timeText(ms: Long): String = HaFormat.formatTimeWithSeconds(ms)

        /**
         * `_formatDateHeader`: "Today · November 24, 2026", "Yesterday · …", else `formatDate`. The day word and the
         * date both count in [tz] (the zone HA's dates are written in, `HaLocale.timeZone()`), so they name the same
         * day; "Today" is `Intl.RelativeTimeFormat`'s, capitalized.
         */
        fun dateHeader(ms: Long, nowMs: Long, tz: TimeZone): String {
            val full = HaIntl.of(HaLocale.current.language).dateFormat("date")?.format(ms, tz) ?: HaFormat.formatDate(ms)
            val diff = (nowMs + tz.getOffset(nowMs)).floorDiv(86_400_000L) - (ms + tz.getOffset(ms)).floorDiv(86_400_000L)
            if (diff != 0L && diff != 1L) return full
            val word = HaIntl.of(HaLocale.current.language).relativeTime(if (diff == 0L) 0 else -1, "day")
            return "${HaFormat.capitalize(word)} · $full"
        }

        private fun sameDay(a: LogbookEntry, b: LogbookEntry, tz: TimeZone): Boolean {
            fun day(e: LogbookEntry): Long { val ms = (e.whenSec * 1000).toLong(); return (ms + tz.getOffset(ms)).floorDiv(86_400_000L) }
            return day(a) == day(b)
        }
    }
}

/** `.node`: the logbook's rail (2 px, the divider color, 9 px clear of the dot) and its 10 px dot. */
internal class LogbookNode(
    context: Context,
    /** The dot's color; transparent for none (tests). */
    internal val color: Int,
    private val rail: Int,
    private val disabled: Int,
    private val unavailable: Boolean,
    private val trimTop: Boolean,
    private val trimBottom: Boolean,
    /** The dot's center from the top, in dp (a list row's first line); null for the middle (an inline row's). */
    private val dotTopDp: Float? = null,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = dotTopDp?.let { it * dp } ?: (height / 2f)
        paint.style = Paint.Style.FILL
        paint.color = rail
        if (!trimTop) canvas.drawRect(cx - dp, 0f, cx + dp, cy - 9f * dp, paint)
        if (!trimBottom) canvas.drawRect(cx - dp, cy + 9f * dp, cx + dp, height.toFloat(), paint)
        if (unavailable) {
            // `.dot.unavailable`: transparent inside a 2 px `--disabled-color` ring.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * dp
            paint.color = disabled
            canvas.drawCircle(cx, cy, 4f * dp, paint)
        } else {
            paint.color = color
            canvas.drawCircle(cx, cy, 5f * dp, paint)
        }
    }
}

internal object LogbookCardSpec : CardSpec(
    type = "logbook",
    build = { LogbookCardView(ctx, card) },
    masonry = MasonrySize.Static { 9 + (if (titled()) 1 else 0) },
    // hui-logbook-card's and hui-calendar-card's getGridOptions: 12 columns, 6 rows.
    gridDefaults = { HaGridSize(12, 6) },
    fullHeight = true,
    heavy = { true },
    configError = { logbookError(raw) },
)
