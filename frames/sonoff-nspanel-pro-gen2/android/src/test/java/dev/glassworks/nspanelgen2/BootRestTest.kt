/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.nspanelgen2

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.View
import dev.glassworks.nspanel_pro_gen2.R
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.zip.ZipFile

/** Keep the launch window drawable and first LoadingOverlay frame pixel-identical to the Gen 2 boot animation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w480dp-h480dp-notlong-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BootRestTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val frame by lazy { NsPanelGen2App.frame(app, "PX30_Android11", "ns_relay_4.7.0") }
    private val overlay by lazy { LoadingOverlay(app, frame.bootRest, frame.bootScaleFloor) }

    private fun screen() = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)

    @Test fun launchWindowAndFirstAppFrameMatchBootRest() {
        assertEquals(1.1f, frame.bootScaleFloor, 0.001f)
        val expected = screen()
        ZipFile(RepoFiles.file("branding/sonoff-nspanel-pro-gen2/bootanimation.zip")).use { zip ->
            fun entry(name: String) = zip.getInputStream(zip.getEntry(name))
            val trim = entry("part2/trim.txt").bufferedReader().use { it.readText() }.trim()
            val (x, y) = trim.substringAfter('+').split('+').map { it.toFloat() }
            val part = entry("part2/frame_0000.png").use { BitmapFactory.decodeStream(it) }
            Canvas(expected).apply {
                drawColor(0xff0a0b0f.toInt())
                drawBitmap(part, x, y, null)
            }
        }
        val launch = screen()
        app.getDrawable(R.drawable.launch_backdrop)!!.apply {
            setBounds(0, 0, 480, 480)
            draw(Canvas(launch))
        }
        assertTrue("launch window matches boot animation rest frame", expected.sameAs(launch))
        overlay.show(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"))
        overlay.previewBoot(0)
        overlay.measure(
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
        )
        overlay.layout(0, 0, 480, 480)
        val first = screen()
        overlay.draw(Canvas(first))
        assertTrue("first LoadingOverlay frame matches boot animation rest frame", expected.sameAs(first))
    }
}
