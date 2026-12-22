/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * Where FullCalendar leaves a month grid whose weeks don't fit. It scrolls to today's week (its top, plus 1 for the
 * line above it) each time a row's measured height changes, and the browser clamps that to the scroll there is then
 * (DayGridLayout.updateScrollY, fullcalendar 7.1.5 chunks/34962c89.js:230-244). So the scroll is today's week clamped
 * to the window the grid had at its rows' last change, and HA's card passes through more than one window: it lays out
 * under its wide header and switches to the narrow one 250 ms later (hui-calendar-card.ts:298-311). When the weeks
 * already sat at their least height under the wide header, the switch only shrinks the window and no row changes,
 * so the scroll stays at the wide window's limit; whether a row changes once more after the switch, which takes it
 * to the narrow window's limit, is a race inside HA's page. GeckoView ended `s-calendar-title-living-room` at 324 px
 * at 3.17 in five runs of five on 2026-12-02 and at 11.37 in CI's run 47303335908 (#1453).
 *
 * Under the parity triage rule each of those is what HA draws, so the device run draws Vitro at the one HA's page
 * shows on that screen ([CalendarCardView.monthScrollHold]); Vitro itself draws [settled], the more common one.
 */
internal object MonthScroll {
    /** The window the grid had at its rows' last change. */
    enum class Window {
        /** The one it ends in, under HA's narrow header. */
        FINAL,
        /** HA's wide header's, before its 250 ms switch. */
        WIDE_HEADER,
        /** Under FullCalendar's narrow weekday names, where they end wide (HA's narrow header). */
        NARROW_NAMES,
    }

    /**
     * Each place the grid can end, CSS px: [content] the weeks at their least height (in GeckoView's lines), [visible]
     * the window it ends in, [target] today's week's top plus 1 (null: today isn't in the grid, which FullCalendar
     * leaves at the top), [wideHeader] and [narrowNames] the earlier windows (null: none). An earlier window counts only
     * when it's larger than [visible] and the weeks already overflowed it at their least height: in one that held
     * them, they stretch, and the next window's change moves their rows, which scrolls again.
     */
    fun outcomes(content: Float, visible: Float, target: Float?, wideHeader: Float?, narrowNames: Float?): Map<Window, Float> {
        if (content <= visible + 0.5f || target == null) return mapOf(Window.FINAL to 0f)
        val out = LinkedHashMap<Window, Float>()
        out[Window.FINAL] = target.coerceIn(0f, content - visible)
        for ((w, window) in listOf(Window.WIDE_HEADER to wideHeader, Window.NARROW_NAMES to narrowNames)) {
            if (window == null || window <= visible || content <= window + 0.5f) continue
            out[w] = target.coerceIn(0f, content - window)
        }
        return out
    }

    /**
     * The one Vitro draws: the wide header's limit when there is one (the weeks overflowed the wide header's window, so
     * the switch moved no row, the common outcome), else the final window's.
     */
    fun settled(outcomes: Map<Window, Float>): Window = if (Window.WIDE_HEADER in outcomes) Window.WIDE_HEADER else Window.FINAL
}
