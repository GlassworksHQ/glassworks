/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.DateTimeFields
import dev.glassworks.engine.vitro.cards.DatePick
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowLayout
import dev.glassworks.engine.vitro.cards.HaInputField
import dev.glassworks.engine.vitro.cards.HaTimeField
import dev.glassworks.engine.vitro.cards.HaTimeInput
import dev.glassworks.engine.vitro.cards.InputRows
import dev.glassworks.engine.vitro.cards.MediaPlayerRow
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.testing.PasswordDots
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.YearMonth
import java.util.TimeZone

/** The entities rows with a field to type or pick in, and the media player's (#3344): what they show and what they call. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class InputRowsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val pendingReplies = ArrayList<(Boolean) -> Unit>()
    private var deferReplies = false
    private var serviceAccepted = true
    private var version = "2026.12.4"
    private val zone = TimeZone.getDefault()

    @Before fun chicago() {
        at(TimeZone.getTimeZone("America/Chicago"))
        pendingReplies.clear()
        deferReplies = false
        serviceAccepted = true
    }
    @After fun back() = at(zone)

    /** The panel's zone, and not the one Vitro kept from an earlier test. */
    private fun at(zone: TimeZone) {
        TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { d, s, data, _ ->
                val rest = data?.keys()?.asSequence()?.filter { it != "entity_id" }?.sorted()?.joinToString { "$it=${data.get(it)}" }.orEmpty()
                calls += "$d.$s($rest)"
            },
            callServiceThen = { d, s, data, _, done ->
                val rest = data?.keys()?.asSequence()?.filter { it != "entity_id" }?.sorted()?.joinToString { "$it=${data.get(it)}" }.orEmpty()
                calls += "$d.$s($rest)"
                if (deferReplies) pendingReplies += done else done(serviceAccepted)
            },
            navigate = {}, openMoreInfo = { calls += "more-info($it)" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("version", version) }, now = { NOW },
        )
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** An entities card [width] CSS px wide with [id]'s row, laid out. */
    private fun card(id: String, width: Int = 480, row: String = "\"$id\""): View {
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [$row]}"""))!!
        val card = EntitiesCardView(ctx, config)
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(ctx.px(width.toFloat()), FrameLayout.LayoutParams.WRAP_CONTENT)) })
        idle()
        return card
    }

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) = put(id, state, attrs.toMap())

    private fun put(id: String, state: String, attrs: Map<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf<String, Any?>("friendly_name" to "Row") + attrs))
        idle()
    }

    private inline fun <reified T : View> one(card: View): T = all(card).filterIsInstance<T>().single { it.isShown }
    private fun state(id: String, state: String, vararg attrs: Pair<String, Any?>) = EntityState(id, state, mapOf(*attrs))

    // ---- text ----

    @Test fun textIsSentOnceItsFieldIsLeft() {
        put("input_text.note", "Back at six", "min" to 0, "max" to 100)
        val field = one<HaInputField>(card("input_text.note"))
        assertEquals("Back at six", field.text)
        field.type("Back at six")
        assertEquals("the same text isn't sent", emptyList<String>(), calls)
        field.type("Back at nine")
        field.type("Back at nine")
        assertEquals("once, however often the field is left before HA answers", listOf("input_text.set_value(value=Back at nine)"), calls)
        put("input_text.note", "", "min" to 0, "max" to 100)
        assertEquals("", field.text)
    }

    /** Turning to dots sets the field's text again: nobody typed that, so the value shows, and Done sends nothing. */
    @Test fun aPasswordsValueIsThereAndOnlyWhatsTypedIsSent() {
        put("input_text.pin", "4821", "min" to 0, "max" to 8, "mode" to "password")
        val field = one<HaInputField>(card("input_text.pin"))
        assertEquals("4821", field.text)
        assertEquals("\u2022".repeat(4), PasswordDots.drawn(field.editor))
        field.editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        idle()
        assertEquals(emptyList<String>(), calls)
        put("input_text.pin", "9753", "min" to 0, "max" to 8, "mode" to "password")
        assertEquals("a new one", "9753", field.text)
        put("input_text.pin", "9753", "min" to 0, "max" to 8, "mode" to "text")
        put("input_text.pin", "1357", "min" to 0, "max" to 8, "mode" to "password")
        assertEquals("one that turns into a password", "1357", field.text)
        field.type("2468")
        assertEquals(listOf("input_text.set_value(value=2468)"), calls)
    }

    /** A one-line `<input>` takes the line breaks out of what's pasted, and counts its limit after that (#3965). */
    @Test fun aPastedLineBreakIsntSent() {
        put("input_text.note", "", "min" to 0, "max" to 10)
        val field = one<HaInputField>(card("input_text.note"))
        field.type("Back\r\nat six")
        assertEquals("Backat six", field.text)
        field.type("12345\n67890")
        assertEquals("ten are left without the break", listOf("input_text.set_value(value=Backat six)", "input_text.set_value(value=1234567890)"), calls)
    }

    @Test fun aStatesOwnLineBreakStaysUntilSomeoneTypes() {
        put("text.sign", "Open\nuntil six", "min" to 0, "max" to 40)
        val field = one<HaInputField>(card("text.sign"))
        field.editor.requestFocus()
        idle()
        field.editor.clearFocus()
        idle()
        assertEquals("shown as a browser shows it", "Openuntil six", field.text)
        assertEquals("left as it was, it sends nothing", emptyList<String>(), calls)
    }

    @Test fun textThatNamesNoStateGoesBack() {
        put("text.sign", "Hello", "min" to 0, "max" to 40)
        val field = one<HaInputField>(card("text.sign"))
        field.type("unknown")
        assertEquals("Hello", field.text)
        field.type("")
        assertEquals(listOf("text.set_value(value=)"), calls)
    }

    @Test fun textThatBreaksThePatternIsMarkedAndStillSent() {
        put("text.pin", "1234", "min" to 4, "max" to 8, "pattern" to "[0-9]*", "mode" to "password")
        val field = one<HaInputField>(card("text.pin"))
        assertFalse(field.showsInvalid)
        field.type("12ab")
        assertTrue(field.showsInvalid)
        assertEquals("HA sends it too, and its answer says why not", listOf("text.set_value(value=12ab)"), calls)
        put("text.pin", "5678", "min" to 4, "max" to 8, "pattern" to "[0-9]*", "mode" to "password")
        assertFalse(field.showsInvalid)
    }

    @Test fun aPasswordStandsAsDotsAndOtherTextAsItIs() {
        put("text.pin", "", "min" to 0, "max" to 8, "mode" to "password")
        val field = one<HaInputField>(card("text.pin"))
        PasswordDots.check("a password", field.editor)
        put("text.pin", "1234", "min" to 0, "max" to 8, "mode" to "text")
        assertEquals("1234", PasswordDots.drawn(field.editor))
        put("text.pin", "", "min" to 0, "max" to 9, "mode" to "password")
        PasswordDots.check("a password again", field.editor)
        val lines = HaInputField(ctx, multiline = true).apply { bind("", "", "PIN", disabled = false, rules = HaInputField.Rules(password = true)) }
        PasswordDots.check("made for several lines", lines.editor)
    }

    @Test fun aTextFieldKeepsItsInputsWidthInANarrowRow() {
        // hui-text-entity-row in rows 466.67, 290.67 and 116.67 px wide, the icon's 40 px off what's left.
        assertEquals(427, InputRows.textWidth(467, 427, 204))
        assertEquals(251, InputRows.textWidth(291, 251, 204))
        assertEquals("as wide as the row, past its end", 117, InputRows.textWidth(117, 77, 204))
    }

    // ---- date and time ----

    @Test fun aTimeOnATwelveHourClock() {
        fun parts(v: String?) = HaTimeInput.parts(v, twelve = true).let { listOf(it.hour, it.minute, it.half) }
        assertEquals(listOf("6", "45", "AM"), parts("06:45:00"))
        assertEquals(listOf("12", "05", "AM"), parts("00:05:00"))
        assertEquals(listOf("12", "00", "PM"), parts("12:00:00"))
        assertEquals(listOf("11", "59", "PM"), parts("23:59:59"))
        assertEquals(listOf("", "", "AM"), parts(null))
        assertEquals(listOf("23", "59"), HaTimeInput.parts("23:59:59", twelve = false).let { listOf(it.hour, it.minute) })
        fun value(h: String, m: String, half: String, before: String? = "06:45:30") = HaTimeInput.value(HaTimeInput.Parts(h, m, half), true, before)
        assertEquals("the seconds stay", "07:45:30", value("7", "45", "AM"))
        assertEquals("00:45:30", value("12", "45", "AM"))
        assertEquals("12:45:30", value("12", "45", "PM"))
        assertEquals("a 24-hour hour is taken as it is", "15:00:30", value("15", "0", "AM"))
        assertEquals("07:00:00", value("7", "", "AM", before = null))
        assertNull(value("", "", "PM", before = null))
    }

    @Test fun aTimeIsSentAsItsPartsChange() {
        put("time.alarm", "06:45:30")
        val fields = one<DateTimeFields>(card("time.alarm"))
        assertEquals(listOf("6", "45", "AM"), fields.time.texts)
        fields.time.type(1, "50")
        fields.time.type(2, "PM")
        assertEquals(listOf("time.set_value(time=06:50:30)", "time.set_value(time=18:50:30)"), calls)
        fields.time.type(0, "6")
        assertEquals("the same hour isn't sent", 2, calls.size)
    }

    /** Taps [x], [y] of [v], px, as a finger does. */
    private fun tap(v: View, x: Float, y: Float) {
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val at = android.os.SystemClock.uptimeMillis()
            android.view.MotionEvent.obtain(at, at, action, x, y, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        }
        idle()
    }

    @Test fun aTapBesideAFieldIsNotTheRows() {
        put("time.alarm", "06:45:30")
        val card = card("time.alarm")
        val fields = one<DateTimeFields>(card)
        val at = IntArray(2).also(fields::getLocationInWindow)
        val from = IntArray(2).also(card::getLocationInWindow)
        // The ":", 62 px into the field, then the name.
        tap(card, at[0] - from[0] + 93f, at[1] - from[1] + 42f)
        assertEquals(emptyList<String>(), calls)
        tap(card, at[0] - from[0] - 60f, at[1] - from[1] + 42f)
        assertEquals(listOf("more-info(time.alarm)"), calls)
    }

    @Test fun aHelperSendsItsDateWithItsTime() {
        put("input_datetime.meeting", "2026-11-30 13:05:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 11, "day" to 30)
        val fields = one<DateTimeFields>(card("input_datetime.meeting"))
        assertEquals("11/30/2026", fields.date.text)
        assertEquals(listOf("1", "05", "PM"), fields.time.texts)
        fields.time.type(0, "2")
        pick(fields, 24)
        assertEquals(
            listOf("input_datetime.set_datetime(date=2026-11-30, time=14:05:00)", "input_datetime.set_datetime(date=2026-11-24, time=14:05:00)"), calls,
        )
    }

    @Test fun aHelperWithOneOfThemSendsThatAlone() {
        put("input_datetime.day", "2026-07-09", "has_date" to true, "has_time" to false, "year" to 2026, "month" to 7, "day" to 9)
        pick(one(card("input_datetime.day")), 10)
        put("input_datetime.bed", "22:15:00", "has_date" to false, "has_time" to true)
        one<DateTimeFields>(card("input_datetime.bed")).time.type(1, "30")
        assertEquals(listOf("input_datetime.set_datetime(date=2026-07-10)", "input_datetime.set_datetime(time=22:30:00)"), calls)
    }

    @Test fun aHelperWithoutAValueTakesATimeAlone() {
        put("input_datetime.meeting", "unknown", "has_date" to true, "has_time" to true)
        one<DateTimeFields>(card("input_datetime.meeting")).time.type(0, "9")
        assertEquals("HA sends the date \"unknown\", which it turns down itself", listOf("input_datetime.set_datetime(time=09:00:00)"), calls)
    }

    /** Taps the date field, [day] of the month it opens on, and OK. */
    private fun pick(fields: DateTimeFields, day: Int) {
        fields.date.performClick()
        idle()
        val dialog = fields.dialog!!.view!!
        dialog.month.cell(day).performClick()
        dialog.buttons.getValue("ui.common.ok").performClick()
        idle()
        assertNull(fields.dialog)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-160dpi")
    fun profileDateTimeAt160dpi() = profileDateTime()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-213dpi")
    fun profileDateTimeAt213dpi() = profileDateTime()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-240dpi")
    fun profileDateTimeAt240dpi() = profileDateTime()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-320dpi")
    fun profileDateTimeAt320dpi() = profileDateTime()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-420dpi")
    fun profileDateTimeAt420dpi() = profileDateTime()

    private fun profileDateTime() {
        previewIcons(activity)
        val previous = HaLocale.current
        val server = HaLocale.serverTimeZone
        try {
            at(TimeZone.getTimeZone("UTC"))
            HaLocale.applyConfig(JSONObject().put("time_zone", "America/New_York"))
            HaLocale.set(FrontendLocale(language = "en", timeFormat = "24", timeZone = "server"), notify = false)
            put("datetime.party", "2026-12-24T03:10:05.123+00:00")
            val before = card("datetime.party")
            previewShot(before, "date-before")
            assertEquals("12/24/2026", one<DateTimeFields>(before).date.text)
            version = "2027.1.0b1"
            val after = card("datetime.party")
            previewShot(after, "date-after")
            val fields = one<DateTimeFields>(after)
            assertEquals("12/23/2026", fields.date.text)
            assertEquals(listOf("22", "10"), fields.time.texts)
            fields.time.type(0, "18")
            pick(fields, 20)
            assertEquals(listOf("datetime.set_value(datetime=2026-12-23T23:10:05.123Z)",
                "datetime.set_value(datetime=2026-12-20T23:10:05.123Z)"), calls)
            put("datetime.gap", "2027-03-14T06:30:44.678Z")
            one<DateTimeFields>(card("datetime.gap")).time.type(0, "2")
            assertEquals("datetime.set_value(datetime=2027-03-14T07:30:44.678Z)", calls.last())
        } finally {
            HaLocale.reset()
            if (server != null) HaLocale.applyConfig(JSONObject().put("time_zone", server))
            HaLocale.set(previous, notify = false)
        }
    }

    @Test fun aRealDatetimeSupersedesEitherUnsentHalf() {
        version = "2027.1.0"
        for (dateFirst in listOf(true, false)) {
            calls.clear()
            put("datetime.party", "unknown")
            val fields = one<DateTimeFields>(card("datetime.party"))
            if (dateFirst) pick(fields, 10) else fields.time.type(0, "7")
            put("datetime.party", "2026-11-12T14:00:00Z")
            assertEquals("11/12/2026", fields.date.text)
            assertEquals(listOf("8", "00", "AM"), fields.time.texts)
            if (dateFirst) fields.time.type(0, "9") else pick(fields, 13)
            val utc = if (dateFirst) "12T15" else "13T14"
            assertEquals(listOf("datetime.set_value(datetime=2026-11-${utc}:00:00.000Z)"), calls)
        }
    }

    @Test fun bothInitialFieldsSettleOnRefusalOrMissingEcho() {
        version = "2027.1.0"
        for (accept in listOf(false, true)) for (dateFirst in listOf(true, false)) {
            calls.clear()
            serviceAccepted = accept
            put("datetime.party", "unknown")
            val fields = one<DateTimeFields>(card("datetime.party"))
            if (dateFirst) pick(fields, 10)
            fields.time.type(0, "9")
            if (!dateFirst) pick(fields, 10)
            assertEquals(listOf("datetime.set_value(datetime=2026-11-10T15:00:00.000Z)"), calls)
            idle()
            if (accept) shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(VitroCardContext.OPTIMISTIC_SETTLE_MS))
            assertEquals("" to listOf("", "", "AM"), fields.date.text to fields.time.texts)
            if (dateFirst) fields.time.type(0, "7") else pick(fields, 13)
            assertEquals(1, calls.size)
        }
    }

    @Test fun anOlderRefusalCannotClearANewerDatetimePair() {
        version = "2027.1.0"
        deferReplies = true
        put("datetime.party", "unknown")
        val fields = one<DateTimeFields>(card("datetime.party"))
        fields.time.type(0, "9")
        pick(fields, 10)
        fields.time.type(0, "8")
        pendingReplies.removeAt(0)(false)
        idle()
        assertEquals("11/10/2026" to listOf("8", "00", "AM"), fields.date.text to fields.time.texts)
        pendingReplies.removeAt(0)(false)
        idle()
        assertEquals("" to listOf("", "", "AM"), fields.date.text to fields.time.texts)
    }

    @Test fun januaryWaitsForBothPartsOfAnUnknownDatetimeInEitherOrder() {
        version = "2027.1.0b1"
        for (dateFirst in listOf(true, false)) {
            calls.clear()
            put("datetime.party", "unknown")
            val fields = one<DateTimeFields>(card("datetime.party"))
            if (dateFirst) pick(fields, 20) else fields.time.type(0, "9")
            assertTrue(calls.isEmpty())
            put("datetime.party", "unknown", "friendly_name" to "Party")
            if (dateFirst) fields.time.type(0, "9") else pick(fields, 20)
            assertEquals(listOf("datetime.set_value(datetime=2026-11-20T15:00:00.000Z)"), calls)
        }
    }

    @Test fun aDatetimeIsThePanelsOwnTime() {
        put("datetime.party", "2026-03-14T19:30:00+00:00")
        val fields = one<DateTimeFields>(card("datetime.party"))
        assertEquals("3/14/2026", fields.date.text)
        assertEquals(listOf("2", "30", "PM"), fields.time.texts)
        fields.time.type(0, "3")
        pick(fields, 1)
        assertEquals("March 1 is before the clocks change", listOf("datetime.set_value(datetime=2026-03-14T20:30:00.000Z)", "datetime.set_value(datetime=2026-03-01T21:30:00.000Z)"), calls)
    }

    @Test fun aDatetimeWithoutAValueTakesTodayOrMidnightForTheOther() {
        put("datetime.party", "unknown")
        val fields = one<DateTimeFields>(card("datetime.party"))
        assertEquals("" to listOf("", "", "AM"), fields.date.text to fields.time.texts)
        fields.time.type(0, "9")
        pick(one(card("datetime.party")), 20)
        assertEquals(listOf("datetime.set_value(datetime=2026-11-12T15:00:00.000Z)", "datetime.set_value(datetime=2026-11-20T06:00:00.000Z)"), calls)
    }

    @Test fun aDateIsPickedAndCancelChangesNothing() {
        put("date.trip", "2026-01-05")
        val fields = one<DateTimeFields>(card("date.trip"))
        fields.date.performClick()
        fields.dialog!!.view!!.run {
            month.cell(20).performClick()
            buttons.getValue("ui.common.cancel").performClick()
        }
        idle()
        assertEquals(emptyList<String>(), calls)
        pick(fields, 21)
        assertEquals(listOf("date.set_value(date=2026-01-21)"), calls)
        put("date.trip", "unavailable")
        fields.date.performClick()
        assertNull("an unavailable date doesn't open", fields.dialog)
    }

    @Test fun thePickerOpensOnTodayWithoutADateAndStopsAt1970() {
        val none = DatePick(null, LocalDate.of(2026, 11, 12))
        assertNull(none.day)
        assertEquals(YearMonth.of(2026, 11), none.month)
        none.turn(-1)
        none.pickToday()
        assertEquals(LocalDate.of(2026, 11, 12) to YearMonth.of(2026, 11), none.day to none.month)
        val old = DatePick(LocalDate.of(1970, 2, 3), LocalDate.of(2026, 11, 12))
        old.turn(-1)
        assertFalse(old.canGoBack)
        old.turn(-1)
        assertEquals(YearMonth.of(1970, 1), old.month)
    }

    @Test fun theFieldsShareANarrowRowAsHasDo() {
        fun slots(row: Int, date: Int, time: Int) = InputRows.bothSlots(row, 40, date, time, 4).let { listOf(it.width, it.dateLeft, it.dateWidth, it.timeLeft) }
        assertEquals("a wide row's stand at its end", listOf(960, 960 - 436, 228, 960 - 204), slots(1000, 228, 204))
        assertEquals("290.67 px: the date gives way", listOf(291, 0, 83, 87), slots(291, 228, 204))
        assertEquals("116.67 px: the date gives way to nothing, and the time runs out of its start", listOf(117, -91, 0, -87), slots(117, 228, 204))
        assertEquals("half the row at most", 146, InputRows.dateWidth(291, 40, 228, 24))
        assertEquals(46, InputRows.dateWidth(117, 40, 228, 24))
        assertEquals(228, InputRows.dateWidth(700, 40, 228, 24))
    }

    /**
     * The fraction of a px past Vitro's whole ones where GeckoView draws a date's and a time's texts: the device run of
     * `entities-date-time-unset` (12 hours) and `rtl-he-entities-input-rows` (24) at its four widths, 1.5 device px a px. A
     * card 498 px wide is 746.7 device px in its section.
     */
    @Test fun theFieldsTextsAreDrawnAtGeckoViewsFractionOfAPx() {
        val rows = listOf(Triple(958, 0f, 672), Triple(697, -0.3f, 498), Triple(436, 0f, 324), Triple(175, 0f, 150))
        fun shifts(both: Boolean, rtl: Boolean) = rows.map { (row, spare, _) ->
            InputRows.shifts(both, rtl, row, spare, 60, 342, if (rtl) 190 else 307, if (rtl) 190.5f else 306.525f, 6)
        }
        fun same(what: String, expected: List<Float>, got: List<Float>) = expected.zip(got).forEachIndexed { i, (e, g) -> assertEquals("$what at ${rows[i].third}", e, g, 0.01f) }
        same("a time", listOf(0.475f, 0.175f, 0.475f, 0f), shifts(both = false, rtl = false).map { it.time })
        same("a time beside a date", listOf(0.475f, 0f, 0.475f, 0.475f), shifts(both = true, rtl = false).map { it.time })
        same("a date beside a time", listOf(0.475f, 0f, 0f, 0.475f), shifts(both = true, rtl = false).map { it.date })
        same("a time, right to left", listOf(0f, 0f, 0f, -0.5f), shifts(both = false, rtl = true).map { it.time })
        same("a time beside a date, right to left", listOf(0f, 0f, 0f, 0f), shifts(both = true, rtl = true).map { it.time })
        same("a date beside a time, right to left", listOf(0.5f, 0.5f, 0f, 0.5f), shifts(both = true, rtl = true).map { it.date })
    }

    /** "Team" over "meeting" in a 32 px field: each line starts at the page's start, the right in a right-to-left one. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real widths, so that it wraps
    @Test fun aLabelsWrappedLinesStartAtThePagesStart() {
        for ((language, atRight) in listOf("en" to false, "he" to true)) {
            HaLocale.set(FrontendLocale(language = language), notify = false)
            try {
                put("input_datetime.party", "2026-11-30 13:05:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 11, "day" to 30, "friendly_name" to "Team meeting")
                val label = all(one<HaInputField>(card("input_datetime.party", width = 150))).filterIsInstance<TextView>().single { it.text.toString() == "Team meeting" }
                val layout = label.layout
                assertEquals(2, layout.lineCount)
                val free = layout.width - layout.getLineMax(0)
                assertTrue("the first line is the shorter: $free", free > 3f)
                assertEquals(language, if (atRight) free else 0f, layout.getLineLeft(0), 1f)
            } finally {
                HaLocale.set(FrontendLocale(), notify = false)
            }
        }
    }

    /** GeckoView's 24-hour row 150 px wide (the device run's `entities-date-time-24h`): the date's 32 px box starts 4 px before the time. */
    @Test fun inAVeryNarrowRowTheTimeCoversTheDateButItsLabel() {
        put("input_datetime.party", "2026-11-30 13:05:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 11, "day" to 30)
        val fields = one<DateTimeFields>(card("input_datetime.party", width = 150))
        assertEquals(fields.time.left - ctx.px(4f), fields.date.left)
        assertEquals("its sides", ctx.px(32f), fields.date.width)
        assertTrue("the time is the one on top, and the one a tap finds", fields.indexOfChild(fields.time) > fields.indexOfChild(fields.date))
        val drawn = ArrayList<String>()
        val canvas = object : android.graphics.Canvas(android.graphics.Bitmap.createBitmap(600, 200, android.graphics.Bitmap.Config.ARGB_8888)) {}
        fields.date.drawLabel(canvas)
        drawn += dev.glassworks.engine.vitro.device.VitroDump.drawnTextStrings(fields)
        assertTrue("$drawn has the label, and no field's value", "Row" in drawn && drawn.none { "2026" in it || it == "13" || it == "05" })
    }

    @Test fun aDatesIconStartsAfterTheFieldsSide() {
        put("date.trip", "2026-01-05")
        val wide = one<HaInputField>(card("date.trip", width = 480))
        val icon = { f: HaInputField -> (0 until f.childCount).map(f::getChildAt).single { it is dev.glassworks.engine.vitro.ui.MdiIconView } }
        assertEquals("16 px from its end", wide.width - ctx.px(16f), icon(wide).right)
        val narrow = one<HaInputField>(card("date.trip", width = 150))
        assertTrue("narrower than its icon and sides", narrow.width < ctx.px(56f))
        assertEquals(ctx.px(16f), icon(narrow).left)
    }

    /** GeckoView's 324 px card: the time field is 204.35 px wide, which leaves the name room for "W…" (#3541's device run). */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun aTimeFieldLeavesTheNameTheRoomItHasInABrowser() {
        put("time.wake", "unknown", "friendly_name" to "Wake-up alarm")
        val card = card("time.wake", width = 324)
        val field = one<HaTimeField>(card)
        assertEquals(307, field.width)
        val half = all(field).filterIsInstance<TextView>().single { it.text.toString() == "AM" }
        assertEquals("AM is 16 px into its box, 120 px into the field", ctx.px(120f) + ctx.px(16f), (half.parent as View).left + half.left)
        assertTrue(half.isShown && half.width > 0 && (half.parent as View).right >= field.width)
        val name = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Wake-up alarm" }
        assertEquals("W…", (name.transformationMethod?.getTransformation(name.text, name) ?: name.text).toString())
    }

    @Test fun aHelperThatGainsATimeTakesTheNamesPlace() {
        put("input_datetime.day", "2026-07-09", "has_date" to true, "has_time" to false, "year" to 2026, "month" to 7, "day" to 9)
        val card = card("input_datetime.day")
        fun names() = all(card).filterIsInstance<TextView>().count { it.isShown && it.text.toString() == "Row" }
        val fields = one<DateTimeFields>(card)
        val row = all(card).filterIsInstance<EntityRowLayout>().single()
        assertEquals(1, names())
        assertNull("a shown name is read as it is", row.contentDescription)
        assertFalse(fields.time.isShown)
        put("input_datetime.day", "2026-07-09 10:00:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 7, "day" to 9)
        assertEquals("the date's label now, and not the row's name", 1, names())
        assertEquals("a screen reader still hears the row's name", "Row", row.contentDescription?.toString())
        assertTrue(fields.time.isShown)
    }

    @Test fun aNumberThatIsNoTimeOfADayGoesBack() {
        val both = mapOf<String, Any?>("has_date" to true, "has_time" to true, "year" to 2026, "month" to 11, "day" to 30)
        for ((id, state, attrs) in listOf(
            Triple("time.alarm", "06:45:30", emptyMap<String, Any?>()),
            Triple("datetime.party", "2026-03-14T12:45:00+00:00", emptyMap<String, Any?>()),
            Triple("input_datetime.meeting", "2026-11-30 06:45:00", both),
            Triple("input_datetime.bed", "06:45:00", mapOf<String, Any?>("has_date" to false, "has_time" to true)),
        )) {
            put(id, state, attrs)
            val fields = one<DateTimeFields>(card(id))
            val shown = listOf(if (id.startsWith("datetime")) "7" else "6", "45", "AM")
            assertEquals(id, shown, fields.time.texts)
            fields.time.type(0, "45")
            assertEquals("$id: no hour 45", shown, fields.time.texts)
            fields.time.type(1, "75")
            assertEquals("$id: no minute 75", shown, fields.time.texts)
            assertEquals(id, emptyList<String>(), calls)
            assertTrue("$id: the card stands", fields.isShown)
        }
        assertNull(HaTimeInput.value(HaTimeInput.Parts("24", "0", "AM"), false, null))
        assertEquals("23:59:00", HaTimeInput.value(HaTimeInput.Parts("23", "59", "AM"), false, null))
    }

    // ---- leaving a field, and a field that goes ----

    /** Types [text] in [input] without leaving it, as a finger and the keyboard do. */
    private fun typeIn(input: EditText, text: String) {
        assertTrue(input.requestFocus())
        input.setText(text)
        idle()
        assertEquals("nothing goes out while it's typed", emptyList<String>(), calls)
    }

    private fun textAndTime(): Pair<View, View> {
        put("input_text.note", "Back at six", "min" to 0, "max" to 100)
        put("time.alarm", "06:45:30")
        val card = card("", row = "\"input_text.note\", \"time.alarm\"")
        return card to card.parent as View
    }

    @Test fun aFieldTheUserLeavesSendsWhatWasTyped() {
        val (card) = textAndTime()
        val text = one<HaInputField>(card)
        val time = one<DateTimeFields>(card).time
        typeIn(text.editor, "Back at nine")
        time.editors[0].requestFocus()
        idle()
        assertEquals(listOf("input_text.set_value(value=Back at nine)"), calls)
        calls.clear()
        typeIn(time.editors[0], "7")
        time.editors[1].requestFocus()
        idle()
        assertEquals(listOf("time.set_value(time=07:45:30)"), calls)
        assertEquals("the minute's number stays selected", 0 to 2, time.editors[1].let { it.selectionStart to it.selectionEnd })
    }

    /** The rows are drawn again after the focus went, before the fields' own turn to send: what was typed still goes out (#3577). */
    @Test fun rowsDrawnAgainAsTheirFieldIsLeftKeepWhatWasTyped() {
        val (card) = textAndTime()
        fun leave(input: EditText, typed: String, meanwhile: EntityState) {
            typeIn(input, typed)
            store.putLocal(meanwhile)
            input.clearFocus()
            idle()
        }
        leave(one<HaInputField>(card).editor, "Back at nine", EntityState("input_text.note", "Back at seven", mapOf("friendly_name" to "Row", "min" to 0, "max" to 100)))
        assertEquals(listOf("input_text.set_value(value=Back at nine)"), calls)
        calls.clear()
        leave(one<DateTimeFields>(card).time.editors[0], "7", EntityState("time.alarm", "06:50:30", mapOf("friendly_name" to "Row")))
        assertEquals(listOf("time.set_value(time=07:45:30)"), calls)
    }

    /** A field only tapped, with a new value from HA meanwhile: the old one isn't sent back, and the new one shows. */
    @Test fun anUntouchedFieldSendsNothingWhenLeftAfterHaChangedTheValue() {
        val (card) = textAndTime()
        val text = one<HaInputField>(card)
        val time = one<DateTimeFields>(card).time
        for ((input, change) in listOf(
            text.editor to { put("input_text.note", "Back at seven", "min" to 0, "max" to 100) },
            time.editors[0] to { put("time.alarm", "08:50:30") },
        )) {
            assertTrue(input.requestFocus())
            change()
            input.clearFocus()
            idle()
        }
        assertEquals(emptyList<String>(), calls)
        assertEquals("Back at seven", text.text)
        assertEquals("08" to "50", time.texts[0].padStart(2, '0') to time.texts[1])
    }

    /** The hour only tapped, a new time from HA meanwhile, then AM or PM picked: it's the new time's half that changes. */
    @Test fun pickingAmOrPmWithNothingTypedKeepsHasNewTime() {
        put("time.alarm", "06:45:30")
        val time = one<DateTimeFields>(card("time.alarm")).time
        assertTrue(time.editors[0].requestFocus())
        put("time.alarm", "08:50:30")
        assertEquals("the focused field keeps what it showed", "45", time.texts[1])
        time.type(2, "PM")
        idle()
        assertEquals(listOf("time.set_value(time=20:50:30)"), calls)
        assertEquals("50", time.texts[1])
        // With an hour typed, that's the one that goes.
        calls.clear()
        typeIn(time.editors[0], "7")
        time.type(2, "AM")
        idle()
        assertEquals(listOf("time.set_value(time=07:50:30)"), calls)
    }

    /** The same for a date and time in one row: its time only tapped, then its date's dialog opened and cancelled. */
    @Test fun anUntouchedDateAndTimeSendNothingAfterHaChangedThem() {
        fun party(day: Int, hour: Int) = put("input_datetime.party", "2026-11-$day $hour:05:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 11, "day" to day)
        party(20, 13)
        val fields = one<DateTimeFields>(card("input_datetime.party"))
        assertTrue(fields.time.editors[0].requestFocus())
        party(21, 15)
        fields.time.editors[0].clearFocus()
        idle()
        fields.date.performClick()
        party(22, 16)
        fields.dialog!!.view!!.buttons.getValue("ui.common.cancel").performClick()
        idle()
        assertEquals(emptyList<String>(), calls)
        assertEquals("4", fields.time.texts[0].trimStart('0'))
        assertTrue(fields.date.text, "22" in fields.date.text)
    }

    @Test fun textThatBreaksThePatternStaysMarkedOnceItsFieldIsLeft() {
        // Done sends it and takes the focus away: ha-input checks it again on that blur (`autoValidate`).
        put("text.pin", "1234", "min" to 4, "max" to 8, "pattern" to "[0-9]*")
        val field = one<HaInputField>(card("text.pin"))
        typeIn(field.editor, "12ab")
        field.editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        idle()
        assertFalse(field.editor.isFocused)
        assertEquals("12ab" to true, field.text to field.showsInvalid)
        assertEquals(listOf("text.set_value(value=12ab)"), calls)
        // Left again with nothing typed: still marked, nothing sent.
        field.editor.requestFocus()
        field.editor.clearFocus()
        idle()
        assertTrue(field.showsInvalid)
        assertEquals(1, calls.size)
    }

    @Test fun doneSendsOnceAndLeaves() {
        val (card) = textAndTime()
        val text = one<HaInputField>(card)
        typeIn(text.editor, "Back at nine")
        text.editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        idle()
        assertFalse(text.editor.isFocused)
        val time = one<DateTimeFields>(card).time
        time.editors[1].run { requestFocus(); setText("50"); onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE) }
        idle()
        assertFalse(time.editors[1].isFocused)
        assertEquals(listOf("input_text.set_value(value=Back at nine)", "time.set_value(time=06:50:30)"), calls)
    }

    /** Half a text and half a time, then [go]: neither is sent, and the fields show HA's values if they come back. */
    private fun goes(go: (card: View, root: ViewGroup) -> Unit, back: (card: View, root: ViewGroup) -> Unit) {
        for (time in listOf(false, true)) {
            val (card, root) = textAndTime()
            val text = one<HaInputField>(card)
            val clock = one<DateTimeFields>(card).time
            if (time) typeIn(clock.editors[0], "1") else typeIn(text.editor, "Back at")
            go(card, root as ViewGroup)
            idle()
            back(card, root)
            idle()
            assertEquals("time: $time", emptyList<String>(), calls)
            assertEquals("Back at six" to listOf("6", "45", "AM"), text.text to clock.texts)
        }
    }

    @Test fun aPageLeftWhileTypingSendsNothing() =
        goes({ card, root -> root.removeView(card) }, { card, root -> root.addView(card) })

    @Test fun aHiddenPageSendsNothingOfWhatWasTyped() =
        goes({ _, root -> root.visibility = View.GONE }, { _, root -> root.visibility = View.VISIBLE })

    @Test fun aRebuiltCardSendsNothingOfWhatWasTyped() =
        goes({ _, root -> root.removeAllViews(); root.addView(EditText(activity)) }, { _, _ -> })

    @Test fun anEntityThatGoesUnavailableTakesNothing() {
        val (card) = textAndTime()
        val text = one<HaInputField>(card)
        typeIn(text.editor, "Back at")
        put("input_text.note", "unavailable", "min" to 0, "max" to 100)
        text.editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        idle()
        assertEquals(emptyList<String>(), calls)
        assertEquals("unavailable", text.text)
    }

    /**
     * The app's window gets shorter for the keyboard (`adjustResize`), and Android's own scroller keeps the focused field in
     * it, at once here instead of over a moment: a number's box, a text and a time alike.
     */
    @Test fun aFieldLowOnThePageStaysAboveTheKeyboard() {
        for (i in 0 until 12) put("sensor.s$i", "$i")
        put("input_number.low", "5", "min" to 0, "max" to 10, "step" to 1, "mode" to "box")
        put("input_text.low", "Low", "min" to 0, "max" to 100)
        put("time.low", "06:45:00")
        for (id in listOf("input_number.low", "input_text.low", "time.low")) {
            val card = card("", row = (0 until 12).joinToString { "\"sensor.s$it\"" } + ", \"$id\"")
            (card.parent as ViewGroup).removeView(card)
            val scroll = dev.glassworks.engine.vitro.ui.ViewportCull.Scroller(activity).apply { addView(card); isSmoothScrollingEnabled = false }
            activity.setContentView(FrameLayout(activity).apply { addView(scroll) })
            idle()
            fun window(height: Int) {
                scroll.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                scroll.layout(0, 0, 720, height)
            }
            window(720)
            scroll.scrollTo(0, 100_000)
            val input = all(card).filterIsInstance<EditText>().first { it.isShown }
            assertTrue(input.requestFocus())
            window(300)
            val at = android.graphics.Rect(0, 0, input.width, input.height).also { scroll.offsetDescendantRectToMyCoords(input, it) }
            assertTrue("$id: ${at.top}..${at.bottom} in ${scroll.scrollY}..${scroll.scrollY + 300}", at.top >= scroll.scrollY && at.bottom <= scroll.scrollY + 300)
        }
    }

    // ---- media players ----

    /** GeckoView's seven buttons (the device run's `entities-media-rows-off`): 48 px each, a 3.47 px space between two. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun aMediaPlayersButtonsAreASpaceApart() {
        put("media_player.x", "on", "assumed_state" to true, "supported_features" to (TURN_ON or TURN_OFF or PLAY or PAUSE or STOP or PREVIOUS or NEXT))
        val buttons = all(card("media_player.x", width = 672)).filterIsInstance<MediaPlayerRow.RoundButton>().filter { it.isShown }
        assertEquals(7, buttons.size)
        assertEquals(463, buttons.last().left - buttons.first().left)
    }

    private fun media(state: String, features: Int, vararg more: Pair<String, Any?>) = state("media_player.x", state, "supported_features" to features, *more)
    private fun services(buttons: List<dev.glassworks.engine.vitro.cards.MediaRowButton>) = buttons.map { it.service }

    @Test fun thePlaybackButtonsFollowTheState() {
        val all = PAUSE or STOP or PLAY or PREVIOUS or NEXT
        assertEquals(listOf("media_previous_track", "media_pause", "media_next_track"), services(MediaPlayerRow.playback(media("playing", all), narrow = false)))
        assertEquals("no Previous under 300 px", listOf("media_pause", "media_next_track"), services(MediaPlayerRow.playback(media("playing", all), narrow = true)))
        assertEquals(listOf("media_stop"), services(MediaPlayerRow.playback(media("playing", STOP), narrow = false)))
        assertEquals(listOf("media_play"), services(MediaPlayerRow.playback(media("paused", all), narrow = false)))
        assertEquals(emptyList<String>(), services(MediaPlayerRow.playback(media("off", all), narrow = false)))
        val on = MediaPlayerRow.playback(media("on", all), narrow = false).single()
        assertEquals("mdi:play-pause" to "media_play", on.icon to on.service)
    }

    @Test fun aPlayerThatGuessesItsStateShowsEveryButton() {
        val s = media("on", TURN_ON or TURN_OFF or PLAY or PAUSE or STOP or PREVIOUS or NEXT, "assumed_state" to true)
        assertEquals(
            listOf("turn_on", "media_previous_track", "media_play", "media_pause", "media_stop", "media_next_track", "turn_off"), services(MediaPlayerRow.atEnd(s, narrow = false)),
        )
        assertEquals(listOf("mdi:power-on", "mdi:power-off"), MediaPlayerRow.atEnd(s, narrow = false).let { listOf(it.first().icon, it.last().icon) })
    }

    @Test fun thePowerButtonAndTheVolumesLine() {
        val f = TURN_ON or TURN_OFF or PLAY or PAUSE or VOLUME_SET
        assertEquals(listOf("turn_on"), services(MediaPlayerRow.atEnd(media("off", f), narrow = false)))
        assertFalse(MediaPlayerRow.hasVolumeLine(media("off", f)))
        assertEquals("the playback buttons are on the volume's line", listOf("turn_off"), services(MediaPlayerRow.atEnd(media("playing", f), narrow = false)))
        assertTrue(MediaPlayerRow.hasVolumeLine(media("playing", f)))
        assertEquals(emptyList<String>(), services(MediaPlayerRow.atEnd(media("unavailable", f), narrow = false)))
    }

    @Test fun aMediaPlayersRowCallsItsServices() {
        put("media_player.x", "playing", "supported_features" to (PAUSE or NEXT or TURN_OFF or VOLUME_SET or VOLUME_MUTE), "volume_level" to 0.4, "media_content_type" to "music", "media_artist" to "The Example Band")
        val card = card("media_player.x")
        assertTrue(all(card).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "The Example Band" })
        val line = one<MediaPlayerRow.VolumeLine>(card)
        assertEquals(40.0, line.slider.value, 0.001)
        line.mute.performClick()
        val buttons = (0 until line.controls.childCount).map(line.controls::getChildAt).filter { it.isShown }
        for (button in buttons) button.performClick()
        assertEquals(listOf("media_player.volume_mute(is_volume_muted=true)", "media_player.media_pause()", "media_player.media_next_track()"), calls)
        put("media_player.x", "off", "supported_features" to (TURN_ON or VOLUME_SET))
        assertFalse(line.isShown)
        assertTrue("without a description, the state", all(card).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "Off" })
    }

    @Test fun thePlaybackButtonsTakeALineOfTheirOwnInANarrowCard() {
        put("media_player.x", "playing", "supported_features" to (PAUSE or NEXT or PREVIOUS or VOLUME_SET or VOLUME_MUTE), "volume_level" to 0.4)
        val wide = one<MediaPlayerRow.VolumeLine>(card("media_player.x", width = 324))
        assertEquals("Previous is left out under 300 px", 72, wide.height)
        assertEquals(2, wide.controls.shown.size)
        assertTrue(wide.slider.isShown)
        val narrow = one<MediaPlayerRow.VolumeLine>(card("media_player.x", width = 150))
        assertEquals("two lines, no slider under 225 px", 144, narrow.height)
        assertFalse(narrow.slider.isShown)
        assertTrue(narrow.controls.top >= narrow.mute.bottom)
    }

    @Test fun dateThenTimeAndTimeThenDateKeepPendingEditUntilStateOrRefusal() {
        // 1. input_datetime: date picked first, then time changed before first state event arrives.
        put("input_datetime.meeting", "2026-01-02 08:00:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 1, "day" to 2)
        val fields = one<DateTimeFields>(card("input_datetime.meeting"))
        pick(fields, 3)
        fields.time.type(0, "9")
        assertEquals(
            listOf(
                "input_datetime.set_datetime(date=2026-01-03, time=08:00:00)",
                "input_datetime.set_datetime(date=2026-01-03, time=09:00:00)",
            ),
            calls,
        )

        // 2. input_datetime: time changed first, then date picked before first state event arrives.
        calls.clear()
        put("input_datetime.meeting2", "2026-01-02 08:00:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 1, "day" to 2)
        val fields2 = one<DateTimeFields>(card("input_datetime.meeting2"))
        fields2.time.type(0, "9")
        pick(fields2, 3)
        assertEquals(
            listOf(
                "input_datetime.set_datetime(date=2026-01-02, time=09:00:00)",
                "input_datetime.set_datetime(date=2026-01-03, time=09:00:00)",
            ),
            calls,
        )

        // 3. datetime: date picked first, then time changed before first state event arrives (8:00 AM CST -> 9:00 AM CST).
        calls.clear()
        put("datetime.party", "2026-01-02T14:00:00+00:00")
        val dtFields = one<DateTimeFields>(card("datetime.party"))
        pick(dtFields, 3)
        dtFields.time.type(0, "9")
        assertEquals(
            listOf(
                "datetime.set_value(datetime=2026-01-03T14:00:00.000Z)",
                "datetime.set_value(datetime=2026-01-03T15:00:00.000Z)",
            ),
            calls,
        )

        // 4. First state event (new date, old time) drops only the confirmed date; a third edit keeps pending time.
        calls.clear()
        put("input_datetime.three", "2026-01-02 08:00:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 1, "day" to 2)
        val three = one<DateTimeFields>(card("input_datetime.three"))
        pick(three, 3)
        three.time.type(0, "9")
        idle()
        put("input_datetime.three", "2026-01-03 08:00:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 1, "day" to 3)
        assertEquals("first state event keeps pending time visible", listOf("9", "00", "AM"), three.time.texts)
        pick(three, 4)
        assertEquals(
            listOf(
                "input_datetime.set_datetime(date=2026-01-03, time=08:00:00)",
                "input_datetime.set_datetime(date=2026-01-03, time=09:00:00)",
                "input_datetime.set_datetime(date=2026-01-04, time=09:00:00)",
            ),
            calls,
        )

        // 5. Reverse order: time then date, first state event (old date, new time) keeps pending date for third edit.
        calls.clear()
        put("input_datetime.three_rev", "2026-01-02 08:00:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 1, "day" to 2)
        val threeRev = one<DateTimeFields>(card("input_datetime.three_rev"))
        threeRev.time.type(0, "9")
        idle()
        pick(threeRev, 3)
        put("input_datetime.three_rev", "2026-01-02 09:00:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 1, "day" to 2)
        threeRev.time.type(0, "10")
        idle()
        assertEquals(
            listOf(
                "input_datetime.set_datetime(date=2026-01-02, time=09:00:00)",
                "input_datetime.set_datetime(date=2026-01-03, time=09:00:00)",
                "input_datetime.set_datetime(date=2026-01-03, time=10:00:00)",
            ),
            calls,
        )

        // 6. Refused date edit must NOT carry over into the subsequent time edit, and refused time edit restores confirmed time.
        calls.clear()
        serviceAccepted = false
        put("input_datetime.refused", "2026-01-02 08:00:00", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 1, "day" to 2)
        val refusedFields = one<DateTimeFields>(card("input_datetime.refused"))
        pick(refusedFields, 3)
        refusedFields.time.type(0, "9")
        idle()
        assertEquals("refused time edit restores confirmed time", listOf("8", "00", "AM"), refusedFields.time.texts)
        assertEquals(
            listOf(
                "input_datetime.set_datetime(date=2026-01-03, time=08:00:00)",
                "input_datetime.set_datetime(date=2026-01-02, time=09:00:00)",
            ),
            calls,
        )
    }

    @Test fun renamedEntityRefreshesMetadataWithoutDroppingPendingOrTypedInput() {
        deferReplies = true
        pendingReplies.clear()

        // 1. Text row: rename + limit update with a pending edit and again while actively typing.
        put("input_text.renamed", "A", "friendly_name" to "Old Note", "min" to 0, "max" to 40)
        val textCard = card("input_text.renamed")
        val textField = one<HaInputField>(textCard)
        textField.type("B")
        idle()
        assertEquals(listOf("input_text.set_value(value=B)"), calls)

        // Rename entity (same state "A", new friendly_name and max limit): updates metadata, keeps pending "B".
        put("input_text.renamed", "A", "friendly_name" to "New Note", "min" to 0, "max" to 3)
        assertEquals("New Note", textField.editor.contentDescription?.toString())
        assertTrue(all(textField).filterIsInstance<TextView>().any { it.text.toString() == "New Note" })
        assertEquals("metadata refresh keeps pending value", "B", textField.text)

        // Refusal of "B" still restores "A" and keeps the updated name and max limit.
        pendingReplies.removeAt(0)(false)
        idle()
        assertEquals("A", textField.text)
        assertEquals("New Note", textField.editor.contentDescription?.toString())
        textField.editor.setText("12345")
        assertEquals("updated max limit applies", "123", textField.text)

        // Same-state rebind (e.g. dynamic name/language change) while typing refreshes name without clobbering draft.
        var dynamicName = "First"
        val rowCfg = dev.glassworks.engine.vitro.model.EntityRowConfig(entity = "input_text.renamed")
        val textCtrl = InputRows.text(ctx, rowCfg, { dynamicName }, { 480 })
        val directField = textCtrl.view as HaInputField
        activity.setContentView(FrameLayout(activity).apply { addView(directField) })
        val sameTextState = store["input_text.renamed"]!!
        textCtrl.update(sameTextState)
        assertTrue(directField.editor.requestFocus())
        directField.editor.setText("ab")
        dynamicName = "Second"
        textCtrl.update(sameTextState)
        assertEquals("Second", directField.editor.contentDescription?.toString())
        assertEquals("same-state rebind keeps active draft", "ab", directField.text)

        // 2. Date-time row: rename refreshes labels/a11y while preserving pending time and active typing.
        calls.clear()
        put("input_datetime.renamed", "2026-01-02 08:00:00", "friendly_name" to "Old Alarm", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 1, "day" to 2)
        val dtCard = card("input_datetime.renamed")
        val dtFields = one<DateTimeFields>(dtCard)
        dtFields.time.type(0, "9")
        idle()
        put("input_datetime.renamed", "2026-01-02 08:00:00", "friendly_name" to "New Alarm", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 1, "day" to 2)
        assertTrue(all(dtFields.date).filterIsInstance<TextView>().any { it.text.toString() == "New Alarm" })
        assertEquals("New Alarm, hh", dtFields.time.editors[0].contentDescription?.toString())
        assertEquals("rename keeps pending time", listOf("9", "00", "AM"), dtFields.time.texts)
        pick(dtFields, 3)
        assertEquals(
            listOf(
                "input_datetime.set_datetime(date=2026-01-02, time=09:00:00)",
                "input_datetime.set_datetime(date=2026-01-03, time=09:00:00)",
            ),
            calls,
        )

        // Same-state rebind on dateTime refreshes name without clobbering active typing in time field.
        var dtName = "Start"
        val dtCtrl = InputRows.dateTime(ctx, dev.glassworks.engine.vitro.model.EntityRowConfig(entity = "input_datetime.renamed"), { dtName }, { 480 })
        val directDt = dtCtrl.view as DateTimeFields
        activity.setContentView(FrameLayout(activity).apply { addView(directDt) })
        val sameDtState = store["input_datetime.renamed"]!!
        dtCtrl.update(sameDtState)
        assertTrue(directDt.time.editors[0].requestFocus())
        directDt.time.editors[0].setText("11")
        dtName = "Updated"
        dtCtrl.update(sameDtState)
        assertEquals("Updated, hh", directDt.time.editors[0].contentDescription?.toString())
        assertEquals("same-state rebind keeps active time typing", "11", directDt.time.editors[0].text.toString())
    }

    @Test fun refusedTextEditRestoresConfirmedValueAndAllowsDeliberateRetry() {
        for (entityId in listOf("input_text.note", "text.sign")) {
            calls.clear()
            deferReplies = true
            pendingReplies.clear()
            put(entityId, "A", "min" to 0, "max" to 40)
            val field = one<HaInputField>(card(entityId))
            assertEquals("A", field.text)

            // Type B and press Done (followed by blur): sends once.
            field.editor.requestFocus()
            idle()
            field.editor.setText("B")
            field.editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
            idle()
            val domain = entityId.substringBefore('.')
            assertEquals("Done followed by blur sends once", listOf("$domain.set_value(value=B)"), calls)

            // Refusal without a state event restores A and allows retrying B.
            pendingReplies.removeAt(0)(false)
            idle()
            assertEquals("refusal restores confirmed text", "A", field.text)

            field.type("B")
            idle()
            assertEquals("deliberate retry of B is sent", listOf("$domain.set_value(value=B)", "$domain.set_value(value=B)"), calls)

            // If user starts a newer edit C while B's refusal arrives, C is not clobbered.
            field.editor.requestFocus()
            idle()
            field.editor.setText("C")
            pendingReplies.removeAt(0)(false)
            idle()
            assertEquals("refusal does not clobber active edit C", "C", field.text)
            field.editor.clearFocus()
            idle()
            assertEquals(
                listOf("$domain.set_value(value=B)", "$domain.set_value(value=B)", "$domain.set_value(value=C)"),
                calls,
            )

            // Accepted with no state event settles back to A after OPTIMISTIC_SETTLE_MS.
            pendingReplies.removeAt(0)(true)
            idle()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(VitroCardContext.OPTIMISTIC_SETTLE_MS + 100L))
            assertEquals("missing state event settles back to confirmed text", "A", field.text)
        }
    }

    private companion object {
        const val NOW = 1_794_499_680_000L
        const val PAUSE = 1
        const val VOLUME_SET = 4
        const val VOLUME_MUTE = 8
        const val PREVIOUS = 16
        const val NEXT = 32
        const val TURN_ON = 128
        const val TURN_OFF = 256
        const val STOP = 4096
        const val PLAY = 16384
    }
}
