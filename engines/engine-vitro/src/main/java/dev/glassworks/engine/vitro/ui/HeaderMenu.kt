/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.DialogShadow
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.cards.withAlpha
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.roundToInt

/** The dashboard's ha-dropdown. The scrim takes outside taps and leaves the cards mounted underneath. */
internal class HeaderMenu(private val owner: VitroView) {
    private var overlay: HaDropdown? = null
    internal val surfaceView: View? get() = overlay?.surface
    val open get() = overlay != null

    fun close(): Boolean {
        val layer = overlay ?: return false
        overlay = null
        owner.removeView(layer)
        owner.blockDashboardFocus(owner.moreInfoOpen)
        layer.restoreTrigger()
        return true
    }

    fun show(anchor: View, entries: List<HeaderAction>, theme: ResolvedTheme) = with(owner) {
        close()
        val layer = HaDropdown(anchor, theme, initialHost = this) { close() }
        for (entry in entries) {
            layer.addItem(entry.icon, entry.label).setOnClickListener {
                close()
                header.invokeAction(entry)
            }
        }
        this@HeaderMenu.overlay = layer
        blockDashboardFocus(true)
        addView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        layer.focusFirst(theme.headerText())
    }
}

/** HA's bottom-end ha-dropdown (20261125.1), shared by the dashboard and More Info.
 * Web Awesome shifts the menu away from the viewport edge by at least 10 CSS px.
 * [Placement.Select] is `ha-control-select-menu`'s `placement="bottom"` (20261125.5): the menu is centred under the trigger
 * and at least as wide as it (`min-width: var(--control-select-menu-width)`), in either direction. */
internal class HaDropdown(
    private val anchor: View,
    private val theme: ResolvedTheme,
    initialHost: View? = null,
    private val placement: Placement = Placement.Overflow,
    private val close: () -> Unit,
) : ViewGroup(anchor.context) {
    sealed interface Placement {
        object Overflow : Placement // Header and camera menus use the last known inset if their trigger disappears.
        object Select : Placement
        object Start : Placement // Web Awesome defaults to bottom-start (media source and sound mode).
        object End : Placement // The completed-items action specifies bottom-end.
        data class MiniSource(val unit: Float) : Placement
    }

    private val sourceUnit = (placement as? Placement.MiniSource)?.unit
    private val dp = resources.displayMetrics.density
    private fun px(value: Float) = (value * dp).toInt()
    private val originalBackground = anchor.background
    private val originalSelected = anchor.isSelected
    private var selectedTrigger = false
    val triggerSelected: Boolean get() = selectedTrigger
    private val radius = ThemeResolver.parseDimensionDp(theme.vars["ha-border-radius-md"], 8f) * dp
    private val iconColor = theme.color("ha-color-on-neutral-normal")
    private val size = sourceUnit?.times(.35f) ?: theme.headerSize(false)
    private val itemInset = px(if (sourceUnit == null) size else 10f)
    private val itemRadius = (if (sourceUnit == null) 4f else 6f) * dp
    private val shadow = DialogShadow(theme.dark, dp, radius, theme.cardBackgroundColor, medium = true)
    private val rows = OptionList(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        val pad = px(if (sourceUnit == null) 5f else 4f)
        setPadding(pad, pad, pad, pad)
    }
    val surface = ScrollView(context).apply {
        background = GradientDrawable().apply {
            setColor(theme.cardBackgroundColor)
            cornerRadius = radius
            if (sourceUnit == null) setStroke(px(1f), theme.color("ha-color-border-neutral-quiet"))
        }
        addView(rows, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private val labels = mutableListOf<TextView>()
    private val origin = IntArray(2)
    private val trigger = IntArray(2)
    private val inset = px(10f)
    private var endInset = 0
    private var anchorLeft = 0
    private var anchorWidth = -1
    private var menuTop = 0
    private var anchorTree: ViewTreeObserver? = null
    private val followTrigger = ViewTreeObserver.OnGlobalLayoutListener {
        // The activity can finish resizing after the popup, or move the trigger without resizing it.
        if (updatePlacement()) requestLayout()
    }

    init {
        layoutDirection = anchor.layoutDirection
        // A toolbar breakpoint can replace the trigger before the overlay's first layout.
        // Keep its last valid inset in that case. A separate popup always uses its own origin.
        if (initialHost != null) updatePlacement(initialHost)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setOnClickListener { close() }
        addView(surface)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        if (placement != Placement.Overflow) close()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anchorTree = anchor.viewTreeObserver.also { it.addOnGlobalLayoutListener(followTrigger) }
    }

    override fun onDetachedFromWindow() {
        anchorTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(followTrigger)
        anchorTree = null
        super.onDetachedFromWindow()
    }

    // The popup window and its trigger need not share a window origin (system bars, split screen).
    private fun updatePlacement(layer: View = this): Boolean {
        if (!anchor.isAttachedToWindow) return false
        layer.getLocationOnScreen(origin)
        anchor.getLocationOnScreen(trigger)
        val left = trigger[0] - origin[0]
        val end = (if (pageRtl(this)) left else layer.width - left - anchor.width).coerceAtLeast(inset)
        val bottom = trigger[1] - origin[1] + anchor.height
        // A trigger that only changes width keeps its left edge in RTL (its end inset is that edge), yet a centred
        // menu's centre and least width follow it, so its width counts too.
        if (end == endInset && left == anchorLeft && bottom == menuTop && anchor.width == anchorWidth) return false
        endInset = end
        anchorLeft = left
        anchorWidth = anchor.width
        menuTop = bottom
        return true
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        updatePlacement()
        // The full-window layer's origin is final only at layout. Size the scrollable menu to the remaining space.
        fun atMost(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.AT_MOST)
        val rtl = pageRtl(this)
        // A live update can move the trigger past either edge. Off-screen space cannot fit more rows.
        val below = height - menuTop.coerceAtLeast(0) - inset
        var up = false
        fun measure(room: Int, least: Int, tall: Int) {
            surface.measure(atMost(room), atMost(tall))
            if (surface.measuredWidth < least) surface.measure(MeasureSpec.makeMeasureSpec(least, MeasureSpec.EXACTLY), atMost(tall))
        }
        val x = if (sourceUnit != null) {
            // dropdown.js positions the content box at physical right: 0 with 4px padding all round.
            measure(minOf(width, px(248f)), minOf(width, px(148f)), minOf(height, px(328f)))
            // Mini's absolute menu extends HA's scrollable page. The popup intercepts page gestures,
            // so reveal the same space on the dashboard before placing the list.
            val extent = px(2f) + surface.measuredHeight
            if (menuTop + extent > height) {
                anchor.requestRectangleOnScreen(Rect(0, 0, anchor.width, anchor.height + extent), true)
                updatePlacement()
            }
            (anchorLeft + anchor.width - surface.measuredWidth).coerceIn(0, width - surface.measuredWidth)
        } else if (placement != Placement.Overflow) {
            val room = width - 2 * inset
            val least = if (placement == Placement.Select) minOf(anchor.width, room) else 0
            // wa-popup's `flip` with `flip-fallback-strategy="best-fit"`: a menu that doesn't fit below the trigger opens
            // above it when there's more room there; then `auto-size="vertical"` fits it to that side, 10 px from the edge.
            measure(room, least, height - 2 * inset)
            val above = (menuTop - anchor.height).coerceAtMost(height) - inset
            up = surface.measuredHeight > below && above > below
            measure(room, least, if (up) above else below)
            val left = when {
                placement == Placement.Select -> anchorLeft + (anchor.width - surface.measuredWidth) / 2
                // START aligns left in LTR, END aligns left in RTL.
                (placement == Placement.Start) != rtl -> anchorLeft
                else -> anchorLeft + anchor.width - surface.measuredWidth
            }
            left.coerceAtMost(width - inset - surface.measuredWidth).coerceAtLeast(inset)
        } else {
            surface.measure(atMost(width - endInset - inset), atMost(below))
            if (rtl) endInset else width - endInset - surface.measuredWidth
        }
        val y = when {
            up -> menuTop - anchor.height - surface.measuredHeight
            sourceUnit != null -> menuTop + px(2f)
            else -> menuTop
        }.coerceIn(0, height - surface.measuredHeight)
        surface.layout(x, y, x + surface.measuredWidth, y + surface.measuredHeight)
        val shift = labelInset()
        for (label in labels) label.translationX = if (rtl) -shift else shift
    }

    // Web Awesome anchors the column to the popup's inline end. Android rounds wrap-content
    // widths up. Recover the subpixel remainder from the longest shaped line. A constrained
    // menu already uses all available space, so its ellipsized line determines the column.
    private fun labelInset(): Float {
        var column = 0
        var longest = 0f
        for (label in labels) {
            val line = label.layout ?: return 0f
            if (line.getEllipsisCount(0) > 0) return 0f
            column = maxOf(column, label.width)
            val run = kotlin.math.abs(line.getPrimaryHorizontal(line.getLineEnd(0)) - line.getPrimaryHorizontal(0))
            longest = maxOf(longest, run)
        }
        return (column - longest).coerceIn(0f, 1f)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) close()
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        shadow.draw(canvas, surface)
        super.dispatchDraw(canvas)
    }

    fun addItem(icon: String, label: String, danger: Boolean = false): View {
        val dangerColor = if (danger) theme.color("ha-color-on-danger-quiet") else null
        val item = if (danger) {
            rows.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            row(label, null, ActionRow(context, rows.childCount))
        } else row(label, null)
        // #icon ::slotted(*) has margin-inline-end: .75em. HA 20261125.1 leaves
        // --wa-font-size-smaller unset, so the slotted SVG inherits the item size.
        item.addView(MdiIconView(context).apply { setIcon("mdi:" + icon, dangerColor ?: iconColor) },
            LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginEnd = px(size * .75f) })
        item.addView(label(label, 400, dangerColor ?: theme.primaryTextColor, item).apply {
            labels.add(this)
            if (danger) {
                maxLines = 1
                transformationMethod = PageParagraph
            } else isSingleLine = true
        })
        rows.addView(item, LinearLayout.LayoutParams(MATCH_PARENT, px(40f)))
        return item
    }

    /**
     * One of `ha-control-select-menu`'s options (20261125.5): an `ha-dropdown-item` with only its label, which takes
     * the page's direction. On a right-to-left page it sits at the right and reads as an RTL paragraph, so "2. Cotton"
     * shows as "Cotton .2" (#3276). The [selected] one is `:host([selected])`: medium weight in `--primary-color` on
     * `--ha-color-fill-primary-quiet-resting`. HA doesn't add a check mark. An [icon] is `renderIcon`'s
     * `<span slot="icon">` (a climate mode feature's attribute icon, #3342): 24 px, `.75em` before the label, in
     * `--ha-color-on-neutral-normal`, a selected option's in `--primary-color` (`--icon-primary-color`).
     */
    fun addOption(label: String, selected: Boolean, icon: String? = null): View {
        val fill = when {
            !selected -> null
            sourceUnit != null -> 0x267f7f7f
            else -> theme.color("ha-color-fill-primary-quiet-resting")
        }
        val item = row(label, fill, OptionRow(context, rows.childCount, selected))
        // A plain group isn't in TalkBack's tree (`IMPORTANT_FOR_ACCESSIBILITY_AUTO` takes only actionable views), so
        // the list says it is, or its "list, N items" never reaches TalkBack.
        rows.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        item.isSelected = selected
        // Android lays the row out left to right on a panel (no supportsRtl), so the page's inline start is put by hand.
        if (pageRtl(this)) item.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
        val primary = selected && sourceUnit == null
        val text = label(label, if (primary) 500 else 400, if (primary) theme.primaryColor else theme.primaryTextColor, item).apply {
            maxLines = 1
            transformationMethod = PageParagraph
        }
        if (icon == null) item.addView(text) else {
            val glyph = MdiIconView(context).apply { setIcon(icon, if (primary) theme.primaryColor else if (sourceUnit != null) theme.primaryTextColor else iconColor) }
            // mini-media-player's own menu (dropdown.js) has its icons at the card's scale, 8 px from their names.
            val side = px(sourceUnit?.times(.6f) ?: 24f)
            val gap = px(if (sourceUnit != null) 8f else size * .75f)
            val lp = LinearLayout.LayoutParams(side, side)
            // The row lays out left to right, so a right-to-left page's icon goes after its label, at the right. The
            // label comes first, so it takes the weight: it gets only the room left beside the icon and its gap, its
            // text against them: a long one is cut on the side away from its icon, not the icon pushed out of the row.
            if (pageRtl(this)) {
                text.gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
                item.addView(text, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 1f))
                item.addView(glyph, lp.apply { leftMargin = gap })
            } else {
                item.addView(glyph, lp.apply { rightMargin = gap })
                item.addView(text)
            }
        }
        if (sourceUnit != null) item.minimumHeight = px(sourceUnit * .8f)
        rows.addView(item, LinearLayout.LayoutParams(MATCH_PARENT, if (sourceUnit != null) WRAP_CONTENT else px(40f)))
        return item
    }

    /** An `ha-dropdown-item`: 1em inline padding, [fill] (a selected item's) under the ripple, and the focus ring. */
    private fun row(label: String, fill: Int?, item: LinearLayout = LinearLayout(context)) = item.apply {
        contentDescription = label
        gravity = Gravity.CENTER_VERTICAL
        setPadding(itemInset, 0, itemInset, 0)
        isFocusable = true
        val rest = {
            background = fill?.let { GradientDrawable().apply { cornerRadius = itemRadius; setColor(it) } }
            applyHaRipple(this, itemRadius, theme.dark)
        }
        rest()
        // ha-dropdown-item :focus-visible paints the outline outside the row. A selected item keeps its fill
        // (`:host([selected])` comes after Web Awesome's `:host(:focus-visible)`).
        onFocusChangeListener = View.OnFocusChangeListener { row, focused ->
            if (focused) {
                row.foreground = null
                val ring = px(2f)
                row.background = InsetDrawable(GradientDrawable().apply {
                    // GradientDrawable measures the radius to the stroke center.
                    cornerRadius = itemRadius + ring / 2f
                    setColor(fill ?: theme.color("ha-color-fill-neutral-normal-resting"))
                    setStroke(ring, theme.color("ha-color-focus"))
                }, -ring)
            } else {
                row.isFocusableInTouchMode = false
                rest()
            }
            // InsetDrawable reports the outline as negative padding. Keep the 1em item inset.
            row.setPadding(itemInset, 0, itemInset, 0)
        }
    }

    private fun label(text: String, weight: Int, color: Int, item: View) = TextView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        ellipsize = TextUtils.TruncateAt.END
        this.text = text
        if (sourceUnit == null) textSize = size else setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
        cssTypeface = VitroFonts.typeface(context, weight, textSize / dp, fontFamily = VitroFonts.familyFor(theme))
        setTextColor(color)
        // Gecko centers the CSS line box before snapping the baseline.
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val fm = paint.fontMetrics
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, textSize, item.height.toFloat())
            translationY = (above.roundToInt() - baseline - top).toFloat()
        }
    }

    fun focusFirst(triggerColor: Int) {
        selectTrigger(triggerColor)
        focusFirstRow()
    }

    fun selectTrigger(triggerColor: Int) {
        // ha-dropdown.showMenu selects its trigger. ha-icon-button uses currentColor at 10%.
        selectedTrigger = true
        anchor.isSelected = true
        val fill = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            // Drawable alpha would modulate 255 down to 25 instead of the CSS 26.
            setColor(withAlpha(triggerColor, .1f))
        }
        // The media button has its own quiet background under ha-button::after.
        anchor.background = if (placement == Placement.Start && originalBackground != null) {
            LayerDrawable(arrayOf(originalBackground, fill))
        } else fill
    }

    /** Web Awesome shows the first item's focus ring on keyboard opens. A tap leaves the rows unfocused. */
    fun focusFirstRow() {
        if (anchor.isInTouchMode) return
        (rows.getChildAt(0)?.takeIf { it.isEnabled } ?: this).apply {
            isFocusableInTouchMode = true
            requestFocus()
        }
    }

    /**
     * The options' list for TalkBack, as the PopupMenu it replaces read: a list of so many items, one of them selected.
     * The to-do action has no selection. Header and camera menus stay plain groups.
     */
    private inner class OptionList(context: android.content.Context) : LinearLayout(context) {
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (placement == Placement.Overflow) return
            info.className = "android.widget.ListView"
            val mode = if (placement == Placement.End) AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_NONE
                else AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE
            info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(childCount, 1, false, mode)
        }
    }

    /** A menuitem belongs to the collection but has no checked state. */
    private class ActionRow(context: android.content.Context, private val index: Int) : MirrorLinearLayout(context) {
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(index, 1, 0, 1, false, false)
        }
    }

    /** One option for TalkBack: item [index] of the list, checkable, and checked and selected when it's the [selected] one. */
    private class OptionRow(context: android.content.Context, private val index: Int, private val selected: Boolean) : LinearLayout(context) {
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.CheckedTextView"
            info.isCheckable = true
            info.isChecked = selected
            info.isSelected = selected
            info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(index, 1, 0, 1, false, selected)
        }
    }

    fun restoreTrigger() {
        if (selectedTrigger) {
            anchor.isSelected = originalSelected
            anchor.background = originalBackground
        }
        if (anchor.isShown && !anchor.isInTouchMode) anchor.requestFocus()
    }
}
