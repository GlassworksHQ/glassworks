/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoControllerTest {
    private val engine = FakeEngine()
    private val hub = VideoHub()
    private val out = Outputs()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val c = VideoController(engine, hub, out, main = { it() }, schedule = { ms, b -> timers += ms to b; { timers.removeAll { it.second === b } } })

    private val clip = VideoItem("https://cdn.example.com/clip.mp4", "Clip")
    private val quiet = clip.copy(controls = false)
    private val ready = VideoEngine.Snapshot(playWhenReady = true, ready = true, durationMs = 60_000, seekable = true, hasVideo = true, width = 1920, height = 1080)

    @Test fun endlessBufferingOfAQuietClipTimesOutOnceAndTheErrorCloses() {
        c.play(quiet)
        val deadline = timers.single()
        assertEquals(15_000L, deadline.first)
        repeat(3) { engine.report(VideoEngine.Snapshot(playWhenReady = true, buffering = true)) }
        assertEquals(deadline, timers.single())
        deadline.second()
        assertEquals("stop", engine.calls.last())
        assertEquals(Phase.ERROR, hub.state.phase)
        assertTrue(!hub.state.displayError.isNullOrEmpty())
        assertEquals(VideoController.ERROR_CLOSE_MS, timers.single().first)
        timers.single().second()
        assertEquals(Phase.IDLE, hub.state.phase)
    }

    @Test fun readyWithoutAPictureIsSilentAndStillHasADeadline() {
        c.play(quiet)
        assertEquals(0f, engine.stream, 0f)
        engine.report(ready)
        assertEquals(Phase.LOADING, hub.state.phase)
        assertEquals(0f, engine.stream, 0f)
        assertFalse("speaker true" in out.log)
        assertFalse("hold true" in out.log)
        timers.single().second()
        assertEquals(Phase.ERROR, hub.state.phase)
        assertEquals("stop", engine.calls.last())
    }

    @Test fun pausingBeforeTheFirstPictureRetiresTheOldDeadlineEvenAfterResume() {
        c.play(quiet)
        val old = timers.single().second
        c.pausePicture()
        engine.report(ready)
        assertEquals("pause", engine.calls.last())
        engine.report(ready.copy(playWhenReady = false))
        old()
        assertEquals(Phase.PAUSED, hub.state.phase)
        assertTrue(timers.isEmpty())
        c.toggle()
        engine.report(ready)
        assertEquals(15_000L, timers.single().first)
        old()
        assertEquals(Phase.LOADING, hub.state.phase)
        engine.report(ready.copy(pictureGeneration = hub.state.generation))
        assertEquals(Phase.PLAYING, hub.state.phase)
        assertTrue(timers.isEmpty())
    }

    @Test fun resumingWithoutAPictureGetsOneFullDeadline() {
        c.play(quiet)
        engine.report(ready.copy(playWhenReady = false))
        assertTrue(timers.isEmpty())
        engine.report(ready)
        val resumed = timers.single()
        assertEquals(15_000L, resumed.first)
        engine.report(ready.copy(buffering = true, ready = false))
        assertEquals(resumed, timers.single())
        resumed.second()
        assertEquals(Phase.ERROR, hub.state.phase)
    }

    private val paused = ready.copy(playWhenReady = false)
    private fun plays() = engine.calls.count { it == "play" }

    /** A call or a doorbell's view: the picture pauses, keeps the speaker from the music, and goes on once. */
    @Test fun steppingAsidePausesAPictureAndItGoesOnOnce() {
        c.play(clip)
        engine.report(ready)
        c.stepAside(true)
        assertEquals("pause", engine.calls.last())
        engine.report(paused)
        assertEquals(Phase.PAUSED, hub.state.phase)
        assertFalse("the music stays quiet", "speaker false" in out.log)
        assertFalse("speaker and screen are still its own", "hold false" in out.log)
        c.stepAside(true)
        c.stepAside(false)
        engine.report(ready)
        c.stepAside(false)
        assertEquals(1, plays())
        assertEquals(Phase.PLAYING, hub.state.phase)
        assertFalse("nothing live about a film", "live" in engine.calls)
    }

    @Test fun whatWasPausedStoppedOrReplacedMeanwhileStaysSo() {
        // Paused before.
        c.play(clip)
        engine.report(ready)
        c.toggle()
        engine.report(paused)
        c.stepAside(true); c.stepAside(false)
        assertEquals("paused before", 0, plays())
        // The screen went off, which pauses a picture for good.
        c.play(clip)
        engine.report(ready)
        c.stepAside(true)
        engine.report(paused)
        out.log.clear()
        c.pausePicture()
        assertEquals("and lets go of both", listOf("speaker false", "hold false"), out.log)
        c.stepAside(false)
        assertEquals("the screen went off", 0, plays())
        // Stopped.
        c.play(clip)
        engine.report(ready)
        c.stepAside(true)
        engine.report(paused)
        c.stop()
        c.stepAside(false)
        assertEquals("stopped", 0, plays())
        assertEquals(Phase.IDLE, hub.state.phase)
        // Failed.
        c.play(clip)
        engine.report(ready)
        c.stepAside(true)
        engine.listener!!.failed("x", "y")
        c.stepAside(false)
        assertEquals("failed", 0, plays())
        // Replaced: the new one waits, and it's the one that goes on.
        c.play(clip)
        engine.report(ready)
        c.stepAside(true)
        engine.report(paused)
        c.play(clip.copy(title = "Another"))
        engine.calls.clear()
        engine.report(ready.copy(ready = false, buffering = true))
        assertEquals("it may load", emptyList<String>(), engine.calls)
        engine.report(ready)
        assertEquals("but not play", listOf("pause"), engine.calls)
        engine.report(paused)
        c.stepAside(false)
        assertEquals(1, plays())
        assertEquals("Another", hub.state.item!!.title)
    }

    @Test fun aLiveStreamGoesOnWithWhatIsOnNowAndAudioNeverPauses() {
        c.play(clip)
        engine.report(ready.copy(live = true, durationMs = -1))
        c.stepAside(true)
        engine.report(paused.copy(live = true, durationMs = -1))
        c.stepAside(false)
        assertEquals(listOf("live", "play"), engine.calls.takeLast(2))

        c.play(clip.copy(url = "https://cdn.example.com/episode.mp3"))
        engine.report(ready.copy(hasVideo = false))
        engine.calls.clear()
        c.stepAside(true)
        engine.report(ready.copy(hasVideo = false, durationMs = 61_000))
        c.stepAside(false)
        assertEquals(emptyList<String>(), engine.calls)
    }

    @Test fun aQuietClipWaitsSilentlyAndGetsItsFullDeadlineAfter() {
        c.stepAside(true)
        c.play(quiet)
        engine.report(ready)
        assertEquals("pause", engine.calls.last())
        engine.report(paused)
        assertEquals("never heard", 0f, engine.stream, 0f)
        assertTrue("no time runs out under a call", timers.isEmpty())
        c.stepAside(false)
        assertEquals("play", engine.calls.last())
        engine.report(ready)
        assertEquals(15_000L, timers.single().first)
        engine.report(ready.copy(pictureGeneration = hub.state.generation))
        assertEquals(Phase.PLAYING, hub.state.phase)
        assertEquals(1f, engine.stream, 0f)
    }

    @Test fun aSendersPauseAndResumeMeanwhileCount() {
        val phone = FakeSession()
        for (wanted in listOf(false, true)) {
            c.cast.play(clip, phone, 1f, 1f)
            engine.report(ready)
            c.stepAside(true)
            engine.report(paused)
            c.cast.pause(phone)
            if (wanted) c.cast.resume(phone)
            assertEquals("not under the call", 0, plays())
            c.stepAside(false)
            assertEquals("$wanted", if (wanted) 1 else 0, plays())
            engine.calls.clear()
        }
    }

    @Test fun aPaneThatStartsMeanwhileKnowsIt() {
        hub.stepAside(true)
        val engine = FakeEngine()
        val late = VideoController(engine, hub, out, main = { it() }, schedule = { _, _ -> {} })
        hub.attach(late)
        late.play(clip)
        engine.report(ready)
        assertEquals("pause", engine.calls.last())
        hub.stepAside(false)
        assertEquals("play", engine.calls.last())
    }

    @Test fun thePictureCanWinAtTheDeadlineAndLosingItDoesNotRestartTheClock() {
        c.play(quiet)
        val expire = timers.single().second
        engine.report(ready)
        val visible = ready.copy(pictureGeneration = hub.state.generation)
        engine.report(visible)
        assertTrue(timers.isEmpty())
        expire() // Even a callback already in the queue is harmless.
        assertEquals(Phase.PLAYING, hub.state.phase)
        assertEquals(1f, engine.stream, 0f)
        assertTrue(out.log.containsAll(listOf("speaker true", "hold true")))
        for (lost in listOf(ready.copy(playWhenReady = false), ready.copy(ready = false, buffering = true))) {
            engine.report(lost)
            assertEquals(0f, engine.stream, 0f)
            engine.report(ready) // Resume before the replacement texture has a picture.
            assertTrue(timers.isEmpty())
            expire()
            engine.report(lost.copy(pictureGeneration = visible.pictureGeneration))
            assertEquals(if (lost.playWhenReady) Phase.PLAYING else Phase.PAUSED, hub.state.phase)
            assertEquals(lost.buffering, hub.state.stalled)
            assertEquals(1f, engine.stream, 0f)
        }
    }

    @Test fun onlyTheCurrentGenerationCanStartOrExpireAndNormalPlaybackStillStartsRightAway() {
        c.play(quiet)
        val first = timers.single().second
        c.play(quiet)
        engine.report(ready.copy(pictureGeneration = 1))
        first()
        assertEquals(Phase.LOADING, hub.state.phase)
        assertEquals(0f, engine.stream, 0f)
        val second = timers.single().second
        c.play(clip)
        second()
        assertTrue(timers.isEmpty())
        engine.report(ready)
        assertEquals(Phase.PLAYING, hub.state.phase)
        assertEquals(1f, engine.stream, 0f)
    }

    @Test fun quietAudioStartsAsSoonAsTheTracksAreKnown() {
        c.play(quiet)
        assertEquals(0f, engine.stream, 0f)
        engine.report(ready.copy(hasVideo = false))
        assertFalse(hub.state.hasVideo)
        assertEquals(Phase.PLAYING, hub.state.phase)
        assertEquals(1f, engine.stream, 0f)
        assertTrue(timers.isEmpty())
        assertTrue("speaker true" in out.log)
        assertFalse("hold true" in out.log)
    }

    @Test fun playsAndHoldsTheScreenAndTheSpeaker() {
        c.play(clip)
        assertEquals(Phase.LOADING, hub.state.phase)
        assertEquals(listOf("load https://cdn.example.com/clip.mp4 0"), engine.calls)
        engine.report(ready)
        assertEquals(Phase.PLAYING, hub.state.phase)
        assertEquals(1920, hub.state.videoWidth)
        assertEquals(listOf("phase", "wake", "speaker true", "hold true", "phase"), out.log)
        engine.report(ready.copy(playWhenReady = false))
        assertEquals(Phase.PAUSED, hub.state.phase)
        assertTrue(out.log.containsAll(listOf("speaker false", "hold false")))
    }

    @Test fun audioPlaysAsTheCardAndLetsTheScreenSleep() {
        c.play(VideoItem("https://cdn.example.com/ep.mp3", "Episode"))
        assertFalse(hub.state.hasVideo)
        engine.report(ready.copy(hasVideo = false, width = 0, height = 0))
        assertEquals(Phase.PLAYING, hub.state.phase)
        assertTrue("speaker true" in out.log)
        assertFalse("hold true" in out.log)
    }

    @Test fun theEndAndCloseStopIt() {
        c.play(clip); engine.report(ready)
        engine.report(ready.copy(ended = true))
        assertEquals(Phase.IDLE, hub.state.phase)
        assertTrue("stop" in engine.calls)
        assertEquals("speaker false", out.log.last { it.startsWith("speaker") })
        c.play(clip); engine.report(ready)
        c.close()
        assertEquals(Phase.IDLE, hub.state.phase)
        assertEquals(2, hub.state.generation)
    }

    @Test fun anErrorClosesByItselfUnlessSomethingNewPlays() {
        val quiet = VideoRequest.parse(clip.url, clip.title, """{"controls":false}""", null)
        c.play(quiet)
        engine.listener!!.failed("The panel couldn't reach the link.", "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED")
        assertEquals(Phase.ERROR, hub.state.phase)
        assertEquals("The panel couldn't reach the link.", hub.state.displayError)
        assertFalse(hub.state.item!!.controls)
        assertEquals("stop", engine.calls.last())
        assertEquals(VideoController.ERROR_CLOSE_MS, timers.single().first)
        timers.single().second()
        assertEquals(Phase.IDLE, hub.state.phase)
        // A retry or a new item cancels the close.
        c.play(clip)
        assertTrue(hub.state.item!!.controls)
        engine.listener!!.failed("x", "y")
        c.retry()
        assertTrue(timers.isEmpty())
        assertEquals(Phase.LOADING, hub.state.phase)
    }

    @Test fun skipsAndSpeedsStayInRange() {
        c.play(clip); engine.report(ready)
        engine.position = 5_000
        c.seekBy(-VideoController.SKIP_MS)
        assertEquals("seek 0", engine.calls.last())
        engine.position = 55_000
        c.seekBy(VideoController.SKIP_MS)
        assertEquals("seek 60000", engine.calls.last())
        c.setSpeed(3f)
        assertEquals(1f, hub.state.speed)
        c.setSpeed(1.5f)
        assertEquals(1.5f, hub.state.speed)
    }

    @Test fun liveHasNoSeekingOrSpeed() {
        c.play(clip); engine.report(ready.copy(live = true, durationMs = -1))
        assertTrue(hub.state.live)
        assertFalse(hub.state.seekable)
        c.seekBy(VideoController.SKIP_MS)
        c.setSpeed(2f)
        assertFalse(engine.calls.any { it.startsWith("seek") || it.startsWith("speed") })
    }

    @Test fun ducksWhileSomeoneElseHoldsTheSpeaker() {
        c.play(clip); engine.report(ready)
        c.othersClaim { true }
        assertEquals("ducked true", engine.calls.last())
        c.othersClaim { false }
        assertEquals("ducked false", engine.calls.last())
    }

    @Test fun theScreenGoingOffPausesOnlyAPictureThatPlays() {
        c.play(clip); engine.report(ready)
        c.pausePicture()
        assertEquals("pause", engine.calls.last())
        engine.report(ready.copy(playWhenReady = false))
        engine.calls.clear()
        c.pausePicture() // already paused: nothing, and certainly no play
        assertTrue(engine.calls.isEmpty())
        c.play(VideoItem("https://cdn.example.com/ep.mp3", "Episode")); engine.report(ready.copy(hasVideo = false))
        engine.calls.clear()
        c.pausePicture() // sound alone plays on in the dark
        assertTrue(engine.calls.isEmpty())
    }

    @Test fun theScreenGoingOffWhileItLoadsPausesOnlyAPicture() {
        c.play(VideoItem("https://cdn.example.com/live.m3u8", "Radio")) // could be either until it's ready
        c.pausePicture()
        engine.calls.clear()
        engine.report(ready.copy(hasVideo = false, width = 0, height = 0)) // sound alone
        assertFalse("pause" in engine.calls)
        assertEquals(Phase.PLAYING, hub.state.phase)
        c.play(clip)
        c.pausePicture()
        engine.calls.clear()
        engine.report(ready) // a picture
        assertEquals("pause", engine.calls.last())
    }

    @Test fun aPressAfterTheScreenWentOffWins() {
        c.play(clip)
        c.pausePicture() // the screen went off while it loaded
        c.toggle(); engine.report(VideoEngine.Snapshot(playWhenReady = false, buffering = true)) // Pause
        c.toggle() // then Play, before it's ready
        engine.calls.clear()
        engine.report(ready)
        assertFalse("the earlier screen-off doesn't pause it again", "pause" in engine.calls)
    }

    @Test fun pauseWhileLoadingHolds() {
        c.play(clip)
        engine.report(VideoEngine.Snapshot(playWhenReady = false, buffering = true))
        assertEquals(Phase.PAUSED, hub.state.phase)
        c.toggle()
        assertEquals("play", engine.calls.last())
    }

    @Test fun generationsKeepCountingAcrossARestart() {
        c.play(clip); engine.report(ready)
        c.shutdown()
        val again = VideoController(engine, hub, out, main = { it() }, schedule = { _, _ -> {} })
        again.play(clip)
        assertEquals(2, hub.state.generation)
    }

    @Test fun anUnchangedReportPublishesNothing() {
        c.play(clip); engine.report(ready)
        var heard = 0
        hub.addListener { heard++ }
        engine.report(ready)
        engine.report(ready)
        assertEquals(0, heard)
    }

    @Test fun afterShutdownNothingPlays() {
        c.play(clip); engine.report(ready)
        c.shutdown()
        assertEquals(Phase.IDLE, hub.state.phase)
        c.play(clip)
        assertEquals(Phase.IDLE, hub.state.phase)
    }
}
