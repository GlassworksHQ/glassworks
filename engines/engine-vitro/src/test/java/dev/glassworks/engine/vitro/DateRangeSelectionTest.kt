/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.PickerPlacement
import dev.glassworks.engine.vitro.cards.monthWeeks
import dev.glassworks.engine.vitro.energy.DateRangeSelection
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/** The date range picker's days and place, as HA's own picker gave them in a touch browser and in Firefox. */
class DateRangeSelectionTest {
    private fun day(month: Int, day: Int): LocalDate = LocalDate.parse("2026-%02d-%02d".format(month, day))
    private val picker = DateRangeSelection(day(11, 12), day(11, 12), DayOfWeek.SUNDAY, day(11, 12))
    private fun shown() = "${picker.first}/${picker.last} ${picker.month}"

    @Test
    fun aTapStartsARangeTheNextEndsItAndTheOneAfterStartsOver() {
        assertEquals("2026-11-12/2026-11-12 2026-11", shown())
        picker.tap(day(11, 5))
        assertEquals("2026-11-05/2026-11-05 2026-11", shown())
        picker.tap(day(11, 9))
        assertEquals("2026-11-05/2026-11-09 2026-11", shown())
        picker.tap(day(11, 20))
        assertEquals("2026-11-20/2026-11-20 2026-11", shown())
        // Backwards too.
        picker.tap(day(11, 3))
        assertEquals("2026-11-03/2026-11-20 2026-11", shown())
    }

    @Test
    fun aDayOfTheNextMonthShowsItsMonthAndARangeRunsAcrossThem() {
        picker.tap(day(12, 1))
        assertEquals("2026-12-01/2026-12-01 2026-12", shown())
        picker.turn(-1)
        picker.turn(-1)
        assertEquals("2026-12-01/2026-12-01 2026-10", shown())
        picker.tap(day(10, 4))
        assertEquals("2026-10-04/2026-12-01 2026-10", shown())
        picker.showToday()
        assertEquals("2026-10-04/2026-12-01 2026-11", shown())
    }

    @Test
    fun aMonthIsWholeWeeksFromTheUsersFirstDay() {
        val november = monthWeeks(picker.month, picker.firstWeekday)
        assertEquals(listOf(day(11, 1), day(11, 29)), listOf(november.first().first(), november.last().first()))
        assertEquals(day(12, 5), november.last().last())
        assertEquals(5, november.size)
        val monday = monthWeeks(picker.month, DayOfWeek.MONDAY)
        assertEquals(listOf(day(10, 26), day(12, 6)), listOf(monday.first().first(), monday.last().last()))
        // February 2026 is four weeks from a Sunday.
        assertEquals(4, monthWeeks(picker.apply { turn(-9) }.month, DayOfWeek.SUNDAY).size)
    }

    private fun place(h: Int, top: Int, placement: PickerPlacement = PickerPlacement(), rtl: Boolean = false, left: Int = 395) =
        placement.place(1080, h, intArrayOf(left, top, left + 24, top + 24), 466, 538, 16, 8, rtl).let { listOf(it.left, it.top, it.height) }

    @Test
    fun thePopoverOpensUnderItsButtonAndWhereThereIsRoom() {
        assertEquals(listOf(395, 120, 538), place(900, 96))
        // No room under it, all of it over it.
        assertEquals(listOf(395, 162, 538), place(900, 700))
        // Room for all of it nowhere: the roomier side, as tall as fits.
        assertEquals(listOf(395, 224, 360), place(600, 200))
        assertEquals(listOf(395, 16, 384), place(600, 400))
        assertEquals(listOf(395, 162, 538), place(900, 700, PickerPlacement(above = true)))
        assertEquals(listOf(395, 120, 538), place(900, 96, PickerPlacement(above = true)))
    }

    @Test
    fun thePopoverStartsWhereTheCardSays() {
        assertEquals(listOf(661 + 24 - 466, 120, 538), place(900, 96, rtl = true, left = 661))
        assertEquals(395 + 24 - 466 + 55, place(900, 96, PickerPlacement(horizontal = PickerPlacement.Horizontal.END)).first())
        assertEquals(700 + 24 - 466, place(900, 96, PickerPlacement(horizontal = PickerPlacement.Horizontal.END), left = 700).first())
        assertEquals(700 + 12 - 233, place(900, 96, PickerPlacement(horizontal = PickerPlacement.Horizontal.CENTER), left = 700).first())
        // Kept inside the window.
        assertEquals(1080 - 8 - 466, place(900, 96, left = 900).first())
    }
}
