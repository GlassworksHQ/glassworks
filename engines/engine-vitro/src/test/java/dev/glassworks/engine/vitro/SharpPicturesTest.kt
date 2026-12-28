/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.util.Base64
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SharpPictures
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import dev.glassworks.engine.vitro.cards.CssFilter
import dev.glassworks.engine.vitro.cards.CssFilteredImage
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A sharp picture nobody uses is freed, and one that somebody does never is (#4153). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharpPicturesTest {
    private val mb = 1024L * 1024

    @Before fun fresh() = VitroImageCache.clear()

    /** A 1920 x 1080 photo with a color of its own, from there to red: one that's flat would be in full color. */
    private fun photo(color: Int): String {
        val photo = Bitmap.createBitmap(IntArray(1920 * 1080) { (color and 0xFF00FFFF.toInt()) or (it / 1920 / 5 shl 16) }, 1920, 1080, Bitmap.Config.ARGB_8888)
        return "data:image/jpeg;base64," + ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray().let { Base64.encodeToString(it, Base64.NO_WRAP) }
    }

    private class Row(val view: PhotoView, val sized: SizedPicture) {
        val all = ArrayList<Bitmap>()
        fun load(url: String) = sized.load(url) { b -> if (b != null) { all += b; view.setImageBitmap(b) } }
        val now: Bitmap? get() = (view.drawable as? BitmapDrawable)?.bitmap
        val sharp get() = now?.width == 1440
    }

    /** [count] photos under each other, each a screen high, with room for [room] sharp ones. */
    private fun page(count: Int, room: Int, check: (ScrollView, List<Row>) -> Unit) = Robolectric.buildActivity(Activity::class.java).also { it.get().setTheme(android.R.style.Theme_Black_NoTitleBar) }.setup().use { a ->
        val ctx = testContext(a.get(), EntityStore())
        ctx.session.big = BigPictures(room * 2 * 1440L * 810 * 2 + mb / 4)
        val column = LinearLayout(a.get()).apply { orientation = LinearLayout.VERTICAL }
        val views = List(count) { PhotoView(a.get()).also { column.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, 720)) } }
        val scroll = ScrollView(a.get()).apply { addView(column) }
        a.get().setContentView(scroll)
        lay(scroll)
        check(scroll, views.map { v -> Row(v, SizedPicture(ctx, v) { PictureBox(v.width, v.height, fills = true, most = 1440) }) })
    }

    private fun lay(scroll: ScrollView) = scroll.rootView.run {
        measure(MeasureSpec.makeMeasureSpec(1440, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY))
        layout(0, 0, 1440, 720)
    }

    private fun turn(times: Int = 1) = repeat(times) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(5) }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) turn()
        assertTrue(what, done())
    }

    private fun ScrollView.to(row: Int) {
        scrollTo(0, row * 720)
        ReflectionHelpers.callInstanceMethod<Unit>(viewTreeObserver, "dispatchOnScrollChanged")
    }

    /** What a card shows is never a freed picture, and drawing it never throws. */
    private fun draws(scroll: ScrollView, rows: List<Row>) {
        for ((i, r) in rows.withIndex()) assertFalse("row $i shows a freed one", r.now?.isRecycled == true)
        scroll.draw(Canvas(Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)))
    }

    @Test fun aDiscardedPageDoesNotNeedAnotherPictureLoadToFreeItsPhotos() = page(1, room = 1) { _, rows ->
        fun discarded(): List<java.lang.ref.WeakReference<*>> {
            val view = rows.single().view
            val owner = SizedPicture(testContext(view.context as Activity, EntityStore()), view) { null }
            val bitmap = Bitmap.createBitmap(704, 396, Bitmap.Config.ARGB_8888)
            SharpPictures.shows(owner, bitmap)
            return listOf(java.lang.ref.WeakReference(owner), java.lang.ref.WeakReference(bitmap))
        }
        val refs = discarded()
        // An idle page never touches the bookkeeping map again, even after the old owner is collected.
        repeat(20) {
            if (refs.all { it.get() == null }) return@page
            System.gc()
            System.runFinalization()
            Thread.sleep(20)
        }
        assertTrue("owner collected", refs.first().get() == null)
        assertTrue("no strong reference to the old photo", refs.last().get() == null)
    }

    @Test fun oneThatGaveWayIsFreed() = page(4, room = 1) { scroll, rows ->
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 40 * i)) }
        until("the first is sharp") { rows[0].sharp && rows.all { it.now != null } }
        val first = rows[0].now!!
        scroll.to(3)
        until("the last is, and the first small") { rows[3].sharp && !rows[0].sharp }
        turn(10)
        assertTrue("freed, not left to the collector", first.isRecycled)
        draws(scroll, rows)
        scroll.to(0)
        until("sharp again, read anew") { rows[0].sharp }
        assertTrue(rows[0].now !== first)
        draws(scroll, rows)
    }

    /** However much room there is: a photo the page has left behind goes, one just off the edge stays. */
    @Test fun oneFarOffScreenIsFreedWithRoomToSpare() = page(6, room = 9) { scroll, rows ->
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 30 * i)) }
        until("the first two are sharp") { rows[0].sharp && rows[1].sharp && rows.all { it.now != null } }
        val (first, second) = rows[0].now!! to rows[1].now!!
        scroll.to(1)
        turn(20)
        assertSame("a screen up", first, rows[0].now)
        scroll.to(2)
        turn(20)
        assertSame("a screen and an edge", second, rows[1].now)
        scroll.to(5)
        until("the last are sharp, the first small") { rows[5].sharp && rows[4].sharp && !rows[0].sharp && !rows[1].sharp && !rows[2].sharp }
        turn(10)
        assertTrue("freed", first.isRecycled && second.isRecycled)
        draws(scroll, rows)
        scroll.to(0)
        until("and sharp again") { rows[0].sharp && !rows[5].sharp }
        draws(scroll, rows)
    }

    /** Let go beyond a screen and a half, read again within one: small moves in between change nothing, either way. */
    @Test fun oneAtTheBorderDoesntComeAndGo() = page(6, room = 12) { scroll, rows ->
        fun px(y: Int) {
            scroll.scrollTo(0, y)
            ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
            turn(10)
        }
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 30 * i)) }
        until("the first is sharp") { rows[0].sharp && rows.all { it.now != null } }
        val (first, shown) = rows[0].now to rows[0].all.size
        // The first row ends at 720: so many px past that it's off screen.
        repeat(5) { px(720 + 1_060); px(720 + 700) }
        assertSame("held on both sides of a screen", first, rows[0].now)
        assertEquals("and never read again", shown, rows[0].all.size)
        px(720 + 1_100)
        until("let go") { !rows[0].sharp }
        val small = rows[0].all.size
        repeat(5) { px(720 + 1_100); px(720 + 740) }
        assertEquals("not read again until it's a screen away", small, rows[0].all.size)
        px(720 + 700)
        until("sharp again") { rows[0].sharp }
        assertEquals("read once", small + 1, rows[0].all.size)
    }

    /** A view that isn't on screen, because another one is, comes back as it was. */
    @Test fun aHiddenViewKeepsItsPhotos() = page(3, room = 9) { scroll, rows ->
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 30 * i)) }
        until("two are sharp") { rows[0].sharp && rows[1].sharp }
        val first = rows[0].now
        scroll.visibility = View.INVISIBLE
        scroll.to(0)
        turn(20)
        assertSame(first, rows[0].now)
    }

    /** The same photo in two cards: it stays as long as one shows it. */
    @Test fun aPhotoInTwoCardsStaysForTheOther() = page(4, room = 2) { scroll, rows ->
        val url = photo(0xFF336699.toInt())
        rows[0].load(url)
        until("sharp") { rows[0].sharp }
        val one = rows[0].now!!
        // As the cache hands it to a card that asks for the same address (an embedded picture has none).
        rows[1].view.setImageBitmap(one)
        SharpPictures.shows(rows[1].sized, one)
        rows[0].load(photo(0xFF996633.toInt()))
        until("the first shows another") { rows[0].now !== one }
        turn(10)
        assertFalse("the second still shows it", one.isRecycled)
        draws(scroll, rows)
        rows[1].load(photo(0xFF112233.toInt()))
        until("nobody does now") { rows[1].now !== one }
        turn(10)
        assertTrue(one.isRecycled)
        draws(scroll, rows)
    }

    /** A view that's hidden and shown again right after, and one that leaves the page and comes back. */
    @Test fun oneThatComesBackKeepsItsPicture() = page(3, room = 2) { scroll, rows ->
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 40 * i)) }
        until("two are sharp") { rows[0].sharp && rows[1].sharp && rows[2].now != null }
        val column = scroll.getChildAt(0) as LinearLayout
        repeat(3) {
            rows[0].view.visibility = View.GONE
            turn()
            rows[0].view.visibility = View.VISIBLE
            column.removeView(rows[1].view)
            turn(3)
            column.addView(rows[1].view, 1)
            lay(scroll)
            turn(3)
            draws(scroll, rows)
        }
        until("sharp as before") { rows[0].sharp && rows[1].sharp }
        draws(scroll, rows)
    }

    /** Keep the copy on its worker while the page changes. No amount of main-thread idling can finish it. */
    private fun whileCopying(outgoing: Bitmap, action: () -> Unit) {
        val release = CountDownLatch(1)
        val make = SizedPicture.shrink
        try {
            SizedPicture.shrink = { from, w, h ->
                if (from === outgoing) check(release.await(30, TimeUnit.SECONDS))
                make(from, w, h)
            }
            action()
        } finally {
            SizedPicture.shrink = make
            release.countDown()
        }
    }

    private fun start(rows: List<Row>) {
        rows.forEachIndexed { i, r ->
            r.load(photo(0xff112233.toInt() + 8 * i))
            until("loaded $i") { r.now != null }
        }
        turn(10) // Let the first layout's look and the last copy's frame pass.
    }

    /** Let a worker deliver its result without advancing to the next frame or scheduled look. */
    private fun finishCopy(done: () -> Boolean) {
        repeat(2_000) {
            ShadowLooper.idleMainLooper()
            if (done()) return
            Thread.sleep(2)
        }
        throw AssertionError("copy did not arrive")
    }

    @Test fun theOutgoingOneCountsThroughItsLastFrame() = page(3, room = 1) { scroll, rows ->
        start(rows)
        val pictures = rows[0].sized.picturesForTests
        val first = rows[0].now!!
        val one = first.allocationByteCount * 2L
        try {
            whileCopying(first) {
                scroll.to(2)
                until("the visible card did not wait for the copy") { rows[2].sharp }
                assertTrue(rows[0].sharp)
                assertEquals(2 * one, pictures.used)
                org.robolectric.shadows.ShadowChoreographer.setPaused(true)
                org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
            }
            finishCopy { !rows[0].sharp }
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            assertFalse(first.isRecycled)
            assertEquals(2 * one, pictures.used)
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            assertTrue(first.isRecycled)
            assertEquals(one, pictures.used)
        } finally {
            org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        }
    }

    @Test fun backBeforeTheCopyFinishesReusesTheSharpPhoto() = page(3, room = 1) { scroll, rows ->
        start(rows)
        val first = rows[0].now!!
        val second = rows[1].now!!
        whileCopying(first) {
            scroll.to(2)
            until("last is sharp") { rows[2].sharp }
            scroll.to(0)
            until("the first has the room back") { !rows[2].sharp }
            assertSame(first, rows[0].now)
            assertSame(second, rows[1].now)
        }
        until("only the first remains") { rows[0].sized.picturesForTests.used == first.allocationByteCount * 2L }
        assertSame(first, rows[0].now)
        assertEquals(1, rows[0].all.size)
        draws(scroll, rows)
    }

    @Test fun backWhenTheCopyArrivesBeforeTheNextLook() = page(3, room = 1) { scroll, rows ->
        start(rows)
        val first = rows[0].now!!
        whileCopying(first) {
            scroll.to(2)
            until("last is sharp") { rows[2].sharp }
            scroll.to(0)
        }
        finishCopy { !rows[0].sharp || !rows[2].sharp }
        assertSame(first, rows[0].now)
        assertEquals(1, rows[0].all.size)
    }

    @Test fun removingThePictureWakesTheNextWithoutAScroll() = page(2, room = 1) { _, rows ->
        start(rows)
        assertFalse(rows[1].sharp)
        rows[0].sized.clear()
        until("room after clear") { rows[1].sharp }
    }

    @Test fun detachingTheOwnerWakesTheNextWithoutAScroll() = page(2, room = 1) { scroll, rows ->
        start(rows)
        assertFalse(rows[1].sharp)
        val column = scroll.getChildAt(0) as LinearLayout
        column.suppressLayout(true)
        column.removeView(rows[0].view)
        until("room after detach") { rows[1].sharp }
    }

    @Test fun onlyThePhotoOffScreenWaitsForTheCopy() = page(4, room = 2) { scroll, rows ->
        start(rows)
        // One space is free before the visible request starts. The prefetch must leave it for that request.
        rows[1].sized.clear()
        rows[1].view.setImageDrawable(null)
        whileCopying(rows[0].now!!) {
            scroll.to(3)
            until("the last is sharp while the first is still held") { rows[3].sharp }
            turn(10)
            assertFalse(rows[2].sharp)
        }
        until("room for the next one without another scroll") { rows[2].sharp }
    }

    @Test fun afterAFailedCopyThePageRecoversWithoutAnotherScroll() = recoverAfter(OutOfMemoryError("test"))

    @Test fun aRejectedResizeDoesNotBlockPrefetch() = recoverAfter(IllegalArgumentException("test"))

    private fun recoverAfter(failure: Throwable) = page(5, room = 1) { scroll, rows ->
        start(rows)
        val pictures = rows[0].sized.picturesForTests
        val first = rows[0].now!!
        val make = SizedPicture.shrink
        try {
            SizedPicture.shrink = { from, w, h -> if (from === first) throw failure else make(from, w, h) }
            scroll.to(2)
            until("the failed copy released its source") { pictures.tight && !pictures.releasing }
            scroll.to(4)
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            assertFalse(rows[4].sharp)
        } finally {
            SizedPicture.shrink = make
        }
        ShadowLooper.idleMainLooper(BigPictures.TIGHT_MS, TimeUnit.MILLISECONDS)
        until("last alone, no new scroll") { rows[4].sharp && rows.count { it.sharp } == 1 }
        draws(scroll, rows)
        rows[4].sized.clear()
        until("prefetch resumed") { rows[3].sharp }
    }

    @Test fun aFastScrollUpAndDownNeverShowsAFreedOne() = page(12, room = 2) { scroll, rows ->
        val start = System.nanoTime()
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 20 * i)) }
        until("all are there") { rows.all { it.now != null } }
        val before = SharpPictures.freed
        for (round in 0..2) for (at in (0..11) + (11 downTo 0)) {
            scroll.to(at)
            turn(if (round == 1) 5 else 1)
            draws(scroll, rows)
        }
        val pictures = rows[0].sized.picturesForTests
        until("sharp on screen, copies and their frames finished") {
            rows[0].sharp && ImageLoads.startedSince(start) == 0 && !pictures.releasing
        }
        assertTrue("they were freed on the way", SharpPictures.freed - before > 4)
        val alive = rows.flatMap { it.all }.distinctBy { System.identityHashCode(it) }.filter { it.width == 1440 && !it.isRecycled }
        assertTrue("no more than there's room for: ${alive.size}", alive.size <= 2)
        draws(scroll, rows)
    }

    /** In a fade or on a hardware layer it isn't freed by hand; a view that has a freed one draws nothing. */
    @Test fun oneThatMayStillBeDrawnIsLeftAlone() = page(4, room = 1) { scroll, rows ->
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 40 * i)) }
        until("the first is sharp") { rows[0].sharp }
        val first = rows[0].now!!
        rows[0].view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        scroll.to(3)
        until("it gave way") { !rows[0].sharp }
        turn(10)
        assertFalse("the collector's", first.isRecycled)
        val bitmap = Bitmap.createBitmap(1440, 100, Bitmap.Config.ARGB_8888)
        rows[1].view.setImageBitmap(bitmap)
        bitmap.recycle()
        rows[1].view.draw(Canvas(Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)))
    }

    /** A card that's always a little see-through, by a theme or card_mod, isn't in a fade: its photo is freed as any other's. */
    @Test fun aCardWithAFixedOpacityFreesItsPhoto() = page(4, room = 1) { scroll, rows ->
        rows[0].view.alpha = 0.6f
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 40 * i)) }
        until("the first is sharp") { rows[0].sharp && rows.all { it.now != null } }
        val first = rows[0].now!!
        scroll.to(3)
        until("it gave way") { !rows[0].sharp }
        until("freed") { first.isRecycled }
        draws(scroll, rows)
    }

    /** One in the middle of a fade, more or less see-through in each frame, is left to the collector. */
    @Test fun aFadingCardsPhotoIsLeftAlone() = page(4, room = 1) { scroll, rows ->
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 40 * i)) }
        until("the first is sharp") { rows[0].sharp && rows.all { it.now != null } }
        val first = rows[0].now!!
        // Frames come with the clock here: one that asks for the next would go on for ever otherwise.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(15))
        try {
            val frames = android.view.Choreographer.getInstance()
            var left = 2_000
            fun fade() { if (left-- > 0) { rows[0].view.alpha *= 0.9995f; frames.postFrameCallback { fade() } } }
            fade()
            scroll.to(3)
            until("it gave way") { !rows[0].sharp }
            turn(10)
            assertTrue("still fading", left > 0)
        } finally {
            org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        }
        assertFalse("the collector's", first.isRecycled)
    }

    /**
     * A photo through two filter steps is shown as a picture of its own, so its view doesn't have the sharp one. The address changes while
     * a small copy is on its way: the sharp one stays until the next is shown, and the filter still has something to work on.
     */
    @Test fun aFilteredPhotoIsKeptWhileAnotherLoads() = page(4, room = 1) { scroll, rows ->
        val filtered = CssFilteredImage(rows[0].view).apply { steps = CssFilter.steps("grayscale(100%) brightness(80%)") }
        assertEquals(2, filtered.steps.size)
        var source: Bitmap? = null
        val first = rows[0].sized
        first.load(photo(0xFF402010.toInt())) { b -> if (b != null) { source = b; filtered.show(b) } }
        rows.drop(1).forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 40 * i)) }
        until("sharp, and filtered") { source?.width == 1440 && rows[0].now != null && rows.drop(1).all { it.now != null } }
        val sharp = source!!
        assertTrue("the view has the filtered one", rows[0].now !== sharp)
        // The small copy waits; meanwhile another address, which never answers.
        val make = SizedPicture.shrink
        val go = java.util.concurrent.CountDownLatch(1)
        VitroImageCache.clear()
        try {
            SizedPicture.shrink = { from, w, h -> go.await(5, TimeUnit.SECONDS); make(from, w, h) }
            scroll.to(3)
            turn(10)
            first.load("http://192.0.2.1:9/never.jpg") { }
            go.countDown()
            turn(20)
        } finally { SizedPicture.shrink = make }
        assertFalse("still in use", sharp.isRecycled)
        filtered.steps = CssFilter.steps("grayscale(100%) brightness(50%)")
        assertTrue("the picture is still there", rows[0].now != null)
        draws(scroll, rows)
    }

    /**
     * With no memory for a small copy the sharp one stays and still counts. The next one may be on its way by then, but no more are read
     * sharp on top of them, wherever the page goes. They go once there's memory.
     */
    @Test fun oneThatCantBeMadeSmallStillCounts() = page(6, room = 1) { scroll, rows ->
        rows.forEachIndexed { i, r -> r.load(photo(0xFF000000.toInt() + 40 * i)) }
        until("the first is sharp") { rows[0].sharp && rows.all { it.now != null } }
        turn(10)
        val pictures = rows[0].sized.picturesForTests
        val one = pictures.used
        assertEquals("one", 1, rows.count { it.sharp })
        val make = SizedPicture.shrink
        VitroImageCache.clear()
        try {
            var tried = 0
            SizedPicture.shrink = { _, _, _ -> tried++; throw OutOfMemoryError("test") }
            for (at in listOf(3, 5, 4, 2, 5)) { scroll.to(at); turn(15) }
            assertTrue("a small copy was tried", tried > 0)
            val sharp = rows.count { it.sharp }
            assertTrue("the first stays", rows[0].sharp && !rows[0].now!!.isRecycled)
            assertTrue("at most one more: $sharp", sharp <= 2)
            assertEquals("each counts", sharp * one, pictures.used)
        } finally { SizedPicture.shrink = make }
        ShadowLooper.idleMainLooper(BigPictures.TIGHT_MS, TimeUnit.MILLISECONDS)
        until("the last alone is sharp, once there's memory") { scroll.to(5); turn(5); rows.map { it.sharp } == List(6) { it == 5 } }
        until("the old ones passed their last frame") { !pictures.releasing }
        assertEquals(one, pictures.used)
        draws(scroll, rows)
    }

    /** A theme change builds the cards again: the old ones go, the new ones show the same photos. */
    @Test fun cardsBuiltAgainShowTheSamePhotos() = page(4, room = 2) { scroll, rows ->
        val urls = List(4) { photo(0xFF000000.toInt() + 40 * it) }
        rows.forEachIndexed { i, r -> r.load(urls[i]) }
        until("two are sharp") { rows[0].sharp && rows[1].sharp }
        val column = scroll.getChildAt(0) as LinearLayout
        column.removeAllViews()
        val again = rows.map { old -> PhotoView(old.view.context).let { v -> Row(v, SizedPicture(testContext(v.context as Activity, EntityStore()), v) { PictureBox(v.width, v.height, fills = true, most = 1440) }) } }
        for (r in again) column.addView(r.view, LinearLayout.LayoutParams(MATCH_PARENT, 720))
        lay(scroll)
        again.forEachIndexed { i, r -> r.load(urls[i]) }
        rows.forEach { it.sized.clear() }
        until("sharp again") { again[0].sharp && again[1].sharp }
        turn(10)
        draws(scroll, again)
        assertEquals(1440, again[0].now!!.width)
    }
}
