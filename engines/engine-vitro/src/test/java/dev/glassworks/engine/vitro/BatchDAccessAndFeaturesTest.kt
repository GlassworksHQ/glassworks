/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ControlNumberButtons
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaColorTempBarView
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildBadge
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Batch D parity checks verified against HA frontend 20260930.5, 20261028.8 and 20261125.5:
 * - buttons row explicitly empty `name: ""` (`hui-buttons-base.ts`),
 * - icon-only entity badge accessible name (`hui-entity-badge.ts` / `ha-badge.ts`),
 * - Picture Glance inert icons (`hui-picture-glance-card.ts`),
 * - steppers spinbutton role and keyboard shortcuts (`ha-control-number-buttons.ts`),
 * - mode selectors radio group label, focus-on-selection and wrapping keys (`ha-control-select.ts`),
 * - off-state `light-color-temp` track dimming gated to HA 2026.11+ (`hui-light-color-temp-card-feature.ts`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class BatchDAccessAndFeaturesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private data class Call(val domain: String, val service: String, val data: JSONObject?)

    private fun ctx(
        store: EntityStore,
        calls: MutableList<Call> = ArrayList(),
        version: String? = null,
        moreInfos: MutableList<String> = ArrayList(),
        deferAnswers: Boolean = false,
    ): VitroCardContext {
        val cfg = JSONObject("""{"unit_system":{"temperature":"°C"}}""").apply {
            if (version != null) put("version", version)
        }
        return VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), dark = true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, data, _ -> calls += Call(domain, service, data?.let { JSONObject(it.toString()) }) },
            callServiceThen = { domain, service, data, _, done ->
                calls += Call(domain, service, data?.let { JSONObject(it.toString()) })
                if (!deferAnswers) done(true)
            },
            navigate = {},
            openMoreInfo = { moreInfos += it },
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
            haConfig = { cfg },
        )
    }

    private fun mount(view: View, w: Int = 600, h: Int = 400): View {
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
        return view
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun visibleTexts(v: View): List<String> =
        all(v).filterIsInstance<TextView>().filter { it.isShown && !it.text.isNullOrEmpty() }.map { it.text.toString() }

    // ---- p3 #19: buttons row explicitly empty name: "" ----

    @Test
    fun buttonsRowKeepsExplicitEmptyNameBlankFrom202611AndExpandsOn202610() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        }
        val json = """{"type":"entities","entities":[{"type":"buttons","entities":[{"entity":"light.desk","show_name":true,"name":""}]}]}"""

        for (ver in listOf("2026.11.0", "2026.12.0")) {
            val card = EntitiesCardView(ctx(store, version = ver), LovelaceParser.parseCard(JSONObject(json))!!)
            mount(card)
            assertEquals("HA $ver keeps explicit empty name blank", emptyList<String>(), visibleTexts(card))
            val chip = all(card).single { it.isClickable && it.contentDescription == "Desk" }
            assertNotNull(chip)
        }

        val older = EntitiesCardView(ctx(store, version = "2026.10.5"), LovelaceParser.parseCard(JSONObject(json))!!)
        mount(older)
        assertEquals("HA 2026.10 expands falsy empty name to entity name", listOf("Desk"), visibleTexts(older))

        val implicitShow = """{"type":"entities","entities":[{"type":"buttons","entities":[{"entity":"light.desk","name":""}]}]}"""
        val omitted = EntitiesCardView(ctx(store, version = "2026.10.5"), LovelaceParser.parseCard(JSONObject(implicitShow))!!)
        mount(omitted)
        assertEquals("without show_name, empty name is falsy on 2026.10 too", emptyList<String>(), visibleTexts(omitted))
    }

    // ---- p5 #12: icon-only entity badge accessible name ----

    @Test
    fun iconOnlyEntityBadgeUsesConfiguredAccessibleName() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall light")))
        }
        val context = ctx(store, version = "2026.12.0")
        val view = VitroView(activity, store, Color.BLACK)

        val custom = view.buildBadge(
            CardConfig("entity", JSONObject("""{"type":"entity","entity":"light.hall","name":"Reading lamp","show_state":false}""")),
            context,
        )!!
        mount(custom)
        assertEquals(emptyList<String>(), visibleTexts(custom))
        assertEquals("Reading lamp", custom.contentDescription?.toString())

        val structured = view.buildBadge(
            CardConfig("entity", JSONObject("""{"type":"entity","entity":"light.hall","name":{"type":"text","text":"Desk"},"show_state":false}""")),
            context,
        )!!
        mount(structured)
        assertEquals("Desk", structured.contentDescription?.toString())

        val inert = view.buildBadge(
            CardConfig("entity", JSONObject("""{"type":"entity","entity":"light.hall","name":"Reading lamp","show_state":false,"tap_action":{"action":"none"}}""")),
            context,
        )!!
        mount(inert)
        assertNull("non-button icon-only badge omits aria-label", inert.contentDescription)
    }

    // ---- p3 #17: Picture Glance inert icons ----

    @Test
    fun pictureGlanceInertIconsStayOutOfKeyboardFocus() {
        val json = """{
            "type": "picture-glance",
            "image": "/local/room.png",
            "entities": [
                {"entity": "light.desk", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}},
                {"entity": "light.wall", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}, "double_tap_action": {"action": "none"}},
                {"entity": "light.dbl", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}, "double_tap_action": {"action": "more-info"}},
                {"entity": "light.hold", "tap_action": {"action": "none"}, "hold_action": {"action": "toggle"}},
                {"entity": "light.tapnone", "tap_action": {"action": "none"}},
                {"entity": "light.lamp"}
            ]
        }"""

        for (version in listOf("2026.12.0", "2027.1.0")) {
            val store = EntityStore().apply {
                putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk")))
                putLocal(EntityState("light.wall", "off", mapOf("friendly_name" to "Wall")))
                putLocal(EntityState("light.dbl", "off", mapOf("friendly_name" to "Double")))
                putLocal(EntityState("light.hold", "off", mapOf("friendly_name" to "Hold")))
                putLocal(EntityState("light.tapnone", "off", mapOf("friendly_name" to "TapNone")))
                putLocal(EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp")))
            }
            val moreInfos = ArrayList<String>()
            val card = PictureCardView(ctx(store, version = version, moreInfos = moreInfos), LovelaceParser.parseCard(JSONObject(json))!!)
            VitroAccess.install(card)
            mount(card)
            VitroAccess.applyDefaults(card)

            fun iconNamed(prefix: String) = all(card).single { it.contentDescription?.toString()?.startsWith(prefix) == true }
            val inert = iconNamed("Desk : ")
            val inertDoubleNone = iconNamed("Wall : ")
            val doubleOnly = iconNamed("Double : ")
            val explicitHold = iconNamed("Hold : ")
            val tapNoneOnly = iconNamed("TapNone : ")
            val active = iconNamed("Lamp : ")

            for (view in listOf(inert, inertDoubleNone)) {
                assertFalse("$version: inert icon is not clickable", view.isClickable)
                assertFalse("$version: inert icon is not long-clickable", view.isLongClickable)
                assertFalse("$version: inert icon is not focusable", view.isFocusable)
                assertFalse("$version: inert icon is not an a11y control", VitroAccess.isControl(view))
            }
            assertTrue("$version: double-tap-only icon stays clickable and focusable", doubleOnly.isClickable && !doubleOnly.isLongClickable && doubleOnly.isFocusable)
            assertTrue("$version: explicit hold icon stays long-clickable and focusable", !explicitHold.isClickable && explicitHold.isLongClickable && explicitHold.isFocusable)
            assertTrue("$version: tap_action: none with default hold stays long-clickable and focusable", !tapNoneOnly.isClickable && tapNoneOnly.isLongClickable && tapNoneOnly.isFocusable)
            assertTrue("$version: active icon stays clickable and focusable", active.isClickable && active.isFocusable)

            // Double-tap-only icon: single finger tap does nothing; double finger tap, TalkBack ACTION_CLICK, and D-pad Center fire double_tap_action.
            fun fingerTap(v: View) {
                val t = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
                val up = MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_UP, 10f, 10f, 0)
                v.dispatchTouchEvent(down)
                v.dispatchTouchEvent(up)
                down.recycle()
                up.recycle()
            }
            fingerTap(doubleOnly)
            shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
            assertEquals("$version: single finger tap on double-tap-only icon does nothing", emptyList<String>(), moreInfos)

            fingerTap(doubleOnly)
            fingerTap(doubleOnly)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("$version: double finger tap runs double_tap_action", listOf("light.dbl"), moreInfos)

            moreInfos.clear()
            assertTrue(doubleOnly.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("$version: TalkBack ACTION_CLICK runs double_tap_action", listOf("light.dbl"), moreInfos)

            moreInfos.clear()
            doubleOnly.requestFocus()
            doubleOnly.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
            doubleOnly.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("$version: D-pad Center runs double_tap_action", listOf("light.dbl"), moreInfos)

            // Subsequent state update + applyDefaults must not re-enable focus/click on inert icons.
            store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
            store.putLocal(EntityState("light.wall", "on", mapOf("friendly_name" to "Wall")))
            shadowOf(Looper.getMainLooper()).idle()
            VitroAccess.applyDefaults(card)
            assertFalse("$version: still not clickable after update", inert.isClickable)
            assertFalse("$version: still not focusable after update", inert.isFocusable)
            assertFalse("$version: double_tap_action: none still not clickable after update", inertDoubleNone.isClickable)
            assertFalse("$version: double_tap_action: none still not focusable after update", inertDoubleNone.isFocusable)
        }
    }

    @Test
    fun rapidDoubleStepperPressAdvancesTwiceBeforeStateReturns() {
        // 1. Target humidity (style: buttons): two rapid presses before any state returns send 51 then 52.
        val humStore = EntityStore().apply {
            putLocal(EntityState("humidifier.bath", "on", mapOf("friendly_name" to "Bath", "humidity" to 50, "min_humidity" to 20, "max_humidity" to 80, "target_humidity_step" to 1)))
        }
        val humCalls = ArrayList<Call>()
        val humTile = TileCardView(
            ctx(humStore, humCalls, deferAnswers = true),
            LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"humidifier.bath","features":[{"type":"target-humidity","style":"buttons"}]}"""))!!,
        )
        mount(humTile)
        val humPlus = all(humTile).filterIsInstance<ControlNumberButtons>().single { it.isShown }.getChildAt(2)
        humPlus.performClick()
        humPlus.performClick()
        assertEquals(
            "two rapid humidity presses advance one step each before any state returns",
            listOf(51, 52),
            humCalls.map { it.data?.getInt("humidity") },
        )

        // 2. Numeric input (style: buttons): two rapid presses before any state returns send 41 then 42.
        val numStore = EntityStore().apply {
            putLocal(EntityState("input_number.level", "40", mapOf("friendly_name" to "Level", "min" to 0, "max" to 100, "step" to 1)))
        }
        val numCalls = ArrayList<Call>()
        val numTile = TileCardView(
            ctx(numStore, numCalls, deferAnswers = true),
            LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"input_number.level","features":[{"type":"numeric-input","style":"buttons"}]}"""))!!,
        )
        mount(numTile)
        val numPlus = all(numTile).filterIsInstance<ControlNumberButtons>().single { it.isShown }.getChildAt(2)
        numPlus.performClick()
        numPlus.performClick()
        assertEquals(
            "two rapid numeric-input presses advance one step each before any state returns",
            listOf(41L, 42L),
            numCalls.map { it.data?.getLong("value") },
        )

        // 3. Media player volume buttons: two rapid presses before any state returns send 0.45 then 0.50.
        val volStore = EntityStore().apply {
            putLocal(EntityState("media_player.speaker", "playing", mapOf("friendly_name" to "Speaker", "supported_features" to 4, "volume_level" to 0.4)))
        }
        val volCalls = ArrayList<Call>()
        val volTile = TileCardView(
            ctx(volStore, volCalls, deferAnswers = true),
            LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"media_player.speaker","features":[{"type":"media-player-volume-buttons","step":5}]}"""))!!,
        )
        mount(volTile)
        val volPlus = all(volTile).filterIsInstance<ControlNumberButtons>().single { it.isShown }.getChildAt(2)
        volPlus.performClick()
        volPlus.performClick()
        assertEquals(2, volCalls.size)
        assertEquals(0.45, volCalls[0].data!!.getDouble("volume_level"), 1e-6)
        assertEquals(0.50, volCalls[1].data!!.getDouble("volume_level"), 1e-6)
    }

    // ---- p2 #7: steppers spinbutton role & keyboard shortcuts ----

    @Test
    fun numericInputButtonsExposeAdjustableSpinbuttonAndShortcuts() {
        val store = EntityStore().apply {
            putLocal(EntityState("input_number.level", "40", mapOf("friendly_name" to "Level", "min" to 0, "max" to 100, "step" to 1, "unit_of_measurement" to "%")))
        }
        val calls = ArrayList<Call>()
        val tile = TileCardView(
            ctx(store, calls),
            LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"input_number.level","features":[{"type":"numeric-input","style":"buttons"}]}"""))!!,
        )
        mount(tile)

        val stepper = all(tile).filterIsInstance<ControlNumberButtons>().single { it.isShown }
        val valueNode = stepper.getChildAt(0)
        assertTrue("center value is focusable", valueNode.isFocusable)

        val info = valueNode.createAccessibilityNodeInfo()
        assertEquals("android.widget.SeekBar", info.className)
        assertNotNull("exposes range info", info.rangeInfo)
        assertEquals(0f, info.rangeInfo.min, 0f)
        assertEquals(100f, info.rangeInfo.max, 0f)
        assertEquals(40f, info.rangeInfo.current, 0f)
        assertTrue(info.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD })
        assertTrue(info.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD })

        fun sendKey(code: Int) {
            assertTrue("key $code handled", valueNode.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
            valueNode.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            shadowOf(Looper.getMainLooper()).idle()
        }

        // Up and Down always leave focus to Android's focus search instead of trapping the user.
        assertFalse(valueNode.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        assertFalse(valueNode.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))

        sendKey(KeyEvent.KEYCODE_MOVE_END)
        assertEquals(100L, calls.last().data?.getLong("value"))
        // At max, Right lets focus move on.
        assertFalse(valueNode.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))

        sendKey(KeyEvent.KEYCODE_MOVE_HOME)
        assertEquals(0L, calls.last().data?.getLong("value"))
        // At min, Left lets focus move on.
        assertFalse(valueNode.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))

        sendKey(KeyEvent.KEYCODE_PAGE_UP)
        assertEquals(10L, calls.last().data?.getLong("value"))

        sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(11L, calls.last().data?.getLong("value"))

        sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(10L, calls.last().data?.getLong("value"))

        sendKey(KeyEvent.KEYCODE_PAGE_DOWN)
        assertEquals(0L, calls.last().data?.getLong("value"))

        assertTrue(valueNode.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1L, calls.last().data?.getLong("value"))

        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 55f) }
        assertTrue(valueNode.performAccessibilityAction(android.R.id.accessibilityActionSetProgress, args))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(55L, calls.last().data?.getLong("value"))
    }

    @Test
    fun temperatureHumidityAndVolumeButtonsSupportKeyboardShortcuts() {
        val store = EntityStore().apply {
            putLocal(EntityState("climate.den", "heat", mapOf("friendly_name" to "Den", "supported_features" to 1, "temperature" to 21.0, "min_temp" to 15.0, "max_temp" to 30.0, "target_temp_step" to 0.5)))
            putLocal(EntityState("humidifier.bed", "on", mapOf("friendly_name" to "Bed", "humidity" to 45, "min_humidity" to 30, "max_humidity" to 80, "target_humidity_step" to 5)))
            putLocal(EntityState("media_player.avr", "playing", mapOf("friendly_name" to "AVR", "supported_features" to 4, "volume_level" to 0.5)))
        }
        val calls = ArrayList<Call>()

        val tempTile = TileCardView(
            ctx(store, calls),
            LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"climate.den","features":[{"type":"target-temperature","style":"buttons"}]}"""))!!,
        )
        mount(tempTile)
        val tempValue = all(tempTile).filterIsInstance<ControlNumberButtons>().single { it.isShown }.getChildAt(0)
        ShadowChoreographer.setPaused(true)
        assertTrue(tempValue.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END)))
        ShadowLooper.idleMainLooper(1000, TimeUnit.MILLISECONDS)
        assertEquals("climate", calls.last().domain)
        assertEquals("set_temperature", calls.last().service)
        assertEquals(30.0, calls.last().data!!.getDouble("temperature"), 1e-6)
        ShadowChoreographer.setPaused(false)

        val humTile = TileCardView(
            ctx(store, calls),
            LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"humidifier.bed","features":[{"type":"target-humidity","style":"buttons"}]}"""))!!,
        )
        mount(humTile)
        val humValue = all(humTile).filterIsInstance<ControlNumberButtons>().single { it.isShown }.getChildAt(0)
        assertTrue(humValue.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("humidifier", calls.last().domain)
        assertEquals("set_humidity", calls.last().service)
        assertEquals(80, calls.last().data!!.getInt("humidity"))

        val volTile = TileCardView(
            ctx(store, calls),
            LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"media_player.avr","features":[{"type":"media-player-volume-buttons"}]}"""))!!,
        )
        mount(volTile)
        val volValue = all(volTile).filterIsInstance<ControlNumberButtons>().single { it.isShown }.getChildAt(0)
        assertTrue(volValue.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_HOME)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("media_player", calls.last().domain)
        assertEquals("volume_set", calls.last().service)
        assertEquals(0.0, calls.last().data!!.getDouble("volume_level"), 1e-6)
    }

    // ---- p2 #8: mode selectors radio group label, focus-on-selection & non-trapping arrows ----

    @Test
    fun modeSelectorsHaveRadioGroupLabelFocusSelectedAndMoveWithoutWrapping() {
        val store = EntityStore().apply {
            putLocal(EntityState("climate.den", "cool", mapOf("friendly_name" to "Den", "hvac_modes" to listOf("heat", "cool"))))
        }
        val calls = ArrayList<Call>()
        val card = ThermostatCardView(
            ctx(store, calls),
            LovelaceParser.parseCard(JSONObject("""{"type":"thermostat","entity":"climate.den","features":[{"type":"climate-hvac-modes","hvac_modes":["heat","cool"],"style":"icons"}]}"""))!!,
        )
        mount(card)

        val select = all(card).filterIsInstance<HaControlSelect>().single { it.isShown }
        assertEquals(HaText.ui("ui.card.climate.mode"), select.contentDescription?.toString())

        val groupNode = select.createAccessibilityNodeInfo()
        assertEquals("android.widget.RadioGroup", groupNode.className)
        assertEquals(2, groupNode.collectionInfo.columnCount)
        assertEquals(AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE, groupNode.collectionInfo.selectionMode)

        val heat = select.getChildAt(0)
        val cool = select.getChildAt(1)
        // Entering the radio group focuses the selected option (cool), not the first option.
        val focusables = ArrayList<View>()
        select.addFocusables(focusables, View.FOCUS_FORWARD, View.FOCUSABLES_ALL)
        assertEquals(listOf(cool), focusables)
        assertTrue(select.requestFocus())
        assertTrue("selected option gets focus on entry", cool.isFocused)
        assertFalse(heat.isFocused)

        // At the last option (cool), Right lets focus move on instead of wrapping.
        assertFalse(cool.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        // Up and Down always let focus leave the row.
        assertFalse(cool.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        assertFalse(cool.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))

        // Left moves to heat without committing; Left again at heat lets focus leave.
        assertTrue(cool.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
        assertTrue("moved left to heat", heat.isFocused)
        assertTrue("arrow only moves focus", calls.isEmpty())
        assertFalse(heat.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))

        // Space dispatches through performClick() (the guarded click listener) once across DOWN + UP.
        assertTrue(heat.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)))
        assertTrue(heat.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, calls.size)
        assertEquals("set_hvac_mode", calls.single().service)
        assertEquals("heat", calls.single().data?.getString("hvac_mode"))

        // Enter also goes through performClick(): replacing the click listener proves it doesn't bypass it.
        var clicks = 0
        cool.setOnClickListener { clicks++ }
        assertTrue(heat.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertTrue(cool.isFocused)
        assertTrue(cool.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertTrue(cool.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
        assertEquals("Enter routed through performClick()", 1, clicks)
    }

    @Test
    fun arrowKeysWalkThroughModeRowAndNumberButtonsWithoutTrappingFocusInLtrAndRtl() {
        fun pressArrow(root: ViewGroup, keyCode: Int): View? {
            val focused = root.findFocus() ?: return null
            if (focused.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))) {
                focused.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                return root.findFocus()
            }
            val dir = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
                else -> return root.findFocus()
            }
            FocusFinder.getInstance().findNextFocus(root, focused, dir)?.requestFocus(dir)
            return root.findFocus()
        }

        fun sandwich(tile: View): Triple<LinearLayout, View, View> {
            val above = FrameLayout(activity).apply { isFocusable = true; isClickable = true }
            val below = FrameLayout(activity).apply { isFocusable = true; isClickable = true }
            val stack = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(above, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 48))
                addView(tile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(below, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 48))
            }
            mount(stack, w = 600, h = 600)
            return Triple(stack, above, below)
        }

        for (rtl in listOf(false, true)) {
            HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
            try {
                // 1. Mode row (climate-hvac-modes): Down enters selected option (cool), visual Left/Right move inside
                //    without wrapping, Down leaves to control below, Up walks back to control above.
                val modeStore = EntityStore().apply {
                    putLocal(EntityState("climate.den", "cool", mapOf("friendly_name" to "Den", "hvac_modes" to listOf("heat", "cool"))))
                }
                val modeTile = TileCardView(
                    ctx(modeStore),
                    LovelaceParser.parseCard(
                        JSONObject("""{"type":"tile","entity":"climate.den","tap_action":{"action":"none"},"icon_tap_action":{"action":"none"},"features":[{"type":"climate-hvac-modes","hvac_modes":["heat","cool"],"style":"icons"}]}"""),
                    )!!,
                )
                val (modeStack, modeAbove, modeBelow) = sandwich(modeTile)
                val select = all(modeTile).filterIsInstance<HaControlSelect>().single { it.isShown }
                val heat = select.getChildAt(0)
                val cool = select.getChildAt(1)

                assertTrue(modeAbove.requestFocus())
                assertEquals("rtl=$rtl: Down enters mode row on selected option", cool, pressArrow(modeStack, KeyEvent.KEYCODE_DPAD_DOWN))
                // Visually toward heat: Left in LTR (heat is left of cool), Right in RTL (heat is right of cool).
                val towardHeat = if (rtl) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                val towardCool = if (rtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                assertEquals("rtl=$rtl: visual arrow moves to heat", heat, pressArrow(modeStack, towardHeat))
                assertEquals("rtl=$rtl: edge arrow does not wrap back to cool", heat, pressArrow(modeStack, towardHeat))
                assertEquals("rtl=$rtl: opposite visual arrow moves back to cool", cool, pressArrow(modeStack, towardCool))
                assertEquals("rtl=$rtl: Down leaves mode row to control below", modeBelow, pressArrow(modeStack, KeyEvent.KEYCODE_DPAD_DOWN))
                assertEquals("rtl=$rtl: Up re-enters mode row on selected option", cool, pressArrow(modeStack, KeyEvent.KEYCODE_DPAD_UP))
                assertEquals("rtl=$rtl: Up leaves mode row to control above", modeAbove, pressArrow(modeStack, KeyEvent.KEYCODE_DPAD_UP))

                // 2. Number buttons (numeric-input): Down enters center value, Right increments & Left decrements in
                //    both LTR and RTL (HA meaning), Down leaves to control below, Up walks back to control above.
                val numStore = EntityStore().apply {
                    putLocal(EntityState("input_number.level", "40", mapOf("friendly_name" to "Level", "min" to 0, "max" to 100, "step" to 1)))
                }
                val numCalls = ArrayList<Call>()
                val numTile = TileCardView(
                    ctx(numStore, numCalls),
                    LovelaceParser.parseCard(
                        JSONObject("""{"type":"tile","entity":"input_number.level","tap_action":{"action":"none"},"icon_tap_action":{"action":"none"},"features":[{"type":"numeric-input","style":"buttons"}]}"""),
                    )!!,
                )
                val (numStack, numAbove, numBelow) = sandwich(numTile)
                val stepper = all(numTile).filterIsInstance<ControlNumberButtons>().single { it.isShown }
                val valueNode = stepper.getChildAt(0)

                assertTrue(numAbove.requestFocus())
                assertEquals("rtl=$rtl: Down enters number buttons on value", valueNode, pressArrow(numStack, KeyEvent.KEYCODE_DPAD_DOWN))
                assertEquals("rtl=$rtl: Right stays on value and increments", valueNode, pressArrow(numStack, KeyEvent.KEYCODE_DPAD_RIGHT))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("rtl=$rtl: Right increments by step", 41L, numCalls.last().data?.getLong("value"))
                assertEquals("rtl=$rtl: Left stays on value and decrements", valueNode, pressArrow(numStack, KeyEvent.KEYCODE_DPAD_LEFT))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("rtl=$rtl: Left decrements by step", 40L, numCalls.last().data?.getLong("value"))
                assertEquals("rtl=$rtl: Down leaves number buttons to control below", numBelow, pressArrow(numStack, KeyEvent.KEYCODE_DPAD_DOWN))
                assertEquals("rtl=$rtl: Up returns to number buttons", valueNode, pressArrow(numStack, KeyEvent.KEYCODE_DPAD_UP))
                assertEquals("rtl=$rtl: Up leaves number buttons to control above", numAbove, pressArrow(numStack, KeyEvent.KEYCODE_DPAD_UP))
            } finally {
                HaLocale.set(FrontendLocale(), notify = false)
            }
        }
    }

    @Test
    fun alarmSelectAndFanSpeedModeSelectorsExposeGroupLabels() {
        val store = EntityStore().apply {
            putLocal(EntityState("alarm_control_panel.home", "disarmed", mapOf("friendly_name" to "Alarm", "supported_features" to 3)))
            putLocal(EntityState("input_select.mode", "day", mapOf("friendly_name" to "Mode", "options" to listOf("day", "night"))))
            putLocal(EntityState("fan.desk", "on", mapOf("friendly_name" to "Desk", "supported_features" to 1, "percentage" to 50, "percentage_step" to 50)))
        }
        val context = ctx(store)

        val alarm = TileCardView(context, LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"alarm_control_panel.home","features":[{"type":"alarm-modes"}]}"""))!!)
        mount(alarm)
        assertEquals(
            HaText.ui("ui.card.alarm_control_panel.modes_label"),
            all(alarm).filterIsInstance<HaControlSelect>().single { it.isShown }.contentDescription?.toString(),
        )

        val sel = TileCardView(context, LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"input_select.mode","features":[{"type":"select-options","style":"buttons"}]}"""))!!)
        mount(sel)
        assertEquals(
            HaText.ui("ui.card.select.option"),
            all(sel).filterIsInstance<HaControlSelect>().single { it.isShown }.contentDescription?.toString(),
        )

        val fan = TileCardView(context, LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"fan.desk","features":[{"type":"fan-speed","style":"buttons"}]}"""))!!)
        mount(fan)
        assertEquals(
            HaDisplay.attributeName(store["fan.desk"]!!, "percentage"),
            all(fan).filterIsInstance<HaControlSelect>().single { it.isShown }.contentDescription?.toString(),
        )
    }

    // ---- p2 #12: off-state light-color-temp track dimming gated to HA 2026.11+ ----

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun offStateLightColorTempTrackIsFullStrengthOn202610AndDimmedFrom202611() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("color_temp"))))
        }
        val json = """{"type":"tile","entity":"light.desk","features":[{"type":"light-color-temp"}]}"""

        fun centerPixel(version: String): Int {
            val tile = TileCardView(ctx(store, version = version), LovelaceParser.parseCard(JSONObject(json))!!)
            mount(tile)
            val bar = all(tile).filterIsInstance<HaColorTempBarView>().single { it.isShown }
            bar.measure(
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(42, View.MeasureSpec.EXACTLY),
            )
            bar.layout(0, 0, 120, 42)
            val bmp = Bitmap.createBitmap(120, 42, Bitmap.Config.ARGB_8888)
            bar.draw(Canvas(bmp))
            return bmp.getPixel(60, 21)
        }

        val oct = centerPixel("2026.10.5")
        val nov = centerPixel("2026.11.0")
        val dec = centerPixel("2026.12.0")

        assertEquals("2026.10 keeps off Kelvin track at full opacity", 255, Color.alpha(oct))
        assertEquals("2026.11 dims off Kelvin track to 40% opacity", Math.round(0.4f * 255), Color.alpha(nov))
        assertEquals("2026.12 dims off Kelvin track to 40% opacity", Math.round(0.4f * 255), Color.alpha(dec))
    }
}
