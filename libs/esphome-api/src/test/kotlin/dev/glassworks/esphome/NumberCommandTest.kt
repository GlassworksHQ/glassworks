package dev.glassworks.esphome

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberCommandTest {
    @Test fun aValueStaysInRangeAndOneThatIsNoNumberIsLeftOut() {
        val sets = mutableListOf<Float>()
        val number = NumberEntity("n", "N", min = 0f, max = 50f, step = 5f, get = { 0f }, set = { sets += it })
        for (v in listOf(Float.NaN, 20f, Float.POSITIVE_INFINITY, 80f, Float.NEGATIVE_INFINITY, -3f)) {
            number.command(ProtoMessage(ProtoWriter().fixed32(1, number.key, true).float(2, v).toByteArray()))
        }
        assertEquals(listOf(20f, 50f, 0f), sets)
    }
}
