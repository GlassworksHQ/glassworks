/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.crossfade
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class IdleViewChangesTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val owner = VitroView(activity, store, Color.BLACK).apply {
        useTestSession()
        resourcesList = emptyList()
        idlePreparer.runWarmup = { it() }
        idlePreparer.memoryInfo = {
            IdleViewPreparer.MemorySnapshot(500L shl 20, 50L shl 20, 1_024L shl 20, false)
        }
    }
    private val card = """{"type":"markdown","content":"Ready"}"""

    private fun start(cards: String = card) = openDashboard("""{"path":"next","cards":[$cards]}""")

    private fun openDashboard(next: String) {
        activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
        size(1024, 600)
        val button = """{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/next"}}"""
        val page = JSONObject("""{"views":[{"path":"home","cards":[$button]},$next]}""")
        owner.setDashboard(LovelaceParser.parseDashboard(page), "home")
    }

    private fun size(width: Int, height: Int) {
        owner.layoutParams.width = width
        owner.layoutParams.height = height
        owner.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        owner.layout(0, 0, width, height)
    }

    private fun idle(ms: Long = IdleViewPreparer.IDLE_DELAY_MS + 600) =
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    @Test
    @Config(sdk = [23, 28])
    fun prepareShowAndDrop() {
        start()
        idle()
        val prepared = checkNotNull(owner.viewCache[1])
        assertTrue(1 in owner.viewCache.preparedViews)
        owner.navigateToView("next")
        assertSame(prepared, owner.viewCache[1])
        assertTrue(prepared.isShown)
        owner.navigateToView("home")
        owner.keptViews.drop(1)
        idle(200)
        assertNull(owner.viewCache[1])
        assertFalse(prepared.isAttachedToWindow)
    }

    @Test fun userArrivesAfterThePlanHasFinished() {
        var user: String? = null
        owner.currentUserId = { user }
        start()
        idle()
        val first = checkNotNull(owner.viewCache[1])
        assertFalse(owner.idlePreparer.isScheduled)
        user = "alice"
        owner.userChanged()
        assertNull(owner.viewCache[1])
        idle()
        val next = checkNotNull(owner.viewCache[1])
        assertNotSame(first, next)
        owner.userChanged()
        assertSame(next, owner.viewCache[1])
        assertFalse(owner.idlePreparer.isScheduled)
    }

    @Test fun keyboardKeepsTheTreeButWidthAndOrientationReplaceIt() {
        start()
        idle()
        val first = checkNotNull(owner.viewCache[1])
        owner.viewport.keyboardOpen = { true }
        size(1024, 320)
        assertSame(first, owner.viewCache[1])
        owner.viewport.keyboardOpen = { false }
        size(1024, 600)
        val inset = owner.sidebar.inset
        size(980, 600)
        assertEquals(inset, owner.sidebar.inset)
        assertNull(owner.viewCache[1])
        idle()
        val next = checkNotNull(owner.viewCache[1])
        assertNotSame(first, next)
        assertEquals(first.width - 44, next.width)
        owner.dispatchConfigurationChanged(Configuration(activity.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_PORTRAIT
        })
        assertNull(owner.viewCache[1])
        idle()
        assertNotSame(next, checkNotNull(owner.viewCache[1]))
    }

    @Test fun widthChangeCancelsAnUnfinishedTreeBeforeATap() {
        val pending = ArrayDeque<Runnable>()
        owner.scheduler.postSlice = { task, _ ->
            pending.addLast(task)
            val cancel = { pending.remove(task); Unit }
            cancel
        }
        start(List(16) { card }.joinToString())
        while (pending.isNotEmpty()) pending.removeFirst().run()
        idle()
        while (pending.isNotEmpty() && owner.viewCache[1] == null) pending.removeFirst().run()
        val old = checkNotNull(owner.viewCache[1])
        assertTrue(1 in owner.viewCache.unfinished)
        size(980, 600)
        assertNull(owner.scheduler.building)
        assertNull(owner.viewCache[1])
        assertFalse(1 in owner.viewCache.unfinished)
        owner.navigateToView("next")
        while (pending.isNotEmpty()) pending.removeFirst().run()
        assertNotSame(old, checkNotNull(owner.viewCache[1]))
    }

    @Test fun overflowMenuDefersPreparationUntilClosed() {
        start()
        idle(100)
        owner.header.menu.show(owner, listOf(HeaderAction.RELOAD), owner.headerTheme())
        idle()
        assertTrue(owner.header.menu.open)
        assertNull(owner.viewCache[1])
        owner.header.menu.close()
        idle()
        assertNotNull(owner.viewCache[1])
    }

    @Test fun hiddenParentSnapsBothDirections() {
        start()
        val parent = FrameLayout(activity)
        val child = View(activity)
        owner.addView(parent)
        parent.addView(child)
        parent.visibility = View.GONE
        owner.crossfade(child, false, 300L)
        assertEquals(View.GONE, child.visibility)
        owner.crossfade(child, true, 300L)
        assertEquals(View.VISIBLE, child.visibility)
        assertEquals(1f, child.alpha)

        parent.visibility = View.VISIBLE
        child.visibility = View.GONE
        owner.crossfade(child, true, 300L)
        assertEquals(View.VISIBLE, child.visibility)
        assertEquals("a visible parent still fades a hidden card in", 0f, child.alpha, 0f)
    }

    @Test fun autoEntitiesWaitsForOpeningAndUsesTheLatestMatch() = filterChanges(
        """{"type":"custom:auto-entities","show_empty":false,"card":{"type":"entities"},
           "filter":{"include":[{"domain":"light","state":"on"}]}}""",
        prepared = false,
    )

    @Test fun entityFilterPreparesSilentlyAndUsesTheLatestMatchOnShow() = filterChanges(
        """{"type":"entity-filter","show_empty":false,"entities":["light.test"],"state_filter":["on"]}""",
        prepared = true,
    )

    private fun filterChanges(filter: String, prepared: Boolean) {
        fun put(id: String, state: String) = store.putLocal(EntityState(id, state, emptyMap()))
        put("light.test", "off")
        put("sensor.reading", "1")
        val readings = ArrayList<String>()
        owner.testCards = { config, ctx ->
            if (config.type != "entities") null else object : CardSurface(ctx) {
                init { observe("sensor.reading") { readings += checkNotNull(it).state } }
            }
        }
        start(filter)
        idle()
        repeat(5) {
            put("light.test", "on")
            idle(100)
            put("light.test", "off")
            idle(100)
        }
        put("sensor.reading", "2")
        put("light.test", "on")
        idle(500)
        assertEquals(emptyList<String>(), readings)
        val cachedBefore = owner.viewCache[1]
        if (prepared) assertNotNull(cachedBefore) else assertNull(cachedBefore)
        owner.navigateToView("next")
        if (prepared) assertSame(cachedBefore, owner.viewCache[1])
        assertEquals(listOf("2"), readings)
    }

    @Test fun droppedCardsLeaveBeforeTheNextPreparationButNeverDelayATap() {
        start()
        idle()
        val dropped = checkNotNull(owner.viewCache[1])
        var time = 0L
        owner.keptViews.clock = { time += 100L; time }
        owner.keptViews.drop(1)
        owner.idlePreparer.onUserActivity()
        idle()
        assertTrue(dropped.isAttachedToWindow)
        assertNull(owner.viewCache[1])
        owner.keptViews.clock = { time }
        idle()
        assertFalse(dropped.isAttachedToWindow)
        val prepared = checkNotNull(owner.viewCache[1])
        owner.keptViews.clock = { time += 100L; time }
        owner.keptViews.drop(1)
        owner.navigateToView("next")
        assertTrue(prepared.isAttachedToWindow)
        assertTrue(checkNotNull(owner.viewCache[1]).isShown)
    }

    @Test fun pauseInsideCardCreationLeavesNoEmptyOrDuplicateSlots() = interruptSlice(Interruption.CARD)

    @Test fun pauseInsidePinnedCardCreationKeepsTheOverlayOnOpen() = interruptSlice(Interruption.PINNED)

    @Test fun pauseAsSectionPrepQueuesItsCardsKeepsEverySlotOnOpen() = interruptSlice(Interruption.SECTION)

    @Test fun pauseAndOpenInsideTheSameCallbackPreservesTheReplacement() = interruptSlice(Interruption.OPEN)

    private enum class Interruption { CARD, PINNED, SECTION, OPEN }

    private fun interruptSlice(at: Interruption) {
        val pending = ArrayDeque<Runnable>()
        owner.scheduler.sliceClock = { 0L }
        owner.scheduler.postSlice = { task, _ ->
            pending.addLast(task)
            val cancel = { pending.remove(task); Unit }
            cancel
        }
        val titles = listOf("First", "Middle", "Last")
        val cards = titles.joinToString { title ->
            val config = JSONObject(card).put("title", title)
            if (at == Interruption.PINNED && title == "Middle") {
                config.put("card_mod", JSONObject().put("style", ":host { position: fixed; bottom: 16px; right: 16px; }"))
            }
            config.toString()
        }
        if (at == Interruption.CARD || at == Interruption.OPEN) start(cards)
        else openDashboard("""{"path":"next","type":"sections","sections":[{"type":"grid","cards":[$cards]}]}""")
        while (pending.isNotEmpty()) pending.removeFirst().run()
        idle()
        if (at == Interruption.PINNED) owner.buildHiddenForTest(1)
        while (pending.isNotEmpty() && owner.viewCache[1] == null) pending.removeFirst().run()
        val unfinished = checkNotNull(owner.viewCache.unfinished[1])
        var interrupted = false
        var opened: View? = null
        fun pause() {
            interrupted = true
            owner.idlePreparer.onUserActivity()
            if (at == Interruption.OPEN) {
                owner.navigateToView("next")
                opened = checkNotNull(owner.viewCache[1])
            }
        }
        if (at == Interruption.SECTION) {
            val publish = unfinished.prepSteps.removeLast()
            unfinished.prepSteps.addLast {
                publish()
                assertEquals(titles.size, owner.scheduler.pendingSteps?.size)
                pause()
            }
        } else {
            owner.testCards = { config, _ ->
                if (!interrupted && config.raw.optString("title") == "Middle") {
                    check((owner.scheduler.pendingSteps != null) == (at == Interruption.PINNED))
                    pause()
                }
                null
            }
        }
        while (!interrupted && pending.isNotEmpty()) pending.removeFirst().run()
        assertTrue("the callback ran inside $at", interrupted)
        if (at == Interruption.OPEN) {
            assertSame(opened, owner.viewCache[1])
        } else {
            assertNull(owner.scheduler.building)
            owner.navigateToView("next")
        }
        while (pending.isNotEmpty()) pending.removeFirst().run()
        idle(100)
        val found = ArrayList<String>()
        fun collect(view: View) {
            if (view is TextView && view.text.toString() in titles) found += view.text.toString()
            if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
        }
        collect(checkNotNull(owner.viewCache[1]))
        owner.viewCache.overlayFrames[1]?.let(::collect)
        assertEquals(titles.sorted(), found.sorted())
        assertNull(owner.viewCache.unfinished[1])
    }

    private inner class ResizingCard(var exact: Float) : View(activity), ExactHeight {
        var draws = 0
        override val exactHeightPx get() = exact

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), exact.toInt())
        }

        override fun onDraw(canvas: Canvas) {
            draws++
        }

        fun slot(): View {
            var child: View = this
            while (child.parent !is CardColumn) child = child.parent as View
            return child
        }
    }

    private fun preparedColumn(height: Float): Pair<ViewportCull.Scroller, List<ResizingCard>> {
        val cards = mutableListOf<ResizingCard>()
        owner.testCards = { config, _ ->
            if (config.raw.has("title")) ResizingCard(height).also { cards += it } else null
        }
        start((1..16).joinToString { JSONObject(card).put("title", "Card $it").toString() })
        idle(5_000)
        assertTrue(1 in owner.viewCache.preparedViews && 1 !in owner.viewCache.unfinished)
        val root = owner.viewCache.getValue(1) as ViewportCull.Scroller
        assertTrue(root.isAttachedToWindow && !root.isShown)
        val column = cards.first().slot().parent
        val rows = cards.filter { it.slot().parent === column }.sortedBy { it.slot().top }
        assertTrue(rows.size > 2)
        return root to rows
    }

    @Test fun firstDrawWakesACulledCardThatMovedUpWhilePrepared() {
        val (root, rows) = preparedColumn(1200f)
        val second = rows[1]
        val cull = checkNotNull(root.cull)
        assertTrue(cull.skips(second.slot()))
        rows.first().apply {
            exact = 96f
            requestLayout()
        }
        owner.navigateToView("next")
        size(1024, 600)
        assertSame(root, owner.viewCache[1])
        assertEquals(96, rows.first().height)
        assertTrue(second.slot().top in 96 until root.height)
        assertFalse(cull.skips(second.slot()))
        val before = second.draws
        root.draw(Canvas(Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)))
        assertTrue(second.draws > before)
    }

    @Test fun openingAHiddenColumnRereadsFractionalHeightsAtTheSameMeasuredSize() {
        val (root, rows) = preparedColumn(96.125f)
        val second = rows[1].slot()
        val oldTop = second.top
        rows.first().apply {
            exact = 96.875f
            requestLayout()
        }
        owner.navigateToView("next")
        size(1024, 600)
        assertSame(root, owner.viewCache[1])
        assertEquals(96, rows.first().measuredHeight)
        assertEquals(oldTop + 1, second.top)
    }
}
