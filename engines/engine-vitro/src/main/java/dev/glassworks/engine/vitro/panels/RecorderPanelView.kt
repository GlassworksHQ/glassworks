/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.baselineAt
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.fixedTextSize
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.cards.onPrimaryNormal
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.EndRoom
import dev.glassworks.engine.vitro.ui.PageHorizontalScrollView
import dev.glassworks.engine.vitro.ui.RoomyScrollView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.blockDashboardFocus
import dev.glassworks.engine.vitro.ui.headerSurface
import dev.glassworks.engine.vitro.ui.headerText
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.nextChevron
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.toolbarBottomPadding

/** A recorder edge in CSS px, snapped at Gecko's actual scale (60/45 at 213 dpi). */
internal fun VitroCardContext.recorderPx(css: Float): Int = GeckoSnap.snap(Math.round(css * 60), dp)

internal val VitroCardContext.dateBarHeight: Int
    get() = recorderPx(2 * RecorderPanelView.HEADER) - recorderPx(RecorderPanelView.HEADER)

/** Shared navigation, date toolbar, source picker and empty state of ha-panel-history and ha-panel-logbook. */
internal abstract class RecorderPanelView(
    protected val ctx: VitroCardContext,
    protected var query: HistoryQuery,
    /** HA's frontend at [url] (a control the native panel leaves to it). */
    protected val onFrontend: (url: String) -> Unit,
    /** The panel's URL moved (previous or next): replaces the page's location, as HA's `navigate(…, {replace: true})`. */
    protected val onNavigate: (path: String) -> Unit,
    /** The back arrow (`back=1`). */
    protected val onBack: () -> Unit,
    /** HA's wide layout (wider than [NativePanels.NARROW_MAX_CSS]): the sources pane beside the results. */
    protected val wide: Boolean = false,
    /**
     * Why HA's frontend shows the panel at a path rather than Vitro ([NativePanels.frontendReason]), or null: a target
     * change the pane makes is routed as a navigation to its new URL is.
     */
    protected val reroute: (path: String) -> String? = { null },
    protected val worker: java.util.concurrent.Executor,
    restored: Restored? = null,
) : NativePanelView(ctx) {
    internal class Restored(val sourcesShown: Boolean, val pane: SourcesPaneView.State, val scrollY: Int)
    internal var saveSources: (RecorderEdit, (RecorderPreferences?) -> Unit) -> Unit = { _, done -> done(null) }
    private var saving = false
    private var deferredHandoff = false
    private val localeState = RecorderLocaleState(restored?.scrollY ?: 0)
    private var sourcesGeneration = 0
    private var selection = RecorderSources(query.entityIds, query.filters.types.size)
    protected val sourceIds get() = selection.ids
    protected val theme = ctx.theme
    protected val results = LinearLayout(ctx.context).apply { orientation = VERTICAL }
    private val rangeLabel: TextView
    private val toolbar = MirrorLinearLayout(ctx.context)
    private val toolbarBarView: View

    /** HA's safe area (#2957): ha-top-app-bar-fixed's bar ([topBar] and its row) and the content ([main]). */
    private var safe = dev.glassworks.engine.vitro.ui.SafeArea.NONE
    private lateinit var appBar: View
    private lateinit var appBarRow: View
    private var historyScroll: android.view.ViewGroup? = null
    private var scrollInset = 0

    /** What scrolls the panel's content, which takes the bottom inset: History's charts here, Logbook's list. */
    internal open val insetScroller: android.view.ViewGroup? get() = historyScroll

    /** Chrome views and loading state exposed internally for device parity (#2122). */
    override val isLoading: Boolean get() = loading
    internal val toolbarChromeView: View get() = toolbarBarView
    internal val sourcesPaneView: View? get() = (main.getChildAt(0) as? SourcesPaneView)?.takeIf { it.isShown }

    /** The date range pill, built once: [sources] lays the toolbar out again around it. */
    private val pill: LinearLayout by lazy { rangePill() }
    private val main = insetRow()

    private var toolbarChip: View? = null

    /**
     * Whether the history is loading (`_isLoading`): HA disables the pane, its chip and clear, the targets' remove and
     * Add target, and the toolbar's chip meanwhile.
     */
    protected var loading = false
        set(value) {
            if (field == value) return
            field = value
            applyLoading()
        }


    /** `_sourcesShown()`: `_showSources ?? !narrow`, the pane open on a wide screen until closed. */
    private var sourcesShown = restored?.sourcesShown ?: wide
    private var pendingPane: SourcesPaneView.State? = restored?.pane

    /**
     * The back arrow (`_showBack`): set once from `back=1` as HA's `firstUpdated` reads it, for the panel's life. The
     * URL drops `back` (HA removes it at once); the arrow stays an arrow whatever the range does after.
     */
    private val showBack = query.back
    private var menuButton: View? = null
    private var toggle: (() -> Unit)? = null
    override val sidebarPath get() = if (query.isLogbook) "logbook" else "history"

    override fun sidebar(owner: dev.glassworks.engine.vitro.ui.VitroView, docked: Boolean) {
        if (!showBack) menuButton?.visibility = if (docked) GONE else VISIBLE
        if (toggle == null) toggle = owner.sidebar::toggle
        val lp = layoutParams as FrameLayout.LayoutParams
        if (lp.marginStart == owner.sidebar.inset) return
        lp.marginStart = owner.sidebar.inset
        lp.resolveLayoutDirection(owner.layoutDirection)
        if (safe != dev.glassworks.engine.vitro.ui.SafeArea.NONE) applySafeArea()
    }

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        val area = dev.glassworks.engine.vitro.ui.SafeArea.of(insets, this)
        if (area != safe) {
            safe = area
            applySafeArea()
        }
        return super.onApplyWindowInsets(insets)
    }

    /**
     * ha-top-app-bar-fixed.ts (#2957): the bar below the top inset and taller by it, its row past the right inset and
     * past the left one where the sidebar reserves nothing (the panel's start margin is 0), the content padded the same,
     * and its bottom inset inside the scroll (padded, not clipped to it), so the last row ends above the bar.
     */
    private fun applySafeArea() {
        val reserved = (layoutParams as? FrameLayout.LayoutParams)?.marginStart ?: 0
        val left = if (reserved == 0) safe.left else 0
        appBar.layoutParams.height = ctx.recorderPx(HEADER) + safe.top
        appBar.setPadding(0, safe.top, 0, 0)
        appBarRow.setPadding(ctx.recorderPx(12f) + left, 0, ctx.recorderPx(12f) + safe.right, appBarRow.paddingBottom)
        main.setPadding(left, 0, safe.right, 0)
        insetScroller?.let { s ->
            s.setPadding(s.paddingLeft, s.paddingTop, s.paddingRight, s.paddingBottom - scrollInset + safe.bottom)
            scrollInset = safe.bottom
            s.clipToPadding = safe.bottom == 0 && endRoom?.px == 0
        }
        requestLayout()
    }

    private val endRoom by lazy { insetScroller?.let { (it as? RoomyScrollView)?.endRoom ?: EndRoom(it) { scrollInset } } }

    /** What the app draws over the bottom edge ([dev.glassworks.engine.vitro.ui.BottomCover]): the last row scrolls clear of it. */
    override fun applyBottomCover(area: android.graphics.Rect?) {
        endRoom?.cover(area)
    }

    /** A control went to HA's frontend: once its page covers the panel ([onVisibilityChanged]), the panel goes. */
    private var handedOff = false

    init {
        orientation = VERTICAL
        setBackgroundColor(theme.backgroundColor)
        appBar = topBar()
        addView(appBar, LayoutParams(MATCH_PARENT, ctx.recorderPx(HEADER)))
        // `.main`: the pane (wide, while shown), then `.content-column`: the toolbar over the results.
        main.orientation = HORIZONTAL
        addView(main, LayoutParams(MATCH_PARENT, 0, 1f))
        val column = LinearLayout(ctx.context).apply { orientation = VERTICAL }
        toolbar.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.recorderPx(16f), 0, ctx.recorderPx(16f), 0)
            clipChildren = false
            clipToPadding = false
        }
        rangeLabel = chipLabel(ctx)
        // HA's toolbar scrolls horizontally when the two controls cannot fit side by side.
        val bar = PageHorizontalScrollView(ctx.context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            clipChildren = false
            clipToPadding = false
            addView(toolbar, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        }
        // `.toolbar` is 56 px tall with `border-bottom: 1px solid var(--divider-color)` inside its box, matching
        // [topBar]. Keep clipping off so the Sources chip's `-4 px` filter-count badge isn't sliced.
        val barFrame = FrameLayout(ctx.context).apply {
            clipChildren = false
            clipToPadding = false
            addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(divider(), FrameLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1), Gravity.BOTTOM))
        }
        toolbarBarView = barFrame
        column.addView(barFrame, LayoutParams(MATCH_PARENT, ctx.dateBarHeight))
        // Logbook's virtualized list owns its scrolling. History scrolls the entire column of charts.
        val content = if (query.isLogbook) results else object : RoomyScrollView(ctx.context) { override val insetPx get() = scrollInset }.apply {
            isFillViewport = true
            val side = ctx.px(if (wide) 16f else 8f)
            results.setPadding(side, ctx.px(16f), side, ctx.px(16f))
            addView(results, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            historyScroll = this
        }
        column.addView(aroundResults(content), LayoutParams(MATCH_PARENT, 0, 1f))
        main.addView(column, LayoutParams(0, MATCH_PARENT, 1f))
        sources()
        showRange()
    }

    protected fun applyHistoryScroll() = localeState.applyScroll(historyScroll)
    protected fun rebuiltQuery(): HistoryQuery = query.copy(back = showBack)
    protected fun <T : RecorderPanelView> withSavedSources(panel: T): T = panel.also { it.saveSources = saveSources }

    protected fun snapshotForLocale(): Restored? {
        if (handedOff) return null
        if (saving) return localeState.defer()
        val raw = (main.getChildAt(0) as? SourcesPaneView)?.state ?: pendingPane ?: SourcesPaneView.State()
        return Restored(sourcesShown, raw.copy(filter = raw.filter?.copy(options = null)), localeState.scrollY(historyScroll))
    }

    /**
     * The sources as they are now: the pane beside the results (wide, while shown) with its 1 px end border, and the
     * toolbar's chip, which `ha-panel-history` leaves out while the pane shows on a wide screen.
     */
    private fun sources() {
        // What the pane drawn again keeps of the last one: its group open or not, its scroll.
        val kept = pendingPane?.also { pendingPane = null } ?: (main.getChildAt(0) as? SourcesPaneView)?.state ?: SourcesPaneView.State()
        while (main.childCount > 1) main.removeViewAt(0)
        if (wide && sourcesShown) {
            val pane = SourcesPaneView(ctx, query, sourcesLabel(), onClose = { showSources(false) }, onClear = { save(RecorderEdit.clear(query)) },
                onRemove = { id -> setTargets(removed(id)) }, onFrontend = { toFrontend() }, onAddTarget = ::openPicker,
                restored = kept, disabled = loading || saving, typeCount = selection.typeCount,
                typeClasses = selection.typeClasses,
                worker = worker, onFilters = { filters -> save(RecorderEdit.filters(query, filters)) })
            main.addView(pane, 0, LayoutParams(ctx.recorderPx(SourcesPaneView.WIDTH) - ctx.px(1f).coerceAtLeast(1), MATCH_PARENT))
            main.addView(divider(), 1, LayoutParams(ctx.px(1f).coerceAtLeast(1), MATCH_PARENT))
        }
        toolbar.removeAllViews()
        toolbarChip = if (wide && sourcesShown) null else sourcesChip().also {
            toolbar.addView(it, LayoutParams(WRAP_CONTENT, ctx.recorderPx(32f)).apply { marginEnd = ctx.recorderPx(16f) })
        }
        applyLoading()
        // 32 px step buttons plus the two separately snapped borders of ha-date-range-nav.
        toolbar.addView(pill, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    internal val highlight = PaneHighlight(main, theme.primaryColor, ctx.px(2f))

    /** The chip opens or closes the pane on a wide screen (`_toggleSources`); on a narrow one, HA's sheet. */
    private fun showSources(show: Boolean) {
        if (sourcesShown == show) return
        sourcesShown = show
        if (!show) highlight.clear()
        sources()
    }

    /** The targets less [id]'s entity (`remove-target-item`), its key dropped when empty. */
    private fun removed(id: String): Map<String, List<String>> =
        query.targets.mapValues { (k, v) -> if (k == "entity_id") v - id else v }.filterValues { it.isNotEmpty() }

    private fun setTargets(targets: Map<String, List<String>>) = save(RecorderEdit.targets(query, targets))

    /** A single edit owns the controls until the helper confirms the stored values or HA takes over. */
    private fun save(edit: RecorderEdit) {
        if (saving || handedOff) return
        saving = true
        applyLoading()
        val gen = sourcesGeneration
        saveSources(edit) { stored ->
            if (gen != sourcesGeneration || handedOff) return@saveSources
            // A lost reply can hide a successful write. URL targets would override HA's stored selection.
            if (stored == null) return@saveSources handOff(query.copy(targets = emptyMap()))
            val next = stored.applyTo(edit.next)
            if (deferredHandoff || reroute(next.path()) != null) return@saveSources handOff(next)
            val replace = query.targets != next.targets
            query = next
            if (replace) onNavigate(next.path())
            if (localeState.runDeferredRebuild(parent) { saving = false }) return@saveSources
            reload(refreshSources = true)
        }
    }

    private fun sourcesLabel(): String =
        if (query.targetCount > 0 || query.filters.filtersEntities) HaText.ui(if (query.isLogbook) "ui.panel.logbook.sources_count" else "ui.panel.history.sources_count", "count" to sourceIds.size)
        else HaText.ui(if (query.isLogbook) "ui.panel.logbook.sources" else "ui.panel.history.sources")

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        reload()
    }

    override fun onDetachedFromWindow() {
        detaching = true
        stop()
        detaching = false
        super.onDetachedFromWindow()
    }

    /** In [onDetachedFromWindow]: the parent may be walking its children to detach them all. */
    private var detaching = false

    /** Stops the history subscription, drops answers still on their way, and stops following the targets. */
    override fun stop() {
        sourcesGeneration++
        saving = false
        deferredHandoff = false
        localeState.clear()
        applyLoading()
        cancelLoad()
        // A picker still loading is dropped: its answer neither opens it nor hands off ([openPicker]).
        pickerLoad++
        pickerLoading = false
        closePicker()
        (main.getChildAt(0) as? SourcesPaneView)?.stopFilterLoad()
    }

    /** HA's add-target picker over the panel, while it shows. */
    private var picker: TargetPickerView? = null
    private var pickerLoading = false

    /** Counts picker loads: an answer to an earlier one, or one the panel stopped meanwhile, is dropped. */
    private var pickerLoad = 0

    /** The picker on screen (tests). */
    internal val shownPicker: TargetPickerView? get() = picker

    /**
     * Add target (`ha-target-picker`'s `ha-generic-picker`): HA's lists read ([TargetPickerData]), then the picker over
     * the panel, a bottom sheet where `ha-generic-picker` opens one (`(max-width: 870px)` or `(max-height: 500px)`),
     * else a popover under [button]. Without HA's lists, HA's frontend's picker.
     */
    private fun openPicker(button: View) {
        if (picker != null || pickerLoading) return
        pickerLoading = true
        val load = ++pickerLoad
        TargetPickerData.load(ctx, query.targets, logbook = query.isLogbook) { inputs ->
            // The panel stopped (left, or another page) while HA answered: nothing opens, not even HA's picker.
            if (load != pickerLoad || !isAttachedToWindow) return@load
            pickerLoading = false
            val host = parent as? android.view.ViewGroup ?: return@load
            // The pane closed meanwhile (its chip): Add target is gone, and with it the picker it asked for.
            if (!button.isAttachedToWindow || !isAncestorOf(button)) return@load
            if (inputs == null) { toFrontend(); return@load }
            val sheet = width / ctx.dp <= NativePanels.NARROW_MAX_CSS || height / ctx.dp <= 500f
            val rect = android.graphics.Rect(0, 0, button.width, button.height)
            host.offsetDescendantRectToMyCoords(button, rect)
            val view = TargetPickerView(ctx, sheet, rect, { inputs }, onPick = { type, id ->
                closePicker()
                setTargets(added(type, id))
            }, onClose = ::closePicker)
            picker = view
            (host as? VitroView)?.blockDashboardFocus(true)
            host.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    private fun closePicker() {
        val p = picker ?: return
        picker = null
        val host = p.parent as? android.view.ViewGroup ?: return
        if (host is VitroView) host.blockDashboardFocus(host.moreInfoOpen || host.sidebar.open || host.header.menu.open)
        // While the panel detaches its parent may be detaching every child: removing one then breaks that walk, so
        // the picker goes once it's done.
        if (!detaching) host.removeView(p)
        else android.os.Handler(android.os.Looper.getMainLooper()).post { if (p.parent === host) host.removeView(p) }
    }

    private fun isAncestorOf(v: View): Boolean {
        var p = v.parent
        while (p != null) { if (p === this) return true; p = p.parent }
        return false
    }

    /** `_targetPicked`: the targets with [id] added under its type's key, last. */
    private fun added(type: TargetPickerItems.Type, id: String): Map<String, List<String>> {
        val key = "${type.key}_id"
        val out = LinkedHashMap(query.targets)
        out[key] = (out[key].orEmpty() - id) + id
        return out
    }

    /** HA's frontend at the panel's URL, for a control the panel leaves to it. */
    protected fun toFrontend() {
        if (saving) deferredHandoff = true else handOff(query)
    }

    private fun handOff(next: HistoryQuery) {
        saving = false
        applyLoading()
        handedOff = true
        onFrontend(next.path())
    }

    /**
     * The engine hides the native view once HA's page has painted over it (the hand-off's curtain settled): a panel
     * that handed off then stops its history and leaves, this panel only (a later one isn't this one's to remove).
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!handedOff || changedView === this || visibility == VISIBLE) return
        stop()
        ctx.main.post { (parent as? android.view.ViewGroup)?.removeView(this) }
    }

    private fun reload(refreshSources: Boolean = false) {
        val gen = ++sourcesGeneration
        cancelLoad()
        val start = query
        RecorderSources.load(ctx, start, wide, worker) { resolved ->
            if (gen != sourcesGeneration || handedOff) return@load
            // The old pane still holds the previous selection. Release it only as we replace it.
            if (refreshSources) {
                saving = false
                if (deferredHandoff) return@load handOff(query)
                if (localeState.runDeferredRebuild(parent) {}) return@load
            }
            if (resolved == null) return@load toFrontend()
            val changed = refreshSources || selection != resolved || start.filters.active
            selection = resolved
            if (changed) sources()
            load()
        }
    }

    /** What holds the results' [scroller], and floats over it. Called as the panel is made. */
    protected open fun aroundResults(scroller: View): View = scroller

    protected abstract fun load()
    protected abstract fun cancelLoad()

    // --- The top bar ------------------------------------------------------------------------------------------------

    // The app bar and content have physical safe-area insets. Mirror only the space between them.
    private fun insetRow() = object : LinearLayout(ctx.context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            mirrorChildren(this, withinPadding = true)
        }
    }

    private fun topBar(): View {
        val fg = theme.headerText(panel = true)
        val bar = FrameLayout(ctx.context).apply { setBackgroundColor(theme.headerSurface()) }
        val border = ctx.px(1f).coerceAtLeast(1)
        val row = insetRow().apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // The divider is inside the row. Gecko snaps a half-pixel top up.
            setPadding(ctx.recorderPx(12f), 0, ctx.recorderPx(12f), toolbarBottomPadding(border))
        }
        appBarRow = row
        // `ha-menu-button` (the sidebar, HA's frontend's) or, for `back=1`, `ha-icon-button-arrow-prev`.
        val back = if (pageRtl(this)) "mdi:arrow-right" else "mdi:arrow-left"
        val lead = iconButton(if (showBack) back else "mdi:menu", fg,
            HaText.ui(if (showBack) "ui.common.back" else "ui.sidebar.sidebar_toggle")) {
            if (showBack) onBack() else toggle?.invoke() ?: toFrontend()
        }
        menuButton = lead
        row.addView(lead, LayoutParams(ctx.recorderPx(48f), ctx.recorderPx(48f)))
        val titleSize = ctx.pageSize(PageSize.XL)
        val title = recorderText(ctx, titleSize, fg).apply {
            text = HaText.ui(if (query.isLogbook) "panel.logbook" else "panel.history")
            maxLines = 1
        }
        // ha-top-app-bar-fixed .title uses the fixed header height as its line height.
        lineBox(ctx, title, HEADER / theme.fontScale, 1f, gecko = true)
        title.alignRecorderLine(ctx, chip = false)
        // ha-top-app-bar-fixed: .title has 24 px of inline-start padding, 8 px on a narrow panel.
        row.addView(title, LayoutParams(0, ctx.recorderPx(HEADER), 1f).apply { marginStart = ctx.recorderPx(if (wide) 24f else 8f) })
        row.addView(iconButton("mdi:dots-vertical", fg, HaText.ui("ui.common.menu")) { toFrontend() },
            LayoutParams(ctx.recorderPx(48f), ctx.recorderPx(48f)))
        bar.addView(row, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // `--app-header-border-bottom`: the divider along its bottom edge.
        bar.addView(divider(), FrameLayout.LayoutParams(MATCH_PARENT, border, Gravity.BOTTOM))
        return bar
    }

    private fun iconButton(icon: String, tint: Int, name: String, size: Float = 24f, onClick: () -> Unit): View = FrameLayout(ctx.context).apply {
        addView(MdiIconView(ctx.context).apply { setIcon(icon, tint) }, FrameLayout.LayoutParams(ctx.px(size), ctx.px(size), Gravity.CENTER))
        contentDescription = name
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    // --- The toolbar ------------------------------------------------------------------------------------------------

    private fun outline(radius: Float, fill: Int = 0): GradientDrawable = GradientDrawable().apply {
        cornerRadius = radius * ctx.dp
        setColor(fill)
        setStroke(ctx.px(1f).coerceAtLeast(1), outlineColor())
    }

    private fun outlineColor(): Int =
        theme.vars["outline-color"]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) } ?: theme.dividerColor

    /**
     * The toolbar's `ha-filter-pane-chip`, active with targets: on a wide screen it opens the pane, on a narrow one HA's
     * sources sheet (HA's frontend).
     */
    private fun sourcesChip(): View = sourcesChip(ctx, sourcesLabel(), query.targetCount > 0 || query.filters.active, query.filters.count) {
        if (loading) return@sourcesChip
        if (wide) showSources(true) else toFrontend()
    }

    private fun applyLoading() {
        // Keep date changes available while fetching results, but never navigate mid-edit.
        pill.alpha = if (saving) SourcesPaneView.DISABLED_ALPHA else 1f
        for (i in 0 until pill.childCount) pill.getChildAt(i).isEnabled = !saving
        val disabled = loading || saving
        (main.getChildAt(0) as? SourcesPaneView)?.setDisabled(disabled, saving)
        toolbarChip?.let {
            it.isEnabled = !disabled
            it.alpha = if (disabled) SourcesPaneView.DISABLED_ALPHA else 1f
        }
    }

    /** `ha-date-range-nav`: one pill of previous, the range (its calendar icon) and next, the range's borders between. */
    private fun rangePill(): LinearLayout {
        val pill = MirrorLinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = outline(10f)
            val pad = ctx.px(1f).coerceAtLeast(1)
            setPadding(pad, pad, pad, pad)
        }
        val previous = if (pageRtl(this)) "mdi:chevron-right" else "mdi:chevron-left"
        pill.addView(iconButton(previous, theme.primaryTextColor, HaText.ui("ui.common.previous"), 20f) { step(false) },
            LayoutParams(ctx.recorderPx(32f), ctx.recorderPx(32f)))
        pill.addView(divider(), LayoutParams(ctx.px(1f).coerceAtLeast(1), MATCH_PARENT))
        val range = MirrorLinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.recorderPx(8f), 0, ctx.recorderPx(16f), 0)
            clipToPadding = false
            isClickable = true
            setOnClickListener { toFrontend() }
        }
        range.addView(MdiIconView(ctx.context).apply { setIcon("mdi:calendar", theme.primaryTextColor) }, LayoutParams(ctx.recorderPx(18f), ctx.recorderPx(18f)))
        range.addView(rangeLabel)
        pill.addView(range, LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        pill.addView(divider(), LayoutParams(ctx.px(1f).coerceAtLeast(1), MATCH_PARENT))
        pill.addView(iconButton(nextChevron(this), theme.primaryTextColor, HaText.ui("ui.common.next"), 20f) { step(true) },
            LayoutParams(ctx.recorderPx(32f), ctx.recorderPx(32f)))
        return pill
    }

    /** `_formatRange(" – ")`: each end as `formatShortDateTimeWithConditionalYear`. */
    private fun showRange() {
        val now = ctx.now()
        val label = HaFormat.formatShortDateTimeWithConditionalYear(query.startMs, now) + " – " +
            HaFormat.formatShortDateTimeWithConditionalYear(query.endMs, now)
        rangeLabel.setChipText(ctx, label)
        // As on the Sources chip, snap the following edge without shrinking the text's drawing box.
        rangeLabel.layoutParams = sourceLabelParams(rangeLabel).apply { marginStart = ctx.recorderPx(8f) }
    }

    /** Previous or next: `shiftDateRange`, the URL replaced, the history asked for again. */
    private fun step(forward: Boolean) {
        if (saving) return
        val (s, e) = HistoryQuery.shift(query.startMs, query.endMs, forward)
        val next = query.copy(startMs = s, endMs = e, back = false)
        if (query.isLogbook && reroute(next.path()) != null) return handOff(next)
        query = next
        localeState.clearScroll()
        showRange()
        onNavigate(query.path())
        reload()
    }

    private fun divider(): View = View(ctx.context).apply { setBackgroundColor(theme.dividerColor) }

    /**
     * `_renderEmptyState`: `ha-empty-state`'s chart icon (64 px), its heading and description, and "Change sources",
     * centered in what the results leave.
     */
    protected fun showEmpty(hasTargets: Boolean) {
        loading = false
        results.removeAllViews()
        val col = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.px(16f), ctx.px(32f), ctx.px(16f), ctx.px(32f))
        }
        col.addView(MdiIconView(ctx.context).apply { setIcon(if (query.isLogbook) "mdi:text-box-outline" else "mdi:chart-box-outline", theme.secondaryTextColor) }, LayoutParams(ctx.px(64f), ctx.px(64f)))
        val headingSize = ctx.pageSize(PageSize.XL)
        val bodySize = ctx.pageSize(PageSize.M)
        val heading = recorderText(ctx, headingSize, theme.primaryTextColor, ctx.pageWeight(PageWeight.MEDIUM)).apply {
            text = HaText.ui(when {
                query.isLogbook -> "ui.panel.logbook.no_results_title"
                hasTargets -> "ui.panel.history.no_results_title"
                else -> "ui.panel.history.start_search_title"
            })
            gravity = Gravity.CENTER
        }
        lineBox(ctx, heading, headingSize, 1.2f)
        heading.maxWidth = ctx.px(EMPTY_TEXT_MAX)
        col.addView(heading, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(16f) })
        val description = recorderText(ctx, bodySize, theme.secondaryTextColor).apply {
            text = HaText.ui(when {
                query.isLogbook -> "ui.panel.logbook.no_results"
                hasTargets -> "ui.panel.history.no_results"
                else -> "ui.panel.history.start_search"
            })
            gravity = Gravity.CENTER
        }
        // `p` sets no `line-height`: HA's 1.6 (`--ha-line-height-normal`), its lines 22.4 px unrounded (#3099).
        lineBox(ctx, description, bodySize, 1.6f, cumulative = true)
        description.maxWidth = ctx.px(EMPTY_TEXT_MAX)
        col.addView(description, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(16f) })
        val change = recorderText(ctx, bodySize, onPrimaryNormal(ctx), ctx.pageWeight(PageWeight.MEDIUM)).apply {
            text = HaText.ui(if (query.isLogbook) "ui.panel.logbook.change_sources" else "ui.panel.history.change_sources")
            isClickable = true
            // `_openSources`: the pane on a wide screen (already open: `highlight()`), HA's sheet on a narrow one.
            setOnClickListener {
                val open = main.getChildAt(0) as? SourcesPaneView
                if (!wide) toFrontend() else if (open != null) highlight.over(open, main.getChildAt(1)) else showSources(true)
            }
        }
        lineBox(ctx, change, bodySize, 1.2f)
        // HA's `ha-button appearance="plain"`: its label centered in the button's 40 px.
        change.gravity = Gravity.CENTER
        col.addView(change, LayoutParams(WRAP_CONTENT, ctx.px(40f)).apply { topMargin = ctx.px(16f) })
        val descriptionLine = 1.6f * description.textSize
        results.addView(object : FrameLayout(ctx.context) {
            // `:host` centers `.content` (flex) at its exact height, the description's lines unrounded, and GeckoView
            // draws what's in it from that top, on the nearest device px. Centered at the whole-px height instead, the
            // heading was 2 to 3 device px low and "Change sources" 1 to 2 px high (#3099).
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                val exact = col.measuredHeight - description.measuredHeight + description.lineCount * descriptionLine
                // A column that doesn't fit (a short screen, a big text size) keeps FrameLayout's place, from the top.
                if (exact > height) return
                // GeckoView draws at the nearest device px, a half going down the page (GeckoSnap).
                val exactTop = (height - exact) / 2f
                val top = kotlin.math.floor(exactTop + 0.5f).toInt()
                col.offsetTopAndBottom(top - col.top)

                // Snap from the ends of the column. Only the button follows the unrounded description (#3138).
                val dp = ctx.dp
                val titleTop = GeckoSnap.au(exactTop + col.paddingTop + ctx.px(64f) + ctx.px(16f), dp)
                val titleLine = GeckoSnap.au(1.2f * heading.textSize, dp)
                heading.baselineAt(GeckoSnap.snap(titleTop + GeckoSnap.baselineInLine(heading.paint, titleLine, dp), dp) - top)
                val buttonTop = GeckoSnap.au(exactTop + exact - col.paddingBottom - change.height, dp)
                val buttonLine = GeckoSnap.au(1.2f * change.textSize, dp)
                change.baselineAt(GeckoSnap.centeredBaseline(buttonTop, GeckoSnap.au(change.height.toFloat(), dp), buttonLine, change.paint, dp) - top)
            }
        }.apply {
            addView(col, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** Whether the sources pane shows (tests). */
    internal val paneShown: Boolean get() = wide && sourcesShown

    /** The query the panel shows now (tests). */
    internal val shown: HistoryQuery get() = query

    companion object {
        /** `--header-height`. */
        const val HEADER = 56f

        /** The chips' label size, as HA's page draws it (`ha-assist-chip`'s label). */
        const val CHIP_TEXT = 12.25f

        /** `ha-empty-state`'s `.content`: 500 px at most, less its 16 px sides, for its text. */
        const val EMPTY_TEXT_MAX = 468f
    }
}

/**
 * `ha-filter-pane-chip`: the tune icon and [label] in an outlined chip (10 px corners), its container tinted while
 * [active] (`--ha-assist-chip-active-container-color`). The toolbar's, and the pane header's (always active).
 */
internal fun sourcesChip(ctx: VitroCardContext, label: String, active: Boolean, count: Int = 0, onClick: () -> Unit): View {
    val theme = ctx.theme
    val outline = theme.vars["outline-color"]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) } ?: theme.dividerColor
    val fill = if (!active) 0 else theme.vars["ha-assist-chip-active-container-color"]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) }
        ?: ((theme.primaryColor and 0x00FFFFFF) or (0x26 shl 24))
    val chip = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.recorderPx(8f), 0, ctx.recorderPx(16f), 0)
        clipToPadding = false
        // HA paints the outline over the active background (15% primary), including at the edge.
        background = GradientDrawable().apply {
            cornerRadius = 10f * ctx.dp
            setColor(fill)
        }
        foreground = GradientDrawable().apply {
            cornerRadius = 10f * ctx.dp
            setStroke(ctx.px(1f).coerceAtLeast(1), outline)
        }
        isClickable = true
        setOnClickListener { onClick() }
    }
    chip.addView(MdiIconView(ctx.context).apply { setIcon("mdi:tune-variant", theme.primaryTextColor) }, LinearLayout.LayoutParams(ctx.recorderPx(18f), ctx.recorderPx(18f)))
    val text = chipLabel(ctx).apply { setChipText(ctx, label) }
    chip.addView(text, sourceLabelParams(text).apply { marginStart = ctx.recorderPx(8f) })
    if (count == 0) return chip
    return MirrorFrameLayout(ctx.context).apply {
        clipChildren = false
        addView(chip, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        addView(filterBadge(ctx, count), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            marginEnd = -ctx.px(4f)
            topMargin = -ctx.px(4f)
        })
    }
}

private const val CHIP_LINE = 17.5f

private fun chipLabel(ctx: VitroCardContext) =
    recorderText(ctx, ctx.fixedTextSize(RecorderPanelView.CHIP_TEXT), ctx.theme.primaryTextColor).apply {
        alignRecorderLine(ctx, chip = true)
    }

/**
 * Gecko centers the label above a one-CSS-pixel border, snapped down to whole device pixels.
 * Keep both 56px bars in app units until the baseline is rounded, as for their outer edges.
 */
private fun TextView.alignRecorderLine(ctx: VitroCardContext, chip: Boolean) {
    val dp = ctx.dp
    val per = GeckoSnap.perPx(dp)
    val bar = Math.round(RecorderPanelView.HEADER * 60)
    val border = (60 / per).coerceAtLeast(1) * per
    val line = if (chip) Math.round(CHIP_LINE * ctx.theme.vitroFontScale * 60) else bar
    val top = (if (chip) bar else 0) + (bar - border - line) / 2
    val above = GeckoSnap.baselineInLine(paint, line, dp, scale = 60f / per / dp)
    val target = GeckoSnap.snap(top + above, dp)
    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        // Both chip containers center in the second bar. Keep any extra margin from the Sources pane.
        val box = parent as? View ?: return@addOnLayoutChangeListener
        val offset = if (chip) ctx.recorderPx(RecorderPanelView.HEADER) + (ctx.dateBarHeight - box.height) / 2 else 0
        baselineAt(target - offset)
    }
}

/** Assist chips use 0.875rem on a 1.25rem line. Each replacement needs its own line-height span. */
private fun TextView.setChipText(ctx: VitroCardContext, label: String) {
    text = label
    lineBox(ctx, this, ctx.fixedTextSize(RecorderPanelView.CHIP_TEXT), CHIP_LINE / RecorderPanelView.CHIP_TEXT, gecko = true)
}

/** The source names, date range and other recorder labels inherit HA's page direction, even for Latin names. */
internal fun recorderText(ctx: VitroCardContext, size: Float, color: Int, weight: Int = ctx.pageWeight(PageWeight.NORMAL)): TextView =
    cssText(ctx, size, color, weight).apply { (this as? GeckoCutText)?.pageParagraph = true }

/** Gecko snaps the end of an inline label to the nearest pixel. TextView rounds its
 * wrap-content width up. Keep that space for drawing and snap the following edge. */
internal fun sourceLabelParams(label: TextView): LinearLayout.LayoutParams {
    val advance = android.text.Layout.getDesiredWidth(label.text, label.paint)
    return LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
        marginEnd = Math.round(advance) - kotlin.math.ceil(advance).toInt()
    }
}

internal fun filterBadge(ctx: VitroCardContext, count: Int): TextView {
    val size = ctx.pageSize(PageSize.XS)
    val color = ThemeResolver.parseColor(ctx.theme.vars["text-primary-color"] ?: "#ffffff") ?: android.graphics.Color.WHITE
    return cssText(ctx, size, color, ctx.pageWeight(PageWeight.NORMAL)).apply {
        text = count.toString()
        // This is an unsigned decimal run in either layout direction. An RTL paragraph
        // gives it a different fractional origin even with centered gravity.
        textDirection = View.TEXT_DIRECTION_LTR
        gravity = Gravity.CENTER
        // Center the run before rounding its advance. Give Android the remaining whole pixels
        // on the right so the text plus padding still fits in the 16 CSS px minimum width.
        minWidth = ctx.px(16f)
        val digits = android.text.Layout.getDesiredWidth(text, paint)
        val padding = ctx.px(2f)
        val left = maxOf(padding, Math.round((minWidth - digits) / 2f))
        val right = maxOf(padding, minWidth - kotlin.math.ceil(digits).toInt() - left)
        setPadding(left, 0, right, 0)
        lineBox(ctx, this, size, 1.6f, gecko = true)
        background = GradientDrawable().apply {
            cornerRadius = 16f * ctx.dp
            setColor(ctx.theme.primaryColor)
        }
    }
}
