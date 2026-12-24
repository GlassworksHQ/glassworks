package dev.glassworks.shellyxl.relay

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The kernel's `struct input_event`, 24 bytes for a 64-bit process and 16 for a 32-bit one, decoded from raw bytes. */
class InputEventDecoderTest {
    private fun key(t: Long, code: Int, value: Int) = InputEvent(t, InputEvent.EV_KEY, code, value)

    @Test fun aRecordOf24BytesIsTheKernelsLayout() {
        // tv_sec 1700000000, tv_usec 123456, EV_KEY, KEY_F5, 1: little-endian, as the kernel writes it
        val raw = byteArrayOf(
            0x00, 0xF1.toByte(), 0x53, 0x65, 0, 0, 0, 0, // tv_sec
            0x40, 0xE2.toByte(), 0x01, 0, 0, 0, 0, 0, // tv_usec
            0x01, 0x00, // type
            0x3F, 0x00, // code 63
            0x01, 0x00, 0x00, 0x00, // value
        )
        assertEquals(24, raw.size)
        val e = InputEventDecoder(24).feed(raw).single()
        assertEquals(InputEvent(1_700_000_000L * 1_000_000 + 123_456, InputEvent.EV_KEY, InputEvent.KEY_F5, 1), e)
    }

    @Test fun eventsRoundTripInBothSizes() {
        val events = listOf(key(5_000_001, InputEvent.KEY_F1, 1), InputEvent(5_000_002, InputEvent.EV_SYN, 0, 0), key(5_900_000, InputEvent.KEY_F1, 0))
        for (size in listOf(24, 16)) {
            val bytes = ByteArrayOutputStream().apply { events.forEach { write(InputEventDecoder.encode(it, size)) } }.toByteArray()
            assertEquals(size * 3, bytes.size)
            assertEquals("size $size", events, InputEventDecoder(size).feed(bytes))
        }
    }

    @Test fun aNegativeValueStaysNegative() {
        val e = InputEvent(1, 3, 0, -42)
        assertEquals(e, InputEventDecoder(24).feed(InputEventDecoder.encode(e, 24)).single())
    }

    @Test fun aRecordSplitAcrossReadsWaitsForItsRest() {
        val d = InputEventDecoder(24)
        val bytes = InputEventDecoder.encode(key(1, InputEvent.KEY_F11, 1)) + InputEventDecoder.encode(key(2, InputEvent.KEY_F12, 1))
        assertTrue(d.feed(bytes.copyOfRange(0, 10)).isEmpty())
        assertEquals(listOf(key(1, InputEvent.KEY_F11, 1)), d.feed(bytes.copyOfRange(10, 30)))
        assertEquals(listOf(key(2, InputEvent.KEY_F12, 1)), d.feed(bytes.copyOfRange(30, 48)))
    }

    @Test(expected = IllegalArgumentException::class) fun onlyTheTwoKernelSizes() {
        InputEventDecoder(20)
    }

    @Test fun inputDevicesAreFoundByName() {
        val sys = Files.createTempDirectory("input").toFile()
        for ((n, name) in listOf(3 to "adc-keys", 4 to "gpio_keys", 5 to "relay detect")) {
            File(sys, "event$n/device").apply { mkdirs() }.resolve("name").writeText("$name\n")
        }
        assertEquals("/dev/input/event5", InputDevices.find("relay detect", sys))
        assertEquals("/dev/input/event3", InputDevices.find("adc-keys", sys))
        assertNull(InputDevices.find("no such device", sys))
    }
}
