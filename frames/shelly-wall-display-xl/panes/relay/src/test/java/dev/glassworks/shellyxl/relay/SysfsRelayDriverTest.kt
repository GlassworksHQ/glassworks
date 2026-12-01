package dev.glassworks.shellyxl.relay

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The XL's relay node: inverted polarity (`0` on, `1` off), and nothing written except by [SysfsRelayDriver.write]. */
class SysfsRelayDriverTest {
    private fun node(text: String) = File(Files.createTempDirectory("strelay").toFile(), "relay1").apply { writeText(text) }

    @Test fun zeroIsOnAndOneIsOff() {
        assertEquals(true, SysfsRelayDriver(node("0\n")).read())
        assertEquals(false, SysfsRelayDriver(node("1\n")).read())
        assertEquals(false, SysfsRelayDriver(node("1")).read())
        assertNull(SysfsRelayDriver(node("2\n")).read())
        assertNull(SysfsRelayDriver(node("")).read())
    }

    @Test fun writingOnWritesZeroAndOffWritesOne() {
        val f = node("1\n")
        val d = SysfsRelayDriver(f)
        assertTrue(d.write(true))
        assertEquals("0", f.readText())
        assertEquals(true, d.read())
        assertTrue(d.write(false))
        assertEquals("1", f.readText())
        assertEquals(false, d.read())
    }

    @Test fun makingAndReadingTheDriverNeverWrites() {
        val f = node("1\n")
        f.setLastModified(1_000_000L)
        val d = SysfsRelayDriver(f)
        repeat(3) { d.read() }
        assertEquals("1\n", f.readText())
        assertEquals(1_000_000L, f.lastModified())
    }

    @Test fun aMissingNodeReadsUnknownAndRefusesTheWrite() {
        val d = SysfsRelayDriver(File(Files.createTempDirectory("strelay").toFile(), "no/relay1"))
        assertNull(d.read())
        assertFalse(d.write(true))
    }
}
