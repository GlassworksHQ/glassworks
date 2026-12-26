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
import android.widget.TextView
import dev.glassworks.brand.Tokens
import dev.glassworks.manage.SettingsNav
import dev.glassworks.pane.ChipTone
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.chipTone
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.StackView

/**
 * The settings menu's sidebar, drawn from [SettingsNav] as the Manage page draws its own: the mark with
 * "Settings" and the frame's name, then Overview, Panel, Panes and System. A pane has a dot in its
 * status colour at the row's end; one that can't run is greyed; the ones turned off fold under "Off · N".
 * The list scrolls when it doesn't fit; [foot] stays at the bottom (the panel's Done). Main thread.
 */
class SettingsSidebar(context: Context) : LinearLayout(context) {

    var onTap: ((String) -> Unit)? = null

    /** What sits under the list, always reachable: the panel puts Done here. */
    val foot = FrameLayout(context)

    private val g = Glass(context, SETTINGS_COLORS)
    private val heading = g.text(18f, Glass.TX, Inter.MEDIUM)
    private val frameName = g.text(13.5f, Glass.MU).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(g.px(24f))
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(list, LayoutParams(-1, -2))
    }

    init {
        orientation = VERTICAL
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(g.px(10f), 0, g.px(8f), 0)
            addView(StackView(context), LayoutParams(g.px(26f), g.px(25f)).apply { marginEnd = g.px(12f) })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(heading)
                addView(frameName, LayoutParams(-1, -2).apply { topMargin = g.px(2f) })
            }, LayoutParams(0, -2, 1f))
        }, LayoutParams(-1, -2))
        addView(scroll, LayoutParams(-1, 0, 1f).apply { topMargin = g.px(10f) })
        addView(foot, LayoutParams(-1, -2).apply { topMargin = g.px(8f) })
    }

    /** The list fits without scrolling (tests). */
    val fits: Boolean get() = list.height <= scroll.height

    /** Draws [nav] with [selected] picked. [overview]: the menu has an Overview. [frame]: the frame's name, under "Settings". */
    fun bind(nav: SettingsNav, selected: String?, overview: Boolean, frame: String) {
        // The refresh ticks bind the same list again: drawn anew, it would cancel a tap in progress.
        val key = listOf(nav, selected, overview, frame, settingsText.language())
        if (key == drawn) return
        drawn = key
        val moved = selected != shown
        shown = selected
        heading.text = settingsText("settings.nav.title")
        frameName.text = frame
        frameName.visibility = if (frame.isEmpty()) View.GONE else View.VISIBLE
        list.removeAllViews()
        if (overview) add(row(SettingsNav.OVERVIEW, settingsText("settings.nav.overview"), selected))
        group(settingsText("settings.nav.panel"), nav.panel.map { row(it.id, it.title, selected) })
        val off = if (nav.off.isEmpty()) emptyList() else {
            val open = nav.off.any { it.id == selected }
            listOf(fold(nav.off.size, open) { onTap?.invoke(nav.off.first().id) }) + if (open) nav.off.map { row(it.id, it.title, selected, it.state) } else emptyList()
        }
        group(settingsText("settings.nav.panes"), nav.panes.map { row(it.id, it.title, selected, it.state) } + off)
        group(SettingsNav.shardsTitle, nav.shards.map { row(it.id, it.title, selected) })
        group(settingsText("settings.nav.system"), nav.system.map { row(it.id, it.title, selected) })
        // A page picked from elsewhere (the Overview's list) brings its row into view; the refresh ticks don't move the list.
        if (moved) scroll.post {
            val row = (0 until list.childCount).map(list::getChildAt).firstOrNull { it.isSelected } ?: return@post
            if (row.top < scroll.scrollY || row.bottom > scroll.scrollY + scroll.height) scroll.scrollTo(0, row.top - (scroll.height - row.height) / 2)
        }
    }

    /** Lets go of the list: a narrow screen has [SettingsListPage]. */
    fun clear() { drawn = null; shown = null; list.removeAllViews() }

    /** The page the list was last drawn for. */
    private var shown: String? = null

    /** What the list was last drawn from. */
    private var drawn: List<Any?>? = null

    private fun group(title: String, rows: List<View>) {
        if (rows.isEmpty()) return
        list.addView(g.label(title).apply { setPadding(g.px(12f), 0, 0, 0) },
            LayoutParams(-1, -2).apply { topMargin = g.px(14f); bottomMargin = g.px(4f) })
        rows.forEach(::add)
    }

    private fun add(v: View) {
        v.minimumHeight = g.px(ROW_DP)
        v.setPadding(v.paddingLeft, g.px(8f), v.paddingRight, g.px(8f))
        list.addView(v, LayoutParams(-1, -2).apply { topMargin = g.px(2f) })
    }

    private fun row(id: String, title: String, selected: String?, state: PaneState? = null) = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(g.px(12f), 0, g.px(12f), 0)
        val on = id == selected
        val color = when {
            state?.kind == PaneState.Kind.CANT_RUN -> g.colors.fa
            // The page that's open stands out, as in Manage's menu.
            on -> Glass.TX
            else -> Glass.MU
        }
        // A long name ("Home Assistant & dashboard" in the S1's narrow sidebar) takes a second line.
        addView(g.text(16f, color).apply { text = title; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.1f) }, LayoutParams(0, -2, 1f))
        // The pane's state as a dot at the row's end, every name at the same x; its word is the Overview's chip.
        state?.statusWord?.let { word ->
            addView(g.dot(dotColor(state)).apply { contentDescription = settingsText("settings.nav.status", "word" to word) }, LayoutParams(g.px(8f), g.px(8f)).apply { marginStart = g.px(10f) })
        }
        background = if (on) g.surface(Tokens.R_PANE.toFloat()) else null
        isSelected = on
        contentDescription = title
        isClickable = true
        setOnClickListener { onTap?.invoke(id) }
    }

    /** "Off · N" and a chevron, quieter than a row: right while folded, down while open. */
    private fun fold(n: Int, open: Boolean, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(g.px(12f), 0, g.px(12f), 0)
        addView(g.text(13f, g.colors.fa, Inter.MEDIUM).apply { text = settingsText("settings.nav.off", "n" to n); isAllCaps = true; letterSpacing = 0.12f }, LayoutParams(0, -2, 1f))
        addView(TextView(context).apply {
            text = "›"; textSize = 20f; setTextColor(g.colors.fa); includeFontPadding = false
            rotation = if (open) 90f else 0f
        })
        contentDescription = settingsText("settings.nav.offLabel", "n" to n)
        isClickable = true
        setOnClickListener { onClick() }
    }

    companion object {
        /** A sidebar row's height, in dp. */
        const val ROW_DP = 40f

        /** A pane's status colour: green while it runs, rose for a problem, faint otherwise (#243). */
        fun dotColor(state: PaneState): Int = when (state.chipTone) {
            ChipTone.OK -> Glass.GREEN
            ChipTone.PROBLEM -> Glass.ROSE
            ChipTone.QUIET -> Glass.FA
        }
    }
}
