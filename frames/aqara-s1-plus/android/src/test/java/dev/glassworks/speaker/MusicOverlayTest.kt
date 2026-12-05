package dev.glassworks.speaker

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import dev.glassworks.frame.Input
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.halo.AudioHalo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real music halo layer: it shows only when asked, lets the dashboard have every touch around its tab, and closes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MusicOverlayTest {
    private var now = MusicNow(MusicNow.Source.SENDSPIN, playing = true, title = "Harbour Lights", artist = "The Example Trio",
        positionMs = 30_000, durationMs = 200_000, atMs = 0)
    private var clock = 1_000L
    private var on = true

    private fun overlay(input: Input = Input.TOUCH): MusicOverlay {
        val hub = MusicHub()
        hub.attach { now }
        val o = Mockup.show(MusicOverlay(Mockup.activity(), hub))
        o.input = input
        o.enabled = { on }
        o.clock = { clock }
        o.halo.motion = { false }
        o.refresh()
        Mockup.layout(o)
        draw(o)
        return o
    }

    private fun draw(o: View) = o.draw(Canvas(Bitmap.createBitmap(o.width, o.height, Bitmap.Config.ARGB_8888)))

    private fun tabY(o: View) = o.height - 12 * o.resources.displayMetrics.density

    private fun down(v: View, x: Float, y: Float): Boolean {
        val t = SystemClock.uptimeMillis()
        return v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    }

    private fun tap(v: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test fun offByDefaultItNeverShows() {
        on = false
        assertEquals(View.GONE, overlay().visibility)
    }

    @Test fun theHaloLetsTouchesOutsideItsTabThrough() {
        val o = overlay()
        assertEquals(View.VISIBLE, o.visibility)
        assertFalse("the dashboard takes a touch away from the tab", down(o, 50f, 50f))
        assertFalse("and in the corner where the card was", down(o, o.width - 60f, o.height - 60f))
        assertTrue("the tab takes its own", down(o, o.halo.tabCenterX(), tabY(o)))
    }

    @Test fun theSheetHasCloseAndNoButtonsTheSourcesCantCarryOut() {
        val o = overlay()
        tap(o, o.halo.tabCenterX(), tabY(o))
        draw(o)
        assertTrue(o.halo.isOpen)
        assertNull("no Play/Pause: Sendspin has no controller role yet", o.halo.rect(AudioHalo.Part.PLAY))
        assertNull(o.halo.rect(AudioHalo.Part.NEXT))
    }

    @Test fun closeHidesItUntilTheNextTrack() {
        val o = overlay()
        tap(o, o.halo.tabCenterX(), tabY(o))
        draw(o)
        val close = o.halo.rect(AudioHalo.Part.CLOSE)!!
        tap(o, close.centerX(), close.centerY())
        assertEquals(View.GONE, o.visibility)
        clock += 1_000
        o.refresh()
        assertEquals("the same track: still closed", View.GONE, o.visibility)
        now = now.copy(title = "Low Tide")
        o.refresh()
        assertEquals(View.VISIBLE, o.visibility)
    }

    @Test fun theVideoCoversItAndItLeavesAfterTheMusicStops() {
        val o = overlay()
        o.covered(true)
        assertEquals(View.GONE, o.visibility)
        o.covered(false)
        assertEquals(View.VISIBLE, o.visibility)
        now = now.copy(playing = false)
        o.refresh()
        assertEquals("it lingers a moment", View.VISIBLE, o.visibility)
        clock += MusicCard.LINGER_MS
        o.refresh()
        assertEquals(View.GONE, o.visibility)
    }

    @Test fun theMirrorsHaloTakesNoTouchAndPeeksByItself() {
        val o = overlay(Input.NONE)
        assertEquals(View.VISIBLE, o.visibility)
        assertFalse(down(o, o.width / 2f, o.height - 10f))
        assertTrue(o.halo.peeking)
    }
}
