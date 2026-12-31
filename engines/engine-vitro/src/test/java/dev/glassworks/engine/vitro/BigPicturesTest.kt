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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private fun page(limit: Long? = null, session: dev.glassworks.engine.vitro.ui.VitroSession = testSession(), check: (scroll: ScrollView, rows: List<SizedPicture>) -> Unit) = Robolectric.buildActivity(Activity::class.java).also { it.get().setTheme(android.R.style.Theme_Black_NoTitleBar) }.setup().use { a ->
        // A tablet's memory: room for all of them.
        val memory = android.app.ActivityManager.MemoryInfo().apply { totalMem = 7_800 * mb }
        org.robolectric.Shadows.shadowOf(a.get().getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).setMemoryInfo(memory)
        val ctx = testContext(a.get(), EntityStore(), session = session)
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

    @Test fun aRefusedReservationKeepsTheOriginalCharge() = page { _, rows ->
        val pictures = BigPictures(4 * mb)
        assertTrue(pictures.reserveFull(rows[0], null, mb))
        assertFalse(pictures.reserveFull(rows[0], null, 3 * mb))
        assertTrue(pictures.isReserved(rows[0]))
        assertFalse(pictures.canTakeFull(rows[1], null, 2 * mb))
    }

    @Test fun releasingAnotherCardsReservationWakesTheDullPhoto() = roomReturns(false)

    @Test fun aCoverAnswerWakesTheDullPhoto() = roomReturns(true)

    private fun roomReturns(cover: Boolean) = page(limit = 10 * mb) { _, rows ->
        val pictures = rows[0].picturesForTests
        var shown: Bitmap? = null
        rows[0].load(planPng) { shown = it }
        until { shown != null }
        val other = rows[1]
        pictures.drop(rows[0])
        if (cover) {
            assertTrue(pictures.hold(other, photo()) {})
            pictures.drop(other, keepCover = true)
        } else {
            assertTrue(pictures.reserveFull(other, null, mb))
        }
        val copy = shown!!.copy(Bitmap.Config.RGB_565, false)!!
        dev.glassworks.engine.vitro.ui.VitroImageCache.forgetSharp(shown!!)
        shown = copy
        assertTrue(pictures.hold(rows[0], copy) {})
        pictures.dimmed(rows[0], copy) {}
        pass(1500)
        assertEquals(Bitmap.Config.RGB_565, shown?.config)
        if (cover) pictures.coverAnswered(other) else pictures.releaseFull(other)
        until { shown?.config == Bitmap.Config.ARGB_8888 }
        assertEquals(Bitmap.Config.ARGB_8888, shown?.config)
    }

    @Test fun aFailedRestoreDoesNotWakeItselfForever() = served(12 * mb) { _, rows ->
        val pictures = rows[0].picturesForTests
        var shown: Bitmap? = null
        rows[0].load("/missing-later.png") { shown = it }
        until { shown != null }
        file = ByteArray(0)
        val copy = shown!!.copy(Bitmap.Config.RGB_565, false)!!
        dev.glassworks.engine.vitro.ui.VitroImageCache.forgetSharp(shown!!)
        shown = copy
        pictures.dimmed(rows[0], copy) {}
        fun reading() = org.robolectric.util.ReflectionHelpers.getField<SizedPicture?>(pictures, "reading")
        // The restore and its one retry, a minute later, however long the server takes for each.
        until { org.robolectric.shadows.ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS); attempts.get() >= 3 }
        until { reading() == null }
        repeat(4) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper(61, TimeUnit.SECONDS)
            // One more would be on its way now, whether or not it has reached the server.
            assertNull("no more retries", reading())
            pass(1500)
        }
        assertEquals("initial load and one retry after the failed restore", 3, attempts.get())
    }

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

    /** Two cards with one plan, one of which had no memory for a small copy: that one goes on showing it in full color, so it counts for all of it. */
    @Test fun aPlanThatOneCardKeepsCountsInFull() = page { _, rows ->
        val pictures = BigPictures(5 * mb)
        val plan = Bitmap.createBitmap(1024, 512, Bitmap.Config.ARGB_8888) // 2 MB
        assertTrue(pictures.hold(rows[0], plan, dim = {}) {})
        pictures.keep(rows[1], plan) {}
        assertFalse("no room for a photo beside it", pictures.hold(rows[2], photo()) {})
        assertEquals(4 * mb, pictures.used)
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
        // From dark to light: a flat one would be in full color.
        val photo = Bitmap.createBitmap(IntArray(1920 * 1080) { (it / 1920 / 5).let { c -> android.graphics.Color.rgb(c, c, 40) } }, 1920, 1080, Bitmap.Config.ARGB_8888)
        "data:image/jpeg;base64," + java.io.ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray().let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
    }

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) { org.robolectric.shadows.ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(5) }
    }

    /** On screen and within a screen of it a photo is sharp at once; farther down it's small until the page comes near. */
    @Test fun aPhotoFarDownIsSharpOnceThePageIsNear() = page(limit = 48 * mb) { scroll, rows ->
        // Three data URLs each reserve a 1440 × 1440 bitmap before the aspect is known, plus their GPU copies.
        // At 32 MiB the third can deliver twice at 1440 px as it gains color. Test distance alone here.
        val seen = List(rows.size) { ArrayList<Int>() }
        rows.forEachIndexed { i, row -> row.load(large) { b -> seen[i] += b!!.width } }
        until { seen.all { it.isNotEmpty() } }
        assertEquals("read once each", listOf(listOf(1440), listOf(1440), listOf(1440), listOf(480), listOf(480), listOf(480)), seen.map { it.toList() })
        scroll.scrollTo(0, 2 * 720)
        // The window tells its listeners on its next frame, which a test has none of.
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
        until { seen[3].size == 2 && seen[4].size == 2 }
        assertEquals("the next two are sharp now, with the small one shown meanwhile", listOf(listOf(480, 1440), listOf(480, 1440), listOf(480)), seen.drop(3).map { it.toList() })
        assertEquals("the ones above stayed sharp without dropping to small", listOf(listOf(1440), listOf(1440), listOf(1440)), seen.take(3))
    }

    /** Same data: URI across multiple cards is never shared in cache; scrolling near must not over-reserve full color and dim the newly sharpened cards. */
    @Test fun dataUriPrefetchDoesNotOversubscribeOrDeliverTwiceWhenSettled() = page { scroll, rows ->
        val pictures = rows[0].picturesForTests
        val seen = List(rows.size) { ArrayList<Int>() }
        rows.forEachIndexed { i, row -> row.load(large) { b -> seen[i] += b!!.width } }
        until { seen.all { it.isNotEmpty() } && !pictures.releasing }
        scroll.scrollTo(0, 2 * 720)
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
        until { seen[3].size >= 2 && seen[4].size >= 2 && !pictures.releasing }
        // Advance main looper so any posted dim() callback runs deterministically (matching a slower CI runner).
        repeat(5) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            until { !pictures.releasing }
        }
        assertEquals("each newly near data: photo delivers once at 1440 without dimming", listOf(listOf(480, 1440), listOf(480, 1440), listOf(480)), seen.drop(3).map { it.toList() })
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

    private val planPng: String by lazy {
        val plan = Bitmap.createBitmap(IntArray(1920 * 1080) { if (it % 1920 % 480 < 8) WALL else ROOM }, 1920, 1080, Bitmap.Config.ARGB_8888).also { it.setHasAlpha(false) }
        "data:image/png;base64," + java.io.ByteArrayOutputStream().also { plan.compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray().let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
    }

    private fun planSvg(ground: String) = "data:image/svg+xml;base64," + android.util.Base64.encodeToString(
        """<svg xmlns="http://www.w3.org/2000/svg" width="1920" height="1080" viewBox="0 0 1920 1080">$ground<rect x="300" y="100" width="8" height="800" fill="#c8cdd2"/></svg>""".toByteArray(), android.util.Base64.NO_WRAP,
    )

    private fun ScrollView.goTo(row: Int) {
        scrollTo(0, row * 720)
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(viewTreeObserver, "dispatchOnScrollChanged")
    }

    private fun pass(ms: Long) = repeat((ms / 50).toInt()) { org.robolectric.shadows.ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(2) }

    private fun Bitmap.at() = Triple(width, config, getPixel(700, 400))

    /** Room for a plan in full color, or for the two at 16 bits: the plan does without its colors while a photo is near, and both stay sharp. */
    @Test fun aPlanGivesUpItsColorsForAPhotoAndHasThemBack() {
        val inside = """<rect width="1920" height="1080" fill="#1e242c"/>"""
        for (plan in listOf(planPng, planSvg(inside))) page(limit = 10 * mb) { scroll, rows ->
            val plans = ArrayList<Bitmap>()
            var photo: Bitmap? = null
            rows[0].load(plan) { plans += it!! }
            rows[4].load(large) { photo = it }
            until { plans.isNotEmpty() && photo != null }
            pass(1_500)
            assertEquals("in full color, exactly", Triple(1440, Bitmap.Config.ARGB_8888, ROOM), plans.last().at())
            assertEquals(480, photo!!.width)

            scroll.goTo(2)
            until { photo!!.width == 1440 && plans.last().config == Bitmap.Config.RGB_565 && !rows[0].picturesForTests.releasing }
            assertEquals("the photo is sharp", 1440, photo!!.width)
            assertEquals("and so is the plan", 1440 to Bitmap.Config.RGB_565, plans.last().run { width to config })
            assertTrue(rows[0].picturesForTests.used <= 10 * mb)
            val shown = plans.size
            pass(5_000)
            assertEquals("no room for its colors: nothing's read", shown, plans.size)

            // The page goes on moving a little: no colors yet, though there's room.
            until { scroll.goTo(0); photo!!.width == 480 }
            repeat(8) { pass(500); scroll.goTo(0) }
            assertEquals("the photo went back", 480, photo!!.width)
            assertEquals("not while somebody scrolls", shown, plans.size)
            until { plans.size > shown }
            assertEquals("its colors are back", Triple(1440, Bitmap.Config.ARGB_8888, ROOM), plans.last().at())
            pass(5_000)
            assertEquals("once", shown + 1, plans.size)
            assertTrue("none was a small copy", plans.all { it.width == 1440 })
        }
    }

    /** A panel with 1 GB: a plan as wide as the screen is sharp in 16 bits, and stays so. */
    @Test fun aPlanThatNeverFitsInFullColorIsSharpAllTheSame() = page(limit = 8 * mb) { _, rows ->
        val seen = ArrayList<Bitmap>()
        rows[0].load(planPng) { seen += it!! }
        until { seen.lastOrNull()?.config == Bitmap.Config.RGB_565 }
        pass(5_000)
        assertEquals(1440 to Bitmap.Config.RGB_565, seen.last().run { width to config })
        assertTrue("not again and again: ${seen.size}", seen.size <= 2)
    }

    /** Serves [file] now, and what it's set to later. */
    private val attempts = java.util.concurrent.atomic.AtomicInteger()
    private var file = ByteArray(0)
    private fun served(limit: Long, check: (ScrollView, List<SizedPicture>) -> Unit) {
        file = android.util.Base64.decode(planPng.substringAfter(','), android.util.Base64.DEFAULT)
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex -> attempts.incrementAndGet(); val body = file; ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
            start()
        }
        try { page(limit, testSession(haBase = "http://127.0.0.1:${server.address.port}", accessToken = { "test-token" }), check) } finally { server.stop(0) }
    }

    /** What a picture of 1440 x 810 counts for, in 16 bits. */
    private val pale = 2 * 2 * 1440L * 810

    @Test fun aPageAtRestTriesAnUnknownBoxOnceMore() {
        for (back in listOf(true, false)) page(limit = 10 * mb) { scroll, rows ->
            val ctx = org.robolectric.util.ReflectionHelpers.getField<dev.glassworks.engine.vitro.ui.VitroCardContext>(rows[0], "ctx")
            var known = true
            var missed = 0
            val owner = SizedPicture(ctx, rows[0].view) {
                if (known) PictureBox(1440, 720, fills = true, most = 1440) else { missed++; null }
            }
            var plan: Bitmap? = null
            var photo: Bitmap? = null
            owner.load(planPng) { plan = it }
            rows[4].load(large) { photo = it }
            until { plan != null && photo != null }
            scroll.goTo(2)
            until { photo!!.width == 1440 && plan!!.config == Bitmap.Config.RGB_565 }
            known = false
            scroll.goTo(0)
            until { missed > 0 }
            pass(3_000)
            assertEquals(1, missed)
            known = back
            if (back) until { org.robolectric.shadows.ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS); plan!!.config == Bitmap.Config.ARGB_8888 }
            repeat(3) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper(61, TimeUnit.SECONDS)
                pass(2_000)
            }
            assertEquals(if (back) 1 else 2, missed)
            assertEquals(if (back) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565, plan!!.config)
        }
    }

    @Test fun anUnusedFullColorReadIsFreedButASharedOneStays() = page { _, rows ->
        var shown: Bitmap? = null
        rows[0].load(planPng) { shown = it }
        until { shown != null }
        var unused: Bitmap? = null
        assertTrue(rows[0].readAgain { full, _ -> unused = full })
        until { unused != null }
        pass(500)
        assertTrue(unused!!.isRecycled)
        assertFalse(shown!!.isRecycled)
    }

    @Test fun aPlanCountsInFullEvenBeforeTheWorkerStarts() = page(limit = 8 * mb) { _, rows ->
        var atDelivery = 0L
        rows[0].load(planPng) { if (atDelivery == 0L) atDelivery = rows[0].picturesForTests.used }
        until { atDelivery > 0 }
        pass(500)
        assertEquals(2 * pale, atDelivery)
    }

    @Test fun aPhotoWaitsForThePlanToReleaseItsOriginal() = page(limit = 10 * mb) { scroll, rows ->
        val original = SizedPicture.dimmer
        val release = CountDownLatch(1)
        var plan: Bitmap? = null
        var photo: Bitmap? = null
        val pictures = rows[0].picturesForTests
        try {
            SizedPicture.dimmer = { if (release.await(15, TimeUnit.SECONDS)) original(it) else null }
            rows[0].load(planPng) { plan = it }
            rows[4].load(large) { photo = it }
            until { plan != null && photo != null }
            scroll.goTo(2)
            until { pictures.releasing }
            assertTrue(pictures.releasing)
            assertEquals(480, photo!!.width)
            assertEquals(2 * pale, pictures.used)
        } finally {
            release.countDown()
            SizedPicture.dimmer = original
        }
        until { photo!!.width == 1440 }
        assertEquals(1440, photo!!.width)
        assertFalse(pictures.releasing)
    }

    @Test fun anInterruptedSharedSwapStillCountsTheOtherCopy() = served(10 * mb) { scroll, rows ->
        val pictures = rows[0].picturesForTests
        val seen = List(2) { ArrayList<Bitmap>() }
        for (i in 0..1) rows[i].load("/plan.png") {
            seen[i] += it!!
            if (seen[i].size == 3) pictures.keep(rows[5], photo()) {}
        }
        until { seen.all { it.isNotEmpty() } }
        var other: Bitmap? = null
        rows[4].load(large) { other = it }
        until { other != null }
        scroll.goTo(2)
        until { seen.all { it.size == 2 } && other!!.width == 1440 }
        scroll.goTo(0)
        until { seen.any { it.size == 3 } }
        assertEquals(listOf(2, 3), seen.map { it.size }.sorted())
        assertEquals(3 * pale + 2 * mb, pictures.used)
    }

    @Test fun aPngWithAnUnusedAlphaChannelStaysSharp() = page(limit = 8 * mb) { _, rows ->
        val png = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).apply { eraseColor(ROOM) }
        val bytes = java.io.ByteArrayOutputStream().also { png.compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray()
        assertEquals("RGBA file", 6, bytes[25].toInt())
        var plan: Bitmap? = null
        rows[0].load("data:image/png;base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)) { plan = it }
        // The full-color copy shows first. A busy machine takes a while to replace it.
        until { plan?.config == Bitmap.Config.RGB_565 }
        assertEquals(1440 to Bitmap.Config.RGB_565, plan!!.run { width to config })
    }

    @Test fun theFullPlanCountsUntilItsCopyArrives() = page(limit = 8 * mb) { _, rows ->
        val dimmer = SizedPicture.dimmer
        val release = CountDownLatch(1)
        val pictures = rows[0].picturesForTests
        var plan: Bitmap? = null
        try {
            SizedPicture.dimmer = { if (release.await(15, TimeUnit.SECONDS)) dimmer(it) else null }
            rows[0].load(planPng) { plan = it }
            until { pictures.releasing }
            assertTrue(pictures.releasing)
            assertEquals(Bitmap.Config.ARGB_8888, plan?.config)
            assertEquals(2 * pale, pictures.used)
        } finally {
            release.countDown()
            SizedPicture.dimmer = dimmer
        }
        until { !pictures.releasing }
        assertEquals(Bitmap.Config.RGB_565, plan?.config)
        assertEquals(pale, pictures.used)
    }

    /** The same plan twice, with room for it in full color but not for a copy beside it: they do without their colors together, and have them back together. */
    @Test fun aPlanInTwoCardsIsOnePicture() = served(10 * mb) { scroll, rows ->
        val seen = List(5) { ArrayList<Bitmap>() }
        for (i in listOf(0, 1)) rows[i].load("/plan.png") { seen[i] += it!! }
        until { seen[0].isNotEmpty() && seen[1].isNotEmpty() }
        assertTrue("one picture, in full color", seen[0].last() === seen[1].last())
        assertEquals(Bitmap.Config.ARGB_8888, seen[0].last().config)
        rows[4].load(large) { seen[4] += it!! }
        until { seen[4].isNotEmpty() }
        scroll.goTo(2)
        until { seen[4].last().width == 1440 }
        pass(500)
        assertEquals(listOf(1440, 1440, 1440), listOf(0, 1, 4).map { seen[it].last().width })
        assertTrue("one copy for both", seen[0].last() === seen[1].last())
        assertEquals(Bitmap.Config.RGB_565, seen[0].last().config)
        assertEquals(2 * pale, rows[0].picturesForTests.used)
        scroll.goTo(0)
        until { seen[0].last().config == Bitmap.Config.ARGB_8888 }
        assertTrue("both at once", seen[0].last() === seen[1].last())
        pass(5_000)
        assertEquals("for good: ${seen.map { it.size }}", listOf(3, 3), seen.take(2).map { it.size })
        assertTrue(seen[0].last() === seen[1].last())
        assertEquals(2 * pale, rows[0].picturesForTests.used)
    }

    /** No memory for the copy: the plan stays in full color, counts for all of it, and isn't asked again at once. Later it is. */
    @Test fun aPlanThatCantGiveUpItsColorsCountsInFull() {
        val before = SizedPicture.dimmer
        var asked = 0
        SizedPicture.dimmer = { asked++; null }
        try {
            page(limit = 10 * mb) { scroll, rows ->
                var plan: Bitmap? = null
                var photo: Bitmap? = null
                rows[0].load(planPng) { plan = it }
                rows[4].load(large) { photo = it }
                until { plan != null && photo != null }
                scroll.goTo(2)
                until { asked > 0 }
                pass(5_000)
                assertEquals(Triple(1440, Bitmap.Config.ARGB_8888, ROOM), plan!!.at())
                assertEquals("the photo waits for room", 480, photo!!.width)
                assertEquals("the plan's four bytes a pixel", 2 * pale, rows[0].picturesForTests.used)
                assertEquals("asked once", 1, asked)
                SizedPicture.dimmer = before
                scroll.goTo(0)
                pass(BigPictures.TIGHT_MS + 1_000)
                scroll.goTo(2)
                until { plan!!.config == Bitmap.Config.RGB_565 }
                assertEquals(1440 to Bitmap.Config.RGB_565, plan!!.run { width to config })
            }
        } finally {
            SizedPicture.dimmer = before
        }
    }

    /** The plan was replaced by a small one, or something else came in its place: the sharp one in 16 bits stays, and goes on counting. */
    @Test fun aSmallerPictureDoesntReplaceASharpOne() = served(10 * mb) { scroll, rows ->
        val plans = ArrayList<Bitmap>()
        var photo: Bitmap? = null
        rows[0].load("/plan.png") { plans += it!! }
        rows[4].load(large) { photo = it }
        until { plans.isNotEmpty() && photo != null }
        scroll.goTo(2)
        until { photo!!.width == 1440 && plans.last().config == Bitmap.Config.RGB_565 }
        file = java.io.ByteArrayOutputStream().also { Bitmap.createScaledBitmap(plans.first().let { if (it.isRecycled) plans.last() else it }, 480, 270, false).compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray()
        val before = attempts.get()
        scroll.goTo(0)
        // The smaller one has come, and the photo went back.
        until { attempts.get() > before && photo!!.width == 480 && !rows[0].picturesForTests.releasing }
        assertEquals("the smaller one was asked for", before + 1, attempts.get())
        pass(5_000)
        assertEquals(1440 to Bitmap.Config.RGB_565, plans.last().run { width to config })
        assertEquals("nothing else was shown", 2, plans.size)
        assertEquals(pale, rows[0].picturesForTests.used)
    }

    /** One plan in the page and one in a dialog over it, and one of them goes while somebody scrolls: the other doesn't get its colors in the middle of it. */
    @Test fun thePageHasToRestThoughAPlanInADialogWentMeanwhile() { for (gone in 0..1) restsAfter(gone) }

    private fun restsAfter(gone: Int) = page(limit = 10 * mb) { scroll, rows ->
        // A window of its own has its own queue.
        val view = View(scroll.context)
        val dialog = android.app.Dialog(scroll.context, android.R.style.Theme_Black_NoTitleBar).apply { setContentView(view); show() }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(view.isAttachedToWindow)
        view.rootView.run { measure(MeasureSpec.makeMeasureSpec(1440, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY)); layout(0, 0, 1440, 720) }
        val ctx = org.robolectric.util.ReflectionHelpers.getField<dev.glassworks.engine.vitro.ui.VitroCardContext>(rows[0], "ctx")
        val plans = listOf(rows[0], SizedPicture(ctx, view) { PictureBox(1440, 720, fills = true, most = 1440) })
        val stays = 1 - gone
        val seen = List(2) { ArrayList<Bitmap>() }
        plans[0].load(planPng) { it?.let(seen[0]::add) }
        plans[1].load(planSvg("<rect width=\"1920\" height=\"1080\" fill=\"#1e242c\"/>")) { it?.let(seen[1]::add) }
        until { seen.all { it.lastOrNull()?.config == Bitmap.Config.RGB_565 } && !plans[0].picturesForTests.releasing }
        assertEquals("no room for the colors of either", 2 * pale, plans[0].picturesForTests.used)
        val shown = seen[stays].size
        pass(500)
        plans[gone].clear()
        // Each new layout of the page, or scroll, starts the wait anew.
        repeat(8) {
            for (v in listOf(scroll, view)) org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(v.viewTreeObserver, "dispatchOnScrollChanged")
            pass(500)
        }
        assertEquals("$gone went: not while it moves", shown, seen[stays].size)
        until { seen[stays].size > shown }
        assertEquals("then it does", Bitmap.Config.ARGB_8888, seen[stays].last().config)
        dialog.dismiss()
    }

    /** A plan of another shape than its picture leaves see-through edges, so it needs its four bytes: with 1 GB there's no room for that. */
    @Test fun aPlanWithSeeThroughEdgesStaysSmallWithOneGb() = page(limit = 8 * mb) { _, rows ->
        val seen = ArrayList<Bitmap>()
        rows[0].load("data:image/svg+xml;base64," + android.util.Base64.encodeToString(
            """<svg xmlns="http://www.w3.org/2000/svg" width="1920" height="1080" viewBox="0 0 1000 1000"><rect width="1000" height="1000" fill="#1e242c"/></svg>""".toByteArray(), android.util.Base64.NO_WRAP,
        )) { seen += it!! }
        until { seen.isNotEmpty() }
        pass(3_000)
        assertTrue("${seen.last().width}", seen.last().width <= 720)
        assertTrue(seen.last().hasAlpha())
        assertTrue("not again and again: ${seen.size}", seen.size <= 2)
    }

    /** An SVG with nothing behind its walls can't do without its full color: 16 bits have no see-through. */
    @Test fun aSeeThroughPlanKeepsItsColors() = page(limit = 10 * mb) { _, rows ->
        val seen = ArrayList<Bitmap>()
        rows[0].load(planSvg("")) { seen += it!! }
        until { seen.isNotEmpty() }
        assertEquals(1440 to Bitmap.Config.ARGB_8888, seen.last().run { width to config })
        assertTrue(seen.last().hasAlpha())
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
        val one = 2 * 1440L * 810 * 4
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

    /** Nested scrollers: away() respects every enclosing ScrollView and the window, while near()/leftBehind() use the page scroller's height. */
    @Test fun nestedScrollerDistanceRespectsAllEnclosingScrollersAndPageScreenHeight() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val ctx = testContext(a.get(), EntityStore())
        // 1. Inner ScrollView inside a card 5 screens down the outer page ScrollView (picture visible in inner box, far off page).
        val outer = ScrollView(a.get())
        val pageCol = LinearLayout(a.get()).apply { orientation = LinearLayout.VERTICAL }
        val topInner = ScrollView(a.get())
        val topInnerCol = LinearLayout(a.get()).apply { orientation = LinearLayout.VERTICAL }
        val inTop = View(a.get())
        val belowTopInner = View(a.get())
        topInnerCol.addView(inTop, LinearLayout.LayoutParams(720, 100))
        topInnerCol.addView(View(a.get()), LinearLayout.LayoutParams(720, 200))
        topInnerCol.addView(belowTopInner, LinearLayout.LayoutParams(720, 100))
        topInner.addView(topInnerCol)
        pageCol.addView(topInner, LinearLayout.LayoutParams(720, 100))
        pageCol.addView(View(a.get()), LinearLayout.LayoutParams(720, 4000))
        val farInner = ScrollView(a.get())
        val farView = View(a.get())
        farInner.addView(farView, LinearLayout.LayoutParams(720, 120))
        pageCol.addView(farInner, LinearLayout.LayoutParams(720, 120))
        outer.addView(pageCol)
        a.get().setContentView(outer)
        outer.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 720, 800)
        }
        val boxOf: (View) -> (() -> PictureBox) = { v -> { PictureBox(v.width, v.height, true, 1440) } }
        val spInTop = SizedPicture(ctx, inTop, box = boxOf(inTop))
        val spBelowTopInner = SizedPicture(ctx, belowTopInner, box = boxOf(belowTopInner))
        val spFar = SizedPicture(ctx, farView, box = boxOf(farView))

        assertEquals("visible inside on-screen inner scroller", 0, spInTop.away())
        assertTrue("scrolled below 100px inner scroller is not 0 even though inside outer page", spBelowTopInner.away() > 0)
        assertEquals("exact distance below 100px inner scroller", 201, spBelowTopInner.away())
        assertTrue("near() uses the page scroller's height (~736 px), not the 100 px inner box", spBelowTopInner.near())
        assertFalse("not leftBehind at 201 px from a 736 px page", spBelowTopInner.leftBehind())
        assertTrue("visible inside inner scroller 5 screens down the outer page must stay far (${spFar.away()})", spFar.away() > 3000)
        assertFalse("far nested scroller picture is not near", spFar.near())
        assertTrue("far nested scroller picture is leftBehind", spFar.leftBehind())

        // 2. No ScrollView at all: distance and near/leftBehind measure against the window as before.
        val plain = LinearLayout(a.get()).apply { orientation = LinearLayout.VERTICAL }
        val vOn = View(a.get())
        val vOff = View(a.get())
        plain.addView(vOn, LinearLayout.LayoutParams(720, 200))
        plain.addView(View(a.get()), LinearLayout.LayoutParams(720, 2000))
        plain.addView(vOff, LinearLayout.LayoutParams(720, 200))
        a.get().setContentView(plain)
        plain.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 720, 800)
        }
        val spOn = SizedPicture(ctx, vOn, box = boxOf(vOn))
        val spOff = SizedPicture(ctx, vOff, box = boxOf(vOff))
        assertEquals(0, spOn.away())
        assertTrue(spOn.near())
        assertTrue("no ScrollView: off-window view stays far (${spOff.away()})", spOff.away() > 800)
        assertFalse(spOff.near())
        assertTrue(spOff.leftBehind())

        // 3. Zero-height unloaded view at the top edge of a ScrollView is on-screen (away() == 0), not 1 px above it.
        val zeroScroll = ScrollView(a.get())
        val zeroCol = LinearLayout(a.get()).apply { orientation = LinearLayout.VERTICAL }
        val topZero = View(a.get())
        val belowZero = View(a.get())
        zeroCol.addView(topZero, LinearLayout.LayoutParams(720, 0))
        zeroCol.addView(View(a.get()), LinearLayout.LayoutParams(720, 800))
        zeroCol.addView(belowZero, LinearLayout.LayoutParams(720, 0))
        zeroScroll.addView(zeroCol)
        a.get().setContentView(zeroScroll)
        zeroScroll.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 720, 800)
        }
        val spTopZero = SizedPicture(ctx, topZero, box = boxOf(topZero))
        val spBelowZero = SizedPicture(ctx, belowZero, box = boxOf(belowZero))
        assertEquals("0-height unloaded view at top of viewport is visible", 0, spTopZero.away())
        assertEquals("0-height view past viewport bottom keeps exact distance", 800 - zeroScroll.height + 1, spBelowZero.away())
        zeroScroll.scrollTo(0, 1)
        assertEquals("0-height view scrolled 1 px above viewport is 1 px off-screen", 1, spTopZero.away())
    }

    private companion object {
        val ROOM = 0xFF1E242C.toInt()
        val WALL = 0xFFC8CDD2.toInt()
    }
}
