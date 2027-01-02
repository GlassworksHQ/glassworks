/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.MdCascade
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.SecurityPanel
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import org.json.JSONObject

/** hui-root.ts, _renderActionItems (frontend 20261125.1). Keys also identify HA's own dropdown items. */
internal enum class HeaderAction(val icon: String, val key: String, val quickBarKey: String? = null) {
    BACK("arrow-left", "ui.common.back"),
    NOTIFICATIONS("bell", "ui.notification_drawer.title"),
    SIDEBAR("menu", "ui.sidebar.sidebar_toggle"),
    OVERFLOW("dots-vertical", "ui.panel.lovelace.editor.menu.open"),
    ADD("plus", "ui.panel.lovelace.menu.add"),
    DEVICE("devices", "ui.panel.lovelace.menu.add_device_or_integration"),
    DEVICE_BEFORE("devices", "ui.panel.lovelace.menu.add_device"),
    AUTOMATION("robot", "ui.panel.lovelace.menu.create_automation"),
    AREA("sofa", "ui.panel.lovelace.menu.create_area"),
    PERSON("account", "ui.panel.lovelace.menu.add_person"),
    SEARCH("magnify", "ui.panel.lovelace.menu.search_home_assistant"),
    // Mushroom's shortcuts go to the same dialog as Search, scoped by HA's quick-bar-mixin.ts.
    QUICKBAR_ENTITY(SEARCH.icon, SEARCH.key, "e"),
    QUICKBAR_COMMAND(SEARCH.icon, SEARCH.key, "c"),
    QUICKBAR_DEVICE(SEARCH.icon, SEARCH.key, "d"),
    ASSIST("comment-processing-outline", "ui.panel.lovelace.menu.assist_tooltip"),
    REFRESH("refresh", "ui.common.refresh"),
    UNUSED("shape", "ui.panel.lovelace.unused_entities.title"),
    RELOAD("refresh", "ui.panel.lovelace.menu.reload_resources"),
    EDIT("pencil", "ui.panel.lovelace.menu.configure_ui"),
    EDIT_OVERVIEW("pencil", "ui.panel.lovelace.menu.edit_overview"),
    EDIT_AREA("pencil", "ui.panel.lovelace.menu.edit_area"),
    /**
     * The pencil of Security, and from 2027.1 of Lights, Climate and Maintenance (ha-home-summary-panel-base.ts). HA names
     * it `editor.title` of the panel's translations, a file of its own that Vitro doesn't load: this word comes with the
     * others, and content.js finds the button by its place.
     */
    EDIT_PANEL("pencil", "ui.common.edit"),
    /** A device's button on Home's Other devices: the page's own event, with the device ([HeaderHandoff]). Not a toolbar button. */
    ASSIGN_AREA("home-plus", "ui.panel.lovelace.strategy.home-other-devices.assign_area"),
    /** "Learn more" on Home's welcome ([HomeWelcome]): content.js presses HA's own button. Not a toolbar button. */
    WELCOME("home-assistant", "ui.panel.home.banner.learn_more"),
    /** ha-sidebar's hold on its menu: HA's own sidebar editor (showEditSidebarDialog). Not a toolbar button. */
    EDIT_SIDEBAR("pencil", "ui.sidebar.edit_sidebar");

    val label: String get() = HaText.ui(key)

    /**
     * What a tap on it opens, for "Opening Notifications" while Home Assistant's page loads. Null for what works on the
     * dashboard itself, such as its editor: that's named by the view.
     */
    val opens: String? get() = when (this) {
        NOTIFICATIONS, ADD, DEVICE, DEVICE_BEFORE, AUTOMATION, AREA, PERSON -> label
        SEARCH, QUICKBAR_ENTITY, QUICKBAR_COMMAND, QUICKBAR_DEVICE -> HaText.ui("ui.common.search")
        else -> null
    }?.ifBlank { null }
}

internal data class HeaderActions(
    val buttons: List<HeaderAction> = emptyList(),
    val overflow: List<HeaderAction> = emptyList(),
    /** What + offers, in the words of the release. */
    val add: List<HeaderAction> = emptyList(),
) {
    companion object {
        /** What only an administrator may open, checked again as it's tapped. */
        val adminOnly = setOf(HeaderAction.EDIT_AREA, HeaderAction.EDIT_PANEL, HeaderAction.ASSIGN_AREA)
        /** Everything a release's + offers ([offers]), for an administrator alone. */
        val addItems = setOf(HeaderAction.DEVICE, HeaderAction.DEVICE_BEFORE, HeaderAction.AUTOMATION, HeaderAction.AREA, HeaderAction.PERSON)

        private fun offers(config: JSONObject?) = listOf(
            if (HaRelease.has(HaChange.ADD_DEVICE_OR_INTEGRATION, config)) HeaderAction.DEVICE else HeaderAction.DEVICE_BEFORE,
            HeaderAction.AUTOMATION, HeaderAction.AREA, HeaderAction.PERSON,
        )

        fun forView(owner: VitroView, narrow: Boolean): HeaderActions {
            // These panels have a header of their own, with one action at most. The kiosk hides hui-root's actions, never this.
            val drawn = owner.drawnDashboard()
            if (drawn in StrategyPanels.SINGLE) {
                val edits = drawn == SecurityPanel.PANEL || HaRelease.hasReported(HaChange.SUMMARY_PANEL_EDITORS, owner.session?.haConfig?.invoke() ?: JSONObject())
                val admin = owner.session?.haUser?.invoke()?.optBoolean("is_admin") == true
                return if (admin && edits) HeaderActions(listOf(HeaderAction.EDIT_PANEL)) else HeaderActions()
            }
            if (owner.hideHeader) return HeaderActions()
            val config = owner.session?.haConfig?.invoke()
            val admin = owner.session?.haUser?.invoke()?.optBoolean("is_admin") == true
            val components = config?.optJSONArray("components")
            val home = owner.drawnDashboard() == HomeDashboardStrategy.PANEL
            val buttons = mutableListOf<HeaderAction>()
            val overflow = mutableListOf<HeaderAction>()
            val primary = if (narrow) overflow else buttons
            if (admin) primary += HeaderAction.ADD
            primary += HeaderAction.SEARCH
            if (components != null && (0 until components.length()).any { components.opt(it) == "conversation" }) {
                primary += HeaderAction.ASSIST
            }
            if (home) {
                // ha-panel-home.ts:236-257 supplies extra actions and sets no-edit.
                val path = owner.dashboard?.views?.getOrNull(owner.currentViewIndex)?.path
                if (path.isNullOrEmpty() || path == "overview") primary += HeaderAction.EDIT_OVERVIEW
                else if (admin && path.startsWith("areas-")) primary += HeaderAction.EDIT_AREA
            } else {
                if (owner.header.yamlDashboard()) {
                    overflow += HeaderAction.REFRESH
                    overflow += HeaderAction.UNUSED
                }
                if (!owner.header.isEnergyPanel && owner.header.yamlResources) overflow += HeaderAction.RELOAD
                if (admin && config?.optBoolean("recovery_mode") != true) {
                    // Edit is the only item with overflow_can_promote.
                    if (overflow.isEmpty()) buttons += HeaderAction.EDIT else overflow += HeaderAction.EDIT
                }
            }
            if (overflow.isNotEmpty()) buttons += HeaderAction.OVERFLOW
            return HeaderActions(buttons, overflow, if (HeaderAction.ADD in buttons) offers(config) else emptyList())
        }
    }
}

/** Both the ordinary toolbar and the fixed subview row end in the same action items. */
internal class HeaderButtons(private val owner: VitroView, private val theme: ResolvedTheme, private val panel: Boolean = false) : MirrorLinearLayout(owner.context) {
    private var shown: HeaderActions? = null
    private var words = -1L
    private var rtl = false

    fun bind(narrow: Boolean): Int {
        val actions = HeaderActions.forView(owner, narrow)
        val side = owner.px(48f)
        val isRtl = pageRtl()
        if (shown != actions || words != HaText.version || rtl != isRtl) {
            shown = actions
            words = HaText.version
            rtl = isRtl
            removeAllViews()
            for (item in actions.buttons) {
                val entries = when (item) {
                    HeaderAction.OVERFLOW -> actions.overflow
                    HeaderAction.ADD -> actions.add
                    else -> emptyList()
                }
                addView(owner.headerButton(item, theme, panel) { anchor ->
                    if (entries.isEmpty()) owner.header.invokeAction(item)
                    else owner.header.menu.show(anchor, entries, theme)
                }, LayoutParams(side, side))
            }
        }
        return actions.buttons.size * side
    }
}

internal fun VitroView.headerButton(
    action: HeaderAction,
    theme: ResolvedTheme,
    panel: Boolean = false,
    click: (View) -> Unit,
) = MdiIconView(context).apply {
    val icon = if (action == HeaderAction.BACK && pageRtl(this@headerButton)) "arrow-right" else action.icon
    setIcon("mdi:$icon", theme.headerText(panel))
    glyphPx = 24f * dp
    contentDescription = action.label
    isFocusable = true
    applyHaRipple(this, 24f * dp, theme.dark)
    setGuardedClickListener(onClick = click)
}

// typography.globals.ts:11-33. The scale is in the default size, so an explicit size replaces it.
internal fun ResolvedTheme.headerSize(title: Boolean): Float {
    val size = vars[if (title) "ha-font-size-xl" else "ha-font-size-m"]
    // ThemeResolver has already substituted var() in the theme's CSS expressions.
    return size?.let { MdCascade.length(it, 16f, 16f) }?.takeIf { it.isFinite() && it >= 0f }
        ?: (if (title) 20f else 14f) * haFontScale
}
