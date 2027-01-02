package dev.glassworks.speaker

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.frame.Input
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * Screenshots of the real [MusicOverlay] over a dashboard stand-in at the S1's 1440x720 px: Music Assistant with its
 * cover, AirPlay with none, a light theme, and the Mirror (no touch, portrait). The titles and the cover are made up.
 * Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*MusicMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusicMockups {
    @get:Rule val light = LightInPlace()

    @Before fun interFromSources() = Mockup.interFromSources()
    @Before fun stillFrames() = scale(0f)
    @After fun animationsBack() = scale(1f)

    private fun scale(s: Float) {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, s)
    }

    private val sendspin = MusicNow(
        MusicNow.Source.SENDSPIN, playing = true, title = "Harbour Lights", artist = "The Example Trio", album = "Night Ferry",
        cover = Cover.Link("http://192.0.2.30:8095/imageproxy?path=night-ferry.jpg"), positionMs = 74_000, durationMs = 245_000, atMs = 0,
    )
    private val airplay = MusicNow(
        MusicNow.Source.AIRPLAY, playing = true, title = "Low Tide", artist = "Juniper Avenue", album = "Coastline Sessions",
        positionMs = 151_000, durationMs = 203_000, atMs = 0,
    )

    private fun shot(name: String, now: MusicNow, pick: String = "glassworks/dark", input: Input = Input.TOUCH, w: Int = Mockup.W, h: Int = Mockup.H) {
        val hub = MusicHub()
        hub.attach { now }
        val a = Mockup.activity()
        val root = FrameLayout(a)
        root.addView(Dashboard(a, dark = Themes.pick(pick).palette.darkGround), FrameLayout.LayoutParams(-1, -1))
        val o = MusicOverlay(a, hub).apply {
            this.input = input
            theme = { Themes.pick(pick) }
            enabled = { true }
            clock = { 0 }
            fetch = { _, done -> done(cover()) }
        }
        root.addView(o, FrameLayout.LayoutParams(-1, -1))
        Mockup.show(root)
        o.refresh()
        Mockup.layout(root, w, h)
        Mockup.idle()
        Mockup.layout(root, w, h)
        Mockup.save(name, root, w, h)
    }

    @Test
    fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        shot("music-1-sendspin", sendspin)
        shot("music-2-airplay-no-cover", airplay)
        shot("music-3-light", sendspin, pick = "glassworks/light")
        shot("music-4-title-only", MusicNow(MusicNow.Source.AIRPLAY, playing = true, title = "Morning Mix"), pick = "dune/light")
        shot("music-5-mirror", sendspin, input = Input.NONE, w = Mockup.H, h = Mockup.W)
    }

    /** The made-up album's cover: a dusk harbour in two lights. */
    private fun cover(): Bitmap {
        val s = 300
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, s.toFloat(), intArrayOf(0xff2b1d4e.toInt(), 0xffc8577a.toInt(), 0xfff6b26b.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, s.toFloat(), s.toFloat(), p)
        p.shader = RadialGradient(s * 0.68f, s * 0.58f, 60f, intArrayOf(0xfffff2cf.toInt(), 0x00ffd9a0), null, Shader.TileMode.CLAMP)
        c.drawCircle(s * 0.68f, s * 0.58f, 60f, p)
        p.shader = null
        p.color = 0xff142038.toInt()
        c.drawRect(0f, s * 0.66f, s.toFloat(), s.toFloat(), p)
        p.color = 0x55ffe3b8
        for (i in 0 until 8) c.drawRect(s * 0.5f + i * 6f, s * 0.7f + i * 9f, s * 0.86f - i * 5f, s * 0.705f + i * 9f, p)
        return b
    }

    /** A stand-in for a Home Assistant dashboard behind the card, light or dark. */
    private class Dashboard(context: Context, private val dark: Boolean) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            c.drawColor(if (dark) 0xff111318.toInt() else 0xfff3f4f6.toInt())
            val d = resources.displayMetrics.density
            p.color = if (dark) 0xff1c1f26.toInt() else 0xff03a9f4.toInt(); c.drawRect(0f, 0f, width.toFloat(), 56 * d, p)
            p.color = if (dark) 0xff1f232b.toInt() else 0xffffffff.toInt()
            val cols = if (width > height) 3 else 2
            val gap = 16 * d; val cw = (width - gap * (cols + 1)) / cols
            for (i in 0 until 8) {
                val x = gap + (i % cols) * (cw + gap); val y = 72 * d + (i / cols) * (150 * d + gap)
                c.drawRoundRect(RectF(x, y, x + cw, y + 150 * d), 12 * d, 12 * d, p)
            }
        }
    }
}
