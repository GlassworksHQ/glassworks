package dev.glassworks.speaker

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.frame.Input
import dev.glassworks.testing.EndsScreens
import dev.glassworks.testing.FreshFrames
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.halo.AudioHalo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import dev.glassworks.ui.LightInPlace

/** The real music halo layer: it shows only when asked, lets the dashboard have every touch around its tab, and closes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MusicOverlayTest {
    @get:Rule val light = LightInPlace()
    @get:Rule val screens = EndsScreens()
    @get:Rule val frames = FreshFrames()

    private var now = MusicNow(MusicNow.Source.SENDSPIN, playing = true, title = "Harbour Lights", artist = "The Example Trio",
        positionMs = 30_000, durationMs = 200_000, atMs = 0)
    private var clock = 1_000L
    private var on = true
    private val sent = ArrayList<Pair<MusicNow.Source, MusicNow.Command>>()
    private val all = setOf(MusicNow.Command.PLAY, MusicNow.Command.PAUSE, MusicNow.Command.PREVIOUS, MusicNow.Command.NEXT)

    /** Music Assistant's volume for the player, and the panel's: what the slider moves. */
    private val ma = object : MusicHub.SourceVolume {
        override var level = 35
        override var muted = false
        override fun set(level: Int) { this.level = level }
        override fun mute(on: Boolean) { muted = on }
    }
    private val panel = object : dev.glassworks.ui.halo.AudioHalo.Volume {
        override var level = 0.6f
        override var muted = false
        override fun set(level: Float) { this.level = level }
        override fun mute(on: Boolean) { muted = on }
    }

    private fun overlay(input: Input = Input.TOUCH): MusicOverlay {
        val hub = MusicHub()
        hub.attach { now }
        hub.command = { s, c -> sent += s to c }
        hub.volume = { s -> if (s == MusicNow.Source.SENDSPIN) ma else null }
        val o = Mockup.show(MusicOverlay(Mockup.activity(), hub))
        o.panelVolume = panel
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

    private fun tabY(o: View) = o.height - 36 * o.resources.displayMetrics.density

    private fun down(v: View, x: Float, y: Float): Boolean {
        val t = SystemClock.uptimeMillis()
        return v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    }

    private fun tap(v: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test fun whileMusicAssistantPlaysTheSliderIsItsVolume() {
        val v = overlay().halo.volume!!
        assertEquals("it shows what Music Assistant shows", 0.35f, v.level, 0.001f)
        v.set(0.5f)
        assertEquals(50, ma.level)
        v.mute(true)
        assertTrue(ma.muted)
        assertEquals("the panel's volume stays", 0.6f, panel.level, 0.001f)
        assertFalse(panel.muted)
    }

    @Test fun withAirPlayTheSliderIsThePanelsVolume() {
        now = now.copy(source = MusicNow.Source.AIRPLAY)
        val v = overlay().halo.volume!!
        assertEquals(0.6f, v.level, 0.001f)
        v.set(0.25f)
        assertEquals(0.25f, panel.level, 0.001f)
        assertEquals("Music Assistant's stays", 35, ma.level)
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

    private fun openSheet(o: MusicOverlay) {
        tap(o, o.halo.tabCenterX(), tabY(o))
        draw(o)
        assertTrue(o.halo.isOpen)
    }

    private fun press(o: MusicOverlay, part: AudioHalo.Part) {
        val r = o.halo.rect(part)!!
        tap(o, r.centerX(), r.centerY())
        draw(o)
    }

    @Test fun theSheetHasCloseAndNoButtonsTheSourcesCantCarryOut() {
        val o = overlay()
        openSheet(o)
        assertNull("no Play/Pause: the server gave no controller role", o.halo.rect(AudioHalo.Part.PLAY))
        assertNull(o.halo.rect(AudioHalo.Part.NEXT))
        now = now.copy(source = MusicNow.Source.AIRPLAY)
        o.refresh(); draw(o)
        assertNull("AirPlay: none either, until its remote answers", o.halo.rect(AudioHalo.Part.PLAY))
    }

    @Test fun musicAssistantsTransportGoesToItsGroup() {
        now = now.copy(commands = all)
        val o = overlay()
        openSheet(o)
        press(o, AudioHalo.Part.NEXT)
        press(o, AudioHalo.Part.PREVIOUS)
        press(o, AudioHalo.Part.PLAY)
        assertEquals(listOf(MusicNow.Command.NEXT, MusicNow.Command.PREVIOUS, MusicNow.Command.PAUSE), sent.map { it.second })
        assertTrue(sent.all { it.first == MusicNow.Source.SENDSPIN })
        // Music Assistant paused: the sheet stays up with Play while someone might press it, then lingers as before.
        now = now.copy(playing = false)
        clock += 1_000; o.refresh(); draw(o)
        clock += MusicCard.LINGER_MS * 2; o.refresh(); draw(o)
        assertEquals("still up while the sheet is open", View.VISIBLE, o.visibility)
        press(o, AudioHalo.Part.PLAY)
        assertEquals(MusicNow.Command.PLAY, sent.last().second)
    }

    @Test fun talkBackReachesMusicAssistantsTransport() {
        now = now.copy(commands = all)
        val o = overlay()
        openSheet(o)
        val p = o.halo.accessibilityNodeProvider!!
        val nodes = AudioHalo.Part.values().indices.mapNotNull { id -> p.createAccessibilityNodeInfo(id)?.let { it.contentDescription.toString() to id } }.toMap()
        assertTrue(nodes.keys.containsAll(listOf("Previous track", "Pause", "Next track")))
        p.performAction(nodes.getValue("Next track"), android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null)
        p.performAction(nodes.getValue("Pause"), android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals(listOf(MusicNow.Command.NEXT, MusicNow.Command.PAUSE), sent.map { it.second })
    }

    @Test fun anAirPlaySenderWhoseRemoteAnswersCanBePausedAndSkipped() {
        now = now.copy(source = MusicNow.Source.AIRPLAY, commands = all)
        val o = overlay()
        openSheet(o)
        press(o, AudioHalo.Part.PLAY)
        press(o, AudioHalo.Part.NEXT)
        assertEquals(listOf(MusicNow.Source.AIRPLAY to MusicNow.Command.PAUSE, MusicNow.Source.AIRPLAY to MusicNow.Command.NEXT), sent)
        // The remote stopped answering: the buttons go, and the sheet says where to pause and skip.
        now = now.copy(commands = emptySet())
        o.refresh(); draw(o)
        assertNull(o.halo.rect(AudioHalo.Part.PLAY))
    }

    @Test fun onlyWhatTheGroupAcceptsIsDrawn() {
        now = now.copy(commands = setOf(MusicNow.Command.PLAY, MusicNow.Command.PAUSE))
        val o = overlay()
        openSheet(o)
        assertTrue(o.halo.rect(AudioHalo.Part.PLAY) != null)
        assertNull("no skipping without both", o.halo.rect(AudioHalo.Part.NEXT))
        now = now.copy(commands = setOf(MusicNow.Command.NEXT, MusicNow.Command.PREVIOUS, MusicNow.Command.PAUSE))
        o.refresh(); draw(o)
        assertNull("no Play/Pause that could only pause", o.halo.rect(AudioHalo.Part.PLAY))
        assertTrue(o.halo.rect(AudioHalo.Part.NEXT) != null)
    }

    @Test fun closeHidesItUntilTheNextTrack() {
        val o = overlay()
        tap(o, o.halo.tabCenterX(), tabY(o))
        draw(o)
        val close = o.halo.rect(AudioHalo.Part.CLOSE)!!
        tap(o, close.centerX(), close.centerY())
        tap(o, close.centerX(), close.centerY())
        Mockup.idle()
        assertEquals(View.GONE, o.visibility)
        clock += 1_000
        o.refresh()
        assertEquals("the same track: still closed", View.GONE, o.visibility)
        now = now.copy(title = "Low Tide")
        o.refresh()
        assertEquals(View.VISIBLE, o.visibility)
    }

    private fun advance(ms: Long) {
        clock += ms
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private fun coverOpenPausedCard(): MusicOverlay {
        val o = overlay()
        openSheet(o)
        now = now.copy(playing = false)
        o.refresh()
        o.covered(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(o.halo.isOpen)
        assertEquals(View.GONE, o.visibility)
        return o
    }

    @Test fun aLongVideoOutlastsThePausedCardItClosed() {
        val o = coverOpenPausedCard()
        advance(7_000)
        o.covered(false)
        assertEquals(View.GONE, o.visibility)
    }

    @Test fun aShortVideoUsesUpPartOfThePausedCardsLinger() {
        val o = coverOpenPausedCard()
        advance(2_000)
        o.covered(false)
        advance(3_999)
        assertEquals(View.VISIBLE, o.visibility)
        advance(1)
        assertEquals(View.GONE, o.visibility)
    }

    @Test fun stoppedMusicLeavesTheMirrorAfterSixSeconds() {
        val o = overlay(Input.NONE)
        now = now.copy(playing = false)
        o.refresh()
        advance(5_999)
        assertTrue(o.halo.peeking)
        assertNull(o.halo.accessibilityNodeProvider)
        advance(1)
        assertEquals(View.GONE, o.visibility)
    }

    @Test fun reattachingResumesOnlyTheRemainingLingerAndReadsTheCurrentTrack() {
        val o = overlay()
        val parent = o.parent as ViewGroup
        now = now.copy(playing = false)
        o.refresh()
        parent.removeView(o)
        advance(4_000)
        parent.addView(o)
        assertEquals(View.VISIBLE, o.visibility)
        advance(2_000)
        assertEquals(View.GONE, o.visibility)
        parent.removeView(o)
        now = now.copy(playing = true, title = "Low Tide")
        parent.addView(o)
        Mockup.layout(o)
        assertTrue(o.halo.contentDescription.toString().contains("Low Tide"))
    }

    @Test fun mountingAnAlreadyUpdatedLayerKeepsTheOriginalPeekDeadline() {
        val hub = MusicHub().apply { attach { now } }
        val o = MusicOverlay(Mockup.activity(), hub).apply {
            enabled = { true }
            halo.motion = { false }
            halo.now = { this@MusicOverlayTest.clock }
        }
        o.refresh()
        clock += 1_000
        Mockup.show(o)
        Mockup.layout(o)
        assertTrue(o.halo.peeking)
        assertTrue(o.halo.contentDescription.toString().contains("Harbour Lights"))
        advance(AudioHalo.PEEK_MS - 1_000)
        assertFalse(o.halo.peeking)
        assertNull(o.halo.contentDescription)
    }

    @Test fun theNextSongOnTheSameAlbumKeepsTheCoverThroughTheTrackChange() {
        val o = overlay()
        val cover = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        var fetches = 0
        o.fetch = { _, done -> fetches++; done(cover) }
        now = now.copy(album = "Night Swims", cover = Cover.Link("https://example.com/album.jpg"))
        o.refresh()
        advance(AudioHalo.PEEK_MS)
        assertEquals(cover, o.halo.cover)
        now = now.copy(title = "Low Tide")
        o.refresh()
        assertTrue(o.halo.peeking)
        assertTrue(o.halo.contentDescription.toString().contains("Low Tide"))
        assertEquals(cover, o.halo.cover)
        assertEquals(1, fetches)
    }

    @Test fun openingTheSameTrackReusesItsCoverAndChangingOrHidingItReleasesIt() {
        val o = overlay()
        var fetches = 0
        val cover = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        o.fetch = { _, done -> fetches++; done(cover) }
        now = now.copy(cover = Cover.Link("https://example.com/cover.jpg"))
        o.refresh()
        advance(AudioHalo.PEEK_MS)
        assertEquals(cover, o.halo.cover)
        repeat(2) {
            openSheet(o)
            assertEquals(cover, o.halo.cover)
            o.back()
        }
        assertEquals(1, fetches)
        now = now.copy(title = "Low Tide", cover = null)
        o.refresh()
        assertNull(o.halo.cover)
        now = now.copy(cover = Cover.Link("https://example.com/next.jpg"))
        o.refresh()
        advance(1)
        assertEquals(2, fetches)
        assertEquals(cover, o.halo.cover)
        o.covered(true)
        assertNull(o.halo.cover)
    }

    @Test fun talkBackDismissWaitsForANewStartEvenWithTheSameTitle() {
        val o = overlay()
        val nodes = o.halo.accessibilityNodeProvider!!
        assertTrue(nodes.performAction(AudioHalo.Part.OPEN.ordinal, android.view.accessibility.AccessibilityNodeInfo.ACTION_DISMISS, null))
        o.refresh()
        assertEquals(View.GONE, o.visibility)
        now = now.copy(playing = false)
        o.refresh()
        now = now.copy(playing = true)
        o.refresh()
        assertTrue(o.halo.peeking)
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
        now = now.copy(commands = all)
        val o = overlay(Input.NONE)
        assertEquals(View.VISIBLE, o.visibility)
        assertFalse(down(o, o.width / 2f, o.height - 10f))
        assertTrue(o.halo.peeking)
        o.halo.draw(Canvas(Bitmap.createBitmap(o.width, o.height, Bitmap.Config.ARGB_8888)))
        assertNull("no sheet, so no buttons", o.halo.rect(AudioHalo.Part.PLAY))
    }
}
