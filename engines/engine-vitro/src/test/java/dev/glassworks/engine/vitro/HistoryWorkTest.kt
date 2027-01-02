/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaHistory
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.HistoryPoints
import dev.glassworks.engine.vitro.cards.HistoryResult
import dev.glassworks.engine.vitro.cards.HistoryWork
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.MoreInfoHistoryView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.cards.defaultHistoryChartHeight
import dev.glassworks.engine.vitro.cards.stateHistoryLineSpec
import dev.glassworks.engine.vitro.clarity.ClaritySheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import java.lang.ref.WeakReference
import java.time.Duration
import java.util.concurrent.CountDownLatch

/** A history's lines, made off the main thread ([HistoryWork]): which are drawn, and that they're a full pass's. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class HistoryWorkTest {
    private val main = shadowOf(Looper.getMainLooper())
    private var now = 1_765_382_400_000L
    private val minute = now / 60_000
    private val ids = listOf("sensor.a", "sensor.b")
    private val store = EntityStore().apply {
        for (id in ids) putLocal(EntityState(id, "20", mapOf("friendly_name" to id, "unit_of_measurement" to "°C")))
    }
    private var stream: ((JSONObject, Boolean) -> Unit)? = null
    private var refuse: ((JSONObject?) -> Unit)? = null
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store = store, now = { now }, haConfig = { JSONObject().put("version", "2026.12.1") },
            subscribeWsFresh = { message, onEvent, onError ->
                if (message().optString("type") == "history/stream") {
                    stream = onEvent
                    refuse = onError
                }
                { }
            }, callWs = { _, done -> done(false, null, null) }), viewIndex = -1)
    }
    private val work by lazy { HistoryWork(Handler(Looper.getMainLooper())) }

    /** Jobs an earlier test in this process never let finish: they stay counted. */
    private val left = graphWorkLeft()

    private fun until(what: String, there: () -> Boolean) {
        repeat(1_000) {
            main.idle()
            if (there()) return
            Thread.sleep(2)
        }
        error("never: $what")
    }

    private fun drain() = until("the graph threads are done") { GraphWork.pending.get() <= left }.also { main.idle() }

    /** What [meanwhile] does, and then [after] each task of the main thread, while the lines [view] needs for what [asks] sent are being made. */
    private fun whileMade(view: View, asks: () -> Unit, after: () -> Unit = {}, meanwhile: () -> Unit) {
        val hold = CountDownLatch(1)
        GraphWork.lines.execute { hold.await() }
        try {
            asks()
            until("the lines are asked for") { ReflectionHelpers.getField<HistoryWork>(view, "work").waiting }
            meanwhile()
            main.idle()
        } finally {
            hold.countDown()
        }
        val late = System.nanoTime() + 10_000_000_000
        while (!main.isIdle || GraphWork.pending.get() > left) {
            check(System.nanoTime() < late) { "the graph threads never got done" }
            if (main.isIdle) Thread.sleep(2) else main.runOneTask().also { after() }
        }
    }

    private fun value(at: Long) = JSONObject().put("s", if (at % 97 == 0L) "unavailable" else (20 + at * 7 % 13 / 10.0).toString()).put("lu", at * 60.0)

    private fun send(first: Boolean, values: List<Pair<String, List<Long>>>) =
        stream!!(JSONObject().put("states", JSONObject().apply { for ((id, at) in values) put(id, JSONArray(at.map(::value))) }), first)

    private fun send(first: Boolean, id: String, at: List<Long>) = send(first, listOf(id to at))

    private fun sendAll() = send(true, ids.mapIndexed { n, id -> id to (1500L downTo 1L).map { minute - it - n } })

    private fun <V : View> show(view: V, width: Int = 400): V {
        activity.setContentView(FrameLayout(activity).also { it.addView(view, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        main.idle()
        return view
    }

    private fun card() = show(HistoryGraphCardView(ctx, LovelaceParser.parseCard(
        JSONObject().put("type", "history-graph").put("hours_to_show", 24).put("entities", JSONArray(ids)))))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun hosts(v: View) = all(v).filterIsInstance<ZoomableChart>()

    /** What [v]'s only line chart is drawn from. */
    private fun spec(v: View): LineChartSpec {
        val drawn = ReflectionHelpers.getField<Any>(v, "content")
        if (v is MoreInfoHistoryView) return ReflectionHelpers.getField<List<LineChartSpec>>(drawn, "specs").single()
        return ReflectionHelpers.getField<List<Pair<LineChartSpec, Any>>>(drawn, "lines").single().first
    }

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun render(card: View) { ReflectionHelpers.callInstanceMethod<Any>(card, "render") }

    @Test fun ofThoseAskedForMeanwhileOnlyTheLastIsMade() {
        val made = java.util.Collections.synchronizedList(ArrayList<Int>())
        val drawn = ArrayList<Int>()
        val hold = CountDownLatch(1)
        work.run(false, { hold.await(); made += 1; 1 }) { drawn += it }
        for (n in 2..9) work.run(false, { made += n; n }) { drawn += it }
        assertTrue(work.waiting)
        hold.countDown()
        drain()
        assertEquals("the one on its way, then the newest", listOf(1, 9), made.toList())
        assertEquals("both are drawn: a sensor that never rests doesn't stop its chart", listOf(1, 9), drawn)
        assertTrue("nothing more to come", !work.waiting)
    }

    @Test fun whatWasDroppedIsntDrawnAndTheNextIs() {
        val drawn = ArrayList<Int>()
        work.run(false, { 1 }) { drawn += it }
        work.run(false, { 2 }) { drawn += it }
        work.drop()
        assertTrue(!work.waiting)
        work.run(false, { 3 }) { drawn += it }
        assertTrue(work.waiting)
        drain()
        assertEquals(listOf(3), drawn)
    }

    @Test fun whatADrawingAsksForIsNewerThanWhatWaited() {
        val drawn = ArrayList<Int>()
        work.run(false, { 1 }) { work.run(false, { 3 }) { drawn += it } }
        work.run(false, { 2 }) { drawn += it }
        drain()
        assertEquals(listOf(3), drawn)
    }

    @Test fun oneThatFailsDoesntHoldUpTheNext() {
        val drawn = ArrayList<Int>()
        work.run<Int>(false, { error("broken") }) { drawn += it }
        work.run(false, { 2 }) { drawn += it }
        drain()
        work.run(false, { 3 }) { drawn += it }
        drain()
        assertEquals(listOf(2, 3), drawn)
    }

    @Test fun aLightOneIsDrawnAtOnceAndNoOlderOneAfterIt() {
        val drawn = ArrayList<Int>()
        val hold = CountDownLatch(1)
        work.run(false, { hold.await(); 1 }) { drawn += it }
        work.run(false, { 2 }) { drawn += it }
        work.run(true, { 3 }) { drawn += it }
        assertEquals("at once", listOf(3), drawn)
        assertTrue(!work.waiting)
        work.run(false, { 4 }) { drawn += it }
        hold.countDown()
        drain()
        assertEquals("the heavy ones before it are too old, the one after isn't", listOf(3, 4), drawn)
    }

    /** A chart's first [HistoryWork.light] values are drawn as they come; then more of them, and few again. */
    @Test fun aCardGoesFromALightHistoryToAHeavyOneAndBack() {
        val card = card()
        fun send(count: Long, first: Boolean = true) = send(first, ids[0], (count downTo 1L).map { minute - it })
        send(200)
        drain()
        val few = spec(card)
        lateinit var again: LineChartSpec
        whileMade(card, { now += 60_000; send(1_400) }) {
            assertSame("the light one stays", few, spec(card))
            // Few again, while the many are being made.
            now += 60_000
            send(200)
            until("drawn on the main thread") { spec(card).xMax == now }
            again = spec(card)
        }
        assertSame("not the many, which are older", again, spec(card))
        now += 60_000
        send(1_400)
        drain()
        assertTrue("and many once more", spec(card).lines.first().xs.size > again.lines.first().xs.size && spec(card).xMax == now)
    }

    @Test fun aLightHistoryIsDrawnWithoutTheLinesThread() {
        val hold = CountDownLatch(1)
        GraphWork.lines.execute { hold.await() }
        try {
            val card = card()
            // The most a parity case has (history-graph-legend-more: 852).
            send(true, ids.map { id -> id to (450L downTo 1L).map { minute - it } })
            drain()
            assertEquals(1, hosts(card).size)
            val info = show(MoreInfoHistoryView(ctx, ids[0], {}))
            send(true, ids[0], (900L downTo 1L).map { minute - it })
            main.idle()
            assertEquals("nor More Info's, not even its answer", 1 to left, hosts(info).size to GraphWork.pending.get())
        } finally {
            hold.countDown()
        }
    }

    /** Each minute of an hour, with a new value or without one, the card draws what a full pass on the spot gives. */
    @Test fun overAnHourItDrawsWhatAFullPassGives() {
        val card = card()
        sendAll()
        drain()
        var sampled = false
        for (m in 0..60L) {
            now += 60_000
            if (m % 3 != 0L) send(false, ids[(m % 2).toInt()], listOf(minute + m)) else render(card)
            drain()
            val drawn = spec(card)
            assertEquals("minute $m: the window's end", now, drawn.xMax)
            val history = ReflectionHelpers.getField<HistoryResult>(card, "history")
            val full = stateHistoryLineSpec(ctx, history.line.single(), now - 24 * 3_600_000, now, ReflectionHelpers.callInstanceMethod(card, "chartWidthCss"),
                ReflectionHelpers.callInstanceMethod(card, "getNames"), emptyMap(), true, "", null, null, false).first
            assertEquals(full.xMin, drawn.xMin)
            assertEquals(full.lines.size, drawn.lines.size)
            for ((a, b) in full.lines.zip(drawn.lines)) {
                assertArrayEquals("minute $m", a.xs, b.xs, 0.0)
                assertArrayEquals("minute $m", a.ys, b.ys, 0.0)
                sampled = sampled || a.xs.size < 1_400
            }
        }
        assertTrue("some were left out for the width", sampled)
    }

    /** The lines thread reads a result while the next answer is joined: the stream adds, sorts and drops states meanwhile. */
    @Test fun theNextAnswerDoesntChangeAResult() {
        val stream = HaGraph.Stream(1.0)
        fun answer(from: Long, to: Long) = JSONObject().put("states", JSONObject().put("climate.a", JSONArray((from..to).map {
            JSONObject().put("s", "heat").put("a", JSONObject().put("current_temperature", 20 + it % 7)).put("lu", it * 60.0)
        })).put("sensor.a", JSONArray((from..to).map(::value))))
        fun join(from: Long, to: Long) = HaHistory.compute({ store[it] }, stream.process(answer(from, to), to * 60_000), listOf("sensor.a", "climate.a"), "°C")
        fun said(r: HistoryResult) = r.line.flatMap { it.data }.map { e -> e.entityId to e.states.map { Triple(it.state, it.lastChanged, it.attributes?.toString()) } }
        val result = join(minute - 50, minute)
        val before = said(result)
        assertEquals(listOf(51, 51), before.map { it.second.size })
        // More of them, late ones, and the oldest gone, whose last one the stream moves to the window's start.
        join(minute + 1, minute + 10)
        join(minute + 5, minute + 40)
        assertEquals(before, said(result))
    }

    @Test fun theFirstDrawingDoesntWaitForAnotherCardsAnswer() {
        val hold = CountDownLatch(1)
        val card = card()
        sendAll()
        until("the history is read") { ReflectionHelpers.getField<Any?>(card, "history") != null }
        GraphWork.run(Handler(Looper.getMainLooper()), { hold.await() }) { }
        try {
            until("it's drawn") { hosts(card).isNotEmpty() }
            assertTrue("in place of the words", texts(card).none { it.startsWith("Loading") })
        } finally {
            hold.countDown()
        }
        drain()
    }

    @Test fun aHistoryWithoutLinesIsDrawnAtOnce() {
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front door")))
        val card = show(HistoryGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "history-graph").put("entities", JSONArray(listOf("lock.front"))))))
        stream!!(JSONObject().put("states", JSONObject().put("lock.front", JSONArray().put(JSONObject().put("s", "locked").put("lu", minute * 60.0 - 3_600)))), true)
        drain()
        assertTrue(texts(card).none { it.startsWith("Loading") })
        assertTrue("no lines asked for", !ReflectionHelpers.getField<HistoryWork>(card, "work").waiting)
    }

    @Test fun theOldChartStaysUntilTheNewLinesAreThere() {
        val card = card()
        sendAll()
        drain()
        val before = spec(card)
        whileMade(card, { now += 60_000; render(card) }) { assertSame(before, spec(card)) }
        assertEquals(now, spec(card).xMax)
    }

    private fun gone(what: String, of: List<WeakReference<out Any>>) = until(what) {
        System.gc()
        of.all { it.get() == null }
    }

    private fun points(v: View): List<WeakReference<HistoryPoints>> = spec(v).lines.map { WeakReference(it.history!!) }

    /** Three redraws, then hidden as a kept view: what the card kept before, and what it keeps at the end, with the card. A method of its own, as its locals hold on to things. */
    private fun redrawnAndHidden(): Pair<List<WeakReference<out Any>>, List<WeakReference<out Any>>> {
        val card = card()
        sendAll()
        drain()
        val old = ArrayList<WeakReference<out Any>>()
        repeat(3) {
            old += points(card)
            now += 60_000
            render(card)
            drain()
        }
        val last = spec(card)
        card.visibility = View.INVISIBLE
        send(false, ids[0], listOf(minute + 5))
        drain()
        assertSame("no more of them while it's hidden, whatever arrives", last, spec(card))
        return old to points(card) + WeakReference(card)
    }

    private fun takeOut(card: View) = (card.parent as ViewGroup).removeView(card)

    /** What a long history keeps for a tap goes with the lines it's from. */
    @Test fun onlyTheLinesOnScreenKeepTheirPoints() {
        val (old, last) = redrawnAndHidden()
        gone("the redrawn ones' are gone", old)
        assertTrue("the ones on screen aren't", last.all { it.get() != null })
        takeOut(last.last().get() as View)
        stream = null
        refuse = null
        main.idleFor(java.time.Duration.ofSeconds(2))
        gone("a card that's gone keeps none", last)
    }

    @Test fun linesThatComeWhileItsHiddenAreMadeAgainAsItShows() {
        val card = card()
        whileMade(card, ::sendAll) { card.visibility = View.INVISIBLE }
        assertTrue("nothing is drawn while it's hidden", hosts(card).isEmpty())
        now += 10 * 60_000
        card.visibility = View.VISIBLE
        drain()
        assertEquals("up to when it shows", now, spec(card).xMax)
    }

    /** [leave]s, a new value comes, and it's [back], all while older lines are being made: the new value is drawn without another report. */
    private fun aValueThatCameMeanwhile(leave: (HistoryGraphCardView) -> Unit, back: (HistoryGraphCardView) -> Unit) {
        val card = card()
        sendAll()
        drain()
        now += 60_000
        whileMade(card, { send(false, ids[0], listOf(minute + 1)) }) {
            leave(card)
            now += 61_000
            send(false, ids[0], listOf(minute + 2))
            until("it's kept for later") { ReflectionHelpers.getField(card, "renderPending") }
            back(card)
        }
        assertEquals("up to the last value", now, spec(card).xMax)
        assertEquals(now.toDouble(), spec(card).lines.first().xs.last(), 0.0)
        // The value itself: the line's end says only what the store has.
        val at = (minute + 2) * 60_000.0
        assertEquals("the last value too", at to value(minute + 2).getString("s").toDouble(), spec(card).lines.first().history!!.before(at))
        assertTrue("and nothing left to do", !ReflectionHelpers.getField<Boolean>(card, "renderPending"))
    }

    @Test fun aValueThatCameWhileItWasScrolledAwayIsDrawnAfterTheLinesOnTheirWay() =
        aValueThatCameMeanwhile({ it.setCulled(true) }, { it.setCulled(false) })

    @Test fun aValueThatCameWhileItsViewWasHiddenIsDrawnAfterTheLinesOnTheirWay() =
        aValueThatCameMeanwhile({ it.setViewHidden(true) }, { it.setViewHidden(false) })

    @Test fun linesForAnotherWidthArentDrawn() {
        val card = card()
        // Not even until the ones for the new width come.
        fun fits() = assertTrue(hosts(card).isEmpty() || spec(card).heightCss == defaultHistoryChartHeight(ReflectionHelpers.callInstanceMethod(card, "chartWidthCss")))
        whileMade(card, ::sendAll, ::fits) {
            card.layoutParams = card.layoutParams.apply { width = 900 }
            main.idle()
            assertEquals(900, card.width)
        }
        val drawn = spec(card)
        val width = ReflectionHelpers.callInstanceMethod<Double>(card, "chartWidthCss")
        assertTrue("$width", width > 800)
        assertEquals(defaultHistoryChartHeight(width), drawn.heightCss)
        assertTrue("with the points a wider chart has room for", drawn.lines.first().xs.size > 1_000)
    }

    @Test fun aCardTakenOutMeanwhileDrawsUpToWhenItsBack() {
        val card = card()
        val parent = card.parent as ViewGroup
        whileMade(card, ::sendAll) { parent.removeView(card) }
        assertTrue("not while it's out", hosts(card).isEmpty())
        now += 10 * 60_000
        parent.addView(card)
        drain()
        assertEquals(now, spec(card).xMax)
    }

    @Test fun linesThatComeAfterAnErrorDontHideIt() {
        val card = card()
        whileMade(card, ::sendAll) { refuse!!(JSONObject().put("message", "refused")) }
        assertTrue(hosts(card).isEmpty())
        assertTrue(texts(card).toString(), texts(card).any { it.endsWith("refused") })
    }

    private fun opening(scale: Float = 1f, inspect: (MoreInfoSheet, ClaritySheet) -> Unit) {
        val previous = AnimatorScale.reader
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        AnimatorScale.reader = { scale }
        try {
            val sheet = MoreInfoSheet(ctx) {}
            val trace = ClaritySheet()
            sheet.trace = trace
            sheet.show(ids.first())
            activity.setContentView(sheet)
            // The first frame draws the sheet where it starts, and it moves from behind the second ([SheetEnterMotion]). One at a
            // time: a longer idleFor draws one frame, however long it is.
            repeat(2) { main.idleFor(Duration.ofMillis(16)) }
            assertTrue("dialog has entered", trace.opened)
            send(true, ids.first(), listOf(minute - 5, minute - 3))
            // Let the posted response get past the traversal barrier while the animation is still running.
            repeat(3) { main.idleFor(Duration.ofMillis(16)) }
            val history = all(sheet).filterIsInstance<MoreInfoHistoryView>().single()
            assertTrue("history processed", ReflectionHelpers.getField<HistoryResult?>(history, "stateHistory") != null)
            inspect(sheet, trace)
        } finally {
            AnimatorScale.reader = previous
            ShadowChoreographer.setPaused(false)
        }
    }

    /** Frame by frame: it starts right behind the sheet's first frames, and ends as long after as it takes. */
    private fun entrance() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        try {
            val sheet = MoreInfoSheet(ctx) {}
            val trace = ClaritySheet()
            sheet.trace = trace
            sheet.show(ids.first())
            activity.setContentView(sheet)
            var frame = 0
            fun next(what: String, last: Int, there: () -> Boolean) {
                while (!there()) {
                    assertTrue("$what by frame $last", frame < last)
                    main.idleFor(Duration.ofMillis(16))
                    frame++
                }
            }
            next("it has started", 2) { trace.opened }
            next("it has ended", frame + (checkNotNull(trace.showMs) / 16).toInt() + 3) { trace.shown }
            main.idle()
            assertEquals(1f, sheet.surface.alpha, 0f)
            assertEquals(1f, sheet.surface.scaleX, 0f)
            assertEquals(0f, sheet.surface.translationY, 0f)
            assertEquals(View.LAYER_TYPE_NONE, sheet.surface.layerType)
        } finally {
            ShadowChoreographer.setPaused(false)
        }
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun theDialogsEntranceEndsOnTime() = entrance()

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun theBottomSheetsEntranceEndsOnTime() = entrance()

    @Test fun openingSheetKeepsOnlyTheLatestChartUntilThePanelStopsMoving() = opening { sheet, trace ->
        assertTrue(!trace.shown)
        assertTrue("history arrived during enter", hosts(sheet).isEmpty())
        send(false, ids.first(), listOf(minute - 1))
        repeat(2) { main.idleFor(Duration.ofMillis(16)) }
        assertTrue(!trace.shown)
        assertTrue(hosts(sheet).isEmpty())
        repeat(30) { main.idleFor(Duration.ofMillis(16)) }
        drain()
        assertTrue("entrance finished", trace.shown)
        assertSame(hosts(sheet).single().chart, trace.chart)
        val history = all(sheet).filterIsInstance<MoreInfoHistoryView>().single()
        val at = (minute - 1) * 60_000.0
        assertEquals(at to value(minute - 1).getString("s").toDouble(), spec(history).lines.single().history!!.before(at))
    }

    @Test fun animationsOffShowTheChartImmediately() = opening(0f) { sheet, trace ->
        assertTrue("entrance finished", trace.shown)
        assertSame(hosts(sheet).single().chart, trace.chart)
    }

    private fun dragDuringEnter(close: Boolean) = opening { sheet, trace ->
        val panel = sheet.surface
        assertTrue(trace.wide == false && !trace.shown)
        val x = panel.left + panel.width / 3f
        val y = panel.top + panel.translationY + 30f
        val start = android.os.SystemClock.uptimeMillis()
        fun touch(action: Int, ms: Long, delta: Float) {
            val event = MotionEvent.obtain(start, start + ms, action, x, y + delta, 0)
            try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, 0, 0f)
        touch(MotionEvent.ACTION_MOVE, 16, 24f)
        touch(MotionEvent.ACTION_MOVE, 32, 56f)
        assertTrue("the finger took over the entrance", sheet.swipeDragging)
        assertTrue("no chart while dragging", trace.chart == null)
        touch(MotionEvent.ACTION_UP, if (close) 40L else 240L, 56f)
        assertEquals(close, sheet.isDismissed)
        repeat(4) { main.idleFor(Duration.ofMillis(16)) }
        assertTrue("no chart during snap-back or dismissal", trace.chart == null)
        repeat(24) { main.idleFor(Duration.ofMillis(16)) }
        if (close) {
            assertTrue(trace.chart == null && hosts(sheet).isEmpty())
        } else {
            assertEquals(0f, panel.translationY, 0.5f)
            assertSame(hosts(sheet).single().chart, trace.chart)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun draggingDuringEnterWaitsForSnapBack() = dragDuringEnter(close = false)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun swipingAwayDuringEnterDropsTheChart() = dragDuringEnter(close = true)

    @Test fun closingDuringEnterDropsThePendingChart() = opening { sheet, trace ->
        sheet.dismiss()
        main.idleFor(Duration.ofMillis(500))
        assertTrue(trace.chart == null)
        assertTrue(hosts(sheet).isEmpty())
    }

    @Test fun moreInfosLateLinesArentDrawnOverWhatCameAfter() {
        val refused = show(MoreInfoHistoryView(ctx, ids[0], {}))
        whileMade(refused, { send(true, ids[0], (1_200L downTo 1L).map { minute - it }) }) { refuse!!(JSONObject().put("message", "refused")) }
        assertTrue(hosts(refused).isEmpty())
        assertTrue(texts(refused).toString(), texts(refused).any { it.endsWith("refused") })
        val stopped = show(MoreInfoHistoryView(ctx, ids[0], {}))
        whileMade(stopped, { send(true, ids[0], (1_200L downTo 1L).map { minute - it }) }, meanwhile = stopped::stop)
        assertTrue(hosts(stopped).isEmpty())
    }

    @Test fun moreInfosLinesForAnotherWidthArentDrawn() {
        val view = show(MoreInfoHistoryView(ctx, ids[0], {}))
        whileMade(view, { send(true, ids[0], (1_200L downTo 1L).map { minute - it }) }) {
            view.layoutParams = view.layoutParams.apply { width = 900 }
            main.idle()
        }
        assertEquals(defaultHistoryChartHeight(900 - 48.0), spec(view).heightCss)
    }
}
