/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.settings.SettingsMenu
import dev.glassworks.theme.Themes
import dev.glassworks.ui.FlowRow
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

/**
 * A small card on the dashboard with something setup left to say ([ShardsNote]) or to ask ([PermissionNote]). It stays until
 * one of its buttons is tapped; the rest of the screen stays the dashboard's. Main thread.
 */
abstract class DashboardNote(context: Context) : FrameLayout(context) {
    /** The light button, and the quiet one beside it. */
    protected var onGo: () -> Unit = {}
    protected var onAside: () -> Unit = {}

    /** The overlays' theme now: reads [KioskPrefs.overlayPick] by default; a test can supply its own. */
    var theme: () -> Themes.Pick = { KioskPrefs(context).overlayPick }

    private val g = Glass(context)
    private var palette: Themes.Palette? = null
    private var kiosk: KioskPrefs? = null
    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in KioskPrefs.THEME_KEYS) post { applyTheme() }
    }
    private val title = g.text(17f, Glass.TX, Inter.MEDIUM).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val body = g.text(14.5f, Glass.MU).apply { setLineSpacing(0f, 1.2f) }
    private val go = button(lit = true) { onGo() }
    private val aside = button(lit = false) { onAside() }
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        elevation = 8 * g.dp
        setPadding(g.px(20f), g.px(18f), g.px(20f), g.px(14f))
        addView(title)
        // On a low screen the words scroll, and the buttons stay.
        addView(ScrollView(context).apply {
            isVerticalFadingEdgeEnabled = true
            overScrollMode = OVER_SCROLL_NEVER
            addView(body)
        }, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = g.px(6f) })
        addView(FlowRow(context, g.px(8f), g.px(4f)).apply { addView(go); addView(aside) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = g.px(12f) })
    }

    init {
        // Over the dashboard, under all that may come up over it: a screensaver (6 dp), a shard's full screen (7 dp) and its
        // call (8 dp), and the panes' layers. What has the screen hides it too, within a tick ([DashboardNotes.sync]).
        elevation = LAYER_DP * g.dp
        addView(card, LayoutParams(-2, -2, Gravity.LEFT or Gravity.TOP).apply {
            leftMargin = g.px(SettingsMenu.CORNER_DP) + g.px(4f) // the corner stays free for its taps
            topMargin = g.px(16f)
            bottomMargin = g.px(16f)
            rightMargin = g.px(16f)
        })
        applyTheme()
        visibility = View.GONE
    }

    private fun button(lit: Boolean, tap: () -> Unit) = g.text(15f, if (lit) Glass.BG else Glass.TX, Inter.MEDIUM).apply {
        gravity = Gravity.CENTER
        minHeight = g.px(48f)
        setPadding(g.px(18f), g.px(10f), g.px(18f), g.px(10f))
        isFocusable = true
        setOnClickListener { tap() }
    }

    /** Takes the active overlay theme and restyles the card when it changes. */
    fun applyTheme() {
        val p = runCatching { theme() }.getOrDefault(Themes.DEFAULT).palette
        if (p == palette) return
        palette = p
        val look = OverlayLook(p)
        card.background = GradientDrawable().apply {
            cornerRadius = 20 * g.dp
            setColor(look.glass)
            setStroke(g.px(1f).coerceAtLeast(1), look.edge)
        }
        title.setTextColor(look.glassInk)
        body.setTextColor(look.colors.mu)
        go.setTextColor(look.glass)
        go.background = GradientDrawable().apply { cornerRadius = 999f; setColor(look.glassInk) }
        aside.setTextColor(look.glassInk)
        aside.background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(look.colors.s2)
            setStroke(g.px(1f).coerceAtLeast(1), look.edge)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyTheme()
        kiosk = runCatching { KioskPrefs(context) }.getOrNull()?.also { it.registerListener(themeChanged) }
    }

    override fun onDetachedFromWindow() {
        kiosk?.unregisterListener(themeChanged)
        kiosk = null
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = MeasureSpec.getSize(widthMeasureSpec) - g.px(SettingsMenu.CORNER_DP) - g.px(20f)
        (card.layoutParams as LayoutParams).width = if (room > g.px(MAX_DP)) g.px(MAX_DP) else -1
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    val isShowing: Boolean get() = visibility == View.VISIBLE

    /** Shows it. Without [go] there's only the quiet button. */
    protected fun say(title: String, body: String, go: String?, aside: String) {
        applyTheme()
        this.title.says(title)
        this.body.says(body)
        this.go.says(go.orEmpty())
        this.go.visibility = if (go == null) View.GONE else View.VISIBLE
        this.aside.says(aside)
        visibility = View.VISIBLE
    }

    private fun TextView.says(what: String) { if (text.toString() != what) text = what }

    fun hide() { visibility = View.GONE }

    companion object {
        private const val MAX_DP = 380f
        const val LAYER_DP = 5f
    }
}
