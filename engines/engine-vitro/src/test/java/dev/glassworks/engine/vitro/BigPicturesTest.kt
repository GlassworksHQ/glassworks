/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SizedPicture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a page's sharp pictures may take together, and who gives way (#4153). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BigPicturesTest {
    private val mb = 1024L * 1024

    @Test fun theLimitFollowsThePanelsMemory() {
        assertEquals("1 GB", 8 * mb, BigPictures.limitOf(1_000 * mb, null))
        assertEquals("an S1's 2 GB, 2.07 GB as it reads", 12 * mb, BigPictures.limitOf(1_975 * mb, null))
        assertEquals("a tablet", 32 * mb, BigPictures.limitOf(7_800 * mb, null))
        assertEquals("Android 6, whose heap holds the bitmaps too", 12 * mb, BigPictures.limitOf(2_000 * mb, 96))
    }

    /** Six photos under each other, each a screen high; [scroll] px down. */
    private fun page(limit: Long? = null, check: (scroll: ScrollView, rows: List<SizedPicture>) -> Unit) = Robolectric.buildActivity(Activity::class.java).also { it.get().setTheme(android.R.style.Theme_Black_NoTitleBar) }.setup().use { a ->
        // A tablet's memory: room for all of them.
        val memory = android.app.ActivityManager.MemoryInfo().apply { totalMem = 7_800 * mb }
        org.robolectric.Shadows.shadowOf(a.get().getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).setMemoryInfo(memory)
        val ctx = testContext(a.get(), EntityStore())
        limit?.let { ctx.session.big = BigPictures(it) }
        val column = LinearLayout(a.get()).apply { orientation = LinearLayout.VERTICAL }
        val views = List(6) { View(a.get()).also { column.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, 720)) } }
        val scroll = ScrollView(a.get()).apply { addView(column) }
        a.get().setContentView(scroll)
        val root = scroll.rootView
        root.measure(MeasureSpec.makeMeasureSpec(1440, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY))
        root.layout(0, 0, 1440, 720)
        check(scroll, views.map { v -> SizedPicture(ctx, v) { PictureBox(v.width, v.height, fills = true, most = 1440) } })
    }

    private fun photo() = Bitmap.createBitmap(1024, 512, Bitmap.Config.RGB_565) // 1 MB

    @Test fun theOneFarthestOffScreenGivesWay() = page { scroll, rows ->
        val pictures = BigPictures(6 * mb) // Three: each counts for its pixels and its copy in graphics memory.
        val gone = ArrayList<Int>()
        fun hold(i: Int) = pictures.hold(rows[i], photo()) { gone += i }
        assertTrue(hold(0) && hold(1) && hold(5))
        assertEquals(6 * mb, pictures.used)
        assertTrue("the third is nearer than the last", hold(2))
        assertEquals(listOf(5), gone)
        assertFalse("farther than all that's held", hold(4))
        assertEquals("nobody left for it", listOf(5), gone)
        scroll.scrollTo(0, 4 * 720)
        assertTrue("on screen now", hold(4))
        assertEquals("the top went", listOf(5, 0), gone)
        assertEquals(6 * mb, pictures.used)
    }

    @Test fun onePictureInTwoCardsCountsOnce() = page { _, rows ->
        val pictures = BigPictures(4 * mb)
        val one = photo()
        for (i in 0..3) assertTrue(pictures.hold(rows[i], one) {})
        assertEquals(2 * mb, pictures.used)
        pictures.drop(rows[0])
        assertEquals("three still show it", 2 * mb, pictures.used)
    }

    /** A card squeezed to nothing, or hidden: its picture is asked for as before, not waited on for a size it never gets. */
    @Test fun aCardWithoutASizeLoadsAllTheSame() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val ctx = testContext(a.get(), EntityStore())
        val view = View(a.get())
        a.get().setContentView(LinearLayout(a.get()).apply { addView(view, LinearLayout.LayoutParams(0, 100)) })
        var asked = 0
        val png = "data:image/png;base64," + java.io.ByteArrayOutputStream().also { photo().compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray().let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
        SizedPicture(ctx, view) { PictureBox(view.width, view.height, fills = true, most = 1440) }.load(png) { if (it != null) asked = maxOf(it.width, it.height) }
        val until = System.currentTimeMillis() + 5_000
        while (asked == 0 && System.currentTimeMillis() < until) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        assertEquals("at the size pictures had before", 512, asked)
    }

    private val large: String by lazy {
        val photo = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        "data:image/jpeg;base64," + java.io.ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray().let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
    }

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) { org.robolectric.shadows.ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(5) }
    }

    /** On screen and within a screen of it a photo is sharp at once; farther down it's small until the page comes near. */
    @Test fun aPhotoFarDownIsSharpOnceThePageIsNear() = page { scroll, rows ->
        val seen = List(rows.size) { ArrayList<Int>() }
        rows.forEachIndexed { i, row -> row.load(large) { b -> seen[i] += b!!.width } }
        until { seen.all { it.isNotEmpty() } }
        assertEquals("read once each", listOf(listOf(1440), listOf(1440), listOf(1440), listOf(480), listOf(480), listOf(480)), seen.map { it.toList() })
        scroll.scrollTo(0, 2 * 720)
        // The window tells its listeners on its next frame, which a test has none of.
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
        until { seen[3].size == 2 && seen[4].size == 2 }
        assertEquals("the next two are sharp now, with the small one shown meanwhile", listOf(listOf(480, 1440), listOf(480, 1440), listOf(480)), seen.drop(3).map { it.toList() })
        assertEquals("the ones above weren't read again", listOf(1, 1, 1), seen.take(3).map { it.size })
    }

    /**
     * Room for one photo, three near each other: the one on screen is the sharp one, wherever the page goes, though there was no room
     * for it when it was asked for. None is read just to be refused again.
     */
    @Test fun theOneOnScreenIsSharpThoughItWasRefusedBefore() = page(limit = 6 * mb) { scroll, rows ->
        val three = rows.take(3)
        val now = IntArray(3)
        val sharp = IntArray(3)
        three.forEachIndexed { i, row -> row.load(large) { b -> now[i] = b!!.width; if (b.width == 1440) sharp[i]++ } }
        for ((at, want) in listOf(0 to listOf(1440, 480, 480), 1 to listOf(480, 1440, 480), 2 to listOf(480, 480, 1440), 1 to listOf(480, 1440, 480), 0 to listOf(1440, 480, 480))) {
            scroll.scrollTo(0, at * 720)
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
            until { now.toList() == want }
            assertEquals("at $at", want, now.toList())
        }
        val before = sharp.toList()
        repeat(20) {
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
            org.robolectric.shadows.ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        assertEquals("standing still reads nothing", before, sharp.toList())
    }

    /** Large ones wait for each other, but never on every thread: an icon asked for behind twenty photos comes at once. */
    @Test fun aSmallPictureDoesntWaitForTheLargeOnes() {
        val hold = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(20)
        val icon = java.util.concurrent.CountDownLatch(1)
        try {
            repeat(20) { dev.glassworks.engine.vitro.ui.ImagePool.executeLarge { hold.await(20, java.util.concurrent.TimeUnit.SECONDS); done.countDown() } }
            dev.glassworks.engine.vitro.ui.ImagePool.executor.execute(icon::countDown)
            assertTrue("the icon came while they wait", icon.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(20L, done.count)
        } finally {
            hold.countDown()
        }
        assertTrue("and they all get their turn", done.await(10, java.util.concurrent.TimeUnit.SECONDS))
    }

    /** Another picture in the same card: the first one's late sharp copy isn't shown over it. */
    @Test fun aCardThatShowsAnotherPictureDropsTheFirst() = page { _, rows ->
        val seen = ArrayList<String>()
        rows[0].load(large) { seen += "first" }
        rows[0].load(large) { seen += "second" }
        until { seen.isNotEmpty() }
        assertEquals(listOf("second"), seen)
        rows[0].clear()
        rows[0].load(large) { seen += "third" }
        rows[0].clear()
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("cleared: nothing comes any more", listOf("second"), seen)
    }

    /** A card that left the page isn't counted, or kept, for its photo; back on it, it is. */
    @Test fun aCardThatLeavesThePageLetsGo() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val memory = android.app.ActivityManager.MemoryInfo().apply { totalMem = 7_800 * mb }
        org.robolectric.Shadows.shadowOf(a.get().getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).setMemoryInfo(memory)
        val ctx = testContext(a.get(), EntityStore())
        val host = LinearLayout(a.get())
        val view = View(a.get())
        host.addView(view, LinearLayout.LayoutParams(1440, 720))
        a.get().setContentView(host)
        var width = 0
        SizedPicture(ctx, view) { PictureBox(view.width, view.height, fills = true, most = 1440) }.load(large) { b -> width = b!!.width }
        until { width > 0 }
        assertEquals(1440, width)
        val one = 2 * 1440L * 810 * 2
        val pictures = ctx.session.bigPictures(a.get())
        assertEquals(one, pictures.used)
        host.removeView(view)
        assertEquals("gone", 0L, pictures.used)
        host.addView(view, LinearLayout.LayoutParams(1440, 720))
        assertEquals("and back, still sharp", one to 1440, pictures.used to width)
    }

    @Test fun nearIsWithinAScreen() = page { scroll, rows ->
        assertEquals(listOf(0, 1, 721, 1441, 2161, 2881), rows.map { it.away() })
        assertEquals(listOf(true, true, true, false, false, false), rows.map { it.near() })
        scroll.scrollTo(0, 5 * 720)
        assertEquals(listOf(false, false, false, true, true, true), rows.map { it.near() })
        rows[5].view.visibility = View.GONE
        assertFalse("one that doesn't show isn't near", rows[5].near())
    }
}
