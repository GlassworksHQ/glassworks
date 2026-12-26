/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageCapture
import dev.glassworks.engine.ShowsPrivate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs

/** The panel's screen as a picture ([ScreenPicture]): the dashboard and the layers over it, and what it never holds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenPictureTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val root = FrameLayout(activity)
    private fun layer(colour: Int) = View(activity).apply { setBackgroundColor(colour) }

    /** A browser's page: its view draws nothing itself, its picture comes from [capture]. */
    private inner class FakePage(var picture: Bitmap?, var answers: Boolean = true) : Page {
        override val view = View(activity)
        override fun load(url: String) = Unit
        override fun reload() = Unit
        override fun goBack() = Unit
        override fun restart() = Unit
        override fun post(message: JSONObject) = Unit
        // A new one each time, as an engine gives: whoever asks may free it.
        override fun capture(done: (Bitmap?) -> Unit) { if (answers) done(picture?.copy(Bitmap.Config.ARGB_8888, false)) }
    }

    private val page = FakePage(Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) })
    private val menu = layer(Color.RED).apply { visibility = View.GONE }
    private val card = layer(Color.GREEN)
    private val dark = layer(Color.BLACK).apply { visibility = View.GONE; elevation = 100f }
    private val picture = ScreenPicture(activity.window, root, { page }, { dark }, { menu.visibility == View.VISIBLE })

    init {
        activity.setContentView(root, FrameLayout.LayoutParams(W, H))
        root.addView(page.view, FrameLayout.LayoutParams(-1, -1))
        root.addView(card, FrameLayout.LayoutParams(W / 4, H / 4))
        root.addView(menu, FrameLayout.LayoutParams(-1, -1))
        root.addView(dark, FrameLayout.LayoutParams(-1, -1))
        root.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, W, H)
    }

    private fun take(maxSide: Int = 4000, asleep: Boolean = false, front: Boolean = true, during: () -> Unit = {}): PanelScreen.Shot {
        val got = java.util.concurrent.LinkedBlockingQueue<PanelScreen.Shot>()
        picture.take(maxSide, asleep, front) { got += it }
        during()
        var shot: PanelScreen.Shot? = null
        for (i in 0 until 50) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            shot = got.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (shot != null) break
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertTrue("one answer", got.isEmpty())
        return shot ?: error("no answer")
    }

    private fun PanelScreen.Shot.bitmap(): Bitmap = (this as PanelScreen.Shot.Picture).jpeg.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    /** JPEG rounds colours a little. */
    private fun near(what: String, want: Int, got: Int) = assertTrue("$what: #${Integer.toHexString(got)}",
        abs(Color.red(want) - Color.red(got)) < 12 && abs(Color.green(want) - Color.green(got)) < 12 && abs(Color.blue(want) - Color.blue(got)) < 12)

    @Test fun asleepItIsThePageWithItsLayersNotTheBlackOverThem() {
        dark.visibility = View.VISIBLE
        val shot = take(asleep = true)
        assertTrue((shot as PanelScreen.Shot.Picture).asleep)
        val b = shot.bitmap()
        near("the page", Color.BLUE, b.getPixel(W - 10, H - 10))
        near("the card over it", Color.GREEN, b.getPixel(10, 10))
    }

    /** This activity has a title bar above [root], as a device whose system bars stay has a status bar: it's no part of the picture. */
    @Test fun awakeItIsTheDashboardsPlaceInTheWindow() {
        val shot = take() as PanelScreen.Shot.Picture
        assertFalse(shot.asleep)
        near("the card over the page", Color.GREEN, shot.bitmap().getPixel(10, 10))
    }

    @Test fun itIsNeverLargerThanAskedAndKeepsItsShape() {
        val s = take(maxSide = W / 2, asleep = true) as PanelScreen.Shot.Picture
        assertEquals(W / 2 to H / 2, s.width to s.height)
        val full = take(maxSide = 4000, asleep = true) as PanelScreen.Shot.Picture
        assertEquals("never enlarged", W to H, full.width to full.height)
    }

    @Test fun theMenuIsNeverInAPicture() {
        menu.visibility = View.VISIBLE
        assertSame(PanelScreen.Shot.Private, take())
        assertSame("nor on a dark screen", PanelScreen.Shot.Private, take(asleep = true))
    }

    /** Someone opens the menu between the first look and the picture: the picture is thrown away. */
    @Test fun aMenuThatOpensMeanwhileIsNotInItEither() {
        page.answers = false
        assertSame(PanelScreen.Shot.Private, take(asleep = false) { menu.visibility = View.VISIBLE })
    }

    private class Details(context: android.content.Context) : FrameLayout(context), ShowsPrivate

    /** A page of Vitro's, which draws itself: an entity's details somewhere on it ([ShowsPrivate]). */
    private fun details(): Details {
        val sheet = FrameLayout(activity).also { root.addView(it, 1, FrameLayout.LayoutParams(-1, -1)) }
        return Details(activity).also { sheet.addView(it, FrameLayout.LayoutParams(-1, -1)) }
    }

    @Test fun whatSaysItIsPrivateIsNeverInAPicture() {
        val v = details()
        assertSame(PanelScreen.Shot.Private, take())
        assertSame("nor on a dark screen", PanelScreen.Shot.Private, take(asleep = true))
        val sheet = v.parent as View
        sheet.alpha = 0.1f
        assertSame("nor as it fades out", PanelScreen.Shot.Private, take())
        sheet.visibility = View.GONE
        assertTrue("gone with what it was on", take() is PanelScreen.Shot.Picture)
        sheet.visibility = View.VISIBLE
        root.removeView(sheet)
        assertTrue(take() is PanelScreen.Shot.Picture)
    }

    @Test fun norWhenItComesUpAsThePictureIsTaken() {
        page.answers = false
        assertSame(PanelScreen.Shot.Private, take { details() })
    }

    /** The page's own still, which stands behind a notification's view or holds the screen through a page change. */
    @Test fun thePagesOwnStillLeavesItOutToo() {
        val whole = object : FrameLayout(activity) {}
        root.addView(whole)
        var before: () -> Unit = {}
        val drawn = object : Page by page { // its view is what counts
            override val view: View get() = whole
            override fun capture(done: (Bitmap?) -> Unit) { before(); page.capture(done) }
        }
        fun still(): Bitmap? { var got: Bitmap? = null; var answers = 0; PageCapture.capture(drawn) { got = it; answers++ }; assertEquals(1, answers); return got }
        assertTrue(still() != null)
        before = { whole.addView(Details(activity)) }
        assertSame("it came up meanwhile", null, still())
        before = { error("not even asked for") }
        assertSame(null, still())
        whole.removeAllViews()
        before = {}
        assertTrue(still() != null)
    }

    @Test fun anotherAppInFrontIsNotTheDashboard() {
        assertSame(PanelScreen.Shot.Nothing, take(front = false))
    }

    @Test fun aDarkScreenWithNoPageHasNothingToShow() {
        page.picture = null
        assertSame(PanelScreen.Shot.Nothing, take(asleep = true))
    }

    private companion object {
        const val W = 320
        const val H = 200
    }
}
