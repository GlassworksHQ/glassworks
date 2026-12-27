/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Draw just the plates on plain night. Only the window renderer leaves #4709's dots, never a software Canvas. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26) // WindowPicture
class StageDotsTest {
    private val main = Handler(Looper.getMainLooper())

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

    // On APIs 29 and 34 the window can return #0000FE for the blue marker. Only the marker gets this tolerance.
    private fun matchesMarker(pixel: Int, marker: Int) =
        Color.alpha(pixel) == 255 && abs(Color.red(pixel) - Color.red(marker)) <= 1 &&
            abs(Color.green(pixel) - Color.green(marker)) <= 1 && abs(Color.blue(pixel) - Color.blue(marker)) <= 1

    /** A configuration change can replace the activity while the first frame is still being drawn. */
    private fun capture(window: ActivityScenario<Activity>, gradients: Ramp.Factory, marker: Int, deadline: Long): Bitmap? {
        val result = Bitmap.createBitmap(288, 256, Bitmap.Config.ARGB_8888)
        val ready = CountDownLatch(1)
        val last = AtomicReference("no copy returned")
        var captured = false
        window.onActivity { a ->
            val start = System.nanoTime()
            val paint = StagePaint(gradients)
            val tone = paint.Tones(SetupLight.BRAND)
            android.util.Log.i("Glassworks", "stage gradients: ${gradients.bytes} bytes in ${(System.nanoTime() - start) / 1000} us")
            val view = object : View(a), Runnable {
                private var pending = false

                override fun onDraw(c: Canvas) {
                    c.drawColor(NIGHT)
                    val p = StagePaint.Pose()
                    for (i in 0..2) {
                        p.lie(144f, 173f - 45f * i, 2.05f)
                        if (i == 2) paint.clear(c, p, 1f, 2.05f, .5f, 0f, tone)
                        else paint.glass(c, p, StagePaint.Glass(), 2.05f, tone)
                    }
                    c.drawRect(0f, 0f, 1f, 1f, Paint().apply { color = marker })
                    if (!pending && ready.count != 0L) {
                        pending = true
                        postOnAnimation(this)
                    }
                }

                override fun run() {
                    if (!isAttachedToWindow || ready.count == 0L) return
                    WindowPicture.copy(a.window, this, result, main) { ok ->
                        if (!isAttachedToWindow || ready.count == 0L) return@copy
                        val pixel = if (ok) result.getPixel(0, 0) else null
                        if (pixel != null && matchesMarker(pixel, marker)) {
                            captured = true
                            ready.countDown()
                        } else {
                            last.set(if (pixel == null) "copy failed" else "saw ${pixel.toUInt().toString(16)}")
                            pending = false
                            invalidate()
                        }
                    }
                }

                override fun onDetachedFromWindow() {
                    removeCallbacks(this)
                    ready.countDown()
                    super.onDetachedFromWindow()
                }
            }
            a.setContentView(view, ViewGroup.LayoutParams(result.width, result.height))
        }
        val left = deadline - SystemClock.uptimeMillis()
        try {
            if (left <= 0 || !ready.await(left, TimeUnit.MILLISECONDS)) {
                fail("Timed out waiting for plate marker ${marker.toUInt().toString(16)}: ${last.get()}")
            }
        } finally {
            ready.countDown()
        }
        return if (captured) result else null
    }

    /** Compare only the view, never the system bars. A replacement window shares the same deadline. */
    private fun picture(window: ActivityScenario<Activity>, gradients: Ramp.Factory, marker: Int): Bitmap {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var result: Bitmap?
        do {
            result = capture(window, gradients, marker, deadline)
        } while (result == null)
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
