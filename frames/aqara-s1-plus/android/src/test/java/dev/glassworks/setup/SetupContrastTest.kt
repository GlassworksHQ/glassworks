package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.frame.Frame
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Setup's words lie on the light of somebody's home. They read at 4.5:1 or better on the picture itself, in the palest home there is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupContrastTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun ready() = Mockup.interFromSources()
    @After fun reset() { SetupLight.now = SetupLight.BRAND }

    private fun reads(w: Int, h: Int, frame: (Context) -> Frame = { TestFrames.tablet(it) }) {
        val faint = ArrayList<String>()
        for ((home, light) in listOf("pale" to PALE, "white" to SetupLight(Color.WHITE, Color.WHITE, Color.WHITE), "amber" to SetupLight.of("#fbbf6b", "#2dd4bf"))) {
            SetupScenes(w, h, frame, light) { name, s ->
                // With the card behind "More" up, nobody reads what's under it. The white button has its own ground.
                val on = SetupEyes.views(s).firstOrNull { it.isShown && it.javaClass.simpleName == "SetupMore" } ?: s
                val words = SetupEyes.shown(on).filter { it.text.length > 1 && it.isEnabled && it !is EditText && it !== SetupEyes.go(s) }.toList()
                val ink = words.map { it.currentTextColor }
                words.forEach { it.setTextColor(Color.TRANSPARENT) } // what's behind them alone
                val shot = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { s.draw(Canvas(it)) }
                words.zip(ink).forEach { (t, color) -> t.setTextColor(color) }
                for ((t, color) in words.zip(ink)) {
                    val least = worst(s, t, color, shot)
                    if (least < 4.5) faint += "$home $name '${t.text}' %.2f".format(least)
                }
            }.apply {
                all()
                ownNetwork()
            }
            SetupLight.now = SetupLight.BRAND
        }
        assertEquals("${w}x$h\n" + faint.joinToString("\n"), 0, faint.size)
    }

    private fun worst(s: android.view.View, t: TextView, color: Int, shot: Bitmap): Double {
        val seen = SetupEyes.seen(s, t)
        val box = SetupEyes.box(s, t)
        val k = SetupEyes.size(t)
        val lines = t.layout ?: return 21.0
        var least = 21.0
        val there = SetupEyes.up(t).fold(Color.alpha(color) / 255f) { k, v -> k * v.alpha }
        fun reads(ground: Int) = Themes.contrast(SetupLight.mix(ground or Color.BLACK, color or Color.BLACK, there), ground)
        for (n in 0 until lines.lineCount) {
            val left = box.left + (t.totalPaddingLeft + maxOf(lines.getLineLeft(n), lines.getParagraphLeft(n).toFloat())) * k // not the dot before it
            val right = box.left + (t.totalPaddingLeft + lines.getLineRight(n)) * k
            val top = box.top + (t.totalPaddingTop + lines.getLineTop(n)) * k; val bottom = box.top + (t.totalPaddingTop + lines.getLineBottom(n)) * k
            // What a scroll's edge fades is on its way out.
            for (y in top.toInt() until bottom.toInt() step 3) for (x in left.toInt() until right.toInt() step 5)
                if (seen.contains(x, y)) least = minOf(least, reads(shot.getPixel(x.coerceIn(0, shot.width - 1), y.coerceIn(0, shot.height - 1))))
        }
        return least
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun s1() = reads(1440, 720) { TestFrames.s1() }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480() = reads(480, 480)
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun upright() = reads(800, 1280)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phone() = reads(720, 1600) { TestFrames.phone(it) }

    companion object {
        /** Cream and pale blue: hardly any color, and as light as a theme gets. */
        val PALE = SetupLight(0xFFF5E6C8.toInt(), SetupLight.middle(0xFFF5E6C8.toInt(), 0xFFC9DDE8.toInt()), 0xFFC9DDE8.toInt())
    }
}
