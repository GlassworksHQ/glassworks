/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/** Pocket's loading screen (#1878) in a window: what it says when, and that it gets out of the way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h767dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketLoadingTest {
    private val app = RuntimeEnvironment.getApplication()
    private var tries = 0
    private lateinit var page: Page
    private lateinit var loading: PocketLoading

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
    }

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        animations(1f)
    }

    private fun animations(scale: Float) = Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)

    /** Frame by frame. Robolectric plays an endless animation only twice: coming to the front starts one that ended. */
    private fun pass(ms: Long) = repeat((ms / 16).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        if (front) loading.dispatchWindowVisibilityChanged(View.VISIBLE)
    }
    private var front = true

    /** On screen as in the app, with no splash before it. */
    private fun shown(): PocketLoading {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        page = Page(activity)
        loading = PocketLoading(activity, { page }, { tries++ })
        activity.setContentView(FrameLayout(activity).apply { addView(page); addView(loading) }, ViewGroup.LayoutParams(-1, -1))
        pass(48)
        loading.connecting("homeassistant.local")
        loading.clock.start()
        loading.connecting("homeassistant.local")
        return loading
    }

    private fun said() = texts().filter { it.isShown && it.alpha > 0.5f }.map { it.text.toString() }
    private fun texts() = (0 until loading.childCount).map(loading::getChildAt).filterIsInstance<TextView>()
    private val name = "Glassworks Pocket"

    @Test fun onlyASlowConnectionNeedsWords() {
        shown()
        pass(2_500)
        assertEquals(listOf(name), said())
        pass(1_500)
        assertEquals(listOf(name, "Connecting to homeassistant.local"), said())
    }

    @Test fun aHomeThatDoesntAnswerSaysSoAndCountsDown() {
        shown()
        pass(2_000)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(1_100)
        assertEquals(listOf(name, "Can't reach homeassistant.local\nTrying again in 9 seconds", "Try now"), said())
        pass(8_000)
        assertTrue(said().toString(), said()[1].endsWith("Trying again in 1 second"))
        pass(1_500)
        assertTrue(said().toString(), said()[1].endsWith("Trying again…"))
    }

    @Test fun tryNowTriesOnceAndANewFailureDoesntFlicker() {
        shown()
        pass(2_000)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(1_000)
        val button = texts().last()
        assertTrue(button.isEnabled)
        button.performClick()
        assertEquals(1, tries)
        assertFalse("not again while it's trying", button.isEnabled)
        assertTrue("it says so", said()[1].endsWith("Trying again…"))
        loading.connecting("homeassistant.local")
        pass(300)
        assertEquals("the plate stays dashed", 1f, loading.clock.trouble, 0f)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(1_000)
        assertTrue(said().toString(), said()[1].startsWith("Can't reach"))
    }

    @Test fun aNewTryThatTakesLongerIsAConnectionAgain() {
        shown()
        pass(2_000)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(1_000)
        loading.connecting("homeassistant.local")
        val place = texts().last().top
        pass(700)
        assertTrue(said().toString(), "Connecting to homeassistant.local" in said())
        assertEquals("the button fades where it is", place, texts().last().top)
        pass(500)
        assertEquals(listOf(name, "Connecting to homeassistant.local"), said())
        assertEquals(0f, loading.clock.trouble, 0f)
    }

    @Test fun thePlateCarriesThePageAndLeavesItAsItWas() {
        shown()
        pass(2_000)
        loading.hide()
        assertFalse("ready is ready, whatever still moves", loading.isShowing)
        pass(880)
        assertEquals(View.VISIBLE, loading.visibility)
        assertNotNull(page.animationMatrix)
        assertEquals("the page shows through the plate", Color.rgb(17, 17, 19), picture().run { getPixel(width / 2, height / 12) })
        pass(600)
        assertEquals(View.GONE, loading.visibility)
        assertTrue(page.animationMatrix?.isIdentity != false)
    }

    @Test fun aPhoneTurnedInTheMiddleOfItOpensOnTheNewScreen() {
        shown()
        pass(2_000)
        loading.hide()
        pass(500)
        val open = loading.clock.open
        layout(767 * 2, 360 * 2)
        pass(32)
        assertTrue("it goes on", loading.clock.open > open)
        picture()
        pass(1_000)
        assertEquals(View.GONE, loading.visibility)
        assertTrue(page.animationMatrix?.isIdentity != false)
    }

    @Test fun everythingFitsOnATurnedPhone() {
        shown()
        layout(767 * 2, 360 * 2)
        val button = texts().last()
        assertTrue("${button.bottom} of ${loading.height}", button.bottom <= loading.height)
        val stack = loading.clock.also { it.step(16f) }
        assertNotNull(stack)
    }

    @Test fun leavingInTheMiddleOfItEndsIt() {
        shown()
        pass(500)
        loading.dispatchWindowVisibilityChanged(View.GONE)
        loading.hide()
        assertEquals(View.GONE, loading.visibility)
        loading.dispatchWindowVisibilityChanged(View.VISIBLE)
        pass(100)
        assertEquals("the page, at once", View.GONE, loading.visibility)
        loading.connecting("homeassistant.local")
        assertTrue(loading.isShowing)
        assertEquals(View.VISIBLE, loading.visibility)
    }

    @Test fun withAnimationsOffItsAStillPictureThenThePage() {
        animations(0f)
        shown()
        val first = picture()
        pass(1_000)
        assertTrue("nothing moves", first.sameAs(picture()))
        assertEquals(listOf(name), said())
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        assertEquals("Try now", said().last())
        loading.hide()
        assertEquals(View.GONE, loading.visibility)
    }

    // ---- pictures

    private fun layout(w: Int, h: Int) = (loading.parent as View).run {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    private fun picture(): Bitmap = (loading.parent as View).let { v -> Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) } }

    /** `-Ps1MockupDir=<dir>`: the approved prototype's own moments, to lay beside its frames. */
    @Test fun frames() {
        val dir = System.getProperty("s1.mockupDir") ?: return
        File(dir).mkdirs()
        fun sheet(file: String, pictures: List<Bitmap>) {
            val w = pictures[0].width / 2
            val h = pictures[0].height / 2
            val out = Bitmap.createBitmap(w * minOf(8, pictures.size), h * ((pictures.size + 7) / 8), Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            pictures.forEachIndexed { i, b -> c.drawBitmap(Bitmap.createScaledBitmap(b, w, h, true), (i % 8 * w).toFloat(), (i / 8 * h).toFloat(), null) }
            File(dir, file).outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        fun at(ms: Int, now: Int) = pass((ms - now).toLong())
        var now = 0
        shown()
        sheet("opening.png", listOf(48, 176, 256, 336, 432, 560, 704, 864, 1008, 1296, 2000, 3136, 3296, 3456, 3600, 3856).map {
            if (now < 3000 && it > 3000) { at(3008, now); now = 3008; loading.hide() }
            at(it, now); now = it
            picture()
        })
        now = 0
        shown()
        loading.hide()
        sheet("already-loaded.png", listOf(176, 336, 432, 544, 688, 800, 944, 1152).map { at(it, now); now = it; picture() })
        val states = ArrayList<Bitmap>()
        shown()
        pass(4_000)
        states += picture()
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 8_000)
        pass(600)
        states += picture()
        sheet("states.png", states)
        layout(767 * 2, 360 * 2)
        sheet("turned.png", listOf(picture()))
    }

    /** Stands in for a dashboard. */
    private class Page(context: Context) : View(context) {
        private val paint = android.graphics.Paint()
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.rgb(17, 17, 19))
            paint.color = Color.rgb(60, 60, 70)
            val u = width / 12f
            var y = 4 * u
            while (y < height) { canvas.drawRect(u / 2, y, width - u / 2, y + 2 * u, paint); y += 3 * u }
        }
    }
}
