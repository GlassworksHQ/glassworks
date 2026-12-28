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
import dev.glassworks.KioskPrefs
import dev.glassworks.i18n.Catalog
import dev.glassworks.settings.SettingsMenu
import dev.glassworks.settings.settingsText
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

private val T = Catalog("onboarding")

/**
 * What became of a shard picked in setup, told on the dashboard once setup is over (#1878): it couldn't be added and why,
 * or it is there and starts with the app. For what setup itself couldn't tell anymore, since a download never holds it
 * up. It stays until its button is tapped; the rest of the screen stays the dashboard's. Main thread.
 */
class ShardsNote(context: Context) : FrameLayout(context) {
    /** What it says, about [those], and whether a restart of the app helps ([of]). */
    class Says(val title: String, val body: String, val those: List<ShardsInSetup.Fate>, val restart: Boolean)

    /** It was read. */
    var onTold: ((Says) -> Unit)? = null

    /** Restart now. */
    var onRestart: ((Says) -> Unit)? = null

    /** The overlays' theme now: reads [KioskPrefs.overlayPick] by default; a test can supply its own. */
    var theme: () -> Themes.Pick = { KioskPrefs(context).overlayPick }

    private val g = Glass(context)
    private var says: Says? = null
    private var palette: Themes.Palette? = null
    private var kiosk: KioskPrefs? = null
    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in KioskPrefs.THEME_KEYS) post { applyTheme() }
    }
    private val title = g.text(17f, Glass.TX, Inter.MEDIUM).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val body = g.text(14.5f, Glass.MU).apply { setLineSpacing(0f, 1.2f) }
    private val restart = button(lit = true) { says?.let { onRestart?.invoke(it) } }
    private val read = button(lit = false) { says?.let { onTold?.invoke(it) } }
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        elevation = 8 * g.dp
        setPadding(g.px(20f), g.px(18f), g.px(20f), g.px(14f))
        addView(title)
        addView(body, LinearLayout.LayoutParams(-2, -2).apply { topMargin = g.px(6f) })
        addView(LinearLayout(context).apply {
            addView(restart, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = g.px(8f) })
            addView(read, LinearLayout.LayoutParams(-2, -2))
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = g.px(12f) })
    }

    init {
        // Over the dashboard and the panes' layers, under setup and the menu, as the corner hint.
        elevation = 19 * g.dp
        addView(card, LayoutParams(-2, -2, Gravity.LEFT or Gravity.TOP).apply {
            leftMargin = g.px(SettingsMenu.CORNER_DP) + g.px(4f) // the corner stays free for its taps
            topMargin = g.px(16f)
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
        restart.setTextColor(look.glass)
        restart.background = GradientDrawable().apply { cornerRadius = 999f; setColor(look.glassInk) }
        read.setTextColor(look.glassInk)
        read.background = GradientDrawable().apply {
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

    /** Shows [now], or goes with null. */
    fun show(now: Says?) {
        says = now
        if (now != null) {
            applyTheme()
            if (title.text.toString() != now.title) title.text = now.title
            if (body.text.toString() != now.body) body.text = now.body
            restart.text = T("onboarding.extras.note.restart")
            restart.visibility = if (now.restart) View.VISIBLE else View.GONE
            read.text = settingsText("settings.hint.dismiss")
        }
        visibility = if (now != null) View.VISIBLE else View.GONE
    }

    companion object {
        private const val MAX_DP = 380f

        /** What there is to tell now: nothing while one still downloads, then what failed, then what is ready. */
        fun of(shards: ShardsInSetup): Says? {
            if (shards.busy) return null
            shards.failures.takeIf { it.isNotEmpty() }?.let { failed ->
                val why = if (failed.map { it.why }.distinct().size == 1) failed.first().why.orEmpty() else ShardsStep.said(failed)
                return Says(T("onboarding.extras.note.failed", "count" to failed.size, "names" to failed.joinToString { it.name }), "$why\n${T("onboarding.extras.note.settings")}", failed, restart = false)
            }
            shards.ready.takeIf { it.isNotEmpty() }?.let { ready ->
                return Says(T("onboarding.extras.note.ready", "count" to ready.size, "names" to ready.joinToString { it.name }), T("onboarding.extras.note.starts", "count" to ready.size), ready, restart = true)
            }
            return null
        }
    }
}
