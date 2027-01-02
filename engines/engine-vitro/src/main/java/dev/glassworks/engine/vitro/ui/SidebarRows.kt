/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.vitro.cards.CssCorners
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.RoundClip
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.CssRadiusReader
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import kotlin.math.roundToInt

/** Each sidebar row's inset from the list's edge (ha-sidebar.ts `ha-md-list-item`'s 4 px margin), in CSS px. */
private const val ROW_INSET = 4
private const val ROW_STEP = (40 + 4) * 60

/** Under this height the app's rows scroll with the pages. */
internal const val SIDEBAR_LOW_SCREEN_DP = 480

/** ha-sidebar.ts, ha-user-badge.ts. The scrollable list and fixed footer have separate block margins. */
internal class SidebarRows(
    private val owner: VitroView, private val theme: ResolvedTheme, private val drawer: Boolean,
    expanded: Boolean, selected: String, private val safe: SafeArea = SafeArea.NONE,
    private val avatarPicture: String? = null,
    private val alignedProfile: Boolean = false,
) {
    private val context = owner.context
    private val rtl = pageRtl(owner)
    private val edgeSafe = if (rtl) safe.right else safe.left
    private val compactAvatar = owner.themeCatalog.has(HaChange.SIDEBAR_COMPACT_AVATAR)
    private val em = theme.em
    private fun length(name: String, fallback: Float) =
        theme.vars[name]?.let { CssRadiusReader.length(it, em) }?.takeIf { it.isFinite() && it >= 0f } ?: fallback
    private val avatarSize = if (compactAvatar) length("ha-space-8", 32f) else 40f
    private val avatarInset = if (compactAvatar) length("ha-space-2", 8f) else length("ha-space-1", 4f)
    // 2027.1: the avatar's 8 + 32 + 12 matches an icon's 12 + 24 + 16.
    private val profileGap = if (alignedProfile) length("ha-space-3", 12f) else 16f
    private fun labelStart(hasUser: Boolean) = ROW_INSET + if (hasUser) avatarInset + avatarSize + profileGap else 52f
    private var currentExpanded = expanded
    private var currentSelected = selected

    private fun px(n: Int) = (owner.dp * n).roundToInt()
    private fun color(name: String, fallback: Int) = ThemeResolver.parseColor(theme.vars[name]) ?: fallback
    private val iconColor = color("sidebar-icon-color",
        ThemeResolver.parseColor("rgba(${theme.vars["rgb-primary-text-color"]}, 0.6)") ?: theme.secondaryTextColor)
    private val textColor = color("sidebar-text-color", theme.primaryTextColor)
    private val selectedColor = color("sidebar-selected-icon-color", theme.primaryColor)
    private val sidebarColor = color("sidebar-background-color", theme.color("card-background-color"))

    /**
     * ha-sidebar.ts: the selected row's `::before` is the selected color at `opacity: var(--dark-divider-opacity)`.
     * Over the opaque sidebar the browser blends that in float. An alpha fill premultiplies to 8 bits first, which
     * lands a channel a step off (#2198), so the opaque result is mixed here. A translucent selected color covers
     * its alpha's share of that opacity. A translucent sidebar keeps the alpha fill, as there's nothing opaque to mix
     * over. The mix assumes nothing translucent sits between the row and the sidebar column: the list and its scroll
     * have no background.
     */
    private val selectedFill = run {
        // "NaN" parses, and roundToInt() throws on it: it takes the default as other non-numbers do.
        val opacity = (theme.vars["dark-divider-opacity"]?.toFloatOrNull()?.takeUnless { it.isNaN() }?.coerceIn(0f, 1f) ?: 0.12f) *
            (selectedColor ushr 24) / 255f
        if (sidebarColor ushr 24 != 0xFF) return@run (selectedColor and 0xffffff) or ((opacity * 255).roundToInt() shl 24)
        fun mix(shift: Int): Int {
            val under = sidebarColor shr shift and 0xFF
            return (under + ((selectedColor shr shift and 0xFF) - under) * opacity).roundToInt() shl shift
        }
        (0xFF shl 24) or mix(16) or mix(8) or mix(0)
    }
    private val radius = ThemeResolver.parseDimensionDp(theme.vars["ha-border-radius-sm"], 4f) * owner.dp

    private val perPx = GeckoSnap.perPx(owner.dp)
    private val header = ThemeResolver.parseDimensionDp(theme.vars["header-height"], 56f)
    private val headerAu = (header * 60).roundToInt()
    private fun snap(au: Int) = GeckoSnap.snap(au, owner.dp)

    private class NavRow(
        val path: String?,
        val name: String,
        val hasUser: Boolean,
        val count: Int,
        val centerAu: Int,
        val item: FrameLayout,
        val iconView: MdiIconView?,
        val iconName: String?,
        var labelView: TextView?,
        val badgeView: TextView?,
    )

    private class AppRowEntry(
        val row: SidebarRow,
        val item: FrameLayout,
        var labelView: TextView?,
        var trailingView: MdiIconView?,
    )

    private var menuBar: FrameLayout? = null
    private var menuButton: MdiIconView? = null
    private var menuTitle: TextView? = null
    private var menuLabelText = ""
    private val navRows = mutableListOf<NavRow>()
    private var appGroup: LinearLayout? = null
    private val appEntries = mutableListOf<AppRowEntry>()
    private val liveRows = mutableListOf<SidebarLiveRow>()

    val labels = mutableListOf<View>()
    val controls = mutableListOf<View>()
    val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }

    fun build(panels: List<SidebarPanel>, user: JSONObject?, notices: Int, problems: Int?, appRows: List<SidebarRow> = emptyList()): View {
        val (live, app) = appRows.partition { it.live != null }
        val list = column()
        // Anchor each list to its own edge. Rounding every 40 px row and 4 px gap separately
        // put the third label four device pixels low at 420 dpi. App rows add whole px in between.
        val start = headerAu + 8 * 60
        for ((index, panel) in panels.withIndex()) list.row(start + index * ROW_STEP, panel.path, panel.label(), panel.icon)
        // On a low screen (a phone on its side) the app's rows would leave the pages no room: with the pages then, to scroll.
        val low = context.resources.displayHeightDp < SIDEBAR_LOW_SCREEN_DP
        if (low && app.isNotEmpty()) list.appRows(app)
        val fixed = column()
        // Between the pages, which hang from the top, and the rows that stand on the bottom: it takes its room from the
        // space between them, so no other row moves as it comes or goes. On a low screen it's the last one that scrolls.
        for (row in live) (if (low) list else fixed).liveRow(row)
        val last = -8 * 60 - ROW_STEP
        if (problems != null) fixed.row(last - 2 * ROW_STEP, "config", HaText.ui("panel.config"), "mdi:cog", problems)
        fixed.row(last - ROW_STEP, null, HaText.ui("ui.notification_drawer.title"), "mdi:bell", notices)
        if (!low && app.isNotEmpty()) fixed.appRows(app)
        fixed.row(last, "profile", (user?.opt("name") as? String).orEmpty(), null, user = user)
        // ha-sidebar.ts's safe area (#2208): the host's `padding-bottom`, the menu's height and `padding-top` from the
        // top inset, and each `ha-list-nav`'s `margin-left` from the left one (physical sides, as HA's CSS has them).
        return column().apply {
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundColor(sidebarColor)
            setPadding(0, 0, 0, safe.bottom)
            val menuHeight = (header * owner.dp).roundToInt()
            addView(menu(), LinearLayout.LayoutParams(MATCH_PARENT, menuHeight + safe.top))
            scroll.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                topMargin = snap(start) - menuHeight
                bottomMargin = px(8)
                if (rtl) rightMargin = safe.right else leftMargin = safe.left
            })
            addView(fixed, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = px(8)
                bottomMargin = -snap(-8 * 60)
                if (rtl) rightMargin = safe.right else leftMargin = safe.left
            })
        }
    }

    /** Moves only the active-row highlight, icon tint, label tint, and selected state in place (#4868). */
    fun select(nextSelected: String) {
        if (currentSelected == nextSelected) return
        val prev = currentSelected
        currentSelected = nextSelected
        for (row in navRows) {
            if (row.path != prev && row.path != nextSelected) continue
            val active = row.path == nextSelected
            row.item.isSelected = active
            row.item.background = if (active) GradientDrawable().apply {
                cornerRadius = radius
                setColor(selectedFill)
            } else null
            if (row.iconView != null && row.iconName != null) {
                row.iconView.setIcon(row.iconName, if (active) selectedColor else iconColor)
            }
            row.labelView?.setTextColor(if (active) selectedColor else textColor)
        }
    }

    /** Switches a docked sidebar in place between expanded (256 dp) and collapsed rail (56 dp) without rebuilding rows (#4784). */
    fun setExpanded(nextExpanded: Boolean) {
        if (currentExpanded == nextExpanded) return
        currentExpanded = nextExpanded
        menuButton?.setIcon(if (nextExpanded) "mdi:menu-open" else "mdi:menu", iconColor)
        labels.clear()
        val bar = menuBar
        if (bar != null) {
            if (nextExpanded) {
                val title = menuTitle ?: createMenuTitle(menuLabelText).also { menuTitle = it }
                title.alpha = 1f
                if (title.parent == null) {
                    val start = if (drawer) 20 else 55
                    bar.addView(title, frame(MATCH_PARENT, MATCH_PARENT, start))
                }
                labels += title
            } else {
                menuTitle?.let { if (it.parent === bar) bar.removeView(it) }
            }
        }
        val rowWidth = rowWidthPx(nextExpanded)
        for (row in navRows) {
            val lp = row.item.layoutParams
            if (lp != null && lp.width != rowWidth) {
                lp.width = rowWidth
                row.item.layoutParams = lp
            }
            if (nextExpanded) {
                val active = row.path == currentSelected
                val text = row.labelView ?: createRowLabel(row.name, row.hasUser, row.centerAu, active).also { row.labelView = it }
                text.setTextColor(if (active) selectedColor else textColor)
                text.alpha = 1f
                if (text.parent == null) {
                    val insertAt = row.badgeView?.let { row.item.indexOfChild(it) }?.takeIf { it >= 0 } ?: row.item.childCount
                    row.item.addView(text, insertAt, rowLabelParams(row.hasUser, row.count))
                }
                labels += text
            } else {
                row.labelView?.let { if (it.parent === row.item) row.item.removeView(it) }
            }
            row.badgeView?.let { styleBadge(it, nextExpanded) }
        }
        appGroup?.let { group ->
            val lp = group.layoutParams
            if (lp != null && lp.width != rowWidth) {
                lp.width = rowWidth
                group.layoutParams = lp
            }
        }
        for (row in liveRows) {
            row.layoutParams = row.layoutParams.apply { width = rowWidth }
            row.setExpanded(nextExpanded)
            if (nextExpanded) labels += row.words
        }
        for (entry in appEntries) {
            if (nextExpanded) {
                val text = entry.labelView ?: createAppRowLabel(entry.row.label).also { entry.labelView = it }
                text.alpha = 1f
                if (text.parent == null) entry.item.addView(text, appRowLabelParams())
                labels += text
                val trailing = entry.trailingView ?: createAppRowTrailing(entry.row).also { entry.trailingView = it }
                if (trailing.parent == null) entry.item.addView(trailing, appRowTrailingParams())
            } else {
                entry.labelView?.let { if (it.parent === entry.item) entry.item.removeView(it) }
                entry.trailingView?.let { if (it.parent === entry.item) entry.item.removeView(it) }
            }
        }
    }

    private fun rowWidthPx(expanded: Boolean): Int =
        if (drawer) (px(240) - edgeSafe).coerceAtLeast(0) else px(if (expanded) 248 else 48)

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun frame(w: Int, h: Int, offset: Int, align: Int = Gravity.START) =
        FrameLayout.LayoutParams(w, h, align or Gravity.CENTER_VERTICAL).apply { marginStart = px(offset) }

    private val menuRulePx = owner.px(1f).coerceAtLeast(1)

    private fun createMenuTitle(name: String): TextView {
        // `.menu` uses `box-sizing: border-box` with `border-bottom: 1px solid`, so its flex
        // content box is `header - border` tall (ha-sidebar.ts:673-685).
        val start = if (drawer) 20 else 55
        return label(name, theme.headerSize(true), 400,
            color("sidebar-menu-button-text-color", theme.primaryTextColor),
            SidebarLabel(context, owner.dp * start, 0, (headerAu - menuRulePx * perPx) / 2)).apply { ellipsize = null }
    }

    private fun menu() = SidebarMenu(context) { owner.sidebar.editSidebar() }.apply {
        val name = "Home Assistant"
        menuLabelText = name
        // `.menu`: `padding-top` the top inset, its start padding past the sidebar's edge inset (#2208, #5560).
        setPadding(if (rtl) 0 else safe.left, safe.top, if (rtl) safe.right else 0, 0)
        setBackgroundColor(color("sidebar-menu-button-background-color", 0))
        val bar = MirrorFrameLayout(context)
        menuBar = bar
        if (!drawer) {
            val button = owner.headerButton(HeaderAction.SIDEBAR, theme) { owner.sidebar.toggle() }
            button.tag = HeaderAction.SIDEBAR
            controls += button
            button.setIcon(if (currentExpanded) "mdi:menu-open" else "mdi:menu", iconColor)
            if (pageRtl(owner)) button.scaleX = -1f
            menuButton = button
            bar.addView(button, frame(px(48), px(48), 4))
            holdFrom(button)
        } else {
            // The drawer's header has no button: it is the node TalkBack reaches for the hold, named as HA's title.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = name
            holdFrom(this)
        }
        if (currentExpanded) {
            // ha-sidebar's menu clips a single line at the drawer edge, without an ellipsis.
            // From the menu's edge, drawn from its exact CSS origin (SidebarLabel, #2198).
            val start = if (drawer) 20 else 55
            val title = createMenuTitle(name).also { menuTitle = it }
            labels += title
            bar.addView(title, frame(MATCH_PARENT, MATCH_PARENT, start))
        }
        addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(View(context).apply { setBackgroundColor(theme.dividerColor) }, FrameLayout.LayoutParams(MATCH_PARENT, menuRulePx, Gravity.BOTTOM))
    }

    private fun createRowLabel(name: String, hasUser: Boolean, centerAu: Int, active: Boolean): TextView {
        val ink = if (active) selectedColor else textColor
        val start = labelStart(hasUser)
        return label(name, theme.headerSize(false), 500, ink, SidebarLabel(context, owner.dp * start, px(ROW_INSET), centerAu))
    }

    private fun rowLabelParams(hasUser: Boolean, count: Int): FrameLayout.LayoutParams {
        val start = labelStart(hasUser)
        return FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            marginStart = (owner.dp * start).roundToInt() - px(ROW_INSET)
            marginEnd = px(if (hasUser) 0 else if (count > 0) 48 else 12)
        }
    }

    // Android places a vertical LinearLayout's children on the left when the page language alone is RTL.
    private fun LinearLayout.LayoutParams.rowInset() {
        if (rtlByHand(owner)) {
            gravity = Gravity.RIGHT
            rightMargin = px(ROW_INSET)
        } else marginStart = px(ROW_INSET)
    }

    private fun LinearLayout.row(topAu: Int, path: String?, name: String, icon: String?, count: Int = 0, user: JSONObject? = null) {
        val center = topAu - snap(topAu) * perPx + 20 * 60
        val active = path == currentSelected
        var iconView: MdiIconView? = null
        var labelView: TextView? = null
        var badgeView: TextView? = null
        val item = MirrorFrameLayout(context).apply {
            tag = path ?: "notifications"
            isFocusable = true
            contentDescription = if (count > 0) "$name, $count" else name
            if (active) background = GradientDrawable().apply {
                cornerRadius = radius
                setColor(selectedFill)
            }
            applyHaRipple(this, radius, theme.dark)
            if (user != null) {
                val size = (owner.dp * avatarSize).roundToInt()
                addView(avatar(user, center - (px(40) - size) / 2 * perPx), frame(size, size, 0).apply {
                    marginStart = (owner.dp * avatarInset).roundToInt()
                })
            } else if (icon != null) addView(MdiIconView(context).apply {
                setIcon(icon, if (active) selectedColor else iconColor)
                iconView = this
            }, frame(px(24), px(24), 12))
            if (currentExpanded) {
                // From the sidebar's edge, past the row's own 4 px: one rounding of the whole offset, as two rounded parts
                // drift (148 for 147 at 2.625×), and the rest drawn as a shift (SidebarLabel, #2198).
                val text = createRowLabel(name, user != null, center, active)
                labelView = text
                addView(text.also { labels += it }, rowLabelParams(user != null, count))
            }
            if (count > 0) badgeView = badge(this, count)
            isSelected = active
            setGuardedClickListener {
                owner.sidebar.close()
                if (path == null) owner.sidebar.frontendAction(HeaderAction.NOTIFICATIONS)
                else owner.session?.navigate?.invoke("/$path")
            }
        }
        navRows += NavRow(path, name, user != null, count, center, item, iconView, icon, labelView, badgeView)
        controls += item
        // `:host([narrow][expanded]) ha-list-item-button { width: calc(240px - var(--safe-area-inset-left)) }` (#2208),
        // at 0 where CSS clamps it: a layout width under 0 would be MATCH_PARENT (-1) or WRAP_CONTENT (-2).
        addView(item, LinearLayout.LayoutParams(rowWidthPx(currentExpanded), px(40)).apply {
            rowInset()
            bottomMargin = snap(topAu + ROW_STEP) - snap(topAu) - height
        })
    }

    private fun createAppRowLabel(title: String): TextView {
        val start = ROW_INSET + 52
        return label(title, theme.headerSize(false), 500, textColor, SidebarLabel(context, owner.dp * start, px(ROW_INSET)))
    }

    private fun appRowLabelParams(): FrameLayout.LayoutParams {
        val start = ROW_INSET + 52
        return FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            marginStart = px(start) - px(ROW_INSET)
            marginEnd = px(40)
        }
    }

    private fun createAppRowTrailing(row: SidebarRow): MdiIconView = MdiIconView(context).apply {
        setIcon(if (row.leaves) "mdi:open-in-new" else "mdi:chevron-right", iconColor)
        if (!row.leaves && pageRtl(owner)) scaleX = -1f
    }

    private fun appRowTrailingParams(): FrameLayout.LayoutParams =
        frame(px(18), px(18), 0, Gravity.END).apply { marginEnd = px(12) }

    /** The app's own rows, together on a tint of the brand's two lights: Home Assistant's rows are above and below. */
    private fun LinearLayout.appRows(rows: List<SidebarRow>) {
        val group = column().apply {
            background = appTint(owner.dp)
        }
        appGroup = group
        for (row in rows) {
            var labelView: TextView? = null
            var trailingView: MdiIconView? = null
            val item = MirrorFrameLayout(context).apply {
                tag = "app:${row.key}"
                isFocusable = true
                contentDescription = row.label
                applyHaRipple(this, px(12).toFloat(), theme.dark)
                val glyph = "glassworks:${row.key}"
                if (MdiIcons.pathDataOrNull(glyph) != row.icon) MdiIcons.register(glyph, row.icon)
                addView(MdiIconView(context).apply { setIcon(glyph, appInk(theme)) }, frame(px(24), px(24), 12))
                if (currentExpanded) {
                    val text = createAppRowLabel(row.label).also { labelView = it }
                    addView(text.also { labels += it }, appRowLabelParams())
                    val trailing = createAppRowTrailing(row).also { trailingView = it }
                    addView(trailing, appRowTrailingParams())
                }
                setGuardedClickListener { owner.sidebar.openAppRow(row) }
            }
            appEntries += AppRowEntry(row, item, labelView, trailingView)
            controls += item
            group.addView(item, LinearLayout.LayoutParams(MATCH_PARENT, px(44)))
        }
        addView(group, LinearLayout.LayoutParams(rowWidthPx(currentExpanded), WRAP_CONTENT).apply {
            rowInset()
            topMargin = px(4)
            bottomMargin = px(8)
        })
    }

    private fun LinearLayout.liveRow(row: SidebarRow) {
        val item = SidebarLiveRow(owner, theme, row, textColor, currentExpanded)
        liveRows += item
        if (currentExpanded) labels += item.words
        controls += item
        addView(item, LinearLayout.LayoutParams(rowWidthPx(currentExpanded), WRAP_CONTENT).apply {
            rowInset()
            bottomMargin = px(8)
        })
    }

    private fun label(value: String, size: Float, weight: Int, ink: Int, view: TextView = TextView(context)) = view.apply {
        text = value
        if (rtlByHand(this)) {
            maxLines = 1
            transformationMethod = PageParagraph
        } else isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = (if (rtlByHand(this)) Gravity.RIGHT else Gravity.START) or Gravity.TOP
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        cssTypeface = VitroFonts.typeface(context, weight, size, fontFamily = VitroFonts.familyFor(theme))
        setTextColor(ink)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun styleBadge(badge: TextView, expanded: Boolean) {
        val size = theme.headerSize(false) * (if (expanded) 1f else 0.65f)
        badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        badge.cssTypeface = VitroFonts.typeface(context, 400, size, fontFamily = VitroFonts.familyFor(theme))
        badge.background = GradientDrawable().apply { cornerRadius = px(if (expanded) 16 else 8).toFloat(); setColor(theme.accentColor) }
        val pad = px(if (expanded) 6 else 4)
        badge.setPadding(pad, 0, pad, 0)
        badge.minWidth = px(if (expanded) 20 else 16)
        // Roboto normal in Gecko is 4/3 em, with 2px above and below. The compact
        // badge switches to --ha-line-height-expanded and has no block padding.
        val height = ((if (expanded) size * 4f / 3f + 4f else size * 2f) * owner.dp).roundToInt()
        badge.layoutParams = if (expanded) frame(WRAP_CONTENT, height, 0, Gravity.END).apply { marginEnd = px(12) }
            // ha-sidebar's collapsed badge uses physical left:26px. Account for the row's mirror.
            else FrameLayout.LayoutParams(WRAP_CONTENT, height, Gravity.TOP).apply {
                if (rtlByHand(badge)) {
                    gravity = gravity or Gravity.RIGHT
                    rightMargin = px(26)
                } else {
                    gravity = gravity or Gravity.LEFT
                    leftMargin = px(26)
                }
                topMargin = px(4)
            }
    }

    private fun badge(item: FrameLayout, count: Int): TextView {
        val size = theme.headerSize(false) * (if (currentExpanded) 1f else 0.65f)
        val badge = label(count.toString(), size, 400, color("text-accent-color", theme.color("text-primary-color"))).apply {
            gravity = Gravity.CENTER
        }
        styleBadge(badge, currentExpanded)
        item.addView(badge, badge.layoutParams)
        return badge
    }

    private fun avatar(user: JSONObject, center: Int): View {
        val pic = avatarPicture
        val key = if (compactAvatar) "ha-picture-border-radius" else "ha-border-radius-circle"
        val corners = theme.vars[key]?.let { CssCorners.parse(it, em) }
            ?: CssCorners.of(if (compactAvatar) 12f else avatarSize / 2)
        val size = avatarSize * owner.dp
        val radii = corners.radii(size, size, owner.dp)
        val uniform = radii.all { it == radii[0] }
        val shape = GradientDrawable().apply {
            if (uniform) cornerRadius = radii[0] else setCornerRadii(radii)
            setColor(theme.color("light-primary-color"))
        }
        // Older Android outlines can clip only uniform corners.
        if (pic != null) return object : ImageView(context) {
            private val clip = if (uniform) null else RoundClip(this)
            override fun onDraw(canvas: Canvas) {
                clip?.clip(canvas, corners, owner.dp)
                super.onDraw(canvas)
            }
        }.apply {
            background = shape
            clipToOutline = uniform
            scaleType = ImageView.ScaleType.CENTER_CROP
            owner.cardContext(theme, -1)?.let { ctx -> SmallPicture(ctx, this) { width to height }.load(pic) { it?.let(::setImageBitmap) } }
        }
        val letters = HaLogbook.initials((user.opt("name") as? String).orEmpty())
        return label(letters, theme.pageCssPx(if (letters.length > 2) PageSize.S else PageSize.M), 400,
            theme.color("text-light-primary-color"), SidebarLabel(context, centerAu = center)).apply { gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP; background = shape }
    }
}

/**
 * A sidebar label drawn from its exact CSS origin (#2198). Its view sits on the whole pixel its margin rounds to, and
 * its text is drawn [shiftX] device px over, where GeckoView starts it: the dock's 55 CSS px title is 82.5 px at 1.5×,
 * which a margin can only make 82 or 83. The shift is worked out from the laid-out position ([onLayout]: [exactStart]
 * less [containerStart] and the view's left), so drawing measures and allocates nothing, and the text keeps its own
 * glyph positions and paint ([CSS_TEXT_FLAGS]). Only left-to-right labels need the horizontal shift.
 *
 * Center text inside the row or avatar before rounding the baseline, in either direction (#4339). At 0.75x
 * Android puts a 13 px line 8 px into the 30 px row. GeckoView puts it at 8.5 and snaps its baseline down.
 * Place the line with TextView's own top inset so its bounds and baseline follow the text,
 * leaving the avatar background and the row's bounds in place.
 */
internal class SidebarLabel(
    context: Context,
    private val exactStart: Float? = null,
    private val containerStart: Int = 0,
    private val centerAu: Int? = null,
) : TextView(context) {
    var shiftX = 0f
        private set
    private var lineTop = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val dp = resources.displayMetrics.density
        val scale = 60f / (GeckoSnap.perPx(dp) * dp)
        val line = (textSize * 1.6f * 60f / dp).roundToInt()
        val center = centerAu ?: GeckoSnap.au(measuredHeight.toFloat(), dp) / 2
        val target = GeckoSnap.snap(center - line / 2 + GeckoSnap.baselineInLine(paint, line, dp, typeface, scale), dp)
        lineTop = (target - layout.getLineBaseline(0)).coerceAtLeast(0)
    }

    override fun getExtendedPaddingTop(): Int = lineTop

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        shiftX = if (exactStart == null || pageRtl(this)) 0f else exactStart - (containerStart + left)
    }

    override fun onDraw(canvas: Canvas) {
        if (shiftX == 0f) return super.onDraw(canvas)
        val save = canvas.save()
        canvas.translate(shiftX, 0f)
        super.onDraw(canvas)
        canvas.restoreToCount(save)
    }
}

/**
 * ha-sidebar.ts `.menu`, whose action handler has a hold (action-handler-directive.ts: 500 ms): the hold runs [onHold]
 * whether it starts on the title or on the toggle button. The button then sees its gesture cancelled, so a hold never
 * also docks or undocks the sidebar, and a move past the touch slop before the hold is a scroll or a swipe instead.
 */
internal class SidebarMenu(context: Context, private val onHold: () -> Unit) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    // The cancel also ends this layout's own touch target: the rest of the gesture reaches no child.
    private val hold = Runnable {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        onHold()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                removeCallbacks(hold)
                postDelayed(hold, HOLD_MS)
            }
            MotionEvent.ACTION_MOVE ->
                if (kotlin.math.abs(event.x - downX) > slop || kotlin.math.abs(event.y - downY) > slop) removeCallbacks(hold)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(hold)
        }
        // The title takes no touches of its own: keep this gesture to time its hold.
        return super.dispatchTouchEvent(event) || event.actionMasked == MotionEvent.ACTION_DOWN
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hold)
        super.onDetachedFromWindow()
    }

    /**
     * The hold for those who don't touch: TalkBack's "double-tap and hold" (a long-click action named as HA's editor)
     * and a long press of the D-pad's centre or Enter on [target], the header's focusable view. [target] never becomes
     * long-clickable, so View's own long press can't run beside the touch hold: one [onHold] per gesture either way.
     */
    fun holdFrom(target: View) {
        target.accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, HeaderAction.EDIT_SIDEBAR.label))
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action != AccessibilityNodeInfo.ACTION_LONG_CLICK) return super.performAccessibilityAction(host, action, args)
                onHold()
                return true
            }
        }
        target.setOnKeyListener { view, code, event ->
            if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
                return@setOnKeyListener false
            }
            // Only the first repeat past the long-press timeout carries FLAG_LONG_PRESS. The press ends with it, so the
            // release isn't a click: the button would also toggle the dock.
            if (event.action != KeyEvent.ACTION_DOWN || event.flags and KeyEvent.FLAG_LONG_PRESS == 0) return@setOnKeyListener false
            view.isPressed = false
            onHold()
            true
        }
    }

    companion object {
        /** action-handler-directive.ts's holdTime. */
        const val HOLD_MS = 500L
    }
}
