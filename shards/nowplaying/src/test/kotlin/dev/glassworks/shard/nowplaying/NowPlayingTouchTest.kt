/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayerState
import dev.glassworks.shard.Words
import dev.glassworks.shard.testing.FakeShardTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The timeline takes a finger that lands near it, not only one on its line. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NowPlayingTouchTest {
    private val sought = ArrayList<Long>()
    private val sent = ArrayList<MediaCommand>()
    private val words = object : Words {
        override val language = "en"
        override fun invoke(key: String, vararg args: Pair<String, Any?>) = key
    }

    private fun View.touch(action: Int, x: Float, y: Float) =
        MotionEvent.obtain(0, 0, action, x, y, 0).let { dispatchTouchEvent(it); it.recycle() }

    @Test fun `a touch over or under the timeline moves it, and the buttons keep theirs`() {
        for ((w, h, density) in listOf(Triple(360, 780, "mdpi"), Triple(640, 320, "mdpi"), Triple(480, 480, "mdpi"), Triple(960, 480, "hdpi"), Triple(1280, 800, "mdpi"))) {
            RuntimeEnvironment.setQualifiers("w${w}dp-h${h}dp-$density")
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val dp = activity.resources.displayMetrics.density
            val view = NowPlayingView(activity, FakeShardTheme(activity), words, object : Actions {
                override fun send(command: MediaCommand) { sent += command }
                override fun seek(positionMs: Long) { sought += positionMs }
                override fun close() {}
            }) { 0L }
            view.show(MediaPlayerState(MediaPlayback.PLAYING, "Kitchen speaker", "Paper Lanterns", "The Example Trio", "Window Seat", "music", "1", 200_000, 20_000, 0,
                MediaCommand.entries.toSet(), canSeek = true))
            activity.setContentView(view) // in a window, or a button's click is never run
            val width = (w * dp).toInt()
            val height = (h * dp).toInt()
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            val p = Places.of(width, height, dp, lyrics = false)
            val line = p.progress.top + p.progress.height * 3 / 5 / 2f
            val x = p.progress.left + p.progress.width * 0.75f
            for (off in listOf(-22f * dp, -16f * dp, 0f, 16f * dp, 22f * dp, p.progress.bottom - 2f - line)) {
                sought.clear()
                view.touch(MotionEvent.ACTION_DOWN, x, line + off)
                view.touch(MotionEvent.ACTION_UP, x, line + off)
                assertEquals("${w}x$h, $off px off the line", 1, sought.size)
                assertTrue("${w}x$h, $off px off the line: ${sought[0]}", sought[0] in 145_000L..155_000L)
            }
            sought.clear()
            sent.clear()
            val middle = p.controls.left + p.controls.width / 2f
            view.touch(MotionEvent.ACTION_DOWN, middle, p.controls.top + (p.controls.height - p.button) / 2f + 1)
            view.touch(MotionEvent.ACTION_UP, middle, p.controls.top + (p.controls.height - p.button) / 2f + 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("${w}x$h: Pause right under it", listOf(MediaCommand.PAUSE), sent)
            assertTrue(sought.isEmpty())
            view.end()
        }
    }
}
