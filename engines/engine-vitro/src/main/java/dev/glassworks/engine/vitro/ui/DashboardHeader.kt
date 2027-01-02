/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.FrontendLinks
import dev.glassworks.engine.vitro.navigationPath
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeDefaults
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The title or tab group in hui-root's toolbar (frontend 20261125.1). Subviews own their back row. */
internal class DashboardHeader(private val owner: VitroView) : FrameLayout(owner.context) {
    private val dp get() = owner.dp
    private fun px(value: Int) = (value * dp).roundToInt()
    val menu = HeaderMenu(owner)
    var invokeAction: (HeaderAction) -> Unit = {}
    /** Home's one-time welcome below this header. */
    val welcome = HomeWelcome(owner)
    /** "Assign area" on Home's Other devices ([HeaderAction.ASSIGN_AREA]). */
    var assignArea: (deviceId: String) -> Unit = {}
    var yamlDashboard: () -> Boolean = { false }
    var yamlResources = false
        private set
    private var resourceSession: VitroSession? = null
    private var resourceGeneration = 0
    var hideSidebar = true

    /** Home Assistant's sidebar can be opened here, so its settings are in reach (the parity run says so for its pictures). */
    internal var sidebarInView: () -> Boolean = { !hideSidebar }
    var dockedSidebarRendered = false
        set(value) {
            field = value
            requestLayout()
        }
    private var actions: HeaderButtons? = null
    private var navigation: View? = null
    val isEnergyPanel get() = owner.drawnDashboard() == EnergyPanel.PANEL
    val hasBackArrow get() = isEnergyPanel && owner.session?.pageUrl()?.let(StrategyPanels::historyBack) == true
    private val kioskBack get() = isEnergyPanel && owner.hideHeader && hideSidebar && owner.hasPageBack()

    /** ha-panel-energy supplies hui-root with a backPath even on cold entry. */
    fun back() {
        if (!hasBackArrow) return
        val session = owner.session ?: return
        val url = session.pageUrl()
        val path = url?.let { FrontendLinks.queryParams(it).firstOrNull { param -> param.first == "backPath" }?.second }
        val target = path?.let { navigationPath(it, url) ?: it }
        session.navigateReplace(sameOriginPath(target, owner.haOrigin()) ?: "/")
    }
    internal val navigationView: View? get() = navigation
    internal val actionsView: View? get() = actions
    private val rule = Paint()
    private var border = 0
    private var title: TextView? = null
    private var strip: TabScroll? = null
    private var config: DashboardConfig? = null
    private var theme: ResolvedTheme? = null
    private var backArrow = false
    private var byHandRtl = false
    private var words = -1L
    private var rtl = false

    init { visibility = GONE }

    /** hui-root.ts:746. A hidden header doesn't need the separate resource mode request. */
    fun readResourceMode(reconnected: Boolean = false) {
        if (reconnected) {
            resourceSession = null
            resourceGeneration++
            yamlResources = false
        }
        val session = owner.session ?: return
        if (owner.hideHeader || isEnergyPanel || owner.dashboard == null || resourceSession === session) return
        resourceSession = session
        val generation = ++resourceGeneration
        yamlResources = false
        session.callWs(org.json.JSONObject().put("type", "lovelace/info")) { success, result, _ ->
            if (success && (result as? org.json.JSONObject)?.opt("resource_mode") == "yaml") {
                owner.post {
                    if (owner.session === session && generation == resourceGeneration) {
                        yamlResources = true
                        owner.refreshHeader()
                    }
                }
            }
        }
    }

    /** [gone]: the dashboard goes with it. Without it the same one is built again, which is no opening for the [welcome]. */
    fun clear(gone: Boolean = false) {
        menu.close()
        if (gone) welcome.close()
        if (childCount == 0 && visibility == GONE && config == null) return
        removeAllViews()
        navigation = null
        actions = null
        config = null
        title = null
        strip = null
        theme = null
        backArrow = false
        byHandRtl = false
        visibility = GONE
    }

    fun show(dashboard: DashboardConfig, selected: Int, style: ResolvedTheme) {
        val wantBack = hasBackArrow || kioskBack
        if ((owner.hideHeader && !isEnergyPanel) || dashboard.views.getOrNull(selected)?.subview == true) {
            if (visibility != GONE) visibility = GONE
            return
        }
        val isRtl = pageRtl()
        val wantHandRtl = rtlByHand(this)
        if (config !== dashboard || theme != style || words != HaText.version || rtl != isRtl || backArrow != wantBack || byHandRtl != wantHandRtl) {
            clear()
            config = dashboard
            theme = style
            backArrow = wantBack
            byHandRtl = wantHandRtl
            words = HaText.version
            rtl = isRtl
            setBackgroundColor(headerBackground(style))
            val (size, color) = headerBorder(style.vars["app-header-border-bottom"], style.vars["divider-color"])
            border = if (size > 0f) (dp * size).toInt().coerceAtLeast(1) else 0
            rule.color = color
            val barHeight = span(dp, 0f, ThemeResolver.parseDimensionDp(style.vars["header-height"], 56f))
            layoutParams = layoutParams.apply { height = barHeight }
            navigation = (if (wantBack) owner.headerButton(HeaderAction.BACK, style) { if (hasBackArrow) back() else owner.pageBack?.invoke() } else SidebarToggle(owner, style)).also {
                addView(it, LayoutParams(px(48), px(48), Gravity.START or Gravity.CENTER_VERTICAL))
            }
            actions = HeaderButtons(owner, style).also {
                addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, px(48), Gravity.END or Gravity.CENTER_VERTICAL))
            }
            if (dashboard.views.count { !it.subview } > 1) {
                val scroll = TabScroll(context)
                strip = scroll
                addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, barHeight))
                scroll.addControls(this, headerBackground(style), style.headerText(), px(21))
                dashboard.views.forEachIndexed { i, view ->
                    if (!view.subview) scroll.row.addView(tab(i, view, style), LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, barHeight))
                }
            } else {
                val label = text(style, style.headerSize(true), 400).apply {
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this@DashboardHeader)) Gravity.RIGHT else Gravity.LEFT
                }
                title = label
                addView(label, LayoutParams(LayoutParams.MATCH_PARENT, (label.textSize * 1.6f).roundToInt(), Gravity.CENTER_VERTICAL))
            }
        }
        visibility = VISIBLE
        val first = dashboard.views.firstOrNull()?.raw
        title?.text = if (first != null && !first.isNull("title")) first.optString("title")
            else owner.panelTitle()?.let { HaText.ui("panel.$it").ifEmpty { it } }.orEmpty()
        val user = owner.currentUserId()
        strip?.select(selected) { i -> dashboard.views[i].tabHiddenFor(user) }
    }

    /** HA's safe area (#2957): this header's top, and the toolbar's ends. */
    private var safe = SafeArea.NONE

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        val area = SafeArea.of(insets, this)
        if (area != safe) {
            safe = area
            requestLayout()
        }
        return super.onApplyWindowInsets(insets)
    }

    // HA's --app-header-border-bottom sits inside --header-height. The tab group stretches the full width.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val narrow = (MeasureSpec.getSize(widthMeasureSpec) + owner.sidebar.inset) / dp <= 870f
        val side = px(if (narrow) 4 else 12)
        val margin = if (title == null) 0 else px(if (narrow) 8 else 24)
        // ha-menu-button.ts: a wide dashboard with a docked sidebar needs no toggle, nor a sidebar-free kiosk.
        val toggle = backArrow || (!(owner.hideHeader && hideSidebar) && (!dockedSidebarRendered || narrow || hideSidebar))
        navigation?.visibility = if (toggle) VISIBLE else GONE
        (navigation as? SidebarToggle)?.follow()
        val trailing = actions?.bind(narrow) ?: 0
        ((title ?: strip)?.layoutParams as? LayoutParams)?.apply {
            marginStart = margin + if (toggle) px(48) else 0
            marginEnd = trailing
            resolveLayoutDirection(this@DashboardHeader.layoutDirection)
        }
        strip?.placeControls(if (toggle) px(48) else 0, trailing, pageRtl(this))
        // hui-root.ts (#2957, #5560): the toolbar below the top inset, clear of safe area on each side the sidebar doesn't reserve.
        val rtl = pageRtl(this)
        val left = if (owner.sidebar.inset == 0 || rtl) safe.left else 0
        val right = if (owner.sidebar.inset == 0 || !rtl) safe.right else 0
        setPadding(side + left, safe.top, side + right, if (title == null) 0 else toolbarBottomPadding(border))
        // Its height is --header-height exactly ([show]): the top inset is added to it, as the padding is.
        val exact = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        val height = if (safe.top > 0 && exact) MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightMeasureSpec) + safe.top, MeasureSpec.EXACTLY) else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!rtlByHand(this)) return
        val span = paddingLeft + (right - left) - paddingRight
        for (child in listOfNotNull(navigation, title ?: strip, actions)) {
            if (child.visibility == GONE) continue
            val to = span - child.right
            if (to != child.left) child.offsetLeftAndRight(to - child.left)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        // The active tab's own bottom border covers the toolbar divider.
        if (border > 0) canvas.drawRect(0f, (height - border).toFloat(), width.toFloat(), height.toFloat(), rule)
        super.dispatchDraw(canvas)
    }

    private fun text(style: ResolvedTheme, size: Float, weight: Int) = TextView(context).apply {
        if (rtlByHand(this@DashboardHeader)) {
            maxLines = 1
            transformationMethod = PageParagraph
        } else isSingleLine = true
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        cssTypeface = VitroFonts.typeface(context, weight, size, fontFamily = VitroFonts.familyFor(style))
        setTextColor(style.headerText())
    }

    private fun tab(index: Int, view: ViewConfig, style: ResolvedTheme): View {
        val content = view.tab { HaText.ui("ui.panel.lovelace.views.unnamed_view") }
        val row = MirrorLinearLayout(context).apply {
            gravity = Gravity.CENTER
            setPadding(px(16), 0, px(16), 0)
        }
        var advance = (row.paddingLeft + row.paddingRight).toFloat()
        content.icon?.let { name ->
            val icon = LinearLayout.LayoutParams(px(24), px(24))
            if (content.text != null) icon.marginEnd = px(8)
            row.addView(MdiIconView(context).apply { setIcon(name, style.headerText()) }, icon)
            advance += icon.width + icon.marginEnd
        }
        // hui-root.ts gives a text-only tab 18 px of top padding vs 16 with an icon.
        // The bottom padding is the same, moving the centered label down half the difference.
        if (content.icon == null) row.translationY = px(1).toFloat()
        content.text?.let {
            // ha-tab-group-tab inherits Web Awesome's action weight (wa.globals.ts).
            val weight = (style.vars["wa-font-weight-action"] ?: style.vars["ha-font-weight-medium"])
                ?.let(ThemeResolver::parseFontWeight) ?: 500
            val label = text(style, style.headerSize(false), weight).apply { text = it }
            row.addView(label)
            val line = label.transformationMethod?.getTransformation(label.text, label) ?: label.text
            advance += Layout.getDesiredWidth(line, label.paint)
        }
        val indicator = ThemeResolver.parseColor(style.vars["app-header-selection-bar-color"]) ?: style.headerText()
        return HeaderTab(context, advance).apply {
            tag = index
            contentDescription = content.label
            // Keep the full text run even when the tab's trailing padding rounds down.
            addView(row, LayoutParams(ceil(advance).toInt(), LayoutParams.MATCH_PARENT))
            addView(View(context).apply { setBackgroundColor(indicator) },
                LayoutParams(LayoutParams.MATCH_PARENT, px(2), Gravity.BOTTOM))
            applyHaRipple(this, 0f, style.dark)
            isFocusable = true
            setGuardedClickListener { owner.openViewAsTab(index) }
        }
    }
}

private fun ResolvedTheme.headerColor(key: String): Int? =
    vars[key]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, vars, 0)) }

/** The app bar and recorder panels share HA's header surface, even on a transparent dashboard. */
internal fun ResolvedTheme.headerSurface(): Int =
    headerColor("app-header-background-color") ?: headerColor("sidebar-background-color")
        ?: color("card-background-color")

/** ha-top-app-bar-fixed inherits the sidebar foreground, then primary text (color.globals.ts:266,297). */
internal fun ResolvedTheme.headerText(panel: Boolean = false): Int =
    headerColor("app-header-text-color") ?: headerColor("sidebar-text-color")
        ?: if (panel) primaryTextColor else ThemeDefaults.color("primary-text-color", dark)!!

// The Web Awesome system chevron in ha-tab-group occupies 1/2 × 7/8 em in a
// 5/8 × 1 em SVG. Snap the viewport before stroking the two rounded segments.
private class TabChevron(context: Context, private val right: Boolean, color: Int) : View(context) {
    private val line = Path()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val em = 14f * resources.displayMetrics.density
        // The 1.5 em button is anchored to the outside edge of the tab strip.
        // Gecko snaps the SVG's origin and keeps the fractional width (13.125 px at 1.5×).
        val center = if (right) w - .75f * em else .75f * em
        val viewport = em * 5 / 8
        val left = (center - viewport / 2).roundToInt()
        val mid = ((h - em) / 2).roundToInt() + em / 2
        val unit = em / 16
        val tip = if (right) left + viewport - unit else left + unit
        val tail = tip + (if (right) -6 else 6) * unit
        stroke.strokeWidth = 2 * unit
        line.rewind()
        line.moveTo(tail, mid - 6 * unit)
        line.lineTo(tip, mid)
        line.lineTo(tail, mid + 6 * unit)
    }

    override fun onDraw(canvas: Canvas) = canvas.drawPath(line, stroke)
}

private class HeaderTab(context: Context, val advance: Float) : FrameLayout(context)

private class TabScroll(context: Context) : HorizontalScrollView(context) {
    val row = MirrorLinearLayout(context)
    private var active: View? = null
    private var reveal = false

    init {
        isHorizontalScrollBarEnabled = false
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    // ha-tab-group overlays its scroll buttons on the tab track, without consuming tab space.
    private val leftButton = FrameLayout(context)
    private val rightButton = FrameLayout(context)

    fun addControls(header: FrameLayout, backgroundColor: Int, foreground: Int, side: Int) {
        fun add(button: FrameLayout, right: Boolean) {
            button.isFocusable = true
            button.background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(backgroundColor, android.graphics.Color.TRANSPARENT),
            )
            button.addView(TabChevron(context, right, foreground), LayoutParams(side, side, Gravity.CENTER))
            button.setOnClickListener { scrollBy(if (right) width else -width, 0) }
            header.addView(button, LayoutParams(side, LayoutParams.MATCH_PARENT, if (right) Gravity.RIGHT else Gravity.LEFT))
        }
        add(leftButton, false)
        add(rightButton, true)
    }

    fun placeControls(start: Int, end: Int, rtl: Boolean) {
        // Web Awesome keeps the 270° gradient on the end button in either direction.
        val startFade = GradientDrawable.Orientation.LEFT_RIGHT
        val endFade = GradientDrawable.Orientation.RIGHT_LEFT
        (leftButton.background as GradientDrawable).orientation = if (rtl) endFade else startFade
        (rightButton.background as GradientDrawable).orientation = if (rtl) startFade else endFade
        (leftButton.layoutParams as LayoutParams).leftMargin = if (rtl) end else start
        (rightButton.layoutParams as LayoutParams).rightMargin = if (rtl) start else end
        leftButton.contentDescription = if (rtl) HaText.ui("ui.common.next") else HaText.ui("ui.common.previous")
        rightButton.contentDescription = if (rtl) HaText.ui("ui.common.previous") else HaText.ui("ui.common.next")
    }

    private fun updateControls() {
        leftButton.visibility = if (canScrollHorizontally(-1)) VISIBLE else INVISIBLE
        rightButton.visibility = if (canScrollHorizontally(1)) VISIBLE else INVISIBLE
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        updateControls()
    }

    fun select(index: Int, hidden: (Int) -> Boolean) {
        // Gecko rounds the edges of the visible strip. Rounding each TextView up
        // independently pushes every subsequent label and selection bar farther out.
        var edge = 0f
        for (i in 0 until row.childCount) {
            val tab = row.getChildAt(i) as HeaderTab
            val id = tab.tag as Int
            val current = id == index
            tab.visibility = if (!current && hidden(id)) GONE else VISIBLE
            if (tab.visibility != GONE) {
                val start = edge.roundToInt()
                edge += tab.advance
                tab.layoutParams.width = edge.roundToInt() - start
            }
            tab.isSelected = current
            tab.alpha = if (current) 1f else .8f
            tab.getChildAt(1).visibility = if (current) VISIBLE else INVISIBLE
            if (current && active !== tab) {
                active = tab
                reveal = true
            }
        }
        requestLayout()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (rtlByHand(this) && row.right < width) row.offsetLeftAndRight(width - row.right)
        updateControls()
        val tab = active ?: return
        if (width == 0 || (!reveal && !changed)) return
        // Web Awesome scrolls a new selection into view, even if its left edge
        // is already flush. On resize, don't flip edges if it fills the strip.
        if (!reveal && tab.left <= scrollX && tab.right >= scrollX + width) return
        reveal = false
        if (tab.left < scrollX) scrollTo(tab.left, 0)
        else if (tab.right > scrollX + width) scrollTo(tab.right - width, 0)
    }
}

/**
 * HA's toolbar behind the view tabs (`hui-root`'s `.header`, frontend 20261125.1): `--app-header-background-color`,
 * with no fallback of its own. HA's theme sets it to `--sidebar-background-color`, which it sets to
 * `--card-background-color`: the theme variable, never the card-only `--ha-card-background` or a card-mod style, so
 * a theme with transparent cards keeps its toolbar (Greptile on #952). Past those, HA's own card background.
 */
internal fun headerBackground(theme: ResolvedTheme): Int =
    theme.headerSurface()
