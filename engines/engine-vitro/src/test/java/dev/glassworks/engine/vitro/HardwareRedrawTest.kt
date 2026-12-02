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
import dev.glassworks.engine.vitro.cards.SensorGraphCardView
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
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val contained = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()

    @Before fun listen() {
        VitroFailures.resetForTest()
        VitroFailures.listener = { where, type, _ -> contained += where to type }
    }

    @After fun stopListening() {
        VitroFailures.listener = null
        runCatching { islands?.stop() }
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
        vv.contextFactory = { theme ->
            VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
                accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { ids, _, done ->
                    val now = System.currentTimeMillis() / 1000.0
                    done(ids.associateWith { (0 until 48).map { i -> HistoryPoint(now - (48 - i) * 1800, 20.0 + (i % 7) * 0.3) } })
                },
                subscribeTemplate = { _, _ -> {} },
                // HA's error card shows its title to an administrator.
                haUser = { JSONObject().put("id", "u1").put("is_admin", true) },
            )
        }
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
        val card = all(vv).filterIsInstance<SensorGraphCardView>().single()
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

    // ------------------------------------------------------------------ the spill replayed over an island (IslandSpill)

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

    /** A card that can't be drawn a second time: it throws, outside the card's own catch, only in an island's replay. */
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
    )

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
        return Row(ctx, root, spiller, island, records)
    }

    private fun spillerWithTile(ctx: VitroCardContext): ViewGroup = Spiller(ctx).apply {
        addView(Tile(ctx), android.widget.FrameLayout.LayoutParams(200, 100))
    }

    /**
     * A frame as a window runs one: the layout pass and its listeners, the pre-draw listeners (which the island's replay
     * reads the cards' places in), then the display lists.
     */
    private fun frame(r: Row) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        r.root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        r.root.layout(0, 0, 300, 200)
        r.root.viewTreeObserver.dispatchOnGlobalLayout()
        r.root.viewTreeObserver.dispatchOnPreDraw()
        hardwareFrame(r.root, idle = false)
    }

    private fun settle(r: Row) {
        frame(r)
        frame(r)
        frame(r)
    }

    private fun recorded(r: Row) = r.islandRecords[r.island] ?: 0

    @Test fun aRelayoutThatMovesTheSpillingTileRecordsTheIslandAgainAtTheNewOffset() {
        val r = row { spillerWithTile(it) }
        settle(r)
        // The tile is in the first section, the island 100 px right of it: the tile's origin is at -100, 0 from the island's.
        assertEquals(listOf(-100 to 0), r.island.spill.drawnOffsets())
        val before = recorded(r)
        val replays = r.island.spill.recordings
        assertTrue("it drew the tile", replays >= 1)
        // Nothing changes: no frame records the island again.
        frame(r)
        frame(r)
        assertEquals("an unchanged island keeps its list", before, recorded(r))
        assertEquals(replays, r.island.spill.recordings)
        // The tile's section moves down 30 px (a card above it grew), the island's doesn't: a layout pass and nothing
        // else, no change to the island itself.
        (r.first.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = 30
        r.root.requestLayout()
        frame(r)
        assertEquals("the island recorded again", before + 1, recorded(r))
        assertEquals("with the tile where it is now", listOf(-100 to 30), r.island.spill.drawnOffsets())
        // And it settles there.
        frame(r)
        assertEquals(before + 1, recorded(r))
    }

    @Test fun aSpillingCardThatRecordsItselfAgainRecordsTheIslandAgain() {
        val r = row { spillerWithTile(it) }
        settle(r)
        val before = recorded(r)
        // The tile's state changed: its own list is rebuilt, and what the island recorded of it is old.
        r.first.getChildAt(0).invalidate()
        frame(r)
        frame(r)
        assertEquals(before + 1, recorded(r))
    }

    /**
     * A spilling card's section that skips its children in the normal pass (a swipe-card's off-page clip, a culled card),
     * so a view under the card is first recorded by the island's replay, dirty, while the replay runs.
     */
    private class Holding(ctx: VitroCardContext) : android.widget.FrameLayout(ctx.context), dev.glassworks.engine.vitro.ui.SpillsPastEdges {
        var hold = true
        init { clipChildren = false; clipToPadding = false }
        override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean =
            if (hold) false else super.drawChild(canvas, child, drawingTime)
    }

    /** What a surface saw when its view's display list was recorded: in a replay, and whether it left its fill out. */
    private class Seen(val bg: Drawable) : Drawable() {
        val log = ArrayList<Pair<Boolean, Boolean>>()
        override fun draw(canvas: Canvas) {
            log += dev.glassworks.engine.vitro.cards.IslandSpill.replaying to dev.glassworks.engine.vitro.cards.IslandSpill.skipsFillOf(bg)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Drawable API") override fun getOpacity() = PixelFormat.TRANSPARENT
    }

    @Test fun aViewUnderAReplayedCardThatRecordsDuringTheReplayKeepsItsFillForNormalFrames() {
        lateinit var holding: Holding
        lateinit var tile: Tile
        lateinit var inner: View
        val r = row {
            holding = Holding(it)
            tile = Tile(it)
            inner = View(activity).apply {
                background = dev.glassworks.engine.vitro.ui.HaCardDrawable().apply { setColor(0xFF00AA00.toInt()); setStroke(1, 0xFFFFFFFF.toInt()) }
            }
            // In the half of the 200 px tile the 100 px island lies under (the replay clips to the island).
            tile.addView(inner, android.widget.FrameLayout.LayoutParams(40, 40).apply { leftMargin = 120 })
            holding.addView(tile, android.widget.FrameLayout.LayoutParams(200, 100))
            holding
        }
        val tileSeen = Seen(tile.background ?: dev.glassworks.engine.vitro.ui.HaCardDrawable().also { tile.background = it })
        tile.foreground = tileSeen
        val innerSeen = Seen(inner.background)
        inner.foreground = innerSeen
        settle(r)
        assertTrue("the island replayed the tile", r.island.spill.recordings >= 1)
        // The nested view was recorded by the replay, dirty (nothing else drew it): with its fill.
        assertTrue("recorded during the replay", innerSeen.log.isNotEmpty() && innerSeen.log.all { it.first })
        assertTrue("whole, as it is drawn in normal frames", innerSeen.log.none { it.second })
        // The replayed card's own surface is the one that leaves its fill out.
        assertTrue("the card's own surface is skipped in the replay", tileSeen.log.isNotEmpty() && tileSeen.log.all { it.first && it.second })
        // The section draws normally now: the nested view keeps the list it recorded in the replay, which has its fill.
        holding.hold = false
        val recordedInReplay = innerSeen.log.size
        holding.invalidate()
        tile.invalidate()
        frame(r)
        frame(r)
        assertEquals("the nested view's list is the one recorded in the replay", recordedInReplay, innerSeen.log.size)
        assertTrue("and the card's own, in a normal frame, paints whole", tileSeen.log.any { !it.first && !it.second })
    }

    @Test fun aCulledSpillingCardIsNotReplayed() {
        val r = row { spillerWithTile(it) }
        settle(r)
        assertEquals(1, r.island.spill.drawnOffsets().size)
        val tile = r.first.getChildAt(0) as CardSurface
        // The masonry view's culling left it out of the column's drawing: the island doesn't bring it back.
        tile.setCulled(true)
        frame(r)
        assertEquals(emptyList<Pair<Int, Int>>(), r.island.spill.drawnOffsets())
        val replays = r.island.spill.recordings
        frame(r)
        assertEquals(replays, r.island.spill.recordings)
        // Drawn again as it comes back into the band.
        tile.setCulled(false)
        frame(r)
        assertEquals(listOf(-100 to 0), r.island.spill.drawnOffsets())
    }

    @Test fun aCardCulledFromTheStartIsNeverReplayed() {
        val r = row { ctx -> spillerWithTile(ctx).also { (it.getChildAt(0) as CardSurface).setCulled(true) } }
        settle(r)
        assertEquals(0, r.island.spill.recordings)
        assertEquals(emptyList<Pair<Int, Int>>(), r.island.spill.drawnOffsets())
    }

    @Test fun aCardTooFaintToSeeIsNotReplayed() {
        val r = row { ctx -> spillerWithTile(ctx).also { it.getChildAt(0).alpha = 0.001f } }
        settle(r)
        assertEquals(0, r.island.spill.recordings)
    }

    @Test fun aContentSpillingCardIsReplayedOnlyWhereItsContentReachesTheIsland() {
        // 150 px of content from a card 100 wide at the left: the island, 100 to 200, is reached.
        val near = row { ctx -> Spiller(ctx).apply { addView(Reaching(ctx, 150), android.widget.FrameLayout.LayoutParams(100, 100)) } }
        settle(near)
        assertEquals("content reaching the island", listOf(-100 to 0), near.island.spill.drawnOffsets())
        // 50 px of content stays inside the card: it says it spills, and nothing of it is over the island.
        val short = row { ctx -> Spiller(ctx).apply { addView(Reaching(ctx, 50), android.widget.FrameLayout.LayoutParams(100, 100)) } }
        settle(short)
        assertEquals("content that doesn't", 0, short.island.spill.recordings)
    }

    @Test fun anIslandWithNothingSpillingOntoItRecordsNothingExtra() {
        // A plain card before it, which doesn't spill: nothing to replay.
        val plain = row { ctx -> android.widget.FrameLayout(ctx.context).apply { addView(Tile(ctx), android.widget.FrameLayout.LayoutParams(100, 100)) } }
        settle(plain)
        assertEquals(0, plain.island.spill.recordings)
        val before = recorded(plain)
        frame(plain)
        frame(plain)
        assertEquals("no frame records it again", before, recorded(plain))
        // A spilling card before an island whose card is opaque: HA hides it, so nothing is replayed.
        val opaque = row(opaque = true) { spillerWithTile(it) }
        settle(opaque)
        assertEquals(0, opaque.island.spill.recordings)
        val beforeOpaque = recorded(opaque)
        frame(opaque)
        assertEquals(beforeOpaque, recorded(opaque))
    }

    @Test fun aCardThatThrowsWhenReplayedIsReportedOnceAndTheIslandKeepsWorking() {
        val r = row { ctx -> Spiller(ctx).apply { addView(ReplayBoom(ctx), android.widget.FrameLayout.LayoutParams(200, 100)) } }
        settle(r)
        frame(r)
        // Reported once, for the replay: the island isn't failed, and the card isn't drawn there again.
        assertEquals(listOf<Pair<String, String?>>("replay" to null), contained.toList())
        assertEquals(null, r.island.failure)
    }

    @Test fun aCardThatThrewIsNeverReplayedAgainWhateverTheTreeDoes() {
        val r = row { ctx -> Spiller(ctx).apply { addView(ReplayBoom(ctx), android.widget.FrameLayout.LayoutParams(200, 100)) } }
        settle(r)
        assertEquals(1, contained.size)
        val boom = r.first.getChildAt(0) as CardSurface
        assertTrue(boom.replayFailed)
        val before = recorded(r)
        // A layout pass, and a card view attached (the tree changed: the island finds its cards again, the dead one too).
        r.root.addView(Tile(r.ctx), android.widget.FrameLayout.LayoutParams(10, 10).apply { leftMargin = 250 })
        r.root.requestLayout()
        frame(r)
        frame(r)
        assertEquals("not reported again", 1, contained.size)
        assertEquals("the island doesn't record again", before, recorded(r))
        assertEquals(emptyList<Pair<Int, Int>>(), r.island.spill.drawnOffsets())
    }

    @Test fun anIslandThatLeavesTheWindowWatchesNoCard() {
        val r = row { spillerWithTile(it) }
        settle(r)
        val tile = r.first.getChildAt(0) as CardSurface
        assertNotNull("the island watches the tile it replays", tile.replayWatchers)
        r.root.removeView(r.island)
        assertEquals("and stops when it is gone", null, tile.replayWatchers)
    }

    @Test fun anIslandWhoseCardStopsLettingThroughDropsItsCards() {
        val r = row { spillerWithTile(it) }
        settle(r)
        val tile = r.first.getChildAt(0) as CardSurface
        assertNotNull(tile.replayWatchers)
        // A template turned its card opaque: nothing lies under it any more, so nothing is held or watched.
        r.island.applyStyleCss("ha-card { background: #112233; }")
        frame(r)
        assertEquals(null, tile.replayWatchers)
        val before = recorded(r)
        frame(r)
        frame(r)
        assertEquals(before, recorded(r))
        // And back: the cards are found again.
        r.island.applyStyleCss("ha-card { background: none; }")
        frame(r)
        assertNotNull(tile.replayWatchers)
        assertEquals(listOf(-100 to 0), r.island.spill.drawnOffsets())
    }

    @Test fun anIslandThatIsntShownDoesNoWork() {
        val r = row { spillerWithTile(it) }
        settle(r)
        r.island.visibility = View.INVISIBLE
        val replays = r.island.spill.recordings
        (r.first.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = 30
        r.root.requestLayout()
        frame(r)
        frame(r)
        assertEquals("nothing recorded while it's hidden", replays, r.island.spill.recordings)
        assertEquals(listOf(-100 to 0), r.island.spill.drawnOffsets())
        // Shown again, it draws the tile where it is now.
        r.island.visibility = View.VISIBLE
        frame(r)
        assertEquals(listOf(-100 to 30), r.island.spill.drawnOffsets())
    }

    @Test fun aCardThatReplacesAnotherIsFoundAndTheOldOneLetGo() {
        val r = row { spillerWithTile(it) }
        settle(r)
        val old = r.first.getChildAt(0) as CardSurface
        val before = recorded(r)
        val fresh = Tile(r.ctx)
        r.first.removeView(old)
        r.first.addView(fresh, android.widget.FrameLayout.LayoutParams(200, 100))
        frame(r)
        assertEquals(listOf<View>(fresh), r.island.spill.cards())
        assertEquals("the old card isn't watched", null, old.replayWatchers)
        assertNotNull(fresh.replayWatchers)
        assertEquals("the island recorded the new card", before + 1, recorded(r))
        assertEquals(listOf(-100 to 0), r.island.spill.drawnOffsets())
    }

    @Test fun aSpillingCardsRedrawRecordsOnlyTheIslandNotTheStackItIsIn() {
        // An island in a stack, a tile before the stack that spills onto it: the tile records itself again, the island
        // follows, and the stack's guard keeps its own list (the island is the nearest card to what changed).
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
        val r = Row(ctx, root, spiller, island, records)
        settle(r)
        assertEquals("the island replays the tile", listOf(-100 to 0), island.spill.drawnOffsets())
        val islandBefore = records[island] ?: 0
        val stackBefore = records[stack] ?: 0
        spiller.getChildAt(0).invalidate()
        frame(r)
        frame(r)
        assertEquals("the island recorded again", islandBefore + 1, records[island] ?: 0)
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

    companion object {
        const val PLAIN = "custom:test-plain"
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
