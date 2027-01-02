/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.camera.CameraFitFrame
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.VideoRedraw
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.tidyMoreInfo
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.IdentityHashMap
import org.junit.Rule

/**
 * With hardware drawing, Android rebuilds only the display list of a view that changed, straight from its parent's,
 * past every card's draw. A card ([CardSurface]) records itself again when a view inside it changes, so a throw there
 * stays in the card. This measures what that costs on real hardware frames: which views record again after an
 * update, counted by a drawable each view draws only when it records. The card adds its own list and nothing else;
 * the views that didn't change, the heavy ones included (the thermostat's dial, a graph), keep theirs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HardwareRedrawTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val contained = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()

    private val defaultEncoder = dev.glassworks.engine.vitro.cards.IslandSpill.encoder

    @Before fun listen() {
        VitroFailures.resetForTest()
        VitroFailures.listener = { where, type, _ -> contained += where to type }
        // A spill's encode on a thread of its own, waited for: done by the time a test reads what the page was sent.
        dev.glassworks.engine.vitro.cards.IslandSpill.encoder = java.util.concurrent.Executor { r -> Thread(r).apply { start(); join() } }
    }

    @After fun stopListening() {
        VitroFailures.listener = null
        runCatching { islands?.stop() }
        dev.glassworks.engine.vitro.cards.IslandSpill.encoder = defaultEncoder
    }

    /**
     * Counts the draws of the view it's the foreground of: one per recording of that view's display list. A view that
     * has a foreground of its own (a tile's ripple) keeps it: this draws it, then counts.
     */
    private class Counter(val view: View, val counts: IdentityHashMap<View, Int>, val own: Drawable?) : Drawable() {
        override fun draw(canvas: Canvas) {
            own?.draw(canvas)
            counts[view] = (counts[view] ?: 0) + 1
        }
        override fun onBoundsChange(bounds: android.graphics.Rect) { own?.bounds = bounds }
        override fun isStateful(): Boolean = own?.isStateful == true
        override fun onStateChange(state: IntArray): Boolean = own?.setState(state) == true
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Drawable API") override fun getOpacity() = PixelFormat.TRANSPARENT
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun dashboard(vararg cards: JSONObject, testCards: ((dev.glassworks.engine.vitro.model.CardConfig, VitroCardContext) -> View?)? = null): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.testCards = testCards
        vv.useTestSession(
            fetchHistory = { ids, _, done ->
                    val now = System.currentTimeMillis() / 1000.0
                    done(ids.associateWith { (0 until 48).map { i -> HistoryPoint(now - (48 - i) * 1800, 20.0 + (i % 7) * 0.3) } })
                },
            // HA's error card shows its title to an administrator.
            haUser = { JSONObject().put("id", "u1").put("is_admin", true) },
        )
        val view = JSONObject().put("title", "Home").put("cards", JSONArray().apply { cards.forEach { put(it) } })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        activity.setContentView(vv)
        vv.rootView.invalidate()
        hardwareFrame(vv)
        return vv
    }

    /** What one update cost: the views in [card], and those that recorded their display list again. */
    private class Cost(val card: View, val views: List<View>, val asked: Set<View>, val recorded: Map<View, Int>) {
        /** The card guards ([CardSurface], [ContainedCard]) that recorded their own list again. */
        val guards: List<View> get() = recorded.keys.filter { it is CardSurface || it is ContainedCard }
    }

    /**
     * Puts a [Counter] on every view in [card], settles a frame, then runs
     * [update] and the next frame, and returns what recorded again. [beforeFrame] runs once the update's messages have,
     * before the frame records.
     */
    private fun measure(vv: VitroView, card: View, beforeFrame: () -> Unit = {}, update: () -> Unit): Cost {
        val counts = IdentityHashMap<View, Int>()
        val views = all(card)
        views.forEach { it.foreground = Counter(it, counts, it.foreground) }
        hardwareFrame(vv)
        hardwareFrame(vv)
        counts.clear()
        update()
        val asked = java.util.Collections.newSetFromMap(IdentityHashMap<View, Boolean>())
        hardwareFrame(vv) {
            beforeFrame()
            views.filterTo(asked) { it.isInvalidated() }
        }
        return Cost(card, views, asked, HashMap(counts).let { m -> IdentityHashMap<View, Int>().apply { putAll(m) } })
    }

    private fun report(name: String, c: Cost) {
        println("HW redraw | $name | views in card ${c.views.size} | recorded again ${c.recorded.size} | " +
            "guards' own lists ${c.guards.size} | " +
            "recorded: ${c.recorded.keys.map { it.javaClass.simpleName.ifEmpty { "anon" } }.sorted()}")
    }

    /** No view records twice in a frame, and none records unless it asked to: the views that didn't change keep theirs. */
    private fun assertBounded(c: Cost) {
        assertTrue("a view recorded twice in one frame: ${c.recorded}", c.recorded.values.all { it == 1 })
        val unasked = c.recorded.keys.filter { it !in c.asked }
        assertTrue("recorded without asking: ${unasked.map { it.javaClass.simpleName }}", unasked.isEmpty())
        // The guards that record again are the nearest ones above what changed (a button-card's own views are under its
        // ContainedCard, its state under the card surface inside it): never one further up.
        val nearest = c.recorded.keys.filter { it !is CardSurface && it !is ContainedCard }.mapNotNull(::nearestGuard).toSet()
        assertTrue("a guard records itself again, so a throw inside stays in it", c.guards.isNotEmpty())
        assertTrue("only the guards nearest to a change: ${c.guards.map { it.javaClass.simpleName }}", c.guards.all { it in nearest })
        assertTrue("only some of the card's views recorded again (${c.recorded.size} of ${c.views.size})", c.recorded.size < c.views.size)
    }

    private fun nearestGuard(v: View): View? {
        var p = v.parent as? View
        while (p != null && p !is CardSurface && p !is ContainedCard) p = p.parent as? View
        return p
    }

    private fun climate(low: Double) = EntityState(
        "climate.hall", "heat_cool",
        mapOf(
            "friendly_name" to "Hall", "hvac_modes" to listOf("off", "heat_cool"), "supported_features" to 386,
            "min_temp" to 10.0, "max_temp" to 30.0, "target_temp_step" to 0.5, "current_temperature" to 22.0,
            "target_temp_low" to low, "target_temp_high" to 24.0, "hvac_action" to "idle",
        ),
    )

    @Test fun aThermostatsDialAloneRecordsWithItsCard() {
        store.putLocal(climate(20.0))
        val vv = dashboard(JSONObject().put("type", "thermostat").put("entity", "climate.hall"))
        val card = all(vv).filterIsInstance<ThermostatCardView>().single()
        val dial = all(card).filterIsInstance<ThermostatDialView>().single()
        // One frame of a drag: the dial alone changes.
        val drag = measure(vv, card) { dial.invalidate() }
        report("thermostat, one drag frame (dial)", drag)
        assertBounded(drag)
        assertEquals("the dial and the card's own list", setOf(dial, card), drag.recorded.keys.toSet())
    }

    @Test fun aThermostatsNewTargetRecordsOnlyWhatChanged() {
        store.putLocal(climate(20.0))
        val vv = dashboard(JSONObject().put("type", "thermostat").put("entity", "climate.hall"))
        val card = all(vv).filterIsInstance<ThermostatCardView>().single()
        val update = measure(vv, card) { store.putLocal(climate(21.0)) }
        report("thermostat, new target from HA", update)
        assertBounded(update)
    }

    @Test fun aGraphsNewStateRecordsOnlyWhatChanged() {
        store.putLocal(EntityState("sensor.temp", "21.5", mapOf("friendly_name" to "Temperature", "unit_of_measurement" to "°C")))
        val vv = dashboard(JSONObject().put("type", "custom:mini-graph-card").put("entities", JSONArray().put("sensor.temp")))
        val card = all(vv).filterIsInstance<MiniGraphCardView>().single()
        val update = measure(vv, card) {
            store.putLocal(EntityState("sensor.temp", "22.0", mapOf("friendly_name" to "Temperature", "unit_of_measurement" to "°C")))
        }
        report("mini-graph-card, new state", update)
        assertBounded(update)
    }

    @Test fun aButtonCardsNewStateRecordsOnlyWhatChanged() {
        store.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk")))
        val vv = dashboard(JSONObject().put("type", "custom:button-card").put("entity", "light.desk").put("show_state", true))
        // Not a card surface: the guard round it (ContainedCard) and the card surfaces inside it are measured together.
        val card = all(vv).filterIsInstance<CustomButtonCardView>().single().parent as ContainedCard
        val update = measure(vv, card) { store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))) }
        report("button-card, off to on", update)
        assertBounded(update)
    }

    @Test fun aChangeInACardInsideAStackInCardLeavesTheStackAlone() {
        store.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "A")))
        store.putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "B")))
        val tiles = JSONArray()
            .put(JSONObject().put("type", "tile").put("entity", "light.a"))
            .put(JSONObject().put("type", "tile").put("entity", "light.b"))
        val vv = dashboard(JSONObject().put("type", "custom:stack-in-card").put("cards", tiles))
        val stack = all(vv).filterIsInstance<StackInCardView>().single()
        val tileA = all(stack).filterIsInstance<TileCardView>().first()
        val update = measure(vv, stack) { store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A"))) }
        report("stack-in-card, one tile's light on", update)
        assertTrue("the changed tile records itself again", tileA in update.recorded)
        assertFalse("the nearest card takes it: the stack round it keeps its list", stack in update.recorded)
        assertTrue(update.recorded.values.all { it == 1 })
        assertTrue(update.recorded.keys.all { it in update.asked })
    }

    @Test fun aChangeInATileInsideAVerticalStackLeavesTheStacksGuardAlone() {
        store.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "A")))
        store.putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "B")))
        val tiles = JSONArray()
            .put(JSONObject().put("type", "tile").put("entity", "light.a"))
            .put(JSONObject().put("type", "tile").put("entity", "light.b"))
        val vv = dashboard(JSONObject().put("type", "vertical-stack").put("cards", tiles))
        val tileA = all(vv).filterIsInstance<TileCardView>().first()
        val guard = generateSequence(tileA.parent as? View) { it.parent as? View }.filterIsInstance<ContainedCard>().first()
        val update = measure(vv, guard) { store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A"))) }
        report("vertical-stack, one tile's light on", update)
        assertTrue("the changed tile records itself again", tileA in update.recorded)
        assertFalse("the stack's guard keeps its list", guard in update.recorded)
        assertEquals(listOf<View>(tileA), update.guards)
    }

    /**
     * A tile in a layout-card grid whose tracks take its CSS min-content: the grid measures it, and its lines, at an
     * unspecified width for that ([TileCardView.minContentWidthPx]), and no layout need follow. A line's new text still
     * cuts in place at the width it was last laid out at, with no layout pass up the tree, so only the tile records
     * again, through more than one update.
     */
    @Test fun aChangeInATileInsideALayoutCardGridRecordsOnlyThatTile() {
        fun light(id: String, state: String) = EntityState(id, state, mapOf("friendly_name" to if (id == "light.a") "Bedroom accent light" else "Reading lamp"))
        store.putLocal(light("light.a", "off"))
        store.putLocal(light("light.b", "off"))
        val tiles = JSONArray()
            .put(JSONObject().put("type", "tile").put("entity", "light.a"))
            .put(JSONObject().put("type", "tile").put("entity", "light.b"))
        val vv = dashboard(
            JSONObject().put("type", "custom:layout-card").put("layout_type", "custom:grid-layout").put("cards", tiles)
                .put("layout", JSONObject().put("grid-template-columns", "1fr 1fr")),
        )
        val tileA = all(vv).filterIsInstance<TileCardView>().first()
        val lines = all(tileA).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>()
        assertTrue("the tile's name and state cut as Gecko does", lines.size >= 2)
        val laidOut = lines.associateWith { it.width }
        val guard = generateSequence(tileA.parent as? View) { it.parent as? View }.filterIsInstance<ContainedCard>().first()
        for ((i, state) in listOf("on", "off", "on").withIndex()) {
            val update = measure(vv, guard, beforeFrame = {
                assertEquals("update $i: the tile shows the new state", state.replaceFirstChar { it.uppercase() }, lines.last().text.toString())
                assertFalse("update $i: the new state cuts in place, with no layout pass", tileA.isLayoutRequested)
            }) {
                // The grid's min-content measure, with no layout after it: a spec the views haven't cached, so they
                // measure at it.
                val unspecified = View.MeasureSpec.makeMeasureSpec(i + 1, View.MeasureSpec.UNSPECIFIED)
                lines.forEach { it.measure(unspecified, unspecified) }
                store.putLocal(light("light.a", state))
            }
            report("layout-card grid, tile light $state", update)
            assertTrue("update $i: the changed tile records itself again", tileA in update.recorded)
            assertFalse("update $i: the grid's guard keeps its list", guard in update.recorded)
            assertEquals("update $i: only the tile's own list", listOf<View>(tileA), update.guards)
            assertTrue(update.recorded.values.all { it == 1 })
            lines.forEach { assertEquals("update $i: ${it.text} keeps its width", laidOut[it], it.width) }
        }
    }

    /** A view that throws in its touch handling or its draw once armed. */
    private class Boom(context: android.content.Context) : View(context) {
        var touchArmed = false
        var drawArmed = false
        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (touchArmed) throw IllegalStateException("touch boom")
            return true
        }
        override fun onDraw(canvas: Canvas) {
            if (drawArmed) throw IllegalStateException("redraw boom")
        }
    }

    private fun touch(v: View) {
        val now = android.os.SystemClock.uptimeMillis()
        val down = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, 2f, 2f, 0)
        v.dispatchTouchEvent(down)
        down.recycle()
    }

    @Test fun aRedrawInsideAGuardWaitingForItsErrorCardStaysInsideItsCatch() {
        // A card without a surface in a vertical stack: two guards, the card's inside the stack's.
        var boom: Boom? = null
        val stack = JSONObject().put("type", "vertical-stack").put("cards", JSONArray().put(JSONObject().put("type", PLAIN)))
        val vv = dashboard(stack) { card, ctx ->
            if (card.type != PLAIN) null else android.widget.FrameLayout(ctx.context).apply {
                addView(Boom(ctx.context).also { boom = it }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 40))
            }
        }
        val inner = boom!!.parent.parent as ContainedCard
        assertTrue("nested in the stack's guard", generateSequence(inner.parent as? View) { it.parent as? View }.any { it is ContainedCard })
        vv.rootView.invalidate()
        hardwareFrame(vv)
        // A touch throws: the card's guard waits for its error card, posted for the next message.
        boom!!.touchArmed = true
        touch(inner)
        assertNotNull(inner.failure)
        // In the same frame, before the swap, a view inside the failed card changes: its redraw would throw.
        boom!!.drawArmed = true
        boom!!.invalidate()
        hardwareFrame(vv, idle = false)
        assertEquals("the redraw never ran outside a catch", listOf("touch" to PLAIN), contained.toList())
        hardwareFrame(vv)
        assertTrue(inner.content is dev.glassworks.engine.vitro.ui.ErrorCardView)
        assertEquals(1, contained.size)
    }

    /** A card surface with a [Boom] inside. */
    private class BoomSurface(ctx: VitroCardContext, val boom: Boom) : CardSurface(ctx) {
        init {
            addView(boom, LayoutParams(LayoutParams.MATCH_PARENT, 40))
        }
    }

    @Test fun aRedrawInsideACardWaitingForItsErrorCardStaysInsideItsCatch() {
        var card: BoomSurface? = null
        val vv = dashboard(JSONObject().put("type", PLAIN)) { c, ctx -> if (c.type == PLAIN) BoomSurface(ctx, Boom(ctx.context)).also { card = it } else null }
        val boom = card!!.boom
        vv.rootView.invalidate()
        hardwareFrame(vv)
        boom.touchArmed = true
        touch(card!!)
        assertNotNull(card!!.failure)
        boom.drawArmed = true
        boom.invalidate()
        hardwareFrame(vv, idle = false)
        assertEquals("the redraw never ran outside a catch", listOf("touch" to PLAIN), contained.toList())
        hardwareFrame(vv)
        assertTrue(all(card!!).filterIsInstance<TextView>().any { it.text.toString() == dev.glassworks.engine.vitro.ui.ErrorCardView.TITLE })
        assertEquals(1, contained.size)
    }

    @Test fun aThrowWhenHardwareRedrawsOneViewInsideACardIsContained() {
        store.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk")))
        val vv = dashboard(JSONObject().put("type", "tile").put("entity", "light.desk"), JSONObject().put("type", "tile").put("entity", "light.desk"))
        val (card, other) = all(vv).filterIsInstance<TileCardView>()
        var armed = false
        val boom = object : View(activity) {
            override fun onDraw(canvas: Canvas) {
                if (armed) throw IllegalStateException("redraw boom")
            }
        }
        (all(card).filterIsInstance<ViewGroup>().last { it !== card }).addView(boom, ViewGroup.LayoutParams(8, 8))
        vv.rootView.invalidate()
        hardwareFrame(vv)
        // Only the view inside the card changes: Android would rebuild its list alone, from its parent's, past the card.
        armed = true
        boom.invalidate()
        hardwareFrame(vv)
        assertEquals(listOf("draw" to "tile"), contained.toList())
        hardwareFrame(vv)
        assertNotNull(card.failure)
        assertTrue(all(card).filterIsInstance<TextView>().any { it.text.toString() == dev.glassworks.engine.vitro.ui.ErrorCardView.TITLE })
        assertEquals("the other card works", null, other.failure)
    }

    /** A card surface with a camera's picture (a TextureView in its fit frame, as the players place it) and a label. */
    private class VideoSurface(ctx: VitroCardContext) : CardSurface(ctx) {
        val texture = android.view.TextureView(ctx.context)
        val label = View(ctx.context)

        init {
            val fit = CameraFitFrame(ctx.context, CameraFitFrame.CONTAIN)
            fit.addView(texture, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val host = android.widget.FrameLayout(ctx.context)
            host.addView(fit, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(host, LayoutParams(LayoutParams.MATCH_PARENT, 90))
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, 10))
        }
    }

    @Test fun aVideoFrameRedrawsItsTextureViewAloneAndAnyOtherChangeStillRecordsTheCard() {
        var card: VideoSurface? = null
        val vv = dashboard(JSONObject().put("type", PLAIN)) { c, ctx -> if (c.type == PLAIN) VideoSurface(ctx).also { card = it } else null }
        val c = card!!
        hardwareFrame(vv)
        hardwareFrame(vv)
        assertFalse(c.isInvalidated())
        // A new frame: the TextureView invalidates itself (15 or more times a second per camera). Its draw is the
        // framework's own and runs no card code: the card keeps its display list.
        c.texture.invalidate()
        assertTrue(c.texture.isInvalidated())
        assertFalse("a video frame doesn't record its card again", c.isInvalidated())
        hardwareFrame(vv)
        // Anything else inside the card still records the card, so its draw stays inside the card's catch.
        c.label.invalidate()
        assertTrue("another view's change records the card", c.isInvalidated())
        hardwareFrame(vv)
        assertEquals(emptyList<Pair<String, String?>>(), contained.toList())
    }

    // ------------------------------------------------------------------ the spill given to an island's page (IslandSpill)

    private var islands: dev.glassworks.engine.vitro.island.VitroIslandServer? = null

    private fun islandContext(): VitroCardContext {
        val server = dev.glassworks.engine.vitro.island.VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })
            .also { islands = it }
        return VitroCardContext(
            context = activity, haBase = "http://192.0.2.10:8123", store = store,
            theme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            islandServer = server, openIslandPage = { RecordingPage(activity) },
        )
    }

    /** layout-card's grid: a slot narrower than the tile in it. */
    private class Spiller(ctx: VitroCardContext) : android.widget.FrameLayout(ctx.context), dev.glassworks.engine.vitro.ui.SpillsPastEdges {
        init { clipChildren = false; clipToPadding = false }
    }

    private class Tile(ctx: VitroCardContext) : CardSurface(ctx) {
        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), android.graphics.Paint().apply { color = 0xFFFF0000.toInt() })
        }
    }

    /** A card that can't be drawn a second time: it throws, outside the card's own catch, only when drawn for an island. */
    private class ReplayBoom(ctx: VitroCardContext) : CardSurface(ctx) {
        override fun draw(canvas: Canvas) {
            if (dev.glassworks.engine.vitro.cards.IslandSpill.replaying) throw IllegalStateException("replay boom")
            super.draw(canvas)
        }
    }

    /** A card that says its content spills, with a view in it as far as [reach] px to the right of the card's left edge. */
    private class Reaching(ctx: VitroCardContext, reach: Int, shift: Float = 0f, scale: Float = 1f) : CardSurface(ctx) {
        init {
            contentSpills = true
            addView(View(ctx.context).also { it.translationX = shift; it.scaleX = scale }, LayoutParams(reach, 20))
        }
    }

    /** A section row: [first] 100 px wide at the left (its content may run past), the island 100 px wide after it. */
    private class Row(
        val ctx: VitroCardContext,
        val root: android.widget.FrameLayout,
        val first: ViewGroup,
        val island: dev.glassworks.engine.vitro.cards.WebIslandCardView,
        val islandRecords: IdentityHashMap<View, Int>,
        /** What the island's page was sent over its bridge. */
        val sent: MutableList<JSONObject>,
    )

    /** The island's page connects its bridge: what it is sent is kept in the returned list. */
    private fun connect(island: dev.glassworks.engine.vitro.cards.WebIslandCardView): MutableList<JSONObject> {
        @Suppress("UNCHECKED_CAST")
        val slots = islands!!.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, dev.glassworks.engine.vitro.island.VitroIslandServer.SlotHandler>
        val sent = java.util.Collections.synchronizedList(ArrayList<JSONObject>())
        slots.getValue(island.islandSlotId!!).onConnected { sent += it }
        return sent
    }

    private fun row(opaque: Boolean = false, first: (VitroCardContext) -> ViewGroup): Row {
        val ctx = islandContext()
        val root = android.widget.FrameLayout(activity).apply { clipChildren = false }
        val spiller = first(ctx)
        val island = dev.glassworks.engine.vitro.cards.WebIslandCardView(
            ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}""")),
        )
        if (!opaque) island.applyStyleCss("ha-card { background: none; border: none; }")
        root.addView(spiller, android.widget.FrameLayout.LayoutParams(100, 100))
        root.addView(island, android.widget.FrameLayout.LayoutParams(100, 100).apply { leftMargin = 100 })
        val records = IdentityHashMap<View, Int>()
        island.foreground = Counter(island, records, island.foreground)
        activity.setContentView(root, ViewGroup.LayoutParams(300, 200))
        return Row(ctx, root, spiller, island, records, connect(island))
    }

    private fun spillerWithTile(ctx: VitroCardContext): ViewGroup = Spiller(ctx).apply {
        addView(Tile(ctx), android.widget.FrameLayout.LayoutParams(200, 100))
    }

    /**
     * A frame as a window runs one: the layout pass and its listeners, the pre-draw listeners (which the island's spill
     * reads the cards' places in), then the display lists; then the time a render of the spill waits for at most.
     */
    private fun frame(r: Row) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        r.root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        r.root.layout(0, 0, 300, 200)
        r.root.viewTreeObserver.dispatchOnGlobalLayout()
        r.root.viewTreeObserver.dispatchOnPreDraw()
        hardwareFrame(r.root, idle = false)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(RENDER_WAIT_MS))
        // The spill's encode, back on the main thread.
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
    }

    private fun settle(r: Row) {
        frame(r)
        frame(r)
        frame(r)
    }

    private fun recorded(r: Row) = r.islandRecords[r.island] ?: 0

    /** A spill message as the page reads it (the panel writes it as its line, [dev.glassworks.engine.vitro.island.VitroIslandServer.Line]). */
    private fun JSONObject.parsedSpill(): JSONObject = (this as? dev.glassworks.engine.vitro.island.VitroIslandServer.Line)?.parsed() ?: this

    /** The spill messages the page was sent: each one's url, null for none. */
    private fun spills(r: Row): List<String?> = synchronized(r.sent) {
        r.sent.filter { it.optString("type") == "spill" }.map { it.parsedSpill() }.map { m -> m.optString("url").takeIf { !m.isNull("url") } }
    }

    @Test fun aRelayoutThatMovesTheSpillingTileRendersTheSpillAgainAtTheNewOffsetAndNeverRecordsTheIsland() {
        val r = row { spillerWithTile(it) }
        settle(r)
        // The tile is in the first section, the island 100 px right of it: the tile's origin is at -100, 0 from the island's.
        assertEquals(listOf(-100 to 0), r.island.spill.drawnOffsets())
        val before = recorded(r)
        val renders = r.island.spill.recordings
        assertTrue("it drew the tile", renders >= 1)
        assertEquals("the page got it", 1, spills(r).count { it != null })
        // Nothing changes: no frame renders it again.
        frame(r)
        frame(r)
        assertEquals(renders, r.island.spill.recordings)
        // The tile's section moves down 30 px (a card above it grew), the island's doesn't: a layout pass and nothing
        // else, no change to the island itself.
        (r.first.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = 30
        r.root.requestLayout()
        frame(r)
        assertEquals("with the tile where it is now", listOf(-100 to 30), r.island.spill.drawnOffsets())
        assertEquals("rendered again", renders + 1, r.island.spill.recordings)
        assertEquals("and sent: its top 30 px are clear now", 2, spills(r).count { it != null })
        // And it settles there.
        frame(r)
        assertEquals(renders + 1, r.island.spill.recordings)
        // The page paints it: the island's own display list holds nothing of the tile's, and never records again for it.
        assertEquals(before, recorded(r))
    }

    @Test fun aSpillingCardThatRecordsItselfAgainIsRenderedAgainAndTheSamePixelsArentSent() {
        val r = row { spillerWithTile(it) }
        settle(r)
        val renders = r.island.spill.recordings
        val messages = spills(r).size
        // The tile's state changed: its own list is rebuilt, and what the page was given of it may be old.
        r.first.getChildAt(0).invalidate()
        frame(r)
        frame(r)
        assertEquals(renders + 1, r.island.spill.recordings)
        // It draws the same red: nothing new for the page.
        assertEquals(messages, spills(r).size)
    }

    @Test fun aCulledSpillingCardIsNotDrawnAndThePageLosesIt() {
        val r = row { spillerWithTile(it) }
        settle(r)
        assertEquals(1, r.island.spill.drawnOffsets().size)
        val tile = r.first.getChildAt(0) as CardSurface
        // The masonry view's culling left it out of the column's drawing: the island doesn't bring it back.
        tile.setCulled(true)
        frame(r)
        assertEquals(emptyList<Pair<Int, Int>>(), r.island.spill.drawnOffsets())
        assertEquals("the page's spill is taken away", null, spills(r).last())
        val renders = r.island.spill.recordings
        val messages = spills(r).size
        frame(r)
        assertEquals(renders, r.island.spill.recordings)
        assertEquals(messages, spills(r).size)
        // Drawn again as it comes back into the band.
        tile.setCulled(false)
        frame(r)
        assertEquals(listOf(-100 to 0), r.island.spill.drawnOffsets())
        assertNotNull(spills(r).last())
    }

    @Test fun aCardCulledFromTheStartIsNeverDrawn() {
        val r = row { ctx -> spillerWithTile(ctx).also { (it.getChildAt(0) as CardSurface).setCulled(true) } }
        settle(r)
        assertEquals(0, r.island.spill.recordings)
        assertEquals(emptyList<Pair<Int, Int>>(), r.island.spill.drawnOffsets())
        assertTrue(spills(r).all { it == null })
    }

    @Test fun aCardTooFaintToSeeIsNotDrawn() {
        val r = row { ctx -> spillerWithTile(ctx).also { it.getChildAt(0).alpha = 0.001f } }
        settle(r)
        assertEquals(0, r.island.spill.recordings)
    }

    @Test fun aContentSpillingCardIsDrawnOnlyWhereItsContentReachesTheIsland() {
        // 150 px of content from a card 100 wide at the left: the island, 100 to 200, is reached.
        val near = row { ctx -> Spiller(ctx).apply { addView(Reaching(ctx, 150), android.widget.FrameLayout.LayoutParams(100, 100)) } }
        settle(near)
        assertEquals("content reaching the island", listOf(-100 to 0), near.island.spill.drawnOffsets())
        // 50 px of content stays inside the card: it says it spills, and nothing of it is over the island.
        val short = row { ctx -> Spiller(ctx).apply { addView(Reaching(ctx, 50), android.widget.FrameLayout.LayoutParams(100, 100)) } }
        settle(short)
        assertEquals("content that doesn't", 0, short.island.spill.recordings)
    }

    @Test fun anIslandWithNothingSpillingOntoItRendersNothing() {
        // A plain card before it, which doesn't spill: nothing to draw.
        val plain = row { ctx -> android.widget.FrameLayout(ctx.context).apply { addView(Tile(ctx), android.widget.FrameLayout.LayoutParams(100, 100)) } }
        settle(plain)
        assertEquals(0, plain.island.spill.recordings)
        val before = recorded(plain)
        frame(plain)
        frame(plain)
        assertEquals("no frame records it again", before, recorded(plain))
        assertTrue(spills(plain).all { it == null })
    }

    @Test fun anIslandWhoseCardVitroThinksOpaqueStillGivesItsPageTheSpill() {
        // The page knows its card: Bubble Card leaves its ha-card empty around its pill, which Vitro's theme reads as the
        // card's opaque color (#1221, `s-bubble-button_type-custom`: the alarm chip next to it shows in HA, under the
        // pill). Its page paints the spill under whatever card it draws.
        val r = row(opaque = true) { spillerWithTile(it) }
        settle(r)
        assertEquals(listOf(-100 to 0), r.island.spill.drawnOffsets())
        assertNotNull(spills(r).lastOrNull())
    }

    @Test fun aCardThatThrowsWhenDrawnIsReportedOnceAndTheIslandKeepsWorking() {
        val r = row { ctx -> Spiller(ctx).apply { addView(ReplayBoom(ctx), android.widget.FrameLayout.LayoutParams(200, 100)) } }
        settle(r)
        frame(r)
        // Reported once, for the spill: the island isn't failed, and the card isn't drawn there again.
        assertEquals(listOf<Pair<String, String?>>("replay" to null), contained.toList())
        assertEquals(null, r.island.failure)
    }

    @Test fun aCardThatThrewIsNeverDrawnAgainWhateverTheTreeDoes() {
        val r = row { ctx -> Spiller(ctx).apply { addView(ReplayBoom(ctx), android.widget.FrameLayout.LayoutParams(200, 100)) } }
        settle(r)
        assertEquals(1, contained.size)
        val boom = r.first.getChildAt(0) as CardSurface
        assertTrue(boom.replayFailed)
        // A layout pass, and a card view attached (the tree changed: the island finds its cards again, the dead one too).
        r.root.addView(Tile(r.ctx), android.widget.FrameLayout.LayoutParams(10, 10).apply { leftMargin = 250 })
        r.root.requestLayout()
        frame(r)
        frame(r)
        assertEquals("not reported again", 1, contained.size)
        assertEquals(emptyList<Pair<Int, Int>>(), r.island.spill.drawnOffsets())
    }

    @Test fun anIslandThatLeavesTheWindowWatchesNoCard() {
        val r = row { spillerWithTile(it) }
        settle(r)
        val tile = r.first.getChildAt(0) as CardSurface
        assertNotNull("the island watches the tile it draws", tile.replayWatchers)
        r.root.removeView(r.island)
        assertEquals("and stops when it is gone", null, tile.replayWatchers)
    }

    @Test fun anIslandWithNoPageConnectedHoldsNoCardAndAPageThatConnectsGetsTheSpill() {
        val ctx = islandContext()
        val root = android.widget.FrameLayout(activity).apply { clipChildren = false }
        val spiller = spillerWithTile(ctx)
        val island = dev.glassworks.engine.vitro.cards.WebIslandCardView(
            ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}""")),
        )
        root.addView(spiller, android.widget.FrameLayout.LayoutParams(100, 100))
        root.addView(island, android.widget.FrameLayout.LayoutParams(100, 100).apply { leftMargin = 100 })
        activity.setContentView(root, ViewGroup.LayoutParams(300, 200))
        val r = Row(ctx, root, spiller, island, IdentityHashMap(), java.util.Collections.synchronizedList(ArrayList()))
        settle(r)
        val tile = spiller.getChildAt(0) as CardSurface
        assertEquals("no page: nothing to give, nothing held", null, tile.replayWatchers)
        assertEquals(0, island.spill.recordings)
        // The page connects: it is given the spill as it is now.
        val sent = connect(island)
        frame(Row(ctx, root, spiller, island, IdentityHashMap(), sent))
        assertNotNull(tile.replayWatchers)
        assertNotNull(sent.filter { it.optString("type") == "spill" }.lastOrNull()?.parsedSpill()?.optString("url")?.takeIf { it.startsWith("data:image/png") })
    }

    @Test fun anIslandThatIsntShownDoesNoWork() {
        val r = row { spillerWithTile(it) }
        settle(r)
        r.island.visibility = View.INVISIBLE
        val renders = r.island.spill.recordings
        (r.first.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = 30
        r.root.requestLayout()
        frame(r)
        frame(r)
        assertEquals("nothing drawn while it's hidden", renders, r.island.spill.recordings)
        // Shown again, it draws the tile where it is now.
        r.island.visibility = View.VISIBLE
        frame(r)
        assertEquals(listOf(-100 to 30), r.island.spill.drawnOffsets())
    }

    @Test fun aCardThatReplacesAnotherIsFoundAndTheOldOneLetGo() {
        val r = row { spillerWithTile(it) }
        settle(r)
        val old = r.first.getChildAt(0) as CardSurface
        val renders = r.island.spill.recordings
        val fresh = Tile(r.ctx)
        r.first.removeView(old)
        r.first.addView(fresh, android.widget.FrameLayout.LayoutParams(200, 100))
        frame(r)
        assertEquals(listOf<View>(fresh), r.island.spill.cards())
        assertEquals("the old card isn't watched", null, old.replayWatchers)
        assertNotNull(fresh.replayWatchers)
        assertTrue("the new card was drawn", r.island.spill.recordings > renders)
        assertEquals(listOf(-100 to 0), r.island.spill.drawnOffsets())
    }

    @Test fun aSpillingCardsRedrawRecordsNeitherTheIslandNorTheStackItIsIn() {
        // An island in a stack, a tile before the stack that spills onto it: the tile records itself again, the island's
        // page is given it again, and neither the island nor the stack's guard records its list again.
        val ctx = islandContext()
        val root = android.widget.FrameLayout(activity).apply { clipChildren = false }
        val spiller = spillerWithTile(ctx)
        val stack = object : CardSurface(ctx) {}
        // The stack's own card is empty as well, or it hides what is under the island (HA's opaque ha-card does).
        stack.applyStyleCss("ha-card { background: none; border: none; }")
        val island = dev.glassworks.engine.vitro.cards.WebIslandCardView(
            ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}""")),
        )
        island.applyStyleCss("ha-card { background: none; border: none; }")
        stack.addView(island, android.widget.FrameLayout.LayoutParams(100, 100))
        root.addView(spiller, android.widget.FrameLayout.LayoutParams(100, 100))
        root.addView(stack, android.widget.FrameLayout.LayoutParams(100, 100).apply { leftMargin = 100 })
        val records = IdentityHashMap<View, Int>()
        island.foreground = Counter(island, records, island.foreground)
        stack.foreground = Counter(stack, records, stack.foreground)
        activity.setContentView(root, ViewGroup.LayoutParams(300, 200))
        val r = Row(ctx, root, spiller, island, records, connect(island))
        settle(r)
        assertEquals("the island's page gets the tile", listOf(-100 to 0), island.spill.drawnOffsets())
        val islandBefore = records[island] ?: 0
        val stackBefore = records[stack] ?: 0
        val renders = island.spill.recordings
        spiller.getChildAt(0).invalidate()
        frame(r)
        frame(r)
        assertEquals("drawn again for the page", renders + 1, island.spill.recordings)
        assertEquals("the island didn't record", islandBefore, records[island] ?: 0)
        assertEquals("the stack didn't", stackBefore, records[stack] ?: 0)
    }

    @Test fun aChildsTransformCountsWhereAContentSpillingCardReaches() {
        // A child at the card's left edge, 50 wide, shifted 120 px right by its translation: it lies over the island.
        val shifted = row { ctx -> Spiller(ctx).apply { addView(Reaching(ctx, 50, shift = 120f), android.widget.FrameLayout.LayoutParams(100, 100)) } }
        settle(shifted)
        assertEquals(listOf(-100 to 0), shifted.island.spill.drawnOffsets())
        // The same child scaled 4x about its middle: 25 +- 100 px, so it reaches 125.
        val scaled = row { ctx -> Spiller(ctx).apply { addView(Reaching(ctx, 50, scale = 4f), android.widget.FrameLayout.LayoutParams(100, 100)) } }
        settle(scaled)
        assertEquals(listOf(-100 to 0), scaled.island.spill.drawnOffsets())
        // Neither moved, nor scaled: it stops at 50.
        val plain = row { ctx -> Spiller(ctx).apply { addView(Reaching(ctx, 50), android.widget.FrameLayout.LayoutParams(100, 100)) } }
        settle(plain)
        assertEquals(0, plain.island.spill.recordings)
    }

    @Test fun shellUsesHardwareLayerOnlyWhileModalCoversItAndHasNoSurfaceChild() {
        store.putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall", "brightness" to 180, "supported_color_modes" to listOf("brightness"))))
        val vv = dashboard(JSONObject().put("type", "tile").put("entity", "light.hall"))
        assertEquals(View.LAYER_TYPE_NONE, vv.shell.layerType)
        vv.openMoreInfo("light.hall")
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("shell cached behind open MoreInfoSheet", View.LAYER_TYPE_HARDWARE, vv.shell.layerType)
        vv.closeMoreInfo()
        vv.tidyMoreInfo()
        assertEquals("shell layer released once sheet closes", View.LAYER_TYPE_NONE, vv.shell.layerType)

        // A SurfaceView or TextureView descendant inside shell disables shell layering so live video surfaces never go blank.
        val surface = android.view.SurfaceView(activity)
        vv.shell.addView(surface)
        vv.openMoreInfo("light.hall")
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(View.LAYER_TYPE_NONE, vv.shell.layerType)
        vv.closeMoreInfo()
        vv.tidyMoreInfo()
        vv.shell.removeView(surface)

        // A visible IslandCard (web card / iframe) disables shell layering even before GeckoView mounts a SurfaceView,
        // while a hidden GONE IslandCard on an inactive cached tab does not block layering on the active tab.
        val webCard = object : View(activity), dev.glassworks.engine.vitro.cards.IslandCard {
            override val islandConfig = dev.glassworks.engine.vitro.model.CardConfig("iframe", JSONObject())
            override fun holds(pages: Set<dev.glassworks.engine.Page>) = false
            override fun setShown(shown: Boolean) = Unit
            override fun handOff(): dev.glassworks.engine.vitro.cards.WebIslandCardView.Island? = null
            override fun release() = Unit
        }
        vv.shell.addView(webCard)
        vv.openMoreInfo("light.hall")
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("visible IslandCard blocks shell layer", View.LAYER_TYPE_NONE, vv.shell.layerType)
        vv.closeMoreInfo()
        vv.tidyMoreInfo()

        webCard.visibility = View.GONE
        vv.openMoreInfo("light.hall")
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("hidden cached-tab IslandCard does not block shell layer", View.LAYER_TYPE_HARDWARE, vv.shell.layerType)

        // A late-attaching video TextureView (LiveCameraFeed.open) lifts an already-active shell hardware layer immediately.
        val lateCamera = android.view.TextureView(activity)
        vv.shell.addView(lateCamera)
        dev.glassworks.engine.vitro.ui.LayerPool.liftLayersAbove(lateCamera)
        assertEquals("late-attaching camera TextureView lifts shell layer", View.LAYER_TYPE_NONE, vv.shell.layerType)
        vv.shell.removeView(lateCamera)
        vv.closeMoreInfo()
        vv.tidyMoreInfo()

        // A short one-shot transition or tap ripple (~200 ms) behind the scrim does not trip the sustained burst guard,
        // and 2 Hz multi-card update bursts keep the shell layer active, while sustained >= 4 Hz redraws spanning >= 450 ms
        // (e.g. 5 Hz live stream or 15 fps analog seconds hand) drop the layer for the rest of the modal session.
        val liveChild = View(activity)
        vv.shell.addView(liveChild, android.widget.LinearLayout.LayoutParams(40, 40))
        hardwareFrame(vv)
        vv.openMoreInfo("light.hall")
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        hardwareFrame(vv)
        assertEquals(View.LAYER_TYPE_HARDWARE, vv.shell.layerType)
        repeat(6) {
            liveChild.invalidate()
            hardwareFrame(vv)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(36))
        }
        assertEquals("short one-shot 200 ms transition keeps shell hardware layer", View.LAYER_TYPE_HARDWARE, vv.shell.layerType)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1000))

        repeat(6) {
            // Multiple invalidations in the same burst collapse into one redraw frame.
            liveChild.invalidate()
            liveChild.invalidate()
            liveChild.invalidate()
            hardwareFrame(vv)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(500))
        }
        assertEquals("2 Hz live dashboard keeps shell hardware layer", View.LAYER_TYPE_HARDWARE, vv.shell.layerType)

        repeat(4) {
            liveChild.invalidate()
            hardwareFrame(vv)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(200))
        }
        assertEquals("5 Hz rapid invalidation drops shell hardware layer", View.LAYER_TYPE_NONE, vv.shell.layerType)
        vv.closeMoreInfo()
        vv.tidyMoreInfo()

        // Reopening a modal after closing resets the burst guard so a quiet dashboard layers again.
        vv.openMoreInfo("light.hall")
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("shell layer guard resets on next modal open", View.LAYER_TYPE_HARDWARE, vv.shell.layerType)
        vv.closeMoreInfo()
        vv.tidyMoreInfo()
    }

    @Test fun aWebCardThatShowsBehindADialogTakesTheShellsLayerOff() {
        store.putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall")))
        val ctx = islandContext()
        val cards = listOf(
            dev.glassworks.engine.vitro.cards.WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}"""))),
            dev.glassworks.engine.vitro.cards.IframeCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "iframe", "url": "https://example.com"}"""))),
        )
        for (card in cards) {
            val vv = dashboard(JSONObject().put("type", "tile").put("entity", "light.hall"))
            // In a card whose condition isn't met.
            val hidden = android.widget.FrameLayout(activity).apply { visibility = View.GONE; addView(card, android.widget.FrameLayout.LayoutParams(100, 100)) }
            vv.shell.addView(hidden)
            vv.openMoreInfo("light.hall")
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertEquals(View.LAYER_TYPE_HARDWARE, vv.shell.layerType)
            hidden.visibility = View.VISIBLE
            assertEquals("${card.javaClass.simpleName} would stay blank", View.LAYER_TYPE_NONE, vv.shell.layerType)
            vv.closeMoreInfo()
            vv.tidyMoreInfo()
        }
    }

    @Test fun theShellsLayerGoesWhenMemoryRunsLow() {
        store.putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall")))
        val vv = dashboard(JSONObject().put("type", "tile").put("entity", "light.hall"))
        fun open() = vv.openMoreInfo("light.hall").also { org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        open()
        assertEquals(View.LAYER_TYPE_HARDWARE, vv.shell.layerType)
        @Suppress("DEPRECATION") vv.keptViews.lowMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(View.LAYER_TYPE_NONE, vv.shell.layerType)
        vv.closeMoreInfo()
        vv.tidyMoreInfo()
        open()
        assertEquals("the next dialog has it again", View.LAYER_TYPE_HARDWARE, vv.shell.layerType)
    }

    companion object {
        const val PLAIN = "custom:test-plain"

        /** Past the longest a render of an island's spill waits (IslandSpill.MIN_GAP_MS). */
        const val RENDER_WAIT_MS = 200L
    }
}

/**
 * Android 6 and 7, where a change climbs through `invalidateChildInParent` without saying which view changed: a video's
 * [CameraFitFrame] marks its TextureView's frame ([VideoRedraw]) for the card guards above it, for the rest of that
 * main-thread message only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class VideoRedrawLegacyTest {
    private val context = org.robolectric.RuntimeEnvironment.getApplication()

    @After fun reset() = VideoRedraw.resetForTest()

    @Suppress("DEPRECATION")
    @Test fun aVideoFramesChangeIsMarkedForTheCardsAboveItUntilTheMessageEnds() {
        val card = android.widget.FrameLayout(context)
        val other = android.widget.FrameLayout(context)
        val fit = CameraFitFrame(context, CameraFitFrame.CONTAIN)
        card.addView(fit)
        fit.addView(android.view.TextureView(context))
        fit.invalidateChildInParent(IntArray(2), android.graphics.Rect(0, 0, 10, 10))
        assertTrue("the guard above the video hears a video frame", VideoRedraw.isVideoFrame(card))
        assertFalse("a guard elsewhere doesn't", VideoRedraw.isVideoFrame(other))
        // The next main-thread message: whatever changes then isn't the video's.
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertFalse(VideoRedraw.isVideoFrame(card))
    }

    @Suppress("DEPRECATION")
    @Test fun anImagesChangeInAFitFrameIsNotAVideoFrame() {
        // MJPEG draws into an ImageView, whose draw runs app code: its card still records itself again.
        val card = android.widget.FrameLayout(context)
        val fit = CameraFitFrame(context, CameraFitFrame.FILL)
        card.addView(fit)
        fit.addView(android.widget.ImageView(context))
        fit.invalidateChildInParent(IntArray(2), android.graphics.Rect(0, 0, 10, 10))
        assertFalse(VideoRedraw.isVideoFrame(card))
    }
}
