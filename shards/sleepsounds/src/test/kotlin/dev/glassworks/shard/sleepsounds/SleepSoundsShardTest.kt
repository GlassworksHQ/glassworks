/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.sleepsounds

import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.shard.Claim
import dev.glassworks.shard.testing.FakeShardContext
import dev.glassworks.shard.testing.claimHeld
import dev.glassworks.shard.testing.runShard
import dev.glassworks.shard.testing.volumeChanged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sqrt

/** A speaker that keeps the loudest sample of each tenth of a second. [paced], it takes a moment over each, so a sound without an end doesn't run away. */
private class TestSpeaker(private val closed: AtomicInteger, private val paced: Boolean) : Speaker {
    val loudest = java.util.concurrent.CopyOnWriteArrayList<Int>()
    override fun write(samples: ShortArray): Boolean {
        loudest += samples.maxOf { abs(it.toInt()) }
        if (paced) Thread.sleep(1)
        return true
    }
    override fun close() { closed.incrementAndGet() }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SleepSoundsShardTest {
    private val closed = AtomicInteger()
    private val speakers = java.util.concurrent.CopyOnWriteArrayList<TestSpeaker>()
    private val panel = FakeShardContext(RuntimeEnvironment.getApplication(), id = "sleepsounds")
    private fun shard(paced: Boolean = true) = SleepSoundsShard { TestSpeaker(closed, paced).also(speakers::add) }

    private fun SleepSoundsShard.entity(name: String): ApiEntity = entities().single { it.objectId == "shard_sleepsounds_$name" }
    private fun SleepSoundsShard.switch(on: Boolean) = entity("playing").command(ProtoMessage(ProtoWriter().bool(2, on).toByteArray()))
    private fun SleepSoundsShard.number(name: String, value: Float) = entity(name).command(ProtoMessage(ProtoWriter().float(2, value).toByteArray()))
    private fun until(what: String, yes: () -> Boolean) {
        repeat(500) { if (yes()) return; Thread.sleep(10) }
        throw AssertionError("never $what")
    }

    @Test fun `the switch plays and stops, and gives the speaker back`() = panel.runShard(shard()) { shard ->
        shard.switch(true)
        assertTrue(panel.speaker.isHeld)
        until("heard") { speakers.singleOrNull()?.loudest?.lastOrNull().let { it != null && it > 500 } }
        shard.switch(false)
        until("quiet") { !panel.speaker.isHeld }
        assertEquals("it fades, so nothing clicks", 0, speakers.single().loudest.last() / 200)
        assertEquals(1, closed.get())
    }

    @Test fun `it fades out at the end of its time and turns itself off`() = panel.runShard(shard(paced = false)) { shard ->
        shard.number("minutes", 15f)
        shard.number("level", 100f)
        shard.switch(true)
        until("over") { shard.entity("playing").shownState() == "Off" && !panel.speaker.isHeld }
        val heard = speakers.single().loudest
        assertEquals("fifteen minutes, a tenth of a second at a time", 9_000, heard.size)
        val end = heard.takeLast(100).average()
        assertTrue("$end", end < heard.subList(100, 200).average() / 4)
        assertTrue(panel.publishStatesCount > 0)
    }

    @Test fun `voice and calls come first, and it comes back after`() = panel.runShard(shard()) { shard ->
        shard.switch(true)
        until("started") { speakers.size == 1 }
        panel.claimHeld(shard, Claim.Kind.SPEAKER, true)
        until("quiet") { closed.get() == 1 }
        assertEquals("the owner didn't turn it off", "On", shard.entity("playing").shownState())
        panel.claimHeld(shard, Claim.Kind.SPEAKER, false)
        until("back") { speakers.size == 2 && speakers[1].loudest.isNotEmpty() }
        // Turned off while it waits, it stays off.
        panel.claimHeld(shard, Claim.Kind.SPEAKER, true)
        shard.switch(false)
        panel.claimHeld(shard, Claim.Kind.SPEAKER, false)
        Thread.sleep(50)
        assertEquals(2, speakers.size)
    }

    @Test fun `a new sound takes over and the old one doesn't take the speaker with it`() = panel.runShard(shard()) { shard ->
        shard.switch(true)
        shard.entity("sound").command(ProtoMessage(ProtoWriter().string(2, "sleep.sound.rain").toByteArray()))
        until("the first is gone") { closed.get() == 1 }
        assertTrue(panel.speaker.isHeld)
        assertEquals("sleep.sound.rain", shard.entity("sound").shownState())
    }

    @Test fun `it follows the panel's volume`() = panel.runShard(shard()) { shard ->
        panel.volumeChanged(shard, level = 0f, gain = 0f)
        shard.switch(true)
        until("playing") { speakers.singleOrNull()?.loudest.orEmpty().size > 20 }
        assertEquals(0, speakers.single().loudest.max())
    }

    @Test fun `a panel that can't play says so, and the switch goes off`() {
        val broken = object : Speaker {
            override fun write(samples: ShortArray) = false
            override fun close() {}
        }
        for (open in listOf<(Int) -> Speaker>({ broken }, { throw UnsupportedOperationException("no output") })) {
            val panel = FakeShardContext(RuntimeEnvironment.getApplication(), id = "sleepsounds")
            panel.runShard(SleepSoundsShard(open)) { shard ->
                shard.switch(true)
                until("off") { shard.entity("playing").shownState() == "Off" && !panel.speaker.isHeld }
                assertEquals("sleep.status.failed", panel.status.current?.text)
            }
        }
    }

    @Test fun `each sound is even, in range, and as deep as its name`() {
        /** How loud, and how much of it is hiss: the size of the steps between samples beside the samples'. */
        fun measure(name: String): Pair<Double, Double> {
            val sound = Sound.of(name, Player.RATE, seed = 7)
            val x = FloatArray(Player.RATE * 30) { sound.next() }
            assertTrue(name, x.all { it in -1f..1f })
            fun rms(v: Sequence<Float>) = sqrt(v.sumOf { it.toDouble() * it } / x.size)
            val loud = rms(x.asSequence())
            assertTrue("$name is $loud loud", loud in 0.08..0.35)
            assertTrue("$name leans to one side", abs(x.average()) < 0.02)
            return loud to rms(x.asSequence().zipWithNext { a, b -> b - a }) / loud
        }
        val hiss = Sound.ALL.keys.associateWith { measure(it).second }
        assertTrue("$hiss", hiss.getValue("white") > hiss.getValue("rain") && hiss.getValue("rain") > hiss.getValue("waves") && hiss.getValue("pink") > hiss.getValue("brown") * 3)
        assertFalse(Sound.of("nothing", Player.RATE).next().isNaN())
    }
}
