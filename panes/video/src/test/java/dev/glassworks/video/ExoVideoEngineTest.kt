/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import dev.glassworks.OpenDecoders
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** The real player's place on the list of open decoders ([OpenDecoders]). Nothing answers at the address it gets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExoVideoEngineTest {
    private val engine = ExoVideoEngine(RuntimeEnvironment.getApplication(), "test")

    @After fun end() {
        engine.release()
        OpenDecoders.forgetForTests()
    }

    /** The clock stands still, so what comes is the player's answer, not the limit. */
    private fun soon(what: String, yes: () -> Boolean) {
        repeat(2_000) { if (yes()) return; shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        throw AssertionError("$what never came")
    }

    @Test fun aLoadedVideoIsLetGoWhenTheAppEndsAlsoOneThatPlaysAgain() {
        assertFalse("nothing loaded", OpenDecoders.any)
        for (again in listOf({ engine.load("http://127.0.0.1:9/video.mp4", 0, emptyMap(), null) }, { engine.play() })) {
            again()
            assertTrue(OpenDecoders.any)
            var ended = false
            OpenDecoders.releaseThen { ended = true }
            assertFalse("it waits for the player", ended)
            soon("the player's answer") { ended }
            assertFalse(OpenDecoders.any)
        }
    }

    @Test fun stoppedOrReleasedItIsOffTheList() {
        engine.load("http://127.0.0.1:9/video.mp4", 0, emptyMap(), null)
        engine.stop()
        soon("its decoder's end") { !OpenDecoders.any }
        engine.play()
        assertFalse("nothing loaded to play", OpenDecoders.any)
        engine.load("http://127.0.0.1:9/video.mp4", 0, emptyMap(), null)
        engine.release()
        assertFalse(OpenDecoders.any)
    }

    /** Media3's release() gives up after 500 ms without a word: the decoder counts until it's really free. */
    @Test fun aReleaseThatTimesOutKeepsItOnTheList() {
        engine.load("http://127.0.0.1:9/video.mp4", 0, emptyMap(), null)
        val player = ReflectionHelpers.getField<ExoPlayer>(engine, "player")
        val stuck = CountDownLatch(1)
        Handler(player.playbackLooper).post { stuck.await() }
        val returned = AtomicBoolean()
        val time = thread { while (!returned.get()) { Thread.sleep(20); ShadowSystemClock.advanceBy(Duration.ofMillis(100)) } }
        engine.release()
        returned.set(true)
        time.join()
        assertTrue("its thread still has it", OpenDecoders.any)
        stuck.countDown()
        soon("the decoder's end") { !OpenDecoders.any }
    }
}
