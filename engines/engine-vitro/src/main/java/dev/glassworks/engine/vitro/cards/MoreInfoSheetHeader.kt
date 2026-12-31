/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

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
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.SafeArea
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.ui.Inter

/**
 * HA's `ha-dialog-header` for [MoreInfoSheet]: Close (`×`) or sub-view Back (`‹`), two-line breadcrumb/title,
 * History icon button, and child-view action slot (#2338).
 */
internal class MoreInfoSheetHeader(
    private val ctx: VitroCardContext,
    wideHeader: Boolean,
    isShowingHistory: () -> Boolean,
    onClose: () -> Unit,
    onHistory: () -> Unit,
    onEnlarge: (() -> Unit)? = null,
) {
    private val theme = ctx.theme
    private val closeIcon = MdiIconView(ctx.context)
    private val historyIcon = MdiIconView(ctx.context)

    /** The header's two lines: `.breadcrumb` (area ▸ device) over `.main` (the entity's own name). */
    private val breadcrumbView = cssText(ctx, ctx.pageSize(PageSize.M), theme.secondaryTextColor).apply {
        if (this is GeckoCutText) pageParagraph = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }

    /** The breadcrumb's weight now ([setTitle]): 400 as [cssText] makes it. */
    var breadcrumbWeight = Inter.REGULAR
        private set

    private val titleSize = ctx.pageCssPx(PageSize.XL)
    private val titleWeight = ctx.pageWeight(PageWeight.MEDIUM)
    private val titleView = cssText(ctx, ctx.pageSize(PageSize.XL), theme.primaryTextColor, titleWeight).apply {
        if (this is GeckoCutText) pageParagraph = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }

    /** The header's Close/Back button: where keyboard focus starts when the sheet opens. */
    val closeButton: FrameLayout = iconButton(closeIcon, "mdi:close").apply {
        contentDescription = HaText.ui("ui.common.close")
        setOnGuardedClick { onClose() }
    }

    val historyButton: FrameLayout = iconButton(historyIcon, "mdi:chart-box-outline").apply {
        VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.dialogs.more_info_control.history").ifEmpty { "History" })
        setOnGuardedClick { if (!isShowingHistory()) onHistory() }
    }

    /** The header's place for a child view's action (HA's `viewHeaderTag`), where the History button was. */
    private val headerActions = object : FrameLayout(ctx.context) {
        // `.header-action-items { min-width: 8px }`: with no button in it, it still keeps the titles that far from the side.
        override fun getSuggestedMinimumWidth(): Int =
            if (childCount == 0 && listOf(historyButton, settingsButton, menuButton).none { it.visibility == View.VISIBLE }) this@MoreInfoSheetHeader.ctx.px(8f) else 0
    }

    var onSettings: () -> Unit = {}
    var onRelated: () -> Unit = {}
    var onMenu: (anchor: View) -> Unit = {}

    /** An administrator's gear, beside History. */
    private val settingsButton: FrameLayout = iconButton(MdiIconView(ctx.context), "mdi:cog-outline").apply {
        contentDescription = HaText.ui("ui.dialogs.more_info_control.settings")
        visibility = View.GONE
        setOnGuardedClick { onSettings() }
    }

    private val menuButton: FrameLayout = iconButton(MdiIconView(ctx.context), "mdi:dots-vertical").apply {
        contentDescription = HaText.ui("ui.common.menu")
        visibility = View.GONE
        setOnGuardedClick { onMenu(it) }
    }

    private var hasSettings = false
    private var hasMenu = false
    private var ownView = true

    /** What the entity has ([MoreInfoActions]): only the dialog's main view shows them (`isDefaultView`). */
    fun offer(settings: Boolean, menu: Boolean) {
        if (settings != hasSettings) {
            if (settings) {
                breadcrumbView.setOnGuardedClick { onRelated() }
                VitroAccess.role(breadcrumbView, A11yRole.BUTTON)
            } else {
                breadcrumbView.setOnClickListener(null)
                breadcrumbView.isClickable = false
                breadcrumbView.isFocusable = false
                breadcrumbView.accessibilityDelegate = null
            }
        }
        hasSettings = settings
        hasMenu = menu
        placeActions()
    }

    private fun placeActions() {
        settingsButton.visibility = if (hasSettings && ownView) View.VISIBLE else View.GONE
        menuButton.visibility = if (hasMenu && ownView) View.VISIBLE else View.GONE
    }

    fun resize(wide: Boolean, safe: SafeArea = SafeArea.NONE) {
        bar.applySides(wide, safe)
        val lp = titles.layoutParams as LinearLayout.LayoutParams
        val gap = titleGap(wide)
        if (lp.leftMargin == gap) return
        lp.leftMargin = gap
        lp.rightMargin = gap
        titles.layoutParams = lp
    }

    // The name starts after the inset, the entire 48 px button and a 4 px gap.
    private fun titleGap(wide: Boolean) = ctx.span(0f, if (wide) 60f else 56f) -
        ctx.span(0f, if (wide) 8f else 4f) - buttonWidth

    private val buttonWidth = ctx.span(0f, 48f)
    private val buttonHeight = ctx.span(10f, 58f)

    // HA centers a single title in 68px. With the breadcrumb its 16px line and negative margins
    // put the title center 12px lower. Round the common edge only once at each density.
    private val halfLine = titleSize * 0.6f
    private val titles = FrameLayout(ctx.context).apply {
        if (onEnlarge != null) setOnGuardedClick { onEnlarge() }
        val edge = 46f - halfLine
        addView(breadcrumbView, FrameLayout.LayoutParams(MATCH_PARENT, ctx.span(edge - 16f, edge)).apply {
            topMargin = ctx.span(0f, edge - 16f)
        })
        addView(titleView, FrameLayout.LayoutParams(MATCH_PARENT, ctx.span(edge, 46f + halfLine)).apply {
            topMargin = ctx.span(0f, edge)
        })
    }

    private fun View.applySides(wide: Boolean, safe: SafeArea = SafeArea.NONE) {
        val side = ctx.span(0f, if (wide) 8f else 4f)
        setPadding(side + safe.left, 0, side + safe.right, 0)
    }

    /** ha-dialog-header: 68 px, 8 px sides at (min-width: 450px) and (min-height: 500px) else 4 px, 48 px icon buttons. */
    val bar: LinearLayout = object : LinearLayout(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Its width goes by the button beside it.
            headerActions.forceLayout()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // Keep Android's row order LTR and mirror explicitly from HA's page direction so panels without supportsRtl match.
        val rtl = pageRtl(this)
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        applySides(wideHeader)
        if (rtl) {
            breadcrumbView.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            titleView.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
        }
        val titleLp = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
            leftMargin = titleGap(wideHeader)
            rightMargin = leftMargin
        }
        val closeLp = LinearLayout.LayoutParams(buttonWidth, buttonHeight)
        val historyLp = LinearLayout.LayoutParams(buttonWidth, buttonHeight)
        // A child view's action: never beside History, which a child view hides.
        val actionsLp = LinearLayout.LayoutParams(WRAP_CONTENT, buttonHeight)
        if (rtl) {
            addView(headerActions, actionsLp)
            addView(menuButton, LinearLayout.LayoutParams(historyLp))
            addView(settingsButton, LinearLayout.LayoutParams(historyLp))
            addView(historyButton, historyLp)
            addView(titles, titleLp)
            addView(closeButton, closeLp)
        } else {
            addView(closeButton, closeLp)
            addView(titles, titleLp)
            addView(historyButton, historyLp)
            addView(settingsButton, LinearLayout.LayoutParams(historyLp))
            addView(menuButton, LinearLayout.LayoutParams(historyLp))
            addView(headerActions, actionsLp)
        }
    }

    /** Header bar for a sub-view (History tab or child view): HA's `ha-icon-button-prev` back chevron, no History (#2338). */
    fun showBack(rtl: Boolean) {
        historyButton.visibility = View.GONE
        ownView = false
        placeActions()
        // `ha-icon-button-prev`: a chevron pointing back (right in a right-to-left layout).
        closeIcon.setIcon(if (rtl) "mdi:chevron-right" else "mdi:chevron-left", theme.primaryTextColor)
        closeButton.contentDescription = HaText.ui("ui.dialogs.more_info_control.back_to_info")
    }

    /** Header bar for the main dialog view: Close (`×`), or the way back to the entity this one was opened from ([toParent]). */
    fun showClose(toParent: Boolean) {
        if (toParent) {
            val history = historyButton.visibility
            showBack(pageRtl(bar))
            historyButton.visibility = history
            ownView = true
            placeActions()
            return
        }
        ownView = true
        placeActions()
        closeIcon.setIcon("mdi:close", theme.primaryTextColor)
        closeButton.contentDescription = HaText.ui("ui.common.close")
    }

    fun resetHistoryIcon() {
        historyIcon.setIcon("mdi:chart-box-outline", theme.primaryTextColor)
    }

    fun setHistoryVisible(visible: Boolean) {
        historyButton.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun setAction(action: View?) {
        headerActions.removeAllViews()
        action?.let { headerActions.addView(it, FrameLayout.LayoutParams(buttonWidth, buttonHeight)) }
    }

    /**
     * HA's dialog names an entity (`computeEntityNameParts`) by its area, parent device, device and own name, the
     * last one present on the `.main` line and the rest over it, joined by [HaDisplay.contextSeparator]. Without a
     * registry entry, the friendly name alone. Returns the TalkBack pane title (`crumbs.joinToString(" ")`).
     */
    fun setTitle(id: String, s: EntityState?, childTitle: String?, missing: HaDisplay.Entry? = null): String {
        val parts = HaDisplay.nameParts(missing ?: HaDisplay.registry[id], s?.friendlyName ?: id)
        val crumbs = listOfNotNull(parts.area, parts.parentDevice, parts.device, parts.entity)
        // A child view's title is its own (`_computeViewTitle`), over the whole name (HA pops none off the breadcrumb).
        val main = childTitle ?: crumbs.lastOrNull() ?: id
        val crumb = (if (childTitle != null) crumbs else crumbs.dropLast(1)).joinToString(HaDisplay.contextSeparator)
        if (titleView.text?.toString() != main) titleView.text = main
        if (breadcrumbView.text?.toString() != crumb) breadcrumbView.text = crumb
        breadcrumbView.visibility = if (crumb.isEmpty()) View.GONE else View.VISIBLE
        applyBreadcrumbStyle()
        (titleView.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val center = if (crumb.isEmpty()) 34f else 46f
            val top = ctx.span(0f, center - halfLine)
            val line = ctx.span(center - halfLine, center + halfLine)
            if (lp.topMargin != top || lp.height != line) {
                lp.topMargin = top
                lp.height = line
                titleView.layoutParams = lp
            }
        }
        return crumbs.joinToString(" ")
    }

    /** HA uses a button for admins and a full-width paragraph otherwise. Both align text left. */
    fun applyBreadcrumbStyle() {
        val user = runCatching { ctx.haUser() }.getOrNull()
        val lp = breadcrumbView.layoutParams as FrameLayout.LayoutParams
        val width = if (user?.optBoolean("is_admin") == true) WRAP_CONTENT else MATCH_PARENT
        val gravity = if (pageRtl(bar)) Gravity.RIGHT else Gravity.LEFT
        if (lp.width != width || lp.gravity != gravity) {
            lp.width = width
            lp.gravity = gravity
            breadcrumbView.layoutParams = lp
        }
        val crumbWeight = moreInfoBreadcrumbWeight(user, titleWeight)
        if (crumbWeight != breadcrumbWeight) {
            breadcrumbWeight = crumbWeight
            breadcrumbView.pageFont(ctx, crumbWeight)
        }
    }

    fun setDraggingLayer(dragging: Boolean) {
        val want = if (dragging && bar.visibility == View.VISIBLE && bar.width > 0 && bar.height > 0 && !hasLayerUnsafeChild(bar)) {
            View.LAYER_TYPE_HARDWARE
        } else {
            View.LAYER_TYPE_NONE
        }
        if (bar.layerType != want) bar.setLayerType(want, null)
    }

    /** Re-reads web fonts for the header lines once a late web font arrives (#3493). */
    fun refreshFonts(footer: ViewGroup, detail: LogbookDetailView?) {
        if (footer.childCount > 0) refreshMoreInfoFontsInPlace(ctx, footer)
        if (detail != null) refreshMoreInfoFontsInPlace(ctx, detail)
        breadcrumbView.pageFont(ctx, breadcrumbWeight)
        titleView.pageFont(ctx, titleWeight)
    }

    private fun iconButton(icon: MdiIconView, name: String): FrameLayout = FrameLayout(ctx.context).apply {
        icon.setIcon(name, theme.primaryTextColor)
        // ha-icon-button: a 24 px icon in its 48 px circle.
        addView(icon, FrameLayout.LayoutParams(ctx.span(12f, 36f), ctx.span(22f, 46f), Gravity.CENTER))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
        }
        isClickable = true
        applyHaRipple(this, 999f, theme.dark)
    }

    companion object {
        /** ha-dialog-header's height. */
        const val HEIGHT_DP = 68f
    }
}
