/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.roundToInt

/**
 * The alarm panel's texts sit on the rows GeckoView draws them on (#3075). GeckoView centers a one-line text's content
 * area (the font's ascent and descent, rounded out to whole px) in its box and puts the baseline on the nearest px; the
 * code field's label sits 20 px down its field, on a 1.2 line. Vitro floored the half px and took the font's ascent a px
 * short: its title drew 2 px higher, its chip label, code label and digits 1 px higher. The field's 1 px line was 2 px.
 *
 * The expected rows are the HA side of the device parity run (main at 9db57090e, run 50433468109, shard 0), the same at
 * every width: each text's baseline, px from the card's top at 1.5x, from its ink rows and text box.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class AlarmPanelRowsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx(theme: ThemeCatalog, dark: Boolean) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(theme, dark, theme.themes.keys.firstOrNull()), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private val dp get() = activity.resources.displayMetrics.density

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The corpus case `alarm-panel` in a section [span] columns wide, laid out. */
    private fun card(span: Int, theme: ThemeCatalog = ThemeCatalog(), dark: Boolean = true): AlarmPanelCardView {
        store.putLocal(EntityState("alarm_control_panel.house_alarm", "disarmed", mapOf(
            "friendly_name" to "House Alarm", "code_format" to "number", "code_arm_required" to false, "supported_features" to 6,
        )))
        val section = HaGridLayout(activity, 12 * span, (8 * dp).roundToInt(), (8 * dp).roundToInt(), stretch = false)
        val root = FrameLayout(activity).apply { clipChildren = false }
        activity.setContentView(root)
        root.addView(section, FrameLayout.LayoutParams(((150 * span + 24 * (span - 1)) * dp).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        val card = AlarmPanelCardView(ctx(theme, dark), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house_alarm", "name": "Alarm"}""")))
        section.addView(card, HaGridLayout.LayoutParams(12 * span, full = true))
        repeat(3) { idle() }
        return card
    }

    @Test
    fun theChipAndCodeFieldFollowTheTheme() {
        val theme = ThemeCatalog(themes = mapOf("Mint" to ThemeCatalog.ThemeDefinition(base = mapOf(
            "text-primary-color" to "#0a0b0f", "ha-color-form-background" to "var(--field)", "field" to "#384966",
        ))))
        for (dark in listOf(true, false)) {
            val views = all(card(2, theme, dark))
            val label = views.filterIsInstance<TextView>().single { it.text.toString() == "Disarmed" }
            assertEquals(0xFF0A0B0F.toInt(), label.currentTextColor)
            assertEquals(label.currentTextColor, views.filterIsInstance<MdiIconView>().first().tintColor)
            val field = views.filterIsInstance<FrameLayout>().mapNotNull { it.background as? LayerDrawable }.single()
            assertEquals(0xFF384966.toInt(), (field.getDrawable(0) as GradientDrawable).color?.defaultColor)
        }
    }

    @Test fun theAlarmReadsItsOwnCardMod() = checkAlarmScope(false)

    @Test fun theAlarmInheritsCardModFromItsStack() = checkAlarmScope(true)

    private fun checkAlarmScope(stack: Boolean) {
        val id = "alarm_control_panel.house_alarm"
        store.putLocal(EntityState(id, "disarmed", mapOf("friendly_name" to "House Alarm", "code_format" to "number", "supported_features" to 6)))
        val alarm = JSONObject("""{"type":"alarm-panel","entity":"$id"}""")
        val root = if (stack) JSONObject().put("type", "vertical-stack").put("cards", JSONArray().put(alarm)) else alarm
        val selector = if (stack) ":host" else "ha-card"
        val style = "$selector { --chip: #1b2742; --text-primary-color: var(--chip); " +
            "--field: rgba(40, 160, 220, 0.5); --ha-color-form-background: var(--field); }"
        root.put("card_mod", JSONObject().put("style", style))
        val owner = VitroView(activity, store, 0)
        val view = owner.buildCard(LovelaceParser.parseCard(root), ctx(ThemeCatalog(), true), false)
        val holder = FrameLayout(activity)
        activity.setContentView(holder)
        holder.addView(view, FrameLayout.LayoutParams((324 * dp).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        val card = all(view).filterIsInstance<AlarmPanelCardView>().single()
        val views = all(card)
        assertEquals(0xFF1B2742.toInt(), views.filterIsInstance<TextView>().single { it.text.toString() == "Disarmed" }.currentTextColor)
        assertEquals(0xFF1B2742.toInt(), views.filterIsInstance<MdiIconView>().first().tintColor)
        val field = views.filterIsInstance<FrameLayout>().mapNotNull { it.background as? LayerDrawable }.single()
        val fill = 0x8028A0DC.toInt()
        assertEquals(fill, (field.getDrawable(0) as GradientDrawable).color?.defaultColor)
        store.putLocal(EntityState(id, "armed_away", mapOf("code_format" to "text", "supported_features" to 6)))
        repeat(3) { idle() }
        val input = all(card).filterIsInstance<EditText>().single { it.isShown }
        assertEquals(null, input.background)
        assertEquals(field, (input.parent as View).background)
    }

    /** The field for a code that isn't digits showed the code itself. */
    @Test
    fun aTextCodeStandsAsDots() {
        val card = card(2)
        for (state in listOf("armed_away", "disarmed", "armed_home")) {
            store.putLocal(EntityState("alarm_control_panel.house_alarm", state, mapOf("code_format" to "text", "supported_features" to 3)))
            idle()
            dev.glassworks.testing.PasswordDots.check(state, all(card).filterIsInstance<EditText>().single { it.isShown })
        }
    }

    @Test fun aLongCodeLabelKeepsBothInsets() {
        for (scale in listOf(1f, 1.5f)) {
            checkCodeLabel("en", "A long translated alarm code label", scale, wraps = true)
        }
    }

    @Test fun theLongestAlarmLabelsStayClearOfTheCode() {
        // In HA 2026.10 through 2026.12 Greek has the longest word. The Telugu and
        // Afrikaans files still contain translation keys, even longer than that word.
        for (scale in listOf(1f, 1.5f, 2.2f)) {
            checkCodeLabel("el", "Κωδικός", scale)
            checkCodeLabel("te", "ui::card::alarm_control_panel::code", scale)
            checkCodeLabel("af", "[%key:ui::card::lock::code%]", scale)
        }
    }

    private fun checkCodeLabel(language: String, title: String, scale: Float, wraps: Boolean = false) {
        val old = HaText.installed()
        val previous = HaText.language
        val theme = ThemeCatalog(themes = mapOf("Large" to ThemeCatalog.ThemeDefinition(base = mapOf("vitro-font-scale" to scale.toString()))))
        val card = try {
            HaText.install(language, mapOf("ui.card.alarm_control_panel.code" to title))
            card(2, theme)
        } finally {
            if (previous == null) HaText.reset() else HaText.install(previous, old)
        }
        val label = all(card).filterIsInstance<TextView>().single { it.text.toString() == title }
        val field = label.parent as View
        val inset = (16 * dp).roundToInt()
        assertEquals(14f * dp * scale, label.textSize, 0.01f)
        assertEquals(inset, label.left)
        if (wraps) {
            assertEquals(inset, field.width - label.right)
            assertTrue(label.lineCount > 1)
            assertEquals((20 * dp).roundToInt(), label.top)
        }
        fun checkDots(value: TextView) {
            val ink = Rect()
            value.paint.getTextBounds("•", 0, 1, ink)
            val dotTop = value.top + value.baseline + ink.top
            val end = label.bottom
            assertTrue("$language at $scale, label ends at $end, dots start at $dotTop", end < dotTop)
            assertTrue(label.top >= 0 && label.height > 0)
        }
        assertTrue(all(card).single { it.contentDescription == "1" }.performClick())
        repeat(3) { idle() }
        checkDots(all(field).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "•" })
        store.putLocal(EntityState("alarm_control_panel.house_alarm", "armed_away", mapOf("code_format" to "text")))
        repeat(3) { idle() }
        val input = all(field).filterIsInstance<EditText>().single { it.isShown }
        assertEquals(title, input.contentDescription)
        assertTrue(input.text.isEmpty())
        // The new format requires fresh input. Check the text field's own mask and insets.
        input.setText("x")
        repeat(3) { idle() }
        assertTrue(input.layout.text.toString() == "•")
        checkDots(input)
    }

    @Test fun aCodeLabelDoesNotSplitItsLongestWord() {
        val card = card(2)
        val label = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Code" }
        val field = label.parent as View
        val room = field.width - 2 * (16 * dp).roundToInt()
        val word = "W".repeat((room / label.paint.measureText("W")).toInt() + 1)
        label.text = word
        repeat(3) { idle() }
        assertTrue(label.paint.measureText(word) > room)
        assertEquals(1, label.lineCount)
    }

    @Test fun theAlarmFieldUsesHaColorsWithoutATheme() {
        for (dark in listOf(true, false)) {
            val theme = ThemeCatalog()
            checkField(theme, dark, if (dark) 0xFF363636 else 0xFFF3F3F3, if (dark) 0xFFB1B1B1 else 0xFF5E5E5E)
        }
    }

    @Test fun theAlarmFieldFollowsTheThemeThroughFocusAndTyping() {
        val theme = ThemeCatalog(themes = mapOf("Mint" to ThemeCatalog.ThemeDefinition(base = mapOf(
            "ha-color-form-background" to "#384966", "ha-color-border-neutral-loud" to "#71829a",
            "primary-color" to "#67dd99", "primary-text-color" to "#f3ebd1", "secondary-text-color" to "#bbccee",
        ))))
        checkField(theme, true, 0xFF384966, 0xFF71829A)
    }

    private fun checkField(theme: ThemeCatalog, dark: Boolean, fill: Long, quiet: Long) {
        val colors = ctx(theme, dark).theme
        val card = card(2, theme, dark)
        val field = all(card).filterIsInstance<FrameLayout>().single { it.background is LayerDrawable }
        val label = all(field).filterIsInstance<TextView>().single { it.text.toString() == "Code" }
        fun checkLook(focused: Boolean, raised: Boolean) {
            idle()
            assertTrue(field.isShown)
            assertEquals((150 * dp).roundToInt(), field.width)
            assertEquals((56 * dp).roundToInt(), field.height)
            val background = field.background as LayerDrawable
            background.setBounds(0, 0, field.width, field.height)
            val base = background.getDrawable(0) as GradientDrawable
            assertEquals(fill.toInt(), base.color?.defaultColor)
            assertEquals(listOf(4f, 4f, 4f, 4f, 0f, 0f, 0f, 0f).map { it * dp }, base.cornerRadii?.toList())
            val line = background.getDrawable(1) as GradientDrawable
            assertEquals(if (focused) colors.primaryColor else quiet.toInt(), line.color?.defaultColor)
            assertEquals(if (focused) 3 else 1, line.bounds.height())
            assertEquals(field.height, line.bounds.bottom)
            assertEquals(if (focused) colors.primaryColor else colors.secondaryTextColor, label.currentTextColor)
            assertEquals((if (raised) 10f else 14f) * dp, label.textSize, 0.01f)
            assertEquals((16 * dp).roundToInt(), label.left)
        }
        checkLook(false, false)
        store.putLocal(EntityState("alarm_control_panel.house_alarm", "armed_away", mapOf("code_format" to "text")))
        repeat(3) { idle() }
        val input = all(card).filterIsInstance<EditText>().single { it.isShown }
        assertEquals(null, input.background)
        // ha-input keeps its 8 px bottom margin above the card's 16 px padding without a keypad too.
        assertEquals((24 * dp).roundToInt(), card.height - card.paddingBottom - top(card, field) - field.height)
        assertEquals(null, input.hint)
        assertEquals("Code", input.contentDescription)
        assertEquals(colors.primaryTextColor, input.currentTextColor)
        assertEquals(null, input.textCursorDrawable)
        val parking = card.apply { isFocusableInTouchMode = true }
        assertTrue(parking.requestFocus())
        assertTrue(parking.isFocused)
        checkLook(false, false)
        assertTrue(input.requestFocus())
        checkLook(true, true)
        input.setText("x")
        assertTrue(parking.requestFocus())
        assertTrue(parking.isFocused)
        checkLook(false, true)
        input.setText("")
        checkLook(false, false)

        assertTrue(input.requestFocus())
        store.putLocal(EntityState("alarm_control_panel.house_alarm", "armed_away", mapOf("code_format" to "number")))
        repeat(3) { idle() }
        checkLook(false, false)
        assertTrue(all(card).single { it.contentDescription == "1" }.performClick())
        checkLook(false, true)
        assertTrue(all(field).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "•" })
    }

    private fun top(card: View, v: View): Int {
        var y = 0
        var c = v
        while (c !== card) { y += c.top; c = c.parent as View }
        return y
    }

    /** Each text's baseline, px from the card's top: the first view showing it. */
    private fun baselines(card: View): Map<String, Int> = all(card).filterIsInstance<TextView>()
        .filter { it.text.isNotBlank() && it.visibility == View.VISIBLE }
        .groupBy { it.text.toString() }.mapValues { (_, v) -> top(card, v.first()) + v.first().baseline }

    @Test
    fun theTextsSitOnGeckoViewsRows() {
        for (span in 1..4) {
            val b = baselines(card(span))
            val w = "${150 * span + 24 * (span - 1)} px"
            assertEquals("title at $w", 68, b["Alarm"])
            assertEquals("chip label at $w", 62, b["Disarmed"])
            assertEquals("arm button at $w", 152, b["Arm away"])
            assertEquals("code label at $w", 237, b["Code"])
            assertEquals("digit 1 at $w", 356, b["1"])
            assertEquals("digit 5 at $w", 464, b["5"])
            assertEquals("digit 0 at $w", 680, b["0"])
        }
    }

    /** GeckoView's icon box starts 43.875 px from the card's top, and is drawn from a whole px: 13 px into the 48 px chip, not 10 (#4514). */
    @Test
    fun theChipsIconSitsOnItsTextLine() {
        for (span in 1..4) {
            val card = card(span)
            val icon = all(card).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first()
            repeat(2) {
                assertEquals("icon at $span columns", 44, top(card, icon))
                assertEquals(27, icon.height)
                card.requestLayout()
                idle()
            }
        }
    }

    @Test
    fun theCodeFieldsLineIsOneDevicePx() {
        // GeckoView draws ha-input's 1 px line on one device px at 1.5x, the field's last row: 270 from the card's top.
        val card = card(2)
        val field = all(card).filterIsInstance<FrameLayout>().single { it.background is LayerDrawable }
        // The layers take their bounds from the background's, which drawing sets.
        field.background.setBounds(0, 0, field.width, field.height)
        val line = (field.background as LayerDrawable).getDrawable(1).bounds
        assertEquals(1, line.height())
        assertEquals(270, top(card, field) + line.top)
    }
}
