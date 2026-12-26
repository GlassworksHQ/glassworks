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
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.Uplight
import dev.glassworks.ui.uplightInPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The digits of the offline screen's time, as drawn, stand in the middle of the glass on every shape, with the line close under them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineClockCenteredTest {
    @Before fun setUp() {
        Mockup.interFromSources()
        uplightInPlace()
    }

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
        // The time can come after the screen, and other digits must not move it.
        for (t in listOf(NOW, NOW + 27 * 60_000, NOW + 14 * 3_600_000L + 14 * 60_000)) {
            now = t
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
            assertEquals("${time.text} on ${w}x$h", (h - 1) / 2f, (rows.first() + rows.last()) / 2f, 2f)
            var top = line.totalPaddingTop
            var v: View = line
            while (v !== screen) { top += v.top; v = v.parent as View }
            val gap = top - rows.last()
            assertTrue("the line stands $gap px under the digits", gap in 0..(time.textSize * 0.2f).toInt())
        }
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())

    private companion object {
        /** December 25, 2026, 09:41 UTC. */
        const val NOW = 1_798_191_660_000L
    }
}
