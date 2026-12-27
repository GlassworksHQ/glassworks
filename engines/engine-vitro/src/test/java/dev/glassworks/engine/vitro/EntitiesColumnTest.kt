/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowLayout
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.FractionalColumn
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.MediaPlayerRow
import dev.glassworks.engine.vitro.cards.SpecialRows
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The entities card's rows stacked as GeckoView stacks them (vitro-device-parity.md, "The entities card's rows at their
 * unrounded heights", 2026-12-02): every number is the device run's (46863748797, the canvas at 1.5), each row's top
 * in px under the card's column, which starts under the card's 1 px border.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EntitiesColumnTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private val config = JSONObject()

    @After fun forget() = HaDisplay.reset()

    private fun ctx(fontFamily: String? = null) = VitroCardContext(
        context = fontFamily?.let { dev.glassworks.engine.vitro.ui.VitroFontContext(activity, it) } ?: activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        now = { NOW }, haConfig = { config },
    )

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf(*attrs), lastChanged = (NOW - 5 * 60_000) / 1000.0))

    private fun card(json: String, fontFamily: String? = null) = EntitiesCardView(ctx(fontFamily), LovelaceParser.parseCard(JSONObject(json)))

    /** Where [t]'s baseline is drawn, px under the card's column. */
    private fun baselineIn(col: View, t: TextView): Int {
        var y = t.top + t.baseline
        var p = t.parent as View
        while (p !== col) { y += p.top; p = p.parent as View }
        return y
    }

    /** Where the one-view row's text [label] has its baseline drawn, px under the card's column. */
    private fun flatBaselineIn(col: View, c: View, label: String): Int {
        val row = all(c).filterIsInstance<EntityRowView>().first { r -> r.drawnTexts().any { it.text.toString() == label } }
        val d = row.drawnTexts().first { it.text.toString() == label }
        var y = row.top + d.top + d.layout.getLineBaseline(0)
        var p = row.parent as View
        while (p !== col) { y += p.top; p = p.parent as View }
        return y
    }

    @Config(sdk = [29, 34])
    @Test fun onlyTheFallbackNameUsesTheSpareRowHeight() {
        put("script.goodnight", "off", "friendly_name" to "Daily")
        val c = card("""{"type":"entities","entities":["script.goodnight"]}""")
        val row = all(c).filterIsInstance<EntityRowLayout>().single()
        val name = requireNotNull(row.name)
        layout(c, 324)
        val natural = name.height
        assertTrue(natural < row.height)
        row.bindName(name, "يومي")
        layout(c, 324)
        assertEquals(row.height, name.height)
        row.bindName(name, "Daily")
        layout(c, 324)
        assertEquals(natural, name.height)
    }

    @Config(sdk = [29, 34])
    @Test fun anArabicScriptNameKeepsTheDotsBelowItsBaseline() {
        fun script(label: String, width: Int): View {
            put("script.goodnight", "off", "friendly_name" to label, "mode" to "single", "current" to 0)
            return card("""{"type":"entities","entities":["script.goodnight"]}""").also { layout(it, width) }
        }
        fun name(c: View) = all(c).filterIsInstance<EntityRowLayout>().single().name!!
        val missing = listOf(150, 324, 498, 672).associateWith { width ->
            val latin = script("Daily", width)
            val arabic = script("يومي", width)
            val text = name(arabic)
            assertEquals(stack(latin), stack(arabic))
            assertEquals(baselineIn(column(latin), name(latin)), baselineIn(column(arabic), text))

            fun descent(height: Int, baseline: Int, draw: (Canvas) -> Unit): Int {
                val bitmap = Bitmap.createBitmap(text.width, height, Bitmap.Config.ARGB_8888)
                draw(Canvas(bitmap))
                val last = (height - 1 downTo 0).first { y ->
                    (0 until text.width).any { x -> bitmap.getPixel(x, y) ushr 24 > 32 }
                }
                return last - baseline
            }
            // Draw the same shaped line with room below the primary font box, then through the real view.
            val full = descent(arabic.height, text.layout.getLineBaseline(0)) { text.layout.draw(it) }
            val shown = descent(text.height, text.baseline) { text.draw(it) }
            full - shown
        }
        assertTrue("clipped descender pixels by width: $missing", missing.values.all { it == 0 })
    }

    private fun liveRows(first: String): FractionalColumn {
        put("sensor.below", "OK")
        val c = card("""{"type":"entities","entities":[$first,"sensor.below"]}""")
        val box = android.widget.FrameLayout(activity)
        box.addView(c, (150 * activity.resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        activity.setContentView(box)
        ShadowLooper.idleMainLooper()
        return column(c)
    }

    @Test @Config(qualifiers = "384dpi")
    fun wrappedStateShrinksAndKeepsUpdatesOfTheSameHeightLocal() {
        put("sensor.alarm", "Armed Armed Armed")
        val col = liveRows("""{"entity":"sensor.alarm","secondary_info":"last-changed"}""")
        val value = requireNotNull((col.getChildAt(0) as EntityRowLayout).value)
        val below = col.getChildAt(1)
        val top = below.top
        assertEquals(3, value.lineCount)
        put("sensor.alarm", "Disarmed")
        ShadowLooper.idleMainLooper()
        assertEquals(1, value.lineCount)
        assertEquals(54, top - below.top)
        var layouts = 0
        col.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layouts++ }
        put("sensor.alarm", "Armed")
        ShadowLooper.idleMainLooper()
        assertEquals("Armed", value.text.toString())
        assertEquals(0, layouts)
        put("sensor.alarm", "Armed Armed Armed")
        ShadowLooper.idleMainLooper()
        assertEquals(top, below.top)
        assertTrue(layouts > 0)
    }

    /** A prepared card can receive states between its trial measure and its first layout. */
    private fun changeBeforeFirstLayout(row: String, change: () -> Unit) {
        put("sensor.below", "OK")
        val json = """{"type":"entities","entities":[$row,$row,$row,"sensor.below"]}"""
        val c = card(json)
        val w = View.MeasureSpec.makeMeasureSpec((150 * activity.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        c.measure(w, h)
        val col = column(c)
        assertTrue((0..2).any { col.getChildAt(it).layoutParams.height > 0 })
        val before = c.measuredHeight
        change()
        ShadowLooper.idleMainLooper()
        assertTrue(!col.isLaidOut)
        c.measure(w, h)
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        val fresh = card(json)
        layout(fresh, 150)
        assertTrue(before != fresh.height)
        assertEquals(stack(fresh), stack(c))
        assertEquals(fresh.height, c.height)
    }

    @Test @Config(qualifiers = "384dpi")
    fun stateGrowsBeforeFirstLayout() {
        put("sensor.alarm", "Disarmed")
        changeBeforeFirstLayout("""{"entity":"sensor.alarm","secondary_info":"last-changed"}""") {
            put("sensor.alarm", "Armed Armed Armed")
        }
    }

    @Test @Config(qualifiers = "384dpi")
    fun stateShrinksBeforeFirstLayout() {
        put("sensor.alarm", "Armed Armed Armed")
        changeBeforeFirstLayout("""{"entity":"sensor.alarm","secondary_info":"last-changed"}""") {
            put("sensor.alarm", "Disarmed")
        }
    }

    @Test @Config(qualifiers = "384dpi")
    fun flatStateShrinksBeforeFirstLayout() {
        put("sensor.alarm", "Armed Armed Armed")
        changeBeforeFirstLayout(""""sensor.alarm"""") { put("sensor.alarm", "Disarmed") }
    }

    @Test @Config(qualifiers = "384dpi")
    fun boxTurnsIntoSliderBeforeFirstLayout() {
        put("number.speed", "5", "mode" to "box")
        changeBeforeFirstLayout(""""number.speed"""") { put("number.speed", "5", "mode" to "slider") }
    }

    @Test fun climateEndShrinksWhenTheCurrentReadingGoesAway() {
        put("climate.study", "heat", "temperature" to 22, "current_temperature" to 19)
        val col = liveRows(""""climate.study"""")
        val below = col.getChildAt(1)
        val top = below.top
        put("climate.study", "heat", "temperature" to 22)
        ShadowLooper.idleMainLooper()
        assertEquals(7, top - below.top)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun layout(v: View, widthCss: Int) {
        val dp = activity.resources.displayMetrics.density
        repeat(2) {
            v.measure(View.MeasureSpec.makeMeasureSpec((widthCss * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        }
    }

    private fun column(c: View) = all(c).filterIsInstance<FractionalColumn>().first()

    /** Each shown child of the card's column: its top and height, in px. */
    private fun stack(c: View): List<Pair<Int, Int>> {
        val col = column(c)
        return (0 until col.childCount).map { col.getChildAt(it) }.filter { it.visibility != View.GONE }.map { it.top to it.height }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-hdpi")
    fun conditionalRowsTrackWindowWidthWithoutAnEntityChange() {
        put("light.kitchen", "on")
        put("light.desk", "off")
        val c = card("""{"type":"entities","entities":[
            {"type":"conditional","conditions":[{"condition":"screen","media_query":"(min-width: 1024px)"}],
             "row":{"entity":"light.kitchen"}},
            "light.desk"]}""")
        fun resize(qualifiers: String) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            c.dispatchConfigurationChanged(activity.resources.configuration)
            layout(c, 324)
        }
        layout(c, 324)
        val landscape = stack(c)
        assertEquals(2, landscape.size)
        resize("w800dp-h1280dp-port-hdpi")
        assertEquals("the remaining row also loses its leading gap", listOf(landscape.first()), stack(c))
        resize("w1280dp-h800dp-land-hdpi")
        assertEquals("a hidden conditional must still receive the resize", landscape, stack(c))
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-hdpi")
    fun aDetachedRowRechecksANestedScreenConditionWhenItReturns() {
        put("light.kitchen", "on")
        val c = card("""{"type":"entities","entities":[
            {"type":"conditional","conditions":[{"condition":"not","conditions":[
                {"condition":"screen","media_query":"(max-width: 1023px)"}]}],
             "row":{"entity":"light.kitchen"}}]}""")
        activity.setContentView(c)
        layout(c, 324)
        assertTrue(stack(c).isEmpty())
        activity.setContentView(View(activity))
        RuntimeEnvironment.setQualifiers("w1280dp-h800dp-land-hdpi")
        activity.setContentView(c)
        layout(c, 324)
        assertEquals(1, stack(c).size)
    }

    /** Untitled #states has 16 px above and below, with 8 px between adjacent rows. */
    private fun checkRows(c: View, width: Int, vararg css: Float) {
        val dp = activity.resources.displayMetrics.density
        layout(c, width)
        val col = column(c)
        val exact = (32f + css.sum() + (css.size - 1) * 8f) * dp
        assertEquals(exact, col.exactHeight, 0.001f)
        var y = 16f
        assertEquals(css.map { h ->
            val top = Math.round(y * dp)
            y += h
            val bottom = Math.round(y * dp)
            y += 8f
            top to bottom - top
        }, stack(c))
    }

    @Test @Config(qualifiers = "384dpi")
    fun textAndSelectFieldsKeepTheirHeightThroughTheLastRow() {
        put("input_text.note", "Milk")
        put("text.name", "Hall")
        put("input_select.mode", "Auto", "options" to listOf("Auto"))
        checkRows(card("""{"type":"entities","entities":["input_text.note","text.name","input_select.mode"]}"""), 324, 64f, 64f, 56f)
    }

    @Test @Config(qualifiers = "384dpi")
    fun onlyTheDateAddsPaddingBelowTheField() {
        put("date.day", "2026-05-14")
        put("time.alarm", "09:30:00")
        put("input_datetime.both", "2026-05-14 09:30:00", "has_date" to true, "has_time" to true)
        checkRows(card("""{"type":"entities","entities":["date.day","time.alarm","input_datetime.both"]}"""), 324, 64f, 56f, 64f)
    }

    @Test @Config(qualifiers = "384dpi")
    fun onlyBoxedNumbersTakeTheFieldHeight() {
        put("number.speed", "5", "mode" to "box")
        put("input_number.level", "5", "mode" to "slider")
        checkRows(card("""{"type":"entities","entities":["number.speed","input_number.level"]}"""), 324, 64f, 40f)
    }

    @Test @Config(qualifiers = "384dpi")
    fun changingFromABoxToASliderReleasesTheRoundedRowHeight() {
        put("number.speed", "5", "mode" to "box")
        val c = card("""{"type":"entities","entities":["number.speed"]}""")
        activity.setContentView(c)
        layout(c, 324)
        put("number.speed", "5", "mode" to "slider")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        checkRows(c, 324, 40f)
    }

    @Test @Config(qualifiers = "384dpi")
    fun coverButtonsTakeOneButtonHeight() {
        put("cover.blind", "open", "supported_features" to 11)
        checkRows(card("""{"type":"entities","entities":["cover.blind","cover.blind"]}"""), 324, 48f, 48f)
    }

    @Test @Config(qualifiers = "213dpi")
    fun bothKindsOfRowKeepTheBadgeMinimum() {
        put("sensor.a", "5")
        put("script.b", "off")
        val c = card("""{"type":"entities","entities":["sensor.a","script.b","sensor.a","script.b"]}""")
        checkRows(c, 324, 40f, 40f, 40f, 40f)
    }

    @Test @Config(qualifiers = "213dpi")
    fun powerVolumeAndWrappedPlaybackEachTakeOneButtonHeight() {
        put("media_player.radio", "playing", "supported_features" to (256 or 8 or 4 or 1 or 32))
        val c = card("""{"type":"entities","entities":["media_player.radio"]}""")
        checkRows(c, 324, 96f)
        checkRows(c, 150, 144f)
        checkRows(c, 324, 96f)
    }

    @Test @Config(qualifiers = "213dpi")
    fun hiddenVolumeLeavesOnlyThePowerButton() {
        put("media_player.radio", "off", "supported_features" to (128 or 4))
        checkRows(card("""{"type":"entities","entities":["media_player.radio"]}"""), 324, 48f)
    }

    @Test @Config(qualifiers = "213dpi")
    fun aSliderWithoutButtonsAddsOnlyTheTrackAndItsMargins() {
        put("media_player.radio", "playing", "supported_features" to 4, "volume_level" to 0.5)
        checkRows(card("""{"type":"entities","entities":["media_player.radio"]}"""), 324, 44.8f + 6f)
    }

    /** GeckoView at 1x. A 1 px border and 16 px of .card-content padding on each side leave the row 34 px less. */
    @Test @Config(qualifiers = "mdpi")
    fun mediaRowUsesTheHostWidthAndWrapsBeforeRoundingTheSpaceBetweenButtons() {
        put("media_player.radio", "playing", "supported_features" to (16384 or 256 or 128 or 32 or 16 or 8 or 4 or 1), "volume_level" to 0.4)
        val c = card("""{"type":"entities","entities":["media_player.radio"]}""")
        val line = all(c).filterIsInstance<MediaPlayerRow.VolumeLine>().single()
        fun check(width: Int, previous: Boolean, slider: Boolean, wraps: Boolean) {
            layout(c, width)
            assertEquals(width - 34, line.width - line.paddingLeft - line.paddingRight)
            assertEquals(previous, line.controls.shown.any { it.service == "media_previous_track" })
            assertEquals(slider, line.slider.visibility == View.VISIBLE)
            assertEquals("at $width CSS px", if (wraps) 48 else 0, line.controls.top)
        }
        check(334, previous = true, slider = true, wraps = false)
        for (w in listOf(333, 320, 310, 278)) check(w, previous = false, slider = true, wraps = false)
        for (w in listOf(277, 259)) check(w, previous = false, slider = true, wraps = true)
        for (w in listOf(258, 230)) check(w, previous = false, slider = false, wraps = false)
    }

    @Test fun beforeDecemberPlaybackStaysOnTheVolumeLine() {
        put("media_player.radio", "playing", "supported_features" to (256 or 8 or 4 or 1 or 32))
        for (version in listOf("2026.10.5", "2026.11.3")) {
            config.put("version", version)
            checkRows(card("""{"type":"entities","entities":["media_player.radio"]}"""), 150, 96f)
        }
    }

    @Test fun aDividersOneAndAHalfPxPutTheRowsUnderItHalfAPxLowerAsGeckoSnapsThem() {
        // `entities`: the 64.8 px header (97.2 device px), three 40 px rows 8 px apart, the 1 px divider, two more rows.
        // Gecko's rows start 97.2, 169.2, 241.2, the divider 313.2 to 314.7 (drawn over 313 to 315), the last two rows
        // 326.7 and 398.7: the web side's texts 17 px into them, at 344.7 and 416.7 under the border (+1).
        put("sensor.fridge_temperature", "3.4", "unit_of_measurement" to "°C", "friendly_name" to "Fridge Temperature")
        put("sensor.fridge_power", "49", "unit_of_measurement" to "W", "friendly_name" to "Fridge Power")
        put("binary_sensor.fridge_door", "off", "device_class" to "door", "friendly_name" to "Fridge Door")
        put("input_boolean.vacation_mode", "off", "friendly_name" to "Vacation mode")
        put("light.bedroom_accent", "off", "friendly_name" to "Bedroom Accent")
        val c = card("""{"type": "entities", "title": "Kitchen", "entities": ["sensor.fridge_temperature", "sensor.fridge_power",
            "binary_sensor.fridge_door", {"type": "divider"}, "input_boolean.vacation_mode", {"entity": "light.bedroom_accent", "name": "Accent"}]}""")
        layout(c, 324)
        val rows = stack(c)
        assertEquals(listOf(0, 97, 169, 241, 313, 327, 399), rows.map { it.first })
        assertEquals("the divider over the 2 px its edges snap to", 2, rows[4].second)
        // The card ends where Gecko's 484.7 px does, snapped: the column's rows end at 458.7 (459) and its 16 px of padding
        // follow, 483 px between the card's two 1 px borders.
        assertEquals(483, column(c).height)
    }

    /** The card of [aDividersOneAndAHalfPxPutTheRowsUnderItHalfAPxLowerAsGeckoSnapsThem], with [extra] JSON fields. */
    private fun kitchen(extra: String = ""): View {
        put("sensor.fridge_temperature", "3.4", "unit_of_measurement" to "°C", "friendly_name" to "Fridge Temperature")
        put("sensor.fridge_power", "49", "unit_of_measurement" to "W", "friendly_name" to "Fridge Power")
        put("binary_sensor.fridge_door", "off", "device_class" to "door", "friendly_name" to "Fridge Door")
        put("input_boolean.vacation_mode", "off", "friendly_name" to "Vacation mode")
        put("light.bedroom_accent", "off", "friendly_name" to "Bedroom Accent")
        return card("""{"type": "entities", "title": "Kitchen", "entities": ["sensor.fridge_temperature", "sensor.fridge_power",
            "binary_sensor.fridge_door", {"type": "divider"}, "input_boolean.vacation_mode", {"entity": "light.bedroom_accent", "name": "Accent"}]$extra}""")
    }

    @Test fun theCardReportsItsExactHeightSoWhatsUnderItKeepsTheFraction() {
        // #3305: that card is 484.7 px in GeckoView, its column's 482.7 between two 1 px borders. Reporting none, it gave
        // the grid its whole 485, and every card under it lost the fraction (#3298's device run, a tile's glyph a px off).
        val c = kitchen()
        layout(c, 324)
        assertEquals(484.7f, (c as? ExactHeight)?.exactHeightPx ?: Float.NaN, 1e-3f)
        // In a grid, the block under it starts at 484.7: drawn at 485, with the -0.3 it rounds from.
        val under = View(activity)
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(kitchen())
            addView(under)
        }
        layout(grid, 324)
        assertEquals(485, under.top)
        assertEquals(-0.3f, ExactOrigin.ofY(under), 1e-3f)
    }

    @Test fun aCardStretchedToItsRowReportsItsOwnExactHeight() {
        // Beside a taller card in a grid's row, the card is stretched to the row; it still reports its own 484.7, the
        // height the grid stretches it from. Reporting the row's put the next pass's rows on it, and the grid measured
        // the card again to stretch it back (the sections view's measure guardrail).
        val c = kitchen()
        val tall = object : View(activity) {
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(View.MeasureSpec.getSize(w),
                if (View.MeasureSpec.getMode(h) == View.MeasureSpec.EXACTLY) View.MeasureSpec.getSize(h) else 700)
        }
        val grid = HaGridLayout(activity, 2, 0, 0, true).apply {
            addView(c, HaGridLayout.LayoutParams(1))
            addView(tall, HaGridLayout.LayoutParams(1))
        }
        layout(grid, 648)
        assertEquals(700, c.height)
        assertEquals(484.7f, (c as ExactHeight).exactHeightPx, 1e-3f)
    }

    @Test fun aCardWithAHeaderOrFooterReportsNoExactHeight() {
        // A graph or a buttons row around the column: their heights aren't modelled, so the card reports none, as before.
        val c = kitchen(""", "footer": {"type": "buttons", "entities": ["light.bedroom_accent"]}""")
        layout(c, 324)
        assertTrue((c as? ExactHeight)?.exactHeightPx?.isNaN() ?: true)
    }

    @Test fun twoLineRowsAre44Point8CssPxSoTheSeventhStartsWhereGeckoPutsIt() {
        // `entities-secondary-info`: no header, so the 16 px padding (24 device px), then rows of a name and its
        // secondary line 79.2 device px apart (67.2 and the 12 px gap); Gecko's names at 28.8, 108, ... 504 under the border.
        val ids = (1..7).map { "switch.plug_$it" }
        ids.forEachIndexed { i, id -> put(id, "off", "friendly_name" to "Plug ${i + 1}") }
        val c = card("""{"type": "entities", "entities": [${ids.joinToString(",") { """{"entity": "$it", "secondary_info": "entity-id"}""" }}]}""")
        layout(c, 324)
        val rows = stack(c)
        assertEquals((0 until 7).map { Math.round(24 + it * 79.2f) }, rows.map { it.first })
        assertEquals(listOf(24, 103, 182, 262, 341, 420, 499), rows.map { it.first })
    }

    @Test fun iconRowsAreTheIconsLineBoxAndItsPaddingAsGeckoStacksThem() {
        // `entities-special-rows`: the button, call-service, text and weblink rows are 60.25 device px each (their
        // `ha-icon`'s 36.25 px line box and 8 px padding), the conditional entity row 60 and the buttons row 72. The web
        // side's texts are 17.125 px into the first four: 115.32, 187.57, 259.83 and 332.07 under the border.
        put("light.hall_lamp", "on", "friendly_name" to "Hall Lamp")
        put("light.porch_lamp", "off", "friendly_name" to "Porch Lamp")
        val c = card("""{"type": "entities", "title": "Rows", "entities": [{"type": "button", "entity": "light.hall_lamp"},
            {"type": "call-service", "name": "Bed time", "icon": "mdi:bed", "action": "script.bed_time", "action_name": "Go"},
            {"type": "text", "name": "Guest Wi-Fi", "text": "Garden", "icon": "mdi:wifi"},
            {"type": "weblink", "name": "Help", "url": "/config/integrations"},
            {"type": "conditional", "conditions": [{"condition": "state", "entity": "light.hall_lamp", "state": "on"}], "row": {"entity": "light.porch_lamp"}}]}""")
        layout(c, 324)
        val rows = stack(c)
        // 97.2, then 60.25 + 12 a row: 169.45, 241.7, 313.95, and the conditional row at 386.2.
        assertEquals(listOf(0, 97, 169, 242, 314, 386), rows.map { it.first })
        // Each row's text on the card's 33.6 px line, centered at the row's unrounded top, its baseline at the nearest px:
        // round(top + 13.325 + 23.8). Centering in the rounded row put the second row's a px high (ink 191 against 192).
        val col = column(c)
        fun baseline(label: String): Int {
            val t = all(c).filterIsInstance<TextView>().first { it.text.toString() == label }
            var y = t.top + t.baseline
            var p = t.parent as View
            while (p !== col) { y += p.top; p = p.parent as View }
            return y
        }
        assertEquals(listOf(134, 207, 279, 351), listOf("Hall Lamp", "Bed time", "Guest Wi-Fi", "Help").map(::baseline))
    }

    @Test fun aColumnEmptiedWithRemoveAllViewsKeepsNothingForTheChildrenItHad() {
        // removeAllViews (the logbook's render) never calls removeView: what the column kept for a child, its given
        // height and the height it set, went only there, and each emptying left the children behind in its maps.
        val col = FractionalColumn(activity)
        class Exact(h: Float) : View(activity), dev.glassworks.engine.vitro.cards.FractionalHeight {
            private val px = h
            override fun fractionalHeight() = px
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(View.MeasureSpec.getSize(w), Math.round(px))
        }
        repeat(10) { round ->
            col.removeAllViews()
            repeat(3) {
                col.addView(Exact(10.5f + round), android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val plain = View(activity)
                col.addView(plain, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 20))
                col.exactHeight(plain) { 20.4f }
            }
            col.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            col.layout(0, 0, col.measuredWidth, col.measuredHeight)
            assertTrue("round $round: ${col.tracked} entries for ${col.childCount} children", col.tracked <= col.childCount)
        }
        col.removeViewAt(0)
        col.removeViewInLayout(col.getChildAt(0))
        assertTrue("${col.tracked} entries for ${col.childCount} children", col.tracked <= col.childCount)
    }

    @Test fun anIconRowWorksOutItsIconsLineBoxOnceForItsFont() {
        // The column reads a row's exact height several times a pass (its two measures and its layout), and the line box
        // takes the font's "x" as a path: it is worked out once for the row's font, size and density, then kept.
        put("light.hall_lamp", "on", "friendly_name" to "Hall Lamp")
        val c = card("""{"type": "entities", "entities": [{"type": "button", "entity": "light.hall_lamp"},
            {"type": "text", "name": "Guest Wi-Fi", "text": "Garden", "icon": "mdi:wifi"},
            {"type": "weblink", "name": "Help", "url": "/config/integrations"}]}""")
        repeat(3) { layout(c, 324); layout(c, 150) }
        val rows = all(c).filterIsInstance<SpecialRows.IconRowLayout>()
        assertEquals(3, rows.size)
        assertEquals(listOf(1, 1, 1), rows.map { it.partsComputed })
    }

    @Test fun anUntitledCardsRowsArePlacedUnderTheColumnsTopPadding() {
        // Without a header the column has 16 px (24 device px) of padding above its first row: a row's exact top counts
        // from under it. Counting from the column's own top put the row's contents 24 px high (s-row-weblink-base).
        val c = card("""{"type": "entities", "entities": [{"type": "weblink", "name": "Help", "url": "/config/integrations"}]}""")
        layout(c, 324)
        val col = column(c)
        val row = col.getChildAt(0)
        assertEquals(24, row.top)
        val link = all(row).filterIsInstance<TextView>().first { it.text.toString() == "Help" }
        assertEquals("24 + 13.325 + 23.8, rounded", 61, row.top + link.top + link.baseline)
    }

    @Test fun aTextRowsTwoHalvesAreCutAtTheirExactShare() {
        // At 150 px the text row's two halves are 45.5 px each (the row's 175 less the icon's 84, halved), where
        // LinearLayout makes them 45 and 46: each is cut at 45.5, as Gecko cuts it.
        val c = card("""{"type": "entities", "entities": [{"type": "text", "name": "Guest Wi-Fi", "text": "Garden", "icon": "mdi:wifi"}]}""")
        layout(c, 150)
        val halves = all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>()
        assertEquals(listOf(45.5f, 45.5f), halves.map { it.exactBox })
    }

    @Test fun aTextCutInItsLastHalfPixelBeginsWhereItsBoxDoes() {
        // It fits the 46 px of its view and not its share, 45.5: it's cut, so it isn't at the end (#4482).
        val c = card("""{"type": "entities", "entities": [{"type": "text", "name": "Guest Wi-Fi", "text": "Garden", "icon": "mdi:wifi"}]}""")
        val t = all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().single { it.text.toString() == "Garden" }
        fun wide() = android.text.Layout.getDesiredWidth(t.text, t.paint)
        repeat(4) { t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, t.textSize * 45.75f / wide()) }
        assertEquals(45.75f, wide(), 0.15f)
        layout(c, 150)
        assertEquals(46 to 45.5f, t.width to t.exactBox)
        assertTrue("cut", t.layout.getEllipsisCount(0) > 0 || "\u2026" in t.layout.text)
        assertEquals(0f, t.layout.getLineLeft(0), 0.01f)
    }

    @Test fun aTextRowKeepsTheLetterThatFitsItsLastHalfPixel() {
        // Half the widths give a half px more than the view has: some letters fit only there (#3882).
        val c = card("""{"type": "entities", "entities": [{"type": "text", "name": "Washing machine door", "text": "Upstairs Guest Bedroom Reading Nook"}]}""")
        var wider = 0
        for (width in 150..360) {
            layout(c, width)
            for (t in all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>()) {
                val box = t.exactBox!!
                if (box > t.width) wider++
                val keep = dev.glassworks.engine.vitro.ui.NativeCut.keep(t.text, t.paint, box)
                val fits = if (keep == dev.glassworks.engine.vitro.ui.GeckoTextCut.WHOLE) t.text.toString() else t.text.take(keep).toString()
                val line = t.layout.text.toString()
                val shown = if (t.layout.getEllipsisCount(0) > 0) line.take(t.layout.getEllipsisStart(0)) else line
                assertEquals("$width px, box $box", fits, shown.filter { it.isLetter() || it == ' ' })
            }
        }
        assertTrue("$wider", wider > 50)
    }

    @Test fun anIconsLineBoxIsTheStrutAboveAndTheIconBelowInRobotoAndInInter() {
        // The device run's rows: 60.25 device px in Roboto (`entities-special-rows`), 60.58 in the glass theme's Inter
        // (`entities-special-rows-theme-primary`), each the 16 px of padding (24 device px) and the line box.
        val dp = 1.5f
        val roboto = Paint().apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL); textSize = 14f * dp }
        assertEquals(36.25f, SpecialRows.haIconLinePx(roboto, dp), 0.001f)
        val inter = Paint().apply { typeface = Inter.typeface(activity, Inter.REGULAR, 14f); textSize = 14f * dp }
        assertEquals(36.575f, SpecialRows.haIconLinePx(inter, dp), 0.001f)
    }

    @Test fun badgeInsetCentersTheLineAndIncludesTheSvgOffset() {
        val paint = Paint().apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
        fun check(dp: Float, scale: Float, line: Float, offset: Float) {
            paint.textSize = 14f * dp * scale
            val lineAu = GeckoSnap.au(line, dp)
            assertEquals(lineAu, SpecialRows.haIconLineAu(paint, dp))
            val expected = (GeckoSnap.au(40f * dp, dp) - lineAu) / 2 + GeckoSnap.au(offset, dp)
            assertEquals(expected, SpecialRows.badgeIconInsetAu(paint, dp))
        }
        // GeckoView at panel density puts the SVG 0.25 px below the line top. With a smaller
        // strut the SVG determines both line edges.
        check(dp = 1.5f, scale = 1f, line = 36.25f, offset = .25f)
        check(dp = 1f, scale = .75f, line = 24f, offset = 0f)
    }

    @Test fun aNumbersFieldKeepsItsWidthAndRunsOutOfItsBoxsStartOverTheName() {
        // `entities-number` at 150 px: the `number` row's field ("15min") is 90 px wide in its 45 px box, from the box's
        // end back over the name, which keeps the 9 px a 45 px box leaves it ("Bo"); the `input_number` row's field
        // shrinks with its box, its value clipped away.
        put("number.boiler_offset", "15", "min" to 0, "max" to 120, "step" to 5, "mode" to "box", "unit_of_measurement" to "min", "friendly_name" to "Boiler Offset")
        put("input_number.away_target", "16.5", "min" to 10, "max" to 25, "step" to 0.5, "mode" to "box", "unit_of_measurement" to "°C", "friendly_name" to "Away target")
        val c = card("""{"type": "entities", "entities": ["number.boiler_offset", "input_number.away_target"]}""")
        layout(c, 150)
        val dp = activity.resources.displayMetrics.density
        val (number, inputNumber) = all(c).filterIsInstance<EditText>()
        val numberBox = number.parent as View
        assertEquals("the number's box is its 45 px", Math.round(45 * dp).toFloat(), numberBox.width.toFloat(), 1f)
        assertTrue("its field starts before its box (${number.left})", number.left < 0)
        assertTrue("its field keeps the value's width (${number.width})", number.width > 20 * dp)
        val unit = all(numberBox).filterIsInstance<TextView>().first { it !is EditText }
        val fieldWidth = unit.right + 16 * dp - (number.left - 16 * dp)
        assertTrue("the field is about 90 px wide ($fieldWidth)", fieldWidth / dp in 85f..95f)
        assertEquals("the input_number's field shrinks to nothing", 0, inputNumber.width)
    }

    @Test fun aTextRowsTextThatBarelyFitsAndroidIsCutWhereGeckoCutsIt() {
        // `s-row-text-icon-mdi-lamp` at 324: the text's half of the row is 117.33 px (176 device px); Gecko's advances
        // for the sentence overrun it, and HA's page shows "Bins go out tonig…". Android's fit it with under a px to
        // spare, inside NativeCut's fit edge, where Gecko's measure decides: Vitro shows HA's cut.
        val c = card("""{"type": "entities", "entities": [{"type": "text", "name": "Note", "text": "Bins go out tonight", "icon": "mdi:lamp"}]}""")
        layout(c, 324)
        val text = all(c).filterIsInstance<TextView>().first { it.text.toString() == "Bins go out tonight" }
        assertEquals(176, text.width)
        val box = (text.width - text.totalPaddingLeft - text.totalPaddingRight).toFloat()
        assertTrue("Android's whole width is within the fit edge", kotlin.math.abs(text.paint.measureText("Bins go out tonight") - box) < dev.glassworks.engine.vitro.ui.NativeCut.FIT_EDGE_PX)
        assertEquals("Bins go out tonig…", text.layout.text.toString().replace("\uFEFF", ""))
        assertTrue("inside its box", text.layout.getLineWidth(0) <= box)
    }

    @Test fun aWrappedStatesLinesAre22Point4PxApartAsDrawnAndAsReportedAndTheRowIsTheirUnroundedHeight() {
        // `m-entities-alarm` at 150: "Armed away" over two 22.4 px lines (33.6 device px apart). The row draws them there;
        // what it reports for the parity dump (its lines' shift) puts the second line there too, where the layout alone
        // stacked it at the font's own height, and the dump's box missed half of it (a text weight of -32%).
        put("sensor.house_alarm", "Armed away", "friendly_name" to "House Alarm")
        val c = card("""{"type": "entities", "entities": ["sensor.house_alarm"]}""")
        layout(c, 150)
        val row = all(c).filterIsInstance<dev.glassworks.engine.vitro.cards.EntityRowView>().single()
        val state = row.drawnTexts().first { it.text.toString() == "Armed away" }
        assertEquals(2, state.layout.lineCount)
        fun baseline(i: Int) = state.layout.getLineBaseline(i) + state.lineShift(i)
        assertEquals(33.6f, baseline(1) - baseline(0), 0.01f)
        // Two lines of 33.6: the row is 67.2 px, laid out at 67, and its column counts the 0.2.
        assertEquals(67.2f, row.fractionalHeight(), 0.01f)
        assertEquals(67, row.height)
    }

    @Test fun inInterAButtonsLabelAConditionalRowsNameAndTheChipsLieOnTheBaselinesGeckoSnaps() {
        // `entities-special-rows-theme-primary` (the glass theme's Inter), every width: the web side's texts' boxes are
        // 25 px (Inter's 20 + 5) from their unrounded baselines, under the card's 1 px border. The icon rows are 2423 app
        // units (60.575 px), their texts' baselines 1511 units (37.775 px) into them: "Hall Lamp" and its "Run" pill's
        // label both at 134.975, drawn at 135; "Bed time" and "Go" at 207.55. The conditional entity row is 388.5 - 1 px
        // down, its name at 425.0; the buttons row 459.5, its chips' labels (18 + 4 px) at 502.5, drawn at 503. Android
        // centered the pills' labels, the row's name and the chips' labels a px higher (134, 207, 424, 502).
        put("light.hall_lamp", "on", "friendly_name" to "Hall Lamp")
        put("light.porch_lamp", "off", "friendly_name" to "Porch Lamp")
        put("light.stair_lamp", "off", "friendly_name" to "Stair Lamp")
        val c = card("""{"type": "entities", "title": "Rows", "entities": [{"type": "button", "entity": "light.hall_lamp"},
            {"type": "call-service", "name": "Bed time", "icon": "mdi:bed", "action": "script.bed_time", "action_name": "Go"},
            {"type": "text", "name": "Guest Wi-Fi", "text": "Garden", "icon": "mdi:wifi"},
            {"type": "weblink", "name": "Help", "url": "/config/integrations"},
            {"type": "conditional", "conditions": [{"condition": "state", "entity": "light.hall_lamp", "state": "on"}], "row": {"entity": "light.porch_lamp"}},
            {"type": "conditional", "conditions": [{"condition": "state", "entity": "light.hall_lamp", "state": "off"}], "row": {"entity": "light.stair_lamp"}},
            {"type": "buttons", "entities": ["light.hall_lamp", {"entity": "light.porch_lamp", "name": "Porch"}, {"entity": "light.stair_lamp", "show_name": true}]}]}""",
            fontFamily = "Inter, sans-serif")
        layout(c, 498)
        val col = column(c)
        fun baseline(label: String) = baselineIn(col, all(c).filterIsInstance<TextView>().first { it.text.toString() == label })
        assertEquals(
            listOf(135, 135, 208, 208, 280, 280, 353),
            listOf("Hall Lamp", "Run", "Bed time", "Go", "Guest Wi-Fi", "Garden", "Help").map(::baseline),
        )
        assertEquals("the conditional row's name", 425, flatBaselineIn(col, c, "Porch Lamp"))
        assertEquals("the chips' labels", listOf(503, 503), listOf("Porch", "Stair Lamp").map(::baseline))
        // The pill keeps the box Gecko snaps for it, 2423 / 2 - 960 units into the row: 6.275 px, at 103.
        val run = all(c).filterIsInstance<TextView>().first { it.text.toString() == "Run" }
        assertEquals(103, baselineIn(col, run) - run.baseline)
    }

    @Test fun twoLineRowsPutTheirNamesSecondaryLinesAndEndsOnTheBaselinesGeckoSnaps() {
        // `entities-secondary-info`: rows 79.2 px apart from 24 px (under the border), so their tops' fractions run
        // .0 .2 .4 .6 .8 .0 .2. `.info` is two 33.6 px lines from the row's top, Roboto's baseline 23.8 px into each;
        // the end (the script's Run, the sensor's state) is centered in the 67.2 px row, 40.6 px down. The web side's
        // boxes (26 px, 20 above the baseline) put the names at 47.8 + 79.2 n, the secondary lines at 81.4 + 79.2 n,
        // each drawn at the nearest px. Centering in the whole-px row drew "Desk lamp" a px low and the second, third
        // and seventh secondary lines, "Run" and "12.4 °C" a px high.
        put("automation.porch_at_dusk", "on", "friendly_name" to "Porch at dusk", "last_triggered" to "2026-11-12T13:03:00+00:00")
        put("script.goodnight", "off", "friendly_name" to "Goodnight", "mode" to "single", "current" to 0)
        put("switch.coffee_maker", "off", "friendly_name" to "Coffee maker")
        put("light.desk_lamp", "on", "friendly_name" to "Desk lamp", "brightness" to 166)
        put("light.porch", "off", "friendly_name" to "Porch")
        put("sensor.outdoor_temperature", "12.4", "friendly_name" to "Outdoor temperature", "unit_of_measurement" to "°C", "device_class" to "temperature", "state_class" to "measurement")
        put("input_boolean.guest_mode", "off", "friendly_name" to "Guest mode")
        val c = card("""{"type": "entities", "entities": [{"entity": "automation.porch_at_dusk", "secondary_info": "last-triggered"},
            {"entity": "script.goodnight", "secondary_info": "last-triggered"}, {"entity": "switch.coffee_maker", "secondary_info": "entity-id"},
            {"entity": "light.desk_lamp", "secondary_info": "brightness"}, {"entity": "light.porch", "secondary_info": "brightness"},
            {"entity": "sensor.outdoor_temperature", "secondary_info": "position"}, {"entity": "input_boolean.guest_mode", "secondary_info": "tilt-position"}]}""")
        layout(c, 498)
        val col = column(c)
        val labels = all(c).filter { it.javaClass.simpleName == "TwoLineLabels" }.map { it as ViewGroup }
        assertEquals(7, labels.size)
        assertEquals(listOf(48, 127, 206, 285, 365, 444, 523), labels.map { baselineIn(col, it.getChildAt(0) as TextView) })
        assertEquals(listOf(81, 161, 240, 319, 398, 477, 557), labels.map { baselineIn(col, it.getChildAt(1) as TextView) })
        val run = all(c).filterIsInstance<TextView>().first { it.text.toString() == "Run" && it.visibility == View.VISIBLE }
        assertEquals("the script's Run", 144, baselineIn(col, run))
        val state = all(c).filterIsInstance<TextView>().first { it.text.toString().startsWith("12.4") && it.parent !in labels }
        assertEquals("the sensor's state", 461, baselineIn(col, state))
        // The inline SVG starts 15.725 px into a 67.2 px row (its 36.25 px line centered, then 0.25 px down).
        // In the fifth row that puts it at 356.525, which snaps to 357. The toggle still starts 18.6 px in.
        fun topIn(v: View): Int {
            var y = v.top
            var p = v.parent as View
            while (p !== col) { y += p.top; p = p.parent as View }
            return y
        }
        val icons = all(c).filter { it.javaClass.simpleName == "EntityRowLayout" }.map { r -> (r as ViewGroup).getChildAt(0) }
        assertEquals(listOf(40, 119, 198, 277, 357, 436, 515), icons.map(::topIn))
        assertEquals(listOf(43, 201, 280, 359, 518), all(c).filterIsInstance<dev.glassworks.engine.vitro.cards.HaSwitchView>().map(::topIn))
    }

    private companion object {
        /** 2026-11-12 10:08 in Chicago, as the parity harness's fixed instant. */
        const val NOW = 1_794_499_680_000L
    }
}
