/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.cards.MonthGrid
import dev.glassworks.engine.vitro.cards.monthWeeks
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/** The month a date picker shows ([MonthGrid]): its weeks, and the days it marks, chooses and leaves out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class MonthGridTest {
    private val ctx = VitroCardContext(
        context = Robolectric.buildActivity(Activity::class.java).setup().get(), haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, haConfig = { JSONObject() },
    )
    private val november = YearMonth.of(2026, 11)
    private val tapped = ArrayList<LocalDate>()

    @After fun reset() = HaLocale.reset()

    private fun grid(picked: LocalDate?): MonthGrid = MonthGrid(ctx) { tapped += it }.apply {
        show(november, monthWeeks(november, DayOfWeek.SUNDAY), LocalDate.of(2026, 11, 12), picked)
        measure(View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(441, View.MeasureSpec.EXACTLY))
        layout(0, 0, 420, 441)
    }

    @Test fun aMonthIsWholeWeeksFromTheUsersFirstDay() {
        val sunday = monthWeeks(november, DayOfWeek.SUNDAY)
        assertEquals(listOf(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 5)), listOf(sunday.first().first(), sunday.last().last()))
        assertEquals(5, sunday.size)
        val monday = monthWeeks(november, DayOfWeek.MONDAY)
        assertEquals(listOf(LocalDate.of(2026, 10, 26), LocalDate.of(2026, 12, 6)), listOf(monday.first().first(), monday.last().last()))
        assertEquals("February 2026 is four weeks from a Sunday", 4, monthWeeks(YearMonth.of(2026, 2), DayOfWeek.SUNDAY).size)
    }

    @Test fun itShowsTheMonthsOwnDaysAndMarksTodayAndTheChosenOne() {
        val grid = grid(LocalDate.of(2026, 11, 30))
        assertEquals((1..30).map { "$it" }, grid.shown.map { it.text.toString() })
        assertEquals(ctx.theme.primaryColor, grid.cell(12).currentTextColor)
        assertEquals(ctx.theme.primaryTextColor, grid.cell(13).currentTextColor)
        assertNotNull(grid.cell(30).background)
        assertNull(grid.cell(12).background)
        grid.cell(5).performClick()
        assertEquals(listOf(LocalDate.of(2026, 11, 5)), tapped)
        assertTrue("nothing is chosen without a day", grid(null).shown.none { it.background != null })
    }

    @Test fun theWeekRunsFromTheRightOnARightToLeftPage() {
        assertTrue(grid(null).let { it.cell(1).left < it.cell(7).left })
        HaLocale.set(FrontendLocale(language = "he"))
        assertTrue(grid(null).let { it.cell(1).left > it.cell(7).left })
    }
}
