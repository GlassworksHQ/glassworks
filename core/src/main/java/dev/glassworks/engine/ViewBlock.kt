/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

/**
 * A dashboard view the panel draws over something of its own, its screensaver (#3923): only the cards, as one block with
 * nothing behind it. For looking at: the panel takes every touch.
 */
data class ViewBlock(
    /** The dashboard's `url_path`, or null for Home Assistant's default one. */
    val dashboard: String?,
    /** The view's path or its number, or null for the first one the user sees. */
    val view: String?,
    /** How wide the cards are. They're as tall as they need to be, and shrink to fit when there's less room. */
    val widthDp: Int,
    /** No card backgrounds, borders or shadows, but one soft shade behind them all. */
    val clearCards: Boolean,
)

/** Why a [ViewBlock] can't be drawn. */
enum class ViewProblem {
    /** Home Assistant has no such dashboard or view, or this user may not see it. */
    MISSING,

    /** Some of its cards need Home Assistant's own page. */
    NEEDS_WEB,

    /** A card on it finds its entities by itself (auto-entities, an area card), so the page would follow every entity. */
    PICKS_ENTITIES,

    /** Home Assistant makes the dashboard or view up as it's opened: there are no cards to read. */
    GENERATED,

    /** Home Assistant isn't there now. */
    OFFLINE,
}
