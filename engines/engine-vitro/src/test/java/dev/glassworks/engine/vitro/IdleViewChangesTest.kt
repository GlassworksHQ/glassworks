/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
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

    private fun start(cards: String = card) {
        activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
        size(1024, 600)
        val page = JSONObject("""{"views":[{"path":"home","cards":[$card]},{"path":"next","cards":[$cards]}]}""")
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

    @Test fun autoEntitiesBuiltWhileHiddenCatchesUpWhenShown() = filterChanges(
        """{"type":"custom:auto-entities","show_empty":false,"card":{"type":"entities"},
           "filter":{"include":[{"domain":"light","state":"on"}]}}""",
    )

    @Test fun entityFilterBuiltWhileHiddenCatchesUpWhenShown() = filterChanges(
        """{"type":"entity-filter","show_empty":false,"entities":["light.test"],"state_filter":["on"]}""",
    )

    private fun filterChanges(filter: String) {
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
        val tree = checkNotNull(owner.viewCache[1])
        assertTrue(readings.isEmpty())
        put("light.test", "on")
        idle(500)
        assertEquals(listOf("1"), readings)
        put("sensor.reading", "2")
        idle(500)
        assertEquals(listOf("1"), readings)
        owner.navigateToView("next")
        idle(100)
        assertSame(tree, owner.viewCache[1])
        assertEquals(listOf("1", "2"), readings)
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
}
