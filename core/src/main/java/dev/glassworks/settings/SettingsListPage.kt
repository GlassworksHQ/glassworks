/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.manage.PanelHealth
import dev.glassworks.manage.PanelStatus
import dev.glassworks.manage.SettingsNav
import dev.glassworks.manage.manageText
import dev.glassworks.pane.PaneState
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.StackView
import dev.glassworks.ui.UplightStore
import dev.glassworks.ui.Wrap

/**
 * The menu's first page on a narrow screen, where the sidebar has no room beside a page (#4449): how the panel is, over its
 * lamp, then every page's name, two to a row. The names and their order are the sidebar's ([SettingsNav]). [done] stays at the
 * top right. Main thread.
 */
internal class SettingsListPage(context: Context, lights: UplightStore? = null) : LinearLayout(context) {
    var onTap: ((String) -> Unit)? = null

    /** Holds the menu's Done. */
    val done = FrameLayout(context)

    private val g = Glass(context, SETTINGS_COLORS)
    private val title = g.text(18f, Glass.TX, Inter.MEDIUM)
    private val column = LinearLayout(context).apply { orientation = VERTICAL }
    private val page = LitPage(context, column, lights).apply {
        size = LitPage.Light(width = 130f, wide = 520f, high = 156f, under = 28f)
        centre = LAMP_AT
    }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(g.px(24f))
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(page, LayoutParams(-1, -2))
    }
    private var drawn: List<Any?>? = null

    /** The stage has the white button: something needs a look, and this opens its page. */
    var hasPrimary = false
        private set

    init {
        orientation = VERTICAL
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(g.px(SIDE), 0, g.px(12f), 0)
            addView(StackView(context), LayoutParams(g.px(26f), g.px(25f)).apply { marginEnd = g.px(11f) })
            addView(title, LayoutParams(0, -2, 1f))
            addView(done)
        }, LayoutParams(-1, -2))
        addView(scroll, LayoutParams(-1, 0, 1f))
    }

    /** Draws [nav]. [status]: how the panel is, for the stage over the names; without it (the Manage page is off) there's none. */
    fun bind(nav: SettingsNav, status: PanelStatus?) {
        val health = status?.let(::PanelHealth)
        if (health != null) { page.colors = LampLight.of(status.theme); page.level = health.level }
        // The refresh ticks bind the same list again: drawn anew, it would cancel a tap in progress.
        val fix = health?.let { h -> h.main?.let(h::section) }
        val now = listOf(nav, health?.headline, fix, settingsText.language())
        if (now == drawn) return
        drawn = now
        title.text = settingsText("settings.nav.title")
        column.removeAllViews()
        column.setPadding(g.px(SIDE), 0, g.px(SIDE), g.px(20f))
        hasPrimary = fix != null
        val stage = health?.let { stage(it, status.frame, fix) }
        if (stage != null) column.addView(stage, LayoutParams(-1, -2))
        page.stage = stage
        group(settingsText("settings.nav.panel"), nav.panel)
        group(settingsText("settings.nav.panes"), nav.panes)
        if (nav.off.isNotEmpty()) group(settingsText("settings.nav.off", "n" to nav.off.size), nav.off)
        group(SettingsNav.shardsTitle, nav.shards)
        group(settingsText("settings.nav.system"), nav.system)
    }

    /** Lets go of the names: a wide screen has the sidebar. */
    fun clear() { drawn = null; hasPrimary = false; column.removeAllViews(); page.stage = null; page.release() }

    fun release() = page.release()

    /**
     * The headline and the way on at the left, the stack over the lamp on the right. [fix]: the page of what needs a look; it comes
     * before the Overview, which would only say the same again. The two go under one another where they don't fit, and the stage grows.
     */
    private fun stage(health: PanelHealth, frame: String, fix: String?) = LinearLayout(context).apply {
        orientation = HORIZONTAL
        minimumHeight = g.px(STAGE)
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, g.px(8f), 0, g.px(26f))
            addView(g.heading(28f).apply { text = health.headline; setLineSpacing(0f, 1.05f) })
            if (frame.isNotEmpty()) addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                if (health.fine) addView(g.dot(Glass.GREEN), LayoutParams(g.px(8f), g.px(8f)).apply { marginEnd = g.px(9f) })
                addView(g.text(15f, Glass.MU).apply { text = frame }, LayoutParams(0, -2, 1f))
            }, LayoutParams(-1, -2).apply { topMargin = g.px(7f) })
            addView(Wrap(context, g.px(8f), g.px(8f)).apply {
                fix?.let { id -> addView(pill(manageText("manage.overview.openSettings"), id).apply { g.quiet(this, false) }) }
                addView(pill(settingsText("settings.nav.overview") + " ›", SettingsNav.OVERVIEW))
            }, LayoutParams(-1, -2).apply { topMargin = g.px(12f) })
        }, LayoutParams(0, -2, 2 * LAMP_AT - 1f))
        addView(FrameLayout(context).apply {
            addView(StackView(context).apply {
                if (!health.fine) looks = List(3) { StackView.Look.OUTLINE }
                outlines = OverviewPage.FINE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(g.px(104f), g.px(98f), Gravity.CENTER).apply { bottomMargin = g.px(20f) })
        }, LayoutParams(0, -1, 2 * (1 - LAMP_AT)))
    }

    private fun pill(label: String, id: String) = g.ghost(label).apply {
        textSize = 15f
        setPadding(g.px(17f), g.px(13f), g.px(17f), g.px(13f))
        setOnClickListener { onTap?.invoke(id) }
    }

    private fun group(name: String, items: List<SettingsNav.Item>) {
        if (items.isEmpty()) return
        column.addView(g.label(name).apply { textSize = 11.5f; letterSpacing = 0.14f; setPadding(g.px(4f), 0, 0, 0) },
            LayoutParams(-1, -2).apply { topMargin = g.px(if (column.childCount == 0) 6f else 16f); bottomMargin = g.px(8f) })
        items.chunked(2).forEachIndexed { r, row ->
            column.addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                repeat(2) { c -> addView(if (c < row.size) name(row[c]) else View(context), LayoutParams(0, -1, 1f).apply { if (c > 0) marginStart = g.px(GAP) }) }
            }, LayoutParams(-1, -2).apply { if (r > 0) topMargin = g.px(GAP) })
        }
    }

    private fun name(i: SettingsNav.Item) = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = g.px(54f)
        setPadding(g.px(14f), g.px(8f), g.px(12f), g.px(8f))
        background = g.surface(16f)
        val quiet = i.state?.kind == PaneState.Kind.CANT_RUN || i.state?.kind == PaneState.Kind.OFF
        addView(g.text(16.5f, if (quiet) Glass.MU else Glass.TX).apply { text = i.title; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.05f) }, LayoutParams(0, -2, 1f))
        i.state?.statusWord?.let { word ->
            addView(g.dot(SettingsSidebar.dotColor(i.state)).apply { contentDescription = settingsText("settings.nav.status", "word" to word) },
                LayoutParams(g.px(8f), g.px(8f)).apply { marginStart = g.px(8f) })
        }
        contentDescription = listOfNotNull(i.title, i.state?.statusWord).joinToString(", ")
        isClickable = true
        isFocusable = true
        setOnClickListener { onTap?.invoke(i.id) }
    }

    private companion object {
        const val SIDE = 20f
        const val GAP = 8f
        const val STAGE = 164f
        /** The lamp's middle, as a share of the names' width: under the stack, right of the words. */
        const val LAMP_AT = 0.8f
    }
}
