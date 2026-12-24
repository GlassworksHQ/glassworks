/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.FanSpeedSelect
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.HaControlSwitchView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The sheet's fan dialog as HA's `more-info-fan` draws it (#1908, frontend 20261125.5): the speed in the header,
 * `ha-state-control-fan-speed` (the speeds as buttons for up to 6, else a slider in `percentage_step` steps), the power
 * button under a slider, the toggle for a fan without speeds, and the preset, direction and oscillation menus.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoFanTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val services = ArrayList<String>()

    @After fun tearDown() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> services += "$domain.$service ${data?.toString()}" }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun shown(v: View, cls: Class<*>) = all(v).filter { cls.isInstance(it) && it.isShown }

    private fun open(state: String = "on", vararg attrs: Pair<String, Any?>): MoreInfoSheet {
        store.putLocal(EntityState(ID, state, mapOf("friendly_name" to "Ceiling") + attrs))
        val sheet = MoreInfoSheet(ctx()) {}
        activity.setContentView(sheet)
        sheet.show(ID)
        ShadowLooper.idleMainLooper()
        return sheet
    }

    @Test
    fun aFanWithFourSpeedsGetsHasNamedSpeedButtonsFastestFirst() {
        // percentage_step 33.33: off, low, medium, high (`computeFanSpeeds`), as buttons (up to 6, `computeDefaultFanSpeedStyle`).
        val sheet = open("on", "supported_features" to 1, "percentage_step" to 100.0 / 3, "percentage" to 67)
        assertTrue(texts(sheet).toString(), "67%" in texts(sheet) || "67 %" in texts(sheet))
        val select = shown(sheet, FanSpeedSelect::class.java).single() as FanSpeedSelect
        assertTrue(shown(sheet, VerticalSliderPillView::class.java).isEmpty())
        assertEquals(listOf("high", "medium", "low", "off"), select.options.keys.toList())
        assertEquals(listOf("High", "Medium", "Low", "Off"), select.options.values.map { texts(it).single() })
        // `fanPercentageToSpeed(67)`: medium is the current speed. `_handleOptionClick` fires for it too, so a tap on it
        // sends its percentage again (`Math.floor(2 * 33.33…)`): a speed that didn't take can be tried again.
        select.options.getValue("medium").performClick()
        assertEquals(listOf("""fan.set_percentage {"entity_id":"$ID","percentage":66}"""), services)
        services.clear()
        // `fanSpeedToPercentage`: `Math.floor(3 * 33.333333333333336)`, 100 in JavaScript's doubles as here.
        select.options.getValue("high").performClick()
        assertEquals(listOf("""fan.set_percentage {"entity_id":"$ID","percentage":100}"""), services)
        // Picked again, as after a call that failed: sent again.
        select.options.getValue("high").performClick()
        assertEquals(2, services.size)
        services.clear()
        // `speedValue`: the pick shows at once.
        assertEquals(android.graphics.drawable.GradientDrawable::class.java, select.options.getValue("high").background?.javaClass)
        assertEquals(null, select.options.getValue("medium").background)
        // No power button with speed buttons.
        assertTrue(shown(sheet, View::class.java).none { it.contentDescription == "Turn off" })
    }

    @Test
    fun aFanWithFiveSpeedsNumbersThem() {
        // percentage_step 20: off and 1–5, each button its number; off keeps its icon and name.
        val sheet = open("off", "supported_features" to 1, "percentage_step" to 20, "percentage" to 0)
        val select = shown(sheet, FanSpeedSelect::class.java).single() as FanSpeedSelect
        assertEquals(listOf("5", "4", "3", "2", "1", "off"), select.options.keys.toList())
        assertEquals(listOf("5", "4", "3", "2", "1", "Off"), select.options.values.map { texts(it).single() })
        select.options.getValue("2").performClick()
        assertEquals(listOf("""fan.set_percentage {"entity_id":"$ID","percentage":40}"""), services)
    }

    @Test
    @Config(qualifiers = "w1000dp-h360dp-land-mdpi")
    fun aShorterWindowBeforeFirstLayoutAlsoShrinksTheFanControl() {
        // Full-width vertical split. Android still reports the physical display in the metrics.
        val metrics = activity.resources.displayMetrics
        val oldHeight = metrics.heightPixels
        try {
            metrics.heightPixels = 800
            val sheet = open("on", "supported_features" to 1, "percentage_step" to 20, "percentage" to 60)
            assertTrue(sheet.isAttachedToWindow)
            val select = shown(sheet, FanSpeedSelect::class.java).single()
            assertEquals("HA's CSS minimum in a short split", 200, select.height)
        } finally {
            metrics.heightPixels = oldHeight
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h456dp-land-hdpi")
    fun insetContentUsesThePageHeightEvenWhenTheDisplayIsTaller() {
        val metrics = activity.resources.displayMetrics
        val oldHeight = metrics.heightPixels
        try {
            metrics.heightPixels = 720
            val sheet = open("on", "supported_features" to 1, "percentage_step" to 20, "percentage" to 60)
            assertEquals(612, sheet.height)
            val select = shown(sheet, FanSpeedSelect::class.java).single()
            // Same-emulator GeckoView: innerHeight 408, 45vh 183.6, min-height 200 CSS px.
            assertEquals(300, select.height)
            val scroll = all(sheet).filterIsInstance<ScrollView>().single()
            fun top(view: View) = IntArray(2).also { view.getLocationOnScreen(it) }[1]
            val below = top(select) + select.height - top(scroll) - scroll.height
            assertTrue("the last speed starts below the fold", below > 0)
            scroll.scrollBy(0, below)
            assertTrue(top(select) >= top(scroll))
            assertTrue(top(select) + select.height <= top(scroll) + scroll.height)
        } finally {
            metrics.heightPixels = oldHeight
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h456dp-land-hdpi")
    fun speedHeightUsesTheFullViewportWhenConfigurationExcludesTheStatusBar() {
        // A fullscreen 720 px page has 480 CSS px even if Android reports a 456 dp configuration.
        val metrics = activity.resources.displayMetrics
        val oldHeight = metrics.heightPixels
        try {
            metrics.heightPixels = 720
            val sheet = open("on", "supported_features" to 1, "percentage_step" to 20, "percentage" to 60)
            val select = shown(sheet, FanSpeedSelect::class.java).single()
            sheet.measure(exact(1440), exact(720))
            sheet.layout(0, 0, 1440, 720)
            assertEquals(324, select.height)
        } finally {
            metrics.heightPixels = oldHeight
        }
    }

    private fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun sideInsetKeepsTheFullWindowHeightOnATallerDisplay() {
        val metrics = activity.resources.displayMetrics
        val oldHeight = metrics.heightPixels
        try {
            metrics.heightPixels = 900
            val sheet = open("on", "supported_features" to 1, "percentage_step" to 20, "percentage" to 60)
            // A 1440 × 720 split window, with 72 px reserved on the side only. Set the content
            // bounds before measuring the sheet so the old decor heuristic would choose 900.
            val decor = activity.window.decorView
            assertEquals(1440, decor.width)
            assertEquals(720, decor.height)
            val content = decor.findViewById<View>(android.R.id.content)
            content.layout(0, 0, 1368, 720)
            sheet.measure(exact(content.width), exact(content.height))
            sheet.layout(0, 0, content.width, content.height)
            assertEquals(1368, sheet.width)
            assertEquals(720, sheet.height)
            assertEquals(324, shown(sheet, FanSpeedSelect::class.java).single().height)
        } finally {
            metrics.heightPixels = oldHeight
        }
    }

    @Test
    @Config(qualifiers = "w1000dp-h720dp-land-mdpi")
    fun theFirstMeasureAlreadyUsesTheShorterOffer() {
        store.putLocal(EntityState(ID, "on", mapOf("supported_features" to 1, "percentage_step" to 20, "percentage" to 60)))
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(ID)
        val select = all(sheet).filterIsInstance<FanSpeedSelect>().single()
        assertEquals(320, select.layoutParams.height)
        sheet.measure(exact(600), exact(480))
        assertEquals(216, select.measuredHeight)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun numberedSpeedsShareWhatTheOffIconAndLabelLeaveOnShortScreens() {
        val sheet = open("on", "supported_features" to 63, "percentage_step" to 20, "percentage" to 60,
            "preset_modes" to listOf("auto", "smart"), "preset_mode" to "auto", "direction" to "forward", "oscillating" to true)
        val select = shown(sheet, FanSpeedSelect::class.java).single() as FanSpeedSelect
        val rows = select.options.values.toList()
        val off = select.options.getValue("off")
        val content = off.getChildAt(0) as ViewGroup
        val density = activity.resources.displayMetrics.density
        fun size(height: Int) {
            fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).toInt(), View.MeasureSpec.EXACTLY)
            select.measure(exact(130), exact(height))
            select.layout(0, 0, select.measuredWidth, select.measuredHeight)
            assertEquals(select.height - select.paddingBottom, off.bottom)
        }
        // 45vh at 480 px. The 20 px icon, 4 px gap, normal line and 2 px padding on both sides
        // need more than one sixth of the free height. The numbered rows share the rest.
        size(216)
        val label = content.getChildAt(1) as TextView
        assertTrue(label.height >= label.minHeight && label.height > 0)
        assertEquals((28 * density).toInt() + label.height, off.height)
        val gap = (4 * density).toInt()
        val share = (select.height - 7 * gap - off.height) / 5.0
        for (row in rows.dropLast(1)) assertEquals(share, row.height.toDouble(), 1.0)
        // At the 320 px cap even Off fits its equal share, including after a resize.
        size(320)
        val equal = (select.height - 7 * gap) / 6.0
        for (row in rows) assertEquals(equal, row.height.toDouble(), 1.0)
    }

    @Test
    fun aFanWithManySpeedsGetsHasSliderInItsStepsAndThePowerButton() {
        // percentage_step 10: 11 speeds, more than 6, so the slider; TURN_ON | TURN_OFF adds the power button.
        val sheet = open("on", "supported_features" to (1 or 16 or 32), "percentage_step" to 10, "percentage" to 50)
        val slider = shown(sheet, VerticalSliderPillView::class.java).single() as VerticalSliderPillView
        assertTrue(shown(sheet, FanSpeedSelect::class.java).isEmpty())
        // ha-state-control-fan-speed sets no `show-handle`: 50 % sits halfway down the whole height, though it's on.
        assertTrue("laid out", slider.height > 0)
        assertEquals(slider.height / 2f, slider.barTop(), 0.5f)
        slider.release(47f)
        assertEquals("""fan.set_percentage {"entity_id":"$ID","percentage":50}""", services.last())
        slider.release(44.4f)
        assertEquals("""fan.set_percentage {"entity_id":"$ID","percentage":40}""", services.last())
        val power = all(sheet).single { it.isShown && it.contentDescription == "Turn off" }
        power.performClick()
        assertEquals("""fan.turn_off {"entity_id":"$ID"}""", services.last())
        // `steppedValue` isn't rounded (`round-value` only rounds what's shown): a step of 100 / 7 (8 speeds, so the
        // slider) sends 3 steps, 42.85714285714286, as HA's doubles make it.
        val sevenths = open("on", "supported_features" to 1, "percentage_step" to 100.0 / 7, "percentage" to 0)
        val s7 = shown(sevenths, VerticalSliderPillView::class.java).single() as VerticalSliderPillView
        s7.release(47f)
        assertEquals("""fan.set_percentage {"entity_id":"$ID","percentage":42.85714285714286}""", services.last())
        // Without TURN_ON or TURN_OFF: no power button.
        val plain = open("on", "supported_features" to 1, "percentage" to 50)
        assertTrue(all(plain).none { it.isShown && it.contentDescription == "Turn off" })
        assertEquals(1, shown(plain, VerticalSliderPillView::class.java).size)
    }

    @Test
    fun aFanWithoutSpeedGetsHasSwitchWithTheFanIcons() {
        val sheet = open("on", "supported_features" to 0)
        val switch = shown(sheet, HaControlSwitchView::class.java).single()
        assertTrue(shown(sheet, VerticalSliderPillView::class.java).isEmpty())
        assertTrue(shown(sheet, FanSpeedSelect::class.java).isEmpty())
        switch.performClick()
        assertTrue(services.toString(), services.single().startsWith("fan.turn_off"))
    }

    @Test
    fun thePresetDirectionAndOscillationMenusSendWhatHaSends() {
        val sheet = open("on", "supported_features" to (2 or 4 or 8), "preset_modes" to listOf("auto", "sleep"),
            "preset_mode" to "auto", "direction" to "forward", "oscillating" to false)
        val menus = shown(sheet, HaControlSelectMenu::class.java).map { it as HaControlSelectMenu }
        assertEquals(3, menus.size)
        val (preset, direction, oscillating) = menus
        // A real pick: the menu opens HA's options, and choosing one sends it.
        direction.performClick()
        ShadowLooper.idleMainLooper()
        val popup = org.robolectric.Shadows.shadowOf(activity.application).latestPopupWindow
        val options = all(popup.contentView).filter { it is android.widget.LinearLayout && it.contentDescription != null }
        assertEquals("forward and reverse", 2, options.size)
        options[1].performClick()
        assertEquals(listOf("""fan.set_direction {"entity_id":"$ID","direction":"reverse"}"""), services)
        services.clear()
        preset.onPick!!.invoke("auto")
        direction.onPick!!.invoke("forward")
        oscillating.onPick!!.invoke("false")
        assertEquals("the values the fan has send nothing", emptyList<String>(), services)
        preset.onPick!!.invoke("sleep")
        direction.onPick!!.invoke("reverse")
        oscillating.onPick!!.invoke("true")
        assertEquals(listOf(
            """fan.set_preset_mode {"entity_id":"$ID","preset_mode":"sleep"}""",
            """fan.set_direction {"entity_id":"$ID","direction":"reverse"}""",
            """fan.oscillate {"entity_id":"$ID","oscillating":true}""",
        ), services)
        // `_presetMode`: the last pick until the next state, so the same preset picked again sends nothing...
        preset.onPick!!.invoke("sleep")
        assertEquals(3, services.size)
        // ...until a new state (still auto) sets it back.
        store.putLocal(EntityState(ID, "on", mapOf("friendly_name" to "Ceiling", "supported_features" to (2 or 4 or 8),
            "preset_modes" to listOf("auto", "sleep"), "preset_mode" to "auto", "direction" to "forward", "oscillating" to false)))
        ShadowLooper.idleMainLooper()
        preset.onPick!!.invoke("sleep")
        assertEquals("""fan.set_preset_mode {"entity_id":"$ID","preset_mode":"sleep"}""", services.last())
        assertEquals(4, services.size)
        // No `oscillating` attribute: `undefined === false` is false, so "Off" is sent.
        services.clear()
        val bare = open("on", "supported_features" to 2)
        (shown(bare, HaControlSelectMenu::class.java).single() as HaControlSelectMenu).onPick!!.invoke("false")
        assertEquals(listOf("""fan.oscillate {"entity_id":"$ID","oscillating":false}"""), services)
        // PRESET_MODE without `preset_modes`, and no DIRECTION or OSCILLATE: no menus.
        val none = open("on", "supported_features" to 8)
        assertTrue(shown(none, HaControlSelectMenu::class.java).isEmpty())
    }

    @Test
    fun anUnavailableFansSpeedsAndMenusTakeNoPick() {
        val sheet = open("unavailable", "supported_features" to (1 or 2), "percentage_step" to 25)
        val select = shown(sheet, FanSpeedSelect::class.java).single() as FanSpeedSelect
        // `.container[disabled]`: every option disabled, for TalkBack too.
        assertTrue(select.options.values.none { it.isEnabled })
        select.options.getValue("4").performClick()
        val menu = shown(sheet, HaControlSelectMenu::class.java).single()
        assertFalse(menu.isEnabled)
        assertEquals(emptyList<String>(), services)
        // Other speeds while still unavailable: the same select builds its options again, all disabled.
        store.putLocal(EntityState(ID, "unavailable", mapOf("friendly_name" to "Ceiling", "supported_features" to (1 or 2), "percentage_step" to 100)))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("on", "off"), select.options.keys.toList())
        assertTrue(select.options.values.none { it.isEnabled })
        // Back with other speeds (the options built again): enabled; unavailable again, disabled again.
        store.putLocal(EntityState(ID, "on", mapOf("friendly_name" to "Ceiling", "supported_features" to (1 or 2), "percentage_step" to 100, "percentage" to 100)))
        ShadowLooper.idleMainLooper()
        // (Coming back available builds the dialog again: the select is found again.)
        val back = shown(sheet, FanSpeedSelect::class.java).single() as FanSpeedSelect
        assertEquals(listOf("on", "off"), back.options.keys.toList())
        assertTrue(back.options.values.all { it.isEnabled })
        store.putLocal(EntityState(ID, "unavailable", mapOf("friendly_name" to "Ceiling", "supported_features" to (1 or 2), "percentage_step" to 100)))
        ShadowLooper.idleMainLooper()
        val gone = shown(sheet, FanSpeedSelect::class.java).single() as FanSpeedSelect
        assertTrue(gone.options.values.none { it.isEnabled })
        gone.options.getValue("on").performClick()
        assertEquals(emptyList<String>(), services)
    }

    @Test
    fun aScrollingSelectRowWithNoMenusShownLaysOut() {
        // The select container's one scrolling row (a phone's), every menu hidden: no row to lay out, nothing thrown.
        val flow = dev.glassworks.engine.vitro.cards.SelectFlow(ctx()).apply { wraps = false }
        flow.addView(View(activity).apply { visibility = View.GONE })
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        flow.measure(any, any)
        flow.layout(0, 0, flow.measuredWidth, flow.measuredHeight)
        assertEquals(0, flow.measuredHeight)
    }

    private companion object {
        const val ID = "fan.ceiling"
    }
}
