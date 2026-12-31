package dev.glassworks.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The seconds before a wake word: exactly the last ones, and gone when they should be. */
class WakeWordAudioTest {
    private val ha = Any()
    private val model = Any()
    private val audio = WakeWordAudio()

    /** Every sample its own number, so a lost, repeated or swapped one shows. */
    private fun numbered(from: Int, count: Int) = ShortArray(count) { ((from + it) % 30_000 + 1).toShort() }

    private fun assertOverwritten() = assertTrue("samples left in memory", audio.samples!!.all { it == 0.toShort() })

    @Test fun itKeepsTheLastSecondAndAHalfInOrder() {
        var at = 0
        for (size in listOf(1280, 7, 1280, 25_000, 1, 1280)) { audio.add(numbered(at, size), size, ha, model); at += size }
        assertArrayEquals(numbered(at - 24_000, 24_000).toPcm(), audio.take())
        assertOverwritten()
        assertEquals(0, audio.take().size)
    }

    @Test fun beforeItIsFullItGivesOnlyWhatItHeard() {
        audio.add(numbered(0, 1280), 1280, ha, model)
        audio.add(numbered(1280, 1280), 480, ha, model)
        assertArrayEquals(numbered(0, 1760).toPcm(), audio.take())
    }

    @Test fun anotherClientOrModelGetsNothingOfWhatWasHeardBefore() {
        audio.add(numbered(0, 1280), 1280, ha, model)
        audio.add(numbered(5000, 100), 100, Any(), model)
        assertEquals(100, audio.samples!!.count { it != 0.toShort() })
        assertArrayEquals(numbered(5000, 100).toPcm(), audio.take())
        audio.add(numbered(0, 1280), 1280, ha, model)
        audio.add(numbered(7000, 50), 50, ha, Any())
        assertArrayEquals(numbered(7000, 50).toPcm(), audio.take())
    }

    @Test fun wipingOverwritesAndFreeingLetsGo() {
        assertNull("nothing allocated before it is asked", audio.samples)
        audio.add(numbered(0, 24_000), 24_000, ha, model)
        val memory = audio.samples!!
        audio.wipe()
        assertOverwritten()
        audio.add(numbered(0, 1280), 1280, ha, model)
        audio.free()
        assertNull(audio.samples)
        assertTrue(memory.all { it == 0.toShort() })
    }
}
