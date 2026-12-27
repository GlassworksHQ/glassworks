/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.platform.WindowPicture
import dev.glassworks.ui.SetupLight
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Draw just the plates on plain night. Only the window renderer leaves #4709's dots, never a software Canvas. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26) // WindowPicture
class StageDotsTest {
    @Test fun noDotsAroundThePlates() {
        ActivityScenario.launch(Activity::class.java).use { window ->
            val chosen = Ramp.Factory()
            val now = picture(window, chosen, Color.RED)
            val original = picture(window, Ramp.Factory(pictures = false), Color.GREEN)
            val pictures = picture(window, Ramp.Factory(pictures = true), Color.BLUE)
            val count = dots(now)
            android.util.Log.i("Glassworks", "bright dots around the plates: $count, painted with gradients ${dots(original)}")
            assertEquals("empty corners around the plates", 0, count)
            // A comparison with an identical control would also pass if the workaround were applied everywhere.
            assertFalse("the window must distinguish the two renderers", original.sameAs(pictures))
            val android8 = android.os.Build.VERSION.SDK_INT in 26..27
            assertEquals("only Android 8 allocates plate pictures", android8, chosen.bytes > 0)
            assertTrue("the chosen renderer matches pixel for pixel", now.sameAs(if (android8) pictures else original))
        }
    }

    /** Wait for this very frame, even if the previous surface is still in the queue. Compare only the view, never system bars. */
    private fun picture(window: ActivityScenario<Activity>, gradients: Ramp.Factory, marker: Int): Bitmap {
        val result = Bitmap.createBitmap(288, 256, Bitmap.Config.ARGB_8888)
        val ready = CountDownLatch(1)
        window.onActivity { a ->
            val start = System.nanoTime()
            val paint = StagePaint(gradients)
            val tone = paint.Tones(SetupLight.BRAND)
            android.util.Log.i("Glassworks", "stage gradients: ${gradients.bytes} bytes in ${(System.nanoTime() - start) / 1000} us")
            val view = object : View(a) {
                override fun onDraw(c: Canvas) {
                    c.drawColor(NIGHT)
                    val p = StagePaint.Pose()
                    for (i in 0..2) {
                        p.lie(144f, 173f - 45f * i, 2.05f)
                        if (i == 2) paint.clear(c, p, 1f, 2.05f, .5f, 0f, tone)
                        else paint.glass(c, p, StagePaint.Glass(), 2.05f, tone)
                    }
                    c.drawRect(0f, 0f, 1f, 1f, Paint().apply { color = marker })
                }

                fun copy() {
                    WindowPicture.copy(a.window, this, result, handler) { ok ->
                        if (ok && result.getPixel(0, 0) == marker) ready.countDown()
                        else if (isAttachedToWindow) postOnAnimation(::copy)
                    }
                }
            }
            a.setContentView(view, ViewGroup.LayoutParams(result.width, result.height))
            view.postOnAnimation(view::copy)
        }
        assertTrue("the plates reached the surface", ready.await(10, TimeUnit.SECONDS))
        result.setPixel(0, 0, NIGHT)
        assertTrue("the lower plate is lit", Color.blue(result.getPixel(144, 190)) > 80)
        if (InstrumentationRegistry.getArguments().getString("saveStage") == "true") {
            val name = when (marker) { Color.RED -> "as-it-is"; Color.GREEN -> "gradients"; else -> "pictures" }
            File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "stage-$name.png")
                .outputStream().use { result.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return result
    }

    /** The dark corners of the three diamonds' bounding boxes, safely clear of their edges and rims. */
    private fun dots(b: Bitmap): Int {
        var count = 0
        for (y in 24..231) for (x in 40..247) {
            val dy = (0..2).minOf { abs(y - (173 - 45 * it)) }
            if (abs(x - 144) + dy * 1.732f > 126 && Color.green(b.getPixel(x, y)) > Color.green(NIGHT) + 2) count++
        }
        return count
    }

    private companion object { const val NIGHT = 0xFF0A0B0F.toInt() }
}
