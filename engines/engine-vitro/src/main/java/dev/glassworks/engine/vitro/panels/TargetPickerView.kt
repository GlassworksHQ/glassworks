/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.cards.DialogCorners
import dev.glassworks.engine.vitro.cards.dialogSurface
import dev.glassworks.engine.vitro.cards.HaBrandPictures
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.ScrollableFades
import dev.glassworks.engine.vitro.cards.borderNeutralQuiet
import dev.glassworks.engine.vitro.cards.fixedTextSize
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.stateColorBrightness
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.PageHorizontalScrollView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.typesIn
import dev.glassworks.ui.Inter
import kotlin.math.roundToInt

/**
 * HA's add-target picker (`ha-target-picker`'s `ha-generic-picker` → `ha-picker-combo-box`, frontend 20261125.1), over
 * the History panel (#1736). As `ha-generic-picker` opens it: a bottom sheet ([sheet]: `(max-width: 870px)` or
 * `(max-height: 500px)`, at most 600 px wide, `100dvh - 48px` tall, its 20 px corners and handle), else a popover
 * anchored under Add target ([anchor]: `min(400px, 100vw - 32px)` wide, at most `min(70vh, 400px)` tall, 8 px corners).
 *
 * Inside, `ha-picker-combo-box`: the search field ([TargetPickerItems] searches as HA does), the section chips
 * (Entities, Devices, Areas | Labels: one at a time narrows the list to its section), and the rows, each section's under
 * its title (`ha-section-title`), each row an `ha-combo-box-item` as `_renderRow` draws it. Picking a row hands its
 * target to [onPick]; a tap outside, or Back, closes it ([onClose]).
 *
 * The 32 px start slot holds state badges, colored app icons and brand images (even a broken image).
 * Plain SVG icons use 24 px. A device without a brand URL has no start slot.
 */
internal class TargetPickerView(
    private val ctx: VitroCardContext,
    private val sheet: Boolean,
    /** Add target's bounds in this view's parent, for the popover: its inline start and the bottom the popover hangs from. */
    private val anchor: android.graphics.Rect?,
    private val inputs: () -> TargetPickerItems.Inputs,
    private val onPick: (TargetPickerItems.Type, String) -> Unit,
    private val onClose: () -> Unit,
) : FrameLayout(ctx.context) {
    private val theme = ctx.theme
    private val surface = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    /** `wa-popover` uses `--ha-box-shadow-m`, drawn behind [surface] on software and hardware canvases alike. */
    private val popoverShadow = if (!sheet) {
        dev.glassworks.engine.vitro.cards.DialogShadow(
            theme.dark, ctx.dp, DialogCorners.menu(theme) * ctx.dp, medium = true,
        )
    } else null
    private var handleViewRef: View? = null
    private val searchFieldRef: View
    private val chipsContainerRef: View
    private val search: EditText
    private val chips = MirrorLinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
    private val list = object : ListView(ctx.context) {
        private val fades = ScrollableFades(this, ctx)

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            // The adapter keeps only visible rows. A whole row beyond either edge exceeds the fade threshold.
            if (childCount == 0) return fades.draw(canvas, 0, 0)
            val above = if (firstVisiblePosition > 0) Int.MAX_VALUE else listPaddingTop - getChildAt(0).top
            val below = if (lastVisiblePosition < count - 1) Int.MAX_VALUE
                else getChildAt(childCount - 1).bottom + listPaddingBottom - height
            fades.draw(canvas, above, below)
        }
    }

    /** Chrome views exposed internally for device parity region checks (#2122). */
    internal val sheetSurface: View get() = surface
    internal val handleView: View? get() = handleViewRef
    internal val searchField: View get() = searchFieldRef
    internal val chipsRow: View get() = chipsContainerRef
    internal val rowList: ListView get() = list
    private var brands: HaBrandPictures? = null
    private var section: TargetPickerItems.Type? = null
    private var rows: List<TargetPickerItems.Row> = emptyList()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 3
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is TargetPickerItems.Row.Title -> 0
            is TargetPickerItems.Row.Item -> 1
            is TargetPickerItems.Row.Nothing -> 2
        }
        override fun isEnabled(position: Int) = rows[position] is TargetPickerItems.Row.Item
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = when (val r = rows[position]) {
            is TargetPickerItems.Row.Title -> titleView(r.text)
            is TargetPickerItems.Row.Nothing -> nothingView(r.term)
            is TargetPickerItems.Row.Item -> itemView(r, highlighted = position == firstItem())
        }
    }

    init {
        // A tap outside closes the picker (the popover's light dismiss, the sheet's backdrop).
        isClickable = true
        setOnClickListener { onClose() }
        VitroAccess.notAControl(this)
        // The sheet's scrim: `--ha-dialog-scrim-backdrop-filter: brightness(68%)`, which over the opaque page is black at
        // 32 % on top. The popover has none.
        if (sheet) setBackgroundColor(0x52000000)
        surface.isClickable = true
        VitroAccess.notAControl(surface)
        surface.background = GradientDrawable().apply {
            val fill = color("card-background-color", theme.plainCardColor)
            setColor(if (sheet) dialogSurface(theme, wide = false, unfiltered = fill) else fill)
            if (sheet) cornerRadii = FloatArray(8) { if (it < 4) DialogCorners.sheet(theme) * ctx.dp else 0f }
            else {
                cornerRadius = DialogCorners.menu(theme) * ctx.dp
                // HA 20261125.1 wa.globals.ts:62–63 maps the popover border to the quiet neutral.
                setStroke(ctx.px(1f).coerceAtLeast(1), color("wa-color-surface-border", borderNeutralQuiet(ctx)))
            }
        }
        surface.clipToOutline = true
        if (!sheet) {
            val border = ctx.px(1f).coerceAtLeast(1)
            surface.setPadding(border, border, border, border)
            // DialogShadow skips hardware canvases before Android 9 (Platform.hasHardwareShapeShadows); keep elevation there.
            if (!dev.glassworks.platform.Platform.hasHardwareShapeShadows) surface.elevation = 8f * ctx.dp
        }
        val pad = ctx.px(if (sheet) 16f else 12f)
        if (sheet) {
            // ha-bottom-sheet centers the handle inside the first 16 px of the combo box's padding.
            val handle = View(ctx.context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 8f * ctx.dp
                    setColor(color("ha-bottom-sheet-handle-color", theme.dividerColor))
                }
            }
            handleViewRef = handle
            surface.addView(handle, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = ctx.px(6f) })
        }
        // `:host { padding-top: 16px }`, then `ha-input-search` (outlined) with its 12 or 16 px sides and 12 px under.
        val field = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 8f * ctx.dp
                setStroke(ctx.px(1f).coerceAtLeast(1), theme.primaryColor)
            }
            // One pixel of outline plus eight pixels inside it.
            val inset = (9f * ctx.dp).roundToInt()
            setPadding(inset, 0, inset, 0)
        }
        val fieldHeight = ctx.px(40f)
        val iconSize = ctx.px(18f)
        field.addView(MdiIconView(ctx.context).apply { setIcon("mdi:magnify", theme.primaryTextColor) },
            LinearLayout.LayoutParams(iconSize, iconSize).apply {
                // Gecko rounds an odd half-pixel inset down the page, as in the Sources filter.
                topMargin = (fieldHeight - iconSize) % 2
                marginEnd = ctx.px(4f)
            })
        search = TypingField(ctx.context).apply {
            background = null
            setPadding(0, 0, 0, 0)
            hint = HaText.ui("ui.common.search").ifEmpty { "Search" }
            setHintTextColor(theme.color("ha-color-neutral-60"))
            setTextColor(theme.primaryTextColor)
            // `ha-input-search`'s 14 px.
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(PageSize.M))
            isSingleLine = true
            // Align the editable value and hint without inserting a bidi mark into the search or IME offsets.
            if (rtlByHand(this)) gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            includeFontPadding = false
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            typeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
        }
        field.addView(search, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        field.typesIn(search)
        // `ha-input-search` (`with-clear`, `appearance="outlined"`): 24 px button with 18 px `mdi:close` while non-empty.
        val clearBtn = FrameLayout(ctx.context).apply {
            contentDescription = HaText.ui("ui.components.input.clear").ifEmpty { "Clear" }
            isClickable = true
            isFocusable = true
            visibility = GONE
            addView(
                MdiIconView(ctx.context).apply {
                    setIcon("mdi:close", theme.color("ha-color-text-secondary"))
                },
                LayoutParams(ctx.px(18f), ctx.px(18f), Gravity.CENTER),
            )
            setOnClickListener { search.setText("") }
        }
        field.addView(clearBtn, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)))
        searchFieldRef = field
        surface.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, fieldHeight).apply {
            setMargins(pad, ctx.px(if (sheet) 6f else 16f), pad, ctx.px(12f))
        })
        // `.sections`: the chips, 8 px apart, a separator before Labels.
        val chipsBox = PageHorizontalScrollView(ctx.context).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            addView(chips.apply { setPadding(pad, 0, pad, 0) })
        }
        chipsContainerRef = chipsBox
        surface.addView(chipsBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(12f) })
        buildChips()
        list.divider = null
        list.dividerHeight = 0
        list.selector = android.graphics.drawable.ColorDrawable(0)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            (rows.getOrNull(position) as? TargetPickerItems.Row.Item)?.let { onPick(it.type, it.target) }
        }
        surface.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(surface)
        // Enter, or the keyboard's Search: `_pickItem`, the one option there is, else the row search highlighted.
        search.setOnEditorActionListener { _, actionId, event ->
            val enter = actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (enter) pickActive()
            enter
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clearBtn.visibility = if (s.isNullOrEmpty()) GONE else VISIBLE
                refresh()
            }
        })
        refresh()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureBrands()
        // HA focuses the combo box. Back and Escape still pass through dispatchKeyEvent here.
        search.requestFocus()
    }

    private fun ensureBrands() {
        if (brands == null && rows.any { it is TargetPickerItems.Row.Item && it.brandDomain != null }) {
            brands = HaBrandPictures(ctx) { adapter.notifyDataSetChanged() }.also { it.start() }
        }
    }

    override fun onDetachedFromWindow() {
        brands?.close()
        brands = null
        super.onDetachedFromWindow()
    }

    /**
     * Back and Escape close the picker, as they close HA's popover and sheet, and never leave the panel under it. The
     * key reaches the picker while it, or its search field, has focus: MainActivity's Back runs only when no view took it.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onClose()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** The search typed so far (tests). */
    internal fun type(text: String) = search.setText(text)

    /** The rows shown now (tests). */
    internal val shownRows: List<TargetPickerItems.Row> get() = rows

    /** The icon and its color of [target]'s row (tests). */
    internal fun rowIcon(target: String): Pair<String, Int>? =
        rows.firstNotNullOfOrNull { (it as? TargetPickerItems.Row.Item)?.takeIf { r -> r.target == target } }?.let(::iconFor)

    /** Whether it opened as a bottom sheet, not a popover (tests). */
    internal val isSheet: Boolean get() = sheet

    /** Picks the row at [position], as a tap on it does (tests). */
    internal fun pick(position: Int) {
        if (picked) return
        picked = true
        list.performItemClick(null, position, position.toLong())
    }

    /** A row went to [onPick]: the picker is closing, and nothing picks twice. */
    private var picked = false

    /**
     * `_pickItem` (`ha-picker-combo-box`, Enter): the only option when there is one, else the highlighted row (the top
     * match while a search is typed, `_initializeSelectedIndex`); nothing without one. True when it picked.
     */
    internal fun pickActive(): Boolean {
        val options = rows.indices.filter { rows[it] is TargetPickerItems.Row.Item }
        val index = options.singleOrNull() ?: firstItem()
        if (index < 0) return false
        pick(index)
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        popoverShadow?.draw(canvas, surface)
        super.dispatchDraw(canvas)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val lp = surface.layoutParams as LayoutParams
        if (sheet) {
            lp.width = minOf(w, ctx.px(600f))
            lp.height = h - ctx.px(48f)
            lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            lp.leftMargin = 0
            lp.topMargin = 0
        } else {
            lp.width = minOf(ctx.px(400f), w - ctx.px(32f))
            // bottom-start: align the physical edge of Add target, then shift inside the 8 px viewport inset.
            lp.gravity = Gravity.TOP or Gravity.LEFT
            val a = anchor ?: android.graphics.Rect(ctx.px(16f), 0, w - ctx.px(16f), 0)
            val left = if (pageRtl(this)) a.right - lp.width else a.left
            lp.leftMargin = left.coerceIn(ctx.px(8f), (w - ctx.px(8f) - lp.width).coerceAtLeast(ctx.px(8f)))
            val place = popoverPlacement(h, a.top, a.bottom, ctx.px(16f), ctx.dp)
            lp.topMargin = place.first
            lp.height = place.second
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    companion object {
        /** Stands for the search in Home Assistant's sentence, to find where it goes. */
        private const val TERM = "\uE000"

        /**
         * Where `wa-popover` puts the picker for an anchor from [top] to [bottom] in a window [h] tall (`placement`
         * bottom-start, `flip`, `auto-size="vertical"` with [pad], 16 px): its body is as tall as its cap (`max-height:
         * min(70vh, 500px)`, `min(70vh, 400px)` up to 1000 px tall; it opens on the whole list, and `--body-min-height`
         * keeps that height while a search narrows it). Under the anchor when that fits, else over it when that fits,
         * else on the side with more room (floating-ui's `bestFit`), as tall as that side's room less [pad]. The top and
         * the height, in px.
         */
        fun popoverPlacement(h: Int, top: Int, bottom: Int, pad: Int, dp: Float): Pair<Int, Int> {
            val cap = minOf((h * 0.7f).toInt(), (dp * if (h / dp <= 1000f) 400f else 500f).toInt())
            val below = h - bottom - pad
            val above = top - pad
            return when {
                cap <= below -> bottom to cap
                cap <= above -> (top - cap) to cap
                below >= above -> bottom to below.coerceAtLeast(0)
                else -> (top - above) to above.coerceAtLeast(0)
            }
        }
    }

    private fun color(name: String, fallback: Int): Int =
        theme.vars[name]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) } ?: fallback

    /** `_renderSectionButtons`: a filter chip per section, the one on filled, a separator before Labels. */
    private fun buildChips() {
        chips.removeAllViews()
        val sections = listOf(
            TargetPickerItems.Type.ENTITY to "ui.components.target-picker.type.entities",
            TargetPickerItems.Type.DEVICE to "ui.components.target-picker.type.devices",
            TargetPickerItems.Type.AREA to "ui.components.target-picker.type.areas",
            null to "",
            TargetPickerItems.Type.LABEL to "ui.components.target-picker.type.labels",
        )
        for ((type, key) in sections) {
            if (type == null) {
                // `.separator`: 32 px tall in a 1 px border all round (`floor(dp)` per border as Gecko draws it).
                val border = ctx.px(1f).coerceAtLeast(1)
                chips.addView(View(ctx.context).apply { setBackgroundColor(borderNeutralQuiet(ctx)) },
                    LinearLayout.LayoutParams(2 * border, ctx.px(32f) + 2 * border).apply { marginStart = ctx.px(8f) })
                continue
            }
            val on = section == type
            val chip = recorderText(ctx, ctx.fixedTextSize(12.25f), theme.primaryTextColor, Inter.MEDIUM).apply {
                text = HaText.ui(key)
                gravity = Gravity.CENTER
                setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
                background = GradientDrawable().apply {
                    cornerRadius = 8f * ctx.dp
                    if (on) setColor(theme.color("ha-color-fill-primary-normal-hover"))
                    setStroke(ctx.px(1f).coerceAtLeast(1), color("outline-color", theme.dividerColor))
                }
                contentDescription = HaText.ui(key)
                isClickable = true
                setOnClickListener {
                    section = if (section == type) null else type
                    buildChips()
                    refresh()
                }
            }
            chips.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(32f)).apply { if (chips.childCount > 0) marginStart = ctx.px(8f) })
        }
    }

    private fun refresh() {
        rows = TargetPickerItems.rows(inputs(), search.text?.toString().orEmpty(), section)
        if (isAttachedToWindow) ensureBrands()
        adapter.notifyDataSetChanged()
        list.setSelection(0)
    }

    /** The row Enter would pick: the first while a search is typed (`_resetSelectedItem` then highlights it). */
    private fun firstItem(): Int = if (search.text.isNullOrEmpty()) -1 else rows.indexOfFirst { it is TargetPickerItems.Row.Item }

    /** `ha-section-title`: 4 px 16 px inside, bold, secondary, on the neutral quiet fill. */
    private fun titleView(text: String): View = recorderText(ctx, ctx.pageSize(PageSize.M), theme.secondaryTextColor, 700).apply {
        this.text = text
        lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f)
        setPadding(ctx.px(16f), ctx.px(4f), ctx.px(16f), ctx.px(4f))
        setBackgroundColor(theme.color("ha-color-fill-neutral-quiet-resting"))
        layoutParams = android.widget.AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    }

    /** `_renderRow` of nothing to pick: a row like the others that takes no tap, with "No target found for" and the search in bold (`_noTargetFoundLabel`). */
    private fun nothingView(term: String): View = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(ctx.px(16f), ctx.px(12f), ctx.px(16f), ctx.px(12f))
        minimumHeight = ctx.px(48f)
        layoutParams = android.widget.AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        val icon = MdiIconView(ctx.context).apply { setIcon(if (term.isEmpty()) "mdi:minus-box-outline" else "mdi:magnify", theme.secondaryTextColor) }
        // In a box of its own, as [itemView]'s.
        addView(FrameLayout(ctx.context).apply { addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER)) },
            LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply { marginEnd = ctx.px(16f) })
        val words = if (term.isEmpty()) HaText.ui("ui.components.target-picker.no_targets") else notFound(term)
        contentDescription = words.toString()
        addView(recorderText(ctx, ctx.pageSize(PageSize.M), theme.primaryTextColor).apply {
            text = words
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun notFound(term: String): CharSequence {
        val words = HaText.ui("ui.components.target-picker.no_target_found", "term" to TERM)
        val at = words.indexOf(TERM)
        if (at < 0) return words
        val quoted = "\u2018$term\u2019"
        return android.text.SpannableString(words.replaceRange(at, at + TERM.length, quoted)).apply {
            setSpan(dev.glassworks.engine.vitro.cards.MdTypefaceSpan(dev.glassworks.engine.vitro.ui.VitroFonts.typeface(ctx.context, 700, 14f)), at, at + quoted.length, 0)
        }
    }

    /**
     * `ha-combo-box-item` as `_renderRow` draws a target: 12 px over and under, 16 px sides, 16 px between its icon
     * (an entity's state icon, colored by state; an area's or floor's; a label's), its name over its context, and its
     * integration at the end. A child device's row, and an area's under its floor, are indented 48 px.
     */
    private fun itemView(r: TargetPickerItems.Row.Item, highlighted: Boolean): View {
        // An unassigned area has JSON null here. optString would turn that into the word "null".
        val indent = r.isChild || (r.type == TargetPickerItems.Type.AREA &&
            !(inputs().areas.optJSONObject(r.target)?.opt("floor_id") as? String).isNullOrEmpty())
        val row = if (indent) TreeRow(ctx, r.last) else MirrorLinearLayout(ctx.context)
        row.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(ctx.px(if (indent) 48f else 16f), ctx.px(12f), ctx.px(16f), ctx.px(12f))
            minimumHeight = ctx.px(if (r.secondary.isNullOrEmpty()) 48f else 64f)
            if (highlighted) setBackgroundColor(
                theme.color("ha-color-fill-neutral-quiet-hover"),
            )
            contentDescription = r.primary
            layoutParams = android.widget.AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        r.brandDomain?.let { brands?.icon(it) }?.let { image ->
            row.addView(image, LinearLayout.LayoutParams(ctx.px(32f), ctx.px(32f)).apply { marginEnd = ctx.px(16f) })
        }
        iconFor(r)?.let { (icon, tint) ->
            // Of the icons drawn here, state-badge wraps its 24 px SVG in a 32 px slot.
            val size = ctx.px(if (r.type == TargetPickerItems.Type.ENTITY) 32f else 24f)
            row.addView(FrameLayout(ctx.context).apply {
                addView(MdiIconView(ctx.context).apply { setIcon(icon, tint) }, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(size, size).apply { marginEnd = ctx.px(16f) })
        }
        val texts = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        val primaryH = ctx.pageSize(PageSize.M) * 1.6f * ctx.dp * theme.fontScale
        texts.addView(recorderText(ctx, ctx.pageSize(PageSize.M), theme.primaryTextColor).apply {
            text = r.primary
            maxLines = 1
            lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
        })
        r.secondary?.takeIf { it.isNotEmpty() }?.let { s ->
            texts.addView(recorderText(ctx, ctx.pageSize(PageSize.S), theme.secondaryTextColor).apply {
                text = s
                maxLines = 1
                // Stack from primary's exact bottom (22.4 px at 1x, 33.6 at 1.5x) so both baseline and combined height match GeckoView (#4908).
                lineBox(ctx, this, ctx.pageSize(PageSize.S), 1.6f, gecko = true, origin = primaryH - primaryH.roundToInt())
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        r.domainName?.takeIf { it.isNotEmpty() }?.let { d ->
            row.addView(recorderText(ctx, ctx.pageSize(PageSize.S), theme.secondaryTextColor).apply {
                text = d
                maxLines = 1
                // Center the domain's single line inside its own bottom-aligned slot.
                gravity = Gravity.CENTER_VERTICAL
                height = (ctx.pageSize(PageSize.S) * 1.6f * ctx.dp * theme.fontScale).roundToInt()
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.BOTTOM; marginStart = ctx.px(16f) })
        }
        return row
    }

    /** The row's icon and its color: what `_renderRow` puts in its start slot, or null for none (a device's brand). */
    private fun iconFor(r: TargetPickerItems.Row.Item): Pair<String, Int>? = when (r.type) {
        TargetPickerItems.Type.ENTITY -> {
            // `state-badge .stateObj=${item.stateObj}`: the entity's state from the picker's own list (HA's
            // `hass.states`), the dashboard's live one when it follows the entity.
            val s: EntityState? = ctx.store[r.target]
                ?: inputs().states[r.target]?.let { dev.glassworks.engine.vitro.data.EntityStore.stateOf(r.target, it) }
            // ha-target-picker passes no color to state-badge. Only lights opt into state color by
            // default. ha-combo-box-item sets --state-icon-color to the secondary text in its start slot.
            val tint = when {
                s?.state == "unavailable" -> HaStateColor.of(ctx, s) ?: theme.secondaryTextColor
                s?.domain == "light" -> stateColorBrightness(s,
                    HaStateColor.icon(ctx, s, hvacOverRgb = true, iconColor = theme.secondaryTextColor))
                else -> theme.secondaryTextColor
            }
            MdiIcons.resolveIconName(null, s ?: EntityState(r.target, "", emptyMap())) to tint
        }
        TargetPickerItems.Type.DEVICE -> null
        TargetPickerItems.Type.AREA -> (r.icon ?: "mdi:texture-box") to theme.secondaryTextColor
        TargetPickerItems.Type.FLOOR -> (r.icon ?: floorDefaultIcon(r.target)) to theme.secondaryTextColor
        TargetPickerItems.Type.LABEL -> (r.icon ?: "mdi:label") to theme.secondaryTextColor
    }

    /** `floorDefaultIcon` (`ha-floor-icon.ts`): levels 0 to 3 and -1 their floor icons, any other the house. */
    private fun floorDefaultIcon(floorId: String): String {
        val floor = inputs().floors.optJSONObject(floorId)
        val level = if (floor == null || floor.isNull("level") || !floor.has("level")) null else floor.optInt("level")
        return when (level) {
            0, 1, 2, 3 -> "mdi:home-floor-$level"
            -1 -> "mdi:home-floor-negative-1"
            else -> "mdi:home"
        }
    }
}

/** HA's ha-tree-indicator sits 4 px from inline start. Its 48 px SVG stretches vertically only. */
internal class TreeRow(private val ctx: VitroCardContext, private val last: Boolean) : MirrorLinearLayout(ctx.context) {
    // The mirrored icon and the connector occupy the original padding.
    init { clipToPadding = false }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ctx.theme.dividerColor
        style = Paint.Style.STROKE
        strokeWidth = 2f * ctx.dp
        pathEffect = DashPathEffect(floatArrayOf(strokeWidth, strokeWidth), 0f)
    }
    private val path = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val x = 28f * ctx.dp
        path.rewind()
        path.moveTo(x, 0f)
        path.lineTo(x, if (last) h / 2f else h.toFloat())
        path.moveTo(x, h / 2f)
        path.lineTo(40f * ctx.dp, h / 2f)
    }

    override fun dispatchDraw(canvas: Canvas) {
        canvas.save()
        if (pageRtl(this)) canvas.scale(-1f, 1f, width / 2f, 0f)
        canvas.drawPath(path, line)
        canvas.restore()
        super.dispatchDraw(canvas)
    }
}
