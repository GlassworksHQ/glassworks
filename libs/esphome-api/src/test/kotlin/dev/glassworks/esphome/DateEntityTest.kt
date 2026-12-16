package dev.glassworks.esphome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DateEntityTest {
    private var value: DateData? = DateData(2026, 12, 12)
    private val sets = mutableListOf<DateData>()
    private val date = DateEntity("vacation_start", "Vacation start", icon = "mdi:calendar", get = { value },
        set = { sets += it })

    @Test fun infoAnnouncesTheDateEntity() {
        val info = ProtoMessage(date.info().toByteArray())
        assertEquals("vacation_start", info.string(1))
        assertEquals(date.key, info.fixed32(2))
        assertEquals("Vacation start", info.string(3))
        assertEquals("mdi:calendar", info.string(5))
        assertEquals(Msg.LIST_ENTITIES_DATE, date.listType)
        assertEquals(Msg.DATE_STATE, date.stateType)
        assertEquals(Msg.DATE_COMMAND, date.commandType)
    }

    @Test fun stateCarriesYearMonthDay() {
        val state = ProtoMessage(date.state()!!.toByteArray())
        assertEquals(date.key, state.fixed32(1))
        assertFalse(state.bool(2))
        assertEquals(2026, state.uint32(3))
        assertEquals(12, state.uint32(4))
        assertEquals(12, state.uint32(5))
    }

    @Test fun unknownStateSendsMissingState() {
        value = null
        val state = ProtoMessage(date.state()!!.toByteArray())
        assertTrue(state.bool(2))
        assertNull(date.shownState())
    }

    @Test fun invalidStateIsReportedAsMissing() {
        value = DateData(2027, 2, 29)
        val state = ProtoMessage(date.state()!!.toByteArray())
        assertTrue(state.bool(2))
        assertEquals(0, state.uint32(3))
        assertEquals(0, state.uint32(4))
        assertEquals(0, state.uint32(5))
        assertNull(date.shownState())
    }

    @Test fun commandSetsTheDate() {
        date.command(ProtoMessage(ProtoWriter().fixed32(1, date.key, true).uint32(2, 2027).uint32(3, 1).uint32(4, 5).toByteArray()))
        assertEquals(listOf(DateData(2027, 1, 5)), sets)
    }

    private fun command(year: Int, month: Int, day: Int) =
        date.command(ProtoMessage(ProtoWriter().fixed32(1, date.key, true).uint32(2, year).uint32(3, month).uint32(4, day).toByteArray()))

    @Test fun commandWithAnImpossibleMonthOrDayIsDropped() {
        command(2027, 13, 5)
        command(2027, 2, 0)
        assertTrue(sets.isEmpty())
    }

    @Test fun commandWithAnUnsupportedYearIsDropped() {
        command(0, 1, 1)
        command(-4, 1, 1)
        command(10000, 1, 1)
        assertTrue(sets.isEmpty())
    }

    @Test fun commandAcceptsDatesAtTheYearBoundaries() {
        command(1, 1, 1)
        command(9999, 12, 31)
        assertEquals(listOf(DateData(1, 1, 1), DateData(9999, 12, 31)), sets)
    }

    @Test fun commandWithADayPastTheEndOfTheMonthIsDropped() {
        command(2027, 2, 31)
        command(2027, 4, 31)
        command(2027, 2, 29)
        assertTrue(sets.isEmpty())
    }

    @Test fun commandAcceptsLeapDayOnlyInLeapYears() {
        command(2028, 2, 29)
        command(2100, 2, 29)
        command(2000, 2, 29)
        assertEquals(listOf(DateData(2028, 2, 29), DateData(2000, 2, 29)), sets)
    }

    @Test fun shownStateIgnoresTheDefaultLocale() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
            assertEquals("2026-12-12", date.shownState())
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }
}
