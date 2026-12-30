/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoStateHeader
import dev.glassworks.engine.vitro.cards.MoreInfoTimerView
import dev.glassworks.engine.vitro.cards.TimerFlowRow
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** More Info of a timer (`more-info-timer`): the time left, the actions for its state, the duration field and the presets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoTimerTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<Pair<String, JSONObject?>>()
    private val frontend = ArrayList<String>()
    private val store = EntityStore()
    private var now = 1_800_000_000_000L
    private var nowReads = 0
    private val looper get() = shadowOf(android.os.Looper.getMainLooper())

    /** [answerWs] false: HA never answers (the registry entry never comes). */
    private fun ctx(
        entry: JSONObject? = JSONObject().put("entity_id", ID).put("options", JSONObject()),
        admin: Boolean = false,
        answerWs: Boolean = true,
        dark: Boolean = true,
    ) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> calls += "$d.$s" to data },
        callWs = { _, done ->
            if (!answerWs) Unit else if (entry != null) done(true, entry, null) else done(false, null, JSONObject().put("code", "not_found"))
        },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haUser = { JSONObject().put("is_admin", admin) }, now = { nowReads++; now },
    )

    private fun timer(state: String, vararg attrs: Pair<String, Any?>) =
        EntityState(ID, state, mapOf("duration" to "0:05:00", "remaining" to "0:05:00", "friendly_name" to "Pasta") + attrs)

    private fun sheet(s: EntityState, context: VitroCardContext = ctx()): MoreInfoSheet {
        store.putLocal(s)
        val sheet = MoreInfoSheet(context) {}
        sheet.inFrontend = { id, view, reason -> frontend += "$id $view $reason" }
        activity.setContentView(sheet)
        sheet.show(ID)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.view() = all(this).filterIsInstance<MoreInfoTimerView>().single()
    private fun MoreInfoSheet.texts() = all(this).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun MoreInfoSheet.button(label: String) = all(this).filterIsInstance<HaButton>().single { it.contentDescription == label }

    private fun MoreInfoSheet.sizeTo(width: Int, height: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
    }

    private fun MoreInfoSheet.bounds(v: View) = Rect(0, 0, v.width, v.height).also { offsetDescendantRectToMyCoords(v, it) }

    @Test @Config(qualifiers = "w1080dp-h1800dp-port-384dpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun durationSeparatorsCenterAboveTheBottomBorder() {
        val sheet = sheet(active(754_000L))
        sheet.sizeTo(2592, 4320)
        val field = sheet.view().durationField
        val separators = all(field).filterIsInstance<TextView>().filter { it.text.toString() == ":" }
        assertEquals(2, separators.size)
        // ha-base-time-input's 56 px border box uses two device pixels for its bottom rule at 2.4x.
        for (separator in separators) assertEquals(Math.round((56f * 2.4f - 2 - separator.height) / 2f), separator.top)
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theDurationRowRoundsTheSheetGapOnlyAfterCenteringTheControls() {
        val s = sheet(active(754_000L))
        // GeckoView, more-info-timer-active at 1.5x. The compact field starts at y=417.6.
        for ((width, height, top) in listOf(Triple(1440, 720, 418), Triple(1080, 1920, 1018), Triple(1440, 720, 418))) {
            s.sizeTo(width, height)
            val field = s.bounds(s.view().durationField)
            assertEquals(top, field.top)
            assertEquals(top + 120, s.bounds(s.button("Set")).top)
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theDurationUnderlineSnapsTheInputBoxesButNotTheSeparatorBorders() {
        val s = sheet(active(754_000L))
        s.sizeTo(1440, 720)
        assertUnderline(s.view().durationField, 2)
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theDurationFocusLineBelongsOnlyToTheActiveInput() {
        val s = sheet(active(754_000L))
        s.sizeTo(1440, 720)
        val field = s.view().durationField
        assertTrue(all(field).filterIsInstance<EditText>()[1].requestFocusFromTouch())
        val b = Bitmap.createBitmap(field.width, field.height, Bitmap.Config.ARGB_8888)
        field.draw(Canvas(b))
        val primary = ctx().theme.primaryColor
        assertEquals((96..185).toList(), (0 until b.width).filter { b.getPixel(it, 83) == primary })
        assertEquals((81..83).toList(), (80..83).filter { b.getPixel(120, it) == primary })
        b.recycle()
    }

    @Test @Config(qualifiers = "w1080dp-h5400dp-port-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theDurationDialogKeepsItsSinglePixelUnderline() {
        val s = sheet(active(754_000L))
        s.sizeTo(1620, 8100)
        val field = s.view().durationField
        assertEquals(343, s.bounds(field).top)
        assertUnderline(field, 1)
    }

    private fun assertUnderline(field: View, rows: Int) {
        val b = Bitmap.createBitmap(field.width, field.height, Bitmap.Config.ARGB_8888)
        field.draw(Canvas(b))
        // ha-input.ts:509-525 paints a 1 CSS px ::after. ha-base-time-input.ts:549-562
        // uses a border between inputs, always one device pixel at this density.
        for (x in listOf(20, 93, 120, 189, 226)) {
            val line = (80..83).filter { b.getPixel(x, it) == 0xFFB1B1B1.toInt() }
            val n = if (x == 93 || x == 189) 1 else rows
            assertEquals("at x=$x", (84 - n..83).toList(), line)
        }
        b.recycle()
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun theTimerControlsShareTheSpaceBelowTheStateHeader() {
        val sheet = sheet(timer("idle"))
        fun center(height: Int): Int {
            sheet.sizeTo(720, height)
            return sheet.bounds(sheet.button("Start")).centerY()
        }
        // HA centers the field and actions in the space left by the header. Another 800 px adds 400 above them.
        val short = center(480)
        assertEquals(short + 400, center(1280))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun theTimerGivesUpBothGapsWhenTheControlsJustFit() {
        val sheet = sheet(timer("idle"), ctx(entry = null))
        sheet.sizeTo(960, 480)
        val header = all(sheet).filterIsInstance<MoreInfoStateHeader>().single()
        // 48 above the sheet, 68 for its title, 24 padding at each end, then field, spacing and Start.
        sheet.sizeTo(960, 48 + 68 + 2 * 24 + header.height + 56 + 24 + 32)
        val field = sheet.bounds(sheet.view().durationField)
        val start = sheet.bounds(sheet.button("Start"))
        assertEquals(sheet.bounds(header).bottom, field.top)
        assertEquals(56, field.height())
        assertEquals(32, start.height())
        assertEquals(sheet.height - 24, start.bottom)
        assertEquals(start.bottom, sheet.bounds(sheet.view()).bottom)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun theTimerDialogWrapsTheControlsEvenWithHeightToSpare() {
        val sheet = sheet(timer("idle"), ctx(entry = null))
        sheet.sizeTo(1280, 800)
        val header = all(sheet).filterIsInstance<MoreInfoStateHeader>().single()
        assertEquals(sheet.bounds(header).bottom, sheet.bounds(sheet.view().durationField).top)
        assertEquals(sheet.bounds(sheet.button("Start")).bottom + 24, sheet.bounds(sheet.surface).bottom)
        val height = sheet.surface.height
        sheet.sizeTo(1280, 1200)
        assertEquals(height, sheet.surface.height)
    }

    @Test
    fun anIdleTimerStartsForTheDurationInTheField() {
        val s = sheet(timer("idle"))
        val v = s.view()
        assertTrue("Idle" in s.texts())
        assertEquals(listOf("Start"), v.actionLabels())
        assertEquals(listOf("0", "05", "00"), v.durationField.values())
        s.button("Start").performClick()
        assertEquals("timer.start", calls.single().first)
        val d = calls.single().second!!.getJSONObject("duration")
        assertEquals(listOf(0, 5, 0), listOf(d.getInt("hours"), d.getInt("minutes"), d.getInt("seconds")))
        // A registry entry without presets: none shown.
        assertNull(v.presetLabels())
    }

    private fun active(leftMs: Long) =
        timer("active", "duration" to "0:30:00", "finishes_at" to EntityStore.formatHaIso((now + leftMs) / 1000.0))

    @Test
    fun aRunningTimerCountsDownAndOffersItsActions() {
        val s = sheet(active(754_000L))
        assertTrue("12:34" in s.texts())
        // A second later the header says so.
        now += 1_000L
        looper.idleFor(java.time.Duration.ofSeconds(1))
        assertTrue("12:33" in s.texts())
        assertEquals(listOf("Set", "Pause", "Cancel", "Finish"), s.view().actionLabels())
        // The field keeps the configured duration, not the time left.
        assertEquals(listOf("0", "30", "00"), s.view().durationField.values())
        s.button("Pause").performClick()
        s.button("Cancel").performClick()
        s.button("Finish").performClick()
        assertEquals(listOf("timer.pause", "timer.cancel", "timer.finish"), calls.map { it.first })
    }

    @Test
    fun aPausedTimerShowsItsTimeAndResumes() {
        val s = sheet(timer("paused", "remaining" to "0:02:30"))
        assertTrue("2:30 (Paused)" in s.texts())
        assertEquals(listOf("Set", "Start", "Cancel", "Finish"), s.view().actionLabels())
        s.button("Start").performClick()
        assertEquals("timer.start", calls.single().first)
        assertFalse("a resume sends no duration", calls.single().second!!.has("duration"))
    }

    @Test
    fun aTypedDurationIsNormalizedAndSet() {
        val s = sheet(timer("idle"))
        s.view().durationField.type(2, "90")
        assertEquals(listOf("0", "06", "30"), s.view().durationField.values())
        s.button("Start").performClick()
        val d = calls.single().second!!.getJSONObject("duration")
        assertEquals(listOf(0, 6, 30), listOf(d.getInt("hours"), d.getInt("minutes"), d.getInt("seconds")))
    }

    @Test
    fun timerRowsFollowThePageOnEachLineButTheDurationStillRunsLeftToRight() {
        val previous = HaLocale.current
        try {
            for (language in listOf("he", "en")) {
                HaLocale.set(previous.copy(language = language), notify = false)
                val presets = JSONArray(listOf(45, 60, 300, 900, 3600))
                val entry = JSONObject().put("options", JSONObject().put("timer", JSONObject().put("presets", presets)))
                val s = sheet(timer("paused"), ctx(entry))
                s.sizeTo(480, 800)
                val rows = all(s.view()).filterIsInstance<TimerFlowRow>()
                assertEquals(listOf(4, 5), rows.map { it.childCount })
                for (row in rows) {
                    val children = List(row.childCount) { row.getChildAt(it) }
                    if (row.childCount == 5) assertTrue(children.last().top > children.first().top)
                    for ((a, b) in children.zipWithNext()) {
                        if (a.top != b.top) assertTrue(a.bottom < b.top)
                        else assertTrue(if (language == "he") b.right < a.left else a.right < b.left)
                    }
                }
                val inputs = all(s.view().durationField).filterIsInstance<EditText>()
                assertTrue(inputs.zipWithNext().all { (a, b) -> a.right < b.left })
                rows.last().getChildAt(2).performClick()
                assertEquals(300, calls.last().second!!.getInt("duration"))
            }
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun presetsStartTheTimerForThatLong() {
        val entry = JSONObject().put("options", JSONObject().put("timer", JSONObject().put("presets", JSONArray(listOf(45, 60, 300, 3600, 60, -5, "x")))))
        val s = sheet(timer("idle"), ctx(entry))
        assertEquals(listOf("45 seconds", "1:00", "5:00", "1:00:00"), s.view().presetLabels())
        all(s).filterIsInstance<TextView>().single { it.text.toString() == "5:00" }.performClick()
        assertEquals("timer.start", calls.single().first)
        assertEquals(300, calls.single().second!!.getInt("duration"))
    }

    @Test
    fun holdingAPresetIsHasEditModeForAnAdmin() {
        val entry = JSONObject().put("options", JSONObject().put("timer", JSONObject().put("presets", JSONArray(listOf(60)))))
        sheet(timer("idle"), ctx(entry, admin = true)).let { s ->
            all(s).filterIsInstance<TextView>().single { it.text.toString() == "1:00" }.performLongClick()
        }
        assertEquals(listOf("$ID edit_presets a timer's presets (edit mode)"), frontend)
        assertTrue(calls.isEmpty())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun darkPresetLabelIsUnderTheFill() = checkPresetInk(true, 194, 0xFF37C8FD.toInt())

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun lightPresetLabelIsUnderTheFill() = checkPresetInk(false, 54, 0xFF009AC7.toInt())

    private fun checkPresetInk(dark: Boolean, expected: Int, actionColor: Int) {
        val entry = JSONObject().put("options", JSONObject().put("timer", JSONObject().put("presets", JSONArray(listOf(300)))))
        val s = sheet(timer("paused"), ctx(entry, dark = dark))
        s.sizeTo(480, 800)
        for (action in listOf("Set", "Start", "Cancel", "Finish")) {
            val label = all(s.button(action)).filterIsInstance<TextView>().single()
            assertEquals(action, actionColor, label.currentTextColor)
        }
        val pill = all(s.view()).filterIsInstance<TextView>().single { it.text.toString() == "5:00" }
        val bitmap = Bitmap.createBitmap(pill.width, pill.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(if (dark) Color.BLACK else Color.WHITE)
        pill.draw(Canvas(bitmap))
        val pixels = IntArray(pill.width * pill.height)
        bitmap.getPixels(pixels, 0, pill.width, 0, 0, pill.width, pill.height)
        bitmap.recycle()
        val ink = if (dark) pixels.maxOf { Color.red(it) } else pixels.minOf { Color.red(it) }
        assertEquals("label after the 20% fill", expected.toDouble(), ink.toDouble(), 1.0)
    }

    @Test
    fun anUnavailableTimerHasNoActions() {
        val s = sheet(timer("unavailable"))
        // HA's computeDisplayTimer shows the time left of any state but idle, an unavailable one's too.
        assertTrue("5:00" in s.texts())
        assertTrue(s.view().actionLabels().isEmpty())
    }

    @Test
    fun durationsAndPresetLabelsAreHas() {
        assertEquals("{\"hours\":1,\"minutes\":2,\"seconds\":3,\"milliseconds\":500}", MoreInfoTimerView.durationData("1:02:03.5").toString())
        assertEquals("{\"seconds\":90}", MoreInfoTimerView.durationData("90").toString())
        assertNull(MoreInfoTimerView.durationData("1:2:3:4"))
        assertEquals("45 seconds", MoreInfoTimerView.presetLabel(45))
        assertEquals("1:05", MoreInfoTimerView.presetLabel(65))
        assertEquals("2:00:05", MoreInfoTimerView.presetLabel(7205))
        assertEquals(listOf(5, 2), MoreInfoTimerView.presetsOf(JSONArray(listOf(5.9, 0, 2, 5, "2"))))
        // Finished: it ran out or was finished, not cancelled.
        assertTrue(MoreInfoTimerView.justFinished(timer("active"), timer("idle", "last_transition" to "finished")))
        assertFalse(MoreInfoTimerView.justFinished(timer("active"), timer("idle", "last_transition" to "cancelled")))
    }

    // ---- the review of #1509 (each fails on the code before its fix, or on the mutation it names)

    @Test
    fun startSendsWhatTheFieldShowsWhileItStillHasFocus() {
        // A tap on Start in touch mode takes no focus, so the minutes field never blurs: Start reads it.
        val s = sheet(timer("idle"))
        val minutes = all(s.view().durationField).filterIsInstance<EditText>()[1]
        minutes.requestFocus()
        minutes.setText("10")
        val start = s.button("Start")
        assertFalse(start.isFocusableInTouchMode)
        start.performClick()
        assertEquals(10, calls.single().second!!.getJSONObject("duration").getInt("minutes"))
    }

    private fun EditText.key(code: Int) {
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    @Test
    fun startLeavesTheFieldSoTheNextDigitStartsOver() {
        // HA's tap on Start blurs the input; tapping back in selects its value. Tap minutes, type 10, Start, tap
        // minutes, type 5. (A tap's focus puts the window in touch mode.)
        val s = sheet(timer("idle"))
        val field = s.view().durationField
        val minutes = all(field).filterIsInstance<EditText>()[1]
        minutes.requestFocusFromTouch()
        minutes.setText("10")
        s.button("Start").performClick()
        assertTrue("no input keeps focus after Start", all(field).filterIsInstance<EditText>().none { it.isFocused })
        minutes.requestFocusFromTouch()
        looper.idle()
        minutes.key(KeyEvent.KEYCODE_5)
        assertEquals(listOf("0", "5", "00"), field.values())
        s.button("Start").performClick()
        val d = calls.map { it.second!!.getJSONObject("duration") }
        assertEquals(listOf(10, 5), d.map { it.getInt("minutes") })
        assertEquals(listOf(0, 0), d.map { it.getInt("hours") })
    }

    @Test
    fun anUntouchedFieldStartsForTheConfiguredDurationToTheMillisecond() {
        // HA's `_duration` is `createDurationData` of the attribute, milliseconds included, until a field changes.
        val s = sheet(timer("idle", "duration" to "0:00:30.5"))
        assertEquals(listOf("0", "00", "30"), s.view().durationField.values())
        s.button("Start").performClick()
        val d = calls.single().second!!.getJSONObject("duration")
        assertEquals(listOf(0L, 0L, 30L, 500L), listOf("hours", "minutes", "seconds", "milliseconds").map { d.getLong(it) })
    }

    @Test
    fun hoursTakeNineDigitsAtMost() {
        // Twenty digits would overflow the total in seconds (a Long) and read as 0.
        val s = sheet(timer("idle"))
        val field = s.view().durationField
        field.type(0, "12345678901234567890")
        assertEquals("123456789", field.values()[0])
        s.button("Start").performClick()
        assertEquals(123_456_789L, calls.single().second!!.getJSONObject("duration").getLong("hours"))
    }

    @Test
    fun aDigitTypedIntoAFocusedFieldReplacesItsValue() {
        // HA selects a field's value on focus: "05", then 1, is "1" (not refused, nor "051").
        val s = sheet(timer("idle"))
        val minutes = all(s.view().durationField).filterIsInstance<EditText>()[1]
        assertEquals("05", minutes.text.toString())
        minutes.requestFocus()
        looper.idle()
        minutes.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_1))
        minutes.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_1))
        assertEquals("1", minutes.text.toString())
        // No two-digit limit: 120 minutes is two hours.
        minutes.setText("120")
        s.button("Start").performClick()
        val d = calls.single().second!!.getJSONObject("duration")
        assertEquals(listOf(2, 0, 0), listOf(d.getInt("hours"), d.getInt("minutes"), d.getInt("seconds")))
    }

    @Test
    fun theCountdownTicksWhenTheSheetIsShownBeforeItIsOnScreen() {
        // VitroView's order: show(), then the sheet is added. HA never answers the registry call.
        store.putLocal(active(754_000L))
        val sheet = MoreInfoSheet(ctx(answerWs = false)) {}
        sheet.show(ID)
        activity.setContentView(sheet)
        looper.idle()
        assertTrue("12:34" in sheet.texts())
        now += 1_000L
        looper.idleFor(java.time.Duration.ofSeconds(1))
        assertTrue("12:33" in sheet.texts())
    }

    @Test
    fun closingTheSheetStopsTheCountdown() {
        val s = sheet(active(754_000L))
        looper.idleFor(java.time.Duration.ofSeconds(2))
        s.dismiss()
        looper.idleFor(java.time.Duration.ofSeconds(1))
        val reads = nowReads
        looper.idleFor(java.time.Duration.ofSeconds(5))
        assertEquals("nothing ticks after the close", reads, nowReads)
    }

    @Test
    fun theFieldKeepsWhatWasTypedThroughTheTimersStates() {
        val s = sheet(timer("idle"))
        val field = s.view().durationField
        field.type(1, "10")
        for (st in listOf(active(600_000L), timer("paused", "remaining" to "0:04:00"), timer("idle", "last_transition" to "finished"))) {
            store.putLocal(st)
            looper.idle()
            assertEquals(st.state, listOf("0", "10", "00"), field.values())
        }
        s.button("Start").performClick()
        assertEquals(10, calls.single().second!!.getJSONObject("duration").getInt("minutes"))
    }

    @Test
    fun presetsAreWholeSecondsOverZeroAsHasNumberReadsThem() {
        assertEquals(listOf(1, 2), MoreInfoTimerView.presetsOf(JSONArray(listOf(0.5, 1.9, 2, 1))))
        // Number(true) is 1; "" and false are 0, so neither.
        assertEquals(listOf(1, 5), MoreInfoTimerView.presetsOf(JSONArray(listOf(true, 5, false, ""))))
    }

    @Test
    fun aDurationThatIsntANumberSeedsNothing() {
        assertNull(MoreInfoTimerView.durationData("abc"))
        assertNull(MoreInfoTimerView.durationData("Infinity"))
        val d = MoreInfoTimerView.durationData("x:5:Infinity")!!
        assertEquals(listOf(0L, 5L, 0L), listOf(d.getLong("hours"), d.getLong("minutes"), d.getLong("seconds")))
    }

    private companion object {
        const val ID = "timer.pasta"
    }
}
