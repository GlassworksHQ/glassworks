/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import dev.glassworks.engine.vitro.cards.MonthGrid
import dev.glassworks.engine.vitro.cards.monthWeeks
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/** The month HA's two date pickers show (`calendar-month`): one day in the entities rows', a range in the energy cards'. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MonthGridTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val november = YearMonth.of(2026, 11)
    private val tapped = ArrayList<LocalDate>()

    private fun grid() = MonthGrid(
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        ),
    ) { tapped += it }

    /** The days shown as chosen, each with how round its left and right are, px. */
    private fun MonthGrid.chosen() = shown.mapNotNull { cell -> (cell.background as? GradientDrawable)?.let { Triple(cell.text.toString(), it.cornerRadii!![0], it.cornerRadii!![2]) } }

    @Test fun aDayAloneIsACircleAndTheMonthsBesideItStayOut() {
        val grid = grid().apply { show(november, monthWeeks(november, DayOfWeek.SUNDAY), november.atDay(12), november.atDay(30)) }
        assertEquals(30, grid.shown.size)
        assertEquals(listOf(Triple("30", 20f, 20f)), grid.chosen())
        grid.show(november, monthWeeks(november, DayOfWeek.SUNDAY), november.atDay(12), null)
        assertEquals("no day is chosen", emptyList<Any>(), grid.chosen())
    }

    @Test fun aRangeIsOneBarAcrossTheFadedDaysOfTheNextMonth() {
        val grid = grid()
        grid.show(november, monthWeeks(november, DayOfWeek.SUNDAY), november.atDay(12), november.atDay(29), LocalDate.of(2026, 12, 2), beside = true)
        assertEquals("five whole weeks", 35, grid.shown.size)
        assertEquals(listOf(Triple("29", 20f, 0f), Triple("30", 0f, 0f), Triple("1", 0f, 0f), Triple("2", 0f, 20f)), grid.chosen())
        assertEquals(listOf("1", "2", "3", "4", "5"), grid.shown.filter { it.alpha < 1f }.map { it.text.toString() })
        grid.shown.last().performClick()
        assertEquals(listOf(LocalDate.of(2026, 12, 5)), tapped)
        // The same cells for the entities rows' picker: whole again.
        grid.show(november, monthWeeks(november, DayOfWeek.SUNDAY), november.atDay(12), november.atDay(1))
        assertEquals(30, grid.shown.count { it.alpha == 1f })
    }
}
