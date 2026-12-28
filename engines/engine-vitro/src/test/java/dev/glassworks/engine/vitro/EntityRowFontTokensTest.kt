/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.SliderBubble
import dev.glassworks.engine.vitro.cards.SliderTip
import dev.glassworks.engine.vitro.cards.ThumbLabel
import dev.glassworks.engine.vitro.cards.TwoLineLabels
import dev.glassworks.engine.vitro.cards.fixedTextSize
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Entities and rows read their real HA typography tokens (`--ha-font-size-*`) while HA-fixed sizes follow only `--vitro-font-scale` (#4804). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EntityRowFontTokensTest {
    private val store = EntityStore().apply {
        putLocal(EntityState("sensor.temp", "21.5", mapOf("friendly_name" to "Living Temp", "unit_of_measurement" to "\u00b0C")))
        putLocal(EntityState("sensor.hum", "48", mapOf("friendly_name" to "Humidity", "unit_of_measurement" to "%")))
        putLocal(EntityState("input_select.mode", "Home", mapOf("friendly_name" to "House Mode", "options" to listOf("Home", "Away"))))
        putLocal(EntityState("input_number.level", "50", mapOf("friendly_name" to "Level", "min" to 0, "max" to 100, "step" to 1, "mode" to "box", "unit_of_measurement" to "%")))
        putLocal(EntityState("climate.hall", "heat", mapOf("friendly_name" to "Hall", "temperature" to 21, "current_temperature" to 19.5, "hvac_modes" to listOf("off", "heat"))))
        putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Desk Lamp")))
    }

    private fun makeCtx(activity: Activity, vars: Map<String, String>): VitroCardContext {
        val theme = ThemeResolver.resolve(
            ThemeCatalog.parse(
                JSONObject()
                    .put("themes", JSONObject().put("T", JSONObject(vars + ("a" to "b"))))
                    .put("default_theme", "T")
                    .put("default_dark_theme", "T"),
            ),
            dark = true,
            overrideTheme = "T",
        )
        return testContext(activity, store = store, theme = theme)
    }

    private fun allViews(v: View): List<View> =
        if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { allViews(v.getChildAt(it)) } else listOf(v)

    private fun texts(v: View): List<TextView> = allViews(v).filterIsInstance<TextView>()

    private fun tipTextSize(tip: SliderTip): Float {
        val f = SliderTip::class.java.getDeclaredField("text")
        f.isAccessible = true
        return (f.get(tip) as Paint).textSize
    }

    private val sampleEntitiesCard = JSONObject(
        """{
            "type": "entities",
            "entities": [
                {"entity": "sensor.temp", "secondary_info": "entity-id"},
                {"type": "section", "label": "Controls"},
                {"entity": "input_select.mode"},
                {"entity": "input_number.level"},
                {"entity": "climate.hall"},
                {"type": "button", "name": "Night", "action_name": "Go", "tap_action": {"action": "none"}},
                {"type": "text", "name": "Note", "text": "Ready"},
                {"type": "weblink", "name": "Docs", "url": "http://192.0.2.1/docs"},
                {"type": "buttons", "entities": [{"entity": "light.lamp", "name": "LampChip"}]},
                {
                    "type": "custom:multiple-entity-row",
                    "entity": "sensor.temp",
                    "name": "MultiRow",
                    "entities": [
                        {"entity": "sensor.hum", "name": "HumHdr"},
                        {"entity": "sensor.temp", "name": "FixedHdr", "styles": {"font-size": "18px"}}
                    ]
                }
            ]
        }""",
    )

    private fun normalize(s: CharSequence): String = s.toString().replace('\u00a0', ' ').replace("\u200b", "").trim()

    private fun assertTextPx(all: List<TextView>, label: String, expectedPx: Float) {
        val tv = all.firstOrNull { normalize(it.text) == label }
            ?: throw AssertionError("text '$label' not found in ${all.map { normalize(it.text) }}")
        assertEquals("text '$label'", expectedPx, tv.textSize, 0.05f)
    }

    @Test
    fun numberInputUsesThePageSizeEvenWithLargerAndroidText() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val context = controller.get().createConfigurationContext(Configuration().apply { fontScale = 1.5f })
            val ctx = testContext(context, store = store, theme = testTheme().copy(vars = mapOf("ha-font-size-m" to "20px")))
            val card = EntitiesCardView(ctx, LovelaceParser.parseCard(sampleEntitiesCard))
            val input = texts(card).filterIsInstance<EditText>().single()
            assertEquals(1.5f, input.resources.configuration.fontScale, 0.01f)
            assertEquals(20f * ctx.dp, input.textSize, 0.05f)
        }
    }

    @Test
    fun defaultThemeMatchesHaTokenDefaultsAcrossDensities() {
        for (dpi in listOf(160, 213, 240, 280, 320, 360, 420, 480, 520, 560)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val ctx = makeCtx(activity, emptyMap())
                val dp = ctx.dp
                for (token in PageSize.entries) {
                    assertEquals("$dpi dpi ${token.name}", token.css, ctx.pageSize(token), 0.001f)
                    assertEquals("$dpi dpi ${token.name} cssPx", token.css, ctx.pageCssPx(token), 0.001f)
                }
                assertEquals("$dpi dpi fixed 10.5", 10.5f, ctx.fixedTextSize(10.5f), 0.001f)
                assertEquals("$dpi dpi fixed 10", 10f, ctx.fixedTextSize(10f), 0.001f)
                assertEquals("$dpi dpi fixed 12.25", 12.25f, ctx.fixedTextSize(12.25f), 0.001f)

                val card = EntitiesCardView(ctx, LovelaceParser.parseCard(sampleEntitiesCard))
                val all = texts(card)
                assertTextPx(all, "Living Temp", 14f * dp)
                assertTextPx(all, "sensor.temp", 14f * dp)
                assertTextPx(all, "Controls", 14f * dp)
                assertTextPx(all, "House Mode", 10.5f * dp)
                assertTextPx(all, "Home", 14f * dp)
                assertTextPx(all, "Night", 14f * dp)
                assertTextPx(all, "Go", 14f * dp)
                assertTextPx(all, "Note", 14f * dp)
                assertTextPx(all, "Ready", 14f * dp)
                assertTextPx(all, "Docs", 14f * dp)
                assertTextPx(all, "LampChip", 12.25f * dp)
                assertTextPx(all, "HumHdr", 10f * dp)
                assertTextPx(all, "48%", 14f * dp)
                assertTextPx(all, "FixedHdr", 10f * dp)
                val twoLine = allViews(card).filterIsInstance<TwoLineLabels>().first()
                assertEquals("$dpi dpi TwoLineLabels height", 44.8f * dp, twoLine.exactHeight, 0.05f)

                val selects = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject(
                    """{"type":"entities","entities":["input_select.mode","input_select.mode","input_select.mode"]}""",
                )))
                layout(selects, 324)
                val fields = texts(selects).filter { it.text.toString() == "Home" }.map { it.parent as View }
                assertEquals(3, fields.size)
                for ((index, field) in fields.withIndex()) {
                    val row = field.parent as View
                    assertEquals("$dpi dpi select $index top", 0, field.top)
                    assertEquals("$dpi dpi select $index bottom", row.height, field.bottom)
                    assertEquals("$dpi dpi select $index", 56f * dp, field.height.toFloat(), 1f)
                }
                if (dpi == 213) assertEquals("GeckoView at 324 CSS px", 75, fields.first().height)

                val host = View(activity)
                assertEquals("$dpi dpi ThumbLabel", 12f * dp, tipTextSize(ThumbLabel(ctx, host)), 0.05f)
                assertEquals("$dpi dpi SliderBubble", 20f * dp, tipTextSize(SliderBubble(ctx, host)), 0.05f)
            }
        }
    }

    @Test
    fun singleTokenChangesMoveOnlyTextsBoundToThatToken() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val host = View(activity)

            // Only --ha-font-size-s changed: moves ThumbLabel (S), leaves SliderBubble (XL), M rows, and fixed sizes alone.
            val ctxS = makeCtx(activity, mapOf("ha-font-size-s" to "16px"))
            val dp = ctxS.dp
            assertEquals(16f * dp, tipTextSize(ThumbLabel(ctxS, host)), 0.05f)
            assertEquals(20f * dp, tipTextSize(SliderBubble(ctxS, host)), 0.05f)
            val textsS = texts(EntitiesCardView(ctxS, LovelaceParser.parseCard(sampleEntitiesCard)))
            assertTextPx(textsS, "Living Temp", 14f * dp)
            assertTextPx(textsS, "House Mode", 10.5f * dp)
            assertTextPx(textsS, "HumHdr", 10f * dp)
            assertTextPx(textsS, "LampChip", 12.25f * dp)

            // Only --ha-font-size-xl changed: moves SliderBubble (XL), leaves ThumbLabel (S), M rows, and fixed sizes alone.
            val ctxXl = makeCtx(activity, mapOf("ha-font-size-xl" to "26px"))
            assertEquals(12f * dp, tipTextSize(ThumbLabel(ctxXl, host)), 0.05f)
            assertEquals(26f * dp, tipTextSize(SliderBubble(ctxXl, host)), 0.05f)
            val textsXl = texts(EntitiesCardView(ctxXl, LovelaceParser.parseCard(sampleEntitiesCard)))
            assertTextPx(textsXl, "Living Temp", 14f * dp)
            assertTextPx(textsXl, "House Mode", 10.5f * dp)

            // Only --ha-font-size-l changed: leaves M rows, ThumbLabel (S), SliderBubble (XL), and fixed sizes untouched.
            val ctxL = makeCtx(activity, mapOf("ha-font-size-l" to "22px"))
            assertEquals(12f * dp, tipTextSize(ThumbLabel(ctxL, host)), 0.05f)
            assertEquals(20f * dp, tipTextSize(SliderBubble(ctxL, host)), 0.05f)
            val textsL = texts(EntitiesCardView(ctxL, LovelaceParser.parseCard(sampleEntitiesCard)))
            assertTextPx(textsL, "Living Temp", 14f * dp)
            assertTextPx(textsL, "Controls", 14f * dp)
            assertTextPx(textsL, "House Mode", 10.5f * dp)
            assertTextPx(textsL, "HumHdr", 10f * dp)
        }
    }

    @Test
    fun haFontSizeM20MovesBodyRowsAndTwoLineHeightWhileLeavingFixedSizesAlone() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val ctx = makeCtx(activity, mapOf("ha-font-size-m" to "20px"))
            val dp = ctx.dp
            val card = EntitiesCardView(ctx, LovelaceParser.parseCard(sampleEntitiesCard))
            val all = texts(card)

            // M-bound texts scale to 20px.
            assertTextPx(all, "Living Temp", 20f * dp)
            assertTextPx(all, "sensor.temp", 20f * dp)
            assertTextPx(all, "Controls", 20f * dp)
            assertTextPx(all, "Home", 20f * dp)
            assertTextPx(all, "Night", 20f * dp)
            assertTextPx(all, "Go", 20f * dp)
            assertTextPx(all, "Note", 20f * dp)
            assertTextPx(all, "Ready", 20f * dp)
            assertTextPx(all, "Docs", 20f * dp)
            assertTextPx(all, "48%", 20f * dp)
            val inputField = all.filterIsInstance<EditText>().single()
            assertEquals("number input scales with M", 20f * dp, inputField.textSize, 0.05f)

            // TwoLineLabels grows to 2 * 1.6 * 20px = 64px (matching HA's two 1.6-line boxes).
            val twoLine = allViews(card).filterIsInstance<TwoLineLabels>().first()
            assertEquals(64f * dp, twoLine.exactHeight, 0.05f)

            // HA-fixed sizes (0.75rem overline, 0.875rem chip label, 10px multi-entity header, explicit 18px style) ignore --ha-font-size-m.
            assertTextPx(all, "House Mode", 10.5f * dp)
            assertTextPx(all, "LampChip", 12.25f * dp)
            assertTextPx(all, "HumHdr", 10f * dp)
            assertTextPx(all, "FixedHdr", 10f * dp)
            val explicitVal = all.first { normalize(it.text) == "21.5 \u00b0C" && kotlin.math.abs(it.textSize - 18f * dp) < 0.1f }
            assertEquals(18f * dp, explicitVal.textSize, 0.05f)

            // SelectField grows past 56px min-height only when wrapped overline + headline exceed 56px (32.2 + 32.0 = 64.2px at m=20px).
            val narrow = View.MeasureSpec.makeMeasureSpec((320f * dp).toInt(), View.MeasureSpec.EXACTLY)
            val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            val singleSelect = EntitiesCardView(
                ctx,
                LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":[{"entity":"input_select.mode","name":"House Mode"}]}""")),
            ).apply { measure(narrow, unspecified) }
            val singleField = allViews(singleSelect).first { it.javaClass.simpleName == "SelectField" }
            assertEquals(kotlin.math.round(56f * dp).toInt(), singleField.measuredHeight)

            val wrappedSelect = EntitiesCardView(
                ctx,
                LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":[{"entity":"input_select.mode","name":"House\nMode"}]}""")),
            ).apply { measure(narrow, unspecified) }
            val wrappedField = allViews(wrappedSelect).first { it.javaClass.simpleName == "SelectField" }
            assertEquals(kotlin.math.round(64.2f * dp).toInt(), wrappedField.measuredHeight)

            val defaultWrappedSelect = EntitiesCardView(
                makeCtx(activity, emptyMap()),
                LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":[{"entity":"input_select.mode","name":"House\nMode"}]}""")),
            ).apply { measure(narrow, unspecified) }
            val defaultWrappedField = allViews(defaultWrappedSelect).first { it.javaClass.simpleName == "SelectField" }
            assertEquals(kotlin.math.round(56f * dp).toInt(), defaultWrappedField.measuredHeight)
        }
    }

    private fun layout(card: View, width: Int) {
        val px = (width * card.resources.displayMetrics.density).roundToInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
    }

    @Test
    @Config(qualifiers = "213dpi")
    fun aSelectTracksItsLabelOnTheFirstLayoutAndOnEachRename() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val ctx = makeCtx(activity, mapOf("ha-font-size-m" to "20px"))
            fun rename(label: String) {
                store.putLocal(EntityState("input_select.mode", "Home", mapOf("friendly_name" to label, "options" to listOf("Home", "Away"))))
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            }
            rename("House\nMode")
            val card = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["input_select.mode"]}""")))
            activity.setContentView(card)
            fun checkHeight(css: Float) {
                layout(card, 324)
                val field = texts(card).first { it.text.toString() == "Home" }.parent as View
                assertEquals(css * ctx.dp, field.height.toFloat(), 1f)
                assertEquals((field.parent as View).height, field.height)
            }
            checkHeight(64.2f)
            rename("Mode")
            checkHeight(56f)
            rename("House\nMode")
            checkHeight(64.2f)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "420dpi")
    fun aWrappedActionRoundsTheWholeRunOfLines() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            store.putLocal(EntityState("scene.test", "unknown", emptyMap()))
            val words = "Start ".repeat(18).trim()
            val config = JSONObject("""{"type":"entities","entities":[{"entity":"scene.test","action_name":"$words"}]}""")
            val card = EntitiesCardView(makeCtx(controller.get(), emptyMap()), LovelaceParser.parseCard(config))
            layout(card, 150)
            val action = texts(card).first { it.text.toString() == words }
            val lines = action.layout
            assertTrue("enough lines to see rounding drift", lines.lineCount > 10)
            // GeckoView uses 60 app units per CSS px and 23 per device px here. The first line's phase
            // can move an edge one px, but reusing a rounded 37 px step gains almost five px in ten lines.
            for (i in 1..lines.lineCount) {
                assertEquals("line $i", i * 14f * 60 / 23, lines.getLineTop(i).toFloat(), 1f)
            }
            assertEquals((lines.lineCount * 14f * 60 / 23).roundToInt() + 21, action.height)
        }
    }

    @Test
    fun haFontSizeScaleLeavesFixedSizesAloneWhileVitroFontScaleScalesEverything() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()

            // --ha-font-size-scale leaves HA-fixed sizes unchanged.
            val ctxScale = makeCtx(activity, mapOf("ha-font-size-scale" to "1.3"))
            val dp = ctxScale.dp
            val textsScale = texts(EntitiesCardView(ctxScale, LovelaceParser.parseCard(sampleEntitiesCard)))
            assertTextPx(textsScale, "Living Temp", 18.2f * dp)
            assertTextPx(textsScale, "House Mode", 10.5f * dp)
            assertTextPx(textsScale, "LampChip", 12.25f * dp)
            assertTextPx(textsScale, "HumHdr", 10f * dp)

            // Explicit --vitro-font-scale scales all texts, including HA-fixed sizes.
            val ctxVitro = makeCtx(activity, mapOf("vitro-font-scale" to "1.5"))
            val textsVitro = texts(EntitiesCardView(ctxVitro, LovelaceParser.parseCard(sampleEntitiesCard)))
            assertTextPx(textsVitro, "Living Temp", 21f * dp)
            assertTextPx(textsVitro, "House Mode", 15.75f * dp)
            assertTextPx(textsVitro, "LampChip", 18.375f * dp)
            assertTextPx(textsVitro, "HumHdr", 15f * dp)
        }
    }
}
