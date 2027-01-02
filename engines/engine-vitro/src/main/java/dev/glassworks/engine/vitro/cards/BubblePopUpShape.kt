/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/**
 * Where Bubble Card 3.4.3 puts an open pop-up in a window of [width] x [height] CSS px (cards/pop-up/styles.css and
 * `_applyPopupVariables`, create.js), in its default mode: a sheet docked to the bottom, under 56 px of the page.
 * [safeTop]: the window's top inset. [headerHeight]: its header button's (50, or a large layout's rows). [button]: its
 * round buttons', one row. [aside]: what a sidebar takes of the window beside it, where it's centered. Everything in
 * CSS px; measured on HA's frontend, window by window, in `bubble-pop-up.json`.
 */
internal class BubblePopUpShape(
    private val raw: JSONObject, private val old: Boolean, private val width: Float, private val height: Float,
    safeTop: Float = 0f, private val headerHeight: Float = 50f, private val button: Float = headerHeight, aside: Float = 0f,
    /** `--bubble-pop-up-gap` in CSS px: sets the standalone header-to-content reserve (`styles.css:955`). */
    contentGap: Float = CONTENT_GAP,
    /** `.bubble-pop-up-container`'s `gap` in CSS px: sits between the grid and the 66 px `::after` spacer (`styles.css:9, 313`). */
    containerGap: Float = contentGap,
    /** Whether the page reads right to left (`styles.css:147-148, 732-846`). */
    private val rtl: Boolean = false,
) {
    /** From 600 px the pop-up has its own width, centred; below it fills the window. */
    private val window = width + aside
    private val desktop = window >= 600f
    private fun css(key: String, default: Float) = length(raw.opt(key), window, height) ?: default

    val popUpWidth: Float = if (desktop) css("width_desktop", 540f) else width
    val left: Float = if (desktop) (width - popUpWidth) / 2f else if (rtl) css("margin", 7f) - 7f else 7f - css("margin", 7f)
    val top: Float = 56f + safeTop + css(if (window >= 768f) "margin_top_desktop" else "margin_top_mobile", 0f)

    /** The old format's shell is as tall as the window, so its end hangs below it. */
    val popUpHeight: Float = if (old) height else (height - top).coerceAtLeast(0f)

    val showsHeader = raw.optBoolean("show_header", true)
    val showsClose = showsHeader && raw.optBoolean("show_close_button", true)
    private val closeFirst = raw.text("buttons_position") == "left"
    private val closeAtLeft = closeFirst != rtl

    val headerTop = top + PADDING
    val closeLeft: Float = if (closeAtLeft) left + PADDING else left + popUpWidth - PADDING - button
    val headerLeft: Float = if (closeAtLeft && showsClose) closeLeft + button + CLOSE_GAP else left + PADDING
    val headerWidth: Float = popUpWidth - 2 * PADDING - if (showsClose) button + CLOSE_GAP else 0f

    /**
     * Its content's scroller: under the header's box (18 px over it, 22 under) and the shell's 8 px gap, less the 50 px
     * the content reaches up behind the header; the newer format keeps 8 px of those. Without a header, the whole pop-up.
     */
    val containerTop: Float = if (!showsHeader) top else top + PADDING + headerHeight + 22f + SHELL_GAP - 50f + if (old) 0f else SHELL_GAP
    val containerHeight: Float = top + popUpHeight - containerTop

    val paddingTop: Float = if (old || !showsHeader) PADDING else maxOf(PADDING, PADDING + contentGap - SHELL_GAP)
    val paddingBottom: Float = if (old) 140f + (top - 56f) else 84f + containerGap

    /** How far its content fades at the scroller's top and end: always in the old format, else once it scrolls. */
    fun fades(scrolls: Boolean): Pair<Float, Float> = when {
        old -> 24f to 40f
        !scrolls -> 0f to 0f
        else -> (if (showsHeader) 24f else PADDING) to 16f
    }

    companion object {
        const val PADDING = 18f
        const val SHELL_GAP = 8f

        /** Between the cards of the old format, which its stack lays out (`--bubble-pop-up-gap`). */
        const val CONTENT_GAP = 14f
        private const val CLOSE_GAP = 14f
        private val LENGTH = Regex("""^\s*(-?\d*\.?\d+)(px|vh|vw|)\s*$""")

        /**
         * A length option as CSS reads it: px, vh, vw or a bare 0. Null for none and for what CSS drops (a number without a
         * unit), which leaves Bubble's own value; `native-options.json` leaves the others (`calc()`, `%`) to Bubble.
         */
        fun length(value: Any?, width: Float, height: Float): Float? {
            val (number, unit) = LENGTH.find(value?.toString() ?: return null)?.destructured ?: return null
            val n = number.toFloat()
            return when (unit) {
                "px" -> n
                "vh" -> n * height / 100f
                "vw" -> n * width / 100f
                else -> n.takeIf { it == 0f }
            }
        }
    }
}
