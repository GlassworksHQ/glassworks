/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.ViewportCull
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.lang.management.ManagementFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DenseScrollTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val scroll = ScrollView(activity)
    private val cull = ViewportCull(scroll)
    private var hashes = 0
    private var reads = 0
    private var layers = 0

    private inner class Card : View(activity) {
        override fun equals(other: Any?): Boolean = this === other

        override fun hashCode(): Int {
            hashes++
            return super.hashCode()
        }

        override fun getTag(key: Int): Any? {
            if (key == R.id.vitro_cull_state) reads++
            return super.getTag(key)
        }

        override fun getLayerType(): Int {
            layers++
            return super.getLayerType()
        }
    }

    private fun grid() = HaGridLayout(activity, 1, 0, 0, false).apply { cullsChildren = true }

    private fun show(content: View) {
        scroll.addView(content)
        activity.setContentView(scroll, FrameLayout.LayoutParams(320, 256))
        ShadowLooper.idleMainLooper()
        assertEquals(256, scroll.height)
        cull.update()
    }

    @Test fun twoHundredCardsAreCheckedOnlyWhenAnEdgeCrossesTheirSection() {
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val cards = List(200) { Card() }
        for (section in cards.chunked(10)) {
            val grid = grid()
            for (card in section) grid.addView(card, HaGridLayout.LayoutParams(1, 64))
            content.addView(grid, 320, 640)
        }
        show(content)
        val end = 200 * 64 - scroll.height
        assertEquals(end, content.height - scroll.height)
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        fun sweep(): Long {
            var bytes = 0L
            for (y in 0..end step 16) {
                scroll.scrollTo(0, y)
                val before = bean.currentThreadAllocatedBytes
                cull.onScrolled()
                bytes += bean.currentThreadAllocatedBytes - before
            }
            return bytes
        }
        sweep()
        hashes = 0
        reads = 0
        val bytes = sweep()
        println("200 cards, 785 frames: $hashes hashes, $reads cull tag reads, $bytes bytes in culling")
        assertEquals(0, hashes)
        // Each of 200 cards crosses each edge once. Only its ten-card section needs another pass.
        assertTrue("tag reads: $reads", reads in 1..4_200)
        // Allow the runner's tracing and invalidations, but not even one boxed Int per card per frame.
        assertTrue("allocated $bytes bytes", bytes < 785 * 1_024)
        assertEquals(end, scroll.scrollY)
        val canvas = Canvas(Bitmap.createBitmap(320, 640, Bitmap.Config.ARGB_8888))
        reads = 0
        content.getChildAt(0).draw(canvas)
        assertEquals("an entirely skipped section draws no child", 0, reads)
        content.getChildAt(19).draw(canvas)
        assertTrue("the last section draws cards", reads > 0)
        // After the downward sweep the last six cards remain drawn. Track both edges
        // independently of the section cache through jumps and small reversals.
        val skipped = BooleanArray(cards.size) { it < cards.size - 6 }
        for (y in listOf(end, 385, 384, 383, 129, 128, 127, 0, 383, 416, 417, 385, end)) {
            scroll.scrollTo(0, y)
            cull.update()
            for ((i, card) in cards.withIndex()) {
                val margin = if (skipped[i]) 96 else 128
                skipped[i] = (i + 1) * 64 <= y - margin || i * 64 >= y + 256 + margin
                assertEquals("card $i at $y", skipped[i], cull.skips(card))
            }
        }
    }

    @Test fun aSurfaceOrIslandReturningToAnEntirelySkippedSectionDrawsAtOnce() {
        val section = grid()
        val ctx = testContext(activity)
        val card = CardSurface(ctx)
        section.addView(card, HaGridLayout.LayoutParams(1, 64))
        val content = FrameLayout(activity)
        content.addView(section, FrameLayout.LayoutParams(320, 64).apply { topMargin = 800 })
        show(content)
        assertTrue(section.cull!!.allSkipped)
        val island = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:example"}""")))
        for (child in listOf(TextureView(activity), island)) {
            card.addView(child)
            ViewportCull.contentChanged(child)
            assertFalse(section.cull!!.allSkipped)
            assertFalse(card.culled)
            cull.update()
            assertFalse(cull.skips(card))
            assertFalse(section.cull!!.allSkipped)
            card.removeView(child)
            ViewportCull.contentChanged(card)
            cull.update()
            assertTrue(cull.skips(card))
        }
        section.offsetTopAndBottom(-800)
        cull.update()
        assertFalse(cull.skips(card))
        section.offsetTopAndBottom(800)
        cull.update()
        assertTrue(cull.skips(card))
        cull.onLayout()
        cull.release()
        assertNull(card.getTag(R.id.vitro_cull_state))
        assertFalse(section.cull!!.allSkipped)
        cull.update()
        assertTrue(cull.skips(card))
        section.removeView(card)
        assertNull(card.getTag(R.id.vitro_cull_state))
        assertFalse(card.culled)
        assertFalse(section.cull!!.allSkipped)
    }

    @Test fun appendedCardsFarBelowSkipTheirFirstDrawButJumpTargetsDrawAtOnce() {
        val scroller = ViewportCull.Scroller(activity)
        val owner = ViewportCull(scroller)
        scroller.cull = owner
        scroller.setOnScrollChangeListener { _, _, _, _, _ -> owner.onScrolled() }
        scroller.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> owner.onLayout() }
        val column = CardColumn(activity, 0, 0)
        scroller.addView(column)
        activity.setContentView(scroller, FrameLayout.LayoutParams(320, 256))
        repeat(6) { column.addView(Card(), 320, 64) }
        ShadowLooper.idleMainLooper()
        fun layoutNow() {
            scroller.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(256, View.MeasureSpec.EXACTLY))
            scroller.layout(0, 0, 320, 256)
        }
        repeat(30) { column.addView(Card(), 320, 64) }
        val far = column.getChildAt(35)
        val live = TextureView(activity)
        column.addView(live, 320, 64)
        layoutNow()
        assertTrue("before the posted update", owner.skips(far))
        assertFalse("keep the first fling warm", owner.skips(column.getChildAt(7)))
        assertFalse(owner.skips(live))
        // Focus navigation can ask for a child rectangle before the posted pass, too.
        far.requestRectangleOnScreen(android.graphics.Rect(0, 0, far.width, far.height), true)
        assertTrue(scroller.scrollY > 0)
        assertFalse(owner.skips(far))
        for (y in listOf(2100, 0, 1024, 320, 2048, 0)) {
            scroller.scrollTo(0, y)
            for (i in 0 until column.childCount) {
                val card = column.getChildAt(i)
                if (card.bottom > y && card.top < y + 256) assertFalse("jump to $y, card $i", owner.skips(card))
            }
        }
        assertTrue(owner.skips(far))
        repeat(34) { column.getChildAt(it).visibility = View.GONE }
        layoutNow()
        assertFalse("moved into view by layout", owner.skips(far))
    }

    @Test fun aSmallScrollReversalKeepsTheLastDrawDecision() {
        val column = CardColumn(activity, 0, 0)
        repeat(30) { column.addView(Card(), 320, 64) }
        show(column)
        val card = column.getChildAt(10) // 640..704
        fun at(y: Int, skipped: Boolean) {
            scroll.scrollTo(0, y)
            cull.onScrolled()
            assertEquals("scrollY=$y", skipped, cull.skips(card))
        }
        at(0, true)
        at(257, true)
        at(300, false)
        at(257, false)
        at(256, true)
        at(257, true)
        at(800, true)
        at(799, false)
        at(832, true)
        at(831, true)
        at(790, false)
        at(831, false)
        at(832, true)
    }

    @Test fun aRemovedMasonryCardCanBeUsedOutsideItsColumn() {
        val column = CardColumn(activity, 0, 0)
        val card = Card()
        column.addView(View(activity), 320, 800)
        column.addView(card, 320, 64)
        show(column)
        assertTrue(cull.skips(card))
        column.removeView(card)
        assertNull(card.getTag(R.id.vitro_cull_state))
        column.addView(card, 0)
        ShadowLooper.idleMainLooper()
        cull.update()
        assertFalse(cull.skips(card))
    }

    @Test fun aGridOfUnchangedHeightDrawsCardsThatMoveUpOrReturnWithoutScrolling() {
        val section = HaGridLayout(activity, 2, 0, 0, true).apply { cullsChildren = true }
        val gate = Card()
        class CountingCard : View(activity) {
            var draws = 0
            override fun onDraw(canvas: Canvas) { draws++ }
        }
        val first = CountingCard()
        val second = CountingCard()
        section.addView(Card(), HaGridLayout.LayoutParams(1, 1024, rowSpan = 16))
        section.addView(gate, HaGridLayout.LayoutParams(1, 512, rowSpan = 8))
        section.addView(first, HaGridLayout.LayoutParams(1, 64))
        section.addView(second, HaGridLayout.LayoutParams(1, 64))
        // Pin the section's bounds even when distributing the tall card over the rows rounds differently.
        show(FrameLayout(activity).apply { addView(section, 320, 1024) })
        val canvas = Canvas(Bitmap.createBitmap(320, 256, Bitmap.Config.ARGB_8888))
        fun checkDraws(expected: Int) {
            ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals(1024, section.height)
            assertEquals(0, scroll.scrollY)
            first.draws = 0
            second.draws = 0
            section.draw(canvas)
            assertEquals(expected, first.draws)
            assertEquals(expected, second.draws)
        }
        assertTrue(cull.skips(first) && cull.skips(second))
        gate.visibility = View.GONE
        checkDraws(1)
        gate.visibility = View.VISIBLE
        checkDraws(0)
        assertTrue(cull.skips(first) && cull.skips(second))
        first.visibility = View.GONE
        second.visibility = View.GONE
        gate.visibility = View.GONE
        checkDraws(0)
        first.visibility = View.VISIBLE
        second.visibility = View.VISIBLE
        checkDraws(1)
    }

    @Test fun aSectionChangedWhileDetachedDrawsItsNewFirstCardAtTheSameOffset() {
        val content = FrameLayout(activity)
        // A layout requested during the first column's pause drops the list while the pass finishes the second.
        val first = grid()
        first.addView(object : CardSurface(testContext(activity)) {
            override fun onPausedChanged(paused: Boolean) {
                if (paused) cull.onLayout()
            }
        }, HaGridLayout.LayoutParams(1, 64))
        content.addView(first, FrameLayout.LayoutParams(320, 64).apply { topMargin = 800 })
        val section = grid()
        section.setPadding(0, 500, 0, 0)
        section.addView(Card(), HaGridLayout.LayoutParams(1, 64))
        content.addView(section, 320, 640)
        show(content)
        assertTrue(section.cull!!.allSkipped)
        content.removeView(section)
        cull.update()
        val added = Card()
        section.setPadding(0, 0, 0, 0)
        section.addView(added, 0, HaGridLayout.LayoutParams(1, 64))
        content.addView(section)
        assertFalse("a reattached section can draw before the posted update", section.cull!!.allSkipped)
        ShadowLooper.idleMainLooper()
        cull.update()
        assertEquals(0, section.top + added.top)
        assertFalse("the new first card must draw", section.cull!!.allSkipped)
        assertFalse(cull.skips(section.getChildAt(1)))
    }

    @Test fun replacingACardDoesNotKeepEveryOldTreeUntilTheBudgetFills() {
        val root = FrameLayout(activity)
        val budget = LayerPool.CardLayerBudget(LayerPool.BIG_LAYER_BUDGET_BYTES).apply { roots += root }
        val cards = List(200) { Card() }
        for (card in cards) {
            root.removeAllViews()
            root.addView(card)
            assertTrue(budget.claim(card, 16, 16))
            card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        assertTrue(budget.holds(cards.last()))
        assertTrue("at most one small batch remains", cards.count(budget::holds) <= 16)
        assertEquals(LayerPool.layerBytes(16, 16), budget.used)
    }

    @Test fun growingClaimsCostLinearWorkAndRechecksDoNotHashCards() {
        val one = LayerPool.layerBytes(16, 16)
        val pool = LayerPool(activity)
        val root = FrameLayout(activity)
        val budget = LayerPool.CardLayerBudget(201 * one).apply { roots += root }
        val cards = List(200) { Card().also(root::addView) }
        for (card in cards) {
            card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            pool.watch(card, budget) { _, _, _ -> View.LAYER_TYPE_HARDWARE }
        }
        layers = 0
        for (card in cards) assertTrue(budget.claim(card, 16, 16))
        assertTrue("layer checks while growing: $layers", layers < 2 * cards.size)
        layers = 0
        for (card in cards) assertTrue(budget.claim(card, 16, 16))
        assertEquals("steady claims visit no other cards", 0, layers)
        hashes = 0
        for (card in cards) assertTrue(pool.again(card))
        assertEquals(0, hashes)
        root.removeView(cards[0])
        cards[1].setLayerType(View.LAYER_TYPE_NONE, null)
        assertEquals(198 * one, budget.used)
        assertFalse(budget.claim(cards[2], 512, 512, 2))
        assertEquals(197 * one, budget.used)
        budget.park()
        assertEquals(0L, budget.used)
        assertFalse(budget.claim(cards[3], 16, 16))
        assertEquals(cards.drop(3), budget.unpark())
    }
}
