/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Rect
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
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
import org.junit.Assert.assertNotNull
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
        val seeks = ArrayList<Long>()
        override fun playPause() { played++ }
        override fun retry() { retried++ }
        override fun seekBy(deltaMs: Long) { back += deltaMs }
        override fun seekTo(ms: Long) { seeks += ms }
        var tracks = 0
        override fun previous() { tracks-- }
        override fun next() { tracks++ }
        override fun close() { closed++ }
        override fun positionMs() = 30_000L
    }

    /** The dashboard: counts the touches that reach it. */
    private class Dashboard(c: Context) : View(c) {
        var downs = 0
        @Suppress("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN) downs++; return true }
    }

    private var w = 1440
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

    private fun open() { tap(halo.tabCenterX(), tabY); assertTrue(halo.isOpen) }

    /** The open sheet's TalkBack nodes, by what they say. */
    private fun nodes(): Map<String, Pair<Int, AccessibilityNodeInfo>> {
        val p = halo.accessibilityNodeProvider ?: return emptyMap()
        return AudioHalo.Part.values().indices.mapNotNull { id -> p.createAccessibilityNodeInfo(id)?.let { it.contentDescription.toString() to (id to it) } }.toMap()
    }

    @Test fun talkBackReachesTheSheetsControls() {
        assertNull("closed, only the tab is there for TalkBack", halo.accessibilityNodeProvider)
        val vol = object : AudioHalo.Volume {
            override var level = 0.5f
            override var muted = false
            override fun set(level: Float) { this.level = level }
            override fun mute(on: Boolean) { muted = on }
        }
        halo.volume = vol
        open()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, tabView().importantForAccessibility)
        val n = nodes()
        assertEquals(setOf("Close the controls", "Close", "Position, 0:30 of 3:20", "Back 10 seconds", "Pause", "Forward 10 seconds", "Mute", "Volume"), n.keys)
        val host = halo.accessibilityNodeProvider!!.createAccessibilityNodeInfo(View.NO_ID)!!
        assertEquals(n.size, host.childCount)

        // Each sits where it's drawn.
        val (pauseId, pause) = n.getValue("Pause")
        val drawn = Rect().also { halo.rect(AudioHalo.Part.PLAY)!!.roundOut(it) }
        @Suppress("DEPRECATION") val inParent = Rect().also { pause.getBoundsInParent(it) }
        assertEquals(drawn, inParent)
        assertTrue(pause.isClickable)
        assertTrue(halo.accessibilityNodeProvider!!.performAction(pauseId, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(1, src.played)
        val (backId, _) = n.getValue("Back 10 seconds")
        halo.accessibilityNodeProvider!!.performAction(backId, AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals(-AudioHalo.SKIP_MS, src.back)

        // The timeline and the volume are sliders.
        val (railId, rail) = n.getValue("Position, 0:30 of 3:20")
        assertEquals(30f, rail.rangeInfo.current, 0.01f)
        assertEquals(200f, rail.rangeInfo.max, 0.01f)
        assertTrue(rail.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD))
        assertTrue(halo.accessibilityNodeProvider!!.performAction(railId, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertEquals("forward 10 s from the back 10 s", 0L, src.back)
        val (volId, volNode) = n.getValue("Volume")
        assertEquals(50f, volNode.rangeInfo.current, 0.01f)
        halo.accessibilityNodeProvider!!.performAction(volId, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
        assertEquals(0.4f, vol.level, 0.001f)
        val (muteId, _) = n.getValue("Mute")
        halo.accessibilityNodeProvider!!.performAction(muteId, AccessibilityNodeInfo.ACTION_CLICK, null)
        assertTrue(vol.muted)

        // Close the controls closes the sheet; the tab is TalkBack's again.
        val (grabId, _) = n.getValue("Close the controls")
        halo.accessibilityNodeProvider!!.performAction(grabId, AccessibilityNodeInfo.ACTION_CLICK, null)
        assertFalse(halo.isOpen)
        assertNull(halo.accessibilityNodeProvider)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, tabView().importantForAccessibility)
    }

    @Test fun talkBackHearsOnlyTheControlsThisSourceOffers() {
        halo.update(playing.copy(key = "2", playing = false, controls = setOf(AudioHalo.Control.PLAY_PAUSE)))
        open()
        assertEquals(setOf("Close the controls", "Play"), nodes().keys)
    }

    @Test fun talkBackReachesPreviousAndNext() {
        halo.update(playing.copy(key = "2", controls = setOf(AudioHalo.Control.PLAY_PAUSE, AudioHalo.Control.PREVIOUS_NEXT)))
        open()
        val n = nodes()
        assertEquals(setOf("Close the controls", "Previous track", "Pause", "Next track"), n.keys)
        halo.accessibilityNodeProvider!!.performAction(n.getValue("Next track").first, AccessibilityNodeInfo.ACTION_CLICK, null)
        halo.accessibilityNodeProvider!!.performAction(n.getValue("Next track").first, AccessibilityNodeInfo.ACTION_CLICK, null)
        halo.accessibilityNodeProvider!!.performAction(n.getValue("Previous track").first, AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals(1, src.tracks)
    }

    @Test fun talkBackOnAControlKeepsTheSheetUp() {
        open()
        val (id, _) = nodes().getValue("Pause")
        halo.accessibilityNodeProvider!!.performAction(id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        clock += AudioHalo.IDLE_MS * 3; halo.update(playing)
        assertTrue(halo.isOpen)
        halo.accessibilityNodeProvider!!.performAction(id, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null)
        clock += AudioHalo.IDLE_MS + 1; halo.update(playing)
        assertFalse(halo.isOpen)
    }

    @Test fun aTrackChangeMidScrubDoesntSeekTheNewTrack() {
        open()
        val rail = halo.rect(AudioHalo.Part.RAIL)!!
        down(rail.centerX(), rail.centerY())
        root.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, rail.centerX() + 40 * d, rail.centerY(), 30))
        halo.update(playing.copy(key = "2", title = "Low Tide"))
        root.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, rail.centerX() + 40 * d, rail.centerY(), 60))
        assertEquals(emptyList<Long>(), src.seeks)
        // The same track still seeks.
        layout()
        tap(halo.rect(AudioHalo.Part.RAIL))
        assertEquals(1, src.seeks.size)
    }

    @Test fun aTouchAtTheRailsVisibleStartSeeksToZero() {
        open()
        val rail = halo.rect(AudioHalo.Part.RAIL)!!
        tap(rail.left + 8 * d, rail.centerY())
        assertEquals(listOf(0L), src.seeks)
        tap(rail.right - 8 * d, rail.centerY())
        assertEquals(200_000L, src.seeks.last())
    }

    @Test fun aHeldPressDoesntLetTheSheetFallUnderTheFinger() {
        open()
        val rail = halo.rect(AudioHalo.Part.RAIL)!!
        down(rail.centerX(), rail.centerY())
        clock += AudioHalo.IDLE_MS + 1_000; halo.update(playing)
        assertTrue("held still on the timeline", halo.isOpen)
        root.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, rail.centerX(), rail.centerY(), 9_000))
        clock += AudioHalo.IDLE_MS - 100; halo.update(playing)
        assertTrue("the wait starts again when it lets go", halo.isOpen)
        clock += 200; halo.update(playing)
        assertFalse(halo.isOpen)
    }

    @Test fun aReleasedHaloStopsItsClock() {
        open()
        var reads = 0
        halo.now = { reads++; clock }
        halo.release()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
        assertTrue("no ticks after release: $reads reads", reads <= 1)
    }

    @Test fun aPausedMirrorPeekDoesntFadeOutAtTheEnd() {
        halo.input = Input.NONE
        halo.motion = { true }
        halo.update(playing.copy(key = "2", playing = false))
        assertEquals(1f, halo.peekAlpha(clock + AudioHalo.PEEK_MIRROR_MS - 100), 0.001f)
        assertEquals("it still fades in", 0.5f, halo.peekAlpha(clock + AudioHalo.PEEK_IN_MS / 2), 0.01f)
        halo.update(playing.copy(key = "3"))
        assertTrue("playing, it fades out", halo.peekAlpha(clock + AudioHalo.PEEK_MIRROR_MS - 100) < 1f)
    }

    @Test fun theCompactSheetsTimelineRunsUnderTheText() {
        w = (400 * d).toInt()
        layout()
        open()
        val sheet = halo.rect(AudioHalo.Part.SHEET)!!
        val rail = halo.rect(AudioHalo.Part.RAIL)!!
        val play = halo.rect(AudioHalo.Part.PLAY)!!
        assertTrue("under the 80 dp cover (and the text beside it): ${rail.top - sheet.top}", rail.top >= sheet.top + 110 * d)
        assertTrue("the buttons under it", play.top >= rail.bottom)
        assertTrue("inside the sheet", play.bottom <= sheet.bottom)
    }

    /** The page keeps clear of the tab (#3996): it hears where the tab takes touches, and only when that changes for a while. */
    @Test fun thePageHearsWhereTheTabIs() {
        val heard = ArrayList<android.graphics.Rect?>()
        lights.cover("video", null)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        lights.onCover = { heard += it }
        layout()
        halo.update(playing.copy(title = "Again"))
        val at = IntArray(2).also(lights::getLocationInWindow)
        fun area(x: Float) = android.graphics.Rect((x - 100 * d).toInt(), (h - 56 * d).toInt(), (x + 100 * d).toInt(), h).apply { offset(at[0], at[1]) }
        assertEquals(listOf(area(w / 2f)), heard)
        // Paused, the next track, a sheet, Timer done, a short gap: the same place, so nothing is said.
        halo.update(playing.copy(playing = false))
        halo.update(playing.copy(key = "2"))
        open()
        lights.done(true)
        lights.done(false)
        halo.update(null)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        halo.update(playing)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        layout() // the window's own layout, at the test screen's size, came in between
        assertFalse("it never went: $heard", null in heard)
        assertEquals(area(w / 2f), heard.last())
        // A timer at the bottom middle pushes it aside.
        lights.dockBounds = RectF(w / 2f - 90 * d, h - 70 * d, w / 2f + 90 * d, h - 18 * d)
        layout()
        assertEquals(area(halo.tabCenterX()), heard.last())
        lights.dockBounds = null
        layout()
        assertEquals(area(w / 2f), heard.last())
        halo.update(null)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertEquals("the music ended", null, heard.last())
        halo.input = Input.NONE
        val before = heard.size
        halo.update(playing)
        layout()
        assertEquals("the Mirror has no tab", before, heard.size)
    }

    /** A timer that moves makes the halo say once more that there's no tab: the page hears it's gone three seconds after it went. */
    @Test fun sayingTwiceThatTheTabIsGoneDoesntHoldItLonger() {
        val heard = ArrayList<android.graphics.Rect?>()
        lights.onCover = { heard += it }
        halo.update(null)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        lights.dockBounds = RectF(10 * d, 10 * d, 90 * d, 40 * d)
        assertFalse(null in heard)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertTrue("3.5 s after it went: $heard", null in heard)
    }

    @Test fun timersWithNoRoomBesideThemHideTheTab() {
        lights.dockBounds = RectF(40 * d, h - 70 * d, w - 40 * d, h - 18 * d)
        layout()
        assertEquals(View.GONE, tabView().visibility)
        lights.dockBounds = null
        layout()
        assertEquals(View.VISIBLE, tabView().visibility)
    }

    @Test fun timerDoneInOrbModeStillClosesTheSheet() {
        open()
        lights.done(true) // Orb mode: Done shows, nothing claims the edge
        assertFalse(halo.isOpen)
        assertEquals(View.GONE, tabView().visibility)
        lights.done(false)
        assertEquals(View.VISIBLE, tabView().visibility)
    }

    @Test fun aLightRestartedAfterAYieldShowsWhenItShould() {
        val light = HaloLight(activity).apply { motion = { true } }
        light.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        light.layout(0, 0, w, h)
        root.addView(light)
        light.show(HaloLight.State.PLAYING)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        light.yielded = true // its fade out starts, and is still running when…
        light.show(HaloLight.State.OFF) // …the light goes out,
        light.yielded = false // stops yielding while it's out,
        light.show(HaloLight.State.PLAYING) // and comes back
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals("not yielded: it shows", 1f, light.alpha, 0.001f)
    }
}
