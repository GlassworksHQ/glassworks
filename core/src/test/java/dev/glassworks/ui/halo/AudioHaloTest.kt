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
import dev.glassworks.edge.EdgeLights
import dev.glassworks.i18n.Language
import dev.glassworks.testing.FreshFrames
import dev.glassworks.theme.Themes
import org.junit.Rule
import dev.glassworks.frame.Input
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * The real halo over a stand-in dashboard: what it lets through, how the sheet opens and closes, and how it gets along
 * with the timers, Timer done, Spark and the Mirror.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class AudioHaloTest {
    @get:Rule val frames = FreshFrames()

    private class Source : AudioHalo.Controls {
        var hidden = 0; var played = 0; var back = 0L; var closed = 0; var retried = 0
        val seeks = ArrayList<Long>()
        override fun playPause() { played++ }
        override fun retry() { retried++ }
        override fun seekBy(deltaMs: Long) { back += deltaMs }
        override fun seekTo(ms: Long) { seeks += ms }
        var tracks = 0
        override fun previous() { tracks-- }
        override fun next() { tracks++ }
        override fun hide() { hidden++ }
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

    private var t0 = 0L
    private fun ev(action: Int, x: Float, y: Float, at: Long) = MotionEvent.obtain(t0, t0 + at, action, x, y, 0)
    private fun down(x: Float, y: Float): Boolean { t0 = android.os.SystemClock.uptimeMillis(); return root.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, 0)) }
    private fun tap(x: Float, y: Float) { down(x, y); root.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, x, y, 40)); layout() }
    private fun tap(r: RectF?) = tap(r!!.centerX(), r.centerY())
    private val tabY get() = h - 36 * d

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

    @Test fun aLongPullOpensAndAShortSlowOneDoesnt() {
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

    @Test fun noEdgeLightAndFullMomentsCloseTheCard() {
        assertNull(lights.claimOf("video"))
        assertEquals(0, lights.childCount)
        open()
        lights.done(true)
        assertFalse(halo.isOpen)
        assertNull(halo.rect(AudioHalo.Part.OPEN))
        lights.done(false)
        open()
        lights.spark(true)
        assertFalse(halo.isOpen)
        assertFalse(halo.peeking)
        lights.spark(false)
        assertNotNull(halo.rect(AudioHalo.Part.OPEN))
    }

    @Test fun timersKeepTheirPlaceBelowEverySurface() {
        val dock = RectF(40 * d, h - 70 * d, w - 40 * d, h - 18 * d)
        lights.dockBounds = dock
        layout()
        assertTrue(halo.rect(AudioHalo.Part.OPEN)!!.bottom <= dock.top - 15 * d)
        clock += AudioHalo.PEEK_MS
        halo.refresh()
        val handle = halo.rect(AudioHalo.Part.OPEN)!!
        assertTrue(handle.bottom <= dock.top - 15 * d)
        tap(handle)
        assertTrue(halo.rect(AudioHalo.Part.SHEET)!!.bottom <= dock.top - 15 * d)
    }

    @Test fun aStartAndANewTrackPeekThenOnlyTheHandleTakesTouches() {
        assertTrue(halo.peeking)
        val play = halo.rect(AudioHalo.Part.PLAY)!!
        assertTrue(play.width() >= 44 * d && play.height() >= 44 * d)
        tap(play)
        assertEquals(1, src.played)
        assertFalse(halo.isOpen)
        clock += AudioHalo.PEEK_MS
        halo.refresh()
        assertFalse(halo.peeking)
        val handle = halo.rect(AudioHalo.Part.OPEN)!!
        assertEquals(84 * d, handle.width(), 0.5f)
        assertEquals(44 * d, handle.height(), 0.5f)
        tap(handle.left - 1, handle.centerY())
        assertEquals(1, dash.downs)
        tap(handle)
        assertTrue(halo.isOpen)
        halo.back()
        halo.update(playing.copy(playing = false))
        halo.update(playing)
        assertTrue(halo.peeking)
        halo.update(playing.copy(key = "2", title = "Low Tide", controls = emptySet()))
        assertTrue(halo.peeking)
        assertNull(halo.rect(AudioHalo.Part.PLAY))
    }

    @Test fun reducedMotionSkipsTheTransitionAndTheHandleKeepsTheCover() {
        val surface = halo.getChildAt(0)
        assertEquals(1f, surface.alpha, 0f)
        assertEquals(0f, surface.translationY, 0f)
        halo.cover = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        halo.motion = { true }
        clock += AudioHalo.PEEK_MS
        halo.refresh()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertNotNull(halo.cover)
        assertEquals(44 * d, halo.rect(AudioHalo.Part.OPEN)!!.height(), 0.5f)
        assertEquals(1f, surface.alpha, 0.01f)
        assertEquals(0f, surface.translationY, 0.01f)
    }

    private class Volume : AudioHalo.Volume {
        override var level = 0f
        override var muted = false
        override fun set(level: Float) { this.level = level }
        override fun mute(on: Boolean) { muted = on }
    }

    @Test fun theCardTracksExternalVolumeEvenWhenTheTimelineIsStill() {
        val vol = Volume()
        halo.volume = vol
        open()
        val panel = halo.getChildAt(0) as AudioPanel
        for (state in listOf(playing.copy(playing = false), playing.copy(live = true), playing.copy(durationMs = 0))) {
            halo.update(state)
            vol.level += 0.2f
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            assertEquals(vol.level, panel.volumeLevel, 0f)
        }
    }

    @Test fun muteAtZeroStillChangesTheButtonAndTheSliderStaysAtZero() {
        val vol = Volume()
        halo.volume = vol
        halo.update(playing.copy(playing = false))
        open()
        val panel = halo.getChildAt(0) as AudioPanel
        assertFalse(panel.muted)
        vol.muted = true
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertTrue(panel.muted)
        assertEquals(0f, panel.volumeLevel, 0f)
        assertTrue("Unmute" in nodes())
    }

    @Config(sdk = [34])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun cancellingAPausedScrubRestoresTheDrawnTimeWithoutSeeking() {
        halo.update(playing.copy(playing = false))
        open()
        val rail = halo.rect(AudioHalo.Part.RAIL)!!
        val x = rail.centerX()
        val y = rail.centerY()
        val panel = halo.getChildAt(0)
        fun picture() = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888).also { panel.draw(Canvas(it)) }
        val before = picture()
        for (cancel in listOf(MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN)) {
            halo.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, 0))
            assertFalse(before.sameAs(picture()))
            halo.onTouchEvent(ev(cancel, x, y, 10))
            assertTrue(before.sameAs(picture()))
            halo.onTouchEvent(ev(MotionEvent.ACTION_UP, x, y, 20))
            assertTrue(src.seeks.isEmpty())
        }
    }

    @Config(sdk = [34])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun pausedSeeksRedrawTheTimelineImmediatelyForTouchAndTalkBack() {
        var position = 30_000L
        var reads = 0
        halo.controls = object : AudioHalo.Controls {
            override fun positionMs(): Long { reads++; return position }
            override fun seekBy(deltaMs: Long) { position += deltaMs }
            // Simulate a player that snaps to a seek point rather than the exact finger position.
            override fun seekTo(ms: Long) { position = ms.coerceAtMost(30_000L) }
        }
        halo.update(playing.copy(playing = false))
        open()
        val panel = halo.getChildAt(0) as ViewGroup
        val timeline = panel.getChildAt(0)
        fun picture() = Bitmap.createBitmap(timeline.width, timeline.height, Bitmap.Config.ARGB_8888).also {
            timeline.draw(Canvas(it))
        }
        fun touch(part: AudioHalo.Part) {
            val hit = halo.rect(part)!!
            down(hit.centerX(), hit.centerY())
            root.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, hit.centerX(), hit.centerY(), 30))
        }
        val atThirty = picture()
        touch(AudioHalo.Part.FORWARD)
        val atForty = picture()
        assertFalse("skip ahead moves the paused timeline", atThirty.sameAs(atForty))
        touch(AudioHalo.Part.BACK)
        assertTrue(atThirty.sameAs(picture()))
        touch(AudioHalo.Part.RAIL)
        assertTrue("draw the player's seek point", atThirty.sameAs(picture()))

        val nodes = halo.accessibilityNodeProvider!!
        val rail = AudioHalo.Part.RAIL.ordinal
        assertTrue(nodes.performAction(rail, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertTrue(atForty.sameAs(picture()))
        val args = android.os.Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 30f) }
        assertTrue(nodes.performAction(rail, android.R.id.accessibilityActionSetProgress, args))
        assertTrue(atThirty.sameAs(picture()))
        val before = reads
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals("a paused timeline does not poll", before, reads)
    }

    @Test fun skipOnlyButtonsVolumeAndGermanHintStaySeparateAtLargeType() {
        Language.setProfile("de")
        try {
            val config = android.content.res.Configuration(activity.resources.configuration).apply { fontScale = 1.6f }
            root.removeView(halo)
            halo = AudioHalo(activity.createConfigurationContext(config), "music").apply {
                motion = { false }
                volume = Volume()
            }
            root.addView(halo, FrameLayout.LayoutParams(-1, -1))
            halo.update(playing.copy(controls = setOf(AudioHalo.Control.PREVIOUS_NEXT, AudioHalo.Control.CLOSE),
                controlledFrom = "Music Assistant"))
            layout()
            open()
            for (width in listOf(480, 260)) {
                w = (width * d).toInt()
                layout()
                val panel = halo.getChildAt(0) as AudioPanel
                val boxes = listOf(AudioHalo.Part.PREVIOUS, AudioHalo.Part.NEXT, AudioHalo.Part.MUTE,
                    AudioHalo.Part.VOLUME, AudioHalo.Part.CLOSE).map { halo.parts.getValue(it) } + panel.guidanceBounds
                assertTrue(panel.guidance.isNotBlank())
                for ((i, box) in boxes.withIndex()) {
                    assertTrue("inside the card at $width dp: $box", halo.parts.getValue(AudioHalo.Part.SHEET).contains(box))
                    for (other in boxes.drop(i + 1)) assertFalse("$box and $other at $width dp", RectF.intersects(box, other))
                }
                assertEquals("layout at $width dp", width == 260, boxes[2].top > boxes[0].top)
            }
        } finally {
            Language.reset()
        }
    }

    @Test fun theHandleDoesNoWorkAtRest() {
        halo.volume = Volume()
        clock += AudioHalo.PEEK_MS
        halo.refresh()
        layout()
        var reads = 0
        halo.now = { reads++; clock }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        assertEquals(0, reads)
    }

    @Test fun swipingEitherSurfaceDownHidesWithoutStoppingPlayback() {
        pull(-25f, 100)
        assertEquals(1, src.hidden)
        assertEquals(0, src.closed)
        halo.update(playing)
        assertFalse(halo.peeking)
        halo.update(playing.copy(key = "2"))
        clock += AudioHalo.PEEK_MS
        halo.refresh()
        pull(-25f, 100)
        assertEquals(2, src.hidden)
        assertEquals(0, src.closed)
    }

    @Test fun aPressThatStartsWhileClosingDoesNothingOnTheNextTrack() {
        open()
        val play = halo.rect(AudioHalo.Part.PLAY)!!
        halo.motion = { true }
        halo.back()
        root.draw(Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)))
        assertNull(halo.accessibilityNodeProvider)
        assertNull(halo.rect(AudioHalo.Part.PLAY))
        down(play.centerX(), play.centerY())
        halo.update(playing.copy(key = "new"))
        root.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, play.centerX(), play.centerY(), 100))
        assertEquals(0, src.played)
        assertEquals(0, dash.downs)
        assertFalse(halo.isOpen)
        assertTrue(halo.peeking)
    }

    @Test fun aPressOnOneTrackCannotPauseAnother() {
        val play = halo.rect(AudioHalo.Part.PLAY)!!
        down(play.centerX(), play.centerY())
        halo.update(playing.copy(key = "2"))
        root.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, play.centerX(), play.centerY(), 40))
        assertEquals(0, src.played)
    }

    @Test fun aSecondTapOnCloseNeverReachesTheDashboard() {
        open()
        val close = halo.rect(AudioHalo.Part.CLOSE)!!
        tap(close)
        halo.update(null)
        tap(close)
        assertEquals(0, dash.downs)
        assertEquals(1, src.closed)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        tap(close)
        assertEquals(1, dash.downs)
    }

    @Test fun dismissLabelDoesNotPromiseToWaitForAnotherTrack() {
        fun label() = halo.accessibilityNodeProvider!!.createAccessibilityNodeInfo(AudioHalo.Part.OPEN.ordinal)!!
            .actionList.single { it.id == AccessibilityNodeInfo.ACTION_DISMISS }.label.toString()
        assertEquals("Hide for now", label())
        Language.setProfile("de")
        try {
            assertEquals("Vorerst ausblenden", label())
        } finally {
            Language.reset()
        }
    }

    @Test fun talkBackCanHideThePillOrHandleWithoutStoppingPlayback() {
        repeat(2) { i ->
            halo.update(playing.copy(key = "track$i"))
            if (i == 1) { clock += AudioHalo.PEEK_MS; halo.refresh() }
            val (id, open) = nodes().entries.first { it.key.contains(playing.title) }.value
            assertTrue(open.isDismissable)
            assertTrue(halo.accessibilityNodeProvider!!.performAction(id, AccessibilityNodeInfo.ACTION_DISMISS, null))
            assertNull(halo.accessibilityNodeProvider)
        }
        assertEquals(2, src.hidden)
        assertEquals(0, src.closed)
    }

    @Test fun theMirrorHasNoTabAndItsPeekStaysWhilePaused() {
        halo.input = Input.NONE
        layout()
        assertNull(halo.accessibilityNodeProvider)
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

    private fun open() { tap(halo.tabCenterX(), tabY); assertTrue(halo.isOpen) }

    /** The open sheet's TalkBack nodes, by what they say. */
    private fun nodes(): Map<String, Pair<Int, AccessibilityNodeInfo>> {
        val p = halo.accessibilityNodeProvider ?: return emptyMap()
        return AudioHalo.Part.values().indices.mapNotNull { id -> p.createAccessibilityNodeInfo(id)?.let { it.contentDescription.toString() to (id to it) } }.toMap()
    }

    @Test fun talkBackReachesTheSheetsControls() {
        assertTrue("Pause" in nodes())
        val vol = object : AudioHalo.Volume {
            override var level = 0.5f
            override var muted = false
            override fun set(level: Float) { this.level = level }
            override fun mute(on: Boolean) { muted = on }
        }
        halo.volume = vol
        open()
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
        assertTrue(nodes().keys.single().contains(playing.title))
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

    @Test fun theCompactSheetsTimelineRunsUnderTheText() {
        w = (400 * d).toInt()
        layout()
        open()
        val sheet = halo.rect(AudioHalo.Part.SHEET)!!
        val rail = halo.rect(AudioHalo.Part.RAIL)!!
        val play = halo.rect(AudioHalo.Part.PLAY)!!
        assertTrue("under the 56 dp cover (and the text beside it): ${rail.top - sheet.top}", rail.top >= sheet.top + 58 * d)
        assertTrue("the buttons under it", play.top >= rail.bottom)
        assertTrue("inside the sheet", play.bottom <= sheet.bottom)
    }

    @Test fun thePageHearsWhereTheActualControlsAre() {
        val heard = ArrayList<Rect?>()
        lights.onCover = { heard += it }
        clock += AudioHalo.PEEK_MS
        halo.refresh()
        assertEquals((84 * d).toInt(), heard.last()!!.width())
        lights.dockBounds = RectF(40 * d, h - 70 * d, w - 40 * d, h - 18 * d)
        layout()
        assertTrue(heard.last()!!.bottom < heard.first()!!.bottom)
        halo.update(null)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertNull(heard.last())
        halo.input = Input.NONE
        val before = heard.size
        halo.update(playing)
        layout()
        assertEquals(before, heard.size)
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

    @Test fun aQuietCardAndTheTimerDockCanShareTheScreenWithMusic() {
        val layer = FrameLayout(activity)
        val note = View(activity)
        layer.addView(note, FrameLayout.LayoutParams((360 * d).toInt(), (156 * d).toInt(), android.view.Gravity.END))
        root.addView(layer, FrameLayout.LayoutParams(-1, -1))
        lights.quietLayer = layer
        lights.dockBounds = RectF(20f, 20f, 100f, 90f)
        layout()
        root.viewTreeObserver.dispatchOnGlobalLayout()
        assertTrue(halo.peeking)
        open()
        note.layoutParams = FrameLayout.LayoutParams(w, (h - 100 * d).toInt())
        layout()
        root.viewTreeObserver.dispatchOnGlobalLayout()
        assertFalse(halo.isOpen)
        assertNotNull(halo.rect(AudioHalo.Part.OPEN))
        note.layoutParams = FrameLayout.LayoutParams(w, h)
        layout()
        root.viewTreeObserver.dispatchOnGlobalLayout()
        assertNull(halo.rect(AudioHalo.Part.OPEN))
        layer.visibility = View.GONE
        root.viewTreeObserver.dispatchOnGlobalLayout()
        assertNotNull(halo.rect(AudioHalo.Part.OPEN))
    }

    @Test fun inkAndSecondaryTextReadOnCustomGlass() {
        for (gray in 0..255) {
            val ground = android.graphics.Color.rgb(gray, gray, gray)
            val look = dev.glassworks.ui.OverlayLook(Themes.Palette(ground, ground, ground))
            assertTrue(Themes.contrast(look.glassInk, look.glass) >= 4.5)
            assertTrue(Themes.contrast(look.glassMu, look.glass) >= 4.5)
            assertTrue(Themes.contrast(look.glassInk, Themes.mix(look.glass, look.glassInk, 0.12f)) >= 4.5)
        }
    }
}
