/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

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
    // The dashboard scrolls too: a drag here is the list's until the list ends.
    private val scroll = android.widget.ScrollView(ctx.context).apply { isNestedScrollingEnabled = true }

    /** The rendered rows, each with the entry it shows: what the floating header reads its day from. */
    private val rowViews = ArrayList<Pair<View, LogbookEntry>>()

    /** The users a row's cause names (`ha-logbook`'s `_updateUsers`): a change by a person shows their badge. */
    private val usersFeed = LogbookUsersFeed(ctx) { if (isAttachedToWindow) render(rows) }

    /** The rows' views: HA's list layout, or its inline one for a single entity (`name-detail="none"`). */
    private val rowViewsOf = LogbookRows(ctx, { usersFeed.users }, if (inline) LogbookRows.Layout.INLINE else LogbookRows.Layout.LIST)

    init {
        val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        list.originOffset = { ExactOrigin.ofY(this) }
        config.title?.let { t ->
            // hui-logbook-card's `h1.card-header`: ha-card's header with no bottom padding, and a chevron that opens
            // the logbook panel for the card's entities from yesterday (`_showMoreUrl`): parity case
            // s-logbook-title-living-room, #1044.
            val header = cardHeader(ctx, t, dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.show_more"), centerLink = true) {
                ctx.navigate(logbookPath(ids, ctx.now()))
            }
            col.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            // The title's lines are 28.8 CSS px (`--ha-line-height-condensed` on 24 px) in Gecko, whole px here: the list
            // under them starts where the unrounded lines end ([LogbookList.originOffset]), from the card's exact top.
            list.originOffset = { ExactOrigin.ofY(this) + header.titleLinesRemainder(1.2f * 24f * ctx.dp * ctx.theme.fontScale) }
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
        // The first logbook entries can precede the registry names and context used by list rows.
        usersFeed.start { if (!inline && rows.isNotEmpty()) render(rows) }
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

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        // `.floating-date` is at the list's exact top: one line's baseline snaps from there, as [LogbookDate]'s.
        if (floating.lineCount != 1) return
        val dp = ctx.dp
        val line = GeckoSnap.baselineInLine(floating.paint, GeckoSnap.au(1.6f * 14f * dp * ctx.theme.fontScale, dp), dp)
        floating.offsetTopAndBottom(GeckoSnap.snap(GeckoSnap.au(list.originOffset() + 8f * dp, dp) + line, dp) - floating.top - floating.baseline)
    }

    private fun updateFloating() {
        val y = scroll.scrollY
        val first = rowViews.firstOrNull { (v, _) -> v.bottom > y }?.second ?: rows.firstOrNull()
        floating.visibility = if (first != null) VISIBLE else GONE
        if (first != null) rowViewsOf.setDate(floating, dateHeader((first.whenSec * 1000).toLong(), ctx.now(), HaLocale.timeZone()))
    }

    private fun render(entries: List<LogbookEntry>) {
        list.removeAllViews()
        rowViews.clear()
        updateFloating()
        followAnswer(entries)
        if (entries.isEmpty()) {
            list.addView(cssText(ctx, 14f, ctx.theme.secondaryTextColor).apply {
                text = HaText.ui("ui.components.logbook.entries_not_found")
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        // One zone for the days, their words and their dates: the one HA's dates are written in.
        val tz = HaLocale.timeZone()
        val now = ctx.now()
        val detail = HaLogbook.autoNameDetail(ids)
        entries.forEachIndexed { i, e ->
            val firstOfDay = i == 0 || !sameDay(e, entries[i - 1], tz)
            val lastOfDay = i == entries.size - 1 || !sameDay(e, entries[i + 1], tz)
            if (firstOfDay) {
                // `.date`: 14 px / 500 on 22.4 px lines, 8 px margin and 8 px padding above: 38.4 px a line. It wraps
                // (no `white-space` in ha-logbook-renderer.ts 247-252). The floating copy covers the first one.
                list.addView(rowViewsOf.dateView(dateHeader((e.whenSec * 1000).toLong(), now, tz)), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            val v = rowViewsOf.row(e, firstOfDay, lastOfDay, detail)
            // A row's trailing block may run past its end padding: only the card's scroller clips it.
            list.clipChildren = false
            rowViews += v to e
            // A row grows with its lines (an inline row's value, a list row's two).
            list.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        updateFloating()
    }

    companion object {
        private const val MAX_ROWS = 200
        private const val REFRESH_MS = 60_000L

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

        internal fun sameDay(a: LogbookEntry, b: LogbookEntry, tz: TimeZone): Boolean {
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
