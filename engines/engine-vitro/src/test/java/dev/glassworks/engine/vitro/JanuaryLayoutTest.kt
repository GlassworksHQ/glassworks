/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.CardStates
import dev.glassworks.engine.vitro.cards.EmptyStateCardView
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.HaMasonry
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 20261223.0 versus the 2026.10–12 frontends (#5262). A masonry weight is independent of measured pixels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JanuaryLayoutTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val older = listOf("2026.10.0", "2026.11.0", "2026.12.0")
    private val january = "2027.1.0b0"
    private val door = "binary_sensor.door"
    private val item = """{"type":"markdown","content":"One","card_size":1}"""
    private val grid = """{"type":"grid","columns":3,"cards":[$item,$item,$item,$item]}"""
    private val graph = """{"type":"history-graph","title":"Past","entities":["sensor.one","sensor.two"]}"""
    private fun iframe(ratio: String) = """{"type":"iframe","url":"/local/demo","aspect_ratio":$ratio}"""
    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
    private fun config(version: String) = JSONObject().put("version", version)
    private fun states(version: String) = CardStates(store, haConfig = config(version))
    private fun size(json: String, version: String) = HaCardSize.of(card(json), state = states(version))
    private fun ctx(version: String, grid: Boolean = false) =
        testContext(activity, store, cardLayout = if (grid) "grid" else null,
            session = testSession(store, haConfig = { config(version) }, haUser = { JSONObject().put("is_admin", true) }))
    private fun layout(view: View, width: Int = 322, height: Int? = null): Int {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height ?: 0, if (height == null) View.MeasureSpec.UNSPECIFIED else View.MeasureSpec.EXACTLY))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view.measuredHeight
    }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun theNextCardGoesToTheCorrectColumnEvenAfterANestedStack() {
        fun columns(version: String, vararg cards: String) =
            HaMasonry.place(cards.map(::card), 800, states(version)).first.toList()
        val nest = """{"type":"vertical-stack","cards":[{"type":"horizontal-stack","cards":[$grid]},$item]}"""
        val ratio = iframe("\"16:9\"")
        val extra = """{"type":"markdown","content":"One","card_size":1.75}"""
        for (v in older) {
            assertEquals(8.0 / 3.0, size(grid, v), 0.0)
            assertEquals(2.0, size(graph, v), 0.0)
            assertEquals(3.0, size(ratio, v), 0.0)
            assertEquals(listOf(0, 0), columns(v, nest, item))
            assertEquals(listOf(0, 0), columns(v, graph, item))
            assertEquals(listOf(0, 0, 0), columns(v, ratio, extra, item))
        }
        assertEquals(5.0, size(nest, january), 0.0)
        assertEquals(6.0, size(graph, january), 0.0)
        assertEquals(4.0, size(graph.replace("Past", ""), january), 0.0)
        assertEquals(listOf(0, 1), columns(january, nest, item))
        assertEquals(listOf(0, 1), columns(january, graph, item))
        assertEquals(listOf(0, 0, 1), columns(january, ratio, extra, item))
        assertEquals(listOf(0, 0, 1), columns(january, iframe("\"56.25%\""), extra, item))
        assertEquals(2.0, size("""{"type":"grid","columns":3,"cards":[]}""", january), 0.0)
    }

    /** Masonry weighs an entity-filter card with the entities it shows, by the same release's conditions. */
    @Test fun anEntityFilterIsWeighedWithTheEntitiesItShows() {
        val ids = (1..6).map { "sensor.blank$it" }
        for (id in ids) store.putLocal(EntityState(id, "", emptyMap()))
        val filter = """{"type":"entity-filter","show_empty":true,"entities":[${ids.joinToString { "\"$it\"" }}],
            "conditions":[{"condition":"numeric_state","below":1}]}"""
        fun columns(version: String) = HaMasonry.place(listOf(filter, item).map(::card), 800, states(version)).first.toList()
        for (v in older) {
            assertEquals(6.0, size(filter, v), 0.0)
            assertEquals(listOf(0, 1), columns(v))
        }
        assertEquals(1.0, size(filter, january), 0.0)
        assertEquals(listOf(0, 0), columns(january))
        store.putLocal(EntityState(ids[0], "0", emptyMap()))
        store.putLocal(EntityState(ids[1], "0", emptyMap()))
        assertEquals(2.0, size(filter, january), 0.0)
    }

    @Test fun iframeEstimatesRejectUnquotedSexagesimalValuesAndInvalidRatios() {
        for (value in listOf("969", "false", "null", "\"1:0\"", "\"-25%\"", "\"bad\"", "\"0%\"")) {
            assertEquals(value, 3.0, size(iframe(value), january), 0.0)
        }
        assertEquals(3.25, size(iframe("\" 16 x 9 \""), january), 0.0)
        assertEquals(3.0, size(iframe("\"2\""), january), 0.0)
        assertEquals(4.0, size(iframe("\"75%\""), january), 0.0)
    }

    /** A guard: the weights place the cards, and the cards are drawn as tall as before. */
    @Test fun guardMasonryWeightsDoNotStretchTheRenderedCards() {
        val graphHeights = mutableSetOf<Int>()
        for (version in older + january) {
            val context = ctx(version)
            val owner = VitroView(activity, store, Color.BLACK)
            owner.useTestSession(context.session)
            val squares = owner.buildCard(card(grid), context, false)
            val history = owner.buildCard(card(graph), context, false)
            try {
                // Three 100 px squares with 8 px gaps, and a second row for the fourth square.
                assertEquals(208, layout(squares, 316))
                graphHeights += layout(history)
            } finally {
                releaseBuildListeners(squares)
                releaseBuildListeners(history)
            }
            for ((ratio, pixels) in listOf("16:9" to 180, "75%" to 240)) {
                val frame = IframeCardView(context, card(iframe("\"$ratio\"")))
                assertEquals(pixels + 2, layout(frame))
            }
        }
        assertTrue(graphHeights.single() > 100)
    }

    @Test fun placeholderWinsOverContentOnlyAndKeepsTheCenterTransparent() {
        fun empty(version: String, placeholder: Boolean, only: Boolean = false) = EmptyStateCardView(ctx(version),
            card("""{"type":"empty-state","icon":"mdi:book","placeholder":$placeholder,"content_only":$only}"""))
        for (version in older + january) {
            assertEquals(130, layout(empty(version, false)))
            if (version in older) assertEquals(130, layout(empty(version, true)))
        }
        assertEquals(128, layout(empty(january, false, only = true)))
        for (only in listOf(true, false)) {
            val view = empty(january, true, only)
            assertEquals(116, layout(view))
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            assertEquals(Color.TRANSPARENT, bmp.getPixel(12, 50))
            bmp.recycle()
            assertEquals(0f, view.elevation, 0f)
        }
    }

    @Test fun placeholderOutlineFollowsGeckosStrokeAndDashLengthsAtBothDensities() {
        for (dpi in listOf(160, 240)) {
            RuntimeEnvironment.setQualifiers("w480dp-h800dp-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val c = testContext(controller.get(), store, testTheme().let { it.copy(dividerColor = Color.WHITE, vars = it.vars + ("divider-color" to "#ffffff")) },
                    session = testSession(store, haConfig = { config(january) }))
                val view = EmptyStateCardView(c, card("""{"type":"empty-state","placeholder":true,"icon":"mdi:book"}"""))
                val stroke = dpi / 80
                assertEquals(58 * stroke, layout(view, 161 * stroke))
                val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                fun ink(x: Int, y: Int) = Color.alpha(image.getPixel(x, y)) >= 128
                assertFalse(ink(0, 0))
                val edge = c.px(16f) until c.px(306f)
                val x = edge.first { ink(it, 0) }
                assertEquals(stroke, (0..stroke).count { ink(x, it) })
                // Gecko fits the pattern to the edge. Compare full dashes and gaps, independent of phase.
                val transitions = edge.filter { ink(it, 1) != ink(it - 1, 1) }
                assertTrue(transitions.size > 40)
                for (length in transitions.zipWithNext { left, right -> right - left }) {
                    assertEquals("$dpi dpi", 3.0 * stroke, length.toDouble(), 1.0)
                }
                image.recycle()
            }
        }
    }

    private fun alert(version: String, rows: String = "2", grid: Boolean = true) =
        AlertCardView(ctx(version, grid), card("""{"type":"alert","entity":"$door","vertical":true,"grid_options":{"rows":$rows}}"""))

    @Test fun aPendingEntityWaitsAndAConfirmedMissingEntityRecovers() {
        val view = alert(january, grid = false)
        activity.setContentView(view)
        idle()
        assertNull(view.entityNotFoundView)
        assertEquals(0, layout(view))
        store.markSnapshot(emptySet())
        idle()
        assertNotNull(view.entityNotFoundView)
        assertTrue(layout(view) > 0)
        assertTrue(view.actionsBlocked)
        assertFalse(view.performClick())
        assertTrue(ParityViews.all(view).filterIsInstance<TextView>().any { it.text.toString() == HaText.ui("ui.card.common.entity_not_found") })
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        assertTrue((0 until view.height).any { Color.alpha(bmp.getPixel(12, it)) != 0 })
        for (version in older) {
            val old = alert(version, grid = false)
            assertNull(old.entityNotFoundView)
            assertEquals(0, layout(old))
        }
        store.putLocal(EntityState(door, "on", mapOf("friendly_name" to "Door")))
        idle()
        assertNull(view.entityNotFoundView)
        assertFalse(view.actionsBlocked)
        assertTrue(ParityViews.all(view).filterIsInstance<TextView>().any { it.text.toString() == "Door" })
        store.applyCompressedEvent(JSONObject().put("r", org.json.JSONArray().put(door)))
        idle()
        assertNotNull(view.entityNotFoundView)
    }

    @Test fun onlyTheFixedJanuaryCellPinsVerticalInfoAndFillsTheCell() {
        store.putLocal(EntityState(door, "off", mapOf("friendly_name" to "Door")))
        fun height(v: AlertCardView, fixed: Boolean): Int {
            activity.setContentView(v)
            idle()
            layout(v, height = if (fixed) 120 else null)
            return v.cardBoxHeight
        }
        fun nameHeight(view: AlertCardView) = ParityViews.all(view).filterIsInstance<TextView>()
            .single { it.text.toString() == "Door" }.height
        val natural = height(alert("2026.12.0", "\"auto\""), false)
        assertEquals(103, natural)
        for (v in older) assertEquals(natural, height(alert(v), true))
        val auto = alert(january, "\"auto\"")
        val fixed = alert(january)
        assertEquals(natural, height(auto, false))
        assertEquals(120, height(fixed, true))
        assertEquals(32, nameHeight(fixed))
        assertTrue(nameHeight(auto) < nameHeight(fixed))
        assertEquals(natural, height(alert(january, grid = false), true))
    }
}
