package dev.glassworks.video

import android.view.SurfaceView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoControllerTest {
    private class FakeEngine : VideoEngine {
        override var listener: VideoEngine.Listener? = null
        val calls = mutableListOf<String>()
        var position = 0L
        override fun load(url: String, startMs: Long, headers: Map<String, String>) { calls += "load $url $startMs" }
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun seekTo(ms: Long) { calls += "seek $ms"; position = ms }
        override fun setSpeed(speed: Float) { calls += "speed $speed" }
        override fun setMasterGain(gain: Float) { calls += "master $gain" }
        override fun setStreamGain(gain: Float) { calls += "stream $gain" }
        override fun setDucked(ducked: Boolean) { calls += "ducked $ducked" }
        override fun stop() { calls += "stop" }
        override fun positionMs() = position
        override fun bufferedMs() = position
        override fun attach(view: SurfaceView?) {}
        fun report(s: VideoEngine.Snapshot) = listener!!.changed(s)
    }

    private class Outputs : VideoOutputs {
        val log = mutableListOf<String>()
        override fun wake() { log += "wake" }
        override fun holdScreen(on: Boolean) { log += "hold $on" }
        override fun claimSpeaker(on: Boolean) { log += "speaker $on" }
        override fun phaseChanged() { log += "phase" }
    }

    private val engine = FakeEngine()
    private val hub = VideoHub()
    private val out = Outputs()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val c = VideoController(engine, hub, out, main = { it() }, schedule = { ms, b -> timers += ms to b; { timers.removeAll { it.second === b } } })

    private val clip = VideoItem("https://cdn.example.com/clip.mp4", "Clip")
    private val ready = VideoEngine.Snapshot(playWhenReady = true, ready = true, durationMs = 60_000, seekable = true, hasVideo = true, width = 1920, height = 1080)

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
        c.play(clip)
        engine.listener!!.failed("The panel couldn't reach the link.", "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED")
        assertEquals(Phase.ERROR, hub.state.phase)
        assertEquals(VideoController.ERROR_CLOSE_MS, timers.single().first)
        timers.single().second()
        assertEquals(Phase.IDLE, hub.state.phase)
        // A retry or a new item cancels the close.
        c.play(clip)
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
