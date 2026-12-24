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
        assertEquals("an S1's 2 GB, 2.07 GB as it reads", 16 * mb, BigPictures.limitOf(1_975 * mb, null))
        assertEquals("a tablet", 32 * mb, BigPictures.limitOf(7_800 * mb, null))
        assertEquals("Android 6, whose heap holds the bitmaps too", 12 * mb, BigPictures.limitOf(2_000 * mb, 96))
    }

    /** Six photos under each other, each a screen high; [scroll] px down. */
    private fun page(check: (scroll: ScrollView, rows: List<SizedPicture>) -> Unit) = Robolectric.buildActivity(Activity::class.java).also { it.get().setTheme(android.R.style.Theme_Black_NoTitleBar) }.setup().use { a ->
        val ctx = testContext(a.get(), EntityStore())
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
        val pictures = BigPictures(3 * mb)
        val gone = ArrayList<Int>()
        fun hold(i: Int) = pictures.hold(rows[i], photo()) { gone += i }
        assertTrue(hold(0) && hold(1) && hold(5))
        assertEquals(3 * mb, pictures.used)
        assertTrue("the third is nearer than the last", hold(2))
        assertEquals(listOf(5), gone)
        assertFalse("farther than all that's held", hold(4))
        assertEquals("nobody left for it", listOf(5), gone)
        scroll.scrollTo(0, 4 * 720)
        assertTrue("on screen now", hold(4))
        assertEquals("the top went", listOf(5, 0), gone)
        assertEquals(3 * mb, pictures.used)
    }

    @Test fun onePictureInTwoCardsCountsOnce() = page { _, rows ->
        val pictures = BigPictures(2 * mb)
        val one = photo()
        for (i in 0..3) assertTrue(pictures.hold(rows[i], one) {})
        assertEquals(1 * mb, pictures.used)
        pictures.drop(rows[0])
        assertEquals("three still show it", 1 * mb, pictures.used)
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

    @Test fun nearIsWithinAScreen() = page { scroll, rows ->
        assertEquals(listOf(0, 0, 720, 1440, 2160, 2880), rows.map { it.away() })
        assertEquals(listOf(true, true, true, false, false, false), rows.map { it.near() })
        scroll.scrollTo(0, 5 * 720)
        assertEquals(listOf(false, false, false, true, true, true), rows.map { it.near() })
        rows[5].view.visibility = View.GONE
        assertFalse("one that doesn't show isn't near", rows[5].near())
    }
}
