/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.FractionalColumn
import dev.glassworks.engine.vitro.cards.FractionalHeight
import dev.glassworks.engine.vitro.cards.GeckoMiddleIcon
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaHistory
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.PageFont
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.baselineAt
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssNoOptionalLigatures
import dev.glassworks.engine.vitro.ui.rtlByHand

/**
 * The History panel's sources pane in its wide layout (#1736): `ha-filter-pane` as a 340 px column
 * (`--ha-filter-pane-width` on `ha-panel-history`) beside the results, holding `ha-sources-picker` and the filters.
 *
 * - The header, 56 px over a divider: the active Sources chip, which closes the pane ([onClose]), and the clear button
 *   while anything is picked ([onClear]).
 * - `ha-sources-picker`: "No targets selected" in its box while nothing is picked; else `ha-target-picker`'s groups in
 *   their bordered box, here the Entities group (`ha-target-picker-item-group`, open, its chevron to collapse it) with
 *   a row per entity (`ha-target-picker-item-row`: its icon, name and context, and the remove button, [onRemove]).
 *   Then "Add target" (`ha-generic-picker`'s add button).
 * - The filters (`ha-filter-entity-types`, `ha-filter-integrations`), closed, each a 48 px header over a divider.
 *
 * Type, Integrations and Activity's Causes open here. Missing filter metadata uses [onFrontend].
 */
internal class SourcesPaneView(
    private val ctx: VitroCardContext,
    private val query: HistoryQuery,
    /** "Sources: N" (or "Sources"), as the toolbar's chip reads. */
    label: String,
    private val onClose: () -> Unit,
    private val onClear: () -> Unit,
    private val onRemove: (entityId: String) -> Unit,
    private val onFrontend: () -> Unit,
    /** Add target: HA's add-target picker, natively ([TargetPickerView]), anchored to the button it's given. */
    private val onAddTarget: (View) -> Unit = { onFrontend() },
    /** The pane's state from the one this replaces ([state]): the Entities group open or not, and the scroll. */
    restored: State = State(),
    /** HA's `.disabled=${_isLoading}` while the history loads ([setDisabled]). */
    disabled: Boolean = false,
    private val typeCount: Int = query.filters.types.size,
    private val typeClasses: Map<String, Set<String>>? = null,
    private val onFilters: (RecorderFilters) -> Unit = { onFrontend() },
    private val worker: java.util.concurrent.Executor = java.util.concurrent.Executor { it.run() },
) : LinearLayout(ctx.context) {
    private val theme = ctx.theme
    private val bodySize = ctx.pageSize(PageSize.M)
    private val smallSize = ctx.pageSize(PageSize.S)
    private val chipLine = controlLine(PageSize.M)
    private val addLine = controlLine(PageSize.S)
    private val content = LinearLayout(ctx.context).apply { orientation = VERTICAL }
    private var entitiesOpen = restored.entitiesOpen
    private var filterColumn: LinearLayout? = null
    private val scroll = object : ScrollView(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // ha-sources-picker sourceFiltersStyles: flex: 1 1 auto, min-height: min(360px, 100%).
            val floor = minOf(ctx.px(360f), MeasureSpec.getSize(heightMeasureSpec))
            filterColumn?.let { if (it.minimumHeight != floor) it.minimumHeight = floor }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** Keep the editor across the panel's confirmed edits, including one with a pending state snapshot. */
    data class State(
        val entitiesOpen: Boolean = true,
        val scrollY: Int = 0,
        val filter: RecorderFilterView.State? = null,
        val searches: Map<RecorderFilterView.Kind, String> = emptyMap(),
    )
    private var searches = restored.searches
    private var filterState = restored.filter
    private var filterView: RecorderFilterView? = null
    val state: State get() = State(entitiesOpen, scroll.scrollY, filterView?.state ?: filterState, searches)

    /**
     * The controls HA disables while the history loads: the header's chip and clear ([headerControls], built once), and
     * the targets' remove buttons and Add target ([rowControls], built again with the rows).
     */
    private val headerControls = ArrayList<View>()
    private val rowControls = ArrayList<View>()
    private var disabled = disabled
    private val pending = HaSpinner(ctx, 20f, small = true).apply { visibility = GONE }

    /** While the history loads, as HA's pane and picker (`.disabled=${this._isLoading}`). */
    fun setDisabled(value: Boolean, saving: Boolean = false) {
        pending.visibility = if (saving) VISIBLE else GONE
        if (disabled == value) return
        disabled = value
        filterView?.disabled = value
        (headerControls + rowControls).forEach(::applyDisabled)
    }

    private fun applyDisabled(v: View) {
        if (v is HaButton) v.setState(enabled = !disabled, loading = false) else {
            v.isEnabled = !disabled
            v.alpha = if (disabled) DISABLED_ALPHA else 1f
        }
    }

    private fun <T : View> control(v: T, header: Boolean = false): T = v.also { (if (header) headerControls else rowControls) += it; applyDisabled(it) }

    /**
     * The targets' store subscriptions while the pane is attached: a row shows its entity as it is now (HA's
     * `ha-target-picker-item-row` reads `hass.states`), so a new name, context, icon or "not found" draws the rows
     * again. [shown] is what each row drew, to tell those from a state change that leaves the row as it is.
     */
    private val follows = HashMap<String, () -> Unit>()
    private val statistics = ExternalStatistics(ctx, query.entityIds.filter(HaHistory::isExternal)) { build() }
    private var shown: Map<String, List<Any?>> = emptyMap()

    /** How many times the rows were drawn (tests). */
    internal var builds = 0
        private set

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        statistics.load()
        for (id in query.entityIds) {
            if (id in follows || HaHistory.isExternal(id)) continue
            follows[id] = ctx.store.subscribe(id) { _ ->
                ctx.main.post { if (id in follows && rowKey(id) != shown[id]) build() }
            }
        }
        // What landed while it wasn't attached, and no follow heard: HA's icons for a battery's level (#3179), a name.
        if (query.entityIds.any { rowKey(it) != shown[it] }) build()
    }

    /** Navigation can stop the page while its view stays attached under the hand-off curtain. */
    fun stopFilterLoad() {
        filterView?.stop()
    }

    override fun onDetachedFromWindow() {
        stopFilterLoad()
        statistics.stop()
        follows.values.forEach { it() }
        follows.clear()
        super.onDetachedFromWindow()
    }

    /** What a target's row draws: its name and context, its icon, and whether HA has none of it. */
    private fun rowKey(id: String): List<Any?> = listOf(pickerDisplay(id), MdiIcons.resolveIconName(null, iconState(id)), ctx.store.isMissing(id))

    /** `ha-state-icon`'s entity: its state, or `{ entity_id, attributes: {} }` for one with none (its domain's icon). */
    private fun iconState(id: String) = ctx.store[id] ?: dev.glassworks.engine.vitro.data.EntityState(id, "", emptyMap())

    init {
        orientation = VERTICAL
        addView(header(label), LayoutParams(MATCH_PARENT, ctx.dateBarHeight - hairline()))
        addView(divider(), LayoutParams(MATCH_PARENT, hairline()))
        addView(scroll.apply {
            isFillViewport = true
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LayoutParams(MATCH_PARENT, 0, 1f))
        build()
        // As far down as the pane it replaces, once its rows are laid out (a scroll before that has nowhere to go).
        if (restored.scrollY > 0) content.addOnLayoutChangeListener(object : OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (b - t <= 0) return
                content.removeOnLayoutChangeListener(this)
                scroll.post { scroll.scrollTo(0, restored.scrollY) }
            }
        })
    }

    private fun hairline() = ctx.px(1f).coerceAtLeast(1)

    private class ControlLine(val above: Float, val below: Float)

    /**
     * A 32px inline control sits in an M line. The chip aligns its middle to that line, the picker button to
     * its own S host's line. The inherited text can reach past either edge of the control. At M20 GeckoView
     * leaves 3.5 CSS px above Add target, pushing all three filters down with it.
     */
    private fun controlLine(host: PageSize): ControlLine {
        val dp = ctx.dp
        val font = PageFont.of(ctx.pageWeight(PageWeight.NORMAL))
        val paint = TextPaint()
        fun use(size: PageSize) {
            val css = ctx.pageCssPx(size)
            paint.textSize = css * dp
            paint.typeface = font.face(ctx, css)
        }
        use(PageSize.M)
        val line = GeckoSnap.lineAu(paint, dp)
        val baseline = GeckoSnap.baselineInLine(paint, line, dp)
        if (host != PageSize.M) use(host)
        val halfX = GeckoMiddleIcon.xHeight(paint) / 2f
        val half = ctx.recorderPx(32f) / 2f
        val per = GeckoSnap.perPx(dp).toFloat()
        val above = baseline / per - halfX - half
        val below = (line - baseline) / per + halfX - half
        return ControlLine(above.coerceAtLeast(0f), below.coerceAtLeast(0f))
    }

    private fun color(name: String, fallback: Int): Int =
        theme.vars[name]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) } ?: fallback

    private fun divider(): View = View(ctx.context).apply { setBackgroundColor(theme.dividerColor) }

    /** `.header`: the active chip and, with a count, `mdi:filter-variant-remove`, 16 px inside. */
    private fun header(label: String): View {
        val row = MirrorLinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // Center in the space above the divider, snapping half-pixel tops up as Gecko does.
            val spare = ctx.dateBarHeight - hairline() - ctx.recorderPx(32f)
            setPadding(ctx.recorderPx(16f), spare % 2, ctx.recorderPx(16f), 0)
        }
        val chip = control(sourcesChip(ctx, label, active = true) { if (!disabled) onClose() }, header = true)
        row.addView(chip, LayoutParams(WRAP_CONTENT, ctx.recorderPx(32f)).apply {
            val spare = ctx.dateBarHeight - hairline() - height
            topMargin = Math.round((spare + chipLine.above - chipLine.below) / 2f) - Math.round(spare / 2f)
        })
        row.addView(View(ctx.context), LayoutParams(0, 1, 1f))
        row.addView(pending, LayoutParams(ctx.recorderPx(20f), ctx.recorderPx(20f)))
        if (query.targetCount > 0 || query.filters.active) {
            row.addView(control(iconButton("mdi:filter-variant-remove", theme.primaryTextColor, HaText.ui("ui.components.subpage-data-table.clear_filter"), 48f) { onClear() }, header = true),
                LayoutParams(ctx.recorderPx(48f), ctx.recorderPx(48f)))
        }
        return row
    }

    private fun iconButton(icon: String, tint: Int, name: String, size: Float, onClick: () -> Unit): View = FrameLayout(ctx.context).apply {
        addView(MdiIconView(ctx.context).apply { setIcon(icon, tint) }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        contentDescription = name
        isClickable = true
        isFocusable = true
        setOnClickListener { if (isEnabled) onClick() }
        minimumWidth = ctx.px(size)
    }

    private fun build() {
        filterState = filterView?.state ?: filterState
        filterView = null
        content.removeAllViews()
        builds++
        rowControls.clear()
        shown = query.entityIds.associateWith(::rowKey)
        val ids = query.entityIds
        val bars = 2 * RecorderPanelView.HEADER
        val pickerTop = bars + 16f
        val gap = ctx.recorderPx(pickerTop) - ctx.recorderPx(bars)
        if (ids.isEmpty()) {
            // `.description`: 92 px at least, 16 px from the sides and the header, 24 px inside, centered.
            val box = FrameLayout(ctx.context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 12f * ctx.dp
                    // `--ha-color-fill-neutral-quiet-resting`: neutral-05 dark, neutral-95 light (as More Info's Stop).
                    setColor(theme.color("ha-color-fill-neutral-quiet-resting"))
                }
                setPadding(ctx.recorderPx(24f), 0, ctx.recorderPx(24f), 0)
                minimumHeight = ctx.recorderPx(pickerTop + 92f) - ctx.recorderPx(pickerTop)
            }
            val text = recorderText(ctx, bodySize, theme.secondaryTextColor).apply {
                text = HaText.ui(if (query.isLogbook) "ui.panel.logbook.no_targets" else "ui.panel.history.no_targets")
                gravity = Gravity.CENTER
            }
            // ha-sources-picker .description inherits the body line height.
            // The two lines meet at the center. Carry the first line's rounding back into its top
            // so both baselines snap relative to that center, even at a fractional density.
            val line = text.textSize * 1.6f
            lineBox(ctx, text, bodySize, 1.6f, gecko = true, origin = Math.round(line) - line)
            box.addView(text, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
            content.addView(box, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(ctx.recorderPx(16f), gap, ctx.recorderPx(16f), 0)
            })
        }
        // `ha-target-picker`: 16 px inside, none over it under the description.
        val picker = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            setPadding(ctx.recorderPx(16f), if (ids.isEmpty()) 0 else gap, ctx.recorderPx(16f), ctx.recorderPx(16f))
        }
        if (ids.isNotEmpty()) picker.addView(groups(ids, pickerTop), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // `.add-target-wrapper`: 12 px over `ha-generic-picker`'s add button (`size="s"`, `appearance="filled"`).
        val add = HaButton(ctx, accent = false, small = true, filled = true, labelSize = bodySize).apply {
            setLabel(HaText.ui("ui.components.target-picker.add_target"))
            setStartIcon("mdi:playlist-plus")
            setState(enabled = true, loading = false)
            setOnClickListener { v -> if (!disabled) onAddTarget(v) }
        }
        control(add)
        picker.addView(add, LayoutParams(WRAP_CONTENT, ctx.recorderPx(32f)).apply {
            topMargin = ctx.recorderPx(12f) + Math.round(addLine.above)
            bottomMargin = Math.round(addLine.above + addLine.below) - Math.round(addLine.above)
            gravity = if (rtlByHand(picker)) Gravity.RIGHT else Gravity.START
        })
        content.addView(picker, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // A divider over the filter column. An open list fills the remaining height.
        val column = LinearLayout(context).apply { orientation = VERTICAL }
        // sourceFiltersStyles sets min-height on the content box. Its top border
        // comes before that box and must not take a pixel from the open list.
        content.addView(divider(), LayoutParams(MATCH_PARENT, hairline()))
        val open = filterState
        for (kind in RecorderFilterView.Kind.entries) {
            if (kind == RecorderFilterView.Kind.CAUSES && !query.isLogbook) continue
            val keys = selectedKeys(kind)
            val count = if (kind == RecorderFilterView.Kind.TYPE) typeCount else keys.size
            column.addView(filterHeader(HaText.ui(kind.caption), count, kind), LayoutParams(MATCH_PARENT, ctx.recorderPx(48f)))
            if (open?.kind == kind) {
                val list = RecorderFilterView(ctx, keys, open, typeClasses, disabled, worker, onFrontend) { values ->
                    if (!disabled) onFilters(changed(kind, values))
                }
                filterView = list
                column.addView(list, LayoutParams(MATCH_PARENT, 0, 1f))
            }
            column.addView(divider(), LayoutParams(MATCH_PARENT, hairline()))
        }
        filterColumn = column.takeIf { open != null }
        content.addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT, if (open != null) 1f else 0f))
    }

    /** `.item-groups`: a 1 px divider-colored border, `--ha-border-radius-lg` (12 px), around the Entities group. */
    private fun groups(ids: List<String>, topCss: Float): View {
        val box = FractionalColumn(ctx.context).apply {
            originOffset = { topCss * 60 / GeckoSnap.perPx(ctx.dp) - ctx.recorderPx(topCss) }
            settleOrigin()
            background = GradientDrawable().apply {
                cornerRadius = 12f * ctx.dp
                setStroke(hairline(), theme.dividerColor)
            }
            val p = hairline()
            setPadding(p, p, p, p)
            clipToOutline = true
        }
        // The group's summary: `--ha-color-surface-low`, 4 px 8 px inside, the chevron first, a bold label.
        val summary = MirrorLinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.recorderPx(8f), ctx.recorderPx(4f), ctx.recorderPx(8f), ctx.recorderPx(4f))
            // Clip the band inside the rounded border. The outer outline alone clips the stroke too late.
            val r = 12f * ctx.dp - hairline()
            val bottom = if (entitiesOpen) 0f else r
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(r, r, r, r, bottom, bottom, bottom, bottom)
                setColor(theme.color("ha-color-surface-low"))
            }
            isClickable = true
        }
        val chevron = MdiIconView(ctx.context).apply { setIcon("mdi:chevron-down", theme.secondaryTextColor) }
        chevron.rotation = if (entitiesOpen) 180f else 0f
        summary.addView(chevron, LayoutParams(ctx.recorderPx(24f), ctx.recorderPx(24f)).apply { marginEnd = ctx.recorderPx(8f) })
        val heading = recorderText(ctx, bodySize, theme.primaryTextColor, ctx.pageWeight(PageWeight.BOLD)).apply {
            text = HaText.ui("ui.components.target-picker.type.entities") +
                if (entitiesOpen) "" else " (${ids.size})"
        }
        lineBox(ctx, heading, bodySize, 1.6f, gecko = true)
        summary.addView(heading, LayoutParams(0, WRAP_CONTENT, 1f))
        summary.contentDescription = heading.text
        summary.setOnClickListener {
            entitiesOpen = !entitiesOpen
            build()
        }
        box.addView(summary, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        box.exactHeight(summary) {
            val label = heading.lineCount * GeckoSnap.lineAu(heading.paint, ctx.dp)
            (8 * 60 + maxOf(24 * 60, label)).toFloat() / GeckoSnap.perPx(ctx.dp)
        }
        if (entitiesOpen) for (id in ids) box.addView(entityRow(id), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return box
    }

    /**
     * `ha-target-picker-item-row` for an entity: `ha-state-icon` (24 px, `--ha-color-on-neutral-normal`) 16 px in, the
     * name (`computeEntityPickerDisplay`'s primary) and its context under it (area and device), and the remove
     * button (`mdi:close`, 32 px) 16 px from the end. An entity HA has none of ([EntityStore.isMissing]: HA answered
     * for it without one) is the `.error` row: its id over "Entity not found", on the warning's quiet fill.
     */
    private fun entityRow(id: String): View {
        val external = HaHistory.isExternal(id)
        val notFound = if (external) statistics.isMissing(id) else ctx.store.isMissing(id)
        val (primary, context) = pickerDisplay(id)
        val secondary = if (notFound) HaText.ui("ui.components.target-picker.entity_not_found") else context
        val texts = LinearLayout(ctx.context).apply { orientation = VERTICAL }
        val name = recorderText(ctx, bodySize, theme.primaryTextColor).apply {
            text = primary
            cssNoOptionalLigatures()
            maxLines = 1
        }
        lineBox(ctx, name, bodySize, 1.6f, gecko = true)
        texts.addView(name, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val support = secondary?.let { value ->
            val tint = if (notFound) theme.color("ha-color-on-warning-normal") else theme.secondaryTextColor
            recorderText(ctx, smallSize, tint).apply {
                text = value
                maxLines = 1
                lineBox(ctx, this, smallSize, 1.6f, gecko = true)
                texts.addView(this, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
        val row = SourceRow(name, support).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val inset = if (support == null) 0 else ctx.px(12f)
            setPadding(ctx.recorderPx(16f), inset, ctx.recorderPx(16f), inset)
            minimumHeight = ctx.recorderPx(ROW)
            if (notFound) setBackgroundColor(theme.color("ha-color-fill-warning-quiet-resting"))
        }
        val iconColor = theme.color("ha-color-on-neutral-normal")
        row.addView(MdiIconView(ctx.context).apply { setIcon(if (external && !notFound) "mdi:chart-line" else MdiIcons.resolveIconName(null, iconState(id)), iconColor) },
            LayoutParams(ctx.recorderPx(24f), ctx.recorderPx(24f)))
        row.addView(texts, LayoutParams(0, WRAP_CONTENT, 1f).apply {
            // The name begins 72px from the pane edge, plus the group's border.
            marginStart = ctx.recorderPx(72f) - 2 * ctx.recorderPx(16f) - ctx.recorderPx(24f)
        })
        // HA's label: `ui.common.remove` alone.
        row.addView(control(iconButton("mdi:close", theme.primaryTextColor, HaText.ui("ui.common.remove"), 32f) { onRemove(id) }),
            LayoutParams(ctx.recorderPx(32f), ctx.recorderPx(32f)))
        return row
    }

    /**
     * One line gets at least 56px. Two inherit 1.6 line height with 12 px above and below, 65.6 CSS px. At hdpi
     * the two lines take 62.4 device px together, where rounding each one separately gives 34 + 29.
     */
    private inner class SourceRow(private val name: TextView, private val support: TextView?) :
        MirrorLinearLayout(ctx.context), FractionalHeight {
        private val dp = ctx.dp
        private val first = GeckoSnap.lineAu(name.paint, dp)
        private val second = support?.let { GeckoSnap.lineAu(it.paint, dp) } ?: 0
        private val heightAu = maxOf(Math.round(ROW * 60), first + second + if (support == null) 0 else 24 * 60)

        override fun fractionalHeight() = heightAu.toFloat() / GeckoSnap.perPx(dp)

        override fun placeAt(exactTop: Float, top: Int) {
            val origin = GeckoSnap.au(exactTop - top, dp)
            val labels = name.parent as View
            val start = origin + (heightAu - first - second) / 2
            fun place(label: TextView, y: Int, line: Int) {
                label.baselineAt(GeckoSnap.snap(y + GeckoSnap.baselineInLine(label.paint, line, dp), dp) - labels.top)
            }
            place(name, start, first)
            if (support != null) place(support, start + first, second)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child !== labels) child.offsetTopAndBottom(GeckoSnap.centeredTop(origin, heightAu, child.height, dp) - child.top)
            }
        }
    }

    /**
     * `computeEntityPickerDisplay`: the entity's own name (else its device's, else its id) and, under it, the area,
     * parent device and device, omitting the device if already shown above. Without a state, the id alone.
     */
    private fun pickerDisplay(id: String): Pair<String, String?> {
        val s = ctx.store[id] ?: return statistics.display(id) ?: (id to null)
        val parts = HaDisplay.nameParts(id, s.friendlyName ?: id)
        val primary = parts.entity ?: parts.device ?: id
        val secondary = listOfNotNull(parts.area, parts.parentDevice, if (parts.entity != null) parts.device else null)
            .joinToString(HaDisplay.contextSeparator).ifEmpty { null }
        return primary to secondary
    }

    private fun selectedKeys(kind: RecorderFilterView.Kind) = when (kind) {
        RecorderFilterView.Kind.TYPE -> query.filters.types
        RecorderFilterView.Kind.INTEGRATIONS -> query.filters.integrations
        RecorderFilterView.Kind.CAUSES -> query.filters.causes
    }

    private fun changed(kind: RecorderFilterView.Kind, keys: List<String>) = when (kind) {
        RecorderFilterView.Kind.TYPE -> query.filters.copy(types = keys)
        RecorderFilterView.Kind.INTEGRATIONS -> query.filters.copy(integrations = keys)
        RecorderFilterView.Kind.CAUSES -> query.filters.copy(causes = keys)
    }

    /** A filter's closed `ha-expansion-panel` (`left-chevron`): 48 px, 8 px in, the chevron, a medium label. */
    private fun filterHeader(label: String, count: Int, kind: RecorderFilterView.Kind): View {
        val row = MirrorLinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.recorderPx(8f), 0, ctx.recorderPx(8f), 0)
            isClickable = true
            contentDescription = label
            setOnClickListener {
                if (disabled) return@setOnClickListener
                // HA keeps both filter elements mounted. Only the search survives collapse.
                // Expanded Type parents come from the current selection on the next open.
                val previous = filterView?.state ?: filterState
                if (previous != null) searches = searches + (previous.kind to previous.search)
                filterState = if (previous?.kind == kind) null
                    else RecorderFilterView.State.open(kind, selectedKeys(kind), searches[kind].orEmpty())
                filterView = null
                build()
            }
        }
        val chevron = if (filterState?.kind == kind) "mdi:chevron-up" else "mdi:chevron-down"
        row.addView(MdiIconView(ctx.context).apply { setIcon(chevron, theme.primaryTextColor) },
            LayoutParams(ctx.recorderPx(24f), ctx.recorderPx(24f)).apply { marginEnd = ctx.recorderPx(8f) })
        val text = recorderText(ctx, bodySize, theme.primaryTextColor, ctx.pageWeight(PageWeight.MEDIUM)).apply { this.text = label }
        lineBox(ctx, text, bodySize, 1.6f, gecko = true)
        row.addView(text, sourceLabelParams(text))
        if (count > 0) {
            row.addView(filterBadge(ctx, count), LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.recorderPx(8f) })
            row.addView(View(context), LayoutParams(0, 1, 1f))
            val clear = HaText.ui("ui.components.subpage-data-table.clear_filter")
            row.addView(control(iconButton("mdi:filter-variant-remove", theme.primaryTextColor, clear, 48f) {
                if (!disabled) onFilters(changed(kind, emptyList()))
            }),
                LayoutParams(ctx.recorderPx(48f), ctx.recorderPx(48f)).apply { marginEnd = ctx.recorderPx(8f) })
        }
        return row
    }

    companion object {
        /** `--ha-filter-pane-width` as the History panel sets it, CSS px. */
        const val WIDTH = 340f

        /** A disabled control's opacity (`--ha-button-disabled-opacity`, webawesome's disabled). */
        const val DISABLED_ALPHA = 0.5f

        /** A target row: `ha-list-item-base`'s 56 px at least. */
        const val ROW = 56f
    }
}
