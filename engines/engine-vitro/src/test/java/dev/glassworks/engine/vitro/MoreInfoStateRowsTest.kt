/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Typeface
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.MoreInfoLogbookView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoStateCard
import dev.glassworks.engine.vitro.cards.StateCardRow
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.testing.RepoFiles
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.junit.Rule

/**
 * The state rows of HA's default More Info view that Vitro's sheet draws ([MoreInfoStateCard], frontend 20261125.1):
 * a select's menu, a button's Press, an alert's toggle, an event's last event, the display row when unavailable; and
 * a logbook card entry's tap, which hands off to HA's own dialog. The parity cases `more-info-select`,
 * `more-info-input-select`, `more-info-button`, `more-info-input-button`, `more-info-alert-*` and `more-info-event`
 * compare the drawn rows with HA's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoStateRowsTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** 2026-11-12 10:08 in Chicago, as the parity harness's fixed instant. */
    private val now = 1_794_499_680_000L

    private val services = ArrayList<Triple<String, String, JSONObject?>>()
    private val pending = ArrayList<(Boolean) -> Unit>()
    private val openedNatively = ArrayList<String>()
    private val wsSubs = ArrayList<(JSONObject) -> Unit>()

    @After fun tearDown() = HaDisplay.reset()

    private fun context(store: EntityStore, components: List<String>? = null) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> services += Triple(d, s, data) },
        callServiceThen = { d, s, data, _, done ->
            services += Triple(d, s, data)
            pending += done
        },
        navigate = {}, openMoreInfo = { openedNatively += it }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haConfig = { if (components == null) JSONObject() else JSONObject().put("components", JSONArray(components)) },
        subscribeWs = { _, onEvent, _ ->
            wsSubs += onEvent
            ({})
        },
        now = { now },
    )

    private fun idle() = ShadowLooper.idleMainLooper()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }

    private fun store(vararg states: EntityState) = EntityStore().apply { states.forEach(::putLocal) }

    private fun open(store: EntityStore, id: String): MoreInfoSheet {
        val sheet = MoreInfoSheet(context(store)) {}
        activity.setContentView(sheet)
        sheet.show(id)
        idle()
        return sheet
    }

    private fun MoreInfoSheet.row(): MoreInfoStateCard = all(this).filterIsInstance<MoreInfoStateCard>().single()

    private fun withHebrewPage(check: () -> Unit) {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(language = "he"), notify = false)
            check()
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    private fun MoreInfoStateCard.show(state: EntityState): ViewGroup {
        bind(state)
        measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
        return getChildAt(0) as ViewGroup
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun stateInfoFollowsTheHebrewPageButValuesWithUnitsStayLtr() = withHebrewPage {
        val state = EntityState("sensor.cycle", "idle", mapOf("friendly_name" to "2. Kitchen"), now / 1000.0 - 10800)
        val row = MoreInfoStateCard(context(store(state)), state.entityId)
        val line = row.show(state)
        val badge = line.getChildAt(0)
        val labels = line.getChildAt(1) as ViewGroup
        val name = labels.getChildAt(0) as TextView
        val time = labels.getChildAt(1) as TextView
        val value = line.getChildAt(2) as TextView
        assertEquals("badge at inline start", line.width, badge.right)
        assertEquals("state at inline end", 0, value.left)
        assertTrue(labels.left > value.right && labels.right < badge.left)
        for (label in listOf(name, time, value)) {
            assertEquals(label.text.toString(), Layout.DIR_RIGHT_TO_LEFT, label.layout.getParagraphDirection(0))
        }
        for (label in listOf(name, time)) {
            assertEquals("aligned to the right", label.width.toFloat(), label.layout.getLineRight(0), 1f)
        }
        for (unit in listOf("°C", "מטר")) {
            row.show(state.copy(state = "21", attributes = state.attributes + ("unit_of_measurement" to unit)))
            assertEquals(unit, Layout.DIR_LEFT_TO_RIGHT, value.layout.getParagraphDirection(0))
        }
        row.show(state)
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, value.layout.getParagraphDirection(0))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hebrewEventLinesAlignAtTheLeftEdge() = withHebrewPage {
        val state = EntityState("event.doorbell", "2026-11-12T15:43:00+00:00",
            mapOf("event_type" to "pressed", "event_types" to listOf("pressed"), "friendly_name" to "פעמון"))
        val row = MoreInfoStateCard(context(store(state)), state.entityId)
        val column = row.show(state).getChildAt(2) as ViewGroup
        assertEquals(0, column.left)
        val type = column.getChildAt(1) as TextView
        assertTrue(type.width < column.width)
        assertEquals(0, type.left)
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, type.layout.getParagraphDirection(0))
    }

    @Test fun unavailableNumbersShowPlainTextAndRecoverTheirEditor() {
        for (domain in listOf("number", "input_number")) for (mode in listOf("box", "slider")) {
            val offline = EntityState("$domain.offset", "unavailable", mapOf(
                "friendly_name" to "Offset", "mode" to mode, "min" to -5, "max" to 5, "step" to 0.5,
            ))
            val values = store(offline)
            val sheet = open(values, offline.entityId)
            fun checkOffline() {
                assertTrue(all(sheet).none { it is StateCardRow })
                assertTrue("Unavailable" in texts(sheet.row()))
            }
            checkOffline()
            for (reading in listOf("unknown", "1.5")) {
                values.putLocal(offline.copy(state = reading))
                idle()
                assertEquals(1, all(sheet).filterIsInstance<StateCardRow>().size)
                values.putLocal(offline)
                idle()
                checkOffline()
            }
            assertTrue(services.isEmpty())
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w360dp-h760dp-port-mdpi")
    fun aLongNoticeWrapsBesideTheNameAndShrinksAgain() {
        val notice = "The north entrance is closed for repairs. Use the south entrance by the parking lot until Friday afternoon."
        val state = EntityState("sensor.notice", notice, mapOf("friendly_name" to "Transit"))
        val row = MoreInfoStateCard(context(store(state)), state.entityId)
        fun show(text: String): TextView {
            row.bind(state.copy(state = text))
            row.measure(View.MeasureSpec.makeMeasureSpec(312, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)
            return (row.getChildAt(0) as ViewGroup).getChildAt(2) as TextView
        }
        show("Open")
        val short = row.height
        val value = show(notice)
        assertTrue("the entire message wraps", value.lineCount > 1 && value.layout.getLineEnd(value.lineCount - 1) >= notice.length)
        assertTrue("the name and icon have 120 px plus the gap", value.left >= 136)
        assertTrue("the row fits every line", row.height >= value.layout.height && row.height > short)
        show("Open")
        assertEquals("the row shrinks again", short, row.height)
    }

    private fun dryer(state: String = "Cotton") =
        EntityState(DRYER, state, mapOf("options" to listOf("Cotton", "Synthetics", "Wool"), "friendly_name" to "Dryer Program"))

    // ---- select, input_select ----

    @Test
    fun aSelectsDialogIsItsMenuThenTheHistoryAndTheActivity() {
        val sheet = open(store(dryer()), DRYER)
        assertEquals("select", sheet.row().shownType)
        val shown = texts(sheet)
        // state-card-select: the badge and the menu (its label hidden), no name or time.
        assertTrue(shown.toString(), "Cotton" in shown)
        assertFalse(shown.toString(), "Dryer Program" in shown.drop(1))
        assertTrue(shown.toString(), shown.indexOf("Cotton") < shown.indexOf("History"))
        assertTrue(shown.toString(), shown.indexOf("History") < shown.indexOf("Activity"))
        assertEquals(1, all(sheet).filterIsInstance<MoreInfoLogbookView>().size)
        // The old option list is gone: one control, not a row per option.
        assertFalse(shown.toString(), "Wool" in shown)
    }

    /** The option list a select menu opened ([MoreInfoSelectOptionsTest]): its rows, by label. */
    private fun optionRows(): List<View> {
        val popup = shadowOf(activity.application).latestPopupWindow
        assertTrue("the option list is open", popup.isShowing)
        return all(popup.contentView).filter { it is android.widget.LinearLayout && it.contentDescription != null }
    }

    @Test
    fun pickingAnotherOptionSelectsIt() {
        val sheet = open(store(dryer()), DRYER)
        val menu = all(sheet.row()).single { it.contentDescription?.toString() == "Program, Cotton" || it.contentDescription?.toString() == "Dryer Program, Cotton" }
        menu.performClick()
        idle()
        val items = optionRows()
        assertEquals(listOf("Cotton", "Synthetics", "Wool"), items.map { it.contentDescription.toString() })
        assertTrue("the selected option is highlighted", items[0].isSelected)
        items[2].performClick()
        assertEquals(Triple("select", "select_option", "Wool"), services.single().let { Triple(it.first, it.second, it.third?.getString("option")) })
        // The selected one again sends nothing (`_selectedOptionChanged`).
        menu.performClick()
        idle()
        optionRows()[0].performClick()
        assertEquals(1, services.size)
    }

    @Test
    fun anInputSelectCallsItsOwnDomain() {
        val mode = EntityState("input_select.house_mode", "Day", mapOf("options" to listOf("Day", "Night")))
        val sheet = open(store(mode), mode.entityId)
        all(sheet.row()).single { it.contentDescription?.toString()?.endsWith(", Day") == true }.performClick()
        idle()
        optionRows()[1].performClick()
        assertEquals("input_select" to "select_option", services.single().first to services.single().second)
    }

    @Test
    fun anUnavailableSelectShowsTheDisplayRowUntilItComesBack() {
        val store = store(dryer("unavailable"))
        val sheet = open(store, DRYER)
        // stateCardType: an unavailable entity's row is state-card-display.
        assertEquals("display", sheet.row().shownType)
        assertTrue(texts(sheet).toString(), "Unavailable" in texts(sheet))
        store.putLocal(dryer("Wool"))
        idle()
        assertEquals("select", sheet.row().shownType)
        assertTrue(texts(sheet).toString(), "Wool" in texts(sheet))
    }

    @Test
    fun theBadgeAndTheMenuShareTheRowAsFlexboxShrinksThem() {
        // A 40 px badge, 8 px, a menu `width: 100%`: 48 px too wide, shared by their bases. The S1's sheet: 912 px.
        val (badge, menu) = MoreInfoStateCard.shares(912f)
        assertEquals(37.98f, badge, 0.01f)
        assertEquals(912f - 8f - badge, menu, 0.01f)
        // The tablet's 580 px dialog (532 px inside).
        assertEquals(36.64f, MoreInfoStateCard.shares(532f).first, 0.01f)
    }

    // ---- number, input_number ----

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w1080dp-h900dp-hdpi")
    fun numberRowsFollowThePageAndKeepTheEditableDigitsInOrder() {
        val previous = HaLocale.current
        try {
            for (language in listOf("he", "en")) {
                HaLocale.set(previous.copy(language = language), notify = false)
                for (domain in listOf("number", "input_number")) {
                    for (mode in listOf("slider", "box")) checkNumberRow(domain, mode, language == "he")
                }
            }
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    private fun checkNumberRow(domain: String, mode: String, rtl: Boolean) {
        val state = EntityState("$domain.target", "21.5", mapOf(
            "friendly_name" to "Room", "mode" to mode, "min" to 5, "max" to 30, "step" to 0.5, "unit_of_measurement" to "°C",
        ), lastChanged = now / 1000.0 - 7200)
        val row = all(open(store(state), state.entityId)).filterIsInstance<StateCardRow>().single()
        val badge = row.getChildAt(0)
        val labels = row.getChildAt(1)
        val control = row.getChildAt(2)
        val direction = if (rtl) Layout.DIR_RIGHT_TO_LEFT else Layout.DIR_LEFT_TO_RIGHT
        assertEquals("badge at inline start", if (rtl) row.width else badge.width, badge.right)
        assertEquals("control at inline end", if (rtl) 0 else row.width - control.width, control.left)
        assertEquals(Math.round(8 * activity.resources.displayMetrics.density), if (rtl) badge.left - labels.right else labels.left - badge.right)
        for (line in all(labels).filterIsInstance<TextView>()) {
            assertEquals(direction, line.layout.getParagraphDirection(0))
            if (rtl) assertEquals(line.width.toFloat(), line.layout.getLineRight(0), 1f)
            else assertEquals(0f, line.layout.getLineLeft(0), 1f)
        }
        val shown = all(control).filterIsInstance<TextView>().filter { it.isShown }
        if (mode == "slider") {
            assertEquals("21.5\u00a0°C", shown.single().text.toString())
            assertEquals(direction, shown.single().layout.getParagraphDirection(0))
        } else {
            val digits = shown.single { it.text.toString() == "21.5" }
            val unit = shown.single { it.text.toString() == "°C" }
            assertEquals(Layout.DIR_LEFT_TO_RIGHT, digits.layout.getParagraphDirection(0))
            assertEquals(direction, unit.layout.getParagraphDirection(0))
            assertEquals(View.LAYOUT_DIRECTION_LTR, digits.layoutDirection)
            val gap = if (rtl) digits.left + digits.layout.getLineLeft(0) - digits.scrollX - unit.right
                else unit.left - (digits.left + digits.layout.getLineRight(0) - digits.scrollX)
            assertEquals("digits next to their unit", 0f, gap, 1f)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hebrewEntitiesNumberBoxStillPlacesItsUnitAfterTheDigits() {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(language = "he"), notify = false)
            val state = EntityState("input_number.target", "21.5", mapOf(
                "mode" to "box", "min" to 5, "max" to 30, "step" to 0.5, "unit_of_measurement" to "°C",
            ))
            val card = EntitiesCardView(context(store(state)), LovelaceParser.parseCard(
                JSONObject("""{"type":"entities","entities":["input_number.target"]}"""),
            ))
            activity.setContentView(card)
            idle()
            val input = all(card).filterIsInstance<EditText>().single()
            val unit = all(card).filterIsInstance<TextView>().single { it.text.toString() == "°C" }
            assertEquals(unit.left.toFloat(), input.left + input.layout.getLineRight(0) - input.scrollX, 1f)
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w1080dp-h900dp-hdpi")
    fun numberBoxCentersTheNameAndTimestampLikeStateInfo() {
        // more-info-input-number-box at 1.5x: the GeckoView row starts at y198. The two
        // 26 px text ranges start at y219 and y246, with their baselines 20 px below.
        val id = "input_number.guest_room_target"
        val state = EntityState(id, "21.5", mapOf(
            "friendly_name" to "Guest Room Target", "mode" to "box", "min" to 5, "max" to 30, "step" to 0.5,
        ), lastChanged = now / 1000.0 - 108000)
        val sheet = open(store(state), id)
        val row = all(sheet).filterIsInstance<StateCardRow>().single()
        val labels = all(row.getChildAt(1)).filterIsInstance<TextView>()
        assertEquals(96, row.height)
        assertEquals("Guest Room Target", labels.first().text.toString())
        assertTrue(labels.last().text.isNotEmpty())
        assertEquals(listOf(41, 68), labels.map { (it.parent as View).top + it.top + it.baseline })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w1080dp-h900dp-hdpi")
    fun onlyInputNumberInheritsNormalLineHeightInBothModes() {
        // state-card-number.ts:156-159 installs haStyle (1.6). state-card-input_number.ts:116
        // leaves state-info's time on the dialog's normal line (28 device px for 21 px Roboto).
        for (mode in listOf("box", "slider")) {
            for ((domain, height) in listOf("number" to 34, "input_number" to 28)) {
                val state = EntityState("$domain.target", "20", mapOf(
                    "mode" to mode, "min" to 5, "max" to 30, "step" to 1,
                ), lastChanged = now / 1000.0 - 108000)
                val row = all(open(store(state), state.entityId)).filterIsInstance<StateCardRow>().single()
                val time = all(row.getChildAt(1)).filterIsInstance<TextView>().last()
                assertEquals("$domain $mode", height, time.height)
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w1080dp-h900dp-hdpi")
    fun aTallInputNumberNameIsCenteredOnlyOnce() {
        val state = EntityState("input_number.target", "20", mapOf("mode" to "box", "min" to 5, "max" to 30, "step" to 1))
        val row = all(open(store(state), state.entityId)).filterIsInstance<StateCardRow>().single()
        val name = all(row.getChildAt(1)).filterIsInstance<GeckoCutText>().first()
        name.typeface = Typeface.createFromFile(File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/fonts/pacifico.ttf"))
        idle()
        assertTrue(name.lineBoxShiftPx < 0)
        assertEquals("GeckoCutText already centers the glyphs inside the first line", 0, name.top)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: the name is wider than the row
    fun aLongNumberNameGivesWayToItsControl() {
        // state-info shrinks to its 120 px min-width and ellipsizes; the `.flex` keeps its content (the slider, the box).
        val long = "A very long number name that would take the whole row of the dialog and then some more"
        for (state in listOf(
            EntityState("number.volume", "40", mapOf("friendly_name" to long, "mode" to "slider", "min" to 0, "max" to 100, "step" to 1)),
            EntityState("number.volume", "40", mapOf("friendly_name" to long, "mode" to "box", "min" to 0, "max" to 100, "step" to 1)),
        )) {
            val sheet = open(store(state), "number.volume")
            val row = all(sheet).filterIsInstance<StateCardRow>().single()
            val w = Math.round(400 * activity.resources.displayMetrics.density)
            row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)
            assertTrue("the control keeps its room: ${row.flexWidthPx}", row.flexWidthPx > 0)
            val control = row.getChildAt(2)
            val shown = all(control).filter { it.isShown && it !== control && it.width > 0 }
            assertTrue("a drawn control (${state.attributes["mode"]})", shown.isNotEmpty())
            assertTrue("the control ends at the row's end", control.right <= row.measuredWidth && control.left >= 0)
            val name = all(row).filterIsInstance<TextView>().first { it.text.toString() == long }
            assertTrue("the name alone is wider than the row", name.paint.measureText(long) > w)
            assertTrue("state-info ends where the `.flex` starts", (name.parent as View).right <= row.measuredWidth - row.flexWidthPx)
            // Android's ellipsis, or Gecko's cut (the "…" a run of its own where the last kept letter would kern against it).
            assertTrue("the name ellipsizes", (name.layout?.getEllipsisCount(0) ?: 0) > 0 || name.layout?.text?.toString()?.replace("﻿", "")?.endsWith("…") == true)
        }
    }

    // ---- scene ----

    /**
     * state-card-scene's row is `.horizontal.justified.layout`, with no `align-items`, so its small Activate button
     * (32 px) stretches to the 40 px row and draws at the row's top: its label's center is 16 px down, not 20 (#3097:
     * more-info-scene-members' "Activate" drew 6 device px lower in Vitro than in GeckoView).
     */
    @Test
    @Config(qualifiers = "w1080dp-h900dp-hdpi")
    fun aScenesActivateButtonSitsAtTheTopOfItsRow() {
        val scene = EntityState("scene.lights_on", "2026-11-12T15:00:00+00:00", mapOf("friendly_name" to "Lights on"))
        val sheet = open(store(scene), scene.entityId)
        assertEquals("scene", sheet.row().shownType)
        val button = all(sheet.row()).single { it is HaButton }
        val row = button.parent as View
        assertEquals(60, row.height)
        assertEquals(48, button.height)
        assertEquals(0, button.top)
    }

    // ---- button, input_button ----

    @Test
    fun pressPressesTheButtonAndShowsItsResult() {
        val button = EntityState("button.coffee_descale", "unknown", mapOf("friendly_name" to "Descale"))
        val sheet = open(store(button), button.entityId)
        assertEquals("button", sheet.row().shownType)
        val shown = texts(sheet)
        assertTrue(shown.toString(), "Descale" in shown && "Press" in shown)
        val press = all(sheet.row()).single { it.contentDescription?.toString() == "Press Descale" }
        press.performClick()
        press.performClick() // busy: one press at a time
        assertEquals(listOf("button" to "press"), services.map { it.first to it.second })
        pending.single()(true)
        idle()
        val label = all(press).filterIsInstance<TextView>().single()
        assertEquals("the result takes the label's place", 0f, label.alpha)
        ShadowLooper.idleMainLooper(MoreInfoStateCard.RESULT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(1f, label.alpha)
    }

    @Test
    fun anInputButtonPressesItsOwnDomain() {
        val bell = EntityState("input_button.ring", "unknown", mapOf("friendly_name" to "Ring"))
        val sheet = open(store(bell), bell.entityId)
        all(sheet.row()).single { it.contentDescription?.toString() == "Press Ring" }.performClick()
        assertEquals("input_button" to "press", services.single().first to services.single().second)
    }

    // ---- alert ----

    @Test
    fun anActiveAlertHasItsToggleAndATapAcknowledgesIt() {
        val alert = EntityState("alert.freezer", "on", mapOf("friendly_name" to "Freezer door open"))
        val store = store(alert)
        val sheet = open(store, alert.entityId)
        assertEquals("alert", sheet.row().shownType)
        val toggle = all(sheet.row()).filterIsInstance<HaSwitchView>().single()
        assertTrue(toggle.isShown && toggle.isOn)
        toggle.performClick()
        assertEquals("alert" to "turn_off", services.single().first to services.single().second)
        assertFalse("switched at once", toggle.isOn)
        // No new state within 2 s: back to the alert's own.
        ShadowLooper.idleMainLooper(MoreInfoStateCard.TOGGLE_RESYNC_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(toggle.isOn)
        // Acknowledged ("off") is still active: the toggle shows, off, and a tap turns it on again.
        store.putLocal(alert.copy(state = "off"))
        idle()
        assertTrue(toggle.isShown)
        assertFalse(toggle.isOn)
        toggle.performClick()
        assertEquals("turn_on", services.last().second)
    }

    @Test
    fun anIdleAlertShowsItsState() {
        val alert = EntityState("alert.garage", "idle", mapOf("friendly_name" to "Garage left open"))
        val sheet = open(store(alert), alert.entityId)
        assertFalse(all(sheet.row()).filterIsInstance<HaSwitchView>().single().isShown)
        assertTrue(texts(sheet).toString(), "Idle" in texts(sheet))
    }

    @Test
    fun anAlertsTimelineIsRedOnAndOrangeAcknowledged() {
        // stateColorProperties: --state-alert-on-color (red), --state-alert-off-color (orange), idle the inactive grey.
        val alert = EntityState("alert.garage", "idle", emptyMap())
        val ctx = context(store(alert))
        assertEquals(0xFFF44336.toInt(), HaTimelineChart.stateColor(ctx, alert.entityId, "on"))
        assertEquals(0xFFFF9800.toInt(), HaTimelineChart.stateColor(ctx, alert.entityId, "off"))
        assertEquals(ctx.theme.stateInactiveColor, HaTimelineChart.stateColor(ctx, alert.entityId, "idle"))
    }

    // ---- event ----

    @Test
    fun anEventShowsItsLastTimeOverItsType() {
        val event = EntityState("event.doorbell", "2026-11-12T15:43:00+00:00",
            mapOf("event_type" to "pressed", "event_types" to listOf("pressed"), "friendly_name" to "Doorbell Press"))
        val sheet = open(store(event), event.entityId)
        assertEquals("event", sheet.row().shownType)
        val shown = texts(sheet.row())
        assertEquals(shown.toString(), "pressed", shown.last())
        // formatEntityState of a timestamp domain: its date and time, in HA's zone.
        assertTrue(shown.toString(), shown[shown.size - 2].startsWith("November 12, 2026 at "))
    }

    // ---- types ----

    @Test
    fun theRowTypesAreHasStateCardTypes() {
        fun type(id: String, state: String) = MoreInfoStateCard.typeOf(id, EntityState(id, state, emptyMap()))
        assertEquals("select", type("select.a", "x"))
        assertEquals("select", type("input_select.a", "x"))
        assertEquals("button", type("button.a", "unknown"))
        assertEquals("button", type("input_button.a", "unknown"))
        assertEquals("alert", type("alert.a", "idle"))
        assertEquals("event", type("event.a", "unknown"))
        assertEquals("display", type("sensor.a", "1"))
        assertEquals("display", type("button.a", "unavailable"))
        assertEquals("display", MoreInfoStateCard.typeOf("select.a", null))
    }

    // ---- a logbook card's entry ----

    @Test
    fun aTapOnTheLogbookCardsRowOpensItsDetail() {
        val door = EntityState("binary_sensor.front_door", "on", mapOf("device_class" to "door", "friendly_name" to "Front Door"))
        val ctx = context(store(door))
        val card = LogbookCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "logbook", "entities": ["binary_sensor.front_door"]}""")))
        activity.setContentView(card)
        idle()
        // The card subscribes again as it shows: the latest stream is the live one.
        wsSubs.last()(JSONObject().put("events", JSONArray().put(
            JSONObject().put("entity_id", door.entityId).put("state", "on").put("when", now / 1000.0 - 60))))
        idle()
        // The entry's row: the innermost view with a click listener around its value.
        all(card).filter { it.hasOnClickListeners() && texts(it).any { t -> t.startsWith("Open") } }.last().performClick()
        idle()
        val detail = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(detail.isShowing)
        val said = texts(detail.window!!.decorView)
        assertTrue(said.toString(), said.containsAll(listOf(HaText.ui("ui.dialogs.logbook_detail.title"), "Front Door")))
        assertTrue(openedNatively.isEmpty())
        // The card goes, and its detail with it.
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertFalse(detail.isShowing)
    }

    private companion object {
        const val DRYER = "select.dryer_program"
    }
}
