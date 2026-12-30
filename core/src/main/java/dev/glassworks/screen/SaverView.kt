/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.view.Gravity
import dev.glassworks.KioskPrefs
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem

/**
 * The dashboard view shown over the screensaver (#3923), as the Screen page sets it. Home Assistant decides the cards and
 * their order; the panel only where the block of them sits.
 */
object SaverView {
    /** Home Assistant's default dashboard, which its list leaves out. */
    const val DEFAULT_DASHBOARD = "lovelace"

    /** The room the block keeps round its cards, in dp ([dev.glassworks.engine.Page.openBlock]'s view). */
    const val INSET_DP = 24

    /** Where the block sits. Sides are the screen's own, whatever the language. */
    enum class At(val id: String, val gravity: Int) {
        TOP_LEFT("top_left", Gravity.TOP or Gravity.LEFT),
        TOP("top", Gravity.TOP or Gravity.CENTER_HORIZONTAL),
        TOP_RIGHT("top_right", Gravity.TOP or Gravity.RIGHT),
        BOTTOM_LEFT("bottom_left", Gravity.BOTTOM or Gravity.LEFT),
        BOTTOM("bottom", Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
        BOTTOM_RIGHT("bottom_right", Gravity.BOTTOM or Gravity.RIGHT),

        /** The whole screen, for a view that arranges its cards itself. */
        FULL("full", Gravity.TOP or Gravity.LEFT);

        companion object {
            /** Away from the Photos shard's clock, which is at the bottom left. */
            fun of(id: String?) = entries.firstOrNull { it.id == id } ?: TOP_RIGHT
        }
    }

    enum class Width(val id: String, val dp: Int) {
        SMALL("small", 280), MEDIUM("medium", 360), LARGE("large", 480);

        companion object {
            fun of(id: String?) = entries.firstOrNull { it.id == id } ?: MEDIUM
        }
    }

    /** Why the view didn't show the last time the screensaver was up, or null: the Screen page says so. */
    @Volatile var problem: ViewProblem? = null

    private val VIEW = Regex("^[A-Za-z0-9_.-]{1,100}$")

    /** What someone typed for a view of a dashboard ([viewIn]). */
    sealed interface Typed {
        /** The view's path or number; empty for the first one. */
        data class View(val path: String) : Typed

        /** An address on another dashboard. */
        data object OtherDashboard : Typed

        /** The dashboard's address, with no view in it. */
        data object NoView : Typed

        /** Nothing a view can be called. */
        data object Unreadable : Typed
    }

    /** The view of [dashboard] (its id here) that [typed] names: its path or number, or its whole address as copied from a browser. */
    fun viewIn(typed: String, dashboard: String): Typed {
        val text = typed.trim().substringBefore('?').substringBefore('#')
        val address = "://" in text
        val parts = (if (address) text.substringAfter("://").substringAfter('/', "") else text).split('/').filter { it.isNotEmpty() }
        return when {
            text.isEmpty() -> Typed.View("")
            parts.any { !VIEW.matches(it) } || parts.size > 2 -> Typed.Unreadable
            parts.size == 2 -> if (parts[0] == dashboard) Typed.View(parts[1]) else Typed.OtherDashboard
            // A view may be called what its dashboard is: only an address or a path (`/panels`) is the dashboard's.
            parts.isEmpty() || (parts[0] == dashboard && '/' in text) -> Typed.NoView
            address -> Typed.OtherDashboard
            else -> Typed.View(parts[0])
        }
    }

    /** The block [prefs] ask for on a screen [screenPx] wide with [dp] px to a dp, or null for none. */
    fun block(prefs: KioskPrefs, screenPx: Int, dp: Float): ViewBlock? {
        val dashboard = prefs.saverDashboard.ifEmpty { return null }
        return ViewBlock(
            dashboard = dashboard.takeUnless { it == DEFAULT_DASHBOARD },
            view = prefs.saverView.ifEmpty { null },
            widthPx = if (prefs.saverViewAt == At.FULL) screenPx else minOf((prefs.saverViewWidth.dp * dp).toInt(), screenPx - 2 * (INSET_DP * dp).toInt()),
            clearCards = prefs.saverViewClear,
        )
    }
}
