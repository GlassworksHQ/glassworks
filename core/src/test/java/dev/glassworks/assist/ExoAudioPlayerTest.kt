/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import dev.glassworks.OpenDecoders
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * #3445: an ExoPlayer starts a playback thread of its own. A test that built a device and ended while that thread was
 * starting failed in Robolectric's clean-up, so a player that never plays anything builds none.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExoAudioPlayerTest {
    private val player = ExoAudioPlayer(RuntimeEnvironment.getApplication(), "test", C.USAGE_MEDIA)

    @Test fun aPlayerThatNeverPlaysBuildsNoExoPlayer() {
        player.setVolume(0.5f)
        player.pause()
        player.resume()
        player.stop()
        player.releaseAndWait()
        assertFalse(player.built)
    }

    @Test fun warmUpBuildsIt() {
        player.warmUp()
        player.releaseAndWait()
        assertTrue(player.built)
    }

    @Test fun playingMediaDoesNotLogItsAddress() {
        val output = ByteArrayOutputStream()
        val previous = System.out
        try {
            System.setOut(PrintStream(output))
            player.play(listOf("file:///private-announcement.mp3?example=private-value")) {
                throw IllegalStateException("private-message", IllegalArgumentException("private-cause"))
            }
            player.releaseAndWait()
        } finally {
            System.setOut(previous)
        }
        assertTrue(player.built)
        val log = output.toString()
        assertTrue(log.contains("IllegalStateException"))
        assertTrue(log.contains("ExoAudioPlayerTest"))
        assertFalse(log.contains("private-"))
    }

    @Test fun nothingQueuedBehindTheReleaseBuildsIt() {
        val go = CountDownLatch(1)
        // Holds the player's thread, so all of these are queued before the release runs.
        player.play(emptyList()) { go.await(10, TimeUnit.SECONDS) }
        var played: Boolean? = null
        player.releaseAndWait {
            player.warmUp()
            player.play(listOf("file:///none")) { played = it }
            player.enqueue("file:///none")
            go.countDown()
        }
        assertFalse(player.built)
        assertEquals(false, played)
    }

    @Test fun pauseAndStopWorkWhileStreamIsConnecting() {
        player.warmUp()
        val handler = ReflectionHelpers.getField<Handler>(player, "handler")
        val exoOnce = ReflectionHelpers.getField<Lazy<androidx.media3.exoplayer.ExoPlayer>>(player, "playerOnce")
        try {
            // Queue play + pause on the player thread so pause lands while ExoPlayer is STATE_BUFFERING.
            val pausedChecked = CountDownLatch(1)
            var playWhenReadyAfterPause = true
            var stateAfterPause = -1
            player.play(listOf("http://192.0.2.1:1/stream.mp3")) { }
            assertTrue("active immediately while connecting", player.isActive)
            player.pause()
            handler.post {
                val exo = exoOnce.value
                playWhenReadyAfterPause = exo.playWhenReady
                stateAfterPause = exo.playbackState
                pausedChecked.countDown()
            }
            assertTrue(pausedChecked.await(10, TimeUnit.SECONDS))
            assertFalse("pause cleared playWhenReady while buffering (state=$stateAfterPause)", playWhenReadyAfterPause)
            assertTrue("player reports paused", player.isPaused)
            assertFalse("no longer active while paused", player.isActive)

            // Now start another connecting stream and stop it before playback starts.
            val stoppedChecked = CountDownLatch(1)
            var playWhenReadyAfterStop = true
            var itemsAfterStop = -1
            var doneResult: Boolean? = null
            player.play(listOf("http://192.0.2.1:1/stream2.mp3")) { doneResult = it }
            assertTrue(player.isActive)
            player.stop()
            handler.post {
                val exo = exoOnce.value
                playWhenReadyAfterStop = exo.playWhenReady
                itemsAfterStop = exo.mediaItemCount
                stoppedChecked.countDown()
            }
            assertTrue(stoppedChecked.await(10, TimeUnit.SECONDS))
            assertFalse(playWhenReadyAfterStop)
            assertEquals(0, itemsAfterStop)
            assertEquals(false, doneResult)
            assertFalse(player.isActive)
            assertFalse(player.isPlaying)
            assertFalse(player.isPaused)
        } finally {
            player.releaseAndWait()
        }
    }

    @After fun forget() = OpenDecoders.forgetForTests()

    /** Before the app ends itself ([OpenDecoders]): on the list only while something is loaded, and it answers. */
    @Test fun itLetsItsDecoderGoWhenTheAppEnds() {
        player.warmUp()
        val handler = ReflectionHelpers.getField<Handler>(player, "handler")
        try {
            for (round in 1..2) {
                // Its thread stops right after the load, before the player can find out that there is nothing to play.
                val idle = CountDownLatch(1); val loaded = CountDownLatch(1); val go = CountDownLatch(1)
                handler.post { idle.countDown() }
                assertTrue(idle.await(10, TimeUnit.SECONDS))
                if (round == 1) assertFalse("an idle player holds none", OpenDecoders.any)
                player.play(listOf("file:///none")) { }
                handler.post { loaded.countDown(); go.await(10, TimeUnit.SECONDS) }
                assertTrue(loaded.await(10, TimeUnit.SECONDS))
                assertTrue("a loaded one does, also after it was asked to go once (round $round)", OpenDecoders.any)
                var ended = false
                OpenDecoders.releaseThen { ended = true }
                assertFalse("it waits for the player", ended)
                go.countDown()
                // The clock stands still, so this is the player's answer, not the limit.
                repeat(2_000) { if (!ended) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) } }
                assertTrue("the player said its decoders are free", ended)
                assertFalse(OpenDecoders.any)
            }
        } finally {
            player.releaseAndWait() // its thread too, for the next test
        }
    }

    /** Everything asked before the release, and by [behind] after it, has run once the thread ends. */
    private fun ExoAudioPlayer.releaseAndWait(behind: () -> Unit = {}) {
        val thread = Thread.getAllStackTraces().keys.single { it.name == "exo-test" }
        release()
        behind()
        thread.join(10_000)
        assertFalse(thread.isAlive)
    }
}
