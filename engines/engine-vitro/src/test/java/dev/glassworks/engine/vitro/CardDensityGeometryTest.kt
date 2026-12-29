/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.CoverTiltPositionSlider
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HomeSummaryCardView
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.TodoHeaderRow
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.cards.modernTiltSlats
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.roundToInt

/** The GeckoView boxes in the first 1x device draw (#5032), with the scaled layouts beside them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardDensityGeometryTest {
    private fun densities(check: (VitroCardContext) -> Unit) {
        for (dpi in listOf(240, 213, 320, 420, 160)) {
            RuntimeEnvironment.setQualifiers("w1080dp-h720dp-land-${dpi}dpi")
            val activity = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val store = EntityStore()
                val session = testSession(store, haConfig = { JSONObject().put("version", "2026.12.0") })
                check(testContext(activity.get(), session = session))
            } finally {
                activity.pause().stop().destroy()
            }
        }
    }

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
    private fun views(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun lay(v: View, width: Int, height: Int? = null) {
        ShadowLooper.idleMainLooper()
        v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            height?.let { MeasureSpec.makeMeasureSpec(it, MeasureSpec.EXACTLY) } ?: MeasureSpec.UNSPECIFIED)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    @Test fun theEntitiesIconSharesTheTitleStrutEvenWithoutATitle() = densities { ctx ->
        for (title in listOf("", "Lamps")) {
            val v = EntitiesCardView(ctx, card("""{"type":"entities","icon":"mdi:lamp","title":"$title","entities":[]}"""))
            lay(v, ctx.px(324f))
            val icon = views(v).filterIsInstance<MdiIconView>().single()
            val header = icon.parent as View
            // 24 px Roboto on 28.8 px: baseline 22.9, half an x-height above it, less half a 24 px icon.
            val expected = if (ctx.dp == 1f) 25 else header.paddingTop +
                (header.height - header.paddingTop - header.paddingBottom - icon.height) / 2
            assertEquals("title '$title' at ${ctx.dp}", expected, icon.y.roundToInt())
        }
    }

    private fun baselines(v: View): List<Int> = views(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { text ->
        var y = text.drawnBaseline.toFloat()
        var child: View = text
        while (child !== v) {
            y += child.y
            child = child.parent as View
        }
        y.roundToInt()
    }

    @Test fun summaryAndAlertCenterBothLinesBeforeSnapping() = densities { ctx ->
        ctx.store.putLocal(EntityState("light.hall", "on", emptyMap()))
        ctx.store.putLocal(EntityState("binary_sensor.door", "on", mapOf("friendly_name" to "Back Door", "device_class" to "door")))
        val config = card("""{"type":"alert","entity":"binary_sensor.door","card_mod":{"style":"ha-card { border-left: 6px solid red; }"}}""")
        val alert = AlertCardView(ctx, config).apply { applyCardMod(config) }
        for (vertical in listOf(false, true)) {
            val summary = HomeSummaryCardView(ctx, card("""{"type":"home-summary","summary":"light","vertical":$vertical}"""))
            lay(summary, ctx.px(498f), ctx.px(if (vertical) 120f else 56f))
            val lines = baselines(summary)
            if (!vertical) {
                lay(alert, ctx.px(498f))
                val alertLines = baselines(alert)
                if (ctx.dp == 1f) assertEquals(lines, alertLines)
                else assertEquals("same line spacing at ${ctx.dp}", lines.last() - lines.first(), alertLines.last() - alertLines.first())
            }
            if (ctx.dp == 1f) assertEquals(if (vertical) listOf(80, 99) else listOf(25, 44), lines)
            else assertTrue("two lines at ${ctx.dp}: $lines", lines.size == 2 && lines[1] > lines[0])
        }
    }

    @Test
    @Config(sdk = [29, 34])
    fun aWarningCanGrowAndShrinkAtEachDensity() = densities { ctx ->
        ctx.store.putLocal(EntityState("todo.chores", "1", mapOf("supported_features" to 4)))
        val list = TodoListCardView(ctx, card("""{"type":"todo-list","entity":"todo.chores"}"""))
        (ctx.context as Activity).setContentView(list)
        // 1× draw 52396354697, b1575. The 150 px card leaves just the width of the "w".
        val warning = "First line of a long warning about the upper hatch that wraps past three lines " +
            "in the card so we see how the card keeps a note shown."
        list.setItemsForTest(listOf(TodoItem("a", "Read", false, description = "> [!WARNING]\n> $warning")))
        fun body(css: Int): TextView {
            lay(list, ctx.px(css.toFloat()))
            return views(list).filterIsInstance<TextView>().single { it.text.toString() == warning }
        }
        val narrow = body(150)
        assertEquals("lines at ${ctx.dp}", 103, narrow.lineCount)
        assertEquals("F", narrow.layout.text.subSequence(0, narrow.layout.getLineEnd(0)).toString().trim())
        if (ctx.dp == 1f) {
            // The text view still measures 10 px but now all of it belongs to the text. "Fi" fits.
            assertEquals(99, body(152).lineCount)
            assertEquals(103, body(150).lineCount)
        }
        assertEquals(4, body(324).lineCount)
        assertEquals(103, body(150).lineCount)
    }

    @Test fun theMenuLeavesEachWordOfTheSectionTitleIntact() = densities { ctx ->
        ctx.store.putLocal(EntityState("todo.chores", "1", mapOf("supported_features" to 2)))
        val list = TodoListCardView(ctx, card("""{"type":"todo-list","entity":"todo.chores"}"""))
        (ctx.context as Activity).setContentView(list)
        list.setItemsForTest(listOf(TodoItem("a", "Read", false), TodoItem("b", "Write", true)))
        lay(list, ctx.px(150f))
        val header = views(list).filterIsInstance<TodoHeaderRow>().last()
        val title = header.getChildAt(0) as TextView
        assertEquals("Completed", title.text.toString())
        assertEquals(View.VISIBLE, header.getChildAt(1).visibility)
        assertEquals("completed title at ${ctx.dp}", 1, title.lineCount)
        assertTrue("height at ${ctx.dp}: ${header.height}", kotlin.math.abs(header.height - 48 * ctx.dp) < 1f)
        title.text = "Completed tasks"
        lay(list, ctx.px(150f))
        assertEquals("break between words at ${ctx.dp}", 2, title.lineCount)
        assertEquals("Completed", title.text.substring(0, title.layout.getLineEnd(0)).trim())
        lay(list, ctx.px(324f))
        assertEquals("wide again at ${ctx.dp}", 1, title.lineCount)
    }

    @Test fun aPlayersIconLineOnlyAddsWhatExtendsPastTheIcon() = densities { ctx ->
        ctx.store.putLocal(EntityState("media_player.tv", "off", mapOf("friendly_name" to "TV", "supported_features" to 0)))
        val player = MediaControlCardView(ctx, card("""{"type":"media-control","entity":"media_player.tv"}"""))
        lay(player, ctx.px(504f))
        val exact = player.exactHeightPx
        assertTrue("player ${ctx.dp}: $exact", kotlin.math.abs(player.height - exact) < 1f)
        if (ctx.dp == 1.5f) assertEquals(86.25f, exact, 0.01f)
        if (ctx.dp == 1f) {
            assertEquals(58f, exact, 0.01f)
            // home-media-players-floors: the other player has a title and artist (46.57), controls and a progress bar.
            val top = 24 + 3 * (25.6 + 8) + 2 * (24 + 8) + 2 * 24 + 2 * exact + 46.5667 + 56
            assertEquals(455, top.roundToInt())
        }
    }

    @Test fun aHeightLimitedButtonKeepsItsSvgViewportUntilItDraws() = densities { ctx ->
        for ((width, css) in listOf(324 to 324f, 498 to 497.8f)) {
            val button = ButtonCardView(ctx, card("""{"type":"button","name":"Blind","icon":"mdi:blinds-open"}"""))
            button.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = css }
            lay(button, ctx.px(width.toFloat()), ctx.px(120f))
            val icon = views(button).filterIsInstance<MdiIconView>().single()
            if (ctx.dp == 1f) {
                val viewport = (css - 2) * .4f
                val side = (118 - .08f * css) * .8f
                assertEquals("side at $width", side, icon.glyphPx, .04f)
                val x = 1 + icon.translationX + kotlin.math.floor((icon.width - icon.glyphPx) / 2)
                assertEquals("left at $width", ((css - viewport) / 2).roundToInt() + (viewport - side) / 2, x, .04f)
            } else {
                assertEquals(0f, icon.glyphPx, 0f)
                if (ctx.dp == 1.5f) assertEquals(if (width == 324) 111 else 95, icon.height)
            }
        }
    }

    @Test fun theTiltGradientScalesItsStopsToTheCssSourceRect() = densities { ctx ->
        val slider = CoverTiltPositionSlider(ctx) {}
        val slats = modernTiltSlats(EntityState("cover.blind", "open", emptyMap()))
        slider.bind(Color.BLUE, 60, false, slats, true)
        val span = 473.8 * ctx.dp
        slider.setTrack(0.0, span)
        lay(slider, span.roundToInt(), ctx.px(42f))
        val bitmap = Bitmap.createBitmap(slider.width, slider.height, Bitmap.Config.ARGB_8888)
        slider.draw(Canvas(bitmap))
        val y = slider.height / 2
        fun painted(x: Int) = Color.alpha(bitmap.getPixel(x, y)) > 100
        // Rightmost gap at 1x. The cursor stays far from both slats.
        if (ctx.dp == 1f) {
            assertEquals(listOf(true, false, true), (452..454).map(::painted))
            assertTrue(painted(376))
        }
        assertTrue("inside a slat at ${ctx.dp}", painted(ctx.px(464f)))
        assertTrue("between slats at ${ctx.dp}", !painted(ctx.px(20f)))
        bitmap.recycle()
    }
}
