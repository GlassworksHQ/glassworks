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

    /** The view [typed] names: its path or number, or its whole address as copied from a browser. Null when it's neither. */
    fun viewIn(typed: String): String? {
        val path = typed.trim().substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        return path.takeIf { it.isEmpty() || VIEW.matches(it) }
    }

    /** The block [prefs] ask for on a screen [screenDp] wide, or null for none. */
    fun block(prefs: KioskPrefs, screenDp: Int): ViewBlock? {
        val dashboard = prefs.saverDashboard.ifEmpty { return null }
        return ViewBlock(
            dashboard = dashboard.takeUnless { it == DEFAULT_DASHBOARD },
            view = prefs.saverView.ifEmpty { null },
            widthDp = if (prefs.saverViewAt == At.FULL) screenDp else minOf(prefs.saverViewWidth.dp, screenDp),
            clearCards = prefs.saverViewClear,
        )
    }
}
