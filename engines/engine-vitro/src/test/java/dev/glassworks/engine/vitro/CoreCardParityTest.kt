/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.text.Layout
import android.text.Spanned
import android.text.style.AlignmentSpan
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.cards.DateCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.HaErrorCardView
import dev.glassworks.engine.vitro.cards.SmallCardConfigs
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.logbookPath
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaTarget
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * HA's core cards where the parity harness found Vitro off (#1010, #1014, #1015, #1016, #1043, #1044, #1051), and the
 * entities card's spacing follow-ups from #1105: each as HA's frontend source lays it out, at the S1's 1.5x.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class CoreCardParityTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val moreInfo = ArrayList<String>()
    private var forecast: List<ForecastDay> = emptyList()

    private fun ctx(dark: Boolean = true, version: String? = null) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        subscribeForecast = { _, _, on -> on(forecast); {} },
        haConfig = { JSONObject().put("version", version) },
        now = { NOW },
    )

    private val dp get() = activity.resources.displayMetrics.density

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf(*attrs), lastChanged = (NOW - 5 * 60_000) / 1000.0))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** [card] on screen, [widthDp] wide and [heightDp] tall (null: as tall as it wants). */
    private fun <T : View> show(card: T, widthDp: Int = 320, heightDp: Int? = null): T {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams((widthDp * dp).roundToInt(), heightDp?.let { (it * dp).roundToInt() } ?: ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        return card
    }

    private fun entities(json: String) = show(EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject(json))), 464)

    // ------------------------------------------------------------------ alarm panel (#1016)

    @Test
    fun alarmChipTakesHaStateColors() {
        val ctx = ctx()
        fun chip(state: String) = AlarmPanelCardView.chipColor(ctx, EntityState("alarm_control_panel.house", state, emptyMap()))
        // `--state-unavailable-color` is HA's `--disabled-text-color`: #6f6f6f in the dark theme, not the inactive grey.
        assertEquals(0xFF6F6F6F.toInt(), chip("unavailable"))
        assertEquals(0xFFF44336.toInt(), chip("triggered"))
        assertEquals(0xFF4CAF50.toInt(), chip("armed_night"))
        assertEquals(0xFFFF9800.toInt(), chip("arming"))
        // Disarmed has no color of its own: the card's `--state-inactive-color`.
        assertEquals(0xFF9E9E9E.toInt(), chip("disarmed"))
        assertEquals(0xFFBDBDBD.toInt(), AlarmPanelCardView.chipColor(ctx(dark = false), EntityState("alarm_control_panel.house", "unavailable", emptyMap())))
    }

    @Test
    fun alarmChipHonorsEntityIconAttribute() {
        // hui-alarm-panel-card renders <ha-state-icon .stateObj=${stateObj}>, which honors the entity's own icon first.
        put("alarm_control_panel.house", "arming", "friendly_name" to "Alarm", "icon" to "mdi:home-alert")
        val card = show(AlarmPanelCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house"}"""))))
        val chip = all(card).filterIsInstance<LinearLayout>().single { it.isClickable && it.childCount == 2 && it.getChildAt(0) is MdiIconView }
        assertEquals("mdi:home-alert", (chip.getChildAt(0) as MdiIconView).icon)
    }

    @Test
    fun alarmButtonsAreHasFilledButtons() {
        // hui-alarm-panel-card's ha-button `appearance="filled"`: brand (arm) and danger (disarm), the label in
        // `--ha-color-on-<variant>-normal` on `--ha-color-fill-<variant>-normal-resting` (color/wa.globals.ts).
        put("alarm_control_panel.house", "disarmed", "friendly_name" to "Alarm", "supported_features" to 3, "code_format" to "number")
        fun label(dark: Boolean, text: String): TextView {
            val card = show(AlarmPanelCardView(ctx(dark), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house"}"""))))
            return all(card).filterIsInstance<TextView>().single { it.text.toString() == text }
        }
        fun fill(tv: TextView): Int = (tv.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        // Dark: primary 60 on primary 10; light: primary 40 on primary 90.
        label(true, "Arm away").let { assertEquals(0xFF37C8FD.toInt(), it.currentTextColor); assertEquals(0xFF002E3E.toInt(), fill(it)) }
        label(false, "Arm away").let { assertEquals(0xFF009AC7.toInt(), it.currentTextColor); assertEquals(0xFFDFF3FC.toInt(), fill(it)) }
        put("alarm_control_panel.house", "armed_away", "friendly_name" to "Alarm", "supported_features" to 3, "code_format" to "number")
        // Danger: red 60 on red 10 dark, red 40 on red 90 light.
        label(true, "Disarm").let { assertEquals(0xFFF3676C.toInt(), it.currentTextColor); assertEquals(0xFF3E0913.toInt(), fill(it)) }
        label(false, "Disarm").let { assertEquals(0xFFB30532.toInt(), it.currentTextColor); assertEquals(0xFFFFDEDC.toInt(), fill(it)) }
    }

    @Test
    fun alarmKeypadDigitsSitUnderTheirKeysFill() {
        // ha-control-button's fill is `.button::before`, positioned, so HA paints it over the digit: on the dark theme
        // the 20% `--disabled-color` (#464646) takes `--primary-text-color` (225) to 194.
        put("alarm_control_panel.house", "disarmed", "friendly_name" to "Alarm", "supported_features" to 3, "code_format" to "number")
        val card = show(AlarmPanelCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house"}"""))))
        val key = all(card).filterIsInstance<TextView>().single { it.text.toString() == "1" }.parent as View
        val bmp = android.graphics.Bitmap.createBitmap(key.width, key.height, android.graphics.Bitmap.Config.ARGB_8888)
        key.draw(android.graphics.Canvas(bmp))
        var brightest = 0
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) brightest = maxOf(brightest, android.graphics.Color.green(bmp.getPixel(x, y)))
        assertEquals(194f, brightest.toFloat(), 3f)
        // The clear key is disabled until a code is entered, then `.clear`'s red.
        val clear = all(card).single { it.contentDescription?.toString() == dev.glassworks.engine.vitro.data.HaText.ui("ui.card.alarm_control_panel.clear_code") }
        val x = all(clear).filterIsInstance<MdiIconView>().single()
        assertFalse(clear.isEnabled)
        assertEquals(ctx().theme.disabledTextColor, x.tintColor)
        key.performClick()
        assertTrue(clear.isEnabled)
        assertEquals(0xFFF44336.toInt(), x.tintColor)
    }

    @Test
    fun aNarrowAlarmPanelSpillsPastItsCardAsHas() {
        // HA's ha-card doesn't clip. In a 150 px card the name shrinks to its longest word and wraps, the chip keeps its
        // width and runs past the card's end, the buttons wrap onto lines of their own (`.actions` flex-wrap), and the
        // 224 px keypad stays whole, centered past both edges.
        put("alarm_control_panel.house", "disarmed", "friendly_name" to "Alarm", "supported_features" to 3, "code_format" to "number")
        fun at(widthDp: Int): AlarmPanelCardView = show(
            AlarmPanelCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house", "name": "Reading Lamp"}"""))),
            widthDp,
        )
        fun View.leftIn(root: View): Int {
            var x = 0
            var v: View = this
            while (v !== root) { x += v.left; v = v.parent as View }
            return x
        }
        val narrow = at(150)
        assertTrue(narrow.contentSpills)
        val texts = all(narrow).filterIsInstance<TextView>()
        val title = texts.single { it.text.toString() == "Reading Lamp" }
        assertEquals(2, title.layout.lineCount)
        val chip = all(narrow).filterIsInstance<LinearLayout>().single { it.isClickable && it.childCount == 2 && it.getChildAt(0) is MdiIconView }
        assertTrue("the chip runs past the card", chip.leftIn(narrow) + chip.width > narrow.width)
        // ... and isn't cut at the header's 16 px of padding on its way (`h1.card-header` has no overflow): drawn to the card's
        // edge and past it, over the card next door's margin.
        assertFalse("the header clips the chip at its padding", (chip.parent as android.view.ViewGroup).clipToPadding)
        assertEquals("right after the name", title.leftIn(narrow) + title.width, chip.leftIn(narrow))
        val home = texts.single { it.text.toString() == "Arm home" }
        val away = texts.single { it.text.toString() == "Arm away" }
        assertTrue("one button per line", away.top > home.top)
        for (b in listOf(home, away)) assertEquals("centered", narrow.width / 2f, b.leftIn(narrow) + b.width / 2f, 2f)
        val keypad = texts.single { it.text.toString() == "1" }.parent.parent.parent as View
        assertEquals(((3 * 56 + 2 * 16 + 2 * 12) * dp).roundToInt().toFloat(), keypad.width.toFloat(), 2f)
        assertTrue("past the start", keypad.leftIn(narrow) < 0)
        assertEquals("centered", narrow.width / 2f, keypad.leftIn(narrow) + keypad.width / 2f, 2f)
        // And they draw whole: no view between them and the card, the card included, cuts them at its children's
        // bounds or at its padding (the header's 16 px, the card's border inset), where GeckoView draws the chip over
        // the next column (device parity run, w150/s-conditional-base beside this panel).
        fun assertUncut(v: View) {
            var p = v.parent as ViewGroup
            while (true) {
                val padded = p.paddingLeft != 0 || p.paddingTop != 0 || p.paddingRight != 0 || p.paddingBottom != 0
                assertFalse("${p.javaClass.simpleName} clips its children", p.clipChildren)
                assertFalse("${p.javaClass.simpleName}'s padding clips", padded && p.clipToPadding)
                if (p === narrow) return
                p = p.parent as ViewGroup
            }
        }
        assertUncut(chip)
        assertUncut(keypad)

        // With room, as before: one line for the name, the chip at the end, the buttons side by side.
        val wide = at(324)
        val wideTexts = all(wide).filterIsInstance<TextView>()
        assertEquals(1, wideTexts.single { it.text.toString() == "Reading Lamp" }.layout.lineCount)
        val wideChip = all(wide).filterIsInstance<LinearLayout>().single { it.isClickable && it.childCount == 2 && it.getChildAt(0) is MdiIconView }
        assertEquals((wide.width - (16 * dp).roundToInt() - wide.paddingRight).toFloat(), (wideChip.leftIn(wide) + wideChip.width).toFloat(), 2f)
        assertEquals(wideTexts.single { it.text.toString() == "Arm home" }.top, wideTexts.single { it.text.toString() == "Arm away" }.top)
    }

    @Test
    fun aNarrowAlarmPanelDrawsItsKeypadAndChipPastItsEdges() {
        // Laid out past the card is not enough: every padded ViewGroup on the way clips what it draws to its padding
        // while clipToPadding holds, whatever clipChildren says. The device run showed Vitro's keypad cut at the card's
        // border and its chip 16 px inside the card's end, where HA draws both whole (w150/alarm-panel, #1336). So the
        // card is drawn in a parent wider than it and the ink past its edges is counted.
        put("alarm_control_panel.house", "armed_custom_bypass", "friendly_name" to "Alarm", "supported_features" to 3, "code_format" to "number")
        // The parent lets it spill, as the sections grid holding a card does (HaGridLayout).
        val root = FrameLayout(activity).apply { clipChildren = false }
        activity.setContentView(root)
        val card = AlarmPanelCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house", "name": "Alarm"}""")))
        val side = (60 * dp).roundToInt()
        root.addView(card, FrameLayout.LayoutParams((150 * dp).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = side })
        repeat(3) { idle() }
        val bmp = android.graphics.Bitmap.createBitmap(card.width + 2 * side, card.height, android.graphics.Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(bmp))
        fun inkIn(x0: Int, x1: Int, y0: Int, y1: Int): Int {
            var n = 0
            for (y in y0.coerceAtLeast(0) until y1.coerceAtMost(bmp.height)) for (x in x0.coerceAtLeast(0) until x1.coerceAtMost(bmp.width)) {
                if (Color.alpha(bmp.getPixel(x, y)) > 0) n++
            }
            return n
        }
        fun View.topIn(): Int {
            var y = 0
            var v: View = this
            while (v !== card) { y += v.top; v = v.parent as View }
            return y
        }
        val texts = all(card).filterIsInstance<TextView>()
        val keyTop = texts.single { it.text.toString() == "1" }.topIn()
        val pastStart = inkIn(0, side - 2, keyTop, keyTop + (56 * dp).roundToInt())
        val pastEnd = inkIn(side + card.width + 2, bmp.width, keyTop, keyTop + (56 * dp).roundToInt())
        assertTrue("the keypad's first column shows past the card's start: $pastStart px", pastStart > 200)
        assertTrue("its last column past the card's end: $pastEnd px", pastEnd > 200)
        val chip = all(card).filterIsInstance<LinearLayout>().single { it.isClickable && it.childCount == 2 && it.getChildAt(0) is MdiIconView }
        val chipTop = chip.topIn()
        val chipPast = inkIn(side + card.width + 2, bmp.width, chipTop, chipTop + chip.height)
        assertTrue("the chip runs past the card's end: $chipPast px", chipPast > 200)

        // ha-chip-base's `max-width: 100%`: the chip is as wide as the header's content box at most, and its label cut.
        val header = chip.parent as ViewGroup
        assertEquals(header.width - header.paddingLeft - header.paddingRight, chip.width)
        val label = chip.getChildAt(1) as TextView
        assertTrue("the label is cut: ${label.width} px for \"${label.text}\"", label.width < label.paint.measureText(label.text.toString()))
    }

    // ------------------------------------------------------------------ entities card: row buttons

    @Test
    fun aSqueezedRowButtonWrapsDownToItsLongestWordAsHas() {
        // HA's `.button { text-wrap: wrap }`: in a 150 px card the name shrinks to its padding and a running script's
        // button takes what's left, but never less than its longest word, so "Cancel 2" wraps to "Cancel" over "2" and
        // runs past the row's end (w150/entities-buttons). With room, one line as before.
        put("script.water", "on", "mode" to "single", "current" to 1, "friendly_name" to "Water garden")
        // Queued with a `max`: HA shows Run after Cancel, and both buttons shrink with the name.
        put("script.chime", "on", "mode" to "queued", "current" to 2, "max" to 10, "friendly_name" to "Chime")
        fun at(widthDp: Int) = show(EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["script.water", "script.chime"]}"""))), widthDp)
        fun label(card: View, text: String) = all(card).filterIsInstance<TextView>().first { it.text.toString() == text && it.isShown }
        val narrow = at(150)
        val two = label(narrow, "Cancel 2")
        val one = label(narrow, "Cancel")
        assertEquals(2, two.layout.lineCount)
        assertEquals("Cancel", two.text.subSequence(two.layout.getLineStart(0), two.layout.getLineEnd(0)).toString().trim())
        val word = kotlin.math.ceil(two.paint.measureText("Cancel")).toInt() + two.compoundPaddingLeft + two.compoundPaddingRight
        assertEquals("as wide as its longest word", word.toFloat(), two.width.toFloat(), 1f)
        assertEquals(1, one.layout.lineCount)
        assertEquals("a one-word label keeps its width", word.toFloat(), one.width.toFloat(), 1f)
        // Two 14 px lines (`line-height: 1`) and the label's 4 px above and below: the button grows to 36 px, as the web's
        // strip measures it (EntityRowControls.ButtonStrip, EntityRowViewTest).
        assertTrue("36 px tall: ${two.height}", two.height >= (36f * dp).roundToInt() - 1)
        val run = label(narrow, "Run")
        assertEquals(1, run.layout.lineCount)
        assertTrue("Run after Cancel 2, past the row", run.parent === two.parent && run.left >= two.right)
        assertEquals(1, label(at(324), "Cancel 2").layout.lineCount)
    }

    // ------------------------------------------------------------------ entity card

    @Test
    fun anUnavailableLightsIconOnTheEntityCardIsTheUnavailableColor() {
        // hui-entity-card colors a light by default; `_computeColor` ends in `stateColorCss`, which gives an unavailable
        // entity `--state-unavailable-color` (#6f6f6f dark), not the card's inactive `--state-icon-color`.
        put("light.kitchen", "unavailable", "friendly_name" to "Kitchen Pendant")
        put("light.hall", "off", "friendly_name" to "Hall")
        fun icon(id: String): Int {
            val card = show(EntityCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entity", "entity": "$id"}"""))))
            return all(card).filterIsInstance<MdiIconView>().single().tintColor
        }
        assertEquals(0xFF6F6F6F.toInt(), icon("light.kitchen"))
        assertEquals(ctx().theme.stateIconColor, icon("light.hall"))
    }

    // ------------------------------------------------------------------ to-do list

    @Test
    fun aNarrowTodoListWrapsADueItemsSummaryAndDueLineAsHasRowsDo() {
        // HA 2026.12's `.multiline .column { white-space: normal }`: a row with a due date (or a description) wraps its
        // summary and its due line, and grows by each line; a plain row stays one line, cut at the card's edge.
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("version", "2026.12.0") }, now = { NOW },
        )
        val todo = TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "todo-list", "entity": "todo.chores", "hide_create": true}""")))
        show(todo)
        todo.setItemsForTest(listOf(
            TodoItem("1", "Replace the hallway bulb", false, due = "2030-01-15"),
            TodoItem("2", "Wipe the oven door and the hob", false),
        ))
        fun layoutAt(css: Int) {
            todo.measure(View.MeasureSpec.makeMeasureSpec((css * dp).roundToInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            todo.layout(0, 0, todo.measuredWidth, todo.measuredHeight)
        }
        val texts = all(todo).filterIsInstance<TextView>()
        val summary = texts.single { it.text.toString() == "Replace the hallway bulb" }
        val plain = texts.single { it.text.toString() == "Wipe the oven door and the hob" }
        val column = summary.parent as ViewGroup
        val due = (column.getChildAt(1) as ViewGroup).getChildAt(1) as TextView
        val row = column.parent as View
        layoutAt(498)
        assertEquals(1, summary.layout.lineCount)
        assertEquals(1, due.layout.lineCount)
        assertEquals((40f + 22.4f + 19.2f) * dp, row.height.toFloat(), 1f)
        val wideCard = todo.measuredHeight
        val wideRow = row.height
        layoutAt(150)
        val lines = summary.layout.lineCount
        assertTrue("the summary wraps: $lines line(s)", lines > 1)
        assertEquals("nothing cut", 0, summary.layout.getEllipsisCount(lines - 1))
        assertTrue("the due line wraps", due.layout.lineCount > 1)
        assertEquals((40f + 22.4f * lines + 19.2f * due.layout.lineCount) * dp, row.height.toFloat(), 1f)
        assertEquals("the card grows by the row", (wideCard + row.height - wideRow).toFloat(), todo.measuredHeight.toFloat(), 2f)
        assertEquals(1, plain.layout.lineCount)
    }

    @Test
    fun aDueLinesClockShrinksWithItsTimeInANarrowCardAsInHa() {
        // HA's `.due` is a flex row: in a 150 px card (a 64.6 px column; the parity cases s-todo-list-*, #1337 and #1339) the
        // 14 px clock (`ha-svg-icon`, flex-shrink 1) gives up width as well as the time, so "10 hours ago" keeps "10 hours"
        // on one line (2 lines in HA, with the clock at 10.1 px), where a fixed clock wrapped it to 3.
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("version", "2026.12.0") }, now = { NOW },
        )
        val todo = TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "todo-list", "entity": "todo.chores", "hide_create": true}""")))
        show(todo)
        fun at(offsetMs: Long) = java.time.Instant.ofEpochMilli(NOW + offsetMs).toString()
        todo.setItemsForTest(listOf(
            TodoItem("1", "Replace the hallway bulb", false, due = at(2 * 86_400_000L)),
            TodoItem("2", "Clean the dryer filter", true, due = at(-3 * 86_400_000L)),
            TodoItem("3", "Water the plants", true, due = at(-10 * 3_600_000L)),
        ))
        todo.measure(View.MeasureSpec.makeMeasureSpec((150 * dp).roundToInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        todo.layout(0, 0, todo.measuredWidth, todo.measuredHeight)
        val dues = all(todo).filterIsInstance<TextView>().filter { (it.parent as? ViewGroup)?.getChildAt(0) is MdiIconView }.associateBy { it.text.toString() }
        assertEquals(setOf("In 2 days", "3 days ago", "10 hours ago"), dues.keys)
        // HA's device run (w150/s-todo-list-base): the column is 64.6 px, the times take 2 lines each, and the clock of
        // "10 hours ago" shrinks to 10.1 px ("3 days ago"'s to 11.8, "In 2 days"'s to 13.8), where Vitro kept 14 px and wrapped it to 3.
        val column = (dues.getValue("10 hours ago").parent as ViewGroup).width / dp
        assertEquals(64.6f, column, 0.5f)
        for ((text, lines) in mapOf("In 2 days" to 2, "3 days ago" to 2, "10 hours ago" to 2)) {
            assertEquals(text, lines, dues.getValue(text).layout.lineCount)
        }
        val clock = { text: String -> ((dues.getValue(text).parent as ViewGroup).getChildAt(0).width) / dp }
        assertEquals(13.8f, clock("In 2 days"), 0.7f)
        assertEquals(11.8f, clock("3 days ago"), 0.7f)
        assertEquals(10.1f, clock("10 hours ago"), 0.7f)
    }

    // ------------------------------------------------------------------ buttons row (#1051)

    private fun chips(card: View): List<View> = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.ButtonChip>()

    @Test
    fun buttonsRowChipKeepsTheLabelGapWithoutAName() {
        put("light.hall", "on", "friendly_name" to "Hall", "brightness" to 255)
        put("light.porch", "off", "friendly_name" to "Porch")
        val card = entities("""{"type": "entities", "entities": [{"type": "buttons", "entities": ["light.hall", {"entity": "light.porch", "name": "Porch"}, {"entity": "light.hall", "show_icon": false}]}]}""")
        val widths = chips(card).map { it.width / dp }
        assertEquals(3, widths.size)
        // ha-assist-chip with an icon: 8 px in, the 18 px badge, the 8 px gap before the (empty) label, 16 px out.
        assertEquals(8f + 18f + 8f + 16f, widths[0], 0.7f)
        assertTrue("a named chip is wider than an icon-only one", widths[1] > widths[0] + 20f)
        // Neither icon nor name: 16 px either side of nothing.
        assertEquals(32f, widths[2], 0.7f)
    }

    @Test
    fun buttonsRowChipIconDimsWithBrightnessAndUsesTheSecondaryTextColorWhenOff() {
        put("light.hall", "on", "friendly_name" to "Hall", "brightness" to 128)
        put("light.porch", "off", "friendly_name" to "Porch")
        val ctx = ctx()
        val card = entities("""{"type": "entities", "entities": [{"type": "buttons", "entities": ["light.hall", "light.porch"]}]}""")
        val icons = all(card).filterIsInstance<MdiIconView>()
        val amber = 0xFFFFC107.toInt()
        val f = (128 + 245) / 500f
        fun ch(c: Int) = (c * f).roundToInt()
        // state-badge's `filter: brightness(…)` over the light's amber.
        assertEquals(Color.rgb(ch(Color.red(amber)), ch(Color.green(amber)), ch(Color.blue(amber))), icons[0].tintColor)
        // An off light has no state color: the `--secondary-text-color` hui-buttons-base gives the badge.
        assertEquals(ctx.theme.secondaryTextColor, icons[1].tintColor)
    }

    @Test
    fun buttonsRowHaRefusesIsItsErrorCard() {
        fun parse(json: String) = EntityRowConfig.parse(JSONObject(json))!!
        parse("""{"type": "buttons"}""").let {
            assertEquals(EntityRowConfig.ERROR_ROW, it.rowType)
            assertEquals("Entities need to be an array", it.name)
        }
        assertEquals("Invalid entity ID at position 1: nope", parse("""{"type": "buttons", "entities": ["light.a", "nope"]}""").name)
        assertEquals("Object at position 0 is missing entity field", parse("""{"type": "buttons", "entities": [{"name": "x"}]}""").name)
        assertEquals("buttons", parse("""{"type": "buttons", "entities": ["light.a", {"entity": "light.b"}]}""").rowType)
        val card = entities("""{"type": "entities", "entities": [{"type": "buttons"}]}""")
        assertTrue("HA's error card is the row", all(card).any { it is HaErrorCardView })
    }

    // ------------------------------------------------------------------ entities card header (#1044)

    @Test
    fun anEmptyTitleKeepsTheHeaderWithItsToggle() {
        put("light.a", "on", "friendly_name" to "A")
        put("switch.b", "off", "friendly_name" to "B")
        val rows = """["light.a", "switch.b"]"""
        val titled = entities("""{"type": "entities", "title": "", "entities": $rows}""")
        val switch = all(titled).filterIsInstance<HaSwitchView>().first { it.contentDescription == "Toggle entities" }
        assertEquals(View.VISIBLE, switch.visibility)
        val bare = entities("""{"type": "entities", "entities": $rows}""")
        assertTrue("no header without a title key", all(bare).filterIsInstance<HaSwitchView>().none { it.contentDescription == "Toggle entities" })
        // The empty `.name` has no line box: the header is 20 px + its toggle + 24 px (less the content's 8 px pull-up),
        // shorter than a titled card's.
        val named = entities("""{"type": "entities", "title": "Lights", "entities": $rows}""")
        assertTrue("an empty title's header is shorter than a named one's", titled.height < named.height)
        assertTrue("and taller than none", titled.height > bare.height)
    }

    @Test
    fun anEmptyTitleWithOneToggleRowHasNoHeader() {
        put("light.a", "on", "friendly_name" to "A")
        put("sensor.t", "21", "friendly_name" to "T")
        val titled = entities("""{"type": "entities", "title": "", "entities": ["light.a", "sensor.t"]}""")
        val bare = entities("""{"type": "entities", "entities": ["light.a", "sensor.t"]}""")
        assertEquals("one toggle row: no header toggle, so no header", bare.height, titled.height)
    }

    @Test
    fun showHeaderToggleWithoutATitleShowsTheHeader() {
        put("light.a", "on", "friendly_name" to "A")
        val toggled = entities("""{"type": "entities", "show_header_toggle": true, "entities": ["light.a"]}""")
        val switch = all(toggled).filterIsInstance<HaSwitchView>().firstOrNull { it.contentDescription == "Toggle entities" }
        assertNotNull("computeShowHeaderToggle: `show_header_toggle: true` alone", switch)
        assertEquals(View.VISIBLE, switch!!.visibility)
    }

    // ------------------------------------------------------------------ entities card spacing (#1105 follow-ups)

    private fun dividers(card: View): List<View> =
        all(card).filter { it.javaClass == View::class.java && it.height in 1..2 && it.width > 0 }

    @Test
    fun aTitledCardsFirstDividerTakesNoGapFromTheTitle() {
        put("light.a", "on", "friendly_name" to "A")
        val card = entities("""{"type": "entities", "title": "Rows", "entities": [{"type": "divider"}, "light.a"]}""")
        val line = dividers(card).first()
        assertEquals("the title is outside #states: no row gap above the first divider", 0, (line.layoutParams as ViewGroup.MarginLayoutParams).topMargin)
    }

    @Test
    fun aConditionalDividerAfterASectionTakesTheGapAPlainOneDoes() {
        put("light.a", "on", "friendly_name" to "A")
        fun gapAfterSection(divider: String): Int {
            val card = entities("""{"type": "entities", "entities": ["light.a", {"type": "section", "label": "More"}, $divider, "light.a"]}""")
            val label = all(card).first { it is TextView && it.text == "More" }
            val section = label.parent as View
            val col = section.parent as ViewGroup
            val after = col.getChildAt(col.indexOfChild(section) + 1)
            return (after.layoutParams as ViewGroup.MarginLayoutParams).topMargin
        }
        val plain = gapAfterSection("""{"type": "divider"}""")
        assertEquals((8 * dp).toInt(), plain)
        assertEquals(plain, gapAfterSection("""{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.a", "state": "on"}], "row": {"type": "divider"}}"""))
    }

    @Test
    fun aButtonRowWaitsForHaBeforeFixingItsIconBox() {
        val owner = Any()
        store.resetSnapshot(owner)
        val card = entities("""{"type": "entities", "entities": [{"type": "button", "entity": "light.late", "name": "Late"}]}""")
        val icon = all(card).filterIsInstance<MdiIconView>().first()
        assertEquals("no answer yet: no icon box", 0, icon.width)
        // HA's states land after the build's wait: the row is laid out from them, with its icon.
        put("light.late", "on", "friendly_name" to "Late")
        store.markSnapshot(setOf("light.late"), owner)
        repeat(3) { idle() }
        assertEquals(View.VISIBLE, icon.visibility)
        assertEquals((24 * dp).roundToInt(), icon.width)
    }

    @Test
    fun aButtonRowWhoseEntityHaLacksKeepsItsLayout() {
        val owner = Any()
        store.resetSnapshot(owner)
        store.markSnapshot(setOf("light.gone"), owner)
        val card = entities("""{"type": "entities", "entities": [{"type": "button", "entity": "light.gone", "name": "Gone"}]}""")
        val icon = all(card).filterIsInstance<MdiIconView>().first()
        assertEquals(0, icon.width)
        // HA lays the row out once, from its first answer: an entity that appears later doesn't grow it.
        put("light.gone", "on", "friendly_name" to "Gone")
        repeat(3) { idle() }
        assertEquals(0, icon.width)
    }

    // ------------------------------------------------------------------ date (#1043)

    private fun date(json: String, heightDp: Int): Pair<DateCardView, TextView> {
        val card = show(DateCardView(ctx(), LovelaceParser.parseCard(JSONObject(json))), 246, heightDp)
        val text = all(card).filterIsInstance<TextView>().first { it.text.contains("November") }
        return card to text
    }

    @Test
    fun anEmptyDateTitleTakesOnlyTheRowGap() {
        val (base, baseText) = date("""{"type": "date"}""", 56)
        val (empty, emptyText) = date("""{"type": "date", "title": ""}""", 56)
        // 20 px on a 24 px line box, centered in what's inside the padding (and the card's border); an empty title
        // adds only its 6 px gap, half of it above.
        assertEquals(24f, baseText.height / dp, 0.7f)
        val column = baseText.parent as ViewGroup
        val inner = column.height - column.paddingTop - column.paddingBottom
        val baseTop = (baseText.top - column.paddingTop) / dp
        assertEquals((inner - baseText.height) / 2f / dp, baseTop, 0.7f)
        assertEquals(baseTop + 3f, (emptyText.top - (emptyText.parent as ViewGroup).paddingTop) / dp, 0.7f)
        assertEquals(base.height, empty.height)
    }

    @Test
    fun aBlankDateTitleKeepsTheSameGapAsAnEmptyString() {
        // hui-date-card.ts renders the title whenever it is not undefined. Lit leaves a null title empty.
        val (_, empty) = date("""{"type":"date","title":""}""", 56)
        val (_, blank) = date("""{"type":"date","title":null}""", 56)
        assertEquals(empty.top, blank.top)
    }

    @Test
    fun aBlankDateZonePassesValidationButTheWordNullDoesNot() {
        fun error(zone: Any) = SmallCardConfigs.dateError(
            LovelaceParser.parseCard(JSONObject().put("type", "date").put("time_zone", zone)),
        )
        assertEquals(null, error(JSONObject.NULL))
        assertEquals("Invalid time zone: null", error("null"))
    }

    @Test
    fun aBlankDateZoneUsesTheProfileZoneAcrossMidnight() {
        val locale = dev.glassworks.engine.vitro.data.HaLocale
        try {
            locale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "en", timeZone = "server"), notify = false)
            locale.applyConfig(JSONObject().put("time_zone", "America/Chicago"))
            val (blank, _) = date("""{"type":"date","time_zone":null}""", 56)
            assertEquals("America/Chicago", blank.zone().id)
            val instant = java.util.Date.from(java.time.Instant.parse("2026-11-13T02:00:00Z"))
            assertEquals("Thursday, November 12", blank.textAt(instant))
        } finally {
            locale.reset()
        }
    }

    @Test
    fun aDateTooTallForItsCardStartsAtTheTopAndClips() {
        val (_, text) = date("""{"type": "date", "date_size": "large"}""", 96)
        val column = text.parent as ViewGroup
        // Two 48 px lines don't fit in what's inside the 16 px padding: the text shrinks to that room (overflow:
        // hidden) and starts at its top, instead of overflowing both ways.
        assertTrue("the text wraps", text.lineCount >= 2)
        assertEquals(column.paddingTop, text.top)
        assertEquals(column.height - column.paddingTop - column.paddingBottom, text.height)
    }

    private fun dateIn(json: String, widthDp: Int, heightDp: Int): Pair<DateCardView, List<GeckoWrapText>> {
        val card = show(DateCardView(ctx(), LovelaceParser.parseCard(JSONObject(json))), widthDp, heightDp)
        return card to all(card).filterIsInstance<GeckoWrapText>()
    }

    private fun alignments(text: TextView): List<Layout.Alignment> =
        (text.text as Spanned).let { t -> t.getSpans(0, t.length, AlignmentSpan.Standard::class.java).sortedBy { t.getSpanStart(it) }.map { it.alignment } }

    @Test
    fun aDateWordWiderThanItsCardIsCutByItsEllipsisNotBroken() {
        // Parity cases s-date-date_size-large and -medium (#1405) at 150 px: HA's `.date-text` is `white-space: pre-line;
        // overflow: hidden; text-overflow: ellipsis`, so "Thursday," and "November" (wider than the 116.67 px box at 40 px)
        // stay whole on their lines, each cut with its own "…" ("Thur…", "Nov…" on the device), and start at the box's
        // start; "12" fits, so it's centered. Android broke the words ("Thurs" / "day,").
        val (_, texts) = dateIn("""{"type": "date", "date_size": "large"}""", 150, 120)
        val date = texts.single()
        val shown = date.text.toString().split('\n')
        val words = date.wholeText.toString().split(' ')
        assertEquals(words.size, shown.size)
        for (line in shown.dropLast(1)) {
            assertTrue("$line is a word's start and an ellipsis", line.endsWith("…") && words.any { it.startsWith(line.dropLast(1)) })
            assertTrue("no letter is left of the cut word's first: $line", line.length > 1)
        }
        assertEquals(words.last(), shown.last())
        assertEquals(listOf(Layout.Alignment.ALIGN_NORMAL, Layout.Alignment.ALIGN_NORMAL, Layout.Alignment.ALIGN_CENTER), alignments(date))
        // What the user reads, whole, is the whole date.
        assertEquals(date.wholeText.toString(), date.contentDescription.toString())
    }

    @Test
    fun aCutDateLinesDotsStartWhereTheLettersEndNotKernedAgainstTheLastOne() {
        // Parity case w150/s-date-date_size-large (#1405), the last difference after the lines broke the same way: the
        // two strips' "…" sat 5 device px apart on both cut lines ("Thur…" 5.5 px, "Nov…" 5 px; the dumps' text boxes
        // for "Thur…": 162 device px wide in Vitro, 166.6 in GeckoView). Roboto kerns "r" and "v" against a following dot (here at
        // the date's 40 CSS px), Minikin shapes the kept letters and Android's "…" as one run, Gecko's marker is a run
        // of its own that starts at the last letter's advance. So the dots begin at the sum of the letters' advances.
        val (_, texts) = dateIn("""{"type": "date", "date_size": "large"}""", 150, 120)
        val date = texts.single()
        val layout = date.layout
        val cut = date.text.toString().split('\n').filter { it.endsWith("…") }
        assertEquals("both words are cut: ${date.text}", 2, cut.size)
        for (line in cut) {
            val i = date.text.toString().split('\n').indexOf(line)
            val kept = line.dropLast(1)
            val letters = date.paint.measureText(kept)
            val dots = date.paint.measureText("…")
            val kerned = date.paint.measureText(line)
            assertTrue("Roboto kerns ${kept.last()} against the dots at the date's size (parts ${letters + dots}, whole $kerned)", letters + dots - kerned >= 2f)
            // Layout and measureText round a run's advances a little differently (under 1 px), the kerning here is 2 or more.
            val at = layout.getPrimaryHorizontal(layout.getLineStart(i) + kept.length) - layout.getLineLeft(i)
            assertEquals("'$line' starts its dots at the letters' end (kerned: ${letters + dots - kerned} px early)", letters, at, 1f)
            // Where the dots end is the line's width (getLineWidth also counts the line's newline here).
            val end = layout.getPrimaryHorizontal(layout.getLineStart(i) + line.length) - layout.getLineLeft(i)
            assertEquals("'$line' ends with its parts, not its kerned whole ($kerned)", letters + dots, end, 2f)
            assertTrue("'$line' ends $end, at least 3 px past the kerned $kerned", end - kerned >= 3f)
            if (line == "Thur…") assertEquals("the web's box for the line: 111.05 CSS px at 1.5", 111.05f * 1.5f, end, 1f)
        }
    }

    @Test
    fun aDateThatFitsItsCardDrawsWholeAndCentered() {
        val (_, texts) = dateIn("""{"type": "date", "date_size": "large"}""", 900, 120)
        val date = texts.single()
        assertEquals(date.wholeText.map { it.code }, date.text.map { it.code })
        assertEquals(listOf(Layout.Alignment.ALIGN_CENTER), alignments(date))
    }

    @Test
    fun theDateColumnFlexesItsItemsOnTheirExactHeightsAndSnapsEachEdge() {
        // Parity case date-large-title (#1405) at 150 px: the card is 180 device px tall, its column 178 inside the
        // border, 130 inside the padding. The title (one 43.2 px line) and the date (three 72 px lines) and the 18 px gap
        // between them overflow it by 147.2 px, and both shrink by their share: 43.2 to 18.67 and 216 to 93.33. The
        // title spans 24 to 42.67 (43) and the date 60.67 to 154 (61 to 154), where an integer split (41, 71) put the date 1 px up.
        val (_, texts) = dateIn("""{"type": "date", "date_size": "large", "title": "Today"}""", 150, 120)
        val title = texts.first { it.wholeText.toString() == "Today" }
        val date = texts.first { it.wholeText.toString().contains("November") }
        val column = date.parent as ViewGroup
        assertEquals(3, date.lineCount)
        assertEquals((16 * dp).roundToInt(), column.paddingTop)
        assertEquals(24, title.top)
        assertEquals(43, title.bottom)
        assertEquals(61, date.top)
        assertEquals(154, date.bottom)
    }

    @Test
    fun aDateTitleTooLongForItsCardIsCutOnOneLine() {
        val (_, texts) = dateIn("""{"type": "date", "title": "Living Room Temperature Upstairs", "date_format": ["day-numeric"]}""", 100, 56)
        val title = texts.first { it.wholeText.toString().startsWith("Living") }
        assertEquals(1, title.lineCount)
        assertTrue(title.text.toString(), title.text.toString().let { it.endsWith("…") && it.length > 2 })
    }

    // ------------------------------------------------------------------ logbook (#1044)

    @Test
    fun logbookTitleLinksToTheLogbookFromYesterday() {
        val tz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            // 2026-11-12 10:08 UTC: yesterday starts 2026-11-11 00:00.
            assertEquals(
                "/logbook?start_date=2026-11-11T00%3A00%3A00.000Z&back=1&entity_id=light.a%2Cswitch.b",
                logbookPath(HaTarget(listOf("light.a", "switch.b")), 1_794_478_080_000L),
            )
            assertEquals("/logbook?start_date=2026-11-11T00%3A00%3A00.000Z&back=1", logbookPath(HaTarget(), 1_794_478_080_000L))
            assertEquals(
                "/logbook?start_date=2026-11-11T00%3A00%3A00.000Z&back=1&device_id=d&area_id=a%2Cb&floor_id=f&label_id=l",
                logbookPath(HaTarget(devices = listOf("d"), areas = listOf("a", "b"), floors = listOf("f"), labels = listOf("l")), 1_794_478_080_000L),
            )
        } finally {
            TimeZone.setDefault(tz)
        }
    }

    // ------------------------------------------------------------------ weather (#1010)

    private fun weather(widthDp: Int): WeatherCardView {
        put("weather.home", "sunny", "friendly_name" to "Home", "temperature" to 14.2, "temperature_unit" to "°C")
        forecast = (12..16).map { ForecastDay("2026-11-${it}T12:00:00+00:00", "cloudy", 14.0 + it % 3, 8.0, null, null) }
        return show(WeatherCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily"}"""))), widthDp)
    }

    @Test
    fun aNarrowWeatherCardsUnitIsA16pxSuperscript() {
        val narrow = weather(305)
        val unit = all(narrow).filterIsInstance<TextView>().first { it.text.toString() == "°C" }
        assertEquals(16f, unit.textSize / dp, 0.1f)
        val number = all(narrow).filterIsInstance<TextView>().first { it.text.startsWith("14.2") }
        // `.temp span { position: absolute; top: 1px }` from the number's end.
        assertEquals(number.right, unit.left)
        assertEquals(1f, unit.top / dp, 0.7f)
        val wide = weather(420)
        assertEquals(24f, all(wide).filterIsInstance<TextView>().first { it.text.toString() == "°C" }.textSize / dp, 0.1f)
    }

    @Test
    fun aNarrowWeatherCardsForecastScrollsInsteadOfSqueezing() {
        val card = weather(305)
        val scroll = all(card).filterIsInstance<HorizontalScrollView>().first()
        val row = scroll.getChildAt(0) as ViewGroup
        assertEquals(5, row.childCount)
        // Each `.forecast-item` keeps its 48 + 16 px; five of them and the 16 px either side overflow 305 px.
        (0 until row.childCount).forEach { assertEquals(64f, row.getChildAt(it).width / dp, 0.7f) }
        assertEquals(16f, row.getChildAt(0).left / dp, 0.7f)
        assertTrue("the strip spans the card, past the column's 16 px", kotlin.math.abs(card.width - scroll.width) <= 2 * dp)
        assertTrue("the fifth day runs past the card", row.getChildAt(4).right > scroll.width)
        // Wide enough, they spread out (`space-around`).
        val wide = weather(420)
        val wideRow = (all(wide).filterIsInstance<HorizontalScrollView>().first()).getChildAt(0) as ViewGroup
        assertFalse(wideRow.getChildAt(4).right > wide.width)
        assertTrue(wideRow.getChildAt(0).left / dp > 16f)
    }

    // ------------------------------------------------------------------ #1636's claims, from the device run

    @Test
    fun aWeatherCardWithoutForecastTypeDrawsNoForecastBox() {
        // hui-weather-forecast-card without `forecast_type`: getForecast asks for nothing and there's no legacy
        // attribute, so there's no `.forecast` at all and the current conditions sit alone in the middle of the card.
        put("weather.home", "sunny", "friendly_name" to "Home", "temperature" to 14.2, "temperature_unit" to "°C")
        forecast = (12..16).map { ForecastDay("2026-11-${it}T12:00:00+00:00", "cloudy", 14.0 + it % 3, 8.0, null, null) }
        val card = show(WeatherCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home"}"""))), 324, 200)
        assertTrue(all(card).filterIsInstance<HorizontalScrollView>().none { it.isShown })
    }

    @Test
    fun aLegacyForecastThatDropsToTwoEntriesGivesTheLineBackToTheHumidity() =
        checkLegacyForecast("2026.12.0", showsHighAndLow = true)

    @Test
    fun januaryGivesTheBlankLineBackToTheHumidityWhenALegacyForecastDropsToTwoEntries() =
        checkLegacyForecast("2027.1.0", showsHighAndLow = false)

    private fun checkLegacyForecast(version: String, showsHighAndLow: Boolean) {
        // getLegacyForecast takes a legacy `forecast` of more than 2 entries only: below that HA has no forecast, so the
        // line under the temperature is the humidity again, not the last forecast's high and low.
        fun day(n: Int) = mapOf("datetime" to java.time.Instant.ofEpochMilli(NOW + n * 86_400_000L).toString(), "condition" to "sunny",
            "temperature" to 15.0 + n, "templow" to 8.0)
        fun weather(days: Int) = put("weather.home", "sunny", "friendly_name" to "Home", "temperature" to 14.2,
            "temperature_unit" to "°C", "humidity" to 76, "forecast" to (0 until days).map(::day))
        weather(3)
        val card = show(WeatherCardView(ctx(version = version), LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home"}"""))), 324, 200)
        fun texts() = all(card).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
        assertEquals(texts().toString(), showsHighAndLow, texts().any { " / " in it })
        assertTrue(texts().toString(), "15°" in texts() && texts().none { "76" in it })
        weather(2)
        repeat(3) { idle() }
        assertTrue(texts().toString(), texts().none { " / " in it } && texts().any { "76" in it })
        // A later size class (applySize redraws the forecast it keeps) still has none.
        card.layoutParams = card.layoutParams.apply { width = (400 * dp).roundToInt() }
        repeat(3) { idle() }
        assertTrue(texts().toString(), texts().none { " / " in it } && texts().any { "76" in it })
    }

    @Test
    fun aClaimedOptionSetToNullIsNoOption() {
        // A YAML `key:` with nothing after it is JSON null, which the compat rule passes as absent: no card may read it
        // as the text "null" (AOSP's optString does).
        fun noNull(v: View) = all(v).none { (it as? TextView)?.text?.contains("null") == true || it.contentDescription?.contains("null") == true }
        fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
        put("sensor.t", "21.4", "friendly_name" to "Temp", "unit_of_measurement" to "°C", "device_class" to "temperature")
        assertEquals("21.4" to "°C", EntityCardView.valueAndUnit(JSONObject("""{"unit": null}"""), store.get("sensor.t")))
        assertEquals("", EntityCardView.valueAndUnit(JSONObject("""{"unit": null, "attribute": "friendly_name"}"""), store.get("sensor.t")).second)
        val gauge = show(dev.glassworks.engine.vitro.cards.GaugeCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "gauge", "entity": "sensor.t", "unit": null, "attribute": null}"""))))
        // The state's value on the dial (no "attribute null isn't numeric" warning), and no unit "null" after it.
        val dial = all(gauge).filter { it !is ViewGroup && !it.contentDescription.isNullOrBlank() }.map { it.contentDescription.toString() }
        assertTrue(dial.toString(), dial.any { it.startsWith("21.4") } && noNull(gauge))
        val picture = show(dev.glassworks.engine.vitro.cards.PictureCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "picture", "image": "/local/a.png", "image_entity": null, "alt_text": null}"""))))
        assertTrue(noNull(picture))
        put("sensor.boot", java.time.Instant.ofEpochMilli(NOW - 3_600_000L).toString(), "friendly_name" to "Boot", "device_class" to "timestamp")
        val tile = show(dev.glassworks.engine.vitro.cards.TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.boot", "time_format": null}"""))))
        assertTrue(texts(tile).toString(), noNull(tile) && texts(tile).none { "Invalid" in it })
        put("light.a", "on", "friendly_name" to "A")
        val lamps = entities("""{"type": "entities", "title": "Lamps", "icon": null, "entities": ["light.a"]}""")
        assertTrue(texts(lamps).toString(), "Lamps" in texts(lamps)) // no icon before it: not " Lamps"
        fun day(n: Int) = mapOf("datetime" to java.time.Instant.ofEpochMilli(NOW + n * 86_400_000L).toString(), "condition" to "sunny",
            "temperature" to 15.0 + n, "templow" to 8.0)
        put("weather.home", "sunny", "friendly_name" to "Home", "temperature" to 14.2, "temperature_unit" to "°C", "humidity" to 76,
            "forecast" to (0 until 3).map(::day))
        val weather = show(WeatherCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": null}"""))), 324, 200)
        // getForecast's `forecast_type === undefined`: a null type is defined, so HA shows no forecast at all (not even
        // the legacy attribute's), and the line under the temperature is the humidity.
        assertTrue(texts(weather).toString(), texts(weather).none { " / " in it } && texts(weather).any { "76" in it })
        // Android's org.json (not the JVM's) is the one that writes "null": a section's title and a condition's
        // `attribute` are checked here, under Robolectric.
        val nulled = LovelaceParser.parseView(0, JSONObject("""{"type": "sections", "sections": [{"type": "grid", "title": null, "cards": []}]}"""))
        assertEquals(null, nulled.sections.single().title)
        val cond = dev.glassworks.engine.vitro.model.VisibilityCondition.parse(JSONObject("""{"condition": "state", "entity": "light.a", "state": "on", "attribute": null}"""), by = dev.glassworks.engine.vitro.model.VisibilityCondition.By.PAGE)
        assertEquals(null, (cond as dev.glassworks.engine.vitro.model.VisibilityCondition.State).attribute)
        val num = dev.glassworks.engine.vitro.model.VisibilityCondition.parse(JSONObject("""{"condition": "numeric_state", "entity": "sensor.a", "above": 1, "attribute": null}"""), by = dev.glassworks.engine.vitro.model.VisibilityCondition.By.PAGE)
        assertEquals(null, (num as dev.glassworks.engine.vitro.model.VisibilityCondition.NumericState).attribute)
    }

    @Test
    fun aValueKeepsOneUnit() {
        // formatEntityStateToParts' value part never holds the unit: a non-numeric state on an entity with a unit is as
        // it is, the unit (the entity's or the config's) after it once.
        put("sensor.plug", "standby", "friendly_name" to "Plug", "unit_of_measurement" to "W")
        assertEquals("standby" to "W", EntityCardView.valueAndUnit(JSONObject(), store.get("sensor.plug")))
        assertEquals("standby" to "kW", EntityCardView.valueAndUnit(JSONObject("""{"unit": "kW"}"""), store.get("sensor.plug")))
        // A gauge's custom unit follows `valueFromParts(formatEntityStateToParts)` (hui-gauge-card.ts, 2026.10 to 2026.12): a
        // duration's parts are its written time alone.
        put("sensor.run", "1.5", "friendly_name" to "Run", "unit_of_measurement" to "h", "device_class" to "duration")
        val gauge = show(dev.glassworks.engine.vitro.cards.GaugeCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "gauge", "entity": "sensor.run", "unit": "hours"}"""))))
        val dial = all(gauge).filter { it !is ViewGroup && !it.contentDescription.isNullOrBlank() }.map { it.contentDescription.toString() }
        assertTrue(dial.toString(), dial.any { it.startsWith("1h 30m hours") })
    }

    @Test
    fun aStateConditionKeepsHasPrecedenceAndEmptyLists() {
        // checkStateCondition: `value = state ?? state_not`, `state` wins; `state: []` matches nothing, `state_not: []`
        // everything, and `state: []` with a `state_not` still reads the empty `state`.
        val on = EntityState("light.a", "on", emptyMap())
        val lookup: (String) -> EntityState? = { if (it == "light.a") on else null }
        fun holds(json: String) = dev.glassworks.engine.vitro.model.EntityFilterConfig.conditionsFor(org.json.JSONArray(json), "light.a").all { it.evaluate(lookup) }
        assertTrue(holds("""[{"condition": "state", "state": "on", "state_not": "on"}]"""))
        assertTrue(holds("""[{"condition": "state", "state_not": []}]"""))
        assertFalse(holds("""[{"condition": "state", "state": []}]"""))
        assertFalse(holds("""[{"condition": "state", "state": [], "state_not": "off"}]"""))
    }

    @Test
    fun anImageEntityPicturesEmptyTapDoesNothing() {
        // hui-picture-card's `{tap_action: {action: "more-info"}, ...config}`: `tap_action: {}` stays, with no action.
        put("person.alice", "home", "friendly_name" to "Alice", "entity_picture" to "/api/image/alice.png")
        fun tap(json: String): List<String> {
            moreInfo.clear()
            show(dev.glassworks.engine.vitro.cards.PictureCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))).performClick()
            idle()
            return moreInfo.toList()
        }
        assertEquals(emptyList<String>(), tap("""{"type": "picture", "image_entity": "person.alice", "tap_action": {}}"""))
        assertEquals(listOf("person.alice"), tap("""{"type": "picture", "image_entity": "person.alice"}"""))
    }

    @Test
    fun aStateOffHasNumericPathIsLeftAsItIs() {
        // computeStateToParts formats a number only on its numeric path (the entity's unit, a state class, a number
        // domain): a plain sensor's "01234" stays "01234", the config's unit after it.
        put("sensor.code", "01234", "friendly_name" to "Code")
        put("sensor.points", "1500", "friendly_name" to "Points")
        assertEquals("01234" to "pts", EntityCardView.valueAndUnit(JSONObject("""{"unit": "pts"}"""), store.get("sensor.code")))
        assertEquals("1500" to "pts", EntityCardView.valueAndUnit(JSONObject("""{"unit": "pts"}"""), store.get("sensor.points")))
        // ha-gauge's `valueText || formatNumber(value)`: an empty state (the number 0) still shows its number.
        put("sensor.empty", "", "friendly_name" to "Empty", "unit_of_measurement" to "kWh")
        val gauge = show(dev.glassworks.engine.vitro.cards.GaugeCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "gauge", "entity": "sensor.empty", "unit": "kWh"}"""))))
        val dial = all(gauge).filter { it !is ViewGroup && !it.contentDescription.isNullOrBlank() }.map { it.contentDescription.toString() }
        assertTrue(dial.toString(), dial.any { it.startsWith("0 kWh") })
        // A picture's null `image` is no image: an `image_entity` without a picture of its own shows none, not "null".
        put("sensor.cam", "on", "friendly_name" to "Cam")
        val picture = show(dev.glassworks.engine.vitro.cards.PictureCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "picture", "image": null, "image_entity": "sensor.cam"}"""))))
        val latest = dev.glassworks.engine.vitro.cards.PictureCardView::class.java.getDeclaredField("latestPicture").apply { isAccessible = true }
        assertEquals(null, latest.get(picture))
    }

    /**
     * #1658: a picture card's `image` entity shows HA's image proxy (image.ts `computeImageUrl`:
     * `/api/image_proxy/<id>?token=<access_token>&state=<state>`), the state making a new picture a new URL; with no
     * token yet, nothing.
     */
    @Test
    fun aPictureOfAnImageEntityGoesThroughHasImageProxy() {
        val latest = dev.glassworks.engine.vitro.cards.PictureCardView::class.java.getDeclaredField("latestPicture").apply { isAccessible = true }
        fun picture(): Any? = latest.get(show(dev.glassworks.engine.vitro.cards.PictureCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "picture", "image": "/local/fallback.png", "image_entity": "image.doorbell"}""")))))
        put("image.doorbell", "2026-12-08T10:00:00+00:00", "friendly_name" to "Doorbell", "access_token" to "tok1")
        assertEquals("/api/image_proxy/image.doorbell?token=tok1&state=2026-12-08T10:00:00+00:00", picture()?.toString()?.substringAfter(FakeHaServer.BASE))
        put("image.doorbell", "2026-12-08T10:05:00+00:00", "friendly_name" to "Doorbell", "access_token" to "tok1")
        assertEquals("a new picture, a new URL", "/api/image_proxy/image.doorbell?token=tok1&state=2026-12-08T10:05:00+00:00", picture()?.toString()?.substringAfter(FakeHaServer.BASE))
        put("image.doorbell", "2026-12-08T10:05:00+00:00", "friendly_name" to "Doorbell")
        assertEquals("no token yet: no picture, not the static one", null, picture())
    }

    @Test
    fun aNumericSensorDeviceClassIsOnHasNumericPath() {
        // compute_state_display.ts: a sensor of a numeric device class is formatted as a number without a unit or a
        // state class; an empty state class is unset (`Boolean(state_class)`).
        put("sensor.aqi", "1500", "friendly_name" to "AQI", "device_class" to "aqi")
        assertEquals("1,500" to "AQI", EntityCardView.valueAndUnit(JSONObject("""{"unit": "AQI"}"""), store.get("sensor.aqi")))
        put("sensor.count", "1500", "friendly_name" to "Count", "state_class" to "")
        assertEquals("1500" to "pts", EntityCardView.valueAndUnit(JSONObject("""{"unit": "pts"}"""), store.get("sensor.count")))
    }

    @Test
    fun aGaugesEmptyValueShowsItsNumber() {
        // ha-gauge's `valueText || formatNumber(value)`, and `Number("")` is 0: an empty attribute shows "0", an empty
        // state "0" with its unit.
        fun dial(json: String): List<String> {
            val g = show(dev.glassworks.engine.vitro.cards.GaugeCardView(ctx(), LovelaceParser.parseCard(JSONObject(json))))
            return all(g).filter { it !is ViewGroup && !it.contentDescription.isNullOrBlank() }.map { it.contentDescription.toString() }
        }
        put("sensor.level", "5", "friendly_name" to "Level", "level" to "")
        val level = dial("""{"type": "gauge", "entity": "sensor.level", "attribute": "level"}""")
        assertTrue(level.toString(), level.any { it.startsWith("0") })
        put("sensor.blank", "", "friendly_name" to "Blank", "unit_of_measurement" to "kWh")
        val blank = dial("""{"type": "gauge", "entity": "sensor.blank"}""")
        assertTrue(blank.toString(), blank.any { it.startsWith("0\u00A0kWh") })
    }

    @Test
    fun aLegacyForecastIsTypedAsHaGuessesIt() {
        // getLegacyForecast's guess from entries 1 and 2: under 8 h apart hourly (times), under 24 h twice_daily
        // (Day/Night), else daily (weekdays). A 3-hourly 21:00/00:00/03:00 isn't read as days.
        fun typed(vararg iso: String) = dev.glassworks.engine.vitro.cards.WeatherForecastHelpers.resolveLegacyForecast(
            mapOf("forecast" to iso.map { mapOf("datetime" to it, "condition" to "sunny", "temperature" to 15.0) }))?.type
        assertEquals(dev.glassworks.engine.vitro.cards.WeatherForecastHelpers.ForecastType.HOURLY, typed("2026-12-07T21:00:00+00:00", "2026-12-08T00:00:00+00:00", "2026-12-08T03:00:00+00:00"))
        assertEquals(dev.glassworks.engine.vitro.cards.WeatherForecastHelpers.ForecastType.TWICE_DAILY, typed("2026-12-08T06:00:00+00:00", "2026-12-08T18:00:00+00:00", "2026-12-09T06:00:00+00:00"))
        assertEquals(dev.glassworks.engine.vitro.cards.WeatherForecastHelpers.ForecastType.DAILY, typed("2026-12-08T12:00:00+00:00", "2026-12-09T12:00:00+00:00", "2026-12-10T12:00:00+00:00"))
    }

    @Test
    fun aBlankStateOnHasNumericPathIsZero() {
        // computeStateToParts' formatNumber(""), `Number("")` being 0: "0 W", not a bare unit.
        put("sensor.watts", "", "friendly_name" to "Watts", "unit_of_measurement" to "W")
        assertEquals("0" to "W", EntityCardView.valueAndUnit(JSONObject(), store.get("sensor.watts")))
    }

    @Test
    fun aNullInAFilterConditionIsNoValue() {
        // On the page alone, as in an entity-filter: core turns such a condition down (ConditionsLikeHaTest).
        // checkConditionsMet's default and addEntityToCondition's `?? "state"`: a null `condition` is a state one, a
        // null `entity` takes the row's (`entity || entityId`), a null `entity_id` gives way to `entity`.
        val on = EntityState("light.a", "on", emptyMap())
        val lookup: (String) -> EntityState? = { if (it == "light.a") on else null }
        val filters = org.json.JSONArray("""[{"condition": null, "state": "on"}, {"entity": null, "state": "on"}]""")
        val aimed = dev.glassworks.engine.vitro.model.EntityFilterConfig.conditionsFor(filters, "light.a")
        assertTrue(aimed.toString(), aimed.size == 2 && aimed.all { it.evaluate(lookup) })
        val core = dev.glassworks.engine.vitro.model.VisibilityCondition.parse(JSONObject("""{"condition": "state", "entity_id": null, "entity": "light.a", "state": "on"}"""), by = dev.glassworks.engine.vitro.model.VisibilityCondition.By.PAGE)
        assertTrue(core.toString(), core.evaluate(lookup))
        val time = dev.glassworks.engine.vitro.model.VisibilityCondition.parse(JSONObject("""{"condition": "time", "after": null, "before": null}"""))
        assertTrue(time.toString(), time is dev.glassworks.engine.vitro.model.VisibilityCondition.Time)
        // A markdown card's null `card_size` adds nothing to its masonry column (HA's `columnSizes[i] += null`).
        assertEquals(0.0, dev.glassworks.engine.vitro.model.HaCardSize.of(LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "a
b
c
d", "card_size": null}"""))), 0.0)
    }

    @Test
    fun anEntityCardsUnitFollowsComputeEntityUnitDisplay() {
        // hui-entity-card: the value is formatEntityStateToParts' ("On", not "on"), the config's unit after it; a
        // duration keeps no unit (computeEntityUnitDisplay).
        put("switch.k", "on", "friendly_name" to "Kettle")
        assertEquals("On" to "kWh", EntityCardView.valueAndUnit(JSONObject("""{"unit": "kWh"}"""), store.get("switch.k")))
        put("sensor.run", "1.5", "friendly_name" to "Run", "unit_of_measurement" to "h", "device_class" to "duration")
        assertEquals("", EntityCardView.valueAndUnit(JSONObject("""{"unit": "hours"}"""), store.get("sensor.run")).second)
        // `attribute: ""` is falsy, so the duration rule comes before the config's unit; a real attribute keeps it.
        assertEquals("", EntityCardView.valueAndUnit(JSONObject("""{"attribute": "", "unit": "hours"}"""), store.get("sensor.run")).second)
        assertEquals("hours", EntityCardView.valueAndUnit(JSONObject("""{"attribute": "friendly_name", "unit": "hours"}"""), store.get("sensor.run")).second)
    }

    @Test
    fun anEntitiesHeaderIconKeepsTheTitlesEllipsisAfterIt() {
        // `.card-header .name` holds the icon and ` Lamps` in one ellipsis line box: where no letter fits, GeckoView
        // keeps the icon and shows the "…" after it, never a bare clip of "La".
        put("light.a", "on", "friendly_name" to "A")
        put("light.b", "on", "friendly_name" to "B")
        val card = show(EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "entities", "title": "Lamps", "icon": "mdi:lamp", "show_header_toggle": true, "entities": ["light.a", "light.b"]}""",
        ))), 150)
        val title = all(card).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().first { it.text.toString().endsWith("Lamps") }
        val shown = (title.transformationMethod?.getTransformation(title.text, title) ?: title.text).toString()
        assertTrue("'$shown'", shown.endsWith("…") && shown.none { it.isLetter() })
    }

    @Test
    fun entityHeaderAlignsTheInlineIconToTheFortyPixelLine() {
        // GeckoView at 1.5x: the Back Door ink starts at y=30, four pixels inside the icon box.
        put("binary_sensor.door", "on", "friendly_name" to "Back Door", "device_class" to "door")
        for (width in listOf(150, 324, 498, 672)) {
            val config = LovelaceParser.parseCard(JSONObject("""{"type":"entity","entity":"binary_sensor.door"}"""))
            val card = show(EntityCardView(ctx(), config), width, 120)
            val icon = all(card).filterIsInstance<MdiIconView>().single()
            val bounds = android.graphics.Rect()
            icon.getDrawingRect(bounds)
            card.offsetDescendantRectToMyCoords(icon, bounds)
            assertEquals("w$width", 26, bounds.top)
            assertEquals("w$width", 36, bounds.height())
            assertEquals("w$width", card.width - 25, bounds.right)
        }
    }

    @Test
    fun anEntityCardsUnitStaysBesideACutValue() {
        // `.info > * { overflow: hidden }` in a flex row: "Unknown" and "°C" both shrink, so the unit still shows.
        put("sensor.living_t", "21.5", "friendly_name" to "Living Room", "unit_of_measurement" to "°C", "device_class" to "temperature")
        val card = show(EntityCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entity", "entity": "sensor.living_t", "attribute": ""}"""))), 150)
        val unit = all(card).filterIsInstance<TextView>().single { it.text.toString() == "°C" }
        assertTrue("${unit.width}", unit.isShown && unit.width > 0)
    }

    @Test
    fun anEntityRowsTimeFormatFormatsItsTimestamp() {
        // hui-sensor-entity-row: `.format=${this._config.time_format ?? …}`, and the secondary line's state-display.
        val boot = NOW - 2 * 86_400_000L
        put("sensor.last_boot", java.time.Instant.ofEpochMilli(boot).toString(), "device_class" to "timestamp", "friendly_name" to "Last boot")
        val card = entities("""{"type": "entities", "entities": [{"entity": "sensor.last_boot", "time_format": "date"}]}""")
        val texts = all(card).flatMap { v -> listOfNotNull((v as? TextView)?.text?.toString(), (v as? EntityRowView)?.stateText?.toString()) }
        assertTrue(texts.toString(), texts.none { "ago" in it })
        assertTrue(texts.toString(), texts.any { "2026" in it })
    }

    private companion object {
        const val NOW = 1_794_500_000_000L
    }
}
