/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClimateHandle
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.HaIconToggleGroup
import dev.glassworks.engine.vitro.cards.MoreInfoClimateView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.SelectFlow
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The sheet's climate dialog as HA's `more-info-climate` draws it (#1906, frontend 20261125.1): the current values, the
 * temperature (or humidity) control, the toggle between them, and the menus HA's `render()` shows, in HA's words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoClimateTest {
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val services = ArrayList<String>()

    private fun report(state: EntityState) = store.applyStatesArray(org.json.JSONArray().put(state.toHassJson()))

    @After fun tearDown() {
        HaDisplay.reset()
        HaText.reset()
    }

    private val answers = mutableListOf<(Boolean) -> Unit>()
    private var autoAnswer = true

    private val config = JSONObject()
    private fun ctx() = testContext(
        activity, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        session = testSession(store, haConfig = { config }, accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, data, _ -> services += "$domain.$service $data" },
            callServiceThen = { domain, service, data, _, done ->
                services += "$domain.$service $data"
                if (autoAnswer) done(true) else answers += done
            }),
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun open(vararg attrs: Pair<String, Any?>, state: String = "cool"): MoreInfoSheet {
        report(EntityState(AC, state, mapOf("friendly_name" to "Living Room AC", "min_temp" to 16.0, "max_temp" to 30.0,
            "temperature" to 23.0, "current_temperature" to 25.5, "hvac_modes" to listOf("off", "cool", "heat_cool", "auto", "dry", "fan_only")) + attrs))
        val sheet = MoreInfoSheet(ctx()) {}
        activity.setContentView(sheet)
        sheet.show(AC)
        ShadowLooper.idleMainLooper()
        return sheet
    }

    private fun menus(sheet: MoreInfoSheet) = all(sheet).filterIsInstance<HaControlSelectMenu>().filter { it.isShown }

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }

    @Test @Config(qualifiers = "w412dp-h800dp-mdpi")
    fun theMaintainersAcHasItsModeAndFanMenus() {
        // supported_features 395: target temperature, range, fan mode, turn on and off.
        val sheet = open("supported_features" to 395, "fan_modes" to listOf("low", "medium", "high", "auto"), "fan_mode" to "auto")
        assertTrue(all(sheet).any { it is MoreInfoClimateView })
        val shown = menus(sheet)
        assertEquals(2, shown.size)
        // "Mode" whole (ui.card.climate.mode), then the fan mode's attribute name.
        assertEquals(listOf("Mode", "Cool"), texts(shown[0]))
        assertEquals(listOf("Fan mode", "auto"), texts(shown[1]))
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        assertEquals(ctx().px(320f), dial.width)
        assertEquals(dial.width, dial.height)
        for (menu in shown) {
            for (line in all(menu).filterIsInstance<TextView>()) assertEquals(0, line.layout.getEllipsisCount(0))
        }
    }

    @Test
    fun aMissingSetPointLeavesTheStateAsThePrimaryReadingWithoutARepeatedLabel() {
        val sheet = open("supported_features" to 1, "temperature" to null)
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        assertEquals("", dial.label)
        assertEquals("Cool", dial.contentDescription.toString())
    }

    @Test
    fun aTemperatureAttributeAloneDoesNotMakeTheDialEditable() {
        // ha-state-control-climate-temperature._supportsTargetTemperature requires the feature AND a value.
        val sheet = open("supported_features" to 8, "fan_modes" to listOf("low", "auto"), "fan_mode" to "low")
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        assertEquals("Cool", dial.contentDescription.toString())
        dial.nudge(1)
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        dial.onCommit(24.0)
        assertTrue(services.isEmpty())
        assertEquals(listOf("Fan mode", "low"), texts(menus(sheet).last()))
    }

    @Test
    fun aPendingTemperatureCommitRechecksAvailability() {
        val sheet = open("supported_features" to 1)
        checkCommit(sheet, "set_temperature", "temperature", 24.0) { onCommit(24.0) }
    }

    @Test
    fun aPendingRangeCommitRechecksAvailability() {
        val sheet = open("supported_features" to 2, "target_temp_low" to 19, "target_temp_high" to 25, state = "heat_cool")
        checkCommit(sheet, "set_temperature", "target_temp_low", 20.0) { onRangeCommit(ClimateHandle.LOW, 20.0, 25.0) }
    }

    @Test
    fun aPendingHumidityCommitRechecksAvailability() {
        val sheet = open("supported_features" to (1 or 4), "humidity" to 45, "current_humidity" to 52)
        all(sheet).filterIsInstance<HaIconToggleGroup<*>>().single().getChildAt(1).performClick()
        ShadowLooper.idleMainLooper()
        checkCommit(sheet, "set_humidity", "humidity", 50.0) { onCommit(50.0) }
    }

    /** `.current` is a flex row: the temperature starts it, on the right in Hebrew, and the mode group under it too. */
    @Test
    fun theReadingsAndModesStartOnTheRightInHebrew() {
        val previous = HaLocale.current
        try {
            for (language in listOf("en", "he")) {
                HaLocale.set(previous.copy(language = language), notify = false)
                val sheet = open("supported_features" to (1 or 4), "humidity" to 45, "current_humidity" to 52)
                fun x(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { sheet.offsetDescendantRectToMyCoords(v, it) }.centerX()
                val shown = all(sheet).filterIsInstance<TextView>().filter { it.isShown }
                val temperature = x(shown.first { "25.5" in it.text })
                val humidity = x(shown.first { "52" in it.text })
                assertEquals("$language: temperature at $temperature, humidity at $humidity", language == "he", temperature > humidity)
                val modes = all(sheet).filterIsInstance<HaIconToggleGroup<*>>().single()
                assertEquals(language, language == "he", modes.toggleLeft(0) > modes.toggleLeft(1))
            }
        } finally { HaLocale.set(previous, notify = false) }
    }

    private fun checkCommit(
        sheet: MoreInfoSheet, service: String, key: String, value: Double, finish: ThermostatDialView.() -> Unit,
    ) {
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        val available = store[AC]!!
        // Between the edit and its delayed commit HA can change only the state, keeping all
        // target attributes and capabilities. The already-bound dial must consult the store.
        store.putLocal(available.copy(state = "unavailable"))
        dial.finish()
        assertTrue(services.isEmpty())
        assertEquals("unavailable", store[AC]!!.state)
        store.putLocal(available)
        dial.finish()
        assertEquals("climate.$service", services.single().substringBefore(' '))
        val data = JSONObject(services.single().substringAfter(' '))
        assertEquals(AC, data.getString("entity_id"))
        assertEquals(value, data.getDouble(key), 0.0)
    }

    @Test
    fun aRangeOnlyClimateIgnoresAStraySingleTarget() {
        val sheet = open("supported_features" to 2, "target_temp_low" to 19, "target_temp_high" to 25, state = "heat_cool")
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        assertTrue(dial.isRange)
        dial.nudge(1)
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        val data = JSONObject(services.single().substringAfter(' '))
        assertEquals(19.5, data.getDouble("target_temp_low"), 0.0)
        assertEquals(25, data.getInt("target_temp_high"))
        assertFalse(data.has("temperature"))
    }

    @Test
    @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aLongSwingLabelKeepsTheLastLetterThatFitsBeforeTheEllipsis() {
        // more-info-climate-ac-modes on GeckoView at 1.5x: 140 CSS px, minus 20 for the icon, 10 gap and 20 padding.
        val ctx = ctx()
        val menu = HaControlSelectMenu(ctx, "mdi:arrow-oscillating", "Horizontal swing mode")
        menu.bind(listOf("off" to "Off"), "off", true)
        menu.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(140f), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(ctx.px(48f), View.MeasureSpec.EXACTLY))
        menu.layout(0, 0, menu.measuredWidth, menu.measuredHeight)
        val label = all(menu).filterIsInstance<TextView>().first()
        assertEquals(ctx.px(90f), label.width)
        val line = label.layout
        val shown = if (line.getEllipsisCount(0) > 0) label.text.take(line.getEllipsisStart(0)).toString() + "…" else line.text.toString()
        assertEquals("Horizontal swi…", shown)
        assertEquals("Horizontal swing mode", menu.contentDescription)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun rtlMenuCutsFromTheVisualLeftEvenInsideAnEnglishRun() {
        // ha-control-select-menu in GeckoView 20261125.1, 1.5x, dir=rtl on an English device.
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(language = "he"), notify = false)
            val c = ctx()
            val label = "מצב מאוורר אוטומטי"
            val menu = HaControlSelectMenu(c, "mdi:fan", label)
            val (title, value) = all(menu).filterIsInstance<TextView>()
            fun cut(view: TextView, expected: String) {
                val line = view.layout
                val shown = line.text.toString().replace("\u200f", "").replace("\u200e", "")
                assertEquals(expected, shown)
                val marker = line.text.indexOf('…')
                assertTrue("the dots belong at the left edge of $shown", line.isRtlCharAt(marker) &&
                    line.getPrimaryHorizontal(marker + 1) <= line.getLineLeft(0) + 1)
            }
            fun check(width: Float, mode: String, expected: String) {
                menu.bind(listOf("fan" to mode), "fan", true)
                menu.measure(View.MeasureSpec.makeMeasureSpec(c.px(width), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(c.px(48f), View.MeasureSpec.EXACTLY))
                menu.layout(0, 0, menu.measuredWidth, menu.measuredHeight)
                cut(value, expected)
                cut(title, if (width == 120f) "מצב מאוור…" else "מצב מאוורר או…")
                assertEquals(label, menu.contentDescription)
                assertEquals(mode, value.text.toString())
                assertEquals(c.px(10f), (title.parent as View).left)
            }
            // Both spaces fit, one between the runs and one before the digit in "Turbo 2".
            check(120f, "עוצמה Turbo 2 גבוהה", "עוצמה  2…")
            val line = value.layout
            assertFalse("the space before 2 stays to its left", line.isRtlCharAt(line.text.lastIndexOf(' ')))
            check(140f, "עוצמה Turbo 2 גבוהה", "עוצמה rbo 2…")
            check(120f, "Turbo 2 מהירות גבוהה", "Turbo 2 …")
            check(140f, "Turbo 2 מהירות גבוהה", "Turbo 2 מהי…")
            menu.bind(listOf("fan" to "Auto"), "fan", true)
            menu.measure(View.MeasureSpec.makeMeasureSpec(c.px(140f), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(c.px(48f), View.MeasureSpec.EXACTLY))
            menu.layout(0, 0, menu.measuredWidth, menu.measuredHeight)
            assertEquals("Auto", value.layout.text.toString())
            assertEquals(0f, value.layout.getLineLeft(0), 0.01f)
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theVisualRightClusterDecidesWhetherAnRtlMenuCanShowTheMarker() {
        // HA 20261125.1 in GeckoView, 66 CSS px control, 16 px left for each text run.
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(language = "he"), notify = false)
            val c = ctx()
            fun check(text: String, expectedTitle: String, expectedValue: String) {
                val menu = HaControlSelectMenu(c, "mdi:fan", text)
                menu.bind(listOf("fan" to text), "fan", true)
                menu.measure(View.MeasureSpec.makeMeasureSpec(c.px(66f), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(c.px(48f), View.MeasureSpec.EXACTLY))
                menu.layout(0, 0, menu.measuredWidth, menu.measuredHeight)
                val lines = all(menu).filterIsInstance<TextView>()
                val shown = lines.map { it.layout.text.toString().replace("\u200f", "").replace("\u200e", "") }
                assertEquals(listOf(expectedTitle, expectedValue), shown)
                for (line in lines) {
                    assertEquals(text, line.text.toString())
                    assertEquals(android.view.Gravity.RIGHT, line.gravity and android.view.Gravity.HORIZONTAL_GRAVITY_MASK)
                    assertEquals(android.text.Layout.DIR_RIGHT_TO_LEFT, line.layout.getParagraphDirection(0))
                }
            }
            // Only the i's fit beside the marker. Reversing the English letters leaves a
            // wide W at the right, so Gecko clips the whole line there without a marker.
            check("WWii מצב", "ii…", "i…")
            check("iiWW מצב", "iiWW מצב", "iiWW מצב")
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun aMenuWithoutAValueInheritsTheButtonSizeAndTracking() {
        // ha-control-select-menu .select-no-value .label inherits the anchor's 0.25px spacing.
        val menu = HaControlSelectMenu(ctx(), "mdi:fan", "Fan mode")
        val label = all(menu).filterIsInstance<TextView>().first()
        val modes = listOf("low" to "Low")
        menu.bind(modes, null, true)
        assertEquals(40f / 3f * ctx().dp, label.textSize, 0.01f)
        assertEquals(0.25f / (40f / 3f), label.letterSpacing, 0.0001f)
        menu.bind(modes, "low", true)
        assertEquals(12f * ctx().dp, label.textSize, 0.01f)
        assertEquals(0.4f / 12f, label.letterSpacing, 0.0001f)
    }

    @Test
    fun everyMenuShowsOnlyWithItsFeatureAndItsList() {
        // PRESET 16, FAN 8, SWING 32, SWING_HORIZONTAL 512; a list missing hides its menu.
        val sheet = open("supported_features" to (1 or 8 or 16 or 32 or 512), "preset_modes" to listOf("eco", "comfort"),
            "preset_mode" to "eco", "fan_modes" to listOf("low"), "swing_modes" to listOf("off", "vertical"), "swing_mode" to "off")
        // Without HA's translations, each attribute's own words (computeAttributeNameDisplay's fallback).
        assertEquals(listOf("Mode", "Preset mode", "Fan mode", "Swing mode"), menus(sheet).map { texts(it).first() })
    }

    @Test
    fun theWordsAreHas() {
        // The mode's options as formatEntityState names them (compareClimateHvacModes' order), the preset's as
        // formatEntityAttributeValue, the attribute names as formatEntityAttributeName, and the action as HA words it.
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.climate.entity_component._.state.cool", "Kühlen")
            .put("component.climate.entity_component._.state.heat_cool", "Heizen/Kühlen")
            .put("component.climate.entity_component._.state_attributes.preset_mode.name", "Voreinstellung")
            .put("component.climate.entity_component._.state_attributes.preset_mode.state.eco", "Öko")
            .put("component.climate.entity_component._.state_attributes.hvac_action.state.cooling", "Kühlt")), true, listOf("climate"))
        HaText.install("en", mapOf("ui.card.climate.mode" to "Modus"))
        val sheet = open("supported_features" to (1 or 16), "preset_modes" to listOf("eco"), "preset_mode" to "eco", "hvac_action" to "cooling")
        val shown = menus(sheet)
        assertEquals(listOf("Modus", "Kühlen"), texts(shown[0]))
        assertEquals(listOf("Voreinstellung", "Öko"), texts(shown[1]))
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().first { it.isShown }
        assertEquals("Kühlt", dial.label)
        // TalkBack reads the dial's description: HA's words there too (HeyDeer on #1917).
        assertTrue("${dial.contentDescription}", dial.contentDescription.toString().contains("Kühlt"))
    }

    @Test
    fun aPickSetsTheModeOnceAndNotTheOneAlreadySet() {
        val sheet = open("supported_features" to (1 or 8), "fan_modes" to listOf("low", "high"), "fan_mode" to "low")
        val (mode, fan) = menus(sheet)
        mode.onPick!!.invoke("cool")
        fan.onPick!!.invoke("low")
        assertEquals(emptyList<String>(), services)
        mode.onPick!!.invoke("heat_cool")
        fan.onPick!!.invoke("high")
        assertEquals(listOf(
            """climate.set_hvac_mode {"entity_id":"$AC","hvac_mode":"heat_cool"}""",
            """climate.set_fan_mode {"entity_id":"$AC","fan_mode":"high"}""",
        ), services)
    }

    @Test fun zeroHumidityUsesTheEntityStateButStillHasAnEditableTarget() {
        val sheet = open("supported_features" to 5, "min_humidity" to 0, "max_humidity" to 100, "humidity" to 0)
        all(sheet).filterIsInstance<HaIconToggleGroup<*>>().single().getChildAt(1).performClick()
        ShadowLooper.idleMainLooper()
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        assertEquals("Cool", dial.label)
        dial.onCommit(5.0)
        assertEquals(listOf("""climate.set_humidity {"entity_id":"$AC","humidity":5}"""), services)
    }

    @Test
    fun targetHumidityAddsTheToggleAndItsDial() {
        val sheet = open("supported_features" to (1 or 4), "humidity" to 45, "current_humidity" to 52)
        @Suppress("UNCHECKED_CAST")
        val toggle = all(sheet).filterIsInstance<HaIconToggleGroup<*>>().single() as HaIconToggleGroup<Any>
        assertTrue(toggle.isShown)
        val dials = all(sheet).filterIsInstance<ThermostatDialView>()
        assertTrue(dials[0].isShown)
        assertFalse(dials[1].isShown)
        // Both current values, each under its attribute's name.
        assertTrue(texts(sheet).containsAll(listOf("Current temperature", "Current humidity")))
        toggle.getChildAt(1).performClick()
        ShadowLooper.idleMainLooper()
        assertFalse(dials[0].isShown)
        assertTrue(dials[1].isShown)
        dials[1].onCommit(50.0)
        assertEquals(listOf("""climate.set_humidity {"entity_id":"$AC","humidity":50}"""), services.takeLast(1))
    }

    @Test
    fun withoutTargetHumidityThereIsNoToggle() {
        val sheet = open("supported_features" to 1)
        assertFalse(all(sheet).filterIsInstance<HaIconToggleGroup<*>>().single().isShown)
    }

    private companion object {
        const val AC = "climate.living_room_ac"
    }

    @Test
    fun severalMenusWrapAsHasContainerDoes() {
        // `.controls-scroll` where it wraps: 12 px apart, centred, 140 px each from four menus, at most 450 px wide
        // (three to a row), 300 with exactly four (two to a row).
        val ctx = ctx()
        fun flow(n: Int) = SelectFlow(ctx).apply {
            repeat(n) { addView(View(activity), android.view.ViewGroup.LayoutParams(ctx.px(100f), ctx.px(48f))) }
            measure(View.MeasureSpec.makeMeasureSpec(ctx.px(600f), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            layout(0, 0, measuredWidth, measuredHeight)
        }
        val five = flow(5)
        val tops = (0 until 5).map { five.getChildAt(it).top }
        assertEquals(listOf(0, 0, 0, ctx.px(60f), ctx.px(60f)), tops)
        assertEquals(ctx.px(140f), five.getChildAt(0).width)
        assertEquals(ctx.px(152f), five.getChildAt(1).left - five.getChildAt(0).left)
        // Centred: the first row (3 × 140 + 2 × 12) in 600.
        assertEquals((ctx.px(600f) - (3 * ctx.px(140f) + 2 * ctx.px(12f))) / 2, five.getChildAt(0).left)
        assertEquals(listOf(0, 0, ctx.px(60f), ctx.px(60f)), (0 until 4).map { flow(4).getChildAt(it).top })
        // A menu that's gone takes no place.
        val gone = flow(5).apply {
            getChildAt(1).visibility = View.GONE
            measure(View.MeasureSpec.makeMeasureSpec(ctx.px(600f), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            layout(0, 0, measuredWidth, measuredHeight)
        }
        assertEquals(listOf(0, 0), listOf(gone.getChildAt(0).top, gone.getChildAt(2).top))
        assertEquals(ctx.px(60f), gone.getChildAt(4).top)
    }

    @Test
    fun aMenuShowsItsValuesIconOrNoneAndTheSlotsWithoutAValue() {
        // renderIcon: the value's attribute icon (none here: no icon translations), the slot's icon without a value.
        val sheet = open("supported_features" to (1 or 8 or 16), "fan_modes" to listOf("low"), "fan_mode" to "low", "preset_modes" to listOf("eco"))
        val (_, preset, fan) = menus(sheet)
        val presetIcon = all(preset).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
        val fanIcon = all(fan).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
        assertEquals(View.VISIBLE, presetIcon.visibility)
        assertEquals(View.INVISIBLE, fanIcon.visibility)
    }

    @Test
    fun aPickShowsUntilTheStateAnswersOrTwoSecondsPass() {
        // `_callServiceHelper` (Codacy on #1917): the menu shows the pick at once; 2 s later, with no new state, HA
        // resets its stateObj and the menu shows the state again; a new state shows as it is.
        val sheet = open("supported_features" to (1 or 8), "fan_modes" to listOf("low", "high"), "fan_mode" to "low")
        val fan = menus(sheet)[1]
        fan.onPick!!.invoke("high")
        assertEquals(listOf("Fan mode", "high"), texts(fan))
        ShadowLooper.idleMainLooper(1_999, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf("Fan mode", "high"), texts(fan))
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf("Fan mode", "low"), texts(fan))
        // Picked, then HA's new state: the state's value, whatever was picked.
        fan.onPick!!.invoke("high")
        val now = store[AC]!!
        report(now.copy(attributes = now.attributes + ("current_temperature" to 25.0)))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Fan mode", "low"), texts(fan))
    }

    @Test fun theSecondPickCanUndoTheFirstBeforeAReport() {
        val menu = menus(open("supported_features" to 1)).single()
        for (value in listOf("auto", "auto", "cool")) menu.onPick!!(value)
        assertEquals(listOf("auto", "cool"), services.map { JSONObject(it.substringAfter(' ')).getString("hvac_mode") })
    }

    @Test fun anEarlierFailureOrTimerCannotClearTheSameChoiceMadeAgain() {
        autoAnswer = false
        val sheet = open("supported_features" to 9, "fan_modes" to listOf("low", "high"), "fan_mode" to "low")
        val (mode, fan) = menus(sheet)
        mode.onPick!!("auto")
        fan.onPick!!("high")
        mode.onPick!!("dry")
        mode.onPick!!("auto")
        answers[0](false)
        answers[1](true)
        ShadowLooper.idleMainLooper(2001, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("Auto", texts(mode).last())
        assertEquals("low", texts(fan).last())
        answers.last()(false)
        ShadowLooper.idleMainLooper()
        assertEquals("Cool", texts(mode).last())
    }

    @Test fun aRemovedClimateCannotKeepItsDialOrAnUnsentStep() {
        val sheet = open("supported_features" to 1)
        val view = all(sheet).filterIsInstance<MoreInfoClimateView>().single()
        val dial = all(view).filterIsInstance<ThermostatDialView>().single { it.isShown }
        dial.nudge(1)
        view.bind(null)
        assertFalse(view.isShown)
        view.bind(store[AC])
        assertTrue(view.isShown)
        ShadowLooper.idleMainLooper(1001, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(services.isEmpty())
    }

    @Test fun aLateChangeOfLimitsCannotWriteAnOutOfRangeTarget() {
        val sheet = open("supported_features" to 1)
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        val s = store[AC]!!
        store.putLocal(s.copy(attributes = s.attributes + ("max_temp" to 24)))
        dial.onCommit(26.0)
        assertTrue(services.isEmpty())
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun theDialFitsAPhoneAndBothLinesFitTheirMenuAtLargeSizes() {
        val s = EntityState(AC, "cool", mapOf("temperature" to 23, "supported_features" to 1, "hvac_modes" to listOf("cool", "auto")))
        for (scale in listOf(1f, 1.5f, 2f)) {
            val ctx = testContext(activity, theme = testTheme().copy(fontScale = scale))
            val view = MoreInfoClimateView(ctx, AC)
            view.bind(s)
            for (phone in listOf(320, 360, 412)) {
                val width = ctx.px(phone - 48f)
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                view.layout(0, 0, width, view.measuredHeight)
                val dial = all(view).filterIsInstance<ThermostatDialView>().single { it.visibility == View.VISIBLE && (it.parent as View).visibility == View.VISIBLE }
                assertEquals(minOf(ctx.px(320f), width), dial.width)
                assertEquals(dial.width, dial.height)
                val menu = all(view).filterIsInstance<HaControlSelectMenu>().first()
                val labels = all(menu).filterIsInstance<TextView>()
                if (scale == 1f) assertEquals(ctx.px(48f), menu.height) else assertTrue(menu.height > ctx.px(48f))
                assertTrue("menu at $scale: ${menu.height}, lines ${labels.map { it.height }}", menu.height - menu.paddingTop - menu.paddingBottom >= labels.sumOf { it.height })
            }
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w720dp-h1280dp-240dpi")
    @Test fun anRtlMenuWithModifierGlyphsStays48DpAtDefaultTextScale() {
        val before = HaLocale.current
        HaLocale.set(before.copy(language = "he"), notify = false)
        try {
            val ctx = testContext(activity, theme = testTheme())
            val menu = HaControlSelectMenu(ctx, "mdi:fan", "מוגדר מראש")
            menu.minimumHeight = ctx.px(48f)
            menu.bind(listOf("eco" to "ˈEco", "auto" to "ˆAuto"), "eco", enabled = true)
            menu.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(160f), View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            assertEquals(ctx.px(48f), menu.measuredHeight)
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    @Test fun aReplacedTimerCannotResetANewerPickAndReleaseEndsTheWait() {
        val sheet = open("supported_features" to 1)
        val mode = menus(sheet).single()
        mode.onPick!!("auto")
        ShadowLooper.idleMainLooper(1000, java.util.concurrent.TimeUnit.MILLISECONDS)
        mode.onPick!!("dry")
        mode.onPick!!("auto")
        ShadowLooper.idleMainLooper(1001, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("Auto", texts(mode).last())
        val column = all(sheet).filterIsInstance<MoreInfoClimateView>().single()
        column.release()
        ShadowLooper.idleMainLooper(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("Auto", texts(mode).last())
        mode.onPick!!("cool")
        assertEquals(3, services.size)
    }

    @Test fun anInterveningReportInvalidatesOtherPicksEvenBeforeThePostedBind() {
        val sheet = open("supported_features" to 9, "fan_modes" to listOf("low", "high"), "fan_mode" to "low")
        val (mode, fan) = menus(sheet)
        mode.onPick!!("auto")
        report(store[AC]!!.copy(state = "dry"))
        fan.onPick!!("high")
        assertEquals("Dry", texts(mode).last())
    }

    @Test fun aSecondKeyCanUndoTheFirstBeforeThePostedBind() {
        val sheet = open("supported_features" to 1)
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        keys(dial)
        assertEquals(listOf(23.5, 23.0), services.map { JSONObject(it.substringAfter(' ')).getDouble("temperature") })
    }

    private fun keys(dial: ThermostatDialView) {
        for (key in listOf(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent.KEYCODE_DPAD_LEFT)) {
            dial.onKeyDown(key, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, key))
            dial.onKeyUp(key, android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, key))
        }
    }

    @Test fun rangeUndoBeforeThePostedBindMovesBothEndsBack() {
        val sheet = open("supported_features" to 2, "target_temp_low" to 20, "target_temp_high" to 24, state = "heat_cool")
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        keys(dial)
        assertEquals(listOf(20.5, 20.0), services.map { JSONObject(it.substringAfter(' ')).getDouble("target_temp_low") })
    }

    @Test fun aRangeCommitOutsideTheNewLimitsIsDropped() {
        val sheet = open("supported_features" to 2, "target_temp_low" to 20, "target_temp_high" to 24, state = "heat_cool")
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        val s = store[AC]!!
        store.putLocal(s.copy(attributes = s.attributes + ("max_temp" to 24)))
        dial.onRangeCommit(ClimateHandle.HIGH, 20.0, 26.0)
        dial.onRangeCommit(null, 15.0, 23.0)
        store.putLocal(s.copy(attributes = s.attributes + ("min_temp" to 30)))
        dial.onRangeCommit(ClimateHandle.LOW, 30.0, 30.0)
        assertTrue(services.isEmpty())
    }

    @Test fun aKeyCanUndoHumidityAndNoCommitFitsBrokenLimits() {
        val sheet = open("supported_features" to 5, "humidity" to 45)
        val dials = all(sheet).filterIsInstance<ThermostatDialView>()
        val s = store[AC]!!
        store.putLocal(s.copy(attributes = s.attributes + mapOf("min_temp" to 30, "min_humidity" to 45, "max_humidity" to 45)))
        dials.first().onCommit(30.0)
        dials.last().onCommit(45.0)
        store.putLocal(s.copy(attributes = s.attributes + ("max_humidity" to 46)))
        dials.last().onCommit(47.0)
        assertTrue(services.isEmpty())
        store.putLocal(s)
        all(sheet).filterIsInstance<HaIconToggleGroup<*>>().single().getChildAt(1).performClick()
        keys(dials.last())
        assertEquals(listOf(46, 45), services.map { JSONObject(it.substringAfter(' ')).getInt("humidity") })
    }

    @Test fun aPopupCannotOfferARemovedFeatureOrOption() {
        val sheet = open("supported_features" to 9, "fan_modes" to listOf("low", "high"), "fan_mode" to "low")
        val (mode, fan) = menus(sheet)
        val s = store[AC]!!
        store.putLocal(s.copy(attributes = s.attributes + mapOf("supported_features" to 1, "hvac_modes" to listOf("cool"))))
        fan.onPick!!("high")
        mode.onPick!!("auto")
        store.putLocal(s.copy(attributes = s.attributes + ("fan_modes" to listOf("low"))))
        fan.onPick!!("high")
        assertTrue(services.isEmpty())
    }

    @Test fun removalDismissesAnOpenMenu() {
        val sheet = open("supported_features" to 1)
        menus(sheet).single().performClick()
        val popup = activity.shownDropdown()
        all(sheet).filterIsInstance<MoreInfoClimateView>().single().bind(null)
        assertFalse(popup.isShowing)
    }

    @Test fun aDetachedColumnForgetsItsMenuTimerEvenWithoutRelease() {
        val sheet = open("supported_features" to 1)
        val column = all(sheet).filterIsInstance<MoreInfoClimateView>().single()
        menus(sheet).single().onPick!!("auto")
        val parent = column.parent as ViewGroup
        parent.removeView(column)
        parent.addView(column)
        column.bind(store[AC])
        assertTrue("Cool" in texts(column))
    }

    @Test fun anArrivingUnitChangesTheDialAndDropsTheOldUnitsPress() {
        val sheet = open("supported_features" to 1)
        val column = all(sheet).filterIsInstance<MoreInfoClimateView>().single()
        val dial = all(column).filterIsInstance<ThermostatDialView>().single { it.isShown }
        dial.nudge(1)
        config.put("unit_system", JSONObject().put("temperature", "°F"))
        column.bind(store[AC])
        assertTrue("°F" in dial.contentDescription)
        ShadowLooper.idleMainLooper(1001, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(services.isEmpty())
        dial.nudge(1)
        ShadowLooper.idleMainLooper(1001, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(24.0, JSONObject(services.single().substringAfter(' ')).getDouble("temperature"), 0.0)
    }

    @Test fun validButNarrowerLimitsDropAQueuedPress() {
        val sheet = open("supported_features" to 1)
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        dial.nudge(1)
        val s = store[AC]!!
        store.putLocal(s.copy(attributes = s.attributes + ("max_temp" to 23)))
        ShadowLooper.idleMainLooper(1001, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(services.isEmpty())
    }

    @Test fun aCommitBeforeTheNewUnitsBindDoesNotSendTheOldNumber() {
        val sheet = open("supported_features" to 1)
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        config.put("unit_system", JSONObject().put("temperature", "°F"))
        dial.onCommit(22.5)
        assertTrue(services.isEmpty())
        assertTrue("°F" in dial.contentDescription)
    }

    @Test fun aDialRefreshSeesTheNewStateForMenusToo() {
        val sheet = open("supported_features" to 1)
        val mode = menus(sheet).single()
        mode.onPick!!("auto")
        report(store[AC]!!.copy(state = "dry"))
        all(sheet).filterIsInstance<ThermostatDialView>().first().refresh()
        assertEquals("Dry", texts(mode).last())
    }

    @Test fun reconnectThroughClientRunsCallbackBeforeEqualAndNarrowedSnapshots() {
        val server = FakeHaServer()
        fun climateJson(temp: Double = 22.0, maxTemp: Double = 30.0) = JSONObject().put(
            AC,
            JSONObject().put("s", "cool").put(
                "a",
                JSONObject().put("friendly_name", "Living Room AC").put("min_temp", 16.0).put("max_temp", maxTemp)
                    .put("temperature", temp).put("current_temperature", 25.5).put("supported_features", 1)
                    .put("hvac_modes", org.json.JSONArray(listOf("off", "cool", "heat_cool", "auto", "dry", "fan_only"))),
            ),
        )
        server.initialEntities = climateJson()
        val liveStore = EntityStore()
        val connected = java.util.concurrent.atomic.AtomicInteger(0)
        var sheet: MoreInfoSheet? = null
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = liveStore,
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onConnected(haVersion: String) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post { sheet?.reconnected() }
                    connected.incrementAndGet()
                }
            },
        )
        val accepted = java.util.concurrent.atomic.AtomicInteger(0)
        val refused = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            client.start(null)
            server.awaitReconnect("initial connect") { connected.get() == 1 }
            client.followEntities(setOf(AC))
            server.awaitReconnect("initial entity") { liveStore[AC] != null }
            val session = testSession(
                liveStore,
                haConfig = { server.haConfig },
                accessToken = { FakeHaServer.TOKEN },
                callService = { d, s, data, target -> client.callService(d, s, data, target) },
                callServiceThen = { d, s, data, target, done ->
                    client.callService(d, s, data, target) { ok ->
                        if (ok) accepted.incrementAndGet() else refused.incrementAndGet()
                        done(ok)
                    }
                },
            )
            val cardContext = testContext(activity, theme = ThemeResolver.resolve(ThemeCatalog(), true), session = session)
            sheet = MoreInfoSheet(cardContext) {}
            activity.setContentView(sheet)
            sheet.show(AC)
            ShadowLooper.idleMainLooper()
            val mode = menus(sheet).single()
            val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }

            fun reconnectBeforeSnapshot(nextCount: Int) {
                server.holdEntitySnapshot = true
                server.dropConnection()
                server.awaitReconnect("reconnect #$nextCount", tick = { ShadowLooper.idleMainLooper() }) {
                    connected.get() >= nextCount && server.sockets.size >= nextCount && server.lastId("subscribe_entities") != null
                }
                ShadowLooper.idleMainLooper()
            }

            fun pushSnapshotAndWait(payload: JSONObject) {
                val snapDone = java.util.concurrent.atomic.AtomicBoolean(false)
                val off = liveStore.subscribeSnapshot { snapDone.set(true) }
                try {
                    val vBefore = liveStore.deliveredVersion(AC)
                    server.pushEvent(server.lastId("subscribe_entities")!!, JSONObject().put("a", payload))
                    server.awaitReconnect("snapshot finished") { snapDone.get() && liveStore.deliveredVersion(AC) > vBefore }
                } finally {
                    off()
                }
            }

            fun dropAndWaitSnapshot(label: String, ready: () -> Boolean) {
                val snapDone = java.util.concurrent.atomic.AtomicBoolean(false)
                val off = liveStore.subscribeSnapshot { snapDone.set(true) }
                try {
                    server.dropConnection()
                    server.awaitReconnect(label, tick = { ShadowLooper.idleMainLooper() }) { snapDone.get() && ready() }
                    ShadowLooper.idleMainLooper()
                } finally {
                    off()
                }
            }

            fun pickAutoAndAccept() {
                val n = accepted.get()
                mode.onPick!!("auto")
                assertEquals("Auto", texts(mode).last())
                server.awaitReconnect("auto accepted", tick = { ShadowLooper.idleMainLooper() }) { accepted.get() > n }
                ShadowLooper.idleMainLooper()
                assertEquals("Auto", texts(mode).last())
            }

            // 1. Reconnect callback runs before an equal snapshot; tapping undo while old pick still shows restores Cool immediately.
            pickAutoAndAccept()
            reconnectBeforeSnapshot(2)
            assertEquals("Auto", texts(mode).last())
            val updates1 = liveStore.updatesReceived.get()
            pushSnapshotAndWait(server.initialEntities)
            assertEquals("equal snapshot must not dispatch to ordinary cards", updates1, liveStore.updatesReceived.get())
            // Before the posted bind runs, tapping Cool must never swallow the tap and leave Auto stuck.
            mode.onPick!!("cool")
            assertEquals("Cool", texts(mode).last())
            ShadowLooper.idleMainLooper()

            // 2. Equal snapshot clears a pending pick on its own once posted, still with zero ordinary card dispatches.
            pickAutoAndAccept()
            reconnectBeforeSnapshot(3)
            val updates2 = liveStore.updatesReceived.get()
            pushSnapshotAndWait(server.initialEntities)
            ShadowLooper.idleMainLooper()
            assertEquals("equal snapshot must not dispatch to ordinary cards", updates2, liveStore.updatesReceived.get())
            assertEquals("Cool", texts(mode).last())

            // 3. Mode -> reconnect (before snapshot) -> undo: undo is sent and wins.
            pickAutoAndAccept()
            reconnectBeforeSnapshot(4)
            val beforeUndo = server.commands("call_service").size
            val beforeUndoAccepted = accepted.get()
            mode.onPick!!("cool")
            server.awaitReconnect("undo sent and accepted", tick = { ShadowLooper.idleMainLooper() }) {
                accepted.get() > beforeUndoAccepted && server.commands("call_service").drop(beforeUndo).any {
                    it.optString("service") == "set_hvac_mode" && it.optJSONObject("service_data")?.optString("hvac_mode") == "cool"
                }
            }
            pushSnapshotAndWait(server.initialEntities)
            ShadowLooper.idleMainLooper()

            // 4. Step -> reconnect within 1 s -> sent once.
            server.holdEntitySnapshot = false
            val beforeStep = server.commands("call_service").size
            val beforeStepAccepted = accepted.get()
            dial.nudge(1)
            ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS)
            server.dropConnection()
            server.awaitReconnect("reconnect #5", tick = { ShadowLooper.idleMainLooper() }) {
                connected.get() >= 5 && server.sockets.size >= 5 && server.lastId("subscribe_entities") != null
            }
            ShadowLooper.idleMainLooper(600, java.util.concurrent.TimeUnit.MILLISECONDS)
            server.awaitReconnect("step sent and accepted", tick = { ShadowLooper.idleMainLooper() }) {
                accepted.get() > beforeStepAccepted && server.commands("call_service").drop(beforeStep).any {
                    it.optString("service") == "set_temperature" && it.optJSONObject("service_data")?.optDouble("temperature") == 22.5
                }
            }
            ShadowLooper.idleMainLooper(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals(1, server.commands("call_service").drop(beforeStep).count { it.optString("service") == "set_temperature" })
            // Restore clean 22.0 state from HA.
            val vRestore = liveStore.deliveredVersion(AC)
            server.pushEvent(server.lastId("subscribe_entities")!!, JSONObject().put("c", JSONObject().put(AC, JSONObject().put("+", JSONObject().put("a", JSONObject().put("temperature", 22.0))))))
            server.awaitReconnect("back to 22", tick = { ShadowLooper.idleMainLooper() }) {
                liveStore.deliveredVersion(AC) > vRestore &&
                    (liveStore[AC]?.attributes?.get("temperature") as? Number)?.toDouble() == 22.0 &&
                    "22.0" in dial.contentDescription.toString()
            }

            // 5. Step -> reconnect with narrowed limits arriving before the timer -> visibly dropped and not sent.
            val beforeNarrow = server.commands("call_service").size
            repeat(3) { dial.nudge(1) }
            assertTrue("23.5" in dial.contentDescription.toString())
            server.initialEntities = climateJson(temp = 22.0, maxTemp = 23.0)
            dropAndWaitSnapshot("narrowed snapshot") { (liveStore[AC]?.attributes?.get("max_temp") as? Number)?.toDouble() == 23.0 }
            assertTrue("expected 22.0, got ${dial.contentDescription}", "22.0" in dial.contentDescription.toString())
            ShadowLooper.idleMainLooper(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals(0, server.commands("call_service").drop(beforeNarrow).count { it.optString("service") == "set_temperature" })

            // 6. Step sent across reconnect before narrowed server limits arrive: 23.5 is sent, server refuses it, dial reverts to 22.0.
            server.initialEntities = climateJson(temp = 22.0, maxTemp = 30.0)
            dropAndWaitSnapshot("wide snapshot") { (liveStore[AC]?.attributes?.get("max_temp") as? Number)?.toDouble() == 30.0 }
            repeat(3) { dial.nudge(1) }
            assertTrue("23.5" in dial.contentDescription.toString())
            server.initialEntities = climateJson(temp = 22.0, maxTemp = 23.0)
            server.callServiceError = JSONObject().put("code", "service_validation_error").put("message", "Temperature out of range")
            reconnectBeforeSnapshot(8)
            val beforeRefusedCmd = server.commands("call_service").size
            val beforeRefusedCount = refused.get()
            ShadowLooper.idleMainLooper(1000, java.util.concurrent.TimeUnit.MILLISECONDS)
            server.awaitReconnect("23.5 sent and refused", tick = { ShadowLooper.idleMainLooper() }) {
                refused.get() > beforeRefusedCount && server.commands("call_service").drop(beforeRefusedCmd).any {
                    it.optString("service") == "set_temperature" && it.optJSONObject("service_data")?.optDouble("temperature") == 23.5
                }
            }
            ShadowLooper.idleMainLooper()
            assertEquals(22.0, (liveStore[AC]?.attributes?.get("temperature") as? Number)?.toDouble())
            assertTrue("expected 22.0 after refusal, got ${dial.contentDescription}", "22.0" in dial.contentDescription.toString())
            server.callServiceError = null
            pushSnapshotAndWait(server.initialEntities)
            ShadowLooper.idleMainLooper()

            // 7. A late posted removal callback after re-add + new pick reads live store state and keeps the newer pick.
            val dispatched = java.util.concurrent.atomic.AtomicInteger(0)
            val lastDispatched = java.util.concurrent.atomic.AtomicReference<EntityState?>()
            val offStep7 = liveStore.subscribe(AC) { st ->
                lastDispatched.set(st)
                dispatched.incrementAndGet()
            }
            try {
                val beforeRemove = liveStore.deliveredVersion(AC)
                val nRemove = dispatched.get()
                server.pushEvent(server.lastId("subscribe_entities")!!, JSONObject().put("r", org.json.JSONArray().put(AC)))
                server.awaitReconnect("removed") {
                    dispatched.get() > nRemove && lastDispatched.get() == null && liveStore.deliveredVersion(AC) != beforeRemove
                }
                val nReAdd = dispatched.get()
                server.pushEvent(server.lastId("subscribe_entities")!!, JSONObject().put("a", climateJson(temp = 22.0, maxTemp = 30.0)))
                server.awaitReconnect("re-added") { dispatched.get() > nReAdd && lastDispatched.get() != null }
            } finally {
                offStep7()
            }
            mode.onPick!!("auto")
            assertEquals("Auto", texts(mode).last())
            ShadowLooper.idleMainLooper()
            assertEquals("late removal callback must not wipe newer pick", "Auto", texts(mode).last())
        } finally {
            client.close()
            server.shutdown()
        }
    }

    @Test fun aQuickOffThenCoolBeforeTheMainThreadRunsStillCancelsAPendingStep() {
        val sheet = open("supported_features" to 1, "temperature" to 23.0, state = "cool")
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        val base = store[AC]!!
        dial.nudge(1)
        assertTrue("23.5" in dial.contentDescription.toString())
        // Both off and cool arrive in the store before the main looper drains either posted callback.
        report(base.copy(state = "off"))
        report(base.copy(state = "cool"))
        ShadowLooper.idleMainLooper()
        assertTrue("expected 23.0 after off->cool canceled pending step, got ${dial.contentDescription}", "23.0" in dial.contentDescription.toString())
        ShadowLooper.idleMainLooper(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue("off->cool must cancel the earlier pending step, sent $services", services.isEmpty())
    }

    @Test fun aThermostatCardOptimisticWriteDoesNotClearTheDialogsInFlightMenuPick() {
        autoAnswer = false
        report(EntityState(AC, "cool", mapOf("friendly_name" to "Living Room AC", "min_temp" to 16.0, "max_temp" to 30.0,
            "temperature" to 23.0, "current_temperature" to 25.5, "supported_features" to 1,
            "hvac_modes" to listOf("off", "cool", "heat_cool", "auto", "dry", "fan_only"))))
        val cardCtx = ctx()
        val card = ThermostatCardView(cardCtx, CardConfig("thermostat", JSONObject().put("type", "thermostat").put("entity", AC)))
        val sheet = MoreInfoSheet(cardCtx) {}
        activity.setContentView(android.widget.FrameLayout(activity).apply {
            addView(card)
            addView(sheet)
        })
        sheet.show(AC)
        ShadowLooper.idleMainLooper()
        val cardDial = all(card).filterIsInstance<ThermostatDialView>().single()
        val mode = menus(sheet).single()
        // Press + on the card, open/use the dialog to pick Auto, then let the card's 1 s optimistic write fire.
        cardDial.nudge(1)
        mode.onPick!!("auto")
        assertEquals("Auto", texts(mode).last())
        ShadowLooper.idleMainLooper(1000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("card optimistic copy must not clear dialog pick", "Auto", texts(mode).last())
        // Refusing the card's write reverts to HA's state; dialog pick still stands and undo sends Cool.
        answers.last()(false)
        ShadowLooper.idleMainLooper()
        assertEquals("Auto", texts(mode).last())
        mode.onPick!!("cool")
        assertEquals(
            listOf("auto", "cool"),
            services.filter { it.startsWith("climate.set_hvac_mode ") }.map { JSONObject(it.substringAfter(' ')).getString("hvac_mode") },
        )
    }

    @Test fun fiftyRefusedCommitsDoNotGrowDialogState() {
        autoAnswer = false
        val sheet = open("supported_features" to 1)
        val column = all(sheet).filterIsInstance<MoreInfoClimateView>().single()
        val mode = menus(sheet).single()
        val dial = all(column).filterIsInstance<ThermostatDialView>().single { it.isShown }
        mode.onPick!!("auto")
        repeat(50) {
            dial.onCommit(24.0)
            answers.last()(false)
            ShadowLooper.idleMainLooper()
        }
        assertTrue("23.0" in dial.contentDescription.toString())
        assertEquals("Auto", texts(mode).last())
        val base = column.javaClass.superclass!!
        for (f in base.declaredFields) {
            f.isAccessible = true
            val v = f.get(column)
            if (v is Collection<*>) assertTrue("${f.name} grew to ${v.size}", v.size <= 2)
            if (v is Map<*, *>) assertTrue("${f.name} grew to ${v.size}", v.size <= 2)
        }
    }

    @Test fun aCommitAfterEntityRemovalClosesMenusAndHidesTheColumn() {
        val sheet = open("supported_features" to 1)
        val column = all(sheet).filterIsInstance<MoreInfoClimateView>().single()
        val dial = all(column).filterIsInstance<ThermostatDialView>().single { it.isShown }
        menus(sheet).single().performClick()
        val popup = activity.shownDropdown()
        assertTrue(popup.isShowing)
        store.clear()
        dial.onCommit(24.0)
        assertTrue(services.isEmpty())
        assertFalse(column.isShown)
        assertFalse(popup.isShowing)
    }

    @Test fun offDropsWaitingStepsWhileOtherPicksSendStepsFirstWithoutFlicker() {
        autoAnswer = false
        // + then Off: drops waiting step immediately and sends only Off.
        val offSheet = open("supported_features" to 1, "hvac_modes" to listOf("off", "cool", "heat"))
        val offDial = all(offSheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        offDial.nudge(1)
        assertTrue("23.5" in offDial.contentDescription.toString())
        menus(offSheet).single().onPick!!("off")
        assertTrue("23.0" in offDial.contentDescription.toString())
        offSheet.dismiss()
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("""climate.set_hvac_mode {"entity_id":"$AC","hvac_mode":"off"}"""), services)

        // + then fan mode / preset / heat: sends set_temperature first, then the pick, with no flicker and no third call.
        fun checkNonOff(name: String, openSheet: () -> MoreInfoSheet, pickIdx: Int, value: String, wantSecond: String) {
            services.clear()
            answers.clear()
            val sheet = openSheet()
            val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
            dial.nudge(1)
            assertTrue("$name before pick", "23.5" in dial.contentDescription.toString())
            menus(sheet)[pickIdx].onPick!!(value)
            assertTrue("$name after pick (no flicker)", "23.5" in dial.contentDescription.toString())
            assertEquals("$name order", listOf(
                """climate.set_temperature {"entity_id":"$AC","temperature":23.5}""",
                wantSecond,
            ), services)
            ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
            sheet.dismiss()
            ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("$name no third call", 2, services.size)
        }
        checkNonOff("fan", { open("supported_features" to 9, "fan_modes" to listOf("low", "high"), "fan_mode" to "low") },
            1, "high", """climate.set_fan_mode {"entity_id":"$AC","fan_mode":"high"}""")
        checkNonOff("preset", { open("supported_features" to 17, "preset_modes" to listOf("none", "eco"), "preset_mode" to "none") },
            1, "eco", """climate.set_preset_mode {"entity_id":"$AC","preset_mode":"eco"}""")
        checkNonOff("heat", { open("supported_features" to 1, "hvac_modes" to listOf("off", "cool", "heat")) },
            0, "heat", """climate.set_hvac_mode {"entity_id":"$AC","hvac_mode":"heat"}""")

        // Range (low/high): + then fan mode sends range first, then fan mode; + then Off sends only Off.
        services.clear()
        answers.clear()
        val rangeSheet = open("supported_features" to (2 or 8), "target_temp_low" to 20, "target_temp_high" to 24,
            "temperature" to null, "fan_modes" to listOf("low", "high"), "fan_mode" to "low", state = "heat_cool")
        val rangeDial = all(rangeSheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        rangeDial.select(ClimateHandle.LOW)
        rangeDial.nudge(1)
        rangeDial.select(ClimateHandle.HIGH)
        rangeDial.nudge(1)
        menus(rangeSheet)[1].onPick!!("high")
        assertTrue("20.5" in rangeDial.contentDescription.toString() && "24.5" in rangeDial.contentDescription.toString())
        assertEquals(listOf(
            """climate.set_temperature {"entity_id":"$AC","target_temp_low":20.5,"target_temp_high":24.5}""",
            """climate.set_fan_mode {"entity_id":"$AC","fan_mode":"high"}""",
        ), services)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        rangeSheet.dismiss()
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(2, services.size)

        services.clear()
        answers.clear()
        val rangeOffSheet = open("supported_features" to 2, "target_temp_low" to 20, "target_temp_high" to 24,
            "temperature" to null, state = "heat_cool")
        val rangeOffDial = all(rangeOffSheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        rangeOffDial.nudge(1)
        menus(rangeOffSheet).single().onPick!!("off")
        rangeOffSheet.dismiss()
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("""climate.set_hvac_mode {"entity_id":"$AC","hvac_mode":"off"}"""), services)

        // Climate humidity dial: + then preset sends set_humidity first, then preset; + then Off sends only Off.
        services.clear()
        answers.clear()
        val humSheet = open("supported_features" to (1 or 4 or 16), "humidity" to 45,
            "preset_modes" to listOf("none", "eco"), "preset_mode" to "none")
        all(humSheet).filterIsInstance<HaIconToggleGroup<*>>().single().getChildAt(1).performClick()
        val humDial = all(humSheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        humDial.nudge(1)
        menus(humSheet)[1].onPick!!("eco")
        assertTrue("46" in humDial.contentDescription.toString())
        assertEquals(listOf(
            """climate.set_humidity {"entity_id":"$AC","humidity":46}""",
            """climate.set_preset_mode {"entity_id":"$AC","preset_mode":"eco"}""",
        ), services)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        humSheet.dismiss()
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(2, services.size)

        services.clear()
        answers.clear()
        val humOffSheet = open("supported_features" to (1 or 4), "humidity" to 45)
        all(humOffSheet).filterIsInstance<HaIconToggleGroup<*>>().single().getChildAt(1).performClick()
        val humOffDial = all(humOffSheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        humOffDial.nudge(1)
        menus(humOffSheet).single().onPick!!("off")
        humOffSheet.dismiss()
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("""climate.set_hvac_mode {"entity_id":"$AC","hvac_mode":"off"}"""), services)

        // An active held key ends without sending on either a non-off pick or Off.
        services.clear()
        answers.clear()
        val keySheet = open("supported_features" to 9, "fan_modes" to listOf("low", "high"), "fan_mode" to "low")
        val keyDial = all(keySheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        keyDial.onKeyDown(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        menus(keySheet)[1].onPick!!("high")
        keyDial.onKeyUp(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(listOf("""climate.set_fan_mode {"entity_id":"$AC","fan_mode":"high"}"""), services)
    }

    @Test fun aDragDoesNotSurviveUnavailableOrSupersededRemovalThroughTheStore() {
        val sheet = open("supported_features" to 1)
        val dial = all(sheet).filterIsInstance<ThermostatDialView>().single { it.isShown }
        fun touch(action: Int, value: Double) {
            val r = dial.height * 145f / 320f
            val a = Math.toRadians(135 + 270 * (value - 16.0) / 14.0)
            val now = android.os.SystemClock.uptimeMillis()
            val ev = android.view.MotionEvent.obtain(now, now, action,
                dial.width / 2f + r * kotlin.math.cos(a).toFloat(), dial.height / 2f + r * kotlin.math.sin(a).toFloat(), 0)
            try { dial.dispatchTouchEvent(ev) } finally { ev.recycle() }
        }
        touch(android.view.MotionEvent.ACTION_DOWN, 23.0)
        touch(android.view.MotionEvent.ACTION_MOVE, 26.0)
        val cur = store[AC]!!
        report(cur.copy(state = "unavailable"))
        ShadowLooper.idleMainLooper()
        report(cur.copy(state = "cool", attributes = cur.attributes + ("temperature" to 21.0)))
        ShadowLooper.idleMainLooper()
        touch(android.view.MotionEvent.ACTION_UP, 26.0)
        assertTrue(services.isEmpty())

        // Superseded removal + replacement before main runs must also cancel the drag.
        touch(android.view.MotionEvent.ACTION_DOWN, 21.0)
        touch(android.view.MotionEvent.ACTION_MOVE, 27.0)
        store.applyCompressedEvent(JSONObject().put("r", org.json.JSONArray().put(AC)))
        report(cur.copy(state = "cool", attributes = cur.attributes + ("temperature" to 20.0)))
        ShadowLooper.idleMainLooper()
        touch(android.view.MotionEvent.ACTION_UP, 27.0)
        assertTrue(services.isEmpty())
    }

    @Test fun modeAndAttributeMenusShowOptionIcons() {
        val fanIcons = JSONObject().put("state", JSONObject().put("low", "mdi:fan-speed-1").put("high", "mdi:fan-speed-3"))
        val presetIcons = JSONObject().put("state", JSONObject().put("eco", "mdi:leaf").put("none", "mdi:circle-outline"))
        val attrs = JSONObject().put("state_attributes", JSONObject().put("fan_mode", fanIcons).put("preset_mode", presetIcons))
        HaDisplay.applyIcons(JSONObject().put("resources", JSONObject().put("climate", JSONObject().put("_", attrs))), true, listOf("climate"))

        val sheet = open(
            "supported_features" to (1 or 8 or 16),
            "hvac_modes" to listOf("off", "heat", "cool"),
            "preset_modes" to listOf("none", "eco"), "preset_mode" to "eco",
            "fan_modes" to listOf("low", "high"), "fan_mode" to "low",
        )
        val shown = menus(sheet)
        assertEquals(3, shown.size)
        fun optionIcons(menu: HaControlSelectMenu): List<String?> {
            menu.performClick()
            ShadowLooper.idleMainLooper()
            val popup = org.robolectric.Shadows.shadowOf((sheet.context as Activity).application).latestPopupWindow
            return all(popup.contentView).filter { it.isShown }.filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>()
                .map { it.icon }.also { popup.dismiss() }
        }
        assertEquals(listOf("mdi:fire", "mdi:snowflake", "mdi:power"), optionIcons(shown[0]))
        assertEquals(listOf("mdi:circle-outline", "mdi:leaf"), optionIcons(shown[1]))
        assertEquals(listOf("mdi:fan-speed-1", "mdi:fan-speed-3"), optionIcons(shown[2]))
    }
}
