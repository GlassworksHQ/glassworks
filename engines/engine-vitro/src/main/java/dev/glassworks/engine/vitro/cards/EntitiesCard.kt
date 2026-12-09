/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONArray
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.RowStateColor
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.LocalRelayout
import dev.glassworks.engine.vitro.ui.entityNotFoundWarning
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.showTimestampOr
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.ui.Inter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser

/**
 * Native HA `entities` card with live rows and interactive switches, matching `hui-entities-card`: no dividers
 * between rows, but `divider` and `section` special rows, `secondary_info` under the name and inline
 * open / stop / close buttons on cover rows. [filter]: the `entity-filter` card this one is the inner card of, whose
 * `state_filter` or `conditions` hide the rows that don't pass; null for an entities card of its own, which HA never
 * filters (its own `state_filter` or `conditions` are keys HA doesn't read).
 */
class EntitiesCardView(ctx: VitroCardContext, config: CardConfig, private val filter: JSONObject? = null) : CardSurface(ctx) {
    /** The rows whose conditions read the clock or the user: checked each second, and at once as the card resumes. */
    private val timedRows = ArrayList<() -> Unit>()
    /** Nested group membership refreshes deferred while [paused]. */
    private val nestedStale = ArrayList<() -> Unit>()
    internal val nestedStaleCount: Int get() = nestedStale.size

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

    private fun build(config: CardConfig) {
        // hui-entities-card: a 20 / 16 / 24 header (24 px title) whose content is pulled up 8 px, then 40 px rows
        // 8 px apart in a `0 16px 16px` box (16 px all round without a header). `#states` stacks them at their
        // unrounded heights ([FractionalColumn]): the header's 64.8 px, a divider's 1 px, a two-line row's 44.8 and an
        // icon row's 40.17 put everything under them a fraction of a device px lower, which Gecko snaps where it falls.
        val col = FractionalColumn(ctx.context).apply {
            setPadding(0, 0, 0, ctx.px(16f))
        }
        val title = config.title
        // `icon`: an `ha-icon` before the title in the `.card-header`, which shows with it alone too: the `.name` has a
        // line box with a title or an icon (hui-entities-card.ts:215-239, frontend 20261125.1).
        val headerIcon = config.icon
        val nameLine = title != null || headerIcon != null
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
        val explicitToggle = if (config.raw.has("show_header_toggle") && !config.raw.isNull("show_header_toggle")) {
            config.raw.optBoolean("show_header_toggle", false)
        } else {
            null
        }
        val titleKey = config.raw.has("title")
        val toggleConfigured = explicitToggle ?: titleKey
        val masterSwitch: HaSwitchView? =
            if (toggleConfigured && rows.any { it.countsForHeaderToggle() }) HaSwitchView(ctx) else null
        fun shownToggleIds(): List<String> = toggleRows.filter { it.second() }.map { it.first }
        fun headerToggleIds(): List<String> = shownToggleIds().filter { ctx.store[it] != null }.distinct()
        fun headerToggleOn(): Boolean = explicitToggle ?: (titleKey && shownToggleIds().size >= 2)
        // The `.card-header` shows with a title, or with the header toggle on: an empty `.name` then, as tall as the
        // toggle (parity case s-entities-title-empty, #1044).
        if (nameLine || toggleConfigured) {
            val header = object : LinearLayout(ctx.context) {
                // The header toggle's touch target, a little larger than it ([SwitchTouchTarget]).
                private val switchTarget = SwitchTouchTarget()

                override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean =
                    switchTarget.dispatch(this, ev) ?: super.dispatchTouchEvent(ev)
            }.apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(16f))
                // Rounded, not truncated: at 2x a truncated 64.8 px puts every row half a pixel high (entities-select).
                // Without a title or an icon the `.name` is empty, with no line box: the header is its toggle's height.
                if (nameLine) {
                    minimumHeight = ((20f + 28.8f + 16f) * ctx.dp).roundToInt()
                    // GeckoView centers the title and the toggle in the whole 28.8 px line box (43.2 device px at 1.5)
                    // and snaps them after: a 30 px toggle lands at 6.6 -> 7 px in. Centered in 43 px, LinearLayout
                    // floors 6.5 to 6, a pixel high. The line box's ceiling (44) centers them where Gecko does; the
                    // bottom padding gives the pixel back, so the header keeps its height.
                    val line = ceil(28.8f * ctx.dp).toInt()
                    setPadding(paddingLeft, paddingTop, paddingRight, (minimumHeight - paddingTop - line).coerceAtLeast(0))
                }
            }
            // `.card-header .name`: `white-space: nowrap; overflow: hidden; text-overflow: ellipsis`
            // (hui-entities-card.ts:288-294, frontend 20261125.1), in ha-card's `::slotted(.card-header)` type with its
            // `letter-spacing: -0.012em` (ha-card.ts:39-51; `font: inherit` keeps the spacing). Cut where GeckoView
            // cuts it ([GeckoCutText]): "Living…" at 150 px, where the title without its spacing, 2.5 px wider, kept "Livin…".
            if (headerIcon != null) {
                // `.icon { padding: 0px 18px 0px 8px }` around the 24 px `ha-icon`, in the title's color
                // (`fill: currentcolor`), centered on the line (`vertical-align: middle`).
                header.addView(MdiIconView(ctx.context).apply { setIcon(headerIcon, ctx.theme.primaryTextColor) },
                    LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply { marginStart = ctx.px(8f); marginEnd = ctx.px(18f) })
            }
            header.addView(cutTextView(ctx, 24f, ctx.theme.primaryTextColor, Inter.REGULAR).apply {
                text = if (headerIcon != null && title != null) " $title" else title.orEmpty() // `${headerIcon} ${title}`
                (this as? GeckoCutText)?.afterInline = headerIcon != null // the icon shares the title's line box
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setCssLetterSpacing(-0.012f)
            }, LinearLayout.LayoutParams(0, if (title != null) WRAP_CONTENT else 0, 1f))
            if (masterSwitch != null) {
                masterSwitch.isClickable = true
                masterSwitch.contentDescription = "Toggle entities"
                masterSwitch.setGuardedClickListener {
                    val ids = headerToggleIds()
                    if (ids.isEmpty()) return@setGuardedClickListener
                    val turnOn = !masterSwitch.isOn
                    masterSwitch.setOn(turnOn)
                    ctx.callService("homeassistant", if (turnOn) "turn_on" else "turn_off", JSONObject().put("entity_id", JSONArray(ids)), null)
                }
                // `.card-header` is a space-between flex row of the `.name` and `hui-entities-toggle` (a flex box of the
                // 38 px `ha-switch`), with no gap or margin between them (hui-entities-card.ts and
                // hui-entities-toggle.ts styles, 20261125.1): a long title is cut right at the toggle.
                header.addView(masterSwitch, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            col.addView(header)
            // With a title the header is 20 px, the title's 28.8 px line and 16 px: 97.2 device px at 1.5, which put
            // every row a fifth of a px lower than the whole 97 (the device run's `entities` at every width).
            if (nameLine) col.exactHeight(header) { (20f + 28.8f + 16f) * ctx.dp }
            headerView = header
        } else {
            col.setPadding(0, ctx.px(16f), 0, ctx.px(16f))
        }
        // While the rows are built, each one's first render would refresh the header switch and the filter again for
        // every row before it: they run once, when the card is complete.
        var building = true
        fun refreshMaster() {
            if (building) return
            if (!nameLine) headerView?.let { header ->
                val on = headerToggleOn()
                header.visibility = if (on) VISIBLE else GONE
                col.setPadding(0, if (on) 0 else ctx.px(16f), 0, ctx.px(16f))
            }
            val sw = masterSwitch ?: return
            val ids = headerToggleIds()
            val shown = headerToggleOn() && ids.isNotEmpty()
            sw.visibility = if (shown) VISIBLE else GONE
            sw.setOn(ids.any { ctx.store[it]?.state == "on" })
        }

        // `entity-filter` support: when `state_filter` is present, rows whose state isn't listed are hidden; with
        // `conditions`, rows whose entity doesn't meet them, each entity-less condition aimed at the row's entity
        // (HA's `addEntityToCondition` and `checkConditionsMet`).
        val filterArr = filter?.optJSONArray("state_filter")
        val stateFilter: Set<String>? = filterArr?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                when (val item = arr.opt(i)) {
                    is JSONObject -> item.optString("value", "").ifEmpty { null }
                    null -> null
                    else -> item.toString()
                }
            }.toSet()
        }
        val filterConditions = filter?.optJSONArray("conditions")?.takeIf { stateFilter == null }
        val rowFilter: ((String, EntityState?) -> Boolean)? = when {
            stateFilter != null -> { _, st -> st != null && st.state in stateFilter }
            filterConditions != null -> HashMap<String, List<dev.glassworks.engine.vitro.model.VisibilityCondition>>().let { aimed -> { id, st -> // each row's aimed once
                st != null && aimed.getOrPut(id) { EntityFilterConfig.conditionsFor(filterConditions, id) }.all { it.evaluate({ ctx.store[it] }) } } }
            else -> null
        }
        val rowViews = ArrayList<View>()
        // One paint for every row this card draws as one view ([EntityRowView]).
        val rowPaint by lazy(LazyThreadSafetyMode.NONE) { EntityRowView.paint(ctx) }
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
                    val lp = child.layoutParams as LinearLayout.LayoutParams
                    val want = if (prevRow || (after && child in dividerRows)) ctx.px(8f) else 0
                    if (lp.topMargin != want) { lp.topMargin = want; child.layoutParams = lp }
                    prevRow = true
                } else {
                    prevRow = false
                }
            }
        }
        fun refreshFilter() {
            if (building) return
            if (rowFilter != null) rowViews.forEachIndexed { i, row -> row.visibility = if (rowVisible[i]) VISIBLE else GONE }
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
        fun rowNotFound(row: View, entityId: String): Boolean {
            val missing = rowFilter == null && (entityId.isEmpty() || (ctx.store[entityId] == null && ctx.store.isMissing(entityId)))
            var warning = rowWarnings[row]
            if (warning == null) {
                if (!missing) {
                    if (row.visibility == GONE && rowFilter == null) {
                        row.visibility = VISIBLE
                        fixGaps()
                    }
                    return false
                }
                val parent = row.parent as? ViewGroup
                if (parent == null) {
                    row.visibility = GONE
                    ctx.main.post { if (rowNotFound(row, entityId)) row.visibility = GONE }
                    return true
                }
                warning = entityNotFoundWarning(ctx)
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
            val colored = when (rowCfg.stateColor ?: cardStateColor) {
                RowStateColor.STATE -> true
                RowStateColor.NONE -> false
                RowStateColor.UNSET -> s?.domain == "light"
            }
            if (!colored) return if (s?.state == "unavailable") HaStateColor.of(ctx, s) ?: ctx.theme.stateIconColor else ctx.theme.stateIconColor
            return if (control != null && mode != EntityRowSupport.RowMode.EVENT && !hasAttrAffix) controlRowTint(ctx, s) else rowBadgeTint(ctx, s)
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
                for (gid in wanted) { watched += gid; sub(gid) }
            }
        }

        /**
         * A row with a toggle or its state at the end and nothing else ([EntityRowView]): one view, the toggle its only
         * child. It reads, taps and updates as [entityRow]'s row of views does.
         */
        fun flatEntityRow(rowCfg: EntityRowConfig, mode: EntityRowSupport.RowMode): View {
            val idx = rowViews.size
            val hasSwitch = mode == EntityRowSupport.RowMode.STATIC_TOGGLE || mode == EntityRowSupport.RowMode.DYNAMIC_TOGGLE || mode == EntityRowSupport.RowMode.GROUP
            val dynamicSwitch = mode == EntityRowSupport.RowMode.DYNAMIC_TOGGLE || mode == EntityRowSupport.RowMode.GROUP
            val switchView = if (hasSwitch) HaSwitchView(ctx) else null
            val alignStart = EntityRowSupport.alignsStateStart(mode, rowCfg.entity)
            val row = EntityRowView(ctx, rowPaint, switchView, allowStateWithSwitch = dynamicSwitch, stateAlignStart = alignStart).apply {
                isClickable = true
                applyHaRipple(this, 4f * ctx.dp, ctx.theme.dark)
            }
            rowViews += row
            rowVisible += (rowFilter == null)
            val tap = rowCfg.tapAction ?: ActionConfig("more-info")
            row.setGuardedClickListener { ctx.performAction(tap, rowCfg.entity) }
            row.bindHoldAction(ctx, rowCfg.holdAction ?: ActionConfig("more-info"), rowCfg.entity)
            row.bindDoubleTapAction(ctx, rowCfg.doubleTapAction, rowCfg.entity)
            switchView?.apply {
                isClickable = true
                setGuardedClickListener { EntityRowSupport.toggleRowEntity(ctx, rowCfg.entity, ctx.store[rowCfg.entity]) }
            }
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
                    row.setPicture(picUrl, EntityRowSupport.isSquareBadge(rowCfg.entity))
                    if (picUrl == null) {
                        row.setIcon(MdiIcons.resolveIconName(rowCfg.icon, s), resolveRowTint(rowCfg, s, null, mode, false))
                    }
                    val setsBefore = row.textSets
                    rendering = true
                    try {
                        row.spokenName = s?.displayName ?: rowCfg.entity
                        row.setName(rowCfg.nameFor(s) ?: s?.displayName ?: rowCfg.entity)
                        val showSwitch = when (mode) {
                            EntityRowSupport.RowMode.STATIC_TOGGLE -> true
                            EntityRowSupport.RowMode.DYNAMIC_TOGGLE -> EntityRowSupport.isToggleStateShown(s)
                            EntityRowSupport.RowMode.GROUP -> EntityRowSupport.groupCanToggle(ctx.store, s)
                            else -> false
                        }
                        if (dynamicSwitch) row.setSwitchVisible(showSwitch)
                        if (showSwitch && switchView != null) {
                            switchView.contentDescription = "Toggle ${row.accessibleName}"
                            switchView.setOn(EntityRowSupport.isToggleChecked(s))
                            switchView.isEnabled = s?.state != "unavailable"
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
            observe(rowCfg.entity, bindState)
            gapRows += row
            return row
        }

        fun entityRow(rowCfg: EntityRowConfig): View {
            val mode = EntityRowSupport.rowMode(rowCfg)
            val hasSecondary = EntityRowSupport.hasSecondaryLine(rowCfg)
            val hasDomainControl = rowCfg.rowType == "entity" && EntityRowControls.hasControl(rowCfg.entity)
            val isCover = rowCfg.rowType == "entity" && rowCfg.entity.startsWith("cover.")
            val hasAttrAffix = EntityRowSupport.hasAttributeAffix(rowCfg)
            if (EntityRowView.enabled && !isCover && !hasSecondary && !hasDomainControl && mode != EntityRowSupport.RowMode.EVENT && !hasAttrAffix) {
                return flatEntityRow(rowCfg, mode)
            }
            val idx = rowViews.size
            val row = EntityRowLayout(ctx.context, ctx.px(8f), ctx.theme.fontScale).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ctx.px(40f)
                setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
                isClickable = true
                applyHaRipple(this, 4f * ctx.dp, ctx.theme.dark)
            }
            rowViews += row
            rowVisible += (rowFilter == null)
            val iconView = MdiIconView(ctx.context)
            val nameView = cutTextView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            var spokenName = rowCfg.entity
            val control = when {
                mode == EntityRowSupport.RowMode.EVENT -> EntityRowSupport.buildEventControl(ctx, rowCfg)
                hasAttrAffix -> EntityRowSupport.buildAttributeControl(ctx, rowCfg)
                hasDomainControl -> EntityRowControls.build(ctx, rowCfg, { nameView.text.toString().ifEmpty { spokenName } }, { row.contentWidth })
                else -> null
            }
            val hasSwitch = control == null && (mode == EntityRowSupport.RowMode.STATIC_TOGGLE || mode == EntityRowSupport.RowMode.DYNAMIC_TOGGLE || mode == EntityRowSupport.RowMode.GROUP)
            val dynamicSwitch = control == null && (mode == EntityRowSupport.RowMode.DYNAMIC_TOGGLE || mode == EntityRowSupport.RowMode.GROUP)
            val switchView = if (hasSwitch) HaSwitchView(ctx) else null
            val alignStart = EntityRowSupport.alignsStateStart(mode, rowCfg.entity)
            val valueView = if (control == null && !isCover && (!hasSwitch || dynamicSwitch)) EntityRowSupport.buildRowValueView(ctx, alignStart) else null
            val secondaryView = if (control?.hideName != true && hasSecondary) {
                textView(ctx, 14f, ctx.theme.secondaryTextColor).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            } else null
            val secSpec = rowCfg.secondaryInfoSpec ?: rowCfg.secondaryInfo
            val secondaryTicker: ((EntityState, Long) -> String?) = { st, nowMs ->
                EntityRowSupport.secondaryDisplay(st, secSpec, nowMs, ctx.haConfig(), nameView.text.toString(), rowCfg.timeFormat)
                    ?.takeIf { it.tickMs != null }?.text
            }
            val stateTicker: ((EntityState, Long) -> String?) = { st, nowMs ->
                EntityRowSupport.rowStateDisplay(mode, rowCfg, st, nowMs, ctx.haConfig()).takeIf { it.tickMs != null }?.text
            }
            control?.rowHeightDp?.let { row.minimumHeight = ctx.px(it) }
            row.clipsEnd = control?.clipsRowEnd == true

            row.addView(iconView, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply {
                marginStart = ctx.px(8f); marginEnd = ctx.px(if (control?.hideName == true) 8f else 24f)
            })
            if (control?.hideName == true) {
                row.addView(control.view, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            } else if (secondaryView != null) {
                val labels = TwoLineLabels(ctx, nameView, secondaryView, ctx.px(8f))
                row.addView(labels, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ctx.px(8f) })
                row.labels = labels
            } else {
                row.addView(nameView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ctx.px(8f) })
                row.name = nameView
            }
            when {
                control != null -> if (!control.hideName) {
                    row.addView(control.view, (control.view.layoutParams as? LinearLayout.LayoutParams)
                        ?: LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    if (mode == EntityRowSupport.RowMode.EVENT) row.wrapEnd = control.view
                }
                isCover -> COVER_BUTTONS.forEachIndexed { i, (iconName, service) ->
                    val btn = android.widget.FrameLayout(ctx.context).apply {
                        isClickable = true
                        contentDescription = service.substringBefore('_').replaceFirstChar { it.titlecase(Locale.ROOT) }
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT) }
                        applyHaRipple(this, 999f, ctx.theme.dark)
                        addView(MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) },
                            android.widget.FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                        setGuardedClickListener { ctx.callService("cover", service, JSONObject().put("entity_id", rowCfg.entity), null) }
                    }
                    row.addView(btn, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)).apply {
                        if (i > 0) marginStart = nameView.paint.measureText(" ").roundToInt()
                        if (i == COVER_BUTTONS.lastIndex) marginEnd = -ctx.px(8f)
                    })
                }
                else -> {
                    switchView?.let { row.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
                    valueView?.let { row.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)); row.value = it; row.wrapEnd = it }
                }
            }

            val tap = rowCfg.tapAction ?: ActionConfig("more-info")
            row.setGuardedClickListener { ctx.performAction(tap, rowCfg.entity) }
            row.bindHoldAction(ctx, rowCfg.holdAction ?: ActionConfig("more-info"), rowCfg.entity)
            row.bindDoubleTapAction(ctx, rowCfg.doubleTapAction, rowCfg.entity)
            switchView?.apply {
                isClickable = true
                setGuardedClickListener { EntityRowSupport.toggleRowEntity(ctx, rowCfg.entity, ctx.store[rowCfg.entity]) }
            }

            val stopTickers = {
                secondaryView?.let { ctx.showRelativeOr(it, null, "", secondaryTicker) }
                valueView?.let { ctx.showRelativeOr(it, null, "", stateTicker) }
                if (mode == EntityRowSupport.RowMode.EVENT || hasAttrAffix) control?.update?.invoke(null)
            }

            fun renderRow(s: EntityState?) {
                val picUrl = EntityRowSupport.rowPictureUrl(rowCfg, s)
                row.setPicture(ctx, picUrl, EntityRowSupport.isSquareBadge(rowCfg.entity))
                iconView.visibility = if (picUrl != null) INVISIBLE else VISIBLE
                if (picUrl == null) iconView.setIcon(MdiIcons.resolveIconName(rowCfg.icon, s), resolveRowTint(rowCfg, s, control, mode, hasAttrAffix))
                nameView.setTextIfChanged(rowCfg.nameFor(s) ?: s?.displayName ?: rowCfg.entity)
                spokenName = nameView.text.toString().ifEmpty { s?.displayName ?: rowCfg.entity }
                switchView?.contentDescription = "Toggle $spokenName"
                if (control?.hideName == true) row.contentDescription = spokenName
                if (secondaryView != null) {
                    val disp = EntityRowSupport.secondaryDisplay(s, secSpec, ctx.now(), ctx.haConfig(), nameView.text.toString(), rowCfg.timeFormat)
                    ctx.showRelativeOr(secondaryView, s, disp?.text.orEmpty(), secondaryTicker)
                }
                when {
                    control != null -> control.update(s)
                    isCover -> Unit
                    else -> {
                        val showSwitch = when (mode) {
                            EntityRowSupport.RowMode.STATIC_TOGGLE -> true
                            EntityRowSupport.RowMode.DYNAMIC_TOGGLE -> EntityRowSupport.isToggleStateShown(s)
                            EntityRowSupport.RowMode.GROUP -> EntityRowSupport.groupCanToggle(ctx.store, s)
                            else -> false
                        }
                        switchView?.visibility = if (showSwitch) VISIBLE else GONE
                        valueView?.visibility = if (showSwitch) GONE else VISIBLE
                        if (showSwitch && switchView != null) {
                            switchView.setOn(EntityRowSupport.isToggleChecked(s))
                            switchView.isEnabled = s?.state != "unavailable"
                            valueView?.let { ctx.showRelativeOr(it, null, "", stateTicker) }
                        } else if (valueView != null) {
                            valueView.tag = if (mode == EntityRowSupport.RowMode.PLAIN_STATE || mode == EntityRowSupport.RowMode.SIMPLE_ENTITY ||
                                mode == EntityRowSupport.RowMode.DYNAMIC_TOGGLE || mode == EntityRowSupport.RowMode.GROUP) s?.unit else null
                            val disp = EntityRowSupport.rowStateDisplay(mode, rowCfg, s, ctx.now(), ctx.haConfig())
                            ctx.showRelativeOr(valueView, s, disp.text, stateTicker)
                        }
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
                if ((rowFilter == null || rowVisible[idx]) && !rowNotFound(row, rowCfg.entity)) {
                    syncNested?.invoke(s)
                    row.updateContent { renderRow(s) }
                } else if (rowFilter == null) {
                    stopTickers()
                    syncNested?.invoke(null)
                }
            }
            observe(rowCfg.entity, onEntity)
            gapRows += row
            return row
        }

        /** A special row ([SpecialRows]), or a conditional row around one (or around an entity row). */
        fun specialRow(rowCfg: EntityRowConfig): View? {
            if (rowCfg.rowType != "conditional") return SpecialRows.build(ctx, rowCfg) { id, cb -> observe(id, cb) }
            val inner = rowCfg.inner ?: return null
            val built = when {
                inner.isEntity -> entityRow(inner)
                inner.rowType == "conditional" -> specialRow(inner)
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
            val holder = object : FrameLayout(ctx.context), FractionalHeight {
                override fun fractionalHeight(): Float {
                    val inner = built as? FractionalHeight
                    return if (inner != null && built.visibility != GONE) inner.fractionalHeight() else measuredHeight.toFloat()
                }

                override fun placeAt(exactTop: Float, top: Int) {
                    if (built.visibility != GONE) (built as? FractionalHeight)?.placeAt(exactTop, top + built.top)
                }
            }.apply { addView(built, LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
            val widthDp = (ctx.context.resources.displayMetrics.widthPixels / ctx.dp).toInt()
            val update = {
                val userId = ctx.haUser().optString("id", "").ifEmpty { null }
                val shown = rowCfg.conditions.all { VisibilityCondition.evaluateAt(it, ctx.now(), ctx.store::get, widthDp, userId, ctx.scope.viewColumns) }
                val want = if (shown) VISIBLE else GONE
                if (holder.visibility != want) {
                    holder.visibility = want
                    fixGaps()
                }
            }
            val refs = LinkedHashSet<String>()
            rowCfg.conditions.forEach { it.referencedEntities(refs) }
            refs.forEach { id -> observe(id) { update() } }
            if (rowCfg.conditions.any { it.dependsOnTime() || it.dependsOnUser() }) {
                // One timer for the card's timed rows, while it's attached ([timedTick]).
                if (timedRows.isEmpty()) {
                    renewing {
                        ctx.main.post(timedTick)
                        ({ ctx.main.removeCallbacks(timedTick) })
                    }
                }
                timedRows += update
            }
            update()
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
                    if (col.childCount > (if (headerView != null) 1 else 0)) topMargin = ctx.px(8f)
                })
                col.exactHeight(line) { ctx.dp }
                gapRows += line
                dividerRows += line
                prevWasDivider = true
                prevWasRow = true
                continue
            }
            if (rowCfg.rowType == "section") {
                val firstNoHeader = headerView == null && col.childCount == 0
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
        // A button row names its entity too, and is never filtered out.
        rows.filter { it.rowType == "button" && it.countsForHeaderToggle() }.forEach { toggleRows += it.entity to { true } }
        // Every toggle entity keeps the header switch current, a button row's included (its own row doesn't).
        if (masterSwitch != null) toggleRows.map { it.first }.distinct().forEach { id -> observe(id) { refreshMaster() } }
        building = false
        refreshFilter()
        // A `header` and `footer` of HA's own buttons ([SpecialRows.buttonsHeaderFooter]): above the title and below
        // `#states`, in an `ha-card` that's a column whose `#states` takes the height left (`flex: 1`), so a card
        // stretched taller keeps its footer at the bottom.
        val observeRow: (String, (EntityState?) -> Unit) -> Unit = { id, cb -> observe(id, cb) }
        val header = config.raw.optJSONObject("header")?.let { SpecialRows.buttonsHeaderFooter(ctx, it, footer = false, observeRow) }
        val footer = config.raw.optJSONObject("footer")?.let { SpecialRows.buttonsHeaderFooter(ctx, it, footer = true, observeRow) }
        if (header == null && footer == null) {
            addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        val card = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        header?.let { card.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        card.addView(col, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        // `.footer { margin-top: -16px }`: its divider's 16 px margin stands in for `#states`' bottom padding.
        footer?.let { card.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -ctx.px(16f) }) }
        addView(card, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private companion object {
        /**
         * state-badge's icon color on a row with a control: `--state-unavailable-color` when unavailable, else HA's
         * `stateColorCss` for the state-colored domains among them (a lock's locked, unlocked and jammed colors, a
         * running script's active color), where an inactive state (`--state-inactive-color: initial` in the badge)
         * keeps `--state-icon-color`.
         */
        fun controlRowTint(ctx: VitroCardContext, s: EntityState?): Int {
            if (s == null) return ctx.theme.stateIconColor
            if (s.state == "unavailable") return HaStateColor.of(ctx, s) ?: ctx.theme.stateIconColor
            if (s.domain != "lock" && s.domain != "script") return ctx.theme.stateIconColor
            val key = s.state.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_")
            val activeKey = if (s.isActive) "active" else "inactive"
            val props = buildList {
                s.deviceClass?.let { add("state-${s.domain}-$it-$key-color") }
                add("state-${s.domain}-$key-color")
                add("state-${s.domain}-$activeKey-color")
                if (s.isActive) add("state-active-color")
            }
            for (p in props) HaStateColor.property(ctx, p)?.let { return it }
            return ctx.theme.stateIconColor
        }
        /**
         * state-badge's icon color on an entity row: hui-entities-card gives its rows `color: "state"` (its default,
         * the only one the compat rule claims), so the badge takes `stateColorCss` (`--state-unavailable-color` when
         * unavailable, an inactive state keeping `--state-icon-color`), then `rgb_color`, then the climate's
         * `hvac_action`, under the brightness filter (`stateColorBrightness`): a dimmed light's icon is darker.
         */
        fun rowBadgeTint(ctx: VitroCardContext, s: EntityState?): Int =
            stateColorBrightness(s, HaStateColor.icon(ctx, s, hvacOverRgb = true))

        /** The header toggle counts and switches HA's DOMAINS_TOGGLE ([ActionConfig.DOMAINS_TOGGLE]). */
        fun EntityRowConfig.countsForHeaderToggle(): Boolean =
            (isEntity || rowType == "button") && entity.substringBefore('.') in ActionConfig.DOMAINS_TOGGLE
        val COVER_BUTTONS = listOf("mdi:arrow-up" to "open_cover", "mdi:stop" to "stop_cover", "mdi:arrow-down" to "close_cover")

        fun dividerLine(ctx: VitroCardContext): View = View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }
    }
}

/** An entities card with this many rows or more takes long to make (its spec's `heavy`). */
private const val HEAVY_ENTITY_ROWS = 10

internal object EntitiesCardSpec : CardSpec(
    type = "entities",
    build = { EntitiesCardView(ctx, card) },
    // hui-entities-card's getCardSize: 2 for a title or the header toggle, its rows (at least 1), the header and
    // footer's.
    masonry = MasonrySize.Static {
        val rows = raw.optJSONArray("entities")?.length() ?: 0
        (if (raw.optString("title").isNotEmpty() || showHeaderToggle(raw)) 2 else 0) + rows.coerceAtLeast(1) + headerFooter()
    },
    fullHeight = true,
    heavy = { card -> (card.raw.optJSONArray("entities")?.length() ?: 0) >= HEAVY_ENTITY_ROWS },
    configError = configError@{
        val e = raw.opt("entities") as? JSONArray ?: return@configError "Entities must be specified"
        processConfigEntities(e)
    },
)

internal object EntityFilterCardSpec : CardSpec(
    type = "entity-filter",
    // HA wraps the passing entities in its inner card (an entities card by default): its title and toggle.
    build = { EntitiesCardView(ctx, EntityFilterConfig.innerCard(card), card.raw) },
    // hui-entity-filter-card's setConfig makes its card as `{type: "entities", entities: [], ...config.card}`, and
    // gives it the entities that pass the filter only once it's on the page: HA's layouts weigh it empty.
    masonry = MasonrySize.Live {
        // Settled, the card has updated on the page and holds the entities that pass its filter
        // ([EntityFilterConfig.settledCard]); one that never did (inside a container that isn't on the page,
        // or hidden itself) still holds its empty card.
        val inner = if (innerStateless) {
            JSONObject().put("type", "entities").put("entities", JSONArray()).also { inner ->
                raw.optJSONObject("card")?.let { c -> c.keys().forEach { k -> inner.put(k, c.get(k)) } }
            }.let(LovelaceParser::parseCard)
        } else {
            EntityFilterConfig.settledCard(card) { id -> state(LovelaceParser.parseCard(JSONObject().put("type", "entity").put("entity", id))) }
        }
        size(inner, state, shown, stateless)
    },
    configError = { entityFilterError(raw) },
)
