/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

/**
 * A dashboard view the panel draws over something of its own: only the cards, as one block with nothing behind it. Over
 * the screensaver (#3923) it's for looking at, with [taps] for its buttons. In a notification people [use] it.
 */
data class ViewBlock(
    /** The dashboard's `url_path`, or null for Home Assistant's default one. */
    val dashboard: String?,
    /** The view's path or its number, or null for the first one the user sees. */
    val view: String?,
    /** How wide the cards are, in device px: the page's CSS px aren't the app's dp ([CssPx]). They're as tall as they need to be, and shrink to fit when there's less room. */
    val widthPx: Int,
    /** No card backgrounds, borders or shadows. Over the screensaver there is one soft shade behind them all. */
    val clearCards: Boolean,
    /** Set when people use the cards as on the dashboard. Null: they only look at them. */
    val use: Use? = null,
    /** What the cards are drawn for: a photo, or whatever the block is placed on. */
    val ink: Ink = Ink.OVER_A_PHOTO,
    /** Set over the screensaver, where a button may work with one tap. The view is a [TapTarget] then. */
    val taps: Taps? = null,
) {
    /**
     * A tap that sends a command to Home Assistant does just that. [wake] hears of every other one: what it's for is on
     * the dashboard. Main thread.
     */
    class Taps(val wake: () -> Unit)

    /** The view of a block with [taps]. */
    interface TapTarget {
        /** Whether one of the cards takes a tap here, in the window's px. The panel keeps every other touch. */
        fun takesTap(x: Float, y: Float): Boolean
    }

    /**
     * Colors that read on what is behind the block: [dark] picks the theme's light or dark side, and [clearCards] write in
     * [text] and [quiet]. [ground]: what is behind is this one solid color. The cards are filled with it, which looks as clear
     * as nothing at all, and the menus and dialogs they open have a surface.
     */
    data class Ink(val dark: Boolean, val text: Int, val quiet: Int, val ground: Int? = null) {
        companion object {
            /** Light text, whatever the photo. */
            val OVER_A_PHOTO = Ink(dark = true, text = 0xFFFFFFFF.toInt(), quiet = 0xFFECECEC.toInt())
        }
    }

    /**
     * What the cards do goes where it goes from the dashboard: their actions to Home Assistant, a link to the page. More
     * Info and pop-ups open on the page too, under the block: [onSheet] says when one of its cards opened one (true) and
     * when the page has none any more (false), so that the block can step aside. [onDialog]: a card opened a dialog of
     * Home Assistant's own page, or Assist, and nobody hears when that closes. Main thread.
     *
     * [aside]: it stepped aside for a sheet that an earlier block of the same view opened, so it hears when that is gone.
     */
    class Use(val onSheet: (open: Boolean) -> Unit, val aside: Boolean = false, val onDialog: () -> Unit)
}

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
