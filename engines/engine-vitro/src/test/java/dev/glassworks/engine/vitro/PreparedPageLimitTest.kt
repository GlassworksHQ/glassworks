/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** How many pages wait: above 1.2 GB what they take together decides, up to six of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class PreparedPageLimitTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val built = mutableListOf<Int>()

    /** Android's free memory above its threshold, in MiB. A quarter of it may go to waiting pages. */
    private var spare = 1_024L

    private fun page(totalMb: Long, views: List<String>): VitroView {
        val owner = VitroView(activity, EntityStore(), Color.BLACK).apply {
            useTestSession()
            resourcesList = emptyList()
            idlePreparer.runWarmup = { it() }
            idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot((128 + spare) shl 20, 128L shl 20, totalMb shl 20, false) }
            idlePreparer.onTiming = { phase, index, _ -> if (phase == "buildView") built += index }
        }
        activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
        owner.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        owner.layout(0, 0, 1024, 600)
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[${views.joinToString()}]}""")), "home")
        return owner
    }

    private fun link(path: String) = """{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/$path"}}"""
    private fun view(path: String, cards: Int, subview: Boolean = true, links: List<String> = emptyList()): String {
        val all = links.map(::link) + (1..cards).map { """{"type":"markdown","content":"$path $it"}""" }
        return """{"path":"$path","subview":$subview,"cards":[${all.joinToString()}]}"""
    }

    /** Home with a link to each page of [sizes] cards: pages 1, 2, 3 and so on. */
    private fun linked(totalMb: Long, vararg sizes: Int): VitroView {
        val names = sizes.indices.map { "p${it + 1}" }
        return page(totalMb, listOf(view("home", 0, subview = false, links = names)) + names.mapIndexed { i, name -> view(name, sizes[i]) })
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private val VitroView.waiting get() = viewCache.preparedViews.toSortedSet().toList()
    private val VitroView.bytes get() = viewCache.preparedViews.sumOf { idlePreparer.estimateTreeBytes(it) }

    /** Home opens again and is left alone, with what [spare] is now: that's when the waiting pages are checked. */
    private fun VitroView.rest() {
        idlePreparer.onNavigate(0, inPlace = false)
        idlePreparer.onViewFinished(0)
        idle(15_000)
        assertFalse(idlePreparer.isScheduled)
    }

    @Test fun sixPagesWaitUnderTheCap() {
        for ((total, cap) in listOf(2_048L to 64L, 4_096L to 90L)) {
            val owner = linked(total, 20, 50, 20, 50, 20, 20, 20, 20)
            idle(20_000)
            assertEquals("$total MB", (1..6).toList(), owner.waiting)
            assertTrue("$total MB: ${owner.bytes}", owner.bytes <= cap shl 20)
            assertFalse(owner.idlePreparer.isScheduled)
        }
    }

    @Test fun oneGigabyteStaysAtTwo() {
        val owner = linked(1_024L, 5, 5, 5, 5)
        idle(20_000)
        assertEquals(listOf(1, 2), owner.waiting)
        assertEquals(IdleViewPreparer.Budget(2, 32L shl 20), owner.idlePreparer.currentBudget())
    }

    /** The first link leads to a page as large as three others: it's prepared, and fewer wait beside it. */
    @Test fun aBigPageFirstLeavesRoomForFewer() {
        spare = 4 * 28
        val owner = linked(2_048L, 150, 5, 5, 5, 5, 5, 5)
        idle(20_000)
        val big = owner.idlePreparer.estimateTreeBytes(1)
        assertTrue("$big", big > 3 * IdleViewPreparer.MIN_VIEW_BYTES)
        assertTrue("the likeliest page isn't left out for being big: ${owner.waiting}", 1 in owner.viewCache.preparedViews)
        assertEquals("in their order, none skipped", (1..owner.waiting.size).toList(), owner.waiting)
        assertTrue("${owner.waiting}", owner.waiting.size in 2..5)
        assertTrue(owner.bytes <= 28L shl 20)
        assertTrue("no room for one more", owner.bytes + IdleViewPreparer.MIN_VIEW_BYTES > 28L shl 20)
        built.clear()
        repeat(3) { owner.rest() }
        assertEquals("and nothing is tried over and over", emptyList<Int>(), built)
    }

    /** One that doesn't fit beside the others leaves its place to the next, and is built only once. */
    @Test fun aBigPageLaterMakesRoomForTheNextOnes() {
        spare = 4 * 26
        val owner = linked(2_048L, 5, 5, 5, 5, 150, 5, 5)
        idle(20_000)
        assertEquals(listOf(1, 2, 3, 4, 6, 7), owner.waiting)
        assertEquals(1, built.count { it == 5 })
        built.clear()
        repeat(3) { owner.rest() }
        assertEquals(emptyList<Int>(), built)
    }

    @Test fun withLessMemoryTheLeastLikelyGoesFirstAndComesBackLast() {
        val owner = linked(2_048L, 5, 5, 5, 5, 5, 5)
        idle(20_000)
        val trees = (1..6).associateWith { owner.viewCache.getValue(it) }
        for (left in 5 downTo 1) {
            spare = 16L * left
            owner.rest()
            assertEquals("$left fit", (1..left).toList(), owner.waiting)
            for (i in 1..left) assertSame(trees[i], owner.viewCache[i])
        }
        built.clear()
        spare = 1_024
        owner.rest()
        assertEquals((1..6).toList(), owner.waiting)
        assertEquals((2..6).toList(), built)
        assertSame(trees[1], owner.viewCache[1])
    }

    /** Six tabs wait. The page opened next links to two subviews: they take the places of the two tabs farthest away. */
    @Test fun linkedPagesTakeThePlaceOfTheFarthestTabs() {
        val tabs = (2..8).map { view("t$it", 5, subview = false) }
        val owner = page(
            2_048L,
            listOf(view("home", 5, subview = false), view("hub", 5, subview = false, links = listOf("s1", "s2"))) +
                tabs + listOf(view("s1", 5), view("s2", 5)),
        )
        idle(20_000)
        assertEquals((1..6).toList(), owner.waiting)
        val home = owner.viewCache.getValue(0)
        val near = (2..5).associateWith { owner.viewCache.getValue(it) }
        owner.navigateToView("hub")
        idle(20_000)
        assertEquals(listOf(2, 3, 4, 5, 9, 10), owner.waiting)
        for ((index, tree) in near) assertSame(tree, owner.viewCache[index])
        assertSame("a visited page stays", home, owner.viewCache[0])
    }
}
