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
    val loudest: MutableList<Int> = java.util.Collections.synchronizedList(ArrayList())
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

    /** The players' threads: one is gone only once the shard has heard that it ended. */
    private fun players() = Thread.getAllStackTraces().keys.count { it.name == "sleep-sounds" && it.isAlive }

    /** An automation goes by these, so they don't follow the panel's language. */
    @Test fun `Home Assistant has it in English, every sound among them`() = panel.runShard(shard()) { shard ->
        assertEquals(listOf("Sleep sounds", "Sleep sound", "Sleep sound level", "Sleep sound time"), shard.entities().map { it.name })
        val sound = shard.entity("sound")
        val options = ProtoMessage(sound.info().toByteArray()).strings(6)
        assertEquals(listOf("White noise", "Pink noise", "Brown noise", "Rain", "Waves"), options)
        val picked = options.map { o -> sound.command(ProtoMessage(ProtoWriter().string(2, o).toByteArray())); assertEquals(o, sound.shownState()); panel.prefs.getString("sound", null) }
        assertEquals(Sound.ALL.keys, picked.toSet())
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
        until("quiet") { players() == 0 }
        assertFalse(panel.speaker.isHeld)
        assertEquals("the owner didn't turn it off", "On", shard.entity("playing").shownState())
        assertEquals("sleep.status.waiting", panel.status.current?.text)
        panel.claimHeld(shard, Claim.Kind.SPEAKER, false)
        until("back") { speakers.size == 2 && speakers[1].loudest.isNotEmpty() }
        // Turned off while it waits, it stays off.
        panel.claimHeld(shard, Claim.Kind.SPEAKER, true)
        shard.switch(false)
        panel.claimHeld(shard, Claim.Kind.SPEAKER, false)
        until("all quiet") { players() == 0 }
        assertEquals(2, speakers.size)
    }

    @Test fun `turned on during a call, it waits for the call to end`() = panel.runShard(shard()) { shard ->
        panel.claimHeld(shard, Claim.Kind.SPEAKER, true)
        shard.switch(true)
        shard.entity("sound").command(ProtoMessage(ProtoWriter().string(2, "Rain").toByteArray()))
        assertEquals("the panel would give it the speaker, over the call", 0, panel.speaker.takes)
        assertEquals("sleep.status.waiting", panel.status.current?.text)
        assertTrue(speakers.isEmpty())
        panel.claimHeld(shard, Claim.Kind.SPEAKER, false)
        until("playing") { speakers.singleOrNull()?.loudest?.isNotEmpty() == true }
        assertEquals("On", shard.entity("playing").shownState())
    }

    @Test fun `however fast it's changed, the speaker goes with the last sound, and stopping leaves no thread`() {
        panel.runShard(shard()) { shard ->
            shard.switch(true)
            for (sound in listOf("Rain", "Waves", "Brown noise")) shard.entity("sound").command(ProtoMessage(ProtoWriter().string(2, sound).toByteArray()))
            shard.switch(false)
            until("quiet") { players() == 0 }
            assertFalse(panel.speaker.isHeld)
            assertEquals("Off", shard.entity("playing").shownState())
            shard.switch(true)
            until("playing") { speakers.last().loudest.isNotEmpty() }
            shard.switch(false)
            // The shard stops while that fades.
        }
        assertEquals(0, players())
        assertEquals("each one opened is closed", speakers.size, closed.get())
    }

    @Test fun `its fade is heard before the speaker is closed`() {
        val said = java.util.Collections.synchronizedList(ArrayList<Int>())
        val held = object : Speaker {
            override val buffered = Player.RATE / 2
            override fun write(samples: ShortArray): Boolean { said += samples.maxOf { abs(it.toInt()) }; Thread.sleep(1); return true }
            override fun close() {}
        }
        panel.runShard(SleepSoundsShard { held }) { shard ->
            shard.switch(true)
            until("heard") { said.lastOrNull().let { it != null && it > 500 } }
            shard.switch(false)
            until("quiet") { players() == 0 }
            assertEquals("half a second of silence behind the fade", List(5) { 0 }, said.takeLast(5))
        }
    }

    @Test fun `a new sound takes over and the old one doesn't take the speaker with it`() = panel.runShard(shard()) { shard ->
        shard.switch(true)
        shard.entity("sound").command(ProtoMessage(ProtoWriter().string(2, "Rain").toByteArray()))
        until("the first is gone") { speakers.size == 2 && players() == 1 }
        assertTrue(panel.speaker.isHeld)
        assertEquals("Rain", shard.entity("sound").shownState())
    }

    @Test fun `it follows the panel's volume`() = panel.runShard(shard()) { shard ->
        panel.volumeChanged(shard, level = 0f, gain = 0f)
        shard.switch(true)
        until("playing") { speakers.singleOrNull()?.loudest.orEmpty().size > 20 }
        assertEquals(0, speakers.single().loudest.toList().max())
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
