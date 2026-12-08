/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Slice 4 of the core-card audit (HA frontend 20261125.1): `alarm-modes`, `lock-commands`,
 * `fan-speed` with `style`, `select-options` with `options` and `style: buttons`,
 * `climate-hvac-modes` with `style: dropdown`, the slider styles of `target-temperature` and
 * `numeric-input`, and `features_position: inline`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileCoreFeaturesSlice4Test {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private class Call(val domain: String, val service: String, val data: JSONObject) {
        override fun toString() = "$domain.$service $data"
    }

    private val calls = ArrayList<Call>()
    private var registryDefaultCode: Map<String, JSONObject> = emptyMap()

    @After
    fun tearDown() {
        HaCodeDialog.closeFor(activity)
        HaCodeDialog.lastShown = null
        HaCodeDialog.lastView = null
    }

    private fun context(store: EntityStore, cardLayout: String = "grid") = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> calls += Call(domain, service, data ?: JSONObject()) },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        callWs = { req, cb ->
            if (req.optString("type") == "config/entity_registry/get") {
                val eid = req.optString("entity_id")
                cb(true, registryDefaultCode[eid] ?: JSONObject(), null)
            } else {
                cb(false, null, null)
            }
        },
        haConfig = { JSONObject("""{"unit_system": {"temperature": "°C", "length": "km"}}""") },
    ).apply { this.cardLayout = cardLayout }

    private fun buildTile(
        json: String,
        vararg states: EntityState,
        widthPx: Int = 800,
        cardLayout: String = "grid",
    ): Pair<TileCardView, EntityStore> {
        val store = EntityStore().also { s -> states.forEach { s.putLocal(it) } }
        val raw = JSONObject(json)
        val view = TileCardView(context(store, cardLayout), CardConfig(raw.getString("type"), raw))
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, widthPx, view.measuredHeight)
        ShadowLooper.idleMainLooper()
        return view to store
    }

    private fun View.all(): List<View> =
        if (this is ViewGroup) listOf(this) + (0 until childCount).flatMap { getChildAt(it).all() } else listOf(this)

    private fun View.shownIcons(): List<MdiIconView> = all().filterIsInstance<MdiIconView>().filter { it.isShown }
    private fun View.shownWith(label: String): View? = all().firstOrNull { it.isShown && it.contentDescription?.toString() == label }

    private fun View.shownSelectOptions(): List<View> =
        all().filter { it.isShown && it.parent is HaControlSelect }

    private fun sliderProgress(slider: View, value: Float) {
        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) }
        assertTrue(slider.performAccessibilityAction(android.R.id.accessibilityActionSetProgress, args))
    }

    // ---- 1. alarm-modes ----

    private fun alarm(
        state: String,
        features: Int = 7,
        codeFormat: String? = null,
        codeArmRequired: Boolean = false,
    ) = EntityState(
        "alarm_control_panel.home",
        state,
        buildMap {
            put("friendly_name", "Home Alarm")
            put("supported_features", features)
            if (codeFormat != null) put("code_format", codeFormat)
            put("code_arm_required", codeArmRequired)
        },
    )

    @Test
    fun alarmModesRendersSupportedModesReversedAndFiltersByConfig() {
        // ARM_HOME(1) | ARM_AWAY(2) | ARM_NIGHT(4) -> reversed HA order: disarmed, armed_night, armed_away, armed_home.
        val (view, _) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
            alarm("armed_away", features = 7),
        )
        val options = view.shownSelectOptions()
        assertEquals(4, options.size)
        assertEquals(listOf("Disarmed", "Night", "Away", "Home"), options.map { it.contentDescription?.toString() })
        val optionIcons = options.map { it.all().filterIsInstance<MdiIconView>().single().icon }
        assertEquals(listOf("mdi:shield-off", "mdi:moon-waning-crescent", "mdi:lock", "mdi:home"), optionIcons)
        // armed_away (index 2) is selected -> white icon.
        assertEquals(Color.WHITE, options[2].all().filterIsInstance<MdiIconView>().single().tintColor)
        options[3].performClick()
        assertEquals("alarm_control_panel.alarm_arm_home", calls.last().let { "${it.domain}.${it.service}" })
        assertEquals("alarm_control_panel.home", calls.last().data.getString("entity_id"))

        // Config modes filter keeps config order and drops unsupported modes (armed_vacation not in features=7).
        val (filtered, _) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes", "modes": ["armed_home", "armed_vacation", "disarmed"]}]}""",
            alarm("disarmed", features = 7),
        )
        val filteredOpts = filtered.shownSelectOptions()
        assertEquals(listOf("Home", "Disarmed"), filteredOpts.map { it.contentDescription?.toString() })

        // Non-alarm entity hides the feature.
        val (other, _) = buildTile(
            """{"type": "tile", "entity": "light.desk", "features": [{"type": "alarm-modes"}]}""",
            EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")),
        )
        assertTrue(other.shownSelectOptions().isEmpty())
    }

    @Test
    fun alarmModesShowsDisarmButtonWhenTriggeredArmingOrPendingAndDisablesWhenUnavailable() {
        for (st in listOf("triggered", "arming", "pending")) {
            calls.clear()
            val (view, _) = buildTile(
                """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
                alarm(st, features = 7),
            )
            assertTrue("select hidden in $st", view.shownSelectOptions().isEmpty())
            val disarm = view.shownWith("Disarm")
            assertNotNull("disarm button shown in $st", disarm)
            assertTrue(disarm!!.isEnabled)
            disarm.performClick()
            assertEquals("alarm_control_panel.alarm_disarm", calls.single().let { "${it.domain}.${it.service}" })
        }

        calls.clear()
        val (unavail, _) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
            alarm("unavailable", features = 7),
        )
        val opts = unavail.shownSelectOptions()
        assertEquals(4, opts.size)
        assertFalse(opts[0].isEnabled)
        opts[0].performClick()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun alarmModesAsksForCodeWhenProtectedAndRevertsOnCancel() {
        val (view, _) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
            alarm("disarmed", features = 7, codeFormat = "number", codeArmRequired = true),
        )
        val opts = view.shownSelectOptions()
        // Tap Home (index 3) -> opens numeric code dialog, does not call service yet.
        opts[3].performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(calls.isEmpty())
        val dialogView = HaCodeDialog.lastView
        assertNotNull("code dialog opened", dialogView)
        assertTrue(dialogView!!.numeric)
        // Cancel reverts selection back to disarmed (index 0 white, index 3 not white).
        dialogView.closeButton.performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(calls.isEmpty())
        assertEquals(Color.WHITE, opts[0].all().filterIsInstance<MdiIconView>().single().tintColor)
        assertFalse(opts[3].all().filterIsInstance<MdiIconView>().single().tintColor == Color.WHITE)

        // Tap Home again and submit 1234 -> calls service with code.
        opts[3].performClick()
        ShadowLooper.idleMainLooper()
        val dialogView2 = HaCodeDialog.lastView!!
        dialogView2.press("1")
        dialogView2.press("2")
        dialogView2.press("3")
        dialogView2.press("4")
        dialogView2.press("submit")
        ShadowLooper.idleMainLooper()
        assertEquals("alarm_control_panel.alarm_arm_home", calls.single().let { "${it.domain}.${it.service}" })
        assertEquals("1234", calls.single().data.getString("code"))

        // With default_code in entity registry options: no dialog, no code in payload.
        calls.clear()
        HaCodeDialog.lastView = null
        registryDefaultCode = mapOf(
            "alarm_control_panel.home" to JSONObject("""{"options": {"alarm_control_panel": {"default_code": "9999"}}}"""),
        )
        opts[2].performClick()
        ShadowLooper.idleMainLooper()
        assertNull(HaCodeDialog.lastView)
        assertEquals("alarm_control_panel.alarm_arm_away", calls.single().let { "${it.domain}.${it.service}" })
        assertFalse(calls.single().data.has("code"))
    }

    // ---- 2. lock-commands ----

    private fun lock(state: String, assumed: Boolean = false, codeFormat: String? = null) = EntityState(
        "lock.front_door",
        state,
        buildMap {
            put("friendly_name", "Front Door")
            if (assumed) put("assumed_state", true)
            if (codeFormat != null) put("code_format", codeFormat)
        },
    )

    @Test
    fun lockCommandsReflectsCanLockAndCanUnlockAcrossStates() {
        val (lockedView, store) = buildTile(
            """{"type": "tile", "entity": "lock.front_door", "features": [{"type": "lock-commands"}]}""",
            lock("locked"),
        )
        val lockBtn = lockedView.shownWith("Lock")!!
        val unlockBtn = lockedView.shownWith("Unlock")!!
        assertFalse(lockBtn.isEnabled)
        assertTrue(unlockBtn.isEnabled)
        lockBtn.performClick()
        assertTrue(calls.isEmpty())
        unlockBtn.performClick()
        assertEquals("lock.unlock", calls.single().let { "${it.domain}.${it.service}" })
        assertEquals("lock.front_door", calls.single().data.getString("entity_id"))

        // Unlocked -> Lock enabled, Unlock disabled.
        calls.clear()
        store.putLocal(lock("unlocked"))
        ShadowLooper.idleMainLooper()
        assertTrue(lockBtn.isEnabled)
        assertFalse(unlockBtn.isEnabled)
        lockBtn.performClick()
        assertEquals("lock.lock", calls.single().let { "${it.domain}.${it.service}" })

        // Jammed -> both enabled.
        store.putLocal(lock("jammed"))
        ShadowLooper.idleMainLooper()
        assertTrue(lockBtn.isEnabled)
        assertTrue(unlockBtn.isEnabled)

        // Locking / unavailable -> both disabled.
        for (st in listOf("locking", "unlocking", "opening", "unavailable")) {
            store.putLocal(lock(st))
            ShadowLooper.idleMainLooper()
            assertFalse("lock disabled in $st", lockBtn.isEnabled)
            assertFalse("unlock disabled in $st", unlockBtn.isEnabled)
        }

        // Assumed state while locked -> both enabled.
        store.putLocal(lock("locked", assumed = true))
        ShadowLooper.idleMainLooper()
        assertTrue(lockBtn.isEnabled)
        assertTrue(unlockBtn.isEnabled)

        // Non-lock hides the feature.
        val (other, _) = buildTile(
            """{"type": "tile", "entity": "switch.porch", "features": [{"type": "lock-commands"}]}""",
            EntityState("switch.porch", "on", mapOf("friendly_name" to "Porch")),
        )
        assertNull(other.shownWith("Lock"))
    }

    @Test
    fun lockCommandsAsksForTextCodeWhenCodeFormatIsSet() {
        val (view, _) = buildTile(
            """{"type": "tile", "entity": "lock.front_door", "features": [{"type": "lock-commands"}]}""",
            lock("locked", codeFormat = "^\\d{4}$"),
        )
        view.shownWith("Unlock")!!.performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(calls.isEmpty())
        val dialogView = HaCodeDialog.lastView
        assertNotNull(dialogView)
        assertFalse("lock code dialog uses text mode", dialogView!!.numeric)
        dialogView.codeInput.setText("4321")
        dialogView.submitButton!!.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals("lock.unlock", calls.single().let { "${it.domain}.${it.service}" })
        assertEquals("4321", calls.single().data.getString("code"))
    }

    @Test
    fun alarmAndLockDefaultCodeOmitsCodeLikeHaAndEmptyDefaultCodeStillPrompts() {
        // HA's setProtectedAlarmControlPanelMode (data/alarm_control_panel.ts) & callProtectedLockService (data/lock.ts)
        // skip showEnterCodeDialog when default_code is truthy and leave `code` undefined so HA Core applies the
        // server-side registry default.
        registryDefaultCode = mapOf(
            "alarm_control_panel.home" to JSONObject("""{"options": {"alarm_control_panel": {"default_code": "9999"}}}"""),
            "lock.front_door" to JSONObject("""{"options": {"lock": {"default_code": "9999"}}}"""),
        )
        // Alarm arm + disarm with default_code -> no dialog, no code in payload.
        val (alarmView, alarmStore) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
            alarm("disarmed", features = 7, codeFormat = "number", codeArmRequired = true),
        )
        val alarmOpts = alarmView.shownSelectOptions()
        alarmOpts[2].performClick() // Away
        ShadowLooper.idleMainLooper()
        assertNull("alarm arm skips dialog with default_code", HaCodeDialog.lastView)
        assertEquals("alarm_control_panel.alarm_arm_away", calls.single().let { "${it.domain}.${it.service}" })
        assertFalse(calls.single().data.has("code"))

        calls.clear()
        alarmStore.putLocal(alarm("armed_away", features = 7, codeFormat = "number", codeArmRequired = true))
        ShadowLooper.idleMainLooper()
        alarmOpts[0].performClick() // Disarmed
        ShadowLooper.idleMainLooper()
        assertNull("alarm disarm skips dialog with default_code", HaCodeDialog.lastView)
        assertEquals("alarm_control_panel.alarm_disarm", calls.single().let { "${it.domain}.${it.service}" })
        assertFalse(calls.single().data.has("code"))

        // Lock unlock + lock with default_code -> no dialog, no code in payload.
        calls.clear()
        val (lockView, lockStore) = buildTile(
            """{"type": "tile", "entity": "lock.front_door", "features": [{"type": "lock-commands"}]}""",
            lock("locked", codeFormat = "^\\d{4}$"),
        )
        lockView.shownWith("Unlock")!!.performClick()
        ShadowLooper.idleMainLooper()
        assertNull("lock unlock skips dialog with default_code", HaCodeDialog.lastView)
        assertEquals("lock.unlock", calls.single().let { "${it.domain}.${it.service}" })
        assertFalse(calls.single().data.has("code"))

        calls.clear()
        lockStore.putLocal(lock("unlocked", codeFormat = "^\\d{4}$"))
        ShadowLooper.idleMainLooper()
        lockView.shownWith("Lock")!!.performClick()
        ShadowLooper.idleMainLooper()
        assertNull("lock lock skips dialog with default_code", HaCodeDialog.lastView)
        assertEquals("lock.lock", calls.single().let { "${it.domain}.${it.service}" })
        assertFalse(calls.single().data.has("code"))

        // Empty default_code string in registry must still prompt and send the entered code.
        calls.clear()
        registryDefaultCode = mapOf(
            "lock.front_door" to JSONObject("""{"options": {"lock": {"default_code": ""}}}"""),
        )
        lockView.shownWith("Lock")!!.performClick()
        ShadowLooper.idleMainLooper()
        val dialog = HaCodeDialog.lastView
        assertNotNull("empty default_code still opens dialog", dialog)
        dialog!!.codeInput.setText("2468")
        dialog.submitButton!!.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals("lock.lock", calls.single().let { "${it.domain}.${it.service}" })
        assertEquals("2468", calls.single().data.getString("code"))
    }

    // ---- 3. fan-speed with style ----

    private fun fan(step: Double, pct: Int, state: String = "on") = EntityState(
        "fan.ceiling",
        state,
        mapOf("friendly_name" to "Ceiling", "percentage" to pct, "percentage_step" to step, "supported_features" to 57),
    )

    @Test
    fun fanSpeedStyleSelectsSliderOrButtonsAccordingToSpeedCount() {
        // 4 speeds (step 33.33): style slider overrides default buttons.
        val (sliderView, _) = buildTile(
            """{"type": "tile", "entity": "fan.ceiling", "features": [{"type": "fan-speed", "style": "slider"}]}""",
            fan(33.333333333333336, 67),
        )
        val slider = sliderView.all().filterIsInstance<HaHorizontalSliderView>().firstOrNull { it.isShown }
        assertNotNull("4-speed fan with style: slider shows slider", slider)
        assertTrue(sliderView.shownSelectOptions().isEmpty())

        // 8 speeds (step 14.2857, count = 8 in 7..11): style buttons overrides default slider!
        val (btnView, _) = buildTile(
            """{"type": "tile", "entity": "fan.ceiling", "features": [{"type": "fan-speed", "style": "buttons"}]}""",
            fan(100.0 / 7.0, 43),
            widthPx = 800,
        )
        assertTrue(btnView.all().filterIsInstance<HaHorizontalSliderView>().none { it.isShown })
        val opts = btnView.shownSelectOptions()
        assertEquals(8, opts.size)
        opts[3].performClick()
        assertEquals("fan.set_percentage", calls.last().let { "${it.domain}.${it.service}" })
        assertEquals(42L, calls.last().data.getLong("percentage"))

        // 2 speeds (step 100, off/on): style slider is ignored, always shows buttons.
        val (twoSpeed, _) = buildTile(
            """{"type": "tile", "entity": "fan.ceiling", "features": [{"type": "fan-speed", "style": "slider"}]}""",
            fan(100.0, 100),
        )
        assertEquals(2, twoSpeed.shownSelectOptions().size)
        assertTrue(twoSpeed.all().filterIsInstance<HaHorizontalSliderView>().none { it.isShown })

        // 21 speeds (step 5 > 11): style buttons is ignored, always shows slider.
        val (manySpeed, _) = buildTile(
            """{"type": "tile", "entity": "fan.ceiling", "features": [{"type": "fan-speed", "style": "buttons"}]}""",
            fan(5.0, 50),
        )
        assertNotNull(manySpeed.all().filterIsInstance<HaHorizontalSliderView>().firstOrNull { it.isShown })
        assertTrue(manySpeed.shownSelectOptions().isEmpty())
    }

    // ---- 4. select-options with options and style: buttons ----

    @Test
    fun selectOptionsFiltersOptionsInDropdownAndDrawsButtonsStyle() {
        val select = EntityState(
            "input_select.mode",
            "Comfort",
            mapOf("friendly_name" to "Mode", "options" to listOf("Eco", "Comfort", "Boost")),
        )
        // Dropdown with options subset not containing current state "Comfort" -> blank value text.
        val (dropView, store) = buildTile(
            """{"type": "tile", "entity": "input_select.mode", "features": [{"type": "select-options", "options": ["Boost", "Eco"]}]}""",
            select,
        )
        val box = dropView.all().filterIsInstance<HaSelectMenuBox>().single()
        val valueText = box.all().filterIsInstance<TextView>().single()
        assertEquals("", valueText.text.toString())
        store.putLocal(select.copy(state = "Eco"))
        ShadowLooper.idleMainLooper()
        assertEquals("Eco", valueText.text.toString())

        // Buttons style draws HaControlSelect with filtered labels in configured order.
        val (btnView, _) = buildTile(
            """{"type": "tile", "entity": "input_select.mode", "features": [{"type": "select-options", "style": "buttons", "options": ["Boost", "Eco"]}]}""",
            select.copy(state = "Eco"),
        )
        assertTrue(btnView.all().filterIsInstance<HaSelectMenuBox>().none { it.isShown })
        val opts = btnView.shownSelectOptions()
        assertEquals(2, opts.size)
        val labels = opts.map { it.all().filterIsInstance<TextView>().single().text.toString() }
        assertEquals(listOf("Boost", "Eco"), labels)
        opts[0].performClick()
        assertEquals("input_select.select_option", calls.last().let { "${it.domain}.${it.service}" })
        assertEquals("Boost", calls.last().data.getString("option"))

        // Unsupported domain hides select-options.
        val (other, _) = buildTile(
            """{"type": "tile", "entity": "light.desk", "features": [{"type": "select-options"}]}""",
            EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")),
        )
        assertTrue(other.all().filterIsInstance<HaSelectMenuBox>().none { it.isShown })
    }

    // ---- 5. climate-hvac-modes style: dropdown ----

    @Test
    fun climateHvacModesDropdownShowsLeadingModeIconAndThermostatFallback() {
        val climate = EntityState(
            "climate.hall",
            "heat",
            mapOf("friendly_name" to "Hall", "hvac_modes" to listOf("off", "heat", "cool"), "current_temperature" to 20.5),
        )
        val (view, store) = buildTile(
            """{"type": "tile", "entity": "climate.hall", "features": [{"type": "climate-hvac-modes", "style": "dropdown", "hvac_modes": ["heat", "cool"]}]}""",
            climate,
        )
        assertTrue(view.shownSelectOptions().isEmpty())
        val box = view.all().filterIsInstance<HaSelectMenuBox>().firstOrNull { it.isShown }
        assertNotNull("climate dropdown draws HaSelectMenuBox", box)
        val icons = box!!.all().filterIsInstance<MdiIconView>()
        assertEquals(2, icons.size)
        assertEquals("mdi:fire", icons[0].icon)
        assertEquals("mdi:menu-down", icons[1].icon)
        val text = box.all().filterIsInstance<TextView>().single()
        assertTrue(text.text.toString().equals("Heat", ignoreCase = true))

        // State "off" filtered out of configured hvac_modes -> blank text and thermostat fallback icon.
        store.putLocal(climate.copy(state = "off"))
        ShadowLooper.idleMainLooper()
        assertEquals("", text.text.toString())
        assertEquals("mdi:thermostat", icons[0].icon)

        // Unavailable disables the dropdown.
        store.putLocal(climate.copy(state = "unavailable"))
        ShadowLooper.idleMainLooper()
        assertFalse(box.isEnabled)
        assertEquals("mdi:thermostat", icons[0].icon)
    }

    // ---- 6. target-temperature & numeric-input slider styles ----

    @Test
    fun targetTemperatureSliderHandlesSingleRangeAndUnavailableWithDebounce() {
        // Single target slider.
        val single = EntityState(
            "climate.hall",
            "heat",
            mapOf("friendly_name" to "Hall", "supported_features" to 1, "temperature" to 22.0, "min_temp" to 16.0, "max_temp" to 28.0, "target_temp_step" to 0.5),
        )
        val (singleView, _) = buildTile(
            """{"type": "tile", "entity": "climate.hall", "features": [{"type": "target-temperature", "style": "slider"}]}""",
            single,
        )
        val sliders = singleView.all().filterIsInstance<HaHorizontalSliderView>().filter { it.isShown }
        assertEquals(1, sliders.size)
        assertEquals(0.5f, sliders[0].value, 0.01f)
        sliderProgress(sliders[0], 75f) // 16 + 0.75 * 12 = 25.0
        assertTrue("debounced for 1s", calls.isEmpty())
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals("climate.set_temperature", calls.single().let { "${it.domain}.${it.service}" })
        assertEquals(25.0, calls.single().data.getDouble("temperature"), 0.001)

        // Range target: two sliders spanning full [min, max]; low clamped to <= high.
        calls.clear()
        val range = EntityState(
            "climate.hall",
            "heat_cool",
            mapOf("friendly_name" to "Hall", "supported_features" to 2, "target_temp_low" to 19.0, "target_temp_high" to 23.0, "min_temp" to 16.0, "max_temp" to 28.0, "target_temp_step" to 1.0),
        )
        val (rangeView, store) = buildTile(
            """{"type": "tile", "entity": "climate.hall", "features": [{"type": "target-temperature", "style": "slider"}]}""",
            range,
        )
        val rangeSliders = rangeView.all().filterIsInstance<HaHorizontalSliderView>().filter { it.isShown }
        assertEquals(2, rangeSliders.size)
        assertEquals(0.25f, rangeSliders[0].value, 0.01f) // (19-16)/12
        assertEquals(7f / 12f, rangeSliders[1].value, 0.01f) // (23-16)/12
        // Push low to 100% (28) -> must clamp to high (23)!
        sliderProgress(rangeSliders[0], 100f)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals(23.0, calls.single().data.getDouble("target_temp_low"), 0.001)
        assertEquals(23.0, calls.single().data.getDouble("target_temp_high"), 0.001)

        // Unavailable -> single disabled slider.
        store.putLocal(range.copy(state = "unavailable"))
        ShadowLooper.idleMainLooper()
        val unavailSliders = rangeView.all().filterIsInstance<HaHorizontalSliderView>().filter { it.isShown }
        assertEquals(1, unavailSliders.size)
        assertFalse(unavailSliders[0].isEnabled)
    }

    @Test
    fun numericInputDefaultsToSliderAndSupportsExplicitSliderAndButtons() {
        val number = EntityState(
            "number.volume",
            "25",
            mapOf("friendly_name" to "Volume", "min" to 0.0, "max" to 50.0, "step" to 5.0),
        )
        // Unset style -> slider!
        val (defaultView, store) = buildTile(
            """{"type": "tile", "entity": "number.volume", "features": [{"type": "numeric-input"}]}""",
            number,
        )
        val slider = defaultView.all().filterIsInstance<HaHorizontalSliderView>().firstOrNull { it.isShown }
        assertNotNull("unset numeric-input style draws slider", slider)
        assertEquals(0.5f, slider!!.value, 0.01f)
        sliderProgress(slider, 62f) // 0.62 * 50 = 31 -> snapped to step 5 -> 30
        assertEquals("number.set_value", calls.single().let { "${it.domain}.${it.service}" })
        assertEquals(30L, calls.single().data.getLong("value"))

        // Unavailable disables slider.
        store.putLocal(number.copy(state = "unavailable"))
        ShadowLooper.idleMainLooper()
        assertFalse(slider.isEnabled)

        // Explicit buttons still draws buttons, no slider.
        val (buttonsView, _) = buildTile(
            """{"type": "tile", "entity": "number.volume", "features": [{"type": "numeric-input", "style": "buttons"}]}""",
            number,
        )
        assertTrue(buttonsView.all().filterIsInstance<HaHorizontalSliderView>().none { it.isShown })
        assertNotNull(buttonsView.shownWith("Increase"))
    }

    // ---- 7. features_position: inline ----

    @Test
    fun inlineFeaturesLayoutMatchesHaSlotDimensionsColumnsAndWideLast() {
        val dp = activity.resources.displayMetrics.density
        val light = EntityState(
            "light.desk",
            "on",
            mapOf("friendly_name" to "Desk", "brightness" to 166, "supported_color_modes" to listOf("color_temp"), "color_mode" to "color_temp", "color_temp_kelvin" to 3500),
        )
        // Single inline feature in grid: 36dp tall, row has 0 top/bottom padding, slot width = 50% - 16dp.
        val (single, _) = buildTile(
            """{"type": "tile", "entity": "light.desk", "features_position": "inline", "features": [{"type": "toggle"}]}""",
            light,
            widthPx = 600,
            cardLayout = "grid",
        )
        val slot1 = single.inlineFeatures
        assertNotNull(slot1)
        assertEquals((36f * dp).toInt(), slot1!!.height)
        val row1 = slot1.parent as View
        assertEquals(0, row1.paddingTop)
        assertEquals(0, row1.paddingBottom)
        // Masonry (non-grid) uses --column-gap: 0px -> slot width = 50% - 12dp (4dp wider than grid).
        val (masonry, _) = buildTile(
            """{"type": "tile", "entity": "light.desk", "features_position": "inline", "features": [{"type": "toggle"}]}""",
            light,
            widthPx = 600,
            cardLayout = "masonry",
        )
        assertEquals((4f * dp).toInt(), masonry.inlineFeatures!!.width - slot1.width)

        // Inline + 3 below features in fixed grid: inline is 42dp, below row 1 has 2 cols, below row 2 is full-width (.wide).
        val (multi, _) = buildTile(
            """{"type": "tile", "entity": "light.desk", "features_position": "inline",
               "features": [{"type": "toggle"}, {"type": "light-brightness"}, {"type": "light-color-temp"}, {"type": "toggle"}]}""",
            light,
            widthPx = 600,
            cardLayout = "grid",
        )
        assertEquals((42f * dp).toInt(), multi.inlineFeatures!!.height)
        val rootCol = multi.inlineFeatures!!.parent.parent as ViewGroup
        // child 0 = row, child 1 = 2-col pair (brightness + color-temp), child 2 = wide single (toggle)
        assertEquals(3, rootCol.childCount)
        val pairRow = rootCol.getChildAt(1) as ViewGroup
        val wideChild = rootCol.getChildAt(2)
        // Wide last below feature spans full width (matches pairRow's full width, much wider than a single column).
        val firstColWidth = pairRow.getChildAt(0).width
        assertTrue("wide last feature (${wideChild.width}) > half column ($firstColWidth)", wideChild.width > firstColWidth * 1.5f)
    }

    @Test
    fun duplicateLightBrightnessSlidersAllBindToStateUpdates() {
        val light = EntityState(
            "light.desk",
            "on",
            mapOf("friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("brightness")),
        )
        val (view, store) = buildTile(
            """{"type": "tile", "entity": "light.desk",
               "features": [{"type": "light-brightness"}, {"type": "light-brightness"}]}""",
            light,
        )
        val sliders = view.all().filterIsInstance<HaHorizontalSliderView>()
        assertEquals(2, sliders.size)
        for ((i, s) in sliders.withIndex()) {
            assertEquals("slider $i visible", View.VISIBLE, s.visibility)
            assertTrue("slider $i enabled", s.isEnabled)
            assertEquals("slider $i initial brightness", 128f / 255f, s.value, 0.03f)
        }
        store.putLocal(light.copy(attributes = light.attributes + ("brightness" to 255)))
        ShadowLooper.idleMainLooper()
        for ((i, s) in sliders.withIndex()) {
            assertEquals("slider $i updated brightness", 1f, s.value, 0.03f)
        }
        store.putLocal(light.copy(state = "unavailable"))
        ShadowLooper.idleMainLooper()
        for ((i, s) in sliders.withIndex()) {
            assertFalse("slider $i disabled when unavailable", s.isEnabled)
        }
    }

    @Test
    fun inlineFeaturePairRowAndDividerHideWhenChildrenAreGone() {
        val light = EntityState(
            "light.desk",
            "on",
            mapOf("friendly_name" to "Desk", "brightness" to 166, "supported_color_modes" to listOf("color_temp"), "color_mode" to "color_temp", "color_temp_kelvin" to 3500),
        )
        val (view, store) = buildTile(
            """{"type": "tile", "entity": "light.desk", "features_position": "inline",
               "features": [{"type": "toggle"}, {"type": "light-brightness"}, {"type": "light-color-temp"}]}""",
            light,
            widthPx = 600,
            cardLayout = "grid",
        )
        val rootCol = view.inlineFeatures!!.parent.parent as ViewGroup
        val pairRow = rootCol.getChildAt(1) as ViewGroup
        val gutter = pairRow.getChildAt(1)
        assertEquals(View.VISIBLE, pairRow.visibility)
        assertEquals(View.VISIBLE, gutter.visibility)

        // Only brightness supported -> divider hides, row stays visible for brightness slider.
        store.putLocal(light.copy(attributes = light.attributes + ("supported_color_modes" to listOf("brightness"))))
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, pairRow.visibility)
        assertEquals(View.GONE, gutter.visibility)

        // Neither brightness nor color_temp supported -> entire pair row hides.
        store.putLocal(light.copy(attributes = mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("onoff"))))
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, pairRow.visibility)
        assertEquals(View.GONE, gutter.visibility)

        // Restoring color_temp brings both row and divider back.
        store.putLocal(light)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, pairRow.visibility)
        assertEquals(View.VISIBLE, gutter.visibility)
    }

    // ---- Compat claims ----

    @Test
    fun nativeOptionsClaimsAllSlice4FeaturesAndInlinePosition() {
        val configs = listOf(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes", "modes": ["armed_home", "disarmed"]}]}""",
            """{"type": "tile", "entity": "lock.front_door", "features": [{"type": "lock-commands"}]}""",
            """{"type": "tile", "entity": "fan.ceiling", "features": [{"type": "fan-speed", "style": "slider"}]}""",
            """{"type": "tile", "entity": "fan.ceiling", "features": [{"type": "fan-speed", "style": "buttons"}]}""",
            """{"type": "tile", "entity": "select.mode", "features": [{"type": "select-options", "style": "buttons", "options": ["a", "b"]}]}""",
            """{"type": "tile", "entity": "climate.hall", "features": [{"type": "climate-hvac-modes", "style": "dropdown", "hvac_modes": ["heat", "off"]}]}""",
            """{"type": "tile", "entity": "climate.hall", "features": [{"type": "target-temperature", "style": "slider"}]}""",
            """{"type": "tile", "entity": "number.volume", "features": [{"type": "numeric-input"}]}""",
            """{"type": "tile", "entity": "number.volume", "features": [{"type": "numeric-input", "style": "slider"}]}""",
            """{"type": "tile", "entity": "light.desk", "features_position": "inline", "features": [{"type": "light-brightness"}]}""",
        )
        for (json in configs) {
            val card = LovelaceParser.parseCard(JSONObject(json))
            assertNull("expected native for $json, got ${WebFallback.cardReason(card)}", WebFallback.cardReason(card))
        }
    }
}
