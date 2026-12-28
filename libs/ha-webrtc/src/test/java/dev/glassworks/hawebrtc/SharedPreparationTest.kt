package dev.glassworks.hawebrtc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

class SharedPreparationTest {
    private val work = ArrayDeque<Runnable>()
    private val executor = Executor { work.addLast(it) }
    private val clock = ManualScheduler()
    private val shared = SharedPreparation<Boolean>(executor)
    private val heard = mutableListOf<Boolean>()
    private val speaker = Speaker(clock, { heard.add(it) }, shared) { true }

    @Test fun prewarmAndPlayersShareOneWorkerEvenWhenTheyLeaveAndReturn() {
        val log = mutableListOf<String>()
        val setup = SharedPreparation<String>(executor) { log += "released $it" }
        assertNull(setup.watch { error("already idle") })
        setup.start({ "warm" })
        repeat(20) {
            setup.start({ error("duplicate") }) { error("closed") }.cancel()
            setup.watch { error("hidden") }!!.cancel()
        }
        setup.start({ error("duplicate") }) { log += "first ${it.getOrThrow()}" }
        setup.start({ error("duplicate") }) { log += "second ${it.getOrThrow()}" }
        setup.watch { log += "ready" }
        assertTrue(log.isEmpty())
        work.removeFirst().run()
        assertEquals(listOf("first warm", "second warm", "ready", "released warm"), log)
        assertTrue(work.isEmpty())
        assertNull(setup.watch { error("finished") })
    }

    @Test fun failureIsSharedAndTheNextRequestTriesAgain() {
        val results = mutableListOf<Boolean>()
        shared.start({ error("unavailable") }) { results += it.isSuccess }
        shared.start({ true }) { results += it.isSuccess }
        work.removeFirst().run()
        shared.start({ true }) { results += it.isSuccess }
        work.removeFirst().run()
        assertEquals(listOf(false, false, true), results)
    }

    @Test fun mutedDoesNotProbeAndUnmuteEnablesSoundOnlyOnThePlayerQueue() {
        speaker.request(false)
        assertTrue(work.isEmpty())
        speaker.request(true)
        clock.advance(499)
        work.removeFirst().run()
        assertEquals(listOf(false), heard)
        clock.runAll()
        assertEquals(listOf(false, true), heard)
        assertEquals(0, clock.pendingTimers())
        speaker.request(false)
        assertEquals(listOf(false, true, false), heard)
    }

    @Test fun aLateSpeakerCannotStartButANewUnmuteCanRetry() {
        repeat(10) {
            speaker.request(true)
            clock.advance(500)
            assertEquals(0, clock.pendingTimers())
        }
        assertEquals(1, work.size)
        work.removeFirst().run()
        clock.runAll()
        assertTrue(heard.isEmpty())
        speaker.request(true)
        work.removeFirst().run()
        clock.runAll()
        assertEquals(listOf(true), heard)
    }

    @Test fun mutingOrClosingBetweenTheProbeAndItsCallbackNeverEnablesTheSpeaker() {
        speaker.request(true)
        work.removeFirst().run()
        speaker.request(false)
        clock.runAll()
        speaker.request(true)
        work.removeFirst().run()
        speaker.cancel()
        clock.runAll()
        assertEquals(listOf(false), heard)
        assertEquals(0, clock.pendingTimers())
    }

    @Test fun aFailedCheckAndAReplyQueuedPastTheDeadlineStaySilent() {
        val broken = Speaker(clock, { heard += it }, shared) { error("no service") }
        broken.request(true)
        work.removeFirst().run()
        clock.runAll()
        speaker.request(true)
        work.removeFirst().run()
        clock.now += 500
        clock.runAll()
        assertTrue(heard.isEmpty())
        assertEquals(0, clock.pendingTimers())
    }
}
