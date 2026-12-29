/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClimateHandle
import dev.glassworks.engine.vitro.cards.DialInfo
import dev.glassworks.engine.vitro.cards.DialReadings
import dev.glassworks.engine.vitro.cards.ElementLabel
import dev.glassworks.engine.vitro.cards.ElementTextStyle
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.cutTextView
import dev.glassworks.engine.vitro.cards.extLabel
import dev.glassworks.engine.vitro.cards.graphLabel
import dev.glassworks.engine.vitro.cards.mushroomLabel
import dev.glassworks.engine.vitro.cards.smallText
import dev.glassworks.engine.vitro.cards.textView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** GeckoView's page zoom changes CSS pixels. Android's preference for larger native text doesn't (#5021). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1080dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardFontScaleTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val densities = listOf(320, 160, 213, 240, 420)
    private val scales = listOf(1f, 1.3f, 1.5f)

    private fun page(dpi: Int, scale: Float, themeScale: Float = 1f, version: String = "2026.12.0"): VitroCardContext {
        val context = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            densityDpi = dpi
            fontScale = scale
        })
        val store = EntityStore().apply {
            putLocal(EntityState("number.timer", "15", mapOf("friendly_name" to "Kitchen timer", "mode" to "box",
                "min" to 0, "max" to 100, "step" to 1, "unit_of_measurement" to "min")))
            putLocal(EntityState("todo.chores", "1", mapOf("supported_features" to 5)))
        }
        val session = testSession(store = store, haConfig = { JSONObject().put("version", version) })
        return testContext(context, theme = testTheme().copy(fontScale = themeScale), session = session).also {
            assertEquals(dpi / 160f, it.dp, 0.001f)
            assertEquals(scale, context.resources.configuration.fontScale, 0.001f)
        }
    }

    private fun View.place(width: Int, height: Int = 0) {
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, if (height == 0) MeasureSpec.UNSPECIFIED else MeasureSpec.EXACTLY))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun labels(view: View): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { labels(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun metrics(v: TextView) = listOf(
        v.textSize, v.width, v.height, v.top, v.baseline, v.lineCount, v.layout.getEllipsisStart(0), v.layout.text.toString(),
    )

    @Test fun aNarrowNameKeepsItsCutAndBaseline() {
        for (dpi in densities) {
            val samples = scales.map { scale ->
                val ctx = page(dpi, scale)
                val name = smallText(ctx, 14f, 0).apply {
                    layoutParams = ViewGroup.LayoutParams(ctx.px(86f), ViewGroup.LayoutParams.WRAP_CONTENT)
                    text = "Kitchen ceiling lights"
                }
                name.place(ctx.px(86f))
                assertTrue(name.paint.measureText(name.text.toString()) > name.width)
                metrics(name)
            }
            assertEquals("at $dpi dpi: $samples", 1, samples.distinct().size)
        }
    }

    @Test fun sharedLabelsScaleOnceAndResolvedSizesStayFixed() {
        for (dpi in densities) for (scale in scales) {
            val ctx = page(dpi, scale, themeScale = 1.25f)
            val scaled = listOf(smallText(ctx, 14f, 0), mushroomLabel(ctx, 14f, 0), textView(ctx, 14f, 0), cutTextView(ctx, 14f, 0, 400))
            for (v in scaled) assertEquals(17.5f * ctx.dp, v.textSize, 0.01f)
            val explicit = ElementLabel(ctx, ElementTextStyle(ctx, JSONObject().put("font-size", "19px")))
            for (v in listOf(explicit, extLabel(ctx, 19f, 0), graphLabel(ctx, 19f, 0))) assertEquals(19f * ctx.dp, v.textSize, 0.01f)
            assertEquals(17.5f * ctx.dp, EntityRowView.paint(ctx).textSize, 0.01f)
        }
    }

    @Test fun theEditorAndItsUnitFitTheSameNarrowRow() {
        for (dpi in densities) {
            val samples = scales.map { scale ->
                val ctx = page(dpi, scale)
                val card = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["number.timer"]}""")))
                card.place(ctx.px(188f))
                if (dpi == 320 && scale == 1.3f) save(card, "number")
                val views = labels(card)
                val field = views.filterIsInstance<EditText>().single()
                val unit = views.single { it.text.toString() == "min" }
                assertEquals(14f * ctx.dp, field.textSize, 0.01f)
                assertEquals(field.textSize, unit.textSize, 0.01f)
                metrics(field) to metrics(unit)
            }
            assertEquals("at $dpi dpi: $samples", 1, samples.distinct().size)
        }
    }

    // A compact screen leaves the input unfocused until the first key raises its label.
    @Config(qualifiers = "w400dp-h720dp-mdpi")
    @Test fun codeDialogKeepsTheKeypadAndBothLabelPositions() {
        for (dpi in densities) {
            val samples = scales.map { scale ->
                val ctx = page(dpi, scale)
                val code = EnterCodeView(ctx, true, "Arm", "Arm", {}, {})
                fun layout() = code.place(ctx.px(400f), ctx.px(720f))
                layout()
                if (dpi == 320 && scale == 1.3f) save(code.panel, "keypad")
                val label = labels(code.codeInput.parent as View).single { it !== code.codeInput }
                val digit = labels(code.keys.getValue("5")).single()
                val before = metrics(label)
                assertEquals(14f * ctx.dp, label.textSize, 0.01f)
                code.press("5")
                layout()
                assertEquals(10f * ctx.dp, label.textSize, 0.01f)
                assertEquals(16f * ctx.dp, code.codeInput.textSize, 0.01f)
                assertEquals(24f * ctx.dp, digit.textSize, 0.01f)
                listOf(before, metrics(label), metrics(code.codeInput), metrics(digit))
            }
            assertEquals("at $dpi dpi: $samples", 1, samples.distinct().size)
        }
    }

    @Test fun oldAndNewTodoRowsKeepTheirOwnSizingRules() {
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"todo-list","title":"Tasks","entity":"todo.chores"}"""))
        for (dpi in densities) for (scale in scales) for (modern in listOf(false, true)) {
            val ctx = page(dpi, scale, themeScale = 1.25f, version = if (modern) "2026.12.0" else "2026.11.0")
            val card = TodoListCardView(ctx, config)
            card.setItemsForTest(listOf(TodoItem("1", "Shopping", false, description = "Buy milk")))
            card.place(ctx.px(240f))
            val views = labels(card)
            val unit = ctx.dp * if (modern) 1.25f else 1f
            fun size(words: String) = views.first { words in it.text }.textSize
            assertEquals(24f * unit, size("Tasks"), 0.01f)
            assertEquals(14f * unit, size("Shopping"), 0.01f)
            assertEquals(12f * unit, size("Buy milk"), 0.01f)
            // The add field uses the page's M token even before the rows switch to it in December.
            assertEquals(17.5f * ctx.dp, views.filterIsInstance<EditText>().single().textSize, 0.01f)
        }
    }

    @Test fun dialUsesCssPixelsForTheStateAndWhenResized() {
        val readings = object : DialReadings {
            override val ink = android.graphics.Color.WHITE
            override val target = 21.0
            override val low = null
            override val high = null
            override val step = 1.0
            override val selected = ClimateHandle.LOW
            override val stateLabel = "Off"
            override val waterHeater = false
            override val humidifier = false
            override val climateHumidity = false
            override val rtl = false
        }
        val sizes = mutableMapOf<String, Float>()
        val canvas = object : Canvas() {
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) { sizes[text] = paint.textSize }
        }
        for (dpi in densities) for (scale in scales) {
            val ctx = page(dpi, scale)
            val dial = DialInfo(ctx, "°C", false, readings)
            for ((width, size) in listOf(300f to 57f, 200f to 44f, 150f to 32f)) {
                sizes.clear()
                dial.place(width * ctx.dp, 0f, width * ctx.dp / 2f)
                dial.draw(canvas, "", 0, DialInfo.Primary.STATE, null, 0)
                dial.draw(canvas, "", 0, DialInfo.Primary.SINGLE, null, 0)
                assertEquals(36f * ctx.dp, sizes.getValue("Off"), 0.01f)
                assertEquals(size * ctx.dp, sizes.getValue("21"), 0.01f)
                assertEquals(size * 0.33f * ctx.dp, sizes.getValue("°C"), 0.01f)
            }
        }
    }

    private fun save(view: View, name: String) {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
