/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayerState
import dev.glassworks.shard.Words
import dev.glassworks.shard.testing.FakeShardTheme
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Pictures of the screen at panels' sizes, for a PR: `-PnowPlayingMockups=<folder>`. The song and its artwork are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingMockups {
    private val folder = System.getProperty("nowplaying.mockups")
    private val en = org.json.JSONObject(File("src/main/shard/words/en.json").readText())
    private val words = object : Words {
        override val language = "en"
        override fun invoke(key: String, vararg args: Pair<String, Any?>) = en.getString(key)
    }

    private fun artwork(vararg colors: Int) = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 200f, 640f, colors[0], colors[1], Shader.TileMode.CLAMP)
        c.drawPaint(p)
        p.shader = null
        for (n in 0..5) {
            p.color = colors[2]; p.alpha = 70 + n * 30
            c.drawCircle(470f - n * 62, 190f + n * 74, 120f - n * 13, p)
        }
        p.color = Color.argb(150, 10, 10, 20)
        c.drawRect(0f, 520f, 640f, 640f, p)
    }

    private val lyrics = Lyrics.parse("""
        [00:58.00]Paper lanterns on the line
        [01:03.00]Every window wears a sign
        [01:08.00]I was halfway out the door
        [01:12.00]When the rain came back for more, tapping on the kitchen floor
        [01:18.00]
        [01:22.00]Leave a light on, leave a light
        [01:27.00]I'll be slow but I'll be right
        [01:33.00]Home before the morning
    """.trimIndent())

    private fun picture(name: String, qualifiers: String, cover: Boolean = true, words: Lyrics? = null, title: String = "Paper Lanterns",
        said: String? = null, playback: MediaPlayback = MediaPlayback.PLAYING, light: Boolean = false, text: Float = 1f, language: String = "en") {
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(text)
        val said = said?.let { org.json.JSONObject(File("src/main/shard/words/$language.json").readText()).getString(it) }
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val metrics = activity.resources.displayMetrics
        val view = NowPlayingView(activity, FakeShardTheme(activity), this.words, object : Actions {
            override fun send(command: MediaCommand) {}
            override fun seek(positionMs: Long) {}
            override fun close() {}
        }) { 0L }
        view.show(MediaPlayerState(playback, "Kitchen speaker", title, "The Example Trio", "Window Seat", "music", "1", 214_000, 73_000, 0,
            MediaCommand.entries.toSet(), canSeek = true))
        view.show(words, pending = false)
        val art = if (light) artwork(0xFFFFF4D6.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFC83D.toInt()) else artwork(0xFF1C2B6B.toInt(), 0xFFB23A6E.toInt(), 0xFFFFB35C.toInt())
        view.show(if (cover) Cover(art, Backdrop.of(art)) else null)
        said?.let(view::say)
        view.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
        val b = Bitmap.createBitmap(metrics.widthPixels, metrics.heightPixels, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(b))
        File(folder!!).mkdirs()
        File(folder, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        view.end()
    }

    @Test fun pictures() {
        assumeTrue("set -PnowPlayingMockups", folder != null)
        picture("s1-lyrics", "w960dp-h480dp-land-hdpi", words = lyrics)
        picture("s1", "w960dp-h480dp-land-hdpi")
        picture("s1-light-paused", "w960dp-h480dp-land-hdpi", light = true, playback = MediaPlayback.PAUSED)
        picture("s1-not-allowed", "w960dp-h480dp-land-hdpi", said = "nowplaying.notAllowed")
        picture("square-lyrics", "w480dp-h480dp-mdpi", words = lyrics)
        picture("square", "w480dp-h480dp-mdpi", title = "A Rather Long Title for Such a Small Square Screen")
        picture("phone", "w360dp-h780dp-port-mdpi")
        picture("phone-wide", "w640dp-h320dp-land-mdpi")
        picture("tablet", "w1280dp-h800dp-land-mdpi")
        picture("tall", "w720dp-h1200dp-port-mdpi")
        picture("portrait-lyrics", "w800dp-h1280dp-port-mdpi", words = lyrics)
        picture("square-lyrics-large", "w480dp-h480dp-mdpi", words = lyrics, text = 2f)
        picture("square-large", "w480dp-h480dp-mdpi", text = 2f)
        picture("square-not-allowed-de", "w480dp-h480dp-mdpi", words = lyrics, said = "nowplaying.notAllowed", language = "de")
        picture("s1-lyrics-large", "w960dp-h480dp-land-hdpi", words = lyrics, text = 2f)
        picture("s1-lyrics-rtl", "ar-rEG-ldrtl-w960dp-h480dp-land-hdpi", words = lyrics)
        picture("portrait-rtl", "ar-rEG-ldrtl-w800dp-h1280dp-port-mdpi", words = lyrics)
        picture("portrait-no-artwork", "w800dp-h1280dp-port-mdpi", cover = false)
    }
}
