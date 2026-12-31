/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * A waiting page takes memory itself, so there's less of it free once it's built, and more again once it's gone: 21 MB for a
 * typical page and 45 for a heavy one on the S1, of which the preparer reckons only a part.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class PreparedPageRestTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val built = mutableListOf<Int>()
    private var spareMb = 0L

    /** [backAfterMs]: how long the memory of a page that went is still in use. */
    private fun page(cards: List<Int>, eachTakesMb: Long = 0, backAfterMs: Long = 0): VitroView {
        val owner = VitroView(activity, EntityStore(), Color.BLACK)
        owner.useTestSession()
        owner.resourcesList = emptyList()
        owner.idlePreparer.runWarmup = { it() }
        var waiting = emptySet<Int>()
        val backAt = mutableListOf<Long>()
        owner.idlePreparer.memoryInfo = {
            val now = SystemClock.uptimeMillis()
            for (gone in waiting - owner.viewCache.preparedViews) backAt += now + backAfterMs
            waiting = owner.viewCache.preparedViews.toSet()
            val spare = spareMb - eachTakesMb * (waiting.size + backAt.count { it > now })
            IdleViewPreparer.MemorySnapshot((128 + spare) shl 20, 128L shl 20, 2_048L shl 20, false)
        }
        built.clear()
        owner.idlePreparer.onTiming = { phase, index, _ -> if (phase == "buildView") built += index }
        activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
        owner.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        owner.layout(0, 0, 1024, 600)
        val views = cards.mapIndexed { i, count -> """{"path":"p$i","cards":[${(1..count).joinToString { n -> """{"type":"markdown","content":"$i $n"}""" }}]}""" }
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[${views.joinToString()}]}""")), "p0")
        return owner
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    /** Somebody scrolls now and then: each time the preparer looks whether there's something to do. */
    private fun inUse(owner: VitroView, minutes: Int) = repeat(minutes * 12) {
        owner.idlePreparer.onUserActivity()
        idle(5_000)
    }

    private fun rests(spare: Long, eachTakesMb: Long, backAfterMs: Long) {
        spareMb = spare
        val case = "$spare MB to spare, $eachTakesMb a page, back after $backAfterMs ms"
        val owner = page(List(7) { 5 }, eachTakesMb, backAfterMs)
        inUse(owner, minutes = 2)
        val soon = built.toList()
        assertTrue("$case: built $soon", soon.groupingBy { it }.eachCount().values.all { it <= 2 })
        inUse(owner, minutes = 4)
        assertEquals("$case: built once it had settled", emptyList<Int>(), built.drop(soon.size))
        assertFalse("$case: still at it", owner.idlePreparer.isScheduled)
    }

    /** Wherever the free memory ends up, the panel comes to rest. */
    @Test fun aSmallPageIsNotBuiltOverAndOver() {
        for (spare in 16L..120L step 4) rests(spare, eachTakesMb = 2, backAfterMs = 0)
    }

    @Test fun aTypicalPageIsNotBuiltOverAndOver() {
        for (spare in 16L..260L step 4) rests(spare, eachTakesMb = 21, backAfterMs = 0)
    }

    @Test fun aHeavyPageIsNotBuiltOverAndOver() {
        for (spare in 16L..380L step 4) rests(spare, eachTakesMb = 45, backAfterMs = 0)
    }

    /** What a page took may be free only after a while. */
    @Test fun aPageWhoseMemoryComesBackLateIsNotBuiltOverAndOver() {
        for (takes in listOf(21L, 45L)) for (spare in 16L..260L step 12) rests(spare, takes, backAfterMs = 4_000)
    }

    /** The second page is too large beside the first one, not by itself. */
    @Test fun aPageThatDidNotFitBesideAnotherWaitsOnceThatIsGone() {
        spareMb = 64
        val owner = page(listOf(1, 5, 150))
        inUse(owner, minutes = 1)
        assertEquals("built $built", listOf(1, 2), built)
        assertEquals("fits beside the first", setOf(1), owner.viewCache.preparedViews.toSet())
        owner.navigateToView("p1")
        inUse(owner, minutes = 1)
        assertEquals("built $built", listOf(1, 2, 2), built)
        assertEquals(setOf(2), owner.viewCache.preparedViews.toSet())
        val size = owner.viewCache.preparedBytes.getValue(2) shr 20
        assertTrue("$size MB of 16, 4 of them for the first", size in 12..15)
    }

    /** Memory that was short for a moment, just as the page was built, says nothing about the page for good. */
    @Test fun aPageThatDidNotFitIsTriedAgainLater() {
        spareMb = 64
        val owner = page(listOf(1, 5))
        val count = owner.idlePreparer.onTiming
        owner.idlePreparer.onTiming = { phase, index, ns ->
            count?.invoke(phase, index, ns)
            if (phase == "buildView" && built.size == 1) spareMb = 0
        }
        inUse(owner, minutes = 1)
        spareMb = 64
        inUse(owner, minutes = 1)
        assertEquals("no more room than it had", listOf(1), built)
        idle(61 * 60_000L)
        inUse(owner, minutes = 1)
        assertEquals(listOf(1, 1), built)
        assertEquals(setOf(1), owner.viewCache.preparedViews.toSet())
    }
}
