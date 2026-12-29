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
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaInputField
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.HaTimeField
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The same controls before an answer, while it applies, and after its withdrawal (#4539). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharedControlColorsTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("switch.on", "on", emptyMap()))
        putLocal(EntityState("switch.off", "off", emptyMap()))
        putLocal(EntityState("input_number.level", "50", mapOf("mode" to "slider", "min" to 0, "max" to 100, "step" to 1)))
        putLocal(EntityState("number.delay", "12", mapOf("mode" to "box", "min" to 0, "max" to 120, "step" to 1, "unit_of_measurement" to "min")))
        putLocal(EntityState("input_text.note", "Hello", mapOf("friendly_name" to "Note", "max" to 80)))
        putLocal(EntityState("input_select.mode", "Eco", mapOf("friendly_name" to "Mode", "options" to listOf("Eco", "Boost"))))
        putLocal(EntityState("time.start", "08:15:00", emptyMap()))
    }
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private var version = "2026.12.0"
    private val session = view.useTestSession(
        haConfig = { JSONObject().put("version", version) },
        subscribeTemplate = { _, send -> answer = send; { answer = null } },
    )
    private val ctx = testContext(activity, store, session = session)
    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()
    private fun View.label(s: String) = all<TextView>().single { it.text.toString() == s }
    private fun View.bitmap() = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    private fun probe(
        entity: String, css: String, expected: List<Int>, own: String = "",
        prepare: View.() -> Unit = {}, read: View.() -> List<Int>,
    ) {
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},
            "cards":[{"type":"entities","show_header_toggle":false,"entities":["$entity"],
             "card_mod":{"style":"ha-card { $own }"}}]}""")
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            fun layout() {
                shadowOf(Looper.getMainLooper()).idle()
                root.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            }
            fun bounds() = root.all<View>().map { listOf(it.left, it.top, it.right, it.bottom) }
            layout()
            root.prepare()
            layout()
            val original = root.read()
            val positions = bounds()
            fun send(style: String, colors: List<Int>) {
                checkNotNull(answer).invoke(":host { $style }")
                layout()
                assertEquals(positions, bounds())
                assertEquals(colors, root.read())
            }
            send(css, expected)
            send("", original)
        } finally {
            releaseBuildListeners(root)
        }
    }

    private fun View.switchPixels(): List<Int> {
        val control = all<HaSwitchView>().single()
        val b = control.bitmap()
        val x = if (control.isOn) b.width - 10 else 10
        return listOf(b.getPixel(b.width - x, 10), b.getPixel(19, 0), b.getPixel(x, 10))
    }

    @Test fun onSwitchReadsTheComponentBeforeItsFallback() = probe(
        "switch.on", "--ha-switch-checked-background-color: red; --ha-color-fill-primary-normal-resting: blue; " +
            "--ha-switch-checked-border-color: lime; --ha-switch-checked-thumb-background-color: blue;",
        listOf(Color.RED, Color.GREEN, Color.BLUE), own = "--ha-switch-thumb-box-shadow: none;",
    ) { switchPixels() }

    @Test fun offSwitchReadsTheTokensAndKeepsItsOwnBorder() = probe(
        "switch.off", "--ha-color-fill-disabled-quiet-resting: blue; --ha-color-border-neutral-normal: yellow; --ha-color-on-neutral-normal: lime;",
        listOf(Color.BLUE, Color.RED, Color.GREEN), own = "--ha-switch-border-color: red; --ha-switch-thumb-box-shadow: none;",
    ) { switchPixels() }

    private fun View.sliderPixels(): List<Int> {
        val b = all<HaRowSlider>().single().bitmap()
        return listOf(b.width / 4, b.width / 2, 3 * b.width / 4).map { b.getPixel(it, b.height / 2) }
    }

    @Test fun thumbIndicatorAndRemainingTrackAreIndependent() = probe(
        "input_number.level", "--ha-slider-track-color: lime; --ha-slider-indicator-color: blue; --ha-slider-thumb-color: red;",
        listOf(Color.BLUE, Color.RED, Color.GREEN),
    ) { sliderPixels() }

    @Test fun sliderFallbacksAndStaticTrack() = probe(
        "input_number.level", "--primary-color: blue; --disabled-color: lime;",
        listOf(Color.BLUE, Color.BLUE, Color.RED), own = "--ha-slider-track-color: red;",
    ) { sliderPixels().also { assertEquals(Color.RED, it.last()) } }

    @Test fun sliderFallbacksWithoutAnExplicitTrack() = probe(
        "input_number.level", "--primary-color: red; --disabled-color: lime;",
        listOf(Color.RED, Color.RED, Color.GREEN),
    ) { sliderPixels() }

    @Test fun textInputKeepsTheDraftAndSelection() = probe(
        "input_text.note", "--ha-color-form-background: lime; --ha-color-border-neutral-loud: red; " +
            "--wa-form-control-value-color: blue; --secondary-text-color: cyan;",
        listOf(Color.GREEN, Color.RED, Color.BLUE, Color.CYAN),
        prepare = { all<HaInputField>().single().editor.apply { setText("Draft"); setSelection(2) } },
    ) {
        val field = all<HaInputField>().single()
        val edit = field.editor
        assertEquals("Draft", edit.text.toString())
        assertEquals(2, edit.selectionStart)
        val b = field.bitmap()
        listOf(b.getPixel(6, 12), b.getPixel(6, 55), edit.currentTextColor, field.label("Note").currentTextColor)
    }

    @Test fun invalidInputRetainsItsOwnUnderlineAndLabel() = probe(
        "input_text.note", "--ha-color-border-danger-normal: red; --ha-color-fill-danger-loud-resting: blue;",
        listOf(Color.RED, Color.BLUE),
        prepare = {
            val field = all<HaInputField>().single()
            field.bind("", "Note", "Note", false, rules = HaInputField.Rules(required = true))
            check(!field.validate())
        },
    ) {
        val field = all<HaInputField>().single()
        listOf(field.bitmap().getPixel(6, 55), field.label("Note").currentTextColor)
    }

    @Test fun numberAndUnitReadDifferentColors() = probe(
        "number.delay", "--wa-form-control-value-color: lime; --ha-color-text-secondary: blue; " +
            "--ha-color-form-background: red; --ha-color-border-neutral-loud: cyan;",
        listOf(Color.GREEN, Color.BLUE, Color.RED, Color.CYAN),
    ) {
        val unit = label("min")
        val box = unit.parent as View
        val b = box.bitmap()
        listOf(box.all<EditText>().single().currentTextColor, unit.currentTextColor, b.getPixel(6, 12), b.getPixel(6, 55))
    }

    @Test fun disabledInputFadesTheSourceAlphaOnce() {
        store.putLocal(EntityState("input_text.note", "unavailable", mapOf("friendly_name" to "Note")))
        probe("input_text.note", "--ha-color-form-background-disabled: rgba(255,0,0,0.5);", listOf(64)) {
            listOf(Color.alpha(all<HaInputField>().single().bitmap().getPixel(6, 12)))
        }
    }

    @Test fun timeFieldAndSeparator() = probe(
        "time.start", "--ha-color-text-secondary: lime; --wa-form-control-value-color: cyan; --secondary-text-color: red;",
        listOf(Color.GREEN, Color.CYAN, Color.RED),
    ) {
        val field = all<HaTimeField>().single()
        listOf(field.label(":").currentTextColor, field.all<EditText>().first().currentTextColor, field.label("hh").currentTextColor)
    }

    private fun select(headline: Int) = probe(
        "input_select.mode", "--mdc-select-label-ink-color: blue; --primary-text-color: red; --ha-combo-box-item-headline-color: cyan; " +
            "--ha-color-form-background: lime; --ha-color-border-neutral-loud: yellow; --secondary-text-color: magenta;",
        listOf(Color.BLUE, headline, Color.GREEN, Color.YELLOW, Color.MAGENTA),
    ) {
        val label = label("Mode")
        val field = label.parent as View
        val b = field.bitmap()
        listOf(label.currentTextColor, field.label("Eco").currentTextColor, b.getPixel(6, 12), b.getPixel(6, 55),
            field.all<MdiIconView>().single().tintColor)
    }

    @Test fun comboBoxHeadline() = select(Color.CYAN)

    @Test fun octoberUsesTheMaterialList() {
        version = "2026.10.0"
        select(Color.RED)
    }
}
