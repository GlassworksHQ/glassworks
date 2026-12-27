/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.i18n.Catalog
import dev.glassworks.relays.OfflineClock
import dev.glassworks.relays.OfflineRelayScreen
import dev.glassworks.relays.OfflineStatus
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.Uplight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/** The digits of the offline screen's time, as drawn, stand in the middle of the glass on every shape, with the line close under them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineClockCenteredTest {
    @get:Rule val lightInPlace = LightInPlace()
    private val zone = TimeZone.getDefault()

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC")) // the same digits on every computer
        Mockup.interFromSources()
    }

    @After fun tearDown() = TimeZone.setDefault(zone)

    @Test fun s1() = centered(1440, 720)

    @Test fun s1LargeText() {
        RuntimeEnvironment.setFontScale(1.3f)
        try { centered(1440, 720) } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun shellyXl() = centered(1280, 800)

    @Config(qualifiers = "w480dp-h480dp-hdpi")
    @Test fun shellyX1i() = centered(720, 720)

    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun gen2() = centered(480, 480)

    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    @Test fun upright() = centered(800, 1280)

    private fun centered(w: Int, h: Int) {
        val a = Mockup.activity()
        var now: Long? = null
        val screen = OfflineRelayScreen(a, { 0L }, { OfflineStatus() }, OfflineClock({ now }, { null })) { _, _, done -> done(true) }
        a.setContentView(screen)
        screen.show(true, emptyList())
        Mockup.layout(screen, w, h)
        var stands: Int? = null
        // The time can come after the screen, and other digits must not move it. A 5 is flat above and round below, so
        // 11:55 as drawn reaches lower than it is high: its digits stand where the others do, their edges don't tell.
        for ((minutes, even) in listOf(0 to true, 27 to true, 14 * 60 + 14 to false, 2 * 60 + 30 to true)) {
            now = NOW + minutes * 60_000L
            Mockup.idle()
            Mockup.layout(screen, w, h)
            val all = views(screen)
            val line = all.filterIsInstance<TextView>().single { it.text.toString() == Catalog("panel")("panel.offline.returns") }
            val time = all.filterIsInstance<TextView>().filter { it.isShown }.maxBy { it.textSize }
            // The time alone: whatever else is lit on the glass is dark.
            val others = all.filter { it !is ViewGroup && it !== time || it is Uplight }
            val alphas = others.map { it.alpha }
            others.forEach { it.alpha = 0f }
            val shot = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { screen.draw(Canvas(it)) }
            others.zip(alphas).forEach { (v, alpha) -> v.alpha = alpha }
            val rows = (0 until h).filter { y -> (0 until w).any { x -> Color.green(shot.getPixel(x, y)) > 128 } }
            assertTrue("no digits", rows.size > h / 8)
            println("${w}x$h ${time.text}: digits ${rows.first()}..${rows.last()}")
            if (even) assertEquals("${time.text} on ${w}x$h", (h - 1) / 2f, (rows.first() + rows.last()) / 2f, 2f)
            val foot = topOf(time, screen) + time.baseline
            assertEquals("${time.text} moved the digits on ${w}x$h", stands ?: foot, foot)
            stands = foot
            val gap = topOf(line, screen) + line.totalPaddingTop - rows.last()
            assertTrue("the line stands $gap px under the digits", gap in 0..(time.textSize * 0.2f).toInt())
        }
    }

    private fun topOf(view: View, screen: View): Int = if (view === screen) 0 else view.top + topOf(view.parent as View, screen)

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())

    private companion object {
        /** December 25, 2026, 09:41 UTC. */
        const val NOW = 1_798_191_660_000L
    }
}
