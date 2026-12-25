/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.os.Looper
import android.provider.Settings
import android.view.View
import dev.glassworks.ui.PlateStack.Look
import dev.glassworks.ui.PlateStack.Place
import dev.glassworks.ui.PlateStack.Pose
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** The plates that move (#1878): where a pose puts one, that it gets where it's sent, and what it looks like. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlateStackTest {
    private val app = RuntimeEnvironment.getApplication()
    private val at = Place(0f, 0f, 3f)
    private val seat = Pose().flat(35f, 12f, 50f, 74f, 11f, at)

    private fun scale(s: Float) = Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, s)
    private fun pass(ms: Long) = repeat((ms / 16).toInt() + 1) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    /** A frame every 16 ms of the test's clock; else Robolectric plays a whole animation as soon as the looper runs. */
    @Before fun frames() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun reset() {
        scale(1f)
        ShadowChoreographer.setPaused(false)
    }

    private fun shown(): PlateStack {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return PlateStack(activity).also { v ->
            activity.setContentView(v)
            pass(50)
            v.plates.forEachIndexed { i, p -> v.stacked(i, at, p.pose) }
        }
    }

    private fun picture(v: View, size: Int = 360): Bitmap {
        v.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, size, size)
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }

    @Test fun aPoseTakesTheWholeViewToWhereItsPlateIs() {
        val m = Matrix()
        seat.toMatrix(m, 720f, 1560f, FloatArray(9))
        val corners = floatArrayOf(0f, 0f, 720f, 1560f).also(m::mapPoints)
        assertArrayEquals(floatArrayOf(105f, 36f, 255f, 258f), corners, 0.01f)
        Pose().fill(0f, 0f, 720f, 1560f, 40f, 3f).toMatrix(m, 720f, 1560f, FloatArray(9))
        val whole = floatArrayOf(0f, 0f, 720f, 1560f).also(m::mapPoints)
        assertArrayEquals("filling the view, it changes nothing", floatArrayOf(0f, 0f, 720f, 1560f), whole, 0.01f)
    }

    @Test fun aBendStartsAndEndsWhereItIsTold() {
        val v = PlateStack(app)
        val low = v.stacked(0, at)
        val high = Pose().set(low).lift(34f).grow(1.12f)
        assertArrayEquals(seat.v, Pose().bend(seat, high, low, 0f).v, 0.01f)
        assertArrayEquals(low.v, Pose().bend(seat, high, low, 1f).v, 0.01f)
    }

    @Test fun theLastMoveWinsAndOnlyItsEndIsTold() {
        scale(1f)
        val v = shown()
        val top = v.plates[0]
        var first = 0
        var second = 0
        top.to(seat, ms = 400) { first++ }
        pass(200)
        assertTrue(top.moving)
        val back = v.stacked(0, at)
        top.to(back, Look.outline(0.4f), ms = 300) { second++ }
        pass(1_000)
        assertFalse(top.moving)
        assertArrayEquals(back.v, top.pose.v, 0.01f)
        assertEquals(0.4f, top.look.line, 0.001f)
        assertEquals("the move it cut short", 0, first)
        assertEquals(1, second)
    }

    @Test fun withAnimationsOffAPlateIsThereAtOnceAndNothingLoops() {
        scale(0f)
        val v = shown()
        var ends = 0
        v.plates[0].to(seat, ms = 400, delay = 200) { ends++ }
        assertArrayEquals(seat.v, v.plates[0].pose.v, 0.01f)
        assertEquals(1, ends)
        v.climb(true)
        pass(500)
        assertEquals("the light holds still", 0f, v.phase, 0f)
    }

    @Test fun theMarksOwnPlatesLieWhereTheStillMarkHasThem() {
        val v = PlateStack(app, plateWidth = 60f, plateHeight = 60f, corner = 9f)
        val still = StackView(app).apply { viewBox = true }
        v.plates.forEachIndexed { i, p ->
            v.stacked(i, at, p.pose)
            p.look.set(Look.outline(listOf(0.7f, 0.45f, 0.2f)[i]))
        }
        still.looks = List(3) { StackView.Look.OUTLINE }
        val a = picture(v)
        val b = picture(still)
        for (y in 0 until 360 step 3) for (x in 0 until 360 step 3) {
            assertEquals("at $x, $y", Color.alpha(b.getPixel(x, y)).toFloat(), Color.alpha(a.getPixel(x, y)).toFloat(), 40f)
        }
    }

    /** `-Ps1MockupDir=<dir>`: each look as it's drawn, to compare with the design. */
    @Test fun looks() {
        val dir = System.getProperty("s1.mockupDir") ?: return
        val sheet = Bitmap.createBitmap(360 * 5, 360, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet).apply { drawColor(Glass.BG) }
        fun draw(i: Int, v: PlateStack) = c.drawBitmap(picture(v), i * 360f, 0f, null)
        fun stack(w: Float = 40f, r: Float = 8f) = PlateStack(app, w, 60f, r).also { v -> v.plates.forEachIndexed { i, p -> v.stacked(i, at, p.pose) } }
        draw(0, stack())
        draw(1, stack().apply { plates[0].look.set(Look().apply { trouble = 1f }) })
        draw(2, stack().apply { plates[1].look.glassAt(0f).line = 0f; plates[0].look.standing = 1f; plates[0].pose.set(seat); plates[2].look.line = 0f })
        draw(3, stack(60f, 9f).apply {
            plates[0].look.set(Look.ghost())
            plates[1].look.set(Look.lit().apply { lit = 0.62f; sheen = 0.35f })
            plates[2].look.set(Look.lit().apply { lit = 0.42f; sheen = 0.35f })
        })
        draw(4, stack(60f, 9f).apply { setColors(0xFFFBBF6B.toInt(), 0xFFF08A5D.toInt(), 0xFF2DD4BF.toInt()) })
        File(dir).mkdirs()
        File(dir, "plate-stack.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
