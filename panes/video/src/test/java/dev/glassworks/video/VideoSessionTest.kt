/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A cast source's item: what its sender hears, what its controls reach, and its volume. */
class VideoSessionTest {
    private val engine = FakeEngine()
    private val hub = VideoHub()
    private val out = Outputs()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val c = VideoController(engine, hub, out, main = { it() }, schedule = { ms, b -> timers += ms to b; { timers.removeAll { it.second === b } } })

    private val clip = VideoItem("https://cdn.example.com/clip.mp4", "Clip", source = VideoSource.FCAST)
    private val ready = VideoEngine.Snapshot(playWhenReady = true, ready = true, durationMs = 60_000, seekable = true, hasVideo = true)

    private fun reports() = timers.filter { it.first == VideoController.REPORT_MS }

    @Test fun theSenderHearsEveryChangeAndWhereItIsEachSecondWhilePlaying() {
        val phone = FakeSession()
        c.cast.play(clip, phone)
        assertEquals(Phase.LOADING, phone.last.phase)
        assertTrue("no ticks while it loads", reports().isEmpty())
        engine.report(ready)
        assertEquals(Phase.PLAYING, phone.last.phase)
        assertEquals(60_000, phone.last.durationMs)
        // Once a second while it plays: each tick reports and sets the next.
        engine.position = 1_000
        val heard = phone.states.size
        val tick = reports().single()
        timers.remove(tick) // it ran
        tick.second()
        assertEquals(heard + 1, phone.states.size)
        assertEquals(1_000, phone.states.last().second)
        assertEquals(1, reports().size)
        // A repeat of the same snapshot is no news.
        engine.report(ready)
        assertEquals(heard + 1, phone.states.size)
        // Paused: told once, and the ticks stop.
        engine.report(ready.copy(playWhenReady = false))
        assertEquals(Phase.PAUSED, phone.last.phase)
        assertTrue(reports().isEmpty())
    }

    @Test fun homeAssistantItemsHaveNoSessionAndNoTicks() {
        c.play(VideoItem("https://cdn.example.com/clip.mp4", "Clip"))
        engine.report(ready)
        assertTrue(reports().isEmpty())
    }

    @Test fun closeOnThePanelTellsTheSender() {
        val phone = FakeSession()
        c.cast.play(clip, phone); engine.report(ready)
        c.close()
        assertEquals(1, phone.closed)
        assertEquals(Phase.IDLE, hub.state.phase)
        assertTrue(reports().isEmpty())
        // Its controls reach nothing now.
        engine.calls.clear()
        c.cast.resume(phone); c.cast.seekTo(phone, 5_000)
        assertTrue(engine.calls.isEmpty())
    }

    @Test fun theEndAndAnErrorThatClosesTellTheSender() {
        val phone = FakeSession()
        c.cast.play(clip, phone); engine.report(ready)
        engine.report(ready.copy(ended = true))
        assertEquals(1, phone.closed)

        val other = FakeSession()
        c.cast.play(clip, other)
        engine.listener!!.failed("The panel couldn't reach the link.", "IO")
        assertEquals(Phase.ERROR, other.last.phase)
        assertEquals("The panel couldn't reach the link.", other.last.error)
        assertEquals(0, other.closed)
        timers.single { it.first == VideoController.ERROR_CLOSE_MS }.second()
        assertEquals(1, other.closed)
    }

    @Test fun aNewItemReplacesTheOldAndItsSenderHearsItStopped() {
        val phone = FakeSession("phone")
        c.cast.play(clip, phone); engine.report(ready)
        // Home Assistant plays something: the phone's item stopped.
        c.play(VideoItem("https://cdn.example.com/doorbell.mp4", "Doorbell"))
        assertEquals(1, phone.closed)
        assertEquals(VideoSource.HOME_ASSISTANT, hub.state.item!!.source)
        // The phone's pause can't touch Home Assistant's item.
        engine.calls.clear()
        c.cast.pause(phone)
        assertTrue(engine.calls.isEmpty())

        // Another sender replaces another's.
        val laptop = FakeSession("laptop")
        val tablet = FakeSession("tablet")
        c.cast.play(clip, laptop); engine.report(ready)
        c.cast.play(clip, tablet)
        assertEquals(1, laptop.closed)
        assertEquals(0, tablet.closed)
        // The same sender's next item: no stop in between.
        c.cast.play(clip, tablet)
        assertEquals(0, tablet.closed)
    }

    @Test fun theSenderControlsItsOwnItem() {
        val phone = FakeSession()
        c.cast.play(clip, phone, speed = 1.5f)
        assertEquals("speed 1.5", engine.calls.last())
        engine.report(ready)
        engine.calls.clear()
        c.cast.pause(phone)
        assertEquals(listOf("pause"), engine.calls)
        engine.report(ready.copy(playWhenReady = false))
        c.cast.resume(phone)
        assertEquals("play", engine.calls.last())
        c.cast.seekTo(phone, 90_000)
        assertEquals("seek 60000", engine.calls.last())
        assertEquals("a seek reports at once", 60_000L, phone.states.last().second)
        // Speeds stay within the dock's.
        c.cast.setSpeed(phone, 3f)
        assertEquals(2f, hub.state.speed)
        c.cast.setSpeed(phone, 0.25f)
        assertEquals(0.5f, phone.last.speed)
        c.cast.stop(phone)
        assertEquals(Phase.IDLE, hub.state.phase)
        assertEquals(1, phone.closed)
    }

    @Test fun theSendersVolumeScalesOnlyItsStream() {
        val phone = FakeSession()
        c.cast.play(clip, phone, volume = 0.4f)
        assertEquals(0.4f, engine.stream, 1e-6f)
        assertEquals(0.4f, phone.last.volume, 1e-6f)
        c.cast.setVolume(phone, 1f)
        assertEquals(1f, engine.stream, 1e-6f)
        assertEquals(1f, phone.last.volume, 1e-6f)
        c.cast.setVolume(phone, 0f)
        assertEquals(0f, engine.stream, 1e-6f)
        assertEquals(0f, phone.last.volume, 1e-6f)
        assertTrue("never the panel's level", engine.calls.none { it.startsWith("master") })
        // Home Assistant's next item plays at full stream level again.
        c.play(VideoItem("https://cdn.example.com/doorbell.mp4", "Doorbell"))
        assertEquals(1f, engine.stream, 1e-6f)
        assertEquals(1f, hub.state.volume, 1e-6f)
    }

    @Test fun retryKeepsTheSession() {
        val phone = FakeSession()
        c.cast.play(clip, phone, volume = 0.3f)
        engine.listener!!.failed("x", "y")
        c.retry()
        assertEquals(0, phone.closed)
        assertEquals(Phase.LOADING, phone.last.phase)
        assertEquals(0.3f, phone.last.volume, 1e-6f)
        assertEquals("the stream's level comes back after the reload", 0.3f, engine.stream, 1e-6f)
    }

    @Test fun aStoppedPaneTurnsTheCastAway() {
        c.shutdown()
        val phone = FakeSession()
        c.cast.play(clip, phone)
        assertEquals(1, phone.closed)
        assertFalse(hub.state.phase.shown)
    }

    @Test fun theSendersHeadersAndTypeReachTheEngine() {
        c.cast.play(clip.copy(headers = mapOf("Referer" to "https://example.com/"), mimeType = "application/x-mpegurl"), FakeSession())
        assertEquals(mapOf("Referer" to "https://example.com/"), engine.headers)
        assertEquals("application/x-mpegurl", engine.mimeType)
        c.play(VideoItem("https://cdn.example.com/clip.mp4", "Clip"))
        assertTrue(engine.headers.isEmpty())
    }
}
