/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.engine.Drawing
import dev.glassworks.engine.ViewDrawing
import dev.glassworks.pane.SettingsItem

/**
 * Settings → Vitro details while Vitro draws the dashboard: how it draws the view on screen (natively, with cards in browser views
 * of their own, or left to Home Assistant's frontend), each of those cards with where it sits and why, and how it draws
 * each view of the dashboard. The panel's menu and the Manage page both show it, and both read it again while the page
 * is open, so it follows the view on screen. Nothing while Vitro is off ([Drawing] is null then).
 */
object VitroDrawingRows {
    val SHOWN_TITLE: String get() = settingsText("settings.labs.shown")
    val VIEWS_TITLE: String get() = settingsText("settings.labs.views")
    val NOTHING_YET: String get() = settingsText("settings.labs.empty")
    val NOTHING_YET_DETAIL: String get() = settingsText("settings.labs.waiting")
    val NATIVE: String get() = settingsText("settings.labs.native")
    val FRONTEND: String get() = settingsText("settings.labs.frontend")
    val SUBVIEW: String get() = settingsText("settings.labs.subview")
    val HIDDEN: String get() = settingsText("settings.labs.hidden")

    /**
     * The rows for what [drawing] says now, or none while Vitro is off. Which rows there are follows the drawing when they
     * are made; each row reads [drawing] again whenever a surface reads it (the panel's open menu every couple of
     * seconds), so a row never shows a view that's gone. A new count of rows makes the page draw itself again.
     */
    fun items(drawing: () -> Drawing?): List<SettingsItem> {
        fun now() = runCatching(drawing).getOrNull()
        val first = now() ?: return emptyList()
        fun shown() = now()?.shown
        val head = SettingsItem.Info(title = { shown()?.name ?: NOTHING_YET }, detail = { shown()?.let(::detail) ?: NOTHING_YET_DETAIL })
        val cards = first.shown?.islands.orEmpty().indices.map { i ->
            SettingsItem.Info(title = { shown()?.islands?.getOrNull(i)?.where.orEmpty() }, detail = { shown()?.islands?.getOrNull(i)?.why.orEmpty() })
        }
        val sets = first.unreadIconSets.indices.map { i ->
            SettingsItem.Info(title = { now()?.unreadIconSets?.getOrNull(i).orEmpty() }, detail = { now()?.unreadIconSets?.getOrNull(i)?.let(::unread).orEmpty() })
        }
        return listOfNotNull(
            SettingsItem.Group(SHOWN_TITLE, listOf(head) + cards),
            // One view is the one on screen: listed once.
            if (first.views.size < 2) null
            else SettingsItem.States(VIEWS_TITLE) { now()?.views.orEmpty().map { SettingsItem.StateRow(it.name, summary(it), badges = badges(it)) } },
            if (sets.isEmpty()) null else SettingsItem.Group(settingsText("settings.labs.iconSets"), sets),
        )
    }

    private fun unread(set: String) = settingsText("settings.labs.iconSet", "set" to set)

    /** A view in a few words: "Native", "2 browser views" or "Home Assistant's frontend". */
    fun summary(view: ViewDrawing): String = when {
        view.frontend != null -> FRONTEND
        view.islands.isEmpty() -> NATIVE
        else -> browserViews(view.islands.size)
    }

    /** Quiet badges for a view that has no tab of its own: [SUBVIEW], [HIDDEN], or both. */
    fun badges(view: ViewDrawing): List<String> = listOfNotNull(
        SUBVIEW.takeIf { view.subview },
        HIDDEN.takeIf { view.hidden },
    )

    /** The line under the view on screen: who draws it, and why when it isn't Vitro. */
    fun detail(view: ViewDrawing): String = when {
        view.frontend != null -> settingsText("settings.labs.fallback", "type" to view.frontend)
        view.islands.isEmpty() -> settingsText("settings.labs.all")
        else -> settingsText("settings.labs.mixed", "count" to view.islands.size)
    }

    /** The view on screen in the Manage page's Engine tile, short enough for its one line. */
    fun tile(view: ViewDrawing): String = when {
        view.frontend != null -> TILE_FRONTEND
        view.islands.isEmpty() -> TILE_NATIVE
        else -> browserViews(view.islands.size)
    }
    val TILE_NATIVE: String get() = settingsText("settings.labs.allNative")
    val TILE_FRONTEND: String get() = settingsText("settings.labs.haFrontend")

    fun browserViews(n: Int) = settingsText("settings.labs.count", "count" to n)
}
