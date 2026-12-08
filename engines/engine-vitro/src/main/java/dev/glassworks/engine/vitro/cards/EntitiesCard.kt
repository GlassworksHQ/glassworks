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
                    ctx.callService(
                        "homeassistant",
                        if (turnOn) "turn_on" else "turn_off",
                        JSONObject().put("entity_id", JSONArray(ids)),
                        null,
                    )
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
            rowViews.forEachIndexed { i, row -> row.visibility = if (rowVisible[i]) VISIBLE else GONE }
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
            val missing = rowFilter == null && ctx.store[entityId] == null && ctx.store.isMissing(entityId)
            var warning = rowWarnings[row]
            if (warning == null) {
                if (!missing) return false
                val parent = row.parent as? ViewGroup
                if (parent == null) {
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

        /**
         * A row with a toggle or its state at the end and nothing else ([EntityRowView]): one view, the toggle its only
         * child. It reads, taps and updates as [entityRow]'s row of views does.
         */
        fun flatEntityRow(rowCfg: EntityRowConfig, isSwitchable: Boolean): View {
            val idx = rowViews.size
            val switchView = if (isSwitchable) HaSwitchView(ctx) else null
            val row = EntityRowView(ctx, rowPaint, switchView).apply {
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
                setGuardedClickListener { ctx.performAction(ActionConfig("toggle"), rowCfg.entity) }
            }
            // The state, set here and by hui-timestamp-display's ticker, which sets it each second for a timestamp. A
            // ticker's set lays the row out itself; a render's sets (name and state) lay it out once, at its end.
            val getState = { row.stateText }
            var rendering = false
            val setState = { t: CharSequence -> if (row.setState(t) && !rendering) row.commit() }
            observe(rowCfg.entity) { s ->
                if (rowFilter != null) {
                    rowVisible[idx] = rowFilter(rowCfg.entity, s)
                    refreshFilter()
                }
                if (rowNotFound(row, rowCfg.entity)) return@observe
                val active = s?.isActive == true
                row.setIcon(MdiIcons.resolveIconName(rowCfg.icon, s), rowBadgeTint(ctx, s))
                val setsBefore = row.textSets
                rendering = true
                try {
                    row.spokenName = s?.displayName ?: rowCfg.entity
                    row.setName(rowCfg.nameFor(s) ?: s?.displayName ?: rowCfg.entity)
                    if (switchView != null) {
                        // ha-entity-toggle's label: "Toggle Desk lamp".
                        switchView.contentDescription = "Toggle ${row.accessibleName}"
                        switchView.setOn(active)
                        // ha-entity-toggle: `.disabled=${stateObj.state === UNAVAILABLE}`.
                        switchView.isEnabled = s?.state != "unavailable"
                    } else {
                        // hui-sensor-entity-row and hui-simple-entity-row draw a timestamp with hui-timestamp-display.
                        row.stateUnit = s?.unit
                        TimestampText.showRowState(row, getState, setState, s, s?.formattedState() ?: "…", ctx.now, { ctx.store[it] }, ctx.main, rowCfg.timeFormat)
                    }
                } finally {
                    rendering = false
                }
                if (row.textSets != setsBefore) row.commit()
            }
            gapRows += row
            return row
        }

        fun entityRow(rowCfg: EntityRowConfig): View {
            val isSwitchable = rowCfg.entity.substringBefore('.') in SWITCH_DOMAINS
            if (EntityRowView.enabled && !rowCfg.entity.startsWith("cover.") && rowCfg.secondaryInfo in NO_SECONDARY_INFO &&
                !EntityRowControls.hasControl(rowCfg.entity)
            ) {
                return flatEntityRow(rowCfg, isSwitchable)
            }
            val idx = rowViews.size
            val row = EntityRowLayout(ctx.context, ctx.px(8f)).apply {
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
            val nameView = textView(ctx, 14f, ctx.theme.primaryTextColor).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val isCover = rowCfg.entity.startsWith("cover.")
            // A slider, a dropdown or HA's plain buttons (EntityRowControls), for the domains HA draws with one.
            // The label TalkBack and the controls use: the drawn name, or the entity's when `name: ""` hides it.
            var spokenName = rowCfg.entity
            val control = EntityRowControls.build(ctx, rowCfg, { nameView.text.toString().ifEmpty { spokenName } }, { row.contentWidth })
            // The row's end: its control, a toggle, cover buttons or the state text. Only the one it shows is made.
            val switchView = if (control == null && isSwitchable) HaSwitchView(ctx) else null
            val valueView = if (control == null && !isSwitchable && !isCover) {
                textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR).apply {
                    maxLines = 1
                    gravity = Gravity.END
                }
            } else {
                null
            }
            // HA's `.secondary` line: 14 px, as HA's page draws it (the locale-* cases measure it).
            val secondaryView = if (control?.hideName != true && rowCfg.secondaryInfo !in NO_SECONDARY_INFO) {
                textView(ctx, 14f, ctx.theme.secondaryTextColor).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            } else {
                null
            }
            // A secondary line that is a relative time: the same instance each render, so its ticker carries on.
            val secondaryRelative: ((EntityState, Long) -> String?)? =
                if (rowCfg.secondaryInfo in EntityRowControls.RELATIVE_SECONDARY_INFO) {
                    { st, now -> EntityRowControls.secondaryText(st, rowCfg.secondaryInfo, now, rowCfg.timeFormat) }
                } else {
                    null
                }
            control?.rowHeightDp?.let { row.minimumHeight = ctx.px(it) }
            row.clipsEnd = control?.clipsRowEnd == true

            // state-badge: a 24 px icon in a 40 px box, then the name 16 px after it (a dropdown takes the name's
            // place right after the box: HA's `hide-name`).
            row.addView(iconView, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply {
                marginStart = ctx.px(8f); marginEnd = ctx.px(if (control?.hideName == true) 8f else 24f)
            })
            if (control?.hideName == true) {
                row.addView(control.view, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            } else if (secondaryView != null) {
                // HA's name and `.secondary` lines as its page lays them out (the locale-* and entities-secondary-info
                // cases measure them), placed at fractional positions so no density rounds a row off.
                // The labels take `.info`'s 8 px end padding into their box: a squeezed name is drawn across it.
                val labels = TwoLineLabels(ctx, nameView, secondaryView, ctx.px(8f))
                row.addView(labels, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                row.labels = labels
            } else {
                row.addView(nameView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ctx.px(8f) })
                row.name = nameView
            }
            when {
                control != null -> if (!control.hideName) {
                    row.addView(control.view, (control.view.layoutParams as? LinearLayout.LayoutParams)
                        ?: LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }
                isSwitchable -> row.addView(switchView!!, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                // ha-cover-controls: 48 px icon buttons (24 px icons) with a space between them (inline buttons), the
                // group 8 px into the row's end padding, so a cover row is 48 px tall where a plain one is 40.
                isCover -> COVER_BUTTONS.forEachIndexed { i, (iconName, service) ->
                    val btn = android.widget.FrameLayout(ctx.context).apply {
                        isClickable = true
                        contentDescription = service.substringBefore('_').replaceFirstChar { it.titlecase(Locale.ROOT) }
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.TRANSPARENT)
                        }
                        applyHaRipple(this, 999f, ctx.theme.dark)
                        addView(MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) },
                            android.widget.FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                        setGuardedClickListener {
                            ctx.callService("cover", service, JSONObject().put("entity_id", rowCfg.entity), null)
                        }
                    }
                    row.addView(btn, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)).apply {
                        if (i > 0) marginStart = nameView.paint.measureText(" ").roundToInt()
                        if (i == COVER_BUTTONS.lastIndex) marginEnd = -ctx.px(8f)
                    })
                }
                else -> {
                    row.addView(valueView!!, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    row.value = valueView
                }
            }

            // HA's entity rows: the row opens more-info; only the switch itself toggles.
            val tap = rowCfg.tapAction ?: ActionConfig("more-info")
            row.setGuardedClickListener { ctx.performAction(tap, rowCfg.entity) }
            row.bindHoldAction(ctx, rowCfg.holdAction ?: ActionConfig("more-info"), rowCfg.entity)
            row.bindDoubleTapAction(ctx, rowCfg.doubleTapAction, rowCfg.entity)
            switchView?.apply {
                isClickable = true
                setGuardedClickListener { ctx.performAction(ActionConfig("toggle"), rowCfg.entity) }
            }

            fun renderRow(s: EntityState?) {
                val active = s?.isActive == true
                val tint = if (control != null) controlRowTint(ctx, s) else rowBadgeTint(ctx, s)
                iconView.setIcon(MdiIcons.resolveIconName(rowCfg.icon, s), tint)
                // Only a text that changed is set: setText lays the row out again even for the same words.
                nameView.setTextIfChanged(rowCfg.nameFor(s) ?: s?.displayName ?: rowCfg.entity)
                spokenName = nameView.text.toString().ifEmpty { s?.displayName ?: rowCfg.entity }
                // ha-entity-toggle's label: "Toggle Desk lamp".
                switchView?.contentDescription = "Toggle $spokenName"
                // A dropdown row shows its name in the field (HA's `hide-name`): the row, which opens More Info,
                // is named by it for TalkBack.
                if (control?.hideName == true) row.contentDescription = spokenName
                // A relative time (last-changed, …) keeps counting each second while shown, as HA's
                // `hui-timestamp-display` does; TimestampText sets only a text that changed.
                if (secondaryView != null) {
                    if (secondaryRelative != null) ctx.showRelativeOr(secondaryView, s, "", secondaryRelative)
                    else secondaryView.setTextIfChanged(EntityRowControls.secondaryText(s, rowCfg.secondaryInfo, ctx.now(), rowCfg.timeFormat).orEmpty())
                }
                when {
                    control != null -> control.update(s)
                    // The header switch follows its entities through its own subscriptions (below), not the rows'.
                    switchView != null -> {
                        switchView.setOn(active)
                        // ha-entity-toggle: `.disabled=${stateObj.state === UNAVAILABLE}`.
                        switchView.isEnabled = s?.state != "unavailable"
                    }
                    isCover -> Unit
                    // hui-sensor-entity-row and hui-simple-entity-row draw a timestamp with hui-timestamp-display.
                    valueView != null -> ctx.showTimestampOr(valueView, s, s?.formattedState() ?: "…", format = rowCfg.timeFormat)
                }
            }

            observe(rowCfg.entity) { s ->
                if (rowFilter != null) {
                    rowVisible[idx] = rowFilter(rowCfg.entity, s)
                    refreshFilter()
                }
                if (rowNotFound(row, rowCfg.entity)) return@observe
                // What follows changes only the row's content: the row's own visibility (the filter's) is set above.
                row.updateContent { renderRow(s) }
            }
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
                // A divider or a section heading, as the row loop draws them.
                inner.rowType == "divider" || inner.rowType == "section" -> LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(dividerLine(ctx), LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
                        marginStart = ctx.px(16f); marginEnd = ctx.px(16f)
                        if (inner.rowType == "section") topMargin = ctx.px(8f)
                    })
                    if (inner.rowType == "section") inner.name?.let { label ->
                        addView(textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                            text = label
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(ctx.px(16f), ctx.px(14f), ctx.px(16f), ctx.px(6f))
                        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    }
                }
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
                if (!prevWasDivider) {
                    val line = dividerLine(ctx)
                    col.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
                        marginStart = ctx.px(16f); marginEnd = ctx.px(16f)
                        topMargin = ctx.px(8f)
                    })
                    col.exactHeight(line) { ctx.dp }
                }
                // After a divider, its line stands in for the section's own, the card's 8 px gap between them.
                val gapAfterDivider = prevWasDivider
                rowCfg.name?.let { label ->
                    col.addView(textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                        text = label
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(ctx.px(16f), ctx.px(14f), ctx.px(16f), ctx.px(6f))
                    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (gapAfterDivider) topMargin = ctx.px(8f) })
                }
                prevWasDivider = false
                prevWasRow = false
                continue
            }
            if (!rowCfg.isEntity) {
                val built = specialRow(rowCfg) ?: continue
                // A conditional section brings its own margins, as the plain one does; a divider takes the row gap.
                val structural = rowCfg.inner?.rowType == "section"
                prevWasDivider = false
                val gapAbove = prevWasRow && !structural
                prevWasRow = !structural
                if (!structural) gapRows += built
                // A conditional divider is a divider: it takes the gap after a section heading too, as a plain one does.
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
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private companion object {
        val SWITCH_DOMAINS = setOf("light", "switch", "input_boolean", "fan", "automation", "humidifier", "siren")

        /** A row's `secondary_info` that shows no secondary line. */
        val NO_SECONDARY_INFO = setOf(null, "", "none")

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

/**
 * `hui-generic-entity-row`'s `.info` with a `.secondary` line, as HA's page lays it out: a 44.78 px box with the name's
 * 16 px line 3 px down and the secondary's 6.39 px under it (line boxes that grow with the theme's text size). Each
 * line is centered where HA's is, at fractional positions. The box includes `.info`'s [endPad] (its 8 px end padding):
 * the lines are laid out inside it, but a line too narrow for its first letter and the ellipsis is drawn without one,
 * cut, as GeckoView draws it ([EntityRowView.squeezes]): the name across the padding (`.info` clips there), the
 * secondary line at its own box (`.info > *` clips it).
 */
private class TwoLineLabels(
    private val ctx: VitroCardContext,
    private val first: TextView,
    private val second: TextView,
    private val endPad: Int,
) : ViewGroup(ctx.context) {
    init {
        addView(first)
        addView(second)
    }

    private val line: Float get() = 16f * ctx.theme.fontScale

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val content = (w - endPad).coerceAtLeast(0)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        for ((v, shown) in listOf(first to w, second to content)) {
            val squeezed = EntityRowView.squeezes(v.text, v.paint, content, rtl)
            // Only a change is set: each asks for a layout again.
            val ellipsize = if (squeezed) null else TextUtils.TruncateAt.END
            if (v.ellipsize != ellipsize) v.ellipsize = ellipsize
            v.setHorizontallyScrolling(squeezed)
            v.measure(MeasureSpec.makeMeasureSpec(if (squeezed) shown else content, MeasureSpec.EXACTLY), unspecified)
        }
        setMeasuredDimension(w, ((3f + line + 6.39f + line + 3.39f) * ctx.dp).roundToInt())
    }

    /**
     * The box's height as GeckoView stacks it, unrounded, in px: the two lines and 12.8 px, 44.8 at the default text
     * size (67.2 device px at 1.5: the device run's `entities-secondary-info` has its rows' names exactly 79.2 px apart,
     * the row and the 8 px gap, where a whole 67 put the seventh row's name 1.4 px high). Chromium makes it 44.78.
     */
    val exactHeight: Float get() = (line + line + 12.8f) * ctx.dp

    /**
     * Puts the two lines on the baselines GeckoView draws them at, from the row's unrounded top [exactAu] (app units
     * from this box's top) in a row [boxAu] tall: `.info` is two lines of half its height each (22.4 px at the default
     * text size), centered in the row, and each baseline is snapped to the nearest device px ([GeckoSnap]). In
     * `entities-secondary-info` the rows are 79.2 px apart, so their tops' fractions run .0 .2 .4 .6 .8: the web's
     * secondary lines sit 57.4 px under each top and its names 23.8, and three secondaries ("Off" twice,
     * "switch.coffee_maker") and a name ("Desk lamp") snapped to the other px than this box's centering in whole px.
     */
    fun snap(exactAu: Int, boxAu: Int) {
        val dp = ctx.dp
        val info = GeckoSnap.au(exactHeight, dp)
        val lineAu = info / 2
        val lineTop = exactAu + (boxAu - info) / 2
        if (first.layout != null) first.baselineAt(GeckoSnap.snap(lineTop + GeckoSnap.baselineInLine(first.paint, lineAu, dp), dp))
        if (second.layout != null) second.baselineAt(GeckoSnap.snap(lineTop + lineAu + GeckoSnap.baselineInLine(second.paint, lineAu, dp), dp))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(v: View, centerCss: Float) {
            val top = (centerCss * ctx.dp - v.measuredHeight / 2f).roundToInt()
            // From the start edge: the end padding is on the left of a right-to-left row.
            val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) (r - l) - v.measuredWidth else 0
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
        place(first, 3f + line / 2f)
        place(second, 3f + line + 6.39f + line / 2f)
    }
}

/**
 * An entities-card row as hui-generic-entity-row lays it out. Its `.info` (`flex: 1 1 30%`) shrinks down to its
 * padding when the controls need the room, and the controls run on past the row: nothing is clipped to the row's
 * padding. A name too narrow for its first letter and the ellipsis is drawn whole across its box and the 8 px
 * [endPadPx] after it, clipped, with no ellipsis, as GeckoView draws it ([EntityRowView.squeezes]).
 */
private class EntityRowLayout(context: android.content.Context, private val endPadPx: Int) : LinearLayout(context), FractionalHeight {
    var name: TextView? = null

    /** The toggle's touch target, a little larger than it ([SwitchTouchTarget]). */
    private val switchTarget = SwitchTouchTarget()

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean =
        switchTarget.dispatch(this, ev) ?: super.dispatchTouchEvent(ev)

    /** The state at the row's end, for a row that shows it as text. */
    var value: TextView? = null

    /**
     * How far the row's unrounded top lies below the whole px it was laid out at, app units, in a card's column
     * ([placeAt]); null elsewhere. Kept for a row that lays itself out again alone ([updateContent]).
     */
    private var exactAu: Int? = null

    /**
     * The row is a flex row whose `.info`, state and buttons are centered on their 1.6 lines: GeckoView snaps each
     * baseline to the device px nearest its place from the row's unrounded top, as [EntityRowView] puts its own
     * ([GeckoSnap.centeredBaseline]); two lines with a secondary one are stacked from it ([TwoLineLabels.snap]).
     */
    override fun placeAt(exactTop: Float, top: Int) {
        val dp = resources.displayMetrics.density
        exactAu = GeckoSnap.au(exactTop, dp) - top * GeckoSnap.perPx(dp)
        snapTexts()
    }

    private fun snapTexts() {
        val e = exactAu ?: return
        val dp = resources.displayMetrics.density
        val box = GeckoSnap.au(fractionalHeight(), dp)
        fun centered(t: TextView) = GeckoSnap.centeredBaseline(e, box, GeckoSnap.lineAu(t.paint, dp), t.paint, dp)
        for (t in listOfNotNull(name, value)) if (t.visibility == VISIBLE && t.layout != null) t.baselineAt(centered(t))
        // The state badge's icon and the toggle at the px nearest their unrounded tops, as [EntityRowView] puts its own.
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if ((c is MdiIconView || c is HaSwitchView) && c.visibility != GONE && c.height > 0) {
                c.offsetTopAndBottom(GeckoSnap.centeredTop(e, box, c.height, dp) - c.top)
            }
        }
        labels?.let { if (it.visibility == VISIBLE) it.snap(e - it.top * GeckoSnap.perPx(dp), box) }
        fun walk(v: View) {
            if (v is RowButtonLabel) {
                if (v.visibility == VISIBLE && v.layout != null) v.baselineAt(centered(v) - GeckoSnap.topIn(v.parent as View, this))
                return
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        for (i in 0 until childCount) walk(getChildAt(i))
    }

    /** The name and its secondary line, when the row has one: the row is then as tall as they are, unrounded. */
    var labels: TwoLineLabels? = null

    /**
     * The row's height in the card's column ([FractionalColumn]): its two lines' unrounded box when they make it (a row
     * no control makes taller), else its own whole px.
     */
    override fun fractionalHeight(): Float {
        val exact = labels?.exactHeight ?: return measuredHeight.toFloat()
        return if (kotlin.math.abs(exact - measuredHeight) < 1f) exact else measuredHeight.toFloat()
    }

    /**
     * Whether what's inside is clipped at the row's end edge (inside its padding), as HA clips a block host with
     * `overflow: clip visible`: only sideways, so a thumb or a box may still reach past the row above and below.
     */
    var clipsEnd = false
        set(v) {
            field = v
            // Only that edge: a number's field runs out of its box's start over the name, and a slider's thumb past
            // the row above and below, inside the column.
            clipChildren = !v
        }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        if (!clipsEnd) return super.dispatchDraw(canvas)
        canvas.save()
        canvas.clipRect(-1e5f, -1e5f, (width - paddingRight).toFloat(), 1e5f)
        super.dispatchDraw(canvas)
        canvas.restore()
    }

    /** The row's width inside its padding, as last measured: what HA's flex row shares between a name and a slider. */
    var contentWidth: Int = 0
        private set

    /** Null while LinearLayout's constructor runs (it asks for a layout before this class is set up). */
    private var local: LocalRelayout? = null

    init {
        local = LocalRelayout(this)
        clipToPadding = false
    }

    /**
     * Runs [update], a state change to what's inside the row (its icon, texts, control): a value whose width changes
     * lays out this row again, not the dashboard, as long as the row keeps its height ([LocalRelayout]).
     */
    fun updateContent(update: () -> Unit) {
        val l = local
        if (l == null) update() else l.run(update)
    }

    override fun requestLayout() {
        if (local?.take() != true) super.requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        local?.onMeasure(widthMeasureSpec, heightMeasureSpec)
        contentWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        squeezeName()
        // Laid out alone or by the column: the texts go back on Gecko's baselines from the last exact top.
        snapTexts()
    }

    private fun squeezeName() {
        val n = name ?: return
        val boxWidth = n.width
        val squeezed = EntityRowView.squeezes(n.text, n.paint, boxWidth, layoutDirection == LAYOUT_DIRECTION_RTL)
        // Each change asks for one more layout; the next pass finds it already set.
        n.ellipsize = if (squeezed) null else TextUtils.TruncateAt.END
        n.setHorizontallyScrolling(squeezed)
        if (squeezed) {
            val shown = boxWidth + endPadPx
            n.measure(MeasureSpec.makeMeasureSpec(shown, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(n.height, MeasureSpec.EXACTLY))
            n.layout(n.left, n.top, n.left + shown, n.bottom)
        }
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
