/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaColorTempBarView
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.steppedSliderValue
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardTier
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
import org.robolectric.annotation.GraphicsMode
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
    private var release = "2026.12.0"
    private var temperatureUnit = "°C"
    private var registryDefaultCode: Map<String, JSONObject> = emptyMap()
    private val notices = mutableListOf<String>()
    private var connected = true
    private val connections = mutableSetOf<(Boolean) -> Unit>()
    private var holdWsCallbacks = false
    private val pendingWs = ArrayList<() -> Unit>()
    private val islandCalls = ArrayList<JSONObject>()

    @After
    fun tearDown() {
        release = "2026.12.0"
        temperatureUnit = "°C"
        holdWsCallbacks = false
        pendingWs.clear()
        HaCodeDialog.closeFor(activity)
        HaCodeDialog.lastShown = null
        HaCodeDialog.lastView = null
        HaDisplay.reset()
    }

    private fun context(store: EntityStore, cardLayout: String = "grid") = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> calls += Call(domain, service, data ?: JSONObject()) },
        showToast = { notices += it.message },
        haConnected = { connected },
        watchConnection = { listener -> connections.add(listener); { connections.remove(listener) } },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        callWs = { req, cb ->
            if (req.opt("type") == "call_service") islandCalls += req
            val run = {
                if (req.optString("type") == "config/entity_registry/get") {
                    val eid = req.optString("entity_id")
                    cb(true, registryDefaultCode[eid] ?: JSONObject(), null)
                } else {
                    cb(false, null, null)
                }
            }
            if (holdWsCallbacks) pendingWs += run else run()
        },
        haConfig = {
            if (temperatureUnit.isEmpty()) JSONObject().put("version", release)
            else JSONObject("""{"version":"$release","unit_system": {"temperature": "$temperatureUnit", "length": "km"}}""")
        },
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

    private fun View.shownWith(label: String): View? = all().firstOrNull { it.isShown && it.contentDescription?.toString() == label }

    private fun View.shownSelectOptions(): List<View> =
        all().filter { it.isShown && it.parent is HaControlSelect }

    /** Sets the slider [percent] of the way, in the range it tells TalkBack (a temperature's is its steps). */
    private fun sliderProgress(slider: View, percent: Float) {
        val range = slider.createAccessibilityNodeInfo().rangeInfo
        val value = range.min + percent / 100f * (range.max - range.min)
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

    private fun startDisarm(holdLookup: Boolean): EntityStore {
        holdWsCallbacks = holdLookup
        val (view, store) = buildTile(
            """{"type":"tile","entity":"alarm_control_panel.home","features":[{"type":"alarm-modes"}]}""",
            alarm("unknown", codeFormat = "number"),
        )
        view.shownSelectOptions().first().performClick()
        ShadowLooper.idleMainLooper()
        if (holdLookup) assertTrue(pendingWs.isNotEmpty())
        return store
    }

    private fun disconnectAlarm() {
        connected = false
        connections.toList().forEach { it(false) }
        ShadowLooper.idleMainLooper()
    }

    private fun assertInterruptedOnce() {
        assertTrue(notices.single().contains("alarm_control_panel/alarm_disarm"))
        assertTrue(calls.isEmpty())
        assertFalse(HaCodeDialog.lastShown?.isShowing == true)
    }

    @Test fun disconnectWhileTypingClearsTheTileCodeAndReportsOneFailure() {
        startDisarm(holdLookup = false)
        val dialog = HaCodeDialog.lastView!!
        dialog.press("1")
        assertTrue(dialog.code.isNotEmpty())
        disconnectAlarm()
        assertTrue(dialog.code.isEmpty())
        assertInterruptedOnce()
    }

    @Test fun disconnectDuringTheTileLookupReportsOnceEvenAfterALateReply() {
        startDisarm(holdLookup = true)
        disconnectAlarm()
        assertInterruptedOnce()
        pendingWs.toList().forEach { it() }
        ShadowLooper.idleMainLooper()
        assertInterruptedOnce()
    }

    @Test fun unavailableDuringTheTileLookupReportsOnceEvenAfterALateReply() {
        val store = startDisarm(holdLookup = true)
        store.putLocal(alarm("unavailable"))
        ShadowLooper.idleMainLooper()
        assertInterruptedOnce()
        pendingWs.toList().forEach { it() }
        ShadowLooper.idleMainLooper()
        assertInterruptedOnce()
    }

    @Test fun anUnknownTileAlarmWaitsForHomeAssistantToConfirmDisarm() {
        val (view, store) = buildTile(
            """{"type":"tile","entity":"alarm_control_panel.home","features":[{"type":"alarm-modes"}]}""",
            alarm("unknown", codeFormat = "number"),
        )
        val button = view.shownSelectOptions().first()
        assertTrue(button.isEnabled)
        button.performClick()
        ShadowLooper.idleMainLooper()
        val dialog = HaCodeDialog.lastView!!
        dialog.press("1")
        dialog.press("submit")
        ShadowLooper.idleMainLooper()
        assertEquals("alarm_disarm", calls.single().service)
        assertTrue(calls.single().data.optString("code") == "1")
        assertEquals("unknown", store["alarm_control_panel.home"]!!.state)
    }

    @Test fun anArmModeRemovedBetweenTypingAndSubmitCannotBeSent() {
        val (view, store) = buildTile(
            """{"type":"tile","entity":"alarm_control_panel.home","features":[{"type":"alarm-modes","modes":["armed_home","disarmed"]}]}""",
            alarm("unknown", codeFormat = "number", codeArmRequired = true),
        )
        view.shownSelectOptions().first().performClick()
        ShadowLooper.idleMainLooper()
        val dialog = HaCodeDialog.lastView!!
        dialog.press("1")
        store.putLocal(alarm("unknown", features = 2, codeFormat = "number", codeArmRequired = true))
        dialog.press("submit")
        ShadowLooper.idleMainLooper()
        assertTrue(calls.isEmpty() && dialog.code.isEmpty())
        assertTrue(notices.single().contains("alarm_control_panel/alarm_arm_home"))
    }

    @Test fun theTileRetiresAnUnknownAlarmsCodeWhenDisarmedOrUnavailable() {
        val (view, store) = buildTile(
            """{"type":"tile","entity":"alarm_control_panel.home","features":[{"type":"alarm-modes"}]}""",
            alarm("unknown", codeFormat = "number"),
        )
        for (state in listOf("disarmed", "unavailable")) {
            store.putLocal(alarm("unknown", codeFormat = "number"))
            ShadowLooper.idleMainLooper()
            view.shownSelectOptions().first().performClick()
            ShadowLooper.idleMainLooper()
            val dialog = HaCodeDialog.lastView!!
            dialog.press("1")
            store.putLocal(alarm(state, codeFormat = "number"))
            ShadowLooper.idleMainLooper()
            assertFalse(HaCodeDialog.lastShown!!.isShowing)
            assertTrue(dialog.code.isEmpty() && calls.isEmpty())
            assertEquals(if (state == "unavailable") 1 else 0, notices.size)
        }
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
        val (sliderView, sliderStore) = buildTile(
            """{"type": "tile", "entity": "fan.ceiling", "features": [{"type": "fan-speed", "style": "slider"}]}""",
            fan(33.333333333333336, 67),
        )
        val slider = sliderView.all().filterIsInstance<HaHorizontalSliderView>().firstOrNull { it.isShown }
        assertNotNull("4-speed fan with style: slider shows slider", slider)
        assertTrue(sliderView.shownSelectOptions().isEmpty())
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        assertEquals(theme.stateInactiveColor, slider!!.inactiveColor)
        sliderStore.putLocal(fan(33.333333333333336, 67, state = "unavailable"))
        ShadowLooper.idleMainLooper()
        assertFalse(slider.isEnabled)
        assertEquals(theme.disabledTextColor, slider.inactiveColor)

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
        // Clicking the dropdown opens the menu with only the filtered options in configured order.
        box.performClick()
        val popup = activity.shownDropdown()
        val items = popup.dropdownRows().map { it.contentDescription.toString() }
        assertEquals(listOf("Boost", "Eco"), items)
        popup.dropdownRows()[0].performClick()
        assertEquals("input_select.select_option", calls.last().let { "${it.domain}.${it.service}" })
        assertEquals("Boost", calls.last().data.getString("option"))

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
        HaDisplay.applyTranslations(
            JSONObject("""{"resources": {"component.climate.entity_component._.state.heat": "Heat", "component.climate.entity_component._.state.cool": "Cool"}}"""),
            true,
            listOf("climate"),
        )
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
        assertEquals("Heat", text.text.toString())
        // Clicking the dropdown opens the menu with only the configured hvac_modes.
        box.performClick()
        val popup = activity.shownDropdown()
        val items = popup.dropdownRows().map { it.contentDescription.toString() }
        assertEquals(listOf("Heat", "Cool"), items)
        popup.dropdownRows()[1].performClick()
        assertEquals("climate.set_hvac_mode", calls.last().let { "${it.domain}.${it.service}" })
        assertEquals("cool", calls.last().data.getString("hvac_mode"))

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

    private fun hallRange(low: Double = 68.0, high: Double = 76.0) = EntityState(
        "climate.hall", "heat_cool",
        mapOf("supported_features" to 2, "target_temp_low" to low, "target_temp_high" to high,
            "min_temp" to 60.0, "max_temp" to 80.0, "target_temp_step" to 1.0),
    )

    private fun rangeTile(style: String) = buildTile(
        """{"type":"tile","entity":"climate.hall","features":[{"type":"target-temperature","style":"$style"}]}""",
        hallRange(),
    )

    private fun assertRangeCall(low: Double, high: Double) {
        assertTrue(calls.isEmpty())
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        val call = calls.single()
        assertEquals("climate.set_temperature", "${call.domain}.${call.service}")
        assertEquals("climate.hall", call.data.getString("entity_id"))
        assertEquals(low, call.data.getDouble("target_temp_low"), 0.001)
        assertEquals(high, call.data.getDouble("target_temp_high"), 0.001)
        assertEquals(3, call.data.length())
    }

    @Test fun onlyJanuaryAndLaterPushTheOtherSliderAndSendTheDisplayedPair() {
        for (version in listOf("2026.11.0", "2026.12.0", "2027.1.0b1")) {
            release = version
            calls.clear()
            val (tile, store) = rangeTile("slider")
            val sliders = tile.all().filterIsInstance<HaHorizontalSliderView>().filter { it.isShown }
            sliderProgress(sliders[0], 95f) // 79
            val expected = if (version == "2027.1.0b1") 79.0 else 76.0
            for (slider in sliders) assertEquals(expected, 60.0 + slider.value * 20.0, 0.001)
            store.putLocal(hallRange(high = 77.0))
            assertRangeCall(expected, if (expected == 79.0) expected else 77.0)
        }
    }

    /** The tile can be built before Home Assistant says its version: each edit follows the version known then. */
    @Test fun aTileBuiltBeforeTheVersionStopsAtTheOtherEndOnceItsHaIsOlder() {
        for ((version, expected) in listOf("2026.12.0" to 76.0, "2027.1.0" to 79.0)) {
            release = ""
            calls.clear()
            val (tile, _) = rangeTile("slider")
            release = version
            sliderProgress(tile.all().filterIsInstance<HaHorizontalSliderView>().first { it.isShown }, 95f)
            assertRangeCall(expected, 76.0.coerceAtLeast(expected))
        }
        release = ""
        calls.clear()
        val (tile, store) = rangeTile("buttons")
        release = "2026.12.0"
        store.putLocal(hallRange(70.0, 70.0))
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        assertFalse(tile.shownWith(dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.increment"))!!.isEnabled)
    }

    /** A tile built before `get_config` returns (warm cache) follows Fahrenheit and its 1° step once config arrives. */
    @Test fun aTileBuiltBeforeTheUnitFollowsFahrenheitOnceConfigArrives() {
        val hall = EntityState(
            "climate.hall", "heat",
            mapOf("supported_features" to 1, "temperature" to 70.0, "min_temp" to 60.0, "max_temp" to 80.0),
        )
        // Buttons: built without unit_system, then HA reports °F and a state update binds.
        temperatureUnit = ""
        calls.clear()
        val (btnTile, btnStore) = buildTile(
            """{"type":"tile","entity":"climate.hall","features":[{"type":"target-temperature"}]}""",
            hall,
        )
        temperatureUnit = "°F"
        btnStore.putLocal(hall.copy(attributes = hall.attributes + ("current_temperature" to 69.0)))
        ShadowLooper.idleMainLooper()
        val plus = btnTile.shownWith(dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.increment"))!!
        val valueText = (plus.parent as ViewGroup).all().filterIsInstance<TextView>().single().text.toString().replace('\u00A0', ' ')
        assertEquals("70 °F", valueText)
        plus.performClick()
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals(71.0, calls.single().data.getDouble("temperature"), 0.001)

        // Slider: same warm-cache startup, TalkBack unit and 1°F step follow the arrived config.
        temperatureUnit = ""
        calls.clear()
        val (sliderTile, sliderStore) = buildTile(
            """{"type":"tile","entity":"climate.hall","features":[{"type":"target-temperature","style":"slider"}]}""",
            hall,
        )
        temperatureUnit = "°F"
        sliderStore.putLocal(hall.copy(attributes = hall.attributes + ("current_temperature" to 69.0)))
        ShadowLooper.idleMainLooper()
        val slider = sliderTile.all().filterIsInstance<HaHorizontalSliderView>().single { it.isShown }
        assertEquals("70 °F", slider.createAccessibilityNodeInfo().stateDescription.toString().replace('\u00A0', ' '))
        assertTrue(slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals(71.0, calls.single().data.getDouble("temperature"), 0.001)
    }

    @Test fun januaryTileButtonsCanPushFromEqualTargetsAtTheMinimum() {
        release = "2027.1.0"
        val (tile, store) = rangeTile("buttons")
        store.putLocal(hallRange(60.0, 60.0))
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        val plus = dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.increment")
        val low = tile.shownWith(plus)!!
        assertTrue(low.isEnabled)
        low.performClick()
        assertRangeCall(61.0, 61.0)
    }

    @Test fun januaryLoweringTheHighSliderPushesTheLowOneButASingleTargetStaysSingle() {
        release = "2027.1.0"
        val (tile, _) = rangeTile("slider")
        val sliders = tile.all().filterIsInstance<HaHorizontalSliderView>().filter { it.isShown }
        sliderProgress(sliders[1], 0f)
        assertTrue(sliders.all { it.value == 0f })
        assertRangeCall(60.0, 60.0)
        calls.clear()
        val single = EntityState("climate.hall", "heat", mapOf("supported_features" to 1,
            "temperature" to 68.0, "min_temp" to 60.0, "max_temp" to 80.0, "target_temp_step" to 1.0))
        val (view, _) = buildTile(
            """{"type":"tile","entity":"climate.hall","features":[{"type":"target-temperature","style":"slider"}]}""",
            single,
        )
        sliderProgress(view.all().filterIsInstance<HaHorizontalSliderView>().single { it.isShown }, 100f)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        val data = calls.single().data
        assertEquals(80.0, data.getDouble("temperature"), 0.0)
        assertFalse(data.has("target_temp_low") || data.has("target_temp_high"))
    }

    @Test fun raisingOnlyTheLowerTargetKeepsTheOtherPanelsNewUpperTarget() {
        val (tile, store) = rangeTile("buttons")
        val plus = dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.increment")
        tile.shownWith(plus)!!.performClick()
        store.putLocal(hallRange(high = 74.0))
        assertRangeCall(69.0, 74.0)
    }

    @Test fun loweringOnlyTheUpperTargetStopsAtTheLatestLowerTarget() {
        val (tile, store) = rangeTile("slider")
        val sliders = tile.all().filterIsInstance<HaHorizontalSliderView>().filter { it.isShown }
        sliderProgress(sliders[1], 55f) // 71
        store.putLocal(hallRange(low = 73.0))
        assertRangeCall(73.0, 73.0)
    }

    @Test fun editingBothTargetsKeepsBothEditsForOnlyThatCall() {
        val (tile, store) = rangeTile("slider")
        val sliders = tile.all().filterIsInstance<HaHorizontalSliderView>().filter { it.isShown }
        sliderProgress(sliders[0], 45f) // 69
        sliderProgress(sliders[1], 75f) // 75
        store.putLocal(hallRange(70.0, 74.0))
        assertRangeCall(69.0, 75.0)
        calls.clear()
        sliderProgress(sliders[0], 50f) // 70
        store.putLocal(hallRange(high = 73.0))
        assertRangeCall(70.0, 73.0)
    }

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

        // Explicit buttons still draws buttons, no slider, with single-line value text.
        val (buttonsView, _) = buildTile(
            """{"type": "tile", "entity": "number.volume", "features": [{"type": "numeric-input", "style": "buttons"}]}""",
            number,
        )
        assertTrue(buttonsView.all().filterIsInstance<HaHorizontalSliderView>().none { it.isShown })
        val inc = buttonsView.shownWith(dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.increment"))
        assertNotNull(inc)
        val btnValue = (inc!!.parent as ViewGroup).all().filterIsInstance<TextView>().single()
        assertEquals(1, btnValue.maxLines)

        // Device-class translation is used for the numeric-input slider description when available.
        HaDisplay.applyTranslations(
            JSONObject("""{"resources": {"component.number.entity_component.temperature.name": "Temperature"}}"""),
            true,
            listOf("number"),
        )
        val tempNum = EntityState(
            "number.setpoint",
            "21",
            mapOf("friendly_name" to "Setpoint", "min" to 10.0, "max" to 30.0, "step" to 1.0, "device_class" to "temperature"),
        )
        val (tempView, _) = buildTile(
            """{"type": "tile", "entity": "number.setpoint", "features": [{"type": "numeric-input"}]}""",
            tempNum,
        )
        val tempSlider = tempView.all().filterIsInstance<HaHorizontalSliderView>().single { it.isShown }
        assertEquals("Temperature", tempSlider.contentDescription?.toString())

        // Inverted bounds (min > max): 8 is at or past both, so HA disables both buttons, and a tap sends nothing.
        calls.clear()
        val invertedNum = EntityState(
            "number.inverted",
            "8",
            mapOf("friendly_name" to "Inverted", "min" to 10.0, "max" to 5.0, "step" to 1.0),
        )
        val (invView, _) = buildTile(
            """{"type": "tile", "entity": "number.inverted", "features": [{"type": "numeric-input", "style": "buttons"}]}""",
            invertedNum,
        )
        for (name in listOf("increment", "decrement")) {
            val button = invView.shownWith(dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.$name"))!!
            assertFalse(name, button.isEnabled)
            button.performClick()
        }
        ShadowLooper.idleMainLooper()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun steppedSliderValueClampsAfterRoundingAndHandlesInvertedBounds() {
        assertEquals(9.8, steppedSliderValue(1f, min = 1.2, max = 9.8, step = 1.0), 1e-9)
        assertEquals(1.2, steppedSliderValue(0f, min = 1.2, max = 9.8, step = 1.0), 1e-9)
        assertEquals(10.0, steppedSliderValue(0.5f, min = 10.0, max = 5.0, step = 1.0), 1e-9)
        assertEquals(10.0, steppedSliderValue(0.5f, min = 10.0, max = 10.0, step = 1.0), 1e-9)
        assertEquals(0.3, steppedSliderValue(0.3f, min = 0.0, max = 1.0, step = 0.1), 1e-9)
    }

    @Test
    fun targetTemperatureDebounceCancelsOnDetachAndAbortsWhenUnavailableOrModeChanges() {
        val single = EntityState(
            "climate.hall",
            "heat",
            mapOf("friendly_name" to "Hall", "supported_features" to 1, "temperature" to 22.0, "min_temp" to 16.0, "max_temp" to 28.0, "target_temp_step" to 0.5),
        )
        // 1. Detach cancels pending 1000ms debounce (even if re-attached before 1s).
        val (detachView, _) = buildTile(
            """{"type": "tile", "entity": "climate.hall", "features": [{"type": "target-temperature", "style": "slider"}]}""",
            single,
        )
        val detachHost = detachView.parent as ViewGroup
        val detachSlider = detachView.all().filterIsInstance<HaHorizontalSliderView>().single { it.isShown }
        sliderProgress(detachSlider, 75f)
        detachHost.removeView(detachView)
        detachHost.addView(detachView)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertTrue("detach cancels debounced set_temperature even after re-attach", calls.isEmpty())

        // 2. Entity becoming unavailable before debounce fires aborts the call.
        val (unavailView, unavailStore) = buildTile(
            """{"type": "tile", "entity": "climate.hall", "features": [{"type": "target-temperature", "style": "slider"}]}""",
            single,
        )
        sliderProgress(unavailView.all().filterIsInstance<HaHorizontalSliderView>().single { it.isShown }, 75f)
        unavailStore.putLocal(single.copy(state = "unavailable"))
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertTrue("unavailable entity aborts debounced set_temperature", calls.isEmpty())

        // 3. Entity switching from single target to range mode before debounce fires aborts the stale single call.
        val (modeView, modeStore) = buildTile(
            """{"type": "tile", "entity": "climate.hall", "features": [{"type": "target-temperature", "style": "slider"}]}""",
            single,
        )
        sliderProgress(modeView.all().filterIsInstance<HaHorizontalSliderView>().single { it.isShown }, 75f)
        modeStore.putLocal(
            EntityState(
                "climate.hall",
                "heat_cool",
                mapOf("friendly_name" to "Hall", "supported_features" to 2, "target_temp_low" to 19.0, "target_temp_high" to 24.0, "min_temp" to 16.0, "max_temp" to 28.0),
            ),
        )
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertTrue("mode switch aborts stale debounced set_temperature", calls.isEmpty())
    }

    @Test
    fun alarmAndLockCodeCallbacksBailWhenDetachedOrUnavailableAndKeepFreshAttributes() {
        // 1. Alarm WS callback arriving after detach opens no dialog, sends no service call, and reverts highlight.
        holdWsCallbacks = true
        val (alarmView, _) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
            alarm("disarmed", features = 7, codeFormat = "number", codeArmRequired = true),
        )
        val opts = alarmView.shownSelectOptions()
        opts[3].performClick() // Home
        (alarmView.parent as ViewGroup).removeView(alarmView)
        pendingWs.toList().forEach { it() }
        pendingWs.clear()
        ShadowLooper.idleMainLooper()
        assertNull("detached alarm does not open code dialog", HaCodeDialog.lastView)
        assertTrue("detached alarm sends no service call", calls.isEmpty())
        assertEquals(Color.WHITE, opts[0].all().filterIsInstance<MdiIconView>().single().tintColor)

        // 2. Lock WS callback arriving after detach opens no dialog and sends no service call.
        val (lockView, _) = buildTile(
            """{"type": "tile", "entity": "lock.front_door", "features": [{"type": "lock-commands"}]}""",
            lock("locked", codeFormat = "^\\d{4}$"),
        )
        lockView.shownWith("Unlock")!!.performClick()
        (lockView.parent as ViewGroup).removeView(lockView)
        pendingWs.toList().forEach { it() }
        pendingWs.clear()
        ShadowLooper.idleMainLooper()
        assertNull("detached lock does not open code dialog", HaCodeDialog.lastView)
        assertTrue("detached lock sends no service call", calls.isEmpty())

        // 3. Alarm entity becoming unavailable while code dialog is open aborts send on submit.
        holdWsCallbacks = false
        val (alarmView2, alarmStore2) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
            alarm("disarmed", features = 7, codeFormat = "number", codeArmRequired = true),
        )
        alarmView2.shownSelectOptions()[3].performClick()
        ShadowLooper.idleMainLooper()
        val dialog = HaCodeDialog.lastView!!
        alarmStore2.putLocal(alarm("unavailable", features = 7, codeFormat = "number", codeArmRequired = true))
        ShadowLooper.idleMainLooper()
        dialog.press("1")
        dialog.press("submit")
        ShadowLooper.idleMainLooper()
        assertTrue("unavailable alarm aborts submit", calls.isEmpty())

        // 4. Submitting alarm code uses fresh entity attributes via ctx.proposed instead of stale pre-dialog state.
        alarmStore2.putLocal(alarm("disarmed", features = 7, codeFormat = "number", codeArmRequired = true))
        ShadowLooper.idleMainLooper()
        alarmView2.shownSelectOptions()[3].performClick()
        ShadowLooper.idleMainLooper()
        val dialog2 = HaCodeDialog.lastView!!
        val updated = alarm("disarmed", features = 7, codeFormat = "number", codeArmRequired = true)
        alarmStore2.putLocal(updated.copy(attributes = updated.attributes + ("changed_by" to "Admin")))
        ShadowLooper.idleMainLooper()
        dialog2.press("1")
        dialog2.press("2")
        dialog2.press("submit")
        ShadowLooper.idleMainLooper()
        assertEquals("alarm_control_panel.alarm_arm_home", calls.single().let { "${it.domain}.${it.service}" })
        assertEquals("Admin", alarmStore2["alarm_control_panel.home"]!!.attributes["changed_by"])
    }

    @Test
    fun islandLockSupersedesThePendingNativeUnlock() {
        holdWsCallbacks = true
        registryDefaultCode = mapOf("lock.front_door" to JSONObject("""{"options":{"lock":{"default_code":"configured"}}}"""))
        val tileJson = """{"type":"tile","entity":"lock.front_door","features":[{"type":"lock-commands"}]}"""
        val native = routedActionCard(tileJson, CardTier.NATIVE_CORE)
        val (tile, store) = buildTile(native.raw.toString(), lock("locked", codeFormat = "text"))
        val button = routedActionCard(
            """{"type":"custom:button-card","entity":"lock.front_door","icon_tap_action":{
                "action":"perform-action","perform_action":"lock.lock","target":{"entity_id":"lock.front_door"}}}""",
            CardTier.WEB_ISLAND,
        )
        val island = WebIslandCardView(context(store), button)
        val action = button.raw.getJSONObject("icon_tap_action")
        val service = action.getString("perform_action")
        tile.shownWith("Unlock")!!.performClick()
        assertEquals(1, pendingWs.size)
        val registryReply = pendingWs[0]
        // The call_service that island-hass.test.mjs checks for this icon tap.
        val call = JSONObject().put("type", "call_service").put("domain", service.substringBefore('.'))
            .put("service", service.substringAfter('.')).put("service_data", JSONObject()).put("target", action.getJSONObject("target"))
        island.handleIslandMessage(JSONObject().put("type", "callWs").put("id", 1).put("msg", call)) {}
        assertEquals("lock", islandCalls.single().getString("domain"))
        assertEquals("lock", islandCalls.single().getString("service"))
        assertEquals("lock.front_door", islandCalls.single().getJSONObject("target").getString("entity_id"))
        registryReply()
        ShadowLooper.idleMainLooper()
        assertTrue("late registry response must not unlock: $calls", calls.isEmpty())
    }

    @Test
    fun alarmAndLockRequestGenerationDropsPreDetachAndSupersededReplies() {
        // 1. Alarm: detach + re-attach before held WS reply arrives -> pre-detach reply is dropped.
        holdWsCallbacks = true
        val (alarmView, _) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
            alarm("disarmed", features = 7, codeFormat = "number", codeArmRequired = true),
        )
        val alarmHost = alarmView.parent as ViewGroup
        val opts = alarmView.shownSelectOptions()
        opts[3].performClick() // Home
        alarmHost.removeView(alarmView)
        alarmHost.addView(alarmView)
        pendingWs.toList().forEach { it() }
        pendingWs.clear()
        ShadowLooper.idleMainLooper()
        assertNull("pre-detach alarm WS reply must not open dialog after re-attach", HaCodeDialog.lastView)
        assertTrue("pre-detach alarm WS reply must not send service after re-attach", calls.isEmpty())
        assertEquals(Color.WHITE, opts[0].all().filterIsInstance<MdiIconView>().single().tintColor)

        // 2. Lock: detach + re-attach before held WS reply arrives -> pre-detach reply is dropped.
        val (lockView, _) = buildTile(
            """{"type": "tile", "entity": "lock.front_door", "features": [{"type": "lock-commands"}]}""",
            lock("locked", codeFormat = "^\\d{4}$"),
        )
        val lockHost = lockView.parent as ViewGroup
        lockView.shownWith("Unlock")!!.performClick()
        lockHost.removeView(lockView)
        lockHost.addView(lockView)
        pendingWs.toList().forEach { it() }
        pendingWs.clear()
        ShadowLooper.idleMainLooper()
        assertNull("pre-detach lock WS reply must not open dialog after re-attach", HaCodeDialog.lastView)
        assertTrue("pre-detach lock WS reply must not send service after re-attach", calls.isEmpty())

        // 3. Alarm: two quick taps (Away then Home) with default_code -> only latest (Home) fires.
        registryDefaultCode = mapOf(
            "alarm_control_panel.home" to JSONObject("""{"options": {"alarm_control_panel": {"default_code": "9999"}}}"""),
            "lock.front_door" to JSONObject("""{"options": {"lock": {"default_code": "9999"}}}"""),
        )
        val (alarmView2, _) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
            alarm("disarmed", features = 7, codeFormat = "number", codeArmRequired = true),
        )
        val opts2 = alarmView2.shownSelectOptions()
        opts2[2].performClick() // Away (superseded)
        opts2[3].performClick() // Home (latest)
        assertEquals(2, pendingWs.size)
        pendingWs.toList().forEach { it() }
        pendingWs.clear()
        ShadowLooper.idleMainLooper()
        assertEquals(1, calls.size)
        assertEquals("alarm_control_panel.alarm_arm_home", calls.single().let { "${it.domain}.${it.service}" })

        // 4. Lock: two quick taps (Lock then Unlock on jammed lock) with default_code -> only latest (Unlock) fires.
        calls.clear()
        val (lockView2, _) = buildTile(
            """{"type": "tile", "entity": "lock.front_door", "features": [{"type": "lock-commands"}]}""",
            lock("jammed", codeFormat = "^\\d{4}$"),
        )
        lockView2.shownWith("Lock")!!.performClick()
        lockView2.shownWith("Unlock")!!.performClick()
        assertEquals(2, pendingWs.size)
        pendingWs.toList().forEach { it() }
        pendingWs.clear()
        ShadowLooper.idleMainLooper()
        assertEquals(1, calls.size)
        assertEquals("lock.unlock", calls.single().let { "${it.domain}.${it.service}" })

        // 5. Alarm: tap arm mode, then tap back to current state (disarmed) before WS reply arrives -> cancels arming.
        calls.clear()
        HaCodeDialog.lastView = null
        val (alarmView3, _) = buildTile(
            """{"type": "tile", "entity": "alarm_control_panel.home", "features": [{"type": "alarm-modes"}]}""",
            alarm("disarmed", features = 7, codeFormat = "number", codeArmRequired = true),
        )
        val opts3 = alarmView3.shownSelectOptions()
        opts3[3].performClick() // Home (starts WS request)
        opts3[0].performClick() // Back to Disarmed (matches cur.state -> must cancel in-flight arm)
        assertEquals(1, pendingWs.size)
        pendingWs.toList().forEach { it() }
        pendingWs.clear()
        ShadowLooper.idleMainLooper()
        assertNull("backing out to current state must not open code dialog", HaCodeDialog.lastView)
        assertTrue("backing out to current state must not arm alarm", calls.isEmpty())
    }

    @Test
    fun inlineAndDropdownControlsUseRelativePaddingForRtl() {
        val prevFlags = activity.applicationInfo.flags
        activity.applicationInfo.flags = prevFlags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val dp = activity.resources.displayMetrics.density
            val rowPad = Math.round(10f * dp)
            val slotPad = Math.round(12f * dp)
            val light = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128))
            val (inlineView, _) = buildTile(
                """{"type": "tile", "entity": "light.desk", "features_position": "inline", "features": [{"type": "toggle"}]}""",
                light,
                widthPx = 600,
            )
            inlineView.layoutDirection = View.LAYOUT_DIRECTION_RTL
            inlineView.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            inlineView.layout(0, 0, 600, inlineView.measuredHeight)
            val slot = inlineView.inlineFeatures!!
            val row = slot.parent as View
            assertTrue("inline row uses relative padding", row.isPaddingRelative)
            assertEquals("inline row paddingRight mirrors paddingStart in RTL", rowPad, row.paddingRight)
            assertEquals("inline row paddingLeft mirrors paddingEnd in RTL", 0, row.paddingLeft)
            assertTrue("inline slot uses relative padding", slot.isPaddingRelative)
            assertEquals("inline slot paddingLeft mirrors paddingEnd in RTL", slotPad, slot.paddingLeft)
            assertEquals("inline slot paddingRight mirrors paddingStart in RTL", 0, slot.paddingRight)

            val (dropView, _) = buildTile(
                """{"type": "tile", "entity": "input_select.mode", "features": [{"type": "select-options"}]}""",
                EntityState("input_select.mode", "Eco", mapOf("friendly_name" to "Mode", "options" to listOf("Eco", "Boost"))),
            )
            dropView.layoutDirection = View.LAYOUT_DIRECTION_RTL
            dropView.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            dropView.layout(0, 0, 600, dropView.measuredHeight)
            val box = dropView.all().filterIsInstance<HaSelectMenuBox>().single()
            assertTrue("dropdown uses relative padding", box.isPaddingRelative)
            assertEquals("dropdown paddingRight mirrors 20dp paddingStart in RTL", Math.round(20f * dp), box.paddingRight)
            assertEquals("dropdown paddingLeft mirrors 10dp paddingEnd in RTL", Math.round(10f * dp), box.paddingLeft)
        } finally {
            activity.applicationInfo.flags = prevFlags
        }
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
        // HA `.divided` geometry: 16dp gap before the 1px divider AND 16dp gap after the 1px divider
        // (left track + 16dp -> divider -> 16dp -> right feature), keeping equal inset on both sides.
        val gutter = pairRow.getChildAt(1) as ViewGroup
        val divider = gutter.getChildAt(0)
        val rightCol = pairRow.getChildAt(2)
        val rightFeatureLeftInRow = if (rightCol is ViewGroup && rightCol.childCount > 0) {
            rightCol.left + rightCol.getChildAt(0).left
        } else {
            rightCol.left
        }
        val inset = Math.round(16f * dp)
        val dividerLeftInRow = gutter.left + divider.left
        assertEquals("gap before divider equals 16dp inset", inset, dividerLeftInRow - pairRow.getChildAt(0).right)
        assertEquals("gap after divider equals 16dp inset", inset, rightFeatureLeftInRow - (dividerLeftInRow + divider.width))

        // Masonry (--column-gap: 0px): gutter = 24dp, inset = 12dp + 0/2 = 12dp on both sides of the 1px divider.
        val (masonryMulti, _) = buildTile(
            """{"type": "tile", "entity": "light.desk", "features_position": "inline",
               "features": [{"type": "toggle"}, {"type": "light-brightness"}, {"type": "light-color-temp"}]}""",
            light,
            widthPx = 600,
            cardLayout = "masonry",
        )
        val mRootCol = masonryMulti.inlineFeatures!!.parent.parent as ViewGroup
        val mPairRow = mRootCol.getChildAt(1) as ViewGroup
        val mGutter = mPairRow.getChildAt(1) as ViewGroup
        val mDivider = mGutter.getChildAt(0)
        val mRightCol = mPairRow.getChildAt(2) as ViewGroup
        val mInset = Math.round(12f * dp)
        val mDividerLeft = mGutter.left + mDivider.left
        val mRightFeatureLeft = mRightCol.left + mRightCol.getChildAt(0).left
        assertEquals("gap before divider in masonry equals 12dp inset", mInset, mDividerLeft - mPairRow.getChildAt(0).right)
        assertEquals("gap after divider in masonry equals 12dp inset", mInset, mRightFeatureLeft - (mDividerLeft + mDivider.width))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun colorTempBarTopEdgeDoesNotBleedBlackInsetShadow() {
        val bar = HaColorTempBarView(context(EntityStore())) {}
        bar.bind(minKelvin = 2700, maxKelvin = 6500, kelvin = 3500, active = true, disabled = false)
        val w = 70
        val h = 63
        bar.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        bar.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // The shadow is blurred once, on a bitmap of the bar's size, and copied: hardware Skia, which gave a blurred path a
        // 50% black fringe at y=0, never blurs it. What's copied is the guard then.
        val copied = ArrayList<Bitmap>()
        val canvas = object : Canvas(bmp) {
            override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) {
                if (bitmap.width == w && bitmap.height == h) copied += bitmap
                super.drawBitmap(bitmap, left, top, paint)
            }
            override fun drawPath(path: Path, paint: Paint) {
                assertFalse("the inset shadow is blurred in place", path.fillType == Path.FillType.EVEN_ODD)
                super.drawPath(path, paint)
            }
        }
        bar.draw(canvas)
        val shadow = copied.single()
        assertEquals(Bitmap.Config.ALPHA_8, shadow.config)
        val darkest = (0 until w).maxOf { x -> (0 until h).maxOf { y -> Color.alpha(shadow.getPixel(x, y)) } }
        assertTrue("8% black at most, and some of it at the edge: $darkest of 255", darkest in 5..0x14)
        // Software-canvas smoke check: top row stays close to row 1 (device parity guards hardware Skia).
        val sampleX = (w * 0.72f).toInt()
        val topRed = Color.red(bmp.getPixel(sampleX, 0))
        val nextRed = Color.red(bmp.getPixel(sampleX, 1))
        assertTrue(
            "top row red ($topRed) should stay close to row 1 ($nextRed)",
            topRed >= nextRed - 15 && topRed >= 220,
        )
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
    fun anInlineFeaturePairKeepsItsHalvesAndDividerWhileEitherShows() {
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

        // Only brightness supported: it keeps its half, and the divider stays, as on HA's page.
        store.putLocal(light.copy(attributes = light.attributes + ("supported_color_modes" to listOf("brightness"))))
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, pairRow.visibility)
        assertEquals(View.VISIBLE, gutter.visibility)

        // Neither brightness nor color_temp supported -> entire pair row hides.
        store.putLocal(light.copy(attributes = mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("onoff"))))
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, pairRow.visibility)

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
