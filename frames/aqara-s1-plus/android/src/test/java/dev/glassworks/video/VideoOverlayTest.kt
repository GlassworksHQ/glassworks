package dev.glassworks.video

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.halo.AudioHalo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real overlay through a whole item: it draws each state, takes taps, and never re-enters itself (a stack overflow on a panel once). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class VideoOverlayTest {
    private class Controls : VideoControls {
        var closed = 0; var toggled = 0; var retried = 0
        override fun pausePicture() {}
        override fun toggle() { toggled++ }
        override fun seekBy(deltaMs: Long) {}
        override fun seekTo(ms: Long) {}
        override fun setSpeed(speed: Float) {}
        override fun retry() { retried++ }
        override fun close() { closed++ }
        override fun positionMs() = 30_000L
        override fun bufferedMs() = 60_000L
    }

    private val item = VideoItem("https://example.com/a.mp4", "A clip")
    private val playing = VideoState(item, Phase.PLAYING, 1, durationMs = 120_000, seekable = true, videoWidth = 1280, videoHeight = 720)

    private fun draw(v: View) = v.draw(Canvas(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)))

    private fun tap(v: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test fun goesThroughAnItemAndBack() {
        val hub = VideoHub()
        val c = Controls()
        hub.attach(c)
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        var fit = VideoPrefs.FIT
        o.fit = { fit }
        for (s in listOf(
            playing.copy(phase = Phase.LOADING), playing, playing.copy(phase = Phase.PAUSED), playing.copy(live = true, durationMs = -1),
            playing.copy(phase = Phase.ERROR, error = "x", errorDetail = "y"), playing.copy(hasVideo = false), VideoState(generation = 1),
        )) {
            o.update(s)
            fit = if (fit == VideoPrefs.FIT) VideoPrefs.FILL else VideoPrefs.FIT // the shape changes while it plays
            Mockup.layout(o)
            Mockup.idle()
            draw(o)
        }
        assertEquals(View.GONE, o.visibility)
    }

    /**
     * #2800: a SurfaceView marks its window for transparent-region walks as soon as it attaches, hidden or not, and
     * Android never takes that back. Until something plays, the overlay has none.
     */
    @Test fun noSurfaceUntilSomethingPlays() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub).apply {
            attachSurface = hub::surface // as VideoWiring wires it
            detachSurface = hub::detachSurface
        })
        fun surfaces() = (0 until o.childCount).map(o::getChildAt).filterIsInstance<SurfaceView>()
        o.update(VideoState(generation = 1))
        Mockup.layout(o)
        assertTrue("idle: no surface", surfaces().isEmpty())
        assertEquals(null, hub.surface)

        o.update(playing)
        Mockup.layout(o)
        val sv = surfaces().single()
        assertTrue("under the controls and the halo", o.getChildAt(0) === sv)
        assertTrue("the engine draws into it", hub.surface === sv)
        assertEquals(View.VISIBLE, sv.visibility)
        assertTrue("laid out where the picture goes", sv.width > 0 && sv.height > 0)

        o.update(VideoState(generation = 2))
        assertTrue("kept for the next item, hidden", surfaces().single() === sv && sv.visibility == View.GONE)
        o.update(playing.copy(generation = 3))
        assertTrue("the same surface again", surfaces().single() === sv && hub.surface === sv)
        o.release()
        assertEquals(null, hub.surface)
    }

    /** #2800: an audio-only link (the halo) or one that fails before any picture shows makes no surface either. */
    @Test fun noSurfaceForAudioOrAnEarlyError() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub).apply {
            attachSurface = hub::surface
            detachSurface = hub::detachSurface
        })
        fun surfaces() = (0 until o.childCount).map(o::getChildAt).filterIsInstance<SurfaceView>()
        o.update(playing.copy(hasVideo = false))
        Mockup.layout(o)
        assertTrue("audio: no surface", surfaces().isEmpty())
        assertEquals(null, hub.surface)

        o.update(playing.copy(generation = 2, phase = Phase.ERROR, error = "x"))
        Mockup.layout(o)
        assertTrue("failed before a picture: no surface", surfaces().isEmpty())

        o.update(playing.copy(generation = 3))
        Mockup.layout(o)
        val sv = surfaces().single()
        assertTrue("a picture: the engine draws into it", hub.surface === sv && sv.visibility == View.VISIBLE)
        o.update(playing.copy(generation = 4, hasVideo = false))
        assertTrue("kept, hidden, for audio after a picture", surfaces().single() === sv && sv.visibility == View.GONE)
        o.release()
        assertEquals(null, hub.surface)
    }

    @Test fun aPhoneHeldUprightGetsADockThatFits() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing)
        val d = o.resources.displayMetrics.density
        Mockup.layout(o, (360 * d).toInt(), (740 * d).toInt())
        draw(o) // no overlap math to go negative, and the timeline still draws
    }

    @Test fun aSwipeThatEndsOnCloseDoesntClose() {
        val hub = VideoHub()
        val c = Controls()
        hub.attach(c)
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing)
        Mockup.layout(o)
        val controls = o.getChildAt(1)
        draw(controls)
        val d = o.resources.displayMetrics.density
        val t = SystemClock.uptimeMillis()
        controls.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, o.width / 2f, o.height / 2f, 0))
        controls.dispatchTouchEvent(MotionEvent.obtain(t, t + 200, MotionEvent.ACTION_UP, o.width - 52 * d, 48 * d, 0))
        assertEquals(0, c.closed)
    }

    /** Opens the halo's sheet with a tap on its tab, and draws it, so its buttons have their places. */
    private fun openSheet(o: VideoOverlay) {
        val d = o.resources.displayMetrics.density
        o.halo.motion = { false }
        Mockup.layout(o); draw(o)
        tap(o, o.halo.tabCenterX(), o.height - 36 * d)
        draw(o)
    }

    @Test fun theHaloRetriesAFailedLinkAndPausesWhileItLoads() {
        val hub = VideoHub()
        val c = Controls()
        hub.attach(c)
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing.copy(hasVideo = false, phase = Phase.ERROR, error = "x"))
        openSheet(o)
        val play = o.halo.rect(AudioHalo.Part.PLAY)!!
        tap(o, play.centerX(), play.centerY())
        assertEquals("Try again from the sheet", 1, c.retried)
        o.update(playing.copy(hasVideo = false, generation = 2, phase = Phase.LOADING))
        Mockup.layout(o); draw(o)
        val pause = o.halo.rect(AudioHalo.Part.PLAY)!!
        tap(o, pause.centerX(), pause.centerY())
        assertEquals("Pause while it loads", 1, c.toggled)
    }

    private fun liveAudio(controls: Controls): VideoOverlay {
        val hub = VideoHub().apply { attach(controls) }
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.halo.motion = { false }
        o.update(playing.copy(hasVideo = false, live = true, durationMs = -1, seekable = false))
        Mockup.layout(o)
        return o
    }

    @Test fun swipingALiveStreamAlwaysLeavesAHandleToStopIt() {
        val c = Controls()
        val o = liveAudio(c)
        val d = o.resources.displayMetrics.density
        repeat(2) {
            val hit = o.halo.rect(AudioHalo.Part.OPEN)!!
            val t = SystemClock.uptimeMillis()
            o.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, hit.centerX(), hit.centerY(), 0))
            o.dispatchTouchEvent(MotionEvent.obtain(t, t + 100, MotionEvent.ACTION_UP, hit.centerX(), hit.centerY() + 22 * d, 0))
            assertFalse(o.halo.peeking)
            assertEquals(View.VISIBLE, o.visibility)
            assertEquals(44 * d, o.halo.rect(AudioHalo.Part.OPEN)!!.height(), 0.5f)
        }
        assertEquals(0, c.closed)
        openSheet(o)
        val close = o.halo.rect(AudioHalo.Part.CLOSE)!!
        tap(o, close.centerX(), close.centerY())
        assertEquals(1, c.closed)
    }

    @Test fun talkBackCanDismissTheAudioPillButNeverItsHandle() {
        val c = Controls()
        val o = liveAudio(c)
        val p = o.halo.accessibilityNodeProvider!!
        val open = AudioHalo.Part.OPEN.ordinal
        assertTrue(p.createAccessibilityNodeInfo(open)!!.isDismissable)
        assertTrue(p.performAction(open, AccessibilityNodeInfo.ACTION_DISMISS, null))
        assertEquals(View.VISIBLE, o.visibility)
        val handle = p.createAccessibilityNodeInfo(open)!!
        assertFalse(handle.isDismissable)
        assertFalse(handle.actionList.any { it.id == AccessibilityNodeInfo.ACTION_DISMISS })
        assertFalse(p.performAction(open, AccessibilityNodeInfo.ACTION_DISMISS, null))
        assertEquals(0, c.closed)
        assertTrue(p.performAction(open, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue(p.performAction(AudioHalo.Part.CLOSE.ordinal, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(1, c.closed)
    }

    @Test fun theHaloLetsTouchesOutsideItsTabThrough() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing.copy(hasVideo = false))
        Mockup.layout(o)
        draw(o)
        val d = o.resources.displayMetrics.density
        val t = SystemClock.uptimeMillis()
        assertFalse("the dashboard takes a touch away from the tab", o.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 50f, 50f, 0)))
        assertFalse("and in the corner where the card was", o.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, o.width - 60f, o.height - 60f, 0)))
        assertTrue("the tab takes its own", o.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, o.halo.tabCenterX(), o.height - 36 * d, 0)))
    }

    @Test fun theLayerRisesForTheHaloAndItsSheet() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        val d = o.resources.displayMetrics.density
        o.update(playing)
        assertEquals("full screen: under the edge light and the timers", 10f, o.elevation / d, 0.01f)
        o.update(playing.copy(hasVideo = false))
        assertEquals("audio: over the edge light, under the timers", 11.5f, o.elevation / d, 0.01f)
        openSheet(o)
        assertEquals("the open sheet: over the timer pills", 13f, o.elevation / d, 0.01f)
        assertTrue(o.back())
        assertEquals(11.5f, o.elevation / d, 0.01f)
    }

    @Test fun aQuickSecondTapOnHiddenControlsIsADoubleTapNotClose() {
        val hub = VideoHub()
        val c = Controls()
        hub.attach(c)
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing)
        Mockup.layout(o)
        val controls = o.getChildAt(1)
        draw(controls)
        tap(controls, o.width / 2f, o.height / 2f) // hides the controls
        draw(controls)
        val d = o.resources.displayMetrics.density
        val close = Pair(o.width - 52 * d, 48 * d)
        tap(controls, close.first, close.second) // shows them
        draw(controls)
        tap(controls, close.first, close.second) // right away, where Close now is
        assertEquals("Close not pressed by a double tap", 0, c.closed)
    }
}
