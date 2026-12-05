package dev.glassworks.video

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import dev.glassworks.ui.Mockup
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

    @Test fun theCardRetriesAFailedLinkAndPausesWhileItLoads() {
        val hub = VideoHub()
        val c = Controls()
        hub.attach(c)
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        val d = o.resources.displayMetrics.density
        Mockup.layout(o)
        val controls = o.getChildAt(1)
        // The card's main button sits left of Close: 24 dp gutter, 12 dp inset, 44 dp Close, 6 dp gap, then a 56 dp button.
        val x = o.width - (24 + 12 + 44 + 6 + 28) * d
        val y = o.height - (24 + 52) * d
        o.update(playing.copy(hasVideo = false, phase = Phase.ERROR, error = "x"))
        Mockup.layout(o); draw(controls)
        tap(controls, x, y)
        assertEquals("Try again from the card", 1, c.retried)
        o.update(playing.copy(hasVideo = false, generation = 2, phase = Phase.LOADING))
        Mockup.layout(o); draw(controls)
        tap(controls, x, y)
        assertEquals("Pause while it loads", 1, c.toggled)
    }

    @Test fun theCardLetsTouchesOutsideItThrough() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing.copy(hasVideo = false))
        Mockup.layout(o)
        val controls = o.getChildAt(1)
        draw(controls)
        val t = SystemClock.uptimeMillis()
        assertFalse("the dashboard takes a touch outside the card", controls.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 50f, 50f, 0)))
        assertTrue("the card takes its own", controls.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, o.width - 60f, o.height - 60f, 0)))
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
