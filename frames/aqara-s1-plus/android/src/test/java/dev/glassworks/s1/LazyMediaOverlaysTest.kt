/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import dev.glassworks.TimerOverlay
import dev.glassworks.edge.EdgeLights
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.setup.ThreadJoinOverlay
import dev.glassworks.speaker.MusicNow
import dev.glassworks.speaker.MusicOverlay
import dev.glassworks.speaker.SendspinPrefs
import dev.glassworks.testing.FreshFrames
import dev.glassworks.ui.halo.AudioHalo
import dev.glassworks.video.Phase
import dev.glassworks.video.VideoControls
import dev.glassworks.video.VideoItem
import dev.glassworks.video.VideoOverlay
import dev.glassworks.video.VideoPrefs
import dev.glassworks.video.VideoState
import dev.glassworks.video.VideoTexture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Cold-start Part 2: [VideoOverlay] and [MusicOverlay] are built on demand when something actually plays (and for
 * music, when "Show what's playing" is enabled), preserving their exact slot and z-order in [MainActivity]'s root.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class LazyMediaOverlaysTest {
    @get:Rule val frames = FreshFrames()

    private val dash = "http://homeassistant.local:8123/lovelace/0"
    private val item = VideoItem("https://example.com/clip.mp4", "Clip")
    private val playingVideo = VideoState(item, Phase.PLAYING, generation = 1, durationMs = 60_000, videoWidth = 1280, videoHeight = 720)
    private val playingMusic = MusicNow(
        source = MusicNow.Source.SENDSPIN,
        playing = true,
        title = "Track",
        artist = "Artist",
        durationMs = 180_000,
        positionMs = 10_000,
    )

    private fun harness() = GeckoPinHarness(prefs = { it.urlSetting = dash })
    private fun panes(h: GeckoPinHarness): S1Panes = (h.app as KioskApp).glassworks.app as S1Panes
    private fun videoOrNull(h: GeckoPinHarness): VideoOverlay? = h.rootChildren().filterIsInstance<VideoOverlay>().singleOrNull()
    private fun musicOrNull(h: GeckoPinHarness): MusicOverlay? = h.rootChildren().filterIsInstance<MusicOverlay>().singleOrNull()

    private fun assertPill(h: GeckoPinHarness, layer: View, halo: AudioHalo, title: String) {
        h.advance(400) // Allow the activity to lay out its new child and finish the entrance.
        val kids = h.rootChildren()
        val lights = kids.filterIsInstance<EdgeLights>().single()
        val timers = kids.filterIsInstance<TimerOverlay>().single()
        assertTrue(kids.indexOf(layer) in (belowMedia(kids) + 1) until kids.indexOf(lights))
        assertTrue(layer.elevation > lights.elevation && layer.elevation < timers.elevation)
        assertTrue(halo.isShown && halo.peeking)
        val pill = halo.getChildAt(0)
        assertTrue(pill.isShown && pill.alpha > 0f && pill.width > 0 && pill.height > 0)
        val target = requireNotNull(halo.rect(AudioHalo.Part.OPEN))
        assertTrue(!target.isEmpty && target.left >= 0 && target.top >= 0 &&
            target.right <= layer.width && target.bottom <= layer.height)
        assertTrue(halo.contentDescription.toString().contains(title))
    }

    private class FakeControls : VideoControls {
        var closed = 0
        var pausedPicture = 0
        override fun toggle() {}
        override fun pausePicture() { pausedPicture++ }
        override fun seekBy(deltaMs: Long) {}
        override fun seekTo(ms: Long) {}
        override fun setSpeed(speed: Float) {}
        override fun retry() {}
        override fun close() { closed++ }
        override fun positionMs() = 0L
        override fun bufferedMs() = 0L
    }

    /** Where the layer right under the media overlays' slot is: the shards'. An ordinary start has no setup screen there. */
    private fun belowMedia(kids: List<View>): Int {
        assertTrue("no setup screen on an ordinary start", kids.none { it is SetupOverlay })
        return kids.indexOfFirst { it.javaClass.simpleName == "ShardLayer" }.also { assertTrue("the shard layer is there", it >= 0) }
    }

    @Test
    fun aSetupScreenBuiltAfterTheMediaOverlaysStillCoversThem() = harness().use { h ->
        val p = panes(h)
        try {
            p.video.publish(playingVideo)
            h.idle()
            val video = videoOrNull(h)!!
            h.newIntent(Intent().putExtra("show_setup", true).putExtra("setup_step", "wifi"))
            val setup = h.rootChildren().filterIsInstance<SetupOverlay>().single()
            assertTrue("setup is showing", setup.isShowing)
            assertTrue("above the video", setup.elevation > video.elevation)
        } finally {
            p.video.publish(VideoState())
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun coldStartBuildsNeitherVideoNorMusicOverlay() = harness().use { h ->
        assertNull("VideoOverlay not built at cold start", videoOrNull(h))
        assertNull("MusicOverlay not built at cold start", musicOrNull(h))
        h.activity.onBackPressed()
        h.idle()
        assertNull("Back does not build VideoOverlay", videoOrNull(h))
        assertNull("Back does not build MusicOverlay", musicOrNull(h))
    }

    @Suppress("DEPRECATION")
    @Test
    fun videoBuildsOnFirstPlayAtExactSlotAndHandlesBack() = harness().use { h ->
        val p = panes(h)
        val controls = FakeControls()
        p.video.attach(controls)
        try {
            assertNull(videoOrNull(h))
            p.video.publish(playingVideo)
            h.idle()

            val video = videoOrNull(h)
            assertNotNull("VideoOverlay built when video plays", video)
            assertEquals(View.VISIBLE, video!!.visibility)
            val kids = h.rootChildren()
            val belowIdx = belowMedia(kids)
            val videoIdx = kids.indexOf(video)
            val lightsIdx = kids.indexOfFirst { it is EdgeLights }
            assertTrue("VideoOverlay sits between the page's layers and EdgeLights", videoIdx in (belowIdx + 1) until lightsIdx)
            val timers = kids.filterIsInstance<TimerOverlay>().single()
            val threadJoin = kids.filterIsInstance<ThreadJoinOverlay>().single()
            assertTrue("VideoOverlay sits below TimerOverlay by elevation", video.elevation < timers.elevation)
            assertTrue("VideoOverlay sits below ThreadJoinOverlay by elevation", video.elevation < threadJoin.elevation)

            h.activity.onBackPressed()
            h.idle()
            assertEquals("Back closes full-screen video", 1, controls.closed)
        } finally {
            p.video.publish(VideoState())
            p.video.detach(controls)
        }
    }

    @Test
    fun firstAudioLinkMountsAVisiblePillInTheVideoSlot() = harness().use { h ->
        val p = panes(h)
        val controls = FakeControls()
        p.video.attach(controls)
        try {
            assertNull(videoOrNull(h))
            val podcast = VideoItem("https://example.com/show.mp3", "Morning show")
            p.video.publish(VideoState(podcast, Phase.PLAYING, generation = 1, durationMs = 60_000, hasVideo = false))
            h.idle()
            val video = requireNotNull(videoOrNull(h))
            assertPill(h, video, video.halo, podcast.title)
            assertNull(musicOrNull(h))
        } finally {
            p.video.publish(VideoState())
            p.video.detach(controls)
        }
    }

    @Test
    fun firstSongMountsOnceWithOneAnnouncementAndOnePeek() = harness().use { h ->
        val p = panes(h)
        val prefs = SendspinPrefs(PanePrefs(h.app).paneFile("sendspin"))
        prefs.card = true
        val src = { playingMusic }
        val root = h.rootChildren().first().parent as ViewGroup
        val manager = h.activity.getSystemService(AccessibilityManager::class.java)
        val enabled = manager.isEnabled
        val delegate = root.accessibilityDelegate
        val heard = mutableListOf<String>()
        try {
            shadowOf(manager).setEnabled(true)
            root.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean {
                    if (child is MusicOverlay && event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                        event.contentDescription?.let { heard += it.toString() }
                    }
                    return true
                }
            }
            assertNull(musicOrNull(h))
            val start = SystemClock.uptimeMillis()
            p.music.attach(src)
            h.idle()
            val music = requireNotNull(musicOrNull(h))
            assertPill(h, music, music.halo, "Track")
            h.advance(1_000)
            p.music.changed()
            h.idle()
            h.advance(start + AudioHalo.PEEK_MS - SystemClock.uptimeMillis() - 300)
            assertTrue(music.halo.peeking)
            assertEquals(listOf("Track. Artist"), heard)
            h.advance(350)
            assertTrue("the original deadline leaves just the handle", !music.halo.peeking)
            assertNotNull(music.halo.rect(AudioHalo.Part.OPEN))
            assertNull(music.halo.contentDescription)
        } finally {
            root.accessibilityDelegate = delegate
            shadowOf(manager).setEnabled(enabled)
            p.music.detach(src)
            prefs.card = false
        }
    }

    @Test
    fun musicStaysUnbuiltWhenCardIsOffAndBuildsWhenEnabled() = harness().use { h ->
        val p = panes(h)
        val sendspinPrefs = SendspinPrefs(PanePrefs(h.app).paneFile("sendspin"))
        sendspinPrefs.card = false
        val src = { playingMusic }
        p.music.attach(src)
        try {
            h.idle()
            assertNull("MusicOverlay stays unbuilt while 'Show what's playing' is off", musicOrNull(h))

            sendspinPrefs.card = true
            p.music.changed()
            h.idle()

            val music = musicOrNull(h)
            assertNotNull("MusicOverlay built once card is enabled while playing", music)
            assertPill(h, music!!, music.halo, "Track")
        } finally {
            p.music.detach(src)
            sendspinPrefs.card = false
        }
    }

    @Test
    fun screenChangedBuildsMusicOverlayWhenCardEnabledWithoutHubEvent() = harness().use { h ->
        val p = panes(h)
        val sendspinPrefs = SendspinPrefs(PanePrefs(h.app).paneFile("sendspin"))
        sendspinPrefs.card = false
        val src = { playingMusic }
        p.music.attach(src)
        try {
            h.idle()
            assertNull("MusicOverlay stays unbuilt while card is off", musicOrNull(h))

            // Toggle the setting without calling p.music.changed() (matches SendspinDefinition KEY_CARD).
            sendspinPrefs.card = true
            h.app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            h.idle()

            val music = musicOrNull(h)
            assertNotNull("Screen change builds MusicOverlay once card is enabled", music)
            assertEquals(View.VISIBLE, music!!.visibility)
        } finally {
            p.music.detach(src)
            sendspinPrefs.card = false
        }
    }

    @Test
    fun musicStaysAvailableUntilAQuietPicturePillOrErrorActuallyCoversIt() = harness().use { h ->
        val p = panes(h)
        val prefs = SendspinPrefs(PanePrefs(h.app).paneFile("sendspin"))
        prefs.card = true
        val src = { playingMusic }
        val quiet = playingVideo.copy(item = item.copy(controls = false), phase = Phase.LOADING)
        try {
            p.music.attach(src)
            h.idle()
            val music = musicOrNull(h)!!
            music.halo.motion = { true }
            p.video.publish(quiet)
            assertPill(h, music, music.halo, "Track")
            val texture = p.video.surface as VideoTexture
            texture.rendered()
            assertEquals("no fade over the first picture", View.GONE, music.visibility)
            texture.lost()
            assertPill(h, music, music.halo, "Track")
            // Check the same frame, before the activity processes any more UI work.
            videoOrNull(h)!!.update(quiet.copy(phase = Phase.ERROR, error = "No picture"))
            assertEquals("errors keep the usual fade", View.VISIBLE, music.visibility)
            h.advance(AudioHalo.CLOSE_MS)
            assertEquals(View.GONE, music.visibility)
            p.video.publish(quiet.copy(generation = 2))
            h.idle()
            assertEquals(View.VISIBLE, music.visibility)
            p.video.publish(quiet.copy(generation = 2, phase = Phase.PLAYING, hasVideo = false))
            h.advance(AudioHalo.CLOSE_MS)
            assertEquals(View.GONE, music.visibility)
        } finally {
            p.video.publish(VideoState())
            p.music.detach(src)
            prefs.card = false
        }
    }

    @Test
    fun changingShapeRelaysOutAQuietPictureWithoutAPlayerEvent() = harness().use { h ->
        val p = panes(h)
        val prefs = VideoPrefs(PanePrefs(h.app).paneFile("video"))
        val was = prefs.fit
        try {
            prefs.fit = VideoPrefs.FIT
            p.video.publish(playingVideo.copy(item = item.copy(controls = false), videoWidth = 480, videoHeight = 720))
            h.advance(400)
            val texture = p.video.surface as VideoTexture
            texture.rendered()
            val video = videoOrNull(h)!!
            assertTrue(texture.width in 1 until video.width)
            prefs.fit = VideoPrefs.FILL
            h.advance(100)
            assertEquals(video.width, texture.width)
            assertTrue(texture.height > video.height)
        } finally {
            p.video.publish(VideoState())
            prefs.fit = was
        }
    }

    @Test
    fun mountOrderMatchesDeclaredOrderWhicheverPlaysFirst() {
        // Order A: Music plays first, then Video plays -> Music hides while covered, then returns when Video stops.
        harness().use { h ->
            val p = panes(h)
            val sendspinPrefs = SendspinPrefs(PanePrefs(h.app).paneFile("sendspin"))
            sendspinPrefs.card = true
            val src = { playingMusic }
            try {
                p.music.attach(src)
                h.idle()
                val music = musicOrNull(h)!!
                assertEquals(View.VISIBLE, music.visibility)

                p.video.publish(playingVideo)
                h.idle()
                val video = videoOrNull(h)!!
                assertEquals("Music hides while Video covers it", View.GONE, music.visibility)

                val kids = h.rootChildren()
                assertTrue("Music comes before Video", kids.indexOf(music) < kids.indexOf(video))
                assertTrue("Video comes before EdgeLights", kids.indexOf(video) < kids.indexOfFirst { it is EdgeLights })

                p.video.publish(VideoState(generation = 1))
                h.idle()
                assertEquals("Music shows again once Video is idle", View.VISIBLE, music.visibility)
            } finally {
                p.video.publish(VideoState())
                p.music.detach(src)
                sendspinPrefs.card = false
            }
        }

        // Order B: Music starts behind video, follows playback there and appears once video ends.
        harness().use { h ->
            val p = panes(h)
            val sendspinPrefs = SendspinPrefs(PanePrefs(h.app).paneFile("sendspin"))
            sendspinPrefs.card = true
            val src = { playingMusic }
            try {
                p.video.publish(playingVideo)
                h.idle()
                val video = videoOrNull(h)!!

                p.music.attach(src)
                h.idle()
                val music = requireNotNull(musicOrNull(h))
                assertEquals(View.GONE, music.visibility)
                assertNull(music.halo.rect(AudioHalo.Part.OPEN))

                p.video.publish(VideoState(generation = 1))
                h.idle()
                assertPill(h, music, music.halo, "Track")

                val kids = h.rootChildren()
                val belowIdx = belowMedia(kids)
                val lightsIdx = kids.indexOfFirst { it is EdgeLights }
                assertTrue(
                    "Even when Video mounted first, Music sits before Video and EdgeLights",
                    belowIdx < kids.indexOf(music) && kids.indexOf(music) < kids.indexOf(video) && kids.indexOf(video) < lightsIdx,
                )
            } finally {
                p.video.publish(VideoState())
                p.music.detach(src)
                sendspinPrefs.card = false
            }
        }
    }

    @Test
    fun aPauseBehindVideoCountsFromThePauseEvenBeforeMusicWasEverVisible() = harness().use { h ->
        val p = panes(h)
        val prefs = SendspinPrefs(PanePrefs(h.app).paneFile("sendspin"))
        prefs.card = true
        var song = playingMusic
        val src = { song }
        try {
            p.video.publish(playingVideo)
            h.idle()
            assertNull(musicOrNull(h))
            p.music.attach(src)
            h.idle()
            val music = requireNotNull(musicOrNull(h))
            music.clock = SystemClock::uptimeMillis
            music.halo.motion = { false }
            assertEquals(View.GONE, music.visibility)
            h.advance(400)
            assertNull(music.halo.contentDescription)
            val pauseAt = SystemClock.uptimeMillis()
            song = song.copy(playing = false)
            p.music.changed()
            h.idle()
            h.advance(2_000)
            assertEquals(View.GONE, music.visibility)
            assertNull(music.halo.rect(AudioHalo.Part.OPEN))
            p.video.publish(VideoState(generation = 1))
            h.idle()
            assertPill(h, music, music.halo, "Track")
            fun elapsed() = SystemClock.uptimeMillis() - pauseAt
            h.advance(5_999 - elapsed())
            assertEquals("after ${elapsed()} ms", View.VISIBLE, music.visibility)
            h.advance(6_000 - elapsed())
            assertEquals("after ${elapsed()} ms", View.GONE, music.visibility)
        } finally {
            p.video.publish(VideoState())
            p.music.detach(src)
            prefs.card = false
        }
    }

    @Test
    fun anAlreadyPausedTrackNeverBuildsALayer() = harness().use { h ->
        val p = panes(h)
        val prefs = SendspinPrefs(PanePrefs(h.app).paneFile("sendspin"))
        prefs.card = true
        val src = { playingMusic.copy(playing = false) }
        try {
            p.music.attach(src)
            h.idle()
            assertNull(musicOrNull(h))
            p.video.publish(playingVideo)
            h.idle()
            p.video.publish(VideoState())
            h.idle()
            assertNull(musicOrNull(h))
        } finally {
            p.music.detach(src)
            prefs.card = false
        }
    }

    @Test
    fun alreadyPlayingBeforeCreateBuildsImmediately() {
        // Seed VideoHub before starting the activity (as happens across activity recreation).
        val app = org.robolectric.RuntimeEnvironment.getApplication() as KioskApp
        val p = app.glassworks.app as S1Panes
        p.video.publish(playingVideo)
        try {
            harness().use { h ->
                val video = videoOrNull(h)!!
                assertEquals(View.VISIBLE, video.visibility)
                val kids = h.rootChildren()
                assertTrue(kids.indexOf(video) < kids.indexOfFirst { it is EdgeLights })
            }
        } finally {
            p.video.publish(VideoState())
        }
    }

    @Test
    fun destroyedActivityIgnoresLatePlaybackEvents() {
        var panesRef: S1Panes? = null
        var sendspinPrefs: SendspinPrefs? = null
        val src = { playingMusic }
        harness().use { h ->
            panesRef = panes(h)
            sendspinPrefs = SendspinPrefs(PanePrefs(h.app).paneFile("sendspin")).apply { card = true }
            assertNull(videoOrNull(h))
            assertNull(musicOrNull(h))
        }
        // Activity is now destroyed: late hub events must not throw or build overlays.
        try {
            panesRef!!.video.publish(playingVideo)
            panesRef!!.music.attach(src)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        } finally {
            panesRef!!.video.publish(VideoState())
            panesRef!!.music.detach(src)
            sendspinPrefs!!.card = false
        }
    }
}
