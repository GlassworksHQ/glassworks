/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ControlNumberButtons
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.FeatureTextButton
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Colors as a stack answers and withdraws its variables, including controls inside the cards (#4539). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TileControlInkTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private val calls = mutableListOf<String>()
    private val replies = mutableListOf<(Boolean) -> Unit>()
    private var registry: ((Boolean, Any?, JSONObject?) -> Unit)? = null
    private val session = view.useTestSession(testSession(store,
        callWs = { msg, done ->
            if (msg.optString("type") == "config/entity_registry/get") registry = done else done(false, null, null)
        },
        subscribeTemplate = { _, send -> answer = send; { answer = null } },
        callServiceThen = { _, service, _, _, done -> calls += service; replies += done },
    ))
    private val ctx = testContext(activity, store, session = session)

    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()
    private fun View.icon(name: String) = all<MdiIconView>().single { it.icon == "mdi:$name" }
    private fun View.fill() = (background as GradientDrawable).color!!.defaultColor

    /** The same built controls before, during and after an answer. */
    private fun probe(
        state: EntityState, features: String, type: String = "tile", local: String = "",
        check: (View, () -> Unit) -> Unit,
    ) {
        store.putLocal(state)
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},
            "cards":[{"type":"$type","entity":"${state.entityId}","features":[$features]}]}""")
        if (local.isNotEmpty()) stack.getJSONArray("cards").getJSONObject(0).put("card_mod", JSONObject().put("style", "ha-card { $local }"))
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            var styled = false
            check(root) {
                styled = !styled
                val css = if (!styled) "" else """
                    --primary-text-color: red; --disabled-text-color: blue; --disabled-color: lime;
                    --warning-color: cyan; --success-color: magenta; --state-valve-closed-color: magenta;
                    --ha-color-on-success-quiet: cyan; --ha-color-on-danger-quiet: magenta;
                    --state-climate-heat-color: magenta; --state-unavailable-color: cyan;
                    --state-light-off-color: rgba(255,0,255,0.5); --state-switch-on-color: rgba(0,0,255,0.5);
                """
                checkNotNull(answer).invoke(":host { $css }")
                shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            releaseBuildListeners(root)
        }
    }

    @Test fun sourceMenuRepaintsBothLinesAndArrowWithoutLosingTheSelection() = probe(
        EntityState("media_player.radio", "idle", mapOf("source" to "Line", "source_list" to listOf("Line", "FM"), "supported_features" to 2048)),
        """{"type":"media-player-source"}""",
    ) { root, change ->
        val menu = root.all<HaSelectMenuBox>().single()
        val lines = menu.all<TextView>()
        val arrow = menu.icon("menu-down")
        fun colors() = lines.map { it.currentTextColor } + arrow.tintColor
        val before = colors()
        change()
        assertEquals(List(3) { Color.RED }, colors())
        change()
        assertEquals(before, colors())
        assertEquals("Line", lines.last().text.toString())
    }

    @Test fun unavailableEffectMenuIncludesTheLeadingIcon() = probe(
        EntityState("light.lamp", "unavailable", mapOf("supported_features" to 4, "effect_list" to listOf("Rainbow"))),
        """{"type":"light-effect"}""",
    ) { root, change ->
        val menu = root.all<HaSelectMenuBox>().single()
        fun colors() = listOf(menu.icon("creation").tintColor, menu.icon("menu-down").tintColor, menu.all<TextView>().first().currentTextColor)
        val before = colors()
        change()
        assertEquals(List(3) { Color.GREEN }, colors())
        change()
        assertEquals(before, colors())
    }

    @Test fun disabledButtonRestoresItsLabelAndTranslucentFill() = probe(
        EntityState("button.test", "unavailable", emptyMap()), """{"type":"button"}""",
    ) { root, change ->
        val button = root.all<FeatureTextButton>().single()
        fun colors() = button.all<TextView>().single().currentTextColor to button.getChildAt(1).fill()
        val before = colors()
        change()
        assertEquals(Color.BLUE to 0x3300ff00, colors())
        change()
        assertEquals(before, colors())
    }

    @Test fun localButtonLabelWinsAndThePendingResultFollowsItsOwnColor() = probe(
        EntityState("button.test", "unknown", emptyMap()), """{"type":"button"}""", local = "--primary-text-color: yellow;",
    ) { root, change ->
        val button = root.all<FeatureTextButton>().single()
        val label = button.all<TextView>().single()
        for (ok in listOf(true, false)) {
            lateinit var finish: (Boolean) -> Unit
            button.working { finish = it }
            change()
            assertTrue(button.busy)
            assertEquals(Color.YELLOW, label.currentTextColor)
            finish(ok)
            val result = button.icon(if (ok) "check-bold" else "alert-octagram")
            assertEquals(if (ok) Color.CYAN else Color.MAGENTA, result.tintColor)
            change()
            assertEquals(ctx.theme.color(if (ok) "ha-color-on-success-quiet" else "ha-color-on-danger-quiet"), result.tintColor)
            assertEquals(Color.YELLOW, label.currentTextColor)
        }
    }

    @Test fun aLockKeepsItsConfirmationAndSemanticColors() = probe(
        EntityState("lock.front", "locked", mapOf("supported_features" to 1)), """{"type":"lock-open-door"}""",
    ) { root, change ->
        val button = root.all<FeatureTextButton>().single()
        val initial = button.contentDescription
        button.performClick()
        val question = button.contentDescription
        assertTrue(initial != question)
        val done = root.icon("check")
        fun colors() = listOf(button.all<TextView>().single().currentTextColor, button.getChildAt(1).fill(), done.tintColor)
        val before = colors()
        change()
        assertEquals(listOf(Color.RED, 0x3300ffff, Color.MAGENTA), colors())
        change()
        assertEquals(before, colors())
        assertEquals(question, button.contentDescription)
    }

    @Test fun mushroomTemplateButtonDropsTheParentColorWithoutAStateChange() = probe(
        EntityState("button.test", "unknown", emptyMap()), """{"type":"button"}""", type = "custom:mushroom-template-card",
    ) { root, change ->
        val label = root.all<FeatureTextButton>().single().all<TextView>().single()
        val before = label.currentTextColor
        change()
        assertEquals(Color.RED, label.currentTextColor)
        change()
        assertEquals(before, label.currentTextColor)
    }

    private fun pendingSwitch(state: EntityState, feature: String, open: String, close: String) =
        probe(state, """{"type":"$feature"}""") { root, change ->
            val holder = root.findViewWithTag<FrameLayout>("tile-feature:$feature")
            val bar = holder.getChildAt(0) as FrameLayout
            val knob = bar.getChildAt(0)
            fun side() = (knob.layoutParams as FrameLayout.LayoutParams).gravity
            assertEquals(Gravity.START, side())
            bar.performClick()
            assertEquals(Gravity.END, side())
            change()
            assertEquals(Gravity.END, side())
            assertEquals(state, store[state.entityId])
            bar.performClick()
            assertEquals(listOf(open, close), calls)
            assertEquals(Gravity.START, side())
            change()
            assertEquals(Gravity.START, side())
            // A refusal after a color answer still rolls the pending choice back to HA's state.
            bar.performClick()
            change()
            replies.last()(false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Gravity.START, side())
        }

    @Test fun valveKeepsPendingChoiceAndFailureCallbackThroughColorAnswers() = pendingSwitch(
        EntityState("valve.water", "closed", mapOf("supported_features" to 3)), "valve-open-close", "open_valve", "close_valve",
    )

    @Test fun toggleKeepsPendingChoiceAndFailureCallbackThroughColorAnswers() = pendingSwitch(
        EntityState("switch.pump", "off", emptyMap()), "toggle", "turn_on", "turn_off",
    )

    @Test fun colorChangeBetweenTwoValveFavoritesDoesNotSwallowTheReturnToClosed() = probe(
        EntityState("valve.water", "closed", mapOf("supported_features" to 4, "current_position" to 0)),
        """{"type":"valve-position-favorite"}""",
    ) { root, change ->
        val select = root.all<HaControlSelect>().single()
        select.getChildAt(3).performClick()
        change()
        select.getChildAt(0).performClick()
        assertEquals(listOf("set_valve_position", "set_valve_position"), calls)
    }

    @Test fun numericStepSurvivesAColorChange() = probe(
        EntityState("input_number.level", "2", mapOf("min" to 0, "max" to 10, "step" to 1)),
        """{"type":"numeric-input","style":"buttons"}""",
    ) { root, _ ->
        val buttons = root.all<ControlNumberButtons>().single()
        val icon = buttons.icon("plus")
        val plus = icon.parent as View
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        // The CSS answer posts to main. Run it before the normal render from the tap or the new state.
        checkNotNull(answer).invoke(":host { --primary-text-color: red; }")
        plus.performClick()
        store.putLocal(EntityState("input_number.level", "5", mapOf("min" to 0, "max" to 10, "step" to 1)))
        main.runOneTask()
        assertEquals(Color.RED, icon.tintColor)
        assertEquals("3", buttons.all<TextView>().single().text.toString())
        plus.performClick()
        assertEquals("4", buttons.all<TextView>().single().text.toString())
    }

    private fun alarm(state: String) = EntityState("alarm_control_panel.home", state, mapOf(
        "supported_features" to 3, "code_arm_required" to true, "code_format" to "number",
    ))

    /** Only the mode the alarm reports is lit, never one that's only been tapped (docs/vitro-differences.md, "Choosing an alarm mode"). */
    private fun HaControlSelect.assertLit(on: View?) {
        for (i in 0 until childCount) assertEquals("option $i", getChildAt(i) === on, getChildAt(i).background != null)
    }

    private fun forgetCodeDialog() {
        HaCodeDialog.closeFor(activity)
        HaCodeDialog.lastShown = null
        HaCodeDialog.lastView = null
    }

    /** Taps Home and changes the colors around the lookup and the dialog; then [end] gets the select and the open dialog. */
    private fun askForHome(end: (HaControlSelect, EnterCodeView) -> Unit) = probe(
        alarm("disarmed"), """{"type":"alarm-modes"}""", type = "custom:mushroom-template-card",
    ) { root, change ->
        activity.setContentView(root)
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        val select = root.all<HaControlSelect>().single()
        val home = select.getChildAt(2)
        val disarmed = select.getChildAt(0)
        try {
            home.performClick()
            select.assertLit(disarmed)
            val lookup = checkNotNull(registry)
            change()
            select.assertLit(disarmed)
            assertEquals(Color.RED, home.icon("home").tintColor)
            lookup(true, JSONObject(), null)
            main.idle()
            val prompt = checkNotNull(HaCodeDialog.lastView)
            change()
            assertTrue("the same dialog is still open", HaCodeDialog.lastView === prompt && prompt.isAttachedToWindow)
            select.assertLit(disarmed)
            assertEquals(ctx.theme.primaryTextColor, home.icon("home").tintColor)
            assertTrue(calls.isEmpty())
            end(select, prompt)
        } finally {
            forgetCodeDialog()
        }
    }

    @Test fun aColorChangeKeepsTheReportedModeLitAndCancellingTheCodeSendsNothing() = askForHome { select, prompt ->
        prompt.closeButton.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        select.assertLit(select.getChildAt(0))
        assertTrue(calls.isEmpty())
    }

    @Test fun theCodeDialogStillAnswersAfterAColorChangeAndTheAlarmsReportLightsTheMode() = askForHome { select, prompt ->
        val main = shadowOf(Looper.getMainLooper())
        "1234".forEach { prompt.keys.getValue(it.toString()).performClick() }
        prompt.keys.getValue("submit").performClick()
        main.idle()
        assertEquals(listOf("alarm_arm_home"), calls)
        select.assertLit(select.getChildAt(0))
        store.putLocal(alarm("armed_home"))
        main.idle()
        select.assertLit(select.getChildAt(2))
    }

    @Test fun alarmStateUnavailableAndDetachRestoreTheReportedSelection() = probe(
        alarm("disarmed"), """{"type":"alarm-modes"}""",
    ) { root, change ->
        activity.setContentView(root)
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        val select = root.all<HaControlSelect>().single()
        val home = select.getChildAt(2)
        val away = select.getChildAt(1)
        val disarmed = select.getChildAt(0)
        home.performClick()
        change()
        select.assertLit(disarmed)
        store.putLocal(alarm("armed_away"))
        main.idle()
        select.assertLit(away)
        home.performClick()
        change()
        select.assertLit(away)
        store.putLocal(alarm("unavailable"))
        main.idle()
        select.assertLit(null)
        for (option in listOf(home, away, disarmed)) assertTrue(!option.isEnabled)
        store.putLocal(alarm("disarmed"))
        main.idle()
        home.performClick()
        select.assertLit(disarmed)
        activity.setContentView(View(activity))
        main.idle()
        select.assertLit(disarmed)
        // The lookup of a tile that left answers: nothing is asked, nothing is sent.
        checkNotNull(registry)(true, JSONObject(), null)
        main.idle()
        assertTrue(calls.isEmpty() && HaCodeDialog.lastView == null)
    }

    @Test fun assumedValveKeepsItsSelectedGlyphWhite() = probe(
        EntityState("valve.water", "closed", mapOf("supported_features" to 11, "assumed_state" to true)),
        """{"type":"valve-open-close"}""",
    ) { root, change ->
        val row = root.icon("stop").parent.parent as View
        val closed = row.icon("valve-closed")
        fun colors() = listOf(closed.tintColor, (closed.parent as View).fill(), row.icon("stop").tintColor, row.icon("valve-open").tintColor)
        val before = colors()
        change()
        assertEquals(listOf(Color.WHITE, Color.MAGENTA, Color.RED, Color.RED), colors())
        change()
        assertEquals(before, colors())
    }

    @Test fun coverButtonsFollowBothTextColorsAndRestoreTheirFill() = probe(
        EntityState("cover.shade", "closed", mapOf("supported_features" to 51, "current_tilt_position" to 0)),
        """{"type":"cover-open-close"},{"type":"cover-tilt"}""",
    ) { root, change ->
        val buttons = listOf("arrow-up", "arrow-down", "arrow-top-right", "arrow-bottom-left").map { root.icon(it) }
        fun colors() = buttons.map { it.tintColor to (it.parent as View).fill() }
        val before = colors()
        change()
        assertEquals(listOf(Color.RED, Color.BLUE, Color.RED, Color.BLUE).map { it to 0x3300ff00 }, colors())
        change()
        assertEquals(before, colors())
    }

    @Test fun temperatureAndModesKeepTheSelectedIconWhite() = probe(
        EntityState("climate.room", "heat", mapOf("temperature" to 21, "min_temp" to 16, "max_temp" to 25,
            "hvac_modes" to listOf("heat", "cool"), "supported_features" to 1)),
        """{"type":"target-temperature"},{"type":"climate-hvac-modes"}""",
    ) { root, change ->
        val buttons = root.all<ControlNumberButtons>().first()
        val modes = root.all<HaControlSelect>().single()
        fun colors() = listOf(buttons.fill(), buttons.icon("plus").tintColor, buttons.icon("minus").tintColor,
            buttons.all<TextView>().single().currentTextColor, modes.fill(), modes.icon("fire").tintColor,
            (modes.icon("fire").parent.parent as View).fill(), modes.icon("snowflake").tintColor)
        val before = colors()
        change()
        assertEquals(listOf(0x3300ff00, Color.RED, Color.RED, 0xffcc3300.toInt(),
            0x3300ff00, Color.WHITE, Color.MAGENTA, Color.RED), colors())
        change()
        assertEquals(before, colors())
    }

    @Test fun theSameModeRowFollowsItsThermostat() = probe(
        EntityState("climate.room", "heat", mapOf("temperature" to 21, "current_temperature" to 20,
            "hvac_modes" to listOf("heat", "cool"), "supported_features" to 1)),
        """{"type":"climate-hvac-modes"}""", "thermostat",
    ) { root, change ->
        val modes = root.all<HaControlSelect>().single()
        val before = modes.fill()
        change()
        assertEquals(0x3300ff00, modes.fill())
        change()
        assertEquals(before, modes.fill())
    }

    @Test fun unavailableModesAndMenuUseDisabledColor() = probe(
        EntityState("climate.room", "unavailable", mapOf("hvac_modes" to listOf("heat", "cool"))),
        """{"type":"climate-hvac-modes"},{"type":"climate-hvac-modes","style":"dropdown"}""",
    ) { root, change ->
        val select = root.all<HaControlSelect>().single()
        val arrow = root.icon("menu-down")
        fun colors() = listOf(select.fill(), select.icon("fire").tintColor, arrow.tintColor)
        val before = colors()
        change()
        assertEquals(listOf(0x3300ff00, Color.GREEN, Color.GREEN), colors())
        change()
        assertEquals(before, colors())
    }

    @Test fun anOffLightUsesTheTileColorWithItsOwnAlpha() = probe(
        EntityState("light.lamp", "off", mapOf("supported_color_modes" to listOf("brightness"))),
        """{"type":"light-brightness"}""",
    ) { root, change ->
        val slider = root.all<HaHorizontalSliderView>().single()
        slider.layout(0, 0, 220, 40)
        fun pixel(): Int {
            val image = Bitmap.createBitmap(220, 40, Bitmap.Config.ARGB_8888)
            slider.draw(Canvas(image))
            return image.getPixel(110, 20)
        }
        val before = pixel()
        change()
        assertEquals(0x19ff00ff, pixel())
        change()
        assertEquals(before, pixel())
    }

    @Test fun anUnavailableLightUsesTheStateColor() = probe(
        EntityState("light.lamp", "unavailable", mapOf("supported_color_modes" to listOf("brightness"))),
        """{"type":"light-brightness"}""",
    ) { root, change ->
        val slider = root.all<HaHorizontalSliderView>().single()
        val before = slider.inactiveColor
        change()
        assertEquals(Color.CYAN, slider.inactiveColor)
        change()
        assertEquals(before, slider.inactiveColor)
    }

    @Test fun toggleKeepsWhiteGlyphAndScalesTheTintAlpha() = probe(
        EntityState("switch.pump", "on", emptyMap()), """{"type":"toggle"}""",
    ) { root, change ->
        val glyph = ParityViews.all(root).single { it.tag == "tile-feature:toggle" }.icon("power")
        val knob = glyph.parent as View
        val track = knob.parent as View
        val before = track.fill()
        change()
        assertEquals(Color.WHITE, glyph.tintColor)
        assertTrue(Color.alpha(knob.fill()) in 127..128)
        assertEquals(0x190000ff, track.fill())
        change()
        assertEquals(before, track.fill())
    }
}
