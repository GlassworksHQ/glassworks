/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.GraphFooterView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.floor
import org.junit.Rule

/**
 * An entity card is 93.6 CSS px and its border tall (hui-entity-card.ts: 8 + 40, `margin-top: -4px`, a 28 px value on `line-height: 1.2`,
 * 16 px under it), so at 1.5x each one is 0.4 px more than whole, and a stack of them adds those up.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1600dp-port-mdpi")
class EntityCardHeightTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val store = EntityStore().apply {
        for (id in listOf("a", "b", "c")) putLocal(EntityState("sensor.$id", "21.5", mapOf("friendly_name" to "Room $id", "unit_of_measurement" to "°C")))
    }

    /** A half goes down the page, one a float leaves a hair short of it too. */
    private fun halfUp(px: Double) = floor(px + 0.5001).toInt()

    /** The cards of a view of one stack of [cards], with each one's top in the stack. */
    private fun stack(dpi: Int, cards: String, check: (dp: Float, stack: ViewGroup, cards: List<EntityCardView>, top: (View) -> Int) -> Unit) {
        RuntimeEnvironment.setQualifiers("+${dpi}dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            val dp = a.get().resources.displayMetrics.density
            val (w, h) = (960 * dp).toInt() to (1600 * dp).toInt()
            val v = VitroView(a.get(), store, 0xFF000000.toInt()).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(accessToken = { FakeHaServer.TOKEN })
                setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$cards]}]}]}""")), null)
            }
            a.get().setContentView(v)
            repeat(3) {
                ShadowLooper.idleMainLooper()
                v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                v.layout(0, 0, w, h)
            }
            val found = ParityViews.all(v).filterIsInstance<EntityCardView>().toList()
            val stack = generateSequence<View>(found[0]) { it.parent as? View }.first { it is dev.glassworks.engine.vitro.ui.ExactStackColumn } as ViewGroup
            check(dp, stack, found) { c -> Rect().also { stack.offsetDescendantRectToMyCoords(c, it) }.top }
        }
    }

    private fun text(card: View, text: String) = ParityViews.all(card).filterIsInstance<TextView>().first { it.text.toString() == text }

    /** From a line's top to its baseline, as GeckoView splits it. */
    private fun above(t: TextView, line: Float) = t.paint.fontMetrics.let { CssLineBoxSpan.geckoAbove(-it.ascent, it.descent, t.textSize, line) }

    /** At 1x, 1.5x and 2x, where the stack's own 8 px gap is whole device px. */
    @Test fun threeInAStack() {
        for (dpi in listOf(160, 240, 320)) stack(dpi, listOf("a", "b", "c").joinToString { """{"type":"entity","entity":"sensor.$it"}""" }) { dp, stack, cards, top ->
            val border = cards[0].paddingTop
            val each = 93.6 * dp + 2 * border
            assertEquals("$dpi dpi", 3, cards.size)
            for ((i, card) in cards.withIndex()) {
                val at = i * (each + 8 * dp)
                assertEquals("$dpi dpi, card $i", halfUp(at), top(card))
                val (name, value) = text(card, "Room ${"abc"[i]}") to text(card, "21.5")
                assertEquals("$dpi dpi, name $i", halfUp(at + border + 8 * dp + above(name, 40 * dp)), top(name) + name.baseline)
                assertEquals("$dpi dpi, value $i", halfUp(at + border + 44 * dp + above(value, 33.6f * dp)), top(value) + value.baseline)
                assertEquals("$dpi dpi, its unit's baseline", top(value) + value.baseline, text(card, "°C").let { top(it) + it.baseline })
            }
            assertEquals("$dpi dpi, the stack", 3 * each + 16 * dp, stack.height.toDouble(), 1.0)
        }
    }

    /** `graph: line`: a fifth of the card's width under it, down to the card's edge. */
    @Test fun withGraphs() {
        stack(240, listOf("a", "b").joinToString { """{"type":"sensor","entity":"sensor.$it","graph":"line"}""" }) { dp, stack, cards, top ->
            val border = cards[0].paddingTop
            val each = 93.6 * dp + (cards[0].width - 2 * border) / 5.0 + 2 * border
            for ((i, card) in cards.withIndex()) {
                val at = i * (each + 8 * dp)
                val graph = ParityViews.all(card).filterIsInstance<GraphFooterView>().single()
                assertEquals("card $i", at, top(card).toDouble(), 0.75)
                assertEquals("graph $i", at + border + 93.6 * dp, top(graph).toDouble(), 0.75)
                assertEquals("ends where the card does", top(card) + card.height - border, top(graph) + graph.height)
            }
            // A stack is never shorter than its last card reaches, at that card's whole px.
            assertEquals("the stack", 2 * each + 8 * dp, stack.height.toDouble(), 1.0)
        }
    }

    /** `justify-content: space-between` in a slot that's taller: half of what's over is above the value. */
    @Test fun aTallerCardSpreadsItsParts() {
        stack(240, """{"type":"horizontal-stack","cards":[{"type":"entity","entity":"sensor.a"},{"type":"vertical-stack","cards":[{"type":"entity","entity":"sensor.b"},{"type":"entity","entity":"sensor.c"}]}]}""") { dp, _, cards, top ->
            val a = cards.first { c -> ParityViews.all(c).any { (it as? TextView)?.text?.toString() == "Room a" } }
            val border = a.paddingTop
            val over = a.height - 2 * border - 93.6 * dp
            assertEquals("as tall as the two beside it", 2 * (93.6 * dp + 2 * border) + 8 * dp, a.height.toDouble(), 0.6)
            val value = text(a, "21.5")
            assertEquals(top(a) + border + 44 * dp + over / 2 + above(value, 33.6f * dp), (top(value) + value.baseline).toDouble(), 0.75)
        }
    }

    /** One measure and one layout are enough, the first ones and those after the card got another width: the graph has its fifth. */
    @Test fun oneMeasureKnowsTheGraphsHeight() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            val card = EntityCardView(testContext(a.get(), store), LovelaceParser.parseCard(JSONObject("""{"type":"sensor","entity":"sensor.a","graph":"line"}""")))
            for (width in listOf(500, 720, 500, 300)) {
                card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                val graph = (width - card.paddingLeft - card.paddingRight) / 5f
                assertEquals("$width px wide", 140.4 + graph + card.paddingTop + card.paddingBottom, card.measuredHeight.toDouble(), 0.51)
                assertEquals("$width px wide, exactly", 140.4 + graph + card.paddingTop + card.paddingBottom, card.exactHeightPx.toDouble(), 0.01)
                card.layout(0, 0, width, card.measuredHeight)
                val footer = ParityViews.all(card).filterIsInstance<GraphFooterView>().single()
                assertEquals("$width px wide: the graph", graph.toDouble(), footer.height.toDouble(), 1.0)
            }
        }
    }
}
