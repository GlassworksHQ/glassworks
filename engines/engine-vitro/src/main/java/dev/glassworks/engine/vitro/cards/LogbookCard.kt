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
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaTarget
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.WhileShown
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
 * One logbook row (`logbook/event_stream`, `logbook/get_events`). [whenSec] is epoch seconds; the `context*` fields are
 * what HA tells its cause from.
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
    /** What the rows of one run share (`context_id`). Core sends it on the automation's or script's own row only. */
    val contextId: String? = null,
    /** The automation or script of a run row and its run (`item_id`, `run_id`, from 2026.12), for its trace. */
    val itemId: String? = null,
    val runId: String? = null,
    /** The action that made the change (`context_service`), and what set off the run that did (`context_source`), for its detail. */
    val contextService: String? = null,
    val contextSource: String? = null,
)

/**
 * Native HA `logbook` card, as HA 2026's `hui-logbook-card` and `ha-logbook` draw it (`narrow`, `no-icon`): 6 grid
 * rows, the card's title if it has one, and its rows newest first under day headers ("Today · November 24, 2026"),
 * scrolling inside the card. One entity's rows are inline (`ha-logbook-entry` with no name: a state dot on a rail,
 * the value, what caused it and the time); several entities' rows name the entity. A row opens its
 * entry's detail ([LogbookDetailDialog]).
 */
/**
 * hui-logbook-card's `_showMoreUrl`: the logbook panel from the start of yesterday (local time), back to the dashboard,
 * or from [startMs], for [target]: `/logbook?start_date=…&back=1&entity_id=a,b`, its parameters encoded as `URLSearchParams` does.
 */
internal fun logbookPath(target: HaTarget, nowMs: Long, startMs: Long? = null): String {
    fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
    val cal = java.util.Calendar.getInstance().apply {
        timeInMillis = nowMs
        add(java.util.Calendar.DAY_OF_MONTH, -1)
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }
    fun ids(key: String, ids: List<String>) = if (ids.isEmpty()) "" else "&$key=" + enc(ids.joinToString(","))
    val picked = ids("entity_id", target.entities) + ids("device_id", target.devices) + ids("area_id", target.areas) +
        ids("floor_id", target.floors) + ids("label_id", target.labels)
    return "/logbook?start_date=" + enc(HaGraph.isoString(startMs ?: cal.timeInMillis)) + "&back=1" + picked
}

/**
 * The entities a logbook card shows (hui-logbook-card's `validateTarget`, frontend 20261125.1): its `entities`, else its
 * `target`'s `entity_id` (one id or a list, each an id or `{entity}`), which 2026.12's editor writes instead.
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

/**
 * [HaLogbook.autoNameDetail], kept until the entities or a registry it's read from change (`_getAutoNameDetail`'s
 * `memoizeOne`): every row drawn asks for it, and a target can stand for thousands of entities. Main thread.
 */
internal class AutoNameDetail {
    private var ids: List<String>? = null
    private var registries: HaTarget.Registries? = null
    private var kept = HaLogbook.NameDetail.NONE

    /** How many times it was worked out (tests). */
    internal var reads = 0
        private set

    fun of(ids: List<String>): HaLogbook.NameDetail {
        val now = HaDisplay.registriesNow()
        if (ids === this.ids && now.same(registries)) return kept
        this.ids = ids
        registries = now
        reads++
        return HaLogbook.autoNameDetail(ids).also { kept = it }
    }
}

class LogbookCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val targets = LogbookTargets(ctx, target(config)) { found() }
    private val ids: List<String> get() = targets.found?.ids.orEmpty()
    private val hours = hoursToShow(config.raw)

    /** `name_detail`, but for "auto". */
    private val nameDetail = HaLogbook.NameDetail.entries.find { it.name.lowercase(Locale.ROOT) == config.raw.opt("name_detail") }

    /** `_getNameDetail`: the card's own, else as much as its entities need. */
    private fun detail(): HaLogbook.NameDetail = nameDetail ?: autoDetail.of(ids)

    private val autoDetail = AutoNameDetail()

    /** Rows without a name are inline ones. */
    private var inline = detail() == HaLogbook.NameDetail.NONE

    private val window = LogbookWindow(hours, states = logbookStateFilter(config.raw))

    /** Draws the day headers ("Today", "Yesterday") again once it's another day; the rows themselves come live. */
    private val refresh = Runnable { tick() }
    private var day = 0L
    private var generation = 0
    private var unsub: (() -> Unit)? = null

    /** The list's exact top past its whole px. */
    private var listOffset: () -> Float = { ExactOrigin.ofY(this) }

    /**
     * `.content`: the list, or what stands in for it (a spinner, a message). As tall as a sections grid or a panel view
     * makes the card, else `ha-logbook { height: 385px }`, its rows scrolling in that: in a stack's row too, whatever the
     * height of the card next to it, and in a condition (neither tells its cards their `layout`). It can run past the
     * card's bottom padding then.
     */
    private val content = object : FrameLayout(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val given = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
            if (given && !inStack && !noLayout) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(this@LogbookCardView.ctx.px(385f), MeasureSpec.EXACTLY))
            if (given) setMeasuredDimension(measuredWidth, MeasureSpec.getSize(heightMeasureSpec))
        }
    }
    private var inStack = false
    private var noLayout = false

    /** The card it's in keeps its `layout` to itself (`hui-conditional-card`). */
    internal fun withoutLayout() {
        noLayout = true
    }

    private val loading = FrameLayout(ctx.context).apply {
        addView(HaSpinner(ctx, 48f), FrameLayout.LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER))
    }

    /** The users a row's cause names (`ha-logbook`'s `_updateUsers`): a change by a person shows their badge. */
    private val usersFeed: LogbookUsersFeed = LogbookUsersFeed(ctx) { if (isAttachedToWindow) timeline.refresh() }

    /** A tapped row's detail, open as long as the card shows: a new connection or other rows leave it to its reader. */
    private val details = LogbookDetails(ctx)

    /** The list, its rows in HA's list layout or its inline one (`name-detail="none"`). Another one when that changes. */
    private var timeline: LogbookTimeline = newTimeline()

    private fun newTimeline(): LogbookTimeline = LogbookTimeline(
        ctx, LogbookRows(ctx, { usersFeed.users }, if (inline) LogbookRows.Layout.INLINE else LogbookRows.Layout.LIST, details = details, asks = { rows.running }),
        ::detail, origin = { listOffset() }, onTop = { top ->
            // Posted: the list is in the middle of its layout or its scrolling.
            // The rows may have started over since, at the top.
            ctx.main.post { if (timeline.top == top && window.live(top, ctx.now() / 1000.0)) render() }
        })

    /** `ui.card.logbook.device_not_found`, over the rows of the rest. */
    private val warning = HaAlert(ctx, "warning").apply { visibility = GONE }

    init {
        val col = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        config.title?.let { t ->
            // hui-logbook-card's `h1.card-header`: ha-card's header with no bottom padding, and a chevron that opens
            // the logbook panel for the card's entities from yesterday (`_showMoreUrl`): parity case
            // s-logbook-title-living-room, #1044.
            val header = cardHeader(ctx, t, dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.show_more"), centerLink = true) {
                ctx.navigate(logbookPath(linked(), ctx.now()))
            }
            col.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            // The title's lines are 1.2 times its size (`--ha-line-height-condensed`; 28.8 CSS px unless the theme sets another)
            // in Gecko, whole px here: the list under them starts where the unrounded lines end, from the card's exact top.
            listOffset = { ExactOrigin.ofY(this) + header.titleLinesRemainder(1.2f * ctx.titleSize() * ctx.dp * ctx.theme.fontScale) }
        }
        // `ha-alert { margin: 8px 16px 0 }`.
        col.addView(warning, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = ctx.px(16f)
            marginEnd = ctx.px(16f)
            topMargin = ctx.px(8f)
        })
        // `.content { padding: 16px 0 }` (no top padding under a title), the list scrolling in what's left.
        col.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
            topMargin = if (config.title == null) ctx.px(16f) else 0
            bottomMargin = ctx.px(16f)
        })
        addView(col, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        inStack = generateSequence(parent) { it.parent }.any { it is HorizontalStackRow || it is GridCardLayout }
        rows.follow(isShown)
    }

    override fun onDetachedFromWindow() {
        rows.end()
        super.onDetachedFromWindow()
    }

    /** Showing: its rows are asked for. The minute goes by this too, not by `isShown`: it's still counted when the card is back soon. */
    private val rows = WhileShown(ctx.main, ::open, ::stop, ctx.scope.gate)

    private fun open() {
        if (failure != null) return
        targets.start()
        fetch()
    }

    /** `_getTarget`: what "Show more" opens, a split device as the ones it was split into. */
    private fun linked(): HaTarget = targets.found?.target ?: target(config)

    /** The target stands for other entities than before, or for the first ones: their own rows, from the start. */
    private fun found() {
        if (!rows.running) return
        val missing = targets.found?.missing ?: 0
        warning.visibility = if (missing > 0) VISIBLE else GONE
        if (missing > 0) warning.bind(HaText.ui("ui.card.logbook.device_not_found", "count" to missing))
        val now = detail() == HaLogbook.NameDetail.NONE
        if (now != inline) {
            inline = now
            timeline.stop()
            timeline = newTimeline()
        }
        timeline.clear()
        window.reset()
        render()
        fetch()
    }

    private fun stop() {
        details.close()
        targets.stop()
        closeStream()
    }

    private fun closeStream() {
        timeline.stop()
        ctx.main.removeCallbacks(refresh)
        generation++
        unsub?.let { runCatching { it() } }
        unsub = null
        usersFeed.stop()
    }

    override fun onCardFailed() = rows.end()

    /**
     * A cached view another one hides stays attached: it drops its subscription, and opens it again when it shows.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // At once: it would stand over the next view.
        if (!isShown) details.close()
        if (!isAttachedToWindow) return
        rows.follow(isShown)
    }

    /**
     * ha-logbook's stream, as HA's card opens it: `logbook/event_stream` from `hours_to_show` ago to a year ahead, for the
     * card's entities, asked for again on a new connection. The first messages are the history (in parts), later ones the new
     * rows. A card that shows again keeps the rows it had until they come.
     */
    private fun fetch() {
        closeStream()
        window.reset()
        if (targets.found == null) return
        if (ids.isEmpty()) return message(HaText.ui("ui.components.logbook.entries_not_found"))
        if (timeline.parent == null) render()
        val gen = generation
        // This stream's, whatever the target stands for by the time a new connection sends it again.
        val asked = ids
        // The first rows can come before Home Assistant's names and words, which say what they read ("Detected", not "On").
        usersFeed.start { timeline.refresh() }
        unsub = ctx.subscribeWsFresh({ streamRequest(asked, hours, ctx.now()) }, { ev, first ->
            val chunk = window.read(ev.optJSONArray("events"))
            ctx.main.post {
                if (gen != generation) return@post
                if (first) {
                    window.reset()
                    timeline.clear()
                }
                if (window.take(chunk, ctx.now() / 1000.0)) render()
            }
        }, { msg ->
            // None: there's no connection yet, and the card goes on waiting for one.
            if (msg != null) ctx.main.post {
                if (gen == generation) message(HaText.ui("ui.components.logbook.retrieval_error") + ": " + msg.optString("message"))
            }
        })
        ctx.main.postDelayed(refresh, REFRESH_MS)
    }

    private fun today(): Long = dayOf(ctx.now(), HaLocale.timeZone())

    private fun tick() {
        if (!rows.running || failure != null) return
        if (today() != day) {
            day = today()
            timeline.refresh()
        }
        ctx.main.postDelayed(refresh, REFRESH_MS)
    }

    private fun show(v: View, height: Int = MATCH_PARENT) {
        if (v.parent === content) return
        content.removeAllViews()
        content.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, height))
    }

    private fun render() {
        val rows = window.rows
        if (rows == null) return show(loading)
        if (rows.isEmpty()) return message(HaText.ui("ui.components.logbook.entries_not_found"))
        day = today()
        // The rows left out are in Activity, from where the card's hours begin.
        timeline.show(rows, if (!window.cut) null else ({ ctx.navigate(logbookPath(linked(), ctx.now(), ctx.now() - (hours * 3_600_000).toLong())) }))
        show(timeline)
    }

    /** `.no-entries`: 16 px around a centered line in the secondary color. */
    private fun message(words: String) = show(cssText(ctx, ctx.pageSize(PageSize.M), ctx.secondaryInk).apply {
        ctx.onColors(this) { setTextColor(ctx.secondaryInk) }
        val bodySize = ctx.pageSize(PageSize.M)
        text = words
        gravity = Gravity.CENTER
        val pad = ctx.px(16f)
        setPadding(pad, pad, pad, pad)
        lineBox(ctx, this, bodySize, 1.6f)
    }, WRAP_CONTENT)

    companion object {
        private fun hoursToShow(raw: JSONObject): Double =
            raw.optDouble("hours_to_show", 24.0).let { if (it.isNaN()) 24.0 else it }.coerceIn(1.0, 24.0 * 30)

        /** `validateTarget`: the card's `entities`, else its `target`. */
        private fun target(config: CardConfig): HaTarget {
            val ids = logbookEntityIds(config).ifEmpty { listOfNotNull(config.entity) }.distinct()
            val entities = config.raw.opt("entities")
            val own = entities != null && entities != JSONObject.NULL && entities != false && entities != ""
            return HaTarget.of(if (own) null else config.raw.optJSONObject("target"), ids)
        }

        private const val REFRESH_MS = 60_000L

        /**
         * HA's `subscribeLogbook` request: its times as JavaScript's `toISOString()` writes them. Never without entities:
         * core reads an empty list as no filter, and sends the whole home's.
         */
        fun streamRequest(ids: List<String>, hours: Number, nowMs: Long): JSONObject {
            require(ids.isNotEmpty())
            return JSONObject()
                .put("type", "logbook/event_stream")
                .put("start_time", isoMillis(nowMs - (hours.toDouble() * 3_600_000).toLong()))
                .put("end_time", isoMillis(nowMs + 86_400_000L * 365))
                .put("entity_ids", JSONArray(ids))
        }

        /** `Date.toISOString()`: UTC with milliseconds. */
        fun isoMillis(ms: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        /** The stream's rows in the order HA sent them (oldest first), the first [from] left out. */
        fun parseInOrder(arr: JSONArray?, from: Int = 0): List<LogbookEntry> {
            if (arr == null) return emptyList()
            val out = ArrayList<LogbookEntry>(arr.length() - from)
            for (i in from until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                fun str(k: String) = if (o.has(k) && !o.isNull(k)) o.optString(k).ifEmpty { null } else null
                out += LogbookEntry(
                    entityId = str("entity_id"), name = str("name"), message = str("message"),
                    // An empty state is one too (a cleared text helper).
                    state = if (o.has("state") && !o.isNull("state")) o.optString("state") else null,
                    whenSec = EntityStore.parseTimestamp(o.opt("when")), domain = str("domain"), source = str("source"),
                    contextEventType = str("context_event_type"), contextDomain = str("context_domain"),
                    contextEntityId = str("context_entity_id"), contextEntityIdName = str("context_entity_id_name"),
                    contextName = str("context_name"), contextState = str("context_state"), contextMessage = str("context_message"),
                    contextUserId = str("context_user_id"), icon = str("icon"),
                    eventType = o.optJSONObject("attributes")?.let { a -> if (a.has("event_type") && !a.isNull("event_type")) a.opt("event_type")?.toString() else null },
                    contextId = str("context_id"), itemId = str("item_id"), runId = str("run_id"),
                    contextService = str("context_service"), contextSource = str("context_source"),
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
            return dayOf((a.whenSec * 1000).toLong(), tz) == dayOf((b.whenSec * 1000).toLong(), tz)
        }

        /** The day [ms] is in, in days of [tz]. */
        internal fun dayOf(ms: Long, tz: TimeZone): Long = (ms + tz.getOffset(ms)).floorDiv(86_400_000L)
    }
}

/** `.node`: the logbook's rail (2 px, the divider color, 9 px clear of the dot) and its 10 px dot. */
internal class LogbookNode(
    context: Context,
    /** The dot's color; transparent for none (tests). */
    internal var color: Int,
    private val rail: Int,
    private var disabled: Int,
    private val unavailable: Boolean,
    private val trimTop: Boolean,
    private val trimBottom: Boolean,
    /** The dot's center from the top, in dp (a list row's first line); null for the middle (an inline row's). */
    private val dotTopDp: Float? = null,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun recolor(ink: Int, disabledColor: Int) {
        if (color == ink && disabled == disabledColor) return
        color = ink
        disabled = disabledColor
        invalidate()
    }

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
    gridMinimums = { HaGridSize(6, if (raw.truthyText("title") != null) 4 else 3) },
    fullHeight = true,
    heavy = { true },
    configError = { logbookError(raw) },
)
