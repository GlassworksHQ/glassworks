package dev.glassworks.ui.halo

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.edge.EdgeClaim
import dev.glassworks.edge.EdgeLights
import dev.glassworks.edge.Rank
import dev.glassworks.edge.Side
import dev.glassworks.edge.Stretch
import dev.glassworks.frame.Input
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The real halo over a stand-in dashboard: what it lets through, how the sheet opens and closes, and how it gets along
 * with the timers, Timer done, Spark and the Mirror.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class AudioHaloTest {
    private class Source : AudioHalo.Controls {
        var played = 0; var back = 0L; var closed = 0; var retried = 0
        override fun playPause() { played++ }
        override fun retry() { retried++ }
        override fun seekBy(deltaMs: Long) { back += deltaMs }
        override fun close() { closed++ }
        override fun positionMs() = 30_000L
    }

    /** The dashboard: counts the touches that reach it. */
    private class Dashboard(c: Context) : View(c) {
        var downs = 0
        @Suppress("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN) downs++; return true }
    }

    private val w = 1440
    private val h = 720
    private var clock = 10_000L
    private val src = Source()
    private val playing = AudioHalo.Content(
        key = "1", title = "Harbour Lights", subtitle = "The Example Trio", source = "Home Assistant",
        playing = true, durationMs = 200_000,
        controls = setOf(AudioHalo.Control.PLAY_PAUSE, AudioHalo.Control.SKIP, AudioHalo.Control.SEEK, AudioHalo.Control.CLOSE),
    )

    private lateinit var activity: Activity
    private lateinit var root: FrameLayout
    private lateinit var dash: Dashboard
    private lateinit var lights: EdgeLights
    private lateinit var halo: AudioHalo
    private val d get() = activity.resources.displayMetrics.density

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.getSharedPreferences(AudioHalo.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        root = FrameLayout(activity)
        dash = Dashboard(activity)
        lights = EdgeLights(activity)
        halo = AudioHalo(activity, "video").apply {
            motion = { false }
            now = { clock }
            controls = src
            this.lights = this@AudioHaloTest.lights
        }
        root.addView(dash, FrameLayout.LayoutParams(-1, -1))
        root.addView(lights, FrameLayout.LayoutParams(-1, -1))
        root.addView(halo, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        halo.update(playing)
        layout()
    }

    private fun layout() {
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        root.draw(Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)))
    }

    /** One layout pass, as a panel's first frame gets: the glow is already its full width (it was 0 px until the next). */
    @Test fun theGlowIsFullWidthAfterOneLayout() {
        val light = HaloLight(activity)
        light.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        light.layout(0, 0, w, h)
        val pool = light.getChildAt(0)
        assertEquals((w * HaloLight.RESTING_WIDTH * 2f).toInt(), pool.width)
        assertEquals(pool.width / 2f, pool.pivotX)
    }

    private var t0 = 0L
    private fun ev(action: Int, x: Float, y: Float, at: Long) = MotionEvent.obtain(t0, t0 + at, action, x, y, 0)
    private fun down(x: Float, y: Float): Boolean { t0 = android.os.SystemClock.uptimeMillis(); return root.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, 0)) }
    private fun tap(x: Float, y: Float) { down(x, y); root.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, x, y, 40)); layout() }
    private fun tap(r: RectF?) = tap(r!!.centerX(), r.centerY())
    private val tabY get() = h - 12 * d

    /** A pull from the tab by [dp] over [ms]. */
    private fun pull(dp: Float, ms: Long) {
        val x = halo.tabCenterX()
        down(x, tabY)
        val steps = 10
        for (i in 1..steps) root.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, x, tabY - dp * d * i / steps, ms * i / steps))
        root.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, x, tabY - dp * d, ms + 1))
        layout()
    }

    @Test fun touchesAwayFromTheTabReachTheDashboard() {
        assertFalse("the halo takes nothing in the corner", halo.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 50f, 50f, 0)))
        down(50f, 50f)
        down(w / 2f, h / 2f)
        down(20f, h - 10f) // the bottom edge, outside the tab's area
        assertEquals(3, dash.downs)
        down(halo.tabCenterX(), tabY)
        assertEquals("the tab takes its own", 3, dash.downs)
    }

    @Test fun aTapOnTheTabOpensAndATapOutsideOnlyCloses() {
        tap(halo.tabCenterX(), tabY)
        assertTrue(halo.isOpen)
        tap(50f, 50f)
        assertFalse(halo.isOpen)
        assertEquals("the tap that closed it pressed nothing on the dashboard", 0, dash.downs)
        down(50f, 50f)
        assertEquals("closed, the dashboard has its touches again", 1, dash.downs)
    }

    @Test fun aPullOpensPast35PercentAndAShortSlowOneDoesnt() {
        pull(270f * 0.2f, 1_000)
        assertFalse(halo.isOpen)
        pull(270f * 0.4f, 1_000)
        assertTrue(halo.isOpen)
    }

    @Test fun aFlickOpensAShortPull() {
        pull(270f * 0.15f, 40)
        assertTrue(halo.isOpen)
    }

    @Test fun theSheetGoesBackDownAfter8sOr20sPaused() {
        tap(halo.tabCenterX(), tabY)
        clock += AudioHalo.IDLE_MS - 100; halo.update(playing)
        assertTrue(halo.isOpen)
        clock += 200; halo.update(playing)
        assertFalse(halo.isOpen)
        val paused = playing.copy(playing = false)
        halo.update(paused)
        tap(halo.tabCenterX(), tabY)
        clock += AudioHalo.IDLE_MS + 1_000; halo.update(paused)
        assertTrue("paused waits longer", halo.isOpen)
        clock += AudioHalo.IDLE_PAUSED_MS; halo.update(paused)
        assertFalse(halo.isOpen)
    }

    @Test fun theSheetsButtonsReachTheSource() {
        tap(halo.tabCenterX(), tabY)
        tap(halo.rect(AudioHalo.Part.PLAY))
        assertEquals(1, src.played)
        tap(halo.rect(AudioHalo.Part.BACK))
        assertEquals(-AudioHalo.SKIP_MS, src.back)
        tap(halo.rect(AudioHalo.Part.CLOSE))
        assertEquals(1, src.closed)
        assertFalse(halo.isOpen)
    }

    @Test fun onlyTheButtonsTheSourceCanCarryOut() {
        halo.update(playing.copy(key = "2", controls = setOf(AudioHalo.Control.CLOSE)))
        tap(halo.tabCenterX(), tabY)
        assertNull(halo.rect(AudioHalo.Part.PLAY))
        assertNull(halo.rect(AudioHalo.Part.BACK))
        assertTrue(halo.rect(AudioHalo.Part.CLOSE) != null)
    }

    @Test fun aFailedLinkRetriesFromPlay() {
        halo.update(playing.copy(key = "1|error", error = true, playing = false))
        tap(halo.tabCenterX(), tabY)
        tap(halo.rect(AudioHalo.Part.PLAY))
        assertEquals(1, src.retried)
        assertNull("no skipping a failed link", halo.rect(AudioHalo.Part.BACK))
    }

    @Test fun theLightClaimsTheBottomMiddleAndYieldsToABeamThere() {
        assertEquals(EdgeClaim(Rank.HALO, Stretch.HALO), lights.claimOf("video"))
        lights.claim("timers", EdgeClaim(Rank.TIMER, Stretch(Side.TOP)))
        assertFalse("the default top beam leaves the bottom to the halo", halo.light.yielded)
        lights.claim("timers", EdgeClaim(Rank.TIMER, Stretch(Side.BOTTOM)))
        assertTrue(halo.light.yielded)
        assertEquals("the tab stays", View.VISIBLE, tabView().visibility)
        lights.claim("timers", null)
        assertFalse(halo.light.yielded)
        halo.update(null)
        assertNull("nothing plays: no claim", lights.claimOf("video"))
    }

    @Test fun timerDoneClosesTheSheetAndHidesTheTab() {
        tap(halo.tabCenterX(), tabY)
        lights.claim("timers", EdgeClaim(Rank.TIMER_DONE, Stretch.PERIMETER))
        assertFalse(halo.isOpen)
        assertEquals(View.GONE, tabView().visibility)
        assertTrue(halo.light.yielded)
        lights.claim("timers", null)
        assertEquals(View.VISIBLE, tabView().visibility)
    }

    @Test fun aWakeWordClosesTheSheetAndTheLightStepsAside() {
        tap(halo.tabCenterX(), tabY)
        lights.spark(true)
        assertFalse(halo.isOpen)
        assertTrue(halo.light.yielded)
        assertFalse("no peek under Spark's caption", halo.peeking)
        lights.spark(false)
        assertFalse(halo.light.yielded)
    }

    @Test fun timersAtTheBottomMiddlePushTheTabAside() {
        assertEquals(w / 2f, halo.tabCenterX(), 0.5f)
        lights.dockBounds = RectF(w / 2f - 90 * d, h - 70 * d, w / 2f + 90 * d, h - 18 * d)
        layout()
        assertNotEquals(w / 2f, halo.tabCenterX(), 0.5f)
        val x = halo.tabCenterX()
        val area = RectF(x - 100 * d, h - 56 * d, x + 100 * d, h.toFloat())
        val keep = RectF(lights.dockBounds!!).apply { inset(-16 * d, -16 * d) }
        assertFalse(RectF.intersects(area, keep))
    }

    @Test fun theFirstPeekOnAPanelSaysHowToOpenIt() {
        assertTrue(halo.peeking)
        assertTrue(activity.getSharedPreferences(AudioHalo.PREFS, Context.MODE_PRIVATE).getBoolean(AudioHalo.KEY_HINTED, false))
        clock += AudioHalo.PEEK_MS
        assertFalse("gone after 4.4 s", halo.peeking)
        halo.update(playing.copy(key = "2", title = "Low Tide"))
        assertTrue("a new track peeks", halo.peeking)
    }

    @Test fun theMirrorHasNoTabAndItsPeekStaysWhilePaused() {
        halo.input = Input.NONE
        layout()
        assertEquals(View.GONE, tabView().visibility)
        down(w / 2f, h - 10f)
        assertEquals("every touch is the dashboard's, even where the tab would be", 1, dash.downs)
        halo.update(playing.copy(key = "2"))
        assertTrue(halo.peeking)
        clock += AudioHalo.PEEK_MIRROR_MS
        assertFalse(halo.peeking)
        halo.update(playing.copy(key = "2", playing = false))
        clock += 60_000
        assertTrue("paused, it stays", halo.peeking)
    }

    private fun tabView(): View = (0 until halo.childCount).map(halo::getChildAt).first()
}
