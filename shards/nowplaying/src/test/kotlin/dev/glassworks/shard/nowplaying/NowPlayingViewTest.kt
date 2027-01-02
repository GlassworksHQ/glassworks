/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayerState
import dev.glassworks.shard.Words
import dev.glassworks.shard.testing.FakeShardTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The screen's text: as large as Android's setting asks, on the side its language starts, and whole where it matters. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingViewTest {
    private val square = "w480dp-h480dp-mdpi"

    private fun view(qualifiers: String, text: Float = 1f, language: String = "en", artist: String = "The Example Trio", say: String? = null): NowPlayingView {
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(text)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val json = JSONObject(File("src/main/shard/words/$language.json").readText())
        val words = object : Words {
            override val language = language
            override fun invoke(key: String, vararg args: Pair<String, Any?>) = json.getString(key)
        }
        val view = NowPlayingView(activity, FakeShardTheme(activity), words, object : Actions {
            override fun send(command: MediaCommand) {}
            override fun seek(positionMs: Long) {}
            override fun close() {}
        }) { 0L }
        view.show(MediaPlayerState(MediaPlayback.PAUSED, "Kitchen speaker", "Paper Lanterns", artist, "Window Seat", "music", null, 214_000, 73_000, 0,
            MediaCommand.entries.toSet(), canSeek = true))
        say?.let { view.say(words(it)) }
        val m = activity.resources.displayMetrics
        view.measure(MeasureSpec.makeMeasureSpec(m.widthPixels, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(m.heightPixels, MeasureSpec.EXACTLY))
        view.layout(0, 0, m.widthPixels, m.heightPixels)
        return view
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun NowPlayingView.text(starts: String) = all(this).filterIsInstance<TextView>().first { it.text.startsWith(starts) }

    @Test fun `large text is large here too`() {
        for (q in listOf(square, "w960dp-h480dp-land-hdpi", "w800dp-h1280dp-port-mdpi", "w360dp-h800dp-port-xhdpi")) {
            val usual = view(q).text("Paper Lanterns").textSize
            val large = view(q, 2f).text("Paper Lanterns").textSize
            assertTrue("$q: $usual to $large", large >= usual * 1.3f)
        }
    }

    /** As on a panel, whose app doesn't declare `supportsRtl`: no view's own direction says anything. */
    @Test fun `on a screen from right to left the song starts on the right and Close is on the left`() {
        val view = view("ar-rEG-ldrtl-w960dp-h480dp-land-hdpi")
        assertEquals(View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        val title = view.text("Paper Lanterns")
        assertEquals(Gravity.RIGHT, title.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        assertTrue("its text at the right edge", title.layout.getLineRight(0) >= title.width - title.compoundPaddingRight - 1)
        assertTrue(all(view).single { it.contentDescription == "Close" }.right < view.width / 2)
        val length = view.text("3:34")
        assertTrue("a song still runs from left to right", view.text("1:13").left < length.left)
    }

    @Test fun `what to turn on in Home Assistant is said to its end, on the smallest screen in every language`() {
        for (language in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) for (text in listOf(1f, 2f)) {
            val view = view(square, text, language, say = "nowplaying.notAllowed")
            val words = JSONObject(File("src/main/shard/words/$language.json").readText()).getString("nowplaying.notAllowed")
            val message = all(view).filterIsInstance<TextView>().single { it.text.toString() == words }
            val room = message.height - message.paddingTop - message.paddingBottom
            assertTrue("$language at $text: ${message.layout.height} in $room", message.layout.height <= room)
            assertEquals(message.text.length, message.layout.getLineEnd(message.layout.lineCount - 1))
            assertTrue("$language at $text", message.top >= 0 && message.bottom <= view.height)
        }
    }

    @Test fun `an album with no room beside its artist isn't half said`() {
        assertEquals("The Example Trio · Window Seat", view(square).text("The Example").text.toString())
        val long = "The Incredibly Long Band Name Ensemble Orchestra"
        assertEquals(long, view(square, artist = long).text("The Incredibly").text.toString())
    }
}
