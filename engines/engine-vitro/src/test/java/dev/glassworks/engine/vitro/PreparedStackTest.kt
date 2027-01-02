/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildView
import dev.glassworks.engine.vitro.ui.canPrepare
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.inParts
import dev.glassworks.engine.vitro.ui.resolveViewTheme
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class PreparedStackTest {
    private val rows = List(32) { "\"sensor.row_$it\"" }.joinToString()
    private val list = """{"type":"entities","title":"Rows","entities":[$rows]}"""
    private val button = """{"type":"button","name":"Button"}"""
    private val buttons = List(18) { button }.joinToString()
    private val condition = """{"type":"conditional","conditions":[{"entity":"light.test","state":"on"}],"card":$button}"""
    private val pair = """{"type":"horizontal-stack","cards":[$condition,$button]}"""
    private val grid = """{"type":"grid","square":false,"columns":3,"cards":[$pair,$buttons]}"""
    private val stack = """{"type":"vertical-stack","title":"Stack","cards":[$grid,$list]}"""

    internal class Page(card: String, sections: Boolean = false, panel: Boolean = false, subview: Boolean = false) {
        val store = EntityStore()
        private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val owner = VitroView(activity, store, Color.BLACK)
        val frames = ArrayDeque<Runnable>()
        val requests = mutableListOf<String>()
        private val body = when {
            panel -> """"type":"panel","subview":$subview,"cards":[$card]"""
            sections -> """"type":"sections","sections":[{"type":"grid","cards":[$card]}]"""
            else -> """"cards":[$card]"""
        }
        private val dash = LovelaceParser.parseDashboard(JSONObject("""{"views":[
            {"path":"home","cards":[{"type":"button","name":"Button"}]},{"path":"next",$body}]}"""))
        val target = dash.views[1]
        private var clock = 0L

        init {
            repeat(32) { store.putLocal(EntityState("sensor.row_$it", "$it", emptyMap())) }
            flip(false)
            owner.haOrigin = { FakeHaServer.BASE }
            owner.resourcesList = emptyList()
            owner.useTestSession(
                callWs = { message, done -> requests += message.optString("type"); done(false, null, null) },
                subscribeTemplate = { _, _ -> requests += "template"; {} },
                fetchHistory = { _, _, _ -> requests += "history" },
            )
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(1024L shl 20, 128L shl 20, 2048L shl 20, false) }
            activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
            layout()
            owner.scheduler.sliceClock = { clock += 20L; clock }
            owner.scheduler.postSlice = { task, _ ->
                frames.addLast(task)
                val cancel = { frames.remove(task); Unit }
                cancel
            }
            owner.setDashboard(dash, "home")
            requests.clear()
        }

        fun flip(on: Boolean) = store.putLocal(EntityState("light.test", if (on) "on" else "off", emptyMap()))

        fun idle() = ShadowLooper.idleMainLooper(3000, TimeUnit.MILLISECONDS)

        fun drain() {
            while (frames.isNotEmpty()) frames.removeFirst().run()
        }

        private fun layout() {
            owner.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, 1024, 600)
        }

        fun open(): List<String> {
            owner.navigateToView("next")
            layout()
            val result = mutableListOf<String>()
            fun walk(v: View) {
                if (v.visibility == View.GONE) return
                result += listOf(v.javaClass.simpleName, v.left, v.top, v.width, v.height, v.visibility, v.isFocusable,
                    v.contentDescription, (v as? TextView)?.text).joinToString()
                if (v is ViewGroup) repeat(v.childCount) { walk(v.getChildAt(it)) }
            }
            walk(owner.viewCache.getValue(1))
            return result
        }
    }

    @Test fun idleBuildYieldsInsideBothKindsOfContainer() {
        for (card in listOf(stack, grid, list)) {
            val page = Page(card)
            val parts = mutableListOf<Long>()
            page.owner.idlePreparer.onTiming = { phase, _, ns -> if (phase == "slice") parts += ns }
            page.idle()
            page.drain()
            assertTrue("slices ${parts.size}", parts.size >= 18)
            assertTrue(page.requests.toString(), page.requests.isEmpty())
            assertFalse(1 in page.owner.viewCache.unfinished)
            val prepared = page.owner.viewCache.getValue(1)
            assertEquals(Page(card).open(), page.open())
            assertSame(prepared, page.owner.viewCache[1])
        }
    }

    @Test fun aTapDuringConstructionUsesCompletedChildrenAndCurrentConditions() {
        for (sections in listOf(false, true)) {
            val cold = Page(stack, sections).apply { flip(true) }
            val changed = EntityState("sensor.row_2", "42", mapOf("friendly_name" to "Changed"))
            cold.store.putLocal(changed)
            val expected = cold.open()
            val warm = Page(stack, sections)
            warm.halfway()
            val root = warm.owner.viewCache.getValue(1)
            warm.owner.idlePreparer.onUserActivity()
            assertTrue(warm.frames.isEmpty())
            warm.flip(true)
            warm.store.putLocal(changed)
            assertEquals(expected, warm.open())
            assertSame(root, warm.owner.viewCache[1])
        }
    }

    @Test fun anAlarmHiddenWhileDetachedMakesNoRequestAsItsPageOpens() {
        val alarm = """{"type":"alarm-panel","entity":"alarm_control_panel.home",
            "visibility":[{"condition":"state","entity":"light.test","state":"on"}]}"""
        val page = Page("""{"type":"vertical-stack","cards":[$alarm,$list]}""")
        page.store.putLocal(EntityState("alarm_control_panel.home", "disarmed", mapOf("code_format" to "number")))
        page.flip(true)
        page.halfway()
        assertTrue(page.requests.toString(), page.requests.isEmpty())
        page.flip(false)
        page.open()
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertTrue(page.requests.toString(), page.requests.isEmpty())
        page.flip(true)
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertTrue("config/entity_registry/get" in page.requests)
    }

    @Test fun aThrowingChildShowsItsErrorAndKeepsItsSiblingsInBothBuilds() {
        fun render(prepared: Boolean): List<String> {
            val page = Page(grid)
            var count = 0
            page.owner.testCards = { card, _ ->
                if (card.type == "button" && ++count == 5) error("child build")
                null
            }
            if (prepared) {
                page.idle()
                page.drain()
                assertEquals(20, count)
            }
            return page.open().also { assertEquals(20, count) }
        }
        assertEquals(render(false), render(true))
    }

    @Test fun barsKeyboardAndCoverKeepTheSameHalfBuiltStack() {
        val page = Page(stack)
        page.halfway()
        val owner = page.owner
        val root = owner.viewCache.getValue(1)
        owner.cover.set(true)
        owner.cover.set(false)
        page.idle()
        repeat(12) {
            owner.dispatchConfigurationChanged(Configuration(owner.resources.configuration).apply { screenHeightDp -= 48 })
            owner.viewport.keyboardOpen = { true }
            owner.viewport.resized(1024, 350)
            owner.viewport.keyboardOpen = { false }
            owner.viewport.resized(1024, 600)
            assertSame(root, owner.viewCache[1])
            page.frames.removeFirst().run()
        }
        page.drain()
        assertFalse(1 in owner.viewCache.unfinished)
        assertSame(root, owner.viewCache[1])
        assertEquals(1, page.store.listenerCount("sensor.row_31"))
    }

    @Test fun changingDensityAtTheSamePixelSizeDropsAHalfBuiltStack() {
        val page = Page(stack)
        page.halfway()
        val owner = page.owner
        owner.dispatchConfigurationChanged(Configuration(owner.resources.configuration).apply { densityDpi += 40 })
        assertFalse(1 in owner.viewCache)
        assertTrue(page.frames.isEmpty())
        assertEquals(0, page.store.listenerCount("sensor.row_3"))
        page.idle()
        page.drain()
        assertEquals(1, page.store.listenerCount("sensor.row_3"))
        assertEquals(1, page.store.listenerCount("sensor.row_31"))
    }

    @Test fun aResizeBurstWaitsForOneStableWindowBeforeRestarting() {
        val page = Page(list)
        page.halfway()
        repeat(6) {
            page.owner.viewport.resized(900 + it, 600)
            ShadowLooper.idleMainLooper(900, TimeUnit.MILLISECONDS)
            assertFalse(1 in page.owner.viewCache)
            assertTrue(page.frames.isEmpty())
        }
        page.idle()
        page.drain()
        assertTrue(1 in page.owner.viewCache.preparedViews)
        assertEquals(1, page.store.listenerCount("sensor.row_31"))
    }

    @Test fun failedContainersDropOnlyTheirOwnQueuedChildren() {
        for (scenario in listOf("root", "nested", "add")) {
            val page = Page(if (scenario == "root") grid else """{"type":"vertical-stack","cards":[$button,$grid,$button]}""")
            var orphanSteps = 0
            var released = 0
            var siblings = 0
            page.owner.testCards = { card, ctx ->
                if (card.type == "button") siblings++
                if (card.type != "grid") null else {
                    val host = FrameLayout(ctx.context)
                    fun fail(): Nothing {
                        val orphan = FrameLayout(ctx.context)
                        orphan.endOnDrop(page.store.subscribe("sensor.orphan") {})
                        orphan.addView(object : View(ctx.context), IslandCard {
                            override val islandConfig = card
                            override fun holds(pages: Set<dev.glassworks.engine.Page>) = false
                            override fun setShown(shown: Boolean) = Unit
                            override fun handOff() = null
                            override fun release() { released++ }
                        })
                        ctx.scope.build.inParts(orphan, card.childCards) { orphanSteps++ }
                        error("after enqueue")
                    }
                    if (scenario != "add") fail()
                    ctx.scope.build.inParts(host, card.childCards) { fail() }
                    host
                }
            }
            page.idle()
            page.drain()
            assertTrue(1 in page.owner.viewCache.preparedViews)
            assertEquals(scenario, 0, orphanSteps)
            assertEquals(scenario, 0, page.store.listenerCount("sensor.orphan"))
            assertEquals(scenario, 1, released)
            assertEquals(scenario, if (scenario == "root") 0 else 2, siblings)
            page.owner.idlePreparer.discardForRebuild()
            assertEquals(scenario, 1, released)
        }
    }

    @Test fun aChangeInsideTheBuildDropsTheFinishedChildExactlyOnce() {
        for (signal in listOf<(Page) -> Unit>({ it.owner.connectionRestored() }, { it.owner.viewport.resized(850, 600) })) {
            for (duringRoot in listOf(false, true)) {
                val page = Page(grid)
                var calls = 0
                var released = 0
                page.owner.testCards = { card, ctx ->
                    if (card.type == (if (duringRoot) "grid" else "button") && calls++ == 0) {
                        signal(page)
                        FrameLayout(ctx.context).apply {
                            endOnDrop(page.store.subscribe("sensor.late") {})
                            endOnDrop { released++ }
                        }
                    } else null
                }
                page.idle()
                page.drain()
                assertEquals(1, calls)
                assertFalse(1 in page.owner.viewCache)
                assertEquals(0, page.store.listenerCount("sensor.late"))
                assertEquals(1, released)
                page.owner.testCards = null
                page.idle()
                page.drain()
                assertTrue(1 in page.owner.viewCache.preparedViews)
                assertEquals(1, released)
            }
        }
    }

    @Test fun aDeferredStepKeepsItsCleanupWhenAnotherStepComesFirst() {
        val page = Page("$list,$button")
        page.halfway()
        page.owner.idlePreparer.onUserActivity()
        val steps = page.owner.viewCache.unfinished.getValue(1).steps
        assertTrue(steps.size > 1)
        steps.addLast(steps.removeFirst())
        page.owner.connectionRestored()
        assertFalse(1 in page.owner.viewCache)
        assertEquals(0, page.store.listenerCount("sensor.row_3"))
    }

    @Test fun droppingAMidListBuildEndsAllListeners() {
        val page = Page(stack)
        page.halfway()
        page.owner.idlePreparer.discardForRebuild()
        assertTrue(page.frames.isEmpty())
        assertEquals(0, page.store.listenerCount("light.test"))
        repeat(32) { assertEquals(0, page.store.listenerCount("sensor.row_$it")) }
    }

    private fun Page.halfway() {
        idle()
        while (store.listenerCount("sensor.row_3") == 0 && frames.isNotEmpty()) frames.removeFirst().run()
        assertTrue(store.listenerCount("sensor.row_3") > 0)
        assertEquals(0, store.listenerCount("sensor.row_31"))
    }

    @Test fun aChangedBuildInputDiscardsTheDetachedRows() {
        val changes = listOf<(Page) -> Unit>(
            { it.owner.connectionRestored() },
            { it.owner.applyThemeConfig(JSONObject().put("version", "2026.12.1")) },
            { it.owner.setUserTheme(null, !it.owner.darkMode) },
            { it.owner.setLocale(FrontendLocale(language = "de"), "UTC", 1L) },
            { it.owner.viewport.resized(768, 600) },
            { it.store.renotifyAll(); it.frames.removeFirst().run() },
            { it.owner.setDashboard(it.owner.dashboard!!, "home") },
        )
        for ((i, change) in changes.withIndex()) {
            val page = Page(list)
            page.halfway()
            change(page)
            assertEquals("change $i", 0, page.store.listenerCount("sensor.row_3"))
            assertFalse("change $i", 1 in page.owner.viewCache)
            page.idle()
            page.drain()
            assertTrue("change $i", 1 in page.owner.viewCache.preparedViews)
            assertEquals("change $i", 1, page.store.listenerCount("sensor.row_3"))
            page.owner.idlePreparer.discardForRebuild()
        }
    }

    @Test fun aPauseKeepsTheSameRowsAndRestoresScrollOnOpening() {
        val page = Page(stack)
        page.open()
        page.owner.currentScroll()!!.scrollTo(0, 180)
        assertEquals(180, page.owner.currentScroll()!!.scrollY)
        page.owner.navigateToView("home")
        page.owner.keptViews.drop(1)
        page.halfway()
        val root = page.owner.viewCache.getValue(1)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 8f, 8f, 0)
        page.owner.dispatchTouchEvent(down)
        page.idle()
        assertTrue(page.frames.isEmpty())
        assertEquals(0, page.store.listenerCount("sensor.row_31"))
        down.action = MotionEvent.ACTION_CANCEL
        page.owner.dispatchTouchEvent(down)
        down.recycle()
        page.idle()
        page.drain()
        page.open()
        assertSame(root, page.owner.viewCache[1])
        assertEquals(180, page.owner.currentScroll()!!.scrollY)
        assertEquals(1, page.store.listenerCount("sensor.row_3"))
    }

    @Test fun anInstantTapAndAnUnsafeStackNeverStartAnIdleBuild() {
        val cold = Page(stack)
        val made = mutableListOf<String>()
        cold.owner.testCards = { card, _ -> made += card.type; null }
        cold.open()
        assertEquals(listOf("vertical-stack", "grid", "horizontal-stack", "conditional") +
            List(20) { "button" } + "entities", made)
        assertEquals(1, cold.store.listenerCount("sensor.row_3"))
        assertTrue(cold.frames.isEmpty())
        for (late in listOf(
            """{"type":"history-graph","entities":["sensor.row_1"]}""",
            """{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{}}""",
            """{"type":"entity-filter","card":{"type":"history-graph"},"entities":["sensor.row_1"],"state_filter":["on"]}""",
            """{"type":"iframe","url":"/"}""",
        )) {
            val page = Page("""{"type":"vertical-stack","cards":[$stack,$late]}""")
            page.idle()
            page.drain() // The planner checks the route on its own frame.
            assertTrue(page.requests.isEmpty())
            assertFalse(1 in page.owner.viewCache)
            assertEquals(0, page.store.listenerCount("sensor.row_3"))
        }
    }

    /** Use the real budget clock as well as the one-item frames above. Timing is diagnostic only. */
    @Test fun evenFastChildrenYieldAndOnlyTheCompleteCardGetsLayout() {
        for ((name, card) in listOf("stack" to stack, "list" to list, "grid" to grid)) {
            val page = Page(card)
            val owner = page.owner
            owner.scheduler.sliceClock = { System.nanoTime() / 1_000_000L }
            repeat(7) { round ->
                val parts = mutableListOf<Long>()
                val layouts = mutableListOf<Long>()
                owner.idlePreparer.onTiming = { phase, _, ns ->
                    if (phase == "slice") parts += ns
                    if (phase == "preLayout") layouts += ns
                }
                owner.buildView(1, page.target, owner.resolveViewTheme(page.target), sliceAll = true, nativeOnly = owner.canPrepare(page.target))
                owner.scheduler.startOffscreenSliced(1, page.target, owner.viewCache.unfinished.getValue(1))
                page.drain()
                assertTrue("$name finished in one step", parts.size > 1)
                assertEquals("$name layouts", 1, layouts.size)
                println("MEASURE $name $round ${parts.size} ${parts.maxOrNull()} ${layouts.maxOrNull()}")
            }
        }
    }
}
