/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * The device run's measurements (run 46820072777, API 29 emulator, 1.5x) behind the cards that sat a device px or a
 * ligature off GeckoView's: the thermostat's title and current temperature (#1314), the glance card's "Office Blind"
 * (#1310) and the clock's digits (#1347). Each test follows the HA frontend source (20261125.1) and what HA's page drew.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class NearClosedDeviceParityTest {
    @org.junit.After fun resetClock() = VitroClock.reset()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp: Float get() = activity.resources.displayMetrics.density

    private fun ctx(haConfig: JSONObject = JSONObject()) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haConfig = { haConfig },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun topIn(v: View, root: View): Int {
        var y = 0
        var c: View = v
        while (c !== root) {
            y += c.top
            c = c.parent as View
        }
        return y
    }

    private fun View.measureAt(wCss: Float, hCss: Float? = null): View = apply {
        measure(
            MeasureSpec.makeMeasureSpec((wCss * dp).toInt(), MeasureSpec.EXACTLY),
            if (hCss == null) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else MeasureSpec.makeMeasureSpec((hCss * dp).toInt(), MeasureSpec.EXACTLY),
        )
        layout(0, 0, measuredWidth, measuredHeight)
    }

    // --- thermostat (#1314): HA's `.title` and `.label.secondary` on GeckoView's baselines ---

    @Test
    fun geckoPutsA16pxLineOn38pt4AtItsRoundedUpAscentPlusHalfTheLeading() {
        // Roboto at 24 device px: ascent 22.27 and descent 5.86 round up to 23 and 6, the 38.4 px line (1.6 on 16 px) keeps
        // (38.4 - 29) / 2 = 4.7 over each: 27.7 down. Blink's split of the unrounded face gives 27.4, a px up once the
        // line's top is a fraction and the baseline lands on the nearest device px (the label and the current temperature
        // of the dial, 1 px high on the device).
        assertEquals(27.7f, CssLineBoxSpan.geckoAbove(22.27f, 5.86f, 24f, 38.4f), 0.01f)
        // The 32 px line of `p.title` (`--ha-line-height-expanded` on 16 px) under its 8 px of padding, 1.5x: 12 + 23 + 9.5.
        assertEquals(32.5f, CssLineBoxSpan.geckoAbove(22.27f, 5.86f, 24f, 48f), 0.01f)
    }

    @Test
    fun theThermostatTitleSitsWhereGeckoViewDrawsIt() {
        store.putLocal(EntityState("climate.heat_pump", "off", mapOf("friendly_name" to "Heat Pump", "hvac_modes" to listOf("off", "heat"), "current_temperature" to 17.5)))
        val c = ThermostatCardView(ctx(), card("""{"type": "thermostat", "entity": "climate.heat_pump"}"""))
        c.measureAt(324f)
        val title = all(c).filterIsInstance<TextView>().first { it.text.toString() == "Heat Pump" }
        // The row is 48 CSS px (72 device px) tall and the line's baseline 8 px (12) + 32.5 under its top: the 45th px
        // (44.5, nearest), where a centered Android line has it at 44. 1 px lower, as HA's draws it at every width.
        assertEquals(72, (title.parent as View).height)
        assertEquals(45, topIn(title, title.parent as View) + title.baseline)
        // A name that overflows keeps the same baseline.
        store.putLocal(EntityState("climate.long", "off", mapOf("friendly_name" to "Upstairs Hallway Thermostat")))
        val long = ThermostatCardView(ctx(), card("""{"type": "thermostat", "entity": "climate.long"}"""))
        long.measureAt(150f)
        val longTitle = all(long).filterIsInstance<TextView>().first { it.text.toString() == "Upstairs Hallway Thermostat" }
        assertEquals(45, longTitle.baseline)
    }

    // --- glance (#1310): no "ff" ligature in GeckoView's names ---

    @Test
    fun aGlanceNameIsSetWithoutTheFfLigatureAsGeckoViewSetsIt() {
        store.putLocal(EntityState("cover.office_blind", "open", mapOf("friendly_name" to "Office Blind")))
        val g = GlanceCardView(ctx(), card("""{"type": "glance", "entities": ["cover.office_blind"]}"""))
        g.measureAt(672f)
        val name = all(g).filterIsInstance<TextView>().first { it.text.toString() == "Office Blind" }
        assertTrue("liga is off: ${name.fontFeatureSettings}", name.fontFeatureSettings?.contains("'liga' 0") == true)
        // HA's "Office Blind" is 72.13 CSS px wide at 14 px Roboto (the same letters apart: 72.08; with Roboto's ff and
        // ffi ligatures 70.92): the paint measures it without them, and no narrower than with them.
        val p = name.paint
        val apart = p.measureText("Office Blind")
        val joined = android.text.TextPaint(p).apply { fontFeatureSettings = "'liga' 1" }.measureText("Office Blind")
        assertTrue("apart $apart, joined $joined", apart >= joined)
        assertEquals("the text's own width", 72.1f * dp, apart, 1.6f * dp)
    }

    // --- clock (#1347): the digits' baseline, in fractions of a px ---

    @Test
    fun theClockDigitsBaselineIsGeckoViewsNearestDevicePx() {
        // `.time-parts { line-height: 0.8 }` on 64 px (`size-large`): a 76.8 px line at 1.5x, in a card 120 px tall.
        // GeckoView centers it in `.time-wrapper`'s 132 px (180 less the 48 px of `height: calc(100% - 32px)`), under 24
        // px of padding, unrounded: 24 + 27.6 = 51.6 px down, its baseline 71.4 under that: 123.0, the 123rd px. A whole-px
        // split (a 77 px line, 51 down, 71 under it) put the digits a px higher, at 122 (every width of `clock`: HA's "0"
        // spans rows 54 to 123 of the card, Vitro's 53 to 122).
        val clock = ClockCardView(ctx(JSONObject().put("time_zone", "UTC")), card("""{"type": "clock", "clock_size": "large"}"""))
        val holder = FrameLayout(activity).apply { addView(clock, FrameLayout.LayoutParams((150 * dp).toInt(), (120 * dp).toInt())) }
        activity.setContentView(holder)
        val tenOhEight = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"), java.util.Locale.US).apply {
            clear(); set(2026, java.util.Calendar.NOVEMBER, 23, 10, 8)
        }.time
        VitroClock.freeze(tenOhEight.time)
        clock.renderAt(tenOhEight)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        // The digits are the 64 px lines (hour, colon, minute); the first is the hour's.
        val digits = all(clock).filterIsInstance<TextView>().filter { abs(it.textSize - 64f * dp) < 0.5f }
        assertTrue("64 px lines: ${all(clock).filterIsInstance<TextView>().map { it.textSize to it.text.toString() }}", digits.size >= 3)
        val hour = digits.first()
        // The 64 px digits: HA's baseline is the 123rd px of a 120 px card at 1.5x.
        assertEquals(123, topIn(hour, clock) + hour.baseline)
    }
}
