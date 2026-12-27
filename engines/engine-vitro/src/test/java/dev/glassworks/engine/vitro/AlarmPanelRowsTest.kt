/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.ColorDrawable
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
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
    private fun card(span: Int, theme: ThemeCatalog = ThemeCatalog(), dark: Boolean = true, scope: Map<String, String> = emptyMap()): AlarmPanelCardView {
        store.putLocal(EntityState("alarm_control_panel.house_alarm", "disarmed", mapOf(
            "friendly_name" to "House Alarm", "code_format" to "number", "code_arm_required" to false, "supported_features" to 6,
        )))
        val section = HaGridLayout(activity, 12 * span, (8 * dp).roundToInt(), (8 * dp).roundToInt(), stretch = false)
        val root = FrameLayout(activity).apply { clipChildren = false }
        activity.setContentView(root)
        root.addView(section, FrameLayout.LayoutParams(((150 * span + 24 * (span - 1)) * dp).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        val card = AlarmPanelCardView(ctx(theme, dark).apply { cardVars = scope }, LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house_alarm", "name": "Alarm"}""")))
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

    @Test
    fun cardModOverridesTheChipAndBothCodeFormatsWithoutATheme() {
        val card = card(2, scope = mapOf(
            "text-primary-color" to "var(--chip)", "chip" to "#1b2742",
            "ha-color-form-background" to "var(--field)", "field" to "#ccddff",
        ))
        val views = all(card)
        assertEquals(0xFF1B2742.toInt(), views.filterIsInstance<TextView>().single { it.text.toString() == "Disarmed" }.currentTextColor)
        assertEquals(0xFF1B2742.toInt(), views.filterIsInstance<MdiIconView>().first().tintColor)
        val field = views.filterIsInstance<FrameLayout>().mapNotNull { it.background as? LayerDrawable }.single()
        assertEquals(0xFFCCDDFF.toInt(), (field.getDrawable(0) as GradientDrawable).color?.defaultColor)
        store.putLocal(EntityState("alarm_control_panel.house_alarm", "armed_away", mapOf("code_format" to "text")))
        idle()
        val input = all(card).filterIsInstance<EditText>().single { it.isShown }
        assertEquals(0xFFCCDDFF.toInt(), ((input.background as LayerDrawable).getDrawable(0) as ColorDrawable).color)
    }

    @Test
    fun textCodesUseTheSameThemedFillAsTheKeypad() {
        val theme = ThemeCatalog(themes = mapOf("Mint" to ThemeCatalog.ThemeDefinition(base = mapOf("ha-color-form-background" to "#384966"))))
        val card = card(2, theme)
        store.putLocal(EntityState("alarm_control_panel.house_alarm", "armed_away", mapOf("code_format" to "text")))
        idle()
        val input = all(card).filterIsInstance<EditText>().single { it.isShown }
        val fill = (input.background as? LayerDrawable)?.getDrawable(0) as? ColorDrawable
        assertEquals(0xFF384966.toInt(), fill?.color)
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

    @Test
    fun defaultFieldFillStaysTheSameInBothModes() {
        for (dark in listOf(true, false)) {
            val field = all(card(2, dark = dark)).filterIsInstance<FrameLayout>().single { it.background is LayerDrawable }
            val fill = (field.background as LayerDrawable).getDrawable(0) as GradientDrawable
            assertEquals(if (dark) 0xFF363636.toInt() else 0xFFF5F5F5.toInt(), fill.color?.defaultColor)
        }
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
