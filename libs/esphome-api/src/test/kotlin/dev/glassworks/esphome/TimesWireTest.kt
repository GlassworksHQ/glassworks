package dev.glassworks.esphome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.Locale
import java.util.TimeZone

/**
 * The time and datetime entities. The golden bytes come from aioesphomeapi 46.25.0's own protobuf classes
 * (`src/test/resources/esphome_golden.py` prints them).
 */
class TimesWireTest {
    private var time: TimeData? = TimeData(7, 30, 5)
    private var moment: Long? = IN_2100
    private val times = Collections.synchronizedList(ArrayList<TimeData>())
    private val moments = Collections.synchronizedList(ArrayList<Long>())
    private val wakeUp = TimeEntity("wake_up", "Wake-up time", icon = "mdi:alarm", disabledByDefault = true,
        get = { time }, set = { times += it })
    private val backup = DateTimeEntity("next_backup", "Next backup", icon = "mdi:backup-restore", disabledByDefault = true,
        get = { moment }, set = { moments += it })

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun ProtoWriter?.hex() = this!!.toByteArray().joinToString("") { "%02x".format(it) }
    private fun missing(e: ApiEntity) = ProtoMessage(e.state()!!.toByteArray()).bool(2)

    @Test fun listingsMatchTheClient() {
        assertEquals(listOf(103, 104, 105), listOf(wakeUp.listType, wakeUp.stateType, wakeUp.commandType))
        assertEquals("0a0777616b655f7570150b2062b11a0c57616b652d75702074696d652a096d64693a616c61726d30013801", wakeUp.info().hex())
        assertEquals(listOf(112, 113, 114), listOf(backup.listType, backup.stateType, backup.commandType))
        assertEquals("0a0b6e6578745f6261636b7570156fb2be561a0b4e657874206261636b75702a126d64693a6261636b75702d726573746f726530013801",
            backup.info().hex())
    }

    @Test fun statesMatchTheClient() {
        assertEquals("0d0b2062b11807201e2805", wakeUp.state().hex())
        time = TimeData(0, 0, 0)
        assertEquals("midnight is a time, not a missing one", "0d0b2062b1", wakeUp.state().hex())
        time = null
        assertEquals("0d0b2062b11001", wakeUp.state().hex())
        assertEquals("0d6fb2be561d005786f4", backup.state().hex())
        moment = null
        assertEquals("0d6fb2be561001", backup.state().hex())
    }

    @Test fun commandsMatchTheClient() {
        wakeUp.command(ProtoMessage(hex("0d0b2062b11017183b203a")))
        assertEquals(listOf(TimeData(23, 59, 58)), times)
        backup.command(ProtoMessage(hex("0d6fb2be5615005786f4")))
        assertEquals("after 2038 it's still after 1970", listOf(IN_2100), moments)
    }

    /** Home Assistant makes a Python time() of it, which fails on 24:00. */
    @Test fun aTimeThatIsNoneIsMissing() {
        for (t in listOf(TimeData(24, 0, 0), TimeData(-1, 0, 0), TimeData(0, 60, 0), TimeData(0, 0, 60), TimeData(0, -1, 0))) {
            time = t
            assertTrue("$t", missing(wakeUp))
            assertNull(wakeUp.shownState())
        }
    }

    @Test fun aCommandWithATimeThatIsNoneIsDropped() {
        fun command(h: Int, m: Int, s: Int) =
            wakeUp.command(ProtoMessage(ProtoWriter().fixed32(1, wakeUp.key, true).uint32(2, h).uint32(3, m).uint32(4, s).toByteArray()))
        command(24, 0, 0); command(0, 60, 0); command(0, 0, 60); command(-1, 0, 0)
        assertTrue(times.isEmpty())
        command(0, 0, 0); command(23, 59, 59)
        assertEquals(listOf(TimeData(0, 0, 0), TimeData(23, 59, 59)), times)
    }

    @Test fun aMomentOutsideTheWireFormatIsMissing() {
        for (at in listOf(-1L, 0x1_0000_0000L)) {
            moment = at
            assertTrue("$at", missing(backup))
            assertNull(backup.shownState())
        }
        for (at in listOf(0L, 0x7FFF_FFFFL, 0x8000_0000L, 0xFFFF_FFFFL)) {
            moment = at
            val state = ProtoMessage(backup.state()!!.toByteArray())
            assertEquals("$at", false, state.bool(2))
            assertEquals(at, state.fixed32(3).toLong() and 0xFFFF_FFFFL)
        }
    }

    @Test fun shownInTheZoneTheDeviceHasNow() {
        val zone = TimeZone.getDefault()
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            assertEquals("07:30:05", wakeUp.shownState())
            moment = 1_800_000_000L // 2027-01-15 08:00:00 UTC
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertEquals("2027-01-15 08:00:00", backup.shownState())
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            assertEquals("the zone changed while it ran", "2027-01-15 17:00:00", backup.shownState())
            assertEquals("a time has no zone", "07:30:05", wakeUp.shownState())
        } finally {
            TimeZone.setDefault(zone)
            Locale.setDefault(locale)
        }
    }

    /** Over a connection: the server hands on both commands, and the state follows the set, once get returns it. */
    @Test fun aSetIsFollowedByItsState() {
        val order = Collections.synchronizedList(ArrayList<String>())
        var keep = true
        val a = TimeEntity("a", "A", get = { time }, set = { order += "set $it"; if (keep) time = it })
        val b = DateTimeEntity("b", "B", get = { moment }, set = { order += "set $it"; if (keep) moment = it })
        val identity = DeviceIdentity("t", "T", "02:00:00:00:00:01", "2026.10.2", "", "Me", "Test", 0)
        val server = ApiServer(0, { identity }, listOf(a, b), psk = null)
        server.onCommand = { order += "publish"; server.publishStates() }
        server.start()
        try {
            PlainClient(server.localPort).use { c ->
                fun setA(h: Int) = c.send(Msg.TIME_COMMAND, ProtoWriter().fixed32(1, a.key, true).uint32(2, h))
                fun setB(at: Long) = c.send(Msg.DATETIME_COMMAND, ProtoWriter().fixed32(1, b.key, true).fixed32(2, at.toInt()))
                c.send(Msg.SUBSCRIBE_STATES_REQUEST)
                assertEquals(7, c.await(Msg.TIME_STATE).uint32(3))
                assertEquals(IN_2100.toInt(), c.await(Msg.DATETIME_STATE).fixed32(3))
                setA(8)
                assertEquals(8, c.await(Msg.TIME_STATE).uint32(3))
                setB(IN_2100 + 60)
                assertEquals((IN_2100 + 60).toInt(), c.await(Msg.DATETIME_STATE).fixed32(3))
                assertEquals(listOf("set TimeData(hour=8, minute=0, second=0)", "publish", "set ${IN_2100 + 60}", "publish"), order.toList())
                keep = false
                setA(9); setB(IN_2100)
                val after = c.roundTrip().map { it.type }
                assertEquals("both arrived", 8, order.size)
                assertTrue("get still returns the old ones: nothing new to show, got $after", after.none { it == Msg.TIME_STATE || it == Msg.DATETIME_STATE })
            }
        } finally { server.stop() }
    }

    private companion object {
        const val IN_2100 = 4_102_444_800L
    }
}
