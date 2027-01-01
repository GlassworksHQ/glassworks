package dev.glassworks.shellyxl.relay

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which base the panel's number means, and where the number comes from. */
class WallBaseTest {
    @Test fun everyEdgeOfEveryRange() {
        val want = mapOf(
            WallBase.ONE to listOf(0, 1, 166, 167, 249, 450, 999),
            WallBase.TWO to listOf(250, 300, 349),
            WallBase.DIMMER to listOf(350, 400, 449),
            WallBase.NONE to listOf(1000, 3300, 5000),
        )
        for ((base, numbers) in want) for (n in numbers) assertEquals("$n", base, WallBase.of("$n"))
        assertEquals("as getprop prints it", WallBase.ONE, WallBase.of(" 166\n"))
        assertEquals(listOf(1, 2, 0, 0), WallBase.entries.map { it.outputs })
    }

    @Test fun whatIsNotAPlausibleNumberIsNoAnswer() {
        for (s in listOf(null, "", " ", "-1", "-166", "+166", "166.0", "166 mV", "0x12C", "null", "unknown", "5001", "65535", "2147483647", "99999999999999999999", "\u0663\u0660\u0660")) {
            assertNull("$s", WallBase.of(s))
        }
    }

    private val props = HashMap<String, String>()
    private val asked = ArrayList<String>()
    private val file = File(Files.createTempDirectory("pub").toFile(), "wall-base")
    private var fileOwner: Int? = 0
    private var dirOwner: Int? = 0
    private val report = BaseReport({ asked += it; props[it].orEmpty() }, file) { if (it == file) fileOwner else dirOwner }

    @Test fun theFirmwaresOwnNumberWinsAndIsReadOnce() {
        props[BaseReport.PROPERTY] = "166"
        props[BaseReport.STATUS] = "ok"
        file.writeText("300\n")
        repeat(3) { assertEquals("166", report.read()) }
        assertEquals(listOf(BaseReport.PROPERTY), asked)
    }

    @Test fun aNumberThatComesAfterTheAppStartedIsStillTaken() {
        props[AGENT_VERSION] = "1" // the frame's agent is up, and from before it told the base
        assertNull(report.read())
        assertNull(report.read())
        props[BaseReport.PROPERTY] = "166"
        assertEquals("166", report.read())
        asked.clear()
        assertEquals("166", report.read())
        assertEquals("kept from then on", emptyList<String>(), asked)
    }

    @Test fun otherwiseTheFrameAgentsFileFromThisBoot() {
        file.writeText("300\n")
        assertNull("left from an earlier boot, and the agent hasn't started", report.read())
        props[AGENT_VERSION] = "1"
        assertNull("nor does an older agent vouch for it", report.read())
        props[BaseReport.STATUS] = "none"
        assertNull(report.read())
        props[BaseReport.STATUS] = "ok"
        assertEquals("300", report.read())
    }

    @Test fun aFileAnotherAppCouldHaveWrittenIsNotBelieved() {
        file.writeText("3300\n")
        props[BaseReport.STATUS] = "ok"
        for ((f, d) in listOf(10123 to 0, 0 to 2000, null to 0, 0 to null)) {
            fileOwner = f; dirOwner = d
            assertNull("file $f, folder $d", report.read())
        }
        fileOwner = 0; dirOwner = 0
        file.delete()
        assertNull(report.read())
    }

    private companion object {
        const val AGENT_VERSION = "sys.glassworks.agent.version"
    }
}
