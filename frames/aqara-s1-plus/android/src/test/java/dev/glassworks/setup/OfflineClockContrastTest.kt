/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.i18n.Catalog
import dev.glassworks.relays.OfflineClock
import dev.glassworks.relays.OfflineRelayScreen
import dev.glassworks.relays.OfflineStatus
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.Uplight
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/** The line under the offline screen's time lies on the light: it reads at 4.5:1 or better all along, in every theme and shape. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineClockContrastTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun setUp() {
        Mockup.interFromSources()
    }

    /** The app's themes, and the palest one somebody can pick. */
    private val themes = Themes.ALL + Themes.custom(WHITE, WHITE)

    @Test fun s1() = reads(1440, 720)

    @Test fun s1German() {
        dev.glassworks.i18n.Language.setProfile("de")
        try { reads(1440, 720) } finally { dev.glassworks.i18n.Language.setProfile(null) }
    }

    @Test fun s1LargeText() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try { reads(1440, 720) } finally { org.robolectric.RuntimeEnvironment.setFontScale(1f) }
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun shellyXl() = reads(1280, 800)

    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    @Test fun upright() = reads(800, 1280)

    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun gen2() = reads(480, 480)

    /** The least room, with the longest words there are, and larger text on top. */
    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun gen2InEveryLanguageAndLargeText() {
        try {
            for (l in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) for (scale in listOf(1f, 1.3f)) {
                dev.glassworks.i18n.Language.setProfile(l)
                org.robolectric.RuntimeEnvironment.setFontScale(scale)
                print("$l at $scale, ")
                reads(480, 480, listOf(Themes.GLASSWORKS, Themes.AURORA, themes.last()), everywhere = false)
            }
        } finally {
            dev.glassworks.i18n.Language.setProfile(null)
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Config(qualifiers = "w480dp-h480dp-hdpi")
    @Test fun shellyX1i() = reads(720, 720)

    private fun reads(w: Int, h: Int, themes: List<Themes.Theme> = this.themes, everywhere: Boolean = true) {
        val worst = themes.associate { it.name to worst(it, w, h, everywhere) }
        println("${w}x$h: " + worst.entries.joinToString { "%s %.2f".format(it.key, it.value) })
        assertTrue("$worst", worst.values.all { it >= 4.5 })
    }

    private fun worst(theme: Themes.Theme, w: Int, h: Int, everywhere: Boolean): Double {
        val a = Mockup.activity()
        val screen = OfflineRelayScreen(a, { 0L }, { OfflineStatus() }, OfflineClock({ NOW }, { NOW - 60_000 }), { LampLight.of(theme) }) { _, _, done -> done(true) }
        a.setContentView(screen)
        screen.show(true, emptyList())
        Mockup.layout(screen, w, h)
        Mockup.idle()
        Mockup.layout(screen, w, h)
        val line = views(screen).filterIsInstance<TextView>().single { it.text.toString() == Catalog("panel")("panel.offline.returns") }
        val color = line.currentTextColor
        line.alpha = 0f // the light behind it alone
        val light = views(screen).filterIsInstance<Uplight>().single()
        ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(screen, "mAttachInfo"), "mWindowVisibility", View.VISIBLE) // else it won't glide
        // Wherever the light rests: it glides on once a minute.
        return (1..if (everywhere) 7 else 1).minOf {
            least(screen, line, color, w, h).also { if (everywhere) { light.glide(); Mockup.idle(); Mockup.idle(); Mockup.layout(screen, w, h) } }
        }
    }

    private fun least(screen: View, line: TextView, color: Int, w: Int, h: Int): Double {
        val shot = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { screen.draw(Canvas(it)) }
        var x = 0; var y = 0
        var v: View = line
        while (v !== screen) { x += v.left; y += v.top; v = v.parent as View }
        val text = line.layout
        print("${text.lineCount} line(s) at ${line.textSize} px, ")
        var least = Double.MAX_VALUE
        for (n in 0 until text.lineCount) {
            val left = x + line.totalPaddingLeft + text.getLineLeft(n).toInt()
            val right = x + line.totalPaddingLeft + text.getLineRight(n).toInt()
            val top = y + line.totalPaddingTop + text.getLineTop(n)
            val bottom = y + line.totalPaddingTop + text.getLineBottom(n)
            for (py in top until bottom step 2) for (px in left until right step 4) {
                least = minOf(least, Themes.contrast(color, shot.getPixel(px.coerceIn(0, w - 1), py.coerceIn(0, h - 1))))
            }
        }
        return least
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())

    private companion object {
        const val NOW = 1_798_191_660_000L
        val WHITE = Themes.Palette(0xffffffff.toInt(), 0xffffffff.toInt(), 0xff0a0b0f.toInt())
    }
}
