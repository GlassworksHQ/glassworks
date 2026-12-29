/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.compat.AttributeValues
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONArray
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.RowStateColor
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.LocalRelayout
import dev.glassworks.engine.vitro.ui.entityNotFoundWarning
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.showTimestampOr
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.ui.Inter
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.StateDraws
import dev.glassworks.engine.vitro.model.EntityFilterConfig

/**
 * Native HA `entities` card with live rows and interactive switches, matching `hui-entities-card`: no dividers
 * between rows, but `divider` and `section` special rows, `secondary_info` under the name and inline
 * open / stop / close buttons on cover rows. [filter]: the `entity-filter` card this one is the inner card of, whose
 * `state_filter` or `conditions` hide the rows that don't pass; null for an entities card of its own, which HA never
 * filters (its own `state_filter` or `conditions` are keys HA doesn't read).
 */
class EntitiesCardView(
    ctx: VitroCardContext, config: CardConfig, private val filter: JSONObject? = null,
    /** Builds a row that is a card ([EntityRowConfig.CARD_ROWS]). */
    private val cardBuilder: CardBuilder? = null,
) : CardSurface(ctx), ExactHeight, CssMinContent {
    /** Natural single-line width of the header and rows (`white-space: nowrap` in HA, so min-content == max-content). */
    override fun minContentWidthPx(): Int {
        val col = column ?: return 0
        if (col.visibility == GONE || headerFooter?.none != true) return 0
        return CssMinContent.naturalWidthPx(col) + paddingLeft + paddingRight
    }
    /** The header's height and the title's place in it, by the title's size now. */
    private var fitTitle: () -> Unit = {}
    override fun onTitleFont() = fitTitle()

    /** The card's title and rows ([build]), stacked at their unrounded heights. */
    private var column: FractionalColumn? = null

    /**
     * The card's exact height (#3305): its column's exact stack ([FractionalColumn.exactHeight]: the header's 64.8 px, a
     * divider's 1, a two-line row's 44.8, the rest at their own heights) and the card's whole borders around it. A card
     * reporting none left every card under it in a section at a whole px, its fraction lost (#3298's device run). NaN
     * with a header or a footer (a graph, buttons), whose heights this doesn't model, and with a height of its own
     * ([EntitiesScroll]). Stretched to a grid's row, it reports the same: its own height, which the grid stretches it from,
     * not the row's.
     */
    override val exactHeightPx: Float
        get() {
            val col = column ?: return Float.NaN
            if (headerFooter?.none != true || col.parent !== this) return Float.NaN
            // The paddings and margins from the card down to its column: the card's own height round the column.
            var insets = 0
            var v: View = col
            while (v !== this) {
                val parent = v.parent as? ViewGroup ?: return Float.NaN
                val m = v.layoutParams as? ViewGroup.MarginLayoutParams
                insets += parent.paddingTop + parent.paddingBottom + (m?.topMargin ?: 0) + (m?.bottomMargin ?: 0)
                v = parent
            }
            return insets + col.exactHeight
        }
    /** The rows whose conditions read the clock or the user: checked each second, and at once as the card resumes. */
    private val timedRows = ArrayList<() -> Unit>()
    private var headerFooter: EntitiesHeaderFooter.Parts? = null
    /** Nested group membership refreshes deferred while [paused]. */
    private val nestedStale = ArrayList<() -> Unit>()
    internal val nestedStaleCount: Int get() = nestedStale.size
    /** Row visibility mask pushed by an enclosing [EntityFilterCardView] so match flips toggle rows without rebuilding. */
    @Volatile private var externalFilterMask: BooleanArray? = null
    private var applyExternalFilterNow: (() -> Unit)? = null

    /** Updates row visibility in place when hosted inside [EntityFilterCardView], preserving touch and TalkBack focus (#3351). */
    internal fun setExternalRowFilter(visible: BooleanArray) {
        externalFilterMask = visible.copyOf()
        applyExternalFilterNow?.invoke()
    }

    /** Checks [timedRows] each second while the card is attached and doesn't wait ([paused]). */
    private val timedTick = object : Runnable {
        override fun run() {
            if (paused || !isAttachedToWindow) return
            timedRows.forEach { it() }
            ctx.main.postDelayed(this, 1_000L)
        }
    }

    /**
     * Waiting, the rows' timer stops. Resumed ([paused] no more): their time conditions are checked now, so the card is
     * laid out right before it draws, and the timer runs again.
     */
    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        headerFooter?.setPaused(paused)
        if (!paused && isAttachedToWindow && nestedStale.isNotEmpty()) {
            val due = nestedStale.toList()
            nestedStale.clear()
            due.forEach { it() }
        }
        if (timedRows.isEmpty()) return
        ctx.main.removeCallbacks(timedTick)
        if (!paused && isAttachedToWindow) {
            timedRows.forEach { it() }
            ctx.main.postDelayed(timedTick, 1_000L)
        }
    }

    init {
        // A section in system traces (Perfetto): what one entities card costs to build, rows and first renders included.
        android.os.Trace.beginSection("Vitro entities card: ${config.raw.optJSONArray("entities")?.length() ?: 0} rows")
        try {
            build(config)
        } finally {
            android.os.Trace.endSection()
        }
    }

    /** `#states`' own padding and the header's are inside `ha-card`, whose padding a card_mod sets: they stay. */
    override fun clearDefaultInnerPadding() = Unit

    private fun build(config: CardConfig) {
        // hui-entities-card: a 20 / 16 / 24 header (24 px title) whose content is pulled up 8 px, then 40 px rows
        // 8 px apart in a `0 16px 16px` box (16 px all round without a header). `#states` stacks them at their
        // unrounded heights ([FractionalColumn]): the header's 64.8 px, a divider's 1 px, a two-line row's 44.8 and an
        // icon row's 40.17 put everything under them a fraction of a device px lower, which Gecko snaps where it falls.
        val col = FractionalColumn(ctx.context).apply {
            cssPadding(ctx, 0f, 16f)
            // In a card lower than its rows they run on over the padding, to the card's edge, as `#states`' overflow does.
            clipToPadding = false
        }.also { column = it }
        val scroll = if (EntitiesScroll.wanted(ctx, config)) EntitiesScroll(ctx, col) else null
        // A graph's redraw waits with the card ([onPausedChanged]).
        val parts = EntitiesHeaderFooter.parts(ctx, config.raw) { id, cb -> observe(id, cb) }.also { headerFooter = it }
        val title = config.title
        // `icon`: an `ha-icon` before the title in the `.card-header`, which shows with it alone too: the `.name` has a
        // line box with a title or an icon (hui-entities-card.ts:215-239, frontend 20261125.1), but for a title of spaces.
        val headerIcon = config.icon
        val nameLine = title?.collapses() == false || headerIcon != null
        val headerStays = title != null || headerIcon != null
        val rows = config.entities()
        // The title's header sits in the same column as the rows, but outside HA's `#states`: no row gap counts it.
        var headerView: View? = null
        // HA's header toggle (hui-entities-card's `computeShowHeaderToggle`, frontend 20261125.1): with a `title` key
        // (an empty one too) and no `show_header_toggle`, on once two of the rows that name an entity (`"entity" in
        // conf`, a button row's included) are of a toggle domain (DOMAINS_TOGGLE); otherwise `show_header_toggle`. An
        // entity filter builds its card from the rows that pass, so only those count, and the switch comes and goes as
        // they change. `hui-entities-toggle` then switches the rows' toggle-domain entities that exist, and is on while
        // any of them is "on"; with none it draws nothing, in a header that stays.
        val toggleRows = ArrayList<Pair<String, () -> Boolean>>()
        // `show_header_toggle === undefined`: a null is defined, and `!!null` is no toggle (as the size reads it).
        val explicitToggle = if (!config.raw.has("show_header_toggle")) null
            else !config.raw.isNull("show_header_toggle") && config.raw.optBoolean("show_header_toggle", false)
        val titleKey = config.raw.has("title")
        val toggleConfigured = explicitToggle ?: titleKey
        val masterSwitch: HaSwitchView? =
            if (toggleConfigured && rows.any { it.countsForHeaderToggle() }) HaSwitchView(ctx, this@EntitiesCardView, header = true) else null
        fun shownToggleIds(): List<String> = toggleRows.filter { it.second() }.map { it.first }
        fun headerToggleIds(): List<String> = shownToggleIds().filter { ctx.store[it] != null }.distinct()
        fun headerToggleOn(): Boolean = explicitToggle ?: (titleKey && shownToggleIds().size >= 2)
        // The `.card-header` shows with a title, or with the header toggle on: an empty `.name` then, as tall as the
        // toggle (parity case s-entities-title-empty, #1044).
        if (headerStays || toggleConfigured) {
            // `.card-header`'s flex row runs from the right in a right-to-left page ([MirrorLinearLayout]).
            val header = object : dev.glassworks.engine.vitro.ui.MirrorLinearLayout(ctx.context) {
                // The header toggle's touch target, a little larger than it ([SwitchTouchTarget]).
                private val switchTarget = SwitchTouchTarget()

                override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean =
                    switchTarget.dispatch(this, ev) ?: super.dispatchTouchEvent(ev)
            }.apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.span(0f, 16f), ctx.px(20f), ctx.span(0f, 16f), ctx.px(16f))
            }
            // `.card-header .name`: `white-space: nowrap; overflow: hidden; text-overflow: ellipsis`
            // (hui-entities-card.ts:288-294, frontend 20261125.1), in ha-card's `::slotted(.card-header)` type with its
            // `letter-spacing: -0.012em` (ha-card.ts:39-51; `font: inherit` keeps the spacing). Cut where GeckoView
            // cuts it ([GeckoCutText]): "Living…" at 150 px, where the title without its spacing, 2.5 px wider, kept "Livin…".
            if (headerIcon != null) {
                // `.icon { padding: 0px 18px 0px 8px }` around the 24 px `ha-icon`, in the title's color
                // (`fill: currentcolor`), centered on the line (`vertical-align: middle`).
                header.addView(MdiIconView(ctx.context).apply { tag = CARD_TITLE; setIcon(headerIcon, ctx.titleColor()) },
                    LinearLayout.LayoutParams(ctx.span(24f, 48f), ctx.span(24f, 48f)).apply { marginStart = ctx.span(16f, 24f); marginEnd = ctx.span(48f, 66f) })
            }
            val name = cutTextView(ctx.headerText(), ctx.titleSize(), ctx.titleColor(), Inter.REGULAR).apply {
                tag = CARD_TITLE
                text = if (headerIcon != null && title != null) " $title" else title.orEmpty() // `${headerIcon} ${title}`
                (this as? GeckoCutText)?.afterInline = headerIcon != null // the icon shares the title's line box
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setCssLetterSpacing(-0.012f)
                // The `.name` line box is 28.8 px for any script: a Hebrew title made the header 2.8 px taller (#3033).
                ownFontLineHeight()
            }
            header.addView(name, LinearLayout.LayoutParams(0, if (title != null && nameLine) WRAP_CONTENT else 0, 1f))
            // The `.name`'s line, px: an icon taller than the title's makes it as tall as itself.
            fun iconLine() = TitleIconLine(name.paint, 24f * ctx.dp)
            fun nameLinePx() = if (headerIcon != null) iconLine().height else 1.2f * name.textSize
            fitTitle = {
                // Rounded, not truncated: at 2x a truncated 64.8 px puts every row half a pixel high (entities-select).
                // Without a title or an icon the `.name` is empty, with no line box: the header is its toggle's height.
                if (nameLine) {
                    header.minimumHeight = (36f * ctx.dp + nameLinePx()).roundToInt()
                    // GeckoView centers the title and the toggle in the whole 28.8 px line box (43.2 device px at 1.5)
                    // and snaps them after: a 30 px toggle lands at 6.6 -> 7 px in. Centered in 43 px, LinearLayout
                    // floors 6.5 to 6, a pixel high. The line box's ceiling (44) centers them where Gecko does; the
                    // bottom padding gives the pixel back, so the header keeps its height.
                    header.setPadding(header.paddingLeft, header.paddingTop, header.paddingRight, (header.minimumHeight - header.paddingTop - ceil(nameLinePx() - 0.01f).toInt()).coerceAtLeast(0))
                }
                if (headerIcon != null) {
                    val line = iconLine()
                    (name.layoutParams as LinearLayout.LayoutParams).bottomMargin =
                        ((line.height - line.line) / 2f - line.textDown).roundToInt().coerceAtLeast(0)
                    // At 1x use the inline middle of the title's font even for an icon alone. Centering in
                    // the rounded header instead loses the distance between the x-height and the line's middle.
                    if (ctx.dp == 1f) {
                        val icon = header.getChildAt(0).layoutParams as LinearLayout.LayoutParams
                        icon.gravity = Gravity.TOP
                        icon.topMargin = line.iconDown.roundToInt()
                    }
                }
            }
            fitTitle()
            if (masterSwitch != null) {
                masterSwitch.isClickable = true
                masterSwitch.contentDescription = "Toggle entities"
                masterSwitch.setGuardedClickListener {
                    val ids = headerToggleIds()
                    if (ids.isEmpty()) return@setGuardedClickListener
                    val turnOn = !masterSwitch.isOn
                    masterSwitch.setOn(turnOn)
                    for ((domain, service, targets) in ToggleCommands.callsFor(ids.mapNotNull { ctx.store[it] }, turnOn)) {
                        ctx.callService(domain, service, JSONObject().put("entity_id", JSONArray(targets)), null)
                    }
                }
                // `.card-header` is a space-between flex row of the `.name` and `hui-entities-toggle` (a flex box of the
                // 38 px `ha-switch`), with no gap or margin between them (hui-entities-card.ts and
                // hui-entities-toggle.ts styles, 20261125.1): a long title is cut right at the toggle.
                header.addView(masterSwitch, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            // With a title the header is 20 px, the title's 28.8 px line and 16 px: 97.2 device px at 1.5, which put
            // every row a fifth of a px lower than the whole 97 (the device run's `entities` at every width).
            val exact = if (nameLine) ({ 36f * ctx.dp + maxOf(nameLinePx(), masterSwitch?.takeIf { it.visibility == VISIBLE }?.measuredHeight?.toFloat() ?: 0f) }) else null
            if (scroll != null) scroll.title(header, exact) else {
                col.addView(header)
                if (exact != null) col.exactHeight(header, exact)
            }
            headerView = header
        } else {
            col.cssPadding(ctx, 16f, 16f)
        }
        // While the rows are built, each one's first render would refresh the header switch and the filter again for
        // every row before it: they run once, when the card is complete.
        var building = true
        // `.checked=` is written only when what it computes changes: until then the switch stays where a tap put it. A valve
        // is never `on`, so a card of them would go back to off, and the next tap would open them again.
        var masterOn = false
        fun refreshMaster() {
            if (building) return
            if (!headerStays) headerView?.let { header ->
                val on = headerToggleOn()
                header.visibility = if (on) VISIBLE else GONE
                col.cssPadding(ctx, if (on) 0f else 16f, 16f)
            }
            val sw = masterSwitch ?: return
            val ids = headerToggleIds()
            val shown = headerToggleOn() && ids.isNotEmpty()
            sw.visibility = if (shown) VISIBLE else GONE
            val on = ids.any { ctx.store[it]?.state == "on" }
            if (on != masterOn) sw.setOn(on)
            masterOn = on
        }

        // `entity-filter` support (for direct callers passing [filter]): evaluate `state_filter` with HA's
        // evaluateStateFilter ([EntityFilterConfig.meets]) or `conditions` aimed at each row's entity.
        val filterArr = filter?.optJSONArray("state_filter")
        val filterConditions = filter?.optJSONArray("conditions")?.takeIf { filterArr == null }
        val rowFilter: ((String, EntityState?) -> Boolean)? = when {
            filterArr != null -> { _, st -> st != null && (0 until filterArr.length()).any { EntityFilterConfig.meets(st, filterArr.opt(it)) } }
            filterConditions != null -> HashMap<String, List<dev.glassworks.engine.vitro.model.VisibilityCondition>>().let { aimed -> { id, st -> // each row's aimed once
                st != null && aimed.getOrPut(id) { EntityFilterConfig.conditionsFor(filterConditions, id) }.all { it.evaluate({ ctx.store[it] }) } } }
            else -> null
        }
        // Rows that a number may hide, this card's own filter's or an entity filter's around it, draw each one at once ([StateDraws]).
        val numbersWait = { rowFilter == null && externalFilterMask == null && StateDraws.mayWait(config) }
        val rowViews = ArrayList<View>()
        // One paint for every row this card draws as one view ([EntityRowView]).
        val rowPaint by lazy(LazyThreadSafetyMode.NONE) { EntityRowView.paint(ctx) }
        val badgeInset by lazy(LazyThreadSafetyMode.NONE) { SpecialRows.badgeIconInsetAu(rowPaint, ctx.dp) }
        // The rows (entity or special) that take the 8 px gap after another row.
        val gapRows = HashSet<View>()
        // The divider lines among them, which take the gap after anything that shows, a section heading included.
        val dividerRows = HashSet<View>()
        val rowVisible = ArrayList<Boolean>()
        // HA's `#states` is a flex column with an 8 px gap: between two rows that show, none around a hidden one.
        fun fixGaps() {
            var prevRow = false
            var prevAny = false
            for (i in 0 until col.childCount) {
                val child = col.getChildAt(i)
                if (child.visibility == GONE || child === headerView) continue
                val after = prevAny
                prevAny = true
                if (child in gapRows) {
                    col.cssMarginAbove(ctx, child, if (prevRow || (after && child in dividerRows)) 8f else 0f)
                    prevRow = true
                } else {
                    prevRow = false
                }
            }
        }
        fun refreshFilter() {
            if (building) return
            val mask = externalFilterMask
            if (mask != null) {
                for (i in rowViews.indices) {
                    val show = i < mask.size && mask[i]
                    rowVisible[i] = show
                    rowViews[i].visibility = if (show) VISIBLE else GONE
                }
            } else if (rowFilter != null) {
                rowViews.forEachIndexed { i, row -> row.visibility = if (rowVisible[i]) VISIBLE else GONE }
            }
            fixGaps()
            refreshMaster()
        }

        /**
         * hui-generic-entity-row renders `<hui-warning>` instead of the row while its entity doesn't exist: HA's warning
         * card (56 px, the row's width inside the card's 16 px sides) in the row's place, and the row again once the
         * entity is back. The warning sits in the column right after the row, built the first time it's needed; while
         * the row is still being built (not in the column yet) it's placed once it is. An entity-filter row isn't
         * shown at all without its entity (its filter hides it), so it never warns. True while the warning shows.
         */
        val rowWarnings = HashMap<View, View>()
        applyExternalFilterNow = {
            rowWarnings.values.forEach { it.visibility = GONE }
            refreshFilter()
        }
        fun rowNotFound(row: View, entityId: String, custom: Boolean = false): Boolean {
            if (rowFilter != null || externalFilterMask != null) return false
            val missing = entityId.isEmpty() || (ctx.store[entityId] == null && ctx.store.isMissing(entityId))
            var warning = rowWarnings[row]
            if (warning == null) {
                if (!missing) {
                    if (row.visibility == GONE) {
                        row.visibility = VISIBLE
                        fixGaps()
                    }
                    return false
                }
                val parent = row.parent as? ViewGroup
                if (parent == null) {
                    row.visibility = GONE
                    ctx.main.post { if (rowNotFound(row, entityId, custom)) row.visibility = GONE }
                    return true
                }
                warning = if (custom) SliderEntityRow.notFound(ctx, entityId) else entityNotFoundWarning(ctx)
                parent.addView(warning, parent.indexOfChild(row) + 1, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    leftMargin = ctx.px(16f); rightMargin = ctx.px(16f)
                })
                rowWarnings[row] = warning
                gapRows += warning
            }
            warning.visibility = if (missing) VISIBLE else GONE
            row.visibility = if (missing) GONE else VISIBLE
            fixGaps()
            return missing
        }

        val cardStateColor = EntityRowConfig.explicitStateColor(config.raw) ?: RowStateColor.STATE
        fun resolveRowTint(rowCfg: EntityRowConfig, s: EntityState?, control: EntityRowControls.Control?, mode: EntityRowSupport.RowMode, hasAttrAffix: Boolean): Int {
            return HaStateColor.badge(ctx, s, rowCfg.stateColor ?: if (rowCfg.isCustom) RowStateColor.UNSET else cardStateColor) {
                if (control != null && !mode.twoLines && !hasAttrAffix && !rowCfg.isCustom) controlRowTint(ctx, s) else rowBadgeTint(ctx, s)
            }
        }

        /** Renewing manager for nested `group.*` memberships (avoids dynamic [observe] CME and non-renewable drop). */
        fun nestedGroupWatcher(onUpdate: () -> Unit): (EntityState?) -> Unit {
            val active = AtomicBoolean(true); val posted = AtomicBoolean(false)
            val watched = LinkedHashSet<String>(); val handles = HashMap<String, () -> Unit>()
            val replay: () -> Unit = { if (active.get()) guarded("update") { onUpdate() } }
            fun sub(gid: String) {
                if (!active.get() || gid in handles) return
                handles[gid] = ctx.store.subscribe(gid) { _ ->
                    if (!active.get() || !posted.compareAndSet(false, true)) return@subscribe
                    ctx.main.post {
                        posted.set(false)
                        if (!active.get()) return@post
                        if (paused) { if (replay !in nestedStale) nestedStale += replay } else replay()
                    }
                }
            }
            renewing {
                active.set(true); watched.forEach(::sub)
                ({ active.set(false); nestedStale -= replay; handles.values.forEach { runCatching { it() } }; handles.clear() })
            }
            return { s ->
                val wanted = EntityRowSupport.nestedGroupIds(ctx.store, s)
                for (old in watched.toList()) if (old !in wanted) { watched -= old; handles.remove(old)?.let { runCatching { it() } } }
                for (gid in wanted) { if (watched.add(gid)) ctx.watchEntity(gid); sub(gid) } // no config names it: HA is asked now
            }
        }

        /**
         * A row with a toggle or its state at the end and nothing else ([EntityRowView]): one view, the toggle its only
         * child. It reads, taps and updates as [entityRow]'s row of views does.
         */
        fun flatEntityRow(rowCfg: EntityRowConfig, mode: EntityRowSupport.RowMode): View {
            val idx = rowViews.size
            val dynamicSwitch = mode.comesAndGoes
            val switchView = if (mode.switches) HaSwitchView(ctx, this@EntitiesCardView) else null
            val alignStart = EntityRowSupport.alignsStateStart(mode, rowCfg.entity)
            val row = EntityRowView(
                ctx, rowPaint, switchView, allowStateWithSwitch = dynamicSwitch, stateAlignStart = alignStart, badgeInsetAu = badgeInset,
            ).apply {
                isClickable = true
                applyHaRipple(this, 4f * ctx.dp, ctx.theme.dark)
            }
            rowViews += row
            rowVisible += (rowFilter == null)
            val tap = rowCfg.tapAction ?: ActionConfig("more-info")
            row.setGuardedClickListener { ctx.performAction(tap, rowCfg.entity) }
            row.bindHoldAction(ctx, rowCfg.holdAction ?: ActionConfig("none"), rowCfg.entity)
            row.bindDoubleTapAction(ctx, rowCfg.doubleTapAction, rowCfg.entity)
            val toggle = switchView?.let { RowToggle(ctx, rowCfg.entity, row, it) }
            ctx.followRow(row, rowPaint) { resolveRowTint(rowCfg, ctx.store[rowCfg.entity], null, mode, false) }
            val getState = { row.stateText }
            var rendering = false
            val setState = { t: CharSequence -> if (row.setState(t) && !rendering) row.commit() }
            val stopTickers = { TimestampText.show(row, getState, setState, null, "", ctx.now, { ctx.store[it] }, ctx.main) { _, _ -> null } }
            val stateTicker: (EntityState, Long) -> String? = { st, nowMs ->
                EntityRowSupport.rowStateDisplay(mode, rowCfg, st, nowMs, ctx.haConfig()).takeIf { it.tickMs != null }?.text
            }
            lateinit var bindState: (EntityState?) -> Unit
            val syncNested = if (mode == EntityRowSupport.RowMode.GROUP) nestedGroupWatcher { bindState(ctx.store[rowCfg.entity]) } else null
            bindState = { s ->
                if (rowFilter != null) {
                    rowVisible[idx] = rowFilter(rowCfg.entity, s)
                    refreshFilter()
                    if (!rowVisible[idx]) {
                        stopTickers()
                        syncNested?.invoke(null)
                    }
                }
                if ((rowFilter == null || rowVisible[idx]) && !rowNotFound(row, rowCfg.entity)) {
                    syncNested?.invoke(s)
                    val picUrl = EntityRowSupport.rowPictureUrl(rowCfg, s)
                    row.setPicture(picUrl, rowCfg.entity)
                    // Set with a picture too: it shows when the picture doesn't (an SVG, a failed load; EntityRowView.drawIcon).
                    row.setIcon(MdiIcons.resolveIconName(rowCfg.icon, s), resolveRowTint(rowCfg, s, null, mode, false))
                    val setsBefore = row.textSets
                    rendering = true
                    try {
                        row.spokenName = s?.displayName ?: rowCfg.entity
                        row.setName(rowCfg.nameFor(s) ?: s?.displayName ?: rowCfg.entity)
                        val showSwitch = EntityRowSupport.showsSwitch(ctx.store, mode, s)
                        if (toggle?.bind(s, showSwitch, row.accessibleName) == true) row.endChanged()
                        if (showSwitch && toggle != null) {
                            if (dynamicSwitch) stopTickers()
                        } else {
                            val disp = EntityRowSupport.rowStateDisplay(mode, rowCfg, s, ctx.now(), ctx.haConfig())
                            TimestampText.show(row, getState, setState, s, disp.text, ctx.now, { ctx.store[it] }, ctx.main, stateTicker)
                        }
                    } finally {
                        rendering = false
                    }
                    if (row.textSets != setsBefore) row.commit()
                } else if (rowFilter == null) {
                    stopTickers()
                    syncNested?.invoke(null)
                }
            }
            observe(rowCfg.entity, numbersWait, bindState)
            gapRows += row
            return row
        }

        fun weatherRow(rowCfg: EntityRowConfig): View {
            val idx = rowViews.size; val row = WeatherRow(ctx, rowCfg)
            rowViews += row; rowVisible += (rowFilter == null); gapRows += row
            observe(rowCfg.entity, numbersWait) { s ->
                if (rowFilter != null) { rowVisible[idx] = rowFilter(rowCfg.entity, s); refreshFilter() }
                if (rowVisible[idx] && !rowNotFound(row, rowCfg.entity)) row.bind(s)
            }
            return row
        }

        fun entityRow(rowCfg: EntityRowConfig): View {
            if (rowCfg.rowType == "entity" && rowCfg.entity.startsWith("weather.")) return weatherRow(rowCfg)
            val mode = EntityRowSupport.rowMode(rowCfg)
            val hasSecondary = EntityRowSupport.hasSecondaryLine(rowCfg)
            val hasDomainControl = EntityRowControls.hasControl(rowCfg)
            val isCover = rowCfg.rowType == "entity" && rowCfg.entity.startsWith("cover.")
            val hasAttrAffix = EntityRowSupport.hasAttributeAffix(rowCfg)
            // A fan's row can have a speed slider, and what it supports can change while the card is open.
            val isFan = mode == EntityRowSupport.RowMode.FAN
            // An attribute that's an address as the row is made: a view of its own for its underline. One that becomes one later stays plain text.
            val linkOf = rowCfg.attribute?.takeIf { mode == EntityRowSupport.RowMode.ATTRIBUTE && rowCfg.timeFormat == null }
                ?.takeIf { AttributeValues.isLink(ctx.store[rowCfg.entity]?.attributes?.get(it)) }
            if (EntityRowView.enabled && linkOf == null && !isFan && !isCover && !hasSecondary && !hasDomainControl && !mode.twoLines && !hasAttrAffix) {
                return flatEntityRow(rowCfg, mode)
            }
            val idx = rowViews.size
            val row = EntityRowLayout(ctx.context, ctx.span(0f, 8f), ctx.pageCssPx(PageSize.M), badgeInset).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ctx.px(40f)
                setPadding(ctx.span(0f, 16f), 0, ctx.span(0f, 16f), 0)
                isClickable = true
                applyHaRipple(this, 4f * ctx.dp, ctx.theme.dark)
            }
            val iconView = MdiIconView(ctx.context)
            val nameView = cutTextView(ctx, ctx.pageSize(PageSize.M), ctx.cardInk, Inter.REGULAR).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            var spokenName = rowCfg.entity
            val control = when {
                mode == EntityRowSupport.RowMode.EVENT -> EntityRowSupport.buildEventControl(ctx, rowCfg)
                mode.twoLines -> ClimateRowState.build(ctx, humidifier = mode == EntityRowSupport.RowMode.HUMIDIFIER)
                hasAttrAffix -> EntityRowSupport.buildAttributeControl(ctx, rowCfg)
                hasDomainControl -> EntityRowControls.build(ctx, rowCfg, { nameView.text.toString().ifEmpty { spokenName } }, { row.contentWidth })
                else -> null
            }
            val hasSwitch = control == null && mode.switches
            val dynamicSwitch = control == null && mode.comesAndGoes
            val switchView = if (hasSwitch) HaSwitchView(ctx, this@EntitiesCardView) else null
            val alignStart = EntityRowSupport.alignsStateStart(mode, rowCfg.entity)
            val valueView = if (control == null && !isCover && (!hasSwitch || dynamicSwitch)) EntityRowSupport.buildRowValueView(ctx, alignStart, link = linkOf != null) else null
            // The row, with the line a control has under it: what the card shows, hides and spaces.
            val shell = control?.below?.let { RowWithLine(row, it) } ?: row
            rowViews += shell
            rowVisible += (rowFilter == null)
            val secondaryView = if (control?.hideName != true && (hasSecondary || control?.secondary != null)) {
                cutTextView(ctx, ctx.pageSize(PageSize.M), ctx.secondaryInk, Inter.REGULAR).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            } else null
            val secSpec = rowCfg.secondaryInfoSpec ?: rowCfg.secondaryInfo
            val secondaryTicker: ((EntityState, Long) -> String?) = { st, nowMs ->
                EntityRowSupport.secondaryDisplay(st, secSpec, nowMs, ctx.haConfig(), nameView.text.toString(), rowCfg.timeFormat)
                    ?.takeIf { it.tickMs != null }?.text
            }
            val stateTicker: ((EntityState, Long) -> String?) = { st, nowMs ->
                EntityRowSupport.rowStateDisplay(mode, rowCfg, st, nowMs, ctx.haConfig()).takeIf { it.tickMs != null }?.text
            }
            row.controlHeightDp = if (isCover) ({ 48f }) else control?.rowHeightDp
            val fan = if (isFan) FanRow(ctx, rowCfg.entity, { spokenName }, { row.contentWidth }) else null
            row.clipsEnd = control?.clipsRowEnd == true || isFan
            if (control?.spills == true) row.clipChildren = false
            val badge = control?.badge != false
            if (!badge) iconView.visibility = GONE

            row.addView(iconView, LinearLayout.LayoutParams(ctx.span(24f, 48f), ctx.span(24f, 48f)).apply {
                marginStart = ctx.span(16f, 24f); marginEnd = ctx.span(48f, if (control?.hideName == true) 56f else 72f)
            })
            if (control?.hideName == true) {
                row.addView(control.view, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            } else if (secondaryView != null) {
                val labels = TwoLineLabels(ctx, nameView, secondaryView, ctx.span(0f, 8f))
                row.addView(labels, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ctx.span(0f, 8f) })
                row.labels = labels
            } else {
                row.addView(nameView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ctx.span(0f, 8f) })
                row.name = nameView
            }
            val nameBox = row.getChildAt(1)
            val cover = if (isCover) CoverRowButtons(ctx, rowCfg.entity, row, nameView.paint.measureText(" ")) else null
            when {
                control != null -> if (!control.hideName) {
                    row.addView(control.view, (control.view.layoutParams as? LinearLayout.LayoutParams)
                        ?: LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    if (mode.twoLines) row.wrapEnd = control.view
                }
                cover == null -> {
                    switchView?.let { row.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
                    valueView?.let { row.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)); row.value = it; row.wrapEnd = it }
                    fan?.let { row.addView(it.view, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
                }
            }

            if (control?.alone == true) {
                row.takesNoTap()
            } else {
                val tap = rowCfg.tapAction ?: ActionConfig("more-info")
                row.setGuardedClickListener { ctx.performAction(tap, rowCfg.entity) }
                row.bindHoldAction(ctx, rowCfg.holdAction ?: ActionConfig("none"), rowCfg.entity)
                row.bindDoubleTapAction(ctx, rowCfg.doubleTapAction, rowCfg.entity)
            }
            val toggle = switchView?.let { RowToggle(ctx, rowCfg.entity, row, it) }

            val stopTickers = {
                secondaryView?.let { ctx.showRelativeOr(it, null, "", secondaryTicker) }
                valueView?.let { ctx.showRelativeOr(it, null, "", stateTicker) }
                if (mode.twoLines || hasAttrAffix || rowCfg.isCustom) control?.update?.invoke(null)
            }

            ctx.followRow(row, nameView, valueView, secondaryView, iconView) {
                resolveRowTint(rowCfg, ctx.store[rowCfg.entity], control, mode, hasAttrAffix)
            }
            fun renderRow(s: EntityState?) {
                col.contentChanged(shell)
                // The icon is set with a picture too; the row shows it while no picture is loading or shown (setPicture).
                iconView.setIcon(MdiIcons.resolveIconName(rowCfg.icon, s), resolveRowTint(rowCfg, s, control, mode, hasAttrAffix))
                if (badge) {
                    val picUrl = EntityRowSupport.rowPictureUrl(rowCfg, s)
                    if (picUrl == null) iconView.visibility = VISIBLE
                    row.setPicture(ctx, picUrl, rowCfg.entity)
                }
                control?.empty?.let { row.empty = it(s) }
                row.bindName(nameView, rowCfg.nameFor(s) ?: s?.displayName ?: rowCfg.entity)
                spokenName = nameView.text.toString().ifEmpty { s?.displayName ?: rowCfg.entity }
                // A row that doesn't show its name still says it: it's a control of its own.
                if (control != null) row.contentDescription = spokenName.takeIf { control.hidesName(s) && !control.alone }
                if (control != null && !control.hideName) row.hideName(control.hidesName(s), nameBox, control.view)
                if (secondaryView != null && control?.secondary != null) {
                    (control.view as? ReadsMore)?.let { more -> ctx.showRelativeOr(secondaryView, s, control.secondary.invoke(s), more.secondLineTicker) } ?: run { secondaryView.text = control.secondary.invoke(s) }
                }
                else if (secondaryView != null) {
                    val disp = EntityRowSupport.secondaryDisplay(s, secSpec, ctx.now(), ctx.haConfig(), nameView.text.toString(), rowCfg.timeFormat)
                    ctx.showRelativeOr(secondaryView, s, disp?.text.orEmpty(), secondaryTicker)
                }
                when {
                    control != null -> control.update(s)
                    cover != null -> cover.update(s)
                    else -> {
                        val showSwitch = EntityRowSupport.showsSwitch(ctx.store, mode, s)
                        toggle?.bind(s, showSwitch, spokenName)
                        valueView?.visibility = if (showSwitch) GONE else VISIBLE
                        if (showSwitch && toggle != null) {
                            valueView?.let { ctx.showRelativeOr(it, null, "", stateTicker) }
                        } else if (valueView != null) {
                            val disp = EntityRowSupport.rowStateDisplay(mode, rowCfg, s, ctx.now(), ctx.haConfig())
                            ctx.showRelativeOr(valueView, s, disp.text, stateTicker)
                            linkOf?.let { AttributeLink.style(valueView, s?.attributes?.get(it), ctx.theme, ctx.cardInk) }
                        }
                        if (fan?.bind(s) == true) valueView?.visibility = GONE
                    }
                }
            }

            lateinit var onEntity: (EntityState?) -> Unit
            val syncNested = if (mode == EntityRowSupport.RowMode.GROUP) nestedGroupWatcher { onEntity(ctx.store[rowCfg.entity]) } else null
            onEntity = { s ->
                if (rowFilter != null) {
                    rowVisible[idx] = rowFilter(rowCfg.entity, s)
                    refreshFilter()
                    if (!rowVisible[idx]) {
                        stopTickers()
                        syncNested?.invoke(null)
                    }
                }
                if ((rowFilter == null || rowVisible[idx]) && !rowNotFound(shell, rowCfg.entity, rowCfg.isCustom)) {
                    syncNested?.invoke(s)
                    row.updateContent { renderRow(s) }
                } else if (rowFilter == null) {
                    stopTickers()
                    syncNested?.invoke(null)
                }
            }
            observe(rowCfg.entity, numbersWait, onEntity)
            (control?.view as? ReadsMore)?.reads?.forEach { id -> observe(id, numbersWait) { ctx.store[rowCfg.entity].let { s -> if (s != null && (rowFilter == null || rowVisible[idx])) row.updateContent { renderRow(s) } } } }
            gapRows += shell
            return shell
        }

        /** A special row ([SpecialRows]), or a conditional row around one (or around an entity row). */
        fun specialRow(rowCfg: EntityRowConfig): View? {
            rowCfg.card()?.let { card -> return cardBuilder?.let { CardRow(ctx, it(card)) } }
            if (rowCfg.rowType != "conditional") return SpecialRows.build(ctx, rowCfg) { id, cb -> observe(id, cb) }
            val inner = rowCfg.inner ?: return null
            val built = when {
                inner.isEntity -> entityRow(inner)
                inner.rowType == "conditional" || inner.rowType in EntityRowConfig.CARD_ROWS -> specialRow(inner)
                inner.rowType == "divider" -> LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(dividerLine(ctx), LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
                        marginStart = ctx.px(16f); marginEnd = ctx.px(16f)
                    })
                }
                inner.rowType == "section" -> EntityRowSupport.buildSectionRow(ctx, inner.name, isFirstWithoutHeader = false)
                else -> SpecialRows.build(ctx, inner) { id, cb -> observe(id, cb) }
            } ?: return null
            gapRows -= built
            // hui-conditional-row: HA's visibility conditions, checked again as their entities change. A hidden inner
            // conditional leaves its outer one's holder shown at zero height, taking the gap, as HA's wrapper div does
            // (the card hides `row.parentElement`, the outer row): parity case entities-nested-conditional.
            // In the card's column it is as tall as its row, unrounded when that is ([FractionalColumn]).
            val holder = ConditionalRowHolder(ctx, built, rowCfg.conditions, ::fixGaps)
            val refs = LinkedHashSet<String>()
            rowCfg.conditions.forEach { it.referencedEntities(refs) }
            refs.forEach { id -> observe(id) { holder.update() } }
            if (rowCfg.conditions.any { it.dependsOnTime() || it.dependsOnUser() }) {
                // One timer for the card's timed rows, while it's attached ([timedTick]).
                if (timedRows.isEmpty()) {
                    renewing {
                        ctx.main.post(timedTick)
                        ({ ctx.main.removeCallbacks(timedTick) })
                    }
                }
                timedRows += holder::update
            }
            holder.update()
            return holder
        }

        var prevWasDivider = false
        var prevWasRow = false
        for (rowCfg in rows) {
            if (rowCfg.rowType == "divider") {
                // hui-divider-row is a 1 px line and nothing else: what keeps it from its neighbours is the card's
                // 8 px row gap, so it takes the gap as a row does, and none at the card's top or bottom (parity case
                // s-row-divider-base, #1056).
                // Its 1 px is 1.5 device px at 1.5: Gecko draws it over the 2 px its edges snap to, and the rows under
                // it start half a px lower (the device run's `entities`, a px high at every width as a whole 1 px line).
                val line = dividerLine(ctx)
                col.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
                    marginStart = ctx.px(16f); marginEnd = ctx.px(16f)
                    if (col.childCount > (if (headerView?.parent === col) 1 else 0)) topMargin = ctx.px(8f)
                })
                col.exactHeight(line) { ctx.dp }
                gapRows += line
                dividerRows += line
                prevWasDivider = true
                prevWasRow = true
                continue
            }
            if (rowCfg.rowType == "section") {
                val firstNoHeader = headerView == null && parts.header == null && col.childCount == 0
                val sec = EntityRowSupport.buildSectionRow(ctx, rowCfg.name, firstNoHeader)
                val gapAbove = prevWasRow
                prevWasDivider = false
                prevWasRow = true
                gapRows += sec
                col.addView(sec, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (gapAbove) topMargin = ctx.px(8f) })
                continue
            }
            if (!rowCfg.isEntity) {
                val built = specialRow(rowCfg) ?: continue
                prevWasDivider = false
                val gapAbove = prevWasRow
                prevWasRow = true
                gapRows += built
                if (rowCfg.inner?.rowType == "divider") dividerRows += built
                col.addView(built, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (gapAbove) topMargin = ctx.px(8f) })
                continue
            }
            prevWasDivider = false
            val gapAbove = prevWasRow
            prevWasRow = true
            col.addView(entityRow(rowCfg), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (gapAbove) topMargin = ctx.px(8f) })
            if (rowCfg.countsForHeaderToggle()) {
                val idx = rowViews.lastIndex
                toggleRows += rowCfg.entity to { rowVisible[idx] }
            }
        }
        // A button row or a card names its entity too, and is never filtered out.
        rows.filter { !it.isEntity && it.countsForHeaderToggle() }.forEach { toggleRows += it.entity to { true } }
        // Every toggle entity keeps the header switch current, a button row's included (its own row doesn't).
        if (masterSwitch != null) toggleRows.map { it.first }.distinct().forEach { id -> observe(id) { refreshMaster() } }
        building = false
        refreshFilter()
        // HA's `header` and `footer` around the column ([EntitiesHeaderFooter]).
        val (card, height) = parts.around(scroll ?: col)
        addView(card, LayoutParams(MATCH_PARENT, if (scroll != null) MATCH_PARENT else height))
    }

    private companion object {
        /** The header toggle counts and switches HA's DOMAINS_TOGGLE ([ActionConfig.DOMAINS_TOGGLE]). */
        fun EntityRowConfig.countsForHeaderToggle(): Boolean =
            (isEntity || rowType == "button" || rowType in EntityRowConfig.CARD_ROWS) && entity.substringBefore('.') in ActionConfig.DOMAINS_TOGGLE

        fun dividerLine(ctx: VitroCardContext): View = View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }
    }
}
