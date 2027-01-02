/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.roundToInt

/**
 * A subview's toolbar, as HA's `hui-root` draws it (frontend 20261125.1): its back arrow, which goes the way HA's does
 * ([subviewBack]), and the view's title. It shows with the kiosk's header hidden too (#1001): the kiosk's CSS keeps
 * HA's subview toolbar for the same reason (engine-gecko's content.js, `HUI_CSS`), so a panel that opens a subview can
 * always leave it. The kiosk hides the action items. Otherwise the row has the same actions as the main toolbar.
 *
 * HA's geometry: `.toolbar` is `--header-height` (56 px) tall with 12 px padding (4 px when narrow, a viewport up to
 * 870 px wide), on `--app-header-background-color` in `--app-header-text-color`, with its `--app-header-border-bottom`
 * (HA's theme: `1px solid var(--divider-color)`) inside those 56 px (`box-sizing: border-box`); the arrow is a 48 px
 * `ha-icon-button` around a 24 px `mdi:arrow-left` (`mdi:arrow-right` in RTL, `ha-icon-button-arrow-prev.ts`);
 * `.main-title` starts `--ha-space-6` (24 px; narrow `--ha-space-2`, 8 px) after it, in the body font at
 * `--ha-font-size-xl` (20 px), weight 400, on one line with an ellipsis.
 *
 * HA's native summary panels ([StrategyPanels.SINGLE]) draw their view with `ha-top-app-bar-fixed`: the same geometry,
 * keeping 12 px (`--ha-space-3`) section padding when narrow, showing the back arrow with `?historyBack` and
 * `ha-menu-button` without it (hidden next to a docked sidebar or in a sidebar-free kiosk). It has a pencil for
 * administrators at its end, in the kiosk too: HA's page keeps it there ([HeaderActions.forView]). Its `.scrolled` shadow,
 * once the view scrolls, isn't drawn (#1893).
 */
internal fun VitroView.subviewBackRow(view: ViewConfig, ctx: VitroCardContext): View {
    val theme = headerTheme()
    val panel = drawnDashboard() in StrategyPanels.SINGLE
    val color = theme.headerText(panel)
    val height = ThemeResolver.parseDimensionDp(theme.vars["header-height"], 56f)
    val (borderCssPx, borderColor) = headerBorder(theme.vars["app-header-border-bottom"], theme.vars["divider-color"])
    val border = if (borderCssPx > 0f) (borderCssPx * dp).toInt().coerceAtLeast(1) else 0
    val backButton = MdiIconView(context).apply {
        setIcon(if (pageRtl(this@subviewBackRow)) "mdi:arrow-right" else "mdi:arrow-left", color)
        setPadding(px(12f), px(12f), px(12f), px(12f))
        contentDescription = HaText.ui("ui.common.back").ifEmpty { "Back" }
        isClickable = true
        setGuardedClickListener { if (!subviewBack(ctx.navigateReplace)) pageBack?.invoke() }
    }
    val sidebarToggle = if (panel) SidebarToggle(this, theme, panel = true) else null
    val size = theme.headerSize(true)
    val title = TextView(context).apply {
        text = view.title
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(context, 400, size, fontFamily = VitroFonts.familyFor(theme))
        // GeckoView keeps the f and i in a room name such as "Office" separate.
        if (optionalLigaturesMatter(text, typeface)) cssNoOptionalLigatures()
        gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this@subviewBackRow)) Gravity.RIGHT else Gravity.LEFT
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }
    val buttons = HeaderButtons(this, theme, panel)
    return SubviewToolbar(
        this, panel, border, borderColor, span(dp, 0f, height), backButton, sidebarToggle, title, buttons,
    ).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(headerBackground(theme))
        addView(backButton, LinearLayout.LayoutParams(px(48f), px(48f)))
        sidebarToggle?.let { addView(it, LinearLayout.LayoutParams(px(48f), px(48f))) }
        addView(title, LinearLayout.LayoutParams(0, (title.textSize * 1.6f).roundToInt(), 1f))
        addView(buttons, LinearLayout.LayoutParams(WRAP_CONTENT, px(48f)))
        syncNavigation(width = width)
    }
}

/**
 * `--app-header-border-bottom` as a width in CSS px and a color: `<width>px solid <color>`, else none (0). HA's theme
 * sets it to `1px solid var(--divider-color)`, which a theme that doesn't name it gets ([divider]: `--divider-color`).
 */
internal fun headerBorder(raw: String?, divider: String?): Pair<Float, Int> {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: "1px solid var(--divider-color)"
    val m = HEADER_BORDER.find(value) ?: return 0f to 0
    val colorText = m.groupValues[2].trim()
    val color = ThemeResolver.parseColor(if (CssVarCalls.nameAt(colorText) == "divider-color") divider else colorText)
    return if (color == null) 0f to 0 else m.groupValues[1].toFloat() to color
}

private val HEADER_BORDER = Regex("""^(\d+(?:\.\d+)?)px\s+solid\s+(.+)$""")

// Android floors a centered child's top. Gecko snaps a half-pixel top up, so reserve only
// whole pairs of divider pixels for centering. Both toolbar implementations draw the full rule.
internal fun toolbarBottomPadding(border: Int) = border - border % 2

/**
 * HA's `.toolbar` or `ha-top-app-bar-fixed`, its bottom border ([border] device px of [borderColor]) drawn inside its
 * height ([headerPx], `--header-height`). A subview's keeps hui-root's `.header` below the top inset
 * (`padding-top: inset-top`) and is taller by it (#2973 review), as the safe area [VitroView.contentHost] holds; a
 * strategy panel's waits for the panels' own (#2957).
 */
internal class SubviewToolbar(
    private val owner: VitroView,
    private val panel: Boolean,
    private val border: Int,
    borderColor: Int,
    private val headerPx: Int,
    internal val backButton: View,
    internal val sidebarToggle: SidebarToggle?,
    internal val titleView: TextView,
    private val buttons: HeaderButtons,
) : MirrorLinearLayout(owner.context) {
    private val paint = Paint().apply { color = borderColor }

    /** hui-root's .action-items, absent on a summary panel's ha-top-app-bar-fixed. */
    internal val actionsView: View? get() = buttons.takeUnless { panel }

    /** The top inset this was last measured with. */
    private var insetTop = 0

    init {
        minimumHeight = headerPx
        setWillNotDraw(border <= 0)
        // A strategy panel has fixed insets, even when rebuilt behind another page before layout.
        if (panel) setPaddingRelative(owner.px(12f), 0, owner.px(12f), toolbarBottomPadding(border))
    }

    /** Updates back-arrow vs menu-button visibility immediately when URL or sidebar dock changes. */
    fun refresh() {
        syncNavigation(width = width)
        requestLayout()
    }

    internal fun syncNavigation(width: Int) {
        val narrow = (width + owner.sidebar.inset) / owner.dp <= 870f
        syncNavigationForWidth(narrow)
    }

    private fun syncNavigationForWidth(narrow: Boolean) {
        val kioskNoSidebar = owner.hideHeader && owner.header.hideSidebar
        // In full kiosk, a page reached from another view keeps a back arrow so the user has a way out (#1001, #4870).
        val showBack = !panel || StrategyPanels.historyBack(owner.session?.pageUrl().orEmpty()) || (kioskNoSidebar && owner.hasPageBack())
        val showToggle = !showBack && !kioskNoSidebar && (!owner.header.dockedSidebarRendered || narrow || owner.header.hideSidebar)
        backButton.visibility = if (showBack) VISIBLE else GONE
        sidebarToggle?.visibility = if (showToggle) VISIBLE else GONE
        sidebarToggle?.follow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val narrow = (MeasureSpec.getSize(widthMeasureSpec) + owner.sidebar.inset) / owner.dp <= 870f
        if (!panel) {
            val side = owner.px(if (narrow) 4f else 12f)
            insetTop = owner.contentHost.safe.top
            setPaddingRelative(side, insetTop, side, toolbarBottomPadding(border))
            // setMinimumHeight asks for a layout every time: only on a change.
            if (minimumHeight != headerPx + insetTop) minimumHeight = headerPx + insetTop
        }
        syncNavigationForWidth(narrow)
        val actions = buttons.bind(narrow)
        (titleView.layoutParams as LayoutParams).apply {
            marginStart = owner.px(if (narrow) 8f else 24f)
            // ha-top-app-bar-fixed: the title's section and the actions' each have 12 px at their sides.
            marginEnd = if (panel && actions > 0) owner.px(24f) else 0
            resolveLayoutDirection(this@SubviewToolbar.layoutDirection)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    // A safe area that changes while this is shown: measured again (one built later reads it when it's measured).
    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        if (!panel && SafeArea.of(insets, this).top != insetTop) requestLayout()
        return super.onApplyWindowInsets(insets)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (border > 0) canvas.drawRect(0f, (height - border).toFloat(), width.toFloat(), height.toFloat(), paint)
    }
}
