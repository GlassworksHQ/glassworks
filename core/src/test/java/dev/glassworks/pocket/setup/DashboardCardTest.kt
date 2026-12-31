/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.DashboardOutline.Item
import dev.glassworks.dashboard.DashboardOutline.Kind
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.dashboard.OutlineArt
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardCardTest {
    /** On a panel its corners cut the menu and the first letter of the last line. */
    @Test fun theCornersAndTheRimLeaveEveryWordWhole() {
        RepoFiles.inModule("src/main/res/font/inter.ttf").readBytes().let { f -> Inter.load = { f } }
        val app = RuntimeEnvironment.getApplication()
        val lines = DashboardOutline(listOf(DashboardOutline.Group(List(24) { Item(Kind.HEADING, "Today") })), 1)
        val look = HomeLook.of(null, null, night = true)
        for ((w, h, wide) in listOf(Triple(200, 200, 480f), Triple(240, 200, 960f), Triple(320, 267, 1280f), Triple(240, 428, 375f))) for (more in 0..12 step 3) for (on in listOf(true, false)) {
            val art = OutlineArt(app, "Home", lines, look)
            val card = DashboardCard(app, art, wide).apply { chosen = on; measure(exactly(w), exactly(h + more)); layout(0, 0, w, h + more) }
            fun picture(draw: (Canvas) -> Unit) = Bitmap.createBitmap(w, h + more, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
            val has = picture { card.draw(it) }
            val whole = picture { c ->
                val k = card.page.width() / wide
                c.translate(card.page.left, card.page.top); c.scale(k, k)
                art.draw(c, wide, card.page.height() / k)
            }
            var words = 0
            // Down to where the last line is cut by the page's own end.
            for (y in card.page.top.toInt() + 1 until card.page.bottom.toInt() - 2) for (x in card.page.left.toInt() + 1 until card.page.right.toInt() - 1) {
                val there = whole.getPixel(x, y)
                if (apart(there, look.page) < 60 || apart(there, look.header) < 60) continue
                words++
                assertTrue("$w x ${h + more} of $wide, chosen $on: $x, $y", apart(there, has.getPixel(x, y)) < 12)
            }
            assertTrue("$words", words > 100)
        }
    }

    private fun exactly(v: Int) = View.MeasureSpec.makeMeasureSpec(v, View.MeasureSpec.EXACTLY)
    private fun apart(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))
}
