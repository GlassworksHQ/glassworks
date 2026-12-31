/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.plainCardColor
import android.graphics.Color
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.nextChevron
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter

/**
 * `ha-logbook-entry`'s rows (frontend 20261125.1), as the logbook card ([LogbookCardView]) and the Logbook panel draw
 * them: one row's view for an entry ([row]), and a day's header ([dateView]). [layout] is HA's entry layout (`narrow`
 * and `no-icon` give the list one, `name-detail="none"` the inline one); [users] names a row's cause.
 */
internal class LogbookRows(
    private val ctx: VitroCardContext,
    private val users: () -> HaLogbook.Users,
    private val layout: Layout,
    /** `show-cause`: a list row's cause on a line of its own (the panel's), not a badge beside the time. */
    private val showCause: Boolean = false,
    /** A row's tap opens its entry's detail, as HA's does. Whoever has the rows closes it when they stop showing. */
    private val details: LogbookDetails,
    /** Whether they may ask for pictures: not while their card is hidden, whatever has them drawn again (#3834). */
    private val asks: () -> Boolean = { true },
) {
    /** HA's `EntryLayout`: `timeline` on a wide panel, `list` on a narrow one or a card, `inline` for a card's one entity. */
    enum class Layout { INLINE, LIST, TIMELINE }

    /** `--ha-font-weight-medium`, the names' and dates'. Asked once: rows are made as the list scrolls. */
    private val nameWeight = ctx.pageWeight(PageWeight.MEDIUM)
    private val primarySize = ctx.pageSize(PageSize.M)
    private val secondarySize = ctx.pageSize(PageSize.S)
    private val primaryCss = ctx.pageCssPx(PageSize.M)
    private val secondaryCss = ctx.pageCssPx(PageSize.S)

    private fun TextView.sizeForTheme(css: Float) {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, css * ctx.dp * ctx.theme.fontScale)
    }

    private fun label(css: Float, primary: Boolean = false, cut: Boolean = false) =
        cssLabel(ctx, css, if (primary) ctx.primaryInk else ctx.secondaryInk, cut = cut).apply {
            ctx.onColors(this) { setTextColor(if (primary) ctx.primaryInk else ctx.secondaryInk) }
        }

    private fun TextView.followName() {
        setTextColor(ctx.primaryInk)
        ctx.onColors(this) { setTextColor(ctx.primaryInk) }
    }

    private fun chevron() = MdiIconView(ctx.context).apply {
        setIcon(nextChevron(this), ctx.secondaryInk)
        ctx.onColors(this) { tintColor = ctx.secondaryInk }
    }

    private val timelineDp = if (layout == Layout.TIMELINE) 60f / GeckoSnap.perPx(ctx.dp) else null

    /** `.date`: a day's header, `--ha-font-size-m` / 500 on 1.6 lines, 16 px in and above. */
    fun dateView(text: String): TextView = LogbookDate(
        ctx.context, 1.6f * primaryCss * (timelineDp ?: ctx.dp), timelineDp?.times(16f),
    ).apply {
        followName()
        includeFontPadding = false
        setDate(this, text)
        setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), 0)
    }

    /**
     * A `.date` header's text on its 1.6× `--ha-font-size-m` lines (`--ha-line-height-normal`), wrapping as HA's does,
     * its lines stacked unrounded as GeckoView does ([lineBox]'s `cumulative`).
     */
    fun setDate(tv: TextView, text: String) {
        tv.sizeForTheme(primarySize)
        tv.pageFont(ctx, nameWeight)
        tv.text = text
        lineBox(ctx, tv, primarySize, 1.6f, cumulative = true)
    }

    /**
     * One `ha-logbook-entry`: 16 px in, the 28 px node column (its dot on the rail, the rail trimmed at the day's
     * ends), 8 px, then the body: the value (and, listed, the entity's name), the cause's 20 px icon and the time
     * (12 px, at least 6em, right-aligned), and a 24 px chevron. Rows of a day are split by a 1 px line under the body.
     */
    fun row(e: LogbookEntry, firstOfDay: Boolean, lastOfDay: Boolean, detail: HaLogbook.NameDetail): View {
        if (layout == Layout.TIMELINE) return timelineRow(e, firstOfDay, lastOfDay, detail)
        val unavailable = e.state == "unavailable"
        // HA has no state object for the entity (`computeLogbookItem` reads `hass.states[entity_id]`).
        val original = e.entityId?.let { ctx.store[it] }
        val missing = e.entityId != null && original == null && ctx.store.isMissing(e.entityId)
        fun dotColor() = when {
            unavailable -> Color.TRANSPARENT
            // `_renderNode` reads the glyph HA made with the entity's state object when it processed the entry: for an
            // entity HA doesn't have, there is none, and no dot is drawn (the rail keeps its gap). Like HA, the rows
            // keep the dots they were drawn with when the entity appears or goes later (t-logbook-removed-to-added):
            // HA's renderer draws its rows again only for new rows, its users or its locale, never for a state. That's an
            // inline state's: a listed one has the secondary color then, and a run its own.
            missing && layout == Layout.INLINE && !e.state.isNullOrEmpty() -> Color.TRANSPARENT
            e.entityId != null && e.state != null -> original?.let { stateDot(it, e.state) } ?: ctx.secondaryInk
            category(e) == "automation" -> ctx.livePaint("light-blue-color")
            else -> ctx.livePaint("teal-color")
        }
        val row = LogbookRow(ctx.context, primaryCss, secondaryCss).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            isClickable = true
            VitroAccess.role(this, A11yRole.BUTTON)
            setGuardedClickListener { details.show(e, users()) }
        }
        // A list row's dot sits on its first line (`--dot-pos: 20px`); an inline row's in its middle.
        val node = LogbookNode(ctx.context, dotColor(), ctx.theme.dividerColor, ctx.shortBorderColor("disabled-color"), unavailable, firstOfDay, lastOfDay,
            dotTopDp = if (layout == Layout.INLINE) null else 20f)
        ctx.onColors(node) { node.recolor(dotColor(), ctx.shortBorderColor("disabled-color")) }
        // `.entry.layout-inline .primary-text:first-letter { text-transform: capitalize }`, whatever wrote it.
        val value = valueOf(e)?.text.orEmpty().let { v -> if (layout == Layout.INLINE) v.replaceFirstChar { it.uppercaseChar() } else v }
        // The trailing block can run past the chevron and into the row's 16 px end padding. Only the card's scroller clips
        // it (ha-logbook-entry.ts, .trailing).
        row.clipChildren = false
        row.clipToPadding = false
        if (layout == Layout.INLINE) inlineParts(e, value, row, node, lastOfDay) else listParts(e, value, detail, row, node, lastOfDay)
        row.contentDescription = listOfNotNull(entityName(e), value, LogbookCardView.timeText((e.whenSec * 1000).toLong())).joinToString(", ")
        return row
    }

    private fun inlineParts(e: LogbookEntry, value: String, row: LogbookRow, node: View, lastOfDay: Boolean) {
        row.addView(node, LinearLayout.LayoutParams(ctx.px(28f), MATCH_PARENT).apply { marginEnd = ctx.px(8f) })
        val body = FrameLayout(ctx.context)
        val line = inlineLine(e, value, lastOfDay)
        row.line = line as? FractionalHeight
        body.addView(line, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.clipChildren = false
        if (!lastOfDay) {
            body.addView(View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) },
                FrameLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1), Gravity.BOTTOM))
        }
        row.addView(body, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
    }

    /**
     * A list row (`_renderList`, `.entry.layout-list .content`): 8 px above and below, 4 px between its lines. The first,
     * its subject (500, cut short with an ellipsis) and its value (end-aligned, at most 60 %); the second, at 12 px in the
     * secondary color, its context (`entityDisplay`'s secondary, cut short) and, at its end, the cause's 20 px badge and
     * the time chip. Then the 24 px chevron, 8 px on, in the middle. [LogbookListLines] measures and places them.
     */
    private fun listParts(e: LogbookEntry, value: String, detail: HaLogbook.NameDetail, row: LogbookRow, node: View, lastOfDay: Boolean) {
        val id = e.entityId
        val s = id?.let { ctx.store[it] }
        // `computeLogbookItem`: `entityDisplay` with the entity's state, else the row's own name; `_entityName` then
        // falls back to the entity's formatted name, else its id.
        val display = if (id != null && s != null) HaLogbook.entityDisplay(id, s, detail) else null
        val subject = HaLogbook.nameOf(e, display?.first, HaRelease.has(HaChange.LOGBOOK_LOGGED_NAME, ctx.haConfig())) ?: entityName(e).orEmpty()
        // Gecko clips the first letters when even one letter and the ellipsis cannot fit.
        val subjectView = ClippedNameText(ctx.context, ctx.dp).apply {
            sizeForTheme(primarySize)
            followName()
            pageFont(ctx, nameWeight)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = subject
        }
        val valueView = label(primarySize, primary = true).apply {
            text = value
            gravity = Gravity.END
        }
        lineBox(ctx, subjectView, primarySize, 1.6f, cumulative = true)
        lineBox(ctx, valueView, primarySize, 1.6f, cumulative = true)
        val context = label(secondarySize, cut = true).apply {
            text = display?.second.orEmpty()
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        lineBox(ctx, context, secondarySize, 1.6f, cumulative = true)
        val cause = HaLogbook.rowCause(e, users()) { eid -> ctx.store[eid] }
        // `showThirdLine`: with `show-cause`, the cause gets its own line and leaves the time alone.
        val thirdLine = showCause && cause != null
        val badge = cause?.takeIf { !thirdLine }?.let { c ->
            logbookCauseBadge(ctx, c, users(), ::picture)
        }
        val time = timeChip(e)
        openLineBox(ctx, time, secondarySize, 1f, gecko = true)
        val causeView = cause?.takeIf { thirdLine }?.let(::causeLine)
        val chevron = chevron()
        val divider = if (lastOfDay) null else View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }
        val lines = LogbookListLines(node, subjectView, valueView, context, badge, time, causeView, chevron, divider, primaryCss, secondaryCss, ctx::px)
        lines.addTo(row)
        row.listLines = lines
    }

    /**
     * An inline row's value, cause badge, time chip and chevron ([LogbookInlineLine]). The cause is `computeRowCause`
     * with HA's users ([HaLogbook.rowCause]): an automation or script run, else the person who made the change (their
     * `ha-user-badge`), else the context.
     */
    private fun inlineLine(e: LogbookEntry, value: String, lastOfDay: Boolean): View {
        val primary = LogbookValueText(ctx.context).apply {
            sizeForTheme(primarySize)
            followName()
            pageFont(ctx, Inter.REGULAR)
            includeFontPadding = false
            // `overflow-wrap: anywhere`: a word too long for the line breaks where it must.
            text = value
            cssWrap()
        }
        lineBox(ctx, primary, primarySize, 1.6f, cumulative = true)
        val badge = HaLogbook.rowCause(e, users()) { id -> ctx.store[id] }?.let { c ->
            logbookCauseBadge(ctx, c, users(), ::picture)
        }
        val time = timeChip(e)
        val chevron = chevron()
        // `.body { border-bottom: 1px }` but a day's last row: inside the track `grid-auto-rows` sizes, under the content.
        val border = if (lastOfDay) 0 else ctx.px(1f).coerceAtLeast(1)
        return LogbookInlineLine(ctx.context, ctx.dp, primary, badge, time, chevron, 1.6f * primaryCss * ctx.dp, border)
    }

    private fun timeChip(e: LogbookEntry) = label(secondarySize).apply {
        text = LogbookCardView.timeText((e.whenSec * 1000).toLong())
        // `text-align: end`: the left of its box in a right-to-left page, which Android's END doesn't know (#3104).
        gravity = (if (rtlByHand(this)) Gravity.LEFT else Gravity.END) or Gravity.CENTER_VERTICAL
        // .time-chip: at least 4.5em (6em with AM/PM), tabular figures, on one line.
        minWidth = ctx.px(secondaryCss * if (HaFormat.useAmPm()) 6f else 4.5f)
        maxLines = 1
        fontFeatureSettings = "tnum"
    }

    private fun entityName(e: LogbookEntry): String? =
        e.name ?: e.entityId?.let { ctx.store[it]?.displayName ?: it }

    /** `_renderValue`: the state in the entity's words, else the row's message with the entity it names. */
    private fun valueOf(e: LogbookEntry): HaLogbook.Value? {
        val store = { id: String -> ctx.store[id] }
        return HaLogbook.value(e, store)?.let { if (it.isState) it else it.copy(text = HaLogbook.messageText(it.text, store)) }
    }

    /**
     * `_renderNode`: a state's timeline color where one entity's rows stand alone, unless its states are a list's of its own;
     * else the state's own (`stateColorCss`), null for an entity whose states have none.
     */
    private fun stateDot(now: EntityState, state: String): Int? {
        val listed = now.domain == "select" || now.domain == "input_select" || (now.domain == "sensor" && now.deviceClass == "enum")
        return if (layout == Layout.INLINE && !listed && state.isNotEmpty()) HaTimelineChart.stateColor(ctx, now, state).takeIf { it != Color.TRANSPARENT }
        else HaStateColor.of(ctx, HaLogbook.historicState(now, state))
    }

    /** HA's `classifyLogbookEntry`. */
    private fun category(e: LogbookEntry): String = when {
        e.entityId != null && e.state != null -> "entity"
        e.domain in TRIGGER_DOMAINS -> "automation"
        else -> "integration"
    }

    /** The domain's own icon, for the timeline's node. */
    private fun domainIcon(domain: String): String = MdiIcons.resolveIconName(null, EntityState("$domain.cause", "", emptyMap()))

    private var brands: HaBrandPictures? = null

    /** The rows on screen are drawn again once Home Assistant's token for its pictures is here ([LogbookTimeline]). */
    var onPictures: () -> Unit = {}

    /** `ha-domain-icon` with `brand-fallback`: what a row with such a cause asks for first. */
    private fun picture(domain: String): View? {
        if (brands == null && asks()) brands = HaBrandPictures(ctx) { onPictures() }.also { it.start() }
        return brands?.icon(domain)
    }

    /** The rows stop showing. The next picture asks again. */
    fun stop() {
        brands?.close()
        brands = null
    }

    /**
     * `_renderCauseLine`: the cause as one sentence on one 12 px line, cut short as a whole. A cause with an entity (an
     * automation, a script, a state change) reads its words' prefix and then the entity's name in medium weight, in
     * the primary color; any other is `computeCausePhrase`'s.
     */
    private fun causeLine(c: HaLogbook.Cause): TextView = label(secondarySize, cut = true).apply {
        val key = when (c.type) {
            "automation" -> "ui.components.logbook.cause.by_automation"
            "script" -> "ui.components.logbook.cause.by_script"
            "state" -> "ui.components.logbook.cause.by_state_change"
            else -> null
        }
        var nameColor = ctx.primaryInk
        fun phrase(): CharSequence = if (c.entityId != null) {
            val prefix = key?.let { HaText.ui(it, "name" to "") }.orEmpty()
            android.text.SpannableStringBuilder(prefix).apply {
                val at = length
                append(c.name)
                setSpan(android.text.style.ForegroundColorSpan(nameColor), at, length, 0)
                setSpan(MdTypefaceSpan(ctx, PageFont.of(nameWeight), secondaryCss), at, length, 0)
            }
        } else {
            HaLogbook.causePhrase(c)
        }
        text = phrase()
        ctx.onColors(this) {
            setTextColor(ctx.secondaryInk)
            val next = ctx.primaryInk
            if (c.entityId != null && next != nameColor) {
                nameColor = next
                text = phrase()
            }
        }
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        lineBox(ctx, this, secondarySize, 1.6f, cumulative = true)
    }

    /**
     * The wide panel's row (`layout-timeline`): 16 px in, the time (72 px, 12 px, end-aligned, cut short), 12 px, the
     * 36 px node (its glyph on the rail, the rail trimmed at the day's ends), 12 px, then the body over a 1 px line
     * (none for a day's last row): the subject, an arrow and the value for a state or a run (a space before a message), wrapping;
     * the context; the cause's line. At least 72 px tall; no chevron (HA's hover carries the affordance).
     */
    private fun timelineRow(e: LogbookEntry, firstOfDay: Boolean, lastOfDay: Boolean, detail: HaLogbook.NameDetail): View {
        val id = e.entityId
        val s = id?.let { ctx.store[it] }
        val missing = id != null && s == null && ctx.store.isMissing(id)
        val row = LogbookRow(ctx.context, primaryCss, secondaryCss).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            minimumHeight = kotlin.math.ceil(72f * AU_PER_CSS / GeckoSnap.perPx(ctx.dp)).toInt()
            isClickable = true
            VitroAccess.role(this, A11yRole.BUTTON)
            setGuardedClickListener { details.show(e, users()) }
        }
        val timeWidth = ctx.span(0f, 72f)
        val time = label(secondarySize).apply {
            text = LogbookCardView.timeText((e.whenSec * 1000).toLong())
            // Gecko aligns the whole run before it clips the overflowing end. Android aligns the shortened run.
            val clipped = android.text.Layout.getDesiredWidth(text, paint) > timeWidth
            val start = clipped != rtlByHand(this)
            gravity = Gravity.CENTER_VERTICAL or if (start) Gravity.START else Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        lineBox(ctx, time, secondarySize, 1.6f, cumulative = true)
        row.addView(time, LinearLayout.LayoutParams(timeWidth, MATCH_PARENT))
        row.centered = time
        row.addView(timelineNode(e, s, missing, firstOfDay, lastOfDay), LinearLayout.LayoutParams(ctx.span(0f, 36f), MATCH_PARENT).apply {
            marginStart = ctx.span(0f, 12f)
            marginEnd = ctx.span(0f, 12f)
        })
        val said = valueOf(e)
        val value = said?.text.orEmpty()
        val display = if (id != null && s != null) HaLogbook.entityDisplay(id, s, detail) else null
        val subject = HaLogbook.nameOf(e, display?.first, HaRelease.has(HaChange.LOGBOOK_LOGGED_NAME, ctx.haConfig())) ?: entityName(e).orEmpty()
        val primary = LogbookValueText(ctx.context).apply {
            sizeForTheme(primarySize)
            followName()
            pageFont(ctx, Inter.REGULAR)
            includeFontPadding = false
            cssWrap()
            val arrow = if (said?.isState == true && value.isNotEmpty()) PaddedSpan(ctx.px(2f), ctx.liveColor("disabled-color")) else null
            if (arrow != null) ctx.onColors(this) {
                setTextColor(ctx.primaryInk)
                arrow.color = ctx.liveColor("disabled-color")
                invalidate()
            }
            text = android.text.SpannableStringBuilder().apply {
                append(subject)
                setSpan(MdTypefaceSpan(ctx, PageFont.of(nameWeight), primaryCss), 0, length, 0)
                if (value.isNotEmpty()) {
                    if (arrow != null) {
                        // `.arrow`: the disabled color, 2 px either side; it points the language's way.
                        val at = length
                        append(if (HaFrontend.isRtl(HaLocale.current.language)) "\u2190" else "\u2192")
                        setSpan(arrow, at, length, 0)
                    } else {
                        append(' ')
                    }
                    append(value)
                }
            }
        }
        lineBox(ctx, primary, primarySize, 1.6f, cumulative = true)
        val content = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ctx.px(8f), 0, ctx.px(8f))
            addView(primary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            display?.second?.takeIf { it.isNotEmpty() }?.let { c ->
                addView(label(secondarySize, cut = true).apply {
                    text = c
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    lineBox(ctx, this, secondarySize, 1.6f, cumulative = true)
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(2f) })
            }
            HaLogbook.rowCause(e, users()) { eid -> ctx.store[eid] }?.let { c ->
                addView(causeLine(c), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(2f) })
            }
        }
        val body = FrameLayout(ctx.context).apply {
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            if (!lastOfDay) addView(View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) },
                FrameLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1), Gravity.BOTTOM))
        }
        row.addView(body, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        row.bodyContent = content
        row.bodyBorderCss = if (lastOfDay) 0f else 1f
        row.contentDescription = listOfNotNull(subject.takeIf { it.isNotEmpty() }, value.takeIf { it.isNotEmpty() },
            LogbookCardView.timeText((e.whenSec * 1000).toLong())).joinToString(", ")
        return row
    }

    /**
     * `_renderNode` for the timeline: the 36 px glyph (`renderLogbookGlyph`), round for an entity's state, a 12 px
     * squircle for a run or an integration, on the card's color under its node color at 18 %, its 24 px icon in that
     * color; an orange badge when the entity was unavailable. The node color is the state's (`stateColorCss`), the
     * category's for a run (light blue) or an integration (teal), else the secondary text's.
     */
    private fun timelineNode(e: LogbookEntry, s: EntityState?, missing: Boolean, firstOfDay: Boolean, lastOfDay: Boolean): View {
        val cat = category(e)
        val eid = e.entityId
        // `createHistoricState`: the entity's state object as it was at the row (HA has one only while it has the entity).
        val historic = if (eid != null && e.state != null && !missing) (s ?: EntityState(eid, e.state, emptyMap())).copy(state = e.state) else null
        // `renderLogbookGlyph` for an entity Home Assistant no longer has: a state-badge with nothing to draw. Only once it
        // said so ([missing]); until then the row has its domain's icon.
        val gone = missing && cat == "entity" && !e.state.isNullOrEmpty() && e.icon.isNullOrEmpty()
        val icon = when {
            gone -> "mdi:alert"
            cat == "automation" -> if (e.domain == "script" || eid?.startsWith("script.") == true) "mdi:script-text" else "mdi:robot"
            historic != null -> MdiIcons.resolveIconName(e.icon, historic)
            else -> e.icon ?: domainIcon(e.domain ?: eid?.substringBefore('.') ?: "homeassistant")
        }
        fun glyphColor() = when {
            cat == "automation" -> ctx.liveColor("light-blue-color")
            historic != null -> HaStateColor.of(ctx, historic) ?: ctx.secondaryInk
            cat == "integration" -> ctx.liveColor("teal-color")
            else -> ctx.secondaryInk
        }
        val color = glyphColor()
        val node = LogbookGlyphNode(ctx.context, color, ctx.theme.plainCardColor, ctx.theme.dividerColor,
            ctx.livePaint("orange-color"),
            squircle = cat != "entity", unavailable = historic?.state == "unavailable", trimTop = firstOfDay, trimBottom = lastOfDay)
        val glyph = MdiIconView(ctx.context).apply { setIcon(icon, if (gone) SpecialRows.MISSING_BADGE else color) }
        ctx.onColors(node) {
            val next = glyphColor()
            node.recolor(next, ctx.livePaint("orange-color"))
            if (!gone) glyph.tintColor = next
        }
        node.addView(glyph, FrameLayout.LayoutParams(ctx.span(0f, 24f), ctx.span(0f, 24f), Gravity.CENTER))
        return node
    }

    companion object {
        private val TRIGGER_DOMAINS = setOf("automation", "script")
    }
}
